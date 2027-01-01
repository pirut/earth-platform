package io.earthplatform.minecraft.cubic.earth;

import java.util.function.DoubleSupplier;
import net.minecraft.util.Mth;
import javax.annotation.Nullable;

/**
 * How good the sea is for coral reefs, by place, in worlds pinned to {@code earth.seaFloor=v1}. Corals need warm winters and
 * clear water, and what keeps water clear is the open sea: reefs stand within a few miles of deep water, or far from land on a
 * wide shelf as the Great Barrier Reef does, while the floors of shallow bays and of shelves by the land, as Florida Bay, Tampa Bay and
 * the seas off the Amazon and Mumbai, are mud, sand and seagrass however warm. So this measures how much of the sea round a place is
 * deep, from the same coarse bathymetry the floor is made of, and smoothly, so that reefs thin out rather than end at a line.
 *
 * <p>A harbour or a lagoon a mile from the deep has the deep round it all the same, and the towns' and rivers' mud in it. What tells it is
 * how far one sees over the water from it: {@link #way}. Only on islands in the middle of the ocean, where there is hardly any land to
 * send mud, are the narrowest lagoons as full of coral as the reef outside.
 */
final class ReefWaters {
    /** How far round a place the sea counts, in metres on the ground: less the farther it is. */
    static final double REACH = 18_000;
    /** Depths, in metres, of the open sea and of a shelf's floor between reefs. */
    static final double OPEN = 30, SHELF = 20;
    /** Points each way in a square whose depths are read. */
    private static final int POINTS = 2;

    /** How far round a place water as deep as a shelf's floor counts as right there, in metres, and the height in metres from which land counts as mountains. */
    static final double NEAR = 9_000, MOUNTAINS = 300;

    /**
     * The shares of the round, 0 to 1, that are open sea, as deep as a shelf's floor, and sea at all.
     *
     * @param facing the most of any half of the round, cut through its middle, that is sea
     * @param near   how much of what is {@value #NEAR} metres round the place is as deep as a shelf's floor
     * @param high   the share that is mountains
     * @param mud    {@link MuddyCoasts} there
     */
    record Round(float open, float shelf, float sea, float facing, float near, float high, float mud) {}
    private static final Round NOTHING = new Round(0, 0, 0, 0, 0, 0, 0);

    /** Metres over open water after which a way counts as free, the rays looked along, and the most of the floor's points each is followed. */
    static final double FREE = 10_000;
    private static final int RAYS = 16, FARTHEST = 160;
    private static final double[] RAY_X = new double[RAYS], RAY_Z = new double[RAYS];
    static {
        for (int ray = 0; ray < RAYS; ray++) {
            RAY_X[ray] = Math.cos(ray * 2 * Math.PI / RAYS);
            RAY_Z[ray] = Math.sin(ray * 2 * Math.PI / RAYS);
        }
    }
    /** The floor's points from one whose ways are looked along to the next. */
    private static final int APART = 4;
    /** Such points each way in a square whose ways are looked along together, for they cross the same water, and the cells that takes. */
    private static final int WAYS = 8, WAYS_CELLS = WAYS * APART / SeaFloor.SIDE + 2 * ((FARTHEST + SeaFloor.SIDE) / SeaFloor.SIDE);
    /** The most of the floor's points the ways are followed from the points right round a place: {@link #close}. */
    private static final int CLOSE = 40, CLOSE_CELLS = 1 + 2 * Math.ceilDiv(CLOSE + 1, SeaFloor.SIDE);
    /** The floor's points from one to the nearest land at which it is in no small basin: twice as far as the points wide apart are from each other. */
    private static final int WIDE = 2 * APART;

    private final SeaFloor.World world;
    private final GroundScale scale;
    private final Mud mud;
    /** Blocks along a square's side: a power of two, about a mile on the ground. */
    private final int side;
    /** Of each square in a block of {@value #BLOCK} by {@value #BLOCK}, how many points are open sea, shelf, sea and mountains, four bits each. */
    private final EarthGenerator.HydroCache<SeaFloor.Kept<short[]>> blocks = new EarthGenerator.HydroCache<>(1 << 9);
    private static final int BLOCK = 8;
    private final EarthGenerator.HydroCache<SeaFloor.Kept<Round>> rounds = new EarthGenerator.HydroCache<>(1 << 11);

    /** Shares of the ways over the water from points {@value #APART} of the floor's apart that are free, or -1 on land, by squares of {@value #WAYS}. */
    private final EarthGenerator.HydroCache<SeaFloor.Kept<float[]>> ways = new EarthGenerator.HydroCache<>(1 << 9);
    private final EarthGenerator.HydroCache<SeaFloor.Kept<Close>> closes = new EarthGenerator.HydroCache<>(1 << 9);

    /** Metres on the ground a block spans at a place. */
    @FunctionalInterface interface GroundScale { double metresPerBlock(double x, double z); }

    /** How much of the floor at a place is a great river's mud, 0 to 1. */
    @FunctionalInterface interface Mud { double at(double x, double z); }

    /** @param metresPerBlock metres a block spans at the equator, by which the squares are laid out */
    ReefWaters(SeaFloor.World world, GroundScale scale, Mud mud, double metresPerBlock) {
        this.world = world;
        this.scale = scale;
        this.mud = mud;
        side = Integer.highestOneBit((int) Mth.clamp(2000 / metresPerBlock, 16, 1 << 14));
    }

    void shed() {
        blocks.shed();
        rounds.shed();
        ways.shed();
        closes.shed();
    }

    /** One thread's last answer: columns are asked for in order. */
    static final class Spot {
        private int ix, iz;
        @Nullable private Round[] nine;
        /** The round at the place asked for last, smooth between the squares. */
        private Round round = NOTHING;
        private int wayX, wayZ;
        @Nullable private float[] ways;
        private int closeX, closeZ;
        @Nullable private float[] closes;
        /** {@link #outside} at the place asked for last, which the floor asks for more than once; not if it lacked data. */
        private double outX = Double.NaN, outZ, out;
        private boolean lacks;
    }

    /** How clear the water is at a point, 0 to 1, by the sea round it. @param warmest mean of the warmest quarter, in degrees */
    double clear(double x, double z, double warmest, Spot spot) {
        Round round = round(x, z, spot);
        double clear = clear(round.open, round.shelf, round.sea, warmest);
        return clear == 0 ? 0 : clear * outside(x, z, spot);
    }

    /**
     * How little mud lies on the floor and hangs in the water, 0 to 1, in seas of any warmth. Harbours, estuaries and the bays that
     * rivers fill are mud. What keeps a floor clean is deeper water near it, as for reefs, though less of it will do; or a
     * warm climate without monsoon rains, where the shallowest banks, as Florida Bay's and Shark Bay's, are sand and seagrass. Fjords and deep
     * sounds are clean however little one sees over the water from them ({@link #sound}), and where a great river ends nothing is.
     *
     * <p>This goes for what grows there. For the floor see {@link #sand}.
     *
     * @param banks {@link #banks} of the climate there, asked only where the sea round the place does not say it all
     */
    double clean(double x, double z, DoubleSupplier banks, Spot spot) {
        Round round = round(x, z, spot);
        if (round.mud == 1) return 0;
        double clean = clean(round.shelf, round.sea);
        if (clean < 1) clean = Math.max(clean, banks.getAsDouble());
        if (clean > 0) clean *= outside(x, z, spot);
        double sound = clean < 1 ? sound(round.near, round.high) : 0;
        return (1 - round.mud) * (sound <= clean ? clean : Math.max(clean, sound * roomy(close(x, z, spot))));
    }

    /**
     * How much of the floor is sand where its bed is soft, 0 to 1: all of it where the water is {@link #clean}, and on every coast that faces the
     * sea, where the waves wash the mud away however gently the floor falls. Goes by the place asked for last.
     *
     * @param clean {@link #clean} there
     */
    double sand(double x, double z, double clean, Spot spot) {
        double faces = clean < 1 ? faces(spot.round.facing) * (1 - spot.round.mud) : 0;
        return faces <= clean ? clean : Math.max(clean, faces * outside(x, z, spot));
    }

    /** How much of the floor right at the shore is a beach's sand, 0 to 1: on any coast with some sea before it. Goes by the place asked for last. */
    double beach(double x, double z, Spot spot) {
        double beach = SeaFloor.ramp(spot.round.facing, 0.66, 0.8) * (1 - spot.round.mud);
        return beach == 0 ? 0 : beach * outside(x, z, spot);
    }

    /** {@link MuddyCoasts} at a place. */
    double mud(double x, double z) { return mud.at(x, z); }

    /**
     * How surely a coast faces the sea, 0 to 1: off a straight one the half of the round before it is all sea. In San Francisco Bay, off Mumbai and
     * in the mouth of the Yangtze, as much of the round is sea as off Rimini, but there is land to every side.
     */
    static double faces(double facing) { return SeaFloor.ramp(facing, 0.82, 0.95); }

    /**
     * How much a place is a fjord or a deep sound, 0 to 1, between mountains or in deep water. What a river carries there sinks to the bottom of the
     * deep, and the shores are rock and sand. The coarse chart has most of Norway's and Chile's as land, but it has the mountains. No harbour in
     * mud has as much deep water near it as the straits of the Seto Inland Sea: three parts in a hundred at most.
     */
    static double sound(double near, double high) { return Math.max(SeaFloor.ramp(near, 0.04, 0.12), SeaFloor.ramp(high, 0.07, 0.15)); }

    /** 0 in a harbour's basin to 1 in water as wide as the narrowest fjord, by {@link #close}. */
    static double roomy(double close) { return SeaFloor.ramp(close, 0.15, 0.4); }

    static double clean(double shelf, double sea) { return Math.max(SeaFloor.ramp(shelf, 0.06, 0.25), uncharted(sea)); }

    static double banks(double temperature, double rain) { return SeaFloor.ramp(temperature, 18.5, 21) * (1 - SeaFloor.ramp(rain, 1500, 2000)); }

    /**
     * How good a coast is for kelp, 0 to 1, where the water is {@link #clean}: it wants rock to hold on to, which a coast that falls away
     * into the open sea or a fjord has, and one that runs out flat under sand has not; and no hot summers.
     */
    double kelp(double x, double z, double warmest, Spot spot) { return kelp(round(x, z, spot), warmest); }

    static double kelp(Round round, double warmest) {
        double steep = Math.max(SeaFloor.ramp(round.near, 0.12, 0.28), SeaFloor.ramp(round.high, 0.07, 0.15));
        return Math.max(Math.max(SeaFloor.ramp(round.open, 0.15, 0.35), uncharted(round.sea)), steep) * (1 - SeaFloor.ramp(warmest, 20.5, 22.5));
    }

    /** 1 where the coarse chart has no sea at all, as in the fjords of Norway: only the ways over the water tell anything there. */
    private static double uncharted(double sea) { return 1 - SeaFloor.ramp(sea, 0.02, 0.08); }

    /** How little a place is shut in, 0 to 1. In the middle of an ocean nowhere counts as shut in. */
    private double outside(double x, double z, Spot spot) {
        double ocean = SeaFloor.ramp(spot.round.open, 0.6, 0.72);
        if (ocean == 1) return 1;
        if (spot.outX == x && spot.outZ == z) return spot.out;
        spot.lacks = false;
        double unenclosed = unenclosed(way(x, z, spot));
        // However open it looks from the points wide apart: all of them can lie in the water, and a wall run between them.
        if (unenclosed > 0) unenclosed = Math.min(unenclosed, unenclosed(close(x, z, spot)));
        spot.out = ocean + (1 - ocean) * unenclosed;
        spot.outX = spot.lacks || spot.nine == null ? Double.NaN : x;
        spot.outZ = z;
        return spot.out;
    }

    private Round round(double x, double z, Spot spot) {
        double fx = x / side, fz = z / side;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        Round[] nine = spot.nine;
        if (nine == null || spot.ix != ix || spot.iz != iz) {
            nine = new Round[9];
            boolean lasts = true;
            for (int k = 0; k < 9; k++) {
                int cx = ix + k % 3 - 1, cz = iz + k / 3 - 1;
                SeaFloor.Kept<Round> made = SeaFloor.kept(world, rounds, key(cx, cz), () -> round(cx, cz));
                nine[k] = made.value();
                lasts &= made.good() == null;
            }
            spot.nine = lasts ? nine : null;
            // What was said by the old ones: they may have lacked data that these have.
            spot.outX = Double.NaN;
            spot.ix = ix;
            spot.iz = iz;
        }
        double open = 0, shelf = 0, sea = 0, facing = 0, near = 0, high = 0, mud = 0;
        for (int k = 0; k < 9; k++) {
            double part = SeaFloor.part(fx - ix, k % 3 - 1) * SeaFloor.part(fz - iz, k / 3 - 1);
            open += part * nine[k].open;
            shelf += part * nine[k].shelf;
            sea += part * nine[k].sea;
            facing += part * nine[k].facing;
            near += part * nine[k].near;
            high += part * nine[k].high;
            mud += part * nine[k].mud;
        }
        return spot.round = new Round((float) open, (float) shelf, (float) sea, (float) facing, (float) near, (float) high, (float) mud);
    }

    /** How little a place is shut in, 0 to 1, by its {@link #way}: none of a harbour's water, and all of a bay's as wide open as the Gulf of Aqaba's head. */
    static double unenclosed(double way) { return SeaFloor.ramp(way, 0.2, 0.42); }

    /** The share of the ways over the water from a point that are free, 0 to 1, each by how far it goes: smooth, by the floor's points round it. */
    private double way(double x, double z, Spot spot) {
        // The points looked from lie half a step past the middles of their squares.
        double fx = (x / SeaFloor.STEP - 0.5) / APART, fz = (z / SeaFloor.STEP - 0.5) / APART;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        float[] nine = spot.ways;
        if (nine == null || spot.wayX != ix || spot.wayZ != iz) {
            nine = new float[9];
            boolean lasts = true;
            for (int k = 0; k < 9; k++) {
                int px = ix + k % 3 - 1, pz = iz + k / 3 - 1;
                int bx = Math.floorDiv(px, WAYS), bz = Math.floorDiv(pz, WAYS);
                SeaFloor.Kept<float[]> made = SeaFloor.kept(world, ways, key(bx, bz), () -> ways(bx, bz));
                nine[k] = made.value()[Math.floorMod(pz, WAYS) * WAYS + Math.floorMod(px, WAYS)];
                lasts &= made.good() == null;
            }
            spot.ways = lasts ? nine : null;
            spot.lacks |= !lasts;
            spot.wayX = ix;
            spot.wayZ = iz;
        }
        return mean(nine, fx - ix, fz - iz);
    }

    /**
     * The same from the floor's points right round a place, and not as far: the most its {@link #way} can be. The points of that are wide
     * apart. Those of a small basin all lay on land, and one out at sea past its wall spoke for it, so a marina had a reef.
     */
    private double close(double x, double z, Spot spot) {
        double fx = x / SeaFloor.STEP, fz = z / SeaFloor.STEP;
        int ix = Mth.floor(fx), iz = Mth.floor(fz);
        float[] nine = spot.closes;
        if (nine == null || spot.closeX != ix || spot.closeZ != iz) {
            nine = new float[9];
            boolean lasts = true;
            for (int k = 0; k < 9; k++) {
                int px = ix + k % 3 - 1, pz = iz + k / 3 - 1, cx = Math.floorDiv(px, SeaFloor.SIDE), cz = Math.floorDiv(pz, SeaFloor.SIDE);
                SeaFloor.Kept<Close> made = SeaFloor.kept(world, closes, key(cx, cz), () -> new Close(cx, cz));
                nine[k] = made.value().at(px, pz);
                lasts &= made.good() == null;
            }
            spot.closes = lasts ? nine : null;
            spot.lacks |= !lasts;
            spot.closeX = ix;
            spot.closeZ = iz;
        }
        return mean(nine, fx - ix, fz - iz);
    }

    /** What nine points say of a place among them: {@code tx} and {@code tz} from the edge of the middle one's square. */
    private static double mean(float[] nine, double tx, double tz) {
        double sum = 0, wet = 0;
        for (int k = 0; k < 9; k++) {
            // Points on land see nothing, and say nothing of the water beside them.
            if (nine[k] < 0) continue;
            double part = SeaFloor.part(tx, k % 3 - 1) * SeaFloor.part(tz, k / 3 - 1);
            sum += part * nine[k];
            wet += part;
        }
        // Where hardly any of it is water there is hardly a way to see, and less and less to none: else it ended at a line.
        return sum / Math.max(wet, 0.1);
    }

    /** The ways from a cell's points no farther than {@value #CLOSE}, each looked along when first asked for, and those with no land near by not at all. */
    private final class Close {
        private final Masks masks;
        private final boolean open;
        /** NaN until it is known. Two threads may both make one: they make the same. */
        private final float[] points = new float[SeaFloor.SIDE * SeaFloor.SIDE];

        Close(int cx, int cz) {
            Masks round = new Masks(cx - CLOSE_CELLS / 2, cz - CLOSE_CELLS / 2, CLOSE_CELLS);
            // All read now, so that what is lacking is known from the start.
            open = round.load();
            masks = open ? null : round;
            java.util.Arrays.fill(points, Float.NaN);
            if (!open) round.wide(cx, cz, points);
        }

        float at(int px, int pz) {
            if (open) return 1;
            int k = Math.floorMod(pz, SeaFloor.SIDE) * SeaFloor.SIDE + Math.floorMod(px, SeaFloor.SIDE);
            float known = points[k];
            return Float.isNaN(known) ? points[k] = way(masks, px, pz, CLOSE) : known;
        }
    }

    private float[] ways(int bx, int bz) {
        Masks masks = new Masks(Math.floorDiv(bx * WAYS * APART - FARTHEST - 1, SeaFloor.SIDE), Math.floorDiv(bz * WAYS * APART - FARTHEST - 1, SeaFloor.SIDE), WAYS_CELLS);
        float[] ways = new float[WAYS * WAYS];
        for (int k = 0; k < ways.length; k++) ways[k] = way(masks, (bx * WAYS + k % WAYS) * APART + APART / 2, (bz * WAYS + k / WAYS) * APART + APART / 2, FARTHEST);
        return ways;
    }

    private float way(Masks masks, int ox, int oz, int farthest) {
        if (!masks.water(ox, oz)) return -1;
        double most = Math.min(farthest, FREE / scale.metresPerBlock((ox + 0.5) * SeaFloor.STEP, (oz + 0.5) * SeaFloor.STEP) / SeaFloor.STEP), sum = 0;
        for (int ray = 0; ray < RAYS; ray++) {
            double dx = RAY_X[ray], dz = RAY_Z[ray];
            int k = 1;
            while (k <= most) {
                int x = Mth.floor(ox + 0.5 + k * dx), z = Mth.floor(oz + 0.5 + k * dz);
                if (!masks.water(x, z)) break;
                // Over a cell that is all water at once, to its last point on the way.
                if (masks.open(x, z)) k = Math.max(k, (int) Math.min(leaves(ox + 0.5, dx, x), leaves(oz + 0.5, dz, z)));
                k++;
            }
            sum += Math.min(1, (Math.min(k, Math.floor(most) + 1) - 0.5) / most);
        }
        return (float) (sum / RAYS);
    }

    /** How many steps of {@code d} from {@code from} stay within the cell that has point {@code at}, or hardly fewer. */
    private static double leaves(double from, double d, int at) {
        int cell = Math.floorDiv(at, SeaFloor.SIDE) * SeaFloor.SIDE;
        return Math.abs(d) < 1e-9 ? FARTHEST : ((d > 0 ? cell + SeaFloor.SIDE : cell) - from) / d - 1e-6;
    }

    /** The land cover's water at the floor's points in a square of cells, each asked for once. */
    private final class Masks {
        private final int west, north, wide;
        private final long[][] cells;
        private final boolean[] open;

        Masks(int west, int north, int wide) {
            this.wide = wide;
            cells = new long[wide * wide][];
            open = new boolean[cells.length];
            this.west = west;
            this.north = north;
        }

        private int cell(int i, int j) {
            int x = Math.floorDiv(i, SeaFloor.SIDE), z = Math.floorDiv(j, SeaFloor.SIDE), at = (z - north) * wide + x - west;
            if (cells[at] == null) {
                cells[at] = world.water(x, z, false);
                long all = -1;
                for (long row : cells[at]) all &= row;
                open[at] = all == -1;
            }
            return at;
        }

        /** Asks for every cell. Whether all are water throughout. */
        boolean load() {
            boolean all = true;
            for (int k = 0; k < cells.length; k++) all &= open((west + k % wide) * SeaFloor.SIDE, (north + k / wide) * SeaFloor.SIDE);
            return all;
        }

        /** Sets those of a cell's points to 1 that have no land within {@value #WIDE} points to any side. */
        void wide(int cx, int cz, float[] points) {
            // A bit for each point of land, in rows of this cell and {@value #WIDE} more to either side.
            int[] land = new int[SeaFloor.SIDE + 2 * WIDE];
            for (int row = 0; row < land.length; row++) {
                int j = cz * SeaFloor.SIDE - WIDE + row, bits = 0;
                for (int k = 0; k < land.length; k++) if (!water(cx * SeaFloor.SIDE - WIDE + k, j)) bits |= 1 << k;
                // Bit k of a row: land from k on to 2 * WIDE further.
                for (int by = 1; by <= WIDE; by *= 2) bits |= bits >>> by;
                land[row] = bits | bits >>> 1;
            }
            for (int k = 0; k < points.length; k++) {
                int near = 0;
                for (int row = 0; row <= 2 * WIDE; row++) near |= land[k / SeaFloor.SIDE + row];
                if ((near >>> k % SeaFloor.SIDE & 1) == 0) points[k] = 1;
            }
        }

        boolean water(int i, int j) {
            int k = Math.floorMod(j, SeaFloor.SIDE) * SeaFloor.SIDE + Math.floorMod(i, SeaFloor.SIDE);
            return (cells[cell(i, j)][k >> 6] >>> (k & 63) & 1) != 0;
        }

        /** Whether the cell of a point is water throughout. */
        boolean open(int i, int j) { return open[cell(i, j)]; }
    }

    /**
     * @param open  share of the sea round a place that is deep and open
     * @param shelf share that is at least as deep as a shelf's floor
     * @param sea   share that is sea
     */
    static double clear(double open, double shelf, double sea, double warmest) {
        // Far out on a shelf the land's mud does not reach. Not in a sea as hot as the Persian Gulf, though, where hardly any coral lives.
        double offshore = SeaFloor.ramp(shelf, 0.15, 0.4) * SeaFloor.ramp(sea, 0.9, 0.97) * (1 - SeaFloor.ramp(warmest, 31.5, 32.5));
        return Math.max(SeaFloor.ramp(open, 0.06, 0.2), offshore);
    }

    /**
     * How mild the year is for corals, 0 to 1. The coldest quarter is estimated from the mean and the warmest: 22 degrees off Key West and
     * 17 at Bermuda and Eilat, the coldest places with great reefs, as at Tampa Bay, whose water is not {@link #clear}.
     */
    static double mild(double mean, double warmest) {
        return SeaFloor.ramp(mean, 20.9, 21.5) * SeaFloor.ramp(2 * mean - warmest, 15.7, 16.9);
    }

    private static long key(int cx, int cz) { return it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL); }

    /** How many ways the round is cut in half, and which way each half looks. */
    private static final int HALVES = 16;
    private static final float[] EAST = new float[HALVES], SOUTH = new float[HALVES];
    static {
        for (int k = 0; k < HALVES; k++) {
            EAST[k] = Mth.cos(k * Mth.TWO_PI / HALVES);
            SOUTH[k] = Mth.sin(k * Mth.TWO_PI / HALVES);
        }
    }

    private Round round(int cx, int cz) {
        double x = (cx + 0.5) * side, z = (cz + 0.5) * side, reach = REACH / scale.metresPerBlock(x, z) / side;
        // At a scale where the round is within one square there is no telling, nor does anyone see a reef.
        int out = (int) Math.min(24, Math.ceil(reach));
        double open = 0, shelf = 0, sea = 0, all = 0, deep = 0, deepAll = 0, high = 0, by = NEAR / REACH * reach;
        double[] half = new double[HALVES], halfAll = new double[HALVES];
        int west = Math.floorDiv(cx - out, BLOCK), north = Math.floorDiv(cz - out, BLOCK), wide = Math.floorDiv(cx + out, BLOCK) - west + 1;
        short[][] near = new short[wide * (Math.floorDiv(cz + out, BLOCK) - north + 1)][];
        for (int k = 0; k < near.length; k++) {
            int bx = west + k % wide, bz = north + k / wide;
            near[k] = SeaFloor.kept(world, blocks, key(bx, bz), () -> block(bx, bz)).value();
        }
        for (int dz = -out; dz <= out; dz++) for (int dx = -out; dx <= out; dx++) {
            double weight = 1 - (dx * dx + dz * dz) / (reach * reach);
            if (weight <= 0) continue;
            int px = cx + dx - west * BLOCK, pz = cz + dz - north * BLOCK, square = near[pz / BLOCK * wide + px / BLOCK][pz % BLOCK * BLOCK + px % BLOCK];
            open += weight * (square & 15);
            shelf += weight * (square >> 4 & 15);
            double wet = weight * (square >> 8 & 15);
            sea += wet;
            high += weight * (square >> 12 & 15);
            double points = weight * POINTS * POINTS;
            all += points;
            for (int k = 0; k < HALVES; k++) {
                if (dx * EAST[k] + dz * SOUTH[k] < 1e-3) continue;
                half[k] += wet;
                halfAll[k] += points;
            }
            weight = 1 - (dx * dx + dz * dz) / (by * by);
            if (weight <= 0) continue;
            deep += weight * (square >> 4 & 15);
            deepAll += weight * POINTS * POINTS;
        }
        double facing = 0;
        for (int k = 0; k < HALVES; k++) if (halfAll[k] > 0) facing = Math.max(facing, half[k] / halfAll[k]);
        return new Round((float) (open / all), (float) (shelf / all), (float) (sea / all), (float) facing, (float) (deep / deepAll), (float) (high / all), (float) mud.at(x, z));
    }

    private short[] block(int bx, int bz) {
        short[] squares = new short[BLOCK * BLOCK];
        for (int k = 0; k < squares.length; k++) squares[k] = (short) square(bx * BLOCK + k % BLOCK, bz * BLOCK + k / BLOCK);
        return squares;
    }

    private int square(int cx, int cz) {
        int open = 0, shelf = 0, sea = 0, high = 0;
        for (int k = 0; k < POINTS * POINTS; k++) {
            double depth = -world.coarse((cx + (k % POINTS + 0.5) / POINTS) * side, (cz + (k / POINTS + 0.5) / POINTS) * side);
            if (depth > 0.5) sea++;
            if (depth >= SHELF) shelf++;
            if (depth >= OPEN) open++;
            if (depth <= -MOUNTAINS) high++;
        }
        return open | shelf << 4 | sea << 8 | high << 12;
    }
}
