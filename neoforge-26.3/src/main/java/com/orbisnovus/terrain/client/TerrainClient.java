package com.orbisnovus.terrain.client;

import com.orbisnovus.terrain.OrbisNovusTerrain;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterPresetEditorsEvent;

/** The Orbis Novus world type's Customize button opens {@link TerrainScreen}. */
@EventBusSubscriber(modid = OrbisNovusTerrain.MOD_ID, value = Dist.CLIENT)
public final class TerrainClient {
    @SubscribeEvent
    public static void editors(RegisterPresetEditorsEvent event) {
        event.register(ResourceKey.create(Registries.WORLD_PRESET, Identifier.fromNamespaceAndPath(OrbisNovusTerrain.MOD_ID,
                OrbisNovusTerrain.WORLD_TYPE)), TerrainScreen::new);
    }

    private TerrainClient() {
    }
}
