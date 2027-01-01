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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.zip.DataFormatException;
import java.util.function.IntSupplier;

import static io.earthplatform.geography.globe.ClassicTiff.array;
import static io.earthplatform.geography.globe.ClassicTiff.scalar;

/**
 * Global land cover from ESA WorldCover 2021 v200, dataset id {@code esa-worldcover-v200}: one
 * class code per pixel of 1/12000 degree (about 10 m), as {@code 10} tree cover, {@code 20}
 * shrubland, {@code 30} grassland, {@code 40} cropland, {@code 50} built-up, {@code 60} bare or
 * sparse vegetation, {@code 70} snow and ice, {@code 80} permanent water, {@code 90} herbaceous
 * wetland, {@code 95} mangroves, {@code 100} moss and lichen, and {@code 0} where there is no data
 * (open ocean has no files at all).
 *
 * <p>The source is the public AWS Open Data bucket: one cloud-optimised GeoTIFF per 3 x 3 degree
 * square, tiled in 1024-pixel deflated blocks with six halving overviews. Only the header and the
 * blocks a caller touches are fetched, with HTTP range requests, and both are kept in an optional
 * disk cache, so a world regenerates from the same bytes offline. Loads are single-flight per
 * block and bounded in concurrency and memory. Callers block; use it from generation workers.
 */
public final class WorldCoverSource implements AutoCloseable {
    public static final String DATASET_ID = "esa-worldcover-v200";
    public static final URI AWS_WORLDCOVER = URI.create("https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/map/");
    public static final String ATTRIBUTION = "ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium (CC BY 4.0)";
    public static final int TREE_COVER = 10, SHRUBLAND = 20, GRASSLAND = 30, CROPLAND = 40, BUILT_UP = 50, BARE = 60,
            SNOW_AND_ICE = 70, WATER = 80, WETLAND = 90, MANGROVES = 95, MOSS_AND_LICHEN = 100, NO_DATA = 0;
    /** Full-resolution pixels per degree. */
    public static final int PIXELS_PER_DEGREE = 12000;
    /** Degrees per file square. */
    public static final int SQUARE = 3;
    /** Coarsest overview: pixels 64 times the full resolution. */
    public static final int MAX_OVERVIEW = 6;
    private static final int HEADER_BYTES = 65536, MAX_HEADER_BYTES = 1 << 20, MAX_BLOCK_BYTES = 4 << 20;

    private final URI base;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final int maxBlocksInMemory;
    private final RangeFiles files;
    /** See {@link #patient()}. */
    private final boolean patient;
    private final Map<Integer, CompletableFuture<Header>> headers;
    private final LruMap<Long, byte[]> memory;
    private final Map<Long, CompletableFuture<byte[]>> inFlight;
    /** Each thread's last block, so reads that stay in one block skip the shared cache. */
    private final ThreadTiles<byte[]> blocks;
    private final ThreadLocal<Last> recent;

    /**
     * The sixteen blocks a thread read last, by four bits of their key: the rules that look round a column
     * read rings of points in other blocks and other overviews between its own, and with more slots
     * remembered each avoids returning to the shared memory LRU and its lock.
     */
    private static final class Last {
        final ThreadTiles.Slots<byte[]> blocks;
        // Adjacent columns share the full-resolution row, even when their overviews differ.
        double latitude = Double.NaN;
        int south;
        long row;
        Last(ThreadTiles.Slots<byte[]> blocks) { this.blocks = blocks; }
    }

    /**
     * @param base              URI prefix the files are named under
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept (each up to 1 MiB)
     */
    public WorldCoverSource(URI base, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.base = Objects.requireNonNull(base);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("WorldCover base URI must end with /");
        if (maxBlocksInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid land cover source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.maxBlocksInMemory = maxBlocksInMemory;
        this.files = new RangeFiles("Land cover", DATASET_ID, "earth-worldcover-io", maxConcurrentTransfers, timeout);
        headers = new ConcurrentHashMap<>();
        memory = new LruMap<>(64);
        inFlight = new ConcurrentHashMap<>();
        ThreadTiles<byte[]> all = blocks = new ThreadTiles<>(16);
        recent = ThreadLocal.withInitial(() -> new Last(all.slots()));
        refusals = new Refusals();
        refusedFiles = new RefusedFiles();
        patient = false;
    }

    private WorldCoverSource(WorldCoverSource same) {
        base = same.base;
        cacheRoot = same.cacheRoot;
        allowNetwork = same.allowNetwork;
        maxBlocksInMemory = same.maxBlocksInMemory;
        files = same.files;
        headers = same.headers;
        memory = same.memory;
        inFlight = same.inFlight;
        blocks = same.blocks;
        recent = same.recent;
        refusals = same.refusals;
        refusedFiles = same.refusedFiles;
        patient = true;
    }

    /**
     * This same source, sharing all it holds, for a world that makes its ground without a refused file for as long as nothing
     * else is known of it: also while the server fails to answer when asked for it again. Through this source itself such a
     * failure is waited for, as any other.
     */
    public WorldCoverSource patient() { return new WorldCoverSource(this); }

    /**
     * The class code at a latitude and longitude, read at an overview (0 for full resolution,
     * each step halving it, up to {@value #MAX_OVERVIEW}); 0 where there is no data.
     */
    public int code(double latitude, double longitude, int overview) { return code(latitude, longitude, overview, false); }

    /**
     * As {@link #code(double, double, int)}, but missing where it has no data only because the server refused the file, as a
     * filtered network does. Such a file is asked for again later. For what is kept once it is made.
     */
    public int certainCode(double latitude, double longitude, int overview) { return code(latitude, longitude, overview, true); }

    private int code(double latitude, double longitude, int overview, boolean certain) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported WorldCover overview " + overview);
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude)) throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        longitude = wrap(longitude);
        Last cached = recent.get();
        if (cached.latitude != latitude) {
            int south = Math.floorDiv((int) Math.floor(latitude), SQUARE) * SQUARE;
            if (south >= 90) south = 90 - SQUARE;
            cached.row = Math.min((long) SQUARE * PIXELS_PER_DEGREE - 1,
                    Math.max(0, (long) ((south + SQUARE - latitude) * PIXELS_PER_DEGREE)));
            cached.south = south;
            cached.latitude = latitude;
        }
        int south = cached.south, west = Math.floorDiv((int) Math.floor(longitude), SQUARE) * SQUARE;
        int square = square(south, west);
        // Pixel in the full-resolution grid of this square, rows from its north edge.
        double fx = (longitude - west) * PIXELS_PER_DEGREE;
        long full = (long) SQUARE * PIXELS_PER_DEGREE;
        // Overviews are rounded down, so the last full-resolution pixels fold into the last overview pixel.
        long last = (full >> overview) - 1;
        long px = Math.min(last, Math.min(full - 1, (long) fx) >> overview), py = Math.min(last, cached.row >> overview);
        long key = blockKey(square, overview, (int) (py >> 10), (int) (px >> 10));
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 60);
        byte[] block = cached.blocks.get(slot, key);
        if (block == null) {
            block = block(square, overview, (int) (py >> 10), (int) (px >> 10), certain);
            if (block == REFUSED_BLOCK) {
                // Not remembered: the file may be there when the server is asked again.
                if (certain) throw HostBackoff.refused(base.resolve(name(south, west)), 0, HEADER_BYTES, "Land cover");
                return NO_DATA;
            }
            cached.blocks.put(slot, key, block);
        }
        if (block.length == 0) return NO_DATA;
        return block[(int) ((py & 1023) << 10 | (px & 1023))] & 0xFF;
    }

    /**
     * Vectorized raw-block scan over a geographic box at one overview: returns {@code stopCode} as
     * soon as any pixel equals it, the uniform class code ({@code >= 0}) if every pixel in the box
     * has that same class, {@code -1} if multiple non-{@code stopCode} classes appear, or
     * {@link Integer#MIN_VALUE} when the box crosses the antimeridian or poles and should fall back.
     */
    public int scanBox(double south, double west, double north, double east, int overview, int stopCode) {
        if (overview < 0 || overview > MAX_OVERVIEW || !(south <= north) || !(west <= east)
                || south < -89.99 || north > 89.99 || west < -180.0 || east >= 180.0) {
            return Integer.MIN_VALUE;
        }
        long full = (long) SQUARE * PIXELS_PER_DEGREE;
        long last = (full >> overview) - 1;
        int sqSouth0 = Math.floorDiv((int) Math.floor(south), SQUARE) * SQUARE;
        int sqSouth1 = Math.floorDiv((int) Math.floor(north), SQUARE) * SQUARE;
        int sqWest0 = Math.floorDiv((int) Math.floor(west), SQUARE) * SQUARE;
        int sqWest1 = Math.floorDiv((int) Math.floor(east), SQUARE) * SQUARE;
        int seen = -2;
        for (int sqS = sqSouth0; sqS <= sqSouth1; sqS += SQUARE) {
            if (sqS >= 90) continue;
            double latLo = Math.max(south, sqS);
            double latHi = Math.min(north, Math.nextDown((double) (sqS + SQUARE)));
            if (latHi < latLo) continue;
            long py0 = Math.min(last, Math.min(full - 1, Math.max(0L, (long) ((sqS + SQUARE - latHi) * PIXELS_PER_DEGREE))) >> overview);
            long py1 = Math.min(last, Math.min(full - 1, Math.max(0L, (long) ((sqS + SQUARE - latLo) * PIXELS_PER_DEGREE))) >> overview);
            int br0 = (int) (py0 >> 10), br1 = (int) (py1 >> 10);
            for (int sqW = sqWest0; sqW <= sqWest1; sqW += SQUARE) {
                double lonLo = Math.max(west, sqW);
                double lonHi = Math.min(east, Math.nextDown((double) (sqW + SQUARE)));
                if (lonHi < lonLo) continue;
                long px0 = Math.min(last, Math.min(full - 1, Math.max(0L, (long) ((lonLo - sqW) * PIXELS_PER_DEGREE))) >> overview);
                long px1 = Math.min(last, Math.min(full - 1, Math.max(0L, (long) ((lonHi - sqW) * PIXELS_PER_DEGREE))) >> overview);
                int bc0 = (int) (px0 >> 10), bc1 = (int) (px1 >> 10);
                int sq = square(sqS, sqW);
                for (int br = br0; br <= br1; br++) {
                    int r0 = Math.max(0, (int) (py0 - ((long) br << 10)));
                    int r1 = Math.min(1023, (int) (py1 - ((long) br << 10)));
                    for (int bc = bc0; bc <= bc1; bc++) {
                        byte[] blk = block(sq, overview, br, bc);
                        if (blk.length == 0) {
                            if (stopCode == NO_DATA) return NO_DATA;
                            if (seen == -2) seen = NO_DATA;
                            else if (seen != NO_DATA) seen = -1;
                            continue;
                        }
                        int c0 = Math.max(0, (int) (px0 - ((long) bc << 10)));
                        int c1 = Math.min(1023, (int) (px1 - ((long) bc << 10)));
                        for (int r = r0; r <= r1; r++) {
                            int rowBase = r << 10;
                            for (int c = c0; c <= c1; c++) {
                                int code = blk[rowBase | c] & 0xFF;
                                if (code == stopCode) return stopCode;
                                if (seen == -2) seen = code;
                                else if (seen != code) seen = -1;
                            }
                        }
                    }
                }
            }
        }
        return seen;
    }

    /**
     * The full-resolution classes over a grid of latitudes and longitudes, row by row into
     * {@code out}, as {@link #code} at overview 0 gives each: each row's pixel row and each column's
     * pixel column are worked out once, and a block is looked up only where the grid crosses into it.
     */
    public void codes(double[] latitudes, double[] longitudes, byte[] out) {
        long full = (long) SQUARE * PIXELS_PER_DEGREE;
        int[] wests = new int[longitudes.length], columns = new int[longitudes.length];
        for (int i = 0; i < longitudes.length; i++) {
            if (!Double.isFinite(longitudes[i])) throw new IllegalArgumentException("Invalid longitude " + longitudes[i]);
            double longitude = wrap(longitudes[i]);
            int west = Math.floorDiv((int) Math.floor(longitude), SQUARE) * SQUARE;
            wests[i] = west;
            columns[i] = (int) Math.min(full - 1, (long) ((longitude - west) * PIXELS_PER_DEGREE));
        }
        for (int j = 0; j < latitudes.length; j++) {
            double latitude = latitudes[j];
            if (!(Math.abs(latitude) <= 90)) throw new IllegalArgumentException("Invalid latitude " + latitude);
            int south = Math.floorDiv((int) Math.floor(latitude), SQUARE) * SQUARE;
            if (south >= 90) south = 90 - SQUARE;
            int row = (int) Math.min(full - 1, Math.max(0, (long) ((south + SQUARE - latitude) * PIXELS_PER_DEGREE)));
            int base = (row & 1023) << 10, at = j * longitudes.length;
            byte[] block = null;
            int blockWest = Integer.MIN_VALUE, blockColumn = -1;
            for (int i = 0; i < longitudes.length; i++) {
                int column = columns[i];
                if (wests[i] != blockWest || column >> 10 != blockColumn) {
                    blockWest = wests[i];
                    blockColumn = column >> 10;
                    block = block(square(south, blockWest), 0, row >> 10, blockColumn);
                }
                out[at + i] = block.length == 0 ? (byte) NO_DATA : block[base | column & 1023];
            }
        }
    }

    /** Loads every block an area needs at an overview, several at a time, so later reads never wait. */
    public void prefetch(double south, double west, double north, double east, int overview) {
        if (overview < 0 || overview > MAX_OVERVIEW) throw new IllegalArgumentException("Unsupported WorldCover overview " + overview);
        double first = wrap(west), last = wrap(east);
        south = Math.max(-89.99, south);
        north = Math.min(89.99, north);
        int sqWest = Math.floorDiv((int) Math.floor(first), SQUARE) * SQUARE, sqEast = Math.floorDiv((int) Math.floor(last), SQUARE) * SQUARE;
        // Across the date line the east lies west of the west; and a box round the whole world ends where it began.
        if (sqEast < sqWest || last < first || east - west >= 360) sqEast += 360;
        // File by file, for the last blocks of each are cut short.
        long end = ((long) SQUARE * PIXELS_PER_DEGREE >> overview) - 1;
        List<Runnable> loads = new ArrayList<>();
        for (int sqS = Math.floorDiv((int) Math.floor(south), SQUARE) * SQUARE; sqS <= north; sqS += SQUARE) {
            int row0 = north < sqS + SQUARE ? blockOf(sqS + SQUARE - north, end, overview) : 0;
            int row1 = south > sqS ? blockOf(sqS + SQUARE - south, end, overview) : (int) (end >> 10);
            for (int sqW = sqWest; sqW <= sqEast; sqW += SQUARE) {
                int square = square(sqS, sqW >= 180 ? sqW - 360 : sqW);
                int column0 = sqW == sqWest ? blockOf(first - sqW, end, overview) : 0;
                int column1 = sqW == sqEast ? blockOf(last - (sqW >= 180 ? sqW - 360 : sqW), end, overview) : (int) (end >> 10);
                for (int r = row0; r <= row1; r++) for (int c = column0; c <= column1; c++) {
                    int row = r, column = c;
                    loads.add(() -> block(square, overview, row, column));
                }
            }
        }
        RangeFiles.all(loads);
    }

    /** The block, by row or by column, that holds the pixel so many degrees from a file's north or west edge. */
    private static int blockOf(double degrees, long end, int overview) {
        return (int) (Math.clamp((long) (degrees * PIXELS_PER_DEGREE) >> overview, 0, end) >> 10);
    }

    /** Loads the blocks that hold these places, a latitude and a longitude each, several at a time. */
    public void prefetch(List<double[]> points, int overview) {
        List<Runnable> loads = new ArrayList<>(points.size());
        for (double[] p : points) loads.add(() -> code(p[0], p[1], overview));
        RangeFiles.all(loads);
    }

    // Files and blocks -----------------------------------------------------------------------------

    /** One file's header: per overview, its size, block size and where each block is. */
    private record Level(int width, int height, int tileWidth, int tileHeight, long[] offsets, long[] counts) {}
    private record Header(Level[] levels, boolean deflate) {
        static final Header MISSING = new Header(new Level[0], false);
        /** Nothing for now: the server refused the file, which it may well have. */
        static final Header REFUSED = new Header(new Level[0], false);
    }
    /** What every block of a refused file is. */
    private static final byte[] REFUSED_BLOCK = new byte[0];
    private final Refusals refusals;

    /**
     * A file whose server refused it whole, so that {@link #code} finds no data anywhere in it. As a test it says whether the file is
     * lacking still: once it has said no it goes on saying no, and it holds nothing of the source.
     */
    public static final class RefusedFile implements java.util.function.BooleanSupplier {
        private final int south, west;
        private volatile boolean answered;

        private RefusedFile(int south, int west) {
            this.south = south;
            this.west = west;
        }

        /** Whether the file covers a place, or comes as near to it as so many degrees of latitude and longitude. */
        public boolean near(double latitude, double longitude, double latitudes, double longitudes) {
            double east = longitude - west + longitudes;
            return latitude >= south - latitudes && latitude <= south + SQUARE + latitudes && east - 360 * Math.floor(east / 360) <= SQUARE + 2 * longitudes;
        }

        @Override public boolean getAsBoolean() { return !answered; }
    }

    /** The files refused whole and not answered for since. Apart from {@link Refusals}, which also counts parts of files: those are waited for. */
    private static final class RefusedFiles {
        volatile java.util.List<RefusedFile> now = java.util.List.of();

        synchronized void refused(int square) {
            for (RefusedFile file : now) if (square(file.south, file.west) == square) return;
            var more = new java.util.ArrayList<>(now);
            more.add(new RefusedFile(south(square), west(square)));
            now = java.util.List.copyOf(more);
        }

        void answered(int square) { if (!now.isEmpty()) take(square); }

        private synchronized void take(int square) {
            for (RefusedFile file : now) if (square(file.south, file.west) == square) {
                file.answered = true;
                now = now.stream().filter(other -> other != file).toList();
                return;
            }
        }
    }
    private final RefusedFiles refusedFiles;

    /**
     * The files refused whole that have not been answered for since; the very same list until one is added or taken out. One is taken
     * out once {@link #arrivalCounter} has moved for it, and before anyone can read it.
     */
    public java.util.List<RefusedFile> refusedFiles() { return refusedFiles.now; }

    private static int square(int south, int west) { return (south + 90) * 1000 + (west + 180); }
    private static int south(int square) { return square / 1000 - 90; }
    private static int west(int square) { return square % 1000 - 180; }
    private static long blockKey(int square, int overview, int row, int column) {
        return (long) square << 32 | (long) overview << 28 | (long) row << 14 | column;
    }

    static String name(int south, int west) {
        return String.format(Locale.ROOT, "ESA_WorldCover_10m_2021_v200_%s%02d%s%03d_Map.tif",
                south < 0 ? "S" : "N", Math.abs(south), west < 0 ? "W" : "E", Math.abs(west));
    }

    private byte[] block(int square, int overview, int row, int column) { return block(square, overview, row, column, false); }

    /** @param patient whether a file that was refused is left alone until its wait is over */
    private byte[] block(int square, int overview, int row, int column, boolean patient) {
        Header header = header(square);
        if (header == Header.REFUSED) return REFUSED_BLOCK;
        if (header.levels.length == 0) return new byte[0];
        Level level = header.levels[overview];
        int across = Math.ceilDiv(level.width, level.tileWidth);
        int index = row * across + column;
        if (index < 0 || index >= level.offsets.length) return new byte[0];
        long key = blockKey(square, overview, row, column);
        synchronized (memory) {
            byte[] hit = memory.get(key);
            if (hit != null) return hit;
        }
        byte[] held = blocks.held(key);
        byte[] decoded = held != null ? held : files.singleFlight(inFlight, key, () -> {
            try {
                byte[] read = readBlock(square, overview, index, header, level, patient);
                // Before anyone can read it: whoever asks once the count has moved waits for this.
                refusals.answered(square, key);
                return read;
            }
            catch (MissingTerrainException missing) { throw refusals.failed(square, key, missing); }
        }, "land cover block");
        synchronized (memory) {
            memory.putAndTrim(key, decoded, maxBlocksInMemory);
        }
        return decoded;
    }

    private Header header(int square) {
        // Read already, nearly always: no name to spell and nothing to wait for.
        CompletableFuture<Header> have = headers.get(square);
        if (have != null && have.isDone() && !have.isCompletedExceptionally()) {
            Header header = have.join();
            if (header != Header.REFUSED) return header;
            // Kept until its wait is over, so all who ask meanwhile get the same answer.
            if (refusals.waits(square)) return header;
            headers.remove(square, have);
        }
        // Asked for in vain since it was refused: that is all that is known of it until the next question. It was not on disk
        // when it was refused, and one that comes ends the wait. Not kept, for those who do wait.
        if (patient && refusals.waits(square)) return Header.REFUSED;
        CompletableFuture<Header> mine = new CompletableFuture<>(), shared = headers.putIfAbsent(square, mine);
        if (shared == null) {
            try {
                Header read = readHeader(square);
                if (read != Header.REFUSED) {
                    refusals.answered(square, Refusals.HEAD);
                    refusedFiles.answered(square);
                }
                mine.complete(read);
            }
            catch (Throwable thrown) {
                Throwable failure = thrown instanceof MissingTerrainException missing ? refusals.failed(square, Refusals.HEAD, missing) : thrown;
                files.failures.incrementAndGet();
                mine.completeExceptionally(failure);
                // A failed header is retried by the next caller.
                headers.remove(square, mine);
            }
            shared = mine;
        }
        return files.await(shared, "land cover header " + name(south(square), west(square)));
    }

    private Header readHeader(int square) throws IOException, InterruptedException {
        String name = name(south(square), west(square));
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
        if (!allowNetwork) throw new MissingTerrainException("Land cover " + name + " not cached and network access is disabled");
        int size = HEADER_BYTES;
        while (true) {
            URI file = base.resolve(name);
            RangeFiles.FetchResult answer = files.fetchOrMarkResult(file, 0, size, missing);
            if (answer.isNotFound()) {
                files.without(file, null);
                return Header.MISSING;
            }
            if (!answer.isOk()) {
                // Those who cannot do without it (see certainCode) wait for as long as it is refused.
                files.without(file, HostBackoff.Why.REFUSED);
                refusals.refused(square, Refusals.HEAD);
                refusedFiles.refused(square);
                return Header.REFUSED;
            }
            byte[] bytes = answer.bytes();
            try {
                Header header = parse(bytes);
                files.accepted(file, 0, size);
                if (cached != null) DiskCache.save(cached, bytes);
                return header;
            } catch (HeaderTooShort tooShort) {
                if (bytes.length < size || size >= MAX_HEADER_BYTES) throw files.wrong(file, 0, size, "Unreadable land cover header " + name);
                size *= 4;
            } catch (IOException | RuntimeException unsound) {
                throw files.wrong(file, 0, size, "Unreadable land cover header " + name + ": " + unsound);
            }
        }
    }

    private byte[] readBlock(int square, int overview, int index, Header header, Level level, boolean patient) throws IOException, InterruptedException {
        String name = name(south(square), west(square));
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(name.replace(".tif", "") + "/" + overview + "/" + index + ".z");
        byte[] raw = null;
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                // Read inside the guard: the cache trim, or another game sharing the folder, can take the file first.
                raw = DiskCache.read(cached);
                byte[] decoded = decode(raw, header, level);
                files.diskHits.incrementAndGet();
                return decoded;
            } catch (IOException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        long offset = level.offsets[index], count = level.counts[index];
        // An empty block is all no-data.
        if (offset == 0 || count == 0) return new byte[level.tileWidth * level.tileHeight];
        if (count > MAX_BLOCK_BYTES) throw new MissingTerrainException("Oversized land cover block in " + name);
        if (!allowNetwork) throw new MissingTerrainException("Land cover block of " + name + " not cached and network access is disabled");
        if (patient && refusals.waits(square)) throw HostBackoff.refused(base.resolve(name), offset, count, "Land cover");
        String message = "Land cover block of " + name + " is missing";
        raw = files.fetchNeeded(base.resolve(name), offset, (int) count, message);
        byte[] decoded = files.accept(base.resolve(name), offset, count, message, raw, bytes -> decode(bytes, header, level));
        if (cached != null) DiskCache.save(cached, raw);
        return decoded;
    }

    private static byte[] decode(byte[] raw, Header header, Level level) throws IOException {
        int size = level.tileWidth * level.tileHeight;
        if (!header.deflate) {
            if (raw.length != size) throw new IOException("Unexpected land cover block size");
            return raw;
        }
        try {
            byte[] out = new byte[size];
            if (Deflate.inflate(raw, out) != size) throw new IOException("Short land cover block");
            return out;
        } catch (DataFormatException malformed) {
            throw new IOException("Malformed land cover block", malformed);
        }
    }

    /** Reads the image file directories of a tiled 8-bit single-band TIFF: the image and its overviews. */
    static Header parse(byte[] bytes) throws IOException {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        if (bytes.length < 8) throw new HeaderTooShort();
        in.order(bytes[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        if (in.getShort(2) != 42) throw new IOException("Not a classic TIFF");
        long next = Integer.toUnsignedLong(in.getInt(4));
        java.util.List<Level> levels = new java.util.ArrayList<>();
        boolean deflate = true;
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
            if (bits != 8 || samples != 1 || predictor != 1 || (compression != 1 && compression != 8 && compression != 32946))
                throw new IOException("Unsupported land cover encoding");
            if (width <= 0 || height <= 0 || tileWidth != 1024 || tileHeight != 1024 || offsets == null || counts == null || offsets.length != counts.length
                    || offsets.length != Math.ceilDiv(width, tileWidth) * Math.ceilDiv(height, tileHeight))
                throw new IOException("Unsupported land cover layout");
            deflate = compression != 1;
            levels.add(new Level(width, height, tileWidth, tileHeight, offsets, counts));
            next = Integer.toUnsignedLong(in.getInt((int) next + 2 + entries * 12));
        }
        if (levels.size() <= MAX_OVERVIEW) throw new IOException("Land cover file lacks overviews");
        return new Header(levels.toArray(Level[]::new), deflate);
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

    /** Tells how many files the server refused have since been answered for: what was made without one is made anew when this moves. */
    public IntSupplier arrivalCounter() { return refusals.arrivalCounter(); }

    /** Asks again, in the background, for every refused file whose wait is over. */
    public void askRefused() {
        refusals.ask((square, piece) -> {
            if (piece == Refusals.HEAD) header(square);
            else block(square, (int) (piece >> 28) & 15, (int) (piece >> 14) & 0x3FFF, (int) piece & 0x3FFF);
        });
    }

    /** For tests: as when the wait after every refusal is over. */
    void forgetRefusals() {
        files.forgetRefusals();
        refusals.pass(RangeFiles.FORBIDDEN_TTL_NANOS);
    }

    @Override public void close() { files.close(); }
}
