package com.orbisnovus.terrain.core;

/**
 * Floating islands, the endless form of terrain.py's plan_floaters(): per 64 x 64 cell {@code perCell} islands on
 * average, each a gentle dome on top and a point underneath, centred between {@code minY} and {@code maxY}. The
 * density function asks {@link #density}; a LOD mod asks {@link #segments} for the solid spans of a column.
 */
public final class Floaters {
    private static final double CELL = 64;
    private final PyNoise n;
    private final double perCell, minY, maxY;

    public Floaters(PyNoise n, double perCell, double minY, double maxY) {
        this.n = n;
        this.perCell = perCell;
        this.minY = minY;
        this.maxY = maxY;
    }

    /** One island's top and bottom over column (x, z), or null if the island isn't over it. */
    private double[] span(long cx, long cz, int k, double x, double z) {
        int s = 51 + k * 6;
        double r = 6 + 20 * n.cell(cx, cz, s);
        double fx = (cx + n.cell(cx, cz, s + 1)) * CELL, fz = (cz + n.cell(cx, cz, s + 2)) * CELL;
        if (Math.abs(x - fx) > r * 1.4 || Math.abs(z - fz) > r * 1.4) return null;
        double fy = minY + (maxY - minY) * n.cell(cx, cz, s + 3);
        double depth = r * (0.8 + 0.8 * n.cell(cx, cz, s + 4));
        double wob = n.fbm(x / 11 + Math.floorMod(s * 7 + cx, 97), z / 11, 3, 4) * 0.35;
        double d = Math.hypot(x - fx, z - fz) / r + wob;
        if (d >= 1) return null;
        return new double[]{fy - depth * Math.pow(1 - d, 1.6), fy + 3 * Math.sqrt(1 - d * d)};
    }

    private int count(long cx, long cz) {
        return Math.min(5, (int) perCell + (n.cell(cx, cz, 50) < perCell - (int) perCell ? 1 : 0));
    }

    /** Positive inside an island, -1 well outside; (distance to the nearer face) / 4, clamped to [-1, 1]. */
    public double density(double x, double y, double z) {
        if (y < minY - 45 || y > maxY + 5) return -1;
        long gx = (long) Math.floor(x / CELL), gz = (long) Math.floor(z / CELL);
        double best = -1;
        for (long cz = gz - 1; cz <= gz + 1; cz++) {
            for (long cx = gx - 1; cx <= gx + 1; cx++) {
                for (int k = 0, c = count(cx, cz); k < c; k++) {
                    double[] sp = span(cx, cz, k, x, z);
                    if (sp != null) best = Math.max(best, Math.min(sp[1] - y, y - sp[0]) / 4);
                }
            }
        }
        return Math.max(-1, Math.min(1, best));
    }

    /** {bottom, top} pairs of every island over this column. */
    public double[] segments(double x, double z) {
        long gx = (long) Math.floor(x / CELL), gz = (long) Math.floor(z / CELL);
        double[] out = new double[0];
        for (long cz = gz - 1; cz <= gz + 1; cz++) {
            for (long cx = gx - 1; cx <= gx + 1; cx++) {
                for (int k = 0, c = count(cx, cz); k < c; k++) {
                    double[] sp = span(cx, cz, k, x, z);
                    if (sp == null) continue;
                    out = java.util.Arrays.copyOf(out, out.length + 2);
                    out[out.length - 2] = sp[0];
                    out[out.length - 1] = sp[1];
                }
            }
        }
        return out;
    }
}
