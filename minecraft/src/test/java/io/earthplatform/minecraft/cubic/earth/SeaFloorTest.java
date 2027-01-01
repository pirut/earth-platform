package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.earth.EarthGenerator.CellProbe;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.WaterCell;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link SeaFloor} over seas drawn here: depths in metres, down, and land where a drawing says so. */
@Timeout(60)
class SeaFloorTest {
    @FunctionalInterface private interface Land { boolean at(double x, double z); }

    private static final Land NONE = (x, z) -> false;

    private static SeaFloor sea(DoubleBinaryOperator coarse, DoubleBinaryOperator fine, Land land, double cap) { return sea(coarse, fine, land, cap, new AtomicLong()); }

    private static SeaFloor sea(DoubleBinaryOperator coarse, DoubleBinaryOperator fine, Land land, double cap, AtomicLong lacks) { return sea(coarse, fine, land, cap, lacks, new AtomicBoolean()); }

    /** @param waits whether what was lacking is lacking still */
    private static SeaFloor sea(DoubleBinaryOperator coarse, DoubleBinaryOperator fine, Land land, double cap, AtomicLong lacks, AtomicBoolean waits) {
        return new SeaFloor(new SeaFloor.World() {
            @Override public double coarse(double x, double z) { return -coarse.applyAsDouble(x, z); }
            @Override public double fine(double x, double z) { return -fine.applyAsDouble(x, z); }
            @Override public long[] water(int cx, int cz, boolean roads) {
                long[] water = new long[4];
                for (int k = 0; k < 256; k++)
                    if (!land.at((cx * 16 + k % 16 + 0.5) * 64, (cz * 16 + k / 16 + 0.5) * 64)) water[k >> 6] |= 1L << (k & 63);
                return water;
            }
            @Override public double cap(int cx, int cz) { return cap; }
            @Override public boolean deepSea(double x, double z, double half) {
                for (double px = x - half; px <= x + half; px += 32) for (double pz = z - half; pz <= z + half; pz += 32) {
                    double depth = coarse.applyAsDouble(px, pz);
                    if (!SeaFloor.plain(depth, 0, 100) || fine.applyAsDouble(px, pz) != depth || land.at(px, pz)) return false;
                }
                return true;
            }
            @Override public long lackMark() { return lacks.get(); }
            @Override public BooleanSupplier lackedSince(long mark) {
                if (lacks.get() == mark) return null;
                return () -> {
                    if (!waits.get()) return false;
                    lacks.incrementAndGet();
                    return true;
                };
            }
        });
    }

    private static double depth(SeaFloor sea, double x, double z) {
        SeaFloor.Spot spot = new SeaFloor.Spot();
        sea.at(x, z, spot);
        return spot.depth;
    }

    /** The steepest the floor gets, in metres a block, along a line from west to east. */
    private static double steepest(SeaFloor sea, int from, int to, double z) {
        double most = 0;
        for (int x = from; x < to; x++) most = Math.max(most, Math.abs(depth(sea, x + 1, z) - depth(sea, x, z)));
        return most;
    }

    @Test
    void whereTheFinerTilesReadTheSeasSurfaceTheBathymetryCounts() {
        // Upper New York Bay: a smooth 13 m, under finer tiles that read 0 m up to a line and nothing, so the bathymetry, past it.
        SeaFloor sea = sea((x, z) -> 13, (x, z) -> x < 700 ? 0.3 : 13, NONE, 8);
        for (int x = -500; x < 2000; x += 7) assertEquals(13, depth(sea, x, 130), 0.01, "at " + x);
    }

    @Test
    void twoSourcesMeetInASlope() {
        // The finer tiles hold a true survey of 30 m that ends at a line; past it the coarse one has 18 m.
        SeaFloor sea = sea((x, z) -> 18, (x, z) -> x < 700 ? 30 : 18, NONE, 8);
        assertEquals(30, depth(sea, 300, 130), 0.5);
        assertEquals(18, depth(sea, 1100, 130), 0.01);
        assertTrue(steepest(sea, 200, 1200, 130) < 0.25, "12 m within a block before: " + steepest(sea, 200, 1200, 130));
        // Turned round, the same slope: it does not matter which of the two lies first.
        SeaFloor turned = sea((x, z) -> 18, (x, z) -> -x < 700 ? 30 : 18, NONE, 8);
        for (int x = 200; x < 1200; x += 13) assertEquals(depth(sea, x, 130), depth(turned, -x, 130), 1e-4);
    }

    @Test
    void theWidestFarColumnsReadTheSameFloor() {
        // A shore and a slope out to sea, as the two widest kinds of column ask for it.
        Land land = (x, z) -> x < 0;
        DoubleBinaryOperator bathymetry = (x, z) -> x < 0 ? -5 : 5 + x / 200;
        SeaFloor sea = sea(bathymetry, bathymetry, land, 8);
        for (int apart : new int[] {2, 4}) {
            int voxel = apart * SeaFloor.STEP;
            for (int z = -3000; z < 3000; z += voxel) for (int x = 0; x < 4000; x += voxel) {
                SeaFloor.Spot spot = new SeaFloor.Spot();
                sea.at(x + voxel / 2 + 0.5, z + voxel / 2 + 0.5, apart, spot);
                double near = depth(sea, x + voxel / 2 + 0.5, z + voxel / 2 + 0.5);
                assertEquals(near, spot.depth, 1, voxel + " wide at " + x + ", " + z);
            }
        }
    }

    @Test
    void onlyWideDeepSeaWithoutADoubtSkipsTheLattice() {
        SeaFloor.Spot spot = new SeaFloor.Spot();
        DoubleBinaryOperator sloping = (x, z) -> 80 + x / 200;
        SeaFloor deep = sea(sloping, sloping, NONE, 8);
        for (int x = 100; x < 8000; x += 517) {
            assertTrue(deep.deep(x, 100, spot));
            assertEquals(depth(deep, x, 100), spot.depth, 0.5, "near ground at " + x);
        }
        SeaFloor island = sea((x, z) -> x > 9000 && x < 10000 ? -4 : 80, (x, z) -> x > 9000 && x < 10000 ? -4 : 80, NONE, 8);
        assertTrue(island.deep(100, 100, spot));
        assertFalse(island.deep(8200, 100, spot), "an island in the square");
        assertTrue(island.deep(100, 100, spot), "the thread's last square is not the answer for another");
        assertFalse(sea((x, z) -> 80, (x, z) -> 80, (x, z) -> Math.hypot(x - 4300, z - 3000) < 60, 8).deep(100, 100, new SeaFloor.Spot()), "an islet past the square whose shore reaches into it");
        assertFalse(sea((x, z) -> 30, (x, z) -> x < 3000 ? 50 : 30, NONE, 8).deep(100, 100, new SeaFloor.Spot()), "a survey near ground takes");
        assertFalse(sea((x, z) -> 80, (x, z) -> x < 3000 ? 0.2 : 80, NONE, 8).deep(100, 100, new SeaFloor.Spot()), "the sea's surface in the finer tiles");
        assertFalse(sea((x, z) -> 9, (x, z) -> 9, NONE, 8).deep(100, 100, new SeaFloor.Spot()), "shallow");
    }

    @Test
    void hillsOnAFloorNobodySeesDoNotKeepASquareFromBeingReadStraight() {
        assertTrue(SeaFloor.plain(5200, 300, 150), "a seamount's flank five kilometres down");
        assertFalse(SeaFloor.plain(60, 30, 150), "the same in water one can see into");
        assertFalse(SeaFloor.plain(5, 0, 150), "shallow");
        // Out there both ways to read it are far out of sight, however rough it is.
        DoubleBinaryOperator hills = (x, z) -> 400 + 250 * Math.sin(x / 300) * Math.cos(z / 260);
        SeaFloor sea = sea(hills, hills, NONE, 8);
        SeaFloor.Spot spot = new SeaFloor.Spot();
        for (int x = 100; x < 8000; x += 119) {
            assertTrue(sea.deep(x, 700, spot));
            assertTrue(spot.depth > 100 && depth(sea, x, 700) > 100, "at " + x);
        }
    }

    @Test
    void wideShallowWaterHasNoWallWhereLandDropsOutOfACellsSight() {
        // Florida Bay and Lake Pontchartrain: water the bathymetry has at 0 m. The cell from x = 2048 on has no land in the five by
        // five cells round it, and the one before it does: one had the floor at 2 m and the other at 8.
        SeaFloor sea = sea((x, z) -> 0, (x, z) -> 0, (x, z) -> x < 0, 8);
        for (int z = -1500; z < 1500; z += 50) {
            assertEquals(depth(sea, 2047.99, z), depth(sea, 2048.01, z), 0.01, "at " + z);
            assertEquals(SeaFloor.UNKNOWN, depth(sea, 2300, z), 0.6, "far from land it is as deep as unknown water lies, not a shallow");
        }
        assertTrue(steepest(sea, 1500, 2600, 30) < 0.05, "" + steepest(sea, 1500, 2600, 30));
        for (int apart : new int[] {2, 4}) {
            SeaFloor.Spot before = new SeaFloor.Spot(), after = new SeaFloor.Spot();
            sea.at(2048 - 32 * apart + 0.5, 100, apart, before);
            sea.at(2048 + 32 * apart + 0.5, 100, apart, after);
            assertEquals(before.depth, after.depth, 0.3, apart + " points apart");
        }
    }

    @Test
    void aFloorIsAFunctionOfItsPlaceWhateverCellAsks() {
        // Shoals, holes in the bathymetry, islets and surveys strewn about: every border point is read by up to four cells.
        Random strewn = new Random(7);
        double[][] spots = new double[60][];
        for (int k = 0; k < spots.length; k++) spots[k] = new double[] {strewn.nextInt(14000) - 7000, strewn.nextInt(14000) - 7000, 100 + strewn.nextInt(1100), k % 20 == 0 ? 3 : k % 3};
        Land islets = (x, z) -> { for (double[] s : spots) if (s[3] == 3 && Math.hypot(x - s[0], z - s[1]) < s[2] / 4) return true; return false; };
        DoubleBinaryOperator coarse = (x, z) -> { double d = 12 + 6 * Math.sin(x / 2500) * Math.cos(z / 1900); for (double[] s : spots) if (s[3] < 2 && Math.hypot(x - s[0], z - s[1]) < s[2]) d = s[3] == 0 ? 0 : 60; return islets.at(x, z) ? -3 : d; };
        DoubleBinaryOperator fine = (x, z) -> { for (double[] s : spots) if (s[3] == 2 && Math.hypot(x - s[0], z - s[1]) < s[2]) return 25; return coarse.applyAsDouble(x, z); };
        SeaFloor sea = sea(coarse, fine, islets, 9);
        for (int border = -5120; border <= 5120; border += SeaFloor.CELL) for (int along = -5000; along < 5000; along += 37) {
            assertEquals(depth(sea, border - 1e-6, along), depth(sea, border + 1e-6, along), 1e-3, "west and east of " + border + ", " + along);
            assertEquals(depth(sea, along, border - 1e-6), depth(sea, along, border + 1e-6), 1e-3, "north and south of " + along + ", " + border);
        }
    }

    @Test
    void aReadingClearOfLandHasThreeVotes() {
        // The middle third of 1 1 1, 2 2 2, 50, 60, 70 is three twos.
        assertEquals(1 + 1.7 * 2, SeaFloor.believable(new float[] {60, 1, 50, 2, 70}, new int[] {1, 3, 1, 3, 1}, 5), 1e-6);
        assertEquals(SeaFloor.SHALLOW, SeaFloor.believable(new float[25], new int[25], 0));
    }

    @Test
    void waterTheBathymetryDoesNotKnowMeetsTheKnownInASlope() {
        // A bay whose upper half reads 0 m, as Sydney's, in hilly country and beside 12 m.
        Land land = (x, z) -> z < -1500 || z > 1500;
        SeaFloor sea = sea((x, z) -> x < 700 ? 0 : 12, (x, z) -> x < 700 ? 0 : 12, land, 20);
        double unknown = depth(sea, -900, 0);
        assertTrue(unknown >= 5 && unknown <= SeaFloor.UNKNOWN + 0.5, "unknown water: " + unknown);
        assertEquals(12, depth(sea, 1600, 0), 0.5);
        assertTrue(steepest(sea, -900, 1700, 0) < 0.15, "" + steepest(sea, -900, 1700, 0));
    }

    @Test
    void pitsAlongALandAreNotTheFloor() {
        // The NASA causeway: two metres of water, and pixels of 27 m beside the road.
        Land road = (x, z) -> Math.abs(z) < 64;
        DoubleBinaryOperator bathymetry = (x, z) -> Math.abs(z) < 64 ? -2 : Math.abs(z) < 200 && Math.floorMod((int) x, 700) < 200 ? 27 : 2;
        SeaFloor sea = sea(bathymetry, bathymetry, road, 3);
        for (int x = 0; x < 3000; x += 31) for (int z : new int[] {70, 130, 190, 260, 500})
            assertTrue(depth(sea, x, z) < 6, depth(sea, x, z) + " m at " + x + ", " + z);
    }

    @Test
    void aDredgedBasinAndAChannelStay() {
        // Long Beach: 15 m between quays, in country that would let water lie two metres deep.
        Land quays = (x, z) -> x < 0 || x > 2000 || z < 0 || z > 1500;
        SeaFloor basin = sea((x, z) -> quays.at(x, z) ? -3 : 15, (x, z) -> 0, quays, 2);
        assertEquals(15, depth(basin, 1000, 750), 0.5);
        SeaFloor channel = sea((x, z) -> Math.abs(z) < 250 ? 14 : 5, (x, z) -> 0, NONE, 8);
        assertTrue(depth(channel, 300, 0) > 8.5, "the channel: " + depth(channel, 300, 0));
        assertEquals(5, depth(channel, 300, 900), 0.2);
    }

    @Test
    void aBreakwaterStandsInWaterAsDeepAsRoundIt() {
        // Long Beach: a line of rocks the bathymetry holds as a band without a depth, where the land cover maps water.
        SeaFloor sea = sea((x, z) -> Math.abs(z) < 70 ? 0 : 14, (x, z) -> 0, NONE, 8);
        for (int z = -400; z <= 400; z += 16) assertTrue(depth(sea, 100, z) > 11, depth(sea, 100, z) + " m at " + z);
    }

    /** A coast with islands, a survey sheet, pits and water no one measured, so that every rule has its say. */
    private static SeaFloor busy() {
        Land land = (x, z) -> x < 300 * Math.sin(z / 900) || Math.hypot(x - 2500, z - 700) < 300;
        DoubleBinaryOperator coarse = (x, z) -> z > 2500 && x < 1500 ? 0 : Math.floorMod((int) (x + 3 * z), 1900) < 60 ? 90 : x / 150;
        return sea(coarse, (x, z) -> z < 900 ? coarse.applyAsDouble(x, z) * 1.3 : 0.4, land, 9);
    }

    private static double[] ask(SeaFloor sea, List<Integer> order, boolean threads) {
        double[] all = new double[order.size()];
        ThreadLocal<SeaFloor.Spot> spots = ThreadLocal.withInitial(SeaFloor.Spot::new);
        (threads ? order.parallelStream() : order.stream()).forEach(k -> {
            SeaFloor.Spot spot = spots.get();
            sea.at(-600 + k % 70 * 77, -800 + k / 70 * 83, spot);
            all[k] = spot.depth * 1000 + spot.shore;
        });
        return all;
    }

    @Test
    void theFloorIsTheSameInWhateverOrderItIsAskedFor() {
        List<Integer> order = new ArrayList<>(IntStream.range(0, 70 * 60).boxed().toList());
        double[] first = ask(busy(), order, false);
        Collections.reverse(order);
        assertArrayEquals(first, ask(busy(), order, false));
        for (int turn = 0; turn < 3; turn++) {
            Collections.shuffle(order, new Random(turn));
            SeaFloor sea = busy();
            assertArrayEquals(first, ask(sea, order, true));
            sea.shed();
            assertArrayEquals(first, ask(sea, order, true), "after its caches were dropped");
        }
    }

    @Test
    void theFloorHasNoStepAtTheBordersOfItsCells() {
        SeaFloor sea = busy();
        for (int z = -700; z < 4000; z += 331) for (int border = -1024; border <= 4096; border += 1024)
            assertEquals(depth(sea, border - 1e-6, z), depth(sea, border + 1e-6, z), 1e-3, border + ", " + z);
    }

    @Test
    void aFloorMadeWithoutItsDataIsMadeAgain() {
        AtomicLong lacks = new AtomicLong();
        boolean[] refused = {true};
        DoubleBinaryOperator bathymetry = (x, z) -> {
            if (refused[0]) lacks.incrementAndGet();
            return refused[0] ? 3 : 20;
        };
        SeaFloor sea = sea(bathymetry, bathymetry, NONE, 8, lacks);
        SeaFloor.Spot spot = new SeaFloor.Spot();
        sea.at(100, 100, spot);
        assertEquals(3, spot.depth, 0.2);
        refused[0] = false;
        sea.at(100, 100, spot);
        assertEquals(20, spot.depth, 0.01);
    }

    @Test
    void aWideRiverDeepensWithItsWayFromTheBank() {
        // The Rio Negro: from cells with land beside them to those without the cap jumped to forty blocks.
        CellProbe river = (cx, cz) -> new WaterCell(18, Math.abs(cz) <= 2 ? 256 : 40, 25, new long[4]);
        double before = 0, step = 0;
        for (int cz = -3; cz <= 0; cz++) {
            double cap = EarthGenerator.wideDepthCap(0, cz, river);
            if (cz > -3) {
                assertTrue(cap >= before - 1e-9, "deeper toward the middle");
                step = Math.max(step, cap - before);
            }
            before = cap;
        }
        assertTrue(step <= 10, "from one cell to the next: " + step);
        assertTrue(before < EarthGenerator.MAX_LAKE_DEPTH);
        assertEquals(EarthGenerator.MAX_LAKE_DEPTH, EarthGenerator.wideDepthCap(0, 0, (cx, cz) -> new WaterCell(18, 256, 0, new long[4])));
    }

    @Test
    void theShelfFallsAwayWithoutAStep() {
        for (double built : new double[] {0, 0.5, 1}) {
            double before = SeaFloor.shelf(0, built);
            for (double shore = 0.25; shore * (1 + 2 * built) < 70; shore += 0.25) {
                double now = SeaFloor.shelf(shore, built);
                assertTrue(now > before, "always deeper outward: " + before + " to " + now);
                if (shore * (1 + 2 * built) < 36) assertTrue(now - before < 0.35, "never by more than a gentle slope near the shore: " + before + " to " + now);
                before = now;
            }
        }
    }
}
