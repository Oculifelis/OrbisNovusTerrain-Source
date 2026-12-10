package com.orbisnovus.terrain.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps Terrain Slabs from turning modded fluid pools into water.
 *
 * <p>Terrain Slabs 3.3.3 runs its slab feature after the lakes step and accepts any block with no
 * collision as a slab spot, fluid included. A slab placed there is waterlogged when the fluid is in
 * {@code #minecraft:water}. Ars Magica Legacy puts its liquid etherium in that tag, so the shallow
 * edge of every etherium pool turned into waterlogged gravel and stone slabs, with real water
 * around the pool.
 *
 * <p>This skips any spot holding a fluid other than vanilla water or lava. Modded pools (etherium,
 * oil) keep their fluid and shape; water and lava edges get slabs as before. {@code @Pseudo}: when
 * Terrain Slabs is not installed the mixin does nothing.
 */
@Pseudo
@Mixin(targets = "net.countered.terrainslabs.feature.generation.SlabFeature", remap = false)
public abstract class TerrainSlabsFluidMixin {

    @Inject(method = "isPosUpDownValid", at = @At("HEAD"), cancellable = true, require = 1)
    private static void orbisnovus$skipModdedFluid(WorldGenLevel level, BlockPos currentPos,
                                                   CallbackInfoReturnable<Boolean> cir) {
        FluidState fluid = level.getBlockState(currentPos).getFluidState();
        if (fluid.isEmpty()) {
            return;
        }
        var type = fluid.getType();
        if (type != Fluids.WATER && type != Fluids.FLOWING_WATER
                && type != Fluids.LAVA && type != Fluids.FLOWING_LAVA) {
            cir.setReturnValue(false);
        }
    }
}
