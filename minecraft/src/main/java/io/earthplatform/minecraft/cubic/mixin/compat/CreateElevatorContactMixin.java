package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.create.CreateElevators;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A Create elevator contact keeps the floor its column was last sent to and, coming in, sends the column there.
 * In a cubic level a far contact's copy is from before the last calls (it was not loaded when they were made), and sent
 * the cage back to an old floor when its cube loaded; the column's saved floor stands instead (see {@link CreateElevators}).
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.elevator.ElevatorContactBlockEntity", remap = false)
abstract class CreateElevatorContactMixin {
    @Shadow private int yTargetFromNBT;

    @Inject(method = "initialize()V", at = @At("HEAD"), require = 0)
    private void earthplatform$keepSavedTarget(CallbackInfo info) {
        if (yTargetFromNBT != Integer.MIN_VALUE && CreateElevators.targetSaved((BlockEntity) (Object) this)) yTargetFromNBT = Integer.MIN_VALUE;
    }
}
