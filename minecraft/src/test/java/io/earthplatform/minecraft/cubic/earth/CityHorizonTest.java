package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CityHorizonTest {
    private static final int BASE_GROUND = 70;

    @BeforeAll
    static void bootRegistries() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static Surface forestedOriginal() {
        Holder<Biome> plains = EarthShorelineTest.biomes.getHolderOrThrow(Biomes.PLAINS);
        return new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                40, 2, 1, 90, 25, true, SurfaceGenerator.Tree.OAK, true);
    }

    private static int columnCoord(int worldBlock, int level) {
        return Math.floorDiv(worldBlock, Far.SIZE << level);
    }

    private static long pack(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    @Test
    void wildernessWaterNoDataAndBareAreNeverRaised() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> {
                    if (dx < -100) return WorldCoverSource.WATER;
                    if (dx < 0) return WorldCoverSource.NO_DATA;
                    if (dx < 100) return WorldCoverSource.BARE;
                    return WorldCoverSource.GRASSLAND;
                })) {
            Surface original = forestedOriginal();
            for (int level : new int[] {0, 1, 4, 6, 8}) {
                int cx = columnCoord(world.homeX, level);
                int cz = columnCoord(world.homeZ, level);
                CityHorizon horizon = new CityHorizon(world.generator, level, cx, cz);
                int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
                int[] sample = new int[2];
                for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                    int x = x0 + (i - 1) * v + half;
                    int z = z0 + (j - 1) * v + half;
                    sample[0] = BASE_GROUND;
                    sample[1] = SurfaceGenerator.DRY;
                    horizon.raise(x, z, sample);
                    assertEquals(BASE_GROUND, sample[0], "non-BUILT_UP must not rise at level " + level);
                    assertEquals(SurfaceGenerator.DRY, sample[1]);
                    assertSame(original, horizon.surface(x, z, sample[0], sample[1], 0, original));
                }
            }
            assertEquals(0, world.terrariumRequests.get(), "CityHorizon must not request elevation/z14 tiles");
        }

        // Wet columns stay unraised even over solid BUILT_UP cover.
        try (SyntheticWorld urban = new SyntheticWorld((dx, dz) -> 8.0, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            Surface original = forestedOriginal();
            int level = 4;
            int cx = columnCoord(urban.homeX, level), cz = columnCoord(urban.homeZ, level);
            CityHorizon horizon = new CityHorizon(urban.generator, level, cx, cz);
            int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
            int[] sample = {BASE_GROUND - 5, EarthGenerator.SEA};
            int wx = x0 + 8 * v + half, wz = z0 + 8 * v + half;
            horizon.raise(wx, wz, sample);
            assertEquals(BASE_GROUND - 5, sample[0], "wet column must never rise");
            assertEquals(EarthGenerator.SEA, sample[1]);
            assertSame(original, horizon.surface(wx, wz, sample[0], sample[1], 0, original));
        }
    }

    @Test
    void lonePixelAndThinHighwaysAreRejected() throws Exception {
        // Lone built-up dot (16x16 blocks) in wilderness.
        try (SyntheticWorld lone = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 8 && Math.abs(dz) <= 8 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            for (int level : new int[] {0, 1, 4, 5}) {
                assertEquals(0, countRaised(lone, level), "lone pixel must be rejected at level " + level);
            }
        }

        // Thin E-W highway (20 blocks wide).
        try (SyntheticWorld ewRoad = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dz) <= 10 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            for (int level : new int[] {1, 4, 5, 6}) {
                assertEquals(0, countRaised(ewRoad, level), "thin E-W highway must be rejected at level " + level);
            }
        }

        // Thin N-S highway (20 blocks wide).
        try (SyntheticWorld nsRoad = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 10 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            assertEquals(0, countRaised(nsRoad, 4), "thin N-S highway must be rejected");
        }

        // Thin diagonal highway.
        try (SyntheticWorld diagRoad = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx - dz) <= 10 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            assertEquals(0, countRaised(diagRoad, 4), "thin diagonal highway must be rejected");
        }
    }

    @Test
    void sparseSettlementStaysLowWhileDenseUrbanRisesTallerWithVariedSkyline() throws Exception {
        double sparseAvg;
        try (SyntheticWorld sparse = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 60 && Math.abs(dz) <= 60
                        && ((Math.floorDiv(dx, 16) + Math.floorDiv(dz, 16)) & 1) == 0
                        ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            int level = 4;
            int cx = columnCoord(sparse.homeX, level), cz = columnCoord(sparse.homeZ, level);
            CityHorizon horizon = new CityHorizon(sparse.generator, level, cx, cz);
            int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
            int raised = 0, sum = 0;
            int[] sample = new int[2];
            for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                sample[0] = BASE_GROUND;
                sample[1] = SurfaceGenerator.DRY;
                horizon.raise(x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, sample);
                int lift = sample[0] - BASE_GROUND;
                if (lift > 0) {
                    assertTrue(lift >= CityHorizon.MIN_LIFT && lift <= 16,
                            "sparse settlement should stay low, got lift=" + lift);
                    raised++;
                    sum += lift;
                }
            }
            assertTrue(raised >= 6, "sparse settlement must still be raised, got " + raised);
            sparseAvg = (double) sum / raised;
        }

        try (SyntheticWorld urban = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 2400 && Math.abs(dz) <= 2400 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            int level = 5;
            int cx = columnCoord(urban.homeX, level), cz = columnCoord(urban.homeZ, level);
            int v = 1 << level, width = Far.SIZE * v;
            int raised = 0, sum = 0;
            Set<Integer> distinctHeights = new HashSet<>();
            int maxNeighborStep = 0;
            for (int dzc = -1; dzc <= 1; dzc++) for (int dxc = -1; dxc <= 1; dxc++) {
                CityHorizon horizon = new CityHorizon(urban.generator, level, cx + dxc, cz + dzc);
                int x0 = (cx + dxc) * width, z0 = (cz + dzc) * width, half = v >> 1;
                int[] lifts = new int[18 * 18];
                int[] sample = new int[2];
                for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                    sample[0] = BASE_GROUND;
                    sample[1] = SurfaceGenerator.DRY;
                    horizon.raise(x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, sample);
                    int lift = sample[0] - BASE_GROUND;
                    lifts[j * 18 + i] = lift;
                    if (i >= 1 && i <= 16 && j >= 1 && j <= 16 && lift > 0) {
                        assertTrue(lift >= CityHorizon.MIN_LIFT && lift <= CityHorizon.MAX_LIFT);
                        raised++;
                        sum += lift;
                        distinctHeights.add(lift);
                    }
                }
                for (int j = 1; j <= 16; j++) for (int i = 1; i <= 16; i++) {
                    int h = lifts[j * 18 + i];
                    if (h > 0 && lifts[j * 18 + i + 1] > 0) {
                        maxNeighborStep = Math.max(maxNeighborStep, Math.abs(h - lifts[j * 18 + i + 1]));
                    }
                    if (h > 0 && lifts[(j + 1) * 18 + i] > 0) {
                        maxNeighborStep = Math.max(maxNeighborStep, Math.abs(h - lifts[(j + 1) * 18 + i]));
                    }
                }
            }
            assertTrue(raised > 200);
            double urbanAvg = (double) sum / raised;
            assertTrue(urbanAvg > sparseAvg + 10.0,
                    "dense urban average (" + urbanAvg + ") should exceed sparse (" + sparseAvg + ")");
            assertTrue(distinctHeights.size() >= 8,
                    "urban skyline must vary rather than form a uniform plateau, distinct=" + distinctHeights.size());
            assertTrue(maxNeighborStep <= 24,
                    "adjacent urban heights should stay coherent without spikes, maxStep=" + maxNeighborStep);
        }
    }

    @Test
    void urbanEdgeStaysInsideBuiltUpAndTapersLowerThanCore() throws Exception {
        try (SyntheticWorld edge = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> dx >= 0 && dz >= 0 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            int level = 5;
            int cx = columnCoord(edge.homeX, level), cz = columnCoord(edge.homeZ, level);
            int v = 1 << level, width = Far.SIZE * v;
            int edgeCount = 0, edgeSum = 0, coreCount = 0, coreSum = 0;
            Surface original = forestedOriginal();
            for (int dzc = 0; dzc <= 1; dzc++) for (int dxc = 0; dxc <= 1; dxc++) {
                CityHorizon horizon = new CityHorizon(edge.generator, level, cx + dxc, cz + dzc);
                int x0 = (cx + dxc) * width, z0 = (cz + dzc) * width, half = v >> 1;
                int[] sample = new int[2];
                for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                    int x = x0 + (i - 1) * v + half, z = z0 + (j - 1) * v + half;
                    int dx = x - edge.homeX, dz = z - edge.homeZ;
                    sample[0] = BASE_GROUND;
                    sample[1] = SurfaceGenerator.DRY;
                    horizon.raise(x, z, sample);
                    int lift = sample[0] - BASE_GROUND;
                    if (dx < -2 * v || dz < -2 * v) {
                        assertEquals(0, lift, "wilderness outside urban edge must not rise");
                        assertSame(original, horizon.surface(x, z, sample[0], sample[1], 0, original));
                    } else if (lift > 0 && dx >= 0 && dx < 96 && dz >= 0) {
                        edgeCount++;
                        edgeSum += lift;
                    } else if (lift > 0 && dx >= 256 && dz >= 256) {
                        coreCount++;
                        coreSum += lift;
                    }
                }
            }
            assertTrue(edgeCount > 0 && coreCount > 0, "expected both edge and core cells");
            assertTrue((double) coreSum / coreCount > (double) edgeSum / edgeCount,
                    "urban core should rise taller than the city edge");
        }
    }

    @Test
    void roofMaterialsAreDistinctAndPreserveBiomeWithoutTreesOrScrub() throws Exception {
        try (SyntheticWorld urban = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 1500 && Math.abs(dz) <= 1500 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            Surface original = forestedOriginal();
            int level = 5;
            int cx = columnCoord(urban.homeX, level), cz = columnCoord(urban.homeZ, level);
            int v = 1 << level, width = Far.SIZE * v;
            Set<BlockState> roofBlocks = new HashSet<>();
            int checked = 0;
            for (int dzc = -1; dzc <= 1; dzc++) for (int dxc = -1; dxc <= 1; dxc++) {
                CityHorizon horizon = new CityHorizon(urban.generator, level, cx + dxc, cz + dzc);
                int x0 = (cx + dxc) * width, z0 = (cz + dzc) * width, half = v >> 1;
                int[] sample = new int[2];
                for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                    int x = x0 + (i - 1) * v + half, z = z0 + (j - 1) * v + half;
                    sample[0] = BASE_GROUND;
                    sample[1] = SurfaceGenerator.DRY;
                    horizon.raise(x, z, sample);
                    Surface roof = horizon.surface(x, z, sample[0], sample[1], 2, original);
                    if (sample[0] > BASE_GROUND) {
                        assertSame(original.biome(), roof.biome(), "raised cell must preserve original biome");
                        assertNotEquals(original.top(), roof.top(), "raised cell must replace grass with a roof");
                        assertEquals(0, roof.trees());
                        assertEquals(0, roof.spruce());
                        assertEquals(0, roof.birch());
                        assertEquals(0, roof.grass());
                        assertEquals(0, roof.flowers());
                        assertFalse(roof.ferns());
                        assertFalse(roof.scrub());
                        assertSame(original, horizon.surface(x, z, sample[0], EarthGenerator.SEA, 0, original),
                                "water surface call must not receive a roof");
                        roofBlocks.add(roof.top());
                        checked++;
                    } else {
                        assertSame(original, roof);
                    }
                }
            }
            assertTrue(checked > 100);
            assertTrue(roofBlocks.size() >= 3, "expected distinct roof materials, got " + roofBlocks);
        }
    }

    @Test
    void boundaryStabilityAcrossAdjacentNegativeColumns() throws Exception {
        try (SyntheticWorld urban = new SyntheticWorld((dx, dz) -> 8.0, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            assertTrue(urban.homeX < 0 && urban.homeZ < 0, "fixture exercises negative world coordinates");
            int level = 5;
            int cx = columnCoord(urban.homeX, level), cz = columnCoord(urban.homeZ, level);

            Map<Long, Integer> leftLifts = collectLifts(urban.generator, level, cx, cz);
            Map<Long, Integer> rightLifts = collectLifts(urban.generator, level, cx + 1, cz);
            Map<Long, Integer> southLifts = collectLifts(urban.generator, level, cx, cz + 1);

            int sharedEW = 0;
            for (var entry : leftLifts.entrySet()) {
                Integer other = rightLifts.get(entry.getKey());
                if (other != null) {
                    assertEquals(entry.getValue(), other, "east-west column boundary mismatch");
                    sharedEW++;
                }
            }
            int sharedNS = 0;
            for (var entry : leftLifts.entrySet()) {
                Integer other = southLifts.get(entry.getKey());
                if (other != null) {
                    assertEquals(entry.getValue(), other, "north-south column boundary mismatch");
                    sharedNS++;
                }
            }
            assertEquals(36, sharedEW, "adjacent 18x18 lattices share 2x18 = 36 points");
            assertEquals(36, sharedNS, "adjacent 18x18 lattices share 18x2 = 36 points");
        }
    }

    @Test
    void levelContinuityAcrossAllLevelsIncluding256AndZeroZ14() throws Exception {
        try (SyntheticWorld urban = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 6000 && Math.abs(dz) <= 6000 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            double[] avgLift = new double[Far.MAX_LEVEL + 1];
            for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
                int cx = columnCoord(urban.homeX, level), cz = columnCoord(urban.homeZ, level);
                CityHorizon horizon = new CityHorizon(urban.generator, level, cx, cz);
                int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
                int raised = 0, sum = 0;
                int[] sample = new int[2];
                for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                    sample[0] = BASE_GROUND;
                    sample[1] = SurfaceGenerator.DRY;
                    horizon.raise(x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, sample);
                    int lift = sample[0] - BASE_GROUND;
                    if (lift > 0) {
                        assertTrue(lift >= CityHorizon.MIN_LIFT && lift <= CityHorizon.MAX_LIFT,
                                "level " + level + " lift out of bounds: " + lift);
                        raised++;
                        sum += lift;
                    }
                }
                assertTrue(raised > 0, "expected raised urban cells at level " + level);
                avgLift[level] = (double) sum / raised;
            }
            // Level 8 (256-block voxels) keeps realistic bounded drops rather than inflating to 256.
            assertTrue(avgLift[8] >= 15.0 && avgLift[8] <= CityHorizon.MAX_LIFT,
                    "level 8 average lift should be realistic, got " + avgLift[8]);
            for (int level = 5; level <= Far.MAX_LEVEL; level++) {
                assertTrue(Math.abs(avgLift[level] - avgLift[level - 1]) <= 18.0,
                        "abrupt jump between level " + (level - 1) + " (" + avgLift[level - 1]
                                + ") and " + level + " (" + avgLift[level] + ")");
            }
            assertEquals(0, urban.terrariumRequests.get(), "no elevation/z14 tiles may be requested across levels 0..8");
        }
    }

    @Test
    void handlesNullCoverAndDymaxionNullCutProjectionSafely() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((dx, dz) -> 8.0, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            Surface original = forestedOriginal();

            // Null WorldCoverSource generator must be a clean no-op.
            EarthGenerator noCover = new EarthGenerator(1234L, EarthShorelineTest.biomes,
                    world.generator.settings(), world.tiles, null, null, null);
            assertFalse(noCover.hasWorldCover());
            CityHorizon noCoverHorizon = new CityHorizon(noCover, 4, 0, 0);
            int[] sample = {BASE_GROUND, SurfaceGenerator.DRY};
            noCoverHorizon.raise(8, 8, sample);
            assertEquals(BASE_GROUND, sample[0]);
            assertSame(original, noCoverHorizon.surface(8, 8, sample[0], sample[1], 0, original));

            // BTE Dymaxion cut void (tryGeographic == null) must never throw or raise.
            EarthSettings dymaxionSettings = EarthSettings.at(36.2, -75.8, BteDymaxionProjection.PROJECTION_ID);
            EarthGenerator dymaxion = new EarthGenerator(1234L, EarthShorelineTest.biomes,
                    dymaxionSettings, world.tiles, world.cover, null, null);
            assertTrue(dymaxion.hasWorldCover());
            int cutX = 50_000_000, cutZ = 50_000_000;
            assertNull(dymaxion.grid().tryGeographic(cutX + 0.5, cutZ + 0.5), "expected Dymaxion cut void");
            for (int level : new int[] {0, 1, 4, 8}) {
                int cx = columnCoord(cutX, level), cz = columnCoord(cutZ, level);
                CityHorizon cutHorizon = new CityHorizon(dymaxion, level, cx, cz);
                int v = 1 << level, width = Far.SIZE * v, half = v >> 1;
                int wx = cx * width + half, wz = cz * width + half;
                assertNull(dymaxion.grid().tryGeographic(wx + 0.5, wz + 0.5));
                sample[0] = BASE_GROUND;
                sample[1] = SurfaceGenerator.DRY;
                cutHorizon.raise(wx, wz, sample);
                assertEquals(BASE_GROUND, sample[0], "cut void must not rise at level " + level);
                assertSame(original, cutHorizon.surface(wx, wz, sample[0], sample[1], 0, original));
            }
        }
    }

    /** Counts the ice entry point too: quick previews bypass icyCell but still read ice rings. */
    private static final class SkylineProbeEarth extends EarthGenerator {
        final boolean fullCoverOracle;
        int iceReads, builtReads, otherReads;

        SkylineProbeEarth(SyntheticWorld world, boolean fullCoverOracle) {
            super(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null);
            this.fullCoverOracle = fullCoverOracle;
        }

        @Override boolean isWorldCoverBuiltUp(int x, int z, int voxel) {
            boolean built = fullCoverOracle ? cover(x, z, voxel) == WorldCoverSource.BUILT_UP
                    : super.isWorldCoverBuiltUp(x, z, voxel);
            if (built) builtReads++; else otherReads++;
            return built;
        }

        @Override boolean iceWater(double x, double z, int overview, double metresPerBlock) {
            iceReads++;
            return super.iceWater(x, z, overview, metresPerBlock);
        }
    }

    @Test
    void coastalL7L8SkylineAndPreviewsSkipIceAndOverview2WithoutChangingLifts() throws Exception {
        for (int level : new int[] {7, 8}) for (boolean preview : new boolean[] {false, true}) {
            // Fresh source per case: its loaded overview keys expose accidental WATER_OVERVIEW reads.
            try (SyntheticWorld coast = new SyntheticWorld((dx, dz) -> 8.0,
                    (dx, dz) -> dx >= 0 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
                SkylineProbeEarth fast = new SkylineProbeEarth(coast, false);
                SkylineProbeEarth oracle = new SkylineProbeEarth(coast, true);
                try {
                    fast.previewing(preview ? level : 0);
                    oracle.previewing(preview ? level : 0);
                    int cx = columnCoord(coast.homeX, level), cz = columnCoord(coast.homeZ, level);
                    Map<Long, Integer> actual = collectLifts(fast, level, cx, cz);
                    assertTrue(fast.builtReads > 0 && fast.otherReads > 0,
                            "coastal neighborhood must sample both buildings and surrounding WATER");
                    assertTrue(actual.values().stream().anyMatch(lift -> lift > 0));
                    assertTrue(actual.values().stream().anyMatch(lift -> lift == 0));
                    assertEquals(0, fast.iceReads, "neither icyCell nor quick ice rings may run");
                    var memoryField = WorldCoverSource.class.getDeclaredField("memory");
                    memoryField.setAccessible(true);
                    Map<?, ?> blocks = (Map<?, ?>) memoryField.get(coast.cover);
                    assertFalse(blocks.isEmpty());
                    for (Object key : blocks.keySet()) {
                        int overview = (int) ((Long) key >>> 28) & 15;
                        assertEquals(level - 4, overview, "only the LOD-matched overview may be loaded");
                    }
                    assertEquals(0, coast.terrariumRequests.get(), "skyline must not load elevation");
                    assertEquals(collectLifts(oracle, level, cx, cz), actual,
                            "coastal skyline elevations and dominant built cells must match full cover");
                    assertTrue(oracle.iceReads > 0, "oracle must exercise surrounding WATER classification");
                } finally {
                    fast.previewing(0);
                    oracle.previewing(0);
                    fast.detach();
                    oracle.detach();
                }
            }
        }
    }

    @Test
    void rawBuiltSupportMatchesFullCoverAtL4ToL8AndNormalPreviewsL1ToL8() throws Exception {
        try (SyntheticWorld coast = new SyntheticWorld((dx, dz) -> 8.0,
                (dx, dz) -> dx >= 0 && dz >= 0 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            SkylineProbeEarth fast = new SkylineProbeEarth(coast, false);
            SkylineProbeEarth oracle = new SkylineProbeEarth(coast, true);
            try {
                for (boolean preview : new boolean[] {false, true}) {
                    for (int level = preview ? 1 : 4; level <= 8; level++) {
                        fast.previewing(preview ? level : 0);
                        oracle.previewing(preview ? level : 0);
                        int cx = columnCoord(coast.homeX, level), cz = columnCoord(coast.homeZ, level);
                        assertEquals(collectLifts(oracle, level, cx, cz), collectLifts(fast, level, cx, cz),
                                "level=" + level + " preview=" + preview);
                    }
                }
                assertEquals(0, fast.iceReads);
            } finally {
                fast.previewing(0);
                oracle.previewing(0);
                fast.detach();
                oracle.detach();
            }
        }
    }

    @Test
    void rawBuiltSupportSkipsUnsafeFineMemoAndNeverWritesFullCoverMemo() throws Exception {
        try (SyntheticWorld urban = new SyntheticWorld((dx, dz) -> 8.0,
                (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            EarthGenerator earth = urban.generator;
            var memoField = EarthGenerator.class.getDeclaredField("coverMemo");
            memoField.setAccessible(true);
            Object memo = ((ThreadLocal<?>) memoField.get(earth)).get();
            var keysField = memo.getClass().getDeclaredField("keys");
            var codesField = memo.getClass().getDeclaredField("codes");
            keysField.setAccessible(true);
            codesField.setAccessible(true);
            long[] keys = (long[]) keysField.get(memo);
            int[] codes = (int[]) codesField.get(memo);
            var keyMethod = EarthGenerator.class.getDeclaredMethod("coverKey", int.class, int.class, int.class);
            keyMethod.setAccessible(true);
            // Models a full-cover river override on raw BUILT_UP, including direct L0 preview
            // where previewing(0) leaves quick() false. Its memo must remain a full-cover answer.
            for (int voxel : new int[] {1, 2, 4, 8}) {
                long key = (long) keyMethod.invoke(earth, urban.homeX, urban.homeZ, voxel);
                int slot = (int) (key * 0x9E3779B97F4A7C15L >>> (64 - 14));
                keys[slot] = key;
                codes[slot] = 1000; // RIVER: full cover may replace raw buildings at these voxels.
                assertTrue(earth.isWorldCoverBuiltUp(urban.homeX, urban.homeZ, voxel));
                assertEquals(key, keys[slot]);
                assertEquals(1000, codes[slot], "raw built evidence must not replace full-cover memo");
            }
            long[] beforeKeys = keys.clone();
            int[] beforeCodes = codes.clone();
            for (int voxel : new int[] {1, 2, 4, 8, 16, 128, 256}) {
                assertTrue(earth.isWorldCoverBuiltUp(urban.homeX + 300, urban.homeZ + 300, voxel));
            }
            assertArrayEquals(beforeKeys, keys, "raw reads must not populate the full-cover memo");
            assertArrayEquals(beforeCodes, codes);
        }
    }

    private static int countRaised(SyntheticWorld world, int level) {
        int cx = columnCoord(world.homeX, level), cz = columnCoord(world.homeZ, level);
        CityHorizon horizon = new CityHorizon(world.generator, level, cx, cz);
        int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
        int raised = 0;
        int[] sample = new int[2];
        for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
            sample[0] = BASE_GROUND;
            sample[1] = SurfaceGenerator.DRY;
            horizon.raise(x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, sample);
            if (sample[0] > BASE_GROUND) raised++;
        }
        return raised;
    }

    private static Map<Long, Integer> collectLifts(EarthGenerator generator, int level, int cx, int cz) {
        CityHorizon horizon = new CityHorizon(generator, level, cx, cz);
        int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
        Map<Long, Integer> lifts = new HashMap<>(18 * 18 * 2);
        int[] sample = new int[2];
        for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
            int x = x0 + (i - 1) * v + half, z = z0 + (j - 1) * v + half;
            sample[0] = BASE_GROUND;
            sample[1] = SurfaceGenerator.DRY;
            horizon.raise(x, z, sample);
            lifts.put(pack(x, z), sample[0] - BASE_GROUND);
        }
        return lifts;
    }
}
