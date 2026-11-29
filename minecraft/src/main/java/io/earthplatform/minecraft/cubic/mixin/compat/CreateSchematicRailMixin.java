package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.CreateSchematicCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Create's {@code BlockHelper.placeRailWithoutUpdate} writes rails straight into the carrier
 * {@code LevelChunk}'s section array, which throws {@code ArrayIndexOutOfBoundsException} above the
 * carrier height (Y 320 with Sable, Y 16 without) and bypasses the cube store everywhere else.
 * Cubic columns write directly to the cube store without triggering {@code onPlace} auto-shaping.
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.foundation.utility.BlockHelper", remap = false)
abstract class CreateSchematicRailMixin {
    @Inject(method = "placeRailWithoutUpdate(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void earthplatform$placeRailInCubes(Level world, BlockState state, BlockPos target, CallbackInfo ci) {
        if (CreateSchematicCompat.placeRailInCubes(world, state, target)) {
            ci.cancel();
        }
    }
}
