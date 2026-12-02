package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.diagnostics.CorpusRandom;
import java.util.Random;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = {"net.regions_unexplored.world.level.feature.tree.PineTreeFeature",
        "net.regions_unexplored.world.level.feature.tree.LarchTreeFeature"}, remap = false)
abstract class CorpusTreeRandomMixin {
    @Redirect(method = "*", at = @At(value = "NEW", target = "()Ljava/util/Random;"), require = 1)
    private Random worldgate$treeRandom() {
        return CorpusRandom.treeRandom();
    }
}
