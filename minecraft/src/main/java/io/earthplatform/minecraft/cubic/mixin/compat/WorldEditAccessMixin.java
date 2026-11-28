package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.compat.WorldEditCompat;
import java.lang.ref.WeakReference;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * WorldEdit's block writer reads, writes and broadcasts through the carrier LevelChunk and its
 * 16-block section array; in the cubic level each of those goes to the cubes (see {@link WorldEditCompat}).
 */
@Pseudo
@Mixin(targets = {
        "com.sk89q.worldedit.forge.internal.ForgeWorldNativeAccess",
        "com.sk89q.worldedit.fabric.internal.FabricWorldNativeAccess"}, remap = false)
abstract class WorldEditAccessMixin {
    @Shadow @Final private WeakReference<? extends Level> world;

    @Unique
    @Nullable
    private ServerLevel earthplatform$serverLevel() {
        return world != null && world.get() instanceof ServerLevel server ? server : null;
    }

    @Inject(method = {
            "getBlockState(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            "getBlockState(Lnet/minecraft/class_2818;Lnet/minecraft/class_2338;)Lnet/minecraft/class_2680;"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$cubeState(LevelChunk chunk, BlockPos pos, CallbackInfoReturnable<BlockState> result) {
        CubeWorld cubes = WorldEditCompat.cubes(chunk.getLevel(), pos);
        if (cubes != null) result.setReturnValue(cubes.getBlockState(pos));
    }

    @Inject(method = {
            "setBlockState(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;",
            "setBlockState(Lnet/minecraft/class_2818;Lnet/minecraft/class_2338;Lnet/minecraft/class_2680;)Lnet/minecraft/class_2680;"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$cubeSet(LevelChunk chunk, BlockPos pos, BlockState state, CallbackInfoReturnable<BlockState> result) {
        CubeWorld cubes = WorldEditCompat.cubes(chunk.getLevel(), pos);
        if (cubes != null) result.setReturnValue(WorldEditCompat.write(cubes, pos, state, this));
    }

    /** Cube light follows each stored block by itself; the carrier's light engine has no section there. */
    @Inject(method = {
            "updateLightingForBlock(Lnet/minecraft/core/BlockPos;)V",
            "updateLightingForBlock(Lnet/minecraft/class_2338;)V"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$cubeLight(BlockPos pos, CallbackInfo info) {
        ServerLevel level = earthplatform$serverLevel();
        if (level != null && CubicLevel.at(level, pos.getX(), pos.getZ()) != null) info.cancel();
    }

    @WrapOperation(method = "updateTileEntity", require = 0,
            at = @At(value = "INVOKE", remap = true, target = "Lnet/minecraft/world/level/chunk/LevelChunk;getBlockEntity(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;"))
    private BlockEntity earthplatform$cubeEntity(LevelChunk chunk, BlockPos pos, Operation<BlockEntity> original) {
        return WorldEditCompat.cubes(chunk.getLevel(), pos) != null ? chunk.getLevel().getBlockEntity(pos) : original.call(chunk, pos);
    }

    @Inject(method = {
            "notifyBlockUpdate(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V",
            "notifyBlockUpdate(Lnet/minecraft/class_2818;Lnet/minecraft/class_2338;Lnet/minecraft/class_2680;Lnet/minecraft/class_2680;)V"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$cubeNotify(LevelChunk chunk, BlockPos pos, BlockState old, BlockState state, CallbackInfo info) {
        ServerLevel level = earthplatform$serverLevel();
        if (level == null || CubicLevel.at(level, pos.getX(), pos.getZ()) == null) return;
        level.sendBlockUpdated(pos, old, state, 3);
        info.cancel();
    }

    /** Cubes are sent to whoever holds them, so the carrier's ticking status says nothing about who sees the change. */
    @Inject(method = {
            "isChunkTicking(Lnet/minecraft/world/level/chunk/LevelChunk;)Z",
            "isChunkTicking(Lnet/minecraft/class_2818;)Z"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$cubeTicking(LevelChunk chunk, CallbackInfoReturnable<Boolean> result) {
        if (CubicLevel.at(chunk.getLevel(), chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ()) != null) result.setReturnValue(true);
    }

    @Inject(method = {
            "markBlockChanged(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V",
            "markBlockChanged(Lnet/minecraft/class_2818;Lnet/minecraft/class_2338;)V"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$cubeChanged(LevelChunk chunk, BlockPos pos, CallbackInfo info) {
        ServerLevel level = earthplatform$serverLevel();
        if (level == null || CubicLevel.at(level, pos.getX(), pos.getZ()) == null) return;
        level.getChunkSource().blockChanged(pos);
        info.cancel();
    }
}
