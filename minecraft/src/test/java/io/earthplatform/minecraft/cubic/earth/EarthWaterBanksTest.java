package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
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
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        int side = 2 * HALF >> level;
        int[] all = new int[2 * side * side];
        IntStream.range(0, side * side).map(k -> backwards ? side * side - 1 - k : k).parallel().forEach(k -> {
            int[] out = new int[2];
            generator.farGround(level, (world.homeX - HALF >> level << level) + (k % side << level), (world.homeZ + south - HALF >> level << level) + (k / side << level), out);
            all[2 * k] = out[0];
            all[2 * k + 1] = out[1];
        });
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

    @Test
    void whoeverAsksFirstTheAnswerIsTheSame() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(HOLLOWS, RIVER)) {
            assertArrayEquals(window(world, 4, 0, false), window(world, 4, 0, true));
        }
    }
}
