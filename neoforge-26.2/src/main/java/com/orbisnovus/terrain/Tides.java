package com.orbisnovus.terrain;

import com.mojang.logging.LogUtils;
import com.orbisnovus.terrain.core.TerrainSource;
import java.util.Map;
import java.util.WeakHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Tidal Continents' tide: over one cycle ({@link #CYCLE} ticks, an in-game hour) the water on the tide flats rises
 * from the sea up to the engine's tide band (sea + tide) and falls back. Only loaded chunks near players are touched,
 * a few per tick ({@link #CHUNKS_PER_TICK}), each once per change of level (a chunk remembers the level it was last
 * set to). The water placed is still water on flat ground: it floods air over the flats and drains again, and never
 * goes below the sea or above the band, so nothing else in the world is changed.
 *
 * <p>Cost: one heightmap read per column of a chunk being redone and a block set where the level changed; the tide
 * changes level {@code 2 * tide} times a cycle, so most ticks only look up whether anything is due. The time spent is
 * measured; {@code -Dorbisnovus.tide.test=true} logs it (and takes chunks round {@code orbisnovus.tide.center}, block
 * x,z, as well as players'); {@code -Dorbisnovus.tide.cycle} shortens the cycle for tests.
 */
public final class Tides {
    static final int CYCLE = Integer.getInteger("orbisnovus.tide.cycle", 72000);
    static final boolean TEST = Boolean.getBoolean("orbisnovus.tide.test");
    static final int RADIUS = 6, CHUNKS_PER_TICK = 2;
    private static final BlockState WATER = Blocks.WATER.defaultBlockState(), AIR = Blocks.AIR.defaultBlockState();
    private static final Map<ServerLevel, State> STATES = new WeakHashMap<>();

    private static final class State {
        final Long2IntOpenHashMap applied = new Long2IntOpenHashMap();
        long[] queue = new long[0];
        int cursor;
        long nanos, maxNanos, ticks, redone, changed;
    }

    private Tides() {
    }

    /** The tide over the sea at a game time: 0 (low) .. amplitude (high). */
    static int level(long time, int amplitude) {
        return (int) Math.round(amplitude * (1 - Math.cos(2 * Math.PI * Math.floorMod(time, (long) CYCLE) / CYCLE)) / 2);
    }

    public static void tick(ServerLevel level) {
        if (!(level.getChunkSource().getGenerator() instanceof EngineChunkGenerator gen)) return;
        TerrainSource src = EngineChunkGenerator.sourceFor(level.getChunkSource().randomState());
        if (src == null || src.maxTide() <= 0) return;
        long t0 = System.nanoTime();
        State st = STATES.computeIfAbsent(level, k -> new State());
        st.applied.defaultReturnValue(-1);
        int amp = src.maxTide(), sea = gen.getSeaLevel(), tide = level(level.getGameTime(), amp);
        if (level.getGameTime() % 100 == 0 || st.queue.length == 0) st.queue = around(level);
        int done = 0;
        for (int looked = 0; done < CHUNKS_PER_TICK && looked < st.queue.length; looked++) {
            if (st.cursor >= st.queue.length) st.cursor = 0;
            long key = st.queue[st.cursor++];
            if (st.applied.get(key) == tide) continue;
            int cx = (int) (key >> 32), cz = (int) key;
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) continue;
            st.changed += redo(level, chunk, src, sea, amp, tide);
            st.applied.put(key, tide);
            done++;
        }
        if (st.applied.size() > 4096) st.applied.clear();   // far chunks long unloaded: redone when next near
        long dt = System.nanoTime() - t0;
        st.nanos += dt;
        st.maxNanos = Math.max(st.maxNanos, dt);
        st.ticks++;
        st.redone += done;
        if (st.ticks % (TEST ? 200 : 12000) == 0) {
            String msg = String.format("Orbis Novus tides: tide +%d of %d, %d chunks redone, %d blocks changed, mean %.1f us/tick, max %.1f us",
                    tide, amp, st.redone, st.changed, st.nanos / 1e3 / st.ticks, st.maxNanos / 1e3);
            if (TEST) LogUtils.getLogger().info(msg);
            else LogUtils.getLogger().debug(msg);
        }
    }

    /** The chunks within {@link #RADIUS} of every player (and, testing, of the test centre). */
    private static long[] around(ServerLevel level) {
        LongArrayList out = new LongArrayList();
        java.util.List<int[]> centres = new java.util.ArrayList<>();
        for (ServerPlayer p : level.players()) centres.add(new int[]{p.getBlockX() >> 4, p.getBlockZ() >> 4});
        if (TEST) {
            String[] c = System.getProperty("orbisnovus.tide.center", "0,0").split(",");
            centres.add(new int[]{Integer.parseInt(c[0].trim()) >> 4, Integer.parseInt(c[1].trim()) >> 4});
        }
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int[] c : centres) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                    long key = (long) (c[0] + dx) << 32 | (c[1] + dz) & 0xFFFFFFFFL;
                    if (seen.add(key)) out.add(key);
                }
            }
        }
        return out.toLongArray();
    }

    /** Sets one chunk's flats to the tide: water up to sea + tide over ground in the band, air above. */
    private static int redo(ServerLevel level, LevelChunk chunk, TerrainSource src, int sea, int amp, int tide) {
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ(), changed = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int ground = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, dx, dz);
                if (ground >= sea + amp || ground < sea - 1) continue;
                int x = x0 + dx, z = z0 + dz;
                if (src.tide(x, z) <= 0) continue;
                for (int y = Math.max(ground + 1, sea); y < sea + amp; y++) {
                    pos.set(x, y, z);
                    BlockState s = chunk.getBlockState(pos);
                    boolean wet = y < sea + tide;
                    if (wet && s.isAir()) {
                        level.setBlock(pos, WATER, 2);
                        changed++;
                    } else if (!wet && s.is(Blocks.WATER) && s.getFluidState().isSource()) {
                        level.setBlock(pos, AIR, 2);
                        changed++;
                    }
                }
            }
        }
        return changed;
    }
}
