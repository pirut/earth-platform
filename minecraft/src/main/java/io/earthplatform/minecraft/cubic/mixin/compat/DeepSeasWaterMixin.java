package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Create: Deep Seas (and the Create: High Seas boats in the same jar) finds the sea around a ship
 * through CompartmentTracker's "real" block and fluid reads, which go straight to the chunk's
 * sections so they never see a ship's own blocks. In the cubic level those sections are an empty
 * carrier, so every read came back dry: a boat never counted as afloat, its sealed hull was never
 * registered, the sea was drawn inside it and the air in it gave no lift, so ships sat low in the
 * water. World columns are read from the cubes here; ship plots keep the chunk path.
 */
@Pseudo
@Mixin(targets = "com.maxenonyme.createsubmarine.submarine.compartment.CompartmentTracker", remap = false)
abstract class DeepSeasWaterMixin {
    @Nullable
    private static CubeWorld earthplatform$cubes(@Nullable ChunkAccess chunk, BlockPos pos) {
        return chunk instanceof LevelChunk levelChunk ? CubicLevel.at(levelChunk.getLevel(), pos.getX(), pos.getZ()) : null;
    }

    @Inject(method = "realFluidState(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void earthplatform$fluid(Level level, BlockPos pos, CallbackInfoReturnable<FluidState> result) {
        CubeWorld cubes = CubicLevel.at(level, pos.getX(), pos.getZ());
        if (cubes != null) result.setReturnValue(cubes.getFluidState(pos));
    }

    @Inject(method = "realBlockState(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void earthplatform$block(Level level, BlockPos pos, CallbackInfoReturnable<BlockState> result) {
        CubeWorld cubes = CubicLevel.at(level, pos.getX(), pos.getZ());
        if (cubes != null) result.setReturnValue(cubes.getBlockState(pos));
    }

    /** The submarine pressure gauge looks the chunk up itself, then reads it through these. */
    @Inject(method = "realFluidState(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void earthplatform$chunkFluid(ChunkAccess chunk, BlockPos pos, CallbackInfoReturnable<FluidState> result) {
        CubeWorld cubes = earthplatform$cubes(chunk, pos);
        if (cubes != null) result.setReturnValue(cubes.getFluidState(pos));
    }

    @Inject(method = "realBlockState(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void earthplatform$chunkBlock(ChunkAccess chunk, BlockPos pos, CallbackInfoReturnable<BlockState> result) {
        CubeWorld cubes = earthplatform$cubes(chunk, pos);
        if (cubes != null) result.setReturnValue(cubes.getBlockState(pos));
    }
}
