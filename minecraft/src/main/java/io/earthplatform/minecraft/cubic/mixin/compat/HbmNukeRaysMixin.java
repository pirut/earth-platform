package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.compat.HbmCompat;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gives HBM's Nuclear Tech (NTM Continuum) nuclear blasts their crater in the cubic level. The blast
 * bounded its rays by the level's build height (the 16-block carrier), read blocks from the empty
 * carrier chunks on worker threads, and carved the crater into the carriers' sections. Here its
 * height range becomes the blast's own reach, its rays read the cubes, and it removes blocks through
 * the level, which HBM does itself when its section carving is turned off.
 */
@Pseudo
@Mixin(targets = "com.hbm.explosion.ExplosionNukeRayBatched", remap = false)
abstract class HbmNukeRaysMixin {
    /** The cubes this blast reads, or null in a level without cubes. */
    @Unique @Nullable private volatile HbmCompat.Blast earthplatform$blast;

    @WrapOperation(method = "<init>(Lnet/minecraft/world/level/Level;IIIII)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getMinBuildHeight()I"))
    private int earthplatform$blastBottom(Level level, Operation<Integer> original, @Local(argsOnly = true, ordinal = 1) int y, @Local(argsOnly = true, ordinal = 4) int reach) {
        return CubicLevel.of(level) != null ? HbmCompat.blastBottom(y, reach) : original.call(level);
    }

    @WrapOperation(method = "<init>(Lnet/minecraft/world/level/Level;IIIII)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getMaxBuildHeight()I"))
    private int earthplatform$blastTop(Level level, Operation<Integer> original, @Local(argsOnly = true, ordinal = 1) int y, @Local(argsOnly = true, ordinal = 4) int reach) {
        return CubicLevel.of(level) != null ? HbmCompat.blastTop(y, reach) : original.call(level);
    }

    @Inject(method = "<init>(Lnet/minecraft/world/level/Level;IIIII)V", at = @At("RETURN"), require = 0)
    private void earthplatform$takeCubes(Level level, int x, int y, int z, int strength, int reach, CallbackInfo info) {
        CubeWorld cubes = CubicLevel.at(level, x, z);
        if (cubes != null && cubes.isOwnerThread()) earthplatform$blast = new HbmCompat.Blast(cubes, x, y, z, reach);
    }

    @WrapOperation(method = "marchOne", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/LevelChunk;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState earthplatform$cubeState(LevelChunk chunk, BlockPos pos, Operation<BlockState> original) {
        HbmCompat.Blast blast = earthplatform$blast;
        return blast != null ? blast.state(pos) : original.call(chunk, pos);
    }

    /** Carving writes the carrier's sections; without it HBM clears the same blocks through the level. */
    @ModifyExpressionValue(method = "processChunkBlocks", require = 0,
            at = @At(value = "FIELD", target = "Lcom/hbm/config/BombConfig;craterSectionCarve:Z"))
    private boolean earthplatform$clearThroughLevel(boolean carve) {
        return carve && earthplatform$blast == null;
    }
}
