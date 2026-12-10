package com.orbisnovus.terrain.core;

import java.util.List;
import java.util.Map;

/**
 * One terrain preset: the PRESETS table of worldforge/terrain.py, as the exporter writes it
 * (data/orbisnovus_terrain/orbisnovus/presets/&lt;name&gt;.json). Unset fields keep the "rolling" defaults.
 * {@code lakes} (0..1, the Customize screen's) thins out the lakes: at 1 all of them, lower keeps only the deeper ones,
 * 0 none.
 *
 * <p>The 1.1 stamps, all 0 (off) unless a preset sets them: {@code folds} (rock layers folded this many blocks up and
 * down, {@code fold_wave} blocks apart; cliffs step along the layers), {@code tide} (blocks of tide over shallow
 * flats), {@code plates} (tilted slabs about this many blocks across, lava in the cracks), {@code sinkholes} (per
 * 384 x 384 blocks), {@code ribbons} (raised rivers on stone walls; more is denser), {@code bowl} (how far the land
 * rises towards the rim, blocks). {@code age} (0 young and jagged .. 1 ancient and rolling; 0.5 leaves the preset as
 * it is) reshapes the mountain numbers ({@link #aged}).
 */
public record Preset(String name, double scale, int octaves, double warp, double ridge, double base, double amp,
                     double power, int erosion, double k, double talus, double terrace, boolean islands,
                     double river, double cells, double craters, double spires, double floaters, double floatMin,
                     double floatMax, double snowline, double treeline, boolean dry, double lakes,
                     double folds, double foldWave, double tide, double plates, double sinkholes, double ribbons,
                     double bowl, double age) {

    public static Preset of(String name, Map<String, Object> m) {
        List<?> fy = (List<?>) m.get("float_y");
        return new Preset(name, d(m, "scale", 220), (int) d(m, "octaves", 6), d(m, "warp", 0.25), d(m, "ridge", 0.1),
                d(m, "base", 58), d(m, "amp", 70), d(m, "power", 1.3), (int) d(m, "erosion", 8), d(m, "k", 0.06),
                d(m, "talus", 1.6), d(m, "terrace", 0), b(m, "islands"), d(m, "river", 0.008), d(m, "cells", 0),
                d(m, "craters", 0), d(m, "spires", 0), d(m, "floaters", 0),
                fy == null ? 110 : ((Number) fy.get(0)).doubleValue(), fy == null ? 210 : ((Number) fy.get(1)).doubleValue(),
                d(m, "snowline", 999), d(m, "treeline", 999), b(m, "dry"), Math.max(0, Math.min(1, d(m, "lakes", 1))),
                d(m, "folds", 0), d(m, "fold_wave", 420), d(m, "tide", 0), d(m, "plates", 0), d(m, "sinkholes", 0),
                d(m, "ribbons", 0), d(m, "bowl", 0), Math.max(0, Math.min(1, d(m, "age", 0.5)))).aged();
    }

    @SuppressWarnings("unchecked")
    public static Preset parse(String name, String json) {
        return of(name, (Map<String, Object>) Json.parse(json));
    }

    private static double d(Map<String, Object> m, String k, double def) {
        Object v = m.get(k);
        if (v instanceof Boolean bo) return bo ? 1 : 0;
        return v instanceof Number n ? n.doubleValue() : def;
    }

    private static boolean b(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Boolean bo ? bo : v instanceof Number n && n.doubleValue() != 0;
    }

    /**
     * The preset at its {@code age}: young land (below 0.5) is sharper (more ridge, a steeper power, steeper slopes,
     * less erosion, one more octave of detail), old land (above 0.5) is worn down (lower, rounder, gentler slopes,
     * more erosion, one octave less). 0.5 is the preset unchanged; erosion passes stay within 1.5 times the preset's.
     */
    private Preset aged() {
        double t = (age - 0.5) * 2;
        if (Math.abs(t) < 1e-9) return this;
        double rd = ridge, pw = power, ta = talus, am = amp, kk = k;
        int er = erosion, oc = octaves;
        if (t < 0) {
            double s = -t;
            rd = ridge + (1 - ridge) * 0.45 * s;
            pw = power * (1 + 0.35 * s);
            ta = talus * (1 + 0.8 * s);
            er = (int) Math.round(erosion * (1 - 0.6 * s));
            if (s > 0.5) oc = Math.min(8, octaves + 1);
        } else {
            am = amp * (1 - 0.45 * t);
            rd = ridge * (1 - 0.8 * t);
            pw = 1 + (power - 1) * (1 - 0.7 * t);
            ta = Math.max(0.6, talus * (1 - 0.4 * t));
            kk = k * (1 + 0.5 * t);
            er = (int) Math.round(erosion * (1 + 0.5 * t));
            if (t > 0.5) oc = Math.max(2, octaves - 1);
        }
        return new Preset(name, scale, oc, warp, rd, base, am, pw, er, kk, ta, terrace, islands, river, cells, craters,
                spires, floaters, floatMin, floatMax, snowline, treeline, dry, lakes, folds, foldWave, tide, plates,
                sinkholes, ribbons, bowl, age);
    }

    /** Rivers on: the wet presets (river share below 1; the dry ones say 1.0). */
    public boolean rivers() {
        return !dry && river < 0.5;
    }

    /** Whether any part of the land is 3D beyond the ground (floating islands, the ribbons' arches). */
    public boolean has3d() {
        return floaters > 0 || ribbons > 0;
    }
}
