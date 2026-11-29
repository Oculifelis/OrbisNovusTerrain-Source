package com.orbisnovus.terrain;

import java.util.Random;

/** Twelve seeded 2D gradient-noise layers plus fBm and ridged sums: the Java twin of worldforge/terrain.py's Noise. */
public final class TerrainNoise {
    private static final int LAYERS = 12;
    private final int[][] perm = new int[LAYERS][512];
    private final double[][] gx = new double[LAYERS][256];
    private final double[][] gz = new double[LAYERS][256];
    private final double[] offX = new double[LAYERS];
    private final double[] offZ = new double[LAYERS];
    final long seed;

    public TerrainNoise(long seed) {
        this.seed = seed;
        Random r = new Random(seed);
        for (int l = 0; l < LAYERS; l++) {
            int[] p = new int[256];
            for (int i = 0; i < 256; i++) p[i] = i;
            for (int i = 255; i > 0; i--) {
                int j = r.nextInt(i + 1);
                int t = p[i]; p[i] = p[j]; p[j] = t;
            }
            for (int i = 0; i < 512; i++) perm[l][i] = p[i & 255];
            for (int i = 0; i < 256; i++) {
                double a = r.nextDouble() * Math.PI * 2;
                gx[l][i] = Math.cos(a);
                gz[l][i] = Math.sin(a);
            }
            offX[l] = r.nextDouble() * 256;
            offZ[l] = r.nextDouble() * 256;
        }
    }

    /** One layer, roughly in [-1, 1]. */
    public double perlin(int layer, double x, double z) {
        int l = Math.floorMod(layer, LAYERS);
        x += offX[l];
        z += offZ[l];
        int xi = (int) Math.floor(x), zi = (int) Math.floor(z);
        double xf = x - xi, zf = z - zi;
        xi &= 255;
        zi &= 255;
        int[] p = perm[l];
        double u = xf * xf * xf * (xf * (xf * 6 - 15) + 10);
        double v = zf * zf * zf * (zf * (zf * 6 - 15) + 10);
        double n00 = dot(l, p[p[xi] + zi] & 255, xf, zf);
        double n10 = dot(l, p[p[(xi + 1) & 255] + zi] & 255, xf - 1, zf);
        double n01 = dot(l, p[p[xi] + ((zi + 1) & 255)] & 255, xf, zf - 1);
        double n11 = dot(l, p[p[(xi + 1) & 255] + ((zi + 1) & 255)] & 255, xf - 1, zf - 1);
        double a = n00 + u * (n10 - n00);
        double b = n01 + u * (n11 - n01);
        return (a + v * (b - a)) * 1.41;
    }

    private double dot(int l, int g, double dx, double dz) {
        return gx[l][g] * dx + gz[l][g] * dz;
    }

    public double fbm(double x, double z, int octaves, int first) {
        double tot = 0, amp = 1, f = 1, norm = 0;
        for (int o = 0; o < octaves; o++) {
            tot += amp * perlin(first + o, x * f, z * f);
            norm += amp;
            amp *= 0.5;
            f *= 2;
        }
        return tot / norm;
    }

    /**
     * fBm where each octave is damped by how steep the octaves under it already are, so slopes stay smooth and
     * detail gathers in valleys and on flats: a cheap, local stand-in for the erosion pass of the fixed-size maps.
     */
    public double erodedFbm(double x, double z, int octaves, int first, double strength) {
        if (strength <= 0) return fbm(x, z, octaves, first);
        double tot = 0, amp = 1, f = 1, norm = 0, dx = 0, dz = 0, e = 1e-3;
        for (int o = 0; o < octaves; o++) {
            double n = perlin(first + o, x * f, z * f);
            double nx = (perlin(first + o, x * f + e, z * f) - n) / e;
            double nz = (perlin(first + o, x * f, z * f + e) - n) / e;
            dx += amp * nx * f;
            dz += amp * nz * f;
            tot += amp * n / (1 + strength * (dx * dx + dz * dz));
            norm += amp;
            amp *= 0.5;
            f *= 2;
        }
        return tot / norm;
    }

    public double ridged(double x, double z, int octaves, int first) {
        double tot = 0, amp = 1, f = 1, norm = 0, w = 1;
        for (int o = 0; o < octaves; o++) {
            double n = 1 - Math.abs(perlin(first + o, x * f, z * f));
            n = n * n * w;
            w = Math.min(1, Math.max(0, n * 2));
            tot += amp * n;
            norm += amp;
            amp *= 0.5;
            f *= 2;
        }
        return tot / norm;
    }

    /** Stable random in [0, 1) for a grid cell and a slot, used for point features (craters, spires, islands). */
    public double cellRandom(int cx, int cz, int slot) {
        long h = seed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xC2B2AE3D27D4EB4FL) ^ (slot * 0x165667B19E3779F9L);
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        h *= 0xC4CEB9FE1A85EC53L;
        h ^= h >>> 33;
        return (h >>> 11) * 0x1.0p-53;
    }
}
