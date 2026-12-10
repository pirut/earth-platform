package io.earthplatform.minecraft.platform;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * Registers the mod's network payloads with the loader. Handlers run on the game thread, client
 * ones only in a game client.
 */
public interface Payloads {
    <T extends CustomPacketPayload> Payloads toClient(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, Consumer<T> handler);

    <T extends CustomPacketPayload> Payloads toServer(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler);

    /**
     * Registers an optional server-to-client channel whose absence on either side does not block connecting.
     * Senders must check {@link Platform#canSendToPlayer} before sending on it.
     */
    default <T extends CustomPacketPayload> Payloads optionalToClient(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, Consumer<T> handler) {
        return toClient(type, codec, handler);
    }

    /**
     * Registers an optional client-to-server channel whose absence on either side does not block connecting.
     * Senders must check {@link ClientPlatform#canSendToServer} before sending on it.
     */
    default <T extends CustomPacketPayload> Payloads optionalToServer(CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
        return toServer(type, codec, handler);
    }
}
