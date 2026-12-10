package com.orbisnovus.terrain.client;

import com.orbisnovus.terrain.EngineChunkGenerator;
import com.orbisnovus.terrain.OrbisNovusTerrain;
import com.orbisnovus.terrain.TerrainSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.DoubleConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.presets.WorldPreset;

/**
 * The Orbis Novus world type's Customize screen, laid out like the old Customized world screen: pages of sliders
 * (Basic, Mountains & Erosion, Water, Mix, Advanced, Features), named presets, Randomize, copy and paste of the settings as
 * JSON, Defaults, Done and Cancel. Each style is one of the hidden per-style world presets, whose overworld
 * generator it copies; the sliders are {@link TerrainSettings#PARAMS} over that style's own numbers.
 */
public class TerrainScreen extends Screen {
    static final String NS = OrbisNovusTerrain.MOD_ID;
    static final String CUSTOM_MIX = "custom_mix";
    private static final int COL = 150, ROW = 24;
    private final CreateWorldScreen parent;
    private final List<Style> styles = new ArrayList<>();
    Style style;
    TerrainSettings settings;
    private boolean structures;
    private int page;

    /** One choosable style: its world preset, the engine generator that preset makes, and that engine's numbers. */
    record Style(String id, Holder<WorldPreset> preset, EngineChunkGenerator generator, Map<String, Double> numbers,
                 List<Map<String, Double>> parts, int sea) {
        Component name() {
            return Component.translatable("generator." + NS + "." + id);
        }

        boolean dry() {
            return sea <= -64;
        }

        double value(String key) {
            return key.equals("sea_level") ? sea : TerrainSettings.get(parts.isEmpty() ? numbers : parts.get(0), key);
        }
    }

    public TerrainScreen(CreateWorldScreen parent, WorldCreationContext context) {
        super(Component.translatable("generator." + NS + ".orbis_novus"));
        this.parent = parent;
        var presets = context.worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET);
        for (String id : OrbisNovusTerrain.STYLES) {
            presets.get(ResourceKey.create(Registries.WORLD_PRESET, ResourceLocation.fromNamespaceAndPath(NS, id)))
                    .ifPresent(p -> p.value().overworld().ifPresent(dim -> {
                        if (dim.generator() instanceof EngineChunkGenerator g && g.engineFunction() != null) {
                            var e = g.engineFunction();
                            styles.add(new Style(id, p, g, e.preset(), e.mix(), g.baseSettings().value().seaLevel()));
                        }
                    }));
        }
        EngineChunkGenerator now = context.selectedDimensions().overworld() instanceof EngineChunkGenerator g ? g : null;
        style = styles.stream().filter(s -> now != null && s.generator.baseSettings().is(now.baseSettings().unwrapKey().orElseThrow()))
                .findFirst().orElse(styles.isEmpty() ? null : styles.get(0));
        settings = now != null ? now.terrain() : TerrainSettings.DEFAULT;
        structures = parent.getUiState().isGenerateStructures();
    }

    Style style(String id) {
        return styles.stream().filter(s -> s.id.equals(id)).findFirst().orElse(null);
    }

    List<Style> styles() {
        return styles;
    }

    @Override
    protected void init() {
        if (style == null) {
            addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose()).bounds(width / 2 - 75, height - 28, 150, 20).build());
            return;
        }
        int left = width / 2 - COL - 5, right = width / 2 + 5, top = 40;
        List<String> keys = new ArrayList<>();
        TerrainSettings.PARAMS.values().forEach(p -> {
            if (p.page() == page && usable(p.key())) keys.add(p.key());
        });
        if (page == TerrainSettings.BASIC) {
            addRenderableWidget(CycleButton.builder(Style::name).withValues(styles).withInitialValue(style)
                    .create(left, top, COL, 20, Component.translatable(NS + ".screen.style"), (b, s) -> {
                        style = s;
                        settings = TerrainSettings.DEFAULT;
                        rebuildWidgets();
                    }));
            for (int j = 0; j < keys.size(); j++) addRenderableWidget(knob(keys.get(j), right, top + j * ROW));
        } else if (page == TerrainSettings.MIX) {
            // Custom Mix's fifteen styles in three narrower columns of five; Patchwork Earth's parts in two
            int n = style.parts.size();
            boolean three = n > 10;
            for (int j = 0; j < n; j++) {
                int x = three ? width / 2 - 155 + j % 3 * 104 : j % 2 == 0 ? left : right;
                addRenderableWidget(weight(j, x, top + (three ? j / 3 * (ROW - 2) : j / 2 * ROW), three ? 102 : COL));
            }
            if (n > 0) {
                double region = settings.region().orElse(style.generator.engineFunction().region());
                // the region knob: between Previous and Next under three columns; else the free right-hand slot after
                // an odd part count, or a row of its own
                int x = three ? width / 2 - 50 : n % 2 == 1 ? right : left, y = three ? height - 76 : top + n / 2 * ROW;
                addRenderableWidget(new Knob(x, y, three ? 100 : COL, Component.translatable(NS + ".screen.region"), 600, 8000, 100, region,
                        v -> Component.literal((int) v + ""), v -> settings = settings.withMix(settings.mix(),
                        v == style.generator.engineFunction().region() ? Optional.empty() : Optional.of(v))));
            }
        } else {
            // on the Features page the knobs (latitude bands, ruins) go under the two rows of toggles
            int skip = page == TerrainSettings.FEATURES_PAGE ? 2 : 0;
            for (int j = 0; j < keys.size(); j++) addRenderableWidget(knob(keys.get(j), j % 2 == 0 ? left : right, top + (j / 2 + skip) * ROW));
            if (page == TerrainSettings.FEATURES_PAGE) {
                // what generates on the land: each biome's own features, by group, and the structures (the world's
                // own Generate Structures option, shown here too)
                int y = top, j = 0;
                for (String f : TerrainSettings.FEATURES) {
                    addRenderableWidget(CycleButton.onOffBuilder(settings.has(f)).create(j % 2 == 0 ? left : right, y + j / 2 * ROW,
                            COL, 20, Component.translatable(NS + ".screen.feature." + f), (b, on) -> settings = settings.with(f, on)));
                    j++;
                }
                addRenderableWidget(CycleButton.onOffBuilder(structures).create(j % 2 == 0 ? left : right, y + j / 2 * ROW,
                        COL, 20, Component.translatable(NS + ".screen.feature.structures"), (b, on) -> structures = on));
            }
        }
        int b3 = height - 28, b2 = b3 - 24, b1 = b2 - 24, cx = width / 2;
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.previous"), b -> turn(-1)).bounds(cx - 155, b1, 100, 20).build()).active = page > 0;
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.next"), b -> turn(1)).bounds(cx + 55, b1, 100, 20).build()).active = page < TerrainSettings.PAGES - 1;
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.presets"), b -> minecraft.setScreen(new TerrainPresetsScreen(this))).bounds(cx - 155, b2, 74, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.randomize"), b -> randomize()).bounds(cx - 77, b2, 74, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.copy"), b -> minecraft.keyboardHandler.setClipboard(settings.withStyle(style.id).toJson())).bounds(cx + 3, b2, 74, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.paste"), b -> paste()).bounds(cx + 81, b2, 74, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(NS + ".screen.defaults"), b -> {
            settings = TerrainSettings.DEFAULT;
            structures = true;
            rebuildWidgets();
        }).bounds(cx - 155, b3, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> {
            apply();
            onClose();
        }).bounds(cx - 50, b3, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose()).bounds(cx + 55, b3, 100, 20).build());
    }

    /** A number this style has a use for: no sea, rivers or lakes on a dry world. */
    private boolean usable(String key) {
        return !(style.dry() && (key.equals("sea_level") || key.equals("river") || key.equals("lakes") || key.equals("islands")));
    }

    void showPage(int p) {
        page = Math.max(0, Math.min(TerrainSettings.PAGES - 1, p));
        rebuildWidgets();
    }

    private void turn(int by) {
        page = Math.max(0, Math.min(TerrainSettings.PAGES - 1, page + by));
        rebuildWidgets();
    }

    private AbstractSliderButton knob(String key, int x, int y) {
        TerrainSettings.Param p = TerrainSettings.PARAMS.get(key);
        double own = style.value(key);
        double v = settings.values().getOrDefault(key, own);
        Component label = Component.translatable(NS + ".param." + key);
        double max = p.off().isPresent() ? p.max() + p.step() : p.max();
        return new Knob(x, y, label, p.min(), max, p.step(), p.off().isPresent() && v == p.off().get() ? max : v, n -> {
            if (p.off().isPresent() && n >= max) return Component.translatable(NS + ".screen.off");
            return Component.literal(p.step() >= 1 ? String.valueOf((int) n) : String.format("%.3f", n).replaceAll("0+$", "").replaceAll("\\.$", ""));
        }, n -> {
            double val = p.off().isPresent() && n >= max ? p.off().get() : n;
            settings = settings.with(key, val == own ? Optional.empty() : Optional.of(val));
        });
    }

    /** A part's weight: saved by the style the part stands for, so copied settings name it plainly. */
    private AbstractSliderButton weight(int j, int x, int y, int w) {
        Map<String, Double> part = style.parts.get(j);
        String id = TerrainSettings.partStyle(part);
        double own = part.getOrDefault("weight", 1.0);
        double v = settings.mix().getOrDefault(id, own);
        // Custom Mix's parts are the styles themselves; Patchwork Earth's are its own kinds of land
        Component label = style.id.equals(CUSTOM_MIX) ? Component.translatable("generator." + NS + "." + id)
                : Component.translatable(NS + ".part." + part.getOrDefault("id", (double) j).intValue());
        return new Knob(x, y, w, label, 0, 5, 0.1, v, n -> Component.literal(String.format("%.1f", n)), n -> {
            Map<String, Double> ws = new java.util.LinkedHashMap<>(settings.mix());
            if (Math.abs(n - own) < 1e-6) ws.remove(id);
            else ws.put(id, n);
            settings = settings.withMix(ws, settings.region());
        });
    }

    private void randomize() {
        Random r = new Random();
        TerrainSettings s = new TerrainSettings("", Map.of(), Map.of(), Optional.empty(), settings.off());
        for (TerrainSettings.Param p : TerrainSettings.PARAMS.values()) {
            if (!usable(p.key()) || p.page() == TerrainSettings.ADVANCED && r.nextInt(3) > 0) continue;
            if (p.key().equals("latitude") && r.nextInt(3) > 0) continue;   // bands a third of the time
            double lo = p.min() + (p.max() - p.min()) * 0.1, hi = p.max() - (p.max() - p.min()) * 0.3;
            if (p.key().equals("sea_level")) {
                lo = 40;
                hi = 90;
            }
            s = s.with(p.key(), Optional.of(p.clamp(lo + r.nextDouble() * (hi - lo))));
        }
        if (!style.parts.isEmpty()) {
            // a mix: each part left out a third of the time, at least two kept
            Map<String, Double> ws = new java.util.LinkedHashMap<>();
            List<String> ids = style.parts.stream().map(TerrainSettings::partStyle).toList();
            for (String id : ids) ws.put(id, r.nextInt(3) == 0 ? 0.0 : Math.round(r.nextDouble() * 50) / 10.0);
            while (ws.values().stream().filter(w -> w > 0).count() < 2) ws.put(ids.get(r.nextInt(ids.size())), 1 + Math.round(r.nextDouble() * 40) / 10.0);
            s = s.withMix(ws, Optional.of(Math.round((1000 + r.nextDouble() * 3000) / 100) * 100.0));
        }
        settings = s;
        rebuildWidgets();
    }

    private void paste() {
        TerrainSettings.fromJson(minecraft.keyboardHandler.getClipboard()).ifPresent(this::use);
    }

    /** Takes settings from a preset or the clipboard, switching to the style they name. */
    void use(TerrainSettings s) {
        Style named = style(s.style());
        if (named != null) style = named;
        settings = s;
        rebuildWidgets();
    }

    private void apply() {
        EngineChunkGenerator g = style.generator.with(settings.withStyle(style.id));
        parent.getUiState().setGenerateStructures(structures);
        parent.getUiState().updateDimensions((registries, dims) ->
                style.preset.value().createWorldDimensions().replaceOverworldGenerator(registries, g));
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float a) {
        super.render(graphics, mouseX, mouseY, a);
        graphics.drawCenteredString(font, title, width / 2, 10, -1);
        if (style == null) {
            graphics.drawCenteredString(font, Component.translatable(NS + ".screen.none"), width / 2, 60, -1);
            return;
        }
        graphics.drawCenteredString(font, Component.translatable(NS + ".screen.page", page + 1, TerrainSettings.PAGES,
                Component.translatable(NS + ".page." + page)), width / 2, 24, 0xFFA0A0A0);
        int left = width / 2 - COL - 5;
        if (page == TerrainSettings.BASIC) {
            int top = 66, size = Math.max(32, Math.min(COL, height - 76 - 30 - top));
            ResourceLocation map = ResourceLocation.fromNamespaceAndPath(NS, "textures/gui/style/" + style.id + ".png");
            graphics.blit(map, left, top, size, size, 0f, 0f, 128, 128, 128, 128);
            graphics.renderOutline(left - 1, top - 1, size + 2, size + 2, 0xFF000000);
            graphics.drawWordWrap(font, Component.translatable("generator." + NS + "." + style.id + ".info"),
                    left, top + size + 4, COL, 0xFFD0D0D0);
        } else if (page == TerrainSettings.MIX && style.parts.isEmpty()) {
            graphics.drawCenteredString(font, Component.translatable(NS + ".screen.no_mix"), width / 2, 60, 0xFFD0D0D0);
        }
    }

    /** A slider over [min, max] that snaps to {@code step}, shows its value after the label and reports changes. */
    static class Knob extends AbstractSliderButton {
        private final Component label;
        private final double min, max, step;
        private final java.util.function.DoubleFunction<Component> show;
        private final DoubleConsumer onChange;

        Knob(int x, int y, Component label, double min, double max, double step, double value,
             java.util.function.DoubleFunction<Component> show, DoubleConsumer onChange) {
            this(x, y, COL, label, min, max, step, value, show, onChange);
        }

        Knob(int x, int y, int w, Component label, double min, double max, double step, double value,
             java.util.function.DoubleFunction<Component> show, DoubleConsumer onChange) {
            super(x, y, w, 20, Component.empty(), (Math.max(min, Math.min(max, value)) - min) / (max - min));
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.show = show;
            this.onChange = onChange;
            updateMessage();
        }

        double current() {
            return Math.max(min, Math.min(max, min + Math.round(value * (max - min) / step) * step));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable(NS + ".screen.knob", label, show.apply(current())));
        }

        @Override
        protected void applyValue() {
            onChange.accept(current());
        }
    }
}
