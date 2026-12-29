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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

/**
 * Building heights anywhere on Earth from DLR's World Settlement Footprint 3D, version 2, dataset id
 * {@value #DATASET_ID}: the average height of the buildings in each cell of 2.8 arc-seconds (about
 * 90 m), from 84 degrees north to 56 degrees south. It reads one global BigTIFF of about 2 GB with
 * range requests: the header once, then for each 512-cell tile (about 0.4 degrees) a caller touches,
 * that tile's two table entries and its bytes. The tables themselves (3.8 MB) are never downloaded.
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
    private static final int TILE_MAGIC = 0x45504854, HEADER_MAGIC = 0x45504848;
    private static final long HEADER_KEY = -1;

    private final URI file;
    private final Path cache;
    private final boolean allowNetwork;
    private final int maxTilesInMemory;
    private final RangeFiles files;
    private final AtomicBoolean warned = new AtomicBoolean();
    private final LruMap<Long, float[]> memory = new LruMap<>(16);
    private final Map<Long, CompletableFuture<float[]>> tileLoads = new ConcurrentHashMap<>();
    private final Map<Long, CompletableFuture<HeightTiff>> headerLoads = new ConcurrentHashMap<>();
    /** When a piece that could not be read may be asked for again, by tile, or {@code -1} for the header. */
    private final Map<Long, Long> failedUntil = new ConcurrentHashMap<>();
    /** How long a failed piece is left alone, so a caller asking column by column does not hammer the host. */
    long retryNanos = TimeUnit.SECONDS.toNanos(30);
    private volatile HeightTiff header;

    /**
     * Cells of the map over an area, rows from the north, each row from the west. The first cell's
     * north-west corner is at {@code north}, {@code west}; NaN where the map has no value.
     */
    public record Heights(double west, double north, double cellWidth, double cellHeight,
                          int width, int height, float[] metres) {
        /** The cell at a column and row. */
        public float cell(int x, int y) {
            Objects.checkIndex(x, width);
            Objects.checkIndex(y, height);
            return metres[y * width + x];
        }

        /** The cell covering a place inside the area, or NaN outside it. */
        public float at(double latitude, double longitude) {
            double east = longitude - west;
            east -= Math.floor(east / 360) * 360;
            int x = (int) Math.floor(east / cellWidth), y = (int) Math.floor((north - latitude) / cellHeight);
            return x < 0 || y < 0 || x >= width || y >= height ? Float.NaN : metres[y * width + x];
        }
    }

    public record Stats(long requests, long diskHits, long failures) {}

    /** The DLR map, cached under {@code cacheRoot}. */
    public static BuildingHeightSource wsf3d(Path cacheRoot, boolean allowNetwork) throws IOException {
        return new BuildingHeightSource(DLR_WSF3D, DLR_ETAG, cacheRoot, allowNetwork, 8, 2, Duration.ofSeconds(20));
    }

    /**
     * @param file             the GeoTIFF's address
     * @param expectedETag     the edition to accept, or null for any
     * @param cacheRoot        optional disk cache directory, or null for memory only
     * @param allowNetwork     false reads only the disk cache
     * @param maxTilesInMemory decoded tiles kept (1 MiB each at 512 cells a side)
     */
    public BuildingHeightSource(URI file, String expectedETag, Path cacheRoot, boolean allowNetwork,
                                int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.file = Objects.requireNonNull(file);
        if (maxTilesInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero())
            throw new IllegalArgumentException("Invalid building height source budget");
        this.cache = cacheRoot == null ? null : cacheRoot.resolve(edition(file, expectedETag));
        if (cache != null) Files.createDirectories(cache);
        this.allowNetwork = allowNetwork;
        this.maxTilesInMemory = maxTilesInMemory;
        // A server that ignores Range would send the whole file, so nothing past one byte of a 200 is accepted.
        this.files = new RangeFiles("Building height", DATASET_ID, "earth-height-io", maxConcurrentTransfers, timeout, 1, expectedETag);
    }

    /** The height at a place in metres, empty where the map has no value. */
    public OptionalDouble metres(double latitude, double longitude) {
        check(latitude, longitude);
        HeightTiff tiff = header();
        long x = column(tiff, longitude), y = row(tiff, latitude);
        if (x < 0 || y < 0 || y >= tiff.height()) return OptionalDouble.empty();
        float[] tile = tile(tiff, y / tiff.tileHeight() * tiff.tilesAcross() + x / tiff.tileWidth());
        float metres = tile[(int) (y % tiff.tileHeight() * tiff.tileWidth() + x % tiff.tileWidth())];
        return Float.isNaN(metres) ? OptionalDouble.empty() : OptionalDouble.of(metres);
    }

    /**
     * Every cell a box touches. {@code east} may be less than {@code west} for a box across the
     * antimeridian. Throws if any part of it cannot be read, so a partial answer is never returned.
     */
    public Heights area(double south, double west, double north, double east) {
        check(south, west);
        check(north, east);
        if (south > north || east - west >= 360) throw new IllegalArgumentException("Not a small box");
        HeightTiff tiff = header();
        double from = wrap(west), to = wrap(east);
        if (to < from) to += 360;
        long left = (long) Math.floor((from - tiff.west()) / tiff.cellWidth());
        long right = (long) Math.floor((to - tiff.west()) / tiff.cellWidth());
        long top = (long) Math.floor((tiff.north() - north) / tiff.cellHeight());
        long bottom = (long) Math.floor((tiff.north() - south) / tiff.cellHeight());
        if (right - left + 1 > MAX_AREA_CELLS || bottom - top + 1 > MAX_AREA_CELLS)
            throw new IllegalArgumentException("Area is more than " + MAX_AREA_CELLS + " cells a side");
        int width = (int) (right - left + 1), height = (int) (bottom - top + 1);
        double edge = tiff.west() + left * tiff.cellWidth();
        long[] columns = new long[width];
        for (int i = 0; i < width; i++) columns[i] = column(tiff, edge + (i + 0.5) * tiff.cellWidth());

        Map<Long, float[]> tiles = new ConcurrentHashMap<>();
        for (int j = 0; j < height; j++) {
            long y = top + j;
            if (y < 0 || y >= tiff.height()) continue;
            for (long x : columns) {
                if (x >= 0) tiles.put(y / tiff.tileHeight() * tiff.tilesAcross() + x / tiff.tileWidth(), new float[0]);
            }
        }
        List<Runnable> loads = new ArrayList<>(tiles.size());
        for (long index : new TreeMap<>(tiles).keySet()) loads.add(() -> tiles.put(index, tile(tiff, index)));
        RangeFiles.all(loads);

        float[] metres = new float[width * height];
        for (int j = 0; j < height; j++) {
            long y = top + j;
            for (int i = 0; i < width; i++) {
                long x = columns[i];
                if (x < 0 || y < 0 || y >= tiff.height()) {
                    metres[j * width + i] = Float.NaN;
                    continue;
                }
                float[] tile = tiles.get(y / tiff.tileHeight() * tiff.tilesAcross() + x / tiff.tileWidth());
                metres[j * width + i] = tile[(int) (y % tiff.tileHeight() * tiff.tileWidth() + x % tiff.tileWidth())];
            }
        }
        return new Heights(wrap(edge), tiff.north() - top * tiff.cellHeight(), tiff.cellWidth(), tiff.cellHeight(),
                width, height, metres);
    }

    public Stats stats() {
        return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get());
    }

    @Override public void close() { files.close(); }

    // Places ---------------------------------------------------------------------------------------

    private static void check(double latitude, double longitude) {
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude))
            throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
    }

    private static double wrap(double longitude) {
        double wrapped = longitude - Math.floor((longitude + 180) / 360) * 360;
        return wrapped >= 180 ? -180 : wrapped;
    }

    /** The map column at a longitude, or -1 where the map does not reach. */
    private static long column(HeightTiff tiff, double longitude) {
        double east = longitude - tiff.west();
        east -= Math.floor(east / 360) * 360;
        long x = (long) Math.floor(east / tiff.cellWidth());
        return x < tiff.width() ? x : -1;
    }

    private static long row(HeightTiff tiff, double latitude) {
        return (long) Math.floor((tiff.north() - latitude) / tiff.cellHeight());
    }

    // Reading --------------------------------------------------------------------------------------

    private HeightTiff header() {
        HeightTiff read = header;
        if (read != null) return read;
        files.singleFlight(headerLoads, HEADER_KEY, () -> {
            if (header == null) header = guarded(HEADER_KEY, this::readHeader);
            return header;
        }, "building height header");
        return header;
    }

    private float[] tile(HeightTiff tiff, long index) {
        synchronized (memory) {
            float[] hit = memory.get(index);
            if (hit != null) return hit;
        }
        return files.singleFlight(tileLoads, index, () -> {
            synchronized (memory) {
                float[] hit = memory.get(index);
                if (hit != null) return hit;
            }
            float[] tile = guarded(index, () -> readTile(tiff, index));
            synchronized (memory) {
                memory.putAndTrim(index, tile, maxTilesInMemory);
            }
            return tile;
        }, "building height tile " + index);
    }

    /** Runs a load, turning every failure into a missing piece that is left alone for a while. */
    private <T> T guarded(long key, RangeFiles.Load<T> load) {
        Long until = failedUntil.get(key);
        if (until != null && System.nanoTime() - until < 0)
            throw new MissingTerrainException("Building heights could not be read a moment ago; trying again shortly");
        try {
            T value = load.get();
            failedUntil.remove(key);
            return value;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while reading building heights");
        } catch (IOException | RuntimeException failure) {
            failedUntil.put(key, System.nanoTime() + retryNanos);
            if (allowNetwork && warned.compareAndSet(false, true)) {
                System.getLogger("earthplatform").log(System.Logger.Level.WARNING,
                        "Building heights could not be read; places without them count as missing: {0}", failure.toString());
            }
            if (failure instanceof MissingTerrainException missing) throw missing;
            throw new MissingTerrainException("Building heights could not be read: " + failure);
        }
    }

    private byte[] fetch(long offset, int length) throws IOException, InterruptedException {
        if (!allowNetwork) throw new MissingTerrainException("Building heights not cached and network access is disabled");
        byte[] bytes = files.fetch(file, offset, length);
        if (bytes == null) throw new MissingTerrainException("Building height file is not available: " + file);
        return bytes;
    }

    private HeightTiff readHeader() throws IOException, InterruptedException {
        Path cached = cache == null ? null : cache.resolve("header.bin");
        TreeMap<Long, byte[]> blocks = new TreeMap<>();
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                ByteBuffer in = checked(DiskCache.read(cached), HEADER_MAGIC);
                while (in.hasRemaining()) {
                    long block = in.getLong();
                    byte[] bytes = new byte[in.getInt()];
                    in.get(bytes);
                    blocks.put(block, bytes);
                }
                HeightTiff tiff = HeightTiff.read((offset, length) -> slice(blocks, offset, length, false));
                files.diskHits.incrementAndGet();
                return tiff;
            } catch (IOException | RuntimeException corrupt) {
                blocks.clear();
                Files.deleteIfExists(cached);
            }
        }
        HeightTiff tiff = HeightTiff.read((offset, length) -> slice(blocks, offset, length, true));
        if (cached != null) {
            int size = 0;
            for (byte[] block : blocks.values()) size += 12 + block.length;
            ByteBuffer out = ByteBuffer.allocate(size);
            blocks.forEach((block, bytes) -> out.putLong(block).putInt(bytes.length).put(bytes));
            DiskCache.save(cached, sealed(HEADER_MAGIC, out.array()));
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

    private float[] readTile(HeightTiff tiff, long index) throws IOException, InterruptedException {
        Path cached = cache == null ? null : cache.resolve("tile-" + index + ".bin");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                ByteBuffer in = checked(DiskCache.read(cached), TILE_MAGIC);
                byte[] stored = new byte[in.remaining()];
                in.get(stored);
                float[] tile = stored.length == 0 ? empty(tiff) : tiff.decode(stored);
                files.diskHits.incrementAndGet();
                return tile;
            } catch (IOException | RuntimeException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        long offset = entry(tiff, tiff.offsets(), index), count = entry(tiff, tiff.counts(), index);
        byte[] stored = new byte[0];
        float[] tile;
        if (offset == 0 && count == 0) {
            // A sparse tile, never written: no data all over.
            tile = empty(tiff);
        } else {
            // LZW makes at worst about one and a half times what it was given.
            if (offset < 16 || count < 1 || count > tiff.tileBytes() * 2L + 1024 || offset > Long.MAX_VALUE - count)
                throw new IOException("Bad height tile entry " + offset + "+" + count);
            stored = fetch(offset, (int) count);
            if (stored.length != count) throw new IOException("Height tile is cut short");
            tile = tiff.decode(stored);
        }
        if (cached != null) DiskCache.save(cached, sealed(TILE_MAGIC, stored));
        return tile;
    }

    private long entry(HeightTiff tiff, HeightTiff.Table table, long index) throws IOException, InterruptedException {
        byte[] bytes = fetch(table.position(index), table.entryBytes());
        if (bytes.length != table.entryBytes()) throw new IOException("Height tile table is cut short");
        return table.value(bytes, tiff.order());
    }

    private static float[] empty(HeightTiff tiff) {
        float[] tile = new float[tiff.tileWidth() * tiff.tileHeight()];
        java.util.Arrays.fill(tile, Float.NaN);
        return tile;
    }

    // Cache files ----------------------------------------------------------------------------------

    /** A cache file: what it is, a checksum, then the bytes. LZW has none of its own. */
    private static byte[] sealed(int magic, byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return ByteBuffer.allocate(8 + bytes.length).putInt(magic).putInt((int) crc.getValue()).put(bytes).array();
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
