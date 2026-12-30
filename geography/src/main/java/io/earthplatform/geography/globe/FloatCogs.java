package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CogHeader.Pieces;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;

/**
 * A set of tiled GeoTIFFs of one float band, read with HTTP range requests: in square tiles,
 * LZW-compressed or not, with or without the floating-point predictor, with halving overviews (or, in datasets read by
 * known versions, compressed with Zstandard),
 * classic TIFF or BigTIFF. Most are cloud-optimised, their directories first, but some keep them
 * at the end of the file, and those read too. Files are numbered by their dataset and named by
 * it; a file that does not exist reads as no data.
 *
 * <p>Only a file's header and the blocks a caller touches are fetched, and both are kept in an
 * optional disk cache, so a world regenerates from the same bytes offline. Loads are single-flight
 * per block and bounded in concurrency and memory. Callers block.
 */
final class FloatCogs implements AutoCloseable {
    private static final int HEADER_BYTES = 65536, MAX_HEADER_BYTES = 1 << 20, MAX_BLOCK_BYTES = 4 << 20;
    /**
     * Reads that stay inside the last block a thread used take its pixels straight from it, and a reader keeps the
     * shape of each overview it was asked for rather than making it again for every pixel. {@code false} restores
     * the per-pixel block lookups for exact-output and speed comparisons; the values read are the same either way.
     */
    private static final boolean FAST_READ = !"false".equals(System.getProperty("earthplatform.cogs.fastRead"));

    private final String what;
    private final URI base;
    private final IntFunction<String> names;
    private final float noData;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final int maxBlocksInMemory;
    /** The finest levels whose block tables are never read; see the constructor. */
    private final int skipLevels;
    static final long FORBIDDEN_TTL_NANOS = TimeUnit.MINUTES.toNanos(10);
    private static final int MAX_FORBIDDEN_ENTRIES = 16_384;

    /** Each file's ETag, in a dataset whose files are all known to exist; null for any other. */
    private final IntFunction<String> versions;
    /** Whether a file of such a dataset lies where it should. */
    private final BiPredicate<Integer, Header> placed;
    /** The lowest and highest a height in such a dataset can be. */
    private final float lowest, highest;
    /** How long a known file that was refused is not asked for again. */
    private static final long REFUSED_NANOS = TimeUnit.SECONDS.toNanos(30);

    private final RangeFiles files;
    private final Map<Integer, CompletableFuture<Header>> headers = new ConcurrentHashMap<>();
    /** Bounded in-memory TTL cache for HTTP 403 replies so transient denials self-heal without poisoning disk. */
    private final ConcurrentHashMap<Integer, Long> forbiddenUntil = new ConcurrentHashMap<>();
    /** Why a file known to exist was last left alone for a while, for who asks for it meanwhile. */
    private final ConcurrentHashMap<Integer, HostBackoff.Trouble> troubles = new ConcurrentHashMap<>();
    private volatile long forbiddenTtlNanos = FORBIDDEN_TTL_NANOS;
    private final LruMap<Long, float[]> memory = new LruMap<>(32);
    private long memoryBytes;
    /** Keeps {@link #shedMemory} registered for as long as this source is alive. */
    @SuppressWarnings("unused")
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(this::shedMemory);
    private final Map<Long, CompletableFuture<float[]>> inFlight = new ConcurrentHashMap<>();
    /** Each thread's last few blocks, so reads that stay in them skip the shared cache. */
    private final ThreadLocal<Recent> recent = ThreadLocal.withInitial(() -> new Recent(4));

    private static final class Recent {
        final long[] keys;
        final float[][] blocks;
        int next;
        /** Blocks a reader loaded ahead and holds until it is done, or null. */
        Map<Long, float[]> held;
        /** The block the last pixel came from, and the pixels it holds: columns c0..c1 and rows r0..r1 of its overview. */
        float[] lastBlock;
        int lastFile = -1, lastOverview = -1, lastC0, lastC1, lastR0, lastR1;

        /** Whether pixels {@code i..i+1, j..j+1} of a grid all lie in {@link #lastBlock}, unclamped. */
        boolean covers(Grid grid, int i, int j) {
            return lastBlock != null && grid.file == lastFile && grid.overview == lastOverview
                    && i >= lastC0 && i < lastC1 && j >= lastR0 && j < lastR1;
        }

        void last(Grid grid, int column, int row, float[] block) {
            Level level = grid.level;
            int size = level.block;
            lastBlock = block;
            lastFile = grid.file;
            lastOverview = grid.overview;
            lastC0 = (column / size) * size;
            lastC1 = Math.min(lastC0 + size, level.width) - 1;
            lastR0 = (row / size) * size;
            lastR1 = Math.min(lastR0 + size, level.height) - 1;
        }

        Recent(int size) {
            keys = new long[size];
            java.util.Arrays.fill(keys, -1);
            blocks = new float[size][];
        }
    }

    /**
     * @param what              what is read, for messages ("REMA elevation")
     * @param datasetId         names the dataset to servers
     * @param base              URI prefix the files are named under
     * @param names             a file's name under {@code base}, from its number
     * @param noData            the value that marks no data
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept, counted as 1 MiB each; smaller blocks are kept by the same memory
     */
    FloatCogs(String what, String datasetId, String threadName, URI base, IntFunction<String> names, float noData,
              Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this(what, datasetId, threadName, base, names, noData, cacheRoot, allowNetwork, maxBlocksInMemory, maxConcurrentTransfers, timeout, 0);
    }

    /**
     * @param skipLevels the finest levels of each file that are never read: their block tables, megabytes in
     *                   the largest files, are left unfetched, and a read of one reads the next coarser
     *                   level that is kept
     */
    FloatCogs(String what, String datasetId, String threadName, URI base, IntFunction<String> names, float noData,
              Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout, int skipLevels) throws IOException {
        this(what, datasetId, threadName, base, names, noData, cacheRoot, allowNetwork,
                maxBlocksInMemory, maxConcurrentTransfers, timeout, skipLevels, null);
    }

    FloatCogs(String what, String datasetId, String threadName, URI base, IntFunction<String> names, float noData,
              Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout,
              int skipLevels, String expectedETag) throws IOException {
        this(what, datasetId, threadName, base, names, null, null, noData, 0, 0, cacheRoot, allowNetwork,
                maxBlocksInMemory, maxConcurrentTransfers, timeout, skipLevels, expectedETag);
    }

    /**
     * @param versions each file's ETag. Such files are all known to exist and to be readable: one that is refused, missing or
     *                 damaged is a server in trouble, so its reads throw {@link MissingTerrainException} and are tried
     *                 again, rather than reading as no data. So do those of one with another ETag, and of no other file.
     * @param placed   whether a file's header puts it on the grid it should be on: one that doesn't is damaged, and not kept
     * @param lowest   the lowest a height can be, and {@code highest} the highest: a block mostly of others is damaged
     */
    FloatCogs(String what, String datasetId, String threadName, URI base, IntFunction<String> names, IntFunction<String> versions,
              BiPredicate<Integer, Header> placed, float noData, float lowest, float highest,
              Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this(what, datasetId, threadName, base, names, Objects.requireNonNull(versions), Objects.requireNonNull(placed), noData, lowest, highest, cacheRoot, allowNetwork,
                maxBlocksInMemory, maxConcurrentTransfers, timeout, 0, null);
    }

    private FloatCogs(String what, String datasetId, String threadName, URI base, IntFunction<String> names, IntFunction<String> versions,
                      BiPredicate<Integer, Header> placed, float noData, float lowest, float highest, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout,
                      int skipLevels, String expectedETag) throws IOException {
        this.versions = versions;
        this.placed = placed;
        this.lowest = lowest;
        this.highest = highest;
        if (skipLevels < 0 || skipLevels > 4) throw new IllegalArgumentException("Unsupported " + what + " levels skipped: " + skipLevels);
        this.skipLevels = skipLevels;
        this.what = what;
        this.base = Objects.requireNonNull(base);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException(what + " base URI must end with /");
        if (maxBlocksInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid " + what + " source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.names = names;
        this.noData = noData;
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.maxBlocksInMemory = maxBlocksInMemory;
        this.files = new RangeFiles(what, datasetId, threadName, maxConcurrentTransfers, timeout, RangeFiles.MAX_FALLBACK_BYTES, expectedETag);
    }

    /** One overview of one file: where its pixels lie and where each block is. */
    record Level(int width, int height, int block, long[] offsets, long[] counts) {}
    record Header(Level[] levels, double x0, double y0, double pixelX, double pixelY, boolean bigEndian, int predictor, boolean compressed, boolean zstd) {
        static final Header MISSING = new Header(new Level[0], 0, 0, 0, 0, false, 1, true, false);
        static final Header FORBIDDEN = new Header(new Level[0], 0, 0, 0, 0, false, 1, true, false);
        int overviews() { return levels.length; }
    }
    /** An overview of the file that holds a point. */
    record Grid(int file, int overview, Header header, Level level, double pixelX, double pixelY) {}

    /** Reads for one caller on one thread, such as one tile, as {@link #grid}, {@link #metres} and {@link #coverage} do. */
    Reader reader() { return new Reader(); }

    /**
     * Keeps the last file's header and the last few blocks at hand, so reads that stay in them, as a
     * tile's pixels do, skip the shared caches. Not for use across threads.
     */
    final class Reader {
        // A tile at a corner of the blocks meets four at each of the two overviews it reads.
        private final Recent recent = new Recent(8);
        private final Map<Long, Grid> wanted = new java.util.HashMap<>();
        // Neighbouring pixels nearly always share a block, so most of them skip the map.
        private long lastWanted = -1;
        // The pixels of the block lastWanted names, or wantFile -1: corners inside it are noted already.
        private int wantFile = -1, wantOverview, wantC0, wantC1, wantR0, wantR1;
        private int file = -1;
        private Header header;
        // This file's overviews as asked for, each its shape for any point inside the image (null where it has none).
        private final Grid[] shapes = new Grid[8];
        private final boolean[] shaped = new boolean[8];

        Reader() { recent.held = new ConcurrentHashMap<>(); }

        Grid grid(int file, int overview, double x, double y) {
            if (overview < 0) throw new IllegalArgumentException("Unsupported " + what + " overview " + overview);
            if (!Double.isFinite(x) || !Double.isFinite(y)) return null;
            if (file != this.file) {
                header = header(file);
                this.file = file;
                java.util.Arrays.fill(shaped, false);
            }
            if (!FAST_READ || overview >= shaped.length) return FloatCogs.grid(header, file, overview, x, y);
            if (!shaped[overview]) {
                shapes[overview] = shape(header, file, overview);
                shaped[overview] = true;
            }
            Grid shape = shapes[overview];
            return shape != null && inside(header, x, y) ? shape : null;
        }

        double metres(Grid grid, double x, double y) { return FloatCogs.this.metres(grid, x, y, recent); }

        double coverage(Grid grid, double x, double y) { return FloatCogs.this.coverage(grid, x, y, recent); }

        /** Notes the blocks {@link #coverage} reads at {@code x, y}, for {@link #load}. */
        void wantCoverage(Grid grid, double x, double y) { want(grid, x, y, true); }

        /** Notes the blocks {@link #metres} reads at {@code x, y}, for {@link #load}. */
        void wantMetres(Grid grid, double x, double y) { want(grid, x, y, false); }

        private void want(Grid grid, double x, double y, boolean every) {
            double fx = (x - grid.header.x0) / grid.pixelX - 0.5, fy = (grid.header.y0 - y) / grid.pixelY - 0.5;
            int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
            double tx = fx - i, ty = fy - j;
            // All four corners in the block noted last: each would be skipped below.
            if (FAST_READ && wantFile == grid.file && wantOverview == grid.overview && i >= wantC0 && i < wantC1 && j >= wantR0 && j < wantR1) return;
            for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
                // metres skips corners of no weight; so does this.
                if (!every && (di == 0 ? 1 - tx : tx) * (dj == 0 ? 1 - ty : ty) == 0) continue;
                long key = key(grid, index(grid, i + di, j + dj));
                if (key == lastWanted) continue;
                lastWanted = key;
                wanted.putIfAbsent(key, grid);
                if (FAST_READ) {
                    Level level = grid.level;
                    int size = level.block;
                    int column = Math.max(0, Math.min(level.width - 1, i + di)), row = Math.max(0, Math.min(level.height - 1, j + dj));
                    wantFile = grid.file;
                    wantOverview = grid.overview;
                    wantC0 = (column / size) * size;
                    wantC1 = Math.min(wantC0 + size, level.width) - 1;
                    wantR0 = (row / size) * size;
                    wantR1 = Math.min(wantR0 + size, level.height) - 1;
                }
            }
        }

        /** Notes the blocks that hold a rectangle of a grid's pixels, columns {@code left} up to {@code right} and rows {@code top} up to {@code bottom}. */
        void wantPixels(Grid grid, int left, int top, int right, int bottom) {
            int size = grid.level.block;
            for (int row = top / size; row * size < bottom; row++) for (int column = left / size; column * size < right; column++)
                wanted.putIfAbsent(key(grid, index(grid, column * size, row * size)), grid);
        }

        /** Copies that rectangle as the file has it, no data and all, its first pixel to {@code at} and each row {@code stride} after the one before. */
        void pixels(Grid grid, int left, int top, int right, int bottom, float[] out, int at, int stride) {
            int size = grid.level.block;
            for (int row = top / size; row * size < bottom; row++) for (int column = left / size; column * size < right; column++) {
                int index = index(grid, column * size, row * size);
                long key = key(grid, index);
                float[] block = recent.held.get(key);
                if (block == null) block = block(grid, index, key);
                int from = Math.max(left, column * size), to = Math.min(right, (column + 1) * size);
                for (int j = Math.max(top, row * size); j < Math.min(bottom, (row + 1) * size); j++)
                    System.arraycopy(block, (j - row * size) * size + from - column * size, out, at + (j - top) * stride + from - left, to - from);
            }
        }

        /**
         * Loads the blocks noted since the last call all at once, each on its own thread, so a tile
         * that needs several waits for the slowest rather than for each in turn, and holds them until
         * this reader is dropped.
         */
        void load() {
            java.util.List<Runnable> loads = new java.util.ArrayList<>();
            for (var entry : wanted.entrySet()) {
                long key = entry.getKey();
                if (recent.held.containsKey(key)) continue;
                Grid grid = entry.getValue();
                loads.add(() -> recent.held.put(key, block(grid, (int) (key & 0xFFFFF), key)));
            }
            wanted.clear();
            lastWanted = -1;
            wantFile = -1;
            if (loads.size() == 1) loads.get(0).run();
            else if (!loads.isEmpty()) RangeFiles.all(loads);
        }
    }

    /** Loads the headers of files all at once, as {@link #load} does blocks. */
    void headers(java.util.Collection<Integer> files) {
        java.util.List<Runnable> loads = new java.util.ArrayList<>();
        for (int file : files) {
            CompletableFuture<Header> known = headers.get(file);
            // A header that fails here is asked for again, and reported, by the read that needs it.
            if (known == null || !known.isDone()) loads.add(() -> { try { header(file); } catch (RuntimeException later) { } });
        }
        if (loads.size() == 1) loads.get(0).run();
        else if (!loads.isEmpty()) RangeFiles.all(loads);
    }

    /** The block of a grid holding a pixel, its edges standing in for pixels past them. */
    private static int index(Grid grid, int column, int row) {
        Level level = grid.level;
        column = Math.max(0, Math.min(level.width - 1, column));
        row = Math.max(0, Math.min(level.height - 1, row));
        int size = level.block, across = Math.ceilDiv(level.width, size);
        return (row / size) * across + column / size;
    }

    private static long key(Grid grid, int index) { return (long) grid.file << 24 | (long) grid.overview << 20 | index; }

    /**
     * An overview of a file, if the file exists and its image holds {@code x, y} (in the file's own
     * coordinates); null otherwise. A small file holds fewer overviews; its coarsest stands in for
     * the rest.
     */
    Grid grid(int file, int overview, double x, double y) {
        if (overview < 0) throw new IllegalArgumentException("Unsupported " + what + " overview " + overview);
        if (!Double.isFinite(x) || !Double.isFinite(y)) return null;
        return grid(header(file), file, overview, x, y);
    }

    private static Grid grid(Header header, int file, int overview, double x, double y) {
        Grid shape = shape(header, file, overview);
        return shape != null && inside(header, x, y) ? shape : null;
    }

    /** Whether {@code x, y} lies in a file's image. */
    private static boolean inside(Header header, double x, double y) {
        Level full = header.levels[0];
        double right = header.x0 + header.pixelX * full.width, bottom = header.y0 - header.pixelY * full.height;
        return !(x < header.x0 || x >= right || y > header.y0 || y <= bottom);
    }

    /** An overview of a file as {@link #grid} gives it for any point inside the image, or null where the file has none. */
    private static Grid shape(Header header, int file, int overview) {
        if (header.levels.length == 0) return null;
        overview = Math.min(overview, header.levels.length - 1);
        // A level skipped stands in for nothing: the next coarser one is read.
        while (header.levels[overview].offsets == null && overview < header.levels.length - 1) overview++;
        Level level = header.levels[overview], full = header.levels[0];
        if (level.offsets == null) return null;
        // Overviews are rounded up, so their pixels span the full image a little unevenly; GDAL
        // places them by the ratio of sizes.
        return new Grid(file, overview, header, level, header.pixelX * full.width / level.width, header.pixelY * full.height / level.height);
    }

    /** The value at {@code x, y}, bilinear over the grid's valid pixels; NaN where there is no data. */
    double metres(Grid grid, double x, double y) { return metres(grid, x, y, recent.get()); }

    private double metres(Grid grid, double x, double y, Recent cache) {
        double fx = (x - grid.header.x0) / grid.pixelX - 0.5, fy = (grid.header.y0 - y) / grid.pixelY - 0.5;
        int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
        double tx = fx - i, ty = fy - j, sum = 0, weights = 0;
        boolean near = FAST_READ && cache.covers(grid, i, j);
        int size = grid.level.block, at = near ? (j - cache.lastR0) * size + i - cache.lastC0 : 0;
        for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
            double w = (di == 0 ? 1 - tx : tx) * (dj == 0 ? 1 - ty : ty);
            if (w == 0) continue;
            float v = near ? cache.lastBlock[at + dj * size + di] : pixel(grid, i + di, j + dj, cache);
            if (v == noData || !Float.isFinite(v)) continue;
            sum += w * v;
            weights += w;
        }
        return weights > 1e-9 ? sum / weights : Double.NaN;
    }

    /**
     * The share of the grid that holds data around {@code x, y}, bilinear between pixel centres: 1
     * inside the data, 0 outside, a ramp one pixel wide at its edge.
     */
    double coverage(Grid grid, double x, double y) { return coverage(grid, x, y, recent.get()); }

    private double coverage(Grid grid, double x, double y, Recent cache) {
        double fx = (x - grid.header.x0) / grid.pixelX - 0.5, fy = (grid.header.y0 - y) / grid.pixelY - 0.5;
        int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
        double tx = fx - i, ty = fy - j, share = 0;
        boolean near = FAST_READ && cache.covers(grid, i, j);
        int size = grid.level.block, at = near ? (j - cache.lastR0) * size + i - cache.lastC0 : 0;
        for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
            float v = near ? cache.lastBlock[at + dj * size + di] : pixel(grid, i + di, j + dj, cache);
            if (v != noData && Float.isFinite(v)) share += (di == 0 ? 1 - tx : tx) * (dj == 0 ? 1 - ty : ty);
        }
        return share;
    }

    private float pixel(Grid grid, int column, int row, Recent cache) {
        Level level = grid.level;
        column = Math.max(0, Math.min(level.width - 1, column));
        row = Math.max(0, Math.min(level.height - 1, row));
        int size = level.block, across = Math.ceilDiv(level.width, size);
        int index = (row / size) * across + column / size;
        long key = (long) grid.file << 24 | (long) grid.overview << 20 | index;
        float[] block = null;
        for (int k = 0; k < cache.keys.length; k++) if (cache.keys[k] == key) { block = cache.blocks[k]; break; }
        if (block == null) {
            if (cache.held != null) block = cache.held.get(key);
            if (block == null) block = block(grid, index, key);
            cache.keys[cache.next] = key;
            cache.blocks[cache.next] = block;
            cache.next = (cache.next + 1) % cache.keys.length;
        }
        if (FAST_READ) cache.last(grid, column, row, block);
        return block[(row % size) * size + column % size];
    }

    private float[] block(Grid grid, int index, long key) {
        synchronized (memory) {
            float[] hit = memory.get(key);
            if (hit != null) return hit;
        }
        return files.singleFlight(inFlight, key, () -> {
            // A thread that missed the cache just as another finished this block finds it here, not decoding it again.
            synchronized (memory) {
                float[] hit = memory.get(key);
                if (hit != null) return hit;
            }
            float[] decoded = readBlock(grid, index);
            synchronized (memory) {
                float[] was = memory.put(key, decoded);
                memoryBytes += decoded.length * 4L - (was == null ? 0 : was.length * 4L);
                trimMemory();
            }
            return decoded;
        }, what + " block");
    }

    /** Drops decoded blocks down to the budget, a quarter of it while memory is short. */
    private void shedMemory() {
        synchronized (memory) { trimMemory(); }
    }

    private void trimMemory() {
        long budget = (long) MemoryPressure.scaled(maxBlocksInMemory) << 20;
        var iterator = memory.entrySet().iterator();
        while (memoryBytes > budget && memory.size() > 1 && iterator.hasNext()) {
            memoryBytes -= iterator.next().getValue().length * 4L;
            iterator.remove();
        }
    }

    /** Package-private for tests: adjusts the in-memory TTL for HTTP 403 negative caching. */
    void setForbiddenTtlNanos(long ttlNanos) {
        this.forbiddenTtlNanos = Math.max(0L, ttlNanos);
    }

    /** Package-private for tests: as when every pause after a refusal is over. */
    void forgetRefusals() { forbiddenUntil.clear(); }

    private boolean isForbiddenCached(int file) {
        Long until = forbiddenUntil.get(file);
        if (until == null) return false;
        if (System.nanoTime() - until < 0) return true;
        forbiddenUntil.remove(file, until);
        return false;
    }

    private void rememberForbidden(int file) {
        long now = System.nanoTime();
        if (forbiddenUntil.size() >= MAX_FORBIDDEN_ENTRIES) {
            forbiddenUntil.entrySet().removeIf(e -> now - e.getValue() >= 0);
            if (forbiddenUntil.size() >= MAX_FORBIDDEN_ENTRIES) forbiddenUntil.clear();
        }
        forbiddenUntil.put(file, now + forbiddenTtlNanos);
    }

    private Header header(int file) {
        // Asked for every pixel read: a header already read is returned at once, without naming the file.
        CompletableFuture<Header> known = headers.get(file);
        if (known != null && known.isDone() && !known.isCompletedExceptionally()) return known.join();
        if (versions == null && isForbiddenCached(file)) {
            Path cached = cached(names.apply(file), ".header");
            if (cached == null || !Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) return Header.MISSING;
        }
        CompletableFuture<Header> mine = new CompletableFuture<>(), shared = headers.putIfAbsent(file, mine);
        if (shared == null) {
            try {
                Header loaded = readHeader(file);
                if (loaded == Header.FORBIDDEN) {
                    mine.complete(Header.MISSING);
                    // Do not pin 403 forever in headers: rely on forbiddenUntil so it self-heals after TTL.
                    headers.remove(file, mine);
                } else {
                    mine.complete(loaded);
                }
            } catch (Throwable failure) {
                files.failures.incrementAndGet();
                mine.completeExceptionally(failure);
                // A failed header is retried by the next caller.
                headers.remove(file, mine);
            }
            shared = mine;
        }
        return files.await(shared, what + " header " + names.apply(file));
    }

    private Path cached(String name, String suffix) {
        return cacheRoot == null ? null : cacheRoot.resolve(name.replace(".tif", "") + suffix);
    }

    private RangeFiles.FetchResult fetch(int file, long offset, int length) throws IOException, InterruptedException {
        URI uri = base.resolve(names.apply(file));
        return versions == null ? files.fetchResult(uri, offset, length) : files.fetchResult(uri, offset, length, versions.apply(file));
    }

    /** The header of a file known to exist: read, or the terrain that needs it waits. */
    private Header readKnownHeader(int file) throws IOException, InterruptedException {
        String name = names.apply(file);
        Path cached = cached(name, ".header");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Header header = CogHeader.parse(Pieces.of(DiskCache.read(cached)), skipLevels, true);
                if (!placed.test(file, header)) throw new IOException("not on its grid");
                files.diskHits.incrementAndGet();
                return header;
            } catch (IOException | RuntimeException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        if (!allowNetwork) throw new MissingTerrainException(what + " " + name + " not cached and network access is disabled");
        Pieces pieces = new Pieces();
        List<long[]> parts = new ArrayList<>();
        long offset = 0;
        int length = HEADER_BYTES;
        String trouble = "damaged";
        RangeFiles.FetchResult refused = null;
        // A directory, its arrays and its georeferencing may each lie elsewhere.
        for (int part = 0; part < 16; part++) {
            RangeFiles.FetchResult read = fetchKnown(file, offset, length);
            if (!read.isOk()) {
                trouble = "refused";
                refused = read;
                break;
            }
            pieces.add(offset, read.bytes());
            parts.add(new long[] {offset, length});
            try {
                Header header = CogHeader.parse(pieces, skipLevels, true);
                if (!placed.test(file, header)) throw new IOException("not on its grid");
                accepted(name, parts);
                if (cached != null) DiskCache.save(cached, pieces.bytes());
                return header;
            } catch (HeaderTooShort need) {
                // Asked for already, and not sent: asking again would gain nothing.
                if (need.offset >= offset && need.offset + need.length <= offset + length) {
                    trouble = "cut short";
                    break;
                }
                offset = need.offset;
                length = (int) Math.min(Math.max(need.length, HEADER_BYTES), MAX_HEADER_BYTES + 1);
                if (offset < 0 || need.length > MAX_HEADER_BYTES || pieces.size() + length > MAX_HEADER_BYTES * 4L) break;
            } catch (IOException | RuntimeException damaged) {
                trouble = "damaged: " + damaged.getMessage();
                break;
            }
        }
        String message = what + " " + name + " is " + trouble;
        throw pause(file, refused != null ? files.missing(base.resolve(name), offset, length, refused, message) : files.wrong(base.resolve(name), offset, length, message));
    }

    /** Part of a file known to exist, whose failure leaves that file alone for a while. */
    private RangeFiles.FetchResult fetchKnown(int file, long offset, int length) throws IOException, InterruptedException {
        Long until = forbiddenUntil.get(file);
        if (until != null && System.nanoTime() - until < 0) throw new MissingTerrainException(what + " " + names.apply(file) + " was refused a moment ago", troubles.get(file));
        try {
            return fetch(file, offset, length);
        } catch (MissingTerrainException failed) {
            throw pause(file, failed);
        }
    }

    private MissingTerrainException pause(int file, MissingTerrainException why) {
        if (why.trouble() != null) troubles.put(file, why.trouble()); else troubles.remove(file);
        forbiddenUntil.put(file, System.nanoTime() + Math.min(forbiddenTtlNanos, REFUSED_NANOS));
        return why;
    }

    /** Every part a header was read from has come: another may still be missing, as a block is. */
    private void accepted(String name, List<long[]> parts) {
        for (long[] part : parts) files.accepted(base.resolve(name), part[0], part[1]);
    }

    private Header readHeader(int file) throws IOException, InterruptedException {
        if (versions != null) return readKnownHeader(file);
        String name = names.apply(file);
        Path cached = cached(name, ".header"), missing = cached(name, ".none");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Header header = CogHeader.parse(Pieces.of(DiskCache.read(cached)), skipLevels);
                forbiddenUntil.remove(file);
                files.diskHits.incrementAndGet();
                return header;
            } catch (IOException | RuntimeException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        boolean legacyNone = false;
        if (missing != null && Files.exists(missing)) {
            if (RangeFiles.isConfirmedNotFoundMarker(missing) || !allowNetwork) return Header.MISSING;
            // Legacy 0-byte (or unversioned) .none file: revalidate once online.
            legacyNone = true;
        }
        if (!allowNetwork) throw new MissingTerrainException(what + " " + name + " not cached and network access is disabled");
        if (isForbiddenCached(file)) return Header.FORBIDDEN;
        RangeFiles.FetchResult startResult = fetch(file, 0, HEADER_BYTES);
        if (startResult.isNotFound()) {
            if (missing != null) DiskCache.save(missing, RangeFiles.CONFIRMED_NOT_FOUND_MARKER);
            files.without(base.resolve(name), null);
            return Header.MISSING;
        }
        if (startResult.isForbidden()) {
            // Preserve any legacy .none marker for future offline sessions; record 403 strictly in memory.
            rememberForbidden(file);
            files.without(base.resolve(name), null);
            return Header.FORBIDDEN;
        }
        Pieces pieces = new Pieces();
        pieces.add(0, startResult.bytes());
        List<long[]> parts = new ArrayList<>();
        parts.add(new long[] {0, HEADER_BYTES});
        // Directories and their arrays may lie anywhere in the file, even at its end: each part the
        // parse finds it lacks is fetched where it lies, and the parse runs again.
        while (true) {
            try {
                Header header = CogHeader.parse(pieces, skipLevels);
                accepted(name, parts);
                forbiddenUntil.remove(file);
                if (legacyNone && missing != null) Files.deleteIfExists(missing);
                if (cached != null) DiskCache.save(cached, pieces.bytes());
                return header;
            } catch (UnsupportedFile unsupported) {
                // The same for every read: a file laid out in a way this cannot read is no data, so
                // tiles about it ease off its edge as at any edge of the data, rather than each failing.
                // Not marked on disk, so a later version that reads it fetches it again.
                TerrariumTileSource.warnOnce(what + " " + name, "Cannot read " + what + " " + name + "; leaving it out", unsupported);
                files.without(base.resolve(name), null);
                return Header.MISSING;
            } catch (HeaderTooShort need) {
                int length = (int) Math.max(need.length, HEADER_BYTES);
                if (need.offset < 0 || need.length > MAX_HEADER_BYTES || pieces.size() + length > MAX_HEADER_BYTES * 4L) {
                    TerrariumTileSource.warnOnce(what + " " + name, "Cannot read " + what + " " + name + "; leaving it out", need);
                    files.without(base.resolve(name), null);
                    return Header.MISSING;
                }
                RangeFiles.FetchResult moreResult = fetch(file, need.offset, length);
                if (moreResult.isForbidden()) {
                    throw files.missing(base.resolve(name), need.offset, length, moreResult, what + " " + name + " temporarily forbidden while reading header (HTTP 403)");
                }
                byte[] more = moreResult.isOk() ? moreResult.bytes() : null;
                // A file that ends before its own header says is as unreadable however often it is asked for.
                if (more == null || more.length < need.length) {
                    TerrariumTileSource.warnOnce(what + " " + name, "Cannot read " + what + " " + name + ": it ends before its header does; leaving it out", need);
                    files.without(base.resolve(name), null);
                    return Header.MISSING;
                }
                pieces.add(need.offset, more);
                parts.add(new long[] {need.offset, length});
            }
        }
    }

    private float[] readBlock(Grid grid, int index) throws IOException, InterruptedException {
        String name = names.apply(grid.file);
        Path cached = cached(name, "/" + grid.overview + "/" + index + ".lzw");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                float[] decoded = checked(decode(DiskCache.read(cached), grid));
                files.diskHits.incrementAndGet();
                return decoded;
            } catch (IOException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        long offset = grid.level.offsets[index], count = grid.level.counts[index];
        if (offset == 0 || count == 0) {
            float[] empty = new float[grid.level.block * grid.level.block];
            java.util.Arrays.fill(empty, noData);
            return empty;
        }
        if (count > MAX_BLOCK_BYTES) throw new MissingTerrainException("Oversized " + what + " block in " + name);
        if (!allowNetwork) throw new MissingTerrainException(what + " block of " + name + " not cached and network access is disabled");
        RangeFiles.FetchResult result = versions == null ? fetch(grid.file, offset, (int) count) : fetchKnown(grid.file, offset, (int) count);
        byte[] raw = result.isOk() ? result.bytes() : null;
        float[] decoded;
        try {
            String message = what + " block of " + name + " is missing";
            if (raw == null || raw.length != count) throw files.missing(base.resolve(name), offset, count, result, message);
            decoded = files.accept(base.resolve(name), offset, count, message, raw, bytes -> checked(decode(bytes, grid)));
        } catch (MissingTerrainException useless) {
            throw versions != null ? pause(grid.file, useless) : useless;
        }
        if (cached != null) DiskCache.save(cached, raw);
        return decoded;
    }

    /** A block of a dataset whose range is known, as it is; one mostly of heights outside it is refused, before either cache has it. */
    private float[] checked(float[] block) throws IOException {
        if (versions == null) return block;
        int heights = 0, damaged = 0;
        for (float v : block) {
            if (v == noData) continue;
            if (v >= lowest && v <= highest) heights++;
            else damaged++;
        }
        if (damaged > heights && damaged > block.length / 100) throw new IOException(damaged + " heights that can't be");
        return block;
    }

    static float[] decode(byte[] raw, Grid grid) throws IOException {
        if (grid.header.zstd) return CogBlocks.zstd(raw, grid.level.block, grid.header.bigEndian, grid.header.predictor);
        return CogBlocks.decode(raw, grid.level.block, grid.header.bigEndian, grid.header.predictor, grid.header.compressed);
    }

    /** A file this cannot read whatever is fetched of it. */
    static final class UnsupportedFile extends IOException {
        UnsupportedFile(String message) { super(message); }
    }

    /** A part of the header not read yet: {@code length} bytes from {@code offset}. */
    static final class HeaderTooShort extends IOException {
        final long offset, length;

        HeaderTooShort(long offset, long length) {
            super("Header needs bytes " + offset + " to " + (offset + length) + ", not read yet");
            this.offset = offset;
            this.length = length;
        }
    }

    Stats stats() {
        int resident;
        synchronized (memory) { resident = memory.size(); }
        return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get(), resident);
    }

    record Stats(long downloads, long diskHits, long failures, int residentBlocks) {}

    @Override public void close() { files.close(); }
}
