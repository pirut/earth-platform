package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A water cell the date line crosses runs from just under 180° to just over -180°. Its stray water was looked
 * for over every longitude between, all round the world, which ran out of memory.
 */
class EarthDateLineStrayTest {
    @Test
    void strayWaterBesideTheDateLineIsFoundInItsOwnCell() throws Exception {
        EarthShorelineTest.bootRegistries();
        double latitude = 66.0, longitude = 179.997;
        double round = new MercatorGrid(EarthSettings.at(latitude, longitude).metresPerBlock()).worldWidthBlocks();
        // A small patch of mapped water on a steep slope, a few dozen blocks from the line: stray, so bare rock.
        try (EarthShorelineTest.SyntheticWorld world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude,
                (dx, dz) -> 2000.0 + (dx - Math.rint(dx / round) * round) * 1.5,
                (dx, dz) -> Math.abs(dx) <= 15 && Math.abs(dz) <= 15 ? WorldCoverSource.WATER : WorldCoverSource.BARE)) {
            int cell = Math.floorDiv(world.homeX, EarthGenerator.WATER_CELL);
            assertEquals(cell, (int) Math.floor(round / 2 / EarthGenerator.WATER_CELL), "home shares its cell with the date line");
            assertEquals(WorldCoverSource.BARE, world.generator.cover(world.homeX, world.homeZ, 1));
        }
    }
}
