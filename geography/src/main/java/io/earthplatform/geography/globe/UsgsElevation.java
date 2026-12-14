package io.earthplatform.geography.globe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The United States from the USGS 3D Elevation Program's 1/3 arc-second (about 10 m) DEM, laid over
 * the Terrarium composite, dataset id {@value #DATASET_ID}. The composite carries an older release
 * of the same model, and in places it is badly wrong: above Niagara Falls it puts the upper river at
 * Lake Ontario's level, 90 m below its real surface. 3DEP is bare-earth (lidar where flown) in
 * NAVD 88 heights, the composite's own datum there.
 *
 * <p>The model comes in 1° cells, one cloud-optimised GeoTIFF each on the USGS National Map's AWS
 * bucket, read with {@link FloatCogs}. Each cell is pinned to its newest dated release as of this
 * dataset ({@code 3dep-13-v1.txt}), so a world reads the same bytes even after the USGS republishes a
 * cell; cells outside the list (outside the United States) are never asked for. Each tile pixel
 * takes 3DEP read at about its own size. Where 3DEP has no data, over the sea and past the border,
 * the tile keeps its own values, blended over a few of 3DEP's pixels. Open sea (exactly 0) is left
 * as it is, and so is the composite's bathymetry where 3DEP reads sea level or below.
 */
public final class UsgsElevation implements ElevationLayer, AutoCloseable {
    public static final String DATASET_ID = "3dep-13-v1";
    /**
     * The same data read lighter: tiles of zoom 12 and coarser read 3DEP no finer than its 40 m
     * overview, as wide water and bare-earth surveys read those tiles far out and the finer overview
     * was most of a first visit's download.
     */
    public static final String COARSE_ID = "3dep-13-v2";
    /**
     * Lighter again, pinned by worlds made since: 3DEP no finer than 80 m in tiles of zoom 12 and
     * coarser, 40 m at zoom 13 and 20 m at zoom 14; zoom 15, the ground a player stands on, reads
     * it at full detail. Worlds pinned to {@link #DATASET_ID} or {@link #COARSE_ID} keep theirs.
     */
    public static final String GRADED_ID = "3dep-13-v3";

    /**
     * Finer near the player than {@link #GRADED_ID}: zoom 14 reads 3DEP at its full 10 m and zoom 13 at
     * 20 m. Zoom 12 and coarser stay at 80 m, the grid hydrology routes water on, as there.
     */
    public static final String DETAILED_ID = "3dep-13-v4";

    /** How a world reads 3DEP, by the id it pinned. */
    public enum Reading {
        FULL(DATASET_ID, 0, 0, 0, 0),
        COARSE(COARSE_ID, 0, 0, 2, 2),
        GRADED(GRADED_ID, 1, 2, 3, 3),
        DETAILED(DETAILED_ID, 0, 1, 3, 3);

        final String id;
        /** Finest overview read at zooms 14, 13 and 12, and at 11 and coarser (each a halving from 10 m). */
        private final int at14, at13, at12, below;

        Reading(String id, int at14, int at13, int at12, int below) {
            this.id = id; this.at14 = at14; this.at13 = at13; this.at12 = at12; this.below = below;
        }

        int finest(int zoom) {
            return zoom >= 15 ? 0 : zoom == 14 ? at14 : zoom == 13 ? at13 : zoom == 12 ? at12 : below;
        }

        public static Reading of(String id) {
            for (Reading reading : values()) if (reading.id.equals(id)) return reading;
            return null;
        }
    }
    public static final String ATTRIBUTION = "United States: USGS 3D Elevation Program 1/3 arc-second DEM (public domain)";
    /** Metres 3DEP must read where the composite has exactly 0 for that 0 to be a void, not sea. */
    static final double VOID_ABOVE_SEA = 50;
    /** Terrarium depth below which a pixel under shallow 3DEP is a corrupt coastal pit, not nearshore bathymetry. */
    static final float PIT_DEPTH = -60f;
    /** Shallow 3DEP floor above which a deep negative Terrarium pixel counts as a pit rather than a below-sea basin. */
    private static final double SHALLOW_3DEP = -5;
    /** Depth up to which a pit's resampled rim around a core deeper than {@value #PIT_DEPTH} m also takes 3DEP. */
    private static final float PIT_RIM = -2f;
    /** Maximum pixel steps from a pit core that its rim flood-fill may reach. */
    private static final int PIT_REACH = 16;
    public static final URI AWS_3DEP = URI.create("https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/13/TIFF/historical/");
    /** Coarser tiles cover so much ground that they are left to the composite. */
    public static final int MIN_ZOOM = 8;
    /** Degrees per pixel at full resolution. */
    private static final double PIXEL = 1.0 / 10800;
    private static final int MAX_OVERVIEW = 5;
    /** Release date of each 1° cell, by {@link #cell}. */
    private static final Map<Integer, String> RELEASES = releases();

    private final FloatCogs files;
    private final Reading reading;

    /**
     * @param base              URI prefix the dated cells are named under
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept (up to 1 MiB each)
     */
    public UsgsElevation(URI base, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        this(base, cacheRoot, allowNetwork, maxBlocksInMemory, maxConcurrentTransfers, timeout, Reading.FULL);
    }

    /** @param reading how finely tiles of each zoom read 3DEP, as its id is pinned */
    public UsgsElevation(URI base, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout,
                         Reading reading) throws IOException {
        this.reading = java.util.Objects.requireNonNull(reading);
        files = new FloatCogs("USGS 3DEP elevation", DATASET_ID, "earth-3dep-io", base, UsgsElevation::name, -999999f,
                cacheRoot, allowNetwork, maxBlocksInMemory, maxConcurrentTransfers, timeout);
    }

    @Override public String id() { return reading.id; }

    @Override public boolean covers(int zoom, int x, int y) {
        if (zoom < MIN_ZOOM) return false;
        int size = TerrariumTileSource.TILE_SIZE;
        double world = (double) size * (1L << zoom);
        double north = Mercator.latitude((double) y * size, world), south = Mercator.latitude((double) (y + 1) * size, world);
        double west = (double) x * size / world * 360 - 180, east = (double) (x + 1) * size / world * 360 - 180;
        for (int top = (int) Math.ceil(south); top <= (int) Math.ceil(north); top++)
            for (int left = (int) Math.floor(west); left <= (int) Math.floor(east); left++) {
                if (RELEASES.containsKey(key(top, Math.floorMod(left + 180, 360) - 180))) return true;
            }
        return false;
    }

    @Override public boolean usesPrefetch() { return false; }

    /** What 3DEP holds under a tile's pixels: each one's share of data around it, and its metres where that share is over half. */
    private record Readings(double[] shares, double[] metres, boolean whole) {
        /** A tile 3DEP has nothing for. */
        static final Readings NONE = new Readings(null, null, false);
    }

    /** The weight 3DEP has over a tile's own value where its share of data is {@code share}, over half. */
    private static double weight(double share) {
        double s = Math.min(1, (share - 0.5) * 2);
        return s * s * (3 - 2 * s);
    }

    /**
     * Whether 3DEP alone decides every pixel: all of them at full weight and standing {@value #VOID_ABOVE_SEA} m
     * or more above the sea, where {@link #refine} keeps neither the tile's bathymetry nor its open sea and
     * writes 3DEP's metres whatever the tile held.
     */
    private static boolean whole(double[] shares, double[] metres) {
        for (int at = 0; at < shares.length; at++)
            if (!(shares[at] > 0.5 && weight(shares[at]) == 1 && metres[at] >= VOID_ABOVE_SEA)) return false;
        return true;
    }

    @Override public boolean replaces(java.util.function.Supplier<Object> plan) {
        return plan.get() instanceof Readings ahead && ahead.whole;
    }

    @Override public Object plan(int zoom, int x, int y) { return read(zoom, x, y); }

    @Override public void refine(int zoom, int x, int y, float[] values) { refine(zoom, x, y, values, null); }

    @Override public void refine(int zoom, int x, int y, float[] values, Object plan) {
        Readings readings = plan instanceof Readings ahead ? ahead : read(zoom, x, y);
        if (readings.shares == null) return;
        double[] shares = readings.shares, read = readings.metres;
        boolean[] pits = coastalPits(values, shares, read);
        for (int at = 0; at < shares.length; at++) {
            double share = shares[at];
            if (share <= 0.5) continue;
            float own = values[at];
            double metres = read[at];
            if (Double.isNaN(metres)) continue;
            // 3DEP has no bathymetry; the composite's stays, except for corrupt coastal pits under shallow 3DEP.
            if (metres <= 0 && own < 0 && (pits == null || !pits[at])) continue;
            // Exactly 0 is open sea to the generator, and stays sea unless 3DEP has data all around it and
            // stands well above the sea there. The composite has voids of 0 inland, pits hundreds of metres
            // deep in a mountainside or a lake, that this fills. 3DEP also covers bays and sounds at a few
            // metres, and a coarse pixel of sea under a bluff reads a few tens, so lower readings stay sea.
            if (own == 0 && (share < 1 - 1e-9 || metres < VOID_ABOVE_SEA)) continue;
            // At full weight 3DEP's own metres, to the bit whatever the tile held: the sum below gives them too but
            // for a rounding in a double's last place, and a tile 3DEP decides alone skips the layers before (whole()).
            double weight = weight(share);
            float out = weight == 1 ? (float) metres : (float) (own + weight * (metres - own));
            // Exactly 0 means open sea to the generator.
            values[at] = out == 0 ? Float.MIN_VALUE : out;
        }
    }

    /**
     * Marks corrupt negative Terrarium pits (deeper than {@value #PIT_DEPTH} m) and their connected resampled rims
     * (deeper than {@value #PIT_RIM} m within {@value #PIT_REACH} pixels) where 3DEP reads shallow coastal elevation
     * ({@value #SHALLOW_3DEP}..0 m). Returns null when the tile has none, leaving normal bathymetry untouched.
     */
    private static boolean[] coastalPits(float[] values, double[] shares, double[] read) {
        int pixels = values.length, size = TerrariumTileSource.TILE_SIZE;
        boolean[] pits = null;
        int[] queue = null, dist = null;
        int head = 0, tail = 0;
        for (int at = 0; at < pixels; at++) {
            if (shares[at] <= 0.5 || values[at] >= PIT_DEPTH) continue;
            double m = read[at];
            if (Double.isNaN(m) || m > 0 || m <= SHALLOW_3DEP) continue;
            if (pits == null) {
                pits = new boolean[pixels];
                queue = new int[pixels];
                dist = new int[pixels];
            }
            pits[at] = true;
            queue[tail++] = at;
        }
        if (pits == null) return null;
        while (head < tail) {
            int at = queue[head++], d = dist[at];
            if (d >= PIT_REACH) continue;
            int px = at % size, py = at / size;
            for (int dir = 0; dir < 4; dir++) {
                int nx = px + (dir == 0 ? 1 : dir == 1 ? -1 : 0);
                int ny = py + (dir == 2 ? 1 : dir == 3 ? -1 : 0);
                if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue;
                int n = ny * size + nx;
                if (pits[n] || shares[n] <= 0.5 || values[n] >= PIT_RIM) continue;
                double m = read[n];
                if (Double.isNaN(m) || m > 0 || m <= SHALLOW_3DEP) continue;
                pits[n] = true;
                dist[n] = d + 1;
                queue[tail++] = n;
            }
        }
        return pits;
    }

    /**
     * Reads 3DEP under a tile. None of it waits on the tile's own pixels, so on a first visit it runs beside their
     * download ({@link #plan}) rather than after it and the layers before this one.
     */
    private Readings read(int zoom, int x, int y) {
        if (zoom < MIN_ZOOM) return Readings.NONE;
        int size = TerrariumTileSource.TILE_SIZE;
        double world = (double) size * (1L << zoom);
        double north = Mercator.latitude((double) y * size, world), south = Mercator.latitude((double) (y + 1) * size, world);
        double west = (double) x * size / world * 360 - 180, east = (double) (x + 1) * size / world * 360 - 180;
        java.util.List<Integer> listedCells = cells(north, south, west, east);
        if (listedCells.isEmpty()) return Readings.NONE;
        // Read 3DEP at about the tile's pixel size, measured north-south at its centre.
        double centre = Mercator.latitude((y + 0.5) * size, world);
        double pixel = 360 / world * Math.cos(Math.toRadians(centre));
        int overview = Math.max(0, Math.min(MAX_OVERVIEW, (int) Math.floor(Math.log(pixel / PIXEL) / Math.log(2))));
        overview = Math.max(overview, reading.finest(zoom));
        int edge = Math.min(MAX_OVERVIEW, overview + 2);
        // Reads go in three passes, each first loading together the 3DEP pieces it needs, so a tile
        // first seen waits about as long as its slowest download rather than all of them in turn:
        // the cells' headers, the coarse overview that gives each pixel's share of data, then the
        // overview read where that share is enough.
        files.headers(listedCells);
        FloatCogs.Reader read = files.reader();
        int pixels = size * size;
        int[] cells = new int[pixels];
        FloatCogs.Grid[] grids = new FloatCogs.Grid[pixels];
        double[] longitudes = new double[size], latitudes = new double[size];
        around(read, zoom, x, y, edge, longitudes, latitudes, cells, grids);
        read.load();
        double[] shares = new double[pixels];
        if (!shares(read, overview, longitudes, latitudes, cells, grids, shares)) return Readings.NONE;
        read.load();
        double[] metres = metres(read, overview, longitudes, latitudes, cells, grids, shares);
        return new Readings(shares, metres, whole(shares, metres));
    }

    // The three passes' loops, each in a method of its own that never waits on a download: read() waits between
    // them, and holds no loop itself. A thread that waited inside a method whose loop Java had compiled while it
    // ran (as these are, over a tile's 65,536 pixels) is what a crash of Java itself followed on a first visit,
    // when the read ran on a virtual thread of its own beside the tile's download.

    /** First pass: each pixel's centre, its cell and the coarse overview about it, noted for {@link FloatCogs.Reader#load}. */
    private static void around(FloatCogs.Reader read, int zoom, int x, int y, int edge, double[] longitudes, double[] latitudes,
                               int[] cells, FloatCogs.Grid[] grids) {
        int size = TerrariumTileSource.TILE_SIZE, pixels = size * size;
        double world = (double) size * (1L << zoom);
        for (int i = 0; i < size; i++) longitudes[i] = ((double) x * size + i + 0.5) / world * 360 - 180;
        for (int j = 0; j < size; j++) latitudes[j] = Mercator.latitude((double) y * size + j + 0.5, world);
        int lastCell = Integer.MIN_VALUE;
        boolean listed = false;
        for (int at = 0; at < pixels; at++) {
            double lat = latitudes[at / size], lon = longitudes[at % size];
            int cell = cell(lat, lon);
            if (cell != lastCell) {
                lastCell = cell;
                listed = RELEASES.containsKey(cell);
            }
            if (!listed) continue;
            FloatCogs.Grid around = read.grid(cell, edge, lon, lat);
            if (around == null) continue;
            cells[at] = cell;
            grids[at] = around;
            read.wantCoverage(around, lon, lat);
        }
    }

    /** Second pass: each pixel's share of data, and where it is over half the overview its metres are read at, noted; false with none. */
    private static boolean shares(FloatCogs.Reader read, int overview, double[] longitudes, double[] latitudes,
                                  int[] cells, FloatCogs.Grid[] grids, double[] shares) {
        int size = TerrariumTileSource.TILE_SIZE, pixels = size * size;
        boolean any = false;
        for (int at = 0; at < pixels; at++) {
            if (grids[at] == null) continue;
            double lat = latitudes[at / size], lon = longitudes[at % size];
            double share = read.coverage(grids[at], lon, lat);
            shares[at] = share;
            grids[at] = null;
            if (share <= 0.5) continue;
            any = true;
            FloatCogs.Grid grid = read.grid(cells[at], overview, lon, lat);
            grids[at] = grid;
            // A pixel outside the finer overview reads coarser ones below, one at a time.
            if (grid != null) read.wantMetres(grid, lon, lat);
        }
        return any;
    }

    /** Third pass: the metres of each pixel whose share is over half. */
    private static double[] metres(FloatCogs.Reader read, int overview, double[] longitudes, double[] latitudes,
                                   int[] cells, FloatCogs.Grid[] grids, double[] shares) {
        int size = TerrariumTileSource.TILE_SIZE, pixels = size * size;
        double[] metres = new double[pixels];
        for (int at = 0; at < pixels; at++) {
            if (shares[at] <= 0.5) continue;
            double lat = latitudes[at / size], lon = longitudes[at % size];
            double here = grids[at] == null ? Double.NaN : read.metres(grids[at], lon, lat);
            // A gap at the finer overview takes the coarser data around it.
            for (int level = overview + 1; Double.isNaN(here) && level <= MAX_OVERVIEW; level++) {
                FloatCogs.Grid grid = read.grid(cells[at], level, lon, lat);
                if (grid != null) here = read.metres(grid, lon, lat);
            }
            metres[at] = here;
        }
        return metres;
    }

    /** The listed cells that meet the box. */
    private static java.util.List<Integer> cells(double north, double south, double west, double east) {
        java.util.List<Integer> cells = new java.util.ArrayList<>();
        for (int top = (int) Math.ceil(south); top <= (int) Math.ceil(north); top++)
            for (int left = (int) Math.floor(west); left <= (int) Math.floor(east); left++) {
                int cell = key(top, Math.floorMod(left + 180, 360) - 180);
                if (RELEASES.containsKey(cell)) cells.add(cell);
            }
        return cells;
    }

    /** The 1° cell holding a point: north edge {@code ceil(lat)}, west edge {@code floor(lon)}. */
    static int cell(double latitude, double longitude) {
        return key((int) Math.ceil(latitude), Math.floorMod((int) Math.floor(longitude) + 180, 360) - 180);
    }

    private static int key(int top, int left) { return (top + 90) * 360 + left + 180; }

    /** A cell's name in the USGS tiling, as {@code n44w080}. */
    static String cellName(int cell) {
        int top = cell / 360 - 90, left = cell % 360 - 180;
        return String.format(Locale.ROOT, "%s%02d%s%03d", top >= 0 ? "n" : "s", Math.abs(top), left >= 0 ? "e" : "w", Math.abs(left));
    }

    static String name(int cell) {
        String name = cellName(cell), date = RELEASES.get(cell);
        if (date == null) throw new IllegalArgumentException("No 3DEP release for " + name);
        return name + "/USGS_13_" + name + "_" + date + ".tif";
    }

    private static Map<Integer, String> releases() {
        Map<Integer, String> releases = new HashMap<>();
        try (InputStream raw = UsgsElevation.class.getResourceAsStream("3dep-13-v1.txt")) {
            if (raw == null) throw new IOException("Missing 3dep-13-v1.txt");
            BufferedReader in = new BufferedReader(new InputStreamReader(raw, StandardCharsets.US_ASCII));
            for (String line; (line = in.readLine()) != null; ) {
                if (line.isBlank()) continue;
                String[] parts = line.trim().split(" ");
                String name = parts[0];
                int top = Integer.parseInt(name.substring(1, 3)) * (name.charAt(0) == 'n' ? 1 : -1);
                int left = Integer.parseInt(name.substring(4, 7)) * (name.charAt(3) == 'e' ? 1 : -1);
                releases.put(key(top, left), parts[1]);
            }
        } catch (IOException | RuntimeException failure) {
            throw new UncheckedIOException("Could not read the 3DEP release list", failure instanceof IOException io ? io : new IOException(failure));
        }
        return Map.copyOf(releases);
    }

    @Override public void close() { files.close(); }
}
