package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ShoreRulesTest {
    @Test void shorelineSearchBoundsErrorAndIgnoresOpenWater() {
        for (double shore = 0.25; shore < 36; shore += 0.25) {
            double bank = shore;
            double measured = ShoreRules.edgeDistance(0, 36, d -> d < bank);
            assertTrue(Math.abs(measured - shore) <= 36.0 / 32, "edge " + shore);
        }
        assertEquals(Double.POSITIVE_INFINITY, ShoreRules.edgeDistance(5, 14, d -> true));
        assertEquals(5, ShoreRules.edgeDistance(5, 14, d -> false));
    }

    @Test void narrowChannelsHaveShallowMarginsAndGradualDepth() {
        for (double noise : new double[]{-1, 0, 1}) {
            assertEquals(1, ShoreRules.lakeDepth(0, noise, 40, 40));
            assertTrue(ShoreRules.lakeDepth(5, noise, 40, 40) <= 2);
            int last = 1;
            for (int distance = 0; distance <= 300; distance++) {
                int depth = ShoreRules.lakeDepth(distance, noise, 40, 40);
                assertTrue(depth >= last && depth <= last + 1, "continuous shelving at " + distance);
                last = depth;
            }
            assertTrue(last >= 38 && last <= 40, "deep shelf keeps bounded bed texture");
        }
    }

    @Test void flatWetlandsAndSmallPondsKeepTheirDepthCaps() {
        for (int distance = 0; distance <= 1000; distance++) {
            for (double noise : new double[]{-1, 0, 1}) {
                int depth = ShoreRules.lakeDepth(distance, noise, 2, 40);
                assertTrue(depth >= 1 && depth <= 2);
            }
        }
    }

    @Test void reefsRequireWarmGentleShallowSaltWater() {
        assertEquals(ShoreRules.Bed.REEF, ShoreRules.bed(true, 7, 26, 0.1, 0.6));
        assertNotEquals(ShoreRules.Bed.REEF, ShoreRules.bed(false, 7, 26, 0.1, 0.6));
        for (int depth : new int[]{1, 2, 13, 40, 1000})
            assertNotEquals(ShoreRules.Bed.REEF, ShoreRules.bed(true, depth, 26, 0.1, 0.6));
        for (double t : new double[]{-10, 3, 15, 22})
            assertNotEquals(ShoreRules.Bed.REEF, ShoreRules.bed(true, 7, t, 0.1, 0.6));
        assertNotEquals(ShoreRules.Bed.REEF, ShoreRules.bed(true, 7, 26, 0.25, 0.6));
        assertNotEquals(ShoreRules.Bed.REEF, ShoreRules.bed(true, 7, 26, 0.1, 0.48));
    }

    @Test void aHarboursFloorIsMostlyMudInPatchesAndCleanSandStays() {
        int[] found = new int[ShoreRules.Bed.values().length];
        int shallow = 0;
        var random = new java.util.SplittableRandom(3);
        for (int k = 0; k < 20_000; k++) {
            double broad = random.nextDouble(-0.9, 0.9), patch = random.nextDouble(-0.9, 0.9), grain = random.nextDouble(-0.9, 0.9);
            assertEquals(ShoreRules.Bed.SAND, ShoreRules.silt(ShoreRules.Bed.SAND, 9, 0, broad, patch, grain));
            found[ShoreRules.silt(ShoreRules.Bed.SAND, 9, 1, broad, patch, grain).ordinal()]++;
            if (ShoreRules.silt(ShoreRules.Bed.SAND, 1, 1, broad, patch, grain) == ShoreRules.Bed.SAND) shallow++;
            // The muddier the water, the more of it: what is mud stays mud.
            if (ShoreRules.silt(ShoreRules.Bed.SAND, 9, 0.4, broad, patch, grain) != ShoreRules.Bed.SAND) assertNotEquals(ShoreRules.Bed.SAND, ShoreRules.silt(ShoreRules.Bed.SAND, 9, 0.8, broad, patch, grain));
        }
        assertTrue(found[ShoreRules.Bed.MUD.ordinal()] > 14_000, "mud: " + found[ShoreRules.Bed.MUD.ordinal()]);
        for (ShoreRules.Bed bed : new ShoreRules.Bed[] {ShoreRules.Bed.SAND, ShoreRules.Bed.CLAY, ShoreRules.Bed.GRAVEL}) assertTrue(found[bed.ordinal()] > 200, bed + ": " + found[bed.ordinal()]);
        assertTrue(shallow > 2 * found[ShoreRules.Bed.SAND.ordinal()], "most sand in the shallows: " + shallow);
    }

    @Test void depthAndFlowSelectSedimentWithoutWarmSandOnPolarOrCliffBeds() {
        assertEquals(ShoreRules.Bed.SAND, ShoreRules.bed(true, 20, 15, 0.1, 0));
        assertEquals(ShoreRules.Bed.GRAVEL, ShoreRules.bed(true, 40, 15, 0.1, 0));
        assertEquals(ShoreRules.Bed.CLAY, ShoreRules.bed(true, 80, 15, 0.1, 0.2));
        assertEquals(ShoreRules.Bed.GRAVEL, ShoreRules.bed(true, 7, -3, 0.1, 0.8));
        assertEquals(ShoreRules.Bed.ROCK, ShoreRules.bed(false, 3, 24, 1.3, 0.8));
        assertEquals(ShoreRules.Bed.ROCK, ShoreRules.bed(true, 7, 26, 1.3, 0.8));
        assertEquals(ShoreRules.Bed.MUD, ShoreRules.bed(false, 2, 26, 0.1, 0));
        assertEquals(ShoreRules.Bed.CLAY, ShoreRules.bed(false, 6, 12, 0.1, -0.4));
    }
}
