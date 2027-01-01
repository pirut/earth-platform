package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.RoadMap;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Water does not stand in the air over the dry ground beside it in worlds with {@code earth.hydrology=v4}. */
@Timeout(120)
class EarthWaterBanksTest {
    private static final int DRY = EarthGenerator.DRY, SEA = EarthGenerator.SEA, HALF = 192;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /** A river 120 blocks wide from one side of the world to the other, so that it is no lake. */
    private static final IntBinaryOperator RIVER = (x, z) -> Math.abs(z) < 60 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
    /** Water at 30 m between banks at 33, with a hollow 8 m under the water in them, 100 blocks long every 400. */
    private static final DoubleBinaryOperator HOLLOWS = (x, z) -> Math.abs(z) < 62 ? 30 : Math.floorMod((int) Math.floor(x), 400) < 100 && Math.abs(z) < 190 ? 22 : 33;
    /** The same, but behind a levee 24 blocks wide. */
    private static final DoubleBinaryOperator LEVEE = (x, z) -> Math.abs(z) < 62 ? 30 : Math.abs(z) < 86 ? 34 : 20;

    /** Ground and water of the columns round the middle of the world, as cubes have them or as a far level does. */
    private static int[] window(SyntheticWorld world, int hydrology, int level, boolean backwards) { return window(world, hydrology, level, backwards, 0); }

    /** The same round a point so far south of the middle. */
    private static int[] window(SyntheticWorld world, int hydrology, int level, boolean backwards, int south) {
        return window(world, generator(world, null, hydrology), level, backwards, south);
    }

    private static EarthGenerator generator(SyntheticWorld world, RoadMap roads, int hydrology) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, null, null, roads);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        return generator;
    }

    private static int[] window(SyntheticWorld world, EarthGenerator generator, int level, boolean backwards, int south) { return window(world, generator, level, backwards, south, HALF); }

    private static int[] window(SyntheticWorld world, EarthGenerator generator, int level, boolean backwards, int south, int half) {
        int side = 2 * half >> level;
        int[] all = new int[2 * side * side];
        // Threads of its own, that end with it: each keeps what it read for its generator, and the shared ones would keep that of every window.
        try (ForkJoinPool threads = new ForkJoinPool(4)) {
            threads.submit(() -> IntStream.range(0, side * side).map(k -> backwards ? side * side - 1 - k : k).parallel().forEach(k -> {
                int[] out = new int[2];
                generator.farGround(level, (world.homeX - half >> level << level) + (k % side << level), (world.homeZ + south - half >> level << level) + (k / side << level), out);
                all[2 * k] = out[0];
                all[2 * k + 1] = out[1];
            })).join();
        }
        return all;
    }

    /** The most a water column stands over dry ground on one of its four sides. */
    private static int highestWall(int[] window) {
        int side = (int) Math.round(Math.sqrt(window.length / 2)), highest = 0;
        for (int j = 1; j < side - 1; j++) for (int i = 1; i < side - 1; i++) {
            int at = j * side + i;
            if (window[2 * at + 1] == DRY) continue;
            for (int n : new int[]{at - 1, at + 1, at - side, at + side}) if (window[2 * n + 1] == DRY) highest = Math.max(highest, window[2 * at + 1] - window[2 * n]);
        }
        return highest;
    }

    @Test
    void waterByAHollowInItsBankDoesNotStandInTheAir() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(HOLLOWS, RIVER)) {
            int[] now = window(world, 4, 0, false);
            assertEquals(7, highestWall(window(world, 3, 0, false)), "older worlds keep their wall");
            assertEquals(0, highestWall(now));
            int lowest = Integer.MAX_VALUE, wet = 0, level = 0;
            for (int k = 1; k < now.length; k += 2) if (now[k] != DRY) {
                wet++;
                lowest = Math.min(lowest, now[k]);
                if (now[k] == SEA + 30) level++;
            }
            assertEquals(SEA + 26, lowest, "a low bank's height over the hollow");
            assertTrue(level > wet * 9 / 10, "only by the hollow: " + level + " of " + wet + " columns stay");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5})
    void norDoesItFarAway(int level) throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(HOLLOWS, RIVER)) {
            assertEquals(0, highestWall(window(world, 4, level, false)), "far level " + level);
        }
    }

    @Test
    void aLeveeHoldsItsRiver() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(LEVEE, RIVER)) {
            int[] now = window(world, 4, 0, false);
            for (int k = 1; k < now.length; k += 2) if (now[k] != DRY) assertEquals(SEA + 30, now[k], "the land behind the levee does not drain the river");
            int side = 2 * HALF;
            assertEquals(SEA + 20, now[2 * (10 * side + HALF)], 2, "nor does that land rise");
            assertEquals(0, highestWall(now));
        }
    }

    /** A lake's one level is held by its shores, which rise to it as they did. */
    @Test
    void aLakeWithOneLevelKeepsIt() throws Exception {
        IntBinaryOperator lake = (x, z) -> Math.hypot(x, z) < 130 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator hollow = (x, z) -> Math.hypot(x, z) < 132 ? 30 : x > 0 && Math.abs(z) < 25 && x < 170 ? 22 : 33;
        try (SyntheticWorld world = new SyntheticWorld(hollow, lake)) {
            int[] now = window(world, 4, 0, false);
            for (int k = 1; k < now.length; k += 2) if (now[k] != DRY) assertEquals(SEA + 30, now[k]);
            assertEquals(0, highestWall(now));
        }
    }

    /** A reservoir newer than the survey is as high as its shores' middle: a hollow in them rises to it, as far as a lake's shore may. */
    @Test
    void aReservoirKeepsItsLevelByAHollow() throws Exception {
        IntBinaryOperator water = (x, z) -> Math.abs(z) < 1500 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        // From the old river, 300 blocks wide, the valley climbs in terraces to today's shores.
        DoubleBinaryOperator metres = (x, z) -> Math.abs(z) < 1500 ? 30 + 10 * Math.floor(Math.max(0, Math.abs(z) - 150) / 150) : x > 0 && x < 60 && Math.abs(z) < 1560 ? 113.4 : 122.4;
        try (SyntheticWorld world = new SyntheticWorld(metres, water)) {
            int[] before = window(world, 3, 0, false, 1500), now = window(world, 4, 0, false, 1500);
            for (int k = 1; k < now.length; k += 2) if (now[k] != DRY) assertEquals(before[k], now[k], "its water stays");
            assertTrue(highestWall(before) > 4, "older worlds keep their wall");
            assertEquals(0, highestWall(now));
        }
    }

    /** The water under a bridge is no water in the land cover, and its banks did not rise to it. */
    @Test
    void theBanksUnderABridgeRiseToItsWater() throws Exception {
        IntBinaryOperator river = (x, z) -> Math.abs(z) >= 25 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 20 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> Math.abs(z) < 27 ? 30 : 27.2, river)) {
            assertTrue(highestWall(window(world, 3, 0, false)) > 1, "older worlds keep their wall");
            int[] now = window(world, 4, 0, false);
            int side = 2 * HALF;
            assertTrue(now[2 * (HALF * side + HALF) + 1] != DRY, "water under the bridge");
            assertEquals(0, highestWall(now));
        }
    }

    /** Land by the sea, and by a river at its level, that slopes down to water the survey reads under the sea. */
    @Test
    void landDoesNotSlopeDownUnderTheSeaBesideIt() throws Exception {
        IntBinaryOperator estuary = (x, z) -> x > 120 ? WorldCoverSource.NO_DATA : RIVER.applyAsInt(x, z);
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x > 120 || Math.abs(z) < 62 ? -2.5 : 2.5, estuary)) {
            assertEquals(0, highestWall(window(world, 4, 0, false)));
        }
    }

    @Test
    void norDoesItBesideTheSeaUnderABridge() throws Exception {
        IntBinaryOperator quay = (x, z) -> x > 120 ? WorldCoverSource.NO_DATA : Math.abs(z) >= 25 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 20 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x > 120 || Math.abs(z) < 27 ? -2.5 : 2.5, quay)) {
            int[] now = window(world, 4, 0, false);
            assertEquals(SEA, now[2 * (HALF * 2 * HALF + HALF) + 1], "the sea under the bridge");
            assertEquals(0, highestWall(now));
        }
    }

    /** A river from north to south at 30 m, with a bridge over it from west to east, and its decks so many blocks wide. */
    private static RoadMap bridge(Path folder, SyntheticWorld world, int wide) throws Exception {
        List<Object[]> lanes = new ArrayList<>();
        for (int z = -wide / 2 + 10; z <= wide / 2 - 10; z += 20) lanes.add(EarthRoadlessTest.piece(world, "bridge", "motorway", -170, 170, z));
        lanes.add(EarthRoadlessTest.piece(world, "", "motorway", -1500, -170, 0));
        lanes.add(EarthRoadlessTest.piece(world, "", "motorway", 170, 1500, 0));
        return RoadFixture.map(folder, lanes.toArray(Object[][]::new));
    }

    /** What one column's shore found is not taken for another's that asked for the water under a bridge meanwhile. */
    @Test
    void besideABridgeByAShadowTooItDoesNotMatterWhoAsks(@TempDir Path folder) throws Exception {
        // East of the river a slope stands in shadow, mapped as water, right behind the bridge's landing, with a pool on the ledge above it.
        DoubleBinaryOperator gorge = (x, z) -> Math.abs(x) < 62 ? 30 : x < 0 ? 33 : x < 69 ? 28 : x < 81 ? 28 + 15 * (x - 69) / 12 : x < 113 ? 43 : 43 + 3 * (x - 113);
        IntBinaryOperator land = (x, z) -> Math.abs(z) < 37 && x > -60 && x < 69 ? WorldCoverSource.BUILT_UP : Math.abs(x) < 60 || x >= 69 && x < 173 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = new SyntheticWorld(gorge, land)) {
            RoadMap map = bridge(folder, world, 70);
            for (int level = 0; level <= 2; level++) {
                EarthGenerator one = generator(world, map, 4);
                int[] first = window(world, one, level, false, 0, 96);
                assertArrayEquals(first, window(world, one, level, false, 0, 96), "again, level " + level);
                assertArrayEquals(first, window(world, one, level, true, 0, 96), "backwards and warm, level " + level);
                assertArrayEquals(first, window(world, generator(world, map, 4), level, true, 0, 96), "backwards, level " + level);
            }
        }
    }

    /** The survey dips under a deck the land cover has for built-up land: that is no bank, and the river runs on level beside it. */
    @Test
    void aDeckOverADipIsNoBank() throws Exception {
        IntBinaryOperator deck = (x, z) -> Math.abs(z) < 60 && Math.abs(x) < 12 ? WorldCoverSource.BUILT_UP : RIVER.applyAsInt(x, z);
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> Math.abs(z) >= 62 ? 33 : Math.abs(x) < 12 && Math.abs(z) < 50 ? 22 : 30, deck)) {
            for (int level = 0; level <= 2; level++) {
                int[] before = window(world, 3, level, false), now = window(world, 4, level, false);
                if (level == 0) assertTrue(now[2 * (HALF * 2 * HALF + HALF) + 1] != DRY, "water under the deck");
                for (int k = 1; k < now.length; k += 2) assertEquals(before[k], now[k], "level " + level);
            }
        }
    }

    /** How many blocks more than before the water under decks differs from open water right beside it, at the worst place. */
    private static int worseAtDeck(SyntheticWorld world, EarthGenerator generator, int[] before, int[] now) {
        int side = 2 * HALF, worst = 0, pairs = 0;
        for (int j = 1; j < side - 1; j++) for (int i = 1; i < side - 1; i++) {
            int at = j * side + i;
            if (now[2 * at + 1] == DRY || coverAt(world, generator, at) == WorldCoverSource.WATER) continue;
            for (int n : new int[]{at - 1, at + 1, at - side, at + side}) {
                if (now[2 * n + 1] == DRY || before[2 * n + 1] == DRY || coverAt(world, generator, n) != WorldCoverSource.WATER) continue;
                pairs++;
                worst = Math.max(worst, Math.abs(now[2 * n + 1] - now[2 * at + 1]) - Math.abs(before[2 * n + 1] - before[2 * at + 1]));
            }
        }
        assertTrue(pairs > 50, "open water beside water under the bridge: " + pairs);
        return worst;
    }

    private static int coverAt(SyntheticWorld world, EarthGenerator generator, int at) {
        return generator.cover((double) (world.homeX - HALF + at % (2 * HALF)), (double) (world.homeZ - HALF + at / (2 * HALF)), 1);
    }

    /** By a hollow bank the open river comes down, and the water under a bridge does not: so neither does the river right beside that. */
    @Test
    void besideABridgeByAHollowTheRiverDoesNotComeDown(@TempDir Path folder) throws Exception {
        // A river from north to south with a hollow in its eastern bank, where the bridge lands.
        DoubleBinaryOperator hollow = (x, z) -> Math.abs(x) < 54 ? 30 : x > 0 && x < 190 && Math.abs(z) < 50 ? 12 : 33;
        for (boolean mapped : new boolean[]{false, true}) {
            // The map knows its bridges whatever the land cover has there; without it a deck is built-up land between water.
            int deck = mapped ? WorldCoverSource.GRASSLAND : WorldCoverSource.BUILT_UP;
            IntBinaryOperator land = (x, z) -> Math.abs(x) >= 60 ? WorldCoverSource.GRASSLAND : Math.abs(z) < 12 ? deck : WorldCoverSource.WATER;
            try (SyntheticWorld world = new SyntheticWorld(hollow, land)) {
                RoadMap map = mapped ? bridge(folder, world, 40) : null;
                EarthGenerator generator = generator(world, map, 4);
                int[] before = window(world, generator(world, map, 3), 0, false, 0), now = window(world, generator, 0, false, 0);
                assertEquals(0, worseAtDeck(world, generator, before, now), "mapped: " + mapped);
                int lowered = 0;
                for (int k = 1; k < now.length; k += 2) if (now[k] != DRY && now[k] < before[k]) lowered++;
                assertTrue(lowered > 0, "farther off the bank still holds the river");
            }
        }
    }

    /**
     * Land where a mapped bridge lets water through, but where none is found to clear it to, is ground like any other: the river
     * beside it comes down to its bank. At eight metres a block a stream that crosses a road aslant is so narrow that the search
     * from the deck steps over it.
     */
    @Test
    void besideADeckWithNoWaterUnderItTheRiverComesDown(@TempDir Path folder) throws Exception {
        EarthSettings near = EarthSettings.at(36.2, -75.8), coarse = new EarthSettings(near.latitude(), near.longitude(), 8 * near.metresPerBlock(), near.projection());
        int west = -800, north = -800;
        // Between two broad reaches the river runs through a narrow channel over low ground, with the bridge across it.
        DoubleBinaryOperator beside = (x, z) -> {
            double u = Math.floor(x) - west, v = Math.floor(z) - north;
            return Math.abs(u) > 70 ? Math.abs(v) < 60 ? -1 : 9 : Math.abs(v - 0.4 * Math.max(-50, Math.min(50, u))) / Math.hypot(1, 0.4) - 0.8;
        };
        IntBinaryOperator land = (x, z) -> beside.applyAsDouble(x, z) < 0 && x != west - 1 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator metres = (x, z) -> beside.applyAsDouble(x, z) >= 0 ? 12 : Math.floor(x) == west - 1 ? 20 : 30;
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, coarse, metres, land)) {
            MercatorGrid grid = new MercatorGrid(coarse.metresPerBlock());
            GeoPoint from = grid.geographic(world.homeX + west - 1, world.homeZ + north - 9), to = grid.geographic(world.homeX + west - 1, world.homeZ + north + 9);
            RoadMap map = RoadFixture.map(folder, new Object[] {"bridge", "motorway", from.latitude(), from.longitude(), to.latitude(), to.longitude()});
            int[] plain = around(world, generator(world, null, 4), west, north), now = around(world, generator(world, map, 4), west, north);
            assertEquals(0, highestWall(now));
        }
    }

    /** Ground and water of the 24 by 24 columns round a place so far east and south of the middle. */
    private static int[] around(SyntheticWorld world, EarthGenerator generator, int east, int south) {
        int[] all = new int[2 * 24 * 24], out = new int[2];
        for (int k = 0; k < 24 * 24; k++) {
            generator.ground(world.homeX + east + k % 24 - 12, world.homeZ + south + k / 24 - 12, out);
            all[2 * k] = out[0];
            all[2 * k + 1] = out[1];
        }
        return all;
    }

    /** The bank that rose to a river some blocks over the sea is not cut away again as a sea cliff. */
    @Test
    void aSeaCliffDoesNotCutTheBankThatRoseToTheWater() throws Exception {
        IntBinaryOperator coast = (x, z) -> x >= 14 ? WorldCoverSource.NO_DATA : Math.abs(x) < 12 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator ground = (x, z) -> x >= 14 ? -3 : Math.abs(x) < 13 ? 12 : x > 0 ? 11 : 16;
        try (SyntheticWorld world = new SyntheticWorld(ground, coast)) {
            EarthGenerator generator = generator(world, null, 4);
            int[] out = new int[2], beside = new int[2];
            int banks = 0;
            for (int z = -48; z < 48; z++) for (int x = 0; x < 24; x++) {
                generator.ground(world.homeX + x, world.homeZ + z, out);
                // The river's own water on a cliff's face goes with the ground under it, and is no bank.
                if (out[1] != DRY || generator.cover((double) (world.homeX + x), (double) (world.homeZ + z), 1) == WorldCoverSource.WATER) continue;
                for (int k = 0; k < 4; k++) {
                    generator.ground(world.homeX + x + (k < 2 ? 2 * k - 1 : 0), world.homeZ + z + (k < 2 ? 0 : 2 * k - 5), beside);
                    if (beside[1] == DRY || beside[1] <= SEA + 1) continue;
                    banks++;
                    assertTrue(out[0] >= beside[1], "the bank at " + x + ", " + z + ": " + out[0] + " under water at " + beside[1]);
                }
            }
            assertTrue(banks > 0, "a bank beside the river");
        }
    }

    /** How many columns of land under the sea's level rose to it, each of them right beside water at that level. */
    private static int raisedToTheSea(int[] before, int[] now) {
        int side = 2 * HALF, raised = 0;
        for (int j = 1; j < side - 1; j++) for (int i = 1; i < side - 1; i++) {
            int at = j * side + i;
            if (now[2 * at + 1] != DRY || before[2 * at] >= SEA || now[2 * at] != SEA) continue;
            boolean sea = false;
            for (int k = 0; k < 9; k++) sea |= now[2 * (at + k % 3 - 1 + side * (k / 3 - 1)) + 1] == SEA;
            assertTrue(sea, "raised to a sea that is not there at " + (i - HALF) + ", " + (j - HALF));
            raised++;
        }
        return raised;
    }

    /** A low causeway is land from end to end: the low ground beside it touches no sea there, and does not rise to one. */
    @Test
    void aLowCausewayIsNoSea() throws Exception {
        IntBinaryOperator fill = (x, z) -> Math.abs(x) > 80 ? WorldCoverSource.NO_DATA : Math.abs(z) >= 25 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 22 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        DoubleBinaryOperator ground = (x, z) -> Math.abs(x) > 80 ? -2.5 : Math.abs(z) < 24 && Math.abs(x) < 24 ? 2.7 : Math.abs(z) < 25 && Math.abs(x) >= 24 ? -2.5 : -12;
        try (SyntheticWorld world = new SyntheticWorld(ground, fill)) {
            int[] now = window(world, 4, 0, false);
            assertTrue(raisedToTheSea(window(world, 3, 0, false), now) > 0, "beside the real sea it rises");
            assertEquals(DRY, now[2 * (HALF * 2 * HALF + HALF) + 1], "the causeway");
        }
    }

    /** Ten decks side by side: no land cover within reach of the bank between them has water, and the bridge has. */
    @Test
    void theBanksUnderAWideBridgeRiseToo(@TempDir Path folder) throws Exception {
        IntBinaryOperator river = (x, z) -> Math.abs(x) >= 60 ? WorldCoverSource.GRASSLAND : Math.abs(z) < 100 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> Math.abs(x) < 62 ? 30 : 27.2, river)) {
            int[] now = window(world, generator(world, bridge(folder, world, 200), 4), 0, false, 0);
            assertEquals(SEA + 30, now[2 * (HALF * 2 * HALF + HALF) + 1], "water under the bridge");
            assertEquals(0, highestWall(now));
        }
    }

    /** Antarctica has no land cover: its ice under the sea's level is no sea. */
    @Test
    void unmappedIceIsNoSea() throws Exception {
        IntBinaryOperator edge = (x, z) -> x > 0 ? WorldCoverSource.NO_DATA : x < -40 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x > 6 * Math.sin(z / 10.0) ? 40 : -3.2, edge)) {
            assertTrue(raisedToTheSea(window(world, 3, 0, false), window(world, 4, 0, false)) > 0, "beside the real sea it rises");
        }
    }

    @Test
    void whoeverAsksFirstTheAnswerIsTheSame() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(HOLLOWS, RIVER)) {
            assertArrayEquals(window(world, 4, 0, false), window(world, 4, 0, true));
        }
    }
}
