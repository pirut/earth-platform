package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import java.awt.geom.Path2D;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;

/** Offline USGS roof measurements, sampled only by city-generation workers.
 * The resource contains survey heights, never map footprints. See its companion .txt.
 */
final class CityHeights {
    static final int MAX_VERTICES = 2048;
    static final int MAX_SAMPLES = 4096;
    private static final String RESOURCE = "/io/earthplatform/geography/globe/city-heights-3dep-v1.bin.gz";

    private CityHeights() {}

    /** Metres above ground, or zero if unknown. Explicit heights and raised parts are untouched. */
    static int height(CitySource.Building feature, GlobeProjection grid) {
        if (!eligible(feature)) return 0;
        return height(feature, grid, Survey.RASTER);
    }

    /**
     * Survey-backed decomposition for tall ground-based buildings (base 0, height &gt;= 40 m) whose
     * measured roof shows a shared lower podium beneath one or more distinct upper towers.
     * Returns an empty list when the feature should remain unchanged.
     */
    static List<CitySource.Building> parts(CitySource.Building feature, GlobeProjection grid) {
        return CityMassing.parts(feature, grid, Survey.RASTER);
    }

    // Loading CityHeights does no I/O. Worlds without cities never initialize this holder.
    private static final class Survey {
        private static final Raster RASTER = load();

        private static Raster load() {
            try (InputStream stream = CitySource.class.getResourceAsStream(RESOURCE)) {
                return stream == null ? null : read(stream);
            } catch (IOException e) {
                // A damaged/missing optional pack must leave the ordinary fallback usable.
                return null;
            }
        }
    }

    private static boolean eligible(CitySource.Building feature) {
        return feature != null && feature.height() == 5 && feature.base() == 0
                && feature.rings() != null && !feature.rings().isEmpty();
    }

    /** Package-private fixture entry point; production uses only the immutable bundled raster. */
    static int height(CitySource.Building feature, GlobeProjection grid, Raster raster) {
        if (!eligible(feature) || raster == null || grid == null) return 0;
        int vertices = 0;
        for (double[] ring : feature.rings()) {
            if (ring == null || ring.length < 6 || (ring.length & 1) != 0) return 0;
            vertices += ring.length / 2;
            if (vertices > MAX_VERTICES) return 0;
        }
        List<double[]> rings = new ArrayList<>(feature.rings().size());
        Path2D.Double shape = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        double minX = Double.POSITIVE_INFINITY, minY = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX;
        for (double[] ring : feature.rings()) {
            double[] projected = new double[ring.length];
            for (int i = 0; i < ring.length; i += 2) {
                double x = ring[i], y = ring[i+1];
                if (!Double.isFinite(x) || !Double.isFinite(y)) return 0;
                if (grid instanceof MercatorGrid mercator) {
                    x *= mercator.metresPerBlock();
                    y *= -mercator.metresPerBlock();
                } else {
                    GeoPoint point = grid.tryGeographic(x, y);
                    if (point == null || Math.abs(point.latitude()) > MercatorGrid.MAX_LATITUDE) return 0;
                    double[] mercator = MercatorGrid.UNIT.toBlock(point);
                    x = mercator[0];
                    y = -mercator[1];
                }
                if (!Double.isFinite(x) || !Double.isFinite(y)) return 0;
                projected[i] = x;
                projected[i+1] = y;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                if (i == 0) shape.moveTo(x, y); else shape.lineTo(x, y);
            }
            shape.closePath();
            rings.add(projected);
        }
        // Reject clipped coverage, degenerate footprints and projection-cut polygons.
        if (minX < raster.x || minY < raster.y || maxX > raster.x + raster.width * raster.cell
                || maxY > raster.y + raster.height * raster.cell
                || maxX <= minX || maxY <= minY || maxX-minX > 4096 || maxY-minY > 4096) return 0;
        int left = Math.max(0, (int) Math.ceil((minX-raster.x) / raster.cell - .5));
        int right = Math.min(raster.width-1, (int) Math.floor((maxX-raster.x) / raster.cell - .5));
        int bottom = Math.max(0, (int) Math.ceil((minY-raster.y) / raster.cell - .5));
        int top = Math.min(raster.height-1, (int) Math.floor((maxY-raster.y) / raster.cell - .5));
        if (right < left || top < bottom) return 0;
        int stride = 1;
        while ((long) ((right-left) / stride + 1) * ((top-bottom) / stride + 1) > MAX_SAMPLES) stride++;
        // Stay away from mixed edge cells. Keep a usable interior for narrow towers.
        double inset = Math.min(2.1, Math.min(maxX-minX, maxY-minY) / 8);
        int[] values = new int[MAX_SAMPLES];
        int samples = 0, interior = 0;
        for (int row = bottom; row <= top; row += stride) {
            double y = raster.y + (row + .5) * raster.cell;
            for (int col = left; col <= right; col += stride) {
                double x = raster.x + (col + .5) * raster.cell;
                if (!shape.contains(x, y) || edgeDistanceSquared(rings, x, y) < inset * inset) continue;
                interior++;
                int value = raster.values[row * raster.width + col] & 0xffff;
                if (value >= 20 && value <= 3500) values[samples++] = value;
            }
        }
        // Sparse overlap can be a neighbour's roof or a survey that predates this building.
        if (samples < 3 || samples * 5 < interior) return 0;
        Arrays.sort(values, 0, samples);
        return (int) Math.round(values[(samples-1) * 3 / 4] / 10.0);
    }

    static double edgeDistanceSquared(List<double[]> rings, double x, double y) {
        double nearest = Double.POSITIVE_INFINITY;
        for (double[] ring : rings) {
            for (int i = 0, j = ring.length-2; i < ring.length; j = i, i += 2) {
                double dx = ring[i]-ring[j], dy = ring[i+1]-ring[j+1];
                double length = dx*dx + dy*dy;
                double t = length == 0 ? 0 : Math.clamp(((x-ring[j])*dx + (y-ring[j+1])*dy) / length, 0, 1);
                double ex = x-ring[j]-t*dx, ey = y-ring[j+1]-t*dy;
                nearest = Math.min(nearest, ex*ex + ey*ey);
            }
        }
        return nearest;
    }

    static Raster read(InputStream stream) throws IOException {
        try (var input = new DataInputStream(new GZIPInputStream(stream))) {
            if (input.readInt() != 0x43485631) throw new IOException("City height format");
            double x = input.readDouble(), y = input.readDouble(), cell = input.readDouble();
            int width = input.readInt(), height = input.readInt();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(cell) || cell <= 0
                    || width <= 0 || height <= 0 || (long) width * height > 1_048_576
                    || !Double.isFinite(x + width*cell) || !Double.isFinite(y + height*cell))
                throw new IOException("City height dimensions");
            short[] values = new short[width*height];
            for (int i = 0; i < values.length; i++) {
                int value = input.readUnsignedShort();
                if (value != 0 && (value < 20 || value > 3500)) throw new IOException("City height range");
                values[i] = (short) value;
            }
            if (input.read() != -1) throw new IOException("Trailing city height data");
            return new Raster(x, y, cell, width, height, values);
        }
    }

    static final class Raster {
        final double x, y, cell;
        final int width, height;
        final short[] values;

        Raster(double x, double y, double cell, int width, int height, short[] values) {
            this.x = x; this.y = y; this.cell = cell;
            this.width = width; this.height = height;
            this.values = values.clone();
        }
    }
}
