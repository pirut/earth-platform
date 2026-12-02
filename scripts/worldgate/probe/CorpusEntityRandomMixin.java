package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.diagnostics.CorpusRandom;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Entity.class)
abstract class CorpusEntityRandomMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/util/RandomSource;create()Lnet/minecraft/util/RandomSource;"), require = 1)
    private RandomSource worldgate$entityRandom() {
        return CorpusRandom.entityRandom();
    }
}
