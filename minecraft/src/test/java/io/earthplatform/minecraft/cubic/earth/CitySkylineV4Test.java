package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Comprehensive tests for V4 distant skyline, vertical facades, compact:dense parity, and L1–L3 tower detail. */
class CitySkylineV4Test {
    private static final int BASE_GROUND = 70;
    private static final Set<Block> BRIGHT_WHITE_ROOFS = Set.of(
            Blocks.CALCITE, Blocks.POLISHED_DIORITE, Blocks.WHITE_CONCRETE,
            Blocks.SMOOTH_QUARTZ, Blocks.QUARTZ_BRICKS, Blocks.SNOW_BLOCK);
    private static final Set<Block> WARM_COAST_DARK = Set.of(
            Blocks.GRAY_CONCRETE, Blocks.BLACK_CONCRETE, Blocks.POLISHED_BLACKSTONE,
            Blocks.CYAN_TERRACOTTA, Blocks.GRAY_TERRACOTTA, Blocks.POLISHED_DEEPSLATE);

    private static Registry<Biome> biomes;
    @TempDir Path save;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        biomes = EarthShorelineTest.biomes;
    }

    private static Surface forestedOriginal() {
        Holder<Biome> plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        return new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                40, 2, 1, 90, 25, true, SurfaceGenerator.Tree.OAK, true);
    }

    private static int columnCoord(int worldBlock, int level) {
        return Math.floorDiv(worldBlock, Far.SIZE << level);
    }

    private CityEarthGenerator city(SyntheticWorld map, EarthSettings settings,
                                    CityEarthGenerator.Style style, boolean cover) {
        CityEarthGenerator gen = new CityEarthGenerator(1234L, biomes, settings, map.tiles,
                cover ? map.cover : null, null, null, null, null, save, false, style);
        gen.customTrees(true);
        return gen;
    }

    @Test
    void olderStylesRemainUnchangedAcrossHorizonThinTowersAndVoxel8() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new SyntheticWorld(biomes, .2, .2,
                (x, z) -> 23, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator v3 = city(map, settings, CityEarthGenerator.Style.HORIZON_V3, true);
            CityEarthGenerator v4 = city(map, settings, CityEarthGenerator.Style.URBAN_V4, true);
            assertFalse(v3.urbanCities());
            assertTrue(v4.urbanCities());

            int level = 4;
            int cx = columnCoord(map.homeX, level), cz = columnCoord(map.homeZ, level);
            FarColumn v3Col = new FarColumn(), v4Col = new FarColumn();
            v3.farColumnCompact(level, cx, cz, v3Col);
            v4.farColumnCompact(level, cx, cz, v4Col);

            // V3 raises every cell smoothly with stone below roof; V4 adds street gaps and vertical facades.
            int v3PavedAtGround = 0, v4PavedAtGround = 0, v3NonStoneFacade = 0, v4NonStoneFacade = 0;
            int natGround = EarthGenerator.SEA + 23;
            int step = 1 << level;
            for (int cell = 0; cell < 256; cell++) {
                int v3Top = v3Col.packet.top(cell, s -> !s.isAir());
                double v3TopY = (v3Col.bottom * 16 + v3Top) * (double) step + step - 1
                        - Short.toUnsignedInt(v3Col.drops[cell]) / (double) Far.DROP_UNIT;
                if (Math.abs(v3TopY - natGround) < 0.5) v3PavedAtGround++;
                for (int r = 0; r < v3Top; r++) {
                    double rTopY = (v3Col.bottom * 16 + r + 1) * (double) step
                            - Short.toUnsignedInt(v3Col.drops[cell]) / (double) Far.DROP_UNIT;
                    if (rTopY > natGround + 1.0 && !v3Col.packet.block(cell & 15, r, cell >> 4).is(Blocks.STONE)) {
                        v3NonStoneFacade++;
                    }
                }
                int v4Top = v4Col.packet.top(cell, s -> !s.isAir());
                double v4TopY = (v4Col.bottom * 16 + v4Top) * (double) step + step - 1
                        - Short.toUnsignedInt(v4Col.drops[cell]) / (double) Far.DROP_UNIT;
                if (Math.abs(v4TopY - natGround) < 0.5) v4PavedAtGround++;
                for (int r = 0; r < v4Top; r++) {
                    double rTopY = (v4Col.bottom * 16 + r + 1) * (double) step
                            - Short.toUnsignedInt(v4Col.drops[cell]) / (double) Far.DROP_UNIT;
                    if (rTopY > natGround + 1.0 && !v4Col.packet.block(cell & 15, r, cell >> 4).is(Blocks.STONE)) {
                        v4NonStoneFacade++;
                    }
                }
            }
            assertEquals(0, v3PavedAtGround, "V3 keeps continuous raised urban cover");
            assertEquals(0, v3NonStoneFacade, "V3 keeps SurfaceGenerator stone below roof");
            assertTrue(v4PavedAtGround > 30, "V4 introduces street gaps, got " + v4PavedAtGround);
            assertTrue(v4NonStoneFacade > 20, "V4 emits architectural facades above ground, got " + v4NonStoneFacade);
        }

        // Legacy CityBuilding keeps flat voxel-8 collapse when urbanCities() is false.
        var tower = new Building(11L, box(0, 0, 28, 20), 96, 0, "");
        var v3Terrain = terrain(false, false, 0);
        var b = new CityBuilding(tower, 1234L, v3Terrain);
        var slice = b.sample(14.5, 0.5, 8);
        assertNotNull(slice);
        Set<BlockState> legacyBlocks = new HashSet<>();
        for (int y = b.bottom + 4; y < slice.roof() - 4; y += 8) legacyBlocks.add(slice.state(y, 8));
        assertEquals(1, legacyBlocks.size(), "V1-V3 must preserve flat voxel-8 facade");
    }

    @Test
    void v4HorizonReplacesWhiteLumpsWithDiscreteBuildingsStreetsMutedRoofsAndNoWallOfTowers() throws Exception {
        try (SyntheticWorld urban = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 3200 && Math.abs(dz) <= 3200
                        ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            Surface original = forestedOriginal();
            int level = 4;
            int v = 1 << level, width = Far.SIZE * v;
            int baseCx = columnCoord(urban.homeX, level), baseCz = columnCoord(urban.homeZ, level);

            int total = 0, gaps = 0, lowMid = 0, tall = 0, maxLift = 0;
            Set<Integer> distinctLifts = new HashSet<>();
            Set<BlockState> roofBlocks = new HashSet<>();
            Set<BlockState> streetBlocks = new HashSet<>();

            for (int dzc = -6; dzc <= 6; dzc++) for (int dxc = -6; dxc <= 6; dxc++) {
                CityHorizon horizon = new CityHorizon(urban.generator, level, baseCx + dxc, baseCz + dzc, true);
                int x0 = (baseCx + dxc) * width, z0 = (baseCz + dzc) * width, half = v >> 1;
                int[] sample = new int[2];
                for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                    int x = x0 + (i - 1) * v + half, z = z0 + (j - 1) * v + half;
                    sample[0] = BASE_GROUND;
                    sample[1] = SurfaceGenerator.DRY;
                    horizon.raise(x, z, sample);
                    if (i < 1 || i > 16 || j < 1 || j > 16) continue;
                    Surface s = horizon.surface(x, z, sample[0], sample[1], 0, original);
                    int lift = sample[0] - BASE_GROUND;
                    total++;
                    assertSame(original.biome(), s.biome(), "must preserve biome");
                    assertEquals(0, s.trees(), "neither roofs nor inferred streets may grow trees");
                    assertFalse(s.scrub());
                    if (lift == 0) {
                        gaps++;
                        assertNotEquals(original.top(), s.top(), "inferred street gap must be paved");
                        streetBlocks.add(s.top());
                    } else {
                        assertTrue(lift >= CityHorizon.MIN_LIFT && lift <= CityHorizon.MAX_LIFT);
                        distinctLifts.add(lift);
                        roofBlocks.add(s.top());
                        assertFalse(BRIGHT_WHITE_ROOFS.contains(s.top().getBlock()),
                                "bright white roof prohibited in V4: " + s.top());
                        maxLift = Math.max(maxLift, lift);
                        if (lift >= 35) tall++; else lowMid++;
                    }
                }
            }

            int built = total - gaps;
            double gapShare = (double) gaps / total;
            double tallShare = (double) tall / built;
            assertTrue(gapShare >= 0.25 && gapShare <= 0.55,
                    "expected legible street gaps in [25%, 55%], got " + (gapShare * 100) + "%");
            assertTrue(distinctLifts.size() >= 15,
                    "expected stepped varied heights, got distinct=" + distinctLifts.size());
            assertTrue(roofBlocks.size() >= 6,
                    "expected muted roof variety, got " + roofBlocks);
            assertFalse(streetBlocks.isEmpty(), "expected paved street surfaces");
            assertTrue(tallShare <= 0.25,
                    "dense low-rise control: must not build a wall of towers, tallShare=" + tallShare);
            assertTrue(tall > 0 && maxLift >= 45,
                    "focal downtown clusters should still rise into tall towers, maxLift=" + maxLift);
            assertEquals(0, urban.terrariumRequests.get(), "CityHorizon must not request z14/elevation tiles");
        }
    }

    @Test
    void v4ControlsRejectRuralWetHighwaysAndSuppressTreesInInferredPavedGaps() throws Exception {
        // Lone pixel and thin highways must be rejected (neither raised nor paved).
        try (SyntheticWorld lone = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 8 && Math.abs(dz) <= 8
                        ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            assertEquals(0, countV4Touched(lone, 4), "lone pixel must stay untouched");
        }
        try (SyntheticWorld ew = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dz) <= 10 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            assertEquals(0, countV4Touched(ew, 4), "thin E-W highway must stay untouched");
        }
        try (SyntheticWorld diag = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx - dz) <= 10 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            assertEquals(0, countV4Touched(diag, 4), "thin diagonal highway must stay untouched");
        }

        // Sparse village stays low-rise (zero towers).
        try (SyntheticWorld sparse = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 64 && Math.abs(dz) <= 64
                        && ((Math.floorDiv(dx, 16) + Math.floorDiv(dz, 16)) & 1) == 0
                        ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            int cx = columnCoord(sparse.homeX, 4), cz = columnCoord(sparse.homeZ, 4);
            CityHorizon h = new CityHorizon(sparse.generator, 4, cx, cz, true);
            int v = 16, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width;
            int raised = 0;
            int[] sample = new int[2];
            for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
                sample[0] = BASE_GROUND; sample[1] = SurfaceGenerator.DRY;
                h.raise(x0 + (i - 1) * v + 8, z0 + (j - 1) * v + 8, sample);
                int lift = sample[0] - BASE_GROUND;
                assertTrue(lift <= 14, "sparse settlement must have zero towers, got lift=" + lift);
                if (lift > 0) raised++;
            }
            assertTrue(raised >= 3, "sparse settlement must still raise discrete houses, got " + raised);
        }

        // Wet BUILT_UP never rises or gets paved.
        try (SyntheticWorld wet = new SyntheticWorld((dx, dz) -> 8.0, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            Surface original = forestedOriginal();
            int cx = columnCoord(wet.homeX, 4), cz = columnCoord(wet.homeZ, 4);
            CityHorizon h = new CityHorizon(wet.generator, 4, cx, cz, true);
            int wx = cx * 256 + 136, wz = cz * 256 + 136;
            int[] sample = {BASE_GROUND - 5, EarthGenerator.SEA};
            h.raise(wx, wz, sample);
            assertEquals(BASE_GROUND - 5, sample[0]);
            assertSame(original, h.surface(wx, wz, sample[0], EarthGenerator.SEA, 0, original));
        }

        // Inferred paved gaps in L0..L2 previews must NOT sprout random trees/leaves!
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new SyntheticWorld(biomes, .2, .2,
                (x, z) -> 23, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator v4 = city(map, settings, CityEarthGenerator.Style.URBAN_V4, true);
            for (int level : new int[]{0, 1, 2, 3, 4}) {
                int cx = columnCoord(map.homeX, level), cz = columnCoord(map.homeZ, level);
                FarColumn preview = new FarColumn();
                v4.farPreview(level, cx, cz, preview);
                for (LevelChunkSection section : sections(preview)) {
                    if (section == null) continue;
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        Block b = section.getBlockState(x, y, z).getBlock();
                        assertFalse(b instanceof LeavesBlock,
                                "inferred urban street gaps must never grow trees/leaves at preview L" + level + ", found " + b);
                    }
                }
            }
            assertFalse(Files.exists(save.resolve("cities")), "previews must never fetch z14 tiles");
        }
    }

    @Test
    void v4HorizonFacadesEmitVerticalBandsAlignedToGroundAndDropWithCompactDenseParity() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        // Sloped terrain + below-sea-level dry basin test cases.
        for (int baseElev : new int[]{23, -120}) {
            try (var map = new SyntheticWorld(biomes, .2, .2,
                    (x, z) -> baseElev + (x / 128.0) * 3.0,
                    (x, z) -> WorldCoverSource.BUILT_UP)) {
                CityEarthGenerator v4 = city(map, settings, CityEarthGenerator.Style.URBAN_V4, true);
                int facadeCellsSeen = 0, bandedTowersSeen = 0, subvoxelRoofsPreserved = 0;

                for (int level = 4; level <= 8; level++) {
                    int cx = columnCoord(map.homeX, level), cz = columnCoord(map.homeZ, level);
                    FarColumn dense = new FarColumn(), compact = new FarColumn();
                    v4.farColumn(level, cx, cz, dense);
                    v4.farColumnCompact(level, cx, cz, compact);
                    assertNotNull(compact.packet, "compact V4 L" + level + " should stay a packet");
                    assertTrue(compact.sections.isEmpty());
                    assertEquivalent(dense, compact);
                    assertNull(jobs(v4).get(), "job leaked at L" + level);

                    int step = 1 << level;
                    int x0 = cx * 16 * step, z0 = cz * 16 * step, half = step >> 1;
                    int[] probe = new int[2];
                    for (int cell = 0; cell < 256; cell++) {
                        int lx = cell & 15, lz = cell >> 4;
                        v4.farGround(level, x0 + lx * step + half, z0 + lz * step + half, probe);
                        if (probe[1] != SurfaceGenerator.DRY) continue;
                        int natGround = probe[0];
                        int topRow = compact.packet.top(cell, s -> !s.isAir());
                        double topY = (compact.bottom * 16 + topRow) * (double) step + step - 1
                                - Short.toUnsignedInt(compact.drops[cell]) / (double) Far.DROP_UNIT;
                        int lift = (int) Math.round(topY - natGround);
                        if (lift <= 0) continue;

                        BlockState roofState = compact.packet.block(lx, topRow, lz);
                        assertFalse(BRIGHT_WHITE_ROOFS.contains(roofState.getBlock()),
                                "roof must be muted at L" + level + ": " + roofState);

                        if (lift <= step) {
                            // Subvoxel lift: roof material preserved on topRow and underground stays stone!
                            subvoxelRoofsPreserved++;
                            if (topRow > 0) {
                                BlockState below = compact.packet.block(lx, topRow - 1, lz);
                                assertTrue(below.is(Blocks.STONE),
                                        "subvoxel building must not paint below natural ground at L" + level + ", got " + below);
                            }
                        } else {
                            // Multi-voxel lift: rows strictly below roof and strictly above ground+1 get facades!
                            Set<BlockState> facadeStates = new HashSet<>();
                            long dropUnits = Short.toUnsignedInt(compact.drops[cell]);
                            long baseY = (long) compact.bottom << (level + 4);
                            long groundTopUnits = (long) (natGround + 1) * Far.DROP_UNIT;
                            for (int r = 0; r < topRow; r++) {
                                long rowTopUnits = (baseY + (long) (r + 1) * step) * Far.DROP_UNIT - dropUnits;
                                BlockState st = compact.packet.block(lx, r, lz);
                                if (rowTopUnits > groundTopUnits) {
                                    assertFalse(st.is(Blocks.STONE),
                                            "facade row above natural ground must replace forced STONE at L" + level);
                                    facadeStates.add(st);
                                } else {
                                    assertTrue(st.is(Blocks.STONE),
                                            "row at/below natural ground must stay underground STONE, got " + st);
                                }
                            }
                            assertFalse(facadeStates.isEmpty());
                            facadeCellsSeen++;
                            if (facadeStates.size() >= 2) bandedTowersSeen++;
                        }
                    }
                }

                // Previews L0..L8 must emit facades cleanly and never leak jobs or fetch z14 tiles.
                for (int level = 0; level <= 8; level++) {
                    int cx = columnCoord(map.homeX, level), cz = columnCoord(map.homeZ, level);
                    FarColumn p1 = new FarColumn(), p2 = new FarColumn();
                    v4.farPreview(level, cx, cz, p1);
                    v4.farPreview(level, cx, cz, p2);
                    assertEquivalent(p1, p2);
                    assertNull(jobs(v4).get());
                }
                assertTrue(facadeCellsSeen > 50, "expected facade cells at baseElev=" + baseElev);
                assertTrue(bandedTowersSeen > 5, "expected multi-band facades at baseElev=" + baseElev);
                assertTrue(subvoxelRoofsPreserved > 100, "expected subvoxel roofs preserved at baseElev=" + baseElev);
                assertFalse(Files.exists(save.resolve("cities")), "L4+ and previews must never fetch z14 tiles");
            }
        }
    }

    @Test
    void v4FacadeMaxRunsOverflowFallsBackToDensePreservingBiomesDropsAndParity() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new SyntheticWorld(biomes, .2, .2,
                (x, z) -> 23, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator v4 = city(map, settings, CityEarthGenerator.Style.URBAN_V4, true);
            int level = 4;
            int cx = columnCoord(map.homeX, level), cz = columnCoord(map.homeZ, level);

            // Build reference compact + dense columns first.
            FarColumn dense = new FarColumn(), compact = new FarColumn();
            v4.farColumn(level, cx, cz, dense);
            v4.farColumnCompact(level, cx, cz, compact);
            assertEquivalent(dense, compact);

            // Build a raw compact column BEFORE facades by materializing a fresh Stone-subsurface packet
            // (simulating SurfaceGenerator's exact output right before CityHorizonFacade.apply runs),
            // and also test a heterogeneous-biome column at (0, 0) where biomes vary across quarts!
            FarColumn rawCompact = new FarColumn();
            int step = 1 << level, width = 16 * step, x0 = cx * width, z0 = cz * width, half = step >> 1;
            CityHorizon horizon = new CityHorizon(v4, level, cx, cz, true);
            int[] natural = new int[324];
            int[] sample = new int[2];
            for (int r = 0; r < 18; r++) for (int c = 0; c < 18; c++) {
                int wx = x0 + (c - 1) * step + half, wz = z0 + (r - 1) * step + half;
                v4.farGround(level, wx, wz, sample);
                natural[r * 18 + c] = sample[0];
                horizon.raise(wx, wz, sample);
            }
            // Strip facades back to STONE in a fresh packet so the dense fallback genuinely paints facades from scratch!
            int height = compact.packet.height();
            List<List<io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Run>> stripped = new ArrayList<>(256);
            for (int cell = 0; cell < 256; cell++) {
                int topRow = compact.packet.top(cell, s -> !s.isAir());
                List<io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Run> col = new ArrayList<>(3);
                if (topRow > 0) col.add(new io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Run(topRow, Blocks.STONE.defaultBlockState()));
                if (topRow >= 0) col.add(new io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Run(topRow + 1, compact.packet.block(cell & 15, topRow, cell >> 4)));
                if (topRow + 1 < height) col.add(new io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Run(height, Blocks.AIR.defaultBlockState()));
                stripped.add(col);
            }
            // Assign two distinct biomes across the 16 quarts to verify heterogeneous biome preservation on dense fallback.
            Holder<Biome> plains = biomes.getHolderOrThrow(Biomes.PLAINS);
            Holder<Biome> forest = biomes.getHolderOrThrow(Biomes.FOREST);
            List<Holder<Biome>> mixedBiomes = new ArrayList<>(16);
            for (int i = 0; i < 16; i++) mixedBiomes.add((i & 1) == 0 ? plains : forest);

            rawCompact.bottom = compact.bottom;
            System.arraycopy(compact.drops, 0, rawCompact.drops, 0, 256);
            rawCompact.packet = new io.earthplatform.minecraft.cubic.gen.FarSurfacePacket(
                    level, compact.bottom, height, compact.drops, plains, mixedBiomes, stripped);

            // Reference: same packet with normal MAX_RUNS (stays compact) vs tight maxRuns = 10 (dense fallback).
            FarColumn normalCompact = new FarColumn();
            normalCompact.bottom = rawCompact.bottom;
            System.arraycopy(rawCompact.drops, 0, normalCompact.drops, 0, 256);
            normalCompact.packet = rawCompact.packet;
            CityHorizonFacade.apply(level, horizon, natural, normalCompact, biomes.asHolderIdMap());
            assertNotNull(normalCompact.packet, "normal budget should stay compact");
            assertTrue(normalCompact.sections.isEmpty());

            CityHorizonFacade.apply(level, horizon, natural, rawCompact, biomes.asHolderIdMap(), 10);
            assertNull(rawCompact.packet, "MAX_RUNS overflow must fall back to dense sections");
            assertFalse(rawCompact.sections.isEmpty(), "dense fallback must materialize sections");
            assertEquivalent(normalCompact, rawCompact);
        }
    }

    @Test
    void v4PreviewsEmitFacadesAndCoastalL7L8LoadsOnlyMatchedOverview() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new SyntheticWorld(biomes, .2, .2,
                (x, z) -> 23, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator v4 = city(map, settings, CityEarthGenerator.Style.URBAN_V4, true);
            int natGround = EarthGenerator.SEA + 23;
            for (int level : new int[]{1, 2, 3, 4}) {
                int cx = columnCoord(map.homeX, level), cz = columnCoord(map.homeZ, level);
                FarColumn preview = new FarColumn();
                v4.farPreview(level, cx, cz, preview);
                int step = 1 << level;
                var secs = sections(preview);
                int facadeVoxels = 0;
                for (int cell = 0; cell < 256; cell++) {
                    int lx = cell & 15, lz = cell >> 4;
                    int topRow = -1;
                    for (int s = secs.size() - 1; s >= 0 && topRow < 0; s--) {
                        var sec = secs.get(s);
                        if (sec == null) continue;
                        for (int y = 15; y >= 0; y--) {
                            if (!sec.getBlockState(lx, y, lz).isAir()) { topRow = s * 16 + y; break; }
                        }
                    }
                    if (topRow <= 0) continue;
                    long dropUnits = Short.toUnsignedInt(preview.drops[cell]);
                    long baseY = (long) preview.bottom << (level + 4);
                    long groundTopUnits = (long) (natGround + 1) * Far.DROP_UNIT;
                    for (int r = 0; r < topRow; r++) {
                        long rowTopUnits = (baseY + (long) (r + 1) * step) * Far.DROP_UNIT - dropUnits;
                        if (rowTopUnits > groundTopUnits) {
                            BlockState st = secs.get(r >> 4).getBlockState(lx, r & 15, lz);
                            assertFalse(st.is(Blocks.STONE), "preview L" + level + " must replace forced STONE with facade");
                            facadeVoxels++;
                        }
                    }
                }
                assertTrue(facadeVoxels > 20, "expected vertical facade voxels in preview L" + level);
            }
        }

        // Coastal L7 & L8 V4 skyline must load ONLY the LOD-matched overview with zero ice/terrarium reads.
        for (int level : new int[]{7, 8}) {
            try (SyntheticWorld coast = new SyntheticWorld((dx, dz) -> 8.0,
                    (dx, dz) -> dx >= 0 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
                int cx = columnCoord(coast.homeX, level), cz = columnCoord(coast.homeZ, level);
                Map<Long, Integer> lifts = collectV4(coast.generator, level, cx, cz, 0);
                assertTrue(lifts.values().stream().anyMatch(p -> (p >> 8) > 0));
                assertTrue(lifts.values().stream().anyMatch(p -> (p >> 8) == 0));
                var memoryField = WorldCoverSource.class.getDeclaredField("memory");
                memoryField.setAccessible(true);
                Map<?, ?> blocks = (Map<?, ?>) memoryField.get(coast.cover);
                assertFalse(blocks.isEmpty());
                for (Object key : blocks.keySet()) {
                    int overview = (int) ((Long) key >>> 28) & 15;
                    assertEquals(level - 4, overview, "V4 must load only the LOD-matched overview at L" + level);
                }
                assertEquals(0, coast.terrariumRequests.get(), "V4 must not request elevation/z14 tiles");
            }
        }
    }

    @Test
    void v4BoundaryStabilityOrderIndependenceAndLodAlignment() throws Exception {
        try (SyntheticWorld urban = new SyntheticWorld(
                (dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx) <= 4000 && Math.abs(dz) <= 4000
                        ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND)) {
            assertTrue(urban.homeX < 0 && urban.homeZ < 0, "exercises negative coordinates");
            int level = 4;
            int cx = columnCoord(urban.homeX, level), cz = columnCoord(urban.homeZ, level);

            // 1. Boundary stability across adjacent negative columns.
            Map<Long, Integer> a = collectV4(urban.generator, level, cx, cz, 0);
            Map<Long, Integer> east = collectV4(urban.generator, level, cx + 1, cz, 0);
            Map<Long, Integer> south = collectV4(urban.generator, level, cx, cz + 1, 0);
            int sharedE = 0, sharedS = 0;
            for (var e : a.entrySet()) {
                if (east.containsKey(e.getKey())) { assertEquals(e.getValue(), east.get(e.getKey())); sharedE++; }
                if (south.containsKey(e.getKey())) { assertEquals(e.getValue(), south.get(e.getKey())); sharedS++; }
            }
            assertEquals(36, sharedE);
            assertEquals(36, sharedS);

            // 2. Order-independent cache sampling: forward vs reverse vs shuffled must be identical.
            Map<Long, Integer> reversed = collectV4(urban.generator, level, cx, cz, 1);
            Map<Long, Integer> shuffled = collectV4(urban.generator, level, cx, cz, 2);
            assertEquals(a, reversed, "reverse order must produce identical V4 lifts and styles");
            assertEquals(a, shuffled, "shuffled order must produce identical V4 lifts and styles");

            // 3. LOD continuity across L4..L8 with zero elevation/z14 requests.
            double[] avgBuilt = new double[Far.MAX_LEVEL + 1];
            for (int lv = 4; lv <= Far.MAX_LEVEL; lv++) {
                int colX = columnCoord(urban.homeX, lv), colZ = columnCoord(urban.homeZ, lv);
                int built = 0, sum = 0;
                for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                    for (int packed : collectV4(urban.generator, lv, colX + dx, colZ + dz, 0).values()) {
                        int lift = packed >> 8;
                        if (lift > 0) { built++; sum += lift; }
                    }
                }
                assertTrue(built > 0, "expected raised buildings at L" + lv);
                avgBuilt[lv] = (double) sum / built;
            }
            for (int lv = 5; lv <= Far.MAX_LEVEL; lv++) {
                assertTrue(Math.abs(avgBuilt[lv] - avgBuilt[lv - 1]) <= 12.0,
                        "LOD jump between L" + (lv - 1) + " (" + avgBuilt[lv - 1] + ") and L" + lv + " (" + avgBuilt[lv] + ")");
            }
            assertEquals(0, urban.terrariumRequests.get());
        }
    }

    @Test
    void v4MappedThinElongatedAndDiagonalTowersRetainedWithoutWideBloat() {
        var v3Terrain = terrain(false, false, 0);
        var v4Terrain = terrain(true, false, 0);

        // 1. Elongated axis-aligned thin tower (5m x 44m, height 80m) shifted between L3 voxel centres (x in [5, 10]).
        var elongated = new Building(101L, box(5.0, 2.0, 5.0, 44.0), 80, 0, "");
        int v3Elong = countBuildingCells(CityPlan.build(0, 0, 8, v3Terrain, new Features(List.of(elongated), List.of()),
                f -> new CityBuilding(f, 1234L, v3Terrain)));
        int v4Elong = countBuildingCells(CityPlan.build(0, 0, 8, v4Terrain, new Features(List.of(elongated), List.of()),
                f -> new CityBuilding(f, 1234L, v4Terrain)));
        assertEquals(1, v3Elong, "V3 collapses thin elongated tower to 1 centroid dot");
        assertTrue(v4Elong >= 5, "V4 must retain full elongated tower length at step=8, got " + v4Elong);

        // 2. Diagonal 45-degree thin tower (5m wide x 44m long, height 90m).
        var diagTower = new Building(102L, rotatedBox(36.0, 36.0, 44.0, 5.0, Math.PI / 4.0), 90, 0, "");
        int v3Diag8 = countBuildingCells(CityPlan.build(0, 0, 8, v3Terrain, new Features(List.of(diagTower), List.of()),
                f -> new CityBuilding(f, 1234L, v3Terrain)));
        int v4Diag8 = countBuildingCells(CityPlan.build(0, 0, 8, v4Terrain, new Features(List.of(diagTower), List.of()),
                f -> new CityBuilding(f, 1234L, v4Terrain)));
        assertTrue(v4Diag8 >= 5 && v4Diag8 > v3Diag8,
                "V4 must retain diagonal tower continuously at step=8 (v4=" + v4Diag8 + ", v3=" + v3Diag8 + ")");

        // 3. Ultra-thin diagonal blade tower (2m wide x 36m long, height 100m) via edge intersection.
        var blade = new Building(103L, rotatedBox(40.0, 40.0, 36.0, 2.0, Math.PI / 4.0), 100, 0, "");
        int v4Blade8 = countBuildingCells(CityPlan.build(0, 0, 8, v4Terrain, new Features(List.of(blade), List.of()),
                f -> new CityBuilding(f, 1234L, v4Terrain)));
        int v4Blade4 = countBuildingCells(CityPlan.build(0, 0, 4, v4Terrain, new Features(List.of(blade), List.of()),
                f -> new CityBuilding(f, 1234L, v4Terrain)));
        assertTrue(v4Blade8 >= 4, "V4 must retain ultra-thin diagonal blade at step=8, got " + v4Blade8);
        assertTrue(v4Blade4 >= 7, "V4 must retain ultra-thin diagonal blade at step=4, got " + v4Blade4);

        // 4. Surveyed-height thin tower (nominal f.height() == 5, surveyedHeight == 75).
        var surveyedThin = new Building(104L, box(5.0, 2.0, 5.0, 40.0), 5, 0, "");
        var v4Surveyed = terrain(true, false, 75);
        int v4SurvCells = countBuildingCells(CityPlan.build(0, 0, 8, v4Surveyed, new Features(List.of(surveyedThin), List.of()),
                f -> new CityBuilding(f, 1234L, v4Surveyed)));
        assertTrue(v4SurvCells >= 5, "V4 must retain surveyed thin tower, got " + v4SurvCells);

        // 5. Wide tower (32m x 32m, height 80m) must NOT bloat into adjacent streets in V4.
        var wide = new Building(105L, box(15.5, 15.5, 32.0, 32.0), 80, 0, "");
        int v3Wide = countBuildingCells(CityPlan.build(0, 0, 8, v3Terrain, new Features(List.of(wide), List.of()),
                f -> new CityBuilding(f, 1234L, v3Terrain)));
        int v4Wide = countBuildingCells(CityPlan.build(0, 0, 8, v4Terrain, new Features(List.of(wide), List.of()),
                f -> new CityBuilding(f, 1234L, v4Terrain)));
        assertEquals(v3Wide, v4Wide, "wide tower must not bloat into adjacent streets");
    }

    @Test
    void v4CityBuildingRetainsVoxel8FacadeAccentsForBothStandardAndWarmCoast() {
        var v4Standard = terrain(true, false, 0);
        var v4Coast = terrain(true, true, 0);
        var v3Standard = terrain(false, false, 0);

        // Standard towers across many IDs and named finishes must retain >= 2 vertical facade states at voxel 8.
        int checkedTowers = 0;
        for (long id = 1; id <= 20; id++) {
            for (String colour : new String[]{"", "beige", "silver", "#4f81bd", "white"}) {
                var f = new Building(id * 17L, box(0, 0, 32, 24), 96, 0, colour);
                var b = new CityBuilding(f, 1234L, v4Standard);
                var s = b.sample(16.5, 0.5, 8);
                assertNotNull(s);
                Set<BlockState> bands = new HashSet<>();
                for (int y = b.bottom + 4; y < s.roof() - 4; y += 8) bands.add(s.state(y, 8));
                assertTrue(bands.size() >= 2,
                        "V4 tower id=" + id + " colour=" + colour + " collapsed flat at voxel 8: " + bands);
                checkedTowers++;
            }
        }
        assertTrue(checkedTowers >= 100);

        // Houses remain simple wall at voxel 8 even in V4.
        var house = new Building(200L, box(0, 0, 10, 8), 9, 0, "");
        var v3House = new CityBuilding(house, 1234L, v3Standard);
        var v4House = new CityBuilding(house, 1234L, v4Standard);
        for (var building : List.of(v3House, v4House)) {
            String version = building == v3House ? "V3" : "V4";
            Set<BlockState> walls = new HashSet<>();
            for (double x : new double[]{2.5, 5.5, 7.5}) {
                var slice = building.sample(x, 0.5, 8);
                assertNotNull(slice, version);
                assertTrue(slice.edge(), version);
                assertTrue(slice.eave() > building.bottom + 2, version + " needs multiple wall rows");
                for (int y = building.bottom + 1; y < slice.eave(); y++) {
                    BlockState state = slice.state(y, 8);
                    assertTrue(state.canOcclude(), version + " expected opaque house wall at " + x + ", " + y);
                    walls.add(state);
                }
            }
            assertEquals(1, walls.size(), version + " house wall has bands at voxel 8: " + walls);
        }

        // Warm-coast towers at voxel 8 retain accents AND stay light with zero dark proxies!
        int coastAccented = 0;
        for (long id = 1; id <= 24; id++) {
            var f = new Building(900 + id * 31L, box(id * 97, id * 53, 28, 20), 96, 0, "");
            var b = new CityBuilding(f, 1234L, v4Coast);
            var s = b.sample(b.minX + 14.5, b.minZ + 0.5, 8);
            assertNotNull(s);
            Set<BlockState> bands = new HashSet<>();
            for (int y = b.bottom + 4; y < s.roof() - 4; y += 8) {
                BlockState st = s.state(y, 8);
                assertFalse(WARM_COAST_DARK.contains(st.getBlock()), "warm coast V4 emitted dark block: " + st);
                bands.add(st);
            }
            if (bands.size() >= 2) coastAccented++;
        }
        assertTrue(coastAccented >= 16, "expected warm-coast V4 towers to retain voxel-8 accents, got " + coastAccented);
    }

    // Helpers ------------------------------------------------------------------------------------

    private static CityPlan.Terrain terrain(boolean urban, boolean warmCoast, int surveyedHeight) {
        return new CityPlan.Terrain() {
            @Override public int land(int x, int z) { return 64; }
            @Override public int water(int x, int z) { return -100; }
            @Override public double latitude(int x, int z) { return warmCoast ? 26.7 : 40.7; }
            @Override public double scale(int x, int z) { return 1.0; }
            @Override public boolean detailedCities() { return true; }
            @Override public boolean horizonCities() { return true; }
            @Override public boolean urbanCities() { return urban; }
            @Override public boolean warmCoast(int x, int z) { return warmCoast; }
            @Override public int surveyedHeight(Building feature) { return surveyedHeight; }
        };
    }

    private static List<double[]> box(double x, double z, double w, double d) {
        return List.of(new double[]{x, z, x + w, z, x + w, z + d, x, z + d});
    }

    private static List<double[]> rotatedBox(double cx, double cz, double len, double wid, double angle) {
        double cos = Math.cos(angle), sin = Math.sin(angle);
        double hl = len * 0.5, hw = wid * 0.5;
        double[] pts = new double[8];
        double[][] local = {{-hl, -hw}, {hl, -hw}, {hl, hw}, {-hl, hw}};
        for (int i = 0; i < 4; i++) {
            pts[i * 2] = cx + local[i][0] * cos - local[i][1] * sin;
            pts[i * 2 + 1] = cz + local[i][0] * sin + local[i][1] * cos;
        }
        return List.of(pts);
    }

    private static int countBuildingCells(CityPlan plan) {
        int count = 0;
        for (CityPlan.Cell cell : plan.cells) if (cell != null && cell.top() > 70) count++;
        return count;
    }

    private static int countV4Touched(SyntheticWorld world, int level) {
        Surface original = forestedOriginal();
        int cx = columnCoord(world.homeX, level), cz = columnCoord(world.homeZ, level);
        CityHorizon h = new CityHorizon(world.generator, level, cx, cz, true);
        int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
        int touched = 0;
        int[] sample = new int[2];
        for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
            int x = x0 + (i - 1) * v + half, z = z0 + (j - 1) * v + half;
            sample[0] = BASE_GROUND; sample[1] = SurfaceGenerator.DRY;
            h.raise(x, z, sample);
            Surface s = h.surface(x, z, sample[0], sample[1], 0, original);
            if (sample[0] > BASE_GROUND || s != original) touched++;
        }
        return touched;
    }

    private static Map<Long, Integer> collectV4(EarthGenerator generator, int level, int cx, int cz, int orderMode) {
        CityHorizon h = new CityHorizon(generator, level, cx, cz, true);
        int v = 1 << level, width = Far.SIZE * v, x0 = cx * width, z0 = cz * width, half = v >> 1;
        List<int[]> coords = new ArrayList<>(18 * 18);
        for (int j = 0; j < 18; j++) for (int i = 0; i < 18; i++) {
            coords.add(new int[]{x0 + (i - 1) * v + half, z0 + (j - 1) * v + half});
        }
        if (orderMode == 1) Collections.reverse(coords);
        else if (orderMode == 2) Collections.shuffle(coords, new Random(42L));

        Map<Long, Integer> out = new HashMap<>(18 * 18 * 2);
        int[] sample = new int[2];
        Surface original = forestedOriginal();
        for (int[] c : coords) {
            sample[0] = BASE_GROUND; sample[1] = SurfaceGenerator.DRY;
            h.raise(c[0], c[1], sample);
            int lift = sample[0] - BASE_GROUND;
            Surface s = h.surface(c[0], c[1], sample[0], sample[1], 0, original);
            int code = Block.getId(s.top()) & 0xFF;
            long key = ((long) c[0] << 32) ^ (c[1] & 0xffffffffL);
            out.put(key, (lift << 8) | code);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static ThreadLocal<Object> jobs(CityEarthGenerator city) throws Exception {
        Field f = CityEarthGenerator.class.getDeclaredField("farJob");
        f.setAccessible(true);
        return (ThreadLocal<Object>) f.get(city);
    }

    private static List<LevelChunkSection> sections(FarColumn out) {
        return out.packet != null && out.sections.isEmpty()
                ? out.packet.materialize(biomes.asHolderIdMap()) : out.sections;
    }

    private static void assertEquivalent(FarColumn a, FarColumn b) {
        assertEquals(a.bottom, b.bottom);
        assertArrayEquals(a.drops, b.drops);
        var left = sections(a);
        var right = sections(b);
        assertEquals(left.size(), right.size(), "section count");
        for (int section = 0; section < left.size(); section++) {
            var p = left.get(section);
            var q = right.get(section);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                var sp = p == null ? Blocks.AIR.defaultBlockState() : p.getBlockState(x, y, z);
                var sq = q == null ? Blocks.AIR.defaultBlockState() : q.getBlockState(x, y, z);
                assertEquals(sp, sq, "voxel mismatch at section " + section + " (" + x + "," + y + "," + z + ")");
            }
            if (p != null && !p.hasOnlyAir()) {
                assertNotNull(q);
                for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) {
                    assertEquals(p.getNoiseBiome(x, y, z), q.getNoiseBiome(x, y, z));
                }
            }
        }
    }
}
