package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.ClassicTiff.HeaderTooShort;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.zip.DataFormatException;

import static io.earthplatform.geography.globe.ClassicTiff.array;
import static io.earthplatform.geography.globe.ClassicTiff.scalar;

/**
 * How tall the world's trees stand, from Meta and the World Resources Institute's global canopy
 * height map (CHM v2), dataset id {@code meta-wri-chm-v2-p95}: the 95th percentile of canopy
 * height in whole metres per Web Mercator pixel of about 10 m at the equator, {@code 0} where
 * nothing stands above the ground and {@link #UNKNOWN} where the map has no reading (cloud, open
 * ocean, no file).
 *
 * <p>The source is the public AWS Open Data bucket: one cloud-optimised GeoTIFF per zoom 7 Web
 * Mercator tile, named by its quadkey, 32,768 pixels square in 512-pixel deflated blocks with six
 * halving overviews. Only the header and the blocks a caller touches are fetched, with HTTP range
 * requests, and both are kept in an optional disk cache, so a world regenerates from the same
 * bytes offline. Loads are single-flight per block and bounded in concurrency and memory. Callers
 * block; use it from generation workers.
 */
public final class CanopySource implements AutoCloseable {
    public static final String DATASET_ID = "meta-wri-chm-v2-p95";
    public static final URI AWS_CANOPY = URI.create("https://dataforgood-fb-data.s3.amazonaws.com/forests/v2/global/dinov3_global_chm_v2_ml3_10m_p95/chm/");
    public static final String ATTRIBUTION = "Canopy height: Meta and World Resources Institute, High Resolution Canopy Height Maps v2 (CC BY 4.0)";
    /** No reading: cloud in the source imagery, open ocean, or no file. */
    public static final int UNKNOWN = -1;
    /** Coarsest overview: pixels 64 times the full resolution. */
    public static final int MAX_OVERVIEW = 6;
    /** The zoom of the file tiles, and the pixels across the world at full resolution, as a power of two. */
    private static final int TILE_ZOOM = 7, WORLD_BITS = 22, TILE_BITS = WORLD_BITS - TILE_ZOOM, BLOCK_BITS = 9, BLOCK = 1 << BLOCK_BITS;
    private static final int NO_DATA = 255, HEADER_BYTES = 65536, MAX_HEADER_BYTES = 1 << 20, MAX_BLOCK_BYTES = 2 << 20;
    private static final double MAX_LATITUDE = 85.05112878;

    private final URI base;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final int maxBlocksInMemory;
    private final RangeFiles files;
    private final Map<Integer, CompletableFuture<Header>> headers = new ConcurrentHashMap<>();
    /** Files refused and not had since. */
    private final Set<Integer> refused = ConcurrentHashMap.newKeySet();
    private final AtomicInteger arrivals = new AtomicInteger();
    private final LruMap<Long, byte[]> memory = new LruMap<>(64);
    private final Map<Long, CompletableFuture<byte[]>> inFlight = new ConcurrentHashMap<>();
    /** Each thread's 8-slot MRU block cache, so seam reads skip the shared synchronized LRU. */
    private final ThreadLocal<Last> recent = ThreadLocal.withInitial(Last::new);

    private static final class Last {
        private static final int SLOTS = 8;
        final long[] keys = {-1L, -1L, -1L, -1L, -1L, -1L, -1L, -1L};
        final byte[][] blocks = new byte[SLOTS][];
        int cursor;
    }

    /**
     * @param base              URI prefix the files are named under
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept (each 256 KiB)
     */
    public CanopySource(URI base, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.base = Objects.requireNonNull(base);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("Canopy base URI must end with /");
        if (maxBlocksInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid canopy source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.maxBlocksInMemory = maxBlocksInMemory;
        this.files = new RangeFiles("Canopy height", DATASET_ID, "earth-canopy-io", maxConcurrentTransfers, timeout);
    }

    /**
     * The canopy's height in metres at a latitude and longitude, read at an overview (0 for full
     * resolution, each step halving it, up to {@value #MAX_OVERVIEW}); {@link #UNKNOWN} where the
     * map has no reading.
     */
    public int metres(double latitude, double longitude, int overview) { return settled(reading(latitude, longitude, overview)); }

    /**
     * As {@link #metres(double, double, int)}, but {@link #NOT_LOADED} where the server has only refused the file so far.
     * That is not an answer about the ground, so nothing made from it may be kept.
     */
    public int reading(double latitude, double longitude, int overview) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported canopy overview " + overview);
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude)) throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        if (Math.abs(latitude) >= MAX_LATITUDE) return UNKNOWN;
        double world = 1L << WORLD_BITS, fx = (wrap(longitude) + 180) / 360 * world;
        double radians = Math.toRadians(latitude), fy = (1 - Math.log(Math.tan(radians) + 1 / Math.cos(radians)) / Math.PI) / 2 * world;
        return metresAtPixel(fx, fy, overview);
    }

    /**
     * Direct Web Mercator lookup from continuous block coordinates, avoiding latitude/longitude
     * {@code atan(exp)} and {@code log(tan + sec)} trig round-trips.
     */
    public int metres(MercatorGrid grid, double blockX, double blockZ, int overview) { return settled(reading(grid, blockX, blockZ, overview)); }

    /** As {@link #reading(double, double, int)}, from continuous block coordinates. */
    public int reading(MercatorGrid grid, double blockX, double blockZ, int overview) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported canopy overview " + overview);
        if (!Double.isFinite(blockX) || !Double.isFinite(blockZ)) throw new IllegalArgumentException("Invalid block position " + blockX + ", " + blockZ);
        if (!grid.inBounds(blockZ)) return UNKNOWN;
        double worldWidth = grid.worldWidthBlocks();
        double ux = blockX / worldWidth + 0.5;
        ux -= Math.floor(ux);
        double uy = blockZ / worldWidth + 0.5;
        if (uy <= 0.0 || uy >= 1.0) return UNKNOWN;
        double world = 1L << WORLD_BITS;
        return metresAtPixel(ux * world, uy * world, overview);
    }

    private static int settled(int reading) { return reading == NOT_LOADED ? UNKNOWN : reading; }

    private int metresAtPixel(double fx, double fy, int overview) {
        double world = 1L << WORLD_BITS;
        int gx = (int) Math.min(world - 1, Math.max(0, fx)), gy = (int) Math.min(world - 1, Math.max(0, fy));
        int tile = (gy >> TILE_BITS) << TILE_ZOOM | gx >> TILE_BITS;
        int px = (gx & (1 << TILE_BITS) - 1) >> overview, py = (gy & (1 << TILE_BITS) - 1) >> overview;
        int row = py >> BLOCK_BITS, col = px >> BLOCK_BITS;
        long key = blockKey(tile, overview, row, col);
        Last cached = recent.get();
        byte[] block = null;
        int c = cached.cursor;
        if (cached.keys[c] == key) block = cached.blocks[c];
        else {
            for (int i = 0; i < Last.SLOTS; i++) {
                if (cached.keys[i] == key) {
                    cached.cursor = i;
                    block = cached.blocks[i];
                    break;
                }
            }
            if (block == null) {
                block = block(tile, overview, row, col);
                if (block == REFUSED_BLOCK) return NOT_LOADED;
                int next = (c + 1) & (Last.SLOTS - 1);
                cached.keys[next] = key;
                cached.blocks[next] = block;
                cached.cursor = next;
            }
        }
        if (block.length == 0) return UNKNOWN;
        int metres = block[(py & BLOCK - 1) << BLOCK_BITS | px & BLOCK - 1] & 0xFF;
        return metres == NO_DATA ? UNKNOWN : metres;
    }

    /** Loads every block an area needs at an overview, several at a time, so later reads never wait. */
    public void prefetch(double south, double west, double north, double east, int overview) {
        // Across the date line the east lies west of the west.
        if (east < west) east += 360;
        // A block's width in degrees of longitude; rows are closer together in latitude away from the equator.
        double step = 360.0 * (BLOCK << overview) / (1L << WORLD_BITS);
        south = Math.max(-MAX_LATITUDE + 0.01, south);
        north = Math.min(MAX_LATITUDE - 0.01, north);
        List<double[]> points = new ArrayList<>();
        for (double lat = south; lat <= north + step; lat += step * Math.max(0.05, Math.cos(Math.toRadians(lat))))
            for (double lon = west; lon <= east + step; lon += step) points.add(new double[]{Math.min(lat, north), Math.min(lon, east)});
        List<Runnable> loads = new ArrayList<>(points.size());
        for (double[] p : points) loads.add(() -> metres(p[0], p[1], overview));
        RangeFiles.all(loads);
    }

    // Reads that never download, for far terrain ----------------------------------------------------

    /** {@link #loadedMetres} and {@link #reading}: the block with the reading is not here yet. */
    public static final int NOT_LOADED = -2;
    /** How long a block that could not be loaded is left alone before it is asked for again. */
    private static final long RETRY_NANOS = 30_000_000_000L;
    /** Most blocks remembered as here, waiting to be loaded, and remembered as failed: each a long flight would grow. */
    static final int PRESENT = 4096, QUEUE = 256, FAILED = 1024, LOADERS = 4;
    private static final byte[] NOTHING = new byte[0];
    /** A block of a refused file, told by identity: never remembered. */
    private static final byte[] REFUSED_BLOCK = new byte[0];
    /** Blocks seen loaded, so that {@link #ready} answers from memory. A block may have left the disk since: a read finds out. */
    private final LruMap<Long, Boolean> present = new LruMap<>(64);
    private final Set<Long> asked = ConcurrentHashMap.newKeySet();
    /** When a block that could not be loaded may be asked for again. */
    private final LruMap<Long, Long> notBefore = new LruMap<>(16);
    long retryNanos = RETRY_NANOS;
    /** The soonest {@link #askRefused} walks the refused files again. */
    private static final long ASK_NANOS = 1_000_000_000L;
    private final AtomicLong nextAsk = new AtomicLong(System.nanoTime());
    /** For tests: run between finding no header in memory and looking for one on disk. */
    Runnable lookingOnDisk = () -> {};
    private volatile ExecutorService background;
    private boolean closed;

    /**
     * As {@link #metres(double, double, int)}, but never from the network: {@link #NOT_LOADED} where the reading's block
     * is in neither memory nor the disk cache, or the server has only refused it so far, and then it is fetched in the
     * background. May read the disk: for generation workers.
     */
    public int loadedMetres(double latitude, double longitude, int overview) {
        long pixel = pixel(latitude, longitude, overview);
        return pixel < 0 ? UNKNOWN : loadedAtPixel(pixel, overview);
    }

    /** As {@link #loadedMetres(double, double, int)}, from continuous block coordinates, as {@link #metres(MercatorGrid, double, double, int)} reads them. */
    public int loadedMetres(MercatorGrid grid, double blockX, double blockZ, int overview) {
        long pixel = pixel(grid, blockX, blockZ, overview);
        return pixel < 0 ? UNKNOWN : loadedAtPixel(pixel, overview);
    }

    /** The key, for {@link #ready}, of the block a position is read from at an overview; -1 off the map. */
    public long blockAt(double latitude, double longitude, int overview) {
        long pixel = pixel(latitude, longitude, overview);
        return pixel < 0 ? -1 : key(pixel, overview);
    }

    /** As {@link #blockAt(double, double, int)}, from continuous block coordinates. */
    public long blockAt(MercatorGrid grid, double blockX, double blockZ, int overview) {
        long pixel = pixel(grid, blockX, blockZ, overview);
        return pixel < 0 ? -1 : key(pixel, overview);
    }

    /**
     * Whether a block of {@link #blockAt} has been loaded, and if not, asks for it in the background. Reads memory only,
     * never the disk or the network, so the server tick may call it. Without a disk cache only what is in memory, or surely
     * holds nothing, counts: a block that has left memory would have to be downloaded again.
     */
    public boolean ready(long block) {
        if (block < 0) return true;
        if (cacheRoot == null) {
            if (local((int) (block >>> 32), (int) (block >>> 28) & 15, (int) (block >>> 14) & 0x3FFF, (int) block & 0x3FFF) != null) return true;
        } else {
            synchronized (present) {
                if (present.get(block) != null) return true;
            }
            synchronized (memory) {
                if (memory.containsKey(block)) return true;
            }
        }
        fetchLater(block);
        return false;
    }

    /** A position's full resolution pixel, its row in the high half; -1 off the map. */
    private static long pixel(double latitude, double longitude, int overview) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported canopy overview " + overview);
        if (!(Math.abs(latitude) < MAX_LATITUDE) || !Double.isFinite(longitude)) return -1;
        double world = 1L << WORLD_BITS, fx = (wrap(longitude) + 180) / 360 * world;
        double radians = Math.toRadians(latitude), fy = (1 - Math.log(Math.tan(radians) + 1 / Math.cos(radians)) / Math.PI) / 2 * world;
        return pixelAt(fx, fy);
    }

    private static long pixel(MercatorGrid grid, double blockX, double blockZ, int overview) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported canopy overview " + overview);
        if (!Double.isFinite(blockX) || !grid.inBounds(blockZ)) return -1;
        double width = grid.worldWidthBlocks(), ux = blockX / width + 0.5, uy = blockZ / width + 0.5;
        if (uy <= 0.0 || uy >= 1.0) return -1;
        double world = 1L << WORLD_BITS;
        return pixelAt((ux - Math.floor(ux)) * world, uy * world);
    }

    private static long pixelAt(double fx, double fy) {
        double world = 1L << WORLD_BITS;
        long gx = (long) Math.min(world - 1, Math.max(0, fx)), gy = (long) Math.min(world - 1, Math.max(0, fy));
        return gy << 32 | gx;
    }

    private static long key(long pixel, int overview) {
        int gx = (int) pixel, gy = (int) (pixel >> 32);
        int tile = (gy >> TILE_BITS) << TILE_ZOOM | gx >> TILE_BITS;
        return blockKey(tile, overview, (gy & (1 << TILE_BITS) - 1) >> overview >> BLOCK_BITS, (gx & (1 << TILE_BITS) - 1) >> overview >> BLOCK_BITS);
    }

    private int loadedAtPixel(long pixel, int overview) {
        long key = key(pixel, overview);
        Last cached = recent.get();
        byte[] block = null;
        for (int i = 0; i < Last.SLOTS; i++) if (cached.keys[i] == key) { block = cached.blocks[i]; break; }
        if (block == null) {
            block = local((int) (key >>> 32), overview, (int) (key >>> 14) & 0x3FFF, (int) key & 0x3FFF);
            if (block == null) {
                synchronized (present) { present.remove(key); }
                fetchLater(key);
                return NOT_LOADED;
            }
            synchronized (present) { present.putAndTrim(key, true, PRESENT); }
            if (block.length > 0) {
                int next = (cached.cursor + 1) & (Last.SLOTS - 1);
                cached.keys[next] = key;
                cached.blocks[next] = block;
                cached.cursor = next;
            }
        }
        if (block.length == 0) return UNKNOWN;
        int px = ((int) pixel & (1 << TILE_BITS) - 1) >> overview, py = ((int) (pixel >> 32) & (1 << TILE_BITS) - 1) >> overview;
        int metres = block[(py & BLOCK - 1) << BLOCK_BITS | px & BLOCK - 1] & 0xFF;
        return metres == NO_DATA ? UNKNOWN : metres;
    }

    /** A block from memory or the disk cache alone; empty where there is surely none, null where it would take the network. */
    private byte[] local(int tile, int overview, int row, int column) {
        long key = blockKey(tile, overview, row, column);
        synchronized (memory) {
            byte[] hit = memory.get(key);
            if (hit != null) return hit;
        }
        Header header = localHeader(tile);
        if (header == null || header == Header.REFUSED) return null;
        if (header.levels.length == 0) return NOTHING;
        Level level = header.levels[overview];
        int across = Math.ceilDiv(level.width, BLOCK), index = row * across + column;
        if (column >= across || index >= level.offsets.length || level.offsets[index] == 0 || level.counts[index] == 0) return NOTHING;
        if (cacheRoot == null) return null;
        Path cached = blockFile(tile, overview, index);
        if (!Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            byte[] decoded = decode(DiskCache.read(cached), header);
            files.diskHits.incrementAndGet();
            synchronized (memory) {
                memory.putAndTrim(key, decoded, maxBlocksInMemory);
            }
            return decoded;
        } catch (IOException unreadable) {
            return null; // The background load deletes a corrupt file and asks again.
        }
    }

    private Header localHeader(int tile) {
        CompletableFuture<Header> have = headers.get(tile);
        if (have != null) return have.isDone() && !have.isCompletedExceptionally() ? have.join() : null;
        if (cacheRoot == null) return null;
        lookingOnDisk.run();
        String name = name(tile);
        if (RangeFiles.settledMissing(cacheRoot.resolve(name + ".none"), allowNetwork)) {
            return settle(tile, Header.MISSING);
        }
        Path cached = cacheRoot.resolve(name + ".header");
        if (!Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            Header header = parse(DiskCache.read(cached));
            return settle(tile, header);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * Puts a header found on disk in the map, over a refusal another reader has put there meanwhile, and answers with
     * the one that is there; null while another is still reading it. Only what gets into the map counts as an arrival,
     * so no file is forgotten as refused while the map still says it is.
     */
    private Header settle(int tile, Header found) {
        CompletableFuture<Header> mine = CompletableFuture.completedFuture(found);
        while (true) {
            CompletableFuture<Header> there = headers.putIfAbsent(tile, mine);
            if (there == null) break;
            if (!there.isDone() || there.isCompletedExceptionally()) return null;
            if (there.join() != Header.REFUSED) return there.join();
            if (headers.replace(tile, there, mine)) break;
        }
        arrived(tile, found);
        return found;
    }

    private void fetchLater(long key) {
        synchronized (notBefore) {
            Long wait = notBefore.get(key);
            if (wait != null) {
                if (System.nanoTime() - wait < 0) return;
                notBefore.remove(key);
            }
        }
        if (!asked.add(key)) return;
        boolean queued = false;
        try {
            ExecutorService pool = background();
            if (pool != null) {
                pool.execute(() -> load(key));
                queued = true;
            }
        } catch (RejectedExecutionException fullOrClosed) {
            // Asked for again by whoever still wants it.
        } finally {
            if (!queued) asked.remove(key);
        }
    }

    private void load(long key) {
        try {
            boolean headerOnly = key < 0;
            int tile = headerOnly ? (int) (-1 - key) : (int) (key >>> 32);
            if (headerOnly) forgetRefused(tile); // So that this try asks.
            if (header(tile) == Header.REFUSED) {
                // Forgotten, so that a later try asks the server again once it may.
                forgetRefused(tile);
                throw new MissingTerrainException("Canopy height " + name(tile) + " refused");
            }
            if (headerOnly) return;
            if (block(tile, (int) (key >>> 28) & 15, (int) (key >>> 14) & 0x3FFF, (int) key & 0x3FFF) == REFUSED_BLOCK)
                throw new MissingTerrainException("Canopy height " + name(tile) + " refused");
            synchronized (present) { present.putAndTrim(key, true, PRESENT); }
        } catch (RuntimeException failure) {
            synchronized (notBefore) { notBefore.putAndTrim(key, System.nanoTime() + retryNanos, FAILED); }
        } finally {
            asked.remove(key);
        }
    }

    /** Drops a header that says refused. */
    private void forgetRefused(int tile) {
        CompletableFuture<Header> have = headers.get(tile);
        if (have != null && have.isDone() && !have.isCompletedExceptionally() && have.join() == Header.REFUSED) headers.remove(tile, have);
    }

    private synchronized ExecutorService background() {
        if (closed) return null;
        if (background == null) {
            ThreadPoolExecutor pool = new ThreadPoolExecutor(LOADERS, LOADERS, 60, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(QUEUE), NamedThreads.daemon("earth-canopy-far"));
            pool.allowCoreThreadTimeOut(true);
            background = pool;
        }
        return background;
    }

    /** For tests: how many blocks are remembered as here, being loaded, and as failed. */
    int[] farState() {
        int here, failed;
        synchronized (present) { here = present.size(); }
        synchronized (notBefore) { failed = notBefore.size(); }
        return new int[]{here, asked.size(), failed};
    }

    /** For tests: as if the servers' refusals were old. */
    void forgetRefusals() { files.forgetRefusals(); }

    // Files and blocks -----------------------------------------------------------------------------

    /** One file's header: per overview, its size and where each block is. */
    private record Level(int width, int height, long[] offsets, long[] counts) {}
    private record Header(Level[] levels, boolean deflate, boolean differenced) {
        static final Header MISSING = new Header(new Level[0], false, false);
        /** The server refused the file (403), which says nothing of whether it exists. Told from {@link #MISSING} by identity. */
        static final Header REFUSED = new Header(new Level[0], false, false);
    }

    private static long blockKey(int tile, int overview, int row, int column) {
        return (long) tile << 32 | (long) overview << 28 | (long) row << 14 | column;
    }

    /** A zoom 7 tile's file: its quadkey, one digit per zoom from the top. */
    static String name(int tile) {
        int x = tile & (1 << TILE_ZOOM) - 1, y = tile >> TILE_ZOOM;
        StringBuilder key = new StringBuilder(TILE_ZOOM + 4);
        for (int bit = TILE_ZOOM - 1; bit >= 0; bit--) key.append((char) ('0' + (x >> bit & 1) + 2 * (y >> bit & 1)));
        return key.append(".tif").toString();
    }

    private byte[] block(int tile, int overview, int row, int column) {
        // A refused file's is known from its header alone, without the lock: every read of it comes here.
        CompletableFuture<Header> known = headers.get(tile);
        if (known != null && known.isDone() && !known.isCompletedExceptionally() && known.join() == Header.REFUSED) return REFUSED_BLOCK;
        long key = blockKey(tile, overview, row, column);
        synchronized (memory) {
            byte[] hit = memory.get(key);
            if (hit != null) return hit;
        }
        Header header = header(tile);
        if (header == Header.REFUSED) return REFUSED_BLOCK;
        if (header.levels.length == 0) return new byte[0];
        Level level = header.levels[overview];
        int across = Math.ceilDiv(level.width, BLOCK);
        int index = row * across + column;
        if (column >= across || index < 0 || index >= level.offsets.length) return new byte[0];
        byte[] decoded = files.singleFlight(inFlight, key, () -> readBlock(tile, overview, index, header, level), "canopy height block");
        synchronized (memory) {
            memory.putAndTrim(key, decoded, maxBlocksInMemory);
        }
        return decoded;
    }

    private Header header(int tile) {
        CompletableFuture<Header> have = headers.get(tile);
        if (have != null && have.isDone() && !have.isCompletedExceptionally()) return have.join();
        CompletableFuture<Header> mine = new CompletableFuture<>(), shared = headers.putIfAbsent(tile, mine);
        if (shared == null) {
            try {
                Header read = readHeader(tile);
                if (read == Header.REFUSED) refused.add(tile);
                mine.complete(read);
                arrived(tile, read);
            }
            catch (Throwable failure) {
                files.failures.incrementAndGet();
                mine.completeExceptionally(failure);
                // A failed header is retried by the next caller.
                headers.remove(tile, mine);
            }
            shared = mine;
        }
        return files.await(shared, "canopy height header " + name(tile));
    }

    /**
     * How many files the server refused have since been answered for, had or found absent. A generator that keeps what it made while a file was
     * refused makes it anew when this moves.
     */
    public int arrivals() { return arrivals.get(); }

    /** {@link #arrivals} read from the counter alone, for whoever keeps the reader longer than this source. */
    public IntSupplier arrivalCounter() { return arrivals::get; }

    /**
     * Asks again, in the background, for every file refused and not answered for since, wherever it is: a reader may
     * have wanted it far from where it stood. No file is tried sooner than the retry delay after its last try, and the
     * list is walked at most once a second. Does nothing where no file is refused.
     */
    public void askRefused() {
        if (refused.isEmpty()) return;
        long now = System.nanoTime(), next = nextAsk.get();
        // One caller walks: another that saw the same time comes too late.
        if (now - next < 0 || !nextAsk.compareAndSet(next, now + Math.min(retryNanos, ASK_NANOS))) return;
        for (int tile : refused) fetchLater(headerKey(tile));
    }

    /** What stands for a file's header alone among the block keys, which are not negative. */
    private static long headerKey(int tile) { return -1L - tile; }

    /** Told once a file's header can be read by all. */
    private void arrived(int tile, Header header) {
        // Absent is an answer too: what was made while the file was refused is made again either way.
        if (header != Header.REFUSED && refused.remove(tile)) arrivals.incrementAndGet();
    }

    private Header readHeader(int tile) throws IOException, InterruptedException {
        String name = name(tile);
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(name + ".header");
        Path missing = cacheRoot == null ? null : cacheRoot.resolve(name + ".none");
        if (RangeFiles.settledMissing(missing, allowNetwork)) return Header.MISSING;
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Header header = parse(DiskCache.read(cached));
                files.diskHits.incrementAndGet();
                return header;
            } catch (IOException | RuntimeException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        if (!allowNetwork) throw new MissingTerrainException("Canopy height " + name + " not cached and network access is disabled");
        int size = HEADER_BYTES;
        while (true) {
            URI file = base.resolve(name);
            RangeFiles.FetchResult result = files.fetchOrMarkResult(file, 0, size, missing);
            if (!result.isOk()) {
                // Ground is made without either, but a refused file is asked for again: what waits for one that is refused still does.
                files.without(file, result.isForbidden() ? HostBackoff.Why.REFUSED : null);
                return result.isForbidden() ? Header.REFUSED : Header.MISSING;
            }
            byte[] bytes = result.bytes();
            try {
                Header header = parse(bytes);
                files.accepted(file, 0, size);
                if (cached != null) DiskCache.save(cached, bytes);
                return header;
            } catch (HeaderTooShort tooShort) {
                if (bytes.length < size || size >= MAX_HEADER_BYTES) throw files.wrong(file, 0, size, "Unreadable canopy height header " + name);
                size *= 4;
            } catch (IOException | RuntimeException unsound) {
                throw files.wrong(file, 0, size, "Unreadable canopy height header " + name + ": " + unsound);
            }
        }
    }

    private Path blockFile(int tile, int overview, int index) {
        return cacheRoot.resolve(name(tile).replace(".tif", "") + "/" + overview + "/" + index + ".z");
    }

    private byte[] readBlock(int tile, int overview, int index, Header header, Level level) throws IOException, InterruptedException {
        String name = name(tile);
        Path cached = cacheRoot == null ? null : blockFile(tile, overview, index);
        byte[] raw;
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                raw = DiskCache.read(cached);
                byte[] decoded = decode(raw, header);
                files.diskHits.incrementAndGet();
                return decoded;
            } catch (IOException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        long offset = level.offsets[index], count = level.counts[index];
        // An empty block has no reading anywhere.
        if (offset == 0 || count == 0) return new byte[0];
        if (count > MAX_BLOCK_BYTES) throw new MissingTerrainException("Oversized canopy height block in " + name);
        if (!allowNetwork) throw new MissingTerrainException("Canopy height block of " + name + " not cached and network access is disabled");
        String message = "Canopy height block of " + name + " is missing";
        raw = files.fetchNeeded(base.resolve(name), offset, (int) count, message);
        byte[] decoded = files.accept(base.resolve(name), offset, count, message, raw, bytes -> decode(bytes, header));
        if (cached != null) DiskCache.save(cached, raw);
        return decoded;
    }

    private static byte[] decode(byte[] raw, Header header) throws IOException {
        int size = BLOCK * BLOCK;
        byte[] out;
        if (!header.deflate) {
            if (raw.length != size) throw new IOException("Unexpected canopy height block size");
            out = raw.clone();
        } else {
            try {
                out = new byte[size];
                if (Deflate.inflate(raw, out) != size) throw new IOException("Short canopy height block");
            } catch (DataFormatException malformed) {
                throw new IOException("Malformed canopy height block", malformed);
            }
        }
        // Horizontal differencing: each pixel is stored as its step from the one before it in its row.
        if (header.differenced) for (int row = 0; row < size; row += BLOCK)
            for (int i = row + 1; i < row + BLOCK; i++) out[i] += out[i - 1];
        return out;
    }

    /** Reads the image file directories of a tiled 8-bit single-band TIFF: the image and its overviews. */
    static Header parse(byte[] bytes) throws IOException {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        if (bytes.length < 8) throw new HeaderTooShort();
        in.order(bytes[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        if (in.getShort(2) != 42) throw new IOException("Not a classic TIFF");
        long next = Integer.toUnsignedLong(in.getInt(4));
        List<Level> levels = new ArrayList<>();
        boolean deflate = true, differenced = false;
        while (next != 0 && levels.size() <= MAX_OVERVIEW) {
            if (next + 2 > bytes.length) throw new HeaderTooShort();
            int entries = Short.toUnsignedInt(in.getShort((int) next));
            if (next + 2 + entries * 12L + 4 > bytes.length) throw new HeaderTooShort();
            int width = 0, height = 0, tileWidth = 0, tileHeight = 0, compression = 1, bits = 8, samples = 1, predictor = 1;
            long[] offsets = null, counts = null;
            for (int e = 0; e < entries; e++) {
                int at = (int) next + 2 + e * 12;
                int tag = Short.toUnsignedInt(in.getShort(at)), type = Short.toUnsignedInt(in.getShort(at + 2));
                long count = Integer.toUnsignedLong(in.getInt(at + 4));
                switch (tag) {
                    case 256 -> width = (int) scalar(in, at, type);
                    case 257 -> height = (int) scalar(in, at, type);
                    case 258 -> bits = (int) scalar(in, at, type);
                    case 259 -> compression = (int) scalar(in, at, type);
                    case 277 -> samples = (int) scalar(in, at, type);
                    case 317 -> predictor = (int) scalar(in, at, type);
                    case 322 -> tileWidth = (int) scalar(in, at, type);
                    case 323 -> tileHeight = (int) scalar(in, at, type);
                    case 324 -> offsets = array(in, bytes.length, at, type, count);
                    case 325 -> counts = array(in, bytes.length, at, type, count);
                    default -> { }
                }
            }
            if (bits != 8 || samples != 1 || predictor < 1 || predictor > 2 || (compression != 1 && compression != 8 && compression != 32946))
                throw new IOException("Unsupported canopy height encoding");
            if (width != 1 << TILE_BITS - levels.size() || height != width || tileWidth != BLOCK || tileHeight != BLOCK || offsets == null || counts == null
                    || offsets.length != counts.length || offsets.length != Math.ceilDiv(width, BLOCK) * Math.ceilDiv(height, BLOCK))
                throw new IOException("Unsupported canopy height layout");
            deflate = compression != 1;
            differenced = predictor == 2;
            levels.add(new Level(width, height, offsets, counts));
            next = Integer.toUnsignedLong(in.getInt((int) next + 2 + entries * 12));
        }
        if (levels.size() <= MAX_OVERVIEW) throw new IOException("Canopy height file lacks overviews");
        return new Header(levels.toArray(Level[]::new), deflate, differenced);
    }

    private static double wrap(double longitude) {
        double wrapped = ((longitude + 180) % 360 + 360) % 360 - 180;
        return wrapped == 180 ? -180 : wrapped;
    }

    public Stats stats() {
        int resident;
        synchronized (memory) { resident = memory.size(); }
        return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get(), resident);
    }

    public record Stats(long downloads, long diskHits, long failures, int residentBlocks) {}

    @Override public void close() {
        synchronized (this) {
            closed = true;
            if (background != null) background.shutdownNow();
        }
        files.close();
    }
}
