package com.orbisnovus.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import com.mojang.logging.LogUtils;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.core.Vec3i;
import org.jspecify.annotations.Nullable;

/**
 * {@code orbisnovus_terrain:template}: places one of a list of structure templates (trees, rocks, landforms) as a
 * feature, so biome modifiers can add them to any biome, modded ones by tag.
 *
 * <pre>{"templates": [{"id": "orbisnovus_terrain:nature/redwood/redwood_0", "ground": 3, "weight": 1}],
 *  "mode": "surface" | "floor", "max_slope": 4, "skirt": false, "min_depth": 1, "max_depth": 8,
 *  "wood": "minecraft:spruce", "woods": ["biomesoplenty:redwood"], "ground_tag": "minecraft:dirt",
 *  "dimensions": ["minecraft:overworld"]}</pre>  (dimension types)
 *
 * {@code spacing}: at most one per spacing x spacing chunks (a pick per cell from the world seed). {@code open_water}
 * (floor): the sea itself, open water that far round and its surface at sea level, so no lake or river;
 * {@code coast}: land within that many blocks. {@code dry} (default true, surface): no corner of the footprint over
 * water; {@code clear}: none over another feature's trunk or leaves.
 * Nothing goes where a surface structure (any mod's) reaches, or on built blocks (bricks, planks, paths).
 *
 * {@code ground} is the template layer that sits one block above the terrain. surface mode needs dry, solid ground
 * (no leaves, logs or fluid) and floor mode the bed of water between min_depth and max_depth deep. The footprint's
 * height range must be within max_slope; the template goes on its lowest point, turned at random, kept inside the
 * 3 x 3 chunks a feature may write. Air in a template carves. With skirt, gaps under the bottom layer are filled down
 * to the ground with that column's lowest block. Blocks of {@code wood} (e.g. minecraft:spruce_log) become the
 * first installed wood in {@code woods} (biomesoplenty:redwood_log), keeping their block state properties.
 */
public class TemplateFeature extends Feature<TemplateFeature.Config> {
    public record Entry(Identifier id, int ground, int weight) {
        public static final Codec<Entry> CODEC = RecordCodecBuilder.create(i -> i.group(
                Identifier.CODEC.fieldOf("id").forGetter(Entry::id),
                Codec.INT.optionalFieldOf("ground", 0).forGetter(Entry::ground),
                Codec.intRange(1, 1000).optionalFieldOf("weight", 1).forGetter(Entry::weight)
        ).apply(i, Entry::new));
    }

    public record Config(List<Entry> templates, String mode, int maxSlope, boolean skirt, int minDepth, int maxDepth,
                         Optional<String> wood, List<String> woods, Optional<TagKey<Block>> groundTag,
                         List<Identifier> dimensions, int yOffset, int spacing, int openWater, int coast, boolean dry, boolean clear) implements FeatureConfiguration {
        public static final Codec<Config> CODEC = RecordCodecBuilder.create(i -> i.group(
                Entry.CODEC.listOf().fieldOf("templates").forGetter(Config::templates),
                Codec.STRING.optionalFieldOf("mode", "surface").forGetter(Config::mode),
                Codec.intRange(0, 64).optionalFieldOf("max_slope", 3).forGetter(Config::maxSlope),
                Codec.BOOL.optionalFieldOf("skirt", false).forGetter(Config::skirt),
                Codec.INT.optionalFieldOf("min_depth", 1).forGetter(Config::minDepth),
                Codec.INT.optionalFieldOf("max_depth", 64).forGetter(Config::maxDepth),
                Codec.STRING.optionalFieldOf("wood").forGetter(Config::wood),
                Codec.STRING.listOf().optionalFieldOf("woods", List.of()).forGetter(Config::woods),
                TagKey.codec(Registries.BLOCK).optionalFieldOf("ground_tag").forGetter(Config::groundTag),
                Identifier.CODEC.listOf().optionalFieldOf("dimensions", List.of(BuiltinDimensionTypes.OVERWORLD.identifier()))
                        .forGetter(Config::dimensions),
                Codec.INT.optionalFieldOf("y_offset", 0).forGetter(Config::yOffset),
            Codec.intRange(0, 64).optionalFieldOf("spacing", 0).forGetter(Config::spacing),
            Codec.intRange(0, 128).optionalFieldOf("open_water", 0).forGetter(Config::openWater),
            Codec.intRange(0, 256).optionalFieldOf("coast", 0).forGetter(Config::coast),
            Codec.BOOL.optionalFieldOf("dry", true).forGetter(Config::dry),
            Codec.BOOL.optionalFieldOf("clear", false).forGetter(Config::clear)
        ).apply(i, Config::new));
    }

    public TemplateFeature() {
        super(Config.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<Config> ctx) {
        Config c = ctx.config();
        WorldGenLevel level = ctx.level();
        RandomSource random = ctx.random();
        // by dimension type, so the End and Nether biomes some world types use in the overworld don't change the
        // real End and Nether, while any overworld-type dimension (test dimensions, mod copies) gets the features
        Optional<ResourceKey<DimensionType>> dim = level.getLevel().dimensionTypeRegistration().unwrapKey();
        if (dim.isEmpty() || !c.dimensions().contains(dim.get().identifier())) return false;
        if (c.spacing() > 1 && !spaced(level.getSeed(), c.templates().hashCode(), ctx.origin().getX() >> 4, ctx.origin().getZ() >> 4,
                c.spacing())) return false;
        Entry e = pick(c.templates(), random);
        if (e == null) return false;
        Optional<StructureTemplate> opt = level.getLevel().getStructureManager().get(e.id());
        if (opt.isEmpty()) return false;
        StructureTemplate t = opt.get();
        Rotation rot = Rotation.getRandom(random);
        Vec3i size = t.getSize(rot);
        int hx = size.getX() / 2, hz = size.getZ() / 2;
        // keep the footprint a block inside the 3 x 3 chunks round the chunk being decorated: placing reads the
        // neighbours of waterloggable blocks (leaves) on its edge, and 26.2+ flags reads past those chunks
        BlockPos o = ctx.origin();
        int cx0 = (o.getX() >> 4) << 4, cz0 = (o.getZ() >> 4) << 4;
        int mx = clamp(o.getX(), cx0 - 15 + hx, cx0 + 30 - (size.getX() - hx - 1));
        int mz = clamp(o.getZ(), cz0 - 15 + hz, cz0 + 30 - (size.getZ() - hz - 1));
        if (mx > cx0 + 30 || mz > cz0 + 30) return false;
        boolean floor = "floor".equals(c.mode());
        Heightmap.Types hm = floor ? Heightmap.Types.OCEAN_FLOOR_WG : Heightmap.Types.WORLD_SURFACE_WG;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        int x0 = mx - hx, z0 = mz - hz, x1 = x0 + size.getX() - 1, z1 = z0 + size.getZ() - 1;
        int[][] probes = {{mx, mz}, {x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}, {mx, z0}, {mx, z1}, {x0, mz}, {x1, mz}};
        for (int[] p : probes) {
            int y = level.getHeight(hm, p[0], p[1]);
            lo = Math.min(lo, y);
            hi = Math.max(hi, y);
            if (!floor) {
                // dry: no corner over water; clear: none over another feature's trunk or leaves; never on built blocks
                BlockState under = level.getBlockState(new BlockPos(p[0], y - 1, p[1]));
                if (built(under)) return false;
                if (c.dry() && !under.getFluidState().isEmpty()) return false;
                if (c.clear() && (under.is(BlockTags.LEAVES) || under.is(BlockTags.LOGS))) return false;
            }
        }
        if (hi - lo > c.maxSlope() || inStructure(level, x0, z0, x1, z1)) return false;
        BlockPos centre = new BlockPos(mx, level.getHeight(hm, mx, mz), mz);
        BlockState below = level.getBlockState(centre.below());
        if (floor) {
            int sea = ctx.chunkGenerator().getSeaLevel();
            int depth = sea - centre.getY();
            if (depth < c.minDepth() || depth > c.maxDepth() || level.getFluidState(centre).isEmpty()) return false;
            if (c.openWater() > 0 || c.coast() > 0) {
                // the sea itself (its surface at sea level, open water all round), not a lake or a river
                if (!level.getFluidState(new BlockPos(mx, sea - 1, mz)).is(FluidTags.WATER)
                        || !level.getFluidState(new BlockPos(mx, sea, mz)).isEmpty()) return false;
                RandomState rs = level.getLevel().getChunkSource().randomState();
                if (c.openWater() > 0 && ring(ctx.chunkGenerator(), level, rs, mx, mz, c.openWater(), sea, true) < 8) return false;
                if (c.coast() > 0 && ring(ctx.chunkGenerator(), level, rs, mx, mz, c.coast(), sea, false)
                        + ring(ctx.chunkGenerator(), level, rs, mx, mz, c.coast() / 2, sea, false) == 0) return false;
            }
        } else {
            if (!level.getFluidState(centre.below()).isEmpty() || !level.getFluidState(centre).isEmpty()) return false;
            if (below.is(BlockTags.LEAVES) || below.is(BlockTags.LOGS) || below.isAir() || built(below)) return false;
            if (c.groundTag().isPresent() && !below.is(c.groundTag().get())) return false;
        }
        int baseY = lo - e.ground() + c.yOffset();
        // a known shape: the template's blocks are final, so no shape updates reach past the 3 x 3 chunks (26.2+ flags those)
        StructurePlaceSettings s = new StructurePlaceSettings().setRotation(rot).setRotationPivot(new BlockPos(
                        t.getSize().getX() / 2, 0, t.getSize().getZ() / 2))
                .setIgnoreEntities(true).setKnownShape(true).setLiquidSettings(LiquidSettings.APPLY_WATERLOGGING)
                .setBoundingBox(new BoundingBox(cx0 - 15, level.getMinY(), cz0 - 15, cx0 + 30, level.getMaxY(), cz0 + 30));
        Map<String, String> swap = woodSwap(c);
        if (!swap.isEmpty()) s.addProcessor(new WoodSwap(swap));
        BlockPos pos = new BlockPos(mx - t.getSize().getX() / 2, baseY, mz - t.getSize().getZ() / 2);
        if (!t.placeInWorld(level, pos, pos, s, random, Block.UPDATE_CLIENTS)) return false;
        if (c.skirt()) skirt(level, t, s, pos);
        if (LOG) LOGGER.info("Orbis Novus template: {} at {} {} in {}", e.id(), mx, mz, level.getLevel().dimension());
        return true;
    }

    /** -Dorbisnovus.template.log=true logs every template placed (the tests count them). */
    private static final boolean LOG = Boolean.getBoolean("orbisnovus.template.log");
    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    /**
     * One chunk in each spacing x spacing cell of chunks may hold the feature (a pick per cell from the world seed,
     * off the cell's last two rows), so two never stand closer than two chunks and most cells hold none.
     */
    private static boolean spaced(long seed, int salt, int cx, int cz, int sp) {
        int gx = Math.floorDiv(cx, sp), gz = Math.floorDiv(cz, sp);
        long h = seed ^ (gx * 341873128712L + gz * 132897987541L + salt * 0x9E3779B97F4A7C15L);
        h = (h ^ (h >>> 31)) * 0xBF58476D1CE4E5B9L;
        h ^= h >>> 29;
        int span = Math.max(1, sp - 2);
        return Math.floorMod(cx, sp) == Math.floorMod(h, span) && Math.floorMod(cz, sp) == Math.floorMod(h >>> 24, span);
    }

    /**
     * Of 8 points r blocks round x, z, how many are open sea (wet: the bed 2+ below sea level, water up to it) or
     * land (dry: ground at sea level or above), from the generator's own heights, so it reads no chunk.
     */
    private static int ring(ChunkGenerator gen, WorldGenLevel level, RandomState rs, int x, int z, int r, int sea, boolean wet) {
        int n = 0;
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            int px = x + (int) Math.round(r * Math.cos(a)), pz = z + (int) Math.round(r * Math.sin(a));
            int bed = gen.getBaseHeight(px, pz, Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
            if (wet ? bed <= sea - 2 && gen.getBaseHeight(px, pz, Heightmap.Types.WORLD_SURFACE_WG, level, rs) == sea : bed >= sea) n++;
        }
        return n;
    }

    /**
     * Whether a surface structure (a village, a castle, any mod's) reaches the chunks under the footprint: every chunk
     * its bounds touch holds a reference to it. Underground ones (mineshafts, strongholds, ancient cities) don't count.
     */
    private static boolean inStructure(WorldGenLevel level, int x0, int z0, int x1, int z1) {
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                for (Structure st : level.getChunk(cx, cz).getAllReferences().keySet()) {
                    GenerationStep.Decoration step = st.step();
                    if (step != GenerationStep.Decoration.UNDERGROUND_STRUCTURES && step != GenerationStep.Decoration.STRONGHOLDS
                            && step != GenerationStep.Decoration.UNDERGROUND_DECORATION) return true;
                }
            }
        }
        return false;
    }

    /** Built blocks (bricks, planks, slabs, paths, walls...): a structure's, never ground to grow on. */
    private static boolean built(BlockState st) {
        return st.is(BlockTags.PLANKS) || st.is(BlockTags.STONE_BRICKS) || st.is(BlockTags.SLABS) || st.is(BlockTags.STAIRS)
                || st.is(BlockTags.WALLS) || st.is(BlockTags.FENCES) || st.is(BlockTags.WOOL) || st.is(BlockTags.DOORS)
                || st.is(BlockTags.TRAPDOORS) || st.is(BlockTags.BEDS) || st.is(Blocks.COBBLESTONE)
                || st.is(Blocks.MOSSY_COBBLESTONE) || st.is(Blocks.BRICKS) || st.is(Blocks.DIRT_PATH) || st.is(Blocks.GLASS);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static @Nullable Entry pick(List<Entry> list, RandomSource random) {
        int total = list.stream().mapToInt(Entry::weight).sum();
        if (total <= 0) return null;
        int r = random.nextInt(total);
        for (Entry e : list) {
            r -= e.weight();
            if (r < 0) return e;
        }
        return list.get(list.size() - 1);
    }

    /** Fills down from the template's bottom layer to the ground, so a template on a slope doesn't overhang. */
    private static void skirt(WorldGenLevel level, StructureTemplate t, StructurePlaceSettings s, BlockPos pos) {
        BoundingBox box = t.getBoundingBox(s, pos);
        BoundingBox clip = s.getBoundingBox();
        int y = box.minY();
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                if (clip != null && !clip.isInside(x, y, z)) continue;
                BlockPos p = new BlockPos(x, y, z);
                BlockState st = level.getBlockState(p);
                if (st.isAir() || !st.getFluidState().isEmpty() || !st.isSolid()) continue;
                BlockState fill = st.is(BlockTags.DIRT) && !st.is(net.minecraft.world.level.block.Blocks.DIRT)
                        ? net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState() : st;
                for (int d = 1; d <= 12; d++) {
                    BlockPos q = p.below(d);
                    BlockState under = level.getBlockState(q);
                    if (under.isSolid() && under.getFluidState().isEmpty()) break;
                    level.setBlock(q, fill, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    /** "minecraft:spruce_" -> "biomesoplenty:redwood_" when that mod's log exists. */
    private static Map<String, String> woodSwap(Config c) {
        Map<String, String> out = new HashMap<>();
        if (c.wood().isEmpty()) return out;
        for (String w : c.woods()) {
            Identifier log = Identifier.tryParse(w + "_log");
            if (log != null && BuiltInRegistries.BLOCK.containsKey(log)) {
                out.put(c.wood().get() + "_", w + "_");
                return out;
            }
        }
        return out;
    }

    public static class WoodSwap extends StructureProcessor {
        public static final MapCodec<WoodSwap> CODEC = Codec.unboundedMap(Codec.STRING, Codec.STRING)
                .fieldOf("swap").xmap(WoodSwap::new, w -> w.swap);
        private final Map<String, String> swap;

        public WoodSwap(Map<String, String> swap) {
            this.swap = swap;
        }

        @Override
        public StructureTemplate.@Nullable StructureBlockInfo processBlock(LevelReader level, BlockPos offset,
                BlockPos pos, StructureTemplate.StructureBlockInfo original, StructureTemplate.StructureBlockInfo current,
                StructurePlaceSettings settings) {
            String id = BuiltInRegistries.BLOCK.getKey(current.state().getBlock()).toString();
            for (Map.Entry<String, String> e : swap.entrySet()) {
                if (!id.startsWith(e.getKey())) continue;
                Identifier to = Identifier.tryParse(e.getValue() + id.substring(e.getKey().length()));
                if (to == null || !BuiltInRegistries.BLOCK.containsKey(to)) return current;
                BlockState st = BuiltInRegistries.BLOCK.getValue(to).defaultBlockState();
                for (Property<?> p : current.state().getProperties()) {
                    st = copy(current.state(), st, p);
                }
                return new StructureTemplate.StructureBlockInfo(current.pos(), st, current.nbt());
            }
            return current;
        }

        private static <T extends Comparable<T>> BlockState copy(BlockState from, BlockState to, Property<T> p) {
            Property<?> q = to.getBlock().getStateDefinition().getProperty(p.getName());
            if (q == null) return to;
            return q.getValue(p.getName(from.getValue(p))).map(v -> setRaw(to, q, v)).orElse(to);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static BlockState setRaw(BlockState st, Property q, Object v) {
            return st.setValue(q, (Comparable) v);
        }

        @Override
        protected StructureProcessorType<?> getType() {
            return OrbisNovusTerrain.WOOD_SWAP.get();
        }
    }
}
