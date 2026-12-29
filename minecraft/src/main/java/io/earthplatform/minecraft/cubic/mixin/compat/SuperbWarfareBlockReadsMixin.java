package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Superb Warfare traces its bullets and shells through a block reader of its own, which reads the level's chunks and
 * answers void air outside its build height. In the cubic level those chunks are empty carriers 16 blocks tall, so
 * nothing a projectile flew at was there. The reader takes blocks from the cubes here; Sable ship plots keep the
 * chunk path.
 */
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection$Companion$CachedBlockStateGetter", remap = false)
abstract class SuperbWarfareBlockReadsMixin {
    @Shadow @Final private Level world;

    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void earthplatform$cubeBlock(BlockPos pos, CallbackInfoReturnable<BlockState> info) {
        CubeWorld cubes = CubicLevel.at(world, pos.getX(), pos.getZ());
        if (cubes != null) info.setReturnValue(cubes.getBlockState(pos));
    }
}
