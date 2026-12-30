package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.play.client.GreenSlopes;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells {@link GreenSlopes} which level comes (null as one is left), before any of its blocks is meshed. */
@Mixin(Minecraft.class)
abstract class EarthGrassLevelMixin {
    @Inject(method = "updateLevelInEngines", at = @At("HEAD"))
    private void earthplatform$levelChanges(@Nullable ClientLevel level, CallbackInfo info) {
        GreenSlopes.levelChanges(level);
    }
}
