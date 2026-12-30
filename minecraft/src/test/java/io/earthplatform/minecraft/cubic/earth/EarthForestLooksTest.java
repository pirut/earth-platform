package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.earth.EarthForestV2Test.Forest;
import io.earthplatform.minecraft.cubic.earth.EarthRegionalWoods.Country;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.Undergrowth;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The plants under forest v2's trees, and the snow under v1's last ones. */
class EarthForestLooksTest {
    private static final Set<Block> GARDEN = Set.of(Blocks.ROSE_BUSH, Blocks.LILAC, Blocks.PEONY, Blocks.POPPY, Blocks.CORNFLOWER, Blocks.SUNFLOWER,
            Blocks.RED_TULIP, Blocks.ORANGE_TULIP, Blocks.WHITE_TULIP, Blocks.PINK_TULIP);

    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void tags() { EarthForestPlacementTest.restoreTags(); }

    private static Forest alps(double warmest) throws Exception { return new Forest(46.61, 12.30, warmest - 8.5, warmest, 1400, ClimateSource.DFC); }
    private static boolean snowy(Surface s) { return s.biome().value().getBaseTemperature() < 0.15f; }
    private static Surface surface(Forest at, EarthGenerator earth, int voxel) {
        return earth.surface(at.x, at.z, earth.surfaceY(at.x, at.z), Integer.MIN_VALUE, 0, voxel, null);
    }

    /** Forest just over the tundra line lay under snow while the forest under it and the grass over it did not. */
    @Test void theLastTreesStandOnGreenGround() throws Exception {
        try (Forest above = alps(8.5); Forest below = alps(9.5)) {
            EarthGenerator old = above.generator(1, (cx, cz) -> 12), green = above.generator(1, (cx, cz) -> 12), under = below.generator(1, (cx, cz) -> 12);
            green.enableGreenTreeLine();
            under.enableGreenTreeLine();
            for (int voxel = 1; voxel <= 64; voxel *= 2) {
                assertTrue(surface(above, old, voxel).biome().is(Biomes.GROVE), "older worlds keep their snow at voxel " + voxel);
                Surface s = surface(above, green, voxel), lower = surface(below, under, voxel);
                assertFalse(snowy(s), "voxel " + voxel + ": " + s);
                assertFalse(snowy(lower));
                assertTrue(s.trees() > 0 && s.trees() < lower.trees(), "stunted woods: " + s.trees() + " under " + lower.trees());
            }
        }
        // Where it is bitter, all the taiga is snowed on, up to its last trees.
        try (Forest bitter = new Forest(66, 9.3, -12, 8.5, 400, ClimateSource.DFC)) {
            EarthGenerator earth = bitter.generator(1, (cx, cz) -> 12);
            earth.enableGreenTreeLine();
            assertTrue(snowy(surface(bitter, earth, 1)));
        }
    }

    @Test void onlyNewWorldsPinTheGreenTreeLine(@TempDir Path folder) throws Exception {
        CubicSettings.pinEarth(folder, EarthSettings.at(46.61, 12.30), "");
        Path file = folder.resolve("generator.properties");
        List<String> lines = Files.readAllLines(file);
        assertTrue(lines.contains("earth.treeLine=green"));
        assertTrue(((EarthGenerator) CubicSettings.open(folder, 1, EarthShorelineTest.biomes)).greenTreeLine());
        Files.write(file, lines.stream().filter(line -> !line.startsWith("earth.treeLine")).toList());
        assertFalse(((EarthGenerator) CubicSettings.open(folder, 1, EarthShorelineTest.biomes)).greenTreeLine());
    }

    @Test void noForestHasGardenFlowers() {
        for (Undergrowth floor : List.of(Undergrowth.SOUTHERN_RAINFOREST, Undergrowth.LENGA, Undergrowth.SNOW_GUM, Undergrowth.WET_GUM, Undergrowth.DRY_GUM,
                Undergrowth.TROPICAL, Undergrowth.DRY_TROPICAL, Undergrowth.OLD_GROWTH, Undergrowth.BOREAL, Undergrowth.BROADLEAF, Undergrowth.MEDITERRANEAN))
            for (BlockState flower : floor.flowers()) assertFalse(GARDEN.contains(flower.getBlock()), flower + " in " + floor);
        var biomes = EarthShorelineTest.biomes;
        assertSame(Undergrowth.BOREAL, floor(Ecoregions.BOREAL, Biomes.TAIGA));
        assertSame(Undergrowth.BOREAL, floor(Ecoregions.BOREAL, Biomes.BIRCH_FOREST));
        assertSame(Undergrowth.OLD_GROWTH, floor(Ecoregions.TEMPERATE_CONIFER, Biomes.OLD_GROWTH_SPRUCE_TAIGA));
        assertSame(Undergrowth.TROPICAL, floor(Ecoregions.TROPICAL_MOIST, Biomes.JUNGLE));
        assertSame(Undergrowth.DRY_TROPICAL, floor(Ecoregions.TROPICAL_DRY, Biomes.SPARSE_JUNGLE));
        assertSame(Undergrowth.BROADLEAF, floor(Ecoregions.TEMPERATE_BROADLEAF, Biomes.FOREST));
        assertNull(floor(Ecoregions.TEMPERATE_BROADLEAF, Biomes.PLAINS), "open ground keeps its own flowers");
        assertNull(EarthRegionalWoods.undergrowth(Country.NEW_ZEALAND, Ecoregions.TEMPERATE_BROADLEAF, biomes.getHolderOrThrow(Biomes.SWAMP)));
    }

    private static Undergrowth floor(int eco, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> biome) {
        return EarthRegionalWoods.undergrowth(Country.NONE, eco, EarthShorelineTest.biomes.getHolderOrThrow(biome));
    }

    /** Blocks in 96 by 96 columns of cubes. */
    private static Map<Block, Integer> blocks(Forest at, EarthGenerator earth) {
        Map<Block, Integer> count = new HashMap<>();
        for (int cx = (at.x >> 4) - 3; cx < (at.x >> 4) + 3; cx++) for (int cz = (at.z >> 4) - 3; cz < (at.z >> 4) + 3; cz++) {
            int ground = earth.surfaceY((cx << 4) + 8, (cz << 4) + 8) >> 4;
            for (int cy = ground - 1; cy <= ground + 2; cy++) {
                var section = earth.generate(cx, cy, cz);
                for (int i = 0; i < 4096; i++) count.merge(section.getBlockState(i & 15, i >> 8, i >> 4 & 15).getBlock(), 1, Integer::sum);
            }
        }
        return count;
    }
    private static int sum(Map<Block, Integer> count, Block... blocks) {
        int sum = 0;
        for (Block block : blocks) sum += count.getOrDefault(block, 0);
        return sum;
    }

    @Test void southernBeechForestHasFernsAndNoFlowers() throws Exception {
        try (Forest at = new Forest(-45.42, 167.60, 6, 12, 3000, ClimateSource.CFB, WorldCoverSource.TREE_COVER, (dx, dz) -> 600, EarthShorelineTest.biomes)) {
            Map<Block, Integer> v1 = blocks(at, at.generator(1, (cx, cz) -> 20)), v2 = blocks(at, at.generator(2, (cx, cz) -> 20));
            assertTrue(sum(v1, GARDEN.toArray(Block[]::new)) > 0, "v1 keeps its flowers");
            assertEquals(0, sum(v2, GARDEN.toArray(Block[]::new)) + sum(v2, Blocks.DANDELION, Blocks.LILY_OF_THE_VALLEY, Blocks.PUMPKIN));
            assertTrue(sum(v2, Blocks.FERN, Blocks.LARGE_FERN) > 1.5 * sum(v2, Blocks.SHORT_GRASS, Blocks.TALL_GRASS), v2.toString());
            assertTrue(sum(v2, Blocks.LARGE_FERN) > 50 && sum(v2, Blocks.MOSS_CARPET) > 50 && sum(v2, Blocks.MOSS_BLOCK) > 100, v2.toString());
            // Red beeches' dark trunks and silver beeches' grey ones, and no birch.
            int grey = sum(v2, Blocks.ACACIA_WOOD), dark = sum(v2, Blocks.DARK_OAK_LOG, Blocks.DARK_OAK_WOOD);
            assertTrue(grey > 0.2 * dark && dark > 0.2 * grey, grey + " grey, " + dark + " dark");
            assertEquals(0, sum(v2, Blocks.BIRCH_LOG, Blocks.BIRCH_WOOD));
        }
    }

    @Test void snowGumsStandInTussockWithoutBirchBark() throws Exception {
        try (Forest at = new Forest(-36.49, 148.30, 5, 11, 1500, ClimateSource.CFB, WorldCoverSource.TREE_COVER, (dx, dz) -> 100, EarthShorelineTest.biomes)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 8);
            Map<Block, Integer> v2 = blocks(at, earth);
            assertEquals(0, sum(v2, GARDEN.toArray(Block[]::new)) + sum(v2, Blocks.LILY_OF_THE_VALLEY, Blocks.BIRCH_LOG, Blocks.BIRCH_WOOD, Blocks.FERN), v2.toString());
            int grass = sum(v2, Blocks.SHORT_GRASS, Blocks.TALL_GRASS), flowers = sum(v2, Blocks.OXEYE_DAISY, Blocks.AZURE_BLUET, Blocks.DANDELION);
            assertTrue(sum(v2, Blocks.TALL_GRASS) > 0.3 * grass, v2.toString());
            assertTrue(flowers > 0 && flowers < 0.1 * grass, flowers + " flowers in " + grass);
            assertTrue(sum(v2, Blocks.STRIPPED_BIRCH_LOG) > 0, "snow gums stand here");
        }
    }
}
