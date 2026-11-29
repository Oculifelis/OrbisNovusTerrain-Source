package com.orbisnovus.terrain.client;

import com.orbisnovus.terrain.TerrainSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Named settings for the Customize screen: every terrain style as it comes, then a few made from them. */
public class TerrainPresetsScreen extends Screen {
    /** The made-up presets: a name (lang key {@code orbisnovus_terrain.preset.<id>}), a style and its numbers. */
    static final List<TerrainSettings> FUN = List.of(
            fun("sky_teeth", "high_teeth", Map.of("amp", 280.0, "ridge", 0.95, "snowline", 130.0)),
            fun("flatlands", "green_vale", Map.of("amp", 6.0, "erosion", 0.0, "octaves", 3.0)),
            fun("drowned_world", "green_vale", Map.of("sea_level", 100.0)),
            fun("lake_district", "green_vale", Map.of("erosion", 18.0, "k", 0.12, "river", 0.02)),
            fun("endless_canyons", "red_steps", Map.of("terrace", 14.0, "talus", 6.0, "amp", 180.0)),
            fun("shattered_shards", "far_spires", Map.of("warp", 1.9, "ridge", 1.0)),
            fun("sky_archipelago", "skyreach", Map.of("floaters", 3.5)),
            fun("crater_sea", "grey_silence", Map.of("craters", 60.0, "amp", 60.0)));
    private final TerrainScreen parent;

    private static TerrainSettings fun(String name, String style, Map<String, Double> values) {
        return new TerrainSettings(style + "#" + name, values, Map.of(), Optional.empty(), List.of());
    }

    public TerrainPresetsScreen(TerrainScreen parent) {
        super(Component.translatable(TerrainScreen.NS + ".screen.presets"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        List<Button> buttons = new ArrayList<>();
        for (TerrainScreen.Style s : parent.styles()) {
            buttons.add(Button.builder(s.name(), b -> pick(TerrainSettings.DEFAULT.withStyle(s.id()))).build());
        }
        for (TerrainSettings f : FUN) {
            String[] sn = f.style().split("#");
            if (parent.style(sn[0]) == null) continue;
            buttons.add(Button.builder(Component.translatable(TerrainScreen.NS + ".preset." + sn[1]),
                    b -> pick(f.withStyle(sn[0]))).build());
        }
        int cols = 3, w = 120, x0 = width / 2 - (cols * w + (cols - 1) * 4) / 2, y0 = 36;
        for (int j = 0; j < buttons.size(); j++) {
            Button b = buttons.get(j);
            b.setRectangle(w, 20, x0 + j % cols * (w + 4), y0 + j / cols * 24);
            addRenderableWidget(b);
        }
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose()).bounds(width / 2 - 50, height - 28, 100, 20).build());
    }

    private void pick(TerrainSettings s) {
        parent.use(s);
        onClose();
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        graphics.centeredText(font, title, width / 2, 14, -1);
    }
}
