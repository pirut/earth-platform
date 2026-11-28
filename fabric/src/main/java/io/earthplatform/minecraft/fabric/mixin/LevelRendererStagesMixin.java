package io.earthplatform.minecraft.fabric.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.earthplatform.minecraft.cubic.client.CubicClient;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Forge's level render stages, at the points Forge's own patch fires them: after each chunk layer
 * (also in a shader pack's shadow pass, which draws chunk layers through this method), after
 * entities, after block entities and after particles. Applied after Sodium's, which overwrites the
 * chunk layer method. In 1.20.1 the camera's rotation is on the pose stack, so the model view each
 * stage hands on is a copy of the stack's top, as on Forge.
 */
@Mixin(value = LevelRenderer.class, priority = 1100)
abstract class LevelRendererStagesMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private Frustum cullingFrustum;
    @Shadow private Frustum capturedFrustum;

    @Unique private Frustum earthplatform$frustum() { return capturedFrustum != null ? capturedFrustum : cullingFrustum; }

    @Unique private static Matrix4f earthplatform$modelView(PoseStack pose) { return new Matrix4f(pose.last().pose()); }

    @Inject(method = "renderChunkLayer", at = @At("RETURN"))
    private void earthplatform$afterLayer(RenderType type, PoseStack pose, double x, double y, double z, Matrix4f projection, CallbackInfo info) {
        CubicClient.Stage stage = type == RenderType.cutout() ? CubicClient.Stage.AFTER_CUTOUT_BLOCKS
                : type == RenderType.translucent() ? CubicClient.Stage.AFTER_TRANSLUCENT_BLOCKS : null;
        if (stage != null) CubicClient.render(stage, minecraft.gameRenderer.getMainCamera(), earthplatform$frustum(), earthplatform$modelView(pose), projection,
                pose, minecraft.getFrameTime());
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=blockentities"))
    private void earthplatform$afterEntities(PoseStack pose, float partialTick, long finishNanos, boolean outline, Camera camera, GameRenderer renderer,
                                             LightTexture light, Matrix4f projection, CallbackInfo info) {
        CubicClient.render(CubicClient.Stage.AFTER_ENTITIES, camera, earthplatform$frustum(), earthplatform$modelView(pose), projection, pose, partialTick);
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=destroyProgress"))
    private void earthplatform$afterBlockEntities(PoseStack pose, float partialTick, long finishNanos, boolean outline, Camera camera, GameRenderer renderer,
                                                  LightTexture light, Matrix4f projection, CallbackInfo info) {
        CubicClient.render(CubicClient.Stage.AFTER_BLOCK_ENTITIES, camera, earthplatform$frustum(), earthplatform$modelView(pose), projection, pose, partialTick);
    }

    /** Both of vanilla's particle calls: the Fabulous graphics path and the other. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/particle/ParticleEngine;render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;F)V"))
    private void earthplatform$afterParticles(PoseStack pose, float partialTick, long finishNanos, boolean outline, Camera camera, GameRenderer renderer,
                                              LightTexture light, Matrix4f projection, CallbackInfo info) {
        CubicClient.render(CubicClient.Stage.AFTER_PARTICLES, camera, earthplatform$frustum(), earthplatform$modelView(pose), projection, pose, partialTick);
    }
}
