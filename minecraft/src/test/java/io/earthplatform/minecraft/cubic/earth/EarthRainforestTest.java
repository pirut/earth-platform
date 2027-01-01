package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Forest v2's lowland rainforest crowns, and the heights the far view gives forests. */
class EarthRainforestTest {
    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void restoreTags() { EarthForestPlacementTest.restoreTags(); }

    @Test void cellsHoldOneCrownEachWithKindsAndGreensThatVary() {
        Map<Long, EarthRainforest.Cell> points = new HashMap<>();
        var crowns = new EnumMap<EarthRainforest.Crown, Integer>(EarthRainforest.Crown.class);
        var greens = new EnumMap<Tree, Integer>(Tree.class);
        for (int z = -270; z < 270; z++) for (int x = -270; x < 270; x++) {
            EarthRainforest.Cell cell = EarthRainforest.at(1234L, x, z);
            // A column's cell is near it, and the same from every column that shares it.
            assertTrue(Math.abs(cell.x() - x) <= 2 * EarthRainforest.CELL && Math.abs(cell.z() - z) <= 2 * EarthRainforest.CELL);
            assertEquals(cell, points.computeIfAbsent((long) cell.x() << 32 | cell.z() & 0xFFFFFFFFL, k -> cell));
            assertEquals(cell.x() == x && cell.z() == z && cell.crown() != EarthRainforest.Crown.GAP,
                    EarthRainforest.point(1234L, x, z), x + " " + z);
        }
        for (EarthRainforest.Cell cell : points.values()) {
            crowns.merge(cell.crown(), 1, Integer::sum);
            greens.merge(cell.leaves(), 1, Integer::sum);
        }
        assertTrue(points.size() > 3000 && points.size() < 4200, "about one crown a cell: " + points.size());
        for (EarthRainforest.Crown crown : EarthRainforest.Crown.values()) assertTrue(crowns.containsKey(crown), crown.toString());
        assertTrue(crowns.get(EarthRainforest.Crown.EMERGENT) < points.size() / 8, "emergents are scattered");
        assertTrue(crowns.get(EarthRainforest.Crown.GAP) < points.size() / 8, "gaps are small");
        assertTrue(greens.size() >= 5 && greens.values().stream().mapToInt(Integer::intValue).max().orElseThrow() < points.size() / 2, greens.toString());
    }

    /** A wood somewhere on Earth: its place and climate, in tenths of a kelvin and of a millimetre of rain. */
    private record Wood(String name, double latitude, double longitude, int mean, int warmest, int rain, int koppen) {}

    private static final Wood AMAZON = new Wood("Amazon", -2.93, -59.97, 2992, 3002, 25000, ClimateSource.AF);
    private static final Wood BOREAL = new Wood("boreal", 63.5, 27.5, 2741, 2881, 6000, ClimateSource.DFC);
    private static final Wood TEMPERATE = new Wood("temperate", 50.3, 9.3, 2832, 2912, 9000, ClimateSource.CFB);
    private static final Wood MEDITERRANEAN = new Wood("Mediterranean", 41.9, 12.5, 2882, 2972, 7500, ClimateSource.CSA);
    private static final List<Wood> OTHERS = List.of(BOREAL, TEMPERATE, MEDITERRANEAN,
            new Wood("savanna", -14.0, 132.0, 3002, 3022, 11000, ClimateSource.AW),
            new Wood("mallee", -34.8, 141.6, 2902, 2982, 3000, ClimateSource.BSK),
            new Wood("dry gum", -33.0, 148.0, 2882, 2982, 6000, ClimateSource.CFA),
            new Wood("monsoon on little rain", 15.0, 100.0, 3002, 3022, 12000, ClimateSource.AW));

    private interface Over { void run(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) throws Exception; }

    private static void in(Wood wood, Over over) throws Exception { in(wood, EarthForestPlacementTest.HEIGHT, over); }

    /** Woods in strips 96 blocks wide with open land between, for every kind of edge. */
    private static void in(Wood wood, double ground, Over over) throws Exception {
        in(wood, ground, (dx, dz) -> Math.floorMod(dx, 128) < 96 ? WorldCoverSource.TREE_COVER : WorldCoverSource.GRASSLAND, over);
    }

    private static void in(Wood wood, double ground, java.util.function.IntBinaryOperator cover, Over over) throws Exception {
        in(wood, Map.of(), ground, cover, over);
    }

    /** The same, with some rows of the warmest quarter as given. */
    private static void in(Wood wood, Map<Integer, short[]> warmestRows, double ground, java.util.function.IntBinaryOperator cover,
                           Over over) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa(wood.mean, wood.warmest, warmestRows, wood.rain, wood.koppen);
        URI base = URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/");
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, wood.latitude, wood.longitude,
                     (dx, dz) -> ground, cover);
             var climate = new ClimateSource(base, null, true, 64, 2, Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(wood.latitude, wood.longitude),
                    world.tiles, world.cover, climate, null);
            earth.customTrees(true);
            earth.enableForestV1();
            earth.enableForestV2();
            over.run(earth, world);
        } finally {
            chelsa.stop(0);
        }
    }

    @Test void onlyRainforestIsTakenForOne() throws Exception {
        for (Wood wood : OTHERS) in(wood, (earth, world) -> {
            // Every reading a canopy map gives, from bare to tall, column by column.
            earth.setCanopyReadings((cx, cz) -> Math.floorMod(cx * 7 + cz * 13, 36) - 1);
            int[] at = new int[2];
            for (int z = world.homeZ - 192; z < world.homeZ + 192; z += 3) for (int x = world.homeX - 192; x < world.homeX + 192; x += 3) {
                earth.ground(x, z, at);
                for (int voxel : new int[] {1, 4, 8})
                    assertEquals(0, earth.surface(x, z, at[0], at[1], 0, voxel, null).stand(), wood.name + " at " + x + " " + z);
            }
        });
    }

    @Test void everyRainforestPointGrowsItsCrownAndTheFloorKeepsItsPlants() throws Exception {
        in(AMAZON, (earth, world) -> {
            earth.setCanopyReadings((cx, cz) -> 30);
            Map<String, LevelChunkSection> cubes = new HashMap<>();
            int[] at = new int[2];
            int points = 0, trunks = 0, woods = 0;
            for (int z = world.homeZ; z < world.homeZ + 128; z++) for (int x = world.homeX - 512; x < world.homeX - 512 + 90; x++) {
                if (Math.floorMod(x - world.homeX, 128) >= 96) continue;
                earth.ground(x, z, at);
                Surface surface = earth.surface(x, z, at[0], at[1], 0, 1, null);
                if (surface.stand() == 0) continue;
                woods++;
                // The floor's plants are those of the wood without crowns.
                earth.customTrees(false);
                Surface plain = earth.surface(x, z, at[0], at[1], 0, 1, null);
                earth.customTrees(true);
                assertEquals(0, plain.stand());
                assertEquals(plain.grass(), surface.grass());
                assertEquals(plain.flowers(), surface.flowers());
                if (!EarthRainforest.point(1234L, x, z)) continue;
                points++;
                int y = at[0] + 1, cx = x >> 4, cy = y >> 4, cz = z >> 4;
                LevelChunkSection cube = cubes.computeIfAbsent(cx + "," + cy + "," + cz, k -> earth.generate(cx, cy, cz));
                if (cube.getBlockState(x & 15, y & 15, z & 15).getBlock() instanceof RotatedPillarBlock) trunks++;
            }
            assertTrue(woods > 5000 && points > 60, woods + " columns, " + points + " points");
            assertEquals(points, trunks, "a crown at every point");
        });
    }

    /** The mean height of the far crowns of one voxel size over a square of wood. */
    private static double meanCrown(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, int voxel) {
        int level = Integer.numberOfTrailingZeros(voxel);
        long sum = 0;
        int count = 0;
        int[] at = new int[2];
        for (int z = world.homeZ; z < world.homeZ + 384; z += voxel) for (int x = world.homeX - 512; x < world.homeX - 512 + 90; x += voxel) {
            int wx = x + voxel / 2, wz = z + voxel / 2;
            earth.ground(wx, wz, at);
            Surface surface = earth.farSurface(level, wx, wz, at[0], at[1], 0);
            if (surface.trees() <= 0) continue;
            Tree kind = surface.tree((int) Math.floorMod(it.unimi.dsi.fastutil.HashCommon.mix((long) wx << 32 | wz & 0xFFFFFFFFL), 10L));
            BlockState leaves = (kind == Tree.SPRUCE ? Blocks.SPRUCE_LEAVES : kind == Tree.BIRCH ? Blocks.BIRCH_LEAVES : Blocks.OAK_LEAVES).defaultBlockState();
            sum += earth.crownHeight(surface, leaves, wx, at[0], wz, voxel);
            count++;
        }
        assertTrue(count > 100, "wooded voxels " + count);
        return sum / (double) count;
    }

    /**
     * The highest leaf top over the ground in each wooded 16-block square of one square of wood 128 blocks a side, in
     * generated far columns; a conifer's skirt lies lower than the tree stands.
     */
    private static Map<Long, Double> tops(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, int level) {
        int voxel = 1 << level, per = 1 << 3 - level;
        int west = Math.floorDiv(world.homeX - 512, 128), north = Math.floorDiv(world.homeZ, 128);
        Map<Long, Double> tops = new HashMap<>();
        int[] at = new int[2];
        for (int cz = north * per; cz < (north + 1) * per; cz++) for (int cx = west * per; cx < (west + 1) * per; cx++) {
            FarColumn column = new FarColumn();
            earth.farColumn(level, cx, cz, column);
            for (int k = 0; k < 256; k++) {
                int x = k & 15, z = k >> 4, wx = (cx * 16 + x) * voxel, wz = (cz * 16 + z) * voxel;
                for (int y = column.sections.size() * 16 - 1; y >= 0; y--) {
                    LevelChunkSection section = column.sections.get(y >> 4);
                    if (section == null || !(section.getBlockState(x, y & 15, z).getBlock() instanceof LeavesBlock)) continue;
                    earth.ground(wx + voxel / 2, wz + voxel / 2, at);
                    double top = (column.bottom * 16 + y + 1) * voxel - column.drops[k] / (double) Far.DROP_UNIT - at[0] - 1;
                    tops.merge((long) (wx >> 4) << 32 | wz >> 4 & 0xFFFFFFFFL, top, Math::max);
                    break;
                }
            }
        }
        return tops;
    }

    @Test void farRainforestCrownsShareJungleLeavesFromLevelTwoOn() throws Exception {
        BlockState dark = Blocks.DARK_OAK_LEAVES.defaultBlockState(), mangrove = Blocks.MANGROVE_LEAVES.defaultBlockState(),
                jungle = Blocks.JUNGLE_LEAVES.defaultBlockState();
        in(AMAZON, (earth, world) -> {
            int x = world.homeX, z = world.homeZ;
            for (BlockState leaves : new BlockState[] {dark, mangrove}) {
                assertEquals(leaves, earth.farTreeBlock(leaves, x, z, 2), "level 1 keeps the near trees' greens");
                for (int voxel : new int[] {4, 8, 32}) assertEquals(jungle, earth.farTreeBlock(leaves, x, z, voxel), voxel + "");
            }
            // Whatever distance to its trunk a leaf keeps, far off it is one block, so faces merge.
            for (BlockState leaves : new BlockState[] {jungle, Blocks.SPRUCE_LEAVES.defaultBlockState()})
                for (int voxel : new int[] {2, 4})
                    assertEquals(leaves, earth.farTreeBlock(leaves.setValue(LeavesBlock.DISTANCE, 2), x, z, voxel));
        });
        in(AMAZON, EarthForestPlacementTest.HEIGHT, (dx, dz) -> WorldCoverSource.MANGROVES,
                (earth, world) -> assertEquals(mangrove, earth.farTreeBlock(mangrove, world.homeX, world.homeZ, 4), "a mapped swamp"));
        in(TEMPERATE, (earth, world) -> {
            for (BlockState leaves : new BlockState[] {dark, mangrove})
                assertEquals(leaves, earth.farTreeBlock(leaves, world.homeX, world.homeZ, 4), "no rainforest");
        });
    }

    @Test void aStandInAndARealColumnEachAskForThemselvesWhetherTheySeeRainforest() throws Exception {
        // Stand-ins read every thirty-second row of the climate alone: here the Amazon's is cold, and no column reads it.
        int row = (int) Math.floor((84 - AMAZON.latitude) * 120) / 32 * 32 + 16;
        short[] cold = new short[43200];
        java.util.Arrays.fill(cold, (short) 2781);
        BlockState dark = Blocks.DARK_OAK_LEAVES.defaultBlockState(), jungle = Blocks.JUNGLE_LEAVES.defaultBlockState();
        for (boolean previewFirst : new boolean[] {true, false})
            in(AMAZON, Map.of(row, cold), EarthForestPlacementTest.HEIGHT, (dx, dz) -> WorldCoverSource.TREE_COVER, (earth, world) -> {
                for (boolean preview : new boolean[] {previewFirst, !previewFirst, previewFirst}) {
                    earth.previewing(preview ? 5 : 0);
                    assertEquals(preview ? dark : jungle, earth.farTreeBlock(dark, world.homeX, world.homeZ, 32),
                            "preview " + preview + ", preview first " + previewFirst);
                }
                earth.previewing(0);
            });
    }

    @Test void lowConifersAreConesAndShowOnFewerBlocksOfAFarVoxel() throws Exception {
        // A world each: readings are kept once a column has asked.
        for (int reading : new int[] {8, 60}) in(BOREAL, (earth, world) -> {
                int[] at = new int[2];
                int x = world.homeX - 480, z = world.homeZ;
                earth.ground(x, z, at);
                earth.setCanopyReadings((cx, cz) -> reading);
                Surface surface = earth.surface(x, z, at[0], at[1], 0, 1, null);
                int cones = 0;
                for (long roll = 0; roll < 100; roll++) {
                    var species = earth.regionalTree(x, z, at[0] + 1, surface, Tree.SPRUCE, roll << 36);
                    if (species == RegionalTrees.Species.CONIFER_LOW || species == RegionalTrees.Species.CONIFER) cones++;
                }
                assertTrue(cones > 0, reading + " m: tall conifers are pointed too, outside old growth");
            BlockState spruce = Blocks.SPRUCE_LEAVES.defaultBlockState(), oak = Blocks.OAK_LEAVES.defaultBlockState();
            assertEquals(4, earth.farTreeFill(spruce, 4, 16));
            assertEquals(12, earth.farTreeBaseFill(spruce, 4, 16));
            // A level-1 voxel of a spruce needs one block more of it, and a level-3 one half as many.
            assertEquals(3, earth.farTreeFill(spruce, 2, 2));
            assertEquals(3, earth.farTreeBaseFill(spruce, 2, 2));
            assertEquals(64, earth.farTreeFill(spruce, 8, 128));
            assertEquals(64, earth.farTreeBaseFill(spruce, 8, 128));
            assertEquals(16, earth.farTreeFill(oak, 4, 16));
            assertEquals(16, earth.farTreeBaseFill(oak, 4, 16));
        });
    }

    /** New Zealand's Fiordland, whose closed forest the canopy map may read as bare. */
    private static final Wood FIORDLAND = new Wood("Fiordland", -44.8, 167.7, 2812, 2862, 40000, ClimateSource.CFB);

    @Test void closedForestReadBareStandsAsTallFarOff() throws Exception {
        in(FIORDLAND, (earth, world) -> {
            earth.setCanopyReadings((cx, cz) -> 0);
            double three = meanCrown(earth, world, 8), four = meanCrown(earth, world, 16);
            assertTrue(three > 12 && Math.abs(three - four) <= 2, "level 3 " + three + ", level 4 " + four);
        });
    }

    @Test void farForestsStandAsTallFromLevelTwoAsFromLevelThree() throws Exception {
        List<String> seen = new ArrayList<>(), apart = new ArrayList<>();
        // Every way the ground can lie in level 2's 4-block voxels.
        for (int ground = 200; ground <= 203; ground++) {
            int at = ground;
            for (Wood wood : List.of(BOREAL, TEMPERATE, MEDITERRANEAN, AMAZON)) for (int height : new int[] {6, 12, 20, 28}) in(wood, at, (earth, world) -> {
                earth.setCanopyReadings((cx, cz) -> height);
                Map<Long, Double> two = tops(earth, world, 2), three = tops(earth, world, 3);
                // The same squares in pairs; those that lose their crown at level 2 are counted by themselves.
                double gap = 0;
                int both = 0, vanished = 0;
                for (var square : three.entrySet()) {
                    Double near = two.get(square.getKey());
                    if (near == null) vanished++;
                    else {
                        gap += near - square.getValue();
                        both++;
                    }
                }
                assertTrue(both + vanished > 20, "wooded squares " + (both + vanished));
                String line = String.format("%s %d m on ground %d: level 2 %+.1f, %d of %d crowns gone", wood.name, height, at,
                        both == 0 ? 0 : gap / both, vanished, both + vanished);
                seen.add(line);
                // As measured: level 2 draws the trees in 4-block voxels, a mean no more than one voxel (4 blocks) under level 3's, and
                // loses up to 7 crowns in 44. It stands up to 5 blocks over level 3 where forest v2 closes a tall temperate forest:
                // level 2 draws each of its more trees, level 3 one estimated height.
                double mean = gap / Math.max(1, both);
                if (mean < -4 || mean > 5.5 || vanished * 6 > both + vanished) apart.add(line);
            });
        }
        System.out.println(String.join("\n", seen));
        assertTrue(apart.isEmpty(), apart.toString());
    }
}
