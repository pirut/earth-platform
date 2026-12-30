package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Iceland from ÍslandsDEM v1.0, the national elevation model at 2 m, laid over the composite, dataset id {@value #ID}. The
 * composite reads ArcticDEM there, in places a height above the ellipsoid and in others above the sea: along Reykjavík's
 * waterfront the two meet in a step of 69 m, and the shift that corrects it leaves sea where the town stands. ÍslandsDEM is
 * one surface in heights above the sea, on Iceland's own Lambert grid (ISN2016). It is a surface model, so roofs stay in it.
 *
 * <p>Tiles of zoom 14 and 15 read the 2 m model, in 70 sheets of 50 km square of which only the blocks a tile touches are
 * fetched; coarser ones read the same model at 10, 20 or 50 m from whole-country files. Each file's version is kept in
 * {@code islandsdem-v1.txt}: a file that changed, or cannot be read, leaves its own tiles unmade rather than made without it,
 * and is asked for again after a pause.
 *
 * <p>Unlike the other national layers this one writes over pixels of exactly 0, the generator's open sea, because that is
 * what the composite's error leaves on land. The model holds nothing over open sea, so the sea stays. Water it does hold, in
 * harbours and river mouths, reads within a tide of 0, and there the composite's sea and sea bed are kept ({@link #SHORE}).
 */
public final class IslandsDemElevation implements ElevationLayer, AutoCloseable {
    public static final String ID = "islandsdem-v1";
    public static final String ATTRIBUTION = "Iceland: ÍslandsDEM v1.0, Natural Science Institute of Iceland (Náttúrufræðistofnun), "
            + "CC BY 4.0, resampled by Earth Platform";
    public static final URI SHEETS = URI.create("https://gis.lmi.is/gisdata/public/IslandsDEM/v1.0/");
    public static final URI COUNTRY = URI.create("https://ftp.lmi.is/gisdata/raster/");
    public static final int MIN_ZOOM = 9;
    /** Metres above the sea under which the model is taken to be reading water where the composite has the sea or its bed. */
    static final double SHORE = 1;
    /**
     * Metres below which the model is taken to be reading ground, as in a quarry. The tide falls about 2.5 m under the sea's mean
     * in Breiðafjörður, and the model's readings of the water round the whole coast spread to about twice that.
     */
    static final double TIDE = -5;
    /** Metres over which the model eases into the composite where it ends on land. */
    static final double EASE = 40;
    private static final float NO_DATA = -Float.MAX_VALUE, LOWEST = -100, HIGHEST = 2300;
    private static final int SIZE = TerrariumTileSource.TILE_SIZE, SEA_ZOOM = 11;
    /** The sheets' north-west corner, their side, and how many stand in a row. */
    private static final double WEST = 2_440_000, NORTH = 480_000, SHEET = 50_000;
    private static final int ACROSS = 11;
    /** Metres to a pixel of the whole-country files, by their number. */
    private static final int[] COUNTRY_PIXELS = {10, 20, 50};
    private static final Map<String, String> VERSIONS = versions();

    private final FloatCogs sheets, country;
    private final GlobalElevation.Tiles composite;
    private final Map<String, String> versions;

    /**
     * @param sheets            URI prefix of the 2 m sheets
     * @param country           URI prefix of the whole-country files
     * @param composite         the tiles as they are before any layer, which tell sea from land where the model has nothing; it
     *                          must fail rather than give a tile that is not whole, as {@link TerrariumTileSource#mended} does
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept (1 MiB each)
     */
    public IslandsDemElevation(URI sheets, URI country, GlobalElevation.Tiles composite, Path cacheRoot, boolean allowNetwork,
                               int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this(sheets, country, composite, VERSIONS, cacheRoot, allowNetwork, maxBlocksInMemory, maxConcurrentTransfers, timeout);
    }

    /** @param versions each file's ETag, by a sheet's number or a whole-country file's pixel */
    IslandsDemElevation(URI sheets, URI country, GlobalElevation.Tiles composite, Map<String, String> versions, Path cacheRoot, boolean allowNetwork,
                        int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this.composite = composite;
        this.versions = versions;
        this.sheets = new FloatCogs("ÍslandsDEM elevation", ID, "earth-islands-io", sheets,
                file -> "IslandsDEMv1.0_2x2m_zmasl_isn2016_" + number(file) + ".tif", file -> versions.get(number(file)),
                (file, header) -> placed(header, 2, file % ACROSS * SHEET, file / ACROSS * SHEET), NO_DATA, LOWEST, HIGHEST,
                cacheRoot, allowNetwork, maxBlocksInMemory, maxConcurrentTransfers, timeout);
        this.country = new FloatCogs("ÍslandsDEM elevation", ID, "earth-iceland-io", country,
                file -> "IslandsDEMv1.0_" + pixel(file) + "m_isn2016_zmasl.tif", file -> versions.get(pixel(file)),
                (file, header) -> placed(header, COUNTRY_PIXELS[file], 0, 0), NO_DATA, LOWEST, HIGHEST,
                cacheRoot, allowNetwork, Math.min(32, maxBlocksInMemory), maxConcurrentTransfers, timeout);
    }

    /** Whether a file has pixels of {@code pixel} metres and its corner so far east and south of the country's. */
    private static boolean placed(FloatCogs.Header header, int pixel, double east, double south) {
        return header.pixelX() == pixel && header.pixelY() == pixel && Math.abs(header.x0() - WEST - east) <= 0.01 && Math.abs(NORTH - south - header.y0()) <= 0.01;
    }

    private static String number(int sheet) { return (sheet < 10 ? "0" : "") + sheet; }
    private static String pixel(int file) { return COUNTRY_PIXELS[file] + "x" + COUNTRY_PIXELS[file]; }

    /** Lines of a file's sheet number or pixel, its ETag and its size. */
    private static Map<String, String> versions() {
        Map<String, String> out = new HashMap<>();
        try (var lines = new BufferedReader(new InputStreamReader(IslandsDemElevation.class.getResourceAsStream(ID + ".txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = lines.readLine()) != null; ) {
                String[] parts = line.split(" ");
                out.put(parts[0], '"' + parts[1] + '"');
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read the ÍslandsDEM index", failure);
        }
        return Map.copyOf(out);
    }

    @Override public String id() { return ID; }
    @Override public boolean usesPrefetch() { return false; }

    @Override public boolean covers(int zoom, int x, int y) {
        if (zoom < MIN_ZOOM || zoom > TerrariumTileSource.MAX_ZOOM) return false;
        double world = (double) SIZE * (1L << zoom);
        double north = MercatorTileLayer.latitude(world, (double) y * SIZE), south = MercatorTileLayer.latitude(world, (double) (y + 1) * SIZE);
        double west = (double) x * SIZE / world * 360 - 180, east = (double) (x + 1) * SIZE / world * 360 - 180;
        return south < 66.65 && north > 63.25 && east > -24.75 && west < -13.2;
    }

    /** @param whole whether the model alone decides every pixel, whatever the tile holds */
    private record Readings(double[] heights, float[] weights, boolean whole) {
        static final Readings NONE = new Readings(null, null, false);
    }

    @Override public Object plan(int zoom, int x, int y) { return read(zoom, x, y); }
    @Override public boolean replaces(Supplier<Object> plan) { return plan.get() instanceof Readings ahead && ahead.whole; }
    /** All but those of the coast. */
    @Override public boolean replacesMost() { return true; }

    @Override public void refine(int zoom, int x, int y, float[] values) { refine(zoom, x, y, values, null); }
    @Override public void refine(int zoom, int x, int y, float[] values, Object plan) {
        Readings r = plan instanceof Readings p ? p : read(zoom, x, y);
        if (r.heights == null) return;
        for (int at = 0; at < values.length; at++) {
            double height = r.heights[at];
            float own = values[at], weight = r.weights == null ? 1 : r.weights[at];
            if (Double.isNaN(height)) continue;
            // Water the model holds: the composite's sea and bathymetry stay. Lower ground is a pit, and wins over whatever the
            // composite has above it; a deeper bed stays, as the few such readings there are lie at the shore.
            boolean pit = height < TIDE;
            if (own <= 0 && height < SHORE && !(pit && height < own)) continue;
            // A sea the composite should not have is replaced whole: easing would only bring part of it back.
            boolean replaced = own <= 0 && !pit || weight == 1;
            if (!replaced && weight == 0) continue;
            float result = (float) (replaced ? height : own + weight * (height - own));
            values[at] = result == 0 ? Float.MIN_VALUE : result;
        }
    }

    /** The model's pixels under a tile and a little round it, columns from the west and rows from the north of the country's grid. */
    private record Window(int spacing, int left, int top, int width, int height) {
        double east(int column) { return WEST + (left + column + 0.5) * spacing; }
        double north(int row) { return NORTH - (top + row + 0.5) * spacing; }
    }

    private Readings read(int zoom, int x, int y) {
        if (!covers(zoom, x, y)) return Readings.NONE;
        double[] east = new double[SIZE * SIZE], north = new double[east.length];
        SwissAlti3dElevation.positions((double) SIZE * (1L << zoom), x, y, east, north, IslandsDemElevation::project);
        int spacing = zoom >= 14 ? 2 : zoom == 13 ? 10 : zoom >= 11 ? 20 : 50;
        Window window = window(spacing, east, north);
        float[] source = new float[window.width * window.height];
        Arrays.fill(source, Float.NaN);
        if (!(spacing == 2 ? readSheets(window, source) : readCountry(window, source))) return Readings.NONE;
        // Among pixels wider than the whole of it there is nothing to ease over.
        return interpolate(zoom, east, north, window, source, EASE < spacing ? null : ease(window, source));
    }

    private static Window window(int spacing, double[] east, double[] north) {
        double west = Double.MAX_VALUE, right = -Double.MAX_VALUE, bottom = west, top = right;
        for (int at = 0; at < east.length; at++) {
            west = Math.min(west, east[at]);
            right = Math.max(right, east[at]);
            bottom = Math.min(bottom, north[at]);
            top = Math.max(top, north[at]);
        }
        int margin = (int) Math.ceil(EASE / spacing) + 2;
        int left = (int) Math.floor((west - WEST) / spacing) - margin, first = (int) Math.floor((NORTH - top) / spacing) - margin;
        return new Window(spacing, left, first, (int) Math.floor((right - WEST) / spacing) + margin + 1 - left,
                (int) Math.floor((NORTH - bottom) / spacing) + margin + 1 - first);
    }

    /** Fills a window from the sheets it touches; false when it touches none. */
    private boolean readSheets(Window window, float[] source) {
        int side = (int) SHEET / window.spacing;
        List<Integer> touched = new ArrayList<>();
        for (int row = Math.max(0, Math.floorDiv(window.top, side)); row <= Math.floorDiv(window.top + window.height - 1, side); row++)
            for (int column = Math.max(0, Math.floorDiv(window.left, side)); column <= Math.min(ACROSS - 1, Math.floorDiv(window.left + window.width - 1, side)); column++)
                if (versions.containsKey(number(row * ACROSS + column))) touched.add(row * ACROSS + column);
        if (touched.isEmpty()) return false;
        sheets.headers(touched);
        FloatCogs.Reader reader = sheets.reader();
        for (int sheet : touched) pixels(reader, sheet, window, sheet % ACROSS * side, sheet / ACROSS * side, null);
        reader.load();
        for (int sheet : touched) pixels(reader, sheet, window, sheet % ACROSS * side, sheet / ACROSS * side, source);
        return true;
    }

    private boolean readCountry(Window window, float[] source) {
        int file = Arrays.binarySearch(COUNTRY_PIXELS, window.spacing);
        FloatCogs.Reader reader = country.reader();
        pixels(reader, file, window, 0, 0, null);
        reader.load();
        pixels(reader, file, window, 0, 0, source);
        return true;
    }

    /** Copies what a window has of a file whose first pixel is the country's {@code column} and {@code row}, or, without a source to fill, notes its blocks. */
    private static void pixels(FloatCogs.Reader reader, int file, Window window, int column, int row, float[] source) {
        FloatCogs.Grid grid = reader.grid(file, 0, WEST + (column + 0.5) * window.spacing, NORTH - (row + 0.5) * window.spacing);
        if (grid == null) throw new MissingTerrainException("ÍslandsDEM file " + file + " has no pixels");
        int left = Math.max(0, window.left - column), right = Math.min(grid.level().width(), window.left + window.width - column);
        int top = Math.max(0, window.top - row), bottom = Math.min(grid.level().height(), window.top + window.height - row);
        if (left >= right || top >= bottom) return;
        if (source == null) {
            reader.wantPixels(grid, left, top, right, bottom);
            return;
        }
        int first = (top + row - window.top) * window.width + left + column - window.left;
        reader.pixels(grid, left, top, right, bottom, source, first, window.width);
        // Beyond Iceland's lowest and highest ground: no data, or damage.
        for (int j = top; j < bottom; j++, first += window.width) for (int at = first; at < first + right - left; at++)
            if (!(source[at] >= LOWEST && source[at] <= HIGHEST)) source[at] = Float.NaN;
    }

    /** How much of the model each pixel takes: 0 where it ends on land, 1 from {@link #EASE} m inside. Null for 1 everywhere. */
    private float[] ease(Window window, float[] source) {
        int width = window.width, height = window.height;
        // Where the model ends, as pixels of the composite's zoom 11, and the tiles that tell which of those are land.
        Map<Integer, Long> gaps = new HashMap<>();
        Map<Long, float[]> tiles = new ConcurrentHashMap<>();
        Set<Long> wanted = new HashSet<>();
        double[] place = new double[2];
        for (int at = 0; at < source.length; at++) {
            // Only a gap beside data matters, and most are the open sea's.
            if (!Float.isNaN(source[at]) || !beside(source, width, height, at)) continue;
            geographic(window.east(at % width), window.north(at / width), place);
            long size = (long) SIZE << SEA_ZOOM, column = (long) Math.floor((place[1] + 180) / 360 * size);
            double sine = Math.sin(Math.toRadians(place[0]));
            long row = (long) Math.floor((0.5 - Math.log((1 + sine) / (1 - sine)) / (4 * Math.PI)) * size);
            gaps.put(at, row << 32 | column);
            for (long r : new long[] {row - 1, row + 1}) for (long c : new long[] {column - 1, column + 1}) wanted.add(r / SIZE << 32 | c / SIZE);
        }
        if (gaps.isEmpty()) return null;
        List<Runnable> loads = new ArrayList<>();
        for (long key : wanted) loads.add(() -> tiles.put(key, composite.tile(SEA_ZOOM, (int) key, (int) (key >> 32))));
        if (loads.size() == 1) loads.get(0).run();
        else RangeFiles.all(loads);
        boolean[] ends = new boolean[source.length];
        boolean any = false;
        Map<Long, Boolean> known = new HashMap<>();
        for (var gap : gaps.entrySet()) any |= ends[gap.getKey()] = known.computeIfAbsent(gap.getValue(), pixel -> land(pixel >> 32, pixel & 0xFFFFFFFFL, tiles));
        if (!any) return null;
        double[] across = new double[height];
        Arrays.fill(across, window.spacing);
        return LayerEdge.weights(ends, across, window.spacing, EASE);
    }

    private static boolean beside(float[] source, int width, int height, int at) {
        int column = at % width, row = at / width;
        return column > 0 && !Float.isNaN(source[at - 1]) || column < width - 1 && !Float.isNaN(source[at + 1])
                || row > 0 && !Float.isNaN(source[at - width]) || row < height - 1 && !Float.isNaN(source[at + width]);
    }

    /** Whether the composite has land at a pixel of zoom {@value #SEA_ZOOM} (about 33 m) and at all those round it. */
    private static boolean land(long row, long column, Map<Long, float[]> tiles) {
        for (long r = row - 1; r <= row + 1; r++) for (long c = column - 1; c <= column + 1; c++)
            if (tiles.get(r / SIZE << 32 | c / SIZE)[(int) (r % SIZE) * SIZE + (int) (c % SIZE)] <= 0) return false;
        return true;
    }

    private static Readings interpolate(int zoom, double[] east, double[] north, Window window, float[] source, float[] ease) {
        double[] heights = new double[east.length];
        float[] weights = ease == null ? null : new float[east.length];
        boolean whole = true;
        // A tile's pixels of zoom 14 are two of the model's across: each takes the mean of four places in it, a quarter of it off its middle.
        double[] offsets = zoom == 14 || zoom == 11 || zoom == 9 ? new double[] {-0.5, 0.5} : new double[] {0};
        for (int at = 0; at < east.length; at++) {
            double fx = (east[at] - WEST) / window.spacing - 0.5 - window.left, fy = (NORTH - north[at]) / window.spacing - 0.5 - window.top;
            double sum = 0;
            int read = 0;
            for (double dy : offsets) for (double dx : offsets) {
                double height = bilinear(source, window.width, fx + dx, fy + dy);
                if (Double.isNaN(height)) continue;
                sum += height;
                read++;
            }
            heights[at] = read * 2 > offsets.length * offsets.length ? sum / read : Double.NaN;
            if (ease != null) weights[at] = ease[(int) Math.round(fy) * window.width + (int) Math.round(fx)];
            whole &= heights[at] >= SHORE && (ease == null || weights[at] == 1);
        }
        return new Readings(heights, weights, whole);
    }

    /** Bilinear over the pixels with data round a place, NaN where they carry no more than half of it. */
    private static double bilinear(float[] source, int width, double fx, double fy) {
        int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
        double tx = fx - i, ty = fy - j, sum = 0, share = 0;
        for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
            float v = source[(j + dj) * width + i + di];
            if (Float.isNaN(v)) continue;
            double w = (di == 0 ? 1 - tx : tx) * (dj == 0 ? 1 - ty : ty);
            sum += w * v;
            share += w;
        }
        return share > 0.5 ? sum / share : Double.NaN;
    }

    // Projection -----------------------------------------------------------------------------------

    /** ISN2016 / Lambert 2016 (EPSG:8088): conformal conic on GRS 80, true along 64.25 and 65.75 N, from 65 N 19 W. */
    private static final double A = 6_378_137, E = Math.sqrt(0.00669438002290342), ORIGIN = Math.toRadians(-19), N, AF, RHO0;
    static {
        double phi1 = Math.toRadians(64.25), phi2 = Math.toRadians(65.75);
        N = (Math.log(m(phi1)) - Math.log(m(phi2))) / (Math.log(t(phi1)) - Math.log(t(phi2)));
        AF = A * m(phi1) / (N * Math.pow(t(phi1), N));
        RHO0 = AF * Math.pow(t(Math.toRadians(65)), N);
    }

    private static double m(double phi) { return Math.cos(phi) / Math.sqrt(1 - E * E * Math.sin(phi) * Math.sin(phi)); }
    private static double t(double phi) {
        double s = E * Math.sin(phi);
        return Math.tan(Math.PI / 4 - phi / 2) / Math.pow((1 - s) / (1 + s), E / 2);
    }

    /** East and north in metres of a latitude and longitude; ISN2016 is WGS 84 to within a few decimetres. */
    static void project(double latitude, double longitude, double[] out) {
        double rho = AF * Math.pow(t(Math.toRadians(latitude)), N), theta = N * (Math.toRadians(longitude) - ORIGIN);
        out[0] = 2_700_000 + rho * Math.sin(theta);
        out[1] = 300_000 + RHO0 - rho * Math.cos(theta);
    }

    /** The latitude and longitude of an east and north. */
    static void geographic(double east, double north, double[] out) {
        double dx = east - 2_700_000, dy = RHO0 - (north - 300_000), t = Math.pow(Math.hypot(dx, dy) / AF, 1 / N);
        double phi = Math.PI / 2 - 2 * Math.atan(t);
        for (int i = 0; i < 5; i++) {
            double s = E * Math.sin(phi);
            phi = Math.PI / 2 - 2 * Math.atan(t * Math.pow((1 - s) / (1 + s), E / 2));
        }
        out[0] = Math.toDegrees(phi);
        out[1] = Math.toDegrees(Math.atan2(dx, dy) / N + ORIGIN);
    }

    /** For tests: how long a file that was refused is not asked for again. */
    void refusedFor(long nanos) {
        sheets.setForbiddenTtlNanos(nanos);
        country.setForbiddenTtlNanos(nanos);
    }

    @Override public void close() {
        sheets.close();
        country.close();
    }
}
