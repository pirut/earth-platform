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
    private static ReefWaters waters(DoubleBinaryOperator depth, AtomicLong lacks, AtomicBoolean waits) {
        return new ReefWaters(new SeaFloor.World() {
            @Override public double coarse(double x, double z) { return -depth.applyAsDouble(x, z); }
            @Override public double fine(double x, double z) { throw new AssertionError("only the bathymetry is asked"); }
            @Override public long[] water(int cx, int cz, boolean roads) { throw new AssertionError("only the bathymetry is asked"); }
            @Override public double cap(int cx, int cz) { throw new AssertionError("only the bathymetry is asked"); }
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
        }, (x, z) -> 10, 10);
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
