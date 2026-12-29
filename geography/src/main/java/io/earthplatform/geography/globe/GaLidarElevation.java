package io.earthplatform.geography.globe;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * read level 0, down to zoom 12 and level {@value #MASK_LEVEL}; coarser ones keep the composite.
 *
 * <p>The service marks nothing as missing: open sea, gaps in a survey and the land between surveys are all exactly 0,
 * which is taken as no data. Where the lidar ends on land it eases into the composite over {@value #EASE} m, by the distance
 * to the nearest such gap at level {@value #MASK_LEVEL}, the same for tiles of every zoom. Where it ends at the sea it does
 * not: the composite is 0 there too, and its rooftops would come back along every quay. Slits a pixel or two wide between
 * two surveys are filled across.
 */
public final class GaLidarElevation extends MercatorTileLayer {
    public static final String ID = "ga-lidar5-v1";
    public static final String ATTRIBUTION = "Australia: © Commonwealth of Australia (Geoscience Australia) 2015, "
            + "DEM of Australia derived from LiDAR 5 metre grid, CC BY 4.0, resampled by Earth Platform";
    public static final URI GA_WCS = URI.create("https://services.ga.gov.au/gis/services/DEM_LiDAR_5m_2025/MapServer/WCSServer");
    public static final int MIN_ZOOM = 12;
    /** The grid's north-west corner and its pixel, in degrees, as the service describes them. */
    static final double WEST = 114.09855219640832, NORTH = -9.86608416402494, ACROSS = 5.5063478185957097e-05, DOWN = 5.16012325277870332e-05;
    /** Pixels along a block's side. */
    static final int BLOCK = 512;
    /** The level tiles of zoom 12 read, and every tile finds the lidar's edges on: pixels about 45 m across. */
    static final int MASK_LEVEL = 3;
    /** Metres over which the lidar eases into the composite where it ends on land. */
    static final double EASE = 240;
    /** Widest slit filled across, in pixels of the level read. */
    private static final int SLIT = 3;
    /** Pixels of the mask's level read round a tile: {@link #EASE} metres of them where they are narrowest, and a slit's. */
    private static final int MASK_MARGIN = 11;
    /** No ground lies outside these; a value that does is damage. */
    private static final float LOWEST = -200, HIGHEST = 2300;
    private static final int SEA_ZOOM = 11;
    private static final TileCoverage COVERAGE = TileCoverage.load(ID + ".txt");

    private final URI service;
    private final GlobalElevation.Tiles composite;

    /**
     * @param service           the coverage service's URI, without a query
     * @param composite         the tiles as they are before any layer, which tell sea from land where the lidar has nothing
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

    private static Window detail(int zoom, int x, int y) { return window(level(zoom), zoom, x, y, SLIT); }
    private static Window mask(int zoom, int x, int y) { return window(MASK_LEVEL, zoom, x, y, MASK_MARGIN); }

    @Override List<Piece> pieces(int zoom, int x, int y) {
        Set<Piece> pieces = new LinkedHashSet<>(pieces(detail(zoom, x, y)));
        pieces.addAll(pieces(mask(zoom, x, y)));
        return new ArrayList<>(pieces);
    }

    private List<Piece> pieces(Window window) {
        List<Piece> pieces = new ArrayList<>();
        for (int row = Math.max(0, Math.floorDiv(window.top, BLOCK)); row <= Math.floorDiv(window.top + window.height - 1, BLOCK); row++)
            for (int column = Math.max(0, Math.floorDiv(window.left, BLOCK)); column <= Math.floorDiv(window.left + window.width - 1, BLOCK); column++)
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
        int side = level.block(), blocks = BLOCK / side;
        for (int b = 0; b < blocks * blocks; b++) {
            // A block of nothing but zeros is left out of the file.
            if (level.offsets()[b] == 0 && level.counts()[b] == 0) continue;
            if (level.counts()[b] != side * side * 4L) throw new IOException("a tile of " + level.counts()[b] + " bytes");
            byte[] raw = new byte[side * side * 4];
            file.at(level.offsets()[b], raw.length).get(raw);
            float[] values = CogBlocks.decode(raw, side, header.bigEndian(), 1, false);
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                float v = values[j * side + i];
                if (v != 0 && v >= LOWEST && v <= HIGHEST) metres[(b / blocks * side + j) * BLOCK + b % blocks * side + i] = v;
            }
        }
        return metres;
    }

    @Override public void refine(int zoom, int x, int y, float[] values) {
        if (!reads(zoom, x, y)) return;
        // Every block at once, so the tile waits for the slowest; the windows below then find them in memory.
        load(pieces(zoom, x, y));
        Window fine = detail(zoom, x, y), wide = mask(zoom, x, y);
        float[] near = read(fine), around = read(wide);
        if (near == null && around == null) return;
        if (near != null) fillSlits(near, fine.width, fine.height);
        if (around != null) fillSlits(around, wide.width, wide.height);
        lay(zoom, x, y, values, fine, near, wide, around, around == null ? null : ease(wide, around));
    }

    /** A window's pixels out of its blocks, NaN where there is no data; null when there is none at all. */
    private float[] read(Window window) {
        List<Piece> pieces = pieces(window);
        List<float[]> blocks = load(pieces);
        float[] out = null;
        for (int p = 0; p < pieces.size(); p++) {
            float[] block = blocks.get(p);
            if (block == null) continue;
            if (out == null) {
                out = new float[window.width * window.height];
                Arrays.fill(out, Float.NaN);
            }
            int left = pieces.get(p).x() * BLOCK - window.left, top = pieces.get(p).y() * BLOCK - window.top;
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
        List<int[]> ends = new ArrayList<>();
        for (int j = 0; j < height; j++) for (int i = 0; i < width; i++)
            if (Float.isNaN(metres[j * width + i]) && land(WEST + (window.left + i + 0.5) * window.across(), NORTH - (window.top + j + 0.5) * window.down()))
                ends.add(new int[] {i, j});
        if (ends.isEmpty()) return null;
        double north = window.down() * 111_000, east = window.across() * 111_320 * Math.cos(Math.toRadians(NORTH - (window.top + height / 2.0) * window.down()));
        double[] nearest = new double[width * height];
        Arrays.fill(nearest, EASE);
        int down = (int) Math.ceil(EASE / north), across = (int) Math.ceil(EASE / east);
        for (int[] end : ends)
            for (int j = Math.max(0, end[1] - down); j <= Math.min(height - 1, end[1] + down); j++)
                for (int i = Math.max(0, end[0] - across); i <= Math.min(width - 1, end[0] + across); i++)
                    nearest[j * width + i] = Math.min(nearest[j * width + i], Math.hypot((i - end[0]) * east, (j - end[1]) * north));
        float[] weights = new float[width * height];
        for (int at = 0; at < weights.length; at++) {
            double t = nearest[at] / EASE;
            weights[at] = (float) (t * t * (3 - 2 * t));
        }
        return weights;
    }

    /** Whether the composite has land at a place and all round it, a pixel of zoom {@value #SEA_ZOOM} (about 60 m) each way. */
    private boolean land(double longitude, double latitude) {
        long size = (long) SIZE << SEA_ZOOM;
        long column = (long) Math.floor((longitude + 180) / 360 * size);
        double sine = Math.sin(Math.toRadians(latitude));
        long row = (long) Math.floor((0.5 - Math.log((1 + sine) / (1 - sine)) / (4 * Math.PI)) * size);
        for (long r = row - 1; r <= row + 1; r++) for (long c = column - 1; c <= column + 1; c++) {
            float[] tile = composite.tile(SEA_ZOOM, (int) (c / SIZE), (int) (r / SIZE));
            if (tile[(int) (r % SIZE) * SIZE + (int) (c % SIZE)] == 0) return false;
        }
        return true;
    }

    private static void lay(int zoom, int x, int y, float[] values, Window fine, float[] near, Window wide, float[] around, float[] weights) {
        double world = (double) SIZE * (1L << zoom);
        float[] metres = new float[SIZE * SIZE];
        for (int j = 0; j < SIZE; j++) {
            double latitude = latitude(world, (double) y * SIZE + j + 0.5);
            for (int i = 0; i < SIZE; i++) {
                int at = j * SIZE + i;
                double longitude = ((double) x * SIZE + i + 0.5) / world * 360 - 180;
                double value = near == null ? Double.NaN : bilinear(near, fine, longitude, latitude);
                // A gap too wide for the pixels read here but not on the mask's level, where the lidar does not ease off round it.
                if (Double.isNaN(value) && around != null) value = bilinear(around, wide, longitude, latitude);
                if (!Double.isNaN(value) && weights != null) {
                    double weight = bilinear(weights, wide, longitude, latitude);
                    value = values[at] + weight * (value - values[at]);
                }
                metres[at] = (float) value;
            }
        }
        blend(values, metres);
    }

    /** Bilinear over the pixels with data round a place, NaN where they carry no more than half of it. */
    private static double bilinear(float[] metres, Window window, double longitude, double latitude) {
        double fx = window.column(longitude), fy = window.row(latitude), sum = 0, share = 0;
        int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
        for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
            float v = metres[(j + dj) * window.width + i + di];
            if (Float.isNaN(v)) continue;
            double w = (di == 0 ? 1 - fx + i : fx - i) * (dj == 0 ? 1 - fy + j : fy - j);
            sum += w * v;
            share += w;
        }
        return share > 0.5 ? sum / share : Double.NaN;
    }
}
