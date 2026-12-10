package com.orbisnovus.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * One terrain preset: how the surface height of a column comes out of the noise. Mirrors the PRESETS table in
 * worldforge/terrain.py; every field is optional in JSON, so a datapack only writes what it changes.
 *
 * <p>Base shape: {@code base + amp * clamp(fbm * (1 - ridge) + ridged * ridge)^power}, with domain warp,
 * optional terraces and an island mask. Features stamped on top: rivers (noise valleys down to sea level),
 * Voronoi cells (flat-topped columns), craters (bowls with rims) and spires (needles).
 */
public record TerrainShape(Base base, Features features) {
    public record Base(double scale, int octaves, double warp, double ridge, double base, double amp, double power,
                       double erosion, double terrace, double islands) {
        public static final MapCodec<Base> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.DOUBLE.optionalFieldOf("scale", 220.0).forGetter(Base::scale),
                Codec.INT.optionalFieldOf("octaves", 6).forGetter(Base::octaves),
                Codec.DOUBLE.optionalFieldOf("warp", 0.25).forGetter(Base::warp),
                Codec.DOUBLE.optionalFieldOf("ridge", 0.1).forGetter(Base::ridge),
                Codec.DOUBLE.optionalFieldOf("base", 58.0).forGetter(Base::base),
                Codec.DOUBLE.optionalFieldOf("amp", 70.0).forGetter(Base::amp),
                Codec.DOUBLE.optionalFieldOf("power", 1.3).forGetter(Base::power),
                Codec.DOUBLE.optionalFieldOf("erosion", 0.5).forGetter(Base::erosion),
                Codec.DOUBLE.optionalFieldOf("terrace", 0.0).forGetter(Base::terrace),
                Codec.DOUBLE.optionalFieldOf("islands", 0.0).forGetter(Base::islands)
        ).apply(i, Base::new));
    }

    /** river: valley width as a share of the river noise (0 = none); cells: mean cell size in blocks; craters and
     * spires: how many per 384x384 blocks, as in the fixed-size generator. */
    public record Features(double river, double riverDepth, double cells, double craters, double spires, int sea,
                           int minY, int maxY) {
        public static final MapCodec<Features> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.DOUBLE.optionalFieldOf("river", 0.0).forGetter(Features::river),
                Codec.DOUBLE.optionalFieldOf("river_depth", 4.0).forGetter(Features::riverDepth),
                Codec.DOUBLE.optionalFieldOf("cells", 0.0).forGetter(Features::cells),
                Codec.DOUBLE.optionalFieldOf("craters", 0.0).forGetter(Features::craters),
                Codec.DOUBLE.optionalFieldOf("spires", 0.0).forGetter(Features::spires),
                Codec.INT.optionalFieldOf("sea_level", 63).forGetter(Features::sea),
                Codec.INT.optionalFieldOf("min_y", -64).forGetter(Features::minY),
                Codec.INT.optionalFieldOf("max_y", 319).forGetter(Features::maxY)
        ).apply(i, Features::new));
    }

    public static final MapCodec<TerrainShape> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            Base.CODEC.forGetter(TerrainShape::base),
            Features.CODEC.forGetter(TerrainShape::features)
    ).apply(i, TerrainShape::new));

    /** Height of the warped, ridged, terraced base surface, before point features and rivers. */
    double baseHeight(TerrainNoise n, double x, double z) {
        Base b = base;
        double sx = x / b.scale, sz = z / b.scale;
        if (b.warp > 0) {
            double wx = n.fbm(sx + 5.2, sz + 1.3, 4, 3);
            double wz = n.fbm(sx + 1.7, sz + 9.2, 4, 5);
            sx += b.warp * wx;
            sz += b.warp * wz;
        }
        double shape = (n.erodedFbm(sx, sz, b.octaves, 0, b.erosion) + 1) / 2 * (1 - b.ridge);
        if (b.ridge > 0) shape += n.ridged(sx * 0.8, sz * 0.8, b.octaves, 6) * b.ridge;
        shape = Math.pow(Math.min(1, Math.max(0, shape)), b.power);
        if (b.islands > 0) {
            // continents instead of the fixed map's centre falloff: land where a slow noise is high
            double c = (n.fbm(x / (b.scale * b.islands), z / (b.scale * b.islands), 4, 8) + 1) / 2;
            shape = (0.35 + 0.65 * shape) * Math.min(1, Math.max(0, c * 2.6 - 1.05));
        }
        double h = b.base + shape * b.amp;
        if (b.terrace > 0) {
            double t = b.terrace, lo = Math.floor(h / t) * t;
            h = lo + t * Math.min(1, Math.max(0, ((h - lo) / t - 0.85) * 7));
        }
        return h;
    }

    /** The finished surface height (a fractional block y) of column x, z. */
    public double height(TerrainNoise n, double x, double z) {
        Features f = features;
        double h;
        if (f.cells > 0) {
            h = cells(n, x, z);
        } else {
            h = baseHeight(n, x, z);
        }
        if (f.craters > 0) h = craters(n, x, z, h);
        if (f.river > 0) h = river(n, x, z, h);
        if (f.spires > 0) h = spires(n, x, z, h);
        return Math.max(f.minY + 6, Math.min(f.maxY - 40, h));
    }

    /** 0 on a river's centre line, 1 well outside any river valley (for biomes). */
    public double riverness(TerrainNoise n, double x, double z) {
        if (features.river <= 0) return 1;
        double r = Math.abs(n.fbm(x / (base.scale * 2.5), z / (base.scale * 2.5), 4, 10));
        return Math.min(1, r / features.river);
    }

    private double river(TerrainNoise n, double x, double z, double h) {
        Features f = features;
        double r = Math.abs(n.fbm(x / (base.scale * 2.5), z / (base.scale * 2.5), 4, 10));
        double w = f.river;
        if (r >= w * 3 || h <= f.sea) return h;
        if (r < w) {
            // the channel: down to a little under sea level, deepest in the middle
            double bed = f.sea - 2 - f.riverDepth * Math.sqrt(1 - r / w);
            return Math.min(h, bed);
        }
        // the banks: the land eases down into the valley over two more widths
        double t = (r - w) / (w * 2);
        t = t * t * (3 - 2 * t);
        double bank = f.sea + 1 + (h - f.sea - 1) * t;
        return Math.min(h, bank);
    }

    private double cells(TerrainNoise n, double x, double z) {
        double s = features.cells;
        int gx = (int) Math.floor(x / s), gz = (int) Math.floor(z / s);
        double best = Double.MAX_VALUE, px = 0, pz = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cx = gx + dx, cz = gz + dz;
                double fx = (cx + n.cellRandom(cx, cz, 1)) * s, fz = (cz + n.cellRandom(cx, cz, 2)) * s;
                double d = (fx - x) * (fx - x) + (fz - z) * (fz - z);
                if (d < best) {
                    best = d;
                    px = fx;
                    pz = fz;
                }
            }
        }
        return Math.round(baseHeight(n, Math.floor(px), Math.floor(pz)) / 3) * 3;
    }

    private double craters(TerrainNoise n, double x, double z, double h) {
        final double cell = 64;
        double expected = features.craters * (cell / 384) * (cell / 384);
        int gx = (int) Math.floor(x / cell), gz = (int) Math.floor(z / cell);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cx = gx + dx, cz = gz + dz;
                int count = (int) expected + (n.cellRandom(cx, cz, 10) < expected - (int) expected ? 1 : 0);
                for (int k = 0; k < Math.min(count, 6); k++) {
                    double fx = (cx + n.cellRandom(cx, cz, 11 + k * 4)) * cell;
                    double fz = (cz + n.cellRandom(cx, cz, 12 + k * 4)) * cell;
                    double r = 8 + 40 * n.cellRandom(cx, cz, 13 + k * 4);
                    double d = Math.hypot(x - fx, z - fz) / r;
                    if (d < 1) h -= (1 - d * d) * r * 0.45;
                    double rim = (d - 1) / 0.18;
                    if (rim < 4) h += r * 0.18 * Math.exp(-rim * rim);
                }
            }
        }
        return h;
    }

    private double spires(TerrainNoise n, double x, double z, double h) {
        final double cell = 40;
        double expected = features.spires * (cell / 384) * (cell / 384);
        int gx = (int) Math.floor(x / cell), gz = (int) Math.floor(z / cell);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cx = gx + dx, cz = gz + dz;
                if (n.cellRandom(cx, cz, 30) >= expected) continue;
                double fx = (cx + n.cellRandom(cx, cz, 31)) * cell, fz = (cz + n.cellRandom(cx, cz, 32)) * cell;
                double r = 2 + 5 * n.cellRandom(cx, cz, 33), tall = 30 + 100 * n.cellRandom(cx, cz, 34);
                double d = Math.hypot(x - fx + 2 * Math.sin(z / 9), z - fz) / r;
                if (d >= 1) continue;
                double foot = baseHeight(n, fx, fz);
                h = Math.max(h, foot + tall * Math.pow(1 - d, 0.7));
            }
        }
        return h;
    }
}
