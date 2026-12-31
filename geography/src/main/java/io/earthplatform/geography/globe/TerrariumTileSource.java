package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;

/**
 * Global elevation from Terrarium-encoded Web Mercator PNG tiles, dataset id {@code terrarium-v1}.
 *
 * <p>The default source is the public AWS Open Data "Terrain Tiles" bucket (Mapzen/Tilezen composite of SRTM, GMTED,
 * ETOPO1, 3DEP, and other national surveys); no key or account is needed. Each pixel encodes
 * {@code (R*256 + G + B/256) - 32768} metres. Native resolution varies by region; resampling never creates survey detail.
 *
 * <p>Loads are single-flight per tile, bounded in concurrency and memory, and persisted atomically to an optional disk
 * cache so the same world regenerates from the same bytes offline. Callers block; this is meant for world-generation
 * worker threads, never a game tick thread. Missing or undecodable tiles throw {@link MissingTerrainException}.
 */
public final class TerrariumTileSource implements AutoCloseable, GlobalElevation.Tiles {
    public static final String DATASET_ID = "terrarium-v1";
    /** Refined cleaning & despiking mode; shares the raw {@value #DATASET_ID} PNG disk cache. */
    public static final String V2_ID = "terrarium-v2";
    public static final URI AWS_TERRAIN_TILES = URI.create("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/");
    public static final int TILE_SIZE = 256;
    public static final int MAX_ZOOM = 15;
    private static final int MAX_TILE_BYTES = 4 << 20;
    /** Finer tiles are checked against this zoom; the source's finest tiles carry broken pixel runs in places. */
    static final int REFERENCE_ZOOM = 11;
    /** Required attribution for the Terrain Tiles sources (https://github.com/tilezen/joerd/blob/master/docs/attribution.md). */
    public static final String ATTRIBUTION = """
        ArcticDEM terrain data DEM(s) were created from DigitalGlobe, Inc., imagery and funded under National Science Foundation awards 1043681, 1559691, and 1542736;
        Australia terrain data © Commonwealth of Australia (Geoscience Australia) 2017;
        Austria terrain data © offene Daten Österreichs – Digitales Geländemodell (DGM) Österreich;
        Canada terrain data contains information licensed under the Open Government Licence – Canada;
        Europe terrain data produced using Copernicus data and information funded by the European Union - EU-DEM layers;
        Global ETOPO1 terrain data U.S. National Oceanic and Atmospheric Administration;
        Mexico terrain data source: INEGI, Continental relief, 2016;
        New Zealand terrain data Copyright 2011 Crown copyright (c) Land Information New Zealand and the New Zealand Government (All rights reserved);
        Norway terrain data © Kartverket;
        United Kingdom terrain data © Environment Agency copyright and/or database right 2015. All rights reserved;
        United States 3DEP (formerly NED) and global GMTED2010 and SRTM terrain data courtesy of the U.S. Geological Survey.
        """;

    private final URI base;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final int maxTilesInMemory;
    private final int maxCleanInMemory;
    private final boolean v2;
    private final Duration timeout;
    private final HttpClient http;
    private final Semaphore transfers;
    private final ExecutorService executor;
    private final TerrariumTileSource parent;
    private final ElevationLayer overlayLayer;
    private volatile Path processedCacheRoot;
    private volatile long processedCacheKey;
    static final int PROCESSED_VERSION = 1;
    private final LruMap<Long, GlobalElevation.Reading> memory = new LruMap<>(64);
    /** Bounded raw-tile LRU so neighbour seam/stray-zero reads avoid decoding the same PNGs repeatedly from disk. */
    private final LruMap<Long, float[]> rawMemory = new LruMap<>(64);
    private static final int RAW_MEMORY_CAP = 64;
    private final Map<Long, CompletableFuture<GlobalElevation.Reading>> inFlight = new ConcurrentHashMap<>();
    /** Tiles' raw values being read, so a tile and its neighbours' seams wanting the same one fetch it once. */
    private final Map<Long, CompletableFuture<float[]>> rawInFlight = new ConcurrentHashMap<>();
    /** Cleaned pre-layer tiles being built, so concurrent repair/Copernicus checks share one read. */
    private final Map<Long, CompletableFuture<GlobalElevation.Reading>> cleanInFlight = new ConcurrentHashMap<>();
    /**
     * {@link #REFERENCE_ZOOM} tiles under which {@link #cleaned} handed a layer a tile without a neighbour. A layer
     * keeps what it works out from them, so its tiles round them are not saved by this source.
     */
    private final Set<Long> unmendedChecks = ConcurrentHashMap.newKeySet();
    /**
     * {@link #REFERENCE_ZOOM} tiles east and west, and north and south, of an unmended one that a layer's check of it
     * may reach. A quarter-degree Copernicus part and its margin is about as wide in tiles everywhere, but Mercator
     * rows shrink towards the poles: it covers about 9 rows at 80 degrees and 13 at 83.
     */
    private static final int CHECK_COLUMNS = 8, CHECK_ROWS = 24;
    /** Better sources laid over the composite, in order; see {@link ElevationLayer}. */
    private final java.util.List<ElevationLayer> layers;
    private final AtomicLong downloads = new AtomicLong(), diskHits = new AtomicLong(), memoryHits = new AtomicLong(), failures = new AtomicLong();
    /** Neighbours that could not be had, so a tile was mended without them. Kept apart from {@code failures}, which {@code EarthStatus} acts on. */
    private final AtomicLong neighbourFailures = new AtomicLong();

    /**
     * @param base            URI prefix; tiles are fetched from {@code base + z/x/y.png}
     * @param cacheRoot       optional disk cache directory, or null for memory only
     * @param allowNetwork    false reads only the disk cache
     * @param maxTilesInMemory decoded tiles kept (each 256 KiB)
     * @param maxConcurrentTransfers simultaneous HTTP requests
     */
    public TerrariumTileSource(URI base, Path cacheRoot, boolean allowNetwork, int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this(base, cacheRoot, allowNetwork, maxTilesInMemory, maxConcurrentTransfers, timeout, java.util.List.of(), false);
    }

    /** @param layers better sources laid over each tile after its cleaning, in order (later ones win) */
    public TerrariumTileSource(URI base, Path cacheRoot, boolean allowNetwork, int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout,
                               java.util.List<ElevationLayer> layers) throws IOException {
        this(base, cacheRoot, allowNetwork, maxTilesInMemory, maxConcurrentTransfers, timeout, layers, false);
    }

    /**
     * @param layers better sources laid over each tile after its cleaning, in order (later ones win)
     * @param v2     true for {@value #V2_ID} cleaning (un-layered z11 repair reference, border-safe despiking)
     */
    public TerrariumTileSource(URI base, Path cacheRoot, boolean allowNetwork, int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout,
                               java.util.List<ElevationLayer> layers, boolean v2) throws IOException {
        this.parent = null;
        this.overlayLayer = null;
        this.layers = java.util.List.copyOf(layers);
        this.v2 = v2;
        this.base = Objects.requireNonNull(base);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("Tile base URI must end with /");
        if (maxTilesInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid tile source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.maxTilesInMemory = maxTilesInMemory;
        this.maxCleanInMemory = Math.max(CLEAN_KEEP, maxTilesInMemory / 4);
        this.timeout = timeout;
        this.transfers = new Semaphore(maxConcurrentTransfers);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                maxConcurrentTransfers, maxConcurrentTransfers, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), NamedThreads.daemon("earth-terrarium-io"));
        pool.allowCoreThreadTimeOut(true);
        this.executor = pool;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).executor(executor).build();
    }

    /** Thin overlay view sharing a base source's memory cache, HTTP client, thread pool, and layers. */
    private TerrariumTileSource(TerrariumTileSource parent, ElevationLayer overlayLayer) {
        this.parent = Objects.requireNonNull(parent);
        this.overlayLayer = Objects.requireNonNull(overlayLayer);
        var combined = new java.util.ArrayList<ElevationLayer>(parent.layers.size() + 1);
        combined.addAll(parent.layers);
        combined.add(overlayLayer);
        this.layers = java.util.List.copyOf(combined);
        this.v2 = parent.v2;
        this.base = parent.base;
        this.cacheRoot = parent.cacheRoot;
        this.allowNetwork = parent.allowNetwork;
        this.maxTilesInMemory = 32;
        this.maxCleanInMemory = 0;
        this.timeout = parent.timeout;
        this.transfers = null;
        this.executor = null;
        this.http = null;
    }

    /**
     * Wraps a shared base {@link TerrariumTileSource} with a thin regional overlay (e.g. {@link Dgm5Elevation}).
     * Tiles outside {@code overlay.covers(zoom, x, y)} delegate directly to {@code base.tile(zoom, x, y)}
     * with zero duplicate heap, network, or layer computation.
     */
    public static TerrariumTileSource overlay(TerrariumTileSource base, ElevationLayer overlay) {
        return new TerrariumTileSource(base, overlay);
    }

    /** Enables a versioned binary disk cache for final processed tiles keyed by {@code elevationId}. */
    public TerrariumTileSource withProcessedCache(Path dir, String elevationId) {
        if (dir != null && elevationId != null && !elevationId.isEmpty()) {
            this.processedCacheKey = ProcessedCache.hash64("terrarium|" + PROCESSED_VERSION + "|v2=" + v2 + "|" + elevationId);
            this.processedCacheRoot = dir;
        }
        return this;
    }

    private Path processedPath(int zoom, int x, int y) {
        Path root = processedCacheRoot;
        return root == null ? null : root.resolve(zoom + "/" + x + "/" + y + ".ptile");
    }

    /** Decoded metres, row-major north to south, 256×256. The returned array is shared and must not be modified. */
    @Override public float[] tile(int zoom, int x, int y) {
        return reading(zoom, x, y).values();
    }

    @Override public GlobalElevation.Reading reading(int zoom, int x, int y) {
        checkTile(zoom, x, y);
        if (parent != null && !overlayLayer.covers(zoom, x, y)) return parent.reading(zoom, x, y);
        long key = key(zoom, x, y);
        synchronized (memory) {
            GlobalElevation.Reading hit = memory.get(key);
            if (hit != null) { memoryHits.incrementAndGet(); return hit; }
        }
        TickShare.giveWay();
        MemoryPressure.enterHeavy();
        try {
            CompletableFuture<GlobalElevation.Reading> mine = new CompletableFuture<>();
            CompletableFuture<GlobalElevation.Reading> shared = inFlight.putIfAbsent(key, mine);
            if (shared == null) {
                try {
                    float[] values = readProcessed(zoom, x, y);
                    boolean[] clean = {true};
                    if (values == null) {
                        values = parent != null
                                ? parent.computeTile(zoom, x, y, overlayLayer, clean)
                                : computeTile(zoom, x, y, null, clean);
                        if (clean[0]) writeProcessed(zoom, x, y, values);
                    }
                    var result = new GlobalElevation.Reading(values, clean[0]);
                    synchronized (memory) {
                        memory.putAndTrim(key, result, maxTilesInMemory);
                    }
                    mine.complete(result);
                } catch (Throwable failure) {
                    failures.incrementAndGet();
                    mine.completeExceptionally(failure);
                } finally {
                    inFlight.remove(key, mine);
                }
                shared = mine;
            }
            try {
                return DataWaits.get(shared, timeout.toMillis() * 4, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MissingTerrainException("Interrupted waiting for elevation tile " + zoom + "/" + x + "/" + y);
            } catch (TimeoutException late) {
                throw new MissingTerrainException("Timed out waiting for elevation tile " + zoom + "/" + x + "/" + y);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof MissingTerrainException missing) throw missing;
                throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " failed: " + failed.getCause());
            }
        } finally { MemoryPressure.exitHeavy(); }
    }

    private float[] readProcessed(int zoom, int x, int y) {
        Path path = processedPath(zoom, x, y);
        if (path == null) return null;
        byte[] raw = ProcessedCache.readExact(path, ProcessedCache.MAGIC_ELEVATION, PROCESSED_VERSION,
                processedCacheKey, zoom, x, y, TILE_SIZE * TILE_SIZE * 4);
        if (raw == null) return null;
        if (parent != null) parent.diskHits.incrementAndGet();
        else diskHits.incrementAndGet();
        return ProcessedCache.unshuffleFloats(raw);
    }

    private void writeProcessed(int zoom, int x, int y, float[] values) {
        Path path = processedPath(zoom, x, y);
        if (path == null) return;
        byte[] shuffled = ProcessedCache.shuffleFloats(values);
        byte[] encoded = ProcessedCache.encode(ProcessedCache.MAGIC_ELEVATION, PROCESSED_VERSION,
                processedCacheKey, zoom, x, y, shuffled, shuffled.length);
        DiskCache.save(path, encoded, "ptile");
    }

    private float[] computeTile(int zoom, int x, int y, ElevationLayer extraLayer, boolean[] clean) throws IOException, InterruptedException {
        java.util.List<CompletableFuture<Object>> plans = early(zoom, x, y, extraLayer);
        float[] values = read(zoom, x, y, clean);
        int totalLayers = layers.size() + (extraLayer != null ? 1 : 0);
        int from = first(plans, extraLayer);
        for (int i = from; i < totalLayers; i++) {
            ElevationLayer layer = i < layers.size() ? layers.get(i) : extraLayer;
            refine(layer, zoom, x, y, values, plans.get(i), clean);
        }
        if (!unmendedChecks.isEmpty() && checkedUnmended(zoom, x, y, from, extraLayer)) clean[0] = false;
        TileRepair.repairImpossibleDepths(values);
        if (zoom >= TileDespike.SPIKE_ZOOM) TileDespike.despike(values, zoom, y, v2);
        return values;
    }

    /** Whether a layer from {@code from} on, those the tile was made with, may have used an unmended check of it. */
    private boolean checkedUnmended(int zoom, int x, int y, int from, ElevationLayer extraLayer) {
        if (zoom < REFERENCE_ZOOM) return false;
        boolean checks = false;
        for (int i = from, total = layers.size() + (extraLayer != null ? 1 : 0); i < total && !checks; i++) {
            ElevationLayer layer = i < layers.size() ? layers.get(i) : extraLayer;
            checks = layer.checksComposite() && layer.covers(zoom, x, y);
        }
        if (!checks) return false;
        int tx = x >> (zoom - REFERENCE_ZOOM), ty = y >> (zoom - REFERENCE_ZOOM), across = 1 << REFERENCE_ZOOM;
        for (long check : unmendedChecks) {
            int dx = Math.abs((int) (check >>> 29 & 0x1fffffff) - tx), dy = Math.abs((int) (check & 0x1fffffff) - ty);
            if (Math.min(dx, across - dx) <= CHECK_COLUMNS && dy <= CHECK_ROWS) return true;
        }
        return false;
    }

    /**
     * Replaces pixels that stray from the bilinear {@link #REFERENCE_ZOOM} surface by more than
     * {@link TileRepair#BROKEN_METRES} plus the reference's relief over the surrounding 4x4 reference pixels. The
     * finest source tiles hold runs of wildly wrong values in places (-8,161 m beside 6,040 m on Aconcagua, -2,202 m
     * in the Bora Bora lagoon) that coarser zooms do not, and they become pits thousands of blocks deep. Exact zeros
     * mark open sea and are left for the bathymetry fill. A missing reference tile leaves the tile as it is.
     */
    private void repair(float[] values, int zoom, int x, int y, boolean[] clean) {
        int shift = zoom - REFERENCE_ZOOM;
        int rx = x >> shift, ry = y >> shift;
        if (!v2) {
            float[] reference;
            try {
                var read = reading(REFERENCE_ZOOM, rx, ry);
                if (!read.clean()) clean[0] = false;
                reference = read.values();
            } catch (MissingTerrainException missing) {
                clean[0] = false;
                return;
            }
            TileRepair.repair(values, reference, shift, x, y);
            return;
        }
        float[] reference = use(cleanedReading(REFERENCE_ZOOM, rx, ry), clean);
        int span = TILE_SIZE >> shift;
        int ox = (x & ((1 << shift) - 1)) * span, oy = (y & ((1 << shift) - 1)) * span;
        if (ox >= 2 && ox + span + 2 <= TILE_SIZE && oy >= 2 && oy + span + 2 <= TILE_SIZE) {
            TileRepair.repair(values, reference, shift, x, y);
            return;
        }
        repairWithBorder(values, reference, rx, ry, shift, span, ox, oy, clean);
    }

    /**
     * Repairs a fine tile lying on or near the edge of its {@link #REFERENCE_ZOOM} reference tile using a
     * 2-pixel border from adjacent un-layered {@link #cleaned} reference tiles so bilinear sampling and
     * the 4x4 relief window stay continuous across z11 boundaries. Only the Mercator Y grid edge clamps
     * the source row while still wrapping X into east/west neighbours; transient neighbour misses propagate
     * {@link MissingTerrainException} so callers retry rather than caching a clamped tile.
     */
    private void repairWithBorder(float[] values, float[] reference, int rx, int ry, int shift, int span, int ox, int oy, boolean[] clean) {
        int pad = 2, side = span + 2 * pad;
        float[] patch = new float[side * side];
        float[][] neighbours = new float[9][];
        boolean[] tried = new boolean[9];
        neighbours[4] = reference;
        tried[4] = true;
        int refTiles = 1 << REFERENCE_ZOOM;
        for (int pj = 0; pj < side; pj++) {
            int gy = oy - pad + pj;
            int dy = Math.floorDiv(gy, TILE_SIZE);
            int ly = Math.floorMod(gy, TILE_SIZE);
            int ny = ry + dy;
            if (ny < 0) {
                dy = 0;
                ly = 0;
                ny = 0;
            } else if (ny >= refTiles) {
                dy = 0;
                ly = TILE_SIZE - 1;
                ny = refTiles - 1;
            }
            for (int pk = 0; pk < side; pk++) {
                int gx = ox - pad + pk;
                int dx = Math.floorDiv(gx, TILE_SIZE);
                int lx = Math.floorMod(gx, TILE_SIZE);
                int slot = (dy + 1) * 3 + (dx + 1);
                if (!tried[slot]) {
                    tried[slot] = true;
                    neighbours[slot] = use(cleanedReading(REFERENCE_ZOOM, Math.floorMod(rx + dx, refTiles), ny), clean);
                }
                patch[pj * side + pk] = neighbours[slot][ly * TILE_SIZE + lx];
            }
        }
        TileRepair.repairPatch(values, patch, side, side, pad, pad, shift);
    }

    /**
     * A tile's values with the composite's bad pixels made good, in one pass for each kind: lines along whole
     * degrees where its SRTM tiles meet ({@link TileSeams#seams}), lone pixels and small clusters
     * ({@link TileMending#mend}), and in tiles finer than zoom 12, runs far off the zoom 11 surface
     * ({@link #repair}). Each leaves cliffs, gorges and peaks as they are. The layers then lay better sources
     * over it, and buildings in flat land go last ({@link TileDespike#despike}).
     */
    private float[] read(int zoom, int x, int y, boolean[] clean) throws IOException, InterruptedException {
        float[] kept;
        synchronized (cleanMemory) { kept = cleanMemory.get(key(zoom, x, y)); }
        if (kept != null) return kept.clone();
        // A neighbour there should be and isn't: the tile is mended as best it can be, to use but not to keep.
        Neighbours neighbours = (nz, nx, ny) -> {
            float[] tile = neighbour(nz, nx, ny);
            if (tile == null && ny >= 0 && ny < 1 << nz) clean[0] = false;
            return tile;
        };
        float[] values = TileMending.mend(TileSeams.seams(StrayZeros.strayZeros(raw(zoom, x, y), zoom, x, y, neighbours), zoom, x, y, neighbours), zoom, y);
        if (zoom > REFERENCE_ZOOM + 1) repair(values, zoom, x, y, clean);
        return values;
    }

    /**
     * A tile cleaned as {@link #read} leaves it, before any {@link ElevationLayer}, for a layer that must
     * compare against the composite as it was. Kept a while, as the Copernicus checks of a degree square's
     * parts overlap and would otherwise clean the same tiles again; the array is shared and must not be modified.
     * One mended without a neighbour is not kept, so it is mended again when next asked for.
     */
    private final LruMap<Long, float[]> cleanMemory = new LruMap<>(64);
    private static final int CLEAN_KEEP = 48;

    public float[] cleaned(int zoom, int x, int y) { return check(zoom, x, y).values(); }

    /** As {@link #cleaned}, with whether the tile was mended with every neighbour it should have. */
    public GlobalElevation.Reading check(int zoom, int x, int y) {
        if (parent != null) return parent.check(zoom, x, y);
        // No layer checks coarser tiles. One would cover many reference tiles below, so it is refused rather than missed.
        if (zoom < REFERENCE_ZOOM) throw new IllegalArgumentException("Cleaned tiles are read at zoom " + REFERENCE_ZOOM + " and finer, not " + zoom);
        var read = cleanedReading(zoom, x, y);
        if (!read.clean()) unmendedChecks.add(key(REFERENCE_ZOOM, x >> (zoom - REFERENCE_ZOOM), y >> (zoom - REFERENCE_ZOOM)));
        return read;
    }

    /**
     * {@link #cleaned}, for a layer whose own tiles must not be made from one mended without a neighbour: that one is
     * missing, as a tile not had yet is, until the neighbour can be read.
     */
    public float[] mended(int zoom, int x, int y) {
        if (parent != null) return parent.mended(zoom, x, y);
        var read = cleanedReading(zoom, x, y);
        if (!read.clean()) throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " lacks a neighbour");
        return read.values();
    }

    /** {@link #composite}'s tiles: few, as they are coarse ones. One mended without a neighbour is among them until it can be mended anew. */
    private final LruMap<Long, GlobalElevation.Reading> compositeMemory = new LruMap<>(16);
    /** A quarter of a megabyte each: 64 in a heap of four gigabytes or more. */
    private static final int COMPOSITE_KEEP = (int) Math.clamp(Runtime.getRuntime().maxMemory() / 256 / (256 << 10), 16, 64);
    /** The composite's tiles that lack a neighbour, and when each is to be tried again. Guarded, with their arrivals, by {@link #compositeMemory}. */
    private final Map<Long, Unmended> unmended = new java.util.LinkedHashMap<>();
    private static final int UNMENDED_KEEP = 4096;
    private final java.util.concurrent.atomic.AtomicInteger compositeArrivals = new java.util.concurrent.atomic.AtomicInteger();
    /** The first wait before a tile is mended again, doubled each time up to the longest, and how many are tried at once. */
    private static final long MEND_WAIT_NANOS = TimeUnit.MINUTES.toNanos(1), MEND_WAIT_MOST_NANOS = TimeUnit.MINUTES.toNanos(16);
    private static final int MEND_AT_ONCE = 4;
    private final AtomicLong mendPassed = new AtomicLong();

    private static final class Unmended {
        long at, wait = MEND_WAIT_NANOS;
        boolean asking;
        Unmended(long at) { this.at = at; }
    }

    private long mendClock() { return System.nanoTime() + mendPassed.get(); }

    /**
     * The composite's own tile at any zoom, mended but without any {@link ElevationLayer}: surveys of the land read the sea's
     * surface where the composite holds its floor. One mended without a neighbour it should have says so, and is to be used for
     * now but not kept: {@link #compositeArrivals} moves once it has been mended with all of them. Its pixels are shared and must
     * not be modified.
     */
    public GlobalElevation.Reading composite(int zoom, int x, int y) {
        if (parent != null) return parent.composite(zoom, x, y);
        synchronized (compositeMemory) {
            GlobalElevation.Reading kept = compositeMemory.get(key(zoom, x, y));
            if (kept != null) return kept;
        }
        return mendComposite(zoom, x, y);
    }

    private GlobalElevation.Reading mendComposite(int zoom, int x, int y) {
        long key = key(zoom, x, y);
        var read = cleanedReading(zoom, x, y);
        // A neighbour an interrupted thread did not wait for may well be there.
        if (!read.clean() && Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted reading elevation tile " + zoom + "/" + x + "/" + y);
        float[] values = read.values().clone();
        TileRepair.repairImpossibleDepths(values);
        var made = new GlobalElevation.Reading(values, read.clean());
        synchronized (compositeMemory) {
            GlobalElevation.Reading other = compositeMemory.get(key);
            if (other != null && other.clean()) return other;
            compositeMemory.putAndTrim(key, made, COMPOSITE_KEEP);
            if (!made.clean()) {
                // One read again before its wait is over, having left the memory, goes on waiting from when it first lacked.
                unmended.computeIfAbsent(key, k -> new Unmended(mendClock()));
                if (unmended.size() > UNMENDED_KEEP) {
                    // Nobody will ask for the one that goes: what was made of it is made anew now, and it too.
                    var eldest = unmended.keySet().iterator();
                    compositeMemory.remove(eldest.next());
                    eldest.remove();
                    compositeArrivals.incrementAndGet();
                }
            }
            else if (unmended.remove(key) != null) compositeArrivals.incrementAndGet();
        }
        return made;
    }

    /** Tells how many of the {@link #composite}'s tiles that lacked a neighbour have since been mended with it. Holds the counter alone. */
    public java.util.function.IntSupplier compositeArrivals() { return parent != null ? parent.compositeArrivals() : compositeArrivals::get; }

    /** Mends again, in the background, a few of the {@link #composite}'s tiles that lacked a neighbour and whose wait is over. */
    public void askUnmended() {
        if (parent != null) {
            parent.askUnmended();
            return;
        }
        var due = new java.util.ArrayList<Long>(MEND_AT_ONCE);
        synchronized (compositeMemory) {
            if (unmended.isEmpty()) return;
            long now = mendClock();
            int asking = 0;
            for (Unmended one : unmended.values()) if (one.asking) asking++;
            for (var one : unmended.entrySet()) {
                if (asking + due.size() >= MEND_AT_ONCE) break;
                if (one.getValue().asking || now - one.getValue().at < one.getValue().wait) continue;
                one.getValue().asking = true;
                due.add(one.getKey());
            }
        }
        for (long key : due) Thread.ofVirtual().name("earth-unmended").start(() -> {
            try { mendComposite((int) (key >>> 58), (int) (key >>> 29 & 0x1fffffff), (int) (key & 0x1fffffff)); }
            catch (RuntimeException stillMissing) { /* Tried again once its wait is over. */ }
            finally {
                synchronized (compositeMemory) {
                    Unmended one = unmended.get(key);
                    if (one != null) {
                        one.asking = false;
                        one.at = mendClock();
                        one.wait = Math.min(2 * one.wait, MEND_WAIT_MOST_NANOS);
                    }
                }
            }
        });
    }

    /** For tests: as when the wait of every tile that lacks a neighbour is over. */
    void forgetUnmended() { mendPassed.addAndGet(MEND_WAIT_MOST_NANOS); }

    private static float[] use(GlobalElevation.Reading read, boolean[] clean) {
        if (!read.clean()) clean[0] = false;
        return read.values();
    }

    private GlobalElevation.Reading cleanedReading(int zoom, int x, int y) {
        checkTile(zoom, x, y);
        long key = key(zoom, x, y);
        synchronized (cleanMemory) {
            float[] kept = cleanMemory.get(key);
            if (kept != null) return new GlobalElevation.Reading(kept, true);
        }
        MemoryPressure.enterHeavy();
        try {
            CompletableFuture<GlobalElevation.Reading> mine = new CompletableFuture<>();
            CompletableFuture<GlobalElevation.Reading> shared = cleanInFlight.putIfAbsent(key, mine);
            if (shared == null) {
                try {
                    // Its seams' neighbours start beside it, as early() starts a whole tile's: one after another they kept
                    // a Copernicus check, and every tile of a new place behind it, waiting four downloads longer.
                    earlyNeighbours(zoom, x, y);
                    boolean[] clean = {true};
                    float[] values = read(zoom, x, y, clean);
                    if (clean[0]) synchronized (cleanMemory) {
                        cleanMemory.putAndTrim(key, values, maxCleanInMemory);
                    }
                    var result = new GlobalElevation.Reading(values, clean[0]);
                    mine.complete(result);
                    return result;
                } catch (Throwable failure) {
                    failures.incrementAndGet();
                    mine.completeExceptionally(failure);
                    if (failure instanceof MissingTerrainException missing) throw missing;
                    if (failure instanceof InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new MissingTerrainException("Interrupted reading elevation tile " + zoom + "/" + x + "/" + y);
                    }
                    if (failure instanceof IOException io) {
                        throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " failed: " + io);
                    }
                    if (failure instanceof RuntimeException runtime) throw runtime;
                    if (failure instanceof Error error) throw error;
                    throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " failed: " + failure);
                } finally {
                    cleanInFlight.remove(key, mine);
                }
            }
            try {
                return DataWaits.get(shared, timeout.toMillis() * 4, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MissingTerrainException("Interrupted waiting for elevation tile " + zoom + "/" + x + "/" + y);
            } catch (TimeoutException late) {
                throw new MissingTerrainException("Timed out waiting for elevation tile " + zoom + "/" + x + "/" + y);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof MissingTerrainException missing) throw missing;
                throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " failed: " + failed.getCause());
            }
        } finally { MemoryPressure.exitHeavy(); }
    }

    /**
     * On a first visit a tile waits on a chain of downloads: its own pixels, then the neighbours its seams read, the
     * coarser tile its repair compares against, and the layers' sources. None of them depends on another's values,
     * so they all start at once here and the chain later joins the loads in flight or finds them cached. Each
     * layer reads all it can without the tile's pixels ({@link ElevationLayer#plan}); what it read is returned
     * for {@link #refine}, in the layers' order.
     */
    private java.util.List<CompletableFuture<Object>> early(int zoom, int x, int y, ElevationLayer extraLayer) {
        if (zoom > REFERENCE_ZOOM + 1) {
            int shift = zoom - REFERENCE_ZOOM;
            int rx = x >> shift, ry = y >> shift;
            long refKey = key(REFERENCE_ZOOM, rx, ry);
            if (v2) {
                prefetchCleaned(rx, ry);
                int span = TILE_SIZE >> shift;
                int ox = (x & ((1 << shift) - 1)) * span, oy = (y & ((1 << shift) - 1)) * span;
                int minDx = ox < 2 ? -1 : 0, maxDx = ox + span + 2 > TILE_SIZE ? 1 : 0;
                int minDy = oy < 2 ? -1 : 0, maxDy = oy + span + 2 > TILE_SIZE ? 1 : 0;
                int refTiles = 1 << REFERENCE_ZOOM;
                for (int dy = minDy; dy <= maxDy; dy++) {
                    int ny = ry + dy;
                    if (ny < 0 || ny >= refTiles) continue;
                    for (int dx = minDx; dx <= maxDx; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        prefetchCleaned(Math.floorMod(rx + dx, refTiles), ny);
                    }
                }
            } else {
                boolean known;
                synchronized (memory) { known = memory.containsKey(refKey); }
                if (!known) ReadAhead.start(() -> {
                    try { tile(REFERENCE_ZOOM, rx, ry); } catch (RuntimeException missing) { /* repair() does without */ }
                });
            }
        }
        int totalLayers = layers.size() + (extraLayer != null ? 1 : 0);
        java.util.List<CompletableFuture<Object>> plans = new java.util.ArrayList<>(java.util.Collections.nCopies(totalLayers, null));
        // The last layer that may leave those before it out, and what tells whether it does.
        ElevationLayer over = null;
        CompletableFuture<Object> overPlan = null;
        // Only spawn virtual threads for layers whose coverage actually intersects (zoom, x, y).
        for (int i = totalLayers - 1; i >= 0; i--) {
            ElevationLayer layer = i < layers.size() ? layers.get(i) : extraLayer;
            if (!layer.covers(zoom, x, y)) continue;
            if (layer.usesPrefetch()) {
                ElevationLayer after = over;
                CompletableFuture<Object> afterPlan = overPlan;
                ReadAhead.start(() -> {
                    try {
                        if (after == null || !after.replaces(() -> ahead(afterPlan))) layer.prefetch(zoom, x, y);
                    } catch (RuntimeException missing) { /* refine() reports it */ }
                });
            }
            if (layer.usesPlan()) {
                CompletableFuture<Object> plan = new CompletableFuture<>();
                plans.set(i, plan);
                ReadAhead.start(() -> {
                    // A failure here is refine()'s to meet and report: it reads for itself when handed no plan.
                    try { plan.complete(layer.plan(zoom, x, y)); } catch (Throwable missing) { plan.complete(null); }
                });
                if (over == null && !EVERY_LAYER && layer.replacesMost()) {
                    over = layer;
                    overPlan = plan;
                }
            }
        }
        earlyNeighbours(zoom, x, y);
        return plans;
    }

    private void prefetchCleaned(int rx, int ry) {
        long refKey = key(REFERENCE_ZOOM, rx, ry);
        boolean known;
        synchronized (cleanMemory) { known = cleanMemory.containsKey(refKey); }
        if (!known && !cleanInFlight.containsKey(refKey)) ReadAhead.start(() -> {
            // Not cleaned(): no layer reads this one, it is only mended ahead of repair().
            try { cleanedReading(REFERENCE_ZOOM, rx, ry); } catch (RuntimeException missing) { /* repair() meets it */ }
        });
    }

    /**
     * {@code -Dearthplatform.earth.everyLayer=true} lays every layer over every tile, as before: also those a later
     * layer replaces whole ({@link ElevationLayer#replaces}). The tiles come out the same; for comparing the waits.
     */
    private static final boolean EVERY_LAYER = Boolean.getBoolean("earthplatform.earth.everyLayer");

    /**
     * The first layer worth laying over a tile: the last one that replaces the whole tile, whatever it held, or the
     * first of all. Over most of the United States that is 3DEP, and the Copernicus fill before it, three downloads
     * one after another, was what a tile of a new place waited on longest for values 3DEP then wrote over.
     */
    private int first(java.util.List<CompletableFuture<Object>> plans, ElevationLayer extraLayer) {
        if (EVERY_LAYER) return 0;
        int totalLayers = layers.size() + (extraLayer != null ? 1 : 0);
        for (int i = totalLayers - 1; i > 0; i--) {
            CompletableFuture<Object> plan = plans.get(i);
            if (plan == null) continue;
            ElevationLayer layer = i < layers.size() ? layers.get(i) : extraLayer;
            try {
                if (layer.replaces(() -> ahead(plan))) return i;
            } catch (RuntimeException unsure) {
                // Its refine meets the failure and reports it; the layers before it run as they did.
            }
        }
        return 0;
    }

    /** What a layer read ahead for a tile, waited for; null when it read nothing or failed. */
    private static Object ahead(CompletableFuture<Object> plan) {
        if (plan == null) return null;
        try { return DataWaits.get(plan); }
        catch (ExecutionException unreachable) { return null; }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * Starts reading the neighbours a tile's seams read. Worth it only when the tile must come over the network
     * too: from the disk, seams reads them in moments, and reading them twice would cost more than it saves.
     */
    private void earlyNeighbours(int zoom, int x, int y) {
        if (cacheRoot != null && Files.isRegularFile(cacheRoot.resolve(zoom + "/" + x + "/" + y + ".png"), LinkOption.NOFOLLOW_LINKS)) return;
        TileSeams.seamNeighbours(zoom, x, y, (nz, nx, ny) -> {
            if (ny < 0 || ny >= 1 << nz) return;
            int wrapped = Math.floorMod(nx, 1 << nz);
            if (cacheRoot != null && Files.isRegularFile(cacheRoot.resolve(nz + "/" + wrapped + "/" + ny + ".png"), LinkOption.NOFOLLOW_LINKS)) return;
            ReadAhead.start(() -> neighbour(nz, wrapped, ny));
        });
    }

    /** A tile's values as the composite holds them, from the disk cache or else the network; the caller's own copy. */
    private float[] raw(int zoom, int x, int y) throws IOException, InterruptedException {
        long key = key(zoom, x, y);
        synchronized (rawMemory) {
            float[] hit = rawMemory.get(key);
            if (hit != null) return hit.clone();
        }
        CompletableFuture<float[]> mine = new CompletableFuture<>(), shared = rawInFlight.putIfAbsent(key, mine);
        if (shared == null) {
            try {
                float[] values = load(zoom, x, y);
                synchronized (rawMemory) {
                    rawMemory.putAndTrim(key, values, RAW_MEMORY_CAP);
                }
                mine.complete(values);
                return values.clone();
            } catch (Throwable failure) {
                mine.completeExceptionally(failure);
                throw failure;
            } finally {
                rawInFlight.remove(key, mine);
            }
        }
        try {
            // Bounded like tile(): a leader that never returns must not hold its waiters with it.
            return DataWaits.get(shared, timeout.toMillis() * 4, TimeUnit.MILLISECONDS).clone();
        } catch (TimeoutException late) {
            throw new MissingTerrainException("Timed out waiting for elevation tile " + zoom + "/" + x + "/" + y);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " failed: " + failed.getCause());
        }
    }

    private float[] load(int zoom, int x, int y) throws IOException, InterruptedException {
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(zoom + "/" + x + "/" + y + ".png");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                float[] values = TerrariumPng.decode(DiskCache.read(cached));
                diskHits.incrementAndGet();
                return values;
            } catch (IOException corrupt) {
                // Cache bytes are derived; discard and refetch from the source rather than keep serving a broken tile.
                Files.deleteIfExists(cached);
            }
        }
        if (!allowNetwork) throw new MissingTerrainException("Elevation tile " + zoom + "/" + x + "/" + y + " not cached and network access is disabled");
        byte[] bytes = download(zoom, x, y);
        URI uri = uri(zoom, x, y);
        float[] values;
        try { values = TerrariumPng.decode(bytes); }
        catch (IOException unsound) {
            throw HostBackoff.missing(uri, "Elevation tiles", HostBackoff.WRONG_ANSWER, HostBackoff.clock(),
                    "Elevation tile " + zoom + "/" + x + "/" + y + " failed: " + unsound);
        }
        GroundWaits.delivered(uri, 0, HostBackoff.WHOLE);
        if (cached != null) {
            DiskCache.save(cached, bytes, "tile");
        }
        return values;
    }

    /** A neighbouring tile's unmended values for {@link TileSeams#seams}, or null where there is none or it can't be had. */
    private float[] neighbour(int zoom, int x, int y) {
        if (y < 0 || y >= 1 << zoom) return null;
        try {
            return raw(zoom, Math.floorMod(x, 1 << zoom), y);
        } catch (IOException | RuntimeException missing) {
            neighbourFailures.incrementAndGet();
            return null;
        } catch (InterruptedException interrupted) {
            neighbourFailures.incrementAndGet();
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private byte[] download(int zoom, int x, int y) throws IOException, InterruptedException {
        DataWaits.before();
        try { return transfer(zoom, x, y); }
        finally { DataWaits.after(); }
    }

    private URI uri(int zoom, int x, int y) { return base.resolve(zoom + "/" + x + "/" + y + ".png"); }

    private byte[] transfer(int zoom, int x, int y) throws IOException, InterruptedException {
        URI uri = uri(zoom, x, y);
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "earth-platform/terrarium-v1").GET().build();
        IOException last = null;
        int lastStatus = HostBackoff.NO_ANSWER;
        long started = HostBackoff.clock();
        // Three tries for ordinary failures; a host asking us to slow down is waited out a few more times.
        for (int attempt = 0, slowed = 0; attempt < 3; attempt++) {
            if (attempt > 0) Thread.sleep(250L << attempt);
            LineLimit.LINE.acquire(transfers, uri, "Elevation tiles", slowed > 0);
            long begun = HostBackoff.clock();
            try {
                long start = System.nanoTime();
                // Read as a stream under an idle deadline: the request timeout ends at the headers, and a body
                // that stalled after them would otherwise hold this thread, its transfer slot and every waiter.
                HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                HostBackoff.began(uri, response.statusCode());
                LineLimit.LINE.began(uri, HostBackoff.clock() - begun);
                int status = response.statusCode();
                byte[] body;
                InputStream rawBody = response.body();
                BodyDeadline deadline = new BodyDeadline(rawBody, timeout, uri);
                try (rawBody; InputStream stream = deadline.stream()) {
                    // Error replies are small; a body past the cap is refused below, not held.
                    body = stream.readNBytes(MAX_TILE_BYTES + 1);
                    if (deadline.timedOut()) throw new HttpTimeoutException("Body read stalled for " + timeout.toMillis() + " ms for " + uri);
                    if (status == 200) verifyWhole(response, body, uri);
                } catch (InterruptedIOException interrupted) {
                    throw interrupted;
                } catch (IOException bodyFailure) {
                    if (deadline.timedOut()) throw new HttpTimeoutException("Body read stalled for " + timeout.toMillis() + " ms for " + uri);
                    throw bodyFailure;
                } finally {
                    deadline.close();
                }
                if (status >= 500 && !HostBackoff.slowDown(status)) HostBackoff.failed(uri, "Elevation tiles", "HTTP " + status);
                else HostBackoff.answered(uri);
                if (status == 200) {
                    downloads.incrementAndGet();
                    Downloads.count("Elevation tiles", body.length, System.nanoTime() - start);
                    if (body.length > MAX_TILE_BYTES) throw HostBackoff.missing(uri, "Elevation tiles", HostBackoff.WRONG_ANSWER, begun, "Oversized elevation tile " + uri);
                    return body;
                }
                if (status == 403 || status == 404) throw HostBackoff.missing(uri, "Elevation tiles", status, begun, "Elevation tile not available (" + status + "): " + uri);
                last = new IOException("HTTP " + status + " for " + uri);
                lastStatus = status;
                if (HostBackoff.slowDown(status) && ++slowed < HostBackoff.ATTEMPTS) {
                    HostBackoff.pause(uri, response, slowed, "Elevation tiles", begun);
                    attempt--;
                }
            } catch (InterruptedIOException interrupted) {
                throw interrupted;
            } catch (IOException failure) {
                last = failure;
                lastStatus = HostBackoff.NO_ANSWER;
                if (failure instanceof HttpTimeoutException) LineLimit.LINE.timedOut(uri);
                HostBackoff.failed(uri, "Elevation tiles", failure, begun);
            } finally {
                LineLimit.LINE.release(transfers);
            }
        }
        throw HostBackoff.missing(uri, "Elevation tiles", lastStatus, started, "Elevation tile download failed after retries: " + uri + " (" + last + ")");
    }

    /** A body shorter than its announced length was cut on the way: an error to retry, never a tile. */
    private static void verifyWhole(HttpResponse<?> response, byte[] body, URI uri) throws IOException {
        long announced = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        if (announced >= 0 && announced <= MAX_TILE_BYTES && body.length != announced) {
            throw new IOException("Truncated elevation tile (" + body.length + " of " + announced + " bytes): " + uri);
        }
    }

    /** Unmended tiles beside one being mended, for {@link TileSeams#seams}: null where there is none. */
    interface Neighbours { float[] tile(int zoom, int x, int y); }

    /** Encodes metres as a Terrarium PNG; used by fixtures and offline packs. */
    public static byte[] encode(float[] metres) throws IOException {
        if (metres.length != TILE_SIZE * TILE_SIZE) throw new IllegalArgumentException("Tile must be 256x256");
        BufferedImage image = new BufferedImage(TILE_SIZE, TILE_SIZE, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < metres.length; i++) {
            double v = metres[i] + 32768.0;
            if (!(v >= 0 && v < 65536)) throw new IllegalArgumentException("Elevation outside Terrarium range");
            int r = (int) (v / 256), g = (int) v % 256, b = (int) Math.floor((v - Math.floor(v)) * 256);
            image.setRGB(i % TILE_SIZE, i / TILE_SIZE, (r << 16) | (g << 8) | b);
        }
        var out = new java.io.ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static void checkTile(int zoom, int x, int y) {
        if (zoom < 0 || zoom > MAX_ZOOM) throw new IllegalArgumentException("Unsupported Terrarium zoom " + zoom);
        int n = 1 << zoom;
        if (x < 0 || x >= n || y < 0 || y >= n) throw new IllegalArgumentException("Tile outside zoom " + zoom + ": " + x + "," + y);
    }

    private static long key(int zoom, int x, int y) { return ((long) zoom << 58) | ((long) x << 29) | y; }

    /**
     * Lays one layer over a tile. A layer that can't have its data fails the tile, as the composite's own
     * missing tiles do, so it is tried again later; one that breaks any other way is a bug in it, and the
     * tile goes on as the layers before it left it rather than leaving a hole in the world.
     */
    static void refine(ElevationLayer layer, int zoom, int x, int y, float[] values) { refine(layer, zoom, x, y, values, null, null); }

    /** @param plan what the layer read ahead for the tile ({@link ElevationLayer#plan}), still on its way perhaps, or null */
    static void refine(ElevationLayer layer, int zoom, int x, int y, float[] values, CompletableFuture<Object> plan) {
        refine(layer, zoom, x, y, values, plan, null);
    }

    private static void refine(ElevationLayer layer, int zoom, int x, int y, float[] values, CompletableFuture<Object> plan, boolean[] clean) {
        // Check coverage BEFORE cloning the 256 KiB tile array.
        if (!layer.covers(zoom, x, y)) return;
        float[] before = values.clone();
        try {
            Object read = null;
            if (plan != null) {
                try { read = DataWaits.get(plan); }
                catch (ExecutionException unreachable) { /* early() completes it with null on a failure */ }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new MissingTerrainException("Interrupted reading elevation layer " + layer.id() + " for tile " + zoom + "/" + x + "/" + y);
                }
            }
            layer.refine(zoom, x, y, values, read);
        } catch (MissingTerrainException missing) {
            throw missing;
        } catch (RuntimeException broken) {
            System.arraycopy(before, 0, values, 0, values.length);
            if (clean != null) clean[0] = false;
            warnOnce(layer.id(), "Elevation layer " + layer.id() + " failed on tile " + zoom + "/" + x + "/" + y + "; using the tile without it", broken);
        }
    }

    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    /** Logs a broken source once per game, not once per tile. */
    static void warnOnce(String source, String message, Throwable failure) {
        if (WARNED.add(source)) System.getLogger("earthplatform").log(System.Logger.Level.WARNING, message, failure);
    }

    /** The layers laid over the composite, in order. */
    public java.util.List<ElevationLayer> layers() { return layers; }

    public Stats stats() {
        if (parent != null) return parent.stats();
        int resident;
        synchronized (memory) { resident = memory.size(); }
        return new Stats(downloads.get(), diskHits.get(), memoryHits.get(), failures.get(), resident, inFlight.size());
    }

    public record Stats(long downloads, long diskHits, long memoryHits, long failures, int residentTiles, int inFlight) {}

    @Override public void close() {
        if (http != null) {
            try { http.shutdownNow(); } catch (Throwable ignored) { /* best-effort shutdown */ }
        }
        if (executor != null) executor.shutdownNow();
    }
}
