package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.diagnostics.FaultCorpus;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Installed only in the disposable old-engine checkout. */
@Mixin(RegionFile.class)
abstract class WorldGateRegionWriteMixin {
    @Shadow @Final private Path path;

    @Inject(method = "write", at = @At("HEAD"))
    private void worldgate$failCarrierWrite(ChunkPos chunk, ByteBuffer data, CallbackInfo callback) throws IOException {
        FaultCorpus.checkCarrierWrite(path, chunk);
    }
}
