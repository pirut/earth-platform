package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Superb Warfare's shells, rockets and grenades look for something to hit only between the level's build limits. In
 * the cubic level those are the carrier's 0 to 16, so anywhere else they flew through blocks and mobs alike and never
 * went off. The limits are the cubes' here. The same method also asks {@code ServerLevel} for its height, for the
 * mod's own chunk loading of high missiles; that stays as it is.
 */
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile", remap = false)
abstract class SuperbWarfareHitHeightMixin {
    @WrapOperation(method = "tick()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getMinBuildHeight()I"))
    private int earthplatform$hitBottom(Level level, Operation<Integer> original) {
        return CubicLevel.of(level) != null ? CubeWorld.MIN_Y : original.call(level);
    }

    @WrapOperation(method = "tick()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getMaxBuildHeight()I"))
    private int earthplatform$hitTop(Level level, Operation<Integer> original) {
        return CubicLevel.of(level) != null ? CubeWorld.MAX_Y + 1 : original.call(level);
    }
}
