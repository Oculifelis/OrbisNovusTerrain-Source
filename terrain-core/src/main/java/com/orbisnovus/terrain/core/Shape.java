package com.orbisnovus.terrain.core;

/**
 * The preset's shapes on endless coordinates. {@link #base} is worldforge/terrain.py's generate() up to the terraces
 * (exact twin for presets without islands); the island mask, cells, craters and spires are the endless versions of
 * the fixed map's (seeded per grid cell instead of drawn for the whole map).
 */
public final class Shape {
    private Shape() {
    }

    /** Surface height before erosion and rivers: fBm + ridged, warped, powered, island mask, terraces. */
    public static double base(PyNoise n, Preset p, double x, double z) {
        double sx = x / p.scale(), sz = z / p.scale();
        if (p.warp() != 0) {
            double wx = n.fbm(sx + 5.2, sz + 1.3, 4, 3);
            double wz = n.fbm(sx + 1.7, sz + 9.2, 4, 5);
            sx = sx + p.warp() * wx;
            sz = sz + p.warp() * wz;
        }
        double base = (n.fbm(sx, sz, p.octaves(), 0) + 1) / 2;
        double rid = n.ridged(sx * 0.8, sz * 0.8, p.octaves(), 6);
        double shape = base * (1 - p.ridge()) + rid * p.ridge();
        shape = Math.pow(Math.min(1, Math.max(0, shape)), p.power());
        if (p.islands()) {
            // the fixed map fades to sea towards its rim; here a slow noise stands in for the distance to a centre
            double r = 1.25 - (n.fbm(x / (p.scale() * 5), z / (p.scale() * 5), 3, 10) + 1) / 2;
            double blobs = (n.fbm(x / 90, z / 90, 4, 8) + 1) / 2;
            shape = (0.35 + 0.65 * shape) * Math.min(1, Math.max(0, blobs * 1.8 - r * 0.9 + 0.15));
        }
        double h = p.base() + shape * p.amp();
        if (p.terrace() > 0) {
            double t = p.terrace();
            double lo = Math.floor(h / t) * t;
            double frac = (h - lo) / t;
            h = lo + t * Math.min(1, Math.max(0, (frac - 0.85) * 7));
        }
        return h;
    }

    /** Voronoi columns: every cell takes the (eroded) height at its seed point, in steps of 3. */
    public static double cells(PyNoise n, Preset p, Engine e, double x, double z) {
        double s = p.cells();
        long gx = (long) Math.floor(x / s), gz = (long) Math.floor(z / s);
        double best = Double.MAX_VALUE, px = 0, pz = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long cx = gx + dx, cz = gz + dz;
                double fx = (cx + n.cell(cx, cz, 1)) * s, fz = (cz + n.cell(cx, cz, 2)) * s;
                double d = (fx - x) * (fx - x) + (fz - z) * (fz - z);
                if (d < best) {
                    best = d;
                    px = fx;
                    pz = fz;
                }
            }
        }
        return Math.round(e.tileHeight(Math.floor(px), Math.floor(pz)) / 3) * 3;
    }

    /** Bowls with raised rims; {@code craters} is how many per 384 x 384 blocks, as on the fixed map. */
    public static double craters(PyNoise n, Preset p, double x, double z, double h) {
        final double cell = 64;
        double expected = p.craters() * (cell / 384) * (cell / 384);
        long gx = (long) Math.floor(x / cell), gz = (long) Math.floor(z / cell);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long cx = gx + dx, cz = gz + dz;
                int count = (int) expected + (n.cell(cx, cz, 10) < expected - (int) expected ? 1 : 0);
                for (int k = 0; k < Math.min(count, 6); k++) {
                    double fx = (cx + n.cell(cx, cz, 11 + k * 4)) * cell;
                    double fz = (cz + n.cell(cx, cz, 12 + k * 4)) * cell;
                    double r = 8 + 40 * n.cell(cx, cz, 13 + k * 4);
                    double d = Math.hypot(x - fx, z - fz) / r;
                    if (d > 1.8) continue;
                    if (d < 1) h -= (1 - d * d) * r * 0.45;
                    double rim = (d - 1) / 0.18;
                    h += r * 0.18 * Math.exp(-rim * rim);
                }
            }
        }
        return h;
    }

    // ------------------------------------------------------------------------------------------ 1.1 stamps

    /**
     * How far the rock layers at a column are pushed up (positive) or down by the folds: long S-curved waves whose
     * crests turn slowly across the world, warped so no two look alike. A layer at block y has the colour of y +
     * fold (TerrainRules strata).
     */
    public static double fold(PyNoise n, Preset p, double x, double z) {
        double a = 0.6 + 1.2 * n.fbm(x / 3000, z / 3000, 2, 41);
        double c = Math.cos(a), s = Math.sin(a);
        double u = x * c + z * s + 140 * n.fbm(x / 900, z / 900, 3, 42), v = -x * s + z * c;
        double w = p.foldWave();
        double ph = 2 * Math.PI * u / w + 1.3 * Math.sin(2 * Math.PI * v / (2.7 * w));
        // the second harmonic leans the folds over (S-curves rather than plain waves)
        return p.folds() * (Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.8));
    }

    /** Folded ground: steps whose ledges follow the layers, so cliffs cut across them as bands. */
    public static double folded(Preset p, double h, double fold) {
        final double t = 8;
        double f = h + fold, lo = Math.floor(f / t) * t, frac = (f - lo) / t;
        return lo + t * Math.min(1, Math.max(0, (frac - 0.55) * 3)) - fold;
    }

    /** Tide flats: ground within a few blocks of the sea is flattened onto the tide band (sea .. sea + tide). */
    public static double tidal(Preset p, double h, int sea) {
        double mid = p.tide() / 2, half = 8 + p.tide(), y = h - sea - mid;
        if (Math.abs(y) >= half) return h;
        double q = y / half, bump = (1 - q * q) * (1 - q * q);
        return h - 0.8 * y * bump;
    }

    /** One plate's surface and whether the column is in a crack: {height, crack 0/1}. */
    public static double[] plates(PyNoise n, Preset p, Engine e, double x, double z) {
        double s = p.plates();
        long gx = (long) Math.floor(x / s), gz = (long) Math.floor(z / s);
        double d1 = Double.MAX_VALUE, d2 = Double.MAX_VALUE;
        long c1x = 0, c1z = 0, c2x = 0, c2z = 0;
        double f1x = 0, f1z = 0, f2x = 0, f2z = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long cx = gx + dx, cz = gz + dz;
                double fx = (cx + 0.15 + 0.7 * n.cell(cx, cz, 60)) * s, fz = (cz + 0.15 + 0.7 * n.cell(cx, cz, 61)) * s;
                double d = (fx - x) * (fx - x) + (fz - z) * (fz - z);
                if (d < d1) {
                    d2 = d1; c2x = c1x; c2z = c1z; f2x = f1x; f2z = f1z;
                    d1 = d; c1x = cx; c1z = cz; f1x = fx; f1z = fz;
                } else if (d < d2) {
                    d2 = d; c2x = cx; c2z = cz; f2x = fx; f2z = fz;
                }
            }
        }
        double h1 = plate(n, e, c1x, c1z, f1x, f1z, x, z);
        // distance to the border between the two nearest plates (the perpendicular bisector)
        double vx = f2x - f1x, vz = f2z - f1z, len = Math.hypot(vx, vz);
        double edge = (((f1x + f2x) / 2 - x) * vx + ((f1z + f2z) / 2 - z) * vz) / len;
        double width = 2.5 + 2.5 * (n.fbm(x / 47, z / 47, 2, 63) + 1) / 2;
        if (edge >= width) return new double[]{h1, 0};
        double h2 = plate(n, e, c2x, c2z, f2x, f2z, x, z);
        double lava = Math.min(h1, h2) - 10 - 6 * n.cell(Math.min(c1x, c2x) * 31 + Math.max(c1x, c2x), c1z + c2z, 64);
        return new double[]{lava, 1};
    }

    private static double plate(PyNoise n, Engine e, long cx, long cz, double fx, double fz, double x, double z) {
        double a = 2 * Math.PI * n.cell(cx, cz, 65), slope = 0.05 + 0.2 * n.cell(cx, cz, 66);
        return e.tileHeight(fx, fz) + 6 * (n.cell(cx, cz, 67) - 0.5) + slope * ((x - fx) * Math.cos(a) + (z - fz) * Math.sin(a));
    }

    /** Round sinkholes 30-120 blocks across and 50-200 deep, with steep walls and a rough floor. */
    public static double sinkholes(PyNoise n, Preset p, Engine e, double x, double z, double h) {
        final double cell = 192;
        double expected = p.sinkholes() * (cell / 384) * (cell / 384);
        long gx = (long) Math.floor(x / cell), gz = (long) Math.floor(z / cell);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long cx = gx + dx, cz = gz + dz;
                int count = (int) expected + (n.cell(cx, cz, 80) < expected - (int) expected ? 1 : 0);
                for (int k = 0; k < Math.min(count, 3); k++) {
                    double r = 15 + 45 * n.cell(cx, cz, 83 + k * 5);
                    double fx = (cx + 0.2 + 0.6 * n.cell(cx, cz, 81 + k * 5)) * cell;
                    double fz = (cz + 0.2 + 0.6 * n.cell(cx, cz, 82 + k * 5)) * cell;
                    if (Math.abs(x - fx) > r * 1.3 || Math.abs(z - fz) > r * 1.3) continue;
                    double d = Math.hypot(x - fx, z - fz) / r + 0.1 * n.fbm(x / 13, z / 13, 2, 85 + k);
                    if (d >= 1) continue;
                    double depth = 50 + 150 * Math.pow(n.cell(cx, cz, 84 + k * 5), 1.5);
                    double floor = Math.max(e.minY + 12, e.tileHeight(fx, fz) - depth) + 3 * n.fbm(x / 9, z / 9, 2, 86);
                    double wall = smooth((d - 0.78) / 0.22);
                    h = Math.min(h, floor + (h - floor) * wall * wall * wall);
                }
            }
        }
        return h;
    }

    /**
     * Raised rivers: ribbons of land 30-80 blocks over the lowland along the zero lines of a slow noise, each with a
     * channel on top. {top, channel 0/1, arch 0..1 (1 in an arch's middle)}, or null off the ribbons.
     */
    public static double[] ribbon(PyNoise n, Preset p, double x, double z) {
        double s = 900 / p.ribbons();
        if (n.fbm(x / 2600, z / 2600, 2, 72) < -0.25) return null;   // stretches of plain lowland between them
        double g = n.fbm(x / s, z / s, 3, 71);
        if (Math.abs(g) > 0.08) return null;
        final double q = 4;
        double gx = (n.fbm((x + q) / s, z / s, 3, 71) - n.fbm((x - q) / s, z / s, 3, 71)) / (2 * q);
        double gz = (n.fbm(x / s, (z + q) / s, 3, 71) - n.fbm(x / s, (z - q) / s, 3, 71)) / (2 * q);
        double dist = Math.abs(g) / Math.max(1e-6, Math.hypot(gx, gz));
        double half = 9 + 4 * n.fbm(x / 120, z / 120, 2, 75), flank = 7;
        if (dist >= half + flank) return null;
        double rise = 30 + 50 * (n.fbm(x / 700, z / 700, 2, 73) + 1) / 2;
        // the top steps down in weirs of 3 rather than sloping, so the water lies level
        double top = Math.round((p.base() + p.amp() * 0.35 + rise) / 3) * 3;
        double arch = smooth((n.fbm(x / 70, z / 70, 2, 74) - 0.35) / 0.2);
        if (dist >= half) return new double[]{top - (top - p.base()) * smooth((dist - half) / flank), 0, 0};
        return new double[]{top, dist < 3.5 ? 1 : 0, arch};
    }

    /** The rise of the bowl at a column: none near spawn, then up towards the rim. */
    public static double bowl(Preset p, double x, double z) {
        // flat for 200 blocks round spawn, then rising so the rim shows within a normal view distance
        double r = Math.hypot(x, z), t = Math.max(0, (r - 200) / 1600);
        return p.bowl() * Math.min(1, t * t * (1.6 - 0.6 * Math.min(1, t)));
    }

    private static double smooth(double t) {
        t = Math.min(1, Math.max(0, t));
        return t * t * (3 - 2 * t);
    }

    /** Needles: tall cones with a wobble, standing on the ground at their centre. */
    public static double spires(PyNoise n, Preset p, Engine e, double x, double z, double h) {
        final double cell = 40;
        double expected = p.spires() * (cell / 384) * (cell / 384);
        long gx = (long) Math.floor(x / cell), gz = (long) Math.floor(z / cell);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long cx = gx + dx, cz = gz + dz;
                if (n.cell(cx, cz, 30) >= expected) continue;
                double fx = (cx + n.cell(cx, cz, 31)) * cell, fz = (cz + n.cell(cx, cz, 32)) * cell;
                double r = 2 + 5 * n.cell(cx, cz, 33), tall = 30 + 100 * n.cell(cx, cz, 34);
                double d = Math.hypot(x - fx + 2 * Math.sin(z / 9), z - fz) / r;
                if (d >= 1) continue;
                double foot = e.tileHeight(fx, fz);
                h = Math.max(h, foot + tall * Math.pow(1 - d, 0.7));
            }
        }
        return h;
    }
}
