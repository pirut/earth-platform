package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.MovingElevatorsCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A Moving Elevators cage arriving at a floor places its blocks back in the world. In a cubic level the
 * floor's cubes may not be loaded when no player rides along (a cage called from far away), and blocks
 * written to an unloaded cube are dropped, so the cage vanished. Its cubes are loaded first.
 */
@Pseudo
@Mixin(targets = "com.supermartijn642.movingelevators.elevator.ElevatorCage", remap = false)
abstract class MovingElevatorsCageMixin {
    @Shadow @Final public int xSize;
    @Shadow @Final public int ySize;
    @Shadow @Final public int zSize;

    @Inject(method = "place(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), require = 0)
    private void earthplatform$loadCage(Level level, BlockPos start, CallbackInfo info) {
        MovingElevatorsCompat.load(level, start, xSize, ySize, zSize);
    }
}
