package com.orbisnovus.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceRules;

/** Surface rules the kits need that vanilla's set can't say compactly. */
public final class TerrainRules {
    private static final java.lang.reflect.Field RANDOM_STATE;

    static {
        java.lang.reflect.Field f = null;
        try {
            f = SurfaceRules.Context.class.getDeclaredField("randomState");
            f.setAccessible(true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            com.mojang.logging.LogUtils.getLogger().warn("Orbis Novus: no surface context random state; mixes take one ground", e);
        }
        RANDOM_STATE = f;
    }

    private TerrainRules() {
    }

    /** The engine of the world a surface is being laid in (EngineChunkGenerator.sourceFor), or null. */
    static com.orbisnovus.terrain.core.TerrainSource source(SurfaceRules.Context context) {
        try {
            return RANDOM_STATE == null ? null
                    : EngineChunkGenerator.sourceFor((net.minecraft.world.level.levelgen.RandomState) RANDOM_STATE.get(context));
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    static long hash(int x, int y, int z, long salt) {
        long h = x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L ^ salt;
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        return h;
    }

    public record Weighted(BlockState state, double weight) {
        public static final Codec<Weighted> CODEC = RecordCodecBuilder.create(i -> i.group(
                BlockState.CODEC.fieldOf("state").forGetter(Weighted::state),
                Codec.DOUBLE.optionalFieldOf("weight", 1.0).forGetter(Weighted::weight)
        ).apply(i, Weighted::new));
    }

    /** {@code orbisnovus_terrain:mix}: a weighted random block per position (the kits' "mix" roles), speckled like
     * the fixed-size generator rather than in noise patches. */
    public record Mix(List<Weighted> blocks, long salt) implements SurfaceRules.RuleSource {
        public static final MapCodec<Mix> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Weighted.CODEC.listOf().fieldOf("blocks").forGetter(Mix::blocks),
                Codec.LONG.optionalFieldOf("salt", 0L).forGetter(Mix::salt)
        ).apply(i, Mix::new));
        public static final KeyDispatchDataCodec<Mix> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
            double total = blocks.stream().mapToDouble(Weighted::weight).sum();
            return (x, y, z) -> {
                double r = ((hash(x, y, z, salt) >>> 11) * 0x1.0p-53) * total;
                for (Weighted w : blocks) {
                    r -= w.weight;
                    if (r < 0) return w.state;
                }
                return blocks.get(blocks.size() - 1).state;
            };
        }

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
            return CODEC;
        }
    }

    /** {@code orbisnovus_terrain:bands}: horizontal strata, {@code thickness} blocks each, cycling through
     * {@code blocks} by height and waving gently across the land, from {@code min_y} up. */
    public record Bands(List<BlockState> blocks, int thickness, double wave, int minY) implements SurfaceRules.RuleSource {
        public static final MapCodec<Bands> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                BlockState.CODEC.listOf().fieldOf("blocks").forGetter(Bands::blocks),
                Codec.INT.optionalFieldOf("thickness", 3).forGetter(Bands::thickness),
                Codec.DOUBLE.optionalFieldOf("wave", 2.0).forGetter(Bands::wave),
                Codec.INT.optionalFieldOf("min_y", -64).forGetter(Bands::minY)
        ).apply(i, Bands::new));
        public static final KeyDispatchDataCodec<Bands> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
            int n = blocks.size();
            return (x, y, z) -> {
                if (y < minY) return null;
                double w = wave * (Math.sin(x / 23.0) + Math.sin(z / 31.0 + 1.7));
                return blocks.get(Math.floorMod(Math.floorDiv((int) Math.round(y + w), thickness), n));
            };
        }

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
            return CODEC;
        }
    }

    /**
     * {@code orbisnovus_terrain:modded_surfaces}: the surface rules other mods register with TerraBlender for their
     * own biomes (Biomes O' Plenty, Regions Unexplored...), with {@code fallback} for every other biome. Without
     * TerraBlender it is just the fallback. Found by reflection, so TerraBlender stays optional.
     */
    public record ModdedSurfaces(SurfaceRules.RuleSource fallback) implements SurfaceRules.RuleSource {
        public static final MapCodec<ModdedSurfaces> MAP_CODEC = SurfaceRules.RuleSource.CODEC.fieldOf("fallback")
                .xmap(ModdedSurfaces::new, ModdedSurfaces::fallback);
        public static final KeyDispatchDataCodec<ModdedSurfaces> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);
        private static final Map<SurfaceRules.RuleSource, SurfaceRules.RuleSource> RESOLVED = new ConcurrentHashMap<>();

        static SurfaceRules.RuleSource withModRules(SurfaceRules.RuleSource fallback) {
            try {
                Class<?> manager = Class.forName("terrablender.api.SurfaceRuleManager");
                Class<?> category = Class.forName("terrablender.api.SurfaceRuleManager$RuleCategory");
                Object overworld = category.getField("OVERWORLD").get(null);
                return (SurfaceRules.RuleSource) manager.getMethod("getNamespacedRules", category, SurfaceRules.RuleSource.class)
                        .invoke(null, overworld, fallback);
            } catch (ReflectiveOperationException | LinkageError e) {
                return fallback;
            }
        }

        @Override
        public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
            return RESOLVED.computeIfAbsent(fallback, ModdedSurfaces::withModRules).apply(context);
        }

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
            return CODEC;
        }
    }

    /**
     * {@code orbisnovus_terrain:by_preset}: a mixed world's surface by region: each column takes the rule of the part
     * that rules there ({@code parts}, in the mix's order), so every region keeps its own style's ground even where
     * two styles share a biome. Near a border each column looks up a point up to {@link #BLEND} blocks off, so the
     * two grounds speckle into each other instead of meeting on a line.
     */
    public record ByPreset(List<SurfaceRules.RuleSource> parts) implements SurfaceRules.RuleSource {
        public static final int BLEND = 10;
        public static final MapCodec<ByPreset> MAP_CODEC = SurfaceRules.RuleSource.CODEC.listOf().fieldOf("parts")
                .xmap(ByPreset::new, ByPreset::parts);
        public static final KeyDispatchDataCodec<ByPreset> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
            SurfaceRules.SurfaceRule[] rules = parts.stream().map(p -> p.apply(context)).toArray(SurfaceRules.SurfaceRule[]::new);
            com.orbisnovus.terrain.core.TerrainSource src = source(context);
            if (src == null) return rules[0];
            com.orbisnovus.terrain.core.TerrainSource at = src;
            int[] last = {Integer.MIN_VALUE, Integer.MIN_VALUE, 0};   // this column's part (the rule runs per block)
            return (x, y, z) -> {
                if (x != last[0] || z != last[1]) {
                    long h = hash(x, 0, z, 0x5EED);
                    int jx = (int) Math.floorMod(h, 2L * BLEND + 1) - BLEND, jz = (int) Math.floorMod(h >>> 20, 2L * BLEND + 1) - BLEND;
                    last[0] = x;
                    last[1] = z;
                    last[2] = Math.max(0, Math.min(rules.length - 1, at.presetAt(x + jx, z + jz)));
                }
                return rules[last[2]].tryApply(x, y, z);
            };
        }

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
            return CODEC;
        }
    }

    /**
     * {@code orbisnovus_terrain:strata}: rock layers that follow the engine's folds (Folded World): each of
     * {@code layers} is {@code weight} blocks thick, stacked in order and repeating; a block at y takes the layer of
     * y + the fold there, so layers rise and dip with the folds and show as bands where cliffs cut them. Columns the
     * engine doesn't fold, and blocks under {@code min_y}, are left to the next rule.
     */
    public record Strata(List<Weighted> layers, int minY) implements SurfaceRules.RuleSource {
        public static final MapCodec<Strata> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Weighted.CODEC.listOf().fieldOf("layers").forGetter(Strata::layers),
                Codec.INT.optionalFieldOf("min_y", -64).forGetter(Strata::minY)
        ).apply(i, Strata::new));
        public static final KeyDispatchDataCodec<Strata> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
            com.orbisnovus.terrain.core.TerrainSource src = source(context);
            if (src == null) return (x, y, z) -> null;
            double total = layers.stream().mapToDouble(Weighted::weight).sum();
            double[] last = {Double.NaN, Double.NaN, Double.NaN};   // x, z, fold of this column
            return (x, y, z) -> {
                if (y < minY) return null;
                if (last[0] != x || last[1] != z) {
                    last[0] = x;
                    last[1] = z;
                    last[2] = src.strata(x, z);
                }
                if (Double.isNaN(last[2])) return null;
                double r = Math.floorMod((long) Math.floor(y + last[2]), (long) Math.ceil(total));
                for (Weighted w : layers) {
                    r -= w.weight();
                    if (r < 0) return w.state();
                }
                return layers.get(layers.size() - 1).state();
            };
        }

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
            return CODEC;
        }
    }

    /**
     * {@code orbisnovus_terrain:lava_cracks}: the cracks between Shattered Plates' slabs, filled with {@code state}
     * (lava) in their top {@code depth} blocks.
     */
    public record LavaCracks(BlockState state, int depth) implements SurfaceRules.RuleSource {
        public static final MapCodec<LavaCracks> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                BlockState.CODEC.fieldOf("state").forGetter(LavaCracks::state),
                Codec.INT.optionalFieldOf("depth", 2).forGetter(LavaCracks::depth)
        ).apply(i, LavaCracks::new));
        public static final KeyDispatchDataCodec<LavaCracks> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
            com.orbisnovus.terrain.core.TerrainSource src = source(context);
            if (src == null) return (x, y, z) -> null;
            int[] last = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};   // x, z, lowest lava y (or MIN)
            return (x, y, z) -> {
                if (last[0] != x || last[1] != z) {
                    last[0] = x;
                    last[1] = z;
                    last[2] = src.mark(x, z) == com.orbisnovus.terrain.core.TerrainSource.MARK_LAVA
                            ? (int) Math.ceil(src.column(x, z).height()) - depth : Integer.MIN_VALUE;
                }
                return last[2] != Integer.MIN_VALUE && y >= last[2] ? state : null;
            };
        }

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
            return CODEC;
        }
    }
}
