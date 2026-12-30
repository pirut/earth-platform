package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link SlopeWater}: shadowed mountainsides the maps read as water are land, and everything else stays, over country drawn here. */
@Timeout(60)
class SlopeWaterTest {
    @FunctionalInterface private interface At { boolean at(int x, int z); }
    @FunctionalInterface private interface Metres { double at(int x, int z); }

    /** Country where all is as on a shadowed mountainside until a test draws something else. */
    private static final class Country implements SlopeWater.Site {
        At wet = WALL, sea = NOWHERE, shaded = EVERYWHERE, seen = NOWHERE, stream = NOWHERE;
        Metres metres = STEEP;

        @Override public boolean wet(int x, int z) { return wet.at(x, z); }
        @Override public boolean sea(int x, int z) { return sea.at(x, z); }
        @Override public double metres(int x, int z) { return metres.at(x, z); }
        @Override public boolean shaded(int x, int z) { return shaded.at(x, z); }
        @Override public boolean seenWet(int x, int z) { return seen.at(x, z); }
        @Override public boolean stream(int x, int z) { return stream.at(x, z); }

        SlopeWater cover() { return new SlopeWater(this, 0.1, 0); }
        SlopeWater record() { return new SlopeWater(this, 0.25, 0.1); }
    }

    private static final At NOWHERE = (x, z) -> false, EVERYWHERE = (x, z) -> true;
    /** Some 9 hectares with a ragged edge, off the cells' and the tiles' own lines. */
    private static final At WALL = (x, z) -> Math.hypot(x - 37, (z + 21) * 0.7) < 150 + 9 * Math.sin(x * 0.07) + 6 * Math.cos(z * 0.09);
    private static final Metres STEEP = (x, z) -> 2000 + 0.6 * z + 0.1 * x;

    private static List<int[]> columns(At wet, int half, int step) {
        List<int[]> at = new ArrayList<>();
        for (int z = -half; z < half; z += step) for (int x = -half; x < half; x += step) if (wet.at(x, z)) at.add(new int[] {x, z});
        assertFalse(at.isEmpty());
        return at;
    }

    /** The one answer every column of the water gets, each asked of a finder of its own now and then. */
    private static boolean land(SlopeWater finder, At wet, int half) {
        List<int[]> at = columns(wet, half, 7);
        boolean first = finder.mountainside(at.getFirst()[0], at.getFirst()[1], 1);
        for (int[] p : at) assertEquals(first, finder.mountainside(p[0], p[1], 1), "at " + p[0] + ", " + p[1]);
        return first;
    }

    @Test
    void aMountainsideInShadowIsLand() {
        Country country = new Country();
        assertTrue(land(country.cover(), country.wet, 300));
        assertTrue(land(country.record(), country.wet, 300));
    }

    @Test
    void aNewLakeOverAnOldGlacierStaysForItLiesUnderOpenSky() {
        // San Quintin, Patagonia: a lake 1,224 cells large on the ice's old heights, 2% of them level, climbing 28 m.
        Country country = new Country();
        country.metres = (x, z) -> 60 + 0.12 * z;
        assertTrue(land(country.cover(), country.wet, 300), "in shadow it would be a mountainside");
        country.shaded = NOWHERE;
        assertFalse(land(country.cover(), country.wet, 300));
    }

    @Test
    void waterThatWasSeenOrThatAStreamFollowsStays() {
        Country seen = new Country(), stream = new Country(), little = new Country();
        seen.seen = (x, z) -> z < -80;
        stream.stream = (x, z) -> Math.abs(x) < 32;
        little.seen = little.stream = (x, z) -> Math.hypot(x, z) < 24;
        for (Country country : List.of(seen, stream)) {
            assertFalse(land(country.cover(), country.wet, 300));
            assertFalse(land(country.record(), country.wet, 300));
        }
        assertTrue(land(little.cover(), little.wet, 300), "a few cells of either are not enough");
        assertTrue(land(little.record(), little.wet, 300));
    }

    @Test
    void levelOrLowWaterStays() {
        Country gentle = new Country(), low = new Country();
        gentle.metres = (x, z) -> 2000 + (z < -60 ? 0.03 : 0.6) * (z + 60);
        low.metres = (x, z) -> 2000 + 0.06 * z;
        assertFalse(land(gentle.cover(), gentle.wet, 300), "a fifth of it is level");
        assertFalse(land(low.cover(), low.wet, 300), "it climbs under 24 m");
    }

    @Test
    void aTarnUnderItsWallStays() {
        // The tarn is a twentieth of what the shadow joins to it, too little for the share of level ground to tell.
        Country country = new Country();
        country.wet = (x, z) -> Math.abs(x) < 240 && Math.abs(z) < 240;
        country.metres = (x, z) -> 2000 + 0.6 * Math.max(z, -240 + 60) - (Math.abs(x) < 44 || z > -180 ? 0 : 0.6 * (-180 - z));
        assertFalse(land(country.cover(), country.wet, 300));
        country.metres = STEEP;
        assertTrue(land(country.cover(), country.wet, 300));
    }

    @Test
    void aNarrowRiverOfTheRecordStays() {
        Country country = new Country();
        country.wet = (x, z) -> Math.abs(x - 40 * Math.sin(z / 90.0)) < 14 && Math.abs(z) < 280;
        assertFalse(land(country.record(), country.wet, 300));
    }

    @Test
    void waterJoinedToTheSeaOrTooLargeToFollowStays() {
        Country sea = new Country(), large = new Country(), far = new Country();
        sea.sea = (x, z) -> z < -170;
        large.wet = (x, z) -> Math.abs(x) < 620 && Math.abs(z) < 620;
        far.wet = (x, z) -> Math.abs(z) < 12 && Math.abs(x) < 4 * SlopeWater.REACH + 40;
        assertFalse(land(sea.cover(), sea.wet, 300));
        // From its middle, its edge and a corner alike.
        for (int[] at : new int[][] {{0, 0}, {-610, 10}, {610, 610}, {300, -500}}) assertFalse(large.cover().mountainside(at[0], at[1], 1));
        for (int x : new int[] {-4100, 0, 4100}) assertFalse(far.cover().mountainside(x, 0, 1));
    }

    @Test
    void aTipCutOffByTheCellsGoesWithItsMountainsideAndAPoolAloneStays() {
        Country country = new Country();
        At body = (x, z) -> x < 96 && x >= -104 && Math.abs(z) < 120, tip = (x, z) -> x >= 104 && x < 120 && z >= 0 && z < 16;
        At alone = (x, z) -> x >= 200 && x < 216 && z >= 0 && z < 16;
        country.wet = (x, z) -> body.at(x, z) || tip.at(x, z) || alone.at(x, z);
        for (boolean tipFirst : new boolean[] {true, false}) {
            SlopeWater finder = country.cover();
            if (!tipFirst) assertTrue(finder.mountainside(0, 0, 1));
            assertTrue(finder.mountainside(110, 8, 1));
            assertTrue(finder.mountainside(0, 0, 1));
            assertFalse(finder.mountainside(208, 8, 1));
        }
    }

    @Test
    void theAnswerIsTheBodysWhereverItLiesAndFromHoweverFarItIsAsked() {
        // Moved about, the cells and tiles cut it another way each time.
        for (int[] by : new int[][] {{0, 0}, {3, 5}, {-1, 7}, {61, -45}, {-100_003, 70_001}}) {
            Country country = new Country();
            country.wet = (x, z) -> WALL.at(x - by[0], z - by[1]);
            country.metres = (x, z) -> STEEP.at(x - by[0], z - by[1]);
            for (int size = 1; size <= 32; size *= 2) for (int[] at : new int[][] {{0, 0}, {100, -60}, {-60, 80}}) {
                int x = Math.floorDiv(at[0] + by[0], size) * size + size / 2, z = Math.floorDiv(at[1] + by[1], size) * size + size / 2;
                assertTrue(country.cover().mountainside(x, z, size), "moved " + by[0] + ", size " + size);
            }
        }
    }

    @Test
    void neitherOrderNorThreadsNorForgettingChangeAnAnswer() throws Exception {
        // Mountainsides, a lake under open sky and a tarn, a hundred blocks apart.
        Country country = new Country();
        country.wet = (x, z) -> Math.floorMod(x, 400) < 300 && Math.floorMod(z, 400) < 300;
        country.metres = (x, z) -> 2000 + (Math.floorDiv(x, 400) % 2 == 0 ? 0.6 : 0.01) * z;
        country.shaded = (x, z) -> Math.floorDiv(z, 400) != 0;
        List<int[]> at = columns(country.wet, 800, 13);
        SlopeWater one = country.cover();
        boolean[] want = new boolean[at.size()];
        int land = 0;
        for (int k = 0; k < want.length; k++) if (want[k] = one.mountainside(at.get(k)[0], at.get(k)[1], 1)) land++;
        assertTrue(land > want.length / 8 && land < want.length * 7 / 8, land + " of " + want.length);
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < want.length; k++) order.add(k);
        for (int round = 0; round < 6; round++) {
            Collections.shuffle(order, new Random(round));
            SlopeWater finder = country.cover();
            boolean[] got = new boolean[want.length];
            try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
                List<Future<?>> parts = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    int from = t;
                    parts.add(pool.submit(() -> {
                        for (int k = from; k < order.size(); k += 8) {
                            if (k % 500 == 3) finder.shed();
                            int[] p = at.get(order.get(k));
                            got[order.get(k)] = finder.mountainside(p[0], p[1], 1);
                        }
                    }));
                }
                for (Future<?> part : parts) part.get();
            }
            for (int k = 0; k < want.length; k++) assertEquals(want[k], got[k], "round " + round + " at " + at.get(k)[0] + ", " + at.get(k)[1]);
        }
    }
}
