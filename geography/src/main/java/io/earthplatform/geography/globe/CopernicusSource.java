package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.ClassicTiff.HeaderTooShort;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.zip.DataFormatException;

import static io.earthplatform.geography.globe.ClassicTiff.array;
import static io.earthplatform.geography.globe.ClassicTiff.scalar;

/**
 * Global elevation from the Copernicus DEM GLO-30, dataset id {@code copernicus-glo30-v1}: a
 * surface model from the TanDEM-X mission, in metres above the EGM2008 geoid, with the sea at
 * exactly 0 m and lakes and rivers flattened to their water level.
 *
 * <p>The source is the public AWS Open Data bucket: one cloud-optimised GeoTIFF of 32-bit floats
 * per 1 x 1 degree square, 3600 rows by 3600 columns at the equator and fewer columns toward the
 * poles, tiled in 1024-pixel deflated blocks with three halving overviews. Squares of open ocean
 * have no file. Only the header and the blocks a caller touches are fetched, with HTTP range
 * requests, and both are kept in an optional disk cache, so a world regenerates from the same
 * bytes offline. Callers block; use it from generation workers.
 */
public final class CopernicusSource implements AutoCloseable {
    public static final String DATASET_ID = "copernicus-glo30-v1";
    public static final URI AWS_COPERNICUS = URI.create("https://copernicus-dem-30m.s3.amazonaws.com/");
    /** The notice the licence asks for wherever the data reaches the public adapted or modified (Article 6 b). */
    public static final String ATTRIBUTION = "produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 "
            + "provided under COPERNICUS by the European Union and ESA; all rights reserved";
    /** Coarsest overview: pixels 8 times the full resolution. */
    public static final int MAX_OVERVIEW = 3;
    /** Full-resolution rows per degree. */
    public static final int ROWS_PER_DEGREE = 3600;
    private static final int HEADER_BYTES = 16384, MAX_HEADER_BYTES = 1 << 20, MAX_BLOCK_BYTES = 8 << 20;
    static final long FORBIDDEN_TTL_NANOS = TimeUnit.MINUTES.toNanos(10);
    private static final int MAX_FORBIDDEN_ENTRIES = 16_384;
    /**
     * Instance-scoped, bounded in-memory TTL negative cache for HTTP 403 responses (keyed by
     * integer square): keeps public S3 open-ocean missing-key 403s fast with zero URI allocations
     * and no cross-instance poisoning, while allowing transient 403s to self-heal after TTL.
     */
    private final ConcurrentHashMap<Integer, Long> forbiddenUntil = new ConcurrentHashMap<>();
    private volatile long forbiddenTtlNanos = FORBIDDEN_TTL_NANOS;
    private final URI base;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final int maxBlocksInMemory;
    private final RangeFiles files;
    private final Map<Integer, CompletableFuture<Header>> headers = new ConcurrentHashMap<>();
    private final LruMap<Long, Block> memory = new LruMap<>(32);
    private final Map<Long, CompletableFuture<Block>> inFlight = new ConcurrentHashMap<>();
    /** The blocks each thread read last, so seam reads skip the shared synchronized LRU. */
    private final ThreadTiles<Block> recent = new ThreadTiles<>(8);
    /** Times this thread was told a square has no file only because the server refused it. */
    private final ThreadLocal<long[]> refused = ThreadLocal.withInitial(() -> new long[1]);

    /**
     * A decoded block, cut to the part inside the image: {@code width} metres to a row, {@link #STRIP} rows to an array.
     * In one array a whole block is a few bytes over 4 MiB, for which Java's collector sets aside two 4 MiB regions of
     * memory and leaves most of the second empty.
     */
    private record Block(int width, float[][] strips) implements ThreadTiles.Sized {
        @Override public long bytes() {
            long bytes = 0;
            for (float[] strip : strips) bytes += ThreadTiles.bytes(strip);
            return bytes;
        }
    }
    /**
     * Rows in one array of a block: a quarter of a MiB at the usual width. The collector sets memory aside for an array of
     * over half a region, and with 2 GB a region is 1 MiB: twice the rows would be over it by the array's header.
     */
    static final int STRIP_BITS = 6, STRIP = 1 << STRIP_BITS;

    /**
     * @param base              URI prefix the files are named under
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept (each up to 4 MiB)
     */
    public CopernicusSource(URI base, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.base = Objects.requireNonNull(base);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("Copernicus base URI must end with /");
        if (maxBlocksInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid Copernicus source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.maxBlocksInMemory = maxBlocksInMemory;
        this.files = new RangeFiles("Copernicus elevation", DATASET_ID, "earth-copernicus-io", maxConcurrentTransfers, timeout);
    }

    /**
     * How often this thread has read a square as having no file on the strength of a 403 alone, which may heal. Work
     * between two equal answers read only squares that stand as they were: there, or confirmed to have no file.
     */
    long refused() { return refused.get()[0]; }

    /** Whether the degree square holding a point has a file; squares of open ocean have none. */
    public boolean covers(double latitude, double longitude) {
        longitude = wrap(longitude);
        return header(square(south(latitude), (int) Math.floor(longitude))).levels.length > 0;
    }

    /** Pixels across and down the degree square holding a point at an overview, or null where it has no file. */
    int[] size(double latitude, double longitude, int overview) {
        Header header = header(square(south(latitude), (int) Math.floor(wrap(longitude))));
        if (header.levels.length == 0) return null;
        Level level = header.levels[overview];
        return new int[]{level.width, level.height};
    }

    /**
     * Metres at a latitude and longitude, bilinear between pixel centres at an overview (0 for full
     * resolution, each step halving it, up to {@value #MAX_OVERVIEW}), reaching into the squares
     * around at the edges; NaN where the square has no file. A neighbouring square with no file is
     * open sea, 0 m.
     */
    public double metres(double latitude, double longitude, int overview) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported Copernicus overview " + overview);
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude)) throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        longitude = wrap(longitude);
        int south = south(latitude), west = (int) Math.floor(longitude);
        Header header = header(square(south, west));
        if (header.levels.length == 0) return Double.NaN;
        Level level = header.levels[overview];
        double fy = (south + 1 - latitude) * level.height - 0.5, fx = (longitude - west) * level.width - 0.5;
        int y0 = (int) Math.floor(fy), x0 = (int) Math.floor(fx);
        double ty = fy - y0, tx = fx - x0;
        double v00, v01, v10, v11;
        if (y0 >= 0 && x0 >= 0 && y0 + 1 < level.height && x0 + 1 < level.width) {
            v00 = pixel(south, west, overview, level, y0, x0); v01 = pixel(south, west, overview, level, y0, x0 + 1);
            v10 = pixel(south, west, overview, level, y0 + 1, x0); v11 = pixel(south, west, overview, level, y0 + 1, x0 + 1);
        } else {
            v00 = spill(south, west, overview, level, y0, x0); v01 = spill(south, west, overview, level, y0, x0 + 1);
            v10 = spill(south, west, overview, level, y0 + 1, x0); v11 = spill(south, west, overview, level, y0 + 1, x0 + 1);
        }
        return (v00 * (1 - tx) + v01 * tx) * (1 - ty) + (v10 * (1 - tx) + v11 * tx) * ty;
    }

    /**
     * A pixel of a square by row and column, either of which may lie past its edge: then the
     * nearest pixel to that place in the square there, whose columns may be fewer or more.
     */
    private double spill(int south, int west, int overview, Level level, int row, int column) {
        if (row >= 0 && column >= 0 && row < level.height && column < level.width) return pixel(south, west, overview, level, row, column);
        double latitude = south + 1 - (row + 0.5) / level.height, longitude = west + (column + 0.5) / level.width;
        if (latitude >= 90 || latitude <= -90) return pixel(south, west, overview, level, Math.max(0, Math.min(level.height - 1, row)), Math.max(0, Math.min(level.width - 1, column)));
        longitude = wrap(longitude);
        int s = south(latitude), w = (int) Math.floor(longitude);
        Header header = header(square(s, w));
        if (header.levels.length == 0) return 0;
        Level there = header.levels[overview];
        int r = (int) Math.max(0, Math.min(there.height - 1, Math.floor((s + 1 - latitude) * there.height)));
        int c = (int) Math.max(0, Math.min(there.width - 1, Math.floor((longitude - w) * there.width)));
        return pixel(s, w, overview, there, r, c);
    }

    private float pixel(int south, int west, int overview, Level level, int row, int column) {
        int square = square(south, west);
        int blockRow = row / level.tileHeight, blockColumn = column / level.tileWidth;
        long key = blockKey(square, overview, blockRow, blockColumn);
        ThreadTiles.Slots<Block> cached = recent.mine();
        Block block = cached.get(key);
        if (block == null) {
            block = block(square, overview, level, blockRow, blockColumn);
            cached.put(key, block);
        }
        int y = row - blockRow * level.tileHeight;
        return block.strips[y >> STRIP_BITS][(y & STRIP - 1) * block.width + column - blockColumn * level.tileWidth];
    }

    // Files and blocks -----------------------------------------------------------------------------

    /** One file's overview: its size, block size and where each block is. */
    private record Level(int width, int height, int tileWidth, int tileHeight, long[] offsets, long[] counts) {}
    private record Header(Level[] levels, boolean deflate, boolean predicted, boolean bigEndian) {
        static final Header MISSING = new Header(new Level[0], false, false, false);
        static final Header FORBIDDEN = new Header(new Level[0], false, false, false);
    }

    private static int south(double latitude) { return Math.min(89, (int) Math.floor(latitude)); }
    private static int square(int south, int west) { return (south + 90) * 1000 + (west + 180); }
    private static int south(int square) { return square / 1000 - 90; }
    private static int west(int square) { return square % 1000 - 180; }
    private static long blockKey(int square, int overview, int row, int column) {
        return (long) square << 32 | (long) overview << 28 | (long) row << 14 | column;
    }

    static String name(int south, int west) {
        return String.format(Locale.ROOT, "Copernicus_DSM_COG_10_%s%02d_00_%s%03d_00_DEM",
                south < 0 ? "S" : "N", Math.abs(south), west < 0 ? "W" : "E", Math.abs(west));
    }

    private Block block(int square, int overview, Level level, int row, int column) {
        long key = blockKey(square, overview, row, column);
        synchronized (memory) {
            Block hit = memory.get(key);
            if (hit != null) return hit;
        }
        Header header = header(square);
        int across = Math.ceilDiv(level.width, level.tileWidth), index = row * across + column;
        Block held = recent.held(key);
        Block decoded = held != null ? held
                : files.singleFlight(inFlight, key, () -> readBlock(square, overview, index, row, column, header, level), "Copernicus elevation block");
        synchronized (memory) {
            memory.putAndTrim(key, decoded, maxBlocksInMemory);
        }
        return decoded;
    }

    /** Package-private for tests: adjusts the in-memory TTL for HTTP 403 negative caching. */
    void setForbiddenTtlNanos(long ttlNanos) {
        this.forbiddenTtlNanos = Math.max(0L, ttlNanos);
    }

    private boolean isForbiddenCached(int square) {
        Long until = forbiddenUntil.get(square);
        if (until == null) return false;
        if (System.nanoTime() - until < 0) return true;
        forbiddenUntil.remove(square, until);
        return false;
    }

    private void rememberForbidden(int square) {
        long now = System.nanoTime();
        if (forbiddenUntil.size() >= MAX_FORBIDDEN_ENTRIES) {
            forbiddenUntil.entrySet().removeIf(e -> now - e.getValue() >= 0);
            if (forbiddenUntil.size() >= MAX_FORBIDDEN_ENTRIES) forbiddenUntil.clear();
        }
        forbiddenUntil.put(square, now + forbiddenTtlNanos);
    }

    private Header header(int square) {
        Header header = known(square);
        if (header == Header.FORBIDDEN) refused.get()[0]++;
        return header;
    }

    /** A square's header, {@link Header#FORBIDDEN} while a 403 is believed, which reads as {@link Header#MISSING} does. */
    private Header known(int square) {
        CompletableFuture<Header> known = headers.get(square);
        // Every read asks for its square's header: skip the wait once it is in.
        if (known != null && known.isDone() && !known.isCompletedExceptionally()) return known.join();
        if (isForbiddenCached(square)) {
            Path cached = cacheRoot == null ? null : cacheRoot.resolve(name(south(square), west(square)) + ".header");
            if (cached == null || !Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) return Header.FORBIDDEN;
        }
        CompletableFuture<Header> mine = new CompletableFuture<>(), shared = headers.putIfAbsent(square, mine);
        if (shared == null) {
            try {
                Header loaded = readHeader(square);
                mine.complete(loaded);
                if (loaded == Header.FORBIDDEN) {
                    // Do not pin 403 forever in headers: rely on forbiddenUntil so it self-heals after TTL.
                    headers.remove(square, mine);
                }
            } catch (Throwable failure) {
                files.failures.incrementAndGet();
                mine.completeExceptionally(failure);
                // A failed header is retried by the next caller.
                headers.remove(square, mine);
            }
            shared = mine;
        }
        return files.await(shared, "Copernicus elevation header " + name(south(square), west(square)));
    }

    private URI uri(String name) { return base.resolve(name + "/" + name + ".tif"); }

    private Header readHeader(int square) throws IOException, InterruptedException {
        String name = name(south(square), west(square));
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(name + ".header");
        Path missing = cacheRoot == null ? null : cacheRoot.resolve(name + ".none");
        // Check local disk .header cache first before applying any negative-cache or network logic.
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Header header = parse(DiskCache.read(cached));
                forbiddenUntil.remove(square);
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
        if (!allowNetwork) {
            throw new MissingTerrainException("Copernicus elevation " + name + " not cached and network access is disabled");
        }
        if (isForbiddenCached(square)) return Header.FORBIDDEN;
        URI target = uri(name);
        int size = HEADER_BYTES;
        while (true) {
            RangeFiles.FetchResult result = files.fetchResult(target, 0, size);
            if (result.isNotFound()) {
                if (missing != null) DiskCache.save(missing, RangeFiles.CONFIRMED_NOT_FOUND_MARKER);
                files.without(target, null);
                return Header.MISSING;
            }
            if (result.isForbidden()) {
                if (size > HEADER_BYTES) throw files.missing(target, 0, size, result, "Copernicus elevation " + name + " temporarily forbidden while reading header (HTTP 403)");
                // Keep newly observed 403s strictly in memory and preserve any legacy .none marker for future offline sessions.
                rememberForbidden(square);
                files.without(target, null);
                return Header.FORBIDDEN;
            }
            byte[] bytes = result.bytes();
            try {
                Header header = parse(bytes);
                files.accepted(target, 0, size);
                forbiddenUntil.remove(square);
                if (legacyNone && missing != null) Files.deleteIfExists(missing);
                if (cached != null) DiskCache.save(cached, bytes);
                return header;
            } catch (HeaderTooShort tooShort) {
                if (bytes.length < size || size >= MAX_HEADER_BYTES) throw files.wrong(target, 0, size, "Unreadable Copernicus header " + name);
                size *= 4;
            } catch (IOException | RuntimeException unsound) {
                throw files.wrong(target, 0, size, "Unreadable Copernicus header " + name + ": " + unsound);
            }
        }
    }

    private Block readBlock(int square, int overview, int index, int row, int column, Header header, Level level) throws IOException, InterruptedException {
        String name = name(south(square), west(square));
        int width = Math.min(level.tileWidth, level.width - column * level.tileWidth), height = Math.min(level.tileHeight, level.height - row * level.tileHeight);
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(name + "/" + overview + "/" + index + ".z");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                byte[] raw = DiskCache.read(cached);
                Block decoded = new Block(width, decode(raw, header, level, width, height));
                files.diskHits.incrementAndGet();
                return decoded;
            } catch (IOException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        if (index >= level.offsets.length) throw new MissingTerrainException("Copernicus block outside " + name);
        long offset = level.offsets[index], count = level.counts[index];
        // An empty block is all sea.
        if (offset == 0 || count == 0) return new Block(width, strips(width, height));
        if (count > MAX_BLOCK_BYTES) throw new MissingTerrainException("Oversized Copernicus block in " + name);
        if (!allowNetwork) throw new MissingTerrainException("Copernicus block of " + name + " not cached and network access is disabled");
        String message = "Copernicus block of " + name + " is missing";
        byte[] raw = files.fetchNeeded(uri(name), offset, (int) count, message);
        Block decoded = files.accept(uri(name), offset, count, message, raw, bytes -> new Block(width, decode(bytes, header, level, width, height)));
        if (cached != null) DiskCache.save(cached, raw);
        return decoded;
    }

    /** Arrays for a block, {@link #STRIP} rows in each and the rest in the last. */
    static float[][] strips(int width, int height) {
        float[][] strips = new float[Math.ceilDiv(height, STRIP)][];
        for (int i = 0; i < strips.length; i++) strips[i] = new float[width * Math.min(STRIP, height - i * STRIP)];
        return strips;
    }

    /**
     * A block's metres, cut to {@code width} x {@code height}, in {@link #strips}. With the floating-point predictor
     * each row holds its values' bytes as four planes, most significant first, each byte stored as
     * its difference from the byte before it along the row.
     */
    static float[][] decode(byte[] raw, Header header, Level level, int width, int height) throws IOException {
        int rowBytes = level.tileWidth * 4, size = rowBytes * level.tileHeight;
        byte[] bytes;
        if (!header.deflate) {
            if (raw.length != size) throw new IOException("Unexpected Copernicus block size");
            bytes = raw;
        } else {
            try {
                bytes = new byte[size];
                if (Deflate.inflate(raw, bytes) != size) throw new IOException("Short Copernicus block");
            } catch (DataFormatException malformed) {
                throw new IOException("Malformed Copernicus block", malformed);
            }
        }
        float[][] strips = strips(width, height);
        int tw = level.tileWidth;
        for (int y = 0; y < height; y++) {
            int at = y * rowBytes, to = (y & STRIP - 1) * width;
            float[] metres = strips[y >> STRIP_BITS];
            if (header.predicted) {
                for (int i = 1; i < rowBytes; i++) bytes[at + i] += bytes[at + i - 1];
                for (int x = 0; x < width; x++)
                    metres[to + x] = Float.intBitsToFloat((bytes[at + x] & 0xFF) << 24 | (bytes[at + tw + x] & 0xFF) << 16
                            | (bytes[at + 2 * tw + x] & 0xFF) << 8 | bytes[at + 3 * tw + x] & 0xFF);
            } else {
                ByteBuffer row = ByteBuffer.wrap(bytes).order(header.bigEndian ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
                for (int x = 0; x < width; x++) metres[to + x] = row.getFloat(at + 4 * x);
            }
        }
        return strips;
    }

    /** Reads the image file directories of a tiled 32-bit float single-band TIFF: the image and its overviews. */
    static Header parse(byte[] bytes) throws IOException {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        if (bytes.length < 8) throw new HeaderTooShort();
        in.order(bytes[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        if (in.getShort(2) != 42) throw new IOException("Not a classic TIFF");
        long next = Integer.toUnsignedLong(in.getInt(4));
        java.util.List<Level> levels = new java.util.ArrayList<>();
        boolean deflate = true, predicted = false;
        while (next != 0 && levels.size() <= MAX_OVERVIEW) {
            if (next + 2 > bytes.length) throw new HeaderTooShort();
            int entries = Short.toUnsignedInt(in.getShort((int) next));
            if (next + 2 + entries * 12L + 4 > bytes.length) throw new HeaderTooShort();
            int width = 0, height = 0, tileWidth = 0, tileHeight = 0, compression = 1, bits = 32, samples = 1, predictor = 1, format = 1;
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
                    case 339 -> format = (int) scalar(in, at, type);
                    default -> { }
                }
            }
            if (bits != 32 || samples != 1 || format != 3 || (predictor != 1 && predictor != 3) || (compression != 1 && compression != 8 && compression != 32946))
                throw new IOException("Unsupported Copernicus encoding");
            if (width <= 0 || height <= 0 || tileWidth <= 0 || tileHeight <= 0 || tileWidth > 4096 || tileHeight > 4096 || offsets == null || counts == null
                    || offsets.length != counts.length || offsets.length != Math.ceilDiv(width, tileWidth) * Math.ceilDiv(height, tileHeight))
                throw new IOException("Unsupported Copernicus layout");
            deflate = compression != 1;
            predicted = predictor == 3;
            levels.add(new Level(width, height, tileWidth, tileHeight, offsets, counts));
            next = Integer.toUnsignedLong(in.getInt((int) next + 2 + entries * 12));
        }
        if (levels.size() <= MAX_OVERVIEW) throw new IOException("Copernicus file lacks overviews");
        return new Header(levels.toArray(Level[]::new), deflate, predicted, in.order() == ByteOrder.BIG_ENDIAN);
    }

    static double wrap(double longitude) {
        double shifted = longitude + 180;
        if (FAST_WRAP && shifted >= 0 && shifted < 360) {
            // The remainders' own steps, which are exact here: x % 360 is x, and (x + 360) % 360 is (x + 360) - 360
            // while x + 360 stays under 720. Each % costs a division loop, and a tile's weights wrap every pixel.
            double up = shifted + 360;
            if (up < 720) {
                double wrapped = (up - 360) - 180;
                return wrapped == 180 ? -180 : wrapped;
            }
        }
        double wrapped = (shifted % 360 + 360) % 360 - 180;
        return wrapped == 180 ? -180 : wrapped;
    }

    /** Wraps longitudes already in range without the remainders; the same values. Read with the fill's weight flag. */
    private static final boolean FAST_WRAP = !"false".equals(System.getProperty("earthplatform.copernicus.fastWeight"));

    public Stats stats() {
        int resident;
        synchronized (memory) { resident = memory.size(); }
        return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get(), resident);
    }

    public record Stats(long downloads, long diskHits, long failures, int residentBlocks) {}

    @Override public void close() { files.close(); }
}
