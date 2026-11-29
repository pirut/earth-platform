package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.earthplatform.minecraft.cubic.compat.create.CreateHeights;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Create's chorus fruit potato clamps the target's new Y to {@code 0..level.getHeight()-1}, which in
 * the cubic level is the 16-block carrier: hits below Y 0 teleported to Y 0 and nothing went above Y 15.
 * It clamps to the cubes' range instead, and only in a cubic level. This clamp is the one height call
 * in {@code execute}, which the generic Create height rewrite leaves alone for that reason. Forge only.
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.equipment.potatoCannon.AllPotatoProjectileEntityHitActions$ChorusTeleport", remap = false)
abstract class CreateChorusClampMixin {
    @WrapOperation(method = "execute", require = 0,
            at = @At(value = "INVOKE", remap = true, target = "Lnet/minecraft/util/Mth;clamp(DDD)D"))
    private double earthplatform$clampToCubes(double value, double min, double max, Operation<Double> original,
            @Local(argsOnly = true) EntityHitResult hit) {
        var level = hit.getEntity().level();
        return original.call(value, CreateHeights.teleportMin(level, min), CreateHeights.teleportMax(level, max));
    }
}
