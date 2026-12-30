package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The water let through under mapped bridges, and held where a dam holds it. */
class BridgeWaterTest {
    private static final int WATER = WorldCoverSource.WATER, BUILT = WorldCoverSource.BUILT_UP, GRASS = WorldCoverSource.GRASSLAND;
    @TempDir Path folder;

    /** The land cover, with the water let through or not. */
    private record View(BridgeWater.Cover raw, BridgeWater bridges) {
        int code(double latitude, double longitude, int overview) {
            int code = raw.code(latitude, longitude, overview);
            return bridges != null && bridges.opens(latitude, longitude, overview) ? WATER : code;
        }
    }

    /** Land cover as a function of the place, in the pixels of an overview. */
    private static BridgeWater.Cover drawn(RoadlessGroundTest.Place codes) {
        BareEarth.Cover at = RoadlessGroundTest.cover(codes);
        return (latitude, longitude, overview) -> {
            double per = WorldCoverSource.PIXELS_PER_DEGREE / (double) (1 << overview);
            return at.code((Math.floor(latitude * per) + 0.5) / per, (Math.floor(longitude * per) + 0.5) / per);
        };
    }

    private static double lat(double south) { return RoadlessGroundTest.latitude(RoadlessGroundTest.Y + 0.5 + south / RoadlessGroundTest.METRES); }
    private static double lon(double east) { return (RoadlessGroundTest.X + 0.5 + east / RoadlessGroundTest.METRES) / (1 << RoadMap.ZOOM) * 360 - 180; }

    /** A river 300 m wide from north to south, and a road across it at the height of the tests' middle, {@code half} metres wide to each side in the land cover. */
    private static RoadlessGroundTest.Place river(double half) {
        return (x, z) -> Math.abs(x) > 150 ? GRASS : Math.abs(z) < half ? BUILT : WATER;
    }

    private static byte[] bridge(String kind, double south) { return RoadlessGroundTest.road("bridge", kind, -190, south, 190, south); }

    private View view(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... roads) throws IOException {
        BridgeWater.Cover raw = drawn(codes);
        return new View(raw, new BridgeWater(raw, RoadlessGroundTest.map(folder, roads), RoadlessGroundTest.tiles(heights)));
    }

    @Test void theWaterGoesThroughUnderRoadAndRailBridges() throws IOException {
        for (String kind : List.of("motorway", "rail", "path")) {
            View cover = view(river(12), (x, z) -> 5, bridge(kind, 0));
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) {
                for (double x = -100; x <= 100; x += 20) for (double z = -30; z <= 30; z += 5)
                    assertEquals(WATER, cover.code(lat(z), lon(x), overview), kind + " at " + x + ", " + z + ", overview " + overview);
                assertEquals(GRASS, cover.code(lat(0), lon(230), overview), "the bank stays");
            }
        }
    }

    @Test void theDecksOfAWideCrossingAreOpenedTogether() throws IOException {
        View cover = view(river(45), (x, z) -> 5, bridge("motorway", -35), bridge("motorway", 0), bridge("rail", 35));
        for (double z = -60; z <= 60; z += 5) assertEquals(WATER, cover.code(lat(z), lon(10), 0), "at " + z);
    }

    @Test void aDamMappedAsABridgeHoldsItsWater() throws IOException {
        // The water stands 12 m higher to the north.
        View cover = view(river(12), (x, z) -> z < 0 ? 40 : 28, bridge("primary", 0));
        BridgeWater.Cover raw = drawn(river(12));
        assertEquals(BUILT, cover.code(lat(0), lon(0), 0));
        for (int overview = 0; overview <= 2; overview++) for (double x = -140; x <= 140; x += 20) for (double z = -40; z <= 40; z += 5)
            assertEquals(raw.code(lat(z), lon(x), overview), cover.code(lat(z), lon(x), overview), x + ", " + z + ", overview " + overview);
    }

    @Test void landWithoutABridgeStays() throws IOException {
        View cover = view(river(12), (x, z) -> 5, RoadlessGroundTest.road("", "motorway", -190, 0, 190, 0));
        BridgeWater.Cover raw = drawn(river(12));
        for (double x = -200; x <= 200; x += 25) for (double z = -40; z <= 40; z += 5)
            assertEquals(raw.code(lat(z), lon(x), 0), cover.code(lat(z), lon(x), 0));
        // A bridge over land leaves the land.
        cover = view((x, z) -> Math.abs(z) < 12 ? BUILT : GRASS, (x, z) -> 5, bridge("motorway", 0));
        assertEquals(BUILT, cover.code(lat(0), lon(0), 0));
    }
}
