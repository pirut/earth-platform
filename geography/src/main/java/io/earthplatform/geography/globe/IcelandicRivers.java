package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.zip.GZIPInputStream;

/**
 * Iceland's mapped rivers and waterfalls from IS 50V Vatnafar. Rivers are centre lines ordered downstream; where the
 * map draws a river as an area, the line and its width were worked out from that area
 * ({@code geography/tools/iceland-rivers.py}). The data file is loaded when a query first reaches Iceland, or by
 * {@link #preload()}; loading takes a few hundred milliseconds, so do it off the server thread.
 *
 * <p>A river area has one line down each arm wider than about 20 m. Narrower arms and backwaters beside a wider line,
 * and the fringes of an area beyond half the stored width, are not covered. Flow direction is worked out from the
 * network, the mapped coast and a 30 m terrain model, and can be wrong on short arms and flat ground.
 */
public final class IcelandicRivers {
    public static final String ID = "iceland-rivers-v1";
    public static final String ATTRIBUTION = "IS 50V Vatnafar (release 2025-01-29) by Náttúrufræðistofnun, "
            + "Natural Science Institute of Iceland, CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/), "
            + "changed for this mod";
    /** Nominal half-width, in ground metres, for a centre line whose banks are not mapped. */
    private static final double HALF_WIDTH = 3;
    /** Web Mercator bounds of the data, with a margin. Z points south. */
    private static final double WEST = -2_770_000, EAST = -1_450_000, NORTH = -10_050_000, SOUTH = -9_050_000;

    private static volatile Data loaded;
    /** Why the data could not be read; guarded by the class. */
    private static RuntimeException failure;

    private IcelandicRivers() {}

    /** Reads the data now, if it has not been read, so that no later query waits for it. */
    public static void preload() { data(); }

    /** Read once. A failure is kept and thrown again, as an ordinary exception, without reading again. */
    private static Data data() {
        Data data = loaded;
        if (data != null) return data;
        synchronized (IcelandicRivers.class) {
            if (loaded == null) {
                if (failure == null) {
                    try {
                        loaded = Data.load();
                    } catch (RuntimeException problem) {
                        failure = problem;
                    }
                }
                if (failure != null)
                    throw new IllegalStateException("Could not read the bundled Icelandic river data " + ID, failure);
            }
            return loaded;
        }
    }

    /**
     * A point on a mapped river.
     *
     * @param distanceMetres ground metres from the queried position
     * @param x              block coordinates of the nearest point on the line
     * @param z              see {@code x}
     * @param downstreamX    unit vector in block axes pointing downstream
     * @param downstreamZ    see {@code downstreamX}
     * @param widthMetres    ground width measured from the mapped river area, or empty where the map has only a line
     * @param alongMetres    ground metres from the upstream end of this line to the nearest point
     * @param lengthMetres   ground length of this line; lines end where rivers meet or split
     * @param line           which line this is, stable for one version of the data
     */
    public record Nearest(double distanceMetres, double x, double z, double downstreamX, double downstreamZ,
            OptionalDouble widthMetres, double alongMetres, double lengthMetres, int line) {}

    /** A mapped waterfall or rapids, in block coordinates. The map gives no names. */
    public record Waterfall(double x, double z, boolean rapids) {}

    /** Whether a block or voxel covers one of the mapped channels. */
    public static boolean contains(GlobeProjection grid, double x, double z, int voxel) {
        double[] at = mercator(grid, x, z, 0);
        if (at == null) return false;
        double cosh = Math.cosh(at[1] / MercatorGrid.RADIUS);
        // Retain a continuous trace at the first few far levels, where voxel centres are farther apart. On Mercator
        // this is plain block arithmetic: groundMetresPerBlock there depends on what the thread asked before.
        double least = grid instanceof MercatorGrid mercator
                ? voxel * mercator.metresPerBlock() * Math.sqrt(0.5)
                : voxel * grid.groundMetresPerBlock(x, z) * Math.sqrt(0.5) * cosh;
        return data().covers(at[0], at[1], HALF_WIDTH * cosh, least, cosh);
    }

    /**
     * The mapped channel whose centre line is closest, if one is within {@code radiusMetres} ground metres of
     * {@code (x, z)}. Inside a wide river the closest line can be a side stream that joins it there; for the channel
     * whose banks hold the position, ask {@link #covering}.
     */
    public static Optional<Nearest> nearest(GlobeProjection grid, double x, double z, double radiusMetres) {
        if (Double.isNaN(radiusMetres)) return Optional.empty();
        double radius = Math.clamp(radiusMetres, 0, 1_000_000);
        double[] at = mercator(grid, x, z, radius);
        if (at == null) return Optional.empty();
        double cosh = Math.cosh(at[1] / MercatorGrid.RADIUS);
        Data data = data();
        return data.describe(grid, at[0], at[1], data.closestSegment(at[0], at[1], radius * cosh), cosh);
    }

    /**
     * The widest mapped channel that covers {@code (x, z)}: within half its measured width, or within
     * {@value #HALF_WIDTH} m of a line whose width is unknown. Its distance is to that channel's centre line.
     */
    public static Optional<Nearest> covering(GlobeProjection grid, double x, double z) {
        double[] at = mercator(grid, x, z, 0);
        if (at == null) return Optional.empty();
        double cosh = Math.cosh(at[1] / MercatorGrid.RADIUS);
        Data data = data();
        return data.describe(grid, at[0], at[1], data.widestSegment(at[0], at[1], HALF_WIDTH * cosh, cosh), cosh);
    }

    /** Mapped waterfalls and rapids inside a box of block coordinates. */
    public static List<Waterfall> waterfalls(GlobeProjection grid, double minX, double minZ, double maxX, double maxZ) {
        if (!(Double.isFinite(minX) && Double.isFinite(minZ) && Double.isFinite(maxX) && Double.isFinite(maxZ)
                && minX <= maxX && minZ <= maxZ)) return List.of();
        // Where the box is, in Mercator metres, so that falls far from it are not projected at all.
        double nearX = 0, nearZ = 0, reach = Double.POSITIVE_INFINITY;
        if (grid instanceof MercatorGrid mercator) {
            double scale = mercator.metresPerBlock();
            if (maxX * scale < WEST || minX * scale > EAST || maxZ * scale < NORTH || minZ * scale > SOUTH)
                return List.of();
        } else {
            double x = (minX + maxX) / 2, z = (minZ + maxZ) / 2;
            GeoPoint centre = grid.tryGeographic(x, z);
            if (centre != null) {
                // Twice the half diagonal, for the projection's distortion across the box.
                double metres = Math.hypot(maxX - minX, maxZ - minZ) * grid.groundMetresPerBlock(x, z);
                double north = metres / 100_000, east = north / Math.max(0.05, Math.cos(Math.toRadians(centre.latitude())));
                if (centre.latitude() < 63 - north || centre.latitude() > 67 + north
                        || centre.longitude() < -25 - east || centre.longitude() > -13 + east) return List.of();
                nearX = MercatorGrid.UNIT.blockX(centre);
                nearZ = MercatorGrid.UNIT.blockZ(centre);
                reach = metres / Math.cos(Math.toRadians(Math.min(80, Math.abs(centre.latitude()) + north)));
            } else if (mercator(grid, minX, minZ, 0) == null && mercator(grid, minX, maxZ, 0) == null
                    && mercator(grid, maxX, minZ, 0) == null && mercator(grid, maxX, maxZ, 0) == null) {
                return List.of();
            }
        }
        Data data = data();
        List<Waterfall> found = new ArrayList<>();
        for (int i = 0; i < data.fallX.length; i++) {
            double mx = (double) data.fallX[i] * data.unit, mz = (double) data.fallZ[i] * data.unit;
            double bx, bz;
            if (grid instanceof MercatorGrid mercator) {
                bx = mx / mercator.metresPerBlock();
                bz = mz / mercator.metresPerBlock();
            } else {
                if (Math.abs(mx - nearX) > reach || Math.abs(mz - nearZ) > reach) continue;
                double[] block = grid.toBlock(geographic(mx, mz));
                bx = block[0];
                bz = block[1];
            }
            if (bx >= minX && bx <= maxX && bz >= minZ && bz <= maxZ)
                found.add(new Waterfall(bx, bz, data.rapids[i]));
        }
        return found;
    }

    static boolean isLoaded() { return loaded != null; }

    static int lineCount() { return data().first.length - 1; }

    static int vertexCount() { return data().xs.length; }

    static int waterfallCount() { return data().fallX.length; }

    /** The stored position of a line's upstream or downstream end; equal values meet. */
    static long end(int line, boolean downstream) {
        Data data = data();
        int v = downstream ? data.first[line + 1] - 1 : data.first[line];
        return (long) data.xs[v] << 32 | data.zs[v] & 0xffffffffL;
    }

    /**
     * Web Mercator metres of a block position, or null where nothing within {@code reachMetres} of it can be in
     * Iceland. It never loads the data.
     */
    private static double[] mercator(GlobeProjection grid, double x, double z, double reachMetres) {
        if (!Double.isFinite(x) || !Double.isFinite(z)) return null;
        double mx, mz;
        if (grid instanceof MercatorGrid mercator) {
            mx = x * mercator.metresPerBlock();
            mz = z * mercator.metresPerBlock();
        } else {
            // Worked out here rather than looked up, so that the answer is the same on every thread.
            GeoPoint point = grid instanceof BteDymaxionProjection dymaxion
                    ? dymaxion.computeGeographic(x, z) : grid.tryGeographic(x, z);
            double north = reachMetres / 100_000, east = north * 3;
            if (point == null || point.latitude() < 63 - north || point.latitude() > 67 + north
                    || point.longitude() < -25 - east || point.longitude() > -13 + east) return null;
            mx = MercatorGrid.UNIT.blockX(point);
            mz = MercatorGrid.UNIT.blockZ(point);
        }
        // Mercator metres for each ground metre are under three anywhere in Iceland.
        double reach = 3 * reachMetres;
        return mx < WEST - reach || mx > EAST + reach || mz < NORTH - reach || mz > SOUTH + reach
                ? null : new double[]{mx, mz};
    }

    private static GeoPoint geographic(double mx, double mz) {
        double latitude = 2 * Math.atan(Math.exp(-mz / MercatorGrid.RADIUS)) - Math.PI / 2;
        return new GeoPoint(Math.toDegrees(latitude), Math.toDegrees(mx / MercatorGrid.RADIUS));
    }

    /**
     * All lines in flat arrays: line {@code i} is vertices {@code first[i]} to {@code first[i + 1] - 1}, in steps of
     * {@code unit} Mercator metres. The square cells list the segments (by their first vertex) whose box, widened by
     * the mapped half-width, crosses them.
     */
    private static final class Data {
        private static final int CELL = 1024;
        private static final int COLUMNS = (int) ((EAST - WEST) / CELL) + 1;
        private static final int ROWS = (int) ((SOUTH - NORTH) / CELL) + 1;

        int unit;
        int[] first, xs, zs, fallX, fallZ;
        boolean[] rapids;
        /** Ground metres from the line's upstream end. */
        private float[] along;
        /** Ground width in metres, zero where unknown. */
        private short[] widths;
        private int[] cellStart, segments;

        boolean covers(double x, double z, double nominal, double least, double cosh) {
            // A wider river is listed in every cell its banks reach, so its width does not widen the search.
            double reach = Math.max(nominal, least);
            for (int row = row(z - reach); row <= row(z + reach); row++) {
                for (int column = column(x - reach); column <= column(x + reach); column++) {
                    int cell = row * COLUMNS + column;
                    for (int i = cellStart[cell]; i < cellStart[cell + 1]; i++) {
                        int v = segments[i];
                        double t = closest(v, x, z);
                        double width = width(v, t);
                        double half = Math.max(width > 0 ? width / 2 * cosh : nominal, least);
                        if (distanceSquared(v, t, x, z) <= half * half) return true;
                    }
                }
            }
            return false;
        }

        /** The first vertex of the closest segment within {@code radius} Mercator metres, or -1. */
        int closestSegment(double x, double z, double radius) {
            int best = -1;
            double bestSquared = radius * radius;
            for (int row = row(z - radius); row <= row(z + radius); row++) {
                for (int column = column(x - radius); column <= column(x + radius); column++) {
                    int cell = row * COLUMNS + column;
                    for (int i = cellStart[cell]; i < cellStart[cell + 1]; i++) {
                        int v = segments[i];
                        double squared = distanceSquared(v, closest(v, x, z), x, z);
                        // The lower vertex wins a tie, so the answer does not depend on the order of cells.
                        if (squared < bestSquared || squared == bestSquared && (best < 0 || v < best)) {
                            best = v;
                            bestSquared = squared;
                        }
                    }
                }
            }
            return best;
        }

        /** The first vertex of the widest segment that covers the position, the closer of equals, or -1. */
        int widestSegment(double x, double z, double nominal, double cosh) {
            int best = -1;
            double bestWidth = -1, bestSquared = 0;
            for (int row = row(z - nominal); row <= row(z + nominal); row++) {
                for (int column = column(x - nominal); column <= column(x + nominal); column++) {
                    int cell = row * COLUMNS + column;
                    for (int i = cellStart[cell]; i < cellStart[cell + 1]; i++) {
                        int v = segments[i];
                        double t = closest(v, x, z), width = width(v, t);
                        double squared = distanceSquared(v, t, x, z);
                        double half = width > 0 ? width / 2 * cosh : nominal;
                        if (squared <= half * half && (width > bestWidth || width == bestWidth
                                && (squared < bestSquared || squared == bestSquared && v < best))) {
                            best = v;
                            bestWidth = width;
                            bestSquared = squared;
                        }
                    }
                }
            }
            return best;
        }

        Optional<Nearest> describe(GlobeProjection grid, double x, double z, int best, double cosh) {
            if (best < 0) return Optional.empty();
            double bestT = closest(best, x, z);
            double px = ((double) xs[best] + bestT * (xs[best + 1] - xs[best])) * unit;
            double pz = ((double) zs[best] + bestT * (zs[best + 1] - zs[best])) * unit;
            double dx = xs[best + 1] - xs[best], dz = zs[best + 1] - zs[best];
            double blockX, blockZ, towardX, towardZ;
            if (grid instanceof MercatorGrid mercator) {
                blockX = px / mercator.metresPerBlock();
                blockZ = pz / mercator.metresPerBlock();
                towardX = dx;
                towardZ = dz;
            } else {
                double step = 10 / Math.hypot(dx, dz);
                double[] from = grid.toBlock(geographic(px, pz));
                double[] to = grid.toBlock(geographic(px + dx * step, pz + dz * step));
                blockX = from[0];
                blockZ = from[1];
                towardX = to[0] - blockX;
                towardZ = to[1] - blockZ;
            }
            double length = Math.hypot(towardX, towardZ);
            int line = lineOf(best);
            double width = width(best, bestT);
            return Optional.of(new Nearest(Math.sqrt(distanceSquared(best, bestT, x, z)) / cosh, blockX, blockZ,
                    towardX / length, towardZ / length,
                    width > 0 ? OptionalDouble.of(width) : OptionalDouble.empty(),
                    along[best] + bestT * (along[best + 1] - along[best]), along[first[line + 1] - 1], line));
        }

        /** The width at a point of a segment; unknown unless the nearer end has one. */
        private double width(int v, double t) {
            double a = widths[v], b = widths[v + 1];
            if (a > 0 && b > 0) return a + t * (b - a);
            return t < 0.5 ? a : b;
        }

        private double closest(int v, double x, double z) {
            double ax = (double) xs[v] * unit, az = (double) zs[v] * unit;
            double dx = (double) xs[v + 1] * unit - ax, dz = (double) zs[v + 1] * unit - az;
            return Math.clamp(((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz), 0, 1);
        }

        private double distanceSquared(int v, double t, double x, double z) {
            double dx = x - (xs[v] + t * (xs[v + 1] - xs[v])) * unit;
            double dz = z - (zs[v] + t * (zs[v + 1] - zs[v])) * unit;
            return dx * dx + dz * dz;
        }

        private int lineOf(int vertex) {
            int low = 0, high = first.length - 2;
            while (low < high) {
                int middle = (low + high + 1) >>> 1;
                if (first[middle] <= vertex) low = middle;
                else high = middle - 1;
            }
            return low;
        }

        private static int column(double x) { return Math.clamp((int) Math.floor((x - WEST) / CELL), 0, COLUMNS - 1); }

        private static int row(double z) { return Math.clamp((int) Math.floor((z - NORTH) / CELL), 0, ROWS - 1); }

        static Data load() {
            try (InputStream resource = IcelandicRivers.class.getResourceAsStream(ID + ".bin.gz")) {
                if (resource == null) throw new IOException("Missing Icelandic river data");
                try (var input = new DataInputStream(new BufferedInputStream(new GZIPInputStream(resource, 1 << 16),
                        1 << 16))) {
                    Data data = read(input);
                    data.index();
                    return data;
                }
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not read the bundled Icelandic river data", failure);
            }
        }

        private static Data read(DataInputStream input) throws IOException {
            if (input.readInt() != 0x49535256 || input.readInt() != 1)
                throw new IOException("Not version 1 Icelandic river data");
            Data data = new Data();
            data.unit = input.readInt();
            int lines = input.readInt(), vertices = input.readInt(), falls = input.readInt();
            if (data.unit < 1 || lines < 0 || vertices < 0 || falls < 0)
                throw new IOException("Bad Icelandic river data header");
            data.first = new int[lines + 1];
            data.xs = new int[vertices];
            data.zs = new int[vertices];
            data.along = new float[vertices];
            data.widths = new short[vertices];
            int at = 0, startX = 0, startZ = 0;
            for (int line = 0; line < lines; line++) {
                data.first[line] = at;
                int points = unsigned(input);
                if (points < 2 || points > vertices - at) throw new IOException("Bad line in Icelandic river data");
                boolean measured = input.readByte() != 0;
                startX += signed(input);
                startZ += signed(input);
                data.xs[at] = startX;
                data.zs[at] = startZ;
                for (int i = 1; i < points; i++) {
                    int v = at + i;
                    data.xs[v] = data.xs[v - 1] + signed(input);
                    data.zs[v] = data.zs[v - 1] + signed(input);
                    double middle = (data.zs[v] + data.zs[v - 1]) * 0.5 * data.unit;
                    data.along[v] = (float) (data.along[v - 1]
                            + Math.hypot(data.xs[v] - data.xs[v - 1], data.zs[v] - data.zs[v - 1])
                            * data.unit / Math.cosh(middle / MercatorGrid.RADIUS));
                }
                if (measured) {
                    int width = 0;
                    for (int i = 0; i < points; i++) {
                        width += signed(input);
                        if (width < 0 || width > Short.MAX_VALUE)
                            throw new IOException("Bad width in Icelandic river data");
                        data.widths[at + i] = (short) width;
                    }
                }
                at += points;
            }
            if (at != vertices) throw new IOException("Icelandic river data is cut short");
            data.first[lines] = at;
            data.fallX = new int[falls];
            data.fallZ = new int[falls];
            data.rapids = new boolean[falls];
            int x = 0, z = 0;
            for (int i = 0; i < falls; i++) {
                data.rapids[i] = input.readByte() != 0;
                data.fallX[i] = x += signed(input);
                data.fallZ[i] = z += signed(input);
            }
            return data;
        }

        /** Two passes: count the segments of each cell, then fill one flat array. */
        private void index() {
            cellStart = new int[COLUMNS * ROWS + 1];
            for (int pass = 0; pass < 2; pass++) {
                for (int line = 0; line < first.length - 1; line++) {
                    for (int v = first[line]; v < first[line + 1] - 1; v++) {
                        double ax = (double) xs[v] * unit, az = (double) zs[v] * unit;
                        double bx = (double) xs[v + 1] * unit, bz = (double) zs[v + 1] * unit;
                        if (ax == bx && az == bz) continue;
                        // Mercator stretches most at the segment's northern end, where Z is least.
                        double half = Math.max(widths[v], widths[v + 1]) / 2.0
                                * Math.cosh(Math.min(az, bz) / MercatorGrid.RADIUS);
                        for (int row = row(Math.min(az, bz) - half); row <= row(Math.max(az, bz) + half); row++) {
                            for (int column = column(Math.min(ax, bx) - half); column <= column(Math.max(ax, bx) + half);
                                    column++) {
                                int cell = row * COLUMNS + column;
                                if (pass == 0) cellStart[cell + 1]++;
                                else segments[cellStart[cell]++] = v;
                            }
                        }
                    }
                }
                if (pass == 0) {
                    for (int cell = 1; cell < cellStart.length; cell++) cellStart[cell] += cellStart[cell - 1];
                    segments = new int[cellStart[cellStart.length - 1]];
                }
            }
            // Filling moved every start to the next cell's; move them back.
            System.arraycopy(cellStart, 0, cellStart, 1, cellStart.length - 1);
            cellStart[0] = 0;
        }

        private static int unsigned(DataInputStream input) throws IOException {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int next = input.readUnsignedByte();
                value |= (next & 0x7f) << shift;
                if (next < 0x80) return value;
            }
            throw new IOException("Bad number in Icelandic river data");
        }

        private static int signed(DataInputStream input) throws IOException {
            int value = unsigned(input);
            return value >>> 1 ^ -(value & 1);
        }
    }
}
