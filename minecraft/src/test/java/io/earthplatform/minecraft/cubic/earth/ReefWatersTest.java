package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;
import org.junit.jupiter.api.Test;

/** Where the sea is good for reefs. */
class ReefWatersTest {
    /** A sea of depths in metres, down, whose blocks are ten metres. */
    private static ReefWaters waters(DoubleBinaryOperator depth, AtomicLong lacks, AtomicBoolean waits) { return waters(depth, depth, lacks, waits); }

    /** The same, whose land cover has water where {@code shore} is over 0: the bathymetry's pixels are too wide for a harbour. */
    private static ReefWaters waters(DoubleBinaryOperator depth, DoubleBinaryOperator shore, AtomicLong lacks, AtomicBoolean waits) {
        return waters(depth, shore, lacks, waits, 10, new AtomicLong());
    }

    private static ReefWaters waters(DoubleBinaryOperator depth, DoubleBinaryOperator shore, AtomicLong lacks, AtomicBoolean waits, double metres, AtomicLong reads) {
        return new ReefWaters(new SeaFloor.World() {
            @Override public double coarse(double x, double z) { return -depth.applyAsDouble(x, z); }
            @Override public double fine(double x, double z) { throw new AssertionError("only the bathymetry is asked"); }
            @Override public long[] water(int cx, int cz, boolean roads) {
                reads.incrementAndGet();
                long[] water = new long[4];
                for (int k = 0; k < 256; k++) if (shore.applyAsDouble((cx * 16 + k % 16 + 0.5) * 64, (cz * 16 + k / 16 + 0.5) * 64) > 0) water[k >> 6] |= 1L << (k & 63);
                return water;
            }
            @Override public double cap(int cx, int cz) { throw new AssertionError("no cap is asked"); }
            @Override public boolean deepSea(double x, double z, double half) { return false; }
            @Override public long lackMark() { return lacks.get(); }
            @Override public BooleanSupplier lackedSince(long mark) {
                if (lacks.get() == mark) return null;
                return () -> {
                    if (!waits.get()) return false;
                    lacks.incrementAndGet();
                    return true;
                };
            }
        }, (x, z) -> metres, metres);
    }

    private static double clear(DoubleBinaryOperator depth, double x, double z) {
        return waters(depth, new AtomicLong(), new AtomicBoolean()).clear(x, z, 27, new ReefWaters.Spot());
    }

    /**
     * A place's sea as the bathymetry has it, within {@link ReefWaters#REACH}, and its climate.
     *
     * @param open  share of it over thirty metres deep
     * @param shelf share over twenty
     * @param sea   share that is sea
     */
    private record Place(String name, double open, double shelf, double sea, double mean, double warmest) {
        double share() { return ReefWaters.mild(mean, warmest) * ReefWaters.clear(open, shelf, sea, warmest); }
    }

    private static final Place[] REEFS = {
            new Place("Great Barrier Reef, Arlington Reef", 0.245, 0.396, 0.999, 24.8, 27.0), new Place("Green Island", 0.045, 0.338, 0.978, 24.6, 26.9),
            new Place("Heron Island", 0.001, 0.563, 0.997, 22.8, 25.6), new Place("Belize, Carrie Bow Cay", 0.468, 0.513, 0.973, 26.4, 27.4),
            new Place("Eilat", 0.262, 0.266, 0.277, 23.9, 31.0), new Place("Hurghada", 0.198, 0.272, 0.526, 24.4, 30.0), new Place("Male", 0.523, 0.659, 0.902, 27.1, 27.7),
            new Place("Bora Bora", 0.816, 0.821, 0.855, 26.1, 26.9), new Place("Bermuda, north", 0.204, 0.255, 0.796, 21.6, 25.9), new Place("Bermuda, south", 0.642, 0.678, 0.803, 21.6, 25.9),
            new Place("Looe Key", 0.465, 0.490, 0.941, 25.0, 27.9), new Place("Molasses Reef", 0.497, 0.523, 0.939, 24.9, 27.8), new Place("Kaneohe", 0.332, 0.352, 0.477, 24.0, 25.5)};
    private static final Place[] NONE = {
            new Place("Tampa Bay", 0, 0, 0.534, 22.5, 27.5), new Place("Clearwater", 0.001, 0.001, 0.597, 22.4, 27.5), new Place("Florida Bay", 0, 0.001, 0.157, 24.6, 27.8),
            new Place("Florida Bay, west", 0, 0, 0.765, 24.6, 27.8), new Place("Biscayne Bay", 0.047, 0.054, 0.835, 24.6, 27.7), new Place("Biscayne Bay, south", 0.012, 0.017, 0.648, 24.6, 27.8),
            new Place("Chesapeake Bay", 0, 0.004, 0.948, 14.7, 24.4), new Place("Persian Gulf", 0.050, 0.842, 1, 26.5, 32.6), new Place("Abu Dhabi", 0, 0.003, 0.821, 27.4, 33.4),
            new Place("Dubai", 0, 0.006, 0.698, 27.5, 33.8), new Place("Amazon mouth", 0, 0, 0.993, 26.6, 27.4), new Place("Mumbai", 0, 0.060, 0.861, 26.6, 27.9)};

    @Test
    void reefsAreWhereTheyAreAndNotInTheBays() {
        for (Place place : REEFS) assertTrue(place.share() > 0.8, place.name + " has its reefs: " + place.share());
        for (Place place : NONE) assertEquals(0, place.share(), place.name + " has none");
    }

    /** The same of places within a harbour or a lagoon: how much of the sea round them is deep, and the share of the ways over the water from them that are free. */
    private record Inside(String name, double open, double way) {
        double share() { double ocean = SeaFloor.ramp(open, 0.6, 0.72); return ocean + (1 - ocean) * ReefWaters.unenclosed(way); }
    }

    @Test
    void harboursByTheDeepHaveNoneAndLagoonsInTheOceanKeepTheirs() {
        for (Inside place : new Inside[] {new Inside("Lake Worth Lagoon", 0.343, 0.11), new Inside("Schottegat", 0.474, 0.04), new Inside("Nassau Harbour", 0.287, 0.12),
                new Inside("Punta Cana's marina", 0.435, 0), new Inside("Havana's harbour", 0.340, 0.07), new Inside("San Juan's harbour", 0.340, 0.12), new Inside("Hamilton's harbour", 0.522, 0.08)})
            assertEquals(0, place.share(), place.name + " has none");
        assertTrue(new Inside("Kingston Harbour", 0.206, 0.26).share() < 0.25, "few in the widest of harbours");
        for (Inside place : new Inside[] {new Inside("Bora Bora's lagoon, east", 0.812, 0.18), new Inside("Bora Bora's lagoon, north", 0.811, 0.14), new Inside("Belize, Carrie Bow Cay", 0.461, 0.92),
                new Inside("Great Barrier Reef, Arlington Reef", 0.222, 1), new Inside("Biscayne's reef line", 0.242, 0.79), new Inside("Male", 0.514, 0.44), new Inside("Eilat", 0.253, 0.45),
                new Inside("Kaneohe", 0.342, 0.50), new Inside("Bermuda, north", 0.207, 0.96), new Inside("Turneffe's lagoon", 0.378, 0.45), new Inside("Off Willemstad", 0.543, 0.56)})
            assertEquals(1, place.share(), 1e-9, place.name + " keeps its reefs");
    }

    /** The coast of {@link #shelf}, moved to the deep's edge, with a harbour behind it, two miles wide and open to the sea by a narrow mouth. */
    private static double harbour(double x, double z) { return x > 0 || x > -400 && Math.abs(z) < (x < -130 ? 160 : 64) ? 1 : -1; }

    /**
     * What is on the sea's floor at real places, by the shares round them as measured in a world.
     *
     * @param way   share of the ways over the water that are free: {@link ReefWaters#unenclosed}
     * @param clean whether the floor is clean sand and seagrass, or mud
     * @param kelp  whether kelp grows there
     */
    private record Floor(String name, double way, double open, double shelf, double sea, double mean, double warmest, double rain, boolean clean, boolean kelp) {}

    private static final Floor[] FLOORS = {
            new Floor("New York, Upper Bay", 0.35, 0, 0.01, 0.25, 12.4, 23.4, 1186, false, false), new Floor("San Francisco Bay", 0.78, 0, 0.01, 0.52, 14.0, 17.2, 539, false, false),
            new Floor("Chesapeake at Baltimore", 0.26, 0, 0, 0.27, 13.5, 24.3, 1182, false, false), new Floor("Thames at Southend", 0.63, 0, 0, 0.37, 10.9, 16.6, 616, false, false),
            new Floor("Hamburg", 0.07, 0, 0, 0.13, 9.3, 17.0, 816, false, false), new Floor("Shanghai", 0.05, 0, 0, 0.01, 16.6, 26.8, 1408, false, false),
            new Floor("Yangtze mouth", 0.48, 0, 0, 0.53, 16.4, 26.4, 1266, false, false), new Floor("Mumbai", 0.68, 0, 0, 0.57, 26.6, 28.1, 2622, false, false),
            new Floor("Sydney, inner harbour", 0.12, 0.12, 0.14, 0.25, 18.0, 21.7, 1131, false, false), new Floor("Hong Kong", 0.18, 0, 0.01, 0.27, 23.2, 28.3, 2193, false, false),
            new Floor("Lisbon, Tagus", 0.45, 0, 0, 0.25, 16.6, 21.2, 679, false, false), new Floor("Boston", 0.13, 0, 0.05, 0.32, 10.3, 20.9, 1230, false, false),
            new Floor("Monterey", 0.50, 0.54, 0.57, 0.62, 12.9, 14.8, 518, true, true), new Floor("Cape Town", 0.68, 0.44, 0.51, 0.62, 16.3, 18.9, 910, true, true),
            new Floor("Kommetjie", 0.76, 0.54, 0.61, 0.67, 16.4, 18.6, 797, true, true), new Floor("Orkney", 0.51, 0.41, 0.44, 0.50, 8.8, 12.3, 1141, true, true),
            new Floor("Norway, Runde", 0.45, 0.01, 0.01, 0.02, 7.5, 12.6, 1642, true, true), new Floor("Mallorca", 0.41, 0.29, 0.33, 0.40, 18.3, 24.7, 424, true, false),
            new Floor("Bay of Palma", 0.72, 0.17, 0.23, 0.42, 18.3, 25.0, 482, true, false), new Floor("Florida Bay", 0.90, 0, 0, 0.14, 24.6, 27.8, 1192, true, false),
            new Floor("Shark Bay", 0.85, 0, 0, 0.64, 22.4, 26.8, 208, true, false), new Floor("Tampa Bay", 0.77, 0, 0, 0.58, 22.6, 27.5, 1383, true, false)};

    @Test
    void harboursAndRiverMouthsAreMudAndOpenCoastsHaveKelpOrSeagrass() {
        for (Floor at : FLOORS) {
            double clean = Math.max(ReefWaters.clean(at.shelf, at.sea), ReefWaters.banks(at.mean, at.rain)) * ReefWaters.unenclosed(at.way), kelp = clean * ReefWaters.kelp(at.open, at.sea, at.warmest);
            if (at.clean) assertTrue(clean > 0.8, at.name + " is clean: " + clean); else assertTrue(clean < 0.05, at.name + " is mud: " + clean);
            if (at.kelp) assertTrue(kelp > 0.8, at.name + " has kelp: " + kelp); else assertTrue(kelp < 0.01, at.name + " has no kelp: " + kelp);
        }
    }

    /** A harbour behind a cool, steep coast: kelp off it, mud in it, and no edge between them. */
    @Test
    void theFloorTurnsToMudGraduallyOnTheWayIntoAHarbour() {
        // Land from z 0 north but for a channel that widens to a basin; the sea falls away to the south.
        DoubleBinaryOperator sea = (x, z) -> z > 0 ? Math.min(400, 8 + z / 4) : Math.abs(x) < (z > -1500 ? 150 : 500) && z > -2500 ? 9 : -5;
        ReefWaters waters = waters(sea, sea, new AtomicLong(), new AtomicBoolean());
        ReefWaters.Spot spot = new ReefWaters.Spot();
        double last = waters.clean(0.5, 1200.5, () -> 0, spot);
        assertTrue(last * ReefWaters.kelp(spot, 15) > 0.95, "off the coast " + last);
        for (int z = 1200; z > -2300; z -= 4) {
            double now = waters.clean(0.5, z + 0.5, () -> 0, spot);
            assertTrue(Math.abs(now - last) < 0.05, "from " + last + " to " + now + " at " + z);
            last = now;
        }
        assertTrue(last < 0.02, "in the basin " + last);
    }

    @Test
    void aHarbourIsShutInAndTheWaterOffItsMouthIsNot() {
        ReefWaters waters = waters((x, z) -> x > -500 ? 400 : -5, ReefWatersTest::harbour, new AtomicLong(), new AtomicBoolean());
        ReefWaters.Spot spot = new ReefWaters.Spot();
        for (int z = -150; z <= 150; z += 50) for (int x = -390; x <= -270; x += 30)
            assertTrue(waters.clear(x, z, 27, spot) < 0.35, "in the harbour at " + x + ", " + z + ": " + waters.clear(x, z, 27, spot));
        double before = 1, steepest = 0;
        for (int x = 1200; x > -390; x -= 5) {
            double now = waters.clear(x, 0, 27, spot);
            steepest = Math.max(steepest, Math.abs(now - before));
            before = now;
        }
        assertTrue(steepest < 0.12, "and no line at which reefs end: " + steepest);
        assertEquals(1, waters.clear(900, 0, 27, spot), 0.02, "the coast outside has its reefs");
    }

    /** Basins of a few hundred blocks by the open sea, smaller than the points looked from are apart: wherever those lie, none is taken for the sea outside. */
    @Test
    void aSmallMarinaByTheOpenSeaHasNoReef() {
        DoubleBinaryOperator round = (x, z) -> x > 320 || Math.hypot(x - 32, z - 32) < 170 || x > 32 && Math.abs(z - 32) < 32 ? 1 : -1;
        // Behind a wall 60 blocks thick, and open to the sea by a gap of 30.
        DoubleBinaryOperator walled = (x, z) -> x > 220 || x > 0 && x < 160 && Math.abs(z) < 50 || x > 0 && Math.abs(z) < 15 ? 1 : -1;
        int inside = 0, outside = 0;
        double sum = 0;
        for (int phase = 0; phase < 64; phase++) {
            double dx = phase % 8 * 32, dz = phase / 8 * 32;
            for (boolean wall : new boolean[] {false, true}) {
                DoubleBinaryOperator shore = wall ? walled : round;
                ReefWaters waters = waters((x, z) -> x > 300 ? 400 : -5, (x, z) -> shore.applyAsDouble(x - dx, z - dz), new AtomicLong(), new AtomicBoolean(), 1, new AtomicLong());
                ReefWaters.Spot spot = new ReefWaters.Spot();
                for (double[] at : wall ? new double[][] {{20, 0}, {80, -40}, {80, 0}, {140, 30}} : new double[][] {{-1, 32}, {0, 32}, {32, 32}, {32, -100}, {-100, 60}, {120, 120}}) {
                    double clear = waters.clear(at[0] + dx, at[1] + dz, 27, spot);
                    sum += clear;
                    // By the gap one does see some of the sea.
                    assertTrue(clear < 0.45, (wall ? "in the walled basin at " : "in the round harbour at ") + at[0] + ", " + at[1] + ", moved by " + dx + ", " + dz + ": " + clear);
                    inside++;
                }
                for (int x = 400; x <= 1500; x += 100) {
                    assertEquals(1, waters.clear(x + dx, 700 + dz, 27, spot), 0.02, "the coast outside has its reefs, " + x);
                    outside++;
                }
            }
        }
        assertEquals(64 * 10, inside);
        assertTrue(sum / inside < 0.03, "hardly any on the whole: " + sum / inside);
        assertEquals(64 * 24, outside);
    }

    /** A round marina built out into the sea: the points wide apart all lie in the water, inside its wall or outside. */
    @Test
    void aWalledMarinaInTheSeaHasNoReefThoughNoPointFindsItsWall() {
        // Six metres of water off a coast at x = 32, and the deep from x = 900; the wall is 68 blocks thick, with a gap of 32 to the east.
        DoubleBinaryOperator shore = (x, z) -> {
            double out = Math.hypot(x - 224, z - 160);
            return out < 144 || x > 224 && Math.abs(z - 160) < 16 || out > 212 && x > 32 ? 1 : -1;
        };
        ReefWaters marina = waters((x, z) -> x > 900 ? 400 : -6, shore, new AtomicLong(), new AtomicBoolean(), 1, new AtomicLong());
        double there = marina.clear(272.5, 136.5, 27, new ReefWaters.Spot());
        assertTrue(there < 0.1, "in the marina: " + there);
        // The same wherever it lies to the points, and one a little wider and farther out with its gap to the north.
        for (int phase = 0; phase < 64; phase++) {
            double dx = phase % 8 * 32, dz = phase / 8 * 32;
            ReefWaters waters = waters((x, z) -> x > 900 ? 400 : -6, (x, z) -> {
                double out = Math.hypot(x - dx - 600, z - dz);
                return x > 32 && (out < 160 || out > 224 || z < dz && Math.abs(x - dx - 600) < 16) ? 1 : -1;
            }, new AtomicLong(), new AtomicBoolean(), 1, new AtomicLong());
            ReefWaters.Spot spot = new ReefWaters.Spot();
            for (double[] at : new double[][] {{0, 0}, {60, 60}, {-60, 60}, {0, 110}, {110, 0}, {-110, 0}}) {
                double clear = waters.clear(600 + dx + at[0], dz + at[1], 27, spot);
                assertTrue(clear < 0.3, "at " + at[0] + ", " + at[1] + ", moved by " + dx + ", " + dz + ": " + clear);
            }
            assertEquals(1, waters.clear(1500, 900, 27, spot), 0.02, "the open coast by it");
        }
    }

    /** Land, then a bay four metres deep behind a shelf, whose edge is at x = 0 with deep sea to the east. */
    private static double shelf(double x, double z) { return x < -6000 ? -5 : x < 0 ? 4 : 400; }

    @Test
    void aReefLineFollowsTheShelfsEdgeAndTheBayBehindHasNone() {
        assertEquals(1, clear(ReefWatersTest::shelf, -200, 0), "two kilometres from the deep");
        assertEquals(0, clear(ReefWatersTest::shelf, -2500, 0), "twenty-five from it");
        double before = 1, steepest = 0;
        for (int x = -200; x > -2500; x -= 5) {
            double now = clear(ReefWatersTest::shelf, x, 0);
            assertTrue(now <= before + 1e-9, "ever less towards the bay");
            steepest = Math.max(steepest, before - now);
            before = now;
        }
        assertTrue(steepest < 0.03, "and no line at which it ends: " + steepest);
    }

    @Test
    void theAnswerIsOneInWhateverOrderItIsAskedFor() {
        ReefWaters waters = waters(ReefWatersTest::shelf, new AtomicLong(), new AtomicBoolean());
        double[] there = new double[400], back = new double[400];
        ReefWaters.Spot spot = new ReefWaters.Spot();
        for (int k = 0; k < 400; k++) there[k] = waters.clear(-3000 + k * 9, k * 7, 27, spot);
        for (int k = 399; k >= 0; k--) back[k] = waters(ReefWatersTest::shelf, new AtomicLong(), new AtomicBoolean()).clear(-3000 + k * 9, k * 7, 27, new ReefWaters.Spot());
        org.junit.jupiter.api.Assertions.assertArrayEquals(back, there);
    }

    @Test
    void whatWasMadeAnewOnceItsDataCameIsKept() {
        AtomicLong lacks = new AtomicLong(), reads = new AtomicLong();
        AtomicBoolean refused = new AtomicBoolean(true);
        ReefWaters waters = waters((x, z) -> {
            if (refused.get()) lacks.incrementAndGet();
            return shelf(x, z);
        }, (x, z) -> {
            if (refused.get()) lacks.incrementAndGet();
            return shelf(x, z);
        }, lacks, refused, 10, reads);
        for (int k = 0; k < 20; k++) waters.clear(-700 - 40 * k, 300 * k, 27, new ReefWaters.Spot());
        refused.set(false);
        double[] first = new double[20];
        long before = reads.get();
        for (int k = 0; k < 20; k++) first[k] = waters.clear(-700 - 40 * k, 300 * k, 27, new ReefWaters.Spot());
        assertTrue(reads.get() > before, "made anew with the data");
        before = reads.get();
        for (int k = 0; k < 20; k++) assertEquals(first[k], waters.clear(-700 - 40 * k, 300 * k, 27, new ReefWaters.Spot()));
        assertEquals(before, reads.get(), "and not made once more at every asking");
    }

    @Test
    void anAnswerMadeWithoutItsDataIsMadeAgain() {
        AtomicLong lacks = new AtomicLong();
        AtomicBoolean refused = new AtomicBoolean(true);
        ReefWaters waters = waters((x, z) -> {
            if (!refused.get()) return shelf(x, z);
            lacks.incrementAndGet();
            return 0;
        }, lacks, refused);
        ReefWaters.Spot spot = new ReefWaters.Spot();
        assertEquals(0, waters.clear(-200, 0, 27, spot));
        long mark = lacks.get();
        assertEquals(0, waters.clear(-200, 0, 27, spot));
        assertTrue(lacks.get() > mark, "ground made from what is kept is known to lack it too");
        refused.set(false);
        assertEquals(1, waters.clear(-200, 0, 27, spot), "as if nothing had ever been refused");
    }
}
