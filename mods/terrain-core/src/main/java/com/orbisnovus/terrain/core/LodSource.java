package com.orbisnovus.terrain.core;

/**
 * What a level-of-detail mod needs for far terrain, answered from the seed alone: no chunk, no world, no Minecraft
 * classes, any thread, any order. Each LOD mod's adapter (an optional compat module, built at release time) maps
 * these onto its own API. Floating islands and overhangs come as extra vertical segments.
 */
public interface LodSource {
    int NO_WATER = Integer.MIN_VALUE;

    enum Role { SURFACE, CLIFF, SNOW, BEACH, RIVERBED, SEABED, SEABED_DEEP, FLOATER }

    /** The top of the solid ground (fractional block y). */
    double heightAt(double x, double z);

    /** The water surface block y over the ground here, or NO_WATER. */
    int waterAt(double x, double z);

    /** What the top block is, for the LOD's colour. */
    Role roleAt(double x, double z);

    /** Solid spans above the ground (floating islands), as {bottom, top} pairs; empty where there are none. */
    default double[] segmentsAt(double x, double z) {
        return new double[0];
    }
}
