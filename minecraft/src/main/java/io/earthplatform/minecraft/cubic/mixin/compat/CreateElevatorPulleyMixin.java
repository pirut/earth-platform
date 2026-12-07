package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.create.CreateElevators;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A Create elevator pulley in a cubic level: its column learns which pulley drives it (as it attaches, assembles or
 * comes apart), so a call from a far floor can load it, and while its cage moves it keeps its cubes and the cage's
 * loaded (see {@link CreateElevators}).
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.elevator.ElevatorPulleyBlockEntity", remap = false)
abstract class CreateElevatorPulleyMixin {
    @Shadow private boolean arrived;
    @Shadow private int getTargetOffset() { return 0; }

    @Inject(method = "attach", at = @At("HEAD"), require = 0)
    private void earthplatform$attaching(@Coerce Object contraption, CallbackInfo info) { earthplatform$running(); }

    @Inject(method = "attach", at = @At("RETURN"), require = 0)
    private void earthplatform$attached(@Coerce Object contraption, CallbackInfo info) { CreateElevators.pulleyRunning(null); }

    @Inject(method = "assemble()V", at = @At("HEAD"), require = 0)
    private void earthplatform$assembling(CallbackInfo info) { earthplatform$running(); }

    @Inject(method = "assemble()V", at = @At("RETURN"), require = 0)
    private void earthplatform$assembled(CallbackInfo info) { CreateElevators.pulleyRunning(null); }

    @Inject(method = "disassemble()V", at = @At("HEAD"), require = 0)
    private void earthplatform$disassembling(CallbackInfo info) { earthplatform$running(); }

    @Inject(method = "disassemble()V", at = @At("RETURN"), require = 0)
    private void earthplatform$disassembled(CallbackInfo info) { CreateElevators.pulleyRunning(null); }

    @Inject(method = "tick()V", at = @At("RETURN"), require = 0)
    private void earthplatform$keepMoving(CallbackInfo info) {
        if (arrived) return;
        BlockEntity self = (BlockEntity) (Object) this;
        if (self.getLevel() != null && !self.getLevel().isClientSide()) CreateElevators.pulleyTick(self, getTargetOffset());
    }

    private void earthplatform$running() {
        BlockEntity self = (BlockEntity) (Object) this;
        CreateElevators.pulleyRunning(self.getLevel() != null && !self.getLevel().isClientSide() ? self.getBlockPos() : null);
    }
}
