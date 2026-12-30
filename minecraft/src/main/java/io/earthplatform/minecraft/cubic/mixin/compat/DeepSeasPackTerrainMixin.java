package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.earthplatform.minecraft.cubic.compat.DeepSeasOcclusion;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * With Create: Deep Seas, Sodium and Iris: its hull test in the translucent terrain program Iris
 * builds from the game's shader for the pack, which the cubes draw water with. Deep Seas patches
 * only the programs Iris builds for Sodium.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.transform.TransformPatcher", remap = false)
public class DeepSeasPackTerrainMixin {
    @ModifyReturnValue(method = "patchVanilla", at = @At("RETURN"), require = 0, remap = false)
    private static Map<Object, String> earthplatform$dryHulls(Map<Object, String> stages, @Local(argsOnly = true, ordinal = 0) String name) {
        DeepSeasOcclusion occlusion = DeepSeasOcclusion.game();
        return occlusion == null ? stages : occlusion.packTerrain(name, stages);
    }
}
