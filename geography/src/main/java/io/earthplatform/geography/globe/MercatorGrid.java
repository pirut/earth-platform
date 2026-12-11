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

    /**
     * Per-thread Z-row cache with 2nd-order Taylor expansion around {@code zLat}: within 2,000 projected metres
     * of the cached base (outside the polar band {@code |lat| > 80°}) the latitude error is {@code < 3e-10°},
     * eliminating {@code atan(exp)} calls across warped coordinates.
     */
    private static final class RowCache {
        double mpbLat = Double.NaN, zLat = Double.NaN, lat, dLatDz, halfD2LatDz2;
        double mpbScale = Double.NaN, zScale = Double.NaN, scale, dScaleDz, halfD2ScaleDz2;
    }

    private static final ThreadLocal<RowCache> ROW_CACHE = ThreadLocal.withInitial(RowCache::new);

    /** Whether continuous block coordinate {@code z} lies within ±{@value #MAX_LATITUDE} coverage. */
    public boolean inBounds(double z) {
        return Double.isFinite(z) && Math.abs(z) <= worldWidthBlocks() / 2;
    }

    /** Latitude in degrees for continuous block coordinate {@code z}, row-cached per thread (NaN outside coverage). */
    public double latitude(double z) {
        if (!inBounds(z)) return Double.NaN;
        RowCache cache = ROW_CACHE.get();
        if (cache.mpbLat == metresPerBlock) {
            double dz = z - cache.zLat;
            if (dz == 0.0) return cache.lat;
            if (Math.abs(dz * metresPerBlock) < 2000.0 && Math.abs(cache.lat) <= 80.0) {
                return cache.lat + dz * (cache.dLatDz + dz * cache.halfD2LatDz2);
            }
        }
        double invR = metresPerBlock / RADIUS;
        double phi = 2 * Math.atan(Math.exp(-z * invR)) - Math.PI / 2;
        double lat = Math.toDegrees(phi);
        double cosPhi = Math.cos(phi);
        double sinPhi = Math.sin(phi);
        cache.mpbLat = metresPerBlock;
        cache.zLat = z;
        cache.lat = lat;
        cache.dLatDz = -Math.toDegrees(invR * cosPhi);
        cache.halfD2LatDz2 = -0.5 * Math.toDegrees(invR * invR * sinPhi * cosPhi);
        return lat;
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

    /** Mercator scale factor sec(latitude): projected metres per ground metre at this Z (row-cached per thread). */
    public double scaleFactor(double z) {
        RowCache cache = ROW_CACHE.get();
        if (cache.mpbScale == metresPerBlock) {
            double dz = z - cache.zScale;
            if (dz == 0.0) return cache.scale;
            if (Math.abs(dz * metresPerBlock) < 2000.0 && cache.scale <= 6.0) {
                return cache.scale + dz * (cache.dScaleDz + dz * cache.halfD2ScaleDz2);
            }
        }
        double invR = metresPerBlock / RADIUS;
        double u = z * invR;
        double scale = Math.cosh(u);
        cache.mpbScale = metresPerBlock;
        cache.zScale = z;
        cache.scale = scale;
        cache.dScaleDz = Math.sinh(u) * invR;
        cache.halfD2ScaleDz2 = 0.5 * scale * invR * invR;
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
