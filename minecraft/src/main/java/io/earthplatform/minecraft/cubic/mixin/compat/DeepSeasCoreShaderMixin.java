package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.shaders.Program;
import io.earthplatform.minecraft.cubic.compat.DeepSeasOcclusion;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * With Create: Deep Seas and Sodium: its hull test in the game's translucent terrain shader as the
 * game first builds it. Veil then builds it again ({@link DeepSeasVeilShaderMixin}), but keeps this
 * first program for when its extra render buffers are off.
 */
@Mixin(Program.class)
public class DeepSeasCoreShaderMixin {
    /** The vertex source the fragment that follows is linked with. */
    @Unique private static String earthplatform$vertex;

    @WrapOperation(method = "compileShaderInternal",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;glShaderSource(ILjava/util/List;)V", remap = false))
    private static void earthplatform$dryHulls(int shader, List<String> source, Operation<Void> original,
            @Local(argsOnly = true) Program.Type type, @Local(argsOnly = true, ordinal = 0) String name) {
        DeepSeasOcclusion occlusion = DeepSeasOcclusion.game();
        if (occlusion != null && DeepSeasOcclusion.terrain(name)) {
            String joined = String.join("", source);
            if (type == Program.Type.VERTEX) earthplatform$vertex = joined;
            else {
                String patched = occlusion.coreFragment(name, earthplatform$vertex, joined);
                if (!patched.equals(joined)) source = List.of(patched);
            }
        }
        original.call(shader, source);
    }
}
