package com.orbisnovus.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Interval;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * The two density function types the world presets use.
 *
 * <p>Both take a {@code seed} id: when the game compiles the noise router it hands out a random seeded from the world
 * seed and that id, which seeds the function's own noise layers. So the same world seed always gives the same land.
 */
public final class TerrainFunctions {
    private static final Map<Long, TerrainNoise> NOISES = new ConcurrentHashMap<>();

    private TerrainFunctions() {
    }

    static TerrainNoise noiseFor(DensityFunction.CompileContext context, Identifier seed) {
        return NOISES.computeIfAbsent(context.createRandom(seed).nextLong(), TerrainNoise::new);
    }

    static void fill(DensitySampler sampler, SamplerContext context, DensityBuffer out, DensityVolume volume) {
        DensitySampler.sampleVolumeNaive(context, out, volume, sampler);
    }

    public enum Output implements StringRepresentable {
        HEIGHT("height"), DENSITY("density"), RIVER("river"), FLOATERS("floaters"), PRESET("preset");
        public static final Codec<Output> CODEC = StringRepresentable.fromEnum(Output::values);
        private final String name;

        Output(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    /**
     * {@code orbisnovus_terrain:terrain}. output "height": the surface y of the column (for preliminary_surface_level
     * and the biome source); "density": solid below that surface, (height - y) / 8 clamped to [-1, 1];
     * "river": 0 on a river's centre line rising to 1 outside its valley.
     */
    public record Terrain(TerrainShape shape, Output output, Identifier seed) implements DensityFunction {
        public static final MapCodec<Terrain> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                TerrainShape.CODEC.forGetter(Terrain::shape),
                Output.CODEC.optionalFieldOf("output", Output.DENSITY).forGetter(Terrain::output),
                Identifier.CODEC.fieldOf("seed").forGetter(Terrain::seed)
        ).apply(i, Terrain::new));
        private static final int SLOTS = 1024;

        @Override
        public DensitySampler compileSampler(CompileContext context) {
            TerrainNoise noise = noiseFor(context, seed);
            // per thread, direct-mapped by column: x, z, height for the last 1024 columns asked for
            ThreadLocal<double[]> cache = ThreadLocal.withInitial(() -> {
                double[] c = new double[SLOTS * 3];
                for (int k = 0; k < SLOTS; k++) c[k * 3] = Double.NaN;
                return c;
            });
            return new DensitySampler() {
                double height(int x, int z) {
                    double[] c = cache.get();
                    int k = ((x & 31) | (z & 31) << 5) * 3;
                    if (c[k] == x && c[k + 1] == z) return c[k + 2];
                    double h = shape.height(noise, x, z);
                    c[k] = x;
                    c[k + 1] = z;
                    c[k + 2] = h;
                    return h;
                }

                @Override
                public float sampleValue(SamplerContext ctx, int x, int y, int z) {
                    return (float) switch (output) {
                        case HEIGHT -> height(x, z);
                        case RIVER -> shape.riverness(noise, x, z);
                        case DENSITY -> Math.max(-1, Math.min(1, (height(x, z) - y) / 8));
                        case FLOATERS -> -1;
                        case PRESET -> 0;
                    };
                }

                @Override
                public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume volume) {
                    fill(this, ctx, out, volume);
                }
            };
        }

        @Override
        public DensityFunction rewriteChildren(DfRewriteRule rule) {
            return this;
        }

        @Override
        public Interval range() {
            return output == Output.HEIGHT ? Interval.of(shape.features().minY(), shape.features().maxY())
                    : Interval.of(output == Output.RIVER ? 0 : -1, 1);
        }

        @Override
        public @Axes int domainAxes() {
            return output == Output.DENSITY ? ALL_AXES : AXIS_X | AXIS_Z;
        }

        @Override
        public MapCodec<? extends DensityFunction> codec() {
            return MAP_CODEC;
        }
    }

    /**
     * {@code orbisnovus_terrain:floaters}. Floating islands: per 64x64 cell {@code per_cell} islands on average, each a
     * gentle dome on top and a point underneath, centred between y {@code min_y} and {@code max_y}. Density is
     * positive inside an island, -1 elsewhere; the presets take the max of it and the terrain.
     */
    public record Floaters(double perCell, int minY, int maxY, Identifier seed) implements DensityFunction {
        public static final MapCodec<Floaters> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.DOUBLE.optionalFieldOf("per_cell", 1.0).forGetter(Floaters::perCell),
                Codec.INT.optionalFieldOf("min_y", 110).forGetter(Floaters::minY),
                Codec.INT.optionalFieldOf("max_y", 210).forGetter(Floaters::maxY),
                Identifier.CODEC.fieldOf("seed").forGetter(Floaters::seed)
        ).apply(i, Floaters::new));
        private static final double CELL = 64;

        @Override
        public DensitySampler compileSampler(CompileContext context) {
            TerrainNoise noise = noiseFor(context, seed);
            return new DensitySampler() {
                @Override
                public float sampleValue(SamplerContext ctx, int x, int y, int z) {
                    return (float) density(noise, x, y, z);
                }

                @Override
                public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume volume) {
                    fill(this, ctx, out, volume);
                }
            };
        }

        double density(TerrainNoise noise, double x, int y, double z) {
            if (y < minY - 45 || y > maxY + 5) return -1;
            int gx = (int) Math.floor(x / CELL), gz = (int) Math.floor(z / CELL);
            double best = -1;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int cx = gx + dx, cz = gz + dz;
                    int count = (int) perCell + (noise.cellRandom(cx, cz, 50) < perCell - (int) perCell ? 1 : 0);
                    for (int k = 0; k < Math.min(count, 5); k++) {
                        int s = 51 + k * 6;
                        double r = 6 + 20 * noise.cellRandom(cx, cz, s);
                        double fx = (cx + noise.cellRandom(cx, cz, s + 1)) * CELL;
                        double fz = (cz + noise.cellRandom(cx, cz, s + 2)) * CELL;
                        if (Math.abs(x - fx) > r * 1.4 || Math.abs(z - fz) > r * 1.4) continue;
                        double fy = minY + (maxY - minY) * noise.cellRandom(cx, cz, s + 3);
                        double depth = r * (0.8 + 0.8 * noise.cellRandom(cx, cz, s + 4));
                        double wob = noise.fbm(x / 11 + (s * 7 + cx) % 97, z / 11, 3, 4) * 0.35;
                        double d = Math.hypot(x - fx, z - fz) / r + wob;
                        if (d >= 1) continue;
                        double top = fy + 3 * Math.sqrt(1 - d * d);
                        double bot = fy - depth * Math.pow(1 - d, 1.6);
                        best = Math.max(best, Math.min(top - y, y - bot) / 4);
                    }
                }
            }
            return Math.max(-1, Math.min(1, best));
        }

        @Override
        public DensityFunction rewriteChildren(DfRewriteRule rule) {
            return this;
        }

        @Override
        public Interval range() {
            return Interval.of(-1, 1);
        }

        @Override
        public @Axes int domainAxes() {
            return ALL_AXES;
        }

        @Override
        public MapCodec<? extends DensityFunction> codec() {
            return MAP_CODEC;
        }
    }
}
