package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Rooms in the houses {@link io.earthplatform.geography.globe.CityInfill} lays along streets, which are on no map. */
class CityInfillRoomsTest {
    @TempDir Path save;
    @BeforeAll static void bootstrap() throws Exception { if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries(); }

    /** A town on both sides of the edge of a map tile, asked for from the west, from the east, and once more from its save. */
    @Test void housesOnNoMapHaveTheSameRoomsWhicheverTileIsAskedFirst() throws Exception {
        double latitude = 49.5;
        var settings = EarthSettings.at(latitude, 10.5);
        var grid = GlobeProjection.of(settings.projection(), settings.metresPerBlock());
        int edge = (int) Math.floor(grid.toBlock(latitude, Math.ceil((10.5 + 180) / 360 * 16384) / 16384 * 360 - 180)[0]);
        GeoPoint home = grid.tryGeographic(edge, grid.toBlock(latitude, 10.5)[1]);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            List<Map<Long, String>> towns = new ArrayList<>();
            for (int round = 0; round < 3; round++) {
                Path own = save.resolve("world" + round % 2);
                CityEarthGenerator city = new CityEarthGenerator(1234, EarthShorelineTest.biomes, EarthSettings.at(home.latitude(), home.longitude()), world.tiles, world.cover,
                        null, null, null, null, own, false, CityEarthGenerator.Style.STREETS_V4, null, true);
                if (round < 2) {
                    var drawn = new StructureSitesTest.Drawn(city.grid(), home, 900);
                    for (int i = -400; i <= 400; i += 50) drawn.street("minor", -400, i, 400, i);
                    drawn.save(own);
                    CityFixture.fillIn(own);
                }
                int z = (int) city.grid().toBlock(home.latitude(), home.longitude())[1];
                List<int[]> windows = new ArrayList<>();
                for (int dx = -96; dx < 96; dx += 32) windows.add(new int[] {edge + dx, z - 48});
                if (round % 2 == 1) Collections.reverse(windows);
                Map<Long, String> rooms = new TreeMap<>();
                int west = 0, east = 0, lived = 0, beds = 0;
                for (int[] window : windows) for (Building b : city.nearby(window[0], window[1], 96).buildings()) {
                    if (rooms.containsKey(b.id())) continue;
                    assertEquals(CityUse.HOME, b.use());
                    if (b.rings().getFirst()[0] < edge) west++; else east++;
                    CityBuilding building = city.building(b, 1234);
                    CityRooms inside = building.rooms();
                    assertTrue(building.home || building.entered, "nobody lives in " + b.id());
                    StringBuilder all = new StringBuilder();
                    int y = building.bottom();
                    boolean bed = false;
                    for (int cz = (int) Math.floor(building.minZ) >> 4; cz <= (int) building.maxZ >> 4; cz++) for (int cx = (int) Math.floor(building.minX) >> 4; cx <= (int) building.maxX >> 4; cx++) {
                        inside.prepare(cx << 4, cz << 4, y, y + b.height() + 8);
                        for (int i = 0; i < 256; i++) {
                            var column = building.column((cx << 4) + (i & 15) + .5, (cz << 4) + (i >> 4) + .5, 1);
                            if (column != null) for (int h = 0; h < b.height() + 8; h++) {
                                var block = inside.state(column, y + h);
                                bed |= block.getBlock() instanceof net.minecraft.world.level.block.BedBlock;
                                all.append(net.minecraft.world.level.block.Block.getId(block)).append(' ');
                            }
                        }
                    }
                    if (building.door().any()) lived++;
                    if (bed) beds++;
                    rooms.put(b.id(), b.height() + ": " + all);
                }
                assertTrue(west >= 10 && east >= 10, west + " houses west and " + east + " east of the edge");
                assertEquals(rooms.size(), lived, "houses without a front door");
                assertTrue(beds >= .9 * rooms.size(), beds + " of " + rooms.size() + " have a bed");
                towns.add(rooms);
            }
            assertEquals(towns.get(0), towns.get(1));
            assertEquals(towns.get(0), towns.get(2), "another town out of its save");
        }
    }
}
