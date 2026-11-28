package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.play.client.EarthSolarClient;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.LevelTimeAccess;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Localizes client {@code getTimeOfDay(float)} by longitude, latitude and season in Earth worlds,
 * catching vanilla sky, lightmap, clocks, far terrain, layered clouds and Iris shader celestial uniforms.
 * ClientLevel overrides LevelTimeAccess's default here: Mixin 0.8.5 (Forge 47) cannot inject into an interface.
 */
@Mixin(ClientLevel.class)
abstract class CubicLocalTimeMixin implements LevelTimeAccess {
    @Override
    public float getTimeOfDay(float partialTick) {
        float local = EarthSolarClient.timeOfDay((ClientLevel) (Object) this, partialTick);
        return Float.isNaN(local) ? LevelTimeAccess.super.getTimeOfDay(partialTick) : local;
    }
}
