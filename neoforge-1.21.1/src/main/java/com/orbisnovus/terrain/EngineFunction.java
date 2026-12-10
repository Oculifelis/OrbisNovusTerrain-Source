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
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * {@code orbisnovus_terrain:engine}: the tile engine (mods/terrain-core) as a density function. Outputs "height"
 * (surface y), "density" ((height - y) / 8, clamped), "river" (0 on a river's centre line, 1 well away), "floaters"
 * (floating-island density) and "preset" (which preset of a mix rules the column, / 10), so the rest of a world type
 * (biome source, surface rules, caves) stays as it is.
 *
 * <p>{@code preset} holds the PRESETS numbers of worldforge/terrain.py; or {@code mix} lists several (each with a
 * {@code weight}) and {@code region} gives their size in blocks. The world seed reaches the engine the same way as
 * for the other functions: hashed from a seeded noise ({@link TerrainFunctions#noiseFor}).
 */
public record EngineFunction(Map<String, Double> preset, List<Map<String, Double>> mix, double region,
                             TerrainFunctions.Output output, DensityFunction.NoiseHolder seed, TerrainSource source,
                             ThreadLocal<double[]> cache) implements DensityFunction {
    private static final Codec<Map<String, Double>> PRESET = Codec.unboundedMap(Codec.STRING, Codec.DOUBLE);
    public static final MapCodec<EngineFunction> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            PRESET.optionalFieldOf("preset", Map.of()).forGetter(EngineFunction::preset),
            PRESET.listOf().optionalFieldOf("mix", List.of()).forGetter(EngineFunction::mix),
            Codec.DOUBLE.optionalFieldOf("region", 2400.0).forGetter(EngineFunction::region),
            TerrainFunctions.Output.CODEC.optionalFieldOf("output", TerrainFunctions.Output.DENSITY).forGetter(EngineFunction::output),
            DensityFunction.NoiseHolder.CODEC.fieldOf("seed").forGetter(EngineFunction::seed)
    ).apply(i, EngineFunction::create));
    public static final KeyDispatchDataCodec<EngineFunction> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);
    private static final Map<String, TerrainSource> SOURCES = new ConcurrentHashMap<>();
    private static final int SLOTS = 1024;

    static EngineFunction create(Map<String, Double> preset, List<Map<String, Double>> mix, double region,
                                 TerrainFunctions.Output output, DensityFunction.NoiseHolder seed) {
        TerrainSource src = null;
        if (seed.noise() != null) {   // unseeded (as parsed): no engine until the router is wired to a world seed
            long s = TerrainFunctions.noiseFor(seed).seed & Long.MAX_VALUE;
            String key = s + "/" + new TreeMap<>(preset) + "/" + mix + "/" + region;
            src = SOURCES.computeIfAbsent(key, k -> {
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
        return new EngineFunction(preset, mix, region, output, seed, src, ThreadLocal.withInitial(() -> {
            double[] c = new double[SLOTS * 5];
            for (int k = 0; k < SLOTS; k++) c[k * 5] = Double.NaN;
            return c;
        }));
    }

    static Engine engine(long seed, Map<String, Double> m) {
        Map<String, Object> o = new LinkedHashMap<>(m);
        if (m.containsKey("float_min")) o.put("float_y", List.of(m.get("float_min"), m.get("float_max")));
        Preset p = Preset.of("datapack", o);
        int sea = p.dry() ? -64 : m.getOrDefault("sea_level", 63.0).intValue();
        return new Engine(seed, p, sea);
    }

    /** height, riverness and preset of a column, from a small per-thread cache (the noise router asks many times). */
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
    public double compute(FunctionContext ctx) {
        if (source == null) return output == TerrainFunctions.Output.RIVER ? 1 : output == TerrainFunctions.Output.FLOATERS ? -1 : 0;
        int x = ctx.blockX(), z = ctx.blockZ();
        if (output == TerrainFunctions.Output.FLOATERS) return source.floaterDensity(x, ctx.blockY(), z);
        double[] c = cache.get();
        int k = col(x, z, c);
        return switch (output) {
            case HEIGHT -> c[k + 2];
            case RIVER -> c[k + 3];
            case PRESET -> c[k + 4] / 10;
            default -> Math.max(-1, Math.min(1, (c[k + 2] - ctx.blockY()) / 8));
        };
    }

    @Override
    public void fillArray(double[] out, ContextProvider provider) {
        provider.fillAllDirectly(out, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(create(preset, mix, region, output, visitor.visitNoise(seed)));
    }

    @Override
    public double minValue() {
        return switch (output) {
            case HEIGHT -> -64;
            case RIVER, PRESET -> 0;
            default -> -1;
        };
    }

    @Override
    public double maxValue() {
        return switch (output) {
            case HEIGHT -> 320;
            case PRESET -> 2;
            default -> 1;
        };
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }

    static boolean onServerThread() {
        net.minecraft.server.MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        return server != null && server.isSameThread();
    }
}
