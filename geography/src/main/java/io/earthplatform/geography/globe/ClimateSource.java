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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.zip.DataFormatException;

import static io.earthplatform.geography.globe.ClassicTiff.array;
import static io.earthplatform.geography.globe.ClassicTiff.doubles;
import static io.earthplatform.geography.globe.ClassicTiff.scalar;

/**
 * Present-day climate from CHELSA V2.1, dataset id {@code chelsa-v2.1-1981-2010}: the 1981-2010
 * climatologies at 30 arc-seconds (about 1 km) over land and sea, released as CC0. For a place it
 * gives the Köppen-Geiger class (after Peel et al. 2007, CHELSA's {@code kg2}), the mean yearly air
 * temperature, the mean temperature of the warmest quarter and the yearly precipitation.
 * Temperatures are carried from each pixel's own height (CHELSA's elevation grid) to the height
 * asked for at the standard lapse rate, so a valley floor and the ridge above it differ as they do
 * on Earth, and are blended between the four nearest pixels.
 *
 * <p>The source is CHELSA's public object store: one deflated GeoTIFF per variable with a strip per
 * pixel row, and the elevation grid as raw floats. Only the headers and the rows a caller touches
 * are fetched, with HTTP range requests, and kept in an optional disk cache, so a world regenerates
 * from the same bytes offline. Loads are single-flight and bounded in concurrency and memory.
 * Callers block; use it from generation workers.
 */
public final class ClimateSource implements AutoCloseable {
    public static final String DATASET_ID = "chelsa-v2.1-1981-2010";
    /**
     * CHELSA's store since autumn 2026. The one before, os.zhdk.cloud.switch.ch, refuses every file. These are the same
     * files to the byte, so a cache filled from the old address goes on being used.
     */
    public static final URI CHELSA = URI.create("https://zhc-c.s3.cloud.switch.ch/chelsav2/GLOBAL/");
    public static final String ATTRIBUTION = "CHELSA V2.1 climatologies 1981-2010, Karger et al. 2017, Scientific Data 4:170122 (CC0 1.0)";
    /** Köppen-Geiger classes as CHELSA numbers them; 0 where there is no data. */
    public static final int AF = 1, AM = 2, AS = 3, AW = 4, BWK = 5, BWH = 6, BSK = 7, BSH = 8, CFA = 9, CFB = 10, CFC = 11,
            CSA = 12, CSB = 13, CSC = 14, CWA = 15, CWB = 16, CWC = 17, DFA = 18, DFB = 19, DFC = 20, DFD = 21, DSA = 22, DSB = 23,
            DSC = 24, DSD = 25, DWA = 26, DWB = 27, DWC = 28, DWD = 29, ET = 30, EF = 31, NO_DATA = 0;
    /** Cooling with height, in degrees per metre. */
    public static final double LAPSE_RATE = 0.0065;
    /** The grid: whole longitudes from 180 W, latitudes from 84 N down to 90 S, 120 pixels a degree. */
    static final int PIXELS_PER_DEGREE = 120, WIDTH = 43200, HEIGHT = 20880;
    static final double NORTH = 84, WEST = -180;
    /** Elevation columns fetched together. */
    static final int DEM_CHUNK = 2048;
    /**
     * Rows are kept in memory as chunks of {@value #DEM_CHUNK} columns, as the elevation is, rather than whole: a
     * row is 43,200 columns round the globe, and the farthest far levels, some 200 km across, read about 840 rows
     * of under 300 columns each. Whole rows, 320 kept, were decoded again and again (25,000 times for 600 columns of
     * level 8); chunks keep all of them in the same memory. {@code false} keeps whole rows, for comparisons; the
     * values are the same either way.
     */
    private static final boolean ROW_CHUNKS = !"false".equals(System.getProperty("earthplatform.climate.rowChunks"));
    /** Chunks kept for each whole row the budget names: 8 KiB elevation chunks or 4 KiB row chunks, at most 80 KiB a row. */
    private static final int CHUNKS_PER_ROW_KEPT = 10;
    private static final double GRAVITY = 9.80665;
    /** Ten times the highest summit's, in m^2/s^2. */
    private static final float MOST_GEOPOTENTIAL = 1e6f;
    private static final int HEADER_BYTES = 256 << 10, MAX_HEADER_BYTES = 2 << 20, MAX_ROW_BYTES = 1 << 20;

    /** The variables read: Köppen class, mean temperature, warmest-quarter temperature, precipitation. */
    enum Layer {
        KOPPEN("kg2"), MEAN("bio1"), WARM("bio10"), RAIN("bio12");

        final String file;
        Layer(String variable) { file = "climatologies/1981-2010/bio/CHELSA_" + variable + "_1981-2010_V.2.1.tif"; }
        String stem() { return file.substring(file.lastIndexOf('/') + 1, file.length() - 4); }
    }
    static final String DEM_FILE = "input/dem_geo.sdat";
    private static final int DEM = Layer.values().length;

    /** Climate at one place and height: a Köppen-Geiger class, temperatures in degrees C, precipitation in mm a year. */
    public record Climate(int koppen, double meanTemperature, double warmestQuarter, double precipitation) {}

    private final URI base;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final int maxRowsInMemory;
    /** Pieces kept in memory: rows, or with {@link #ROW_CHUNKS} the chunks of rows, which hold about the same bytes. */
    private final int maxPiecesInMemory;
    private final RangeFiles files;
    private final Map<Layer, CompletableFuture<Header>> headers = new ConcurrentHashMap<>();
    private final LruMap<Long, Object> memory = new LruMap<>(64);
    private final Map<Long, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();
    /** Recently decoded whole rows kept briefly so slicing adjacent chunks never re-inflates or re-undiffs a 43,200-short row. */
    private final LruMap<Long, short[]> recentRows = new LruMap<>(32);
    private final Map<Long, CompletableFuture<short[]>> rowInFlight = new ConcurrentHashMap<>();
    /** Each thread's last few rows, so neighbouring reads skip the shared cache. */
    private final ThreadLocal<Recent> recent = ThreadLocal.withInitial(Recent::new);

    /**
     * @param base            URI prefix the files are named under
     * @param cacheRoot       optional disk cache directory, or null for memory only
     * @param allowNetwork    false reads only the disk cache
     * @param maxRowsInMemory decoded rows kept (each about 86 KiB)
     */
    public ClimateSource(URI base, Path cacheRoot, boolean allowNetwork, int maxRowsInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.base = Objects.requireNonNull(base);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("CHELSA base URI must end with /");
        if (maxRowsInMemory < 8 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid climate source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.maxRowsInMemory = maxRowsInMemory;
        this.maxPiecesInMemory = ROW_CHUNKS ? maxRowsInMemory * CHUNKS_PER_ROW_KEPT : maxRowsInMemory;
        this.files = new RangeFiles("Climate", DATASET_ID, "earth-climate-io", maxConcurrentTransfers, timeout);
    }

    /** The climate at a latitude and longitude, {@code metres} above sea level, or null where the data has a gap. */
    public Climate at(double latitude, double longitude, double metres) {
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude) || !Double.isFinite(metres)) throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        longitude = wrap(longitude);
        // Pixel centres sit half a pixel in from the corners.
        double fx = (longitude - WEST) * PIXELS_PER_DEGREE - 0.5, fy = (NORTH - latitude) * PIXELS_PER_DEGREE - 0.5;
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        double tx = fx - x0, ty = fy - y0;
        double weights = 0, mean = 0, warm = 0, rain = 0;
        for (int dy = 0; dy < 2; dy++) {
            int row = Math.clamp(y0 + dy, 0, HEIGHT - 1);
            short[] meanRow, warmRow, rainRow, meanNext = null, warmNext = null, rainNext = null;
            int first = Math.floorMod(x0, WIDTH), chunk = first / DEM_CHUNK, nextChunk = Math.floorMod(x0 + 1, WIDTH) / DEM_CHUNK;
            if (ROW_CHUNKS) {
                // The two columns read nearly always share a chunk.
                meanRow = chunk(Layer.MEAN, row, chunk); warmRow = chunk(Layer.WARM, row, chunk); rainRow = chunk(Layer.RAIN, row, chunk);
                if (nextChunk != chunk) {
                    meanNext = chunk(Layer.MEAN, row, nextChunk); warmNext = chunk(Layer.WARM, row, nextChunk); rainNext = chunk(Layer.RAIN, row, nextChunk);
                }
            } else {
                meanRow = row(Layer.MEAN, row); warmRow = row(Layer.WARM, row); rainRow = row(Layer.RAIN, row);
            }
            for (int dx = 0; dx < 2; dx++) {
                int column = Math.floorMod(x0 + dx, WIDTH);
                boolean next = ROW_CHUNKS && dx == 1 && nextChunk != chunk;
                int at = ROW_CHUNKS ? column - column / DEM_CHUNK * DEM_CHUNK : column;
                int m = Short.toUnsignedInt((next ? meanNext : meanRow)[at]), w = Short.toUnsignedInt((next ? warmNext : warmRow)[at]),
                        r = Short.toUnsignedInt((next ? rainNext : rainRow)[at]);
                if (m == 0 || m == 0xFFFF || w == 0 || w == 0xFFFF || r == 0xFFFF) continue;
                double weight = (dx == 0 ? 1 - tx : tx) * (dy == 0 ? 1 - ty : ty);
                if (weight <= 0) continue;
                // Each pixel's temperatures brought down to sea level, to be lifted again to the height asked for.
                double sea = LAPSE_RATE * height(row, column);
                weights += weight;
                mean += weight * (kelvin(m) + sea);
                warm += weight * (kelvin(w) + sea);
                rain += weight * r * 0.1;
            }
        }
        if (weights <= 0) return null;
        int row = Math.clamp((int) Math.floor(fy + 0.5), 0, HEIGHT - 1), column = Math.floorMod((int) Math.floor(fx + 0.5), WIDTH);
        int koppen = Short.toUnsignedInt(ROW_CHUNKS ? sample(Layer.KOPPEN, row, column) : row(Layer.KOPPEN, row)[column]);
        if (koppen > EF) koppen = NO_DATA;
        return new Climate(koppen, mean / weights - LAPSE_RATE * metres, warm / weights - LAPSE_RATE * metres, rain / weights);
    }

    /**
     * The climate at a latitude and longitude, {@code metres} above sea level, from memory alone:
     * returns {@code null} without disk or network I/O when any needed row or elevation chunk is
     * not already resident in memory, or where the data has a gap. Safe to call from tick threads.
     */
    public Climate ifLoaded(double latitude, double longitude, double metres) {
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude) || !Double.isFinite(metres))
            throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        longitude = wrap(longitude);
        double fx = (longitude - WEST) * PIXELS_PER_DEGREE - 0.5, fy = (NORTH - latitude) * PIXELS_PER_DEGREE - 0.5;
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        double tx = fx - x0, ty = fy - y0;
        double weights = 0, mean = 0, warm = 0, rain = 0;
        for (int dy = 0; dy < 2; dy++) {
            int row = Math.clamp(y0 + dy, 0, HEIGHT - 1);
            short[] meanRow, warmRow, rainRow, meanNext = null, warmNext = null, rainNext = null;
            int first = Math.floorMod(x0, WIDTH), chunk = first / DEM_CHUNK, nextChunk = Math.floorMod(x0 + 1, WIDTH) / DEM_CHUNK;
            if (ROW_CHUNKS) {
                meanRow = peekChunk(Layer.MEAN, row, chunk); warmRow = peekChunk(Layer.WARM, row, chunk); rainRow = peekChunk(Layer.RAIN, row, chunk);
                if (meanRow == null || warmRow == null || rainRow == null) return null;
                if (nextChunk != chunk) {
                    meanNext = peekChunk(Layer.MEAN, row, nextChunk); warmNext = peekChunk(Layer.WARM, row, nextChunk); rainNext = peekChunk(Layer.RAIN, row, nextChunk);
                    if (meanNext == null || warmNext == null || rainNext == null) return null;
                }
            } else {
                meanRow = peekRow(Layer.MEAN, row); warmRow = peekRow(Layer.WARM, row); rainRow = peekRow(Layer.RAIN, row);
                if (meanRow == null || warmRow == null || rainRow == null) return null;
            }
            for (int dx = 0; dx < 2; dx++) {
                int column = Math.floorMod(x0 + dx, WIDTH);
                boolean next = ROW_CHUNKS && dx == 1 && nextChunk != chunk;
                int at = ROW_CHUNKS ? column - column / DEM_CHUNK * DEM_CHUNK : column;
                int m = Short.toUnsignedInt((next ? meanNext : meanRow)[at]), w = Short.toUnsignedInt((next ? warmNext : warmRow)[at]),
                        r = Short.toUnsignedInt((next ? rainNext : rainRow)[at]);
                if (m == 0 || m == 0xFFFF || w == 0 || w == 0xFFFF || r == 0xFFFF) continue;
                double weight = (dx == 0 ? 1 - tx : tx) * (dy == 0 ? 1 - ty : ty);
                if (weight <= 0) continue;
                float[] dem = peekDem(row, column / DEM_CHUNK);
                if (dem == null) return null;
                double sea = LAPSE_RATE * dem[column % DEM_CHUNK];
                weights += weight;
                mean += weight * (kelvin(m) + sea);
                warm += weight * (kelvin(w) + sea);
                rain += weight * r * 0.1;
            }
        }
        if (weights <= 0) return null;
        int row = Math.clamp((int) Math.floor(fy + 0.5), 0, HEIGHT - 1), column = Math.floorMod((int) Math.floor(fx + 0.5), WIDTH);
        short[] koppenData = ROW_CHUNKS ? peekChunk(Layer.KOPPEN, row, column / DEM_CHUNK) : peekRow(Layer.KOPPEN, row);
        if (koppenData == null) return null;
        int koppen = Short.toUnsignedInt(koppenData[ROW_CHUNKS ? column % DEM_CHUNK : column]);
        if (koppen > EF) koppen = NO_DATA;
        return new Climate(koppen, mean / weights - LAPSE_RATE * metres, warm / weights - LAPSE_RATE * metres, rain / weights);
    }

    /** How many rows apart the rows {@link #coarse} reads lie: 32 rows are about 30 km of latitude. */
    public static final int COARSE_ROWS = 32;

    /** The row {@link #coarse} reads for a latitude: the nearest of every {@value #COARSE_ROWS}th. */
    private static int coarseRow(double latitude) {
        int row = (int) Math.floor((NORTH - latitude) * PIXELS_PER_DEGREE);
        return Math.clamp((Math.floorDiv(row, COARSE_ROWS) * COARSE_ROWS) + COARSE_ROWS / 2, 0, HEIGHT - 1);
    }

    /**
     * The climate about a latitude and longitude, {@code metres} above sea level, or null where the
     * data has a gap: as {@link #at}'s, but read from a single pixel of the nearest of every
     * {@value #COARSE_ROWS}th row, so a view two hundred kilometres across needs nine rows of each
     * variable rather than all of its two hundred and sixty. For quick stand-ins of far terrain,
     * shown until the terrain made from every row replaces them.
     */
    public Climate coarse(double latitude, double longitude, double metres) {
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude) || !Double.isFinite(metres)) throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        int row = coarseRow(latitude), column = Math.floorMod((int) Math.floor((wrap(longitude) - WEST) * PIXELS_PER_DEGREE), WIDTH);
        int m = Short.toUnsignedInt(value(Layer.MEAN, row, column)), w = Short.toUnsignedInt(value(Layer.WARM, row, column)),
                r = Short.toUnsignedInt(value(Layer.RAIN, row, column));
        if (m == 0 || m == 0xFFFF || w == 0 || w == 0xFFFF || r == 0xFFFF) return null;
        int koppen = Short.toUnsignedInt(value(Layer.KOPPEN, row, column));
        if (koppen > EF) koppen = NO_DATA;
        double lift = LAPSE_RATE * (height(row, column) - metres);
        return new Climate(koppen, kelvin(m) + lift, kelvin(w) + lift, r * 0.1);
    }

    private short value(Layer layer, int row, int column) { return ROW_CHUNKS ? sample(layer, row, column) : row(layer, row)[column]; }

    /** Loads the rows and elevation chunks {@link #coarse} reads over an area, all at once, so it never waits. */
    public void prefetchCoarse(double south, double west, double north, double east) {
        // Across the date line the east lies west of the west.
        if (east < west) east += 360;
        int top = coarseRow(Math.min(90, north)), bottom = coarseRow(Math.max(-90, south));
        double span = Math.min(360, east - west);
        int first = (int) Math.floor((wrap(west) - WEST) * PIXELS_PER_DEGREE) - 1, columns = (int) Math.ceil(span * PIXELS_PER_DEGREE) + 3;
        java.util.Set<Integer> chunks = new java.util.TreeSet<>();
        for (int c = 0; c < columns; c += DEM_CHUNK / 2) chunks.add(Math.floorMod(first + c, WIDTH) / DEM_CHUNK);
        chunks.add(Math.floorMod(first + columns - 1, WIDTH) / DEM_CHUNK);
        List<Runnable> loads = new ArrayList<>();
        for (int row = top; row <= bottom; row += COARSE_ROWS) {
            int r = row;
            for (Layer layer : Layer.values()) loads.add(() -> { for (int chunk : chunks) value(layer, r, chunk * DEM_CHUNK); });
            for (int chunk : chunks) loads.add(() -> demChunk(r, chunk));
        }
        RangeFiles.all(loads);
    }

    /**
     * Yearly precipitation, mm, at a latitude and longitude, or NaN where the data has a gap: as
     * {@link #at}'s, reading the precipitation rows alone.
     */
    public double precipitation(double latitude, double longitude) {
        if (!(Math.abs(latitude) <= 90) || !Double.isFinite(longitude)) throw new IllegalArgumentException("Invalid position " + latitude + ", " + longitude);
        longitude = wrap(longitude);
        double fx = (longitude - WEST) * PIXELS_PER_DEGREE - 0.5, fy = (NORTH - latitude) * PIXELS_PER_DEGREE - 0.5;
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        double tx = fx - x0, ty = fy - y0, weights = 0, rain = 0;
        for (int dy = 0; dy < 2; dy++) {
            int row = Math.clamp(y0 + dy, 0, HEIGHT - 1);
            short[] rainRow = ROW_CHUNKS ? null : row(Layer.RAIN, row);
            for (int dx = 0; dx < 2; dx++) {
                int column = Math.floorMod(x0 + dx, WIDTH);
                int r = Short.toUnsignedInt(ROW_CHUNKS ? sample(Layer.RAIN, row, column) : rainRow[column]);
                double weight = (dx == 0 ? 1 - tx : tx) * (dy == 0 ? 1 - ty : ty);
                if (r == 0xFFFF || weight <= 0) continue;
                weights += weight;
                rain += weight * r * 0.1;
            }
        }
        return weights <= 0 ? Double.NaN : rain / weights;
    }

    /**
     * Loads every row and elevation chunk an area needs, several at a time, so later reads never
     * wait. Rows of a variable that lie one after another in its file come in one request.
     */
    public void prefetch(double south, double west, double north, double east) {
        // Across the date line the east lies west of the west.
        if (east < west) east += 360;
        int top = Math.clamp((int) Math.floor((NORTH - Math.min(90, north)) * PIXELS_PER_DEGREE) - 1, 0, HEIGHT - 1);
        int bottom = Math.clamp((int) Math.floor((NORTH - Math.max(-90, south)) * PIXELS_PER_DEGREE) + 1, 0, HEIGHT - 1);
        double span = Math.min(360, east - west);
        int first = (int) Math.floor((wrap(west) - WEST) * PIXELS_PER_DEGREE) - 1, columns = (int) Math.ceil(span * PIXELS_PER_DEGREE) + 3;
        List<Runnable> loads = new ArrayList<>();
        java.util.Set<Integer> across = new java.util.TreeSet<>();
        for (int c = 0; c < columns; c += DEM_CHUNK / 2) across.add(Math.floorMod(first + c, WIDTH) / DEM_CHUNK);
        across.add(Math.floorMod(first + columns - 1, WIDTH) / DEM_CHUNK);
        for (Layer layer : Layer.values()) loads.add(() -> rows(layer, top, bottom, across));
        for (int row = top; row <= bottom; row++) {
            int r = row;
            java.util.Set<Integer> chunks = new java.util.TreeSet<>();
            for (int c = 0; c < columns; c += DEM_CHUNK / 2) chunks.add(Math.floorMod(first + c, WIDTH) / DEM_CHUNK);
            chunks.add(Math.floorMod(first + columns - 1, WIDTH) / DEM_CHUNK);
            for (int chunk : chunks) loads.add(() -> demChunk(r, chunk));
        }
        RangeFiles.all(loads);
    }

    /** Most bytes one request for several rows may ask for, and the most unwanted bytes it may read between two rows. */
    private static final int MAX_RUN_BYTES = 8 << 20, MAX_GAP_BYTES = 256 << 10;

    /**
     * Loads rows top to bottom of a variable. Rows not cached yet are read with as few requests as
     * their places in the file allow: their strips are sorted by offset (the files keep them in no
     * particular order) and strips close together come in one request.
     *
     * @param span the chunks of each row the caller will read, kept with {@link #ROW_CHUNKS}
     */
    private void rows(Layer layer, int top, int bottom, java.util.Set<Integer> span) {
        Header header = header(layer);
        List<Integer> missing = new ArrayList<>();
        for (int row = top; row <= bottom; row++) {
            long count = header.counts[row];
            if (!allowNetwork || cacheRoot == null || count <= 0 || count > MAX_ROW_BYTES || present(layer, row)) {
                if (ROW_CHUNKS) rowChunks(layer, row, span); else row(layer, row);
            }
            else missing.add(row);
        }
        missing.sort((a, b) -> Long.compare(header.offsets[a], header.offsets[b]));
        for (int i = 0; i < missing.size(); ) {
            int first = i;
            long start = header.offsets[missing.get(i)], end = start + header.counts[missing.get(i)];
            while (++i < missing.size()) {
                long offset = header.offsets[missing.get(i)], next = Math.max(end, offset + header.counts[missing.get(i)]);
                if (offset - end > MAX_GAP_BYTES || next - start > MAX_RUN_BYTES) break;
                end = next;
            }
            if (i - first == 1) { row(layer, missing.get(first)); continue; }
            byte[] run;
            URI file = base.resolve(layer.file);
            try { run = files.fetchNeeded(file, start, (int) (end - start), "Climate rows of " + layer.stem() + " are missing"); }
            catch (MissingTerrainException failure) {
                // Named by its first row: another run, or that row alone, may bring what this one lacked.
                int row = missing.get(first);
                throw failure.trouble() == null ? failure : new MissingTerrainException(failure.getMessage(), failure.trouble().of(header.offsets[row], header.counts[row]));
            }
            catch (IOException failure) { throw new MissingTerrainException("Climate rows of " + layer.stem() + " failed: " + failure); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MissingTerrainException("Interrupted reading climate rows of " + layer.stem());
            }
            for (int k = first; k < i; k++) {
                int row = missing.get(k), from = (int) (header.offsets[row] - start);
                byte[] raw = Arrays.copyOfRange(run, from, from + (int) header.counts[row]);
                if (ROW_CHUNKS) {
                    short[] decoded = files.accept(file, header.offsets[row], raw.length, "Climate row " + row + " of " + layer.stem() + " failed", raw, bytes -> decode(bytes, header));
                    DiskCache.save(cacheRoot.resolve(layer.stem() + "/" + row + ".z"), raw);
                    synchronized (recentRows) {
                        recentRows.putAndTrim(key(layer.ordinal(), row, 0), decoded, Math.min(24, maxRowsInMemory));
                    }
                    keep(layer, row, decoded, span);
                    continue;
                }
                cached(key(layer.ordinal(), row, 0), () -> {
                    short[] decoded = files.accept(file, header.offsets[row], raw.length, "Climate row " + row + " of " + layer.stem() + " failed", raw, bytes -> decode(bytes, header));
                    DiskCache.save(cacheRoot.resolve(layer.stem() + "/" + row + ".z"), raw);
                    return decoded;
                }, "climate row");
            }
        }
    }

    /** Whether a row is in memory or on disk already. */
    private boolean present(Layer layer, int row) {
        long key = key(layer.ordinal(), row, 0);
        // Chunks kept in memory came from the disk, or were written to it.
        if (!ROW_CHUNKS) synchronized (memory) { if (memory.containsKey(key)) return true; }
        return Files.isRegularFile(cacheRoot.resolve(layer.stem() + "/" + row + ".z"), LinkOption.NOFOLLOW_LINKS);
    }

    private static double kelvin(int value) { return value * 0.1 - 273.15; }

    // Rows -------------------------------------------------------------------------------------------

    /** One GeoTIFF's layout: where each pixel row's strip is, how it is stored and in which byte order. */
    record Header(long[] offsets, long[] counts, boolean deflate, boolean predictor, boolean littleEndian) {}

    private static long key(int layer, int row, int chunk) { return (long) layer << 40 | (long) row << 8 | chunk; }

    private short[] row(Layer layer, int row) {
        return (short[]) cached(key(layer.ordinal(), row, 0), () -> readRow(layer, row), "climate row");
    }

    /** A row's value at a column, from the chunk of the row holding it. */
    private short sample(Layer layer, int row, int column) {
        int chunk = column / DEM_CHUNK;
        return chunk(layer, row, chunk)[column - chunk * DEM_CHUNK];
    }

    /** Decodes a full 43,200-short row once (deduplicated per row) and retains it briefly for sibling chunk slices. */
    private short[] wholeRow(Layer layer, int row) {
        long rowKey = key(layer.ordinal(), row, 0);
        synchronized (recentRows) {
            short[] hit = recentRows.get(rowKey);
            if (hit != null) return hit;
        }
        short[] decoded = files.singleFlight(rowInFlight, rowKey, () -> readRow(layer, row), "climate row");
        synchronized (recentRows) {
            recentRows.putAndTrim(rowKey, decoded, Math.min(24, maxRowsInMemory));
        }
        return decoded;
    }

    /** Columns {@code chunk * DEM_CHUNK} on of a row. */
    private short[] chunk(Layer layer, int row, int chunk) {
        long chunkKey = key(layer.ordinal(), row, chunk + 1);
        Recent mine = recent.get();
        Object hit = mine.get(chunkKey);
        if (hit != null) return (short[]) hit;
        synchronized (memory) { hit = memory.get(chunkKey); }
        if (hit == null) {
            short[] slice = rowChunk(wholeRow(layer, row), chunk);
            synchronized (memory) {
                Object existing = memory.get(chunkKey);
                if (existing != null) {
                    hit = existing;
                } else {
                    memory.putAndTrim(chunkKey, slice, maxPiecesInMemory);
                    hit = slice;
                }
            }
        }
        mine.put(chunkKey, hit);
        return (short[]) hit;
    }

    private static short[] rowChunk(short[] row, int chunk) {
        int from = chunk * DEM_CHUNK;
        return Arrays.copyOfRange(row, from, Math.min(WIDTH, from + DEM_CHUNK));
    }

    /** Loads a row's chunks among {@code chunks} not already in memory, decoding the row at most once. */
    private void rowChunks(Layer layer, int row, java.util.Set<Integer> chunks) {
        boolean all = true;
        synchronized (memory) {
            for (int chunk : chunks) if (!memory.containsKey(key(layer.ordinal(), row, chunk + 1))) { all = false; break; }
        }
        if (all) return;
        short[] decoded = wholeRow(layer, row);
        keep(layer, row, decoded, chunks);
    }

    private void keep(Layer layer, int row, short[] decoded, java.util.Set<Integer> chunks) {
        synchronized (memory) {
            for (int chunk : chunks) {
                long key = key(layer.ordinal(), row, chunk + 1);
                if (!memory.containsKey(key)) memory.putAndTrim(key, rowChunk(decoded, chunk), maxPiecesInMemory);
            }
        }
    }

    /** Height in metres of a pixel in CHELSA's elevation grid (sea level where it has none). */
    private double height(int row, int column) {
        float[] chunk = (float[]) cached(key(DEM, row, column / DEM_CHUNK), () -> readDem(row, column / DEM_CHUNK), "climate elevation");
        return chunk[column % DEM_CHUNK];
    }

    private float[] demChunk(int row, int chunk) {
        return (float[]) cached(key(DEM, row, chunk), () -> readDem(row, chunk), "climate elevation");
    }

    private short[] peekRow(Layer layer, int row) { return (short[]) peek(key(layer.ordinal(), row, 0)); }
    private short[] peekChunk(Layer layer, int row, int chunk) { return (short[]) peek(key(layer.ordinal(), row, chunk + 1)); }
    private float[] peekDem(int row, int chunk) { return (float[]) peek(key(DEM, row, chunk)); }

    private Object peek(long key) {
        Recent mine = recent.get();
        Object hit = mine.get(key);
        if (hit != null) return hit;
        synchronized (memory) { hit = memory.get(key); }
        if (hit != null) mine.put(key, hit);
        return hit;
    }

    private Object cached(long key, RangeFiles.Load<Object> load, String piece) {
        Recent mine = recent.get();
        Object hit = mine.get(key);
        if (hit != null) return hit;
        synchronized (memory) { hit = memory.get(key); }
        if (hit == null) {
            hit = files.singleFlight(inFlight, key, load, piece);
            synchronized (memory) {
                memory.putAndTrim(key, hit, maxPiecesInMemory);
            }
        }
        mine.put(key, hit);
        return hit;
    }

    /** A thread's last sixteen pieces, replaced in turn: enough for every row one read touches. */
    private static final class Recent {
        final long[] keys = new long[16];
        final Object[] values = new Object[16];
        int next;

        Recent() { java.util.Arrays.fill(keys, -1); }

        Object get(long key) {
            for (int i = 0; i < 16; i++) if (keys[i] == key) return values[i];
            return null;
        }

        void put(long key, Object value) {
            keys[next] = key;
            values[next] = value;
            next = (next + 1) & 15;
        }
    }

    private short[] readRow(Layer layer, int row) throws IOException, InterruptedException {
        Header header = header(layer);
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(layer.stem() + "/" + row + ".z");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                short[] decoded = decode(DiskCache.read(cached), header);
                files.diskHits.incrementAndGet();
                return decoded;
            } catch (IOException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        long offset = header.offsets[row], count = header.counts[row];
        if (count <= 0 || count > MAX_ROW_BYTES) throw new MissingTerrainException("Unreadable climate row " + row + " of " + layer.stem());
        if (!allowNetwork) throw new MissingTerrainException("Climate row " + row + " of " + layer.stem() + " not cached and network access is disabled");
        URI file = base.resolve(layer.file);
        String message = "Climate row " + row + " of " + layer.stem() + " is missing";
        byte[] raw = files.fetchNeeded(file, offset, (int) count, message);
        short[] decoded = files.accept(file, offset, count, message, raw, bytes -> decode(bytes, header));
        if (cached != null) DiskCache.save(cached, raw);
        return decoded;
    }

    private float[] readDem(int row, int chunk) throws IOException, InterruptedException {
        int from = chunk * DEM_CHUNK, size = Math.min(WIDTH, from + DEM_CHUNK) - from;
        Path cached = cacheRoot == null ? null : cacheRoot.resolve("dem/" + row + "/" + chunk + ".f");
        byte[] raw = null;
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            // The cache trim, or another game sharing the folder, can take the file first: then fetch it.
            try { raw = DiskCache.read(cached); }
            catch (IOException gone) { raw = null; }
            // An earlier version kept a filtered network's page as heights: fetched again, where it can be.
            if (raw != null && raw.length == size * 4 && (!allowNetwork || heights(raw))) files.diskHits.incrementAndGet();
            else { Files.deleteIfExists(cached); raw = null; }
        }
        if (raw == null) {
            if (!allowNetwork) throw new MissingTerrainException("Climate elevation row " + row + " not cached and network access is disabled");
            // The grid is stored from its south edge up.
            long offset = ((long) (HEIGHT - 1 - row) * WIDTH + from) * 4;
            String message = "Climate elevation row " + row + " is missing";
            raw = files.fetchNeeded(base.resolve(DEM_FILE), offset, size * 4, message, bytes -> {
                if (!heights(bytes)) throw new IOException("heights that can't be");
                return bytes;
            });
            if (cached != null) DiskCache.save(cached, raw);
        }
        ByteBuffer in = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        float[] metres = new float[size];
        for (int i = 0; i < size; i++) {
            float geopotential = in.getFloat(i * 4);
            // Stored as geopotential (m^2/s^2); -99999 marks no data.
            metres[i] = geopotential <= -99998 || !Float.isFinite(geopotential) ? 0 : (float) (geopotential / GRAVITY);
        }
        return metres;
    }

    /**
     * Whether these can be the elevation grid's values, which have no other mark: text read as floats is mostly far beyond
     * any height. What is read as no data is no sign of that, nor are a few values out of place.
     */
    private static boolean heights(byte[] raw) {
        ByteBuffer in = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int beyond = 0;
        while (in.hasRemaining()) {
            float value = in.getFloat();
            if (Float.isFinite(value) && value > MOST_GEOPOTENTIAL) beyond++;
        }
        return beyond <= raw.length / 4 / 100;
    }

    static short[] decode(byte[] raw, Header header) throws IOException {
        int size = WIDTH * 2;
        byte[] bytes;
        if (!header.deflate) {
            if (raw.length != size) throw new IOException("Unexpected climate row size");
            bytes = raw;
        } else {
            try {
                bytes = new byte[size];
                if (Deflate.inflate(raw, bytes) != size) throw new IOException("Short climate row");
            } catch (DataFormatException malformed) {
                throw new IOException("Malformed climate row", malformed);
            }
        }
        ByteBuffer in = ByteBuffer.wrap(bytes).order(header.littleEndian ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        short[] values = new short[WIDTH];
        short previous = 0;
        for (int i = 0; i < WIDTH; i++) {
            short value = in.getShort(i * 2);
            // Horizontal differencing stores each value as the step from the one before.
            if (header.predictor) value += previous;
            values[i] = value;
            previous = value;
        }
        return values;
    }

    private Header header(Layer layer) {
        CompletableFuture<Header> have = headers.get(layer);
        if (have != null && have.isDone() && !have.isCompletedExceptionally()) return have.join();
        CompletableFuture<Header> mine = new CompletableFuture<>(), shared = headers.putIfAbsent(layer, mine);
        if (shared == null) {
            try { mine.complete(readHeader(layer)); }
            catch (Throwable failure) {
                files.failures.incrementAndGet();
                mine.completeExceptionally(failure);
                headers.remove(layer, mine);
            }
            shared = mine;
        }
        return files.await(shared, "climate header " + layer.stem());
    }

    private Header readHeader(Layer layer) throws IOException, InterruptedException {
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(layer.stem() + ".header");
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Header header = parse(DiskCache.read(cached));
                files.diskHits.incrementAndGet();
                return header;
            } catch (IOException | RuntimeException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        if (!allowNetwork) throw new MissingTerrainException("Climate " + layer.stem() + " not cached and network access is disabled");
        int size = HEADER_BYTES;
        while (true) {
            URI file = base.resolve(layer.file);
            RangeFiles.FetchResult sent = files.fetchResult(file, 0, size);
            if (!sent.isOk()) throw files.missing(file, 0, size, sent, "Climate file " + layer.file + " is missing");
            byte[] bytes = sent.bytes();
            try {
                Header header = parse(bytes);
                files.accepted(file, 0, size);
                if (cached != null) DiskCache.save(cached, bytes);
                return header;
            } catch (HeaderTooShort tooShort) {
                if (bytes.length < size || size >= MAX_HEADER_BYTES) throw files.wrong(file, 0, size, "Unreadable climate header " + layer.stem());
                size *= 2;
            } catch (IOException | RuntimeException unsound) {
                throw files.wrong(file, 0, size, "Unreadable climate header " + layer.stem() + ": " + unsound);
            }
        }
    }

    /** Reads the first image of a striped 16-bit single-band GeoTIFF on the CHELSA grid, one row per strip. */
    static Header parse(byte[] bytes) throws IOException {
        if (bytes.length < 8) throw new HeaderTooShort();
        ByteBuffer in = ByteBuffer.wrap(bytes);
        boolean little = bytes[0] == 'I';
        in.order(little ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        if (in.getShort(2) != 42) throw new IOException("Not a classic TIFF");
        long at = Integer.toUnsignedLong(in.getInt(4));
        if (at + 2 > bytes.length) throw new HeaderTooShort();
        int entries = Short.toUnsignedInt(in.getShort((int) at));
        if (at + 2 + entries * 12L > bytes.length) throw new HeaderTooShort();
        int width = 0, height = 0, bits = 0, compression = 1, samples = 1, rowsPerStrip = 0, predictor = 1;
        long[] offsets = null, counts = null;
        double[] scale = null, tie = null;
        for (int e = 0; e < entries; e++) {
            int entry = (int) at + 2 + e * 12;
            int tag = Short.toUnsignedInt(in.getShort(entry)), type = Short.toUnsignedInt(in.getShort(entry + 2));
            long count = Integer.toUnsignedLong(in.getInt(entry + 4));
            switch (tag) {
                case 256 -> width = (int) scalar(in, entry, type);
                case 257 -> height = (int) scalar(in, entry, type);
                case 258 -> bits = (int) scalar(in, entry, type);
                case 259 -> compression = (int) scalar(in, entry, type);
                case 273 -> offsets = array(in, bytes.length, entry, type, count);
                case 277 -> samples = (int) scalar(in, entry, type);
                case 278 -> rowsPerStrip = (int) scalar(in, entry, type);
                case 279 -> counts = array(in, bytes.length, entry, type, count);
                case 317 -> predictor = (int) scalar(in, entry, type);
                case 33550 -> scale = doubles(in, bytes.length, entry, type, count);
                case 33922 -> tie = doubles(in, bytes.length, entry, type, count);
                default -> { }
            }
        }
        if (bits != 16 || samples != 1 || (predictor != 1 && predictor != 2) || (compression != 1 && compression != 8 && compression != 32946))
            throw new IOException("Unsupported climate encoding");
        if (width != WIDTH || height != HEIGHT || rowsPerStrip != 1 || offsets == null || counts == null || offsets.length != HEIGHT || counts.length != HEIGHT)
            throw new IOException("Unsupported climate layout");
        // The grid must be CHELSA's: 30 arc-second pixels from 180 W, 84 N.
        if (scale == null || tie == null || scale.length < 2 || tie.length < 6 || Math.abs(scale[0] * PIXELS_PER_DEGREE - 1) > 1e-6
                || Math.abs(scale[1] * PIXELS_PER_DEGREE - 1) > 1e-6 || Math.abs(tie[3] - WEST) > 1e-3 || Math.abs(tie[4] - NORTH) > 1e-3)
            throw new IOException("Unexpected climate grid");
        return new Header(offsets, counts, compression != 1, predictor == 2, little);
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

    public record Stats(long downloads, long diskHits, long failures, int residentRows) {}

    @Override public void close() { files.close(); }
}
