package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;

/**
 * Continuous elevation over a {@link GlobeProjection}, bicubic (Catmull-Rom) through Terrarium pixel centres.
 *
 * <p>Terrain Tiles carry ocean bathymetry only up to zoom {@value #BATHYMETRY_ZOOM}; deeper zooms encode open sea as
 * exactly 0 m. Every detail pixel that reads exactly 0 is therefore replaced by the bicubic bathymetry from zoom
 * {@value #BATHYMETRY_ZOOM} when that is below sea level, before the detail kernel runs, so coasts blend continuously.
 *
 * <p>For {@link MercatorGrid}, sampling happens directly in slippy-map pixel space, which is linear in block
 * coordinates, with zero per-sample trigonometry. Other projections (such as {@link BteDymaxionProjection}) project
 * through geographic coordinates to Web Mercator pixels and transform slopes via the local 2x2 Jacobian, returning
 * deep ocean outside the projection net or north of Web Mercator coverage.
 */
public final class GlobalElevation {
    public static final int BATHYMETRY_ZOOM = 10;
    /** Open deep-ocean depth returned outside a finite projection net or north of Web Mercator coverage. */
    public static final double OPEN_OCEAN_METRES = -4000.0;
    private final GlobeProjection projection;
    private final MercatorGrid mercator;
    private final Tiles tiles;
    private final int zoom;
    private final int tilesAcross;
    private final GlobalElevation bathymetry;
    /** Whether a tile that says it is not {@link Reading#clean} is asked for each time rather than remembered by the thread. */
    private final boolean certain;
    private final ThreadLocal<Last> last = ThreadLocal.withInitial(Last::new);

    /** A thread's 8-slot MRU tile cache, and room for one kernel's pixels. */
    private static final class Last {
        private static final int SLOTS = 8;
        final long[] keys = {-1L, -1L, -1L, -1L, -1L, -1L, -1L, -1L};
        final float[][] tiles = new float[SLOTS][];
        int cursor;
        final float[] kernel = new float[16];
        // Allocated only for grid sampling. Each instance is local to a thread, zoom and data source.
        Rows rows;
        Depths depths;
        /** Whether a tile read since this was last cleared is not to be kept. */
        boolean passing;
    }

    /** Separable cubic interpolation. Adjacent block rows often use the same four source rows. */
    private static final class Rows {
        final double[] x = new double[64];
        final long[] y = new long[64];
        final double[] terms = new double[64 * 12];
        long valid;
    }

    /** A mixed coastal pixel would otherwise do another 4x4 interpolation per use. */
    private static final class Depths {
        final long[] tags = new long[64];
        final double[] values = new double[64];
        long valid;
    }

    /** Decoded Terrarium tiles by zoom and tile, as {@link TerrariumTileSource#tile} serves them. */
    @FunctionalInterface
    public interface Tiles {
        /** Metres, row-major north to south, 256x256; shared and never modified. */
        float[] tile(int zoom, int x, int y);

        /** Read for a derived cache. Ordinary sources always supply complete tiles. */
        default Reading reading(int zoom, int x, int y) { return new Reading(tile(zoom, x, y), true); }

        /** Whether the tile this thread was just given may be used again without asking: not one that stands in for another. */
        default boolean lasting() { return true; }
    }

    /** Keep completeness with the pixels through shared futures, overlays and memory hits. */
    public record Reading(float[] values, boolean clean) {}

    /** One per field, drainage region or river trace. Parallel readers can only clear the flag. */
    static final class Inputs {
        volatile boolean clean = true;

        float[] read(Tiles source, int zoom, int x, int y) {
            Reading tile = source.reading(zoom, x, y);
            if (!tile.clean) clean = false;
            return tile.values;
        }
    }

    public GlobalElevation(GlobeProjection projection, TerrariumTileSource tiles, int zoom) {
        this(projection, (Tiles) tiles::tile, zoom);
    }

    /** Elevation read from {@code tiles}, such as {@link BareEarth}'s ground in place of the tiles' own. */
    public GlobalElevation(GlobeProjection projection, Tiles tiles, int zoom) {
        this(projection, tiles, zoom, zoom > BATHYMETRY_ZOOM, false);
    }

    /**
     * Elevation from {@code tiles} that remembers nothing made from a tile that is not {@link Reading#clean}. The source is asked for
     * such a tile at every use, and so can tell each time that what is made of it lacks something.
     */
    public static GlobalElevation certain(GlobeProjection projection, Tiles tiles, int zoom) {
        return new GlobalElevation(projection, tiles, zoom, zoom > BATHYMETRY_ZOOM, true);
    }

    private GlobalElevation(GlobeProjection projection, Tiles tiles, int zoom, boolean fillBathymetry, boolean certain) {
        if (zoom < 0 || zoom > TerrariumTileSource.MAX_ZOOM) throw new IllegalArgumentException("Unsupported zoom " + zoom);
        this.projection = projection;
        this.mercator = projection instanceof MercatorGrid m ? m : null;
        this.tiles = tiles;
        this.zoom = zoom;
        this.tilesAcross = 1 << zoom;
        this.certain = certain;
        this.bathymetry = fillBathymetry ? new GlobalElevation(projection, tiles, BATHYMETRY_ZOOM, false, certain) : null;
    }

    public GlobeProjection projection() { return projection; }

    public MercatorGrid grid() {
        if (mercator == null) throw new IllegalStateException("Projection is not Web Mercator: " + projection.id());
        return mercator;
    }

    public int zoom() { return zoom; }

    /** Elevation in metres at a continuous block-space position. */
    public double metres(double blockX, double blockZ) {
        double px, py;
        if (mercator != null) {
            px = mercator.pixelX(blockX, zoom) - 0.5;
            py = mercator.pixelY(blockZ, zoom) - 0.5;
        } else {
            GeoPoint point = projection.tryGeographic(blockX, blockZ);
            if (point == null || point.latitude() > MercatorGrid.MAX_LATITUDE) return OPEN_OCEAN_METRES;
            GeoPoint clamped = point.latitude() < -MercatorGrid.MAX_LATITUDE ? new GeoPoint(-MercatorGrid.MAX_LATITUDE, point.longitude()) : point;
            px = MercatorGrid.UNIT.pixelX(MercatorGrid.UNIT.blockX(clamped), zoom) - 0.5;
            py = MercatorGrid.UNIT.pixelY(MercatorGrid.UNIT.blockZ(clamped), zoom) - 0.5;
        }
        return metresAtPixel(px, py);
    }

    private double metresAtPixel(double px, double py) {
        long ix = (long) Math.floor(px), iy = (long) Math.floor(py);
        double fx = px - ix, fy = py - iy;
        float[] raw = kernel(ix, iy);
        if (bathymetry != null && allZero(raw)) {
            double scale = (double) (1L << BATHYMETRY_ZOOM) / tilesAcross;
            double size = (double) tilesAcross * TerrariumTileSource.TILE_SIZE;
            double wx = (px + 0.5) % size;
            if (wx < 0) wx += size;
            double wy = Math.max(0.0, Math.min(size - 1.0, py + 0.5));
            return Math.min(0.0, bathymetry.atPixel(wx * scale - 0.5, wy * scale - 0.5));
        }
        double wx0 = weight(-1 - fx), wx1 = weight(-fx), wx2 = weight(1 - fx), wx3 = weight(2 - fx);
        double result = 0;
        for (int j = -1; j <= 2; j++) {
            int rowBase = (j + 1) * 4;
            double row = pixel(raw[rowBase], ix - 1, iy + j) * wx0
                    + pixel(raw[rowBase + 1], ix, iy + j) * wx1
                    + pixel(raw[rowBase + 2], ix + 1, iy + j) * wx2
                    + pixel(raw[rowBase + 3], ix + 2, iy + j) * wx3;
            result += row * weight(j - fy);
        }
        return result;
    }

    private static boolean allZero(float[] kernel) {
        for (int k = 0; k < 16; k++) if (kernel[k] != 0f) return false;
        return true;
    }

    /** Elevation at the centre of an integer block column. */
    public double metres(long blockX, long blockZ) { return metres(blockX + 0.5, blockZ + 0.5); }

    /**
     * Elevation in metres at a block-space position, with the same interpolation as
     * {@link #metres(double, double)}. Also writes the slope in metres per block along X and Z
     * to {@code out[0]} and {@code out[1]}, and to {@code out[2]} the interpolation weight of
     * source pixels that are open sea (about 1 offshore, 0 inland, 0.5 on the coastline). Only
     * zooms above {@link #BATHYMETRY_ZOOM} mark open sea; below that {@code out[2]} is 0.
     */
    public double sample(double blockX, double blockZ, double[] out) {
        if (mercator != null) {
            double px = mercator.pixelX(blockX, zoom) - 0.5, py = mercator.pixelY(blockZ, zoom) - 0.5;
            return gridSample(blockX, blockZ, px, py, out);
        }
        GeoPoint point = projection.tryGeographic(blockX, blockZ);
        if (point == null || point.latitude() > MercatorGrid.MAX_LATITUDE) {
            out[0] = 0;
            out[1] = 0;
            out[2] = 1.0;
            return OPEN_OCEAN_METRES;
        }
        double px0 = mercatorPixelX(point), py0 = mercatorPixelY(point);
        double px = px0 - 0.5, py = py0 - 0.5;
        long ix = (long) Math.floor(px), iy = (long) Math.floor(py);
        double fx = px - ix, fy = py - iy;
        float[] kernel = kernel(ix, iy);
        if (bathymetry != null && allZero(kernel)) {
            double value = bathymetry.sample(blockX, blockZ, out);
            if (value > 0.0) {
                value = 0.0;
                out[0] = 0.0;
                out[1] = 0.0;
            }
            out[2] = 1.0;
            return value;
        }
        double wx0 = weight(-1 - fx), wx1 = weight(-fx), wx2 = weight(1 - fx), wx3 = weight(2 - fx);
        double dwx0 = -slope(-1 - fx), dwx1 = -slope(-fx), dwx2 = -slope(1 - fx), dwx3 = -slope(2 - fx);
        double value = 0, dx = 0, dy = 0, sea = 0;
        for (int j = -1; j <= 2; j++) {
            double wy = weight(j - fy), dwy = -slope(j - fy);
            int rowBase = (j + 1) * 4;
            double rVal = 0, rDx = 0, rSea = 0;
            for (int i = 0; i < 4; i++) {
                double wx = i == 0 ? wx0 : i == 1 ? wx1 : i == 2 ? wx2 : wx3;
                double dwx = i == 0 ? dwx0 : i == 1 ? dwx1 : i == 2 ? dwx2 : dwx3;
                float raw = kernel[rowBase + i];
                double p = raw;
                if (raw == 0f && bathymetry != null) {
                    p = fill(ix + i - 1, iy + j);
                    rSea += wx;
                }
                rVal += p * wx;
                rDx += p * dwx;
            }
            value += rVal * wy;
            dx += rDx * wy;
            dy += rVal * dwy;
            sea += rSea * wy;
        }
        // Transform pixel-space derivatives (dH/dpx, dH/dpy) to block-space (dH/dblockX, dH/dblockZ) via local 2x2 Jacobian.
        double totalPixels = MercatorGrid.pixelsAt(zoom);
        double dpxDx = 0, dpyDx = 0, dpxDz = 0, dpyDz = 0;
        double sx = 1.0;
        GeoPoint pX = projection.tryGeographic(blockX + 1.0, blockZ);
        if (pX == null || pX.latitude() > MercatorGrid.MAX_LATITUDE) {
            pX = projection.tryGeographic(blockX - 1.0, blockZ);
            sx = -1.0;
        }
        if (pX != null && pX.latitude() <= MercatorGrid.MAX_LATITUDE) {
            dpxDx = Math.IEEEremainder(mercatorPixelX(pX) - px0, totalPixels) * sx;
            dpyDx = (mercatorPixelY(pX) - py0) * sx;
        }
        double sz = 1.0;
        GeoPoint pZ = projection.tryGeographic(blockX, blockZ + 1.0);
        if (pZ == null || pZ.latitude() > MercatorGrid.MAX_LATITUDE) {
            pZ = projection.tryGeographic(blockX, blockZ - 1.0);
            sz = -1.0;
        }
        if (pZ != null && pZ.latitude() <= MercatorGrid.MAX_LATITUDE) {
            dpxDz = Math.IEEEremainder(mercatorPixelX(pZ) - px0, totalPixels) * sz;
            dpyDz = (mercatorPixelY(pZ) - py0) * sz;
        }
        out[0] = dx * dpxDx + dy * dpyDx;
        out[1] = dx * dpxDz + dy * dpyDz;
        out[2] = sea;
        return value;
    }

    private double gridSample(double blockX, double blockZ, double px, double py, double[] out) {
        long iy = (long) Math.floor(py);
        Last cache = last.get();
        Rows rows = cache.rows;
        if (rows == null) cache.rows = rows = new Rows();
        long bits = Double.doubleToLongBits(px);
        int slot = (int) (((bits ^ (bits >>> 32)) * 0x9E3779B97F4A7C15L) >>> 58);
        long flag = 1L << slot;
        int base = 12 * slot;
        double[] terms = rows.terms;
        if ((rows.valid & flag) == 0 || rows.x[slot] != px || rows.y[slot] != iy) {
            long ix = (long) Math.floor(px);
            cache.passing = false;
            float[] raw = kernel(ix, iy);
            if (bathymetry != null && allZero(raw)) {
                double value = bathymetry.sample(blockX, blockZ, out);
                if (value > 0.0) {
                    value = 0.0;
                    out[0] = out[1] = 0.0;
                }
                out[2] = 1.0;
                return value;
            }
            // Resolving the coast may have to wait for a tile or throw. Never publish a partial row.
            rows.valid &= ~flag;
            double fx = px - ix;
            double w0 = weight(-1 - fx), w1 = weight(-fx), w2 = weight(1 - fx), w3 = weight(2 - fx);
            double d0 = -slope(-1 - fx), d1 = -slope(-fx), d2 = -slope(1 - fx), d3 = -slope(2 - fx);
            for (int row = 0; row < 4; row++) {
                int k = row * 4;
                long y = iy + row - 1;
                double a = pixel(raw[k], ix - 1, y), b = pixel(raw[k+1], ix, y);
                double c = pixel(raw[k+2], ix + 1, y), d = pixel(raw[k+3], ix + 2, y);
                int offset = base + row * 3;
                terms[offset] = 0.0 + a*w0 + b*w1 + c*w2 + d*w3;
                terms[offset + 1] = 0.0 + a*d0 + b*d1 + c*d2 + d*d3;
                double sea = 0;
                if (bathymetry != null) {
                    if (raw[k] == 0) sea += w0;
                    if (raw[k+1] == 0) sea += w1;
                    if (raw[k+2] == 0) sea += w2;
                    if (raw[k+3] == 0) sea += w3;
                }
                terms[offset + 2] = sea;
            }
            rows.x[slot] = px;
            rows.y[slot] = iy;
            if (!cache.passing) rows.valid |= flag;
        }
        double fy = py - iy;
        double value = 0, dx = 0, dy = 0, sea = 0;
        for (int j = -1; j <= 2; j++, base += 3) {
            double wy = weight(j - fy);
            value += terms[base] * wy;
            dx += terms[base + 1] * wy;
            dy += terms[base] * -slope(j - fy);
            sea += terms[base + 2] * wy;
        }
        double pixelsPerBlock = 1.0 / mercator.blocksPerPixel(zoom);
        out[0] = dx * pixelsPerBlock;
        out[1] = dy * pixelsPerBlock;
        out[2] = sea;
        return value;
    }

    private double mercatorPixelX(GeoPoint point) {
        return MercatorGrid.UNIT.pixelX(MercatorGrid.UNIT.blockX(point), zoom);
    }

    private double mercatorPixelY(GeoPoint point) {
        double lat = Math.max(-MercatorGrid.MAX_LATITUDE, Math.min(MercatorGrid.MAX_LATITUDE, point.latitude()));
        return MercatorGrid.UNIT.pixelY(MercatorGrid.UNIT.blockZ(new GeoPoint(lat, point.longitude())), zoom);
    }

    /** Source pixel with open-sea zeros replaced by coarser bathymetry. */
    double pixel(long gx, long gy) { return pixel(rawPixel(gx, gy), gx, gy); }

    private double pixel(float raw, long gx, long gy) {
        if (raw != 0f || bathymetry == null) return raw;
        return fill(gx, gy);
    }

    /** Depth for an open-sea pixel from the bathymetry zoom; never above sea level. */
    private double fill(long gx, long gy) {
        long size = (long) tilesAcross * TerrariumTileSource.TILE_SIZE;
        long x = Math.floorMod(gx, size), y = Math.clamp(gy, 0L, size - 1);
        Last cache = last.get();
        Depths depths = cache.depths;
        if (depths == null) cache.depths = depths = new Depths();
        int slot = (int) ((x & 7) | ((y & 7) << 3));
        long flag = 1L << slot, tag = (x << 32) | y;
        if ((depths.valid & flag) != 0 && depths.tags[slot] == tag) return depths.values[slot];
        double scale = (double) (1L << BATHYMETRY_ZOOM) / tilesAcross;
        Last below = bathymetry.last.get();
        below.passing = false;
        double depth = Math.min(0, bathymetry.atPixel((x + 0.5) * scale - 0.5, (y + 0.5) * scale - 0.5));
        if (below.passing) {
            cache.passing = true;
            return depth;
        }
        depths.tags[slot] = tag;
        depths.values[slot] = depth;
        depths.valid |= flag;
        return depth;
    }

    private double atPixel(double px, double py) {
        long ix = (long) Math.floor(px), iy = (long) Math.floor(py);
        double fx = px - ix, fy = py - iy, result = 0;
        float[] raw = kernel(ix, iy);
        double wx0 = weight(-1 - fx), wx1 = weight(-fx), wx2 = weight(1 - fx), wx3 = weight(2 - fx);
        for (int j = -1; j <= 2; j++) {
            int rowBase = (j + 1) * 4;
            double row = raw[rowBase] * wx0 + raw[rowBase + 1] * wx1 + raw[rowBase + 2] * wx2 + raw[rowBase + 3] * wx3;
            result += row * weight(j - fy);
        }
        return result;
    }

    /** Single source pixel, wrapping X around the globe and clamping Y at the coverage edge. */
    public float rawPixel(long gx, long gy) {
        long size = (long) tilesAcross * TerrariumTileSource.TILE_SIZE;
        gx = Math.floorMod(gx, size);
        gy = Math.max(0, Math.min(size - 1, gy));
        return tile(last.get(), (int) (gx >> 8), (int) (gy >> 8))[(int) ((gy & 255) * 256 + (gx & 255))];
    }

    private float[] tile(Last cached, int tx, int ty) {
        long key = ((long) tx << 32) | (ty & 0xFFFFFFFFL);
        long[] keys = cached.keys;
        int c = cached.cursor;
        if (keys[c] == key) return cached.tiles[c];
        for (int i = 0; i < Last.SLOTS; i++) {
            if (keys[i] == key) {
                cached.cursor = i;
                return cached.tiles[i];
            }
        }
        float[] loaded;
        if (certain) {
            Reading read = tiles.reading(zoom, tx, ty);
            loaded = read.values;
            if (!read.clean) {
                cached.passing = true;
                return loaded;
            }
        } else {
            loaded = tiles.tile(zoom, tx, ty);
            if (!tiles.lasting()) return loaded;
        }
        int next = (c + 1) & (Last.SLOTS - 1);
        keys[next] = key;
        cached.tiles[next] = loaded;
        cached.cursor = next;
        return loaded;
    }

    /**
     * Raw pixels (ix - 1 .. ix + 2, iy - 1 .. iy + 2), row by row, in this thread's scratch array,
     * which the next kernel on this thread reuses. A kernel inside one tile reads it once.
     */
    private float[] kernel(long ix, long iy) {
        Last cached = last.get();
        float[] out = cached.kernel;
        long size = (long) tilesAcross * TerrariumTileSource.TILE_SIZE;
        if (ix >= 1 && iy >= 1 && ix + 2 < size && iy + 2 < size && (ix - 1) >> 8 == (ix + 2) >> 8 && (iy - 1) >> 8 == (iy + 2) >> 8) {
            float[] tile = tile(cached, (int) (ix >> 8), (int) (iy >> 8));
            int at = (int) (((iy - 1) & 255) * 256 + ((ix - 1) & 255));
            for (int j = 0; j < 4; j++, at += 256) {
                out[j * 4] = tile[at]; out[j * 4 + 1] = tile[at + 1]; out[j * 4 + 2] = tile[at + 2]; out[j * 4 + 3] = tile[at + 3];
            }
            return out;
        }
        for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) out[j * 4 + i] = rawPixel(ix + i - 1, iy + j - 1);
        return out;
    }

    /** Catmull-Rom kernel; interpolates exactly through pixel centres and has continuous first derivatives. */
    static double weight(double t) {
        t = Math.abs(t);
        if (t < 1) return 1.5 * t * t * t - 2.5 * t * t + 1;
        if (t < 2) return -0.5 * t * t * t + 2.5 * t * t - 4 * t + 2;
        return 0;
    }

    /** Derivative of {@link #weight} with respect to t. */
    static double slope(double t) {
        double a = Math.abs(t), sign = Math.signum(t);
        if (a < 1) return sign * (4.5 * a * a - 5 * a);
        if (a < 2) return sign * (-1.5 * a * a + 5 * a - 4);
        return 0;
    }
}
