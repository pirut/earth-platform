package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

class CitySourceTest {
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_CITY_TEST", matches = ".+")
    void realCityCentres() {
        Path world = Path.of(System.getenv("EARTH_CITY_TEST"));
        for (double[] place : List.of(new double[]{40.7484, -73.9857}, new double[]{35.6595, 139.7005},
                new double[]{48.854, 2.34}, new double[]{-33.868, 151.21}, new double[]{26.7135, -80.052},
                new double[]{25.1972, 55.2744})) {
            for (GlobeProjection grid : List.of(new MercatorGrid(1 / Math.cos(Math.toRadians(place[0]))),
                    GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1))) {
                var source = new CitySource(world, grid, true);
                double[] centre = grid.toBlock(place[0], place[1]);
                int x = (int) centre[0] - 128, z = (int) centre[1] - 128;
                var features = source.query(x, z, 256);
                int max = features.buildings().stream().mapToInt(CitySource.Building::height).max().orElse(0);
                System.out.printf("%s %.4f, %.4f: %d footprints, %d segments, tallest %d m%n", grid.id(),
                        place[0], place[1], features.buildings().size(), features.roads().size(), max);
                assertFalse(features.buildings().isEmpty());
                assertFalse(features.roads().isEmpty());
                if (place[0] == 40.7484) assertTrue(max >= 350);
                if (place[0] == 25.1972) assertTrue(max >= 800);
                var reloaded = new CitySource(world, grid, false).query(x, z, 256);
                assertEquals(features.roads(), reloaded.roads());
                assertEquals(features.buildings().stream().map(CitySource.Building::id).toList(),
                        reloaded.buildings().stream().map(CitySource.Building::id).toList());
            }
        }
    }

    @Test void missingOfflineDataNeverBecomesAnEmptyCity(@TempDir Path world) {
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        assertThrows(MissingTerrainException.class, () -> source.query(0, 0, 16));
        assertThrows(MissingTerrainException.class, () -> source.query(0, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> source.query(0, 0, 1000000));
    }
}
