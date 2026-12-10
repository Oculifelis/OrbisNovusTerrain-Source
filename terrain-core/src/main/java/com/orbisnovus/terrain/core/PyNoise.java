package com.orbisnovus.terrain.core;

/**
 * Twelve 2D gradient-noise layers with fBm and ridged sums, the twin of worldforge/terrain.py's {@code Noise}: same
 * generator, same draws in the same order, same arithmetic, so a seed gives the Python values (to the last bits of
 * cos/sin, which numpy and Java may round differently).
 */
public final class PyNoise {
    public static final int LAYERS = 12;
    private final int[][] perm = new int[LAYERS][512];
    private final double[][] gx = new double[LAYERS][256];
    private final double[][] gz = new double[LAYERS][256];
    private final double[] offX = new double[LAYERS];
    private final double[] offZ = new double[LAYERS];
    public final long seed;

    public PyNoise(long seed) {
        this.seed = seed;
        Pcg64 r = new Pcg64(seed);
        for (int l = 0; l < LAYERS; l++) {
            int[] p = new int[256];
            for (int i = 0; i < 256; i++) p[i] = i;
            r.shuffle(p);
            for (int i = 0; i < 512; i++) perm[l][i] = p[i & 255];
            for (int i = 0; i < 256; i++) {
                double a = r.nextDouble() * 2 * Math.PI;
                gx[l][i] = Math.cos(a);
                gz[l][i] = Math.sin(a);
            }
            offX[l] = r.nextDouble() * 256;
            offZ[l] = r.nextDouble() * 256;
        }
    }

    /** Layer {@code layer} at (x, z), roughly in [-1, 1]. Python: {@code self.layers[layer](x, z)}. */
    public double layer(int layer, double x, double z) {
        int l = Math.floorMod(layer, LAYERS);
        x = x + offX[l];
        z = z + offZ[l];
        double fx = Math.floor(x), fz = Math.floor(z);
        double xf = x - fx, zf = z - fz;
        int xi = (int) ((long) fx & 255), zi = (int) ((long) fz & 255);
        int[] p = perm[l];
        double u = xf * xf * xf * (xf * (xf * 6 - 15) + 10);
        double v = zf * zf * zf * (zf * (zf * 6 - 15) + 10);
        int x1 = (xi + 1) & 255, z1 = (zi + 1) & 255;
        double n00 = dot(l, p[p[xi] + zi] & 255, xf, zf);
        double n10 = dot(l, p[p[x1] + zi] & 255, xf - 1, zf);
        double n01 = dot(l, p[p[xi] + z1] & 255, xf, zf - 1);
        double n11 = dot(l, p[p[x1] + z1] & 255, xf - 1, zf - 1);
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
            tot = tot + amp * layer((first + o) % LAYERS, x * f, z * f);
            norm += amp;
            amp *= 0.5;
            f *= 2.0;
        }
        return tot / norm;
    }

    public double ridged(double x, double z, int octaves, int first) {
        double tot = 0, amp = 1, f = 1, norm = 0, w = 1;
        for (int o = 0; o < octaves; o++) {
            double n = 1.0 - Math.abs(layer((first + o) % LAYERS, x * f, z * f));
            n = n * n * w;
            w = Math.min(1, Math.max(0, n * 2.0));
            tot = tot + amp * n;
            norm += amp;
            amp *= 0.5;
            f *= 2.0;
        }
        return tot / norm;
    }

    /** A hash of (cx, cz, salt) with this noise's seed in [0, 1); the same in worldforge/tiles.py. */
    public double cell(long cx, long cz, int salt) {
        return Hash.unit(seed, cx, cz, salt);
    }
}
