package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.client.ClientCubeWorld;
import java.util.function.Consumer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Flashback writes a snapshot of what the client holds at the start of a recording and every few
 * minutes, and plays a replay from the snapshot before the point a viewer jumps to. It knows vanilla's
 * chunks, not cubes, and leaves {@code writeCustomSnapshot} for mods to add theirs: here every cube,
 * sky top and far column the client holds goes in, so a replay rebuilds the cubic world from any point.
 */
@Pseudo
@Mixin(targets = "com.moulberry.flashback.record.Recorder", remap = false)
abstract class FlashbackSnapshotMixin {
    @Inject(method = "writeCustomSnapshot", at = @At("HEAD"), require = 0)
    private void earthplatform$snapshotCubes(Consumer<Packet<? super ClientGamePacketListener>> consumer, CallbackInfo ci) {
        ClientCubeWorld world = ClientCubeWorld.current();
        if (world != null) world.snapshot(payload -> consumer.accept(new ClientboundCustomPayloadPacket(payload)));
    }
}
