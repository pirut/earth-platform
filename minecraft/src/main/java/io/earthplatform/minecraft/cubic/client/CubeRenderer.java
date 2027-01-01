package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.earthplatform.geography.globe.NamedThreads;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.Timings;
import io.earthplatform.minecraft.cubic.ViewOrder;
import io.earthplatform.minecraft.cubic.compat.FlywheelCompat;
import io.earthplatform.minecraft.cubic.compat.GrassierGrassCompat;
import io.earthplatform.minecraft.cubic.mixin.FrustumAccess;
import io.earthplatform.minecraft.platform.ClientPlatform;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongFunction;
import javax.annotation.Nullable;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/**
 * Compiles client cubes into vanilla block-format vertex buffers off thread and draws them with
 * the vanilla terrain shaders, the way LevelRenderer draws its own sections.
 */
public final class CubeRenderer {
    /** Cube mesher threads: {@code clamp(cores / 2, 2, 10)}, or {@code -Dearthplatform.cubes.meshThreads}. */
    private static final int THREAD_COUNT = Math.clamp(Integer.getInteger("earthplatform.cubes.meshThreads",
            Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 10)), 1, 16);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(THREAD_COUNT,
            NamedThreads.numbered("Earth cube mesher", Thread.NORM_PRIORITY - 1));
    private static final int NEIGHBOUR_WAIT_TICKS = 4;
    /**
     * Enabled by default ({@code -Dearthplatform.cubes.reuseSnapshots=false} to disable): a cube's blocks are copied once
     * for all the snapshots it is in ({@link CubeSnapshotCache}) instead of once for each of up to 27.
     */
    private static final boolean REUSE_SNAPSHOTS = !"false".equals(System.getProperty("earthplatform.cubes.reuseSnapshots"));
    /**
     * A finished mesh made from older contents than its cube now has, while the cube has a mesh to go on drawing, is
     * thrown away rather than uploaded: the newer one follows. Not more than this many times running, so a cube that
     * changes faster than it meshes still shows its changes.
     */
    static final int STALE_DROPS = 2;

    private final ClientCubeWorld world;
    private final LongFunction<Cube> lookup;
    private final CubeSnapshotCache snapshots = new CubeSnapshotCache(4096);
    /** Finished meshes of each cube thrown away as stale since it last had one uploaded. */
    private final Long2IntOpenHashMap staleDropped = new Long2IntOpenHashMap();
    private final Long2ObjectOpenHashMap<Mesh> meshes = new Long2ObjectOpenHashMap<>();
    /** Made on the render thread with the world; other threads read it through {@link #light(BlockPos, LightLayer)}. */
    private final CubeLightTable light = new CubeLightTable(Thread.currentThread());
    final LongOpenHashSet dirty = new LongOpenHashSet();
    private final Long2IntOpenHashMap dirtySince = new Long2IntOpenHashMap();
    final Long2IntOpenHashMap versions = new Long2IntOpenHashMap();
    final LongOpenHashSet building = new LongOpenHashSet();
    /**
     * Cubes being meshed when a shader pack came or went. Iris picks the vertex format when the
     * mesher starts a buffer, so these come back in the old one: drawn with the new one, their
     * vertices turned into huge dark slabs across the view. They are thrown away and meshed again.
     */
    private final LongOpenHashSet staleBuilds = new LongOpenHashSet();
    final LateNeighbours late = new LateNeighbours();
    /** Dirty cubes that only {@link #late} asks for: they have a mesh, and wait a while for those that have none or show old blocks. */
    private final LongOpenHashSet relight = new LongOpenHashSet();
    /** Cubes whose current contents have a mesh (or need none), so far terrain can leave them out. */
    private final LongOpenHashSet compiled = new LongOpenHashSet();
    private final OwnedResultQueue<CubeMesher.Built> built = new OwnedResultQueue<>(CubeMesher.Built::free);
    /**
     * Meshes of cubes the server has taken back, still drawn until the far terrain under them has
     * filled the hole it left for them, and the tick each must go by at the latest. Dropped at
     * once, a camera climbing out of the band of loaded cubes saw the whole ground beneath it vanish
     * until the far columns there had remeshed.
     */
    private final Long2ObjectOpenHashMap<Mesh> retiring = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap retireBy = new Long2IntOpenHashMap();
    private static final int RETIRE_TICKS = 100;
    private final List<Mesh> visible = new ArrayList<>();
    private final List<Mesh> shadowVisible = new ArrayList<>();
    private long[] visibleKeys = new long[256];
    private Mesh[] visibleScratch = new Mesh[256];
    private final CubeOcclusion occlusion = new CubeOcclusion();
    /** Where the meshes live on the GPU when cubes share buffers by region ({@link CubeRegions#ON}). */
    private final CubeRegions regions = new CubeRegions();
    /** Draw calls the last frame's near cubes took, every pass and the shadow map together, for the performance log. */
    private int drawCalls, lastDrawCalls;
    /** A pass's meshes in view split for occlusion culling: drawn first, drawn on condition of their box, rechecked. */
    private final List<Mesh> first = new ArrayList<>(), rest = new ArrayList<>(), recheck = new ArrayList<>();
    /** Meshes in view that the last occlusion test hid (drawn on condition, and not drawn), for the performance log. */
    private int occlusionTested;
    /**
     * Which faces each meshed cube's air joins, for cave culling ({@link CubeCaves}); cubes not in it count as open.
     * {@link #reached} is the last search's answer, made from {@link #reachedFrom} with {@link #visibilityVersion}.
     */
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap visibility = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private int visibilityVersion, reachedVersion = -1, lastNarrowFlushTick;
    private boolean visibilityNarrowPending;
    private long reachedFrom = Long.MIN_VALUE;
    /** The box of cubes the last search went over. */
    private final int[] searchedLow = new int[3], searchedHigh = new int[3];
    private final CubeCaves.Reached caveWorkspace = new CubeCaves.Reached();
    @org.jetbrains.annotations.Nullable private CubeCaves.Reached reached;
    /** Meshes in the frustum that cave culling left out of the last view, for the performance log. */
    private int caveCulled;
    /** The cubes the last cave search reached, or null when it culled nothing; block entities use it too. */
    private @org.jetbrains.annotations.Nullable CubeCaves.Reached caveSeen;
    /** Cached sorted dirty queue reused across frames until camera cube / yaw sector moves or 4 ticks elapse. */
    private long[] cachedDirtyKeys = new long[256];
    private long[] scheduleOrderScratch = new long[256];
    private long[] scheduleReadyScratch = new long[256];
    private int cachedDirtyCount, cachedDirtyCursor;
    private int cachedDirtyCx = Integer.MIN_VALUE, cachedDirtyCy, cachedDirtyCz, cachedDirtyYawSector = Integer.MIN_VALUE;
    private int cachedDirtyTick = Integer.MIN_VALUE;
    private int ticks, drawnFrame = -1, frame;
    /** The level passes (see {@link LevelPasses}) this renderer last culled for, drew the opaque layers in and drew the translucent ones in. */
    private int culledPass = -1, opaquePass = -1, translucentPass = -1;
    /**
     * How long the last frame took, and the frame time meshing and uploads keep pace with however low the frame rate
     * goes ({@link CubeWorkBudget#pace}).
     */
    private long frameStart = System.nanoTime(), frameNanos = 16_000_000L, paceNanos = 16_000_000L;
    /** This frame's uploads, the shadow map's and the view's together. */
    private CubeUploadBudget uploads;
    private int uploadsFrame = -1;
    private boolean closed;

    private static final class Mesh {
        final long key;
        final int x, y, z;
        final AABB box;
        /** Each layer's own buffer, or with {@link CubeRegions#ON} its place in its region's ({@link #slices}). */
        final CubeBuffer[] buffers = new CubeBuffer[CubeMesher.LAYERS.size()];
        final CubeRegions.Slice[] slices = new CubeRegions.Slice[CubeMesher.LAYERS.size()];
        double distance;
        /**
         * Occlusion culling ({@link CubeOcclusion}): the mesh's query, whether its box was seen when last tested,
         * whether that test's answer is still to be read, and the pass whose layers it draws on condition of its box.
         */
        int query;
        boolean seen = true, asked;
        int conditionalPass = -1;
        Mesh(long key) {
            this.key = key; x = CubeKey.x(key) << 4; y = CubeKey.y(key) << 4; z = CubeKey.z(key) << 4;
            box = new AABB(x, y, z, x + 16, y + 16, z + 16);
        }
        void close(CubeRegions regions) {
            for (int i = 0; i < buffers.length; i++) {
                if (buffers[i] != null) { buffers[i].close(); buffers[i] = null; }
                if (slices[i] != null) { regions.free(slices[i]); slices[i] = null; }
            }
            CubeOcclusion.deleteQuery(query);
            query = 0;
        }
        boolean has(int layer) { return buffers[layer] != null || slices[layer] != null; }
        boolean empty() { for (int i = 0; i < buffers.length; i++) if (has(i)) return false; return true; }
    }

    CubeRenderer(ClientCubeWorld world) {
        this(world, world::cube);
    }

    CubeRenderer(LongFunction<Cube> lookup) {
        this(null, lookup);
    }

    private CubeRenderer(@org.jetbrains.annotations.Nullable ClientCubeWorld world, LongFunction<Cube> lookup) {
        this.world = world;
        this.lookup = lookup;
        visibility.defaultReturnValue(CubeCaves.OPEN);
    }

    public int meshCount() { return meshes.size(); }
    /** Cube meshes in the most recently rendered view, including retained transition meshes. */
    public int visibleMeshCount() { return visible.size(); }
    public int pendingCount() { return dirty.size() + building.size(); }
    CubeSnapshotCache.Stats snapshotStats() { return snapshots.stats(); }

    /** Meshes in view (within 60 degrees of where the player looks) and behind, to see how the view fills in. */
    public int[] meshesByView(Vec3 camera, float yaw) {
        double lookX = ViewOrder.lookX(yaw), lookZ = ViewOrder.lookZ(yaw);
        int cx = (int) Math.floor(camera.x) >> 4, cz = (int) Math.floor(camera.z) >> 4;
        int[] counts = new int[2];
        for (long key : meshes.keySet()) counts[ViewOrder.later(CubeKey.x(key) - cx, CubeKey.z(key) - cz, lookX, lookZ, 1.5) > 1.0 ? 1 : 0]++;
        return counts;
    }
    /** Cubes whose current contents are drawn here; read only. */
    LongOpenHashSet compiledCubes() { return compiled; }

    /** Counts up whenever a cube is compiled again or stops being drawn, so far terrain re-masks only then. */
    int compiledVersion() { return compiledVersion; }

    private int compiledVersion;

    // Dirty tracking -----------------------------------------------------------------------------

    /** Tries of a cube whose mesh build throws before it is left as it is, and the ticks between them. */
    private static final int MESH_RETRIES = 3, MESH_RETRY_TICKS = 40;
    /** Failed mesh builds per cube since its last good one, and the tick a failed cube may be built again. */
    private final Long2IntOpenHashMap meshFailures = new Long2IntOpenHashMap(), meshRetryAt = new Long2IntOpenHashMap();

    private void markDirty(long key) {
        relight.remove(key);
        mark(key);
    }

    /** As {@link #markDirty}, for a cube that is lit by what was there when it was meshed. */
    private void relight(long key) {
        boolean waits = dirty.contains(key);
        mark(key);
        if (!waits && dirty.contains(key)) relight.add(key);
    }

    private void mark(long key) {
        if (lookup.apply(key) == null) return;
        if (dirty.add(key)) dirtySince.put(key, ticks);
        versions.addTo(key, 1);
    }

    /**
     * Marks a loaded cube dirty when vanilla or another mod schedules a section rebuild outside the cube store, as
     * dynamic lighting mods do when a light moves. Already-dirty cubes keep their version, empty cubes with no mesh
     * are skipped so far terrain does not re-mask, and cubes already building are queued again.
     */
    public void sectionDirty(int cx, int cy, int cz) {
        long key = CubeKey.pack(cx, cy, cz);
        Cube cube = lookup.apply(key);
        if (cube == null || cube.x != cx || cube.y != cy || cube.z != cz) return;
        if (cube.isEmpty() && !meshes.containsKey(key)) return;
        if (dirty.contains(key)) return;
        markDirty(key);
    }

    private void markAround(int cx, int cy, int cz, boolean all) {
        for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (!all && Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 1) continue;
            markDirty(CubeKey.pack(cx + dx, cy + dy, cz + dz));
        }
    }

    /** Rebuilds every mesh, as when a shader pack comes or goes and changes the vertex format and block ids. */
    void remeshAll() {
        for (long key : meshes.keySet()) markDirty(key);
        for (long key : building) { markDirty(key); staleBuilds.add(key); }
        // Retiring meshes are in the old format too, and nothing remeshes them.
        for (Mesh mesh : retiring.values()) mesh.close(regions);
        retiring.clear();
        retireBy.clear();
    }

    /** A cube came, in the place of {@code before} if there was one. */
    void cubeArrived(long key, @Nullable Cube before) {
        remesh(key);
        if (before == null && !openSky(key)) late.came(key, ticks);
        if (world != null) GrassierGrassCompat.cubeArrived(world, key, before);
    }

    /** Whether a cube is air over all of its column's ground, as its neighbors took it to be if it was not there. */
    private boolean openSky(long key) {
        Cube cube = lookup.apply(key);
        if (cube == null || !cube.isEmpty()) return false;
        int[] tops = world.columnTops(cube.x, cube.z);
        if (tops == null) return false;
        for (int top : tops) if (top >= cube.y << 4) return false;
        return true;
    }

    /** A mod rewrote a cube in place ({@link ClientCubeWorld#onRewritten}). */
    void cubeRewritten(long key) {
        remesh(key);
        if (world != null) GrassierGrassCompat.cubeRewritten(world, key);
    }

    private void remesh(long key) {
        snapshots.invalidate(key);
        markAround(CubeKey.x(key), CubeKey.y(key), CubeKey.z(key), false);
    }

    /** The server took back a cube, {@code gone} if it was here. */
    void drop(long key, @Nullable Cube gone) {
        meshFailures.remove(key);
        meshRetryAt.remove(key);
        snapshots.invalidate(key);
        staleDropped.remove(key);
        late.forget(key);
        relight.remove(key);
        dirty.remove(key);
        dirtySince.remove(key);
        versions.remove(key);
        if (light.remove(key)) FlywheelCompat.lightChanged(key);
        compiled.remove(key);
        compiledVersion++;
        setVisibility(key, CubeCaves.OPEN);
        GrassierGrassCompat.cubeGone(key, gone);
        Mesh mesh = meshes.remove(key);
        if (mesh == null) return;
        Mesh older = retiring.put(key, mesh);
        if (older != null) older.close(regions);
        retireBy.put(key, ticks + RETIRE_TICKS);
    }

    /** Stops drawing a dropped cube's mesh once far terrain covers its place, or once it has waited long enough. */
    private void retire() {
        if (retiring.isEmpty()) return;
        FarRenderer far = world.far();
        for (var it = retiring.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            long key = entry.getLongKey();
            if (ticks <= retireBy.get(key) && far != null && far.holeFor(key)) continue;
            entry.getValue().close(regions);
            it.remove();
            retireBy.remove(key);
        }
    }

    /** A cube is drawn again: its old mesh, if still retiring, goes. */
    private void unretire(long key) {
        Mesh mesh = retiring.remove(key);
        if (mesh == null) return;
        mesh.close(regions);
        retireBy.remove(key);
    }

    /** A block was stored in a cube in place ({@link ClientCubeWorld#onStateStored}), as every edit on the client is. */
    void blockChanged(BlockPos pos, BlockState old, BlockState state) {
        snapshots.invalidate(CubeKey.ofBlock(pos));
        int cx = pos.getX() >> 4, cy = pos.getY() >> 4, cz = pos.getZ() >> 4;
        boolean lighting = old.getLightEmission() != state.getLightEmission()
                || old.getLightBlock(world.client(), pos) != state.getLightBlock(world.client(), pos);
        if (lighting) { markAround(cx, cy, cz, true); return; }
        markDirty(CubeKey.pack(cx, cy, cz));
        int lx = pos.getX() & 15, ly = pos.getY() & 15, lz = pos.getZ() & 15;
        if (lx == 0) markDirty(CubeKey.pack(cx - 1, cy, cz)); else if (lx == 15) markDirty(CubeKey.pack(cx + 1, cy, cz));
        if (ly == 0) markDirty(CubeKey.pack(cx, cy - 1, cz)); else if (ly == 15) markDirty(CubeKey.pack(cx, cy + 1, cz));
        if (lz == 0) markDirty(CubeKey.pack(cx, cy, cz - 1)); else if (lz == 15) markDirty(CubeKey.pack(cx, cy, cz + 1));
    }

    void topsChanged(int cubeX, int cubeZ, int[] old, int[] now) {
        // Cubes round it that were meshed before then guessed them.
        if (old == null) { late.topsCame(cubeX, cubeZ, ticks); return; }
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int i = 0; i < 256; i++) {
            if (old[i] == now[i]) continue;
            low = Math.min(low, Math.min(old[i], now[i]));
            high = Math.max(high, Math.max(old[i], now[i]));
        }
        if (low > high) return;
        for (int cy = (low >> 4) - 1; cy <= (high >> 4) + 1; cy++) {
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) markDirty(CubeKey.pack(cubeX + dx, cy, cubeZ + dz));
        }
    }

    /** Light the last compile computed for this position, or -1 when its cube is not lit yet. Any thread. */
    int light(BlockPos pos, LightLayer layer) {
        byte[] values = light.get(CubeKey.ofBlock(pos));
        if (values == null) return -1;
        int packed = values[(pos.getY() & 15) << 8 | (pos.getZ() & 15) << 4 | (pos.getX() & 15)];
        return layer == LightLayer.SKY ? packed >> 4 & 15 : packed & 15;
    }

    // Scheduling ---------------------------------------------------------------------------------

    public void tick() {
        if (world != null) world.drainLocalPipe();
        ticks++;
        late.tick(ticks, this::relight);
        if (visibilityNarrowPending && ticks - lastNarrowFlushTick >= 4) {
            visibilityNarrowPending = false;
            lastNarrowFlushTick = ticks;
            visibilityVersion++;
        }
        retire();
        if (ticks % 20 == 0) regions.sweep();
    }

    private boolean neighboursReady(long key) {
        int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
        return world.cube(CubeKey.pack(x + 1, y, z)) != null && world.cube(CubeKey.pack(x - 1, y, z)) != null
                && world.cube(CubeKey.pack(x, y + 1, z)) != null && world.cube(CubeKey.pack(x, y - 1, z)) != null
                && world.cube(CubeKey.pack(x, y, z + 1)) != null && world.cube(CubeKey.pack(x, y, z - 1)) != null;
    }

    private boolean scheduling;

    boolean isScheduling() { return scheduling; }

    private void schedule(Vec3 camera, float yaw) {
        if (world != null) world.drainLocalPipe();
        int limit = CubeWorkBudget.inFlight(paceNanos, THREAD_COUNT);
        // Every worker slot taken: nothing would start, so the dirty cubes need no look.
        if (dirty.isEmpty() || building.size() >= limit) return;
        int cx = (int) Math.floor(camera.x) >> 4, cy = (int) Math.floor(camera.y) >> 4, cz = (int) Math.floor(camera.z) >> 4;
        int yawSector = Math.floorMod(Math.round(yaw / 15.0F), 24);
        boolean refresh = cachedDirtyCursor >= cachedDirtyCount
                || cx != cachedDirtyCx || cy != cachedDirtyCy || cz != cachedDirtyCz
                || yawSector != cachedDirtyYawSector
                || ticks - cachedDirtyTick >= 4;
        if (refresh) {
            double lookX = ViewOrder.lookX(yaw), lookZ = ViewOrder.lookZ(yaw);
            int readyCount = 0;
            scheduling = true;
            try {
                for (LongIterator it = dirty.iterator(); it.hasNext(); ) {
                    long key = it.nextLong();
                    if (building.contains(key)) continue;
                    Cube cube = world.cube(key);
                    if (cube == null) { it.remove(); dirtySince.remove(key); relight.remove(key); continue; }
                    // Air needs no worker, so it never waits its turn: high in the sky every cube is air,
                    // and a per-frame cap on them all held back the ground cubes behind thousands of them.
                    if (cube.isEmpty()) { it.remove(); dirtySince.remove(key); compileEmpty(key); continue; }
                    if (!meshRetryAt.isEmpty() && meshRetryAt.containsKey(key) && ticks < meshRetryAt.get(key)) continue;
                    if (!neighboursReady(key) && ticks - dirtySince.get(key) < NEIGHBOUR_WAIT_TICKS) continue;
                    long dx = CubeKey.x(key) - cx, dy = CubeKey.y(key) - cy, dz = CubeKey.z(key) - cz, distance = dx * dx + dy * dy * 2 + dz * dz;
                    // Cubes out of view count as further off, so the view fills in first.
                    if (ViewOrder.ON) {
                        double later = ViewOrder.later(dx, dz, lookX, lookZ, 1.5);
                        distance = (long) (distance * later * later);
                    }
                    if (relight.contains(key)) distance = afterFirst(distance, ticks - dirtySince.get(key));
                    if (readyCount == scheduleReadyScratch.length) {
                        int grown = readyCount * 2;
                        scheduleReadyScratch = Arrays.copyOf(scheduleReadyScratch, grown);
                        scheduleOrderScratch = Arrays.copyOf(scheduleOrderScratch, grown);
                    }
                    scheduleOrderScratch[readyCount] = orderEntry(distance, readyCount);
                    scheduleReadyScratch[readyCount] = key;
                    readyCount++;
                }
            } finally {
                scheduling = false;
            }
            if (readyCount > 1) Arrays.sort(scheduleOrderScratch, 0, readyCount);
            if (cachedDirtyKeys.length < readyCount) cachedDirtyKeys = new long[Math.max(readyCount, cachedDirtyKeys.length * 2)];
            for (int i = 0; i < readyCount; i++) {
                cachedDirtyKeys[i] = scheduleReadyScratch[(int) (scheduleOrderScratch[i] & ((1 << 22) - 1))];
            }
            cachedDirtyCount = readyCount;
            cachedDirtyCursor = 0;
            cachedDirtyCx = cx;
            cachedDirtyCy = cy;
            cachedDirtyCz = cz;
            cachedDirtyYawSector = yawSector;
            cachedDirtyTick = ticks;
        }
        int slots = limit - building.size();
        if (slots <= 0 || cachedDirtyCursor >= cachedDirtyCount) return;
        // A snapshot copies 27 cubes' blocks on this thread: no more of them a frame than a share of it allows.
        CubeWorkBudget budget = new CubeWorkBudget(System.nanoTime(), CubeWorkBudget.snapshotNanos(paceNanos), slots);
        while (cachedDirtyCursor < cachedDirtyCount && building.size() < limit) {
            long key = cachedDirtyKeys[cachedDirtyCursor++];
            if (!dirty.contains(key) || building.contains(key)) continue;
            Cube cube = world.cube(key);
            if (cube == null) { dirty.remove(key); dirtySince.remove(key); relight.remove(key); continue; }
            if (cube.isEmpty()) { dirty.remove(key); dirtySince.remove(key); compileEmpty(key); continue; }
            if (!budget.take(System.nanoTime())) {
                cachedDirtyCursor--;
                break;
            }
            submit(key, camera);
        }
    }

    /** Ticks a cube that only wants new light lets all others go first. In steady flight there are always others: it waited until it was unloaded. */
    static final int RELIGHT_YIELD_TICKS = 80;

    /** Where a cube that only wants new light, and has waited this long, stands in line: further off than any in reach, and after a while by its own distance. */
    static long afterFirst(long distance, int waited) { return waited < RELIGHT_YIELD_TICKS ? distance + (1L << 39) : distance; }

    /** Distance in the high bits and the index below, so one primitive sort orders them. */
    static long orderEntry(long distance, int index) { return Math.min(distance, 1L << 40) << 22 | index; }

    /**
     * Submits the picks ({@link #orderEntry}) nearest first, counting the view, while the budget lasts. Always sorted:
     * the budget can stop partway even when every pick would fit, and unsorted that left the nearest cubes for later.
     */
    static void submitNearest(long[] order, CubeWorkBudget budget, java.util.function.LongSupplier clock, java.util.function.IntConsumer submit) {
        Arrays.sort(order);
        for (int i = 0; i < order.length && budget.take(clock.getAsLong()); i++) submit.accept((int) (order[i] & ((1 << 22) - 1)));
    }

    /** Notes the faces a cube's air joins; {@link CubeCaves#OPEN} forgets it, as for a cube not meshed. */
    private void setVisibility(long key, long faces) {
        long old = faces == CubeCaves.OPEN ? visibility.remove(key) : visibility.put(key, faces);
        if (old == faces) return;
        // A cube the last search never reached was never stepped out of, so its faces changed nothing; nor does a cube
        // inside the box searched (missing cubes there counted as open). Only the rest search again.
        int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
        boolean inside = x >= searchedLow[0] && x <= searchedHigh[0] && y >= searchedLow[1] && y <= searchedHigh[1]
                && z >= searchedLow[2] && z <= searchedHigh[2];
        if (reached == null || !inside || reached.contains(x, y, z)) {
            if ((faces & ~old) != 0L) {
                // Visibility opened: trigger an immediate cave re-search so newly revealed cubes draw without delay.
                visibilityVersion++;
                visibilityNarrowPending = false;
            } else {
                // Visibility only narrowed (solid cube finished meshing): coalesce re-search to every 4 ticks.
                visibilityNarrowPending = true;
            }
        }
    }

    private void compileEmpty(long key) {
        unretire(key);
        late.forget(key);
        relight.remove(key);
        staleDropped.remove(key);
        setVisibility(key, CubeCaves.OPEN);
        Mesh mesh = meshes.remove(key);
        if (mesh != null) mesh.close(regions);
        // Its blocks now read the sky's light, so what hangs into it (a rope from a pulley above) relights.
        if (light.remove(key)) {
            FlywheelCompat.lightChanged(key);
            GrassierGrassCompat.lightChanged(key);
        }
        compiled.add(key);
        compiledVersion++;
    }

    /**
     * Block entity model data for the cube, gathered on the client thread the way vanilla's chunk
     * compiler gets it. Together with the cube's block entities (handed to the mesher's view, as
     * vanilla's render region does), connected and multiblock models such as Immersive Engineering's
     * formed machines draw the right parts.
     */
    private static Map<BlockPos, Object> modelData(Cube cube) {
        if (cube.blockEntities().isEmpty()) return Map.of();
        Map<BlockPos, Object> data = new HashMap<>();
        for (BlockEntity entity : cube.blockEntities().values()) {
            Object model = ClientPlatform.INSTANCE.blockEntityModelData(entity);
            if (model != null) data.put(entity.getBlockPos().immutable(), model);
        }
        return data;
    }

    private void submit(long key, Vec3 camera) {
        Cube center = world.cube(key);
        dirty.remove(key);
        dirtySince.remove(key);
        relight.remove(key);
        if (center == null) return;
        if (center.isEmpty()) { compileEmpty(key); return; }
        long start = System.nanoTime();
        CubeMesher.Snapshot snapshot = snapshot(center, camera);
        late.meshing(key, snapshot.states(), snapshot.tops());
        building.add(key);
        Timings.CUBE_SNAPSHOT.since(start);
        POOL.execute(() -> {
            if (built.isClosed()) return;
            long meshStart = System.nanoTime();
            try {
                built.add(CubeMesher.build(snapshot));
                Timings.CUBE_MESH.since(meshStart);
            }
            catch (Throwable failure) {
                EarthPlatformMod.LOGGER.error("Cube mesh build failed for {}", CubeKey.toString(key), failure);
                built.add(new CubeMesher.Built(key, -1, List.of(), null, CubeCaves.OPEN));
            }
        });
    }

    /**
     * What a worker needs of a cube and the 26 around it, taken on the render thread: their blocks as they are now,
     * their biomes and sky tops, and the cube's block entities.
     */
    @SuppressWarnings("unchecked")
    private CubeMesher.Snapshot snapshot(Cube center, Vec3 camera) {
        int x = center.x, y = center.y, z = center.z;
        PalettedContainer<BlockState>[] states = new PalettedContainer[27];
        PalettedContainerRO<Holder<Biome>>[] biomes = new PalettedContainerRO[27];
        for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Cube cube = world.cube(CubeKey.pack(x + dx, y + dy, z + dz));
            int i = (dy + 1) * 9 + (dz + 1) * 3 + (dx + 1);
            if (cube == null) continue;
            states[i] = REUSE_SNAPSHOTS ? snapshots.get(cube.key, cube.section.getStates()) : cube.section.getStates().copy();
            biomes[i] = cube.section.getBiomes();
        }
        boolean cowTops = world.sharedReads();
        int[][] tops = new int[9][];
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int[] column = world.columnTops(x + dx, z + dz);
            tops[(dz + 1) * 3 + (dx + 1)] = column == null ? null : cowTops ? column : column.clone();
        }
        int version = versions.get(center.key);
        float[] from = CameraSpace.cubeCamera(camera.x, camera.y, camera.z, x, y, z);
        return new CubeMesher.Snapshot(center.key, version, x, y, z, states, biomes, tops,
                from[0], from[1], from[2], world.client().effects().constantAmbientLight(),
                ShaderBlocks.ids(), modelData(center),
                center.blockEntities().isEmpty() ? Map.of() : new HashMap<>(center.blockEntities()));
    }

    /**
     * A cube and the blocks around it as a block getter with their light and tint, for a mod that meshes a cube's
     * blocks itself; null when the cube is not loaded. Asked for on the render thread. The blocks are copied now; the
     * light is worked out by {@code get}, on the thread that reads the getter (see {@link CubeMesher#view}).
     */
    @org.jetbrains.annotations.Nullable public java.util.function.Supplier<net.minecraft.world.level.BlockAndTintGetter> neighbourhood(long key) {
        Cube center = world.cube(key);
        if (center == null) return null;
        CubeMesher.Snapshot snapshot = snapshot(center, Vec3.ZERO);
        return () -> CubeMesher.view(snapshot);
    }

    /** Uploads finished meshes while an eighth of the frame lasts, the shadow map's uploads counted in. */
    private void upload() { upload(false); }

    private void upload(boolean all) {
        if (uploadsFrame != frame) {
            uploadsFrame = frame;
            uploads = new CubeUploadBudget(CubeWorkBudget.uploadNanos(paceNanos));
        }
        drain(built, this::uploadOne, all ? null : uploads, System::nanoTime);
    }

    /**
     * Takes finished meshes off the queue and uploads them while the budget allows, or all of them with no budget. The
     * budget is charged only for a mesh taken off the queue, and only the time {@code upload} spent on it.
     */
    static <T> void drain(java.util.Queue<T> queue, java.util.function.Predicate<T> upload, @javax.annotation.Nullable CubeUploadBudget budget,
            java.util.function.LongSupplier clock) {
        while (budget == null || budget.mayStart()) {
            T result = queue.poll();
            if (result == null) return;
            long start = clock.getAsLong();
            boolean uploaded = upload.test(result);
            if (budget != null) budget.spend(clock.getAsLong() - start, uploaded);
        }
    }

    /** Uploads one finished mesh; false if it was thrown away instead. */
    private boolean uploadOne(CubeMesher.Built result) {
        building.remove(result.key());
        boolean stale = staleBuilds.remove(result.key());
        if (stale || closed || world.cube(result.key()) == null) { result.free(); return false; }
        if (result.version() < 0) {
            // The build threw. Tried again a few times, after a wait: most such failures are a race with the client
            // thread and pass, and without another try the cube kept its old mesh (a broken block still drawn, a
            // placed one unseen) or stayed a hole for as long as it was loaded.
            result.free();
            if (meshFailures.addTo(result.key(), 1) < MESH_RETRIES - 1) {
                markDirty(result.key());
                meshRetryAt.put(result.key(), ticks + MESH_RETRY_TICKS);
            }
            return false;
        }
        meshFailures.remove(result.key());
        meshRetryAt.remove(result.key());
        if (dropStale(result.version(), versions.get(result.key()), meshes.containsKey(result.key()), staleDropped.get(result.key()))) {
            staleDropped.addTo(result.key(), 1);
            result.free();
            return false;
        }
        staleDropped.remove(result.key());
        if (result.light() != null) {
            byte[] before = light.put(result.key(), result.light());
            // Flywheel relights the machines in a section when vanilla says its light changed; cubes never say so.
            if (!java.util.Arrays.equals(before, result.light())) {
                FlywheelCompat.lightChanged(result.key());
                GrassierGrassCompat.lightChanged(result.key());
            }
        }
        setVisibility(result.key(), result.visibility());
        compiled.add(result.key());
        compiledVersion++;
        unretire(result.key());
        Mesh mesh = meshes.get(result.key());
        if (mesh == null) { mesh = new Mesh(result.key()); meshes.put(result.key(), mesh); }
        boolean[] present = new boolean[mesh.buffers.length];
        for (CubeMesher.Layer layer : result.layers()) {
            int i = layer.index();
            if (CubeRegions.ON) {
                // The old mesh's room first, so the new one can have it back.
                regions.free(mesh.slices[i]);
                mesh.slices[i] = regions.upload(result.key(), i, layer.mesh());
                present[i] = mesh.slices[i] != null;
            } else {
                CubeBuffer buffer = mesh.buffers[i];
                if (buffer == null) buffer = mesh.buffers[i] = new CubeBuffer();
                buffer.upload(layer.mesh());
                present[i] = true;
            }
            layer.memory().close();
        }
        for (int i = 0; i < present.length; i++) {
            if (present[i]) continue;
            if (mesh.buffers[i] != null) { mesh.buffers[i].close(); mesh.buffers[i] = null; }
            if (mesh.slices[i] != null) { regions.free(mesh.slices[i]); mesh.slices[i] = null; }
        }
        if (mesh.empty()) meshes.remove(result.key());
        return true;
    }

    /** See {@link #STALE_DROPS}. */
    static boolean dropStale(int builtVersion, int version, boolean drawn, int dropped) {
        return builtVersion != version && drawn && dropped < STALE_DROPS;
    }

    // Drawing ------------------------------------------------------------------------------------

    /**
     * Before the first layer: once a frame, uploads finished meshes and queues more; once each time
     * the level is drawn, culls for that pass's camera. A VR mod draws the level for each eye, and the
     * first eye's list left the other eye's edges empty and its nearest-first order wrong.
     */
    private void prepare(Camera camera, Frustum frustum) {
        Vec3 position = camera.getPosition();
        if (drawnFrame != frame) {
            drawnFrame = frame;
            long start = System.nanoTime();
            upload();
            Timings.CUBE_UPLOAD.since(start);
            schedule(position, camera.getYRot());
        }
        if (culledPass == LevelPasses.current()) return;
        culledPass = LevelPasses.current();
        visible.clear();
        CubeCaves.Reached seen = CubeCaves.ON ? reach(position) : null;
        caveSeen = seen;
        caveCulled = 0;
        for (Mesh mesh : meshes.values()) see(mesh, frustum, position, seen);
        // Retiring meshes stand in for far terrain still coming: always drawn while they last.
        for (Mesh mesh : retiring.values()) see(mesh, frustum, position, null);
        sortVisible();
    }

    /** Zero-allocation primitive distance sort for {@link #visible} (ascending distance, stable by original index). */
    private void sortVisible() {
        int n = visible.size();
        if (n <= 1) return;
        if (visibleKeys.length < n) {
            int cap = Math.max(n, visibleKeys.length << 1);
            visibleKeys = new long[cap];
            visibleScratch = new Mesh[cap];
        }
        for (int i = 0; i < n; i++) {
            Mesh mesh = visible.get(i);
            visibleScratch[i] = mesh;
            float dist = (float) Math.min(mesh.distance, Float.MAX_VALUE);
            int key = dist > 0.0F ? Float.floatToRawIntBits(dist) : 0;
            visibleKeys[i] = ((long) key << 32) | (i & 0xFFFFFFFFL);
        }
        Arrays.sort(visibleKeys, 0, n);
        for (int i = 0; i < n; i++) {
            visible.set(i, visibleScratch[(int) visibleKeys[i]]);
        }
        Arrays.fill(visibleScratch, 0, n, null);
    }

    /**
     * The cubes cave culling lets the camera see ({@link CubeCaves#reach}), searched again only when the camera enters
     * another cube or a cube's faces change; null where nothing is culled.
     */
    @org.jetbrains.annotations.Nullable private CubeCaves.Reached reach(Vec3 position) {
        BlockPos at = BlockPos.containing(position);
        // A camera inside a solid block (a spectator in rock) sees out through the faces round it, which no cube's
        // faces say: nothing is culled, as vanilla turns its own cave culling off there.
        if (world.client().getBlockState(at).isSolidRender(world.client(), at)) return null;
        long from = CubeKey.ofBlock(at);
        if (from == reachedFrom && reachedVersion == visibilityVersion) return reached;
        long start = System.nanoTime();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : meshes.keySet()) {
            int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
            minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
        }
        searchedLow[0] = minX; searchedLow[1] = minY; searchedLow[2] = minZ;
        searchedHigh[0] = maxX; searchedHigh[1] = maxY; searchedHigh[2] = maxZ;
        reached = !meshes.isEmpty() && CubeCaves.search(caveWorkspace, position.x, position.y, position.z, visibility, minX, minY, minZ, maxX, maxY, maxZ)
                ? caveWorkspace : null;
        reachedFrom = from;
        reachedVersion = visibilityVersion;
        Timings.CUBE_CAVES.since(start);
        return reached;
    }

    /** Whether the last cave search's box held this cube. */
    private boolean searched(long key) {
        int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
        return x >= searchedLow[0] && x <= searchedHigh[0] && y >= searchedLow[1] && y <= searchedHigh[1]
                && z >= searchedLow[2] && z <= searchedHigh[2];
    }

    /**
     * {@code -Dearthplatform.cubes.shadowCaves=false}: in a sealed cave the shadow map still takes every cube Iris's
     * frustum lets through.
     */
    static final boolean SHADOW_CAVES = !"false".equals(System.getProperty("earthplatform.cubes.shadowCaves"));
    /** Blocks the sealed cave's box is grown by: models and entities reaching out of it, and a pack's soft shadow edges. */
    private static final double SHADOW_CAVE_GROW = 16.0;
    private int sealedGeneration = -1;
    private boolean sealed;
    private final double[] sealedBox = new double[6];
    private int sealedMeshes;

    /**
     * Where the cave search shows the camera shut in (nothing it reached touches the edge of the box searched, so the
     * view never leaves the near cubes: a cave with no way out in sight), the block box of all it reached, grown; null
     * otherwise. Everything the view can show lies in that box, so only what casts a shadow into it matters to the
     * shadow map.
     */
    @org.jetbrains.annotations.Nullable private double[] sealedCave(Vec3 position) {
        // Retiring meshes are drawn wherever they stand, and a mesh newer than the search may lie outside it.
        if (!SHADOW_CAVES || !CubeCaves.ON || !retiring.isEmpty()) return null;
        CubeCaves.Reached seen = reach(position);
        if (seen == null) return null;
        if (seen.generation() != sealedGeneration) {
            sealedGeneration = seen.generation();
            sealedMeshes = meshes.size();
            sealed = seen.sealed();
            sealedBox[0] = (seen.minReachedX() << 4) - SHADOW_CAVE_GROW;
            sealedBox[1] = (seen.minReachedY() << 4) - SHADOW_CAVE_GROW;
            sealedBox[2] = (seen.minReachedZ() << 4) - SHADOW_CAVE_GROW;
            sealedBox[3] = ((seen.maxReachedX() + 1) << 4) + SHADOW_CAVE_GROW;
            sealedBox[4] = ((seen.maxReachedY() + 1) << 4) + SHADOW_CAVE_GROW;
            sealedBox[5] = ((seen.maxReachedZ() + 1) << 4) + SHADOW_CAVE_GROW;
        }
        if (!sealed) return null;
        if (meshes.size() != sealedMeshes) {
            // Meshes have come or gone since: one outside the box searched is drawn though the search knows nothing of it.
            for (long key : meshes.keySet()) if (!searched(key)) return null;
            sealedMeshes = meshes.size();
        }
        return sealedBox;
    }

    /** Meshes in the frustum that cave culling left out of the last view. */
    public int caveCulledCount() { return caveCulled; }

    /** Meshes the last shadow map pass drew. */
    public int shadowDrawnCount() { return shadowDrawn; }

    /** {@code -Dearthplatform.cubes.shadowCull=false} culls the shadow map by its own box only, as before. */
    static final boolean SHADOW_CULL = !"false".equals(System.getProperty("earthplatform.cubes.shadowCull"));
    private int shadowDrawn;

    private void see(Mesh mesh, Frustum frustum, Vec3 position, @org.jetbrains.annotations.Nullable CubeCaves.Reached seen) {
        if (!frustum.isVisible(mesh.box)) return;
        if (seen != null && !seen.contains(mesh.key)) {
            if (searched(mesh.key)) { caveCulled++; return; }
            // Meshed since the search, outside the box it covered: the search knows nothing of it, so it is drawn,
            // and the next frame searches again with it inside.
            visibilityVersion++;
        }
        double dx = mesh.x + 8 - position.x, dy = mesh.y + 8 - position.y, dz = mesh.z + 8 - position.z;
        mesh.distance = dx * dx + dy * dy + dz * dz;
        visible.add(mesh);
    }

    /** For a flawless frame: uploads every finished mesh and starts more; returns how many are still being meshed. */
    int settle(Vec3 camera, float yaw) {
        if (world != null) world.drainLocalPipe();
        upload(true);
        schedule(camera, yaw);
        return building.size();
    }

    /** Draw calls near cubes took in the last whole frame, the shadow map's among them. */
    public int drawCallCount() { return lastDrawCalls; }

    /** Buffers the meshes share by region, and the megabytes of GPU memory those take; 0 when every cube has its own. */
    public int regionBufferCount() { return regions.bufferCount(); }
    public int regionBufferMegabytes() { return (int) (regions.bytes() >> 20); }
    public int regionUsedMegabytes() { return (int) (regions.usedBytes() >> 20); }

    public void beginFrame() {
        if (world != null) world.drainLocalPipe();
        lastDrawCalls = drawCalls;
        drawCalls = 0;
        frame++;
        long now = System.nanoTime();
        long last = Math.min(now - frameStart, 1_000_000_000L);
        paceNanos = CubeWorkBudget.pace(last, frameNanos);
        frameNanos = last;
        frameStart = now;
    }

    public void drawOpaque(Camera camera, Frustum frustum, Matrix4f modelView, Matrix4f projection) {
        opaquePass = LevelPasses.current();
        prepare(camera, frustum);
        long start = System.nanoTime();
        Vec3 position = camera.getPosition();
        boolean occlude = CubeOcclusion.ON && LevelPasses.inFrame() == 0 && !visible.isEmpty() && occlusion.ready();
        if (occlude) split(position);
        drawOpaqueLayers(occlude ? first : visible, position, modelView, projection);
        if (occlude && !(rest.isEmpty() && recheck.isEmpty())) {
            // Phase two: each other cube's box against the depth phase one left, then its layers on condition of it.
            CubeOcclusion.State state = occlusion.begin(modelView, projection);
            try {
                for (Mesh mesh : rest) ask(mesh, position);
                for (Mesh mesh : recheck) ask(mesh, position);
            } finally {
                state.end();
            }
            int pass = LevelPasses.current();
            for (Mesh mesh : rest) mesh.conditionalPass = pass;
            drawOpaqueLayers(rest, position, modelView, projection);
        }
        Timings.CUBE_DRAW.since(start);
    }

    private void drawOpaqueLayers(List<Mesh> meshes, Vec3 position, Matrix4f modelView, Matrix4f projection) {
        for (int i = 0; i < CubeMesher.LAYERS.size(); i++) {
            RenderType type = CubeMesher.LAYERS.get(i);
            if (type == RenderType.translucent() || type == RenderType.tripwire()) continue;
            draw(i, meshes, position, modelView, projection, false, true);
        }
    }

    /**
     * Splits the meshes in view for occlusion culling (see {@link CubeOcclusion}): those whose box was seen when last
     * tested, never tested, or that the camera is in or right beside are drawn first, a share of them tested again;
     * the rest are tested and drawn on condition.
     */
    private void split(Vec3 position) {
        first.clear();
        rest.clear();
        recheck.clear();
        for (Mesh mesh : visible) {
            if (mesh.asked && CubeOcclusion.answered(mesh.query)) {
                mesh.seen = CubeOcclusion.seen(mesh.query);
                mesh.asked = false;
            }
            // Within two blocks of the grown box its faces may be clipped by the near plane: never tested.
            double near = CubeOcclusion.GROW + 2;
            boolean beside = position.x > mesh.x - near && position.x < mesh.x + 16 + near && position.y > mesh.y - near
                    && position.y < mesh.y + 16 + near && position.z > mesh.z - near && position.z < mesh.z + 16 + near;
            if (beside) { mesh.seen = true; first.add(mesh); continue; }
            if (mesh.seen) {
                first.add(mesh);
                if (!mesh.asked && Math.floorMod((int) (mesh.key ^ mesh.key >>> 32) + frame, CubeOcclusion.RECHECK_EVERY) == 0) recheck.add(mesh);
            } else {
                rest.add(mesh);
            }
        }
        occlusionTested = rest.size();
    }

    private void ask(Mesh mesh, Vec3 position) {
        if (mesh.query == 0) mesh.query = CubeOcclusion.newQuery();
        occlusion.test(mesh.query, (float) (mesh.x - position.x), (float) (mesh.y - position.y), (float) (mesh.z - position.z),
                (float) (mesh.x + 16 - position.x), (float) (mesh.y + 16 - position.y), (float) (mesh.z + 16 - position.z));
        mesh.asked = true;
    }

    /** Meshes in view that the last occlusion test drew only on condition of their box. */
    public int occlusionTestedCount() { return occlusionTested; }

    public void drawTranslucent(Camera camera, Frustum frustum, Matrix4f modelView, Matrix4f projection) {
        // Called at two stages so it draws whichever comes; once per pass, not once per frame, or a
        // second eye got no water or glass.
        if (translucentPass == LevelPasses.current()) return;
        translucentPass = LevelPasses.current();
        prepare(camera, frustum);
        draw(CubeMesher.LAYERS.indexOf(RenderType.translucent()), visible, camera.getPosition(), modelView, projection, true, true);
        draw(CubeMesher.LAYERS.indexOf(RenderType.tripwire()), visible, camera.getPosition(), modelView, projection, true, true);
    }

    /** Whether the opaque layers are drawn in this pass of the level already. */
    public boolean drewOpaqueThisPass() { return opaquePass == LevelPasses.current(); }

    /**
     * Draws the opaque layers of every mesh inside a shader pack's shadow map into it, so near
     * terrain casts shadows; not limited to the view, since what lies outside it still shades what
     * is in it.
     */
    public void drawShadow(Camera camera, Matrix4f modelView, Matrix4f projection) {
        upload();
        Vec3 position = camera.getPosition();
        // Iris's own shadow frustum, as its own sections are culled by: past drawing only what lies in the map, it
        // leaves out what can cast no shadow into the view, where the pack allows (see ShaderBlocks#shadowFrustum).
        Frustum iris = SHADOW_CULL ? ShaderBlocks.shadowFrustum() : null;
        Frustum shadow = iris;
        if (shadow == null) {
            shadow = new Frustum(modelView, projection);
            shadow.prepare(position.x, position.y, position.z);
        }
        // In a sealed cave only what casts a shadow into the cave matters (see #sealedCave); where the pack lets Iris cull.
        double[] cave = iris != null && ShaderBlocks.shadowCulls(iris) ? sealedCave(position) : null;
        // Shadows fall away from the light, which looks down its own -z.
        org.joml.Vector3f fall = cave == null ? null : new Matrix4f(modelView).invert().transformDirection(new org.joml.Vector3f(0.0F, 0.0F, -1.0F));
        List<Mesh> all = shadowVisible;
        all.clear();
        for (Mesh mesh : meshes.values()) {
            if (!shadow.isVisible(mesh.box)) continue;
            if (cave != null && !CubeCaves.shadowReaches(mesh.x, mesh.y, mesh.z, mesh.x + 16, mesh.y + 16, mesh.z + 16, fall.x, fall.y, fall.z, cave)) continue;
            all.add(mesh);
        }
        for (Mesh mesh : retiring.values()) if (shadow.isVisible(mesh.box)) all.add(mesh);
        shadowDrawn = all.size();
        for (int i = 0; i < CubeMesher.LAYERS.size(); i++) {
            RenderType type = CubeMesher.LAYERS.get(i);
            if (type == RenderType.translucent() || type == RenderType.tripwire()) continue;
            draw(i, all, camera.getPosition(), modelView, projection, false, false);
        }
        all.clear();
    }

    /** {@code conditions}: meshes occlusion culling tested this pass draw only where their box was seen. */
    private void draw(int layer, List<Mesh> visible, Vec3 camera, Matrix4f modelView, Matrix4f projection, boolean backToFront, boolean conditions) {
        RenderType type = CubeMesher.LAYERS.get(layer);
        boolean any = false;
        for (Mesh mesh : visible) if (mesh.has(layer)) { any = true; break; }
        if (!any) return;
        type.setupRenderState();
        ShaderInstance shader = RenderSystem.getShader();
        shader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, projection, Minecraft.getInstance().getWindow());
        if (type == RenderType.translucent()) SableWaterOcclusion.setup(shader); // no sea inside a sealed ship's hull
        shader.apply();
        int dryHulls = type == RenderType.translucent() ? SableWaterOcclusion.bind(shader) : -1; // Deep Seas' instead, under Sodium
        Uniform offset = shader.CHUNK_OFFSET;
        int pass = LevelPasses.current();
        try {
            // Meshes that share buffers by region: a call a buffer, or a run of cubes where the order matters.
            if (CubeRegions.ON) regions.begin(offset, camera, backToFront);
            for (int n = 0; n < visible.size(); n++) {
                Mesh mesh = visible.get(backToFront ? visible.size() - 1 - n : n);
                CubeRegions.Slice slice = mesh.slices[layer];
                if (slice != null) {
                    if (conditions && mesh.conditionalPass == pass && mesh.query != 0) regions.drawOnCondition(slice, mesh.query);
                    else regions.draw(slice);
                    continue;
                }
                CubeBuffer buffer = mesh.buffers[layer];
                if (buffer == null) continue;
                drawCalls++;
                if (offset != null) {
                    offset.set((float) (mesh.x - camera.x), (float) (mesh.y - camera.y), (float) (mesh.z - camera.z));
                    offset.upload();
                }
                boolean conditional = conditions && mesh.conditionalPass == pass && mesh.query != 0;
                if (conditional) CubeOcclusion.beginConditional(mesh.query);
                buffer.draw();
                if (conditional) CubeOcclusion.endConditional();
            }
            if (CubeRegions.ON) {
                regions.end();
                drawCalls += regions.takeCalls();
            }
            if (offset != null) offset.set(0.0F, 0.0F, 0.0F);
        } finally {
            SableWaterOcclusion.release(shader, dryHulls); // however the draw ends
        }
        shader.clear();
        CubeBuffer.unbind();
        type.clearRenderState();
    }

    /** Block entities with their own renderers (chests, signs, beds...) near the camera. */
    public void drawBlockEntities(Camera camera, Frustum frustum, PoseStack pose, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        BlockEntityRenderDispatcher dispatcher = minecraft.getBlockEntityRenderDispatcher();
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        Vec3 position = camera.getPosition();
        boolean any = false;
        CubeCaves.Reached caves = caveSeen;
        FlywheelCompat.sync(world.client(), world.cubesWithBlockEntities());
        FrustumIntersection frustumTest = null;
        double camX = 0, camY = 0, camZ = 0;
        if (frustum.getClass() == Frustum.class && frustum instanceof FrustumAccess access) {
            frustumTest = access.earthplatform$intersection();
            camX = access.earthplatform$camX();
            camY = access.earthplatform$camY();
            camZ = access.earthplatform$camZ();
        }
        for (Cube cube : world.cubesWithBlockEntities()) {
            if (cube.blockEntities().isEmpty()) continue;
            // In a cube behind rock, as its terrain is, unless the renderer reaches out of it (a beacon's beam).
            boolean hidden = caves != null && !caves.contains(cube.key);
            for (BlockEntity entity : cube.blockEntities().values()) {
                var renderer = dispatcher.getRenderer(entity);
                if (renderer == null || FlywheelCompat.replacesRenderer(entity)) continue;
                boolean offScreen = renderer.shouldRenderOffScreen(entity);
                if (hidden && !offScreen) continue;
                BlockPos pos = entity.getBlockPos();
                if (!offScreen) {
                    boolean inView = frustumTest != null
                            ? frustumTest.testAab(
                                    (float) (pos.getX() - 1.0 - camX), (float) (pos.getY() - 1.0 - camY), (float) (pos.getZ() - 1.0 - camZ),
                                    (float) (pos.getX() + 2.0 - camX), (float) (pos.getY() + 2.0 - camY), (float) (pos.getZ() + 2.0 - camZ))
                            : frustum.isVisible(new AABB(pos).inflate(1.0));
                    if (!inView) continue;
                }
                pose.pushPose();
                pose.translate(pos.getX() - position.x, pos.getY() - position.y, pos.getZ() - position.z);
                dispatcher.render(entity, partialTick, pose, buffers);
                pose.popPose();
                any = true;
            }
        }
        if (any) buffers.endBatch();
    }

    void close() {
        closed = true;
        snapshots.clear();
        staleDropped.clear();
        occlusion.close();
        built.close();
        regions.close();
        for (Mesh mesh : meshes.values()) mesh.close(regions);
        meshes.clear();
        for (Mesh mesh : retiring.values()) mesh.close(regions);
        retiring.clear();
        retireBy.clear();
        // Only as the level closes, when Flywheel's manager for it goes too (FlywheelCompat.levelClosed): nothing to relight.
        light.clear();
        late.clear();
        relight.clear();
        visibility.clear();
        reached = null;
        caveSeen = null;
        sealedGeneration = -1;
        visibilityNarrowPending = false;
        cachedDirtyCount = cachedDirtyCursor = 0;
        shadowVisible.clear();
        compiled.clear();
        compiledVersion++;
        dirty.clear();
        meshFailures.clear();
        meshRetryAt.clear();
    }
}
