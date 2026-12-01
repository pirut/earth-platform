package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Water stands where its own ground holds it: not at the sea's level under a shore 400 m below
 * the sea (#330), and not sunk to the level of other water beside it (#329, #347).
 */
class EarthWaterSupportTest {
    @BeforeAll
    static void bootRegistries() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    @Test
    void drownedLevelBelowTheSeaKeepsItsOwnHeight() {
        // The Dead Sea's shore: four samples of drowned water 412 m under the sea's level.
        boolean[] under = new boolean[1];
        float nan = Float.NaN;
        double level = EarthGenerator.drownedAround(new float[] {-412f, -412f, -412f, -412f}, new float[] {nan, nan, nan, nan}, under);
        assertEquals(-412.0, level, 1e-6, "a drowned level under the sea's is returned as it is, not as the sea's");
        assertTrue(under[0], "ground with drowned water all round it lies under the water");

        // Its beach: drowned water on one side only is a shore that may rise to the level, never a column under it.
        level = EarthGenerator.drownedAround(new float[] {-412f, nan, nan, nan}, new float[] {nan, -415f, -414f, -413f}, under);
        assertEquals(-412.0, level, 1e-6);
        assertFalse(under[0], "ground beside drowned water with lower dry land round it is its shore");

        // Between drowned water and land above the level, the column is under the water.
        level = EarthGenerator.drownedAround(new float[] {-412f, -412f, nan, nan}, new float[] {nan, nan, -400f, -399f}, under);
        assertEquals(-412.0, level, 1e-6);
        assertTrue(under[0]);
    }

    @Test
    void drownedLevelAboveTheSeaIsUnchanged() {
        boolean[] under = new boolean[1];
        float nan = Float.NaN;
        assertEquals(175.0, EarthGenerator.drownedAround(new float[] {175f, 170f, 175f, 175f}, new float[] {nan, nan, nan, nan}, under), 1e-6);
        assertTrue(under[0]);
        assertEquals(175.0, EarthGenerator.drownedAround(new float[] {175f, nan, nan, nan}, new float[] {nan, 120f, 130f, 180f}, under), 1e-6);
        assertFalse(under[0]);
        assertTrue(Double.isNaN(EarthGenerator.drownedAround(new float[] {nan, nan, nan, nan}, new float[] {10f, 10f, 10f, 10f}, under)));
        assertFalse(under[0]);
    }

    @Test
    void aLevelMoreThanADropUnderTheGroundIsOtherWater() {
        assertTrue(EarthGenerator.otherWater(63, 88), "the sea's level under a lake 25 blocks up is not the lake's");
        assertFalse(EarthGenerator.otherWater(84, 88), "a reach a few blocks under the banks is the water's own");
        assertFalse(EarthGenerator.otherWater(80, 88), "a drop under the ground still joins a reach");
    }

    @Test
    void waterOverAHumpInALagoonKeepsTheLagoonsLevel() {
        int none = Integer.MAX_VALUE;
        // A cay's slope carried out under a lagoon: the survey reads 10 blocks over the lagoon's level here, but
        // water 64 blocks off lies on ground that holds that level, so this is the lagoon's own water.
        assertTrue(EarthGenerator.otherWater(63, 72), "the hump alone reads as other water");
        assertTrue(EarthGenerator.heldNearby(63, new int[] {none, 75, 73, none, 69, none, none, 74}),
                "water on ground within a drop of the level holds it");
        // A lake in a bowl 25 blocks over a bay: no water near it lies anywhere near the bay's level.
        assertFalse(EarthGenerator.heldNearby(63, new int[] {none, 88, 87, none, 90, none, none, 86}),
                "water all on ground far over the level does not");
        assertFalse(EarthGenerator.heldNearby(63, new int[] {none, none, none, none}), "nor does dry land");
    }

    @Test
    void smallLakeBesideABayKeepsToItsOwnGround() throws Exception {
        // A pond 25 m up, too small for a surveyed reach of its own, a few hundred blocks from a bay at the sea's
        // level whose cell's reach is the only one round it. It sank to the bay's level in a pit 25 blocks deep.
        try (SyntheticWorld world = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 900) return -10.0;
                    if (dx >= 300) return 0.2;
                    if (Math.abs(dx) < 30 && Math.abs(dz) < 30) return 25.0;
                    return 26.0;
                },
                (dx, dz) -> {
                    if (dx >= 900) return WorldCoverSource.NO_DATA;
                    if (dx >= 300) return WorldCoverSource.WATER;
                    if (Math.abs(dx) < 30 && Math.abs(dz) < 30) return WorldCoverSource.WATER;
                    return WorldCoverSource.GRASSLAND;
                })) {
            int[] out = new int[2];
            for (int[] at : new int[][] {{0, 0}, {15, -15}, {-20, 10}}) {
                world.ground(at[0], at[1], out);
                assertTrue(out[1] != EarthGenerator.DRY, "the pond is water at " + at[0] + "," + at[1]);
                assertTrue(out[1] >= EarthGenerator.SEA + 20 && out[1] <= EarthGenerator.SEA + 26,
                        "the pond lies with its own ground, not at the bay's level: waterY=" + out[1] + " at " + at[0] + "," + at[1]);
            }
            int[] bank = new int[2];
            world.ground(0, 0, out);
            world.ground(60, 0, bank);
            assertEquals(EarthGenerator.DRY, bank[1], "the ground beside the pond is dry");
            assertTrue(bank[0] - out[1] <= 6, "the pond's banks stand a few blocks over it, not a pit's walls: bank " + bank[0] + " water " + out[1]);
            world.ground(600, 0, out);
            assertEquals(EarthGenerator.SEA, out[1], "the bay is still the sea");
        }
    }
}
