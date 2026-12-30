package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

/**
 * Building heights anywhere on Earth from DLR's World Settlement Footprint 3D, version 2, dataset id
 * {@value #DATASET_ID}: the average height of the buildings in each cell of 2.8 arc-seconds (about
 * 90 m), from 84 degrees north to 56 degrees south. It reads one global BigTIFF of about 2 GB with
 * range requests: the header once, then for the 512-cell tiles (about 0.4 degrees) a caller touches,
 * their bytes, neighbours in a row together, and the pieces of the two block tables that list them
 * (1024 entries, 12 KB together). The whole tables (3.8 MB) are never downloaded.
 *
 * <p>Three answers are kept apart. A height in metres, which may be 0. No data, where the map has no
 * value: an empty result, or NaN in {@link Heights}. Unreadable, when the server is out, answers
 * badly, or the piece is not cached offline: {@link MissingTerrainException}. Only pieces that were
 * read and decoded whole are cached, so an outage is never remembered as data.
 *
 * <p>The disk cache folder is named by the dataset, the file's address and its ETag, so another
 * edition never reads this one's pieces. Callers block; use it from worker threads.
 */
public final class BuildingHeightSource implements AutoCloseable {
    public static final String DATASET_ID = "wsf3d-v02-building-height";
    /** DLR's own download, listed at {@code https://download.geoservice.dlr.de/WSF3D/files/global/}. */
    public static final URI DLR_WSF3D = URI.create("https://download.geoservice.dlr.de/WSF3D/files/global/WSF3D_V02_BuildingHeight.tif");
    /** The edition this reads: the file of 4 November 2024, 2,142,396,344 bytes. */
    public static final String DLR_ETAG = "\"67286c19-7fb25fb8\"";
    /** To be shown wherever these heights, or anything made from them, are used (CC BY 4.0). */
    public static final String ATTRIBUTION = "World Settlement Footprint (WSF) 3D Building Height © DLR, "
            + "CC BY 4.0 (Esch et al. 2022), https://creativecommons.org/licenses/by/4.0/";
    /** Most cells along one side of an {@link #area} (about 0.8 degrees of this map). */
    public static final int MAX_AREA_CELLS = 1024;

    private static final int HEADER_BLOCK = 1 << 14, MAX_HEADER_BLOCKS = 8;
    private static final int TILE_MAGIC = 0x45504854, HEADER_MAGIC = 0x45504848, INDEX_MAGIC = 0x45504849;
    private static final long HEADER_KEY = -1;
    /** Table entries read and kept together: 8 KB of offsets and 4 KB of sizes in DLR's file. */
    private static final int PIECE_ENTRIES = 1024;
    /** Most bytes of neighbouring tiles asked for in one range, and the most unused between two of them. */
    private static final int MAX_RUN_BYTES = 4 << 20, MAX_GAP = 64;
    private static final String INTERRUPTED = "Interrupted while reading building heights";

    private final URI file;
    private final Path cache;
    private final boolean allowNetwork;
    private final int maxTilesInMemory;
    private final RangeFiles files;
    private final AtomicBoolean warned = new AtomicBoolean(), certificateWarned = new AtomicBoolean();
    private final LruMap<Long, Piece> pieces = new LruMap<>(16);
    private final Map<Long, CompletableFuture<Piece>> pieceLoads = new ConcurrentHashMap<>();
    private final LruMap<Long, float[]> memory = new LruMap<>(16);
    private final Map<Long, CompletableFuture<float[]>> tileLoads = new ConcurrentHashMap<>();
    private final Map<Long, CompletableFuture<HeightTiff>> headerLoads = new ConcurrentHashMap<>();
    /** When a piece that could not be read may be asked for again: by tile, {@code -1} the header, below that table pieces. */
    private final Map<Long, Long> failedUntil = new ConcurrentHashMap<>();
    /** How long a failed piece is left alone, so a caller asking column by column does not hammer the host. */
    long retryNanos = TimeUnit.SECONDS.toNanos(30);
    /**
     * Longest pause for the whole file after its server answers with an error, and after it says that the file is not
     * there or not for us. The map is one file, so {@link HostBackoff}, which wants several to fail, never sees that.
     */
    private static final long LONGEST_PAUSE = TimeUnit.MINUTES.toNanos(5), LONGEST_REFUSAL = TimeUnit.HOURS.toNanos(1);
    private final Object pausing = new Object();
    private int refusals;
    private long pausedUntil;
    private volatile HeightTiff header;

    /**
     * Cells of the map over an area, rows from the north, each row from the west; NaN where the map has
     * no value. Cells are the map's own: {@code firstColumn} and {@code firstRow} number the north-west
     * one from the map's corner at {@code mapWest}, {@code mapNorth}. An area across the line where the
     * map's columns start again holds {@code split} columns up to it, then those from {@code nextColumn};
     * otherwise {@code split} is the width.
     */
    public record Heights(double mapWest, double mapNorth, double cellWidth, double cellHeight,
                          long firstColumn, long firstRow, int split, long nextColumn,
                          int width, int height, float[] metres) {
        /** The west edge of the first column. */
        public double west() { return cellWest(0); }

        /** The west edge of a column. */
        public double cellWest(int x) {
            Objects.checkIndex(x, width);
            long column = x < split ? firstColumn + x : nextColumn + x - split;
            return wrap(mapWest + column * cellWidth);
        }

        /** The north edge of the first row. */
        public double north() { return mapNorth - firstRow * cellHeight; }

        /** The cell at a column and row. */
        public float cell(int x, int y) {
            Objects.checkIndex(x, width);
            Objects.checkIndex(y, height);
            return metres[y * width + x];
        }

        /**
         * The cell covering a place inside the area, or NaN outside it. The same cell as
         * {@link BuildingHeightSource#metres} reads for that place.
         */
        public float at(double latitude, double longitude) {
            if (!Double.isFinite(latitude) || !Double.isFinite(longitude)) return Float.NaN;
            long column = column(mapWest, cellWidth, longitude), y = row(mapNorth, cellHeight, latitude) - firstRow;
            long x = column - firstColumn;
            if (x < 0 || x >= split) {
                long past = column - nextColumn;
                x = past >= 0 && past < width - split ? split + past : -1;
            }
            return x < 0 || y < 0 || y >= height ? Float.NaN : metres[(int) (y * width + x)];
        }
    }

    public record Stats(long requests, long diskHits, long failures) {}

    /** The DLR map, cached under {@code cacheRoot}. */
    public static BuildingHeightSource wsf3d(Path cacheRoot, boolean allowNetwork) throws IOException {
        return new BuildingHeightSource(DLR_WSF3D, DLR_ETAG, cacheRoot, allowNetwork, 8, 1, Duration.ofSeconds(20));
    }

    /**
     * @param file             the GeoTIFF's address
     * @param expectedETag     the one edition to accept, a strong ETag
     * @param cacheRoot        optional disk cache directory, or null for memory only
     * @param allowNetwork     false reads only the disk cache
     * @param maxTilesInMemory decoded tiles kept (1 MiB each at 512 cells a side)
     */
    public BuildingHeightSource(URI file, String expectedETag, Path cacheRoot, boolean allowNetwork,
                                int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.file = Objects.requireNonNull(file);
        Objects.requireNonNull(expectedETag, "An edition must be pinned, or two could be mixed");
        if (expectedETag.isBlank() || expectedETag.startsWith("W/")) throw new IllegalArgumentException("Not a strong ETag: " + expectedETag);
        if (maxTilesInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero())
            throw new IllegalArgumentException("Invalid building height source budget");
        this.cache = cacheRoot == null ? null : cacheRoot.resolve(edition(file, expectedETag));
        if (cache != null) Files.createDirectories(cache);
        this.allowNetwork = allowNetwork;
        this.maxTilesInMemory = maxTilesInMemory;
        // A server that ignores Range would send the whole file, so nothing past one byte of a 200 is accepted.
        this.files = new RangeFiles("Building height", DATASET_ID, "earth-height-io", maxConcurrentTransfers, timeout, 1, expectedETag, true);
    }

    /** The height at a place in metres, empty where the map has no value. */
    public OptionalDouble metres(double latitude, double longitude) {
        check(latitude, longitude);
        HeightTiff tiff = header();
        long x = column(tiff.west(), tiff.cellWidth(), longitude), y = row(tiff.north(), tiff.cellHeight(), latitude);
        if (x >= tiff.width() || y < 0 || y >= tiff.height()) return OptionalDouble.empty();
        float[] tile = tile(tiff, y / tiff.tileHeight() * tiff.tilesAcross() + x / tiff.tileWidth());
        float metres = tile[(int) (y % tiff.tileHeight() * tiff.tileWidth() + x % tiff.tileWidth())];
        return Float.isNaN(metres) ? OptionalDouble.empty() : OptionalDouble.of(metres);
    }

    /**
     * Every cell a box touches. {@code east} may be less than {@code west} for a box across the
     * antimeridian. Throws if any part of it cannot be read, so a partial answer is never returned.
     */
    public Heights area(double south, double west, double north, double east) { return area(south, west, north, east, false); }

    /** {@link #area} from memory and the disk cache alone, or null if any of it is not there. Never waits for a download. */
    Heights savedArea(double south, double west, double north, double east) { return area(south, west, north, east, true); }

    private Heights area(double south, double west, double north, double east, boolean saved) {
        check(south, west);
        check(north, east);
        if (south > north || east - west >= 360) throw new IllegalArgumentException("Not a small box");
        HeightTiff tiff = layout(saved);
        if (tiff == null) return null;
        double mapWest = tiff.west(), cellWidth = tiff.cellWidth(), from = wrap(west), to = wrap(east);
        double span = to < from ? to - from + 360 : to - from;
        long top = row(tiff.north(), tiff.cellHeight(), north), bottom = row(tiff.north(), tiff.cellHeight(), south);
        if (span / cellWidth > MAX_AREA_CELLS || bottom - top + 1 > MAX_AREA_CELLS) throw tooLarge();
        long left = column(mapWest, cellWidth, from), right = column(mapWest, cellWidth, to), next = 0;
        long split = right - left + 1, wide = split;
        if (eastOf(mapWest, to) < eastOf(mapWest, from)) {
            // The columns start again at the antimeridian, or at the west edge of a map that begins east of it.
            long last = mapWest < -180 ? column(mapWest, cellWidth, Math.nextDown(180.0))
                    : (long) Math.floor(Math.nextDown(360.0) / cellWidth);
            next = mapWest < -180 ? column(mapWest, cellWidth, -180) : 0;
            split = last + 1 - left;
            wide = split + right - next + 1;
        }
        if (wide > MAX_AREA_CELLS) throw tooLarge();
        int width = (int) wide, height = (int) (bottom - top + 1), before = (int) split;
        // The two runs of map columns, as where each starts in the output, in the map, and its length.
        long[][] runs = {{0, left, before}, {before, next, width - before}};

        TreeSet<Long> columns = new TreeSet<>();
        for (long[] run : runs) {
            long end = Math.min(run[1] + run[2], tiff.width()) - 1;
            if (run[2] <= 0 || end < run[1]) continue;
            for (long x = run[1] / tiff.tileWidth(); x <= end / tiff.tileWidth(); x++) columns.add(x);
        }
        long firstRow = Math.max(0, top), lastRow = Math.min(tiff.height() - 1, bottom);
        Map<Long, float[]> tiles = new ConcurrentHashMap<>();
        List<Runnable> loads = new ArrayList<>();
        for (long y = firstRow / tiff.tileHeight(); firstRow <= lastRow && y <= lastRow / tiff.tileHeight(); y++) {
            List<Long> row = new ArrayList<>();
            for (long x : columns) {
                long index = y * tiff.tilesAcross() + x;
                if (saved) {
                    float[] tile = saved(tiff, index);
                    if (tile == null) return null;
                    tiles.put(index, tile);
                    continue;
                }
                if (!row.isEmpty() && row.getLast() != index - 1) {
                    List<Long> together = row;
                    loads.add(() -> loadTogether(tiff, together, tiles));
                    row = new ArrayList<>();
                }
                row.add(index);
            }
            List<Long> together = row;
            if (!together.isEmpty()) loads.add(() -> loadTogether(tiff, together, tiles));
        }
        if (!loads.isEmpty()) RangeFiles.all(loads);

        float[] metres = new float[width * height];
        Arrays.fill(metres, Float.NaN);
        for (long y = firstRow; y <= lastRow; y++) {
            int out = (int) (y - top) * width, in = (int) (y % tiff.tileHeight()) * tiff.tileWidth();
            for (long[] run : runs) {
                long end = Math.min(run[1] + run[2], tiff.width());
                for (long x = run[1]; x < end; ) {
                    int count = (int) Math.min(end - x, tiff.tileWidth() - x % tiff.tileWidth());
                    float[] tile = tiles.get(y / tiff.tileHeight() * tiff.tilesAcross() + x / tiff.tileWidth());
                    System.arraycopy(tile, in + (int) (x % tiff.tileWidth()), metres, out + (int) (run[0] + x - run[1]), count);
                    x += count;
                }
            }
        }
        return new Heights(mapWest, tiff.north(), cellWidth, tiff.cellHeight(), left, top, before, next, width, height, metres);
    }

    private static IllegalArgumentException tooLarge() {
        return new IllegalArgumentException("Area is more than " + MAX_AREA_CELLS + " cells a side");
    }

    public Stats stats() {
        return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get());
    }

    /** How many callers wait for a table piece or tile that another one is reading, for tests. */
    int joined() {
        int callers = 0;
        for (CompletableFuture<?> load : pieceLoads.values()) callers += load.getNumberOfDependents();
        for (CompletableFuture<?> load : tileLoads.values()) callers += load.getNumberOfDependents();
        return callers;
    }

    @Override public void close() { files.close(); }

    // Places ---------------------------------------------------------------------------------------

    private static void check(double latitude, double longitude) {
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude))
            throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
    }

    /** The same longitude in [-180, 180). One already there is left as it is, to the last bit. */
    static double wrap(double longitude) {
        if (longitude >= -180 && longitude < 180) return longitude;
        double wrapped = longitude - Math.floor((longitude + 180) / 360) * 360;
        return wrapped >= -180 && wrapped < 180 ? wrapped : -180;
    }

    /** How far east of the map's west edge a longitude is, in degrees. */
    private static double eastOf(double mapWest, double longitude) {
        double east = wrap(longitude) - mapWest;
        if (east < 0) {
            east += 360;
            // A hair west of the edge rounds up to a whole turn: that is the edge itself.
            if (east >= 360) east = 0;
        } else if (east >= 360 && mapWest >= -180) {
            // On a map no wider than a turn, a hair west of 180 rounds up to one: that is its last column.
            east = Math.nextDown(360.0);
        }
        return east;
    }

    /** The one rule for which map column holds a longitude. It may be past the map's last. */
    static long column(double mapWest, double cellWidth, double longitude) {
        return (long) Math.floor(eastOf(mapWest, longitude) / cellWidth);
    }

    /** The one rule for which map row holds a latitude. */
    static long row(double mapNorth, double cellHeight, double latitude) {
        return (long) Math.floor((mapNorth - latitude) / cellHeight);
    }

    // Reading --------------------------------------------------------------------------------------

    /** How the map lies. With {@code saved} it is null unless memory or the disk cache has it. */
    HeightTiff layout(boolean saved) {
        if (!saved) return header();
        if (header == null) {
            HeightTiff read = savedHeader();
            if (read == null) return null;
            header = read;
        }
        return header;
    }

    /** Tiles whose file on disk is no good: it could not be read, or a download could not be written to it. */
    private final Set<Long> unsaved = ConcurrentHashMap.newKeySet();

    /** Whether the disk cache has a file for the header, or for the tile that holds a place on the map, good or not. */
    boolean headerOnDisk() { return cache != null && Files.isRegularFile(cache.resolve("header.bin"), LinkOption.NOFOLLOW_LINKS); }

    boolean onDisk(double latitude, double longitude) {
        long index = tileAt(latitude, longitude);
        return index == NO_TILE || cachedTile(index);
    }

    /** Whether the tile that holds a place was really written to the disk cache or read back from it, as far as is known. */
    boolean stored(double latitude, double longitude) {
        long index = tileAt(latitude, longitude);
        return index == NO_TILE || cachedTile(index) && !unsaved.contains(index);
    }

    /** Past the map's edge, where there is nothing to read. */
    private static final long NO_TILE = -1;

    /** Only once {@link #layout} is known, as whoever numbers the map's parts must. */
    private long tileAt(double latitude, double longitude) {
        HeightTiff tiff = header;
        long x = column(tiff.west(), tiff.cellWidth(), longitude), y = row(tiff.north(), tiff.cellHeight(), latitude);
        return x >= tiff.width() || y < 0 || y >= tiff.height() ? NO_TILE : y / tiff.tileHeight() * tiff.tilesAcross() + x / tiff.tileWidth();
    }

    /** Whether the server can't be reached at all, which {@link HostBackoff} watches: it says at once when it is back. */
    boolean unreachable() { return HostBackoff.isDown(file); }

    private float[] saved(HeightTiff tiff, long index) {
        float[] tile = remembered(index);
        if (tile == null && (tile = fromDisk(tiff, index)) != null) remember(index, tile);
        return tile;
    }

    boolean online() { return allowNetwork; }

    /** Has every transfer pass a gate first, retries and pieces of the block tables included. */
    void gate(RangeFiles.Gate gate) { files.gate = gate; }

    /** Nanoseconds until the server is asked for anything again after it refused, or 0. */
    long pause() {
        synchronized (pausing) { return refusals == 0 ? 0 : Math.max(0, pausedUntil - System.nanoTime()); }
    }

    private HeightTiff header() {
        HeightTiff read = header;
        if (read != null) return read;
        flight(headerLoads, HEADER_KEY, () -> {
            if (header == null) header = guarded(HEADER_KEY, this::readHeader);
            return header;
        }, "building height header");
        return header;
    }

    private float[] tile(HeightTiff tiff, long index) {
        float[] hit = remembered(index);
        if (hit != null) return hit;
        return flight(tileLoads, index, () -> {
            float[] have = remembered(index);
            if (have != null) return have;
            // What is on disk needs no server, so it is looked at before any wait.
            float[] tile = fromDisk(tiff, index);
            if (tile == null) {
                if (cooling(index)) throw waiting();
                Map<Long, float[]> read = new HashMap<>();
                download(tiff, List.of(index), read::put);
                tile = read.get(index);
            }
            remember(index, tile);
            return tile;
        }, "building height tile " + index);
    }

    /** As {@link RangeFiles#singleFlight}, asking once more if only the caller doing the loading was interrupted. */
    private <T> T flight(Map<Long, CompletableFuture<T>> flights, long key, RangeFiles.Load<T> load, String what) {
        try {
            return files.singleFlight(flights, key, load, what);
        } catch (MissingTerrainException missing) {
            // Interrupted while waiting is said in the one way that those waiting on this caller ask again for.
            if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException(INTERRUPTED);
            if (!INTERRUPTED.equals(missing.getMessage())) throw missing;
            // The dead load may not have been taken away yet; it must not be joined again.
            flights.computeIfPresent(key, (same, dead) -> dead.isCompletedExceptionally() ? null : dead);
            try {
                return files.singleFlight(flights, key, load, what);
            } catch (MissingTerrainException again) {
                if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException(INTERRUPTED);
                throw again;
            }
        }
    }

    private float[] remembered(long index) {
        synchronized (memory) {
            return memory.get(index);
        }
    }

    private void remember(long index, float[] tile) {
        synchronized (memory) {
            memory.putAndTrim(index, tile, maxTilesInMemory);
        }
    }

    /**
     * Loads neighbouring tiles of a row into {@code tiles}, downloading the ones nobody else has or is
     * loading in as few ranges as they lie in.
     */
    private void loadTogether(HeightTiff tiff, List<Long> row, Map<Long, float[]> tiles) {
        Map<Long, CompletableFuture<float[]>> mine = new LinkedHashMap<>();
        List<Long> others = new ArrayList<>();
        BiConsumer<Long, float[]> arrived = (index, tile) -> {
            remember(index, tile);
            tiles.put(index, tile);
            CompletableFuture<float[]> claim = mine.remove(index);
            tileLoads.remove(index, claim);
            claim.complete(tile);
        };
        RuntimeException failure = null;
        try {
            for (long index : row) {
                CompletableFuture<float[]> claim = new CompletableFuture<>();
                if (remembered(index) != null || !allowNetwork || cooling(index) || cachedTile(index)
                        || tileLoads.putIfAbsent(index, claim) != null) {
                    others.add(index);
                    continue;
                }
                mine.put(index, claim);
                // Whoever had this tile before may have finished or failed since it was looked for.
                float[] have = remembered(index);
                if (have == null) have = fromDisk(tiff, index);
                if (have != null) {
                    arrived.accept(index, have);
                } else if (cooling(index)) {
                    mine.remove(index);
                    tileLoads.remove(index, claim);
                    claim.completeExceptionally(waiting());
                    others.add(index);
                }
            }
            if (!mine.isEmpty()) download(tiff, List.copyOf(mine.keySet()), arrived);
        } catch (RuntimeException failed) {
            failure = failed;
            throw failed;
        } finally {
            RuntimeException why = failure != null ? failure : new MissingTerrainException("Building height tile was not read");
            // Taken away before it is completed, so whoever asks again does not join a dead load.
            mine.forEach((index, claim) -> {
                tileLoads.remove(index, claim);
                claim.completeExceptionally(why);
            });
        }
        // Only now: nothing is waited for while others may be waiting for us.
        for (long index : others) tiles.put(index, tile(tiff, index));
    }

    private boolean cooling(long key) {
        Long until = failedUntil.get(key);
        return until != null && System.nanoTime() - until < 0;
    }

    private static MissingTerrainException waiting() {
        return new MissingTerrainException("Building heights could not be read a moment ago; trying again shortly");
    }

    /** Runs a load of the header or a table piece, turning every failure into one that waits a while. */
    private <T> T guarded(long key, RangeFiles.Load<T> load) {
        if (cooling(key)) throw waiting();
        try {
            T value = load.get();
            failedUntil.remove(key);
            return value;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException(INTERRUPTED);
        } catch (IOException | RuntimeException failure) {
            throw failed(List.of(key), failure);
        }
    }

    /** Puts what failed, and only that, on the wait, and says what to throw for it. */
    private MissingTerrainException failed(List<Long> keys, Exception failure) {
        if (Thread.currentThread().isInterrupted()) return new MissingTerrainException(INTERRUPTED);
        long until = System.nanoTime() + retryNanos;
        keys.forEach(key -> failedUntil.put(key, until));
        report(failure.toString());
        if (failure instanceof MissingTerrainException missing) return missing;
        return new MissingTerrainException("Building heights could not be read: " + failure);
    }

    private void report(String failure) {
        if (!allowNetwork) return;
        System.Logger log = System.getLogger("earthplatform");
        if (certificateFailure(failure)) {
            if (certificateWarned.compareAndSet(false, true)) {
                log.log(System.Logger.Level.WARNING, "Building heights are unavailable: this Java does not trust the "
                        + "certificate of {0}. DLR''s is issued under \"HARICA TLS RSA Root CA 2021\", which some Java "
                        + "builds lack. Run the game with a newer Java 21 build that has it, such as Temurin.", file.getHost());
            }
        } else if (warned.compareAndSet(false, true)) {
            log.log(System.Logger.Level.WARNING, "Building heights could not be read; places without them count as missing: {0}", failure);
        }
    }

    /** Whether a failed download's description says the server's certificate was refused. */
    static boolean certificateFailure(String failure) {
        return failure.contains("PKIX path") || failure.contains("CertPathBuilderException") || failure.contains("CertificateException");
    }

    private byte[] fetch(long offset, int length) throws IOException, InterruptedException {
        if (!allowNetwork) throw new MissingTerrainException("Building heights not cached and network access is disabled");
        if (pause() > 0) throw waiting();
        byte[] bytes;
        try { bytes = files.fetch(file, offset, length); }
        catch (RangeFiles.EditionChanged replaced) {
            refused(4, LONGEST_REFUSAL);
            throw replaced;
        } catch (IOException | RuntimeException failure) {
            // A host that can't be reached is watched by HostBackoff, which says at once when it is back.
            if (!unreachable()) refused(2, LONGEST_PAUSE);
            throw failure;
        }
        if (bytes == null) {
            refused(4, LONGEST_REFUSAL);
            throw new MissingTerrainException("Building height file is not available: " + file);
        }
        synchronized (pausing) { refusals = 0; }
        return bytes;
    }

    /** Leaves the whole file alone for a while, longer each time in a row. */
    private void refused(int growth, long longest) {
        if (Thread.currentThread().isInterrupted()) return;
        synchronized (pausing) {
            pausedUntil = System.nanoTime() + pauseAfter(++refusals, retryNanos, growth, longest);
        }
    }

    /** The pause after so many refusals in a row: the first one, then {@code growth} times longer each time. */
    static long pauseAfter(int refusals, long first, int growth, long longest) {
        long pause = first;
        for (int i = 1; i < refusals && pause < longest; i++) pause *= growth;
        return Math.min(pause, longest);
    }

    /** The header from the disk cache, or null. A damaged file is thrown away. */
    private HeightTiff savedHeader() {
        Path cached = cache == null ? null : cache.resolve("header.bin");
        if (cached == null || !Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            TreeMap<Long, byte[]> blocks = new TreeMap<>();
            ByteBuffer in = checked(DiskCache.read(cached), HEADER_MAGIC);
            while (in.hasRemaining()) {
                long block = in.getLong();
                int length = in.getInt();
                if (length < 0 || length > HEADER_BLOCK || length > in.remaining()) throw new IOException("Damaged cache file");
                byte[] bytes = new byte[length];
                in.get(bytes);
                blocks.put(block, bytes);
            }
            HeightTiff tiff = HeightTiff.read((offset, length) -> slice(blocks, offset, length, false));
            files.diskHits.incrementAndGet();
            return tiff;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException(INTERRUPTED);
        } catch (IOException | RuntimeException corrupt) {
            discard(cached);
            return null;
        }
    }

    private HeightTiff readHeader() throws IOException, InterruptedException {
        HeightTiff saved = savedHeader();
        if (saved != null) return saved;
        Path cached = cache == null ? null : cache.resolve("header.bin");
        TreeMap<Long, byte[]> blocks = new TreeMap<>();
        HeightTiff tiff = HeightTiff.read((offset, length) -> slice(blocks, offset, length, true));
        if (cached != null) {
            int size = 0;
            for (byte[] block : blocks.values()) size += 12 + block.length;
            ByteBuffer out = ByteBuffer.allocate(size);
            blocks.forEach((block, bytes) -> out.putLong(block).putInt(bytes.length).put(bytes));
            store(cached, sealed(HEADER_MAGIC, out.array()));
        }
        return tiff;
    }

    /** Bytes of the file from whole header blocks, fetching the ones not yet read when allowed to. */
    private byte[] slice(Map<Long, byte[]> blocks, long offset, int length, boolean fetch) throws IOException, InterruptedException {
        if (length > HEADER_BLOCK * MAX_HEADER_BLOCKS || offset > Long.MAX_VALUE - length)
            throw new IOException("Unreadable height raster header");
        ByteBuffer out = ByteBuffer.allocate(length);
        while (out.hasRemaining()) {
            long at = offset + out.position(), block = at / HEADER_BLOCK;
            byte[] bytes = blocks.get(block);
            if (bytes == null) {
                if (!fetch || blocks.size() >= MAX_HEADER_BLOCKS) throw new IOException("Unreadable height raster header");
                bytes = fetch(block * HEADER_BLOCK, HEADER_BLOCK);
                blocks.put(block, bytes);
            }
            int from = (int) (at % HEADER_BLOCK), take = Math.min(out.remaining(), bytes.length - from);
            if (take <= 0) throw new IOException("Height raster header ends early");
            out.put(bytes, from, take);
        }
        return out.array();
    }

    private boolean cachedTile(long index) {
        return cache != null && Files.isRegularFile(cache.resolve("tile-" + index + ".bin"), LinkOption.NOFOLLOW_LINKS);
    }

    /** A tile from the disk cache, or null. A damaged file is thrown away. */
    private float[] fromDisk(HeightTiff tiff, long index) {
        if (!cachedTile(index)) return null;
        Path cached = cache.resolve("tile-" + index + ".bin");
        try {
            ByteBuffer in = checked(DiskCache.read(cached), TILE_MAGIC);
            byte[] stored = new byte[in.remaining()];
            in.get(stored);
            float[] tile = tiff.decode(stored);
            files.diskHits.incrementAndGet();
            unsaved.remove(index);
            return tile;
        } catch (IOException | RuntimeException corrupt) {
            unsaved.add(index);
            discard(cached);
            return null;
        }
    }

    /**
     * Downloads tiles, given in order of index, one range for each stretch of them that lies together in
     * the file, and hands over each as soon as it is decoded. A tile that cannot be is put on the wait
     * alone and the rest still arrive; a range that cannot be fetched ends the load.
     */
    private void download(HeightTiff tiff, List<Long> indices, BiConsumer<Long, float[]> done) {
        // A piece with a bad entry is not kept by the source, so hold it for the length of this load.
        Map<Long, Piece> read = new HashMap<>();
        MissingTerrainException bad = null;
        for (int next = 0; next < indices.size(); ) {
            List<long[]> run = new ArrayList<>();
            long start = 0, end = 0;
            while (next < indices.size()) {
                long index = indices.get(next);
                long[] entry;
                try {
                    entry = entry(tiff, index, read);
                } catch (IOException impossible) {
                    if (!run.isEmpty()) break;
                    bad = failed(List.of(index), impossible);
                    next++;
                    continue;
                }
                if (run.isEmpty()) start = entry[0];
                else if (entry[0] < end || entry[0] - end > MAX_GAP || entry[0] + entry[1] - start > MAX_RUN_BYTES) break;
                run.add(new long[] {index, entry[0], entry[1]});
                end = entry[0] + entry[1];
                next++;
            }
            if (run.isEmpty()) continue;
            byte[] bytes;
            try {
                bytes = fetch(start, (int) (end - start));
                if (bytes.length != end - start) throw new IOException("Height tile is cut short");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MissingTerrainException(INTERRUPTED);
            } catch (IOException | RuntimeException failure) {
                // Past the file's end, or short: the table piece that sent us there cannot be right.
                if (failure instanceof IOException || String.valueOf(failure.getMessage()).contains("HTTP 416")) forget(run);
                throw failed(run.stream().map(tile -> tile[0]).toList(), failure);
            }
            for (long[] tile : run) {
                byte[] stored = Arrays.copyOfRange(bytes, (int) (tile[1] - start), (int) (tile[1] - start + tile[2]));
                float[] metres;
                try {
                    metres = tiff.decode(stored);
                } catch (IOException | RuntimeException damaged) {
                    forget(List.<long[]>of(tile));
                    bad = failed(List.of(tile[0]), damaged);
                    continue;
                }
                failedUntil.remove(tile[0]);
                if (cache != null && store(cache.resolve("tile-" + tile[0] + ".bin"), sealed(TILE_MAGIC, stored))) unsaved.remove(tile[0]);
                else unsaved.add(tile[0]);
                done.accept(tile[0], metres);
            }
        }
        if (bad != null) throw bad;
    }

    /** A tile's place and size in the file, refused when the table says something impossible. */
    private long[] entry(HeightTiff tiff, long index, Map<Long, Piece> read) throws IOException {
        Piece piece = read.computeIfAbsent(index / PIECE_ENTRIES, number -> piece(tiff, number));
        int at = (int) (index % PIECE_ENTRIES);
        long offset = piece.offsets[at], count = piece.counts[at];
        if (!possible(tiff, offset, count)) throw new IOException("Bad height tile entry " + offset + "+" + count);
        return new long[] {offset, count};
    }

    // DLR's file leaves no tile out, so an entry of nothing is a bad answer, not an empty tile.
    // LZW makes at worst about one and a half times what it was given.
    private static boolean possible(HeightTiff tiff, long offset, long count) {
        return offset >= 16 && count >= 1 && count <= tiff.tileBytes() * 2L + 1024 && offset <= Long.MAX_VALUE - count;
    }

    private record Piece(long[] offsets, long[] counts) {}

    private Piece piece(HeightTiff tiff, long number) {
        synchronized (pieces) {
            Piece hit = pieces.get(number);
            if (hit != null) return hit;
        }
        return flight(pieceLoads, number, () -> {
            synchronized (pieces) {
                Piece hit = pieces.get(number);
                if (hit != null) return hit;
            }
            return guarded(-2 - number, () -> readPiece(tiff, number));
        }, "building height table");
    }

    /** One piece of both tables. It is kept only when every entry in it could be true. */
    private Piece readPiece(HeightTiff tiff, long number) throws IOException {
        long first = number * PIECE_ENTRIES;
        int entries = (int) Math.min(PIECE_ENTRIES, (long) tiff.tilesAcross() * tiff.tilesDown() - first);
        HeightTiff.Table offsets = tiff.offsets(), counts = tiff.counts();
        int split = entries * offsets.entryBytes(), length = split + entries * counts.entryBytes();
        Path cached = cache == null ? null : cache.resolve("index-" + number + ".bin");
        byte[] bytes = null;
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                ByteBuffer in = checked(DiskCache.read(cached), INDEX_MAGIC);
                if (in.remaining() != length) throw new IOException("Damaged cache file");
                bytes = new byte[length];
                in.get(bytes);
                files.diskHits.incrementAndGet();
            } catch (IOException | RuntimeException corrupt) {
                bytes = null;
                discard(cached);
            }
        }
        boolean read = bytes != null;
        if (!read) {
            byte[] both = new byte[length];
            // One after the other, so that a server that refuses the first is not asked for the second.
            fetchInto(both, 0, offsets.position(first), split);
            fetchInto(both, split, counts.position(first), length - split);
            bytes = both;
        }
        Piece piece = new Piece(new long[entries], new long[entries]);
        boolean whole = true;
        for (int i = 0; i < entries; i++) {
            int at = i * offsets.entryBytes(), size = split + i * counts.entryBytes();
            piece.offsets[i] = offsets.value(Arrays.copyOfRange(bytes, at, at + offsets.entryBytes()), tiff.order());
            piece.counts[i] = counts.value(Arrays.copyOfRange(bytes, size, size + counts.entryBytes()), tiff.order());
            whole &= possible(tiff, piece.offsets[i], piece.counts[i]);
        }
        if (whole) {
            synchronized (pieces) {
                pieces.putAndTrim(number, piece, 16);
            }
            if (!read && cached != null) store(cached, sealed(INDEX_MAGIC, bytes));
        }
        return piece;
    }

    private void fetchInto(byte[] out, int at, long offset, int length) {
        try {
            byte[] bytes = fetch(offset, length);
            if (bytes.length != length) throw new IOException("Height tile table is cut short");
            System.arraycopy(bytes, 0, out, at, length);
        } catch (IOException failed) {
            throw new MissingTerrainException("Building height table could not be read: " + failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException(INTERRUPTED);
        }
    }

    /** Drops the table pieces that pointed at tiles which turned out wrong. */
    private void forget(List<long[]> run) {
        for (long[] tile : run) {
            long number = tile[0] / PIECE_ENTRIES;
            synchronized (pieces) {
                pieces.remove(number);
            }
            if (cache != null) discard(cache.resolve("index-" + number + ".bin"));
        }
    }

    // Cache files ----------------------------------------------------------------------------------

    /** A cache file: what it is, a checksum, then the bytes. LZW has none of its own. */
    private static byte[] sealed(int magic, byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return ByteBuffer.allocate(8 + bytes.length).putInt(magic).putInt((int) crc.getValue()).put(bytes).array();
    }

    /** Removes a bad cache file if the system lets it go. One that stays is still refused by its checksum. */
    private static void discard(Path cached) {
        try {
            Files.deleteIfExists(cached);
        } catch (IOException | RuntimeException held) {
            // The download that follows goes ahead all the same.
        }
    }

    /**
     * Saves a cache file. A damaged file that is held open can survive the usual replace, which keeps
     * what is there, so that one is written over where it lies if the system allows. Says whether the file now holds
     * these bytes.
     */
    private static boolean store(Path path, byte[] bytes) {
        // Save also reports success when it keeps a file already there (one held open on Windows).
        boolean taken = Files.exists(path, LinkOption.NOFOLLOW_LINKS);
        if (DiskCache.save(path, bytes) && !taken) return true;
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
            if (!Arrays.equals(Files.readAllBytes(path), bytes)) Files.write(path, bytes);
            return true;
        } catch (IOException | RuntimeException held) {
            // Read again from the server next time.
            return false;
        }
    }

    private static ByteBuffer checked(byte[] file, int magic) throws IOException {
        if (file.length < 8) throw new IOException("Cut cache file");
        ByteBuffer in = ByteBuffer.wrap(file);
        if (in.getInt() != magic) throw new IOException("Not this cache file");
        int expected = in.getInt();
        CRC32 crc = new CRC32();
        crc.update(file, 8, file.length - 8);
        if ((int) crc.getValue() != expected) throw new IOException("Damaged cache file");
        return in;
    }

    private static String edition(URI file, String etag) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((file + "\n" + etag).getBytes(StandardCharsets.UTF_8));
            return DATASET_ID + "-" + HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
