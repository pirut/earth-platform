package io.earthplatform.minecraft.cubic;

import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.zoom.ZoomAimValidator;
import io.earthplatform.minecraft.cubic.zoom.ZoomLocalPipe;
import io.earthplatform.minecraft.cubic.zoom.ZoomRay;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomTiles;
import io.earthplatform.minecraft.cubic.zoom.ZoomWire;
import io.earthplatform.minecraft.platform.Platform;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/**
 * Per-world server coordinator for real-cube zoom patches:
 * <ul>
 *   <li>Broadcasts optional {@link CubePayloads.ZoomCaps} only to clients that advertise the optional channel.</li>
 *   <li>Validates C2S {@link CubePayloads.ZoomAim} against server-side player pose, terrain-relative height,
 *       and server view distance; runs bounded worker-thread {@link ZoomRay} terrain ray marches.</li>
 *   <li>Schedules read-only {@link ZoomSource} snapshots with bounded per-world and per-player in-flight caps
 *       (keeping cancelled jobs charged until their worker exits), shared subscriber deduplication, and
 *       per-player retarget churn quotas with stale cancellation.</li>
 *   <li>Maintains a bounded {@link MemoryPressure}-aware server LRU keyed by {@code (column, revision)} and
 *       invalidates/refreshes active zoomed players on live edits without unbounded revision map growth.</li>
 *   <li>Drains sliced server-thread live copies under a strict per-tick time budget.</li>
 *   <li>Paces outbound {@link CubePayloads.ZoomPlan} and framed {@link CubePayloads.ZoomTile} packets strictly
 *       within per-player and per-world per-tick byte caps (zero overshoot, round-robin fairness), while
 *       bypassing wire serialization and caps zero-copy via {@link ZoomLocalPipe} for local singleplayer.</li>
 * </ul>
 */
public final class ZoomServer {
    private static final AtomicInteger RAY_THREAD = new AtomicInteger();
    private static final ExecutorService RAY_WORKERS = Executors.newFixedThreadPool(
            Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() / 4)),
            task -> {
                Thread t = new Thread(task, "Earth zoom ray worker-" + RAY_THREAD.incrementAndGet());
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 2);
                return t;
            });

    /** Max time spent per tick draining sliced live-cube snapshot copies on the server thread (0.5 ms). */
    static final long LIVE_COPY_BUDGET_NANOS = TimeUnit.MICROSECONDS.toNanos(500);
    /** Max tiles selected per player aim (radius 128 => ~201 tiles, matching ZoomPlan.MAX_COLUMNS). */
    static final int MAX_TILES_PER_AIM = 256;
    /** Default server ceiling on zoom patch radius in blocks. */
    public static final int DEFAULT_MAX_RADIUS = 128;
    /** Default server ceiling on zoom tile height in cubes (16 blocks each). */
    public static final int DEFAULT_MAX_HEIGHT = 12;
    /** Default per-player outbound wire budget per tick (96 KiB). */
    public static final int DEFAULT_BYTES_PER_PLAYER = 96 * 1024;
    /** Default world-wide outbound wire budget per tick (384 KiB). */
    public static final int DEFAULT_BYTES_PER_WORLD = 384 * 1024;
    /** Default world-wide cap on concurrent snapshot jobs. */
    static final int DEFAULT_MAX_IN_FLIGHT_WORLD = 16;
    /** Default per-player cap on concurrent snapshot jobs. */
    static final int DEFAULT_MAX_IN_FLIGHT_PLAYER = 12;
    /** Default world-wide cap on concurrent worker ray marches. */
    static final int DEFAULT_MAX_RAYS_WORLD = 8;
    /** Default per-player retarget churn quota: refill rate (jobs/tick) and burst cap. */
    static final int DEFAULT_CHURN_REFILL_EVERY_TICKS = 4;
    static final int DEFAULT_CHURN_BURST = 32;
    /** Default bounded server-side LRU cache capacity (tiles and total wire bytes). */
    static final int DEFAULT_MAX_CACHE_TILES = 1024;
    static final long DEFAULT_MAX_CACHE_BYTES = 64L * 1024 * 1024;
    /**
     * Max framed tile wire bytes queued per session awaiting outbound pacing (3 MiB). Strictly enforced, first entry
     * included, so it must hold one {@link CubePayloads.ZoomTile#MAX_TILE_WIRE_BYTES} body plus its worst-case framing.
     */
    static final long MAX_READY_BYTES_PER_SESSION = 3L * 1024 * 1024;
    /** Base entries kept in tileRevisions before pruning (plus {@link #MAX_TILES_PER_AIM} per session, see {@link #tileRevisionCeiling}). */
    static final int MAX_TILE_REVISIONS = 16_384;
    /** {@link #enqueueReady} outcomes. */
    private static final int ENQUEUED = 0, READY_FULL = 1, READY_REJECTED = 2;
    /** Retry cooldown for transient PENDING or FAILED tiles (ticks). */
    private static final int PENDING_RETRY_TICKS = 40;
    private static final int FAILED_RETRY_TICKS = 100;
    /** Minimum ticks between accepted client ZoomRetry packets per player. */
    private static final int RETRY_COOLDOWN_TICKS = 10;

    /** Runtime server configuration snapshot (can change dynamically; changes bump capsRevision). */
    public record Config(boolean enabled, int maxPatchRadius, int maxTileHeight,
                         int bytesPerTickPlayer, int bytesPerTickWorld,
                         int maxInFlightWorld, int maxInFlightPlayer, int maxRaysWorld,
                         int churnRefillEveryTicks, int churnBurst,
                         int maxCacheTiles, long maxCacheBytes, long maxReadyBytesPerSession) {
        public Config(boolean enabled, int maxPatchRadius, int maxTileHeight,
                      int bytesPerTickPlayer, int bytesPerTickWorld,
                      int maxInFlightWorld, int maxInFlightPlayer,
                      int churnRefillEveryTicks, int churnBurst,
                      int maxCacheTiles, long maxCacheBytes) {
            this(enabled, maxPatchRadius, maxTileHeight, bytesPerTickPlayer, bytesPerTickWorld,
                    maxInFlightWorld, maxInFlightPlayer, DEFAULT_MAX_RAYS_WORLD,
                    churnRefillEveryTicks, churnBurst, maxCacheTiles, maxCacheBytes, MAX_READY_BYTES_PER_SESSION);
        }

        /**
         * Reads live server settings from {@code earthplatform.zoom.*} system properties (with Wave 3 defaults).
         * {@code EarthConfig} can write these properties on load/reload or replace this supplier cleanly.
         */
        public static Config live() {
            return new Config(
                    propBoolean("earthplatform.zoom.enabled", true),
                    Math.clamp(Integer.getInteger("earthplatform.zoom.maxRadius", DEFAULT_MAX_RADIUS), ZoomAimValidator.MIN_RADIUS, 128),
                    Math.clamp(Integer.getInteger("earthplatform.zoom.maxHeight", DEFAULT_MAX_HEIGHT), 2, 16),
                    Math.clamp(Integer.getInteger("earthplatform.zoom.bytesPerPlayer", DEFAULT_BYTES_PER_PLAYER), 4 * 1024, 512 * 1024),
                    Math.clamp(Integer.getInteger("earthplatform.zoom.bytesPerWorld", DEFAULT_BYTES_PER_WORLD), 16 * 1024, 2 * 1024 * 1024),
                    Math.clamp(Integer.getInteger("earthplatform.zoom.maxInFlightWorld", DEFAULT_MAX_IN_FLIGHT_WORLD), 2, 64),
                    Math.clamp(Integer.getInteger("earthplatform.zoom.maxInFlightPlayer", DEFAULT_MAX_IN_FLIGHT_PLAYER), 1, 32),
                    DEFAULT_MAX_RAYS_WORLD,
                    DEFAULT_CHURN_REFILL_EVERY_TICKS,
                    DEFAULT_CHURN_BURST,
                    DEFAULT_MAX_CACHE_TILES,
                    DEFAULT_MAX_CACHE_BYTES,
                    MAX_READY_BYTES_PER_SESSION);
        }

        private static boolean propBoolean(String key, boolean fallback) {
            String value = System.getProperty(key);
            if (value == null) return fallback;
            String trimmed = value.trim();
            if ("true".equalsIgnoreCase(trimmed)) return true;
            if ("false".equalsIgnoreCase(trimmed)) return false;
            return fallback;
        }
    }

    /** Minimal player abstraction so {@link ZoomServer} can be unit-tested without Minecraft networking. */
    interface PlayerHandle {
        UUID id();
        boolean alive();
        boolean inDimension();
        double eyeX();
        double eyeY();
        double eyeZ();
        double lookX();
        double lookY();
        double lookZ();
        double speedBlocksPerTick();
        boolean canSend(CustomPacketPayload.Type<?> type);
        void send(CustomPacketPayload payload);
        /** Whether this player is the local integrated-server owner eligible for zero-copy {@link ZoomLocalPipe} handoff. */
        default boolean isLocalPipe() { return false; }
        /** Delivers a zoom plan via {@link ZoomLocalPipe} in FIFO order ahead of its tiles. */
        default boolean sendLocalPlan(CubePayloads.ZoomPlan plan) { return false; }
        /** Delivers an immutable post-anti-xray zoom tile directly via {@link ZoomLocalPipe}. */
        default boolean sendLocalTile(int cx, int cz, long revision, byte status, @Nullable ZoomTileData data) { return false; }
    }

    /** World backend abstraction so {@link ZoomServer} can be unit-tested cleanly without a live ServerLevel. */
    interface Backend {
        boolean offThreadSupported();
        double mercatorMetresPerBlock();
        /** Blocks per ground metre at {@code (x, z)}, supporting both Web Mercator and BTE Dymaxion Earth worlds. */
        default double blocksPerMetre(double x, double z) {
            return ZoomRay.blocksPerMetre(mercatorMetresPerBlock(), z);
        }
        int seaLevel();
        /** Terrain surface/water height beneath {@code (blockX, blockZ)} for curvature clamping (must never block). */
        default double terrainHeight(int blockX, int blockZ) { return seaLevel(); }
        /** Minimum near-view reach derived from server view distance so clients cannot request near cubes. */
        default double minNearReachBlocks() { return 0.0; }
        default int highestGenerated() { return CubeWorld.MAX_Y; }
        ZoomRay.SurfaceLookup surfaceLookup();
        CompletableFuture<ZoomSource.SnapshotResult> snapshot(int cx, int cz, int maxHeight, long startRevision,
                                                              BooleanSupplier cancelled, LongSupplier revisionOnServer,
                                                              Consumer<ZoomSource.LiveCopyTask> copyScheduler);
        /** Overload passing the ray hit's cube Y so extreme sheer cliffs clamp around the crosshair instead of returning TALL. */
        default CompletableFuture<ZoomSource.SnapshotResult> snapshot(int cx, int cz, int maxHeight, int focusCy, long startRevision,
                                                                      BooleanSupplier cancelled, LongSupplier revisionOnServer,
                                                                      Consumer<ZoomSource.LiveCopyTask> copyScheduler) {
            return snapshot(cx, cz, maxHeight, startRevision, cancelled, revisionOnServer, copyScheduler);
        }
        ZoomWire.EncodedTile encode(ZoomTileData data, long revision);
    }

    private record CachedTile(long column, long revision,
                              @Nullable ZoomWire.EncodedTile encoded,
                              @Nullable ZoomTileData data,
                              byte status, int bytes) {}

    private record PendingAim(ZoomAimValidator.Validated aim, int sequence, int capsRevision) {}

    private record CompletedRay(Session session, int aimEpoch, PendingAim request,
                                @Nullable ZoomRay.Hit hit, long[] keys, boolean failed) {}

    private record CompletedTile(long column, InFlightJob job, ZoomSource.SnapshotResult result,
                                 @Nullable ZoomWire.EncodedTile encoded) {}

    private static final class QueuedTile {
        final long column;
        final long revision;
        final byte status;
        final boolean local;
        @Nullable final List<CubePayloads.ZoomTile> frames;
        @Nullable final ZoomTileData localData;
        final int totalBytes;
        int nextPart;

        QueuedTile(long column, long revision, List<CubePayloads.ZoomTile> frames) {
            this.column = column;
            this.revision = revision;
            this.status = frames.isEmpty() ? CubePayloads.ZoomTile.STATUS_FAILED : frames.get(0).status();
            this.local = false;
            this.frames = frames;
            this.localData = null;
            int sum = 0;
            for (CubePayloads.ZoomTile f : frames) sum += f.wireSize();
            this.totalBytes = sum;
        }

        QueuedTile(long column, long revision, byte status, @Nullable ZoomTileData localData) {
            this.column = column;
            this.revision = revision;
            this.status = status;
            this.local = true;
            this.frames = null;
            this.localData = localData;
            this.totalBytes = 0;
        }
    }

    private static final class InFlightJob {
        final long column;
        final long startRevision;
        final Session requester;
        final int aimEpoch;
        final AtomicBoolean cancelled = new AtomicBoolean();
        /** True if any subscriber requires wire encoding (remote/multiplayer/test); false skips ZoomWire.encodeTile in singleplayer. */
        volatile boolean needsWireEncode;
        /** Active subscribers that still want the tile's result (matched by Session identity). */
        final Set<Session> subscribers = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Sessions charged for this job's in-flight slot until the worker exits (matched by Session identity). */
        final Set<Session> charged = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean released;

        InFlightJob(long column, long startRevision, Session requester) {
            this.requester = requester;
            this.aimEpoch = requester.aimEpoch;
            this.column = column;
            this.startRevision = startRevision;
            this.needsWireEncode = !requester.player.isLocalPipe();
        }
    }

    private static final class Session {
        final UUID id;
        PlayerHandle player;
        volatile boolean closed;
        int capsSentRevision = -1;
        int lastSequence = Integer.MIN_VALUE;
        /** Latest raw aim/clear from the packet handler, coalesced and processed at most once per tick in {@link #tickHandles}. */
        @Nullable CubePayloads.ZoomAim pendingAim;
        boolean pendingClear;
        /** Sequence of the last {@link CubePayloads.ZoomPlan} queued for this session; {@link CubePayloads.ZoomRetry} must match it. */
        int activePlanSequence = Integer.MIN_VALUE;
        int aimEpoch = 0;
        boolean hadActiveAim;
        @Nullable ZoomAimValidator.Validated lastAim;
        boolean rayInFlight;
        int hitCy = Integer.MIN_VALUE;
        @Nullable PendingAim pendingRay;
        long rayRetryAt;
        @Nullable CubePayloads.ZoomPlan pendingPlan;
        final LongArrayList wanted = new LongArrayList();
        final LongOpenHashSet wantedSet = new LongOpenHashSet();
        final Long2LongOpenHashMap sentRevision = new Long2LongOpenHashMap();
        final Long2ObjectOpenHashMap<QueuedTile> readyToSend = new Long2ObjectOpenHashMap<>();
        long readyBytes;
        final Long2LongOpenHashMap retryAfter = new Long2LongOpenHashMap();
        int inFlight;
        int churnTokens;
        int byteBudget;
        long nextRetryAllowedTick;

        Session(PlayerHandle player, int initialChurn) {
            this.id = player.id();
            this.player = player;
            this.churnTokens = initialChurn;
            this.sentRevision.defaultReturnValue(-1L);
            this.retryAfter.defaultReturnValue(0L);
        }
    }

    private final Backend backend;
    private final Supplier<Config> configSupplier;
    private final Executor rayExecutor;
    private final LongSupplier clock;
    @Nullable private final ResourceKey<Level> dimension;

    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final Long2ObjectOpenHashMap<InFlightJob> inFlightByColumn = new Long2ObjectOpenHashMap<>();
    private final ConcurrentLinkedQueue<ZoomSource.LiveCopyTask> liveCopies = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<CompletedRay> completedRays = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<CompletedTile> completedTiles = new ConcurrentLinkedQueue<>();
    private final LinkedHashMap<Long, CachedTile> lru = new LinkedHashMap<>(64, 0.75f, true);
    private final Long2LongOpenHashMap tileRevisions = new Long2LongOpenHashMap();

    private long baseRevision = 1L;
    private long revisionSeq = 1L;
    private long cacheBytes = 0L;
    private long ticks = 0L;
    private int capsRevision = 1;
    private boolean lastCapsEnabled;
    private int lastCapsRadius;
    private int lastCapsHeight;
    private boolean nearWaiting;
    private int activeWorkerJobs = 0;
    private int activeRays = 0;
    private int rayCursor = 0;
    private int scheduleCursor = 0;
    private int sendCursor = 0;
    private volatile boolean closed;

    // Diagnostics / test counters
    private int cancelledJobs;
    private int startedJobs;
    private int cacheHits;
    private int revisionPrunes;

    /** Production constructor bound to a live {@link ServerCubeWorld}. */
    ZoomServer(ServerCubeWorld world) {
        this(liveBackend(world), Config::live, RAY_WORKERS, System::nanoTime, world.serverLevel().dimension());
    }

    /** Test-injectable constructor. */
    ZoomServer(Backend backend, Supplier<Config> configSupplier, Executor rayExecutor, LongSupplier clock) {
        this(backend, configSupplier, rayExecutor, clock, null);
    }

    private ZoomServer(Backend backend, Supplier<Config> configSupplier, Executor rayExecutor, LongSupplier clock,
                       @Nullable ResourceKey<Level> dimension) {
        this.backend = backend;
        this.configSupplier = configSupplier;
        this.rayExecutor = rayExecutor;
        this.clock = clock;
        this.dimension = dimension;
        this.tileRevisions.defaultReturnValue(baseRevision);
        Config initial = configSupplier.get();
        this.lastCapsEnabled = isEnabled(initial);
        this.lastCapsRadius = initial.maxPatchRadius();
        this.lastCapsHeight = initial.maxTileHeight();
    }

    private static Backend liveBackend(ServerCubeWorld world) {
        CubeGenerator generator = world.generator();
        ZoomSource.World sourceWorld = ZoomSource.of(world);
        ZoomRay.SurfaceLookup surface = new ZoomRay.SurfaceLookup() {
            @Override public int topAt(int x, int z) {
                return Math.max(Math.max(generator.surfaceY(x, z), generator.waterY(x, z)), generator.zoomRayTopY(x, z));
            }
            @Override public int canopyAt(int x, int z, int baseTop) {
                if (generator.waterY(x, z) >= baseTop) return baseTop;
                return ZoomSource.tallCanopy(generator.biome(x, baseTop, z)) ? baseTop + 10 : baseTop;
            }
        };
        return new Backend() {
            @Override public boolean offThreadSupported() { return generator.zoomSnapshotsOffThread(); }
            @Override public double mercatorMetresPerBlock() { return world.earthMetresPerBlock(); }
            @Override public double blocksPerMetre(double x, double z) {
                GlobeProjection projection = world.earthProjection();
                return projection != null
                        ? ZoomRay.blocksPerMetre(projection, x, z)
                        : ZoomRay.blocksPerMetre(world.earthMetresPerBlock(), z);
            }
            @Override public int seaLevel() { return world.serverLevel().getSeaLevel(); }
            @Override public double terrainHeight(int blockX, int blockZ) {
                // Server thread: never trigger remote elevation downloads while validating an aim packet.
                int[] tops = world.columnTops(blockX >> 4, blockZ >> 4);
                if (tops != null) return Math.max(seaLevel(), tops[((blockZ & 15) << 4) | (blockX & 15)]);
                int known = generator.surfaceYIfKnown(blockX, blockZ);
                return known == CubeGenerator.UNKNOWN_Y ? seaLevel() : Math.max(seaLevel(), known);
            }
            @Override public double minNearReachBlocks() {
                return Math.max(0.0, (world.horizontalRadius() - 1) * 16.0);
            }
            @Override public int highestGenerated() { return generator.highestGenerated(); }
            @Override public ZoomRay.SurfaceLookup surfaceLookup() { return surface; }
            @Override public CompletableFuture<ZoomSource.SnapshotResult> snapshot(
                    int cx, int cz, int maxHeight, long startRevision,
                    BooleanSupplier cancelled, LongSupplier revisionOnServer,
                    Consumer<ZoomSource.LiveCopyTask> copyScheduler) {
                return ZoomSource.tile(sourceWorld, cx, cz, maxHeight, Integer.MIN_VALUE, startRevision, cancelled, revisionOnServer, copyScheduler);
            }
            @Override public CompletableFuture<ZoomSource.SnapshotResult> snapshot(
                    int cx, int cz, int maxHeight, int focusCy, long startRevision,
                    BooleanSupplier cancelled, LongSupplier revisionOnServer,
                    Consumer<ZoomSource.LiveCopyTask> copyScheduler) {
                return ZoomSource.tile(sourceWorld, cx, cz, maxHeight, focusCy, startRevision, cancelled, revisionOnServer, copyScheduler);
            }
            @Override public ZoomWire.EncodedTile encode(ZoomTileData data, long revision) { return ZoomWire.encodeTile(data, revision); }
        };
    }

    private static PlayerHandle wrapPlayer(ServerPlayer player, ServerCubeWorld world) {
        ResourceKey<Level> dim = world.serverLevel().dimension();
        return new PlayerHandle() {
            @Override public UUID id() { return player.getUUID(); }
            @Override public boolean alive() { return player.isAlive() && !player.hasDisconnected(); }
            @Override public boolean inDimension() { return player.serverLevel() == world.serverLevel(); }
            @Override public double eyeX() { return player.getX(); }
            @Override public double eyeY() { return player.getEyeY(); }
            @Override public double eyeZ() { return player.getZ(); }
            @Override public double lookX() { return player.getLookAngle().x; }
            @Override public double lookY() { return player.getLookAngle().y; }
            @Override public double lookZ() { return player.getLookAngle().z; }
            @Override public double speedBlocksPerTick() { return player.getRootVehicle().getDeltaMovement().length(); }
            @Override public boolean canSend(CustomPacketPayload.Type<?> type) { return Platform.INSTANCE.canSendToPlayer(player, type); }
            @Override public void send(CustomPacketPayload payload) { Platform.INSTANCE.sendToPlayer(player, payload); }
            @Override public boolean isLocalPipe() { return ZoomLocalPipe.isLocal(player, dim); }
            @Override public boolean sendLocalPlan(CubePayloads.ZoomPlan plan) { return ZoomLocalPipe.sendPlan(dim, plan); }
            @Override public boolean sendLocalTile(int cx, int cz, long revision, byte status, @Nullable ZoomTileData data) {
                return ZoomLocalPipe.sendTile(dim, cx, cz, revision, status, data);
            }
        };
    }

    /** Called by {@link ServerCubeWorld} each tick so zoom stays below gameplay streaming priority. */
    void nearWaiting(boolean waiting) { this.nearWaiting = waiting; }

    /** Server thread. Records a live edit in cube column {@code (cx, cz)}, bumping revisions and invalidating the 3x3 neighborhood. */
    public void noteEdit(int cx, int cz) {
        if (closed) return;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            long col = CubeKey.column(cx + dx, cz + dz);
            long rev = ++revisionSeq;
            tileRevisions.put(col, rev);
            evictCache(col);
            InFlightJob job = inFlightByColumn.get(col);
            if (job != null && job.startRevision < rev) {
                cancelJob(job);
            }
            for (Session session : sessions.values()) {
                removeReady(session, col);
                session.retryAfter.remove(col);
            }
        }
        if (tileRevisions.size() > tileRevisionCeiling()) {
            pruneTileRevisions();
        }
    }

    /**
     * Explicit ceiling on {@link #tileRevisions}: a base plus one aim's worth of columns per session, so the columns a
     * prune must keep (every session's wanted, sent and queued columns, in-flight jobs and the LRU) always fit below it
     * and pruning can never thrash on every edit.
     */
    int tileRevisionCeiling() {
        return MAX_TILE_REVISIONS + sessions.size() * MAX_TILES_PER_AIM;
    }

    /** Prunes unreferenced columns from {@link #tileRevisions} and advances {@link #baseRevision} monotonically. */
    void pruneTileRevisions() {
        LongOpenHashSet keep = new LongOpenHashSet();
        for (long col : inFlightByColumn.keySet()) keep.add(col);
        for (Long col : lru.keySet()) keep.add(col.longValue());
        for (Session session : sessions.values()) {
            keep.addAll(session.wantedSet);
            for (long col : session.sentRevision.keySet()) keep.add(col);
            for (long col : session.readyToSend.keySet()) keep.add(col);
        }
        // Pin every kept column still at the old default BEFORE raising the base, so active unedited tiles keep their
        // revision (and their LRU entries and sentRevision stay valid) instead of all being re-served at once.
        long oldBase = baseRevision;
        for (long col : keep) tileRevisions.putIfAbsent(col, oldBase);
        long newBase = ++revisionSeq;
        baseRevision = newBase;
        tileRevisions.defaultReturnValue(newBase);
        tileRevisions.keySet().removeIf(col -> !keep.contains(col));
        revisionPrunes++;
    }

    /** Server thread. Removes a player (disconnect or dimension change) and cancels any jobs only they needed. */
    public void removePlayer(UUID playerId) {
        Session session = sessions.remove(playerId);
        if (session != null) {
            session.closed = true;
            session.pendingRay = null;
            session.pendingPlan = null;
            clearSessionWork(session);
        }
    }

    /** Server thread. Handles a C2S {@link CubePayloads.ZoomAim} from a real {@link ServerPlayer}. */
    public void handleAim(ServerPlayer player, CubePayloads.ZoomAim aim) {
        if (closed) return;
        Session session = sessions.get(player.getUUID());
        if (session == null) return;
        if (CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld world) {
            session.player = wrapPlayer(player, world);
        }
        handleAim(session.player, aim);
    }

    /**
     * Server thread (packet handler). O(1): only records the latest aim or clear on the session. Validation, the
     * terrain lookup and any clear work happen in {@link #tickHandles}, at most once per session per tick, so a client
     * flooding aims can't buy server-thread work per packet.
     */
    void handleAim(PlayerHandle player, CubePayloads.ZoomAim aim) {
        if (closed) return;
        Session session = sessions.get(player.id());
        if (session == null) {
            session = new Session(player, configSupplier.get().churnBurst());
            sessions.put(player.id(), session);
        }
        session.player = player;
        CubePayloads.ZoomAim previous = session.pendingAim;
        if (aim.sequence() < session.lastSequence || previous != null && aim.sequence() < previous.sequence()) return;
        session.pendingAim = aim;
        if (!aim.active()) session.pendingClear = true;
    }

    /** Server thread, from {@link #tickHandles}. Processes one coalesced aim or clear for {@code session}. */
    private void processAim(Session session, CubePayloads.ZoomAim aim, Config cfg) {
        PlayerHandle player = session.player;
        if (!isEnabled(cfg) || !player.canSend(CubePayloads.ZoomTile.TYPE)) {
            clearSessionWork(session);
            return;
        }
        if (aim.sequence() < session.lastSequence) return;
        session.lastSequence = aim.sequence();
        if (!aim.active()) {
            boolean wasActive = session.hadActiveAim || !session.wanted.isEmpty() || session.pendingRay != null;
            session.hadActiveAim = false;
            session.aimEpoch++;
            session.lastAim = null;
            session.pendingRay = null;
            clearSessionWork(session);
            if (wasActive && player.canSend(CubePayloads.ZoomPlan.TYPE)) {
                queuePlan(session, CubePayloads.ZoomPlan.empty(aim.sequence(), capsRevision));
            }
            return;
        }
        double blocksPerMetre = backend.blocksPerMetre(player.eyeX(), player.eyeZ());
        double groundY = backend.terrainHeight(Mth.floor(player.eyeX()), Mth.floor(player.eyeZ()));
        double heightAboveGround = Math.max(0.0, player.eyeY() - groundY);
        ZoomAimValidator.ServerPose pose = new ZoomAimValidator.ServerPose(
                player.alive(), player.inDimension(),
                player.eyeX(), player.eyeY(), player.eyeZ(),
                player.lookX(), player.lookY(), player.lookZ(),
                player.speedBlocksPerTick(), heightAboveGround, blocksPerMetre,
                backend.minNearReachBlocks());
        ZoomAimValidator.Result result = ZoomAimValidator.validate(aim, pose, cfg.maxPatchRadius());
        if (!result.ok()) return;
        ZoomAimValidator.Validated validated = result.aim();
        if (!validated.active()) {
            boolean wasActive = session.hadActiveAim || !session.wanted.isEmpty() || session.pendingRay != null;
            session.hadActiveAim = false;
            session.aimEpoch++;
            session.lastAim = null;
            session.pendingRay = null;
            clearSessionWork(session);
            if (wasActive && player.canSend(CubePayloads.ZoomPlan.TYPE)) {
                queuePlan(session, CubePayloads.ZoomPlan.empty(aim.sequence(), capsRevision));
            }
            return;
        }
        if (sameAim(session.lastAim, validated)) return;

        session.hadActiveAim = true;
        session.lastAim = validated;
        session.aimEpoch++;
        session.pendingRay = null;
        session.rayRetryAt = 0;
        PendingAim pending = new PendingAim(validated, aim.sequence(), capsRevision);
        if (session.rayInFlight || activeRays >= cfg.maxRaysWorld()) {
            // Coalesce rapid retargets and queue if world ray concurrency cap is full.
            session.pendingRay = pending;
        } else {
            startRay(session, pending);
        }
    }

    /** Server thread. Handles a rate-limited C2S {@link CubePayloads.ZoomRetry} from a real {@link ServerPlayer}. */
    public void handleRetry(ServerPlayer player, CubePayloads.ZoomRetry retry) {
        if (closed) return;
        handleRetry(player.getUUID(), retry);
    }

    /**
     * Server thread. Handles a rate-limited C2S {@link CubePayloads.ZoomRetry}: only for the session's active plan
     * sequence, and only for columns of that plan already sent to this session. Server-side transient-failure backoff
     * ({@code retryAfter}) is left alone, so a client can't shorten it.
     */
    void handleRetry(UUID playerId, CubePayloads.ZoomRetry retry) {
        if (closed) return;
        Session session = sessions.get(playerId);
        if (session == null || session.closed) return;
        if (retry.planSequence() != session.activePlanSequence) return;
        if (ticks < session.nextRetryAllowedTick) return;
        session.nextRetryAllowedTick = ticks + RETRY_COOLDOWN_TICKS;
        long[] cols = retry.columns();
        if (cols == null || cols.length == 0) return;
        int limit = Math.min(cols.length, CubePayloads.ZoomRetry.MAX_COLUMNS);
        for (int i = 0; i < limit; i++) {
            long col = cols[i];
            // Strictly intersect with the active plan and with what was already delivered to this session.
            if (!session.wantedSet.contains(col) || !session.sentRevision.containsKey(col)) continue;
            session.sentRevision.remove(col);
        }
    }

    private static void queuePlan(Session session, CubePayloads.ZoomPlan plan) {
        session.pendingPlan = plan;
        session.activePlanSequence = plan.sequence();
    }

    /** Server thread. Per-tick driver for real {@link ServerPlayer}s in this world. */
    void tick(List<ServerPlayer> players) {
        if (closed) return;
        if (players.isEmpty() && sessions.isEmpty() && liveCopies.isEmpty() && completedRays.isEmpty() && completedTiles.isEmpty()) return;
        ServerCubeWorld world = null;
        List<PlayerHandle> handles = new ArrayList<>(players.size());
        for (ServerPlayer player : players) {
            if (world == null && CubicLevel.of(player.serverLevel()) instanceof ServerCubeWorld w) world = w;
            if (world != null) handles.add(wrapPlayer(player, world));
        }
        tickHandles(handles);
    }

    /** Server thread. Per-tick driver over abstracted {@link PlayerHandle}s (also used directly by tests). */
    void tickHandles(List<PlayerHandle> players) {
        if (closed) return;
        ticks++;
        Config cfg = configSupplier.get();
        boolean enabled = isEnabled(cfg);
        if (enabled != lastCapsEnabled || cfg.maxPatchRadius() != lastCapsRadius || cfg.maxTileHeight() != lastCapsHeight) {
            lastCapsEnabled = enabled;
            lastCapsRadius = cfg.maxPatchRadius();
            lastCapsHeight = cfg.maxTileHeight();
            capsRevision++;
            invalidateForCapsChange();
        }

        // 1. Sync sessions and broadcast ZoomCaps to capable players on join / dimension enter / config change.
        Set<UUID> present = new HashSet<>();
        CubePayloads.ZoomCaps caps = new CubePayloads.ZoomCaps(
                enabled, backend.offThreadSupported(), cfg.maxPatchRadius(), cfg.maxTileHeight(), capsRevision);
        for (PlayerHandle player : players) {
            present.add(player.id());
            Session session = sessions.computeIfAbsent(player.id(), k -> new Session(player, cfg.churnBurst()));
            session.player = player;
            if (session.capsSentRevision != capsRevision && player.canSend(CubePayloads.ZoomCaps.TYPE)) {
                player.send(caps);
                session.capsSentRevision = capsRevision;
            }
        }
        List<UUID> departed = null;
        for (UUID id : sessions.keySet()) {
            if (!present.contains(id)) {
                if (departed == null) departed = new ArrayList<>();
                departed.add(id);
            }
        }
        if (departed != null) for (UUID id : departed) removePlayer(id);

        // At most one coalesced aim or clear per session per tick (validation and terrain lookups happen here).
        for (Session session : sessions.values()) {
            CubePayloads.ZoomAim aim = session.pendingAim;
            if (aim == null) continue;
            session.pendingAim = null;
            if (session.pendingClear && aim.active()) {
                // The client discarded its tiles even when it re-aimed before the server tick.
                session.lastAim = null;
                session.aimEpoch++;
                session.pendingPlan = null;
                session.pendingRay = null;
                clearSessionWork(session);
            }
            session.pendingClear = false;
            if (!session.closed) processAim(session, aim, cfg);
        }

        // 2. Drain sliced live-cube copies on the server thread under a strict per-tick time budget.
        drainLiveCopies();

        // 3. Drain completed worker rays and completed worker snapshots.
        drainCompletedRays(cfg);
        drainCompletedTiles(cfg);

        // 4. Trim LRU under memory pressure.
        trimCache(cfg);

        if (!enabled || sessions.isEmpty()) return;

        // 5. Launch queued pending rays fairly within world ray concurrency cap.
        List<Session> active = new ArrayList<>();
        int playerCap = effectivePlayerByteCap(cfg);
        for (Session session : sessions.values()) {
            if (session.closed) continue;
            if (cfg.churnRefillEveryTicks() > 0 && ticks % cfg.churnRefillEveryTicks() == 0 && session.churnTokens < cfg.churnBurst()) {
                session.churnTokens++;
            }
            // Strict per-tick byte budget: reset each tick with NO multi-tick banking overshoot.
            session.byteBudget = playerCap;
            if (session.player.alive() && session.player.inDimension()
                    && session.player.canSend(CubePayloads.ZoomTile.TYPE)) {
                active.add(session);
            }
        }
        if (active.isEmpty()) return;

        launchPendingRaysFair(active, cfg);

        // 6. Fair round-robin snapshot scheduling across players.
        scheduleFair(active, cfg);

        // 7. Fair round-robin outbound wire pacing (ZoomPlan + framed ZoomTile parts) within strict byte caps.
        sendFair(active, cfg);
    }

    private int effectivePlayerByteCap(Config cfg) {
        return nearWaiting ? Math.max(512, cfg.bytesPerTickPlayer() / 2) : Math.max(512, cfg.bytesPerTickPlayer());
    }

    private int effectiveWorldByteCap(Config cfg) {
        return nearWaiting ? Math.max(512, cfg.bytesPerTickWorld() / 2) : Math.max(512, cfg.bytesPerTickWorld());
    }

    private void drainLiveCopies() {
        long start = clock.getAsLong();
        int slices = 0;
        while (!liveCopies.isEmpty()) {
            if (slices > 0 && clock.getAsLong() - start >= LIVE_COPY_BUDGET_NANOS) break;
            ZoomSource.LiveCopyTask task = liveCopies.peek();
            if (task == null) break;
            boolean done = task.step(() -> clock.getAsLong() - start < LIVE_COPY_BUDGET_NANOS);
            slices++;
            if (done) {
                liveCopies.poll();
            } else {
                // Task yielded because per-tick budget was reached; resume it at the head next tick.
                break;
            }
        }
    }

    private void launchPendingRaysFair(List<Session> active, Config cfg) {
        int n = active.size();
        int start = Math.floorMod(rayCursor, n);
        for (int offset = 0; offset < n && activeRays < cfg.maxRaysWorld(); offset++) {
            Session session = active.get((start + offset) % n);
            if (!session.rayInFlight && session.pendingRay != null && ticks >= session.rayRetryAt) {
                PendingAim next = session.pendingRay;
                session.pendingRay = null;
                startRay(session, next);
            }
        }
        rayCursor = (start + 1) % n;
    }

    private void startRay(Session session, PendingAim pending) {
        session.rayInFlight = true;
        activeRays++;
        int epoch = session.aimEpoch;
        ZoomAimValidator.Validated v = pending.aim();
        ZoomRay.SurfaceLookup surface = backend.surfaceLookup();
        int highestY = backend.highestGenerated();
        try {
            rayExecutor.execute(() -> {
                ZoomRay.Hit hit = null;
                long[] keys = new long[0];
                boolean failed = false;
                try {
                    if (!closed && !session.closed) {
                        hit = ZoomRay.march(surface, v.eyeX(), v.eyeY(), v.eyeZ(), v.lookX(), v.lookY(), v.lookZ(),
                                v.curvature(), ZoomRay.MAX_REACH, highestY);
                        if (hit != null) {
                            LongArrayList spiral = ZoomTiles.spiral(hit.x(), hit.z(), v.radius());
                            LongArrayList filtered = new LongArrayList(Math.min(spiral.size(), MAX_TILES_PER_AIM));
                            int eyeCy = ((int) Math.floor(v.eyeY())) >> 4;
                            for (int i = 0; i < spiral.size() && filtered.size() < MAX_TILES_PER_AIM; i++) {
                                long col = spiral.getLong(i);
                                int cx = CubeKey.columnX(col), cz = CubeKey.columnZ(col);
                                double ox = (cx << 4) + 8.0 - v.eyeX();
                                double oz = (cz << 4) + 8.0 - v.eyeZ();
                                if (Math.sqrt(ox * ox + oz * oz) - 12.0 > v.nearReach()) {
                                    filtered.add(col);
                                } else {
                                    // 3D near-reach exclusion: flying high and zooming straight down is outside vertical near cubes.
                                    int colTop = surface.topAt((cx << 4) + 8, (cz << 4) + 8);
                                    if (Math.abs((colTop >> 4) - eyeCy) > Cubic.VERTICAL_RADIUS) {
                                        filtered.add(col);
                                    }
                                }
                            }
                            keys = filtered.toLongArray();
                        }
                    }
                } catch (Throwable failure) {
                    if (!ZoomSource.isMissingTerrain(failure)) {
                        EarthPlatformMod.LOGGER.debug("Zoom ray march failed for player {}", session.id, failure);
                    }
                    hit = null;
                    keys = new long[0];
                    failed = true;
                } finally {
                    completedRays.add(new CompletedRay(session, epoch, pending, hit, keys, failed));
                }
            });
        } catch (Throwable rejected) {
            // Synchronous rejection: release ray slot immediately so rayInFlight never wedges.
            session.rayInFlight = false;
            activeRays = Math.max(0, activeRays - 1);
            deferRay(session, pending);
            EarthPlatformMod.LOGGER.debug("Zoom ray task rejected for player {}", session.id, rejected);
        }
    }

    private void deferRay(Session session, PendingAim aim) {
        session.pendingRay = aim;
        session.rayRetryAt = ticks + PENDING_RETRY_TICKS;
    }

    private void drainCompletedRays(Config cfg) {
        for (CompletedRay ray; (ray = completedRays.poll()) != null; ) {
            Session session = ray.session();
            session.rayInFlight = false;
            activeRays = Math.max(0, activeRays - 1);
            // Session identity check: ignore completions from disconnected/reconnected sessions.
            if (session.closed || sessions.get(session.id) != session) continue;
            if (session.pendingRay != null && activeRays < cfg.maxRaysWorld()) {
                PendingAim next = session.pendingRay;
                session.pendingRay = null;
                startRay(session, next);
            }
            if (ray.aimEpoch() != session.aimEpoch || ray.request().capsRevision() != capsRevision) continue;
            if (ray.failed()) {
                // Withdraw the previous target while the same validated request waits for another attempt.
                deferRay(session, ray.request());
            }

            session.hitCy = ray.hit() != null ? ((int) Math.floor(ray.hit().y())) >> 4 : Integer.MIN_VALUE;
            session.wanted.clear();
            session.wantedSet.clear();
            for (long key : ray.keys()) {
                session.wanted.add(key);
                session.wantedSet.add(key);
            }
            cancelUnwantedFor(session);
            pruneReadyOutsideWanted(session);
            // Prune sentRevision & retryAfter outside wantedSet so pan-back re-serves cleanly from LRU.
            session.sentRevision.keySet().removeIf(col -> !session.wantedSet.contains(col));
            session.retryAfter.keySet().removeIf(col -> !session.wantedSet.contains(col));

            if (session.player.canSend(CubePayloads.ZoomPlan.TYPE)) {
                if (ray.hit() != null && ray.keys().length > 0) {
                    queuePlan(session, new CubePayloads.ZoomPlan(
                            ray.request().sequence(), ray.request().capsRevision(), true,
                            ray.hit().x(), ray.hit().y(), ray.hit().z(),
                            ray.request().aim().radius(), ray.keys()));
                } else {
                    queuePlan(session, CubePayloads.ZoomPlan.empty(ray.request().sequence(), ray.request().capsRevision()));
                }
            }
        }
    }

    private void drainCompletedTiles(Config cfg) {
        int maxFrameBytes = maxFrameWireBytes(cfg);
        for (CompletedTile done; (done = completedTiles.poll()) != null; ) {
            InFlightJob job = done.job();
            if (inFlightByColumn.get(done.column()) == job) inFlightByColumn.remove(done.column());

            // Release world and per-session in-flight worker slots ONLY now that the worker has actually exited.
            if (!job.released) {
                job.released = true;
                activeWorkerJobs = Math.max(0, activeWorkerJobs - 1);
                for (Session charged : job.charged) {
                    if (charged.inFlight > 0) charged.inFlight--;
                }
                job.charged.clear();
            }

            List<Session> subs = new ArrayList<>(job.subscribers);
            job.subscribers.clear();

            if (job.cancelled.get() || closed) continue;
            ZoomTileData data = done.result().data();
            long capturedRev = done.result().revision();
            long currentRev = tileRevision(done.column());

            if (data.status() == ZoomTileData.Status.PENDING) {
                for (Session session : subs) {
                    if (!session.closed && sessions.get(session.id) == session) {
                        session.retryAfter.put(done.column(), ticks + PENDING_RETRY_TICKS);
                    }
                }
                continue;
            }
            if (data.status() == ZoomTileData.Status.FAILED) {
                for (Session session : subs) {
                    if (!session.closed && sessions.get(session.id) == session) {
                        session.retryAfter.put(done.column(), ticks + FAILED_RETRY_TICKS);
                    }
                }
                continue;
            }

            // If an edit happened while the worker was running, discard stale snapshot so next tick refreshes it.
            if (capturedRev != currentRev) continue;

            byte wireStatus = data.status() == ZoomTileData.Status.READY
                    ? CubePayloads.ZoomTile.STATUS_READY : CubePayloads.ZoomTile.STATUS_TALL;
            ZoomWire.EncodedTile encoded = done.encoded();
            ZoomTileData localData = data.status() == ZoomTileData.Status.READY ? data : null;
            boolean keepLocalInCache = encoded == null || hasLocalSession();
            if (data.status() == ZoomTileData.Status.READY || data.status() == ZoomTileData.Status.TALL) {
                putCache(done.column(), capturedRev, encoded, keepLocalInCache ? localData : null, wireStatus, cfg);
            }
            for (Session session : subs) {
                if (!session.closed && sessions.get(session.id) == session && session.wantedSet.contains(done.column())) {
                    int queued;
                    if (session.player.isLocalPipe()) {
                        queued = enqueueReadyLocal(session, done.column(), capturedRev, wireStatus, localData);
                    } else {
                        ZoomWire.EncodedTile wireTile = encoded;
                        if (wireTile == null) {
                            try {
                                wireTile = backend.encode(data, capturedRev);
                                encoded = wireTile;
                                putCache(done.column(), capturedRev, wireTile, keepLocalInCache ? localData : null, wireStatus, cfg);
                            } catch (Throwable encodeFailure) {
                                EarthPlatformMod.LOGGER.debug("Zoom tile lazy encode failed for {}", done.column(), encodeFailure);
                                session.retryAfter.put(done.column(), ticks + FAILED_RETRY_TICKS);
                                continue;
                            }
                        }
                        // FULL: the result is cached, so scheduleOneFor queues it once the session's ready queue drains.
                        queued = enqueueReady(session, done.column(), wireTile, maxFrameBytes, cfg.maxReadyBytesPerSession());
                    }
                    // Reserve against retarget churn when starting the job. A result queued for its
                    // original aim is useful work. A cancelled, stale or superseded job stays charged.
                    if (queued == ENQUEUED && session == job.requester && session.aimEpoch == job.aimEpoch) {
                        session.churnTokens = Math.min(cfg.churnBurst(), session.churnTokens + 1);
                    }
                }
            }
        }
    }

    private void scheduleFair(List<Session> active, Config cfg) {
        int n = active.size();
        int worldCap = nearWaiting ? Math.max(2, cfg.maxInFlightWorld() / 2) : cfg.maxInFlightWorld();
        int maxFrameBytes = maxFrameWireBytes(cfg);
        int start = Math.floorMod(scheduleCursor, n);
        boolean progress = true;
        while (progress) {
            progress = false;
            for (int offset = 0; offset < n; offset++) {
                Session session = active.get((start + offset) % n);
                if (scheduleOneFor(session, cfg, worldCap, maxFrameBytes)) {
                    progress = true;
                }
            }
        }
        scheduleCursor = (start + 1) % n;
    }

    /** Schedules at most one tile (cache hit or new/shared snapshot job) for {@code session}. */
    private boolean scheduleOneFor(Session session, Config cfg, int worldCap, int maxFrameBytes) {
        boolean local = session.player.isLocalPipe();
        if (!local && session.readyBytes >= cfg.maxReadyBytesPerSession()) return false;
        for (int i = 0; i < session.wanted.size(); i++) {
            long col = session.wanted.getLong(i);
            long rev = tileRevision(col);
            if (session.sentRevision.get(col) == rev) continue;
            if (session.readyToSend.containsKey(col)) continue;
            if (ticks < session.retryAfter.get(col)) continue;

            // Check bounded server LRU cache first (free of worker & churn cost!).
            CachedTile cached = getCache(col, rev);
            if (cached != null) {
                if (local && (cached.data() != null || cached.status() == CubePayloads.ZoomTile.STATUS_TALL)) {
                    enqueueReadyLocal(session, col, rev, cached.status(), cached.data());
                    cacheHits++;
                    return true;
                }
                if (cached.encoded() != null) {
                    int queued = enqueueReady(session, col, cached.encoded(), maxFrameBytes, cfg.maxReadyBytesPerSession());
                    if (queued == ENQUEUED) {
                        cacheHits++;
                        return true;
                    }
                    if (queued == READY_REJECTED) continue; // backed off in enqueueReady; try the next column
                    return false;
                }
                // Local-only cache entry without wire bytes for a remote player: fall through to worker snapshot.
            }

            // Already in flight for this column at this revision? Attach subscriber if player has in-flight headroom.
            InFlightJob existing = inFlightByColumn.get(col);
            if (existing != null) {
                if (existing.subscribers.contains(session)) continue;
                if (existing.startRevision == rev && !existing.cancelled.get() && session.inFlight < cfg.maxInFlightPlayer()) {
                    if (!local) existing.needsWireEncode = true;
                    existing.subscribers.add(session);
                    if (existing.charged.add(session)) session.inFlight++;
                    return true;
                }
                continue;
            }

            // Cache hits and work shared with another player can still be served above. Do not
            // start cold snapshots for a superseded look while its replacement ray is resolving.
            if (session.rayInFlight || session.pendingRay != null) continue;
            // Respect per-player in-flight cap, world-wide active worker cap (including draining cancelled jobs), and churn quota.
            if (session.inFlight >= cfg.maxInFlightPlayer()) return false;
            if (activeWorkerJobs >= worldCap) return false;
            if (session.churnTokens < 1) return false;

            session.churnTokens--;
            InFlightJob job = new InFlightJob(col, rev, session);
            job.subscribers.add(session);
            job.charged.add(session);
            inFlightByColumn.put(col, job);
            session.inFlight++;
            activeWorkerJobs++;
            startedJobs++;

            int cx = CubeKey.columnX(col), cz = CubeKey.columnZ(col);
            try {
                backend.snapshot(cx, cz, cfg.maxTileHeight(), session.hitCy, rev,
                        () -> closed || job.cancelled.get(),
                        () -> tileRevision(col),
                        liveCopies::add)
                        .whenComplete((result, error) -> {
                            ZoomSource.SnapshotResult outResult;
                            ZoomWire.EncodedTile encoded = null;
                            try {
                                if (closed || job.cancelled.get() || error != null || result == null) {
                                    outResult = new ZoomSource.SnapshotResult(
                                            ZoomTileData.empty(cx, cz, 0, -1, ZoomTileData.Status.FAILED, 0L), rev);
                                } else {
                                    outResult = result;
                                    if ((result.data().status() == ZoomTileData.Status.READY
                                            || result.data().status() == ZoomTileData.Status.TALL)
                                            && job.needsWireEncode) {
                                        encoded = backend.encode(result.data(), result.revision());
                                    }
                                }
                            } catch (Throwable encodeFailure) {
                                EarthPlatformMod.LOGGER.debug("Zoom tile encode failed for {},{}", cx, cz, encodeFailure);
                                outResult = new ZoomSource.SnapshotResult(
                                        ZoomTileData.empty(cx, cz, 0, -1, ZoomTileData.Status.FAILED, 0L), rev);
                                encoded = null;
                            }
                            completedTiles.add(new CompletedTile(col, job, outResult, encoded));
                        });
            } catch (Throwable rejected) {
                // Synchronous launch failure: release charged slots cleanly.
                if (inFlightByColumn.get(col) == job) inFlightByColumn.remove(col);
                job.released = true;
                activeWorkerJobs = Math.max(0, activeWorkerJobs - 1);
                if (session.inFlight > 0) session.inFlight--;
                job.subscribers.clear();
                job.charged.clear();
                session.retryAfter.put(col, ticks + FAILED_RETRY_TICKS);
                return false;
            }
            return true;
        }
        return false;
    }

    /**
     * Frame size for new tiles, against the stable MINIMUM send cap (both caps halved, as under {@code nearWaiting}),
     * so {@code nearWaiting} turning on mid-transfer can never leave an already-framed tile too big to send.
     */
    static int maxFrameWireBytes(Config cfg) {
        int minCap = Math.min(cfg.bytesPerTickPlayer() / 2, cfg.bytesPerTickWorld() / 2);
        return Math.clamp(minCap, 512, ZoomWire.DEFAULT_MAX_FRAME_WIRE_BYTES);
    }

    private void sendFair(List<Session> active, Config cfg) {
        // 0. Zero-copy singleplayer bypass: deliver plans and ready tiles straight to ZoomLocalPipe without wire caps.
        for (Session session : active) {
            if (!session.player.isLocalPipe()) continue;
            CubePayloads.ZoomPlan plan = session.pendingPlan;
            if (plan != null) {
                if (session.player.sendLocalPlan(plan)) {
                    if (session.pendingPlan == plan) session.pendingPlan = null;
                } else {
                    continue;
                }
            }
            if (session.readyToSend.isEmpty()) continue;
            for (int i = 0; i < session.wanted.size(); i++) {
                long col = session.wanted.getLong(i);
                QueuedTile candidate = session.readyToSend.get(col);
                if (candidate == null || !candidate.local) continue;
                int cx = CubeKey.columnX(col), cz = CubeKey.columnZ(col);
                if (!session.player.sendLocalTile(cx, cz, candidate.revision, candidate.status, candidate.localData)) break;
                removeReady(session, col);
                session.sentRevision.put(col, candidate.revision);
            }
        }

        int n = active.size();
        int worldBudget = effectiveWorldByteCap(cfg);
        int start = Math.floorMod(sendCursor, n);
        boolean progress = true;
        while (progress && worldBudget > 0) {
            progress = false;
            for (int offset = 0; offset < n && worldBudget > 0; offset++) {
                Session session = active.get((start + offset) % n);
                if (session.byteBudget <= 0) continue;

                // 1. Send coalesced ZoomPlan first, strictly paced by exact wire bytes.
                CubePayloads.ZoomPlan plan = session.pendingPlan;
                if (plan != null) {
                    if (session.player.isLocalPipe()) continue;
                    int planBytes = plan.wireSize();
                    if (planBytes <= session.byteBudget && planBytes <= worldBudget) {
                        // Debit before sending, so a send that throws or re-enters can never overshoot the caps.
                        session.byteBudget -= planBytes;
                        worldBudget -= planBytes;
                        session.player.send(plan);
                        if (session.pendingPlan == plan) session.pendingPlan = null;
                        progress = true;
                        continue;
                    }
                    // If plan doesn't fit right now, don't send tiles ahead of it.
                    continue;
                }

                if (session.readyToSend.isEmpty()) continue;

                // 2. Pick the highest-priority (nearest in spiral order) queued tile and send one bounded frame.
                QueuedTile chosen = null;
                for (int i = 0; i < session.wanted.size(); i++) {
                    QueuedTile candidate = session.readyToSend.get(session.wanted.getLong(i));
                    if (candidate != null && !candidate.local && candidate.frames != null) { chosen = candidate; break; }
                }
                if (chosen == null) continue;
                CubePayloads.ZoomTile frame = chosen.frames.get(chosen.nextPart);
                int size = frame.wireSize();
                if (size > effectivePlayerByteCap(cfg) || size > effectiveWorldByteCap(cfg)) {
                    // Framed under an older, larger config: it could never fit even a fresh tick's budget. Drop it
                    // (head-of-line would stall forever); the cached tile is re-framed at today's cap next tick.
                    removeReady(session, chosen.column);
                    continue;
                }
                // Strict pacing: NEVER overshoot session.byteBudget or worldBudget!
                if (size > session.byteBudget || size > worldBudget) continue;

                // Debit before sending, so a send that throws or re-enters can never overshoot the caps.
                session.byteBudget -= size;
                worldBudget -= size;
                session.player.send(frame);
                chosen.nextPart++;
                if (chosen.nextPart >= chosen.frames.size()) {
                    removeReady(session, chosen.column);
                    session.sentRevision.put(chosen.column, chosen.revision);
                }
                progress = true;
            }
        }
        sendCursor = (start + 1) % n;
    }

    /**
     * Queues a tile's frames for paced sending. {@link #READY_FULL}: the session's ready bytes are spent for now (it
     * stays cached and is queued later). {@link #READY_REJECTED}: the tile can never be queued under this config (it
     * needs more than {@link CubePayloads.ZoomTile#MAX_PARTS} frames, a frame passes the minimum send cap, or it alone
     * passes {@code maxReadyBytes}); the column backs off like a failure instead of queuing an unsendable frame.
     */
    private int enqueueReady(Session session, long col, ZoomWire.EncodedTile encoded, int maxFrameBytes, long maxReadyBytes) {
        List<CubePayloads.ZoomTile> frames;
        try {
            frames = encoded.frames(maxFrameBytes);
        } catch (IllegalArgumentException tooManyParts) {
            EarthPlatformMod.LOGGER.debug("Zoom tile {} cannot be framed at {} bytes", col, maxFrameBytes, tooManyParts);
            session.retryAfter.put(col, ticks + FAILED_RETRY_TICKS);
            return READY_REJECTED;
        }
        for (CubePayloads.ZoomTile frame : frames) {
            if (frame.wireSize() > maxFrameBytes) {
                session.retryAfter.put(col, ticks + FAILED_RETRY_TICKS);
                return READY_REJECTED;
            }
        }
        QueuedTile queued = new QueuedTile(col, encoded.revision(), frames);
        if (queued.totalBytes > maxReadyBytes) {
            session.retryAfter.put(col, ticks + FAILED_RETRY_TICKS);
            return READY_REJECTED;
        }
        QueuedTile existing = session.readyToSend.get(col);
        long delta = queued.totalBytes - (existing == null ? 0L : existing.totalBytes);
        // Strict, first entry included: readyBytes never passes maxReadyBytes.
        if (session.readyBytes + delta > maxReadyBytes) return READY_FULL;
        if (existing != null) session.readyBytes = Math.max(0L, session.readyBytes - existing.totalBytes);
        session.readyToSend.put(col, queued);
        session.readyBytes += queued.totalBytes;
        return ENQUEUED;
    }

    private void removeReady(Session session, long col) {
        QueuedTile removed = session.readyToSend.remove(col);
        if (removed != null) session.readyBytes = Math.max(0L, session.readyBytes - removed.totalBytes);
    }

    private void pruneReadyOutsideWanted(Session session) {
        var it = session.readyToSend.long2ObjectEntrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (!session.wantedSet.contains(e.getLongKey())) {
                session.readyBytes = Math.max(0L, session.readyBytes - e.getValue().totalBytes);
                it.remove();
            }
        }
    }

    private void clearReady(Session session) {
        session.readyToSend.clear();
        session.readyBytes = 0L;
    }

    private void cancelUnwantedFor(Session session) {
        List<InFlightJob> toCancel = null;
        for (InFlightJob job : inFlightByColumn.values()) {
            if (!job.subscribers.contains(session)) continue;
            if (session.wantedSet.contains(job.column)) continue;
            // Unsubscribe from results, but KEEP session.inFlight charged until the worker exits!
            job.subscribers.remove(session);
            if (job.subscribers.isEmpty()) {
                if (toCancel == null) toCancel = new ArrayList<>();
                toCancel.add(job);
            }
        }
        if (toCancel != null) for (InFlightJob job : toCancel) cancelJob(job);
    }

    private void clearSessionWork(Session session) {
        session.wanted.clear();
        session.wantedSet.clear();
        clearReady(session);
        session.sentRevision.clear();
        session.retryAfter.clear();
        cancelUnwantedFor(session);
        // Note: session.inFlight remains accurately charged for any draining worker jobs until they exit.
    }

    /**
     * Server caps changed (enabled, radius or tile height): nothing built, cached or queued under the old caps may be
     * served. Clears the LRU, cancels every in-flight job (their slots stay charged until the workers exit), and resets
     * each session's aim, plan and queues; clients purge on the new caps revision and aim again.
     */
    private void invalidateForCapsChange() {
        lru.clear();
        cacheBytes = 0L;
        for (InFlightJob job : new ArrayList<>(inFlightByColumn.values())) cancelJob(job);
        for (Session session : sessions.values()) {
            session.hadActiveAim = false;
            session.aimEpoch++;
            session.lastAim = null;
            session.pendingRay = null;
            session.pendingPlan = null;
            session.pendingAim = null;
            session.pendingClear = false;
            session.activePlanSequence = Integer.MIN_VALUE;
            clearSessionWork(session);
        }
    }

    private void cancelJob(InFlightJob job) {
        if (job.cancelled.compareAndSet(false, true)) cancelledJobs++;
        if (inFlightByColumn.get(job.column) == job) inFlightByColumn.remove(job.column);
        job.subscribers.clear();
        // Do NOT decrement activeWorkerJobs or charged sessions' inFlight here: slots stay charged until worker exit!
    }

    private boolean isEnabled(Config cfg) {
        return cfg.enabled() && backend.offThreadSupported();
    }

    long tileRevision(long column) { return tileRevisions.get(column); }

    @Nullable private CachedTile getCache(long column, long expectedRevision) {
        CachedTile entry = lru.get(column);
        if (entry == null) return null;
        if (entry.revision() != expectedRevision) {
            evictCache(column);
            return null;
        }
        return entry;
    }

    private int enqueueReadyLocal(Session session, long col, long revision, byte status, @Nullable ZoomTileData data) {
        QueuedTile existing = session.readyToSend.get(col);
        if (existing != null) session.readyBytes = Math.max(0L, session.readyBytes - existing.totalBytes);
        session.readyToSend.put(col, new QueuedTile(col, revision, status, data));
        return ENQUEUED;
    }

    private boolean hasLocalSession() {
        for (Session session : sessions.values()) {
            if (!session.closed && session.player.isLocalPipe()) return true;
        }
        return false;
    }

    private static int estimateTileDataBytes(@Nullable ZoomTileData data) {
        if (data == null || data.status() != ZoomTileData.Status.READY) return CubePayloads.ZoomTile.FRAME_OVERHEAD;
        return Math.max(4096, Math.max(1, data.height()) * 9 * 4096);
    }

    private void putCache(long column, long revision, @Nullable ZoomWire.EncodedTile encoded,
                          @Nullable ZoomTileData data, byte status, Config cfg) {
        int bytes = encoded != null
                ? Math.max(1, encoded.bodyBytes() + CubePayloads.ZoomTile.FRAME_OVERHEAD)
                : estimateTileDataBytes(data);
        evictCache(column);
        lru.put(column, new CachedTile(column, revision, encoded, data, status, bytes));
        cacheBytes += bytes;
        trimCache(cfg);
    }

    private void evictCache(long column) {
        CachedTile removed = lru.remove(column);
        if (removed != null) cacheBytes = Math.max(0L, cacheBytes - removed.bytes());
    }

    private void trimCache(Config cfg) {
        boolean small = MemoryPressure.cachesSmall();
        int maxTiles = small ? Math.max(8, cfg.maxCacheTiles() / 4) : cfg.maxCacheTiles();
        long maxBytes = small ? Math.max(1L << 20, cfg.maxCacheBytes() / 4) : cfg.maxCacheBytes();
        Iterator<Map.Entry<Long, CachedTile>> it = lru.entrySet().iterator();
        while ((lru.size() > maxTiles || cacheBytes > maxBytes) && it.hasNext()) {
            CachedTile oldest = it.next().getValue();
            it.remove();
            cacheBytes = Math.max(0L, cacheBytes - oldest.bytes());
        }
    }

    private static boolean sameAim(@Nullable ZoomAimValidator.Validated a, ZoomAimValidator.Validated b) {
        if (a == null) return false;
        double dx = a.eyeX() - b.eyeX(), dy = a.eyeY() - b.eyeY(), dz = a.eyeZ() - b.eyeZ();
        if (dx * dx + dy * dy + dz * dz > 0.0625) return false;
        double zoom = Math.max(1.0, Math.max(a.fovFactor(), b.fovFactor()));
        double maxAngle = Math.clamp(0.03 / zoom, 0.00035, 0.014);
        double minDot = Math.cos(maxAngle);
        double dot = a.lookX() * b.lookX() + a.lookY() * b.lookY() + a.lookZ() * b.lookZ();
        if (dot < minDot) return false;
        return a.radius() == b.radius()
                && Math.abs(a.curvature() - b.curvature()) < 1e-4f
                && Math.abs(a.nearReach() - b.nearReach()) < 8.0;
    }

    /** Server thread, on world unload or server stop. Cancels all jobs and clears all state and LRU cache. */
    public void close() {
        if (closed) return;
        closed = true;
        if (dimension != null) ZoomLocalPipe.clear(dimension);
        for (InFlightJob job : new ArrayList<>(inFlightByColumn.values())) cancelJob(job);
        inFlightByColumn.clear();
        for (Session session : sessions.values()) session.closed = true;
        sessions.clear();
        liveCopies.clear();
        completedRays.clear();
        completedTiles.clear();
        lru.clear();
        cacheBytes = 0L;
        tileRevisions.clear();
    }

    // Package-private diagnostics & test accessors
    int sessionCount() { return sessions.size(); }
    int inFlightCount() { return inFlightByColumn.size(); }
    int activeWorkerJobs() { return activeWorkerJobs; }
    int activeRays() { return activeRays; }
    int cacheSize() { return lru.size(); }
    long cacheBytes() { return cacheBytes; }
    int cancelledJobs() { return cancelledJobs; }
    int startedJobs() { return startedJobs; }
    int cacheHits() { return cacheHits; }
    int queuedLiveCopies() { return liveCopies.size(); }
    int capsRevision() { return capsRevision; }
    int tileRevisionMapSize() { return tileRevisions.size(); }
    long baseRevision() { return baseRevision; }
    long readyBytes(UUID playerId) { Session s = sessions.get(playerId); return s == null ? 0L : s.readyBytes; }
    int revisionPrunes() { return revisionPrunes; }
}
