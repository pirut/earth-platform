package io.earthplatform.minecraft.platform;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * Registers the mod's network payloads with the loader. Minecraft 1.20.1 has no custom payload
 * types or stream codecs, so this interface carries its own: a payload names its {@link Type}, and a
 * {@link Codec} writes and reads it on a {@link FriendlyByteBuf}. Each type travels on a channel of
 * its own, named by its id. Handlers run on the game thread, client ones only in a game client.
 */
public interface Payloads {
    /** A message the mod sends; {@link Platform#sendToPlayer} and {@link Platform#sendToServer} take one. */
    interface Payload {
        Type<? extends Payload> type();
    }

    /** A payload's network id, one per payload record. */
    record Type<T extends Payload>(ResourceLocation id) {}

    /** How a payload is written to and read from the wire. */
    record Codec<T>(BiConsumer<FriendlyByteBuf, T> encoder, Function<FriendlyByteBuf, T> decoder) {
        public void encode(FriendlyByteBuf buf, T value) { encoder.accept(buf, value); }

        public T decode(FriendlyByteBuf buf) { return decoder.apply(buf); }
    }

    <T extends Payload> Payloads toClient(Type<T> type, Codec<T> codec, Consumer<T> handler);

    <T extends Payload> Payloads toServer(Type<T> type, Codec<T> codec, BiConsumer<T, ServerPlayer> handler);
}
