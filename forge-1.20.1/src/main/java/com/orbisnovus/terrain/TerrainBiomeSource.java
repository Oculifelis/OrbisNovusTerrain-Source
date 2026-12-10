package com.orbisnovus.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryCodecs;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * {@code orbisnovus_terrain:terrain}: biomes from the land itself. Each column reads the router's continents slot
 * (the presets put (surface height - sea level) / 128 there, as climate values must stay within -2..2), erosion slot
 * (river closeness), temperature and vegetation. The first rule whose ranges all hold, and that has a biome left
 * after its filters, wins; the last rule should have no ranges, as the fallback.
 *
 * <pre>{"biome": "#c:is_forest", "exclude": ["#c:is_cold", "minecraft:dark_forest"], "humidity": [0, 9]}</pre>
 * {@code biome} is one biome, a list, or a tag: a tag takes in every biome any installed mod adds to it, so modded
 * forests, swamps and jungles turn up by themselves. When a rule has several, each region of about {@code patch}
 * blocks (default 384) gets one of them. {@code require}: tags or ids the biome must all have; {@code exclude}: tags
 * or ids it must have none of. Ranges: height (surface y), above_sea (surface y minus sea level), depth (blocks
 * under the surface, for cave biomes), temperature and humidity (vanilla noise, about -1 to 1), river (0 on the
 * centre line, 1 outside), preset (in a mixed world, the index of the region's preset: the router's ridges slot
 * holds it / 10).
 *
 * <p>{@code latitude} (blocks, 0 for none; the Customize screen's): temperature then runs in bands north and south of
 * spawn, hot near z = 0 and cold from {@code latitude} blocks out, with only a little of the climate noise left.
 * Where the bands are clearly hot or cold the value is pushed 10 past the noise's range ({@link #latitude}), so the
 * rules for them ({"temperature": [9, 99]} and [-99, -9]) never match in a world without bands.
 */
public class TerrainBiomeSource extends BiomeSource {
    public record Range(double min, double max) {
        public static final Codec<Range> CODEC = com.orbisnovus.terrain.LegacyCodecs.boundedList(Codec.DOUBLE, 2, 2).xmap(l -> new Range(l.get(0), l.get(1)),
                r -> List.of(r.min, r.max));

        boolean has(double v) {
            return v >= min && v < max;
        }
    }

    public static final class Rule {
        public static final Codec<Rule> CODEC = RecordCodecBuilder.create(i -> i.group(
                RegistryCodecs.homogeneousList(Registries.BIOME).fieldOf("biome").forGetter(r -> r.biomes),
                Codec.STRING.listOf().optionalFieldOf("require", List.of()).forGetter(r -> r.require),
                Codec.STRING.listOf().optionalFieldOf("exclude", List.of()).forGetter(r -> r.exclude),
                Codec.intRange(16, 100000).optionalFieldOf("patch", 384).forGetter(r -> r.patch),
                Range.CODEC.optionalFieldOf("height").forGetter(r -> r.height),
                Range.CODEC.optionalFieldOf("above_sea").forGetter(r -> r.aboveSea),
                Range.CODEC.optionalFieldOf("depth").forGetter(r -> r.depth),
                Range.CODEC.optionalFieldOf("temperature").forGetter(r -> r.temperature),
                Range.CODEC.optionalFieldOf("humidity").forGetter(r -> r.humidity),
                Range.CODEC.optionalFieldOf("river").forGetter(r -> r.river),
                Range.CODEC.optionalFieldOf("preset").forGetter(r -> r.preset)
        ).apply(i, Rule::new));

        final HolderSet<Biome> biomes;
        final List<String> require, exclude;
        final int patch;
        final Optional<Range> height, aboveSea, depth, temperature, humidity, river, preset;
        private volatile List<Holder<Biome>> candidates;

        Rule(HolderSet<Biome> biomes, List<String> require, List<String> exclude, int patch, Optional<Range> height,
             Optional<Range> aboveSea, Optional<Range> depth, Optional<Range> temperature, Optional<Range> humidity,
             Optional<Range> river, Optional<Range> preset) {
            this.biomes = biomes;
            this.require = require;
            this.exclude = exclude;
            this.patch = patch;
            this.height = height;
            this.aboveSea = aboveSea;
            this.depth = depth;
            this.temperature = temperature;
            this.humidity = humidity;
            this.river = river;
            this.preset = preset;
        }

        private static String registeredName(Holder<Biome> holder) {
            return holder.unwrapKey().map(key -> key.location().toString()).orElse("[unregistered]");
        }

        private static boolean matches(Holder<Biome> b, String what) {
            if (what.startsWith("#")) return b.is(TagKey.create(Registries.BIOME, new ResourceLocation(what.substring(1))));
            return b.is(new ResourceLocation(what));
        }

        /** The biomes this rule can give, resolved once the tags are bound (so mods' biomes are in). */
        List<Holder<Biome>> candidates() {
            List<Holder<Biome>> c = candidates;
            if (c == null) {
                c = biomes.stream()
                        .filter(b -> require.stream().allMatch(t -> matches(b, t)))
                        .filter(b -> exclude.stream().noneMatch(t -> matches(b, t)))
                        .sorted((a, b) -> registeredName(a).compareTo(registeredName(b)))
                        .toList();
                candidates = c;
            }
            return c;
        }

        /** One of the candidates for the region round (x, z): jittered cells, so the patches have ragged edges. */
        Holder<Biome> pick(int x, int z, long salt) {
            List<Holder<Biome>> c = candidates();
            if (c.size() == 1) return c.get(0);
            int gx = Math.floorDiv(x, patch), gz = Math.floorDiv(z, patch);
            double best = Double.MAX_VALUE;
            long bestCell = 0;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    long h = TerrainRules.hash(gx + dx, 0, gz + dz, salt);
                    double fx = (gx + dx + ((h >>> 11) & 0xFFFF) / 65536.0) * patch;
                    double fz = (gz + dz + ((h >>> 27) & 0xFFFF) / 65536.0) * patch;
                    double d = (fx - x) * (fx - x) + (fz - z) * (fz - z);
                    if (d < best) {
                        best = d;
                        bestCell = h;
                    }
                }
            }
            return c.get((int) Math.floorMod(bestCell >>> 43, (long) c.size()));
        }
    }

    public static final Codec<TerrainBiomeSource> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.optionalFieldOf("sea_level", 63).forGetter(s -> s.sea),
            Rule.CODEC.listOf().fieldOf("rules").forGetter(s -> s.rules),
            Codec.DOUBLE.optionalFieldOf("latitude", 0.0).forGetter(s -> s.latitude)
    ).apply(i, TerrainBiomeSource::new));

    /** continents = (surface y - sea level) / CONTINENT_SCALE */
    public static final double CONTINENT_SCALE = 128;
    final int sea;   // read by TerrainSettings.apply
    private final List<Rule> rules;
    private final double latitude;

    public TerrainBiomeSource(int sea, List<Rule> rules) {
        this(sea, rules, 0);
    }

    public TerrainBiomeSource(int sea, List<Rule> rules, double latitude) {
        this.sea = sea;
        this.rules = rules;
        this.latitude = latitude;
    }

    /** The same rules over another sea level (the Customize screen's). */
    public TerrainBiomeSource withSea(int sea) {
        return new TerrainBiomeSource(sea, rules, latitude);
    }

    /** The same rules with latitude bands this many blocks deep (the Customize screen's). */
    public TerrainBiomeSource withLatitude(double blocks) {
        return new TerrainBiomeSource(sea, rules, blocks);
    }

    /** The temperature a rule sees: the noise's, or with bands mostly the latitude's (pushed past +-9 when clear). */
    double latitude(double noise, int z) {
        if (latitude <= 0) return noise;
        double t = 0.3 * noise + 1.7 * Math.cos(Math.PI * Math.min(1, Math.abs(z) / latitude));
        return t > 1.15 ? t + 10 : t < -1.15 ? t - 10 : t;
    }

    @Override
    protected Codec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return rules.stream().flatMap(r -> r.candidates().stream());
    }

    @Override
    public Holder<Biome> getNoiseBiome(int qx, int qy, int qz, Climate.Sampler sampler) {
        var ctx = new DensityFunction.SinglePointContext(QuartPos.toBlock(qx), QuartPos.toBlock(qy), QuartPos.toBlock(qz));
        double h = sea + sampler.continentalness().compute(ctx) * CONTINENT_SCALE;
        double depth = h - ctx.blockY();
        double temp = Double.NaN, hum = Double.NaN, river = Double.NaN, preset = Double.NaN;
        for (int k = 0; k < rules.size(); k++) {
            Rule r = rules.get(k);
            if (r.height.isPresent() && !r.height.get().has(h)) continue;
            if (r.aboveSea.isPresent() && !r.aboveSea.get().has(h - sea)) continue;
            if (r.depth.isPresent() && !r.depth.get().has(depth)) continue;
            if (r.temperature.isPresent()) {
                if (Double.isNaN(temp)) temp = latitude(sampler.temperature().compute(ctx), ctx.blockZ());
                if (!r.temperature.get().has(temp)) continue;
            }
            if (r.humidity.isPresent()) {
                if (Double.isNaN(hum)) hum = sampler.humidity().compute(ctx);
                if (!r.humidity.get().has(hum)) continue;
            }
            if (r.river.isPresent()) {
                if (Double.isNaN(river)) river = sampler.erosion().compute(ctx);
                if (!r.river.get().has(river)) continue;
            }
            if (r.preset.isPresent()) {
                if (Double.isNaN(preset)) preset = Math.round(sampler.weirdness().compute(ctx) * 10);
                if (!r.preset.get().has(preset)) continue;
            }
            if (r.candidates().isEmpty()) continue;
            return r.pick(ctx.blockX(), ctx.blockZ(), k * 0x9E3779B9L + seedSalt(sampler));
        }
        for (int k = rules.size() - 1; k >= 0; k--) {
            if (!rules.get(k).candidates().isEmpty()) return rules.get(k).candidates().get(0);
        }
        throw new IllegalStateException("orbisnovus_terrain:terrain biome source has no usable biome");
    }

    /** Ties the patch layout to the world seed: the seeded temperature noise at a fixed point. */
    private static long seedSalt(Climate.Sampler sampler) {
        return Double.doubleToLongBits(sampler.temperature().compute(new DensityFunction.SinglePointContext(1234, 0, 5678)));
    }
}
