package com.orbisnovus.terrain;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.orbisnovus.terrain.core.Engine;
import com.orbisnovus.terrain.core.Mix;
import com.orbisnovus.terrain.core.Preset;
import com.orbisnovus.terrain.core.TerrainSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * {@code orbisnovus_terrain:engine}: the tile engine (mods/terrain-core) as a density function. Outputs "height"
 * (surface y), "density" ((height - y) / 8, clamped), "river" (0 on a river's centre line, 1 well away), "floaters"
 * (floating-island density) and "preset" (which preset of a mix rules the column, / 10), so the rest of a world type
 * (biome source, surface rules, caves) stays as it is.
 *
 * <p>{@code preset} holds the PRESETS numbers of worldforge/terrain.py; or {@code mix} lists several (each with a
 * {@code weight}) and {@code region} gives their size in blocks. The world seed reaches the engine the same way as
 * for the other functions: the compile context's random for the {@code seed} id. The compiled sampler is a
 * {@link Sampler}, whose {@code source} the chunk generator reads back through {@code RandomState.getSampler}.
 */
public record EngineFunction(Map<String, Double> preset, List<Map<String, Double>> mix, double region,
                             TerrainFunctions.Output output, Identifier seed) implements DensityFunction {
    private static final Codec<Map<String, Double>> PRESET = Codec.unboundedMap(Codec.STRING, Codec.DOUBLE);
    public static final MapCodec<EngineFunction> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            PRESET.optionalFieldOf("preset", Map.of()).forGetter(EngineFunction::preset),
            PRESET.listOf().optionalFieldOf("mix", List.of()).forGetter(EngineFunction::mix),
            Codec.DOUBLE.optionalFieldOf("region", 2400.0).forGetter(EngineFunction::region),
            TerrainFunctions.Output.CODEC.optionalFieldOf("output", TerrainFunctions.Output.DENSITY).forGetter(EngineFunction::output),
            Identifier.CODEC.fieldOf("seed").forGetter(EngineFunction::seed)
    ).apply(i, EngineFunction::new));
    private static final Map<String, TerrainSource> SOURCES = new ConcurrentHashMap<>();
    private static final int SLOTS = 1024;

    static TerrainSource source(long s, Map<String, Double> preset, List<Map<String, Double>> mix, double region) {
        String key = s + "/" + new TreeMap<>(preset) + "/" + mix + "/" + region;
        return SOURCES.computeIfAbsent(key, k -> {
            TerrainSource made;
            if (mix.isEmpty()) {
                made = engine(s, preset);
            } else {
                Engine[] es = new Engine[mix.size()];
                double[] w = new double[mix.size()];
                for (int j = 0; j < es.length; j++) {
                    es[j] = engine(s, mix.get(j));
                    w[j] = mix.get(j).getOrDefault("weight", 1.0);
                }
                made = new Mix(es, w, region, s);
            }
            LogUtils.getLogger().info("Orbis Novus terrain engine: seed={} id={} mix={}", s,
                    preset.getOrDefault("id", -1.0).intValue(), mix.size());
            return made;
        });
    }

    static Engine engine(long seed, Map<String, Double> m) {
        Map<String, Object> o = new LinkedHashMap<>(m);
        if (m.containsKey("float_min")) o.put("float_y", List.of(m.get("float_min"), m.get("float_max")));
        Preset p = Preset.of("datapack", o);
        int sea = p.dry() ? -64 : m.getOrDefault("sea_level", 63.0).intValue();
        return new Engine(seed, p, sea);
    }

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        return new Sampler(this, source(context.createRandom(seed).nextLong() & Long.MAX_VALUE, preset, mix, region));
    }

    /** The compiled function: the engine's columns through a small per-thread cache (the router asks many times). */
    public static final class Sampler implements DensitySampler {
        public final TerrainSource source;
        private final TerrainFunctions.Output output;
        private final ThreadLocal<double[]> cache = ThreadLocal.withInitial(() -> {
            double[] c = new double[SLOTS * 5];
            for (int k = 0; k < SLOTS; k++) c[k * 5] = Double.NaN;
            return c;
        });

        Sampler(EngineFunction f, TerrainSource source) {
            this.source = source;
            this.output = f.output;
        }

        private int col(int x, int z, double[] c) {
            int k = ((x & 31) | (z & 31) << 5) * 5;
            if (c[k] != x || c[k + 1] != z) {
                // on the server thread (structure searches, /locate) the engine's estimate, which never builds a tile
                Engine.Column col = onServerThread() ? source.estimate(x, z) : source.column(x, z);
                c[k] = x;
                c[k + 1] = z;
                c[k + 2] = col.height();
                c[k + 3] = col.riverness();
                c[k + 4] = source.presetAt(x, z);
            }
            return k;
        }

        @Override
        public float sampleValue(SamplerContext ctx, int x, int y, int z) {
            if (output == TerrainFunctions.Output.FLOATERS) return (float) source.floaterDensity(x, y, z);
            double[] c = cache.get();
            int k = col(x, z, c);
            return (float) switch (output) {
                case HEIGHT -> c[k + 2];
                case RIVER -> c[k + 3];
                case PRESET -> c[k + 4] / 10;
                default -> Math.max(-1, Math.min(1, (c[k + 2] - y) / 8));
            };
        }

        @Override
        public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume volume) {
            TerrainFunctions.fill(this, ctx, out, volume);
        }
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        return this;
    }

    @Override
    public Interval range() {
        return switch (output) {
            case HEIGHT -> Interval.of(-64, 320);
            case RIVER -> Interval.of(0, 1);
            case PRESET -> Interval.of(0, 2);
            default -> Interval.of(-1, 1);
        };
    }

    @Override
    public @Axes int domainAxes() {
        return output == TerrainFunctions.Output.DENSITY || output == TerrainFunctions.Output.FLOATERS ? ALL_AXES : AXIS_X | AXIS_Z;
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return MAP_CODEC;
    }

    static boolean onServerThread() {
        net.minecraft.server.MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        return server != null && server.isSameThread();
    }
}
