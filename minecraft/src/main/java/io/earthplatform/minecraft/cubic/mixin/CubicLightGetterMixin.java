package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * A cubic level's light comes from its cubes rather than the carrier's light engine; canSeeSky follows. Level
 * overrides BlockAndTintGetter's defaults here: Mixin 0.8.5 (Forge 47) cannot inject into an interface.
 * Other levels get the defaults' own bodies: Mixin turns a {@code BlockAndTintGetter.super} call here
 * into an interface call on Level, which the JVM rejects.
 */
@Mixin(Level.class)
abstract class CubicLightGetterMixin implements BlockAndTintGetter {
    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        CubeWorld cubes = CubicLevel.at((Level) (Object) this, pos.getX(), pos.getZ());
        return cubes != null ? cubes.getBrightness(layer, pos) : getLightEngine().getLayerListener(layer).getLightValue(pos);
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
        CubeWorld cubes = CubicLevel.at((Level) (Object) this, pos.getX(), pos.getZ());
        return cubes != null ? cubes.getRawBrightness(pos, amount) : getLightEngine().getRawBrightness(pos, amount);
    }
}
