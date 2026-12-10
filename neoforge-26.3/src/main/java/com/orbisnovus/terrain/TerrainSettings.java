package com.orbisnovus.terrain;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;

/**
 * What the Customize screen (or a server's {@code generator-settings}) changes on top of a terrain style: any of the
 * engine's numbers ({@link #PARAMS}), the sea level, and for a mix (Patchwork Earth, Custom Mix) how much of each part
 * it mixes ({@code mix}, by style id: a part is the style whose preset it has, {@link #MIX_STYLES}) and how big its
 * regions are. Saved with the world in the chunk generator ({@code "terrain": {...}}).
 *
 * <p>{@code values} are the numbers as the style's own preset has them. In a mix every part keeps its own numbers,
 * scaled by the same ratio: the value given over the first part's ({@link #mixed}). {@code style} only names the
 * style these were made for (the screen's presets, copy and paste); the world's style is its preset's.
 *
 * <p>{@code off} names the groups of biome features this world leaves out ({@link #FEATURES}: vegetation, ores,
 * lakes); everything else every biome has generates as it would anywhere.
 */
public record TerrainSettings(String style, Map<String, Double> values, Map<String, Double> mix, Optional<Double> region,
                              List<String> off) {
    /** One engine number the screen offers: its page, range and step; {@code off} is the value meaning "none". */
    public record Param(String key, int page, double min, double max, double step, double fallback, Optional<Double> off) {
        public double clamp(double v) {
            if (off.isPresent() && v == off.get()) return v;
            return Math.max(min, Math.min(max, Math.round(v / step) * step));
        }
    }

    /** Feature groups the screen can turn off, each one decoration step of every biome. */
    public static final List<String> FEATURES = List.of("vegetation", "ores", "lakes");
    public static final int BASIC = 0, MOUNTAINS = 1, WATER = 2, MIX = 3, ADVANCED = 4, FEATURES_PAGE = 5, PAGES = 6;
    public static final Map<String, Param> PARAMS = new LinkedHashMap<>();
    /** The single styles by preset id: a mix part's "id" names its style (worldforge/modgen.py MIX_STYLES). */
    public static final List<String> MIX_STYLES = List.of("green_vale", "high_teeth", "red_steps", "warm_shoals",
            "far_spires", "skyreach", "verdigris_reach", "grey_silence", "painted_stillness", "folded_world",
            "tidal_continents", "shattered_plates", "sinkhole_karst", "ribbon_rivers", "the_bowl");
    /**
     * Numbers that are about the whole world rather than the engine's land: latitude (blocks from spawn to the cold
     * bands, 0 for none; the biome source's) and ruins (0..1, how much old buried civilization shows through:
     * EngineChunkGenerator). The engines never see them.
     */
    public static final java.util.Set<String> WORLD = java.util.Set.of("latitude", "ruins");

    static {
        add("sea_level", BASIC, 1, 200, 1, 63, null);
        add("base", BASIC, 20, 160, 1, 58, null);
        add("amp", BASIC, 0, 300, 1, 70, null);
        add("scale", BASIC, 60, 800, 5, 220, null);
        add("octaves", MOUNTAINS, 1, 8, 1, 6, null);
        add("power", MOUNTAINS, 0.5, 3, 0.05, 1.3, null);
        add("ridge", MOUNTAINS, 0, 1, 0.05, 0.1, null);
        add("warp", MOUNTAINS, 0, 2, 0.05, 0.25, null);
        add("erosion", MOUNTAINS, 0, 24, 1, 8, null);
        add("k", MOUNTAINS, 0, 0.2, 0.005, 0.06, null);
        add("talus", MOUNTAINS, 0.5, 10, 0.1, 1.6, null);
        add("terrace", MOUNTAINS, 0, 16, 0.5, 0, null);
        add("snowline", MOUNTAINS, 64, 320, 2, 999, 999.0);
        add("age", MOUNTAINS, 0, 1, 0.05, 0.5, null);
        add("river", WATER, 0.002, 0.05, 0.001, 0.008, 1.0);
        add("lakes", WATER, 0, 1, 0.05, 1, null);
        add("islands", WATER, 0, 1, 1, 0, null);
        add("cells", ADVANCED, 0, 40, 1, 0, null);
        add("craters", ADVANCED, 0, 60, 1, 0, null);
        add("spires", ADVANCED, 0, 120, 1, 0, null);
        add("floaters", ADVANCED, 0, 4, 0.1, 0, null);
        add("float_min", ADVANCED, 60, 250, 2, 110, null);
        add("float_max", ADVANCED, 80, 300, 2, 210, null);
        add("latitude", FEATURES_PAGE, 1000, 16000, 250, 0, 0.0);
        add("ruins", FEATURES_PAGE, 0, 1, 0.05, 0, null);
    }

    private static void add(String key, int page, double min, double max, double step, double fallback, Double off) {
        PARAMS.put(key, new Param(key, page, min, max, step, fallback, Optional.ofNullable(off)));
    }

    public static final Codec<TerrainSettings> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.optionalFieldOf("style", "").forGetter(TerrainSettings::style),
            Codec.unboundedMap(Codec.STRING, Codec.DOUBLE).optionalFieldOf("values", Map.of()).forGetter(TerrainSettings::values),
            Codec.unboundedMap(Codec.STRING, Codec.doubleRange(0, 10)).optionalFieldOf("mix", Map.of()).forGetter(TerrainSettings::mix),
            Codec.doubleRange(300, 20000).optionalFieldOf("region").forGetter(TerrainSettings::region),
            Codec.STRING.listOf().optionalFieldOf("off", List.of()).forGetter(TerrainSettings::off)
    ).apply(i, TerrainSettings::new));
    public static final TerrainSettings DEFAULT = new TerrainSettings("", Map.of(), Map.of(), Optional.empty(), List.of());

    public TerrainSettings {
        Map<String, Double> v = new LinkedHashMap<>();
        values.forEach((k, x) -> {
            Param p = PARAMS.get(k);
            if (p != null) v.put(k, p.clamp(x));
        });
        values = Map.copyOf(v);
        Map<String, Double> w = new LinkedHashMap<>();
        mix.forEach((k, x) -> {
            if (MIX_STYLES.contains(k)) w.put(k, Math.max(0, Math.min(5, Math.round(x * 10) / 10.0)));
        });
        mix = java.util.Collections.unmodifiableMap(w);
        off = FEATURES.stream().filter(off::contains).toList();
    }

    public boolean isDefault() {
        return values.isEmpty() && mix.isEmpty() && region.isEmpty() && off.isEmpty();
    }

    /** The shape of the land is the style's own (only feature groups, if anything, differ). */
    public boolean sameLand() {
        return values.isEmpty() && mix.isEmpty() && region.isEmpty();
    }

    public boolean has(String feature) {
        return !off.contains(feature);
    }

    public TerrainSettings with(String feature, boolean on) {
        List<String> o = new ArrayList<>(off);
        o.remove(feature);
        if (!on) o.add(feature);
        return new TerrainSettings(style, values, mix, region, o);
    }

    public TerrainSettings withMix(Map<String, Double> w, Optional<Double> r) {
        return new TerrainSettings(style, values, w, r, off);
    }

    /** The style a mix part stands for (its preset id), or "" for a part this version doesn't know. */
    public static String partStyle(Map<String, Double> part) {
        int id = part.getOrDefault("id", -1.0).intValue();
        return id >= 0 && id < MIX_STYLES.size() ? MIX_STYLES.get(id) : "";
    }

    public TerrainSettings withStyle(String s) {
        return new TerrainSettings(s, values, mix, region, off);
    }

    public TerrainSettings with(String key, Optional<Double> v) {
        Map<String, Double> m = new HashMap<>(values);
        if (v.isPresent()) m.put(key, v.get());
        else m.remove(key);
        return new TerrainSettings(style, m, mix, region, off);
    }

    public String toJson() {
        return CODEC.encodeStart(JsonOps.INSTANCE, this).getOrThrow().toString();
    }

    public static Optional<TerrainSettings> fromJson(String json) {
        try {
            JsonElement e = JsonParser.parseString(json.trim());
            if (e instanceof JsonObject o && o.has("terrain")) e = o.get("terrain");
            return CODEC.parse(JsonOps.INSTANCE, e).result();
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /**
     * A world made from the world type without the Customize screen: the defaults, or on a server whose
     * server.properties has an Orbis Novus {@code level-type}, its {@code generator-settings} JSON (the fields of
     * {@link #CODEC}).
     */
    public static TerrainSettings fallback() {
        try {
            Path p = Path.of("server.properties");
            if (!Files.exists(p)) return DEFAULT;
            Properties props = new Properties();
            try (var in = Files.newBufferedReader(p)) {
                props.load(in);
            }
            if (!props.getProperty("level-type", "").startsWith(OrbisNovusTerrain.MOD_ID + ":")) return DEFAULT;
            String json = props.getProperty("generator-settings", "").trim();
            if (json.isEmpty() || json.equals("{}")) return DEFAULT;
            Optional<TerrainSettings> s = fromJson(json);
            if (s.isEmpty()) LogUtils.getLogger().warn("Orbis Novus: generator-settings not understood: {}", json);
            return s.orElse(DEFAULT);
        } catch (Exception ex) {
            LogUtils.getLogger().warn("Orbis Novus: could not read generator-settings", ex);
            return DEFAULT;
        }
    }

    /** A number of a preset as the engine reads it (the parameter's fallback where the preset leaves it out). */
    public static double get(Map<String, Double> preset, String key) {
        if (key.equals("float_min") || key.equals("float_max")) return preset.getOrDefault(key, PARAMS.get(key).fallback());
        return preset.getOrDefault(key, PARAMS.get(key).fallback());
    }

    /** One preset's numbers with these settings: {@code ref} is the preset the values were given against. */
    Map<String, Double> mixed(Map<String, Double> preset, Map<String, Double> ref, int index) {
        Map<String, Double> m = new HashMap<>(preset);
        boolean dry = m.getOrDefault("dry", 0.0) != 0;
        values.forEach((k, v) -> {
            if (WORLD.contains(k)) return;
            if (dry && (k.equals("sea_level") || k.equals("river") || k.equals("lakes"))) return;
            double own = get(preset, k), was = get(ref, k);
            boolean absolute = preset == ref || k.equals("sea_level") || k.equals("lakes") || k.equals("islands") || k.equals("age")
                    || PARAMS.get(k).off().map(o -> o.doubleValue() == v.doubleValue() || o == own || o == was).orElse(false) || was == 0;
            Param p = PARAMS.get(k);
            m.put(k, absolute ? v : p.clamp(own * v / was));
        });
        if (index >= 0 && mix.containsKey(partStyle(preset))) m.put("weight", mix.get(partStyle(preset)));
        return m;
    }

    /** The style's sea level with these settings (a dry style has none). */
    public int seaLevel(int styleSea) {
        return styleSea <= -64 ? styleSea : values.getOrDefault("sea_level", (double) styleSea).intValue();
    }

    /** The style's biome source with the new sea level, read from the source itself (it knows the style's sea). */
    public BiomeSource apply(BiomeSource b) {
        return b instanceof TerrainBiomeSource t ? apply(b, t.sea) : b;
    }

    /** The style's biome source with the new sea level and the latitude bands, if any. */
    public BiomeSource apply(BiomeSource b, int styleSea) {
        if (!(b instanceof TerrainBiomeSource t)) return b;
        int sea = seaLevel(styleSea);
        double lat = values.getOrDefault("latitude", 0.0);
        TerrainBiomeSource out = sea != styleSea ? t.withSea(sea) : t;
        return lat > 0 ? out.withLatitude(lat) : out;
    }

    /** How much old buried civilization shows through (0 none .. 1 a lot). */
    public double ruins() {
        return values.getOrDefault("ruins", 0.0);
    }

    /** The style's noise settings with these applied: engine presets, sea level, and the beach bands round it. */
    public NoiseGeneratorSettings apply(NoiseGeneratorSettings s) {
        if (sameLand()) return s;
        int oldSea = s.seaLevel(), sea = seaLevel(oldSea);
        // 26.3 routers name their functions: walk through the references (inlined) to the engines
        DfRewriteRule[] engines = new DfRewriteRule[1];
        engines[0] = f -> {
            f = DfRewriteRule.INLINE_REFERENCE.rewrite(f);
            if (f instanceof EngineFunction e) {
                if (e.mix().isEmpty()) return new EngineFunction(mixed(e.preset(), e.preset(), -1), e.mix(), e.region(), e.output(), e.seed());
                List<Map<String, Double>> mix = new ArrayList<>();
                for (int j = 0; j < e.mix().size(); j++) mix.add(mixed(e.mix().get(j), e.mix().get(0), j));
                return new EngineFunction(e.preset(), mix, region.orElse(e.region()), e.output(), e.seed());
            }
            return f.rewriteChildren(engines[0]);
        };
        // continents is (surface - sea level) / 128: the sea level there is a constant next to the engine's height
        DfRewriteRule[] seaShift = new DfRewriteRule[1];
        seaShift[0] = f -> {
            f = DfRewriteRule.INLINE_REFERENCE.rewrite(f);
            if (f instanceof ConstantFunction c && c.value() == -oldSea) return new ConstantFunction(-sea);
            return f.rewriteChildren(seaShift[0]);
        };
        NoiseRouter r = s.noiseRouter();
        DensityFunction continents = engines[0].rewrite(r.continents());
        NoiseRouter router = new NoiseRouter(engines[0].rewrite(r.temperature()), engines[0].rewrite(r.vegetation()),
                sea != oldSea ? seaShift[0].rewrite(continents) : continents, engines[0].rewrite(r.erosion()),
                engines[0].rewrite(r.depth()), engines[0].rewrite(r.ridges()), engines[0].rewrite(r.chunkSurfaceLevel()),
                engines[0].rewrite(r.finalDensity()));
        Optional<Aquifer.Config> aquifers = s.aquifers().map(a -> new Aquifer.Config(engines[0].rewrite(a.barrierNoise()),
                engines[0].rewrite(a.fluidLevelFloodednessNoise()), engines[0].rewrite(a.fluidLevelSpreadNoise()),
                engines[0].rewrite(a.lavaNoise()), engines[0].rewrite(a.exclusion()), engines[0].rewrite(a.surfaceLevel())));
        return new NoiseGeneratorSettings(s.noiseSettings(), s.defaultBlock(), s.defaultFluid(), router,
                sea != oldSea ? Holder.direct(shiftBands(s.materialRule().value(), oldSea, sea)) : s.materialRule(),
                s.spawnTarget(), sea, s.disableMobGeneration(), aquifers, s.useLegacyRandomSource(), s.debugFunctions());
    }

    /** The material rule with every absolute height within 16 of the old sea level moved with it (beaches, shores). */
    static MaterialRule shiftBands(MaterialRule rule, int oldSea, int sea) {
        // biome conditions name registry entries: the server's registries, when there is one, encode them
        net.minecraft.server.MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        com.mojang.serialization.DynamicOps<JsonElement> ops = server == null ? JsonOps.INSTANCE
                : net.minecraft.resources.RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        JsonElement json = MaterialRule.DIRECT_CODEC.encodeStart(ops, rule).result().orElse(null);
        if (json == null) return rule;   // the style's own bands, unshifted, rather than no world
        shift(json, oldSea, sea);
        return MaterialRule.DIRECT_CODEC.parse(ops, json).result().orElse(rule);
    }

    private static void shift(JsonElement e, int oldSea, int sea) {
        if (e.isJsonArray()) {
            e.getAsJsonArray().forEach(v -> shift(v, oldSea, sea));
        } else if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            if (o.size() == 1 && o.has("absolute") && o.get("absolute").isJsonPrimitive()) {
                int y = o.get("absolute").getAsInt();
                if (Math.abs(y - oldSea) <= 16) o.addProperty("absolute", y + sea - oldSea);
                return;
            }
            o.entrySet().forEach(en -> shift(en.getValue(), oldSea, sea));
        }
    }
}
