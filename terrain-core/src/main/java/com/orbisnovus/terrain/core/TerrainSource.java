package com.orbisnovus.terrain.core;

/** A world's terrain as the game asks for it: one preset ({@link Engine}) or several mixed by region ({@link Mix}). */
public interface TerrainSource extends LodSource {
    Engine.Column column(double x, double z);

    /** {@link #column} without building tiles: see {@link Engine#quickly}. */
    default Engine.Column estimate(double x, double z) {
        return Engine.quickly(() -> column(x, z));
    }

    /** Floating-island density at a block: positive inside, -1 where there are none. */
    double floaterDensity(double x, double y, double z);

    /** Index of the preset that rules here (into the mix's list; 0 for a single preset), for the biome rules. */
    default int presetAt(double x, double z) {
        return 0;
    }

    /** Whether any part of this terrain is 3D (floaters), so heights alone don't describe it. */
    boolean has3d();

    /** {@link #mark}: the column is a crack full of lava (Shattered Plates). */
    int MARK_LAVA = 1;

    /** How far the folds push the rock layers at a column (TerrainRules strata), or NaN where the rock isn't folded. */
    default double strata(double x, double z) {
        return Double.NaN;
    }

    /** What the column's top is beyond its height: 0, or {@link #MARK_LAVA}. */
    default int mark(double x, double z) {
        return 0;
    }

    /** Blocks of tide over the column's flats (0: no tide here). */
    default int tide(double x, double z) {
        return 0;
    }

    /** The most tide anywhere in this terrain (0: none, so the tides never run). */
    default int maxTide() {
        return 0;
    }
}
