package io.earthplatform.geography.globe;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * National swissALTI3D bare-earth survey (EPSG:2056, LN02 heights), read by HTTP ranges.
 * Published 1 km squares and editions are pinned by {@link SwissTiles}. Source pixel centres
 * form one lattice across file boundaries, including the 250-pixel overview. Missing squares
 * ease into the composite over 240 m; missing pixels never become terrain or sea.
 *
 * <p>Near terrain reads swissALTI3D. More distant terrain reads the matching regional mosaic
 * instead of requesting thousands of 1 km files or dropping back to a displaced crest.
 */
public final class SwissAlti3dElevation implements ElevationLayer, AutoCloseable {
    public static final String ID = "swissalti3d-v1";
    public static final String ATTRIBUTION = "Switzerland and Liechtenstein: swissALTI3D and swissALTIRegio © swisstopo (see CREDITS.md)";
    public static final URI BASE = URI.create("https://data.geo.admin.ch/");
    public static final int MIN_ZOOM = 9;
    static final String REGIONAL_ETAG = "\"8ac528fd9de0d29db4f04645539b86e2-98\"";
    private static final int SIZE = 256;
    private static final double EASE = 240;
    private final FloatCogs files, regional;
    private final java.util.concurrent.atomic.AtomicBoolean editionWarning = new java.util.concurrent.atomic.AtomicBoolean();

    public SwissAlti3dElevation(URI base, Path cacheRoot, boolean allowNetwork,
                               int maxBlocksInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        files = new FloatCogs("swissALTI3D elevation", ID, "earth-swiss-io", base,
                SwissAlti3dElevation::name, -9999f, cacheRoot, allowNetwork,
                maxBlocksInMemory, maxConcurrentTransfers, timeout);
        regional = new FloatCogs("swissALTIRegio elevation", ID, "earth-regio-io", base,
                ignored -> "ch.swisstopo.swissaltiregio/swissaltiregio/swissaltiregio_2056_5728.tif",
                3.4e38f, cacheRoot == null ? null : cacheRoot.resolve("regio-2026"), allowNetwork,
                Math.min(32, maxBlocksInMemory), maxConcurrentTransfers, timeout, 0, REGIONAL_ETAG);
    }

    static int file(int eastKm, int northKm) { return (eastKm - 2400) * 400 + northKm - 1000; }
    static String name(int file) {
        int east = file / 400 + 2400, north = file % 400 + 1000;
        String tile = "swissalti3d_" + SwissTiles.year(east, north) + "_" + east + "-" + north;
        return "ch.swisstopo.swissalti3d/" + tile + "/" + tile + "_2_2056_5728.tif";
    }

    @Override public String id() { return ID; }
    @Override public boolean usesPrefetch() { return false; }

    @Override public boolean covers(int zoom, int x, int y) {
        if (zoom < MIN_ZOOM || zoom > TerrariumTileSource.MAX_ZOOM) return false;
        double world = (double) SIZE * (1L << zoom);
        double north = MercatorTileLayer.latitude(world, (double) y * SIZE);
        double south = MercatorTileLayer.latitude(world, (double) (y + 1) * SIZE);
        double west = (double) x * SIZE / world * 360 - 180;
        double east = (double) (x + 1) * SIZE / world * 360 - 180;
        return south < 47.85 && north > 45.7 && east > 5.85 && west < 10.65;
    }

    private record Readings(double[] heights, double[] weights) {
        static final Readings NONE = new Readings(null, null);
    }

    @Override public Object plan(int zoom, int x, int y) { return read(zoom, x, y); }
    @Override public void refine(int zoom, int x, int y, float[] values) { refine(zoom, x, y, values, null); }
    @Override public void refine(int zoom, int x, int y, float[] values, Object plan) {
        Readings r = plan instanceof Readings p ? p : read(zoom, x, y);
        if (r.heights == null) return;
        for (int i = 0; i < SIZE * SIZE; i++) {
            double h = r.heights[i], w = r.weights[i];
            float own = values[i];
            if (own == 0 || w <= 0 || !Double.isFinite(h) || (own < 0 && h <= 0)) continue;
            float result = (float) (own + w * (h - own));
            values[i] = result == 0 ? Float.MIN_VALUE : result;
        }
    }

    private Readings read(int zoom, int x, int y) {
        if (!covers(zoom, x, y)) return Readings.NONE;
        double world = (double) SIZE * (1L << zoom);
        double centre = MercatorTileLayer.latitude(world, (y + .5) * SIZE);
        double pixel = 40_075_016.685578488 / world * Math.cos(Math.toRadians(centre));
        int overview = pixel >= 4 ? 1 : 0, across = overview == 0 ? 500 : 250;
        double[] east = new double[SIZE * SIZE], north = new double[east.length];
        positions(world, x, y, east, north);
        if (zoom < 14) {
            try {
                return regional(zoom, east, north);
            } catch (RangeFiles.EditionChanged changed) {
                // The provider replaces the regional mosaic annually. Keep cached views and
                // the underlying global DEM for uncovered ranges until the next pin.
                if (editionWarning.compareAndSet(false, true))
                    System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                            changed.getMessage() + ". Using composite elevation for uncached distant tiles.");
                return Readings.NONE;
            }
        }
        // The projected footprint spans only a few adjacent kilometre squares.
        // Keep its source grid in one flat array instead of allocating a map entry
        // for each of the four neighbours of every output pixel.
        int spacing = 1000 / across;
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE, bottom = left, top = right;
        for (int i = 0; i < east.length; i++) {
            int c = (int) Math.floor(east[i] / spacing - .5);
            int r = (int) Math.floor(north[i] / spacing - .5);
            left = Math.min(left, c);
            right = Math.max(right, c + 1);
            bottom = Math.min(bottom, r);
            top = Math.max(top, r + 1);
        }
        var touched = new ArrayList<Integer>();
        for (int n = bottom / across; n <= top / across; n++)
            for (int e = left / across; e <= right / across; e++)
                if (SwissTiles.year(e, n) != 0) touched.add(file(e, n));
        if (touched.isEmpty()) return Readings.NONE;
        files.headers(touched);
        int width = right - left + 1;
        double[] source = new double[width * (top - bottom + 1)];
        Arrays.fill(source, Double.NaN);
        FloatCogs.Reader reader = files.reader();
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) reader.load();
            for (int id : touched) {
                int x0 = (id / 400 + 2400) * across, y0 = (id % 400 + 1000) * across;
                for (int r = Math.max(y0, bottom); r <= Math.min(top, y0 + across - 1); r++) {
                    for (int c = Math.max(x0, left); c <= Math.min(right, x0 + across - 1); c++) {
                        double e = (c + .5) * spacing, n = (r + .5) * spacing;
                        FloatCogs.Grid grid = reader.grid(id, overview, e, n);
                        if (grid == null) continue;
                        if (pass == 0) reader.wantMetres(grid, e, n);
                        else source[(r - bottom) * width + c - left] = reader.metres(grid, e, n);
                    }
                }
            }
        }
        double[] heights = new double[east.length], weights = new double[east.length];
        for (int at = 0; at < east.length; at++) {
            double edge = coverageWeight(east[at], north[at]);
            if (edge == 0) continue;
            double fx = east[at] / spacing - .5, fy = north[at] / spacing - .5;
            int col = (int) Math.floor(fx), row = (int) Math.floor(fy);
            double tx = fx - col, ty = fy - row, sum = 0, share = 0;
            for (int dj = 0; dj <= 1; dj++) for (int di = 0; di <= 1; di++) {
                double sample = source[(row + dj - bottom) * width + col + di - left];
                if (!Double.isFinite(sample)) continue;
                double w = (di == 0 ? 1 - tx : tx) * (dj == 0 ? 1 - ty : ty);
                share += w; sum += w * sample;
            }
            if (share > .5) {
                heights[at] = sum / share;
                weights[at] = edge * smooth((share - .5) * 2);
            }
        }
        return new Readings(heights, weights);
    }

    // The 2026 mosaic has 10, 40, 80, 160, 320 and 640 m levels. The country
    // mask and feather are identical to the fine survey at every distance.
    private Readings regional(int zoom, double[] east, double[] north) {
        var reader = regional.reader();
        int overview = Math.max(0, 12 - zoom);
        double[] weights = new double[east.length];
        FloatCogs.Grid grid = null;
        for (int i = 0; i < east.length; i++) {
            weights[i] = coverageWeight(east[i], north[i]);
            if (weights[i] == 0) continue;
            if (grid == null) {
                grid = reader.grid(0, overview, east[i], north[i]);
                if (grid == null) return Readings.NONE;
            }
            reader.wantMetres(grid, east[i], north[i]);
        }
        if (grid == null) return Readings.NONE;
        reader.load();
        double[] heights = new double[east.length];
        for (int i = 0; i < east.length; i++) {
            if (weights[i] > 0) heights[i] = reader.metres(grid, east[i], north[i]);
        }
        return new Readings(heights, weights);
    }

    /** Project a shared 16-pixel mesh, then interpolate: under a centimetre of error at zoom 14. */
    static void positions(double world, int x, int y, double[] east, double[] north) {
        int stride = 16, side = SIZE / stride + 1;
        double[] e = new double[side * side], n = new double[e.length], xy = new double[2];
        for (int j = 0; j < side; j++) {
            double lat = MercatorTileLayer.latitude(world, y * (double) SIZE + j * stride + .5);
            for (int i = 0; i < side; i++) {
                project(lat, (x * (double) SIZE + i * stride + .5) / world * 360 - 180, xy);
                e[j * side + i] = xy[0]; n[j * side + i] = xy[1];
            }
        }
        for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
            int a = (j / stride) * side + i / stride, at = j * SIZE + i;
            double tx = (i % stride) / (double) stride, ty = (j % stride) / (double) stride;
            east[at] = (1 - ty) * ((1 - tx) * e[a] + tx * e[a + 1])
                    + ty * ((1 - tx) * e[a + side] + tx * e[a + side + 1]);
            north[at] = (1 - ty) * ((1 - tx) * n[a] + tx * n[a + 1])
                    + ty * ((1 - tx) * n[a + side] + tx * n[a + side + 1]);
        }
    }

    private static double smooth(double t) { t = Math.max(0, Math.min(1, t)); return t * t * (3 - 2 * t); }

    /** Distance to actual absent 1 km squares, including diagonal corners; never a file seam. */
    static double coverageWeight(double east, double north) {
        int e = (int) Math.floor(east / 1000), n = (int) Math.floor(north / 1000);
        if (SwissTiles.year(e, n) == 0) return 0;
        double distance = EASE;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            if (SwissTiles.year(e + i, n + j) != 0) continue;
            double dx = Math.max(Math.max((e + i) * 1000 - east, east - (e + i + 1) * 1000), 0);
            double dy = Math.max(Math.max((n + j) * 1000 - north, north - (n + j + 1) * 1000), 0);
            distance = Math.min(distance, Math.hypot(dx, dy));
        }
        return smooth(distance / EASE);
    }

    /** WGS84 to LV95: geocentric CH1903 datum shift, Bessel ellipsoid, Swiss oblique Mercator. */
    static void project(double latitude, double longitude, double[] out) {
        double phi = Math.toRadians(latitude), lam = Math.toRadians(longitude);
        double aw = 6378137, ew = 0.0066943799901413165;
        double v = aw / Math.sqrt(1 - ew * Math.sin(phi) * Math.sin(phi));
        double x = v * Math.cos(phi) * Math.cos(lam) - 674.374;
        double y = v * Math.cos(phi) * Math.sin(lam) - 15.056;
        double z = v * (1 - ew) * Math.sin(phi) - 405.346;
        double a = 6377397.155, eb2 = 0.006674372230614, e = Math.sqrt(eb2), p = Math.hypot(x, y);
        phi = Math.atan2(z, p * (1 - eb2));
        for (int i = 0; i < 6; i++) {
            v = a / Math.sqrt(1 - eb2 * Math.sin(phi) * Math.sin(phi));
            phi = Math.atan2(z + eb2 * v * Math.sin(phi), p);
        }
        lam = Math.atan2(y, x);
        double origin = Math.toRadians(46.95240555555556), lambda0 = Math.toRadians(7.439583333333333);
        double s0 = Math.sin(origin), alpha = Math.sqrt(1 + eb2 * Math.pow(Math.cos(origin), 4) / (1 - eb2));
        double b0 = Math.asin(s0 / alpha);
        double k = Math.log(Math.tan(Math.PI / 4 + b0 / 2)) - conformal(origin, e) * alpha;
        double b = 2 * Math.atan(Math.exp(alpha * conformal(phi, e) + k)) - Math.PI / 2;
        double l = alpha * (lam - lambda0);
        double rotated = Math.asin(Math.cos(b0) * Math.sin(b) - Math.sin(b0) * Math.cos(b) * Math.cos(l));
        double angle = Math.atan2(Math.cos(b) * Math.sin(l), Math.sin(b0) * Math.sin(b) + Math.cos(b0) * Math.cos(b) * Math.cos(l));
        double radius = a * Math.sqrt(1 - eb2) / (1 - eb2 * s0 * s0);
        out[0] = 2600000 + radius * angle;
        out[1] = 1200000 + radius * Math.log(Math.tan(Math.PI / 4 + rotated / 2));
    }

    private static double conformal(double phi, double e) {
        double s = e * Math.sin(phi);
        return Math.log(Math.tan(Math.PI / 4 + phi / 2)) - e / 2 * Math.log((1 + s) / (1 - s));
    }

    @Override public void close() { files.close(); regional.close(); }
}
