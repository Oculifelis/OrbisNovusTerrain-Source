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
 *
 * <p>With a {@code tour.json} in the game folder it makes a world instead and photographs it: {@code settings} (the
 * Customize screen's JSON, style included), {@code seed}, {@code distance} (render distance), {@code name} and
 * {@code views}, each {@code [x, y, z, yaw, pitch]} with an optional {@code time} of day; then it quits.
 */
@EventBusSubscriber(modid = OrbisNovusTerrain.MOD_ID, value = Dist.CLIENT)
public final class ScreenShots {
    private static final boolean ON = Boolean.getBoolean("orbisnovus.shots");
    private static final int EVERY = 30;   // ticks per shot, so each screen has drawn a few frames first
    private static int tick, step;
    private static TerrainScreen screen;
    private static com.google.gson.JsonObject tour;
    private static int view;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ON) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getOverlay() != null) return;
        tick++;
        if (step == 0 && tick == 1) {
            java.nio.file.Path f = mc.gameDirectory.toPath().resolve("tour.json");
            try {
                if (java.nio.file.Files.exists(f)) tour = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(f)).getAsJsonObject();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            if (tour != null && tour.has("distance")) mc.options.renderDistance().set(tour.get("distance").getAsInt());
            // system properties read when the world first ticks (Tidal Continents' tide: a short cycle, its cost logged)
            if (tour != null && tour.has("props")) tour.getAsJsonObject("props").entrySet().forEach(e -> System.setProperty(e.getKey(), e.getValue().getAsString()));
        }
        if (tour != null) {
            tour(mc);
            return;
        }
        if (step == 0) {
            if (mc.screen instanceof TitleScreen && tick > 40) {
                CreateWorldScreen.openFresh(mc, () -> mc.setScreen(new TitleScreen()));
                step = 1;
            }
            return;
        }
        if (step == 1) {
            if (!(mc.screen instanceof CreateWorldScreen cws)) return;
            WorldCreationUiState ui = cws.getUiState();
            ui.getNormalPresetList().stream().filter(t -> t.preset() != null && t.preset().unwrapKey()
                    .map(k -> k.identifier().getPath().equals(OrbisNovusTerrain.WORLD_TYPE)).orElse(false))
                    .findFirst().ifPresent(ui::setWorldType);
            // the Create World screen's Customize button is live only when a preset editor is registered for the type
            com.mojang.logging.LogUtils.getLogger().info("Orbis Novus shots: world type {}, Customize editor {}", ui.getWorldType().preset() == null ? "none" : ui.getWorldType().preset().unwrapKey().map(Object::toString).orElse("?"), ui.getPresetEditor() != null ? "present" : "missing");
            screen = new TerrainScreen(cws, ui.getSettings());
            mc.setScreen(screen);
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
            mc.setScreen(new TerrainPresetsScreen(screen));
        } else if (k == TerrainSettings.PAGES + 2) {
            shot(mc, "orbisnovus_presets");
            mc.setScreen(screen);
            screen.use(TerrainSettings.DEFAULT.withStyle("custom_mix"));
            screen.showPage(TerrainSettings.MIX);
        } else if (k == TerrainSettings.PAGES + 3) {
            shot(mc, "orbisnovus_customize_custom_mix");
        } else {
            mc.stop();
        }
        step++;
    }

    /** The tour: Create World with tour.json's settings, then each view in turn, a while after the teleport. */
    private static void tour(Minecraft mc) {
        if (step == 0) {
            if (mc.screen instanceof TitleScreen && tick > 40) {
                CreateWorldScreen.openFresh(mc, () -> mc.setScreen(new TitleScreen()));
                step = 1;
            }
        } else if (step == 1) {
            if (!(mc.screen instanceof CreateWorldScreen cws)) return;
            WorldCreationUiState ui = cws.getUiState();
            ui.getNormalPresetList().stream().filter(t -> t.preset() != null && t.preset().unwrapKey()
                    .map(k -> k.identifier().getPath().equals(OrbisNovusTerrain.WORLD_TYPE)).orElse(false))
                    .findFirst().ifPresent(ui::setWorldType);
            ui.setName("wf_tour");
            ui.setSeed(tour.get("seed").getAsString());
            ui.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
            screen = new TerrainScreen(cws, ui.getSettings());
            mc.setScreen(screen);
            step = 2;
        } else if (step == 2) {
            screen.use(TerrainSettings.fromJson(tour.get("settings").toString()).orElseThrow());
            screen.apply();
            screen.onClose();
            step = 3;
        } else if (step == 3) {
            if (!(mc.screen instanceof CreateWorldScreen cws)) return;
            try {
                java.lang.reflect.Method m = CreateWorldScreen.class.getDeclaredMethod("onCreate");
                m.setAccessible(true);
                m.invoke(cws);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            step = 4;
        } else if (step == 4) {
            if (mc.screen instanceof net.minecraft.client.gui.screens.ConfirmScreen c) {   // a warning on the way in: go on
                try {
                    java.lang.reflect.Field f = net.minecraft.client.gui.screens.ConfirmScreen.class.getDeclaredField("callback");
                    f.setAccessible(true);
                    ((it.unimi.dsi.fastutil.booleans.BooleanConsumer) f.get(c)).accept(true);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                return;
            }
            if (mc.level == null || mc.player == null || mc.screen != null || mc.getSingleplayerServer() == null) return;
            mc.options.hideGui = true;
            command(mc, "gamemode spectator @a");
            command(mc, "weather clear");
            step = 5;
            tick = 0;
            view = -1;
        } else {
            com.google.gson.JsonArray views = tour.getAsJsonArray("views");
            int wait = tour.has("wait") ? tour.get("wait").getAsInt() : 300;
            if (view < 0 || tick == wait) {
                if (view >= 0) shot(mc, "orbisnovus_tour_" + tour.get("name").getAsString() + "_" + view);
                view++;
                tick = 0;
                if (view >= views.size()) {
                    mc.stop();
                    return;
                }
                com.google.gson.JsonArray v = views.get(view).getAsJsonArray();
                command(mc, "time set " + (v.size() > 5 ? v.get(5).getAsInt() : 6000));
                command(mc, String.format(java.util.Locale.ROOT, "tp @a %.1f %.1f %.1f %.1f %.1f", v.get(0).getAsDouble(),
                        v.get(1).getAsDouble(), v.get(2).getAsDouble(), v.get(3).getAsDouble(), v.get(4).getAsDouble()));
            }
        }
    }

    private static void command(Minecraft mc, String cmd) {
        var server = mc.getSingleplayerServer();
        server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), cmd));
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name + ".png", mc.getMainRenderTarget(), 1, c -> {});
    }

    private ScreenShots() {
    }
}
