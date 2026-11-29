package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.play.client.EarthSolarClient;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.LevelTimeAccess;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Localizes client {@code getTimeOfDay(float)} by longitude, latitude and season in Earth worlds,
 * catching vanilla sky, lightmap, clocks, far terrain, layered clouds and Iris shader celestial uniforms.
 * ClientLevel overrides LevelTimeAccess's default here: Mixin 0.8.5 (Forge 47) cannot inject into an interface.
 * Elsewhere it returns the default's own body: Mixin turns a {@code LevelTimeAccess.super} call here into
 * an interface call on ClientLevel, which the JVM rejects.
 */
@Mixin(ClientLevel.class)
abstract class CubicLocalTimeMixin implements LevelTimeAccess {
    @Override
    public float getTimeOfDay(float partialTick) {
        float local = EarthSolarClient.timeOfDay((ClientLevel) (Object) this, partialTick);
        return Float.isNaN(local) ? dimensionType().timeOfDay(dayTime()) : local;
    }
}
