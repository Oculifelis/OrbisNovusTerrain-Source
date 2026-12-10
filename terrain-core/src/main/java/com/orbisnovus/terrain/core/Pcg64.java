package com.orbisnovus.terrain.core;

/**
 * numpy's default random generator, bit for bit: {@code np.random.default_rng(seed)} is PCG64 (XSL-RR 128/64) seeded
 * through a SeedSequence. worldforge/terrain.py builds its noise from it, so the Java core does too and the two make
 * the same noise for the same seed.
 */
public final class Pcg64 {
    private static final long MUL_HI = 0x2360ED051FC65DA4L, MUL_LO = 0x4385DF649FCCF645L;
    private long hi, lo, incHi, incLo;
    private boolean hasHalf;
    private int half;

    /** {@code np.random.default_rng(seed)} for a non-negative seed. */
    public Pcg64(long seed) {
        long[] s = seedSequence(seed);
        // pcg_setseq_128_srandom_r(initstate = s0:s1, initseq = s2:s3)
        incHi = (s[2] << 1) | (s[3] >>> 63);
        incLo = (s[3] << 1) | 1L;
        hi = 0;
        lo = 0;
        step();
        long nlo = lo + s[1];
        hi = hi + s[0] + (Long.compareUnsigned(nlo, lo) < 0 ? 1 : 0);
        lo = nlo;
        step();
    }

    private void step() {
        long mlo = lo * MUL_LO;
        long mhi = unsignedMultiplyHigh(lo, MUL_LO) + hi * MUL_LO + lo * MUL_HI;
        long nlo = mlo + incLo;
        hi = mhi + incHi + (Long.compareUnsigned(nlo, mlo) < 0 ? 1 : 0);
        lo = nlo;
    }

    /** High word of an unsigned product, expressed with the Java 17 signed intrinsic and its carries. */
    private static long unsignedMultiplyHigh(long x, long y) {
        return Math.multiplyHigh(x, y) + ((x >> 63) & y) + ((y >> 63) & x);
    }

    public long nextLong() {
        step();
        return Long.rotateRight(hi ^ lo, (int) (hi >>> 58));
    }

    /** numpy's next_uint32: the two halves of one 64-bit draw, low half first. */
    public int nextInt32() {
        if (hasHalf) {
            hasHalf = false;
            return half;
        }
        long n = nextLong();
        hasHalf = true;
        half = (int) (n >>> 32);
        return (int) n;
    }

    /** {@code rng.random()}: [0, 1). */
    public double nextDouble() {
        return (nextLong() >>> 11) * (1.0 / 9007199254740992.0);
    }

    /** numpy's random_interval(max): uniform in [0, max] by masked rejection. */
    public long interval(long max) {
        if (max == 0) return 0;
        long mask = max;
        mask |= mask >>> 1;
        mask |= mask >>> 2;
        mask |= mask >>> 4;
        mask |= mask >>> 8;
        mask |= mask >>> 16;
        mask |= mask >>> 32;
        long v;
        if (Long.compareUnsigned(max, 0xFFFFFFFFL) <= 0) {
            do {
                v = (nextInt32() & 0xFFFFFFFFL) & mask;
            } while (v > max);
        } else {
            do {
                v = nextLong() & mask;
            } while (Long.compareUnsigned(v, max) > 0);
        }
        return v;
    }

    /** {@code rng.shuffle(a)} for a 1-D array. */
    public void shuffle(int[] a) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = (int) interval(i);
            int t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
    }

    // ------------------------------------------------------------------------------------------ SeedSequence

    private static final int INIT_A = 0x43b0d7e5, MULT_A = 0x931e8875, INIT_B = 0x8b51f9dd, MULT_B = 0x58f38ded;
    private static final int MIX_L = 0xca01f9dd, MIX_R = 0x4973f715;

    /** SeedSequence(seed).generate_state(4, uint64). */
    static long[] seedSequence(long seed) {
        int[] entropy = seed >>> 32 == 0 ? new int[]{(int) seed} : new int[]{(int) seed, (int) (seed >>> 32)};
        int[] pool = new int[4];
        int[] hc = {INIT_A};
        for (int i = 0; i < 4; i++) pool[i] = hashmix(i < entropy.length ? entropy[i] : 0, hc);
        for (int s = 0; s < 4; s++) {
            for (int d = 0; d < 4; d++) {
                if (s != d) pool[d] = mix(pool[d], hashmix(pool[s], hc));
            }
        }
        for (int s = 4; s < entropy.length; s++) {
            for (int d = 0; d < 4; d++) pool[d] = mix(pool[d], hashmix(entropy[s], hc));
        }
        int h = INIT_B;
        int[] w = new int[8];
        for (int i = 0; i < 8; i++) {
            int v = pool[i % 4];
            v ^= h;
            h *= MULT_B;
            v *= h;
            v ^= v >>> 16;
            w[i] = v;
        }
        long[] out = new long[4];
        for (int i = 0; i < 4; i++) out[i] = (w[2 * i] & 0xFFFFFFFFL) | ((long) w[2 * i + 1] << 32);
        return out;
    }

    private static int hashmix(int v, int[] hc) {
        v ^= hc[0];
        hc[0] *= MULT_A;
        v *= hc[0];
        v ^= v >>> 16;
        return v;
    }

    private static int mix(int x, int y) {
        int r = MIX_L * x - MIX_R * y;
        r ^= r >>> 16;
        return r;
    }
}
