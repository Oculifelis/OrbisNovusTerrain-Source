package com.orbisnovus.terrain.core;

/**
 * Several presets in one world. The world is cut into regions (jittered Voronoi cells about {@code size} blocks
 * across); each takes one preset, drawn by weight from the seed. Within {@link #FADE} blocks of a border the two
 * regions' heights are mixed with smoothstep weights. Water belongs to the region that clearly rules (weight over
 * 0.9), so a river or lake of one preset dries out into the border instead of standing as a wall.
 *
 * <p>A part's weight may be 0 (never picked; its index stays, as biome rules name parts by index). A dry preset in a
 * world with a sea has its land kept {@link #DRY_FLOOR} blocks over that sea, so its hollows don't fill with it.
 */
public final class Mix implements TerrainSource {
    public static final double FADE = 160;
    public static final double DRY_FLOOR = 2;
    private final Engine[] engines;
    private final double[] cumulative;
    private final double size;
    private final long seed;
    /** The world's sea: the highest of the parts that can be picked (all a dry world's: none). */
    private final int sea;

    public Mix(Engine[] engines, double[] weights, double size, long seed) {
        this.engines = engines;
        this.size = size;
        this.seed = seed;
        cumulative = new double[weights.length];
        double t = 0;
        for (int i = 0; i < weights.length; i++) cumulative[i] = t += Math.max(0, weights[i]);
        // nothing weighted at all: every part equally
        for (int i = 0; i < weights.length; i++) cumulative[i] = t > 0 ? cumulative[i] / t : (i + 1.0) / weights.length;
        int s = Engine.Column.NO_WATER;
        for (int i = 0; i < weights.length; i++) {
            if (t <= 0 || weights[i] > 0) s = Math.max(s, engines[i].sea);
        }
        sea = s;
    }

    private int pick(long cx, long cz) {
        double r = Hash.unit(seed, cx, cz, 700);
        for (int i = 0; i < cumulative.length; i++) if (r < cumulative[i]) return i;
        return cumulative.length - 1;
    }

    /** {nearest preset, second preset, weight of the nearest}. */
    private double[] regions(double x, double z) {
        // borders wander: the lookup point is pushed about by a slow noise (up to a sixth of a region)
        PyNoise n = engines[0].noise;
        double wx = x + size / 6 * n.fbm(x / (size / 2.5), z / (size / 2.5), 3, 2);
        double wz = z + size / 6 * n.fbm(x / (size / 2.5) + 31.7, z / (size / 2.5), 3, 2);
        x = wx;
        z = wz;
        long gx = (long) Math.floor(x / size), gz = (long) Math.floor(z / size);
        double d1 = Double.MAX_VALUE, d2 = Double.MAX_VALUE;
        double ax = 0, az = 0, bx = 0, bz = 0;
        int p1 = 0, p2 = 0;
        for (long cz = gz - 1; cz <= gz + 1; cz++) {
            for (long cx = gx - 1; cx <= gx + 1; cx++) {
                double px = (cx + 0.1 + 0.8 * Hash.unit(seed, cx, cz, 701)) * size;
                double pz = (cz + 0.1 + 0.8 * Hash.unit(seed, cx, cz, 702)) * size;
                double d = (px - x) * (px - x) + (pz - z) * (pz - z);
                int p = pick(cx, cz);
                if (d < d1) {
                    d2 = d1; bx = ax; bz = az; p2 = p1;
                    d1 = d; ax = px; az = pz; p1 = p;
                } else if (d < d2) {
                    d2 = d; bx = px; bz = pz; p2 = p;
                }
            }
        }
        if (p1 == p2) return new double[]{p1, p2, 1};
        // distance to the bisector between the two centres
        double mx = (ax + bx) / 2, mz = (az + bz) / 2, vx = bx - ax, vz = bz - az, len = Math.hypot(vx, vz);
        double b = ((mx - x) * vx + (mz - z) * vz) / len;
        double t = Math.min(1, Math.max(0, 0.5 + b / (2 * FADE)));
        return new double[]{p1, p2, t * t * (3 - 2 * t)};
    }

    /** A part's column, a dry part's raised clear of the world's sea (a smooth floor: low ground eases onto it). */
    private Engine.Column part(int i, double x, double z) {
        Engine e = engines[i];
        Engine.Column c = e.column(x, z);
        if (e.sea > -64 || sea <= -64) return c;
        double floor = sea + DRY_FLOOR, d = c.height() - floor;
        double h = d > 12 ? c.height() : floor + 3 * Math.log1p(Math.exp(d / 3));
        return new Engine.Column(h, c.water(), c.river(), c.lake(), c.riverness());
    }

    @Override
    public Engine.Column column(double x, double z) {
        double[] r = regions(x, z);
        Engine.Column a = part((int) r[0], x, z);
        if (r[2] >= 1) return a;
        Engine.Column b = part((int) r[1], x, z);
        double w = r[2];
        double h = w * a.height() + (1 - w) * b.height();
        int water = w > 0.9 && a.water() > h ? a.water() : Engine.Column.NO_WATER;
        return new Engine.Column(h, water, w > 0.9 && a.river(), w > 0.9 && a.lake(), w > 0.9 ? a.riverness() : 1);
    }

    @Override
    public double floaterDensity(double x, double y, double z) {
        double[] r = regions(x, z);
        double d = engines[(int) r[0]].floaterDensity(x, y, z);
        // islands thin out towards the border: the density is pulled down by the other region's share
        return r[2] >= 1 ? d : d - (1 - r[2]) * 2;
    }

    @Override
    public int presetAt(double x, double z) {
        return (int) regions(x, z)[0];
    }

    @Override
    public boolean has3d() {
        for (Engine e : engines) if (e.has3d()) return true;
        return false;
    }

    @Override
    public double strata(double x, double z) {
        return engines[presetAt(x, z)].strata(x, z);
    }

    @Override
    public int mark(double x, double z) {
        double[] r = regions(x, z);
        return r[2] > 0.9 ? engines[(int) r[0]].mark(x, z) : 0;
    }

    @Override
    public int tide(double x, double z) {
        double[] r = regions(x, z);
        return r[2] > 0.9 ? engines[(int) r[0]].tide(x, z) : 0;
    }

    @Override
    public int maxTide() {
        int t = 0;
        for (int i = 0; i < engines.length; i++) {
            if (cumulative[i] > (i == 0 ? 0 : cumulative[i - 1])) t = Math.max(t, engines[i].maxTide());
        }
        return t;
    }

    @Override
    public double heightAt(double x, double z) {
        return column(x, z).height();
    }

    @Override
    public int waterAt(double x, double z) {
        Engine.Column c = column(x, z);
        if (c.water() != Engine.Column.NO_WATER) return c.water();
        return c.height() < sea ? sea : NO_WATER;
    }

    @Override
    public Role roleAt(double x, double z) {
        return engines[presetAt(x, z)].roleAt(x, z);
    }

    @Override
    public double[] segmentsAt(double x, double z) {
        return engines[presetAt(x, z)].segmentsAt(x, z);
    }
}
