package com.orbisnovus.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * The Customize screen's ruin density: an old civilization showing through the ground after the biomes are
 * decorated. Broken roads run along a network of straight-ish lines (borders of 320-block cells); in between lie
 * the stumps of buildings: sunken foundations, walls worn down to a few blocks, pillars. They sink into whatever
 * ground is there, under shallow water too, and take sandstone on sand. Everything stays inside the chunk being
 * decorated and is made from the chunk position and world seed alone, so it lines up across chunks.
 */
public final class Ruins {
    private static final int ROAD_CELL = 320;
    private static final Block[] BRICKS = {Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS,
            Blocks.COBBLESTONE, Blocks.MOSSY_COBBLESTONE, Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS};
    private static final Block[] SANDSTONE = {Blocks.CUT_SANDSTONE, Blocks.SMOOTH_SANDSTONE, Blocks.SANDSTONE,
            Blocks.CHISELED_SANDSTONE, Blocks.CUT_SANDSTONE};
    private static final Block[] RED_SANDSTONE = {Blocks.CUT_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE,
            Blocks.RED_SANDSTONE, Blocks.CUT_RED_SANDSTONE};
    private static final Block[] ROAD = {Blocks.COBBLESTONE, Blocks.GRAVEL, Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS,
            Blocks.MOSSY_COBBLESTONE, Blocks.COBBLESTONE, Blocks.ANDESITE};

    private Ruins() {
    }

    public static void place(WorldGenLevel level, ChunkAccess chunk, double density) {
        if (density <= 0) return;
        long seed = level.getSeed();
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        roads(level, seed, x0, z0, density);
        long h = TerrainRules.hash(x0 >> 4, 7, z0 >> 4, seed ^ 0x7255154EL);
        if (unit(h) >= density * 0.22) return;
        switch ((int) Math.floorMod(h >>> 40, 3L)) {
            case 0 -> foundation(level, seed, x0, z0, h);
            case 1 -> wall(level, seed, x0, z0, h);
            default -> pillars(level, seed, x0, z0, h);
        }
    }

    private static double unit(long h) {
        return (h >>> 11) * 0x1.0p-53;
    }

    /** The ground's top block at a column: {y, under water 0/1}, or null where the ground is too rough or missing. */
    private static int[] ground(WorldGenLevel level, int x, int z) {
        int g = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        if (g <= level.getMinBuildHeight() + 4 || top - g > 6) return null;   // deep water: not "sunken", just lost
        return new int[]{g, top > g ? 1 : 0};
    }

    private static Block[] palette(WorldGenLevel level, BlockPos at) {
        BlockState s = level.getBlockState(at);
        if (s.is(Blocks.SAND) || s.is(Blocks.SANDSTONE)) return SANDSTONE;
        if (s.is(Blocks.RED_SAND) || s.is(Blocks.RED_SANDSTONE)) return RED_SANDSTONE;
        return BRICKS;
    }

    private static void put(WorldGenLevel level, BlockPos.MutableBlockPos pos, Block[] pal, long h) {
        if (level.getBlockState(pos).is(Blocks.BEDROCK)) return;
        level.setBlock(pos, pal[(int) Math.floorMod(h >>> 33, (long) pal.length)].defaultBlockState(), 2);
    }

    /** Roads: 3 wide along the borders of the road cells, where that border's road was built, with gaps. */
    private static void roads(WorldGenLevel level, long seed, int x0, int z0, double density) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int x = x0 + dx, z = z0 + dz;
                long edge = edgeAt(seed, x, z);
                if (edge == 0 || unit(TerrainRules.hash((int) edge, 3, (int) (edge >>> 32), seed)) >= 0.25 + 0.55 * density) continue;
                long b = TerrainRules.hash(x, 5, z, seed);
                // broken: patches of road gone, wider where there is less of it
                double patch = unit(TerrainRules.hash(x >> 3, 6, z >> 3, seed));
                if (patch < 0.45 - 0.3 * density || unit(b) < 0.15) continue;
                int[] g = ground(level, x, z);
                if (g == null) continue;
                pos.set(x, g[0], z);
                put(level, pos, ROAD, b);
            }
        }
    }

    /** Which road-cell border a column lies on (an id for that border, never 0), or 0 when it is on none. */
    private static long edgeAt(long seed, int x, int z) {
        int gx = Math.floorDiv(x, ROAD_CELL), gz = Math.floorDiv(z, ROAD_CELL);
        double d1 = Double.MAX_VALUE, d2 = Double.MAX_VALUE, ax = 0, az = 0, bx = 0, bz = 0;
        long c1 = 0, c2 = 0;
        for (int cz = gz - 1; cz <= gz + 1; cz++) {
            for (int cx = gx - 1; cx <= gx + 1; cx++) {
                long h = TerrainRules.hash(cx, 1, cz, seed ^ 0x0AD5L);
                double px = (cx + 0.2 + 0.6 * unit(h)) * ROAD_CELL, pz = (cz + 0.2 + 0.6 * unit(h * 31 + 7)) * ROAD_CELL;
                double d = (px - x) * (px - x) + (pz - z) * (pz - z);
                long id = (long) cx << 32 ^ (cz & 0xFFFFFFFFL);
                if (d < d1) {
                    d2 = d1; bx = ax; bz = az; c2 = c1;
                    d1 = d; ax = px; az = pz; c1 = id;
                } else if (d < d2) {
                    d2 = d; bx = px; bz = pz; c2 = id;
                }
            }
        }
        double vx = bx - ax, vz = bz - az, len = Math.hypot(vx, vz);
        double off = (((ax + bx) / 2 - x) * vx + ((az + bz) / 2 - z) * vz) / len;
        if (Math.abs(off) > 1.5) return 0;
        long id = Math.min(c1, c2) * 0x9E3779B97F4A7C15L ^ Math.max(c1, c2);
        return id == 0 ? 1 : id;
    }

    /** A building's outline sunk into the ground: a ring of wall one or two blocks high, a cracked floor inside. */
    private static void foundation(WorldGenLevel level, long seed, int x0, int z0, long h) {
        int w = 5 + (int) Math.floorMod(h >>> 8, 7L), l = 5 + (int) Math.floorMod(h >>> 14, 7L);
        int ox = x0 + (int) Math.floorMod(h >>> 20, (long) (16 - w + 1)), oz = z0 + (int) Math.floorMod(h >>> 26, (long) (16 - l + 1));
        int[] c = ground(level, ox + w / 2, oz + l / 2);
        if (c == null) return;
        int base = c[0];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Block[] pal = palette(level, pos.set(ox + w / 2, base, oz + l / 2));
        for (int i = 0; i < w; i++) {
            for (int j = 0; j < l; j++) {
                int x = ox + i, z = oz + j;
                int[] g = ground(level, x, z);
                if (g == null || Math.abs(g[0] - base) > 3) continue;
                long b = TerrainRules.hash(x, base, z, seed ^ 0xF0DL);
                boolean rim = i == 0 || j == 0 || i == w - 1 || j == l - 1;
                if (rim) {
                    if (unit(b) < 0.25) continue;   // fallen
                    pos.set(x, base, z);
                    put(level, pos, pal, b);
                    int up = unit(b * 7) < 0.4 ? 2 : 1;
                    for (int k = 1; k <= up; k++) {
                        pos.set(x, base + k, z);
                        if (level.getBlockState(pos).isAir() || !level.getFluidState(pos).isEmpty()) put(level, pos, pal, b * (k + 3));
                    }
                } else if (unit(b) < 0.45) {
                    pos.set(x, base, z);
                    put(level, pos, unit(b * 5) < 0.5 ? new Block[]{Blocks.GRAVEL, Blocks.COARSE_DIRT} : pal, b);
                }
            }
        }
    }

    /** A wall worn down from the middle out, buried a block deep. */
    private static void wall(WorldGenLevel level, long seed, int x0, int z0, long h) {
        boolean alongX = (h & 1) == 0;
        int len = 5 + (int) Math.floorMod(h >>> 8, 10L);
        int a = (int) Math.floorMod(h >>> 14, (long) (16 - len + 1)), across = (int) Math.floorMod(h >>> 20, 16L);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Block[] pal = null;
        for (int i = 0; i < len; i++) {
            int x = x0 + (alongX ? a + i : across), z = z0 + (alongX ? across : a + i);
            int[] g = ground(level, x, z);
            if (g == null) continue;
            if (pal == null) pal = palette(level, pos.set(x, g[0], z));
            long b = TerrainRules.hash(x, 11, z, seed ^ 0x3A11L);
            double mid = 1 - Math.abs((i + 0.5) / len - 0.5) * 2;
            int tall = (int) Math.round(4 * mid * (0.5 + 0.5 * unit(b)));
            for (int k = 0; k <= tall; k++) {
                pos.set(x, g[0] + k, z);
                if (k == 0 || level.getBlockState(pos).isAir() || !level.getFluidState(pos).isEmpty()) put(level, pos, pal, b * (k + 1));
            }
        }
    }

    /** Two to four pillar stumps in a row. */
    private static void pillars(WorldGenLevel level, long seed, int x0, int z0, long h) {
        int n = 2 + (int) Math.floorMod(h >>> 8, 3L);
        boolean alongX = (h & 2) == 0;
        int a = 1 + (int) Math.floorMod(h >>> 12, 4L), across = 2 + (int) Math.floorMod(h >>> 18, 12L);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            int along = a + i * 4;
            if (along > 15) break;
            int x = x0 + (alongX ? along : across), z = z0 + (alongX ? across : along);
            int[] g = ground(level, x, z);
            if (g == null) continue;
            Block[] pal = palette(level, pos.set(x, g[0], z));
            long b = TerrainRules.hash(x, 13, z, seed ^ 0x9111L);
            int tall = 1 + (int) Math.floorMod(b >>> 20, 5L);
            for (int k = 0; k <= tall; k++) {
                pos.set(x, g[0] + k, z);
                if (k == 0 || level.getBlockState(pos).isAir() || !level.getFluidState(pos).isEmpty()) put(level, pos, pal, b * (k + 1));
            }
        }
    }
}
