package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What {@code earth.forest=v2} does for closed forests, towns, dry hills and what is seen from afar. */
class EarthForestV2LooksTest {
    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void restoreTags() { EarthForestPlacementTest.restoreTags(); }

    private static EarthForestV2Test.Forest forest(double lat, double lon, double mean, double warmest, double rain, int koppen,
                                                   IntBinaryOperator code) throws Exception {
        return new EarthForestV2Test.Forest(lat, lon, mean, warmest, rain, koppen, code, (dx, dz) -> EarthForestPlacementTest.HEIGHT,
                EarthShorelineTest.biomes);
    }

    private static EarthGenerator generator(EarthForestV2Test.Forest at, double lon, int version, int canopy) {
        EarthGenerator earth = new EarthGenerator(1234L, at.biomes, EarthSettings.at(at.latitude, lon),
                at.world.tiles, at.world.cover, at.climate, null);
        earth.customTrees(true);
        earth.setCanopyReadings((cx, cz) -> canopy);
        if (version == 1) earth.enableForestV1();
        else earth.enableForestV2();
        return earth;
    }

    private static final IntBinaryOperator WOODS = (dx, dz) -> WorldCoverSource.TREE_COVER;

    @Test void aClosedForestHasMoreTreesThanV1() throws Exception {
        try (var at = forest(48.45, 8.42, 7, 15, 1600, ClimateSource.CFB, WOODS)) {
            EarthGenerator v1 = generator(at, 8.42, 1, 25), v2 = generator(at, 8.42, 2, 25);
            long before = 0, after = 0;
            for (int d = -200; d < 200; d += 5) {
                before += at.surface(v1, at.x + d, at.z + d / 3).trees();
                after += at.surface(v2, at.x + d, at.z + d / 3).trees();
            }
            assertTrue(after > before * 1.2, before + " / " + after);
        }
    }

    @Test void onlyClosedTemperateAndBorealForestThickens() {
        var temperate = new EarthGenerator.Local(ClimateZone.OCEANIC, 8, 15, 1500, ClimateSource.CFB);
        var tropics = new EarthGenerator.Local(ClimateZone.RAINFOREST, 26, 27, 2500, ClimateSource.NO_DATA);
        Surface spruce = new Surface(null, null, null, 80, 9, 1, 0, 0, false);
        Surface beech = EarthForestV2.closed(spruce, 20, temperate, 48, true);
        assertEquals(128, beech.trees());
        assertEquals(104, EarthForestV2.closed(spruce, 7.5, temperate, 48, true).trees(), "half way there");
        assertEquals(8, beech.spruce());
        assertEquals(1, beech.birch(), "a tenth is left for beech");
        assertEquals(3, EarthForestV2.closed(spruce, 20, temperate, 62, true).birch(), "birch in the north");
        assertEquals(9, EarthForestV2.closed(spruce, 20, temperate, 48, false).spruce(), "America keeps its kinds");
        assertEquals(spruce, EarthForestV2.closed(spruce, 4, temperate, 48, true), "a thin canopy");
        assertEquals(spruce, EarthForestV2.closed(spruce, 20, tropics, 2, true), "rainforest");
        Surface sparse = new Surface(null, null, null, 12, 9, 1, 0, 0, false);
        assertEquals(sparse, EarthForestV2.closed(sparse, 20, temperate, 48, true), "sparse ground");
    }

    @Test void tallConifersArePointedOnOneTrunkAndBirchesSlim() throws Exception {
        try (var at = forest(62.5, 9.3, 2, 14, 600, ClimateSource.DFC, WOODS)) {
            EarthGenerator earth = generator(at, 9.3, 2, 30);
            Surface wood = at.surface(earth, at.x, at.z);
            int y = earth.surfaceY(at.x, at.z);
            boolean cone = false;
            for (long roll = 0; roll < 100; roll++) {
                RegionalTrees.Species spruce = earth.regionalTree(at.x, at.z, y, wood, Tree.SPRUCE, roll << 36);
                assertTrue(spruce != null, "vanilla's tall spruce and pine are flat caps, some on 2x2 trunks");
                cone |= spruce == RegionalTrees.Species.CONIFER;
                assertNotEquals(RegionalTrees.Species.TALL_BIRCH, earth.regionalTree(at.x, at.z, y, wood, Tree.BIRCH, roll << 36));
            }
            assertTrue(cone);
        }
    }

    @Test void aBirchsBarkIsDarkFromAfar() throws Exception {
        try (var at = forest(62, 9.3, 2, 14, 600, ClimateSource.DFC, WOODS)) {
            EarthGenerator earth = generator(at, 9.3, 2, 20);
            for (int v : new int[]{2, 4, 8})
                assertEquals(Blocks.SPRUCE_WOOD.defaultBlockState(), earth.farTreeBlock(Blocks.BIRCH_LOG.defaultBlockState(), at.x, at.z, v));
            for (var leaves : new net.minecraft.world.level.block.Block[]{Blocks.BIRCH_LEAVES, Blocks.OAK_LEAVES, Blocks.AZALEA_LEAVES})
                assertEquals(leaves.defaultBlockState(), earth.farTreeBlock(
                        leaves.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.DISTANCE, 2), at.x, at.z, 2));
        }
    }

    @Test void aTownAmongWoodsHasNoSpruces() throws Exception {
        // Woods within 24 blocks of the middle, houses all round them.
        IntBinaryOperator town = (dx, dz) -> Math.abs(dx) < 24 && Math.abs(dz) < 24 ? WorldCoverSource.TREE_COVER : WorldCoverSource.BUILT_UP;
        int countryside = 0;
        try (var at = forest(50.3, 9.3, 5, 16, 700, ClimateSource.DFB, WOODS)) {
            EarthGenerator earth = generator(at, 9.3, 2, 20);
            for (int d = -600; d < 600; d += 11) countryside += at.surface(earth, at.world.homeX + d, at.world.homeZ).spruce();
        }
        assertTrue(countryside > 0, "the climate's woods have spruce in the country");
        try (var at = forest(50.3, 9.3, 5, 16, 700, ClimateSource.DFB, town)) {
            EarthGenerator earth = generator(at, 9.3, 2, 20);
            for (int d = -20; d < 20; d += 3) {
                Surface wood = at.surface(earth, at.world.homeX + d, at.world.homeZ + d / 2);
                assertEquals(0, wood.spruce(), wood.toString());
            }
        }
    }

    @Test void americasDryHillsHaveNoPines() throws Exception {
        try (var at = forest(34.13, -118.32, 17, 23, 380, ClimateSource.CSB, WOODS)) {
            EarthGenerator earth = generator(at, -118.32, 2, 12);
            for (int d = -200; d < 200; d += 7) {
                Surface s = at.surface(earth, at.world.homeX + d, at.world.homeZ + d / 3);
                assertEquals(0, s.spruce(), s.toString());
                int x = at.world.homeX + d, z = at.world.homeZ + d / 3;
                RegionalTrees.Species species = earth.regionalTree(x, z, earth.surfaceY(x, z), s, Tree.SPRUCE, (long) (d + 200) << 36);
                assertTrue(species != RegionalTrees.Species.STONE_PINE && species != RegionalTrees.Species.CYPRESS, "" + species);
            }
        }
    }
}
