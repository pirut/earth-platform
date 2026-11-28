package io.earthplatform.minecraft.cubic.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.earthplatform.minecraft.cubic.play.client.EarthClouds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws Earth's raised deck when no other renderer owns the clouds. Create Sky at priority 900
 * draws first; this fallback runs afterward, but still before Sodium at priority 1000.
 */
@Mixin(value = LevelRenderer.class, priority = 950)
abstract class EarthCloudsMixin {
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void earthplatform$earthClouds(PoseStack pose, Matrix4f projection, float partialTick,
                                           double camX, double camY, double camZ, CallbackInfo ci) {
        // 1.20.1 hands over the pose stack the level is drawn with, not a view matrix: its top is the camera's turn.
        if (EarthClouds.render(Minecraft.getInstance().level, new Matrix4f(pose.last().pose()), projection, partialTick, camX, camY, camZ)) ci.cancel();
    }
}
