package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.play.client.GreenSlopes;
import java.util.Map;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands {@link GreenSlopes} the game's table of block models each time a resource load fills it. Not required: a mod
 * that replaces the table leaves grass as it is, and that is no reason to stop the game.
 */
@Mixin(BlockModelShaper.class)
abstract class EarthGrassModelsMixin {
    @Inject(method = "replaceCache", at = @At("TAIL"), require = 0)
    private void earthplatform$modelsLoaded(Map<BlockState, BakedModel> models, CallbackInfo info) {
        GreenSlopes.modelsLoaded(models);
    }
}
