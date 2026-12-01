package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Water stands where its own ground holds it: not at the sea's level under a shore 400 m below
 * the sea (#330).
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
}
