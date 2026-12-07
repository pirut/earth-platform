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
 * A floor chosen on a Create elevator's controls is called through its contact, which a far floor's unloaded cube read
 * as air: nothing happened. Its cube is loaded first (see {@link CreateElevators}).
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.elevator.ElevatorTargetFloorPacket", remap = false)
abstract class CreateElevatorFloorPacketMixin {
    @WrapOperation(method = "handle(Lnet/minecraft/server/level/ServerPlayer;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState earthplatform$loadFloor(Level level, BlockPos pos, Operation<BlockState> original) {
        CreateElevators.loadContact(level, pos);
        return original.call(level, pos);
    }
}
