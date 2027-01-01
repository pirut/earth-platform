package io.earthplatform.minecraft.cubic.earth;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.util.Mth;
import javax.annotation.Nullable;

/**
 * The sea's floor in worlds pinned to {@code earth.seaFloor=v1}: one depth for every point, the same for cubes and all far
 * levels, without an edge that is only in the data.
 *
 * <p>The older rules read the floor from whichever elevation tile a level shows. Those tiles hold three things under the same
 * water: real depths, the sea's surface a little over or under 0 m, and exact zeros to be filled from the coarse bathymetry.
 * Each had a rule of its own, so the borders of tiles, survey sheets and masks showed on the floor as steps with straight
 * edges, and at another place in every level. Depths of shallow water were also capped by the height range of the land round
 * it, a number that jumps from one {@value #CELL}-block cell to the next.
 *
 * <p>Here the floor is worked out on a lattice of points {@value #STEP} blocks apart, fixed to the world, and read between
 * them with a smooth kernel. Each point starts from the coarse bathymetry, takes the finer tiles' depth where these hold real
 * ones ({@link #real}), and eases from one to the other over the points round a border. Where the bathymetry knows no water
 * though the land cover maps some, as in a harbour or a narrow bay, the depth follows the country round it. Every step is a
 * plain function of the position, so no answer hangs on what was asked before.
 */
final class SeaFloor {
    /** Blocks between lattice points, points along a cell's side, and the blocks they come to: a water cell and its samples. */
    static final int STEP = 64, SIDE = 16, CELL = STEP * SIDE;
    /** How far shore is looked for, in points; the cells each way that takes, and a cell's points with those just outside it. */
    private static final int REACH = 22, AROUND = 2, SPAN = SIDE + 2;
    /** Deepest water whose floor the bathymetry does not know, and its least depth away from the shore. */
    static final double UNKNOWN = 8, SHALLOW = 2;
    /** Depth, in metres, from which the finer tiles' readings begin to be real ones, and from which they surely are. */
    private static final double REAL_FROM = 1.5, REAL_SURE = 3.5;
    /** Shore farther than this, in blocks, takes nothing off the floor's depth. */
    static final double SHORE = 3 * STEP;

    /** What the floor is made from. */
    interface World {
        /** Height in metres from the coarse bathymetry, without the finer elevation surveys laid over it, which read the sea's surface. */
        double coarse(double x, double z);
        /** The same from the finer tiles, whose open sea is filled from the coarse ones. */
        double fine(double x, double z);
        /**
         * Which of a cell's points are water, a bit each.
         *
         * @param roads whether water under the map's bridges and causeways counts, which takes the map of the roads there
         */
        long[] water(int cx, int cz, boolean roads);
        /** The most, in blocks, that water in a cell lies deep for the country round it. */
        double cap(int cx, int cz);
        /**
         * Whether a square, by its middle and half its side, holds nothing but the {@link #coarse} bathymetry of deep sea: deep and
         * {@link #plain} at every pixel, no land, and no finer depths.
         */
        boolean deepSea(double x, double z, double half);
        /** A mark on what this thread has lacked so far, and the test of whether what it made since may still be used, or null if it lacked nothing. */
        long lackMark();
        @Nullable BooleanSupplier lackedSince(long mark);
    }

    /**
     * Something worked out, with the test it was made under if data was lacking. Asking the test notes the lack again for whatever
     * is being made of it, so that a file a server refuses costs nothing while it is away, and all is made anew once it has come.
     */
    record Kept<T>(T value, @Nullable BooleanSupplier good) {
        boolean holds() { return good == null || good.getAsBoolean(); }
    }

    /** What a thread may remember: nothing made while data was lacking, for its test holds the world, which an idle shared thread outlives. */
    @Nullable private static <T> Kept<T> lasting(Kept<T> made) { return made.good == null ? made : null; }

    private <T> Kept<T> kept(EarthGenerator.HydroCache<Kept<T>> cache, long key, Supplier<T> make) { return kept(world, cache, key, make); }

    static <T> Kept<T> kept(World world, EarthGenerator.HydroCache<Kept<T>> cache, long key, Supplier<T> make) {
        Kept<T> known = cache.get(key);
        if (known != null && known.holds()) return known;
        long mark = world.lackMark();
        T value = make.get();
        // Two threads may both make it: they make the same.
        Kept<T> made = new Kept<>(value, world.lackedSince(mark));
        // In place of one made while data was lacking: that one stayed, and all was worked out again at every asking.
        cache.putOrReplace(key, made);
        return made;
    }


    private final World world;
    /** The bathymetry's depths in metres, down, at a cell's points, and the finer tiles'. */
    private final EarthGenerator.HydroCache<Kept<float[]>> readings = new EarthGenerator.HydroCache<>(1 << 11), details = new EarthGenerator.HydroCache<>(1 << 11);
    /** Depths, then the way to the nearest shore in blocks if any is near, for a cell's points and those just outside it. */
    private final EarthGenerator.HydroCache<Kept<float[]>> floors = new EarthGenerator.HydroCache<>(1 << 11);

    /** The same for only some of a cell's points: {@link #at(double, double, int, Spot)}. */
    private final EarthGenerator.HydroCache<Kept<float[]>> sparse = new EarthGenerator.HydroCache<>(1 << 11);
    /** {@link World#deepSea} for squares of {@value #SQUARE} blocks. */
    private final EarthGenerator.HydroCache<Kept<Boolean>> deeps = new EarthGenerator.HydroCache<>(1 << 11);
    private static final int SQUARE = 4096;
    /** How far round a point, in points, anything can change its floor in deep sea: the readings that tell pits, and the bathymetry's own reach. */
    private static final int ROUND = 7;

    SeaFloor(World world) { this.world = world; }

    void shed() {
        deeps.shed();
        sparse.shed();
        readings.shed();
        details.shed();
        floors.shed();
    }

    /** One thread's last answer, and the cell it came from: columns are asked for in order. */
    static final class Spot {
        /** The floor's depth in metres, and about how far the shore is, in blocks. */
        double depth, shore;
        private int cx, cz, px, pz, apart, sx, sz;
        @Nullable private Kept<float[]> floor, points;
        /** The cell's floor as read last, for {@link #falls}. */
        private float[] last;
        @Nullable private Kept<Boolean> deep;
    }

    /**
     * As {@link #at(double, double, int, Spot)}, but straight from the bathymetry in wide deep sea. A lattice cell holds only a few
     * columns of a far level, and out there it would cost many times what they do. The lattice has the same depth within a
     * block, for it is made of the same readings: every pixel of the square has been looked at ({@link World#deepSea}), so there is
     * no pit, shore, islet or survey that near ground knows and this does not.
     */
    boolean deep(double x, double z, Spot out) {
        int sx = Math.floorDiv(Mth.floor(x), SQUARE), sz = Math.floorDiv(Mth.floor(z), SQUARE);
        Kept<Boolean> deep = out.deep;
        if (deep == null || out.sx != sx || out.sz != sz) {
            deep = kept(deeps, key(sx, sz), () -> world.deepSea((sx + 0.5) * SQUARE, (sz + 0.5) * SQUARE, SQUARE / 2.0 + ROUND * STEP));
            out.deep = lasting(deep);
            out.sx = sx;
            out.sz = sz;
        }
        if (!deep.value) return false;
        out.depth = deeper(-world.coarse(x, z), SHALLOW);
        out.shore = REACH * STEP;
        return true;
    }

    /** Puts the floor at a point into {@code out}. */
    void at(double x, double z, Spot out) {
        double fx = x / STEP, fz = z / STEP;
        int ix = Mth.floor(fx), iz = Mth.floor(fz), cx = Math.floorDiv(ix, SIDE), cz = Math.floorDiv(iz, SIDE);
        Kept<float[]> made = out.floor;
        if (made == null || out.cx != cx || out.cz != cz) {
            made = kept(floors, key(cx, cz), () -> new Maker(cx, cz).make());
            out.floor = lasting(made);
            out.cx = cx;
            out.cz = cz;
        }
        float[] floor = out.last = made.value;
        double tx = fx - ix, tz = fz - iz;
        // The quadratic B-spline: smooth, and never outside the range of the nine points it reads.
        double ax = 0.5 * (1 - tx) * (1 - tx), cxw = 0.5 * tx * tx, bx = 1 - ax - cxw;
        double az = 0.5 * (1 - tz) * (1 - tz), czw = 0.5 * tz * tz, bz = 1 - az - czw;
        int at = (iz - cz * SIDE) * SPAN + ix - cx * SIDE;
        out.depth = spline(floor, at, ax, bx, cxw, az, bz, czw);
        out.shore = spline(floor, at + SPAN * SPAN, ax, bx, cxw, az, bz, czw);
    }

    /** Puts the way the floor falls, in metres down per block east and south, into {@code falls}: at the point {@link #at} put into {@code spot} last. */
    void falls(double x, double z, Spot spot, double[] falls) {
        double tx = x / STEP, tz = z / STEP;
        int ix = Mth.floor(tx), iz = Mth.floor(tz), at = (iz - spot.cz * SIDE) * SPAN + ix - spot.cx * SIDE;
        tx -= ix;
        tz -= iz;
        float[] floor = spot.last;
        // The spline's own slope, from the nine points the depth is made of.
        falls[0] = spline(floor, at, (tx - 1) / STEP, (1 - 2 * tx) / STEP, tx / STEP, part(tz, -1), part(tz, 0), part(tz, 1));
        falls[1] = spline(floor, at, part(tx, -1), part(tx, 0), part(tx, 1), (tz - 1) / STEP, (1 - 2 * tz) / STEP, tz / STEP);
    }

    /**
     * The same for a far column {@code apart} points wide or more: the point in its middle, as it is. A cell holds 64 such
     * columns or fewer, and working out all its points for them cost more than the columns themselves. Nor is the map of the roads
     * read for them: their view reaches over a thousand of its tiles, and what a causeway left on the floor is narrower than they are.
     */
    void at(double x, double z, int apart, Spot out) {
        int ix = Mth.floor(x / STEP), iz = Mth.floor(z / STEP), cx = Math.floorDiv(ix, SIDE), cz = Math.floorDiv(iz, SIDE), side = SIDE / apart;
        Kept<float[]> made = out.points;
        if (made == null || out.px != cx || out.pz != cz || out.apart != apart) {
            made = kept(sparse, it.unimi.dsi.fastutil.HashCommon.mix(key(cx, cz) + apart), () -> new Maker(cx, cz).sparse(apart));
            out.points = lasting(made);
            out.px = cx;
            out.pz = cz;
            out.apart = apart;
        }
        float[] points = made.value;
        int at = (iz - cz * SIDE) / apart * side + (ix - cx * SIDE) / apart;
        out.depth = points[at];
        out.shore = points[at + side * side];
    }

    private static double spline(float[] v, int at, double ax, double bx, double cx, double az, double bz, double cz) {
        return az * (ax * v[at] + bx * v[at + 1] + cx * v[at + 2])
                + bz * (ax * v[at + SPAN] + bx * v[at + SPAN + 1] + cx * v[at + SPAN + 2])
                + cz * (ax * v[at + 2 * SPAN] + bx * v[at + 2 * SPAN + 1] + cx * v[at + 2 * SPAN + 2]);
    }

    private static long key(int cx, int cz) { return it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL); }

    private float[] readings(int cx, int cz) { return kept(readings, key(cx, cz), () -> read(cx, cz, false)).value; }
    private float[] details(int cx, int cz) { return kept(details, key(cx, cz), () -> read(cx, cz, true)).value; }

    private float[] read(int cx, int cz, boolean fine) {
        float[] depths = new float[SIDE * SIDE];
        for (int j = 0; j < SIDE; j++) for (int i = 0; i < SIDE; i++) {
            double x = cx * (double) CELL + (i + 0.5) * STEP, z = cz * (double) CELL + (j + 0.5) * STEP;
            depths[j * SIDE + i] = (float) -(fine ? world.fine(x, z) : world.coarse(x, z));
        }
        return depths;
    }

    /** 0 up to {@code from}, 1 from {@code to} on, and smooth between. */
    static double ramp(double v, double from, double to) {
        double t = Mth.clamp((v - from) / (to - from), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /**
     * How far a finer tile's depth is a real one, 0 to 1. Water it has no depth for reads as the sea's surface or a flat sheet
     * a metre or two down, whatever the coarse bathymetry has there.
     */
    static double real(double fine, double coarse) {
        return ramp(fine, REAL_FROM, REAL_SURE) * ramp(fine / Math.max(1, coarse), 0.5, 0.8);
    }

    /**
     * The deepest a point may lie for the {@code count} readings round it, each with its votes, that the land cover maps as water: broken pixels stand
     * as pits of tens and hundreds of metres along some shores. Well over the middle ones' depth: on any coast most water round
     * a point is no pit.
     */
    static double believable(float[] around, int[] votes, int count) {
        int wet = 0;
        for (int k = 0; k < count; k++) {
            float depth = around[k];
            int vote = votes[k], at = k;
            wet += vote;
            for (; at > 0 && around[at - 1] > depth; at--) {
                around[at] = around[at - 1];
                votes[at] = votes[at - 1];
            }
            around[at] = depth;
            votes[at] = vote;
        }
        if (wet == 0) return SHALLOW;
        int from = wet / 3, to = wet - from, before = 0;
        double sum = 0;
        for (int k = 0; k < count && before < to; before += votes[k++])
            sum += (double) around[k] * Math.max(0, Math.min(to, before + votes[k]) - Math.max(from, before));
        return 1 + 1.7 * Math.max(0.6, sum / (to - from));
    }

    /** The floor for a point the bathymetry has at {@code depth}, where water it does not know lies {@code unknown} deep. */
    static double deeper(double depth, double unknown) {
        double near = Math.max(0, 1 - Math.abs(depth - unknown) / 2);
        return Math.max(depth, unknown) + 0.5 * near * near;
    }

    /**
     * The deepest a point {@code shore} blocks from land lies in enclosed water, as a lagoon or a harbour, by how deep water
     * lies in the country round it: the bathymetry's pixels, a hundred blocks wide or more, carry the sea outside into it.
     */
    static double enclosed(double cap, double shore) {
        double wide = Math.max(0, shore - 400) / 100;
        return cap + shore / 60 + wide * wide;
    }

    /**
     * Works out one cell. Its window of readings is only as wide as the shore is looked for. A point's floor hangs on the points round
     * it alone, never on the cell that asks: the points on a border are worked out by the cells on both sides, and must come out the
     * same. So {@link #open} and {@link #sounded} may only leave out work that would change nothing.
     */
    private final class Maker {
        /** Points past the cell whose depth is settled: the border's, and those the easing between sources reads round them. */
        private static final int EDGE = 2, WIDE = SIDE + 2 * EDGE;
        private final int cx, cz;
        /** Points past the cell whose depths are read at most: {@link #ashore} looks eight on from the border's. */
        private static final int NEAR = 9, READ = SIDE + 2 * NEAR;
        /** A bit for each point from {@value #ROWS} before the cell on, a row each: whether it is water, and {@link #clear}. */
        private static final int ROWS = 24;
        private final long[] water = new long[64], clear = new long[64];
        /** The bathymetry's depths, NaN before they are read. */
        private final float[] coarse = new float[READ * READ];
        private final float[] around = new float[25];
        private final int[] votes = new int[25];
        /** What {@link #settle} makes of a point. */
        private double most, known, settled, finer, real;
        private final double[] caps = new double[25];
        /** All water in the whole window: no shore in reach of any point, and every reading clear of land. */
        private boolean open = true;
        /** Besides, no point in reach of {@link #ashore} is without a depth. */
        private boolean sounded;
        /** Besides, no reading is so much deeper than another that {@link #believable} could take anything off it. */
        private boolean alike;

        Maker(int cx, int cz) {
            this.cx = cx;
            this.cz = cz;
            Arrays.fill(caps, Double.NaN);
        }

        private static int in(int i, int j) { return Math.floorMod(j, SIDE) * SIDE + Math.floorMod(i, SIDE); }
        /** Few points are wanted ({@link #sparse}), so the finer tiles are read for them alone. */
        private boolean few;
        private float fine(int i, int j) {
            return few ? (float) -world.fine(cx * (double) CELL + (i + 0.5) * STEP, cz * (double) CELL + (j + 0.5) * STEP)
                    : details(cx + Math.floorDiv(i, SIDE), cz + Math.floorDiv(j, SIDE))[in(i, j)];
        }
        private float coarse(int i, int j) {
            int at = (j + NEAR) * READ + i + NEAR;
            float depth = coarse[at];
            return depth == depth ? depth : read(i, j, at);
        }

        /** Reads the depths of all points in the same cell. */
        private float read(int i, int j, int wanted) {
            float[] cell = readings(cx + Math.floorDiv(i, SIDE), cz + Math.floorDiv(j, SIDE));
            int ox = Math.floorDiv(i, SIDE) * SIDE, oz = Math.floorDiv(j, SIDE) * SIDE;
            for (int pz = Math.max(oz, -NEAR); pz < Math.min(oz + SIDE, SIDE + NEAR); pz++) for (int px = Math.max(ox, -NEAR); px < Math.min(ox + SIDE, SIDE + NEAR); px++)
                coarse[(pz + NEAR) * READ + px + NEAR] = cell[(pz - oz) * SIDE + px - ox];
            return coarse[wanted];
        }

        private boolean water(int i, int j) { return (water[j + ROWS] >>> (i + ROWS) & 1) != 0; }
        /** Whether a point's bathymetry has no land in it: water, and so are those two points on and the ones across. */
        private boolean clear(int i, int j) { return (clear[j + ROWS] >>> (i + ROWS) & 1) != 0; }

        private void look(boolean roads) {
            for (int j = -AROUND; j <= AROUND; j++) for (int i = -AROUND; i <= AROUND; i++) {
                long[] mask = world.water(cx + i, cz + j, roads);
                for (long word : mask) open &= word == -1L;
                int from = i * SIDE + ROWS;
                if (from <= -SIDE || from >= 64) continue;
                for (int k = 0; k < SIDE; k++) {
                    int row = j * SIDE + k + ROWS;
                    if (row < 0 || row >= 64) continue;
                    long bits = mask[k >> 2] >>> (k & 3) * 16 & 0xFFFF;
                    water[row] |= from < 0 ? bits >>> -from : bits << from;
                }
            }
            for (int j = 2; j < 62; j++) {
                long beside = water[j - 1] & water[j + 1];
                clear[j] = water[j] & water[j] >>> 2 & water[j] << 2 & water[j - 2] & water[j + 2] & beside >>> 1 & beside << 1;
            }
            Arrays.fill(coarse, Float.NaN);
            sounded = open;
            float least = Float.MAX_VALUE, most = 0;
            for (int j = -NEAR; j < SIDE + NEAR && sounded; j++) for (int i = -NEAR; i < SIDE + NEAR && sounded; i++) {
                float depth = coarse(i, j);
                sounded = depth > 0.5;
                least = Math.min(least, depth);
                most = Math.max(most, depth);
            }
            // Never less than believable makes of readings of which none is shallower than the least.
            alike = sounded && least >= 1.3 && most <= 1 + 1.69 * least;
        }

        /** Works out a point's depth in the bathymetry and in the finer tiles, and how far the latter is a real one. */
        private void settle(int px, int pz) {
            if (alike) {
                double own = coarse(px, pz);
                float detail = fine(px, pz);
                if (detail <= 4 + 2 * own) {
                    settled = own;
                    finer = detail;
                    known = 1;
                    real = real(finer, settled);
                    return;
                }
            }
            int count = 0, sure = 0;
            for (int k = 0; k < 25; k++) {
                int nx = px + 2 * (k % 5 - 2), nz = pz + 2 * (k / 5 - 2);
                if (!open && !water(nx, nz)) continue;
                float depth = coarse(nx, nz);
                // The pits stand along the land, so a reading clear of it has three votes.
                boolean clear = open || clear(nx, nz);
                around[count] = depth;
                votes[count++] = clear ? 3 : 1;
                if (clear && depth > 0.5) sure++;
            }
            most = believable(around, votes, count);
            known = ramp(sure, 2, 9);
            settled = Math.min(offshore(px, pz, most), most);
            finer = Math.min(fine(px, pz), Math.max(most, 4 + 2 * settled));
            real = real(finer, settled);
        }

        float[] make() {
            look(true);
            double[] coarse = new double[WIDE * WIDE], fine = new double[WIDE * WIDE], real = new double[WIDE * WIDE], known = new double[WIDE * WIDE];
            for (int j = 0; j < WIDE; j++) for (int i = 0; i < WIDE; i++) {
                int at = j * WIDE + i;
                settle(i - EDGE, j - EDGE);
                coarse[at] = settled;
                fine[at] = finer;
                real[at] = this.real;
                known[at] = this.known;
            }
            float[] out = new float[2 * SPAN * SPAN];
            for (int j = -1; j <= SIDE; j++) for (int i = -1; i <= SIDE; i++) {
                int at = (j + EDGE) * WIDE + i + EDGE, to = (j + 1) * SPAN + i + 1;
                double depth = coarse[at];
                if (real[at] > 0) {
                    // The finer tiles count in full only a point inside their real depths, so the way over is a slope.
                    double sum = 0;
                    int count = 0;
                    for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                        if (!water(i + di, j + dj)) continue;
                        sum += real[at + dj * WIDE + di];
                        count++;
                    }
                    depth += (fine[at] - depth) * real[at] * (count == 0 ? 1 : Mth.clamp(2 * sum / count - 1, 0, 1));
                }
                out[to] = (float) ashore(i, j, depth, known[at], out, to + SPAN * SPAN);
            }
            return out;
        }

        /** The same for only every {@code apart}th point, whose way over to the finer tiles hangs on the point alone. */
        float[] sparse(int apart) {
            few = true;
            look(false);
            int side = SIDE / apart;
            float[] out = new float[2 * side * side];
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                int px = i * apart + apart / 2, pz = j * apart + apart / 2, to = j * side + i;
                settle(px, pz);
                double depth = settled + (finer - settled) * real * Mth.clamp(2 * real - 1, 0, 1);
                out[to] = (float) ashore(px, pz, depth, known, out, to + side * side);
            }
            return out;
        }

        /**
         * A point's depth in the bathymetry; by the shore, and where it has no depth, as along a breakwater, that of the known
         * water close by. The pixels at a shore hold land and sea in one and read too shallow, or are thrown into pits, so a rim in
         * their squares lay round every coast. How the floor falls away from the true shore is for {@link #shelf} to say.
         */
        private double offshore(int i, int j, double most) {
            double own = coarse(i, j), share = open || clear(i, j) ? 1 - ramp(own, 0.3, 1.3) : 1;
            if (share == 0) return own;
            double sum = 0, weights = 0;
            for (int dj = -4; dj <= 4; dj++) for (int di = -4; di <= 4; di++) {
                int away = di * di + dj * dj;
                if (away == 0 || away > 18 || !open && !clear(i + di, j + dj)) continue;
                double depth = coarse(i + di, j + dj);
                if (depth <= 0.5 || depth > most) continue;
                sum += depth / away;
                weights += 1.0 / away;
            }
            if (weights == 0) return own;
            // Fewer such points count for less, so that none is a step.
            return Math.max(0, own) + (sum / weights - Math.max(0, own)) * share * ramp(weights, 0, 0.5);
        }

        private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1}, DZ = {0, 1, 1, 1, 0, -1, -1, -1};

        /** The floor of a point with land about, whose way to the shore goes into {@code out}. */
        private double ashore(int i, int j, double depth, double known, float[] out, int to) {
            int shores = 0;
            double nearest = water(i, j) ? REACH : 0;
            for (int d = 0; d < 8 && !open; d++) {
                double length = (d & 1) == 0 ? 1 : 1.4142135623730951;
                for (int k = 1; k * length <= REACH; k++) {
                    if (water(i + DX[d] * k, j + DZ[d] * k)) continue;
                    shores++;
                    nearest = Math.min(nearest, (k - 0.5) * length);
                    break;
                }
            }
            out[to] = (float) (nearest * STEP);
            // No shore, so not enclosed, and nothing unknown: all below would leave the depth as it is.
            if (sounded) return deeper(depth, SHALLOW);
            int wet = 0;
            double unknown = 0, near = 0, nears = 0;
            for (int d = 0; d <= 8; d++) for (int k = d == 8 ? 8 : 2; k <= 8; k *= 2) {
                int px = d == 8 ? i : i + DX[d] * k, pz = d == 8 ? j : j + DZ[d] * k;
                if (!water(px, pz)) continue;
                wet++;
                // Along any shore the bathymetry's wide pixels blur land over a strip of water. Off the shore they know none.
                double there = coarse(px, pz);
                if (there <= 0.5) unknown += clear(px, pz) ? 1 : 0.25;
                else {
                    near += Math.min(there, UNKNOWN) / k;
                    nears += 1.0 / k;
                }
            }
            double lost = wet == 0 ? 0 : ramp(unknown / wet, 0.05, 0.4), within = (1 - known) * ramp(shores / 8.0, 0.55, 0.95);
            if (lost == 0 && within == 0) return deeper(depth, SHALLOW);
            double cap = cap(i, j);
            // Water it does not know lies as deep as what it knows close by, or as the country round it lets it.
            double most = Mth.clamp(cap, SHALLOW, UNKNOWN), beside = nears == 0 ? most : Mth.clamp(near / nears, SHALLOW, most);
            double floor = deeper(depth, SHALLOW + lost * (most + (beside - most) * ramp(nears, 0, 1.5) - SHALLOW));
            return floor - within * Math.max(0, floor - Math.max(SHALLOW, enclosed(cap, nearest * STEP)));
        }

        /** {@link World#cap} between cells, as smoothly as the floor itself. */
        private double cap(int i, int j) {
            double fx = (i + 0.5) / SIDE, fz = (j + 0.5) / SIDE;
            int ix = Mth.floor(fx), iz = Mth.floor(fz);
            double tx = fx - ix, tz = fz - iz, sum = 0;
            for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) sum += part(tx, di) * part(tz, dj) * cellCap(ix + di, iz + dj);
            return sum;
        }

        private double cellCap(int i, int j) {
            int at = (j + 2) * 5 + i + 2;
            double cap = caps[at];
            if (Double.isNaN(cap)) caps[at] = cap = world.cap(cx + i, cz + j);
            return cap;
        }
    }

    /** The quadratic B-spline's share of the point {@code d} from the one a cell {@code t} along is in. */
    static double part(double t, int d) {
        if (d < 0) return 0.5 * (1 - t) * (1 - t);
        if (d > 0) return 0.5 * t * t;
        return 0.5 + t - t * t;
    }

    /**
     * How deep water lies {@code shore} blocks from land at most: a shelf of one block in six that falls off ever steeper, more
     * so along a built-up shore, whose quays and walls stand in deeper water.
     *
     * @param built share of the shore found that is built up
     */
    static double shelf(double shore, double built) {
        shore *= 1 + 2 * built;
        if (shore >= 90) return Double.POSITIVE_INFINITY;
        double out = Math.max(0, shore - 36);
        return 1 + shore / 6 + shore * shore / 400 + 0.8 * out * out / (90 - shore);
    }

    /** How much of the natural unevenness of {@link #depth} a floor shows, 0 to 1: least in the shallows, and none out of sight. */
    static double uneven(double floor) { return Math.min(1, 0.15 + 0.12 * Math.max(0, floor - 1)) * Mth.clamp((UNSEEN - floor) / 10, 0, 1); }
    /** Depth from which nobody sees a block more or less. */
    private static final double UNSEEN = 40;
    /** Depth, in metres, from which water is deep sea: deeper than any that lies as deep as water the bathymetry does not know ({@link #UNKNOWN}). */
    static final double DEEP = 10;
    /** Depth, in metres, from which nobody sees the floor's shape from any level: the lattice's rounding of its hills and pits does not matter. */
    static final double ABYSS = 100;

    /**
     * Whether the bathymetry at a pixel is that of deep sea, whose floor the lattice has as the bathymetry itself has it.
     *
     * @param bend  how far the four pixels beside it, all together, lie off four times its own depth
     * @param pixel blocks from one pixel to the next
     */
    static boolean plain(double depth, double bend, double pixel) {
        // The spline rounds a floor off by an eighth of the points' distance squared times its bend, which leaves it well within a block.
        // And no depth that bends by so little of itself is a pit.
        return depth > ABYSS || depth > DEEP && bend <= Math.min(depth / 10, 0.4 * 8 * pixel * pixel / (STEP * STEP));
    }

    /** The floor's block depth, with a little natural unevenness, so that no line of equal depth runs smooth and crisp. */
    static int depth(double floor, double uneven, double broad, double fine) {
        return Math.max(1, Mth.floor(floor + 0.5 + uneven * (0.65 * broad + 0.35 * fine)));
    }
}
