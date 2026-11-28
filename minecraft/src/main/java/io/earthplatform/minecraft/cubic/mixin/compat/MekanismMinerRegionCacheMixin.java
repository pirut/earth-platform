package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.compat.MekanismCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.PathNavigationRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The Digital Miner scans its box on a worker thread over a {@link PathNavigationRegion} snapshot of
 * chunks. In the cubic level those chunks are empty carriers, so it found nothing to mine. Swap the
 * snapshot for a cubic region captured on the server thread (see {@link MekanismCompat}).
 */
@Pseudo
@Mixin(targets = "mekanism.common.tile.machine.TileEntityDigitalMiner", remap = false)
abstract class MekanismMinerRegionCacheMixin {
    @WrapOperation(method = "start", require = 0,
            at = @At(value = "NEW", remap = true,
                    target = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/PathNavigationRegion;"))
    private PathNavigationRegion earthplatform$cubicCache(Level level, BlockPos min, BlockPos max,
                                                          Operation<PathNavigationRegion> original) {
        PathNavigationRegion region = MekanismCompat.minerRegion(level, min, max);
        return region != null ? region : original.call(level, min, max);
    }
}
