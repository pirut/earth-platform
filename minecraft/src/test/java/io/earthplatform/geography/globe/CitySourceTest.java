package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test void holesPartsAndUndergroundRoads() throws Exception {
        byte[] bytes = CityFixture.building(120, new int[]{0,0, 40,0, 40,40, 0,40},
                new int[]{10,10, 10,20, 20,20, 20,10}, new int[]{60,60, 70,60, 70,80, 60,80});
        var tile = CityTile.read(bytes);
        assertEquals(2, tile.buildings.size());
        assertEquals(2, tile.buildings.getFirst().rings().size());
        assertEquals(1, tile.buildings.getLast().rings().size());
        assertThrows(IOException.class, () -> CityTile.read(Arrays.copyOf(bytes, bytes.length - 1)));
        assertTrue(CityTile.read(CityFixture.road("tunnel", "primary")).roads.isEmpty());
        assertTrue(CityTile.read(CityFixture.road("", "ferry")).roads.isEmpty());
        var road = CityTile.read(CityFixture.road("bridge", "primary")).roads.getFirst();
        assertTrue(road.bridge());
        assertArrayEquals(new int[]{70,64, -50,104}, road.line());
    }

    @Test void fourClippedQuartersGiveOneFootprintFromEveryDirection(@TempDir Path world) throws Exception {
        for (int x = -1; x <= 0; x++) for (int z = -1; z <= 0; z++) {
            int left = x < 0 ? 4016 : -8, right = x < 0 ? 4104 : 80;
            int north = z < 0 ? 4016 : -8, south = z < 0 ? 4104 : 80;
            CityFixture.write(world, 8192+x, 8192+z, CityFixture.building(85,
                    new int[]{left,north, right,north, right,south, left,south}));
        }
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        var joined = source.query(-36,-36,72).buildings();
        assertEquals(1, joined.size());
        for (int x : new int[]{-25,20}) for (int z : new int[]{-25,20}) {
            var part = source.query(x,z,4).buildings().getFirst();
            assertEquals(joined.getFirst().id(), part.id());
            assertEquals(85, part.height());
            assertTrue(Arrays.stream(part.rings().getFirst()).min().orElseThrow() < -45);
            assertTrue(Arrays.stream(part.rings().getFirst()).max().orElseThrow() > 45);
        }
    }

    @Test void corruptResponseIsRetriedAndOnlyGoodDataIsFrozen(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var count = new AtomicInteger();
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        server.createContext("/planet/", request -> {
            byte[] answer = request.getRequestURI().getPath().endsWith("latest")
                    ? "/planet/20260102_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    : count.incrementAndGet() == 1 ? new byte[]{26,45} : CityFixture.road("bridge", "minor");
            request.sendResponseHeaders(200, answer.length);
            try (var out = request.getResponseBody()) { out.write(answer); }
        });
        server.start();
        try {
            CityTiles tiles = new CityTiles(cache, uri, true);
            assertThrows(MissingTerrainException.class, () -> tiles.at(5,7));
            assertEquals(1, tiles.at(5,7).tile().roads.size());
            assertEquals(2, count.get());
        } finally {
            server.stop(0);
        }
        var snapshot = new CityTiles(cache, uri, false).at(5,7);
        assertEquals("20260102_000000_pt", snapshot.edition());
        assertTrue(snapshot.tile().roads.getFirst().bridge());
    }

    @Test void missingOfflineDataNeverBecomesAnEmptyCity(@TempDir Path world) {
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        assertThrows(MissingTerrainException.class, () -> source.query(0, 0, 16));
        assertThrows(MissingTerrainException.class, () -> source.query(0, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> source.query(0, 0, 1000000));
    }
}
