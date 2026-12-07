package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Create Big Cannons reads the block a shell hit, a shrapnel piece hit or a damaged block sits in
 * straight from its chunk ({@code level.getChunkAt(pos).getBlockState(pos)}). In the cubic level that
 * chunk is an empty carrier, so every block read as air: shells found nothing to stop them, flew on
 * through the ground for millions of blocks, and nothing they hit took damage. Those reads come from
 * the cubes here; Sable ship plots keep the chunk path.
 */
@Pseudo
@Mixin(targets = {
        "rbasamoyai.createbigcannons.munitions.AbstractCannonProjectile",
        "rbasamoyai.createbigcannons.munitions.big_cannon.shrapnel.ShrapnelBurst",
        "rbasamoyai.createbigcannons.base.PartialBlockDamageManager"
}, remap = false)
abstract class BigCannonsChunkReadsMixin {
    @Nullable
    private static CubeWorld earthplatform$cubes(ChunkAccess chunk, BlockPos pos) {
        return chunk instanceof LevelChunk levelChunk ? CubicLevel.at(levelChunk.getLevel(), pos.getX(), pos.getZ()) : null;
    }

    @WrapOperation(method = {"clipAndDamage()V", "tick(Lnet/minecraft/world/level/Level;)V"}, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/LevelChunk;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState earthplatform$levelChunkBlock(LevelChunk chunk, BlockPos pos, Operation<BlockState> original) {
        CubeWorld cubes = earthplatform$cubes(chunk, pos);
        return cubes != null ? cubes.getBlockState(pos) : original.call(chunk, pos);
    }

    @WrapOperation(method = "onSubProjectileHitBlock", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState earthplatform$chunkBlock(ChunkAccess chunk, BlockPos pos, Operation<BlockState> original) {
        CubeWorld cubes = earthplatform$cubes(chunk, pos);
        return cubes != null ? cubes.getBlockState(pos) : original.call(chunk, pos);
    }
}
