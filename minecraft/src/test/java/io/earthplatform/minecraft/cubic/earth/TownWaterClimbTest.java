package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** {@link EarthGenerator#climbingSamples}: town river water whose level climbs, joined through town river water (#373). */
class TownWaterClimbTest {
    private static final int PER = 8, REACH = 4, SIDE = PER + 2 * REACH;

    private static boolean climbs(long[] bits, int i, int j) {
        int k = (j - REACH) * PER + i - REACH;
        return bits.length > 0 && (bits[k >> 6] >>> (k & 63) & 1) != 0;
    }

    private static boolean town(long[] bits, int i, int j) {
        int k = (j - REACH) * PER + i - REACH, half = (PER * PER + 63) / 64;
        return (bits[half + (k >> 6)] >>> (k & 63) & 1) != 0;
    }

    @Test
    void aLevelCanalDoesNotClimb() {
        boolean[] town = new boolean[SIDE * SIDE];
        float[] level = new float[SIDE * SIDE];
        for (int i = 0; i < SIDE; i++) { town[8 * SIDE + i] = true; level[8 * SIDE + i] = 1 + (i % 3) * 0.5f; }
        assertSame(EarthGenerator.NO_CLIMB, EarthGenerator.climbingSamples(town, level, SIDE, REACH, 6));
    }

    @Test
    void aLineUpAHillClimbsAlongItsSteepPart() {
        boolean[] town = new boolean[SIDE * SIDE];
        float[] level = new float[SIDE * SIDE];
        // Level along the west half, then up three metres a sample.
        for (int i = 0; i < SIDE; i++) { town[8 * SIDE + i] = true; level[8 * SIDE + i] = i < 8 ? 2 : 2 + 3 * (i - 7); }
        long[] bits = EarthGenerator.climbingSamples(town, level, SIDE, REACH, 6);
        assertTrue(town(bits, 9, 8));
        assertTrue(climbs(bits, 9, 8), "within reach of the climb");
        assertFalse(town(bits, 9, 9), "no water there");
    }

    @Test
    void separateWaterAtOtherLevelsDoesNotCount() {
        boolean[] town = new boolean[SIDE * SIDE];
        float[] level = new float[SIDE * SIDE];
        // Two parallel lines three samples apart, twenty metres apart in level, never joined.
        for (int i = 0; i < SIDE; i++) {
            town[6 * SIDE + i] = true; level[6 * SIDE + i] = 1;
            town[9 * SIDE + i] = true; level[9 * SIDE + i] = 21;
        }
        assertSame(EarthGenerator.NO_CLIMB, EarthGenerator.climbingSamples(town, level, SIDE, REACH, 6));
    }

    @Test
    void joinedWaterOnlyCountsWithinReach() {
        boolean[] town = new boolean[SIDE * SIDE];
        float[] level = new float[SIDE * SIDE];
        // A level line whose water climbs only far past the reach of the sample at its west end.
        for (int i = 0; i < SIDE; i++) { town[8 * SIDE + i] = true; level[8 * SIDE + i] = i < 14 ? 2 : 30; }
        long[] bits = EarthGenerator.climbingSamples(town, level, SIDE, REACH, 6);
        assertFalse(climbs(bits, REACH, 8), "the climb lies ten samples away");
        assertTrue(climbs(bits, REACH + PER - 1, 8), "the climb lies within reach");
    }
}
