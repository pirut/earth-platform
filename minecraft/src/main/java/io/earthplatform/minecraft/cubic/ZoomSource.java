package io.earthplatform.minecraft.cubic;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.zoom.ZoomAntiXray;
import io.earthplatform.minecraft.cubic.zoom.ZoomReducedHalo;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomTiles;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Produces read-only block snapshots of one zoom patch tile without touching the server world's loaded cubes or disk:
 * takes a read-only voxel copy of what {@link ServerCubeWorld} already holds live (sliced under a server-thread time
 * budget, never sharing a mutable {@link PalettedContainer} resize handler with live cubes), reads any saved cube from
 * {@link CubeStorage}, or calls {@link CubeGenerator#generate} directly without adopting the cube into the world (no
 * dirty mark, no save, no POI, no block entities, no population, no entities).
 *
 * <p>On the worker, {@link ZoomAntiXray} filters the 3x3 box and each served/halo cube is then materialized into a
 * fresh, independently owned {@link PalettedContainer} populated exclusively with post-filter voxels so hidden ore IDs
 * never appear in serialized palettes. Outside-served-range vertical halos ({@code maxY + 1} and {@code minY - 1}) are
 * reduced losslessly via {@link ZoomReducedHalo} to 4-bit opacity + 4-bit block light only.
 */
final class ZoomSource {
    private static final AtomicInteger THREAD = new AtomicInteger();
    /** Snapshot workers share the per-player and per-world admission caps. Reserve processors for gameplay. */
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(
            Math.clamp(Integer.getInteger("earthplatform.zoom.sourceWorkers",
                    Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 8)), 1, 16),
            task -> {
                Thread thread = new Thread(task, "Earth zoom worker-" + THREAD.incrementAndGet());
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                return thread;
            });

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();

    private ZoomSource() {}

    /** Walks the full cause chain with a cycle guard to detect wrapped {@link MissingTerrainException}. */
    static boolean isMissingTerrain(@Nullable Throwable failure) {
        if (failure == null) return false;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cur = failure; cur != null && seen.add(cur); cur = cur.getCause()) {
            if (cur instanceof MissingTerrainException) return true;
        }
        return false;
    }

    /** Snapshot outcome paired with the authoritative tile revision captured on the server thread. */
    record SnapshotResult(ZoomTileData data, long revision) {}

    /**
     * Server-thread incremental live-copy task. Returns {@code true} when finished (or cancelled/superseded) and
     * {@code false} when yielding because {@code hasBudget} became false and more sections remain for a later tick.
     */
    @FunctionalInterface
    interface LiveCopyTask {
        boolean step(BooleanSupplier hasBudget);
    }

    /**
     * Immutable read-only capture of a 16x16x16 cube's block states with zero shared references to any live
     * {@link PalettedContainer} or its resize handler.
     */
    private static final class BlockSlice {
        @Nullable BlockState uniform;
        @Nullable BlockState[] blocks;

        BlockSlice(BlockState uniform) { this.uniform = uniform; }
        BlockSlice(BlockState[] blocks) { this.blocks = blocks; }

        BlockState get(int x, int y, int z) {
            return blocks == null ? (uniform == null ? AIR : uniform) : blocks[(y << 8) | (z << 4) | x];
        }

        void set(int x, int y, int z, BlockState value) {
            if (blocks == null) {
                BlockState fill = uniform == null ? AIR : uniform;
                if (fill.equals(value)) return;
                blocks = new BlockState[4096];
                java.util.Arrays.fill(blocks, fill);
                uniform = null;
            }
            blocks[(y << 8) | (z << 4) | x] = value;
        }

        static BlockSlice capture(PalettedContainer<BlockState> container) {
            BlockState first = container.get(0, 0, 0);
            if (!container.maybeHas(s -> s != first)) return new BlockSlice(first);
            BlockState[] copy = new BlockState[4096];
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                copy[(y << 8) | (z << 4) | x] = container.get(x, y, z);
            }
            return new BlockSlice(copy);
        }

        /** Materializes a fresh, independently owned container containing ONLY the current (post-filter) states. */
        PalettedContainer<BlockState> toFreshContainer() {
            if (blocks == null) {
                BlockState only = uniform == null ? AIR : uniform;
                return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, only, PalettedContainer.Strategy.SECTION_STATES);
            }
            BlockState first = blocks[0];
            boolean allSame = true;
            for (int i = 1; i < 4096; i++) {
                if (blocks[i] != first) { allSame = false; break; }
            }
            if (allSame) {
                return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, first, PalettedContainer.Strategy.SECTION_STATES);
            }
            PalettedContainer<BlockState> fresh = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                BlockState state = blocks[(y << 8) | (z << 4) | x];
                if (state != AIR) fresh.getAndSetUnchecked(x, y, z, state);
            }
            return fresh;
        }

        byte[] encodeReducedHalo() {
            return blocks == null ? ZoomReducedHalo.encodeUniform(uniform) : ZoomReducedHalo.encodeStates(blocks);
        }
    }

    /** Everything a tile snapshot asks of its world. */
    interface World {
        /** Lowest sky-blocking block Y of the generated column (water counts). */
        int lowestTop(int cx, int cz);
        /** Highest sky-blocking block Y of the generated column (water counts). */
        int highestTop(int cx, int cz);
        /** Every saved cube key in columns {@code [minX, maxX] x [minZ, maxZ]}. */
        LongList savedIn(int minX, int maxX, int minZ, int maxZ) throws IOException;
        /** Every live edited cube key in columns {@code [minX, maxX] x [minZ, maxZ]} (server thread). */
        default LongList liveEditedIn(int minX, int maxX, int minZ, int maxZ) { return LongArrayList.of(); }
        /** Raw saved tag for {@code key}, or null if none is saved. */
        @Nullable CompoundTag read(long key) throws IOException;
        /** Decodes a saved tag's blocks and biomes into a fresh section (no block entities). */
        LevelChunkSection decode(CompoundTag tag);
        /** Generates a fresh section off-thread without adopting it into the world. */
        LevelChunkSection generate(int x, int y, int z);
        /**
         * Whether cube {@code (x, y, z)} is guaranteed pure air by the generator (strictly above terrain,
         * water, overhanging trees, and any structure reaching that column). Conservative {@code false} by default.
         */
        default boolean isPureGeneratedSky(int x, int y, int z) { return false; }
        /** The generator's sky-blocking top at block {@code (x, z)}. */
        int skyTop(int x, int z);
        @Nullable default int[] skyTops(int cx, int cz, BooleanSupplier cancelled) {
            int[] tops = new int[256];
            for (int z = 0; z < 16; z++) {
                if (cancelled.getAsBoolean()) return null;
                for (int x = 0; x < 16; x++) tops[z * 16 + x] = skyTop((cx << 4) + x, (cz << 4) + z);
            }
            return tops;
        }
        /** Biome at block {@code (x, y, z)}, or null when unknown. */
        @Nullable default Holder<Biome> biome(int x, int y, int z) { return null; }
        /** Any thread. Lock-free check whether any live cube is loaded in columns {@code [minX, maxX] x [minZ, maxZ]}. */
        default boolean hasLoadedIn(int minX, int maxX, int minZ, int maxZ) { return true; }
        /** Server thread only: the live cube if loaded, else null. */
        @Nullable Cube live(long key);
        /** Server thread only: the column's live sky tops if loaded, else null. */
        @Nullable int[] liveTops(int cx, int cz);
        /** Runs {@code task} on the server thread (used for default unbudgeted copies). */
        void onServerThread(Runnable task);
        /** Whether {@code failure} means the generator's remote data is not here yet (retry later). */
        default boolean missingData(Throwable failure) { return isMissingTerrain(failure); }
    }

    /**
     * Per-world pristine generator output shared by overlapping 3×3 halos, with lock-free per-key
     * single-flight deduplication so concurrent workers requesting the same halo cube or column never
     * generate it redundantly. Saved and live data are resolved before this fallback. Failed generation
     * is retried and the filter edits private copies.
     */
    static final class GeneratedTerrain {
        private final Cache<Long, LevelChunkSection> sections;
        private final Cache<Long, int[]> tops;
        private final ConcurrentHashMap<Long, CompletableFuture<LevelChunkSection>> inFlightSections = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Long, CompletableFuture<int[]>> inFlightTops = new ConcurrentHashMap<>();

        GeneratedTerrain(int cubes) {
            sections = CacheBuilder.newBuilder().maximumSize(cubes).build();
            tops = CacheBuilder.newBuilder().maximumSize(cubes).build();
        }

        LevelChunkSection section(long key, Supplier<LevelChunkSection> generate) {
            LevelChunkSection found = sections.getIfPresent(key);
            if (found != null) return found;
            CompletableFuture<LevelChunkSection> fresh = new CompletableFuture<>();
            CompletableFuture<LevelChunkSection> existing = inFlightSections.putIfAbsent(key, fresh);
            if (existing == null) {
                try {
                    LevelChunkSection made = generate.get();
                    sections.put(key, made);
                    fresh.complete(made);
                    return made;
                } catch (Throwable failure) {
                    fresh.completeExceptionally(failure);
                    throw failure;
                } finally {
                    inFlightSections.remove(key, fresh);
                }
            }
            return joinUnchecked(existing);
        }

        @Nullable int[] skyTops(long column, Supplier<int[]> generate) {
            while (true) {
                int[] pristine = tops.getIfPresent(column);
                if (pristine != null) return pristine.clone(); // fold raises the copy to include this snapshot's edits
                CompletableFuture<int[]> fresh = new CompletableFuture<>();
                CompletableFuture<int[]> existing = inFlightTops.putIfAbsent(column, fresh);
                if (existing == null) {
                    try {
                        pristine = generate.get();
                        if (pristine != null) tops.put(column, pristine); // A cancelled skyline must never enter the cache.
                        fresh.complete(pristine);
                        return pristine == null ? null : pristine.clone();
                    } catch (Throwable failure) {
                        fresh.completeExceptionally(failure);
                        throw failure;
                    } finally {
                        inFlightTops.remove(column, fresh);
                    }
                }
                int[] joined = joinUnchecked(existing);
                if (joined != null) return joined.clone();
                // Peer cancelled before finishing this column; retry for this caller.
            }
        }

        private static <T> T joinUnchecked(CompletableFuture<T> future) {
            try {
                return future.join();
            } catch (CompletionException wrapped) {
                Throwable cause = wrapped.getCause();
                if (cause instanceof RuntimeException re) throw re;
                if (cause instanceof Error err) throw err;
                throw wrapped;
            }
        }
    }

    private static boolean hasMatchingSkyBatch(CubeGenerator generator) {
        try {
            Class<?> type = generator.getClass();
            Class<?> single = type.getMethod("skyTopY", int.class, int.class).getDeclaringClass();
            // A generator overriding only the scalar method must keep its custom result.
            // An explicit matching batch override can serve the whole column at once.
            return single == CubeGenerator.class
                    || single == type.getMethod("skyTopsColumn", int.class, int.class).getDeclaringClass();
        } catch (NoSuchMethodException unexpected) {
            return false;
        }
    }

    /** Adapts a live {@link ServerCubeWorld} to {@link World}. */
    static World of(ServerCubeWorld world) {
        CubeGenerator generator = world.generator();
        @Nullable SurfaceGenerator surfaceGen = generator instanceof SurfaceGenerator sg ? sg : null;
        boolean batchSkyTops = surfaceGen != null && hasMatchingSkyBatch(generator);
        GeneratedTerrain terrain = new GeneratedTerrain(Math.clamp(Integer.getInteger("earthplatform.zoom.generatedCache", 4096), 0, 16384));
        return new World() {
            @Override public int lowestTop(int cx, int cz) { return generator.lowestSurface(cx, cz); }
            @Override public int highestTop(int cx, int cz) { return generator.highestSurface(cx, cz); }
            @Override public LongList savedIn(int minX, int maxX, int minZ, int maxZ) throws IOException { return world.storage().savedIn(minX, maxX, minZ, maxZ); }
            @Override public LongList liveEditedIn(int minX, int maxX, int minZ, int maxZ) { return world.liveEditedIn(minX, maxX, minZ, maxZ); }
            @Override @Nullable public CompoundTag read(long key) throws IOException { return world.storage().read(key); }
            @Override public LevelChunkSection decode(CompoundTag tag) { return world.codec().read(tag).section(); }
            @Override public LevelChunkSection generate(int x, int y, int z) {
                return terrain.section(CubeKey.pack(x, y, z), () -> surfaceGen != null
                        ? surfaceGen.generateZoom(x, y, z)
                        : generator.generate(x, y, z));
            }
            @Override public boolean isPureGeneratedSky(int x, int y, int z) {
                return surfaceGen != null && surfaceGen.isPureSky(x, y, z);
            }
            @Override @Nullable public int[] skyTops(int cx, int cz, BooleanSupplier cancelled) {
                if (cancelled.getAsBoolean()) return null;
                if (batchSkyTops) {
                    return terrain.skyTops(CubeKey.column(cx, cz), () -> cancelled.getAsBoolean() ? null : surfaceGen.skyTopsColumn(cx, cz));
                }
                return terrain.skyTops(CubeKey.column(cx, cz), () -> World.super.skyTops(cx, cz, cancelled));
            }
            @Override public int skyTop(int x, int z) { return generator.skyTopY(x, z); }
            @Override @Nullable public Holder<Biome> biome(int x, int y, int z) { return generator.biome(x, y, z); }
            @Override public boolean hasLoadedIn(int minX, int maxX, int minZ, int maxZ) { return world.hasLoadedIn(minX, maxX, minZ, maxZ); }
            @Override @Nullable public Cube live(long key) { return world.cubes.get(key); }
            @Override @Nullable public int[] liveTops(int cx, int cz) { return world.columnTops(cx, cz); }
            @Override public void onServerThread(Runnable task) { world.serverLevel().getServer().execute(task); }
            @Override public boolean missingData(Throwable failure) { return isMissingTerrain(failure); }
        };
    }

    /** Runs the snapshot of column {@code (cx, cz)} off-thread with a short hop onto the server thread only if live cubes are loaded. */
    static CompletableFuture<ZoomTileData> tile(World world, int cx, int cz, int cap) {
        return tile(world, cx, cz, cap, Integer.MIN_VALUE);
    }

    /** Runs the snapshot of column {@code (cx, cz)} clamping extreme cliffs around {@code focusCy} instead of returning TALL. */
    static CompletableFuture<ZoomTileData> tile(World world, int cx, int cz, int cap, int focusCy) {
        return tile(world, cx, cz, cap, focusCy, 1L, () -> false, () -> 1L, task -> world.onServerThread(() -> {
            while (!task.step(() -> true)) { /* unbudgeted test/fallback drain */ }
        })).thenApply(SnapshotResult::data);
    }

    /**
     * Cancellable, revision-aware snapshot with a caller-supplied server-thread sliced copy scheduler (so
     * {@link ZoomServer} can pace live copies under a strict per-tick time budget).
     */
    static CompletableFuture<SnapshotResult> tile(World world, int cx, int cz, int cap, long startRevision,
                                                  BooleanSupplier cancelled, LongSupplier revisionOnServer,
                                                  Consumer<LiveCopyTask> copyScheduler) {
        return tile(world, cx, cz, cap, Integer.MIN_VALUE, startRevision, cancelled, revisionOnServer, copyScheduler);
    }

    /**
     * Cancellable, revision-aware snapshot with {@code focusCy} cliff clamping and zero-hop worker fast path when
     * {@link World#hasLoadedIn} reports no live cubes in the 3x3 column neighbourhood.
     */
    @SuppressWarnings("unchecked")
    static CompletableFuture<SnapshotResult> tile(World world, int cx, int cz, int cap, int focusCy, long startRevision,
                                                  BooleanSupplier cancelled, LongSupplier revisionOnServer,
                                                  Consumer<LiveCopyTask> copyScheduler) {
        long start = System.nanoTime();
        CompletableFuture<SnapshotResult> out = new CompletableFuture<>();
        WORKERS.execute(() -> {
            if (cancelled.getAsBoolean()) { out.complete(cancelled(cx, cz, start)); return; }
            try {
                Range found = range(world, cx, cz, cap, cancelled);
                if (found == null || cancelled.getAsBoolean()) { out.complete(cancelled(cx, cz, start)); return; }
                int resolvedFocusCy = focusCy != Integer.MIN_VALUE ? focusCy : found.defaultFocusCy();
                if (!world.hasLoadedIn(cx - 1, cx + 1, cz - 1, cz + 1)) {
                    // Fast path: 0 live cubes loaded in 3x3 neighbourhood — skip the server-thread hop completely!
                    int[] r = found.base();
                    LongList savedHigh = found.savedHigh();
                    for (int i = 0; i < savedHigh.size(); i++) {
                        int y = CubeKey.y(savedHigh.getLong(i));
                        if (y > r[1]) r = ZoomTiles.raise(r, y);
                    }
                    boolean clampedTop = false, clampedBottom = false;
                    if (ZoomTiles.tooTall(r, cap)) {
                        int origMin = r[0], origMax = r[1];
                        r = ZoomTiles.clamp(r, resolvedFocusCy, cap);
                        clampedBottom = r[0] > origMin;
                        clampedTop = r[1] < origMax;
                    }
                    int height = r[1] - r[0] + 1;
                    int totalCubes = height * 9;
                    Live emptyLive = new Live(r, new BlockSlice[totalCubes], new PalettedContainerRO[totalCubes],
                            new int[9][], null, new boolean[9], null, startRevision, clampedTop, clampedBottom);
                    out.complete(new SnapshotResult(finish(world, cx, cz, emptyLive, start, cancelled), startRevision));
                    return;
                }
                LiveCopyJob copyJob = new LiveCopyJob(world, cx, cz, found.base(), found.savedHigh(), cap, resolvedFocusCy,
                        start, cancelled, revisionOnServer, out);
                copyScheduler.accept(copyJob::step);
            } catch (Throwable failure) {
                out.complete(new SnapshotResult(failed(world, cx, cz, failure, start), startRevision));
            }
        });
        return out;
    }

    /** Backward-compatible overload accepting a {@code Consumer<Runnable>} scheduler (used by unit tests). */
    static CompletableFuture<SnapshotResult> tile(World world, int cx, int cz, int cap,
                                                  BooleanSupplier cancelled, LongSupplier revisionOnServer,
                                                  Consumer<Runnable> copyScheduler) {
        return tile(world, cx, cz, cap, Integer.MIN_VALUE, Math.max(1L, revisionOnServer.getAsLong()), cancelled, revisionOnServer,
                task -> copyScheduler.accept(() -> { while (!task.step(() -> true)) {} }));
    }

    private static SnapshotResult cancelled(int cx, int cz, long start) {
        return new SnapshotResult(ZoomTileData.empty(cx, cz, 0, -1, ZoomTileData.Status.FAILED, System.nanoTime() - start), 0L);
    }

    private static ZoomTileData failed(World world, int cx, int cz, Throwable failure, long start) {
        boolean pending = isMissingTerrain(failure) || world.missingData(failure);
        if (!pending) EarthPlatformMod.LOGGER.debug("Zoom patch tile {}, {} could not be had", cx, cz, failure);
        return ZoomTileData.empty(cx, cz, 0, -1, pending ? ZoomTileData.Status.PENDING : ZoomTileData.Status.FAILED, System.nanoTime() - start);
    }

    /** Whether a biome grows trees tall enough to need a second canopy cube when the cap allows. */
    static boolean tallCanopy(@Nullable Holder<Biome> biome) {
        return biome != null && (biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.IS_TAIGA));
    }

    /**
     * The generator's range for column {@code (cx, cz)} itself (not the 3x3 union), raised for tall-tree biomes within
     * cap, plus the saved edited non-air cubes above it in column {@code (cx, cz)}. Those only raise the range on the
     * server thread (or worker fast path when unloaded), and only when not loaded: a loaded cube's live contents win
     * over its stale save.
     */
    private record Range(int[] base, LongList savedHigh, int defaultFocusCy) {}

    /** Worker. Column {@code (cx, cz)}'s own {@link Range}; null only when cancelled. */
    @Nullable private static Range range(World world, int cx, int cz, int cap, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) return null;
        int colLow = world.lowestTop(cx, cz), colHigh = world.highestTop(cx, cz);
        boolean tallTrees = tallCanopy(world.biome((cx << 4) + 8, colHigh, (cz << 4) + 8));
        int[] range = ZoomTiles.range(colLow, colHigh);
        if (tallTrees) {
            int[] taller = ZoomTiles.raise(range, range[1] + 1);
            if (!ZoomTiles.tooTall(taller, cap)) range = taller;
        }
        LongList saved = world.savedIn(cx, cx, cz, cz);
        LongArrayList savedHigh = new LongArrayList();
        for (int i = 0; i < saved.size(); i++) {
            if (cancelled.getAsBoolean()) return null;
            long key = saved.getLong(i);
            if (CubeKey.y(key) <= range[1]) continue;
            CompoundTag tag = world.read(key);
            if (tag == null || tag.getBoolean(CubeCodec.UNTOUCHED)) continue;
            LevelChunkSection decoded;
            try { decoded = world.decode(tag); }
            catch (RuntimeException unreadable) { continue; }
            if (decoded.hasOnlyAir()) continue;
            savedHigh.add(key);
        }
        return new Range(range, savedHigh, colHigh >> 4);
    }

    /** What the server thread (or worker fast path) captured: immutable voxel slices, fresh biome copies, optional halos, tops, revision, and clamp flags. */
    private record Live(int[] range, BlockSlice[] states, PalettedContainerRO<Holder<Biome>>[] biomes,
                        int[][] tops, @Nullable BlockSlice[] rawTopHalo, boolean[] topLoaded,
                        @Nullable BlockSlice[] rawBottomHalo, long revision,
                        boolean clampedTop, boolean clampedBottom) {}

    /**
     * Stateful, incremental server-thread live copy job. Copies one cube/column per budget check so even a fully-loaded
     * 108-cube tile never exceeds the server thread's per-tick copy budget.
     */
    private static final class LiveCopyJob {
        final World world;
        final int cx, cz, cap, focusCy;
        final long start;
        final BooleanSupplier cancelled;
        final LongSupplier revisionOnServer;
        final CompletableFuture<SnapshotResult> out;

        int[] range;
        /** Saved edited non-air cubes above the generator range (see {@link Range}); then live cubes that may raise it. */
        final LongList savedHigh;
        LongList liveCandidates;
        int heightCursor;
        boolean heightsDone;
        /** Per 3x3 column: whether the cube at {@code maxY + 1} was loaded (even if empty) when copied. */
        final boolean[] topLoaded = new boolean[9];
        boolean initialized;
        boolean clampedTop;
        boolean clampedBottom;
        long capturedRevision;
        int totalCubes;
        int cubeCursor;
        int haloCursor;
        BlockSlice[] states;
        PalettedContainerRO<Holder<Biome>>[] biomes;
        int[][] tops;
        @Nullable BlockSlice[] rawTop;
        @Nullable BlockSlice[] rawBottom;

        LiveCopyJob(World world, int cx, int cz, int[] range, LongList savedHigh, int cap, int focusCy, long start,
                    BooleanSupplier cancelled, LongSupplier revisionOnServer,
                    CompletableFuture<SnapshotResult> out) {
            this.world = world;
            this.cx = cx;
            this.cz = cz;
            this.range = range;
            this.savedHigh = savedHigh;
            this.cap = cap;
            this.focusCy = focusCy;
            this.start = start;
            this.cancelled = cancelled;
            this.revisionOnServer = revisionOnServer;
            this.out = out;
        }

        @SuppressWarnings("unchecked")
        boolean step(BooleanSupplier hasBudget) {
            if (cancelled.getAsBoolean()) {
                out.complete(cancelled(cx, cz, start));
                return true;
            }
            try {
                if (!initialized) {
                    initialized = true;
                    capturedRevision = revisionOnServer.getAsLong();
                    // Every live edited cube in column (cx, cz), at any height; bounded fallback scan for Worlds without an index.
                    LongList edited = world.liveEditedIn(cx, cx, cz, cz);
                    if (edited.isEmpty()) {
                        LongArrayList fallback = new LongArrayList();
                        for (int y = range[1] + 1; y <= range[0] + cap; y++) fallback.add(CubeKey.pack(cx, y, cz));
                        edited = fallback;
                    }
                    liveCandidates = edited;
                }

                // Abort immediately if an edit occurred on the server thread while we were slicing across ticks.
                if (revisionOnServer.getAsLong() != capturedRevision) {
                    out.complete(new SnapshotResult(
                            ZoomTileData.empty(cx, cz, range[0], range[1], ZoomTileData.Status.FAILED, System.nanoTime() - start),
                            capturedRevision));
                    return true;
                }

                int steps = 0;
                if (!heightsDone) {
                    // Sliced height scan under the same per-tick copy budget. A saved cube above the range counts only
                    // when it is not loaded; a loaded cube counts only when edited and not air (its live contents win).
                    int total = savedHigh.size() + liveCandidates.size();
                    while (heightCursor < total) {
                        if (steps > 0 && !hasBudget.getAsBoolean()) return false;
                        int i = heightCursor++;
                        steps++;
                        long key = i < savedHigh.size() ? savedHigh.getLong(i) : liveCandidates.getLong(i - savedHigh.size());
                        int y = CubeKey.y(key);
                        if (y <= range[1]) continue;
                        Cube cube = world.live(key);
                        boolean counts = cube == null ? i < savedHigh.size() : cube.edited && !cube.isEmpty();
                        if (counts) range = ZoomTiles.raise(range, y);
                    }
                    heightsDone = true;
                    if (ZoomTiles.tooTall(range, cap)) {
                        int origMin = range[0], origMax = range[1];
                        range = ZoomTiles.clamp(range, focusCy, cap);
                        clampedBottom = range[0] > origMin;
                        clampedTop = range[1] < origMax;
                    }
                    int height = range[1] - range[0] + 1;
                    totalCubes = height * 9;
                    states = new BlockSlice[totalCubes];
                    biomes = new PalettedContainerRO[totalCubes];
                    tops = new int[9][];
                }

                while (cubeCursor < totalCubes) {
                    if (steps > 0 && !hasBudget.getAsBoolean()) return false;
                    int idx = cubeCursor++;
                    int y = range[0] + (idx / 9);
                    int rem = idx % 9;
                    int dz = (rem / 3) - 1;
                    int dx = (rem % 3) - 1;
                    Cube cube = world.live(CubeKey.pack(cx + dx, y, cz + dz));
                    if (cube != null) {
                        states[idx] = BlockSlice.capture(cube.section.getStates());
                        biomes[idx] = copyBiomes(cube.section.getBiomes());
                        steps++;
                    }
                }

                int topY = range[1] + 1, bottomY = range[0] - 1;
                while (haloCursor < 9) {
                    if (steps > 0 && !hasBudget.getAsBoolean()) return false;
                    int c = haloCursor++;
                    int dz = (c / 3) - 1;
                    int dx = (c % 3) - 1;
                    Cube above = world.live(CubeKey.pack(cx + dx, topY, cz + dz));
                    topLoaded[c] = above != null;
                    if (above != null && !above.isEmpty()) {
                        if (rawTop == null) rawTop = new BlockSlice[9];
                        rawTop[c] = BlockSlice.capture(above.section.getStates());
                        steps++;
                    }
                    Cube below = world.live(CubeKey.pack(cx + dx, bottomY, cz + dz));
                    if (below != null) {
                        if (rawBottom == null) rawBottom = new BlockSlice[9];
                        rawBottom[c] = BlockSlice.capture(below.section.getStates());
                        steps++;
                    }
                    int[] known = world.liveTops(cx + dx, cz + dz);
                    tops[c] = known == null ? null : known.clone();
                }

                // Final consistency check before dispatching to worker.
                if (cancelled.getAsBoolean() || revisionOnServer.getAsLong() != capturedRevision) {
                    out.complete(cancelled(cx, cz, start));
                    return true;
                }

                Live live = new Live(range, states, biomes, tops, rawTop, topLoaded, rawBottom, capturedRevision, clampedTop, clampedBottom);
                WORKERS.execute(() -> {
                    if (cancelled.getAsBoolean()) { out.complete(cancelled(cx, cz, start)); return; }
                    try { out.complete(new SnapshotResult(finish(world, cx, cz, live, start, cancelled), live.revision)); }
                    catch (Throwable failure) { out.complete(new SnapshotResult(failed(world, cx, cz, failure, start), live.revision)); }
                });
                return true;
            } catch (Throwable failure) {
                out.complete(new SnapshotResult(failed(world, cx, cz, failure, start), capturedRevision));
                return true;
            }
        }
    }

    /** Worker. Reads or generates missing cubes, folds tops, runs anti-xray, materializes fresh containers, and reduces vertical halos. */
    @SuppressWarnings("unchecked")
    private static ZoomTileData finish(World world, int cx, int cz, Live live, long start, BooleanSupplier cancelled) throws IOException {
        int[] range = live.range;
        BlockSlice[] slices = live.states;
        PalettedContainerRO<Holder<Biome>>[] biomes = live.biomes;
        for (int y = range[0]; y <= range[1]; y++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (cancelled.getAsBoolean()) return ZoomTileData.empty(cx, cz, range[0], range[1], ZoomTileData.Status.FAILED, System.nanoTime() - start);
            int i = ZoomTileData.index(range[0], y, dx, dz);
            if (slices[i] != null) continue;
            int x = cx + dx, z = cz + dz;
            LevelChunkSection section = null;
            CompoundTag tag = world.read(CubeKey.pack(x, y, z));
            if (tag != null) {
                try { section = world.decode(tag); }
                catch (RuntimeException unreadable) { section = null; }
            }
            if (section == null) section = world.generate(x, y, z);
            slices[i] = BlockSlice.capture(section.getStates());
            // PalettedContainer.write acquires its thread detector even for read-only serialization.
            biomes[i] = copyBiomes(section.getBiomes());
        }
        int[][] tops = live.tops;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int c = (dz + 1) * 3 + (dx + 1);
            if (tops[c] != null) continue;
            if (cancelled.getAsBoolean()) return cancelled(cx, cz, start).data();
            int[] column = world.skyTops(cx + dx, cz + dz, cancelled);
            if (column == null) return cancelled(cx, cz, start).data();
            fold(column, slices, range, dx, dz);
            tops[c] = column;
        }
        BlockSlice[] roof = roof(world, cx, cz, range[1] + 1, live, cancelled);
        if (roof == null || cancelled.getAsBoolean()) return cancelled(cx, cz, start).data();
        int hidden = hide(slices, range, roof);

        // Materialize fresh, independently owned PalettedContainers populated ONLY with post-anti-xray states so hidden
        // ore IDs can never linger as unused entries in any serialized local palette.
        PalettedContainer<BlockState>[] states = new PalettedContainer[slices.length];
        for (int i = 0; i < slices.length; i++) {
            if (cancelled.getAsBoolean()) return cancelled(cx, cz, start).data();
            if (slices[i] != null) states[i] = slices[i].toFreshContainer();
        }

        // Lossless reduced outside-range vertical halos: 4-bit opacity + 4-bit block light only (never real block IDs).
        // Also populated when a sheer cliff is vertically clamped so lighting/occlusion across clamped edges stays seamless.
        byte[][] topHalo = null;
        if (live.rawTopHalo != null || live.clampedTop) {
            topHalo = new byte[9][];
            for (int c = 0; c < 9; c++) {
                if (live.rawTopHalo != null && live.rawTopHalo[c] != null) {
                    topHalo[c] = live.rawTopHalo[c].encodeReducedHalo();
                } else if (live.clampedTop && roof[c] != null) {
                    topHalo[c] = roof[c].encodeReducedHalo();
                } else {
                    topHalo[c] = ZoomReducedHalo.EMPTY;
                }
            }
        }
        byte[][] bottomHalo = null;
        if (live.rawBottomHalo != null || live.clampedBottom) {
            bottomHalo = new byte[9][];
            int bottomY = range[0] - 1;
            for (int c = 0; c < 9; c++) {
                if (live.rawBottomHalo != null && live.rawBottomHalo[c] != null) {
                    bottomHalo[c] = live.rawBottomHalo[c].encodeReducedHalo();
                } else if (live.clampedBottom) {
                    if (cancelled.getAsBoolean()) return cancelled(cx, cz, start).data();
                    bottomHalo[c] = floorHalo(world, cx + (c % 3) - 1, bottomY, cz + (c / 3) - 1);
                } else {
                    bottomHalo[c] = ZoomReducedHalo.UNIFORM_OPAQUE;
                }
            }
        }
        return new ZoomTileData(cx, cz, range[0], range[1], ZoomTileData.Status.READY, states, biomes, tops,
                System.nanoTime() - start, hidden, topHalo, bottomHalo);
    }

    /** Worker. Reduced halo for the cube at {@code bottomY = minY - 1} when a sheer cliff was clamped above solid ground. */
    private static byte[] floorHalo(World world, int x, int bottomY, int z) {
        try {
            CompoundTag tag = world.read(CubeKey.pack(x, bottomY, z));
            LevelChunkSection section = tag == null ? world.generate(x, bottomY, z) : world.decode(tag);
            return BlockSlice.capture(section.getStates()).encodeReducedHalo();
        } catch (IOException | RuntimeException unavailable) {
            return ZoomReducedHalo.UNIFORM_OPAQUE;
        }
    }

    /** Raises a column's generated tops to the highest sky-blocking block its snapshot cubes hold (saved builds). */
    private static void fold(int[] column, BlockSlice[] slices, int[] range, int dx, int dz) {
        for (int b = 0; b < 256; b++) {
            int bx = b & 15, bz = b >> 4;
            for (int y = range[1]; y >= range[0]; y--) {
                BlockSlice cube = slices[ZoomTileData.index(range[0], y, dx, dz)];
                if (cube == null) continue;
                int found = Integer.MIN_VALUE;
                for (int by = 15; by >= 0; by--) {
                    BlockState state = cube.get(bx, by, bz);
                    if (!state.isAir() && !state.propagatesSkylightDown(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) { found = (y << 4) + by; break; }
                }
                if (found != Integer.MIN_VALUE) {
                    if (found > column[b]) column[b] = found;
                    break;
                }
            }
        }
    }

    /**
     * Worker. The authoritative cube at {@code topY = maxY + 1} for each 3x3 column, live -> saved -> generated (the
     * same order as the served cubes): a loaded but empty cube is all air; a cube that can't be had (read or generation
     * failed, or pending) is null, which the anti-xray filter treats as occluding.
     */
    @Nullable private static BlockSlice[] roof(World world, int cx, int cz, int topY, Live live, BooleanSupplier cancelled) {
        BlockSlice[] roof = new BlockSlice[9];
        for (int c = 0; c < 9; c++) {
            if (cancelled.getAsBoolean()) return null;
            if (live.rawTopHalo != null && live.rawTopHalo[c] != null) { roof[c] = live.rawTopHalo[c]; continue; }
            if (live.topLoaded[c]) { roof[c] = new BlockSlice(AIR); continue; }
            int x = cx + (c % 3) - 1, z = cz + (c / 3) - 1;
            try {
                CompoundTag tag = world.read(CubeKey.pack(x, topY, z));
                if (tag == null) {
                    if (world.isPureGeneratedSky(x, topY, z)) {
                        roof[c] = new BlockSlice(AIR);
                        continue;
                    }
                    roof[c] = BlockSlice.capture(world.generate(x, topY, z).getStates());
                } else {
                    roof[c] = BlockSlice.capture(world.decode(tag).getStates());
                }
            } catch (IOException | RuntimeException unavailable) {
                roof[c] = null; // Unknown roof: occluding, so an ore under an unloaded overhang stays hidden.
            }
        }
        return roof;
    }

    /**
     * The anti-xray filter over the whole 3x3 box the tile serves, halo included. Above {@code maxY}, a voxel is open
     * only when the authoritative cube there ({@link #roof}) is known and its {@code y = 0} voxel does not occlude; an
     * unknown cube above counts as occluding. Generated surface estimates are never taken as proof of open sky.
     */
    private static int hide(BlockSlice[] slices, int[] range, BlockSlice[] roof) {
        int height = (range[1] - range[0] + 1) * 16;
        return ZoomAntiXray.filter(new ZoomAntiXray.Box<BlockState>() {
            @Override public int width() { return 48; }
            @Override public int height() { return height; }
            @Override public int depth() { return 48; }
            @Nullable @Override public BlockState get(int x, int y, int z) {
                BlockSlice cube = slices[ZoomTileData.index(range[0], range[0] + (y >> 4), (x >> 4) - 1, (z >> 4) - 1)];
                return cube == null ? null : cube.get(x & 15, y & 15, z & 15);
            }
            @Override public void set(int x, int y, int z, BlockState value) {
                BlockSlice cube = slices[ZoomTileData.index(range[0], range[0] + (y >> 4), (x >> 4) - 1, (z >> 4) - 1)];
                if (cube != null) cube.set(x & 15, y & 15, z & 15, value);
            }
        }, ZoomSource::occludes, state -> !state.isAir(), y -> (range[0] << 4) + y < 0 ? DEEPSLATE : STONE, (x, z) -> {
            BlockSlice above = roof[(z >> 4) * 3 + (x >> 4)];
            return above == null || occludes(above.get(x & 15, 0, z & 15));
        });
    }

    /** Copies a live section's biome container into an independently owned container (never sharing live resize callbacks). */
    private static PalettedContainerRO<Holder<Biome>> copyBiomes(PalettedContainerRO<Holder<Biome>> biomes) {
        PalettedContainer<Holder<Biome>> copy = biomes.recreate();
        for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) {
            copy.getAndSetUnchecked(x, y, z, biomes.get(x, y, z));
        }
        return copy;
    }

    /** Full-cube occlusion only: slabs, stairs, fences and fence gates leave blocks beside or under them visible. */
    static boolean occludes(BlockState state) { return state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO); }
}
