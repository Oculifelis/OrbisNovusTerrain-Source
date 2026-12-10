package com.orbisnovus.terrain.core;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * River networks laid out from the seed, not simulated, so a river crosses tiles without needing them.
 *
 * <p>Nodes sit on a jittered grid ({@link #SPACING} blocks) and are routed by a priority flood over the preset's
 * un-eroded base height: from the sea and the window's rim inwards, each node drains to the node the flood reached
 * it from, so a hollow becomes a lake the river passes through and every river reaches an outlet. A node's
 * river size is the number of nodes upstream of it, counted inside its region (32 x 32 nodes) plus a margin of 16
 * nodes round it, so the count only misses catchments over a thousand blocks away. A node with at least
 * {@code minAcc} upstream is a river from it to the node it flows to. The water level along a river never rises
 * downstream (the flood's fill level). Channels meander: the column is warped by noise before the distance test.
 */
public final class Rivers {
    public static final int SPACING = 80, REGION = 32, MARGIN = 24, W = REGION + 2 * MARGIN;
    private final PyNoise n;
    private final Preset p;
    private final int sea;
    final int minAcc;
    private final ConcurrentHashMap<Long, CompletableFuture<Net>> nets = new ConcurrentHashMap<>();

    /** One region's nodes, [row][col] over the region plus margin. */
    record Net(long rx, long rz, double[] x, double[] z, double[] level, int[] down, int[] acc) {
    }

    public Rivers(PyNoise n, Preset p, int sea) {
        this.n = n;
        this.p = p;
        this.sea = sea;
        this.minAcc = Math.max(4, (int) Math.round(0.064 / Math.max(0.004, p.river())));
    }

    double nodeX(long gx, long gz) {
        return (gx + 0.15 + 0.7 * n.cell(gx, gz, 101)) * SPACING;
    }

    double nodeZ(long gx, long gz) {
        return (gz + 0.15 + 0.7 * n.cell(gx, gz, 102)) * SPACING;
    }

    Net net(long rx, long rz) {
        long key = rx * 0x1F1F1F1FL ^ rz;
        CompletableFuture<Net> f = nets.get(key);
        if (f == null) {
            CompletableFuture<Net> mine = new CompletableFuture<>();
            f = nets.putIfAbsent(key, mine);
            if (f == null) {
                try {
                    mine.complete(build(rx, rz));
                } catch (Throwable t) {
                    nets.remove(key);
                    mine.completeExceptionally(t);
                }
                f = mine;
            }
        }
        if (nets.size() > 64) nets.keySet().removeIf(k -> k != key && Math.random() < 0.5);
        return f.join();
    }

    private Net build(long rx, long rz) {
        int N = W * W;
        double[] x = new double[N], z = new double[N], h = new double[N], level = new double[N];
        int[] down = new int[N], acc = new int[N];
        long gx0 = rx * REGION - MARGIN, gz0 = rz * REGION - MARGIN;
        for (int i = 0; i < W; i++) {
            for (int j = 0; j < W; j++) {
                int q = i * W + j;
                x[q] = nodeX(gx0 + j, gz0 + i);
                z[q] = nodeZ(gx0 + j, gz0 + i);
                h[q] = Shape.base(n, p, x[q], z[q]);
            }
        }
        // priority-flood routing: from the outlets (the sea and the window's rim) inwards, each node drains to the
        // node it was reached from, so hollows fill into lakes the river runs through instead of ending in them
        Tile.Heap heap = new Tile.Heap(N);
        boolean[] done = new boolean[N];
        int[] order = new int[N];
        for (int q = 0; q < N; q++) {
            int i = q / W, j = q % W;
            down[q] = -1;
            acc[q] = 1;
            if (i == 0 || j == 0 || i == W - 1 || j == W - 1 || h[q] <= sea) {
                done[q] = true;
                level[q] = h[q];
                heap.push(h[q], q);
            }
        }
        int settled = 0;
        while (heap.size > 0) {
            double v = heap.topKey();
            int q = heap.pop();
            order[settled++] = q;
            int i = q / W, j = q % W;
            for (int di = -1; di <= 1; di++) {
                for (int dj = -1; dj <= 1; dj++) {
                    int a = i + di, b = j + dj;
                    if ((di | dj) == 0 || a < 0 || b < 0 || a >= W || b >= W || done[a * W + b]) continue;
                    int r = a * W + b;
                    done[r] = true;
                    down[r] = q;
                    level[r] = Math.max(h[r], v + 0.01);
                    heap.push(level[r], r);
                }
            }
        }
        // each node then drains to its steepest neighbour on the filled surface: that surface is the same whichever
        // window works it out (only far-reaching basins differ), so a river crossing into the next region keeps
        // its course there; the fill's own routing only decided which way the hollows spill
        for (int q = 0; q < N; q++) {
            int i = q / W, j = q % W, best = -1;
            double drop = 0;
            for (int di = -1; di <= 1; di++) {
                for (int dj = -1; dj <= 1; dj++) {
                    int a = i + di, b = j + dj;
                    if ((di | dj) == 0 || a < 0 || b < 0 || a >= W || b >= W) continue;
                    double d = (level[q] - level[a * W + b]) / (di != 0 && dj != 0 ? 1.4142 : 1.0);
                    if (d > drop) {
                        drop = d;
                        best = a * W + b;
                    }
                }
            }
            down[q] = h[q] <= sea ? -1 : best;
        }
        for (int o = N - 1; o >= 0; o--) {
            int q = order[o];
            if (down[q] >= 0) acc[down[q]] += acc[q];
        }
        return new Net(rx, rz, x, z, level, down, acc);
    }

    /** What a column knows about the rivers near it. */
    public record Near(double dist, double width, double depth, double level) {
        public static final Near NONE = new Near(Double.MAX_VALUE, 0, 0, 0);
    }

    public double width(int acc) {
        return Math.min(14, 2.5 + 1.1 * Math.sqrt(acc - minAcc + 1));
    }

    /** Whether every region {@link #near} would read at this column is built already (so it costs no build). */
    public boolean ready(double x, double z) {
        double mx = x + 14 * n.fbm(x / 60.0, z / 60.0, 2, 4), mz = z + 14 * n.fbm(x / 60.0 + 7.1, z / 60.0, 2, 4);
        long gx = (long) Math.floor(mx / SPACING), gz = (long) Math.floor(mz / SPACING);
        for (long a : new long[]{gz - 2, gz + 2}) {
            for (long b : new long[]{gx - 2, gx + 2}) {
                long rx = Math.floorDiv(b, REGION), rz = Math.floorDiv(a, REGION);
                CompletableFuture<Net> f = nets.get(rx * 0x1F1F1F1FL ^ rz);
                if (f == null || !f.isDone()) return false;
            }
        }
        return true;
    }

    /** The river whose bank or channel (d / width) reaches furthest into this column, or NONE. */
    public Near near(double x, double z) {
        double mx = x + 14 * n.fbm(x / 60.0, z / 60.0, 2, 4), mz = z + 14 * n.fbm(x / 60.0 + 7.1, z / 60.0, 2, 4);
        x = mx;
        z = mz;
        long gx = (long) Math.floor(x / SPACING), gz = (long) Math.floor(z / SPACING);
        Near best = Near.NONE;
        double bestRel = 3;
        for (long a = gz - 2; a <= gz + 2; a++) {
            for (long b = gx - 2; b <= gx + 2; b++) {
                long rx = Math.floorDiv(b, REGION), rz = Math.floorDiv(a, REGION);
                Net net = net(rx, rz);
                int q = (int) ((a - (rz * REGION - MARGIN)) * W + (b - (rx * REGION - MARGIN)));
                int d = net.down[q];
                if (d < 0 || net.acc[q] < minAcc) continue;
                double ax = net.x[q], az = net.z[q], bx = net.x[d], bz = net.z[d];
                double vx = bx - ax, vz = bz - az, len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * vx + (z - az) * vz) / len2));
                double px = ax + vx * t - x, pz = az + vz * t - z;
                double dist = Math.sqrt(px * px + pz * pz);
                double w = width(net.acc[q]);
                if (dist / w < bestRel) {
                    bestRel = dist / w;
                    double lv = net.level[q] + (net.level[d] - net.level[q]) * t;
                    best = new Near(dist, w, Math.min(6, 1.5 + 0.45 * Math.sqrt(net.acc[q])), Math.max(sea, lv));
                }
            }
        }
        return best;
    }
}
