package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.ChunkyCompat;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Chunky in the Earth world. Its chunks there would be the empty carriers; instead each chunk it
 * asks for has its Earth cubes generated and saved. See {@link ChunkyCompat}.
 */
@Pseudo
@Mixin(targets = {
        "org.popcraft.chunky.platform.ForgeWorld",
        "org.popcraft.chunky.platform.FabricWorld"}, remap = false)
abstract class ChunkyWorldMixin {
    @Inject(method = "getChunkAtAsync", at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$generate(int x, int z, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        ServerLevel world = ChunkyCompat.serverLevel(this);
        if (world == null) return;
        CompletableFuture<Void> earth = ChunkyCompat.generate(world, x, z);
        if (earth != null) cir.setReturnValue(earth);
    }

    @Inject(method = "isChunkGenerated", at = @At("HEAD"), cancellable = true, require = 0)
    private void earthplatform$generated(int x, int z, CallbackInfoReturnable<CompletableFuture<Boolean>> cir) {
        ServerLevel world = ChunkyCompat.serverLevel(this);
        if (world == null) return;
        CompletableFuture<Boolean> earth = ChunkyCompat.generated(world);
        if (earth != null) cir.setReturnValue(earth);
    }
}
