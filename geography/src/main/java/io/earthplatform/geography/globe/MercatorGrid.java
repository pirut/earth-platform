package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;

/**
 * Spherical Web Mercator block grid, projection id {@code web-mercator-v1}.
 *
 * <p>X points east, Z points south, origin at (0°, 0°). One block spans {@code metresPerBlock} projected metres; at the
 * equator that equals ground metres, elsewhere ground metres per block are {@code metresPerBlock / scaleFactor}. The
 * projection is conformal: local shapes and angles are preserved everywhere, so terrain is never stretched in one axis.
 * Block coordinates are a linear transform of slippy-map pixel coordinates, so tiled Web Mercator rasters need no
 * per-sample trigonometry. Latitudes beyond ±{@value #MAX_LATITUDE} have no coverage and fail explicitly.
 */
public record MercatorGrid(double metresPerBlock) implements GlobeProjection {
    public static final double RADIUS = 6_378_137.0;
    public static final double MAX_LATITUDE = 85.05112877980659;
    public static final String PROJECTION_ID = "web-mercator-v1";
    /** Unit Web Mercator grid (1 projected metre per block), used to convert geographic coordinates to slippy pixels. */
    public static final MercatorGrid UNIT = new MercatorGrid(1.0);

    public MercatorGrid {
        if (!Double.isFinite(metresPerBlock) || metresPerBlock <= 0) throw new IllegalArgumentException("Invalid meters per block");
    }

    @Override public String id() { return PROJECTION_ID; }

    /** Circumference in blocks; also the full north/south extent of the covered square. */
    @Override public double worldWidthBlocks() { return 2 * Math.PI * RADIUS / metresPerBlock; }

    @Override public boolean wrapsEastWest() { return true; }

    public double blockX(GeoPoint point) { return Math.toRadians(point.longitude()) * RADIUS / metresPerBlock; }

    public double blockZ(GeoPoint point) {
        double lat = point.latitude();
        if (Math.abs(lat) > MAX_LATITUDE) throw new MissingTerrainException("Latitude outside Web Mercator coverage: " + lat);
        double phi = Math.toRadians(lat);
        return -Math.log(Math.tan(Math.PI / 4 + phi / 2)) * RADIUS / metresPerBlock;
    }

    @Override public double[] toBlock(double latitude, double longitude) {
        GeoPoint point = new GeoPoint(latitude, longitude);
        return new double[]{blockX(point), blockZ(point)};
    }

    /** Projected metres between the fixed rows that {@link #latitude} expands around. */
    private static final double ROW_METRES = 1024;

    /**
     * Per-thread cache of the last few fixed rows, each with a 2nd-order Taylor expansion of latitude around it, and
     * of the last scale factor and polar latitude. Within {@value #ROW_METRES} / 2 projected metres of a row (outside the polar band
     * {@code |lat| > 80°}) the latitude error is {@code < 5e-12°}, eliminating {@code atan(exp)} calls across warped
     * coordinates. The rows are fixed, not whichever was asked first, so an answer depends on {@code z} and
     * {@code metresPerBlock} alone: a last digit that changed with what a thread had asked before decided ties in the
     * rules above, and the same place then came out differently from one run to the next.
     */
    private static final class RowCache {
        final Row[] rows = new Row[4];
        double mpbScale = Double.NaN, zScale = Double.NaN, scale;
        double mpbPolar = Double.NaN, zPolar = Double.NaN, polar;
    }

    private record Row(double mpb, double z, double lat, double dLatDz, double halfD2LatDz2) {}

    private static final ThreadLocal<RowCache> ROW_CACHE = ThreadLocal.withInitial(RowCache::new);

    /** Whether continuous block coordinate {@code z} lies within ±{@value #MAX_LATITUDE} coverage. */
    public boolean inBounds(double z) {
        return Double.isFinite(z) && Math.abs(z) <= worldWidthBlocks() / 2;
    }

    /** Latitude in degrees for continuous block coordinate {@code z}, row-cached per thread (NaN outside coverage). */
    public double latitude(double z) {
        if (!inBounds(z)) return Double.NaN;
        double number = Math.rint(z * metresPerBlock / ROW_METRES), base = number * ROW_METRES / metresPerBlock;
        RowCache cache = ROW_CACHE.get();
        int slot = (int) number & 3;
        Row row = cache.rows[slot];
        if (row == null || row.z != base || row.mpb != metresPerBlock) {
            double invR = metresPerBlock / RADIUS;
            double phi = 2 * Math.atan(Math.exp(-base * invR)) - Math.PI / 2;
            double cosPhi = Math.cos(phi);
            double sinPhi = Math.sin(phi);
            cache.rows[slot] = row = new Row(metresPerBlock, base, Math.toDegrees(phi), -Math.toDegrees(invR * cosPhi),
                    -0.5 * Math.toDegrees(invR * invR * sinPhi * cosPhi));
        }
        if (Math.abs(row.lat) > 80.0) {
            if (cache.zPolar != z || cache.mpbPolar != metresPerBlock) {
                cache.polar = Math.toDegrees(2 * Math.atan(Math.exp(-z * (metresPerBlock / RADIUS))) - Math.PI / 2);
                cache.mpbPolar = metresPerBlock;
                cache.zPolar = z;
            }
            return cache.polar;
        }
        double dz = z - base;
        return row.lat + dz * (row.dLatDz + dz * row.halfD2LatDz2);
    }

    /** Canonical [-180, 180) longitude in degrees for continuous block coordinate {@code x}, with zero allocation. */
    public double longitude(double x) {
        return GeoPoint.wrapLongitude(Math.toDegrees(x * metresPerBlock / RADIUS));
    }

    /** Geographic coordinate of a continuous block-space position, or {@code null} beyond ±{@value #MAX_LATITUDE}. */
    @Override public GeoPoint tryGeographic(double x, double z) {
        if (!Double.isFinite(x) || !Double.isFinite(z)) throw new IllegalArgumentException("Non-finite block position");
        double lat = latitude(z);
        if (Double.isNaN(lat)) return null;
        double lon = Math.toDegrees(x * metresPerBlock / RADIUS);
        return new GeoPoint(lat, lon);
    }

    /** Geographic coordinate of a continuous block-space position; X wraps around the globe. */
    @Override public GeoPoint geographic(double x, double z) {
        GeoPoint point = tryGeographic(x, z);
        if (point == null) throw new MissingTerrainException("Block Z outside Web Mercator coverage: " + z);
        return point;
    }

    /** Centre of the integer block column, matching how a voxel at (x, z) occupies [x, x+1). */
    @Override public GeoPoint blockCentre(long x, long z) { return geographic(x + 0.5, z + 0.5); }

    /** Mercator scale factor sec(latitude): projected metres per ground metre at this Z (the last one kept per thread). */
    public double scaleFactor(double z) {
        RowCache cache = ROW_CACHE.get();
        if (cache.zScale == z && cache.mpbScale == metresPerBlock) return cache.scale;
        double scale = Math.cosh(z * (metresPerBlock / RADIUS));
        cache.mpbScale = metresPerBlock;
        cache.zScale = z;
        cache.scale = scale;
        return scale;
    }

    /** Ground metres covered by one block at this Z. */
    public double groundMetresPerBlock(double z) { return metresPerBlock / scaleFactor(z); }

    @Override public double groundMetresPerBlock(double x, double z) { return groundMetresPerBlock(z); }

    @Override public double[] eastUnit(double x, double z) { return new double[]{1.0, 0.0}; }

    /** Continuous global slippy-map pixel coordinate (256-pixel tiles) for block-space X at a zoom level. */
    public double pixelX(double x, int zoom) { return (x / worldWidthBlocks() + 0.5) * pixelsAt(zoom); }

    public double pixelY(double z, int zoom) { return (z / worldWidthBlocks() + 0.5) * pixelsAt(zoom); }

    /** Blocks spanned by one source pixel at this zoom; constant everywhere in this projection. */
    public double blocksPerPixel(int zoom) { return worldWidthBlocks() / pixelsAt(zoom); }

    static double pixelsAt(int zoom) {
        if (zoom < 0 || zoom > 22) throw new IllegalArgumentException("Unsupported zoom " + zoom);
        return 256.0 * (1L << zoom);
    }
}
