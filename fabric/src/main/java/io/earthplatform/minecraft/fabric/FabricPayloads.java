package io.earthplatform.minecraft.fabric;

import io.earthplatform.minecraft.platform.Payloads;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@link Payloads} on Fabric: each payload type is a Fabric API channel named by its id. A payload
 * is read on the network thread and handled on the game thread. The server handlers register at
 * once, and the client ones wait for the client entry point ({@link #registerClient}).
 */
final class FabricPayloads implements Payloads {
    private record ToClient<T extends Payload>(Type<T> type, Codec<T> codec, Consumer<T> handler) {
        void register() {
            ClientPlayNetworking.registerGlobalReceiver(type.id(), (client, listener, buf, sender) -> {
                T payload = codec.decode(buf);
                client.execute(() -> handler.accept(payload));
            });
        }
    }

    private static final List<ToClient<?>> CLIENT = new ArrayList<>();
    private static final Map<ResourceLocation, Codec<?>> CODECS = new ConcurrentHashMap<>();

    @Override
    public <T extends Payload> Payloads toClient(Type<T> type, Codec<T> codec, Consumer<T> handler) {
        known(type, codec);
        CLIENT.add(new ToClient<>(type, codec, handler));
        return this;
    }

    @Override
    public <T extends Payload> Payloads toServer(Type<T> type, Codec<T> codec, BiConsumer<T, ServerPlayer> handler) {
        known(type, codec);
        ServerPlayNetworking.registerGlobalReceiver(type.id(), (server, player, listener, buf, sender) -> {
            T payload = codec.decode(buf);
            server.execute(() -> handler.accept(payload, player));
        });
        return this;
    }

    private static void known(Type<?> type, Codec<?> codec) {
        if (CODECS.putIfAbsent(type.id(), codec) != null) throw new IllegalStateException("Payload " + type.id() + " registered twice");
    }

    /** A registered payload written out for Fabric API's send. */
    @SuppressWarnings("unchecked")
    static FriendlyByteBuf encode(Payload payload) {
        Codec<Payload> codec = (Codec<Payload>) CODECS.get(payload.type().id());
        if (codec == null) throw new IllegalStateException("Payload " + payload.type().id() + " was never registered");
        FriendlyByteBuf buf = PacketByteBufs.create();
        codec.encode(buf, payload);
        return buf;
    }

    static void registerClient() {
        for (ToClient<?> receiver : CLIENT) receiver.register();
    }
}
