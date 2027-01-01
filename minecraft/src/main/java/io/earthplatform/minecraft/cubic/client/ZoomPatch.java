package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.Timings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.zoom.ZoomLocalPipe;
import io.earthplatform.minecraft.cubic.zoom.ZoomReducedHalo;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileAssembler;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomTiles;
import io.earthplatform.minecraft.cubic.zoom.ZoomWire;
import io.earthplatform.minecraft.platform.ClientPlatform;
import io.earthplatform.minecraft.platform.Platform;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

/**
 * Draws a bounded patch of real block meshes where a zoomed view looks at distant terrain:
 * {@link ZoomMask} opens the patch in far terrain's shaders, {@link ZoomTileStore} tracks which tiles are wanted and
 * keeps their GPU bytes under one budget, {@link CubeMesher} meshes their cubes on background threads from server-pushed
 * anti-xray'd snapshots (with lossless reduced outside-range vertical halos), and this class uploads and draws them into
 * the same depth target without a shader pack or through Minecraft/Iris terrain {@link RenderType}s under a shader pack.
 *
 * <p>Works identically in singleplayer and multiplayer through zoom channels ({@link CubePayloads.ZoomCaps},
 * {@link CubePayloads.ZoomAim}, {@link CubePayloads.ZoomRetry}, {@link CubePayloads.ZoomPlan}, and framed
 * {@link CubePayloads.ZoomTile}), with zero-copy {@link ZoomLocalPipe} handoff in singleplayer. An older server that
 * does not send {@link CubePayloads.ZoomCaps} stays LOD cleanly without the client sending any zoom packets. The patch
 * never inserts into {@link ClientCubeWorld#cubes} or {@link CubeRenderer}.
 */
final class ZoomPatch {
    /** Blocks round the aim the patch reaches (16 to 128). */
    static final int RADIUS = parseInt(System.getProperty("earthplatform.zoom.cubes.radius"), 96, 16, 128);
    /** Opt-in shader-pack rendering for {@link ZoomPatch}; default false so shader packs use full-frustum Level-0 Voxy terrain. */
    static final boolean SHADER_PACK_ENABLED = Boolean.getBoolean("earthplatform.zoom.cubes.shaders");
    /** Plain-mode full-viewport coverage gate: engage only when real blocks fill the viewport edge-to-edge (no visible circle). */
    static final boolean FULL_SCREEN_ONLY = !"false".equalsIgnoreCase(System.getProperty("earthplatform.zoom.cubes.fullScreenOnly"));
    static final double FULL_SCREEN_MARGIN = 0.90;
    /** Default client tile-height reservation ceiling (server controls actual tile height via ZoomCaps). */
    static final int CAP = 12;
    /** MiB the patch's meshes, decoded cubes and meshes to come may hold (8 to 2048). */
    static final long BUDGET = parseLong(System.getProperty("earthplatform.zoom.cubes.memoryMb"), 192L, 8L, 2048L) << 20;
    /** Tiles being made at once (1 to 32). */
    static final int IN_FLIGHT = parseInt(System.getProperty("earthplatform.zoom.cubes.inFlight"), 12, 1, 32);
    /** Milliseconds a frame may spend uploading the patch's meshes (the first always goes). */
    static final double UPLOAD_MS = parseDouble(System.getProperty("earthplatform.zoom.cubes.uploadMs"), 4.0, 0.1, 50.0);

    /** What a decoded cube, and a cube's meshes, reserve until they are in (see {@link ZoomMemory}). */
    static final long SECTION_BYTES = 10 << 10, MESH_BYTES = 96 << 10;
    /** Max concurrent worker tile decodes queued on Shared.MESHERS. */
    private static final int MAX_PENDING_DECODES = 24;
    /** Minimum ticks between outbound C2S ZoomRetry batches. */
    private static final long RETRY_BATCH_INTERVAL_TICKS = 10L;
    private static final long INITIAL_RETRY_BACKOFF_TICKS = 20L;
    private static final long MAX_RETRY_BACKOFF_TICKS = 100L;

    static int parseInt(@Nullable String raw, int fallback, int min, int max) {
        if (raw == null) return fallback;
        try { return Math.clamp(Integer.parseInt(raw.trim()), min, max); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    static long parseLong(@Nullable String raw, long fallback, long min, long max) {
        if (raw == null) return fallback;
        try { return Math.clamp(Long.parseLong(raw.trim()), min, max); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    static double parseDouble(@Nullable String raw, double fallback, double min, double max) {
        if (raw == null) return fallback;
        try {
            double parsed = Double.parseDouble(raw.trim());
            return Double.isFinite(parsed) ? Math.clamp(parsed, min, max) : fallback;
        } catch (NumberFormatException ignored) { return fallback; }
    }

    /** Made with the first patch, never with zoom cubes off. */
    private static final class Shared {
        static final AtomicInteger THREADS = new AtomicInteger();
        static final ExecutorService MESHERS = Executors.newFixedThreadPool(Math.clamp(Integer.getInteger(
                "earthplatform.zoom.cubes.meshWorkers", Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 8)), 1, 16), task -> {
            Thread thread = new Thread(task, "Earth zoom mesher " + THREADS.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
        /** A stone cube under a tile's range when no reduced bottom halo is provided. */
        static final PalettedContainer<BlockState> STONE =
                new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        /** What is over a tile's range, or in a halo that came empty: air, and known to be. With no cube there its light would be guessed. */
        static final PalettedContainer<BlockState> AIR =
                new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
    }

    /** Render-layer indices into {@link CubeMesher#LAYERS}, resolved lazily when drawing. */
    private static final class Layers {
        static final int LAYER_SOLID = CubeMesher.LAYERS.indexOf(RenderType.solid()),
                LAYER_CUTOUT_MIPPED = CubeMesher.LAYERS.indexOf(RenderType.cutoutMipped()),
                LAYER_CUTOUT = CubeMesher.LAYERS.indexOf(RenderType.cutout()),
                LAYER_TRANSLUCENT = CubeMesher.LAYERS.indexOf(RenderType.translucent()),
                LAYER_TRIPWIRE = CubeMesher.LAYERS.indexOf(RenderType.tripwire());
    }

    /** One cube's meshes on the GPU, a buffer per layer, from its corner. */
    record CubeMeshes(int cubeY, CubeBuffer[] layers) {
        void close() { for (CubeBuffer buffer : layers) if (buffer != null) buffer.close(); }
    }

    /** {@code charged}: holds a {@link #pendingDecodes} slot until consumed; {@code holdIfFull}: wait when build slots are full. */
    private record Sourced(long column, long serverRevision, long generation, byte wireStatus,
                           @Nullable ZoomTileData data, long receivedAt, boolean decodeFailed,
                           boolean charged, boolean holdIfFull) {}

    record Meshed(long column, long revision, long generation, int cubeY,
                  @Nullable CubeMesher.Built built, boolean failed, long queuedBytes) {
        Meshed(long column, long revision, int cubeY, @Nullable CubeMesher.Built built, boolean failed, long queuedBytes) {
            this(column, revision, 0L, cubeY, built, failed, queuedBytes);
        }
        Meshed(long column, long revision, int cubeY, @Nullable CubeMesher.Built built, boolean failed) {
            this(column, revision, 0L, cubeY, built, failed, 0L);
        }
    }

    /** Uploads one built layer to a GPU buffer, closing its mesh on failure before returning. */
    interface LayerUploader<B> {
        B upload(CubeMesher.Layer layer);
    }

    @Nullable private final ClientCubeWorld world;
    @Nullable private final Object localPipeToken;
    private final ZoomMemory memory;
    private final ZoomTileStore<CubeMeshes> store;
    private final ZoomPatchShader shader = new ZoomPatchShader();
    private final ZoomMask opaqueMask = new ZoomMask();
    private final ZoomMask waterMask = new ZoomMask();
    private final Matrix4f scratchInverse = new Matrix4f();
    private final Consumer<CubePayloads.ZoomAim> aimSender;
    private final Consumer<CubePayloads.ZoomRetry> retrySender;
    /** Expired, evicted or over-capacity partial tiles schedule a retry for their revision if still wanted. */
    private final ZoomTileAssembler assembler = new ZoomTileAssembler(this::scheduleRetry);
    private final ConcurrentLinkedQueue<Sourced> sourced = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Meshed> meshed = new ConcurrentLinkedQueue<>();
    /** Guards publishing to {@link #meshed} against {@link #close()} / {@link #purge(boolean)} so late builds are always freed. */
    private final Object queueLock = new Object();
    /** Monotonic generation bumped on caps change, shader pack change, purge, or close so stale worker completions are discarded. */
    private final AtomicLong generation = new AtomicLong();
    /**
     * Decodes admitted and not yet consumed: charged when queued on {@link Shared#MESHERS}, released only when the game
     * thread takes the result in {@link #tick} (or discards it on purge, unzoom or close), so decoded tiles waiting in
     * {@link #sourced} count against the cap too.
     */
    private final AtomicInteger pendingDecodes = new AtomicInteger();
    /** Tiles whose water the patch draws, so far water leaves them to it. */
    private final LongOpenHashSet water = new LongOpenHashSet();
    /** When each tile's payload arrived, for {@link Timings#ZOOM_ACTIVATION}. */
    private final Long2LongOpenHashMap tileReceivedAt = new Long2LongOpenHashMap();
    /** Columns in the active plan that dropped/failed and are scheduled for rate-limited C2S ZoomRetry. */
    private final Long2LongOpenHashMap retryDueTick = new Long2LongOpenHashMap();
    private final Long2IntOpenHashMap retryAttempts = new Long2IntOpenHashMap();
    /** The server revision each scheduled retry wants; a retry is moot only once the tile holds at least that revision. */
    private final Long2LongOpenHashMap retryTarget = new Long2LongOpenHashMap();
    /** One bounded tile set for this frame's mask, opaque draw, translucent draw and water mask. */
    private List<ZoomTileStore.Tile<CubeMeshes>> frameTiles = List.of();
    private long ticks;
    private long lastRetrySentTick = -RETRY_BATCH_INTERVAL_TICKS;
    private volatile boolean closed;
    /** True while the patch is gated off (shader failed, camera in a fluid, not precise depth, etc.). */
    private volatile boolean gated;
    /** True when an Iris/Photon shader pack is active; controls ShaderBlocks.ids() meshing and RenderType drawing. */
    private boolean shaderPackActive;
    @Nullable private Object lastShaderIds;
    /** GL 3.3 nearest non-mipmapped sampler object used for Layers.LAYER_CUTOUT so distant grass/flowers/torches never mip out. */
    private int cutoutSampler;
    /** True when the patch actually drew at least one tile on the last rendered frame (gates {@link #ring}). */
    private boolean drewLastFrame;
    /** Whether a patch drew this frame. */
    private static volatile boolean drawing;
    /** Why the patch does not draw this frame, for the debug screen; null when it draws. */
    @Nullable private String off;

    // Protocol state
    @Nullable private volatile CubePayloads.ZoomCaps caps;
    private int aimSequence;
    private int lastPlanSequence;
    /** Aim sequence at the last clear or purge: plans at or below it were answered to an aim since withdrawn. */
    private int lastClearSequence = Integer.MIN_VALUE;
    private boolean sentActiveAim;
    private double lastAimEyeX, lastAimEyeY, lastAimEyeZ, lastAimLookX, lastAimLookY, lastAimLookZ, lastNearReach;
    private float lastCurvature, currentCurvature;
    private float lastFovFactor = 1.0F;
    @Nullable private Vec3 lastEye;
    private int lastRequestedRadius = -1;
    private int effectiveRadius = RADIUS;
    private long lastAimSentAt;
    private boolean fullScreenOnly = FULL_SCREEN_ONLY;
    private double viewportTanHalfWidth;
    private double currentTanHalfWidth = defaultTanHalfHorizFov(1.0F);
    private boolean hasPlanHit;
    private double planHitX, planHitY, planHitZ;
    private boolean suppressedForViewport;

    /** The tiles wanted, as last set by {@link CubePayloads.ZoomPlan}, and when the aim last changed them. */
    private LongArrayList wantedNow = new LongArrayList();
    private final LongOpenHashSet wantedSet = new LongOpenHashSet();
    private long aimedAt, firstAt, wholeAt;
    /** The aim's tile, first of the wanted. */
    private long aimTile = Long.MIN_VALUE;

    ZoomPatch(ClientCubeWorld world) {
        this(world, new ZoomMemory(BUDGET), ZoomPatch::sendAimIfSupported, ZoomPatch::sendRetryIfSupported);
    }

    /** Package-private for tests. */
    ZoomPatch(@Nullable ClientCubeWorld world, ZoomMemory memory) {
        this(world, memory, aim -> {}, retry -> {});
    }

    /** Package-private for protocol tests. */
    ZoomPatch(@Nullable ClientCubeWorld world, ZoomMemory memory, Consumer<CubePayloads.ZoomAim> aimSender) {
        this(world, memory, aimSender, retry -> {});
    }

    /** Package-private for protocol + retry tests. */
    ZoomPatch(@Nullable ClientCubeWorld world, ZoomMemory memory,
              Consumer<CubePayloads.ZoomAim> aimSender, Consumer<CubePayloads.ZoomRetry> retrySender) {
        this.world = world;
        this.localPipeToken = world == null ? null : ZoomLocalPipe.attach(world.client().dimension());
        this.memory = memory;
        this.aimSender = aimSender;
        this.retrySender = retrySender;
        this.store = new ZoomTileStore<>(memory, CubeMeshes::close, IN_FLIGHT, CAP, SECTION_BYTES, MESH_BYTES, CubePayloads.ZoomPlan.MAX_COLUMNS);
        if (world != null) {
            this.shaderPackActive = ShaderBlocks.packInUse();
            this.lastShaderIds = this.shaderPackActive ? ShaderBlocks.ids() : null;
        }
    }

    /** Whether a zoom patch drew tiles on the latest frame. */
    static boolean isDrawing() { return drawing; }

    /** Default horizontal half-FOV tangent for a 70-degree 16:9 viewport divided by {@code fovFactor}. */
    static double defaultTanHalfHorizFov(float fovFactor) {
        return Math.tan(Math.toRadians(35.0)) * (16.0 / 9.0) / Math.max(1.0, fovFactor);
    }

    /** Whether a patch of {@code effectiveRadius} at {@code distance} fills the zoomed viewport edge-to-edge. */
    static boolean coversFullViewport(double distance, double tanHalfHorizFov, int effectiveRadius) {
        if (!(distance > 0.0) || !(tanHalfHorizFov > 0.0) || effectiveRadius <= 0) return false;
        return distance * tanHalfHorizFov <= effectiveRadius * FULL_SCREEN_MARGIN;
    }

    /** Supplies the live camera projection's horizontal half-FOV tangent ({@code 1 / |projection.m00()|}). */
    void setViewportTanHalfWidth(double tanHalfWidth) {
        viewportTanHalfWidth = tanHalfWidth > 0.0 && Double.isFinite(tanHalfWidth) ? tanHalfWidth : 0.0;
    }

    /** Package-private override for unit tests. */
    void setFullScreenOnly(boolean enabled) { fullScreenOnly = enabled; }

    /** Whether this zoom patch supports rendering with Iris/Photon shader packs enabled (opt-in via {@code -Dearthplatform.zoom.cubes.shaders=true}). */
    boolean supportsShaderPack() { return SHADER_PACK_ENABLED; }

    /**
     * Updates shader-pack state (called by {@link FarRenderer} when a pack loads, changes, or unloads). Remeshes
     * tiles cleanly with {@link ShaderBlocks#ids()} whenever the pack state or block-ID map changes so vertices never
     * render under a mismatched Iris/vanilla format.
     */
    void setShaderPackActive(boolean active) {
        syncShaderPack(active);
    }

    private void syncShaderPack(boolean active) {
        Object currentIds = active && world != null ? ShaderBlocks.ids() : null;
        if (active == shaderPackActive && currentIds == lastShaderIds) return;
        boolean hadWork = store.size() > 0 || !meshed.isEmpty() || !sourced.isEmpty();
        shaderPackActive = active;
        lastShaderIds = currentIds;
        if (hadWork) {
            invalidateForShaderPackChange();
        }
    }

    /** Invalidates existing meshes/in-flight builds on shader pack load/unload without gating off the patch. */
    private void invalidateForShaderPackChange() {
        List<Meshed> leftover = new ArrayList<>();
        synchronized (queueLock) {
            generation.incrementAndGet();
            for (Meshed result; (result = meshed.poll()) != null; ) leftover.add(result);
        }
        for (Meshed result : leftover) {
            if (result.built != null) result.built.free();
            if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
        }
        clearServerAimIfSent();
        lastClearSequence = aimSequence;
        hasPlanHit = false;
        suppressedForViewport = false;
        store.clear();
        discardSourced();
        if (world != null) ZoomLocalPipe.clear(world.client().dimension());
        assembler.clear();
        water.clear();
        tileReceivedAt.clear();
        clearRetries();
        frameTiles = List.of();
        opaqueMask.clearData();
        waterMask.clearData();
        setWanted(new LongArrayList());
    }

    private static void sendAimIfSupported(CubePayloads.ZoomAim aim) {
        if (ClientPlatform.INSTANCE.canSendToServer(CubePayloads.ZoomAim.TYPE)) {
            Platform.INSTANCE.sendToServer(aim);
        }
    }

    private static void sendRetryIfSupported(CubePayloads.ZoomRetry retry) {
        if (ClientPlatform.INSTANCE.canSendToServer(CubePayloads.ZoomRetry.TYPE)) {
            Platform.INSTANCE.sendToServer(retry);
        }
    }

    // Optional protocol receivers (game thread) ------------------------------------------------------

    /** Server sent its zoom capabilities (join, dimension enter, or server config change). */
    void receiveCaps(CubePayloads.ZoomCaps payload) {
        if (closed) return;
        CubePayloads.ZoomCaps previous = this.caps;
        this.caps = payload;
        if (!payload.enabled() || !payload.offThreadSupported()) {
            sentActiveAim = false;
            lastRequestedRadius = -1;
            purge(false);
            return;
        }
        if (previous == null || previous.revision() != payload.revision() || !previous.enabled()) {
            // Force a fresh aim send on the next zoomed tick and invalidate any work from an older caps generation.
            lastRequestedRadius = -1;
            if (previous != null) {
                purge(false);
            } else {
                generation.incrementAndGet();
            }
        }
    }

    /** Server resolved the validated aim into a hit point and spiral-ordered wanted tiles. */
    void receivePlan(CubePayloads.ZoomPlan payload) {
        CubePayloads.ZoomCaps current = this.caps;
        if (closed || gated || current == null || !current.enabled() || !current.offThreadSupported()
                || payload.capsRevision() != current.revision()) return;
        // A delayed plan for an aim withdrawn by a clear/purge (or older than one taken) must not repopulate wantedNow.
        if (payload.sequence() <= lastClearSequence || payload.sequence() < lastPlanSequence) return;
        lastPlanSequence = payload.sequence();
        if (!payload.active() || payload.columns().length == 0) {
            hasPlanHit = false;
            suppressedForViewport = false;
            setWanted(new LongArrayList());
            store.wantServerDriven(wantedNow, ticks);
            assembler.clear();
            clearRetries();
            refreshWater();
            return;
        }
        effectiveRadius = Math.clamp(payload.effectiveRadius(), 16, 128);
        hasPlanHit = true;
        planHitX = payload.hitX();
        planHitY = payload.hitY();
        planHitZ = payload.hitZ();
        if (fullScreenOnly && lastEye != null) {
            double dx = planHitX - lastEye.x, dy = planHitY - lastEye.y, dz = planHitZ - lastEye.z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (!coversFullViewport(distance, currentTanHalfWidth, effectiveRadius)) {
                suppressedForViewport = true;
                clearViewportSuppressed();
                return;
            }
        }
        suppressedForViewport = false;
        LongArrayList wanted = new LongArrayList(payload.columns());
        setWanted(wanted);
        store.wantServerDriven(wanted, ticks);
        assembler.prune(wantedSet, System.nanoTime());
        retryDueTick.keySet().removeIf(col -> !wantedSet.contains(col));
        retryAttempts.keySet().removeIf(col -> !wantedSet.contains(col));
        retryTarget.keySet().removeIf(col -> !wantedSet.contains(col));
        refreshWater();
    }

    /** Server sent one framed tile part (or status-only notification). */
    void receiveTile(CubePayloads.ZoomTile payload) {
        CubePayloads.ZoomCaps current = this.caps;
        if (closed || gated || current == null || !current.enabled() || !current.offThreadSupported()) return;
        long receivedAt = System.nanoTime();
        long column = CubeKey.column(payload.cx(), payload.cz());
        if (!wantedSet.contains(column)) return;
        long gen = generation.get();
        if (payload.status() != CubePayloads.ZoomTile.STATUS_READY) {
            assembler.remove(column);
            if (lastAimSentAt != 0) Timings.ZOOM_SOURCE.add(Math.max(0L, receivedAt - lastAimSentAt));
            ZoomTileData.Status status = payload.status() == CubePayloads.ZoomTile.STATUS_TALL
                    ? ZoomTileData.Status.TALL : ZoomTileData.Status.FAILED;
            sourced.add(new Sourced(column, payload.revision(), gen, payload.status(),
                    ZoomTileData.empty(payload.cx(), payload.cz(), 0, -1, status, 0L), receivedAt, false, false, false));
            return;
        }
        byte[] assembled = assembler.accept(payload, receivedAt);
        if (assembled == null) return; // Waiting for remaining frames (or invalid/duplicate frame).
        if (lastAimSentAt != 0) Timings.ZOOM_SOURCE.add(Math.max(0L, receivedAt - lastAimSentAt));

        // Bounded admission BEFORE queuing decode on Shared.MESHERS: if full/pressured, schedule a rate-limited retry.
        if (pendingDecodes.get() >= MAX_PENDING_DECODES
                || store.inFlight() + pendingDecodes.get() >= Math.max(IN_FLIGHT * 2, MAX_PENDING_DECODES)
                || !store.makeRoom(store.estimate(2))) {
            scheduleRetry(column, payload.revision());
            return;
        }

        Registry<Biome> biomes = world == null ? null : world.client().registryAccess().registryOrThrow(Registries.BIOME);
        if (biomes == null) return;
        decodeAsync(column, payload.revision(), payload.status(), gen, receivedAt,
                () -> ZoomWire.decodeBody(payload.cx(), payload.cz(), assembled, biomes));
    }

    /**
     * Queues one admitted decode on {@link Shared#MESHERS}. Its {@link #pendingDecodes} slot stays charged until the
     * game thread takes the result in {@link #tick} or discards it (purge, unzoom, close), not merely until the
     * worker finishes, so finished-but-unconsumed decodes still count against the cap. Package-private for tests.
     */
    void decodeAsync(long column, long revision, byte wireStatus, long gen, long receivedAt, Supplier<ZoomTileData> decoder) {
        pendingDecodes.incrementAndGet();
        try {
            Shared.MESHERS.execute(() -> {
                boolean handedOver = false;
                try {
                    if (closed || gated || gen != generation.get()) return;
                    long haloStart = System.nanoTime();
                    ZoomTileData data = decoder.get();
                    Timings.ZOOM_HALO.since(haloStart);
                    handedOver = publishDecoded(new Sourced(column, revision, gen, wireStatus, data, receivedAt, false, true, true));
                } catch (Throwable failure) {
                    EarthPlatformMod.LOGGER.warn("Zoom patch decode failed for {}", CubeKey.columnX(column) + "," + CubeKey.columnZ(column), failure);
                    handedOver = publishDecoded(new Sourced(column, revision, gen, CubePayloads.ZoomTile.STATUS_FAILED, null, receivedAt, true, true, true));
                } finally {
                    // Handed over: the game thread releases the slot when it takes or discards the result.
                    if (!handedOver) pendingDecodes.decrementAndGet();
                }
            });
        } catch (Throwable rejected) {
            pendingDecodes.decrementAndGet();
            scheduleRetry(column, revision);
        }
    }

    private boolean publishDecoded(Sourced result) {
        synchronized (queueLock) {
            if (closed || gated || result.generation != generation.get()) return false;
            sourced.add(result);
            return true;
        }
    }

    // Ticking ----------------------------------------------------------------------------------------

    /**
     * Client tick using the real {@link Camera} eye position and look vector (supports F5 third-person, Freecam, and
     * Replay cameras cleanly).
     */
    void tick(boolean zooming, Camera camera, double fovFactor, double curvature, double nearReach) {
        Vec3 eye = camera.getPosition();
        Vector3f lv = camera.getLookVector();
        tick(zooming, eye, new Vec3(lv.x, lv.y, lv.z), (float) fovFactor, (float) curvature, nearReach);
    }

    /**
     * Client tick. Sends {@link CubePayloads.ZoomAim} only after receiving S2C {@link CubePayloads.ZoomCaps} with
     * zoom enabled; an older server without zoom support stays LOD cleanly without sending any zoom packets.
     */
    void tick(boolean zoomed, Vec3 eye, Vec3 look, float fovFactor, float curvature, double nearReach) {
        if (closed) return;
        ticks++;
        currentCurvature = curvature;
        lastEye = eye;
        currentTanHalfWidth = viewportTanHalfWidth > 0.0 ? viewportTanHalfWidth : defaultTanHalfHorizFov(fovFactor);
        if (world != null) {
            syncShaderPack(ShaderBlocks.packInUse());
        }
        if (shaderPackActive && !supportsShaderPack()) {
            drawsThisFrame("shader pack");
            return;
        }
        if (!shaderPackActive && shader.failed()) {
            drawsThisFrame("its shader failed to build");
            return;
        }
        if (gated) {
            purge(true);
            return;
        }
        CubePayloads.ZoomCaps current = this.caps;
        if (current == null || !current.enabled() || !current.offThreadSupported()) {
            // Never send ZoomAim before S2C ZoomCaps enables zoom (old server compatibility).
            hasPlanHit = false;
            suppressedForViewport = false;
            discardSourced();
            if (world != null) ZoomLocalPipe.clear(world.client().dimension());
            if (!wantedNow.isEmpty()) {
                setWanted(new LongArrayList());
                store.wantServerDriven(wantedNow, ticks);
                refreshWater();
            }
            return;
        }
        if (!zoomed) {
            hasPlanHit = false;
            suppressedForViewport = false;
            discardSourced();
            if (world != null) ZoomLocalPipe.clear(world.client().dimension());
            assembler.clear();
            clearRetries();
            tileReceivedAt.clear();
            clearServerAimIfSent();
            lastClearSequence = aimSequence;
            if (!wantedNow.isEmpty()) {
                setWanted(new LongArrayList());
                store.wantServerDriven(wantedNow, ticks);
                refreshWater();
            }
            return;
        }

        drainIncoming(eye);

        if (ticks % 20 == 0) assembler.prune(wantedSet, System.nanoTime());

        double lenSq = look.lengthSqr();
        Vec3 unitLook = lenSq > 1e-12 && Math.abs(lenSq - 1.0) > 1e-6 ? look.normalize() : look;
        int requestedRadius = Math.clamp(Math.min(RADIUS, current.maxPatchRadius()), 16, 128);
        if (fullScreenOnly && hasPlanHit) {
            double dx = planHitX - eye.x, dy = planHitY - eye.y, dz = planHitZ - eye.z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            boolean covered = coversFullViewport(distance, currentTanHalfWidth, effectiveRadius);
            if (!suppressedForViewport && !covered) {
                suppressedForViewport = true;
                clearViewportSuppressed();
                return;
            }
            if (suppressedForViewport) {
                if (!covered && !aimChanged(eye, unitLook, fovFactor, requestedRadius, curvature, nearReach)) {
                    flushRetries();
                    return;
                }
                suppressedForViewport = false;
                hasPlanHit = false;
            }
        }
        if (!sentActiveAim || aimChanged(eye, unitLook, fovFactor, requestedRadius, curvature, nearReach)) {
            int seq = ++aimSequence;
            lastAimEyeX = eye.x; lastAimEyeY = eye.y; lastAimEyeZ = eye.z;
            lastAimLookX = unitLook.x; lastAimLookY = unitLook.y; lastAimLookZ = unitLook.z;
            lastFovFactor = fovFactor;
            lastRequestedRadius = requestedRadius;
            lastCurvature = curvature;
            lastNearReach = nearReach;
            sentActiveAim = true;
            lastAimSentAt = System.nanoTime();
            aimSender.accept(new CubePayloads.ZoomAim(
                    true, eye.x, eye.y, eye.z, unitLook.x, unitLook.y, unitLook.z,
                    fovFactor, requestedRadius, curvature, nearReach, seq));
        }

        flushRetries();
    }

    /** Drains zero-copy singleplayer {@link ZoomLocalPipe} events (plans + tiles) and decoded {@link #sourced} queue. */
    private void drainIncoming(Vec3 eye) {
        drainLocalPipe();
        boolean drainedAny = false;
        for (Sourced result; (result = sourced.peek()) != null; ) {
            // An admitted decode or zero-copy local tile waits while the builds ahead of it upload,
            // instead of fetching and decoding the same tile again.
            if (result.holdIfFull && result.generation == generation.get() && result.data != null
                    && result.data.status() == ZoomTileData.Status.READY
                    && store.waitingForBuildSlot(result.column, result.serverRevision)) break;
            sourced.remove();
            drainedAny = true;
            try { take(result, eye); }
            finally { if (result.charged) pendingDecodes.decrementAndGet(); }
        }
        if (drainedAny) refreshWater();
    }

    /** Client/render thread: drains singleplayer zero-copy {@link ZoomLocalPipe} plans and tiles in FIFO order. */
    private void drainLocalPipe() {
        if (world == null || closed) return;
        var dimension = world.client().dimension();
        if (!ZoomLocalPipe.hasEvents(dimension)) return;
        for (ZoomLocalPipe.Event event; (event = ZoomLocalPipe.poll(dimension)) != null; ) {
            if (event instanceof ZoomLocalPipe.LocalPlan lp) {
                receivePlan(lp.plan());
            } else if (event instanceof ZoomLocalPipe.LocalTile lt) {
                CubePayloads.ZoomCaps current = this.caps;
                if (gated || current == null || !current.enabled() || !current.offThreadSupported()) continue;
                long column = CubeKey.column(lt.cx(), lt.cz());
                if (!wantedSet.contains(column)) continue;
                long receivedAt = System.nanoTime();
                if (lastAimSentAt != 0) Timings.ZOOM_SOURCE.add(Math.max(0L, receivedAt - lastAimSentAt));
                long gen = generation.get();
                if (lt.status() != CubePayloads.ZoomTile.STATUS_READY || lt.data() == null) {
                    ZoomTileData.Status status = lt.status() == CubePayloads.ZoomTile.STATUS_TALL
                            ? ZoomTileData.Status.TALL : ZoomTileData.Status.FAILED;
                    sourced.add(new Sourced(column, lt.revision(), gen, lt.status(),
                            ZoomTileData.empty(lt.cx(), lt.cz(), 0, -1, status, 0L), receivedAt, false, false, false));
                } else {
                    sourced.add(new Sourced(column, lt.revision(), gen, lt.status(),
                            lt.data(), receivedAt, false, false, true));
                }
            }
        }
    }

    private void clearServerAimIfSent() {
        if (!sentActiveAim) return;
        sentActiveAim = false;
        CubePayloads.ZoomCaps current = this.caps;
        if (current != null && current.enabled() && current.offThreadSupported()) {
            aimSender.accept(CubePayloads.ZoomAim.clear(++aimSequence));
        }
    }

    /** Drops every queued decoded result, releasing the decode slots they hold. */
    private void discardSourced() {
        for (Sourced result; (result = sourced.poll()) != null; ) {
            if (result.charged) pendingDecodes.decrementAndGet();
        }
    }

    private void clearRetries() {
        retryDueTick.clear();
        retryAttempts.clear();
        retryTarget.clear();
    }

    /** Schedules a rate-limited retry for {@code column} until it holds at least server revision {@code targetRevision}. */
    private void scheduleRetry(long column, long targetRevision) {
        if (!wantedSet.contains(column)) return;
        if (targetRevision > retryTarget.get(column)) retryTarget.put(column, targetRevision);
        scheduleRetry(column);
    }

    private void scheduleRetry(long column) {
        if (!wantedSet.contains(column)) return;
        int attempts = Math.min(4, retryAttempts.get(column));
        long backoff = Math.min(MAX_RETRY_BACKOFF_TICKS, INITIAL_RETRY_BACKOFF_TICKS << attempts);
        retryAttempts.put(column, attempts + 1);
        long due = ticks + backoff;
        long existing = retryDueTick.get(column);
        if (existing == 0L || due < existing) retryDueTick.put(column, due);
    }

    private void flushRetries() {
        if (retryDueTick.isEmpty() || ticks - lastRetrySentTick < RETRY_BATCH_INTERVAL_TICKS) return;
        LongArrayList due = new LongArrayList(8);
        var it = retryDueTick.long2LongEntrySet().iterator();
        while (it.hasNext() && due.size() < 8) {
            var e = it.next();
            long col = e.getLongKey();
            if (!wantedSet.contains(col)) {
                it.remove();
                retryAttempts.remove(col);
                retryTarget.remove(col);
                continue;
            }
            // Moot only once the tile holds (draws, is making, or retired as TALL) at least the wanted revision: an
            // older live revision on screen is not success (a failed rev-2 replacement over rev 1 still retries).
            if (store.heldServerRevision(col) >= retryTarget.get(col)) {
                it.remove();
                retryAttempts.remove(col);
                retryTarget.remove(col);
                continue;
            }
            if (ticks >= e.getLongValue()) {
                due.add(col);
                it.remove();
            }
        }
        if (!due.isEmpty()) {
            lastRetrySentTick = ticks;
            // A drop can precede the server sending the final frame. Keep retrying with backoff
            // until a replacement arrives or the plan no longer wants this column.
            for (long column : due) scheduleRetry(column);
            retrySender.accept(new CubePayloads.ZoomRetry(lastPlanSequence, due.toLongArray()));
        }
    }

    private boolean aimChanged(Vec3 eye, Vec3 look, float fovFactor, int requestedRadius, float curvature, double nearReach) {
        if (requestedRadius != lastRequestedRadius) return true;
        if (Math.abs(curvature - lastCurvature) > 1e-4f) return true;
        if (Math.abs(nearReach - lastNearReach) > 8.0) return true;
        double dx = eye.x - lastAimEyeX, dy = eye.y - lastAimEyeY, dz = eye.z - lastAimEyeZ;
        if (dx * dx + dy * dy + dz * dz > 0.25) return true;
        double zoom = Math.max(1.0, Math.max(fovFactor, lastFovFactor));
        double maxAngle = Math.clamp(0.04 / zoom, 0.0005, 0.02);
        double minDot = Math.cos(maxAngle);
        double dot = look.x * lastAimLookX + look.y * lastAimLookY + look.z * lastAimLookZ;
        return dot < minDot;
    }

    /** Bounded wanted tile list round {@code aim}, omitting columns inside 3D near reach, capped at {@code maxTiles}. */
    static LongArrayList wantedFor(@Nullable Vec3 aim, Vec3 eye, double nearReach, int radius, int maxTiles) {
        LongArrayList wanted = new LongArrayList();
        if (aim == null) return wanted;
        boolean nearVert = Math.abs(aim.y - eye.y) <= (Cubic.VERTICAL_RADIUS + 1) * 16.0;
        LongArrayList tiles = ZoomTiles.spiral(aim.x, aim.z, radius);
        for (int i = 0; i < tiles.size() && wanted.size() < maxTiles; i++) {
            long column = tiles.getLong(i);
            double ox = (CubeKey.columnX(column) << 4) + 8 - eye.x, oz = (CubeKey.columnZ(column) << 4) + 8 - eye.z;
            // The game's own blocks are there already only when inside BOTH horizontal and vertical near reach.
            if (!nearVert || Math.sqrt(ox * ox + oz * oz) - 12 > nearReach) wanted.add(column);
        }
        return wanted;
    }

    private void setWanted(LongArrayList wanted) {
        if (!wanted.equals(wantedNow)) {
            wantedNow = wanted;
            wantedSet.clear();
            wantedSet.addAll(wanted);
            aimTile = wanted.isEmpty() ? Long.MIN_VALUE : wanted.getLong(0);
            aimedAt = System.nanoTime();
            firstAt = wholeAt = 0;
        }
    }

    private void refreshWater() {
        water.clear();
        for (ZoomTileStore.Tile<CubeMeshes> tile : store.active()) {
            if (tile.live.water) water.add(tile.column);
        }
    }

    /** A decoded server tile arrived: its cubes go to the meshers if wanted, current generation, and newer than live/in-flight. */
    private void take(Sourced result, Vec3 eye) {
        if (result.generation != generation.get() || result.serverRevision < retryTarget.get(result.column)) return;
        if (result.decodeFailed || result.data == null) {
            tileReceivedAt.remove(result.column);
            scheduleRetry(result.column, result.serverRevision);
            return;
        }
        if (result.wireStatus == CubePayloads.ZoomTile.STATUS_INVALIDATED) {
            tileReceivedAt.remove(result.column);
            store.retireServerTile(result.column, result.serverRevision, ticks);
            scheduleRetry(result.column, result.serverRevision);
            return;
        }
        ZoomTileData data = result.data;
        // Wrap-safe: iterate a validated height, never an inclusive minY..maxY loop over wire values.
        int height = data.status() == ZoomTileData.Status.READY ? validHeight(data) : 0;
        if (data.status() == ZoomTileData.Status.READY && height == 0) {
            tileReceivedAt.remove(result.column);
            scheduleRetry(result.column, result.serverRevision);
            return;
        }
        boolean hasWater = false;
        if (height > 0 && data.states() != null) {
            for (int i = 0; i < height && !hasWater; i++) {
                PalettedContainer<BlockState> cube = data.states()[ZoomTileData.index(data.minY(), data.minY() + i, 0, 0)];
                if (cube != null && cube.maybeHas(state -> !state.getFluidState().isEmpty())) hasWater = true;
            }
        }
        long localRevision = store.acceptServerTile(result.column, result.serverRevision, data.status(), data.minY(), data.maxY(), hasWater, ticks);
        if (localRevision == 0L) {
            tileReceivedAt.remove(result.column);
            if (data.status() == ZoomTileData.Status.READY) {
                // Already drawn, being made, or retired as TALL at this revision or later: nothing to retry.
                boolean alreadyCurrent = store.heldServerRevision(result.column) >= result.serverRevision;
                if (!alreadyCurrent) scheduleRetry(result.column, result.serverRevision);
            } else if (data.status() == ZoomTileData.Status.TALL) {
                retryDueTick.remove(result.column);
                retryAttempts.remove(result.column);
                retryTarget.remove(result.column);
            } else if (data.status() == ZoomTileData.Status.FAILED) {
                scheduleRetry(result.column, result.serverRevision);
            }
            if (wholeAt == 0 && store.wholeReady()) wholeAt = System.nanoTime();
            return;
        }
        retryDueTick.remove(result.column);
        retryAttempts.remove(result.column);
        retryTarget.remove(result.column);
        tileReceivedAt.put(result.column, result.receivedAt);
        if (world == null) return;
        boolean constant = world.client().effects().constantAmbientLight();
        Object2IntMap<BlockState> shaderIds = shaderPackActive ? ShaderBlocks.ids() : null;
        long gen = result.generation;
        for (int i = 0; i < height; i++) {
            int y = data.minY() + i;
            long haloStart = System.nanoTime();
            CubeMesher.Snapshot snapshot = snapshot(data, y, eye, constant, shaderIds);
            Timings.ZOOM_HALO.since(haloStart);
            int cubeY = y;
            Shared.MESHERS.execute(() -> {
                if (closed || gated || gen != generation.get()) return;
                CubeMesher.Built built = null;
                boolean failed = false;
                long meshStart = System.nanoTime();
                try { built = CubeMesher.buildLocal(snapshot); }
                catch (Throwable failure) {
                    failed = true;
                    EarthPlatformMod.LOGGER.warn("Zoom patch mesh failed for {}", CubeKey.toString(snapshot.key()), failure);
                } finally {
                    Timings.ZOOM_MESH.since(meshStart);
                }
                publish(new Meshed(result.column, localRevision, gen, cubeY, built, failed, 0L));
            });
        }
    }

    /** A decoded tile's height in cubes when its Y range is within the protocol's bounds, else 0. */
    static int validHeight(ZoomTileData data) {
        if (data.minY() < -CubePayloads.ZoomTile.MAX_CUBE_Y || data.maxY() > CubePayloads.ZoomTile.MAX_CUBE_Y) return 0;
        long height = (long) data.maxY() - (long) data.minY() + 1L;
        return height >= 1L && height <= CubePayloads.ZoomTile.MAX_HEIGHT ? (int) height : 0;
    }

    /**
     * Publishes a finished mesher result if the patch is still open, ungated, matching the current generation, and within
     * {@link ZoomMemory#budget()}. Otherwise frees its native buffers immediately.
     */
    boolean publish(Meshed item) {
        long queuedBytes = !item.failed && item.built != null ? nativeBytes(item.built) : 0L;
        boolean accepted = false;
        boolean keepBuilt = false;
        synchronized (queueLock) {
            boolean currentGen = item.generation == 0L || item.generation == generation.get();
            if (!closed && !gated && currentGen) {
                if (item.failed || item.built == null) {
                    meshed.add(new Meshed(item.column, item.revision, item.generation, item.cubeY, null, true, 0L));
                    accepted = true;
                } else if (memory.reserveQueued(queuedBytes)) {
                    meshed.add(new Meshed(item.column, item.revision, item.generation, item.cubeY, item.built, false, queuedBytes));
                    accepted = true;
                    keepBuilt = true;
                } else {
                    meshed.add(new Meshed(item.column, item.revision, item.generation, item.cubeY, null, true, 0L));
                }
            }
        }
        if (!keepBuilt && item.built != null) item.built.free();
        return accepted;
    }

    /**
     * The mesher's input for one cube of a tile: the tile's cubes round it, lossless reduced outside-range vertical halo
     * sections at {@code minY - 1} and {@code maxY + 1} (exact 4-bit opacity + 4-bit block light, never real block IDs),
     * and solid stone fallback under {@code minY} when no reduced bottom halo is attached.
     */
    static CubeMesher.Snapshot snapshot(ZoomTileData data, int y, Vec3 eye, boolean constantAmbient) {
        return snapshot(data, y, eye, constantAmbient, null);
    }

    @SuppressWarnings("unchecked")
    static CubeMesher.Snapshot snapshot(ZoomTileData data, int y, Vec3 eye, boolean constantAmbient,
                                        @Nullable Object2IntMap<BlockState> shaderIds) {
        PalettedContainer<BlockState>[] states = new PalettedContainer[27];
        PalettedContainerRO<Holder<Biome>>[] biomes = new PalettedContainerRO[27];
        byte[][] reducedHalos = null;
        for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int i = (dy + 1) * 9 + (dz + 1) * 3 + (dx + 1), at = y + dy;
            int col = (dz + 1) * 3 + (dx + 1);
            if (at < data.minY()) {
                if (at == data.minY() - 1 && data.bottomHalo() != null && col < data.bottomHalo().length) {
                    byte[] enc = data.bottomHalo()[col];
                    if (enc != null && enc.length > 0) {
                        if (reducedHalos == null) reducedHalos = new byte[27][];
                        reducedHalos[i] = ZoomReducedHalo.decode(enc);
                    } else {
                        states[i] = Shared.AIR;
                    }
                } else {
                    states[i] = Shared.STONE;
                }
                biomes[i] = data.biomes()[ZoomTileData.index(data.minY(), data.minY(), dx, dz)];
            } else if (at <= data.maxY()) {
                states[i] = data.states()[ZoomTileData.index(data.minY(), at, dx, dz)];
                biomes[i] = data.biomes()[ZoomTileData.index(data.minY(), at, dx, dz)];
            } else {
                byte[] enc = at == data.maxY() + 1 && data.topHalo() != null && col < data.topHalo().length ? data.topHalo()[col] : null;
                if (enc != null && enc.length > 0) {
                    if (reducedHalos == null) reducedHalos = new byte[27][];
                    reducedHalos[i] = ZoomReducedHalo.decode(enc);
                } else {
                    states[i] = Shared.AIR;
                }
            }
        }
        float[] from = CameraSpace.cubeCamera(eye.x, eye.y, eye.z, data.cx(), y, data.cz());
        return new CubeMesher.Snapshot(CubeKey.pack(data.cx(), y, data.cz()), 0, data.cx(), y, data.cz(), states, biomes, data.tops(),
                from[0], from[1], from[2], constantAmbient, shaderIds, Map.of(), Map.of(), reducedHalos);
    }

    // Uploading and drawing --------------------------------------------------------------------------

    /** Total GPU bytes a built cube will hold: every layer's vertex buffer plus its index buffer, if sorted. */
    static long meshBytes(CubeMesher.Built built) { return built.gpuBytes(); }

    /** Total retained CPU native allocation bytes across a built cube's {@link com.mojang.blaze3d.vertex.ByteBufferBuilder}s. */
    static long nativeBytes(CubeMesher.Built built) { return built.nativeBytes(); }

    /** Uploads one layer to a new GPU buffer, closing its mesh or buffer if anything throws. */
    private static CubeBuffer uploadLayer(CubeMesher.Layer layer) {
        CubeBuffer buffer;
        try { buffer = new CubeBuffer(); }
        catch (RuntimeException | Error failure) {
            layer.mesh().close();
            throw failure;
        }
        try {
            buffer.upload(layer.mesh());
            return buffer;
        } catch (RuntimeException | Error failure) {
            buffer.close();
            throw failure;
        }
    }

    /**
     * Uploads every layer of a built cube. On any exception, every buffer already made is closed and every remaining
     * layer's mesh and {@link com.mojang.blaze3d.vertex.ByteBufferBuilder} memory is freed.
     */
    static <B> B[] uploadLayers(List<CubeMesher.Layer> builtLayers, B[] out, LayerUploader<B> uploader, Consumer<B> closer) {
        int closedCount = 0;
        boolean ok = false;
        try {
            for (int i = 0; i < builtLayers.size(); i++) {
                CubeMesher.Layer layer = builtLayers.get(i);
                try {
                    out[layer.index()] = uploader.upload(layer);
                } finally {
                    layer.memory().close();
                    closedCount = i + 1;
                }
            }
            ok = true;
            return out;
        } finally {
            if (!ok) {
                for (int i = closedCount; i < builtLayers.size(); i++) {
                    CubeMesher.Layer remaining = builtLayers.get(i);
                    remaining.mesh().close();
                    remaining.memory().close();
                }
                for (B buffer : out) if (buffer != null) closer.accept(buffer);
            }
        }
    }

    /** Render thread, per frame: drains incoming local/decoded tiles, uploads finished cubes up to {@link #UPLOAD_MS}, and installs complete tiles. */
    void upload() {
        upload(ZoomPatch::uploadLayer);
    }

    void upload(LayerUploader<CubeBuffer> uploader) {
        // Drain newly arrived zero-copy local or decoded tiles on render frames too (saves up to 50ms client-tick wait).
        if (!closed && !gated && sentActiveAim && lastEye != null) {
            drainIncoming(lastEye);
        }
        long start = System.nanoTime(), budget = (long) (UPLOAD_MS * 1_000_000.0);
        boolean uploadedAny = false;
        for (int done = 0; ; done++) {
            if (done > 0 && System.nanoTime() - start >= budget) break;
            Meshed result = meshed.poll();
            if (result == null) break;
            if (result.generation != 0L && result.generation != generation.get()) {
                if (result.built != null) result.built.free();
                if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
                continue;
            }
            long target = store.buildingServerRevision(result.column, result.revision);
            if (result.failed || result.built == null) {
                if (result.built != null) result.built.free();
                if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
                tileReceivedAt.remove(result.column);
                store.fail(result.column, result.revision, ticks);
                if (target >= 0) scheduleRetry(result.column, target);
                continue;
            }
            long bytes = meshBytes(result.built);
            if (!store.admit(result.column, result.revision, result.cubeY, bytes, result.queuedBytes, ticks)) {
                result.built.free();
                if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
                // A budget refusal cancels the matching build; a duplicate cube leaves it standing.
                if (target >= 0 && !store.stands(result.column, result.revision)) {
                    tileReceivedAt.remove(result.column);
                    scheduleRetry(result.column, target);
                }
                continue;
            }
            CubeBuffer[] layers = null;
            try {
                layers = uploadLayers(result.built.layers(), new CubeBuffer[CubeMesher.LAYERS.size()], uploader, CubeBuffer::close);
            } catch (RuntimeException | Error failure) {
                EarthPlatformMod.LOGGER.warn("Zoom patch upload failed for {}, cube Y {}", CubeKey.columnX(result.column) + "," + CubeKey.columnZ(result.column), result.cubeY, failure);
                if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
                tileReceivedAt.remove(result.column);
                store.fail(result.column, result.revision, ticks);
                if (target >= 0) scheduleRetry(result.column, target);
            }
            if (layers == null) continue;
            uploadedAny = true;
            CubeMeshes mesh = new CubeMeshes(result.cubeY, layers);
            if (!installMesh(result, mesh, bytes, target)) continue;
            long now = System.nanoTime();
            long receivedAt = tileReceivedAt.remove(result.column);
            if (receivedAt > 0) Timings.ZOOM_ACTIVATION.add(Math.max(0L, now - receivedAt));
            if (result.column == aimTile && firstAt == 0) firstAt = now;
            if (wholeAt == 0 && store.wholeReady()) wholeAt = now;
        }
        if (uploadedAny) Timings.ZOOM_UPLOAD.since(start);
        refreshWater();
        // If uploads freed build slots, immediately dispatch any waiting local/decoded tiles into the meshers.
        if (uploadedAny && !closed && !gated && sentActiveAim && lastEye != null) {
            drainIncoming(lastEye);
        }
    }

    /**
     * Hands one uploaded cube to the store. True when it completed its tile. A GPU memory commit that fails cancels the
     * build (any earlier live version keeps drawing) and schedules a retry for its server revision if still wanted.
     */
    boolean installMesh(Meshed result, CubeMeshes mesh, long bytes, long targetRevision) {
        ZoomTileStore.MeshOutcome outcome = store.meshedOutcome(result.column, result.revision, result.cubeY, mesh, bytes, result.queuedBytes, ticks);
        if (outcome == ZoomTileStore.MeshOutcome.FAILED) {
            tileReceivedAt.remove(result.column);
            if (targetRevision >= 0) scheduleRetry(result.column, targetRevision);
        }
        return outcome == ZoomTileStore.MeshOutcome.COMPLETE;
    }

    /** Whether the patch can draw: its shader built. Building it the first time this is asked. */
    boolean shaderReady() { return shader.program() != 0; }

    boolean shaderFailed() { return shader.failed(); }

    /**
     * Notes why the patch does not draw this frame (null: it does), for the debug screen and the gate.
     * When gated off ({@code why != null}), stops sourcing/meshing, clears server aim so server resets sentRevision,
     * and frees everything already meshed.
     */
    void drawsThisFrame(@Nullable String why) {
        off = why;
        if (why != null) {
            drawing = false;
            drewLastFrame = false;
            purge(true);
            return;
        }
        gated = false;
        frameTiles = store.active();
        drawing = drewLastFrame = !frameTiles.isEmpty();
    }

    /**
     * Called when far terrain returned early with nothing to show (e.g. looking at sky): clears the last-frame draw
     * flag without falsely reporting an error unless a reason ({@code why != null}) gates the patch off.
     */
    void notDrawnThisFrame(@Nullable String why) {
        if (why != null) {
            drawsThisFrame(why);
            return;
        }
        off = null;
        gated = false;
        frameTiles = List.of();
        drawing = false;
        drewLastFrame = false;
    }

    /** The tiles far terrain leaves to the patch this frame, or null for none; {@code waterOnly} counts just those whose water the patch draws. */
    @Nullable ZoomMask mask(Vec3 camera, float curvature, boolean waterOnly) {
        ZoomMask target = waterOnly ? waterMask : opaqueMask;
        List<ZoomMask.Box> boxes = new ArrayList<>();
        for (ZoomTileStore.Tile<CubeMeshes> tile : frameTiles) {
            if (waterOnly && !water.contains(tile.column)) continue;
            boxes.add(new ZoomMask.Box(tile.cx, tile.cz, tile.live.minY, tile.live.maxY, drop(tile, camera, curvature)));
        }
        return target.update(boxes, camera.x, camera.y, camera.z) ? target : null;
    }

    /** How far below its place a tile is drawn under the Earth's curve: the drop at its middle, as far terrain's there. */
    private static double drop(ZoomTileStore.Tile<?> tile, Vec3 camera, float curvature) {
        return curvature > 0 ? EarthView.drop((tile.cx << 4) + 8 - camera.x, (tile.cz << 4) + 8 - camera.z, curvature) : 0;
    }

    /** Orders active tiles farthest from the camera first, for translucent and tripwire blending. */
    static <M> List<ZoomTileStore.Tile<M>> farthestFirst(List<ZoomTileStore.Tile<M>> tiles, Vec3 camera, float curvature) {
        List<ZoomTileStore.Tile<M>> ordered = new ArrayList<>(tiles);
        ordered.sort((a, b) -> {
            int cmp = Double.compare(distanceSq(b, camera, curvature), distanceSq(a, camera, curvature));
            return cmp != 0 ? cmp : Long.compare(a.column, b.column);
        });
        return ordered;
    }

    private static double distanceSq(ZoomTileStore.Tile<?> tile, Vec3 camera, float curvature) {
        double ox = (tile.cx << 4) + 8 - camera.x;
        double oz = (tile.cz << 4) + 8 - camera.z;
        double oy = tile.live == null ? 0 : (tile.live.minY + tile.live.maxY + 1) * 8.0 - drop(tile, camera, curvature) - camera.y;
        return ox * ox + oy * oy + oz * oz;
    }

    private static final int ATLAS_UNIT = 0, BLOCKS_UNIT = 1, LIGHT_UNIT = 2;

    /**
     * Render thread, in far terrain's own depth while it is bound ({@link FarPlainDepth#begin} to {@code end}): draws the
     * frame's bounded active tiles, opaque layers nearest first, then translucent ones farthest from the camera first,
     * and puts GL back as it was. Kept for legacy callers.
     */
    void draw(Matrix4f modelView, FarPlainDepth depth, Vec3 camera, float curvature, float atmosphere) {
        float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        drawVanilla(modelView, depth.projection(), depth.gameProjection(), depth.inverse(),
                camera, curvature, atmosphere, partialTick, true, true);
    }

    /**
     * Render thread, opaque + cutout pass: draws solid, cutout-mipped, and non-mipmapped cutout layers. Under an
     * active Iris/Photon shader pack, draws through Minecraft/Iris terrain {@link RenderType}s; without a pack, draws
     * through {@link ZoomPatchShader} with per-vertex curvature, analytical Rayleigh/Mie haze, and a nearest
     * non-mipmapped cutout sampler.
     */
    void drawOpaqueAndCutout(PoseStack pose, Matrix4f projection, Camera camera, float partialTick, boolean packInUse) {
        syncShaderPack(packInUse);
        if (frameTiles.isEmpty()) return;
        Vec3 camPos = camera.getPosition();
        Matrix4f modelView = pose.last().pose();
        if (packInUse) {
            drawPackLayer(Layers.LAYER_SOLID, frameTiles, modelView, projection, camPos, false);
            drawPackLayer(Layers.LAYER_CUTOUT_MIPPED, frameTiles, modelView, projection, camPos, false);
            drawPackLayer(Layers.LAYER_CUTOUT, frameTiles, modelView, projection, camPos, false);
            return;
        }
        float curvature = world != null ? world.far().curvature() : currentCurvature;
        float atmosphere = computeAtmosphere(camPos);
        Matrix4f gameProj = RenderSystem.getProjectionMatrix();
        boolean useBehindBlocks = FarBlockDepth.texture() != 0 && !projection.equals(gameProj, 1e-4f);
        Matrix4f farInverse = useBehindBlocks ? FarPlainDepth.invert(projection, scratchInverse) : null;
        drawVanilla(modelView, projection, useBehindBlocks ? gameProj : null, farInverse,
                camPos, curvature, atmosphere, partialTick, true, false);
    }

    /**
     * Render thread, translucent/water pass: draws translucent and tripwire layers farthest from the camera first.
     * Under an active Iris/Photon shader pack, draws through {@link RenderType#translucent()} and
     * {@link RenderType#tripwire()} (picking up pack water reflections/waves); without a pack, draws through
     * {@link ZoomPatchShader} against the bound merged depth buffer.
     */
    void drawTranslucent(PoseStack pose, Matrix4f projection, Camera camera, float partialTick, boolean packInUse) {
        syncShaderPack(packInUse);
        if (frameTiles.isEmpty()) return;
        Vec3 camPos = camera.getPosition();
        Matrix4f modelView = pose.last().pose();
        if (packInUse) {
            List<ZoomTileStore.Tile<CubeMeshes>> backToFront = farthestFirst(frameTiles, camPos, 0.0F);
            drawPackLayer(Layers.LAYER_TRANSLUCENT, backToFront, modelView, projection, camPos, true);
            drawPackLayer(Layers.LAYER_TRIPWIRE, backToFront, modelView, projection, camPos, true);
            return;
        }
        float curvature = world != null ? world.far().curvature() : currentCurvature;
        float atmosphere = computeAtmosphere(camPos);
        Matrix4f gameProj = RenderSystem.getProjectionMatrix();
        boolean useBehindBlocks = FarBlockDepth.texture() != 0 && !projection.equals(gameProj, 1e-4f);
        Matrix4f farInverse = useBehindBlocks ? FarPlainDepth.invert(projection, scratchInverse) : null;
        drawVanilla(modelView, projection, useBehindBlocks ? gameProj : null, farInverse,
                camPos, curvature, atmosphere, partialTick, false, true);
    }

    private float computeAtmosphere(Vec3 camera) {
        if (!FarAtmosphere.ENABLED || world == null) return 0.0F;
        int groundY = world.skyTop(Mth.floor(camera.x), Mth.floor(camera.z));
        if (groundY < world.client().getSeaLevel()) groundY = world.client().getSeaLevel();
        return FarAtmosphere.blend(camera.y - groundY);
    }

    private static boolean hasLayer(List<ZoomTileStore.Tile<CubeMeshes>> tiles, int layer) {
        for (ZoomTileStore.Tile<CubeMeshes> tile : tiles) {
            if (tile.live == null) continue;
            for (CubeMeshes cube : tile.live.meshes) {
                if (cube != null && cube.layers[layer] != null) return true;
            }
        }
        return false;
    }

    /** Draws one terrain layer through Minecraft/Iris's own {@link RenderType} shader (for shader packs). */
    private static void drawPackLayer(int layer, List<ZoomTileStore.Tile<CubeMeshes>> tiles,
                                      Matrix4f modelView, Matrix4f projection, Vec3 camera, boolean backToFront) {
        if (!hasLayer(tiles, layer)) return;
        RenderType type = CubeMesher.LAYERS.get(layer);
        type.setupRenderState();
        try {
            ShaderInstance activeShader = RenderSystem.getShader();
            if (activeShader == null) return;
            activeShader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, projection, Minecraft.getInstance().getWindow());
            activeShader.apply();
            Uniform offset = activeShader.CHUNK_OFFSET;
            try {
                for (ZoomTileStore.Tile<CubeMeshes> tile : tiles) {
                    if (tile.live == null) continue;
                    List<CubeMeshes> meshes = tile.live.meshes;
                    if (!backToFront || meshes.size() <= 1) {
                        for (CubeMeshes cube : meshes) drawPackCube(tile, cube, layer, offset, camera);
                    } else {
                        List<CubeMeshes> ordered = new ArrayList<>(meshes);
                        ordered.sort((a, b) -> {
                            int cmp = Double.compare(Math.abs(b.cubeY * 16.0 + 8.0 - camera.y), Math.abs(a.cubeY * 16.0 + 8.0 - camera.y));
                            return cmp != 0 ? cmp : Integer.compare(a.cubeY, b.cubeY);
                        });
                        for (CubeMeshes cube : ordered) drawPackCube(tile, cube, layer, offset, camera);
                    }
                }
            } finally {
                if (offset != null) offset.set(0.0F, 0.0F, 0.0F);
                activeShader.clear();
            }
        } finally {
            CubeBuffer.unbind();
            type.clearRenderState();
        }
    }

    private static void drawPackCube(ZoomTileStore.Tile<CubeMeshes> tile, @Nullable CubeMeshes cube,
                                     int layer, @Nullable Uniform offset, Vec3 camera) {
        if (cube == null || cube.layers[layer] == null) return;
        if (offset != null) {
            float[] at = ZoomMask.origin(tile.cx, cube.cubeY, tile.cz, camera.x, camera.y, camera.z, 0.0);
            offset.set(at[0], at[1], at[2]);
            offset.upload();
        }
        cube.layers[layer].draw();
    }

    /** Lazy GL 3.3 nearest non-mipmapped sampler object so distant Layers.LAYER_CUTOUT vegetation/torches never mip out. */
    private int cutoutSampler() {
        if (cutoutSampler == 0 && GL.getCapabilities().OpenGL33) {
            cutoutSampler = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(cutoutSampler, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL33C.glSamplerParameteri(cutoutSampler, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL33C.glSamplerParameteri(cutoutSampler, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(cutoutSampler, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        }
        return cutoutSampler;
    }

    private void drawVanilla(Matrix4f modelView, Matrix4f projection,
                             @Nullable Matrix4f gameProjection, @Nullable Matrix4f farInverse,
                             Vec3 camera, float curvature, float atmosphere, float partialTick,
                             boolean drawOpaque, boolean drawTranslucent) {
        List<ZoomTileStore.Tile<CubeMeshes>> tiles = frameTiles;
        int program = shader.program();
        if (tiles.isEmpty() || program == 0) return;
        if (!drawOpaque && drawTranslucent && !hasLayer(tiles, Layers.LAYER_TRANSLUCENT) && !hasLayer(tiles, Layers.LAYER_TRIPWIRE)) return;

        int heldProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM), active = GlStateManager._getActiveTexture();
        int heldVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING), depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        boolean depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST), cull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE), blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        boolean mask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        int[] blendFunc = {GL11C.glGetInteger(GL14C.GL_BLEND_SRC_RGB), GL11C.glGetInteger(GL14C.GL_BLEND_DST_RGB),
                GL11C.glGetInteger(GL14C.GL_BLEND_SRC_ALPHA), GL11C.glGetInteger(GL14C.GL_BLEND_DST_ALPHA)};
        int[] units = {ATLAS_UNIT, BLOCKS_UNIT, LIGHT_UNIT}, textures = new int[3];
        for (int i = 0; i < 3; i++) {
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + units[i]);
            textures[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        }
        boolean turnedOnLight = false;
        try {
            // Ensure the lightmap layer is active (e.g. drawTranslucent runs after RenderType.translucent().clearRenderState(),
            // which calls turnOffLightLayer() and sets RenderSystem.getShaderTexture(2) to 0).
            int lightTex = RenderSystem.getShaderTexture(2);
            if (lightTex == 0) {
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + LIGHT_UNIT);
                Minecraft.getInstance().gameRenderer.lightTexture().turnOnLightLayer();
                turnedOnLight = true;
                lightTex = RenderSystem.getShaderTexture(2);
            }
            int atlas = Minecraft.getInstance().getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
            boolean useBehindBlocks = gameProjection != null && farInverse != null && FarBlockDepth.texture() != 0;
            int[] bind = {atlas, useBehindBlocks ? FarBlockDepth.texture() : 0, lightTex};
            for (int i = 0; i < 3; i++) {
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + units[i]);
                if (bind[i] != 0) GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, bind[i]);
            }
            GlStateManager._glUseProgram(program);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer matrix = stack.mallocFloat(16);
                GL20C.glUniformMatrix4fv(shader.location("earth_ModelView"), false, modelView.get(matrix));
                GL20C.glUniformMatrix4fv(shader.location("earth_Projection"), false, projection.get(matrix));
                if (useBehindBlocks) {
                    GL20C.glUniformMatrix4fv(shader.location("earth_GameProjection"), false, gameProjection.get(matrix));
                    GL20C.glUniformMatrix4fv(shader.location("earth_FarInverse"), false, farInverse.get(matrix));
                }
            }
            GL20C.glUniform1i(shader.location("earth_UseBehindBlocks"), useBehindBlocks ? 1 : 0);
            if (useBehindBlocks) GL20C.glUniform1f(shader.location("earth_GameSteps"), FarBlockDepth.steps());
            GL20C.glUniform1i(shader.location("earth_Atlas"), ATLAS_UNIT);
            GL20C.glUniform1i(shader.location("earth_Blocks"), BLOCKS_UNIT);
            GL20C.glUniform1i(shader.location("earth_Lightmap"), LIGHT_UNIT);
            GL20C.glUniform1i(shader.location("earth_FogShape"), RenderSystem.getShaderFogShape().getIndex());
            GL20C.glUniform1f(shader.location("earth_FogStart"), RenderSystem.getShaderFogStart());
            GL20C.glUniform1f(shader.location("earth_FogEnd"), RenderSystem.getShaderFogEnd());
            float[] fog = RenderSystem.getShaderFogColor(), colour = RenderSystem.getShaderColor();
            GL20C.glUniform4f(shader.location("earth_FogColor"), fog[0], fog[1], fog[2], fog[3]);
            GL20C.glUniform4f(shader.location("earth_ColorModulator"), colour[0], colour[1], colour[2], colour[3]);
            GL20C.glUniform1f(shader.location("earth_Edge"), FarRenderer.edge());
            GL20C.glUniform1f(shader.location("earth_CameraAlt"), (float) camera.y);
            GL20C.glUniform1f(shader.location("earth_NearReach"), FarLod.nearReach());
            GL20C.glUniform1f(shader.location("earth_Atmosphere"), atmosphere);
            GL20C.glUniform1f(shader.location("earth_Curvature"), curvature);

            float haze = FarShaders.RELIEF_ON ? 2.5F / Math.max(1.0F, FarRenderer.edge()) : 0.0F;
            GL20C.glUniform1f(shader.location("earth_Haze"), haze);
            ClientLevel level = Minecraft.getInstance().level;
            float sunAngle = level == null ? 0.0F : level.getSunAngle(partialTick);
            float sx = -(float) Math.sin(sunAngle), sy = (float) Math.cos(sunAngle);
            float lx = sy < 0.0F ? -sx : sx, ly = Math.abs(sy), lz = 0.30F;
            float slen = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
            GL20C.glUniform4f(shader.location("earth_Sun"), lx / slen, ly / slen, lz / slen, sy);

            GL11C.glEnable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthFunc(GL11C.GL_LEQUAL);
            GL11C.glDepthMask(true);
            GL11C.glEnable(GL11C.GL_CULL_FACE);
            int origin = shader.location("earth_Origin"), cut = shader.location("earth_AlphaCut");

            if (drawOpaque) {
                GL11C.glDisable(GL11C.GL_BLEND);
                GL20C.glUniform1f(shader.location("earth_Opaque"), 1);
                GL20C.glUniform1f(cut, 0.0F);
                for (ZoomTileStore.Tile<CubeMeshes> tile : tiles) drawTile(tile, Layers.LAYER_SOLID, origin, camera, curvature, false);
                GL20C.glUniform1f(cut, 0.5F);
                for (ZoomTileStore.Tile<CubeMeshes> tile : tiles) drawTile(tile, Layers.LAYER_CUTOUT_MIPPED, origin, camera, curvature, false);

                // Layers.LAYER_CUTOUT (flowers, tall grass, ferns, saplings, vines, torches): sample without mipmaps so thin cutout geometry never vanishes at distance.
                if (hasLayer(tiles, Layers.LAYER_CUTOUT)) {
                    GL20C.glUniform1f(cut, 0.1F);
                    int sampler = cutoutSampler();
                    if (sampler != 0) {
                        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + ATLAS_UNIT);
                        int prevSampler = GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
                        GL33C.glBindSampler(ATLAS_UNIT, sampler);
                        try {
                            for (ZoomTileStore.Tile<CubeMeshes> tile : tiles) drawTile(tile, Layers.LAYER_CUTOUT, origin, camera, curvature, false);
                        } finally {
                            GL33C.glBindSampler(ATLAS_UNIT, prevSampler);
                        }
                    } else {
                        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + ATLAS_UNIT);
                        int prevMinFilter = GL11C.glGetTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER);
                        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
                        try {
                            for (ZoomTileStore.Tile<CubeMeshes> tile : tiles) drawTile(tile, Layers.LAYER_CUTOUT, origin, camera, curvature, false);
                        } finally {
                            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, prevMinFilter);
                        }
                    }
                }
            }

            if (drawTranslucent) {
                // Translucent last, farthest from the camera first, blended over what is behind, as the game draws its own.
                GL11C.glEnable(GL11C.GL_BLEND);
                GL14C.glBlendFuncSeparate(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA, GL11C.GL_ONE, GL11C.GL_ONE_MINUS_SRC_ALPHA);
                GL20C.glUniform1f(shader.location("earth_Opaque"), 0);
                GL20C.glUniform1f(cut, 0.01F);
                List<ZoomTileStore.Tile<CubeMeshes>> backToFront = farthestFirst(tiles, camera, curvature);
                for (ZoomTileStore.Tile<CubeMeshes> tile : backToFront) {
                    drawTile(tile, Layers.LAYER_TRANSLUCENT, origin, camera, curvature, true);
                    drawTile(tile, Layers.LAYER_TRIPWIRE, origin, camera, curvature, true);
                }
            }
        } finally {
            CubeBuffer.unbind();
            if (turnedOnLight) {
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + LIGHT_UNIT);
                GlStateManager._bindTexture(textures[2]);
            }
            for (int i = 0; i < 3; i++) {
                GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + units[i]);
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, textures[i]);
            }
            GlStateManager._activeTexture(active);
            if (turnedOnLight) {
                Minecraft.getInstance().gameRenderer.lightTexture().turnOffLightLayer();
            }
            GL30C.glBindVertexArray(heldVao);
            GlStateManager._glUseProgram(heldProgram);
            GL11C.glDepthFunc(depthFunc);
            GL11C.glDepthMask(mask);
            if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            if (cull) GL11C.glEnable(GL11C.GL_CULL_FACE); else GL11C.glDisable(GL11C.GL_CULL_FACE);
            GL14C.glBlendFuncSeparate(blendFunc[0], blendFunc[1], blendFunc[2], blendFunc[3]);
            if (blend) GL11C.glEnable(GL11C.GL_BLEND); else GL11C.glDisable(GL11C.GL_BLEND);
        }
    }

    /** One layer of a tile's cubes, each from its own uncurved corner (per-vertex curvature is applied in {@link ZoomPatchShader}). */
    private static void drawTile(ZoomTileStore.Tile<CubeMeshes> tile, int layer, int origin, Vec3 camera, float curvature, boolean backToFront) {
        List<CubeMeshes> meshes = tile.live.meshes;
        if (!backToFront || meshes.size() <= 1) {
            for (CubeMeshes cube : meshes) drawCube(tile, cube, layer, origin, camera);
            return;
        }
        // Translucent faces: the cubes farther vertically from the camera first.
        double camY = camera.y + drop(tile, camera, curvature);
        List<CubeMeshes> ordered = new ArrayList<>(meshes);
        ordered.sort((a, b) -> {
            int cmp = Double.compare(Math.abs(b.cubeY * 16.0 + 8.0 - camY), Math.abs(a.cubeY * 16.0 + 8.0 - camY));
            return cmp != 0 ? cmp : Integer.compare(a.cubeY, b.cubeY);
        });
        for (CubeMeshes cube : ordered) drawCube(tile, cube, layer, origin, camera);
    }

    private static void drawCube(ZoomTileStore.Tile<CubeMeshes> tile, @Nullable CubeMeshes cube, int layer, int origin, Vec3 camera) {
        if (cube == null || cube.layers[layer] == null) return;
        float[] at = ZoomMask.origin(tile.cx, cube.cubeY, tile.cz, camera.x, camera.y, camera.z, 0.0);
        GL20C.glUniform3f(origin, at[0], at[1], at[2]);
        cube.layers[layer].draw();
    }

    // The debug screen, the far planner's ring and closing ------------------------------------------

    /**
     * Give a newly aimed real patch CPU headroom until its plan and all its tiles arrive.
     * Even while waiting, far columns and previews retain their own nonzero request windows.
     */
    boolean filling() {
        if (!sentActiveAim || gated) return false;
        if (lastPlanSequence < aimSequence) return true;
        for (var tile : store.wanted()) {
            if (tile.live == null && (tile.building != null || tile.outcome == null)) return true;
        }
        return false;
    }

    /** The debug screen's line: cubes drawn of those wanted, the time it took, or why the patch is off. */
    String info() {
        int real = 0, known = 0, waiting = 0;
        for (ZoomTileStore.Tile<CubeMeshes> tile : store.wanted()) {
            if (tile.live != null) { real += tile.live.height(); known += tile.live.height(); }
            else if (tile.building != null && tile.building.sourced) { known += tile.building.height(); waiting++; }
            else if (tile.building != null || tile.outcome == null) waiting++;
        }
        String counts = real + "/" + known + " cubes";
        if (off != null) return "Zoom patch: off (" + off + ")" + (store.wanted().isEmpty() ? "" : ", " + counts + " ready");
        CubePayloads.ZoomCaps current = this.caps;
        if (current == null) return "Zoom patch: off (server has no zoom support)";
        if (!current.offThreadSupported()) return "Zoom patch: off (unsupported generator)";
        if (!current.enabled()) return "Zoom patch: off (disabled by server)";
        if (suppressedForViewport && store.wanted().isEmpty()) return "Zoom patch: off (viewport wider than patch)";
        if (store.wanted().isEmpty()) return "Zoom patch: off (not zoomed)";
        StringBuilder line = new StringBuilder("Zoom patch: ").append(counts).append(", real");
        if (waiting > 0) line.append(", ").append(waiting).append(" tiles to come");
        if (firstAt != 0) line.append(String.format(Locale.ROOT, ", aim %.1f s", (firstAt - aimedAt) / 1e9));
        if (wholeAt != 0) line.append(String.format(Locale.ROOT, ", whole %.1f s", (wholeAt - aimedAt) / 1e9));
        line.append(" (").append(memory.used() >> 20).append(" MB; no block entities or entities)");
        return line.toString();
    }

    /**
     * For the far planner (see {@link FarZoom}): levels 0 and 1 in a ring one patch radius round the patch, so no
     * coarse voxels meet real blocks; and no level 0 inside tiles the patch draws. Null unless the patch drew last
     * frame, so a gated-off patch (fluid, shader failed) leaves {@link FarZoom} identical to unpatched far terrain.
     */
    @Nullable FarZoom.Ring ring() {
        List<ZoomTileStore.Tile<CubeMeshes>> wanted = store.wanted();
        if (!drewLastFrame || gated || wanted.isEmpty()) return null;
        long first = wanted.get(0).column;
        double cx = (CubeKey.columnX(first) << 4) + 8, cz = (CubeKey.columnZ(first) << 4) + 8;
        double reach = effectiveRadius + Math.min(effectiveRadius, 64);
        LongOpenHashSet drawn = new LongOpenHashSet();
        for (ZoomTileStore.Tile<CubeMeshes> tile : frameTiles) drawn.add(tile.column);
        return new FarZoom.Ring() {
            @Override public boolean near(int level, int x, int z) {
                int width = Far.width(level);
                double nx = Math.clamp(cx, (double) x * width, (double) (x + 1) * width), nz = Math.clamp(cz, (double) z * width, (double) (z + 1) * width);
                return (nx - cx) * (nx - cx) + (nz - cz) * (nz - cz) <= reach * reach;
            }

            @Override public boolean covered(int level, int x, int z) {
                int cubes = Far.width(level) >> 4;
                for (int dz = 0; dz < cubes; dz++) for (int dx = 0; dx < cubes; dx++) {
                    if (!drawn.contains(CubeKey.column(x * cubes + dx, z * cubes + dz))) return false;
                }
                return true;
            }
        };
    }

    /** Clears active tiles and server aim when the zoomed viewport is wider than the real-block patch. */
    private void clearViewportSuppressed() {
        List<Meshed> leftover = new ArrayList<>();
        synchronized (queueLock) {
            generation.incrementAndGet();
            for (Meshed result; (result = meshed.poll()) != null; ) leftover.add(result);
        }
        for (Meshed result : leftover) {
            if (result.built != null) result.built.free();
            if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
        }
        clearServerAimIfSent();
        lastClearSequence = aimSequence;
        drawing = false;
        drewLastFrame = false;
        store.clear();
        discardSourced();
        if (world != null) ZoomLocalPipe.clear(world.client().dimension());
        assembler.clear();
        water.clear();
        tileReceivedAt.clear();
        clearRetries();
        frameTiles = List.of();
        opaqueMask.clearData();
        waterMask.clearData();
        setWanted(new LongArrayList());
    }

    /** Frees every tile, queued source, partial assembly and finished mesh without closing the shader (for when gated off). */
    private void purge(boolean gateOff) {
        List<Meshed> leftover = new ArrayList<>();
        synchronized (queueLock) {
            generation.incrementAndGet();
            if (gateOff) gated = true;
            for (Meshed result; (result = meshed.poll()) != null; ) leftover.add(result);
        }
        for (Meshed result : leftover) {
            if (result.built != null) result.built.free();
            if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
        }
        clearServerAimIfSent();
        // Fence: plans answering any aim sent before this purge are refused (the clear above took ++aimSequence).
        lastClearSequence = aimSequence;
        hasPlanHit = false;
        suppressedForViewport = false;
        store.clear();
        discardSourced();
        if (world != null) ZoomLocalPipe.clear(world.client().dimension());
        assembler.clear();
        water.clear();
        tileReceivedAt.clear();
        clearRetries();
        frameTiles = List.of();
        opaqueMask.clearData();
        waterMask.clearData();
        setWanted(new LongArrayList());
    }

    void close() {
        List<Meshed> leftover = new ArrayList<>();
        synchronized (queueLock) {
            generation.incrementAndGet();
            closed = true;
            for (Meshed result; (result = meshed.poll()) != null; ) leftover.add(result);
        }
        for (Meshed result : leftover) {
            if (result.built != null) result.built.free();
            if (result.queuedBytes > 0) memory.releaseQueued(result.queuedBytes);
        }
        if (world != null) ZoomLocalPipe.detach(world.client().dimension(), localPipeToken);
        drawing = false;
        drewLastFrame = false;
        store.clear();
        discardSourced();
        assembler.clear();
        water.clear();
        tileReceivedAt.clear();
        clearRetries();
        frameTiles = List.of();
        opaqueMask.close();
        waterMask.close();
        if (cutoutSampler != 0) {
            GL33C.glDeleteSamplers(cutoutSampler);
            cutoutSampler = 0;
        }
        shader.close();
    }

    /** Package-private accessors for tests. */
    ZoomTileStore<CubeMeshes> store() { return store; }
    ZoomMemory memory() { return memory; }
    boolean isGated() { return gated; }
    boolean isSuppressedForViewport() { return suppressedForViewport; }
    int queuedMeshes() { return meshed.size(); }
    int queuedSourced() { return sourced.size(); }
    int pendingDecodes() { return pendingDecodes.get(); }
    int lastClearSequence() { return lastClearSequence; }
    long retryTarget(long column) { return retryTarget.get(column); }
    boolean retryScheduled(long column) { return retryDueTick.containsKey(column); }
    long generation() { return generation.get(); }
    boolean hasSentActiveAim() { return sentActiveAim; }
    ZoomTileAssembler assembler() { return assembler; }
    @Nullable CubePayloads.ZoomCaps caps() { return caps; }
}
