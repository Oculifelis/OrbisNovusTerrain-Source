package com.orbisnovus.terrain.client;

import com.orbisnovus.terrain.OrbisNovusTerrain;
import com.orbisnovus.terrain.TerrainSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Test aid, off unless the game runs with {@code -Dorbisnovus.shots=true}: from the title screen it opens Create
 * World with the Orbis Novus world type, then its Customize screen, saves a screenshot of every page (and of the
 * Skyreach style, the Presets screen and Custom Mix's Mix page) into screenshots/, and quits.
 */
@EventBusSubscriber(modid = OrbisNovusTerrain.MOD_ID, value = Dist.CLIENT)
public final class ScreenShots {
    private static final boolean ON = Boolean.getBoolean("orbisnovus.shots");
    private static final int EVERY = 30;   // ticks per shot, so each screen has drawn a few frames first
    private static int tick, step;
    private static TerrainScreen screen;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ON) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.overlay() != null) return;
        tick++;
        if (step == 0) {
            if (mc.gui.screen() instanceof TitleScreen && tick > 40) {
                CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(new TitleScreen()));
                step = 1;
            }
            return;
        }
        if (step == 1) {
            if (!(mc.gui.screen() instanceof CreateWorldScreen cws)) return;
            WorldCreationUiState ui = cws.getUiState();
            ui.getNormalPresetList().stream().filter(t -> t.preset() != null && t.preset().unwrapKey()
                    .map(k -> k.identifier().getPath().equals(OrbisNovusTerrain.WORLD_TYPE)).orElse(false))
                    .findFirst().ifPresent(ui::setWorldType);
            screen = new TerrainScreen(cws, ui.getSettings());
            mc.gui.setScreen(screen);
            step = 2;
            tick = 0;
            return;
        }
        if (tick % EVERY != 0) return;
        int k = step - 2;
        if (k < TerrainSettings.PAGES) {
            shot(mc, "orbisnovus_customize_" + k);
            screen.showPage(Math.min(k + 1, TerrainSettings.PAGES - 1));
        } else if (k == TerrainSettings.PAGES) {
            screen.showPage(0);
            screen.use(TerrainSettings.DEFAULT.withStyle("skyreach"));
        } else if (k == TerrainSettings.PAGES + 1) {
            shot(mc, "orbisnovus_customize_skyreach");
            mc.gui.setScreen(new TerrainPresetsScreen(screen));
        } else if (k == TerrainSettings.PAGES + 2) {
            shot(mc, "orbisnovus_presets");
            mc.gui.setScreen(screen);
            screen.use(TerrainSettings.DEFAULT.withStyle("custom_mix"));
            screen.showPage(TerrainSettings.MIX);
        } else if (k == TerrainSettings.PAGES + 3) {
            shot(mc, "orbisnovus_customize_custom_mix");
        } else {
            mc.stop();
        }
        step++;
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name + ".png", mc.gameRenderer.mainRenderTarget(), 1, c -> {});
    }

    private ScreenShots() {
    }
}
