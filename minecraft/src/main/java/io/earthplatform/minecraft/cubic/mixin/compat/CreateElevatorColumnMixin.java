package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.create.CreateElevators;
import io.earthplatform.minecraft.cubic.compat.create.ElevatorFloors;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Create's elevator column in a cubic level keeps its far floors: saved, not dropped when a contact's cube unloads,
 * their cubes loaded when the floors are listed or numbered or the elevator is assembled. See {@link CreateElevators}.
 * {@code earthplatform$column} is null for a column outside a cubic level, which keeps Create's behaviour.
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.elevator.ElevatorColumn", remap = false)
abstract class CreateElevatorColumnMixin {
    @Shadow protected LevelAccessor level;
    @Shadow protected List<Integer> contacts;
    @Shadow protected int targetedYLevel;
    @Shadow protected boolean targetAvailable;
    @Shadow public abstract void remove(BlockPos contactPos);

    @Unique private ElevatorFloors.Column earthplatform$column;
    @Unique private Integer earthplatform$sentBefore;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void earthplatform$restore(LevelAccessor level, @Coerce Object coords, CallbackInfo info) {
        earthplatform$column = CreateElevators.column(level, coords);
        if (earthplatform$column == null) return;
        Integer sent = CreateElevators.restore(level, earthplatform$column, contacts);
        if (sent != null) {
            targetedYLevel = sent;
            targetAvailable = true;
        }
    }

    @Inject(method = "add(Lnet/minecraft/core/BlockPos;)V", at = @At("RETURN"), require = 0)
    private void earthplatform$added(BlockPos pos, CallbackInfo info) {
        if (earthplatform$column != null && contacts.contains(pos.getY())) CreateElevators.added(level, earthplatform$column, pos.getY());
    }

    @Inject(method = "remove(Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$keepUnloaded(BlockPos pos, CallbackInfo info) {
        if (earthplatform$column != null && CreateElevators.unloading(level, earthplatform$column, pos)) info.cancel();
    }

    @Inject(method = "remove(Lnet/minecraft/core/BlockPos;)V", at = @At("RETURN"), require = 0)
    private void earthplatform$removed(BlockPos pos, CallbackInfo info) {
        if (earthplatform$column != null) CreateElevators.removed(level, earthplatform$column, pos.getY());
    }

    @Inject(method = "target(I)V", at = @At("HEAD"), require = 0)
    private void earthplatform$sentFrom(int y, CallbackInfo info) {
        earthplatform$sentBefore = targetAvailable ? targetedYLevel : null;
    }

    @Inject(method = "target(I)V", at = @At("RETURN"), require = 0)
    private void earthplatform$sent(int y, CallbackInfo info) {
        if (earthplatform$column != null) CreateElevators.targeted(level, earthplatform$column, y, earthplatform$sentBefore);
    }

    @Inject(method = "setActive(Z)V", at = @At("RETURN"), require = 0)
    private void earthplatform$active(boolean active, CallbackInfo info) {
        if (earthplatform$column != null) CreateElevators.active(level, earthplatform$column, active);
    }

    @Inject(method = "compileNamesList()Ljava/util/List;", at = @At("HEAD"), require = 0)
    private void earthplatform$loadFloorsToList(CallbackInfoReturnable<List<?>> info) {
        earthplatform$loadFloors();
    }

    @Inject(method = "initNames(Lnet/minecraft/world/level/Level;)V", at = @At("HEAD"), require = 0)
    private void earthplatform$loadFloorsToNumber(net.minecraft.world.level.Level world, CallbackInfo info) {
        earthplatform$loadFloors();
    }

    private void earthplatform$loadFloors() {
        if (earthplatform$column == null) return;
        for (BlockPos gone : CreateElevators.loadFloors(level, earthplatform$column, contacts)) remove(gone);
    }

    @Inject(method = "gatherAll()V", at = @At("HEAD"), require = 0)
    private void earthplatform$loadColumn(CallbackInfo info) {
        if (earthplatform$column != null) CreateElevators.gather(level, earthplatform$column);
    }
}
