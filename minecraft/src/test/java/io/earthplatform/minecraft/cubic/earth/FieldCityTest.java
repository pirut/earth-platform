package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.FieldShapes;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real fields in a world with cities: the city's plan is made from the fields' ground, and must not wait for itself. */
class FieldCityTest {
    private static final double LATITUDE = 49.1, LONGITUDE = -0.25;
    private static final int CHUNKS = 5;
    private static net.minecraft.core.Registry<net.minecraft.world.level.biome.Biome> biomes;
    @TempDir Path save;

    @BeforeAll static void boot() throws Exception {
        EarthShorelineTest.bootRegistries();
        biomes = EarthShorelineTest.biomes;
    }

    /** A minor road from west to east through home, and nothing else for tiles around. */
    private void road() throws java.io.IOException {
        double across = (LONGITUDE + 180) / 360 * 16384;
        double down = (1 - Math.log(Math.tan(Math.toRadians(LATITUDE)) + 1 / Math.cos(Math.toRadians(LATITUDE))) / Math.PI) / 2 * 16384;
        int tx = (int) across, ty = (int) down, z = (int) ((down - ty) * 4096);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            CityFixture.write(save, tx + i, ty + j, j == 0 ? CityFixture.road("", "minor", -64, z, 4160, z + 5) : new byte[0]);
        }
    }

    private CityEarthGenerator city(EarthShorelineTest.SyntheticWorld map) {
        var city = new CityEarthGenerator(1234L, biomes, EarthSettings.at(LATITUDE, LONGITUDE), map.tiles, map.cover,
                null, null, null, null, save, false, CityEarthGenerator.Style.STREETS_V4);
        city.customTrees(true);
        long id = 0;
        while (FieldRules.Region.BOCAGE.crop(id) != FieldRules.Crop.RIPE || FieldRules.Region.BOCAGE.bound(id) != FieldRules.Bound.NONE) id++;
        long ripe = id;
        city.enableFields((south, west, north, east) -> (latitude, longitude) -> new FieldShapes.Hit(ripe, "30UYV_0_0-35518", 40), true);
        return city;
    }

    /** The cubes round the ground of a few chunks astride the road, in a fixed order. */
    private static List<LevelChunkSection> cubes(CityEarthGenerator city, EarthShorelineTest.SyntheticWorld map, boolean plansFirst) {
        List<LevelChunkSection> made = new ArrayList<>();
        int cx0 = (map.homeX >> 4) - CHUNKS / 2, cz0 = (map.homeZ >> 4) - CHUNKS / 2;
        if (plansFirst) {
            for (int cz = cz0; cz < cz0 + CHUNKS; cz++) for (int cx = cx0; cx < cx0 + CHUNKS; cx++) city.skyTopsColumn(cx, cz);
        }
        for (int cz = cz0; cz < cz0 + CHUNKS; cz++) for (int cx = cx0; cx < cx0 + CHUNKS; cx++) {
            int cy = city.surfaceY((cx << 4) + 8, (cz << 4) + 8) >> 4;
            for (int y = cy - 1; y <= cy + 1; y++) made.add(city.generate(cx, y, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        }
        return made;
    }

    @Test void aRoadAcrossAWheatFieldOnBumpyGroundMakesEveryCube() throws Exception {
        road();
        // Bumps of a block or two, so that the road is banked over them and fields have steps.
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, LATITUDE, LONGITUDE,
                (dx, dz) -> 40 + Math.floorMod((int) Math.floor(dx / 3) * 31 + (int) Math.floor(dz / 3) * 17, 4) + Math.floor(dz / 6), (dx, dz) -> 40)) {
            assertTimeoutPreemptively(Duration.ofMinutes(3), () -> {
                List<LevelChunkSection> asked = cubes(city(map), map, false), planned = cubes(city(map), map, true);
                int wheat = 0, straw = 0, paving = 0;
                for (int c = 0; c < asked.size(); c++) {
                    for (int i = 0; i < 4096; i++) {
                        BlockState state = asked.get(c).getBlockState(i & 15, i >> 8, i >> 4 & 15);
                        assertEquals(planned.get(c).getBlockState(i & 15, i >> 8, i >> 4 & 15), state, "cube " + c + " block " + i);
                        if (state.is(Blocks.WHEAT)) wheat++;
                        if (state.is(Blocks.STRIPPED_OAK_WOOD)) straw++;
                        if (state.is(Blocks.GRAY_CONCRETE) || state.is(Blocks.ANDESITE) || state.is(Blocks.POLISHED_ANDESITE)
                                || state.is(Blocks.COBBLESTONE) || state.is(Blocks.SMOOTH_STONE) || state.is(Blocks.GRAVEL)
                                || state.is(Blocks.DIRT_PATH)) paving++;
                    }
                }
                assertTrue(wheat > 1000 && paving > 0, "a wheat field with a road: " + wheat + " wheat, " + straw + " straw, " + paving + " paving");
            });
        }
    }
}
