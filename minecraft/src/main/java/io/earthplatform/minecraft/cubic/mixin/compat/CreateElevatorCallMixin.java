package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.compat.create.CreateElevators;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Calling a Create elevator to a floor resets every other floor's contact, and an unloaded cube read as air there, so a
 * far floor's contact stayed "calling" and ignored its next call. Each contact's cube is loaded first, as a normal world
 * has the column loaded (see {@link CreateElevators}).
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.elevator.ElevatorContactBlock", remap = false)
abstract class CreateElevatorCallMixin {
    @WrapOperation(method = "callToContactAndUpdate", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState earthplatform$loadFloor(Level level, BlockPos pos, Operation<BlockState> original) {
        CreateElevators.loadContact(level, pos);
        return original.call(level, pos);
    }
}
