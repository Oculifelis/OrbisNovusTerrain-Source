package com.orbisnovus.terrain.core;

import java.util.Arrays;

/**
 * One tile: 512 x 512 blocks plus a 64-block margin, as a grid of 4-block cells (160 x 160), eroded on its own.
 * Neighbouring tiles overlap by the margins; {@link Engine} cross-fades them so the borders don't show. Built from
 * the seed and preset alone, so a tile is the same whichever order or thread builds it.
 *
 * <p>Erosion is worldforge/terrain.py's erode() (priority-flood fill, D8 flow, stream-power incision, thermal
 * slumping) on the coarser cells; worldforge/tiles.py is its line-for-line twin for the parity test.
 */
public final class Tile {
    public static final int SIZE = 512, CELL = 4, CORE = SIZE / CELL, MARGIN = 16, GRID = CORE + 2 * MARGIN;
    private static final int[][] D8 = {{-1, -1}, {-1, 0}, {-1, 1}, {0, -1}, {0, 1}, {1, -1}, {1, 0}, {1, 1}};
    private static final boolean[] DIAG = {true, false, true, false, false, true, false, true};
    public final long tx, tz;
    /** heights (block y) per cell, [row z][col x] flattened; lake water level per cell or NaN */
    public final float[] h, lake;

    Tile(long tx, long tz, float[] h, float[] lake) {
        this.tx = tx;
        this.tz = tz;
        this.h = h;
        this.lake = lake;
    }

    /** Block x of cell column j (and likewise z of row i). */
    public static double cellX(long tx, int j) {
        return tx * SIZE + (double) (j - MARGIN) * CELL;
    }

    public static Tile build(PyNoise n, Preset p, int sea, long tx, long tz) {
        double[] h = new double[GRID * GRID];
        for (int i = 0; i < GRID; i++) {
            double z = cellX(tz, i);
            for (int j = 0; j < GRID; j++) h[i * GRID + j] = Shape.base(n, p, cellX(tx, j), z);
        }
        int seaLevel = p.dry() ? Integer.MIN_VALUE / 2 : sea;
        if (p.erosion() > 0) h = erode(h, GRID, GRID, seaLevel, p.erosion(), p.k(), p.talus() * CELL);
        float[] hf = new float[h.length], lake = new float[h.length];
        Arrays.fill(lake, Float.NaN);
        if (!p.dry()) {
            double[] filled = priorityFill(h, GRID, GRID, sea, 0.0);
            for (int k = 0; k < h.length; k++) {
                if (filled[k] - h[k] > 1.5) lake[k] = (float) (Math.round(filled[k]) - 1);
            }
            keepInnerLakes(lake);
        }
        for (int k = 0; k < h.length; k++) hf[k] = (float) h[k];
        return new Tile(tx, tz, hf, lake);
    }

    /**
     * Drops every lake that reaches into the cross-faded band round the core (or beyond it): a basin there is seen
     * differently by the neighbouring tile, so its lake would end in a straight edge. A lake is a 4-connected patch.
     */
    static void keepInnerLakes(float[] lake) {
        int lo = MARGIN + Engine.FADE / CELL + 2, hi = MARGIN + CORE - Engine.FADE / CELL - 2;
        boolean[] seen = new boolean[lake.length];
        int[] stack = new int[lake.length], patch = new int[lake.length];
        for (int k0 = 0; k0 < lake.length; k0++) {
            if (seen[k0] || Float.isNaN(lake[k0])) continue;
            int sp = 0, np = 0;
            boolean inner = true;
            stack[sp++] = k0;
            seen[k0] = true;
            while (sp > 0) {
                int k = stack[--sp];
                patch[np++] = k;
                int z = k / GRID, x = k % GRID;
                if (z < lo || z >= hi || x < lo || x >= hi) inner = false;
                int[] nb = {z > 0 ? k - GRID : -1, z < GRID - 1 ? k + GRID : -1, x > 0 ? k - 1 : -1, x < GRID - 1 ? k + 1 : -1};
                for (int q : nb) {
                    if (q >= 0 && !seen[q] && !Float.isNaN(lake[q])) {
                        seen[q] = true;
                        stack[sp++] = q;
                    }
                }
            }
            if (!inner) for (int i = 0; i < np; i++) lake[patch[i]] = Float.NaN;
        }
    }

    // ------------------------------------------------------------------------------------------ erosion

    /** Priority-flood depression filling: afterwards every cell drains to the edge or the sea. */
    static double[] priorityFill(double[] h, int H, int W, double sea, double eps) {
        return priorityFill(h, H, W, sea, eps, null);
    }

    /** As above; {@code order}, if given, receives the cells in the order they were settled (never descending). */
    static double[] priorityFill(double[] h, int H, int W, double sea, double eps, int[] order) {
        double[] f = h.clone();
        int settled = 0;
        boolean[] done = new boolean[H * W];
        Heap heap = new Heap(H * W);
        for (int z = 0; z < H; z++) {
            for (int x = 0; x < W; x++) {
                int k = z * W + x;
                if (z == 0 || x == 0 || z == H - 1 || x == W - 1 || h[k] <= sea) {
                    done[k] = true;
                    heap.push(f[k], k);
                }
            }
        }
        while (heap.size > 0) {
            double v = heap.topKey();
            int k = heap.pop();
            if (order != null) order[settled++] = k;
            int z = k / W, x = k % W;
            for (int[] d : D8) {
                int nz = z + d[0], nx = x + d[1];
                if (nz < 0 || nx < 0 || nz >= H || nx >= W) continue;
                int q = nz * W + nx;
                if (done[q]) continue;
                done[q] = true;
                if (f[q] <= v) f[q] = v + eps;
                heap.push(f[q], q);
            }
        }
        return f;
    }

    /** One pass of stream-power incision and three of thermal slumping, `iters` times (terrain.py erode()). */
    static double[] erode(double[] h, int H, int W, double sea, int iters, double k, double talus) {
        int N = H * W;
        double[] area = new double[N], slope = new double[N], cut = new double[N], moved = new double[N];
        int[] rec = new int[N], order = new int[N];
        for (int it = 0; it < iters; it++) {
            double[] f = priorityFill(h, H, W, sea, 1e-3, order);
            // D8 receivers: the steepest strictly-downhill neighbour
            int[] off = {-W - 1, -W, -W + 1, -1, 1, W - 1, W, W + 1};
            for (int q = 0; q < N; q++) {
                int z = q / W, x = q % W;
                boolean inner = z > 0 && x > 0 && z < H - 1 && x < W - 1;
                double best = 0, fq = f[q];
                int r = -1;
                for (int o = 0; o < 8; o++) {
                    int nb;
                    if (inner) {
                        nb = q + off[o];
                    } else {
                        int nz = z + D8[o][0], nx = x + D8[o][1];
                        if (nz < 0 || nx < 0 || nz >= H || nx >= W) continue;
                        nb = nz * W + nx;
                    }
                    double drop = (fq - f[nb]) / (DIAG[o] ? 1.4142 : 1.0);
                    if (drop > best) {
                        best = drop;
                        r = nb;
                    }
                }
                rec[q] = r;
                slope[q] = best;
                area[q] = 1;
            }
            // the fill settles cells in rising order, so backwards is high to low; a receiver is always strictly
            // lower, so how ties fall makes no difference to the areas
            for (int o = N - 1; o >= 0; o--) {
                int q = order[o];
                if (rec[q] >= 0) area[rec[q]] += area[q];
            }
            for (int q = 0; q < N; q++) {
                double c = Math.min(k * Math.sqrt(area[q]) * slope[q], slope[q] * 0.9);
                if (f[q] <= sea) c *= 0.2;
                h[q] = Math.min(h[q], f[q]) - c;
            }
            for (int t = 0; t < 3; t++) {
                for (int q = 0; q < N; q++) {
                    int z = q / W, x = q % W;
                    boolean inner = z > 0 && x > 0 && z < H - 1 && x < W - 1;
                    double m = 0, hq = h[q];
                    for (int o = 0; o < 8; o++) {
                        int nb;
                        if (inner) {
                            nb = q + off[o];
                        } else {
                            int nz = z + D8[o][0], nx = x + D8[o][1];
                            if (nz < 0 || nx < 0 || nz >= H || nx >= W) continue;
                            nb = nz * W + nx;
                        }
                        double over = hq - h[nb] - talus;
                        if (over > 0) m -= over * 0.12;
                    }
                    moved[q] = m;
                }
                // what leaves a cell lands round it: a 3 x 3 mean of the loss, edges repeated
                for (int q = 0; q < N; q++) {
                    int z = q / W, x = q % W;
                    double s;
                    if (z > 0 && x > 0 && z < H - 1 && x < W - 1) {
                        s = moved[q - W - 1] + moved[q - W] + moved[q - W + 1] + moved[q - 1] + moved[q] + moved[q + 1]
                                + moved[q + W - 1] + moved[q + W] + moved[q + W + 1];
                    } else {
                        s = 0;
                        for (int dz = -1; dz <= 1; dz++) {
                            int zz = Math.min(H - 1, Math.max(0, z + dz));
                            for (int dx = -1; dx <= 1; dx++) s += moved[zz * W + Math.min(W - 1, Math.max(0, x + dx))];
                        }
                    }
                    cut[q] = h[q] + moved[q] - s / 9;
                }
                System.arraycopy(cut, 0, h, 0, N);
            }
        }
        return h;
    }

    /** A binary min-heap of (key, index), ties broken by index, like Python's heapq on (value, z, x) tuples. */
    static final class Heap {
        double[] key;
        int[] idx;
        int size;

        Heap(int cap) {
            key = new double[cap];
            idx = new int[cap];
        }

        boolean less(int a, int b) {
            return key[a] < key[b] || key[a] == key[b] && idx[a] < idx[b];
        }

        void swap(int a, int b) {
            double t = key[a];
            key[a] = key[b];
            key[b] = t;
            int u = idx[a];
            idx[a] = idx[b];
            idx[b] = u;
        }

        void push(double k, int i) {
            if (size == key.length) {
                key = Arrays.copyOf(key, size * 2);
                idx = Arrays.copyOf(idx, size * 2);
            }
            key[size] = k;
            idx[size] = i;
            int c = size++;
            while (c > 0) {
                int pnt = (c - 1) / 2;
                if (!less(c, pnt)) break;
                swap(c, pnt);
                c = pnt;
            }
        }

        double topKey() {
            return key[0];
        }

        int pop() {
            int out = idx[0];
            size--;
            key[0] = key[size];
            idx[0] = idx[size];
            int c = 0;
            while (true) {
                int l = 2 * c + 1, r = l + 1, m = c;
                if (l < size && less(l, m)) m = l;
                if (r < size && less(r, m)) m = r;
                if (m == c) break;
                swap(c, m);
                c = m;
            }
            return out;
        }
    }
}
