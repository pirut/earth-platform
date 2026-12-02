package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.client.FarLod;
import java.util.Set;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Raises Iris 1.8's hardcoded 16-target limit to 32 so shader packs compiled with {@code VOXY}
 * defined (such as Complementary r5.10, which requests {@code colortex18} and {@code colortex19}
 * in {@code deferred1}) can build their pipeline. Iris allocates targets lazily, so packs that
 * stay within 0..15 allocate nothing extra. Skipped when Iris is not installed.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.properties.PackRenderTargetDirectives", remap = false)
abstract class CubicIrisRenderTargetsMixin {
    @Shadow @Final @Mutable
    public static Set<Integer> BASELINE_SUPPORTED_RENDER_TARGETS;

    @Inject(method = "<clinit>", at = @At("TAIL"), require = 0, remap = false)
    private static void earthplatform$expandRenderTargets(CallbackInfo info) {
        BASELINE_SUPPORTED_RENDER_TARGETS = FarLod.expandRenderTargets(BASELINE_SUPPORTED_RENDER_TARGETS);
    }
}
