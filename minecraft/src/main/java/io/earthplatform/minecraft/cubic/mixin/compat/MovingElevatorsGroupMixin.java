package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.compat.MovingElevatorsCompat;
import java.util.ArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Moving Elevators in a cubic level. An elevator's floors are its controller blocks, one per floor up
 * a single column. In a normal world the whole column is one chunk, loaded at once, so every floor is
 * there to read; in a cubic level a floor thousands of blocks away sits in a cube that is not loaded.
 * <ul>
 *   <li>Choosing where to send the cage reads the target floor's controller, and calling the cage reads
 *       the other floors' cage spaces to find it. An unloaded cube answered none and empty, so far floors
 *       could never be reached and a cage parked far away never came. Those cubes are loaded first, only
 *       on a button press (the periodic cage check stays with loaded floors), a few cubes per floor.</li>
 *   <li>When the column's chunk loads, Moving Elevators drops every floor whose controller is not in
 *       that chunk. A cubic carrier chunk holds no blocks, so that dropped every floor of every
 *       elevator. Here only floors whose cube is loaded and lacks the controller are dropped; the
 *       others are checked by their controllers, which rejoin their elevator when their cube loads.</li>
 * </ul>
 */
@Pseudo
@Mixin(targets = "com.supermartijn642.movingelevators.elevator.ElevatorGroup", remap = false)
abstract class MovingElevatorsGroupMixin {
    @Shadow @Final public Level level;
    @Shadow @Final public int x;
    @Shadow @Final public int z;
    @Shadow @Final private ArrayList<Integer> floors;
    @Shadow private void removeFloor(int floor) {}

    @WrapOperation(method = "getEntity(I)Lcom/supermartijn642/movingelevators/blocks/ControllerBlockEntity;", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockEntity(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;"))
    private BlockEntity earthplatform$loadFloor(Level level, BlockPos pos, Operation<BlockEntity> original) {
        MovingElevatorsCompat.load(level, pos, 1, 1, 1);
        return original.call(level, pos);
    }

    @WrapOperation(method = "isCageAvailableAt(IZLnet/minecraft/world/entity/player/Player;)Z", require = 0,
            at = @At(value = "INVOKE", target = "Lcom/supermartijn642/movingelevators/elevator/ElevatorCage;canCreateCage(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;IIILnet/minecraft/world/entity/player/Player;)Z"))
    private boolean earthplatform$loadCageSpace(Level level, BlockPos start, int sizeX, int sizeY, int sizeZ, Player requester, Operation<Boolean> original,
                                          int floor, boolean forceRefresh, Player caller) {
        if (forceRefresh) MovingElevatorsCompat.load(level, start, sizeX, sizeY, sizeZ);
        return original.call(level, start, sizeX, sizeY, sizeZ, requester);
    }

    @Inject(method = "validateControllersExist(Lnet/minecraft/world/level/chunk/ChunkAccess;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$validateLoadedFloors(ChunkAccess chunk, CallbackInfo info) {
        CubeWorld cubes = level == null ? null : CubicLevel.at(level, x, z);
        if (cubes == null) return;
        info.cancel();
        // Back to front, so removing a floor does not skip the next one.
        for (int floor = floors.size() - 1; floor >= 0; floor--) {
            BlockPos pos = new BlockPos(x, floors.get(floor), z);
            if (cubes.isLoaded(pos) && !earthplatform$isController(level.getBlockEntity(pos))) removeFloor(floor);
        }
    }

    private static boolean earthplatform$isController(BlockEntity entity) {
        return entity != null && entity.getClass().getName().equals("com.supermartijn642.movingelevators.blocks.ControllerBlockEntity");
    }
}
