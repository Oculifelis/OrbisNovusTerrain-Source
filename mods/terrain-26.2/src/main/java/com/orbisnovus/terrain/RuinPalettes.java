package com.orbisnovus.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The ruins' block palettes, from {@code data/<namespace>/orbisnovus_ruins/<name>.json}:
 * {@code {"blocks": [...], "ground": [...]}}. A block listed twice is picked twice as often. {@code ground} makes the
 * palette the one used where the ruin stands on those blocks (sandstone on sand). {@code bricks} is the default,
 * {@code road} paves roads and {@code rubble} fills foundation floors. The built-in values below apply until data
 * loads, and for any palette a pack removes.
 */
public final class RuinPalettes {
    record Palette(List<Block> blocks, List<Block> ground) {
        static final Codec<Palette> CODEC = RecordCodecBuilder.create(i -> i.group(
                BuiltInRegistries.BLOCK.byNameCodec().listOf().fieldOf("blocks").forGetter(Palette::blocks),
                BuiltInRegistries.BLOCK.byNameCodec().listOf().optionalFieldOf("ground", List.of()).forGetter(Palette::ground)
        ).apply(i, Palette::new));
    }

    record Loaded(Block[] bricks, Block[] road, Block[] rubble, List<Palette> byGround) {
    }

    private static final Block[] BRICKS = {Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS,
            Blocks.COBBLESTONE, Blocks.MOSSY_COBBLESTONE, Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS};
    private static final Block[] ROAD = {Blocks.COBBLESTONE, Blocks.GRAVEL, Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS,
            Blocks.MOSSY_COBBLESTONE, Blocks.COBBLESTONE, Blocks.ANDESITE};
    private static final Block[] RUBBLE = {Blocks.GRAVEL, Blocks.COARSE_DIRT};
    private static final List<Palette> BY_GROUND = List.of(
            new Palette(List.of(Blocks.CUT_SANDSTONE, Blocks.SMOOTH_SANDSTONE, Blocks.SANDSTONE, Blocks.CHISELED_SANDSTONE,
                    Blocks.CUT_SANDSTONE), List.of(Blocks.SAND, Blocks.SANDSTONE)),
            new Palette(List.of(Blocks.CUT_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE, Blocks.RED_SANDSTONE,
                    Blocks.CUT_RED_SANDSTONE), List.of(Blocks.RED_SAND, Blocks.RED_SANDSTONE)));

    private static volatile Loaded current = new Loaded(BRICKS, ROAD, RUBBLE, BY_GROUND);

    private RuinPalettes() {
    }

    static Block[] bricks() {
        return current.bricks();
    }

    static Block[] road() {
        return current.road();
    }

    static Block[] rubble() {
        return current.rubble();
    }

    /** The palette for a ruin standing on this block: the first data palette whose ground lists it, else bricks. */
    static Block[] forGround(BlockState s) {
        for (Palette p : current.byGround())
            for (Block b : p.ground())
                if (s.is(b)) return p.blocks().toArray(Block[]::new);
        return current.bricks();
    }

    public static final class Listener extends SimpleJsonResourceReloadListener<Palette> {
        public Listener() {
            super(Palette.CODEC, FileToIdConverter.json("orbisnovus_ruins"));
        }

        @Override
        protected void apply(Map<Identifier, Palette> data, ResourceManager manager, ProfilerFiller profiler) {
            Map<String, Palette> byName = new TreeMap<>();
            data.forEach((id, p) -> {
                if (!p.blocks().isEmpty()) byName.put(id.getPath(), p);
            });
            Block[] bricks = pick(byName.remove("bricks"), BRICKS), road = pick(byName.remove("road"), ROAD),
                    rubble = pick(byName.remove("rubble"), RUBBLE);
            List<Palette> byGround = new ArrayList<>();
            byName.values().stream().filter(p -> !p.ground().isEmpty()).forEach(byGround::add);
            current = new Loaded(bricks, road, rubble, List.copyOf(byGround));
        }

        private static Block[] pick(Palette p, Block[] fallback) {
            return Optional.ofNullable(p).map(x -> x.blocks().toArray(Block[]::new)).orElse(fallback);
        }
    }
}
