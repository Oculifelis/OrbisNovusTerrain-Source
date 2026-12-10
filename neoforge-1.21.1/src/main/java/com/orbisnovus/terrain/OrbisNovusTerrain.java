package com.orbisnovus.terrain;

import com.mojang.serialization.MapCodec;
import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers the terrain density functions (orbisnovus_terrain:engine is the tile engine of mods/terrain-core, whose
 * sources this build compiles in), the engine chunk generator, the biome source and three surface rules (1.21.1: the natural
 * features of the 26.x builds are not ported). The world types themselves are data:
 * data/orbisnovus_terrain/worldgen/{noise_settings,world_preset}/*.json. Only orbis_novus (Patchwork Earth) is in the
 * minecraft:normal world preset tag, so one Orbis Novus entry shows on the World Type button; its Customize screen
 * ({@code client.TerrainScreen}) switches style and changes the numbers, saved with the world ({@link TerrainSettings}).
 */
@Mod(OrbisNovusTerrain.MOD_ID)
public class OrbisNovusTerrain {
    public static final String MOD_ID = "orbisnovus_terrain";
    /** The one world type on the World Type button; its Customize screen picks among the styles. */
    public static final String WORLD_TYPE = "orbis_novus";
    /**
     * The styles (hidden world presets of their own, each a template the Customize screen copies and a level-type a
     * server can name); Patchwork Earth, the world type's own, first.
     */
    public static final List<String> STYLES = List.of("patchwork_earth", "custom_mix", "green_vale", "high_teeth", "red_steps",
            "warm_shoals", "skyreach", "far_spires", "grey_silence", "painted_stillness", "verdigris_reach",
            "folded_world", "tidal_continents", "shattered_plates", "sinkhole_karst", "ribbon_rivers", "the_bowl");
    private static final DeferredRegister<MapCodec<? extends DensityFunction>> FUNCTIONS =
            DeferredRegister.create(Registries.DENSITY_FUNCTION_TYPE, MOD_ID);
    private static final DeferredRegister<MapCodec<? extends BiomeSource>> BIOME_SOURCES =
            DeferredRegister.create(Registries.BIOME_SOURCE, MOD_ID);
    private static final DeferredRegister<MapCodec<? extends SurfaceRules.RuleSource>> RULES =
            DeferredRegister.create(Registries.MATERIAL_RULE, MOD_ID);
    private static final DeferredRegister<MapCodec<? extends ChunkGenerator>> GENERATORS =
            DeferredRegister.create(Registries.CHUNK_GENERATOR, MOD_ID);

    static {
        FUNCTIONS.register("terrain", () -> TerrainFunctions.Terrain.MAP_CODEC);
        FUNCTIONS.register("floaters", () -> TerrainFunctions.Floaters.MAP_CODEC);
        FUNCTIONS.register("engine", () -> EngineFunction.MAP_CODEC);
        GENERATORS.register("engine", () -> EngineChunkGenerator.CODEC);
        BIOME_SOURCES.register("terrain", () -> TerrainBiomeSource.CODEC);
        RULES.register("mix", () -> TerrainRules.Mix.MAP_CODEC);
        RULES.register("bands", () -> TerrainRules.Bands.MAP_CODEC);
        RULES.register("modded_surfaces", () -> TerrainRules.ModdedSurfaces.MAP_CODEC);
        RULES.register("by_preset", () -> TerrainRules.ByPreset.MAP_CODEC);
        RULES.register("strata", () -> TerrainRules.Strata.MAP_CODEC);
        RULES.register("lava_cracks", () -> TerrainRules.LavaCracks.MAP_CODEC);
    }

    public OrbisNovusTerrain(IEventBus modBus) {
        // Tidal Continents' tide, on the server after each level tick
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.LevelTickEvent.Post e) -> {
            if (e.getLevel() instanceof net.minecraft.server.level.ServerLevel level) Tides.tick(level);
        });
        FUNCTIONS.register(modBus);
        BIOME_SOURCES.register(modBus);
        GENERATORS.register(modBus);
        RULES.register(modBus);
    }
}
