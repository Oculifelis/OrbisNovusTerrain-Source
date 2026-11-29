package com.orbisnovus.terrain.core;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Test mode of the core, no game needed (worldforge/tiles.py drives it):
 * <pre>
 *   base  SEED PRESET.json X0 Z0 N STEP OUT   base heights (Shape.base) on an N x N grid, little-endian doubles
 *   tile  SEED PRESET.json TX TZ OUT          one tile's eroded cells (160 x 160 floats)
 *   map   SEED PRESET.json X0 Z0 N OUT        column height (float) and water level (int) per block
 *   regions SEED MIX.json X0 Z0 N OUT         a mix's part per block (int, its index in the mix's list)
 *   seams SEED PRESET.json                    worst height step across tile borders vs inside tiles
 *   det   SEED PRESET.json                    same columns from two engines, different orders and threads
 *   bench SEED PRESET.json                    ms per cold tile, us per column (cached), us per far LOD column
 * </pre>
 */
public final class Cli {
    public static void main(String[] a) throws Exception {
        long seed = Long.parseLong(a[1]);
        Path pf = Path.of(a[2]);
        String name = pf.getFileName().toString().replace(".json", "");
        Preset p = Preset.parse(name, Files.readString(pf));
        int sea = p.dry() ? -64 : 63;
        switch (a[0]) {
            case "base" -> {
                PyNoise n = new PyNoise(seed);
                double x0 = Double.parseDouble(a[3]), z0 = Double.parseDouble(a[4]), step = Double.parseDouble(a[6]);
                int N = Integer.parseInt(a[5]);
                double[] out = new double[N * N];
                for (int i = 0; i < N; i++) for (int j = 0; j < N; j++) out[i * N + j] = Shape.base(n, p, x0 + j * step, z0 + i * step);
                writeDoubles(Path.of(a[7]), out);
            }
            case "tile" -> {
                long t0 = System.nanoTime();
                Tile t = Tile.build(new PyNoise(seed), p, sea, Long.parseLong(a[3]), Long.parseLong(a[4]));
                System.out.printf("tile built in %.1f ms%n", (System.nanoTime() - t0) / 1e6);
                double[] out = new double[t.h.length];
                for (int i = 0; i < out.length; i++) out[i] = t.h[i];
                writeDoubles(Path.of(a[5]), out);
            }
            case "map" -> {
                TerrainSource e = source(seed, pf, p, sea);
                int x0 = Integer.parseInt(a[3]), z0 = Integer.parseInt(a[4]), N = Integer.parseInt(a[5]);
                try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(a[6]))))) {
                    for (int i = 0; i < N; i++) {
                        for (int j = 0; j < N; j++) {
                            Engine.Column c = e.column(x0 + j, z0 + i);
                            d.writeInt(Integer.reverseBytes(Float.floatToIntBits((float) c.height())));
                            d.writeInt(Integer.reverseBytes(c.water()));
                        }
                    }
                }
                if (e instanceof Engine en)
                    System.out.printf("%d tiles built, %.1f ms each%n", en.tilesBuilt.get(), en.tileNanos.get() / 1e6 / Math.max(1, en.tilesBuilt.get()));
            }
            case "regions" -> {
                TerrainSource e = source(seed, pf, p, sea);
                int x0 = Integer.parseInt(a[3]), z0 = Integer.parseInt(a[4]), N = Integer.parseInt(a[5]);
                try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(a[6]))))) {
                    for (int i = 0; i < N; i++) for (int j = 0; j < N; j++) d.writeInt(Integer.reverseBytes(e.presetAt(x0 + j, z0 + i)));
                }
            }
            case "seams" -> seams(seed, p, sea);
            case "det" -> System.exit(det(seed, p, sea) ? 0 : 1);
            case "bench" -> bench(seed, p, sea);
            default -> throw new IllegalArgumentException(a[0]);
        }
    }

    /** A preset file, or a mix file ({"mix": [{"preset": name, "weight": w}...], "region": blocks}) naming presets
     * that sit beside it. */
    @SuppressWarnings("unchecked")
    static TerrainSource source(long seed, Path pf, Preset p, int sea) throws IOException {
        Map<String, Object> m = (Map<String, Object>) Json.parse(Files.readString(pf));
        if (!m.containsKey("mix")) return new Engine(seed, p, sea);
        List<Map<String, Object>> parts = (List<Map<String, Object>>) m.get("mix");
        Engine[] es = new Engine[parts.size()];
        double[] w = new double[parts.size()];
        for (int i = 0; i < es.length; i++) {
            String name = (String) parts.get(i).get("preset");
            Preset q = Preset.parse(name, Files.readString(pf.resolveSibling(name + ".json")));
            es[i] = new Engine(seed, q, q.dry() ? -64 : 63);
            w[i] = ((Number) parts.get(i).get("weight")).doubleValue();
        }
        return new Mix(es, w, ((Number) m.getOrDefault("region", 2400.0)).doubleValue(), seed);
    }

    static void writeDoubles(Path f, double[] v) throws IOException {
        try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(f)))) {
            for (double x : v) d.writeLong(Long.reverseBytes(Double.doubleToLongBits(x)));
        }
    }

    /** Height steps between neighbouring columns: the worst across a tile border should be no worse than inside. */
    static void seams(long seed, Preset p, int sea) {
        Engine e = new Engine(seed, p, sea);
        double border = 0, inside = 0;
        for (int b = -1; b <= 1; b++) {
            int edge = b * Tile.SIZE;
            for (int u = -700; u < 700; u++) {
                // across the x border and across the z border
                border = Math.max(border, Math.abs(e.tileHeight(edge, u) - e.tileHeight(edge - 1, u)));
                border = Math.max(border, Math.abs(e.tileHeight(u, edge) - e.tileHeight(u, edge - 1)));
                int mid = edge + Tile.SIZE / 2;
                inside = Math.max(inside, Math.abs(e.tileHeight(mid, u) - e.tileHeight(mid - 1, u)));
                inside = Math.max(inside, Math.abs(e.tileHeight(u, mid) - e.tileHeight(u, mid - 1)));
            }
        }
        // the fade's own slope: worst difference between two tiles' heights at the same spot, inside the overlap
        double gap = 0;
        for (int u = -700; u < 700; u += 3) {
            for (int d = -Engine.FADE; d < Engine.FADE; d += 8) {
                double x = Tile.SIZE + d;
                Tile l = e.tile(0, Math.floorDiv(u, Tile.SIZE)), r = e.tile(1, Math.floorDiv(u, Tile.SIZE));
                double fz = (u - l.tz * Tile.SIZE) / (double) Tile.CELL + Tile.MARGIN;
                double hl = l.h[(int) Math.round(fz) * Tile.GRID + (int) Math.round((x) / Tile.CELL + Tile.MARGIN)];
                double hr = r.h[(int) Math.round(fz) * Tile.GRID + (int) Math.round((x - Tile.SIZE) / Tile.CELL + Tile.MARGIN)];
                gap = Math.max(gap, Math.abs(hl - hr));
            }
        }
        System.out.printf("seams: worst step across borders %.2f, inside tiles %.2f, worst tile disagreement in overlap %.2f%n", border, inside, gap);
        System.out.println(border <= Math.max(1.5, inside * 1.25) ? "SEAMS OK" : "SEAMS FAIL");
    }

    static boolean det(long seed, Preset p, int sea) throws Exception {
        int N = 384, x0 = -200, z0 = 300;
        Engine a = new Engine(seed, p, sea), b = new Engine(seed, p, sea);
        double[] ra = new double[N * N], rb = new double[N * N];
        int[] wa = new int[N * N], wb = new int[N * N];
        for (int i = 0; i < N; i++) for (int j = 0; j < N; j++) {
            Engine.Column c = a.column(x0 + j, z0 + i);
            ra[i * N + j] = c.height();
            wa[i * N + j] = c.water();
        }
        // b: reversed order, four threads, rows interleaved
        ExecutorService ex = Executors.newFixedThreadPool(4);
        List<Future<?>> fs = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int tt = t;
            fs.add(ex.submit(() -> {
                for (int i = N - 1 - tt; i >= 0; i -= 4) for (int j = N - 1; j >= 0; j--) {
                    Engine.Column c = b.column(x0 + j, z0 + i);
                    rb[i * N + j] = c.height();
                    wb[i * N + j] = c.water();
                }
            }));
        }
        for (Future<?> f : fs) f.get();
        ex.shutdown();
        boolean ok = Arrays.equals(ra, rb) && Arrays.equals(wa, wb);
        System.out.println(ok ? "DETERMINISM OK (" + N * N + " columns, 1 vs 4 threads, opposite orders)" : "DETERMINISM FAIL");
        return ok;
    }

    static void bench(long seed, Preset p, int sea) {
        Engine e = new Engine(seed, p, sea);
        e.tile(40, 40);
        long t0 = System.nanoTime();
        for (int k = 0; k < 6; k++) e.tile(k, 7);
        double tileMs = (System.nanoTime() - t0) / 6e6;
        for (int i = 0; i < 64; i++) for (int j = 0; j < 64; j++) e.column(j, i);
        t0 = System.nanoTime();
        double sink = 0;
        int n = 0;
        for (int i = 0; i < 512; i++) for (int j = 0; j < 512; j++, n++) sink += e.column(j, i).height();
        double colUs = (System.nanoTime() - t0) / 1e3 / n;
        t0 = System.nanoTime();
        int m = 0;
        for (int i = 0; i < 128; i++) for (int j = 0; j < 128; j++, m++) sink += e.heightAt(j * 4.0, i * 4.0);
        double lodUs = (System.nanoTime() - t0) / 1e3 / m;
        System.out.printf("bench %s: cold tile %.1f ms, column %.2f us (%.0f us per chunk), LOD column %.2f us  [%s]%n",
                p.name(), tileMs, colUs, colUs * 256, lodUs, sink > 0 ? "ok" : "?");
    }
}
