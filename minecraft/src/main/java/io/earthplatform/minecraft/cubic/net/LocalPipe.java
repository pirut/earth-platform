package io.earthplatform.minecraft.cubic.net;

import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.platform.Loader;
import io.earthplatform.minecraft.platform.Platform;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Thread-safe, dimension-keyed, bounded in-process handoff for integrated-server singleplayer.
 * Bypasses wire serialization, Netty local-channel copies, and client packet decoding for near
 * cubes and far-terrain columns when the integrated server and client share the same JVM.
 *
 * <p>Disabled with {@code -Dearthplatform.localPipe=false}, on dedicated servers, for remote LAN/multiplayer
 * players ({@link Platform#channel} non-null), or when a packet-recording replay mod (Flashback or
 * Replay Mod) is installed. Channels are attached by the client level and detached/cleared cleanly on
 * level unload, disconnect, respawn, and server shutdown so no stale payloads ever leak across worlds.
 */
public final class LocalPipe {
    /** Enabled by default; set {@code -Dearthplatform.localPipe=false} to force the Netty wire path. */
    public static final boolean ENABLED = !"false".equals(System.getProperty("earthplatform.localPipe"));

    private static final int MAX_CUBES = 32_768;
    private static final int MAX_FAR_REAL = 32_768;
    private static final int MAX_FAR_PREVIEWS = 32_768;

    private static final ConcurrentHashMap<ResourceKey<Level>, Channel> CHANNELS = new ConcurrentHashMap<>();
    private static final AtomicLong NEXT_CUBE_EPOCH = new AtomicLong(1L);
    /** 0 = unchecked, 1 = safe for local pipe, 2 = bypass disabled (dedicated server or replay recorder). */
    private static volatile int bypassDisabled;

    /** Result of an epoch-checked near-cube handoff into {@link LocalPipe}. */
    public enum CubeSendResult { SENT, EPOCH_MISMATCH, FULL }

    private LocalPipe() {}

    /** Ordered near-cube events delivered on one FIFO queue per dimension so ordering matches Netty. */
    public sealed interface CubeEvent permits CubeSection, CubeUnloadEvent, BlockChangesEvent, ColumnTopsEvent {}

    /** A near cube with an independently copied {@link LevelChunkSection} and block entity update tags. */
    public record CubeSection(int x, int y, int z, LevelChunkSection section, List<CompoundTag> blockEntities) implements CubeEvent {}

    /** Near cubes unloaded for the local player. */
    public record CubeUnloadEvent(long[] keys) implements CubeEvent {}

    /** Block changes inside near cubes already sent to the local player. */
    public record BlockChangesEvent(CubePayloads.BlockChanges changes) implements CubeEvent {}

    /** Column sky tops for one 16x16 cube column. */
    public record ColumnTopsEvent(CubePayloads.ColumnTops tops) implements CubeEvent {}

    /**
     * An immutable far-terrain column ready for direct client installation without serialization or decoding.
     * Either {@code packet} (compact vertical runs) or {@code sections} (dense voxel sections) is non-null.
     * {@code said} is what goes ahead of it on the wire, null for a stand-in.
     */
    public record FarColumn(long key, int bottom, @Nullable LevelChunkSection[] sections, short[] drops,
                            @Nullable FarSurfacePacket packet, boolean preview, int estimatedBytes, @Nullable CubePayloads.FarAsOf said,
                            @Nullable byte[] depths) {
        public FarColumn(long key, int bottom, @Nullable LevelChunkSection[] sections, short[] drops,
                         @Nullable FarSurfacePacket packet, boolean preview, int estimatedBytes) {
            this(key, bottom, sections, drops, packet, preview, estimatedBytes, null, null);
        }
    }

    private static final class BoundedQueue<T> {
        final int limit;
        final ConcurrentLinkedQueue<T> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger size = new AtomicInteger();

        BoundedQueue(int limit) { this.limit = limit; }

        boolean offer(T item) {
            if (size.incrementAndGet() > limit) {
                size.decrementAndGet();
                return false;
            }
            queue.add(item);
            return true;
        }

        @Nullable T poll() {
            T item = queue.poll();
            if (item != null) size.decrementAndGet();
            return item;
        }

        boolean isEmpty() { return queue.isEmpty(); }

        int size() { return Math.max(0, size.get()); }

        void clear() {
            while (poll() != null) {}
        }
    }

    /**
     * Bounded FIFO queue for real far columns that deduplicates by column key: re-offering an already-pending key
     * replaces its payload in place instead of enqueuing duplicate work, and exposes O(1) pending-key lookup for
     * {@link LocalPipe#hasPendingFarReal}.
     */
    private static final class DedupFarQueue {
        private final int limit;
        private final Long2ObjectLinkedOpenHashMap<FarColumn> pending = new Long2ObjectLinkedOpenHashMap<>();

        DedupFarQueue(int limit) { this.limit = limit; }

        synchronized boolean offer(FarColumn column) {
            long key = column.key();
            if (pending.containsKey(key)) {
                pending.put(key, column);
                return true;
            }
            if (pending.size() >= limit) return false;
            pending.put(key, column);
            return true;
        }

        @Nullable synchronized FarColumn poll() {
            return pending.isEmpty() ? null : pending.removeFirst();
        }

        synchronized boolean contains(long key) {
            return pending.containsKey(key);
        }

        synchronized boolean isEmpty() { return pending.isEmpty(); }

        synchronized int size() { return pending.size(); }

        synchronized void clear() { pending.clear(); }
    }

    private static final class Channel {
        final Object cubesLock = new Object();
        final BoundedQueue<CubeEvent> cubes = new BoundedQueue<>(MAX_CUBES);
        final AtomicLong cubeEpoch = new AtomicLong(NEXT_CUBE_EPOCH.incrementAndGet());
        final DedupFarQueue farReal = new DedupFarQueue(MAX_FAR_REAL);
        final BoundedQueue<FarColumn> farPreviews = new BoundedQueue<>(MAX_FAR_PREVIEWS);
        @Nullable final Runnable onCubesQueued;
        final AtomicBoolean wakePending = new AtomicBoolean();

        Channel(@Nullable Runnable onCubesQueued) {
            this.onCubesQueued = onCubesQueued;
        }

        long cubeEpoch() {
            return cubeEpoch.get();
        }

        void signalCubes() {
            if (onCubesQueued != null && wakePending.compareAndSet(false, true)) {
                onCubesQueued.run();
            }
        }

        CubeSendResult offerCube(CubeEvent event, long expectedEpoch) {
            synchronized (cubesLock) {
                if (expectedEpoch != 0L && cubeEpoch.get() != expectedEpoch) return CubeSendResult.EPOCH_MISMATCH;
                if (!cubes.offer(event)) return CubeSendResult.FULL;
            }
            signalCubes();
            return CubeSendResult.SENT;
        }

        boolean offerFar(FarColumn column) {
            return column.preview() ? farPreviews.offer(column) : farReal.offer(column);
        }

        @Nullable FarColumn pollFarReal() {
            return farReal.poll();
        }

        boolean hasPendingFarReal(long key) {
            return farReal.contains(key);
        }

        void clearCubes() {
            synchronized (cubesLock) {
                cubes.clear();
                wakePending.set(false);
                cubeEpoch.set(NEXT_CUBE_EPOCH.incrementAndGet());
            }
        }

        void clearAll() {
            synchronized (cubesLock) {
                cubes.clear();
                wakePending.set(false);
                cubeEpoch.set(NEXT_CUBE_EPOCH.incrementAndGet());
            }
            farReal.clear();
            farPreviews.clear();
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
     * Client thread: attaches a fresh pipe for {@code dimension}, clearing any prior channel for it.
     * Returns an ownership token to pass back to {@link #detach}.
     */
    public static Object attach(ResourceKey<Level> dimension) {
        return attach(dimension, null);
    }

    /**
     * Client thread: attaches a fresh pipe for {@code dimension} with an optional coalesced wakeup
     * callback invoked whenever the server enqueues near-cube events (e.g. submitting a drain onto
     * Minecraft's client event loop so cubes land in FIFO order with vanilla Netty packets).
     */
    public static Object attach(ResourceKey<Level> dimension, @Nullable Runnable onCubesQueued) {
        Channel channel = new Channel(onCubesQueued);
        Channel previous = CHANNELS.put(dimension, channel);
        if (previous != null) previous.clearAll();
        return channel;
    }

    /** Client thread: clears the coalesced wakeup flag before draining cubes so concurrent offers re-arm it. */
    public static void clearWake(@Nullable Object token) {
        if (token instanceof Channel channel) channel.wakePending.set(false);
    }

    /**
     * Client thread: detaches and clears the pipe identified by {@code token} so no stale payloads
     * survive disconnect or dimension change. Safe if a newer client world already replaced it.
     */
    public static void detach(ResourceKey<Level> dimension, @Nullable Object token) {
        if (token instanceof Channel channel) {
            CHANNELS.remove(dimension, channel);
            channel.clearAll();
        }
    }

    /** Clears all queued cube and far-column payloads for {@code dimension} (e.g. on server shutdown). */
    public static void clear(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        if (channel != null) channel.clearAll();
    }

    /** Clears queued near-cube events for {@code dimension} (e.g. on client respawn reset). */
    public static void clearCubes(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        if (channel != null) channel.clearCubes();
    }

    /** Whether any local singleplayer client channel is currently attached and eligible for zero-copy handoff. */
    public static boolean hasLocalClient() {
        return ENABLED && !CHANNELS.isEmpty() && !isBypassDisabled();
    }

    /**
     * Whether {@code player} in {@code dimension} can receive zero-copy in-process terrain handoffs.
     * Always false for remote multiplayer/LAN guests, fake players, dedicated servers, or replay recorders.
     */
    public static boolean isLocal(ServerPlayer player, ResourceKey<Level> dimension) {
        if (!ENABLED || player.connection == null || !CHANNELS.containsKey(dimension)) return false;
        if (isBypassDisabled()) return false;
        if (Platform.INSTANCE.channel(player) != null) return false;
        return player.server == null || player.server.isSingleplayerOwner(player.getGameProfile());
    }

    /** Current near-cube epoch for {@code dimension}, or 0 if no local channel is attached. */
    public static long cubeEpoch(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? 0L : channel.cubeEpoch();
    }

    /** Server thread: hands off an independently copied near-cube section directly to the local client. */
    public static boolean sendCube(ResourceKey<Level> dimension, int x, int y, int z,
                                   LevelChunkSection section, List<CompoundTag> blockEntities) {
        return sendCube(dimension, 0L, x, y, z, section, blockEntities) == CubeSendResult.SENT;
    }

    /** Server thread: epoch-checked near-cube handoff so sends racing a client respawn reset never drop silently. */
    public static CubeSendResult sendCube(ResourceKey<Level> dimension, long expectedEpoch, int x, int y, int z,
                                          LevelChunkSection section, List<CompoundTag> blockEntities) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? CubeSendResult.EPOCH_MISMATCH : channel.offerCube(new CubeSection(x, y, z, section, blockEntities), expectedEpoch);
    }

    /** Server thread: enqueues a near-cube unload in FIFO order with local cubes. */
    public static boolean sendUnload(ResourceKey<Level> dimension, long[] keys) {
        return sendUnload(dimension, 0L, keys) == CubeSendResult.SENT;
    }

    /** Server thread: epoch-checked near-cube unload handoff. */
    public static CubeSendResult sendUnload(ResourceKey<Level> dimension, long expectedEpoch, long[] keys) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? CubeSendResult.EPOCH_MISMATCH : channel.offerCube(new CubeUnloadEvent(keys), expectedEpoch);
    }

    /** Server thread: enqueues block changes in FIFO order with local cubes. */
    public static boolean sendBlockChanges(ResourceKey<Level> dimension, CubePayloads.BlockChanges changes) {
        return sendBlockChanges(dimension, 0L, changes) == CubeSendResult.SENT;
    }

    /** Server thread: epoch-checked block changes handoff. */
    public static CubeSendResult sendBlockChanges(ResourceKey<Level> dimension, long expectedEpoch, CubePayloads.BlockChanges changes) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? CubeSendResult.EPOCH_MISMATCH : channel.offerCube(new BlockChangesEvent(changes), expectedEpoch);
    }

    /** Server thread: enqueues column sky tops in FIFO order with local cubes. */
    public static boolean sendTops(ResourceKey<Level> dimension, CubePayloads.ColumnTops tops) {
        return sendTops(dimension, 0L, tops) == CubeSendResult.SENT;
    }

    /** Server thread: epoch-checked column sky tops handoff. */
    public static CubeSendResult sendTops(ResourceKey<Level> dimension, long expectedEpoch, CubePayloads.ColumnTops tops) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? CubeSendResult.EPOCH_MISMATCH : channel.offerCube(new ColumnTopsEvent(tops), expectedEpoch);
    }

    /** Server thread: hands off an immutable far column (real or stand-in) directly to the local client. */
    public static boolean sendFar(ResourceKey<Level> dimension, FarColumn column) {
        Channel channel = CHANNELS.get(dimension);
        return channel != null && channel.offerFar(column);
    }

    /** Client thread: polls the next ordered near-cube event, or null if none wait. */
    @Nullable public static CubeEvent pollCube(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? null : channel.cubes.poll();
    }

    /** Client thread: O(1) poll using the ownership token returned by {@link #attach}. */
    @Nullable public static CubeEvent pollCube(@Nullable Object token) {
        return token instanceof Channel channel ? channel.cubes.poll() : null;
    }

    /** Client thread: whether any near-cube events are waiting. */
    public static boolean hasCubes(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel != null && !channel.cubes.isEmpty();
    }

    /** Client thread: O(1) non-empty check using the ownership token returned by {@link #attach}. */
    public static boolean hasCubes(@Nullable Object token) {
        return token instanceof Channel channel && !channel.cubes.isEmpty();
    }

    /** Client thread: polls the next real far column, or null if none wait. */
    @Nullable public static FarColumn pollFarReal(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? null : channel.pollFarReal();
    }

    /** Client thread: whether a real far column for {@code key} is already queued in this dimension's local pipe. */
    public static boolean hasPendingFarReal(ResourceKey<Level> dimension, long key) {
        Channel channel = CHANNELS.get(dimension);
        return channel != null && channel.hasPendingFarReal(key);
    }

    /** Client thread: polls the next stand-in far column, or null if none wait. */
    @Nullable public static FarColumn pollFarPreview(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? null : channel.farPreviews.poll();
    }

    /** Client thread: whether any real or stand-in far columns are waiting. */
    public static boolean hasFar(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel != null && (!channel.farReal.isEmpty() || !channel.farPreviews.isEmpty());
    }

    /** Client thread: whether any stand-in far columns are waiting. */
    public static boolean hasFarPreviews(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel != null && !channel.farPreviews.isEmpty();
    }

    /** Client thread: total waiting far columns (real + stand-ins), for flawless-frame settle checks. */
    public static int farCount(ResourceKey<Level> dimension) {
        Channel channel = CHANNELS.get(dimension);
        return channel == null ? 0 : channel.farReal.size() + channel.farPreviews.size();
    }
}
