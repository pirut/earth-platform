package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.platform.Payloads;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * {@link Payloads} on Forge: one {@link SimpleChannel} per payload type, named by the type's id and
 * versioned by its group, so Forge's login check turns away a client whose group version differs.
 * A server takes only clients with the same version; a client also joins servers without the mod.
 */
final class ForgePayloads implements Payloads {
    /** Every payload travels wrapped in this, so each channel registers the one message class. */
    record Envelope(Payload payload) {}

    private static final Map<ResourceLocation, SimpleChannel> CHANNELS = new ConcurrentHashMap<>();

    private final String version;

    ForgePayloads(String version) { this.version = version; }

    /** The channel a registered payload type travels on. */
    static SimpleChannel channel(Type<?> type) {
        SimpleChannel channel = CHANNELS.get(type.id());
        if (channel == null) throw new IllegalStateException("Payload " + type.id() + " was never registered");
        return channel;
    }

    @Override
    public <T extends Payload> Payloads toClient(Type<T> type, Codec<T> codec, Consumer<T> handler) {
        register(type, codec, NetworkDirection.PLAY_TO_CLIENT, (payload, context) -> handler.accept(payload));
        return this;
    }

    @Override
    public <T extends Payload> Payloads toServer(Type<T> type, Codec<T> codec, BiConsumer<T, ServerPlayer> handler) {
        register(type, codec, NetworkDirection.PLAY_TO_SERVER, (payload, context) -> {
            ServerPlayer player = context.getSender();
            if (player != null) handler.accept(payload, player);
        });
        return this;
    }

    @SuppressWarnings("unchecked")
    private <T extends Payload> void register(Type<T> type, Codec<T> codec, NetworkDirection direction, BiConsumer<T, NetworkEvent.Context> handler) {
        String ours = version;
        SimpleChannel channel = NetworkRegistry.newSimpleChannel(type.id(), () -> ours,
                server -> ours.equals(server) || NetworkRegistry.ABSENT.version().equals(server) || NetworkRegistry.ACCEPTVANILLA.equals(server),
                ours::equals);
        channel.messageBuilder(Envelope.class, 0, direction)
                .encoder((envelope, buf) -> codec.encode(buf, (T) envelope.payload()))
                .decoder(buf -> new Envelope(codec.decode(buf)))
                .consumerMainThread((envelope, context) -> handler.accept((T) envelope.payload(), context.get()))
                .add();
        if (CHANNELS.putIfAbsent(type.id(), channel) != null) throw new IllegalStateException("Payload " + type.id() + " registered twice");
    }
}
