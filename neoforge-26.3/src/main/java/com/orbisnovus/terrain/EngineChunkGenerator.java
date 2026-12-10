package com.orbisnovus.terrain;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.orbisnovus.terrain.core.Engine;
import com.orbisnovus.terrain.core.TerrainSource;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.HolderSet;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import org.jspecify.annotations.Nullable;

/**
 * {@code orbisnovus_terrain:engine}: the game's noise generator (so aquifers, caves, ore veins, structures and mods
 * that expect a NoiseBasedChunkGenerator keep working) with the tile engine's water on top. Rivers and lakes above
 * sea level aren't the aquifer's sea; from 26.3 noise, surface and carvers are one step, so the water goes in after
 * it, over ground whose grass turns to dirt beneath it.
 *
 * <p>{@code terrain} holds what the Customize screen (or a server's generator-settings) changed on top of the
 * style's preset ({@link TerrainSettings}): the generator is made from the style's biome source and noise settings
 * with those applied, and saves the style's own beside them. A world saved without it (made before there was one)
 * reads server.properties once, as a new server world does.
 */
public class EngineChunkGenerator extends NoiseBasedChunkGenerator {
    public static final MapCodec<EngineChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(g -> g.baseBiomes),
            NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(g -> g.baseSettings),
            TerrainSettings.CODEC.optionalFieldOf("terrain").forGetter(g -> Optional.of(g.terrain))
    ).apply(i, i.stable((b, s, t) -> new EngineChunkGenerator(b, s, t.orElseGet(TerrainSettings::fallback)))));
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState DIRT = Blocks.DIRT.defaultBlockState();
    private final Map<RandomState, TerrainSource> engines = new WeakHashMap<>();

    private final BiomeSource baseBiomes;
    private final Holder<NoiseGeneratorSettings> baseSettings;
    private final TerrainSettings terrain;
    private final Map<Holder<Biome>, BiomeGenerationSettings> trimmed = new ConcurrentHashMap<>();
    /** The game's own biome settings getter, once routeDecoration has put the trimmed one in its place. */
    private java.util.function.Function<Holder<Biome>, BiomeGenerationSettings> plain;

    public EngineChunkGenerator(BiomeSource biomeSource, Holder<NoiseGeneratorSettings> settings) {
        this(biomeSource, settings, TerrainSettings.DEFAULT);
    }

    public EngineChunkGenerator(BiomeSource biomeSource, Holder<NoiseGeneratorSettings> settings, TerrainSettings terrain) {
        // nothing here reads the settings holder: a server's generator-settings arrive while the presets load,
        // before it is bound
        super(terrain.apply(biomeSource),
                terrain.sameLand() ? settings : new AppliedSettings(settings, terrain));
        this.baseBiomes = biomeSource;
        this.baseSettings = settings;
        this.terrain = terrain;
        routeDecoration();
    }

    /**
     * With a feature group turned off, the game's own per-chunk feature lists come from the trimmed settings too, so
     * features that skip the biome check (Create's zinc, some other modded ores) stay out as well. ChunkGenerator holds
     * one Function, its biome settings getter; it is found by type, which works under every loader's names.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void routeDecoration() {
        if (terrain.off().isEmpty()) return;
        try {
            for (java.lang.reflect.Field fd : net.minecraft.world.level.chunk.ChunkGenerator.class.getDeclaredFields()) {
                if (fd.getType() == java.util.function.Function.class && !java.lang.reflect.Modifier.isStatic(fd.getModifiers())) {
                    fd.setAccessible(true);
                    plain = (java.util.function.Function) fd.get(this);
                    fd.set(this, (java.util.function.Function<Holder<Biome>, BiomeGenerationSettings>) this::getBiomeGenerationSettings);
                    return;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // the biome check alone then keeps the group out, as before
        }
    }

    /** This style's generator with other settings. */
    public EngineChunkGenerator with(TerrainSettings t) {
        return new EngineChunkGenerator(baseBiomes, baseSettings, t);
    }

    public TerrainSettings terrain() {
        return terrain;
    }

    /** The style's own noise settings, before {@link #terrain}. */
    public Holder<NoiseGeneratorSettings> baseSettings() {
        return baseSettings;
    }

    /** The style's engine as its noise settings give it (unseeded: its numbers, not its terrain), or null. */
    public @Nullable EngineFunction engineFunction() {
        EngineFunction[] found = new EngineFunction[1];
        DfRewriteRule[] walk = new DfRewriteRule[1];
        walk[0] = f -> {
            f = DfRewriteRule.INLINE_REFERENCE.rewrite(f);
            if (f instanceof EngineFunction ef) {
                if (found[0] == null) found[0] = ef;
                return f;
            }
            return f.rewriteChildren(walk[0]);
        };
        walk[0].rewrite(baseSettings.value().noiseRouter().finalDensity());
        return found[0];
    }

    /**
     * A biome's features as this world has them: all of them, unless the settings turn a group off (that decoration
     * step left empty). The biome check every placed feature makes asks this, so the group then never places.
     */
    @Override
    public BiomeGenerationSettings getBiomeGenerationSettings(Holder<Biome> biome) {
        BiomeGenerationSettings s = plain != null ? plain.apply(biome) : super.getBiomeGenerationSettings(biome);
        if (terrain.off().isEmpty()) return s;
        return trimmed.computeIfAbsent(biome, b -> {
            List<HolderSet<PlacedFeature>> f = new ArrayList<>(s.features());
            for (String g : terrain.off()) {
                int step = switch (g) {
                    case "vegetation" -> GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
                    case "ores" -> GenerationStep.Decoration.UNDERGROUND_ORES.ordinal();
                    default -> GenerationStep.Decoration.LAKES.ordinal();
                };
                if (step < f.size()) f.set(step, HolderSet.direct());
            }
            List<Holder<net.minecraft.world.level.levelgen.carver.WorldCarver>> carvers = new ArrayList<>();
            s.getCarvers().forEach(carvers::add);
            return new BiomeGenerationSettings(HolderSet.direct(carvers), f);
        });
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    /** Every world's engine by its RandomState, for the surface rules (they get the state, not the generator). */
    private static final Map<RandomState, TerrainSource> BY_STATE = java.util.Collections.synchronizedMap(new WeakHashMap<>());

    /** The engine of the world a surface rule runs for (set once its generator has asked: before any surface). */
    public static TerrainSource sourceFor(RandomState state) {
        return state == null ? null : BY_STATE.get(state);
    }

    /** The engine behind this world's router (found once per RandomState), or null if the settings use none. */
    public @Nullable TerrainSource engine(RandomState state) {
        synchronized (engines) {
            if (engines.containsKey(state)) return engines.get(state);
        }
        EngineFunction[] found = new EngineFunction[1];
        DfRewriteRule[] walk = new DfRewriteRule[1];
        walk[0] = f -> {
            f = DfRewriteRule.INLINE_REFERENCE.rewrite(f);
            if (f instanceof EngineFunction ef) {
                if (found[0] == null) found[0] = ef;
                return f;
            }
            return f.rewriteChildren(walk[0]);
        };
        walk[0].rewrite(generatorSettings().value().noiseRouter().finalDensity());
        TerrainSource src = null;
        if (found[0] != null) {
            // the density output varies on every axis, so the compiler hands back the function's own sampler
            EngineFunction ef = found[0];
            DensitySampler s = state.getSampler(new EngineFunction(ef.preset(), ef.mix(), ef.region(),
                    TerrainFunctions.Output.DENSITY, ef.seed()));
            if (s instanceof EngineFunction.Sampler es) src = es.source;
        }
        synchronized (engines) {
            engines.put(state, src);
            if (src != null) BY_STATE.put(state, src);
        }
        return src;
    }

    /**
     * Where the terrain is a plain heightmap (no floating islands), heights come straight from the engine instead of
     * walking the noise column: structures and features ask for them constantly. Caves that break the surface are
     * the one thing this misses, as for vanilla's own estimate.
     *
     * <p>On the server thread (structure searches such as /locate ask hundreds of far columns there) heights are
     * the engine's estimate, which never builds a tile ({@link TerrainSource#estimate}); floating islands are left
     * out of it. Chunk generation runs elsewhere and keeps the exact heights.
     */
    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState randomState) {
        TerrainSource e = engine(randomState);
        boolean quick = e != null && onServerThread();
        if (e == null || e.has3d() && !quick) return super.getBaseHeight(x, z, type, level, randomState);
        Engine.Column c = quick ? e.estimate(x, z) : e.column(x, z);
        int ground = Math.max(level.getMinY(), Math.min(level.getMaxY() + 1, (int) Math.ceil(c.height())));
        boolean fluids = type != Heightmap.Types.OCEAN_FLOOR && type != Heightmap.Types.OCEAN_FLOOR_WG;
        if (!fluids) return ground;
        int water = c.water() != Engine.Column.NO_WATER ? c.water() : ground <= getSeaLevel() - 1 && !isDry() ? getSeaLevel() - 1 : Integer.MIN_VALUE;
        return Math.max(ground, water + 1);
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState randomState) {
        TerrainSource e = engine(randomState);
        if (e == null || !onServerThread()) return super.getBaseColumn(x, z, level, randomState);
        int ground = getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, randomState);
        int top = getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, randomState);
        BlockState[] states = new BlockState[level.getHeight()];
        BlockState solid = generatorSettings().value().defaultBlock(), fluid = generatorSettings().value().defaultFluid();
        for (int k = 0; k < states.length; k++) {
            int y = level.getMinY() + k;
            states[k] = y < ground ? solid : y < top ? fluid : Blocks.AIR.defaultBlockState();
        }
        return new NoiseColumn(level.getMinY(), states);
    }

    private static boolean onServerThread() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        return server != null && server.isSameThread();
    }

    private boolean isDry() {
        return generatorSettings().value().seaLevel() <= -64;
    }


    /** After the biomes' own features: the ruins the Customize screen asks for ({@link Ruins}). */
    @Override
    public void applyBiomeDecoration(net.minecraft.world.level.WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager) {
        super.applyBiomeDecoration(level, chunk, structureManager);
        if (terrain.ruins() > 0) Ruins.place(level, chunk, terrain.ruins());
    }

    @Override
    public CompletableFuture<ChunkAccess> buildTerrain(ChunkAccess chunk, Blender blender, RandomState randomState,
                                                       StructureManager structureManager, BiomeManager biomeManager,
                                                       @Nullable WorldGenRegion carverBiomeRegion, Set<Holder<Biome>> possibleBiomes) {
        TerrainSource e = engine(randomState);
        if (e == null) return super.buildTerrain(chunk, blender, randomState, structureManager, biomeManager, carverBiomeRegion, possibleBiomes);
        if (carverBiomeRegion != null) {
            // the game carves a chunk with the carvers of every chunk within 8, each taken from that chunk's biome at
            // y = 0, which here is often a modded cave biome (some carve huge caves up to y 180 and hole the ground).
            // Each chunk keeps the first answer it is given, so this gives them all their surface biome first.
            BiomeResolver biomes = getBiomeSource().createUncachedResolver(randomState);
            ChunkPos at = chunk.getPos();
            for (int dz = -8; dz <= 8; dz++) {
                for (int dx = -8; dx <= 8; dx++) {
                    ChunkPos c = new ChunkPos(at.x() + dx, at.z() + dz);
                    carverBiomeRegion.getChunk(c.x(), c.z()).carverBiome(() -> getBiomeGenerationSettings(biomes.getNoiseBiome(
                            QuartPos.fromBlock(c.getMinBlockX()), QuartPos.fromBlock((int) e.column(c.getMiddleBlockX(), c.getMiddleBlockZ()).height()),
                            QuartPos.fromBlock(c.getMinBlockZ()))));
                }
            }
        }
        return super.buildTerrain(chunk, blender, randomState, structureManager, biomeManager, carverBiomeRegion, possibleBiomes)
                .thenApply(done -> addWater(done, e));
    }

    private static ChunkAccess addWater(ChunkAccess chunk, TerrainSource e) {
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                Engine.Column c = e.column(x0 + dx, z0 + dz);
                if (c.water() == Engine.Column.NO_WATER) continue;
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, dx, dz);
                if (top >= c.water()) continue;
                pos.set(x0 + dx, top, z0 + dz);
                BlockState bed = chunk.getBlockState(pos);
                if (bed.is(Blocks.GRASS_BLOCK) || bed.is(Blocks.MYCELIUM) || bed.is(Blocks.PODZOL)) chunk.setBlockState(pos, DIRT);
                for (int y = top + 1; y <= c.water(); y++) {
                    pos.set(x0 + dx, y, z0 + dz);
                    if (chunk.getBlockState(pos).isAir()) chunk.setBlockState(pos, WATER);
                }
                markSteps(chunk, e, c, x0 + dx, z0 + dz, top);
            }
        }
        return chunk;
    }

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /**
     * Water standing over a lower neighbour (a river's step down a slope, a lake's edge above a river) would keep a
     * bare face of still water over the drop. Those blocks are marked for the chunk's post-processing, where the game
     * ticks them as it does an aquifer's, so the water pours down the step.
     */
    private static void markSteps(ChunkAccess chunk, TerrainSource e, Engine.Column c, int x, int z, int top) {
        int low = c.water();
        for (int[] d : SIDES) {
            Engine.Column n = e.column(x + d[0], z + d[1]);
            low = Math.min(low, Math.max(n.water(), (int) Math.ceil(n.height()) - 1));
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = Math.max(top, low) + 1; y <= c.water(); y++) {
            pos.set(x, y, z);
            if (chunk.getBlockState(pos).is(Blocks.WATER)) chunk.markPosForPostProcessing(pos);
        }
    }
}
