package io.earthplatform.minecraft.cubic.earth;

import net.minecraft.util.Mth;
import javax.annotation.Nullable;

/**
 * How good the sea is for coral reefs, by place, in worlds pinned to {@code earth.seaFloor=v1}. Corals need warm winters and
 * clear water, and what keeps water clear is the open sea: reefs stand within a few miles of deep water, or far from land on a
 * wide shelf as the Great Barrier Reef does, while the floors of shallow bays and of shelves by the land, as Florida Bay, Tampa Bay and
 * the seas off the Amazon and Mumbai, are mud, sand and seagrass however warm. So this measures how much of the sea round a place is
 * deep, from the same coarse bathymetry the floor is made of, and smoothly, so that reefs thin out rather than end at a line.
 */
final class ReefWaters {
    /** How far round a place the sea counts, in metres on the ground: less the farther it is. */
    static final double REACH = 18_000;
    /** Depths, in metres, of the open sea and of a shelf's floor between reefs. */
    static final double OPEN = 30, SHELF = 20;
    /** Points each way in a square whose depths are read. */
    private static final int POINTS = 2;

    /** The shares of the round, 0 to 1, that are open sea, as deep as a shelf's floor, and sea at all. */
    private record Round(float open, float shelf, float sea) {}

    private final SeaFloor.World world;
    private final GroundScale scale;
    /** Blocks along a square's side: a power of two, about a mile on the ground. */
    private final int side;
    /** Of each square in a block of {@value #BLOCK} by {@value #BLOCK}, how many points are open sea, shelf and sea, four bits each. */
    private final EarthGenerator.HydroCache<SeaFloor.Kept<short[]>> blocks = new EarthGenerator.HydroCache<>(1 << 9);
    private static final int BLOCK = 8;
    private final EarthGenerator.HydroCache<SeaFloor.Kept<Round>> rounds = new EarthGenerator.HydroCache<>(1 << 11);

    /** Metres on the ground a block spans at a place. */
    @FunctionalInterface interface GroundScale { double metresPerBlock(double x, double z); }

    /** @param metresPerBlock metres a block spans at the equator, by which the squares are laid out */
    ReefWaters(SeaFloor.World world, GroundScale scale, double metresPerBlock) {
        this.world = world;
        this.scale = scale;
        side = Integer.highestOneBit((int) Mth.clamp(2000 / metresPerBlock, 16, 1 << 14));
    }

    void shed() {
        blocks.shed();
        rounds.shed();
    }

    /** One thread's last answer: columns are asked for in order. */
    static final class Spot {
        private int ix, iz;
        @Nullable private Round[] nine;
    }

    /** How clear the water is at a point, 0 to 1, by the sea round it. @param warmest mean of the warmest quarter, in degrees */
    double clear(double x, double z, double warmest, Spot spot) {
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
            spot.ix = ix;
            spot.iz = iz;
        }
        double open = 0, shelf = 0, sea = 0;
        for (int k = 0; k < 9; k++) {
            double part = SeaFloor.part(fx - ix, k % 3 - 1) * SeaFloor.part(fz - iz, k / 3 - 1);
            open += part * nine[k].open;
            shelf += part * nine[k].shelf;
            sea += part * nine[k].sea;
        }
        return clear(open, shelf, sea, warmest);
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

    private Round round(int cx, int cz) {
        double x = (cx + 0.5) * side, z = (cz + 0.5) * side, reach = REACH / scale.metresPerBlock(x, z) / side;
        // At a scale where the round is within one square there is no telling, nor does anyone see a reef.
        int out = (int) Math.min(24, Math.ceil(reach));
        double open = 0, shelf = 0, sea = 0, all = 0;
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
            sea += weight * (square >> 8 & 15);
            all += weight * POINTS * POINTS;
        }
        return new Round((float) (open / all), (float) (shelf / all), (float) (sea / all));
    }

    private short[] block(int bx, int bz) {
        short[] squares = new short[BLOCK * BLOCK];
        for (int k = 0; k < squares.length; k++) squares[k] = (short) square(bx * BLOCK + k % BLOCK, bz * BLOCK + k / BLOCK);
        return squares;
    }

    private int square(int cx, int cz) {
        int open = 0, shelf = 0, sea = 0;
        for (int k = 0; k < POINTS * POINTS; k++) {
            double depth = -world.coarse((cx + (k % POINTS + 0.5) / POINTS) * side, (cz + (k / POINTS + 0.5) / POINTS) * side);
            if (depth > 0.5) sea++;
            if (depth >= SHELF) shelf++;
            if (depth >= OPEN) open++;
        }
        return open | shelf << 4 | sea << 8;
    }
}
