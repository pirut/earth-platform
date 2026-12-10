package io.earthplatform.minecraft.cubic.zoom;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import io.earthplatform.minecraft.platform.Loader;
import io.earthplatform.minecraft.platform.Platform;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/**
 * Thread-safe, dimension-keyed, bounded lock-free in-process handoff for singleplayer zoom patches.
 * Bypasses {@link ZoomWire#encodeTile}, 12 KiB framing, per-tick wire byte caps, Netty local-channel
 * copies, {@link ZoomTileAssembler}, and {@link ZoomWire#decodeBody} when the integrated server and
 * client share the same JVM.
 *
 * <p>Delivers {@link LocalPlan} and {@link LocalTile} events in strict FIFO order on one per-dimension
 * queue so a plan always precedes the tiles selected for it. Disabled whenever {@link LocalPipe#ENABLED}
 * ({@code -Dearthplatform.localPipe=false}) is false, on dedicated servers, for remote LAN/multiplayer
 * guests ({@link Platform#channel} non-null), or when a packet-recording replay mod (Flashback or
 * Replay Mod) is installed.
 */
public final class ZoomLocalPipe {
    private static final int MAX_EVENTS = 2048;

    private static final ConcurrentHashMap<ResourceKey<Level>, Channel> CHANNELS = new ConcurrentHashMap<>();
    /** 0 = unchecked, 1 = safe for local pipe, 2 = bypass disabled (dedicated server or replay recorder). */
    private static volatile int bypassDisabled;

    private ZoomLocalPipe() {}

    /** Ordered zoom events delivered on one FIFO queue per dimension so plan/tile ordering matches Netty. */
    public sealed interface Event permits LocalPlan, LocalTile {}

    /** Server-selected zoom plan delivered directly without wire framing. */
    public record LocalPlan(CubePayloads.ZoomPlan plan) implements Event {}

    /**
     * Immutable post-anti-xray zoom tile (or status-only notification) handed directly to the client
     * mesher without wire serialization or decoding.
     */
    public record LocalTile(int cx, int cz, long revision, byte status, @Nullable ZoomTileData data) implements Event {}

    private static final class Channel {
        final ConcurrentLinkedQueue<Event> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger size = new AtomicInteger();

        boolean offer(Event event) {
            if (size.incrementAndGet() > MAX_EVENTS) {
                size.decrementAndGet();
                return false;
            }
            queue.add(event);
            return true;
        }

        @Nullable Event poll() {
            Event event = queue.poll();
            if (event != null) size.decrementAndGet();
            return event;
        }

        boolean isEmpty() { return queue.isEmpty(); }

        int size() { return Math.max(0, size.get()); }

        void clear() {
            while (poll() != null) {}
        }
    }

    private static boolean isBypassDisabled() {
        int state = bypassDisabled;
        if (state != 0) return state == 2;
        boolean disabled;
        try {
            disabled = !Loader.INSTANCE.isClient()
                    || Loader.INSTANCE.isModLoaded("flashback")
                    || Loader.INSTANCE.isModLoaded("replaymod");
        } catch (IllegalStateException noLoader) {
            disabled = false;
        }
        bypassDisabled = disabled ? 2 : 1;
        return disabled;
    }

    /**
     * Client thread: attaches a fresh zoom pipe for {@code dimension}, clearing any prior channel for it.
     * Returns an ownership token to pass back to {@link #detach}.
     */
    public static Object attach(ResourceKey<Level> dimension) {
        Channel channel = new Channel();
        Channel previous = CHANNELS.put(dimension, channel);
        if (previous != null) previous.clear();
        return channel;
    }

    /**
     * Client thread: detaches and clears the zoom pipe identified by {@code token} so no stale tiles
     * survive disconnect, world unload, or dimension change. Safe if a newer client world replaced it.
     */
    public static void detach(ResourceKey<Level> dimension, @Nullable Object token) {
        if (token instanceof Channel channel) {
            CHANNELS.remove(dimension, channel);
            channel.clear();
        }
    }

    /** Clears all queued zoom events for {@code dimension} (e.g. on server shutdown, unzoom, or purge). */
    public static void clear(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        if (channel != null) channel.clear();
    }

    /** Whether any local singleplayer client zoom channel is currently attached and eligible for zero-copy handoff. */
    public static boolean hasLocalClient() {
        return LocalPipe.ENABLED && !CHANNELS.isEmpty() && !isBypassDisabled();
    }

    /**
     * Whether {@code player} in {@code dimension} can receive zero-copy in-process zoom handoffs.
     * Always false for remote multiplayer/LAN guests, dedicated servers, or replay recorders.
     */
    public static boolean isLocal(@Nullable ServerPlayer player, @Nullable ResourceKey<Level> dimension) {
        if (!LocalPipe.ENABLED || player == null || dimension == null || player.connection == null) return false;
        if (!CHANNELS.containsKey(dimension) || isBypassDisabled()) return false;
        if (Platform.INSTANCE.channel(player) != null) return false;
        return player.server == null || player.server.isSingleplayerOwner(player.getGameProfile());
    }

    /** Server thread: enqueues a zoom plan in FIFO order ahead of its tiles. */
    public static boolean sendPlan(@Nullable ResourceKey<Level> dimension, CubePayloads.ZoomPlan plan) {
        if (dimension == null) return false;
        Channel channel = CHANNELS.get(dimension);
        return channel != null && channel.offer(new LocalPlan(plan));
    }

    /** Server thread: hands off an immutable post-anti-xray zoom tile directly to the local client. */
    public static boolean sendTile(@Nullable ResourceKey<Level> dimension, int cx, int cz, long revision,
                                   byte status, @Nullable ZoomTileData data) {
        if (dimension == null) return false;
        Channel channel = CHANNELS.get(dimension);
        return channel != null && channel.offer(new LocalTile(cx, cz, revision, status, data));
    }

    /** Client thread: polls the next ordered zoom event, or null if none wait. */
    @Nullable public static Event poll(@Nullable ResourceKey<Level> dimension) {
        if (dimension == null) return null;
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? null : channel.poll();
    }

    /** Client thread: whether any zoom events are waiting. */
    public static boolean hasEvents(@Nullable ResourceKey<Level> dimension) {
        if (dimension == null) return false;
        Channel channel = CHANNELS.get(dimension);
        return channel != null && !channel.isEmpty();
    }

    /** Diagnostic/test helper: queued event count for {@code dimension}. */
    public static int pendingCount(@Nullable ResourceKey<Level> dimension) {
        if (dimension == null) return 0;
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? 0 : channel.size();
    }
}
