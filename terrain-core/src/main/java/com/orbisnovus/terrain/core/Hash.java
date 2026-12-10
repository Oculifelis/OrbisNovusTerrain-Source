package com.orbisnovus.terrain.core;

/** Stateless per-cell randomness: splitmix64 over (seed, x, z, salt). worldforge/tiles.py has the same function. */
public final class Hash {
    private Hash() {
    }

    public static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static long of(long seed, long x, long z, int salt) {
        long h = mix(seed + 0x9E3779B97F4A7C15L);
        h = mix(h ^ (x * 0x9E3779B97F4A7C15L));
        h = mix(h ^ (z * 0xC2B2AE3D27D4EB4FL));
        return mix(h ^ (salt * 0x165667B19E3779F9L));
    }

    /** [0, 1) */
    public static double unit(long seed, long x, long z, int salt) {
        return (of(seed, x, z, salt) >>> 11) * (1.0 / 9007199254740992.0);
    }
}
