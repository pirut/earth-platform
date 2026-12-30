package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import javax.annotation.Nullable;

/**
 * Whether a lake lies under ice in relief v3, one answer for each lake.
 *
 * <p>The world shows one season, so a lake is frozen only if it is for most of the year. How cold the year is does not
 * tell that alone: the lakes above Zermatt lie at a mean of -2 °C and are open from June, as their summers reach 7 °C.
 * So a summer decides, and one after a harder winter must be warmer, for it has thicker ice to melt first.
 *
 * <p>The climate runs on across a lake, so where it is near the line the columns of one lake would not agree. There the
 * water is followed from shore to shore over a lattice fixed in the world, and the mean climate over all of it, carried to
 * the water's own level, answers for every column. Nothing about the asker but that level can reach the answer.
 *
 * <p>Safe from any thread; two that ask about the same water at once may both follow it, to the same answer.
 */
final class LakeIce {
    /** Whether the map has water in the middle of a cell so many blocks wide, given a block in the middle. */
    @FunctionalInterface interface Water { boolean at(int x, int z, int cell); }

    /** The mean of the year and of the warmest quarter at a block, brought to sea level, or null where there is none. */
    @FunctionalInterface interface Climate { @Nullable double[] at(int x, int z); }

    /** Yearly mean over which no lake is frozen, as in relief v2. */
    static final double COLD_YEAR = -2;
    /** The warmest quarter's mean that opens a lake, and how much more each degree of a year's mean below zero asks for. */
    static final double SUMMER = 4, HARDER_WINTER = 0.12;
    /** Degrees from the line within which a column does not answer for its lake: the climate over one spans half as much. */
    static final double NEAR = 1;
    /** Blocks across the cells water is followed in: fine ones, and wide ones for water of more than {@link #MOST} of those. */
    static final int FINE = 32, WIDE = 256;
    /** Cells followed before water counts as too large: 16 square kilometres of the fine ones and 1,000 of the wide. */
    static final int MOST = 1 << 14;
    /** Blocks across the squares whose middle's climate stands for water too large, or too small to be in any cell. */
    static final int REGION = 1 << 14;
    /** The most cells of one water whose climate is read. */
    private static final int READ = 64;
    private static final double[] TOO_LARGE = {}, NO_CLIMATE = {};

    private final Water water;
    private final Climate climate;
    private final HydroCache<double[]> fine = new HydroCache<>(1 << 16), wide = new HydroCache<>(1 << 15), regions = new HydroCache<>(1 << 8);

    LakeIce(Water water, Climate climate) {
        this.water = water;
        this.climate = climate;
    }

    void shed() {
        fine.shed();
        wide.shed();
        regions.shed();
    }

    /** Degrees by which a climate at the water's surface is too warm for ice that stays most of the year; under 0 it is frozen. */
    static double margin(double year, double warmest) {
        return Math.max(year - COLD_YEAR, warmest - SUMMER + HARDER_WINTER * Math.min(0, year));
    }

    /** {@link #margin} of the whole water at a column whose surface lies {@code metres} above the sea, or NaN without a climate. */
    double margin(int x, int z, double metres) {
        double[] at = body(x, z, FINE, 1, fine);
        if (at == TOO_LARGE) at = body(x, z, WIDE, 2, wide);
        if (at == null || at == TOO_LARGE) at = region(x, z);
        if (at == NO_CLIMATE) return Double.NaN;
        double lapse = ClimateSource.LAPSE_RATE * Math.max(0, metres);
        return margin(at[0] - lapse, at[1] - lapse);
    }

    private double[] region(int x, int z) {
        int rx = Math.floorDiv(x, REGION), rz = Math.floorDiv(z, REGION);
        double[] known = regions.get(key(rx, rz));
        if (known != null) return known;
        double[] read = climate.at(middle(rx, REGION), middle(rz, REGION));
        if (read == null) read = NO_CLIMATE;
        regions.put(key(rx, rz), read);
        return read;
    }

    /** The mean climate over the water of the wet cell nearest a column, or null if none lies within so many cells. */
    @Nullable private double[] body(int x, int z, int cell, int reach, HydroCache<double[]> known) {
        int cx = Math.floorDiv(x, cell), cz = Math.floorDiv(z, cell), side = 2 * reach + 1;
        boolean[] tried = new boolean[side * side];
        while (true) {
            // Of two as near, the first in reading order, so the column decides and nothing else.
            int best = -1;
            long nearest = Long.MAX_VALUE;
            for (int k = 0; k < tried.length; k++) {
                if (tried[k]) continue;
                long dx = middle(cx + k % side - reach, cell) - x, dz = middle(cz + k / side - reach, cell) - z;
                if (dx * dx + dz * dz < nearest) { nearest = dx * dx + dz * dz; best = k; }
            }
            if (best < 0) return null;
            tried[best] = true;
            int nx = cx + best % side - reach, nz = cz + best / side - reach;
            double[] found = known.get(key(nx, nz));
            if (found != null) return found;
            if (wet(nx, nz, cell)) return follow(nx, nz, cell, known);
        }
    }

    private double[] follow(int cx, int cz, int cell, HydroCache<double[]> known) {
        LongArrayList cells = new LongArrayList();
        LongOpenHashSet seen = new LongOpenHashSet();
        cells.add(key(cx, cz));
        seen.add(key(cx, cz));
        double[] mean = null;
        for (int head = 0; head < cells.size() && mean == null; head++) {
            int x = (int) (cells.getLong(head) >> 32), z = (int) cells.getLong(head);
            for (int d = 0; d < 4; d++) {
                int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
                if (seen.add(key(nx, nz)) && wet(nx, nz, cell)) cells.add(key(nx, nz));
            }
            // All of it is joined, so each cell seen so far is part of water too large, wherever it is entered.
            if (cells.size() > MOST) mean = TOO_LARGE;
        }
        if (mean == null) {
            // In the order of their places, not that they were met in, so every way in reads the same ones.
            long[] sorted = cells.toLongArray();
            java.util.Arrays.sort(sorted);
            int read = Math.min(READ, sorted.length), found = 0;
            double year = 0, warmest = 0;
            for (int k = 0; k < read; k++) {
                long at = sorted[(int) ((long) k * sorted.length / read)];
                double[] here = climate.at(middle((int) (at >> 32), cell), middle((int) at, cell));
                if (here == null) continue;
                found++;
                year += here[0];
                warmest += here[1];
            }
            mean = found == 0 ? NO_CLIMATE : new double[] {year / found, warmest / found};
        }
        for (int k = 0; k < cells.size(); k++) known.put(cells.getLong(k), mean);
        return mean;
    }

    private boolean wet(int cx, int cz, int cell) { return water.at(middle(cx, cell), middle(cz, cell), cell); }

    private static int middle(int cell, int size) { return cell * size + size / 2; }

    private static long key(int cx, int cz) { return (long) cx << 32 | cz & 0xFFFFFFFFL; }
}
