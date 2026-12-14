package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.geography.globe.WorldCoverSource.BARE;
import static io.earthplatform.geography.globe.WorldCoverSource.BUILT_UP;
import static io.earthplatform.geography.globe.WorldCoverSource.GRASSLAND;
import static io.earthplatform.geography.globe.WorldCoverSource.NO_DATA;
import static io.earthplatform.geography.globe.WorldCoverSource.WATER;
import static io.earthplatform.minecraft.cubic.earth.EarthGenerator.BRIDGE_SPAN;
import static io.earthplatform.minecraft.cubic.earth.EarthGenerator.BRIDGE_STEP;
import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.CoverProbe;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.LevelProbe;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Bridge cover must qualify before the expensive water-level classification. */
class EarthBridgeProbeTest {
    @Test void oneSidedShoreNeedsNoWaterLevels() {
        CoverProbe shore = (x, z) -> x < 0 ? WATER : BUILT_UP;
        assertProbes(DRY, 0, shore, (x, z) -> 64);
    }

    @Test void naturalBareSandbarNeedsNoWaterLevels() {
        CoverProbe bar = (x, z) -> Math.abs(x) < 8 ? BARE : WATER;
        assertProbes(DRY, 0, bar, (x, z) -> 64);
    }

    @Test void blockedOppositeShoreNeedsNoWaterLevels() {
        CoverProbe shore = (x, z) -> x == 0 && z == 0 ? BUILT_UP : x < 0 ? WATER : GRASSLAND;
        assertProbes(DRY, 0, shore, (x, z) -> 64);
    }

    @Test void pairedDeckUsesTwoLevelsAndKeepsBothSigns() {
        CoverProbe deck = (x, z) -> Math.abs(x) < 8 ? BUILT_UP : WATER;
        for (int level : new int[] {-300, 0, 64, 120}) {
            assertProbes(level, 2, deck, (x, z) -> x < 0 ? level + 1 : level);
        }
    }

    @Test void bareMedianCanFindBuiltEvidenceOnEitherSide() {
        for (int sign : new int[] {-1, 1}) {
            CoverProbe deck = (x, z) -> x == 0 ? BARE : x == sign * 4 ? BUILT_UP : WATER;
            assertProbes(-300, 2, deck, (x, z) -> -300);
        }
    }

    @Test void firstWaterStopsEvenWhenDryAndLaterWaterIsValid() {
        CoverProbe deck = (x, z) -> x == 0 && z == 0 ? BUILT_UP : WATER;
        // All negative endpoints classify dry. Never skip to valid water farther out.
        assertProbes(DRY, 4, deck, (x, z) -> Math.max(Math.abs(x), Math.abs(z)) == 4 ? DRY : 64);
        // A dry positive endpoint likewise fails this direction, preserving all four directions.
        assertProbes(DRY, 8, deck, (x, z) -> x > 0 || x == 0 && z > 0 ? DRY : 64);
    }

    @Test void noDataEndpointsAndDirectionOrderMatchLegacy() {
        CoverProbe cover = (x, z) -> x == 0 && z == 0 ? BUILT_UP : x == 0 ? WATER : NO_DATA;
        assertProbes(-301, 2, cover, (x, z) -> x < 0 ? -300 : x > 0 ? -301 : 64);
    }

    @Test void deckShoreDamAndDryOutputsMatchLegacyAcrossVoxels() {
        int[] voxels = {1, 2, 4, 8, 16, 32, 64, 128};
        for (int voxel : voxels) for (int axis = 0; axis < 4; axis++) {
            final int direction = axis;
            for (int width : new int[] {4, 20, 32, 60, 64, 68, 80}) {
                for (int offset = -8; offset <= width + 8; offset += 4) {
                    final int w = width, o = offset;
                    CoverProbe cover = (x, z) -> {
                        int along = switch (direction) { case 0 -> x; case 1 -> z; case 2 -> x + z; default -> x - z; };
                        return along < -o || along >= w - o ? WATER : along == 0 ? BARE : BUILT_UP;
                    };
                    for (int gap : new int[] {0, 1, 2, 80}) {
                        LevelProbe water = (x, z) -> x < 0 || x == 0 && z < 0 ? -300 : -300 + gap;
                        assertEquals(legacy(0, 0, voxel, cover, water), EarthGenerator.bridged(0, 0, voxel, cover, water));
                    }
                }
            }
        }
    }

    @Test void deterministicCoverAndWaterFieldsMatchLegacy() {
        Random random = new Random(0xB71D6E);
        int[] codes = {BUILT_UP, BARE, WATER, NO_DATA, GRASSLAND};
        int[] levels = {DRY, -301, -300, -299, 0, 63, 64, 65, 100, Integer.MAX_VALUE};
        long[] oldCalls = {0}, newCalls = {0};
        for (int sample = 0; sample < 100_000; sample++) {
            int seed = random.nextInt(), x = random.nextInt(), z = random.nextInt();
            int voxel = 1 << random.nextInt(8);
            CoverProbe cover = (px, pz) -> codes[Math.floorMod(field(px, pz, seed), codes.length)];
            LevelProbe water = (px, pz) -> levels[Math.floorMod(field(px, pz, seed ^ 0x715A), levels.length)];
            int before = legacy(x, z, voxel, cover, (px, pz) -> { oldCalls[0]++; return water.level(px, pz); });
            int after = EarthGenerator.bridged(x, z, voxel, cover, (px, pz) -> { newCalls[0]++; return water.level(px, pz); });
            assertEquals(before, after, "sample=" + sample);
        }
        assertTrue(newCalls[0] < oldCalls[0]);
    }

    private static int field(int x, int z, int seed) {
        int h = x * 0x9E3779B9 ^ Integer.rotateLeft(z * 0x85EBCA6B, 16) ^ seed;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        return h ^ h >>> 15;
    }

    private static void assertProbes(int expected, int calls, CoverProbe cover, LevelProbe water) {
        int[] probes = {0};
        assertEquals(expected, legacy(0, 0, 1, cover, water));
        assertEquals(expected, EarthGenerator.bridged(0, 0, 1, cover, (x, z) -> { probes[0]++; return water.level(x, z); }));
        assertEquals(calls, probes[0], "water-level probes");
    }

    // Frozen pre-optimization algorithm (8b518d00); compare output, including its int arithmetic.

    private static final double SQRT2 = Math.sqrt(2.0);
    private static final int[] RING_STEP_X = {1, 0, 1, 1}, RING_STEP_Z = {0, 1, 1, -1};
    static int legacy(int x, int z, int voxel, CoverProbe cover, LevelProbe water) {
        int start = cover.cover(x, z);
        if (start != WorldCoverSource.BUILT_UP && start != WorldCoverSource.BARE) return DRY;
        boolean startBuilt = start == WorldCoverSource.BUILT_UP;
        int stride = Math.max(BRIDGE_STEP, voxel);
        for (int k = 0; k < 4; k++) {
            int dx = RING_STEP_X[k] * stride, dz = RING_STEP_Z[k] * stride;
            int maxSteps = Math.max(2, k < 2 ? BRIDGE_SPAN / stride : (int) Math.round(BRIDGE_SPAN / (stride * SQRT2)));
            long a = legacyAcross(x, z, -dx, -dz, maxSteps - 1, cover, water);
            if (a == 0L) continue;
            int stepsA = (int) ((a >>> 32) & 0xFFFF);
            long b = legacyAcross(x, z, dx, dz, maxSteps - stepsA, cover, water);
            if (b == 0L) continue;
            boolean built = startBuilt || (a >>> 48) != 0 || (b >>> 48) != 0;
            int levelA = (int) a, levelB = (int) b;
            if (built && Math.abs(levelA - levelB) <= 1) return Math.min(levelA, levelB);
        }
        return DRY;
    }

    private static long legacyAcross(int x, int z, int dx, int dz, int steps, CoverProbe cover, LevelProbe water) {
        boolean built = false;
        for (int i = 1; i <= steps; i++) {
            int px = x + i * dx, pz = z + i * dz, code = cover.cover(px, pz);
            if (code == WorldCoverSource.BUILT_UP) { built = true; continue; }
            if (code == WorldCoverSource.BARE) continue;
            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) return 0L;
            int level = water.level(px, pz);
            return level == DRY ? 0L : (built ? 1L << 48 : 0L) | (long) i << 32 | level & 0xFFFFFFFFL;
        }
        return 0L;
    }

}
