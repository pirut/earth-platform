package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.PhysicsModCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Physics Mod draws its own ocean and snow in place of the game's water and snow faces, building
 * them from the vanilla chunk, which is empty in a cubic world. Its own switches read off there, so
 * the game's water and snow are drawn.
 */
@Pseudo
@Mixin(targets = "net.diebuddies.config.ConfigClient", remap = false)
abstract class PhysicsModWaterSnowMixin {
    @Inject(method = {"areOceanPhysicsEnabled()Z", "areSnowPhysicsEnabled()Z"}, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void earthplatform$offInCubicWorlds(CallbackInfoReturnable<Boolean> info) {
        if (PhysicsModCompat.inCubicWorld()) info.setReturnValue(false);
    }
}
