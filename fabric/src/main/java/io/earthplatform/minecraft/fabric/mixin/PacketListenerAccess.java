package io.earthplatform.minecraft.fabric.mixin;

import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A player's connection, which Forge exposes and vanilla keeps private. */
@Mixin(ServerGamePacketListenerImpl.class)
public interface PacketListenerAccess {
    @Accessor("connection") Connection earthplatform$connection();
}
