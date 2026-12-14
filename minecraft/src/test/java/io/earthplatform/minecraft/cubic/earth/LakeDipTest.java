package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LakeDipTest {
    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static EarthGenerator legacy(SyntheticWorld world) {
        EarthGenerator old = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(),
                world.tiles, world.cover, null, null);
        old.enableHydrologyV2();
        return old;
    }

    @Test
    void aSurveyDipInsideOpenWaterDoesNotDrainTheLake() throws Exception {
        // A seven-metre low patch in an otherwise flat lake. The old four-block cap left a three-block dip.
        try (SyntheticWorld world = new SyntheticWorld(
                (x, z) -> Math.max(Math.abs(x), Math.abs(z)) > 900 ? 106 :
                        Math.max(Math.abs(x), Math.abs(z)) < 35 ? 93 : 100,
                (x, z) -> Math.max(Math.abs(x), Math.abs(z)) > 900 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            world.generator.enableHydrologyV3();
            int[] out = new int[2];
            legacy(world).ground(world.homeX, world.homeZ, out);
            assertEquals(EarthGenerator.SEA + 97, out[1]);
            for (int dx = -120; dx <= 120; dx += 4) {
                for (int level = 0; level <= 2; level++) {
                    world.generator.farGround(level, world.homeX + dx, world.homeZ, out);
                    assertEquals(EarthGenerator.SEA + 100, out[1], "dx=" + dx + " level=" + level);
                    assertTrue(out[0] < out[1]);
                }
            }
        }
    }

    @Test
    void aLowBankCannotCutAcrossTheMiddleOfADrownedLake() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(
                (x, z) -> {
                    if (x > 168 && x < 300 && Math.abs(z) < 45) return 70;
                    if (Math.abs(x) < 120 && Math.abs(z) < 180) return 60;
                    if (Math.abs(x) < 160 && Math.abs(z) < 250) return 75;
                    if (Math.abs(x) < 220 && Math.abs(z) < 320) return 90;
                    return 100;
                },
                (x, z) -> Math.abs(x) < 220 && Math.abs(z) < 320 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            EarthGenerator old = legacy(world);
            world.generator.enableHydrologyV3();
            int[] before = new int[2], after = new int[2];
            // The survey reads a low shore to the east. At 96 blocks the old search
            // reached that shore across open water, leaving an isolated 16-block hole.
            world.ground(0, 0, after);
            int middle = after[1];
            assertEquals(EarthGenerator.SEA + 90, middle);
            old.ground(world.homeX + 96, world.homeZ, before);
            assertEquals(middle - 16, before[1]);
            for (int dx = 0; dx <= 152; dx += 4) {
                world.ground(dx, 0, after);
                assertEquals(middle, after[1], "dx=" + dx);
            }
            // The old shore step at the actual 20 m survey discontinuity remains.
            // Bound that step and ensure the correction does not create any new ones.
            int previous = middle;
            for (int dx = 156; dx <= 176; dx += 4) {
                old.ground(world.homeX + dx, world.homeZ, before);
                world.ground(dx, 0, after);
                assertEquals(before[1], after[1], "shore at dx=" + dx);
                assertTrue(Math.abs(after[1] - previous) <= 16);
                previous = after[1];
            }
            // The edge itself still follows the bank, and the dry side stays dry.
            for (int dx : new int[] {176, 240}) {
                old.ground(world.homeX + dx, world.homeZ, before);
                world.ground(dx, 0, after);
                assertEquals(before[1], after[1]);
            }
            assertEquals(EarthGenerator.DRY, after[1]);
        }
    }

    @Test
    void twoLowBanksKeepAWideCanyonAtChannelLevel() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(
                (x, z) -> Math.abs(x) < 100 ? 600 : 660,
                (x, z) -> Math.abs(x) < 100 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            world.generator.enableHydrologyV3();
            var dem = new GlobalElevation(world.generator.grid(), world.tiles, 15);
            int level = EarthGenerator.SEA + 860, cap = EarthGenerator.SEA + 664;
            for (int dx = -24; dx <= 24; dx += 4)
                for (int offered : new int[] {level, cap + 12})
                    assertEquals(cap, world.generator.supportedLakeLevel(dem, world.homeX + dx, world.homeZ, 1, offered, cap));
        }
    }
}
