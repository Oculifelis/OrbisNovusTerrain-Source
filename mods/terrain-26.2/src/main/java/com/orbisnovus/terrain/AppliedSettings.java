package com.orbisnovus.terrain;

import com.mojang.datafixers.util.Either;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

/**
 * A style's noise settings with {@link TerrainSettings} applied, worked out the first time they are read. A server's
 * generator-settings reach the generator while the world presets load, when the style's settings aren't bound yet;
 * the generator only reads them later. Behaves as a direct (unregistered) holder.
 */
final class AppliedSettings extends Holder.Reference<NoiseGeneratorSettings> {
    private static final HolderOwner<NoiseGeneratorSettings> NONE = new HolderOwner<>() {};
    private final Holder<NoiseGeneratorSettings> base;
    private final TerrainSettings terrain;
    private volatile NoiseGeneratorSettings applied;

    AppliedSettings(Holder<NoiseGeneratorSettings> base, TerrainSettings terrain) {
        super(Type.STAND_ALONE, NONE, null, null);
        this.base = base;
        this.terrain = terrain;
    }

    @Override
    public NoiseGeneratorSettings value() {
        NoiseGeneratorSettings s = applied;
        if (s == null) applied = s = terrain.apply(base.value());
        return s;
    }

    @Override
    public boolean isBound() {
        return base.isBound();
    }

    @Override
    public boolean areComponentsBound() {
        return true;
    }

    @Override
    public DataComponentMap components() {
        return DataComponentMap.EMPTY;
    }

    @Override
    public boolean is(Identifier key) {
        return false;
    }

    @Override
    public boolean is(ResourceKey<NoiseGeneratorSettings> key) {
        return false;
    }

    @Override
    public boolean is(TagKey<NoiseGeneratorSettings> tag) {
        return false;
    }

    @Override
    public boolean is(Holder<NoiseGeneratorSettings> holder) {
        return value().equals(holder.value());
    }

    @Override
    public boolean is(Predicate<ResourceKey<NoiseGeneratorSettings>> predicate) {
        return false;
    }

    @Override
    public Stream<TagKey<NoiseGeneratorSettings>> tags() {
        return Stream.of();
    }

    @Override
    public Either<ResourceKey<NoiseGeneratorSettings>, NoiseGeneratorSettings> unwrap() {
        return Either.right(value());
    }

    @Override
    public Optional<ResourceKey<NoiseGeneratorSettings>> unwrapKey() {
        return Optional.empty();
    }

    @Override
    public Holder.Kind kind() {
        return Holder.Kind.DIRECT;
    }

    @Override
    public boolean canSerializeIn(HolderOwner<NoiseGeneratorSettings> registry) {
        return true;
    }

    @Override
    public <A> A getData(net.neoforged.neoforge.registries.datamaps.DataMapType<NoiseGeneratorSettings, A> type) {
        return null;
    }

    @Override
    public String toString() {
        return "Applied{" + base + "}";
    }
}
