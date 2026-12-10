package com.orbisnovus.terrain.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The terrain of one world: seed + preset -> the surface of any column, without building chunks and in any order or
 * thread. Layers: tiles (eroded heightmaps, cross-faded at their overlaps), bicubic upsampling plus detail noise,
 * then the column stamps (craters, cells, spires), river channels and lakes.
 *
 * <p>Pure Java (no Minecraft classes): the game's density functions, the chunk generator and any LOD mod all ask
 * the same {@link LodSource} methods.
 */
public final class Engine implements TerrainSource {
    /** Blocks either side of a tile border over which the two tiles' heights are cross-faded. */
    public static final int FADE = 48;
    public final PyNoise noise;
    public final Preset preset;
    public final int sea, minY, maxY;
    public final Rivers rivers;
    public final Floaters floaters;
    private final boolean ribbons;
    /** The last column's ribbon (x, z, then Shape.ribbon's answer or NaN), per thread: arches ask for it per block. */
    private final ThreadLocal<double[]> lastRibbon = ThreadLocal.withInitial(() -> new double[]{Double.NaN, Double.NaN, Double.NaN, 0, 0});
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> tiles = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Long> age = new ConcurrentLinkedQueue<>();
    private final int maxTiles;
    private final Path cacheDir;
    public final AtomicLong tilesBuilt = new AtomicLong(), tileNanos = new AtomicLong(), tilesLoaded = new AtomicLong();

    public Engine(long seed, Preset preset, int sea, int minY, int maxY, Path cacheDir, int cacheMb) {
        this.noise = new PyNoise(seed);
        this.preset = preset;
        this.sea = sea;
        this.minY = minY;
        this.maxY = maxY;
        this.rivers = preset.rivers() ? new Rivers(noise, preset, sea) : null;
        this.floaters = preset.floaters() > 0 ? new Floaters(noise, preset.floaters(), preset.floatMin(), preset.floatMax()) : null;
        this.ribbons = preset.ribbons() > 0;
        this.cacheDir = cacheDir;
        this.maxTiles = Math.max(16, cacheMb * 1024 / 210);   // a tile is about 205 KB
    }

    public Engine(long seed, Preset preset, int sea) {
        this(seed, preset, sea, -64, 319, null, 64);
    }

    // ------------------------------------------------------------------------------------------ estimates

    /** Set while {@link #quickly} runs: tiles not built yet are read from the shape before erosion. */
    private static final ThreadLocal<Boolean> QUICK = ThreadLocal.withInitial(() -> false);
    /** Builds the tiles an estimate skipped, off the caller's thread, so a later exact answer is ready. */
    private static final ExecutorService BUILDERS = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "Orbis Novus tile builder");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static final int MAX_QUEUED = 64;
    private final java.util.Set<Long> queued = ConcurrentHashMap.newKeySet();

    /**
     * Runs {@code f} with tiles that are not built yet read from the shape before erosion (a few blocks off in
     * most presets, up to about 25 on alpine peaks) instead of being built: for callers that must not wait the 30 to
     * 200 ms a tile takes, such as structure searches on the server thread. The skipped tiles are built meanwhile.
     */
    public static <T> T quickly(Supplier<T> f) {
        if (QUICK.get()) return f.get();
        QUICK.set(true);
        try {
            return f.get();
        } finally {
            QUICK.set(false);
        }
    }

    private static long key(long tx, long tz) {
        return tx * 0x5851F42DL ^ (tz << 32 | tz >>> 32);
    }

    private boolean built(long tx, long tz) {
        CompletableFuture<Tile> f = tiles.get(key(tx, tz));
        return f != null && f.isDone() && !f.isCompletedExceptionally();
    }

    private void queue(long tx, long tz) {
        long k = key(tx, tz);
        if (queued.size() >= MAX_QUEUED || !queued.add(k)) return;
        BUILDERS.execute(() -> {
            try {
                tile(tx, tz);
            } catch (Throwable ignored) {
                // an estimate's tile: the exact path builds (and reports) it again when it is needed
            } finally {
                queued.remove(k);
            }
        });
    }

    // ------------------------------------------------------------------------------------------ tiles

    public Tile tile(long tx, long tz) {
        long key = key(tx, tz);
        CompletableFuture<Tile> f = tiles.get(key);
        if (f == null) {
            CompletableFuture<Tile> mine = new CompletableFuture<>();
            f = tiles.putIfAbsent(key, mine);
            if (f == null) {
                try {
                    mine.complete(loadOrBuild(tx, tz));
                } catch (Throwable t) {
                    tiles.remove(key);
                    mine.completeExceptionally(t);
                }
                f = mine;
                age.add(key);
                while (tiles.size() > maxTiles) {
                    Long old = age.poll();
                    if (old == null) break;
                    tiles.remove(old);
                }
            }
        }
        Tile t = f.join();
        if (t.tx != tx || t.tz != tz) return loadOrBuild(tx, tz);   // a key clash: build it uncached
        return t;
    }

    private Tile loadOrBuild(long tx, long tz) {
        Path file = cacheDir == null ? null : cacheDir.resolve("t." + tx + "." + tz + ".bin.gz");
        if (file != null && Files.exists(file)) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(file)); DataInputStream d = new DataInputStream(in)) {
                int g = Tile.GRID * Tile.GRID;
                float[] h = new float[g], lake = new float[g];
                for (int i = 0; i < g; i++) h[i] = d.readFloat();
                for (int i = 0; i < g; i++) lake[i] = d.readFloat();
                tilesLoaded.incrementAndGet();
                return new Tile(tx, tz, h, lake);
            } catch (IOException e) {
                // a broken cache file: build again
            }
        }
        long t0 = System.nanoTime();
        Tile t = Tile.build(noise, preset, sea, tx, tz);
        tileNanos.addAndGet(System.nanoTime() - t0);
        tilesBuilt.incrementAndGet();
        if (file != null) {
            try {
                Files.createDirectories(cacheDir);
                Path tmp = Files.createTempFile(cacheDir, "t", ".tmp");
                try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(tmp)); DataOutputStream d = new DataOutputStream(out)) {
                    for (float v : t.h) d.writeFloat(v);
                    for (float v : t.lake) d.writeFloat(v);
                }
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                // the disk cache is only a speed-up
            }
        }
        return t;
    }

    /** Catmull-Rom over a tile's cells at block (x, z), which must lie within the tile's margin. */
    private static double bicubic(float[] g, double fx, double fz) {
        int j = (int) Math.floor(fx), i = (int) Math.floor(fz);
        double u = fx - j, v = fz - i;
        double out = 0;
        for (int a = -1; a <= 2; a++) {
            int row = Math.min(Tile.GRID - 1, Math.max(0, i + a)) * Tile.GRID;
            double r = cr(g[row + clampG(j - 1)], g[row + clampG(j)], g[row + clampG(j + 1)], g[row + clampG(j + 2)], u);
            out += r * crw(a, v);
        }
        return out;
    }

    private static int clampG(int j) {
        return Math.min(Tile.GRID - 1, Math.max(0, j));
    }

    private static double cr(double p0, double p1, double p2, double p3, double t) {
        return p1 + 0.5 * t * (p2 - p0 + t * (2 * p0 - 5 * p1 + 4 * p2 - p3 + t * (3 * (p1 - p2) + p3 - p0)));
    }

    private static double crw(int a, double t) {
        double t2 = t * t, t3 = t2 * t;
        return switch (a) {
            case -1 -> 0.5 * (-t3 + 2 * t2 - t);
            case 0 -> 0.5 * (3 * t3 - 5 * t2 + 2);
            case 1 -> 0.5 * (-3 * t3 + 4 * t2 + t);
            default -> 0.5 * (t3 - t2);
        };
    }

    private static double smooth(double t) {
        t = Math.min(1, Math.max(0, t));
        return t * t * (3 - 2 * t);
    }

    /** One tile's say at a block: its height and lake level there. */
    private void sampleTile(long tx, long tz, double x, double z, double[] out) {
        if (QUICK.get() && !built(tx, tz)) {
            queue(tx, tz);
            out[0] = Shape.base(noise, preset, x, z);
            out[1] = Double.NaN;
            return;
        }
        Tile t = tile(tx, tz);
        double fx = (x - tx * Tile.SIZE) / Tile.CELL + Tile.MARGIN, fz = (z - tz * Tile.SIZE) / Tile.CELL + Tile.MARGIN;
        out[0] = bicubic(t.h, fx, fz);
        // the highest lake level of the four cells round the spot; the shore then falls where the ground rises
        int j = clampG((int) Math.floor(fx)), i = clampG((int) Math.floor(fz));
        double lv = Double.NaN;
        for (int a = 0; a <= 1; a++) {
            for (int b = 0; b <= 1; b++) {
                float l = t.lake[clampG(i + a) * Tile.GRID + clampG(j + b)];
                if (!Float.isNaN(l) && !(l <= lv)) lv = l;
            }
        }
        out[1] = lv;
    }

    /**
     * The eroded, cross-faded tile surface at a block, before detail and stamps: {h, lake level or NaN}. Near a
     * border the two (or, at a corner, four) tiles are mixed by smoothstep weights; a lake where any tile that has
     * a say has one (the higher level), so a lake near a border isn't cut straight; the column test keeps the
     * water to where the mixed ground is below it.
     */
    public double[] tileSurface(double x, double z) {
        long tx = Math.floorDiv((long) Math.floor(x), Tile.SIZE), tz = Math.floorDiv((long) Math.floor(z), Tile.SIZE);
        double ux = x - tx * Tile.SIZE, uz = z - tz * Tile.SIZE;
        long ox = ux < FADE ? -1 : ux >= Tile.SIZE - FADE ? 1 : 0, oz = uz < FADE ? -1 : uz >= Tile.SIZE - FADE ? 1 : 0;
        // weight of the neighbour tile along each axis
        double wx = ox < 0 ? 1 - smooth((ux + FADE) / (2.0 * FADE)) : ox > 0 ? smooth((ux - (Tile.SIZE - FADE)) / (2.0 * FADE)) : 0;
        double wz = oz < 0 ? 1 - smooth((uz + FADE) / (2.0 * FADE)) : oz > 0 ? smooth((uz - (Tile.SIZE - FADE)) / (2.0 * FADE)) : 0;
        double[] s = new double[2];
        double h = 0, lake = Double.NEGATIVE_INFINITY;
        for (int a = 0; a <= (oz != 0 ? 1 : 0); a++) {
            for (int b = 0; b <= (ox != 0 ? 1 : 0); b++) {
                double w = (b == 0 ? 1 - wx : wx) * (a == 0 ? 1 - wz : wz);
                if (w <= 0) continue;
                sampleTile(tx + b * ox, tz + a * oz, x, z, s);
                h += w * s[0];
                if (!Double.isNaN(s[1])) lake = Math.max(lake, s[1]);
            }
        }
        return new double[]{h, lake == Double.NEGATIVE_INFINITY ? Double.NaN : lake};
    }

    public double tileHeight(double x, double z) {
        return tileSurface(x, z)[0];
    }

    // ------------------------------------------------------------------------------------------ columns

    /** Everything about one column's surface. */
    public record Column(double height, int water, boolean river, boolean lake, double riverness) {
        public static final int NO_WATER = Integer.MIN_VALUE;
    }

    /** Height before rivers: tile surface, detail noise, craters, cells, spires, and the 1.1 stamps. */
    private double land(double x, double z, double[] ts) {
        double h = ts[0];
        Preset p = preset;
        if (p.cells() > 0) h = Shape.cells(noise, p, this, x, z);
        else if (p.plates() > 0) h = Shape.plates(noise, p, this, x, z)[0] + 0.6 * noise.fbm(x / 17.0, z / 17.0, 2, 7);
        else h += 1.2 * noise.fbm(x / 23.0, z / 23.0, 3, 7);
        if (p.craters() > 0) h = Shape.craters(noise, p, x, z, h);
        if (p.spires() > 0) h = Shape.spires(noise, p, this, x, z, h);
        if (p.folds() > 0) h = Shape.folded(p, h, Shape.fold(noise, p, x, z));
        if (p.tide() > 0) h = Shape.tidal(p, h, sea);
        if (p.sinkholes() > 0) h = Shape.sinkholes(noise, p, this, x, z, h);
        if (p.bowl() > 0) h += Shape.bowl(p, x, z);
        return h;
    }

    /** The ribbon over a column (Shape.ribbon), from the per-thread one-column cache. */
    private double[] ribbonAt(double x, double z) {
        double[] c = lastRibbon.get();
        if (c[0] != x || c[1] != z) {
            double[] r = Shape.ribbon(noise, preset, x, z);
            c[0] = x;
            c[1] = z;
            c[2] = r == null ? Double.NaN : r[0];
            c[3] = r == null ? 0 : r[1];
            c[4] = r == null ? 0 : r[2];
        }
        return c;
    }

    /** An arch's deck over a column, {bottom, top}, or null where the ribbon stands on its walls (or there's none). */
    private double[] arch(double x, double z, double ground) {
        double[] r = ribbonAt(x, z);
        if (Double.isNaN(r[2]) || r[4] < 0.05) return null;
        double deck = r[2] - (r[3] > 0 ? 3 : 0);
        double bottom = ground + r[4] * Math.max(0, deck - 7 - ground);
        return bottom > ground + 3 ? new double[]{bottom, deck} : null;
    }

    public Column column(double x, double z) {
        double[] ts = tileSurface(x, z);
        double h = land(x, z, ts);
        int water = Column.NO_WATER;
        boolean river = false, lake = false;
        double riverness = 1, bank = Double.NaN;
        // an estimate leaves out rivers whose regions aren't built yet (a region costs tens of milliseconds)
        if (rivers != null && (!QUICK.get() || rivers.ready(x, z))) {
            Rivers.Near r = rivers.near(x, z);
            if (r != Rivers.Near.NONE) {
                double rel = r.dist() / r.width();
                riverness = Math.min(1, rel / 3);
                // the water level: the network's, but never above the banks round this spot
                double level = r.level();
                for (int k = 0; k < 8; k++) {
                    double a = k * Math.PI / 4;
                    for (double rad : new double[]{r.width() * 1.2, r.width() * 2.2}) {
                        double bx = x + Math.cos(a) * rad, bz = z + Math.sin(a) * rad;
                        level = Math.min(level, land(bx, bz, tileSurface(bx, bz)));
                    }
                }
                level = Math.max(sea, Math.floor(level));
                if (rel < 1) {
                    h = Math.min(h, level - 1 - r.depth() * (1 - rel * rel));
                    river = true;
                    if (level > sea) water = (int) level - 1;
                } else if (h > level) {
                    h = level + (h - level) * smooth((rel - 1) / 2);
                } else if (level > sea && rel < 3) {
                    // ground lower than the water just outside the channel: a bank at the water's level (below,
                    // unless a lake forms here), so the river never stands a block over dry land beside it
                    bank = level;
                }
            }
        }
        if (!river && !Double.isNaN(ts[1]) && preset.lakes() > 0 && ts[1] > h + 0.5 + (1 - preset.lakes()) * 6 && ts[1] > sea) {
            lake = true;
            // the top water block lies under the lake's level (its surface at most level with the rim), like a
            // river's; the bed goes down with it, so every lake keeps its shape and depth
            water = (int) Math.floor(ts[1]) - 1;
            h -= 1;
        } else if (!Double.isNaN(bank)) {
            h = bank;
        }
        if (ribbons) {
            // raised rivers: the ribbon's top, its channel full of water; under an arch the ground stays and the
            // deck is 3D (floaterDensity)
            double[] r = ribbonAt(x, z);
            if (!Double.isNaN(r[2]) && r[2] > h) {
                boolean channel = r[3] > 0;
                if (arch(x, z, h) == null) h = r[2] - (channel ? 3 : 0);
                water = channel ? (int) r[2] - 1 : Column.NO_WATER;
                river = channel;
                lake = false;
            }
        }
        if (preset.bowl() > 0 && lake) water += (int) Shape.bowl(preset, x, z);
        h = Math.max(minY + 6, Math.min(maxY - 40, h));
        if (water != Column.NO_WATER && water <= h) water = Column.NO_WATER;
        return new Column(h, water, river, lake, riverness);
    }

    @Override
    public double floaterDensity(double x, double y, double z) {
        double d = floaters == null ? -1 : floaters.density(x, y, z);
        if (ribbons && y > preset.base() - 10 && y < preset.base() + preset.amp() * 0.35 + 85) {
            double[] r = ribbonAt(x, z);
            if (!Double.isNaN(r[2]) && r[4] >= 0.05) {
                double[] a = arch(x, z, column(x, z).height());
                if (a != null) d = Math.max(d, Math.max(-1, Math.min(1, Math.min(a[1] - y, y - a[0]) / 4)));
            }
        }
        return d;
    }

    @Override
    public boolean has3d() {
        return floaters != null || ribbons;
    }

    @Override
    public double strata(double x, double z) {
        return preset.folds() > 0 ? Shape.fold(noise, preset, x, z) : Double.NaN;
    }

    @Override
    public int mark(double x, double z) {
        return preset.plates() > 0 && Shape.plates(noise, preset, this, x, z)[1] > 0 ? MARK_LAVA : 0;
    }

    @Override
    public int tide(double x, double z) {
        return (int) preset.tide();
    }

    @Override
    public int maxTide() {
        return (int) preset.tide();
    }

    // ------------------------------------------------------------------------------------------ LodSource

    @Override
    public double[] segmentsAt(double x, double z) {
        double[] out = floaters == null ? new double[0] : floaters.segments(x, z);
        if (ribbons) {
            double[] a = arch(x, z, column(x, z).height());
            if (a != null) {
                out = java.util.Arrays.copyOf(out, out.length + 2);
                out[out.length - 2] = a[0];
                out[out.length - 1] = a[1];
            }
        }
        return out;
    }

    @Override
    public double heightAt(double x, double z) {
        return column(x, z).height();
    }

    @Override
    public int waterAt(double x, double z) {
        Column c = column(x, z);
        if (c.water() != Column.NO_WATER) return c.water();
        return c.height() < sea && !preset.dry() ? sea : NO_WATER;
    }

    @Override
    public Role roleAt(double x, double z) {
        Column c = column(x, z);
        if (c.height() < sea - 12 && !preset.dry()) return Role.SEABED_DEEP;
        if (c.height() < sea && !preset.dry()) return Role.SEABED;
        if (c.river() || c.lake()) return Role.RIVERBED;
        if (c.height() > preset.snowline()) return Role.SNOW;
        if (c.height() <= sea + 2 && !preset.dry()) return Role.BEACH;
        double sl = Math.abs(heightAt(x + 1, z) - c.height()) + Math.abs(heightAt(x, z + 1) - c.height());
        return sl > 2.5 ? Role.CLIFF : Role.SURFACE;
    }
}
