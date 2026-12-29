package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.GrassierGrassCompat;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.BlockAndTintGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Grassier Grass asks a chunk's sections whether there is grass to draw; in a cubic level the cube there answers, and
 * the blades are made from the cube's blocks (see {@link GrassierGrassCompat}). Methods are named without their
 * parameters, whose Minecraft names differ between the mod's NeoForge and Fabric builds. None says {@code require = 0}, the
 * config's own answer: CompatMixinAuditTest would then pass one that finds nothing.
 */
@Pseudo
@Mixin(targets = "com.leonardoinc22.shortgrass.client.render.GrassSectionBuilder", remap = false)
abstract class GrassierGrassSectionMixin {
    @Inject(method = "sectionMayHaveContent", at = @At("HEAD"), cancellable = true, remap = false)
    private static void earthplatform$askTheCube(ClientLevel level, long section, CallbackInfoReturnable<Boolean> result) {
        Boolean answer = GrassierGrassCompat.mayHaveGrass(level, section);
        if (answer != null) result.setReturnValue(answer);
    }

    @ModifyVariable(method = "emit", at = @At("HEAD"), argsOnly = true, remap = false)
    private static BlockAndTintGetter earthplatform$readTheCube(BlockAndTintGetter region) {
        return GrassierGrassCompat.view(region);
    }
}
