package io.earthplatform.geography.globe;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Australia's populated coast, floodplains and towns from Geoscience Australia's 5 m lidar elevation model, laid over the
 * Terrarium composite, dataset id {@value #ID}. The composite reads SRTM there, whose radar saw rooftops: central Sydney
 * stood 25 to 50 m too high. The lidar model is bare earth, from 236 surveys between 2001 and 2015 over about 245,000 km²,
 * in heights above mean sea level (the Australian Height Datum) on GDA94, within two metres of WGS 84.
 *
 * <p>The web coverage service gives blocks of the model's own latitude and longitude grid as uncompressed float TIFFs. It
 * takes the nearest pixel for any other grid, so tiles read blocks of {@value #BLOCK} pixels that lie exactly on that grid
 * or on every second, fourth or eighth pixel of it (the levels), and sample them bilinearly themselves. Blocks don't follow
 * the tiles, so neighbouring tiles share them: a request takes the service seconds however small it is. Tiles of zoom 15
 * read level 0, down to level {@value #MASK_LEVEL} for zoom 12 and {@value #MIN_ZOOM}; coarser ones keep the composite.
 *
 * <p>The service marks nothing as missing: open sea, gaps in a survey and the land between surveys are all exactly 0,
 * which is taken as no data. Where the lidar ends on land it eases into the composite over {@value #EASE} m, by the distance
 * to the nearest such gap at level {@value #MASK_LEVEL}, the same for tiles of every zoom. Where it ends at the sea it does
 * not: the composite is 0 there too, and its rooftops would come back along every quay. Past its last pixel there, by no more
 * than a pixel of that level, it still takes the composite's height down to its own. Slits a pixel or two wide between two
 * surveys are filled across.
 *
 * <p>The service's name holds a year, so a new edition may replace it. Its tiles then wait, with a pause between tries, and
 * only blocks already on disk are read: point {@link #GA_WCS} at the new service if it still has the 2015 grid (compare
 * DescribeCoverage with the constants here) and blocks from both agree; a grid or data that changed needs an id of its own.
 */
public final class GaLidarElevation extends MercatorTileLayer {
    public static final String ID = "ga-lidar5-v1";
    public static final String ATTRIBUTION = "Australia: © Commonwealth of Australia (Geoscience Australia) 2015, "
            + "DEM of Australia derived from LiDAR 5 metre grid, CC BY 4.0, resampled by Earth Platform";
    public static final URI GA_WCS = URI.create("https://services.ga.gov.au/gis/services/DEM_LiDAR_5m_2025/MapServer/WCSServer");
    public static final int MIN_ZOOM = 11;
    /** The grid's north-west corner and its pixel, in degrees, as the service describes them. */
    static final double WEST = 114.09855219640832, NORTH = -9.86608416402494, ACROSS = 5.5063478185957097e-05, DOWN = 5.16012325277870332e-05;
    /** The whole raster's size in those pixels; the service refuses a block that lies wholly outside it. */
    static final int COLUMNS = 718_787, ROWS = 651_083;
    /** Pixels along a block's side. */
    static final int BLOCK = 512;
    /** The level tiles of zoom 12 and 11 read, and every tile finds the lidar's edges on: pixels about 45 m across. */
    static final int MASK_LEVEL = 3;
    /** Metres over which the lidar eases into the composite where it ends on land. */
    static final double EASE = 240;
    /** Widest slit filled across, in pixels of the level read. */
    private static final int SLIT = 3;
    /** Pixels of the level read round a tile: a slit's, and {@link #SLOPE} metres of them at level 0, which show more than whether there is data all round a place. */
    private static final int DETAIL_MARGIN = SLIT + 13;
    /** Pixels of the mask's level read round a tile: {@link #EASE} metres of them where they are narrowest, and a slit's. */
    private static final int MASK_MARGIN = 11;
    /** No ground lies outside these; a value that does is damage. */
    private static final float LOWEST = -200, HIGHEST = 2300;
    /**
     * Lidar below this is ground, as in a quarry: it sees water at the height it stood that day, and round most of the populated
     * coast the tide falls no more than about 2 m under mean sea level. In Queensland's big tides, from Broad Sound to Mackay,
     * it falls further, and flats laid bare lower than this become the bed under the sea mapped there.
     */
    static final float TIDE = -2;
    /** Metres round such ground in which the lidar's readings between it and 0 are the pit's slope, not water. */
    static final double SLOPE = 60;
    private static final int SEA_ZOOM = 11;
    private static final TileCoverage COVERAGE = TileCoverage.load(ID + ".txt");

    private final URI service;
    private final GlobalElevation.Tiles composite;

    /**
     * @param service           the coverage service's URI, without a query
     * @param composite         the tiles as they are before any layer, which tell sea from land where the lidar has nothing; it
     *                          must fail rather than give a tile that is not whole, as {@link TerrariumTileSource#mended} does
     * @param cacheRoot         optional disk cache directory, or null for memory only
     * @param allowNetwork      false reads only the disk cache
     * @param maxBlocksInMemory decoded blocks kept (1 MiB each)
     */
    public GaLidarElevation(URI service, GlobalElevation.Tiles composite, Path cacheRoot, boolean allowNetwork, int maxBlocksInMemory,
                            int maxConcurrentTransfers, Duration timeout) throws IOException {
        super(ID, "Geoscience Australia elevation", "earth-ga-io", COVERAGE, MIN_ZOOM, cacheRoot, allowNetwork, maxBlocksInMemory, maxConcurrentTransfers, timeout);
        this.service = service;
        this.composite = composite;
    }

    /** Pixels of a level's grid: columns {@code left} on, {@code width} of them, and rows from the north. */
    record Window(int level, int left, int top, int width, int height) {
        double across() { return ACROSS * (1 << level); }
        double down() { return DOWN * (1 << level); }
        /** A longitude's or latitude's place in the window, in pixels from its first pixel's centre. */
        double column(double longitude) { return (longitude - WEST) / across() - 0.5 - left; }
        double row(double latitude) { return (NORTH - latitude) / down() - 0.5 - top; }
    }

    static int level(int zoom) { return Math.clamp(TerrariumTileSource.MAX_ZOOM - zoom, 0, MASK_LEVEL); }

    /** The pixels under a tile and {@code margin} more on every side. */
    static Window window(int level, int zoom, int x, int y, int margin) {
        double world = (double) SIZE * (1L << zoom);
        Window grid = new Window(level, 0, 0, 0, 0);
        int left = (int) Math.floor(grid.column((double) x * SIZE / world * 360 - 180)) - margin;
        int right = (int) Math.ceil(grid.column((double) (x + 1) * SIZE / world * 360 - 180)) + margin;
        int top = (int) Math.floor(grid.row(latitude(world, (double) y * SIZE))) - margin;
        int bottom = (int) Math.ceil(grid.row(latitude(world, (double) (y + 1) * SIZE))) + margin;
        return new Window(level, left, top, right - left + 1, bottom - top + 1);
    }

    private static Window detail(int zoom, int x, int y) { return level(zoom) == MASK_LEVEL ? mask(zoom, x, y) : window(level(zoom), zoom, x, y, DETAIL_MARGIN); }
    private static Window mask(int zoom, int x, int y) { return window(MASK_LEVEL, zoom, x, y, MASK_MARGIN); }

    @Override List<Piece> pieces(int zoom, int x, int y) {
        Set<Piece> pieces = new LinkedHashSet<>(pieces(detail(zoom, x, y)));
        pieces.addAll(pieces(mask(zoom, x, y)));
        return new ArrayList<>(pieces);
    }

    /** The blocks of a window that lie in the raster at all. */
    private List<Piece> pieces(Window window) {
        List<Piece> pieces = new ArrayList<>();
        int side = BLOCK << window.level;
        int bottom = Math.min((ROWS - 1) / side, Math.floorDiv(window.top + window.height - 1, BLOCK));
        int right = Math.min((COLUMNS - 1) / side, Math.floorDiv(window.left + window.width - 1, BLOCK));
        for (int row = Math.max(0, Math.floorDiv(window.top, BLOCK)); row <= bottom; row++)
            for (int column = Math.max(0, Math.floorDiv(window.left, BLOCK)); column <= right; column++)
                pieces.add(piece(window.level, column, row));
        return pieces;
    }

    private Piece piece(int level, int column, int row) {
        double[] box = box(level, column, row);
        return new Piece("lidar5", level, column, row, URI.create(service + String.format(Locale.ROOT,
                "?SERVICE=WCS&VERSION=1.0.0&REQUEST=GetCoverage&COVERAGE=1&CRS=EPSG:4283&BBOX=%.12f,%.12f,%.12f,%.12f&WIDTH=%d&HEIGHT=%d&FORMAT=GeoTIFF",
                box[0], box[1], box[2], box[3], BLOCK, BLOCK)));
    }

    /** West, south, east and north of a block. */
    private static double[] box(int level, int column, int row) {
        double across = ACROSS * (BLOCK << level), down = DOWN * (BLOCK << level);
        return new double[] {WEST + column * across, NORTH - (row + 1) * down, WEST + (column + 1) * across, NORTH - row * down};
    }

    /** Raw floats are large and compress well; they are kept on disk gzipped. */
    @Override boolean gzip() { return true; }

    /** The service answers for all of its extent, with zeros where it has nothing; a 404 carries an error of its own. */
    @Override boolean alwaysAnswers() { return true; }

    @Override float[] decode(Piece piece, byte[] bytes) throws IOException {
        try {
            return block(piece, bytes);
        } catch (RuntimeException cut) {
            throw new IOException("a damaged or cut file", cut);
        }
    }

    private static float[] block(Piece piece, byte[] bytes) throws IOException {
        double[] box = box(piece.zoom(), piece.x(), piece.y());
        CogHeader.Pieces file = CogHeader.Pieces.of(bytes);
        FloatCogs.Header header = CogHeader.parse(file);
        FloatCogs.Level level = header.levels()[0];
        double across = (box[2] - box[0]) / BLOCK, down = (box[3] - box[1]) / BLOCK;
        if (header.levels().length != 1 || header.compressed() || header.predictor() != 1 || level.width() != BLOCK || level.height() != BLOCK || BLOCK % level.block() != 0
                || Math.abs(header.x0() - box[0]) > across / 10 || Math.abs(header.y0() - box[3]) > down / 10
                || Math.abs(header.pixelX() - across) > across * 1e-4 || Math.abs(header.pixelY() - down) > down * 1e-4)
            throw new IOException("not the block asked for");
        float[] metres = new float[BLOCK * BLOCK];
        Arrays.fill(metres, Float.NaN);
        int side = level.block(), blocks = BLOCK / side, heights = 0, damaged = 0;
        for (int b = 0; b < blocks * blocks; b++) {
            // A block of nothing but zeros is left out of the file.
            if (level.offsets()[b] == 0 && level.counts()[b] == 0) continue;
            if (level.counts()[b] != side * side * 4L) throw new IOException("a tile of " + level.counts()[b] + " bytes");
            byte[] raw = new byte[side * side * 4];
            file.at(level.offsets()[b], raw.length).get(raw);
            float[] values = CogBlocks.decode(raw, side, header.bigEndian(), 1, false);
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                float v = values[j * side + i];
                if (v == 0) continue;
                if (v >= LOWEST && v <= HIGHEST) {
                    metres[(b / blocks * side + j) * BLOCK + b % blocks * side + i] = v;
                    heights++;
                } else damaged++;
            }
        }
        // A few bad pixels are the surveys' own. A block of them is the server's, and must not be kept as a place without data.
        if (damaged > heights && damaged > BLOCK * BLOCK / 100) throw new IOException(damaged + " heights that can't be");
        return metres;
    }

    @Override public void refine(int zoom, int x, int y, float[] values) {
        if (!reads(zoom, x, y)) return;
        // Every block at once, so the tile waits for the slowest.
        List<Piece> pieces = pieces(zoom, x, y);
        List<float[]> loaded = load(pieces);
        Map<Piece, float[]> blocks = new HashMap<>();
        for (int p = 0; p < pieces.size(); p++) blocks.put(pieces.get(p), loaded.get(p));
        Window fine = detail(zoom, x, y), wide = mask(zoom, x, y);
        float[] around = read(wide, blocks), near = fine.equals(wide) ? around : read(fine, blocks);
        if (near == null && around == null) return;
        if (around != null) fillSlits(around, wide.width, wide.height);
        if (near != null && near != around) fillSlits(near, fine.width, fine.height);
        lay(zoom, x, y, values, fine, near, wide, around, around == null ? null : ease(wide, around));
    }

    /** A window's pixels out of its blocks, NaN where there is no data; null when there is none at all. */
    private float[] read(Window window, Map<Piece, float[]> blocks) {
        float[] out = null;
        for (Piece piece : pieces(window)) {
            float[] block = blocks.get(piece);
            if (block == null) continue;
            if (out == null) {
                out = new float[window.width * window.height];
                Arrays.fill(out, Float.NaN);
            }
            int left = piece.x() * BLOCK - window.left, top = piece.y() * BLOCK - window.top;
            int from = Math.max(0, left), to = Math.min(window.width, left + BLOCK);
            for (int j = Math.max(0, top); j < Math.min(window.height, top + BLOCK); j++)
                System.arraycopy(block, (j - top) * BLOCK + from - left, out, j * window.width + from, to - from);
        }
        return out;
    }

    /** Fills gaps no more than {@link #SLIT} pixels wide, in a line between the two pixels with data nearest each other across them. */
    static void fillSlits(float[] metres, int width, int height) {
        float[] read = metres.clone();
        int[][] ways = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};
        for (int j = 0; j < height; j++) for (int i = 0; i < width; i++) {
            if (!Float.isNaN(read[j * width + i])) continue;
            int best = SLIT + 2;
            for (int[] way : ways) {
                int ahead = reach(read, width, height, i, j, way[0], way[1]), behind = reach(read, width, height, i, j, -way[0], -way[1]);
                if (ahead == 0 || behind == 0 || ahead + behind >= best) continue;
                best = ahead + behind;
                float a = read[(j + ahead * way[1]) * width + i + ahead * way[0]], b = read[(j - behind * way[1]) * width + i - behind * way[0]];
                metres[j * width + i] = (a * behind + b * ahead) / best;
            }
        }
    }

    /** Steps to the nearest pixel with data one way, or 0 where there is none within a slit's width. */
    private static int reach(float[] metres, int width, int height, int i, int j, int di, int dj) {
        for (int step = 1; step <= SLIT; step++) {
            int column = i + step * di, row = j + step * dj;
            if (column < 0 || row < 0 || column >= width || row >= height) return 0;
            if (!Float.isNaN(metres[row * width + column])) return step;
        }
        return 0;
    }

    /** How much of the lidar each pixel of the mask's window takes: 0 where it ends on land, 1 from {@link #EASE} m inside. Null for 1 everywhere. */
    private float[] ease(Window window, float[] metres) {
        int width = window.width, height = window.height;
        boolean[] ends = null;
        Map<Long, float[]> tiles = new HashMap<>();
        for (int at = 0; at < metres.length; at++) {
            // The gap nearest any data touches some, so the rest, open sea for the most part, need no looking up.
            if (!Float.isNaN(metres[at]) || !touches(metres, width, height, at % width, at / width)) continue;
            if (!land(WEST + (window.left + at % width + 0.5) * window.across(), NORTH - (window.top + at / width + 0.5) * window.down(), tiles)) continue;
            if (ends == null) ends = new boolean[metres.length];
            ends[at] = true;
        }
        if (ends == null) return null;
        // Row by row, so tiles above and below each other agree where they meet.
        double[] across = new double[height];
        for (int j = 0; j < height; j++) across[j] = across(window, j);
        return LayerEdge.weights(ends, across, window.down() * 111_000, EASE);
    }

    private static boolean touches(float[] metres, int width, int height, int column, int row) {
        for (int j = Math.max(0, row - 1); j <= Math.min(height - 1, row + 1); j++)
            for (int i = Math.max(0, column - 1); i <= Math.min(width - 1, column + 1); i++)
                if (!Float.isNaN(metres[j * width + i])) return true;
        return false;
    }

    /** Whether the composite has land at a place and all round it, a pixel of zoom {@value #SEA_ZOOM} (about 60 m) each way. */
    private boolean land(double longitude, double latitude, Map<Long, float[]> tiles) {
        long size = (long) SIZE << SEA_ZOOM;
        long column = (long) Math.floor((longitude + 180) / 360 * size);
        double sine = Math.sin(Math.toRadians(latitude));
        long row = (long) Math.floor((0.5 - Math.log((1 + sine) / (1 - sine)) / (4 * Math.PI)) * size);
        for (long r = row - 1; r <= row + 1; r++) for (long c = column - 1; c <= column + 1; c++) {
            int tx = (int) (c / SIZE), ty = (int) (r / SIZE);
            float[] tile = tiles.computeIfAbsent((long) ty << 32 | tx, key -> composite.tile(SEA_ZOOM, tx, ty));
            if (tile[(int) (r % SIZE) * SIZE + (int) (c % SIZE)] == 0) return false;
        }
        return true;
    }

    private static void lay(int zoom, int x, int y, float[] values, Window fine, float[] near, Window wide, float[] around, float[] weights) {
        double world = (double) SIZE * (1L << zoom);
        Window seen = near == null ? wide : fine;
        boolean[] pits = pits(near == null ? around : near, seen);
        for (int j = 0; j < SIZE; j++) {
            double latitude = latitude(world, (double) y * SIZE + j + 0.5);
            for (int i = 0; i < SIZE; i++) {
                int at = j * SIZE + i;
                double longitude = ((double) x * SIZE + i + 0.5) / world * 360 - 180;
                float own = values[at];
                double source = bilinear(near, fine, longitude, latitude, 0.5);
                // A gap too wide for the pixels read here but not on the mask's level, where the lidar does not ease off round it.
                if (Double.isNaN(source)) source = bilinear(around, wide, longitude, latitude, 0.5);
                boolean past = Double.isNaN(source);
                if (past) {
                    // Just past the last pixel with data: the composite's rooftops come down to it, and nothing is raised.
                    source = bilinear(near, fine, longitude, latitude, 0);
                    if (Double.isNaN(source)) source = bilinear(around, wide, longitude, latitude, 0);
                    if (!(source < own)) continue;
                }
                boolean pit = source < TIDE || source <= 0 && pits != null
                        && pits[(int) Math.round(seen.row(latitude)) * seen.width + (int) Math.round(seen.column(longitude))];
                // The lidar has no bathymetry; the composite's stays.
                if (own < 0 && source <= 0 && !pit) continue;
                // Exactly 0 is open sea to the generator, and stays sea unless the lidar has data all round it and stands
                // well above the sea there or in a pit below it, filling the composite's voids inland but not its coasts.
                if (own == 0 && (past || source < VOID_ABOVE_SEA && !pit || !whole(near, fine, longitude, latitude) && !whole(around, wide, longitude, latitude))) continue;
                double weight = weights == null ? 1 : bilinear(weights, wide, longitude, latitude, 0);
                if (weight == 0) continue;
                float out = (float) (own + weight * (source - own));
                values[at] = out == 0 ? Float.MIN_VALUE : out;
            }
        }
    }

    /** The pixels whose middles lie within {@link #SLOPE} metres of the middle of any below {@link #TIDE}, or null where there is none. */
    private static boolean[] pits(float[] metres, Window window) {
        boolean[] pits = null;
        int width = window.width, reach = (int) (SLOPE / (window.down() * 111_000));
        // How many pixels each row up to the reach away lies within it to either side.
        int[] halves = new int[reach + 1];
        for (int row = 0; row < window.height; row++) {
            boolean measured = false;
            for (int column = 0; column < width; column++) {
                if (!(metres[row * width + column] < TIDE)) continue;
                if (pits == null) pits = new boolean[metres.length];
                if (!measured) {
                    double across = across(window, row);
                    for (int d = 0; d <= reach; d++) halves[d] = (int) (Math.sqrt(SLOPE * SLOPE - Math.pow(d * window.down() * 111_000, 2)) / across);
                    measured = true;
                }
                // Inside a pit the pixel to the left has marked all but the last column.
                boolean inside = column > 0 && metres[row * width + column - 1] < TIDE;
                for (int j = Math.max(0, row - reach); j <= Math.min(window.height - 1, row + reach); j++) {
                    int half = halves[Math.abs(j - row)], to = Math.min(width - 1, column + half);
                    Arrays.fill(pits, j * width + (inside ? to : Math.max(0, column - half)), j * width + to + 1, true);
                }
            }
        }
        return pits;
    }

    /** Metres between a row's pixels. */
    private static double across(Window window, int row) {
        return window.across() * 111_320 * Math.cos(Math.toRadians(NORTH - (window.top + row + 0.5) * window.down()));
    }

    /** Whether the sixteen pixels round a place all have data. */
    private static boolean whole(float[] metres, Window window, double longitude, double latitude) {
        if (metres == null) return false;
        int i = (int) Math.floor(window.column(longitude)), j = (int) Math.floor(window.row(latitude));
        for (int dj = -1; dj <= 2; dj++) for (int di = -1; di <= 2; di++) if (Float.isNaN(metres[(j + dj) * window.width + i + di])) return false;
        return true;
    }

    /** Bilinear over the pixels with data round a place, NaN where they carry no more than {@code least} of it. */
    private static double bilinear(float[] metres, Window window, double longitude, double latitude, double least) {
        if (metres == null) return Double.NaN;
        double fx = window.column(longitude), fy = window.row(latitude), sum = 0, share = 0;
        int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
        for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
            float v = metres[(j + dj) * window.width + i + di];
            if (Float.isNaN(v)) continue;
            double w = (di == 0 ? 1 - fx + i : fx - i) * (dj == 0 ? 1 - fy + j : fy - j);
            sum += w * v;
            share += w;
        }
        return share > least ? sum / share : Double.NaN;
    }
}
