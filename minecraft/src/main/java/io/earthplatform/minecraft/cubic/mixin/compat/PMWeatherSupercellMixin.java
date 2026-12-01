package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.sugar.Local;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.compat.PMWeatherCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Tracks real cubic terrain elevation for early-stage supercells instead of clamping them to Y=69. */
@Pseudo
@Mixin(targets = "dev.protomanly.pmweather.weather.storms.Supercell", remap = false)
abstract class PMWeatherSupercellMixin {
    @ModifyConstant(method = "changeY", constant = @Constant(doubleValue = 69.0d), require = 0)
    private double earthplatform$cubicTerrainHeight(double original, @Local(argsOnly = true) BlockPos blockPos) {
        // The level is Storm's field, not Supercell's own, so it cannot be shadowed here.
        Level level = (Object) this instanceof PMWeatherCompat.StormLevel storm ? storm.earthplatform$level() : null;
        return level != null && CubicLevel.of(level) != null ? blockPos.getY() : original;
    }
}
