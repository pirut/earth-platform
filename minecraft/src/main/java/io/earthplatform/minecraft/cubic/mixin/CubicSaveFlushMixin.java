package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.CubicEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProgressListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tells the cube save whether the level save it runs in was asked to flush. The periodic save is not
 * (the game does not wait for its own chunks then), so the cube regions are handed to their writer
 * and the server thread goes on; a flushing save ({@code /save-all flush}, stopping) waits as before.
 */
@Mixin(ServerLevel.class)
abstract class CubicSaveFlushMixin {
    @Inject(method = "save", at = @At("HEAD"))
    private void earthplatform$saveStarts(ProgressListener progress, boolean flush, boolean skipSave, CallbackInfo info) {
        CubicEvents.saveFlushes = flush;
    }

    @Inject(method = "save", at = @At("RETURN"))
    private void earthplatform$saveEnds(ProgressListener progress, boolean flush, boolean skipSave, CallbackInfo info) {
        CubicEvents.saveFlushes = true;
    }
}
