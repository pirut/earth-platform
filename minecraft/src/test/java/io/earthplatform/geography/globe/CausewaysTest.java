package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which strips of land with a road are fill that goes, and which hold water back or are natural and stay. */
class CausewaysTest {
    private static final int WATER = WorldCoverSource.WATER, GRASS = WorldCoverSource.GRASSLAND;
    private static final RoadlessGroundTest.Place LOW = (x, z) -> Math.abs(z) < 30 ? 3 : 0;
    @TempDir Path folder;
    private int worlds;

    /** A road from west to east along a strip some metres wide, with water past it. */
    private static RoadlessGroundTest.Place strip(double wide, int land) { return (x, z) -> Math.abs(z) < wide / 2 ? land : WATER; }

    private static byte[] water(String kind, int id, double north, double south) {
        int a = RoadlessGroundTest.unit(north), b = RoadlessGroundTest.unit(south);
        return CityFixture.water(kind, id, -64, a, 4160, a, 4160, b, -64, b);
    }
    private static final byte[] SEA = water("ocean", 0, -3000, 3000), LAKE = water("lake", 7, -3000, 3000),
            NORTH = water("ocean", 0, -3000, 0), SOUTH = water("lake", 7, 0, 3000), OTHER = water("lake", 8, -3000, 0);
    private static byte[] road(String brunnel, String kind, double from, double to) { return RoadlessGroundTest.road(brunnel, kind, from, 0, to, 0); }
    private static final byte[] ROAD = road("", "primary", -2500, 2500);

    private static double lat(double south) { return RoadlessGroundTest.latitude(RoadlessGroundTest.Y + 0.5 + south / RoadlessGroundTest.METRES); }
    private static double lon(double east) { return (RoadlessGroundTest.X + 0.5 + east / RoadlessGroundTest.METRES) / (1 << RoadMap.ZOOM) * 360 - 180; }

    private BridgeWater bridges(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException {
        BareEarth.Cover at = RoadlessGroundTest.cover(codes);
        BridgeWater.Cover raw = (latitude, longitude, overview) -> {
            double per = WorldCoverSource.PIXELS_PER_DEGREE / (double) (1 << overview);
            return at.code((Math.floor(latitude * per) + 0.5) / per, (Math.floor(longitude * per) + 0.5) / per);
        };
        return new BridgeWater(raw, RoadlessGroundTest.map(folder.resolve("world" + worlds++), map), RoadlessGroundTest.tiles(heights));
    }

    private void goes(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException { all(true, codes, heights, map); }
    private void stays(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException { all(false, codes, heights, map); }

    private void all(boolean opens, RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException {
        BridgeWater bridges = bridges(codes, heights, map);
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -1500; x <= 1500; x += 50)
            assertEquals(opens, bridges.opens(lat(0), lon(x), overview), "at " + x + ", overview " + overview);
    }

    @Test void fillThroughTheSeaOrOneLakeGoes() throws IOException {
        goes(strip(60, GRASS), LOW, SEA, ROAD);
        goes(strip(60, WorldCoverSource.BUILT_UP), LOW, LAKE, road("", "rail", -2500, 2500));
        goes(strip(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 303 : 300, LAKE, ROAD);
        // The surveys may have the sea's floor on one side.
        goes(strip(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 3 : z < 0 ? -6 : 0, SEA, ROAD);
    }

    @Test void dykesAndDamsStay() throws IOException {
        stays(strip(60, GRASS), LOW, NORTH, SOUTH, ROAD); // the Afsluitdijk
        stays(strip(60, GRASS), LOW, OTHER, SOUTH, ROAD); // between two lakes
        stays(strip(60, GRASS), LOW, SOUTH, ROAD); // a lake, and water on the other side that the map does not name
        stays(strip(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 3 : z < 0 ? 1 : 0, LAKE, ROAD); // the halves of the Great Salt Lake
        stays(strip(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 7 : 0, SEA, ROAD); // as high as only a sea dyke is
    }

    @Test void theSluicesOfADykeStayShut() throws IOException {
        byte[][] road = {road("", "motorway", -2500, -60), road("bridge", "motorway", -60, 60), road("", "motorway", 60, 2500)};
        stays(strip(60, GRASS), LOW, NORTH, SOUTH, road[0], road[1], road[2]);
        // With the same sea on both sides that is a causeway and its bridge.
        goes(strip(60, GRASS), LOW, SEA, road[0], road[1], road[2]);
        // And a bridge between two lakes with no dyke is a bridge.
        BridgeWater bridges = bridges((x, z) -> Math.abs(x) > 60 ? GRASS : Math.abs(z) < 12 ? WorldCoverSource.BUILT_UP : WATER, (x, z) -> 0, OTHER, SOUTH, road[1]);
        assertTrue(bridges.opens(lat(0), lon(0), 0));
    }

    @Test void naturalLandStays() throws IOException {
        stays(strip(300, GRASS), LOW, SEA, ROAD); // a barrier island
        for (int code : new int[] {WorldCoverSource.MANGROVES, WorldCoverSource.WETLAND, WorldCoverSource.TREE_COVER, WorldCoverSource.BARE})
            stays(strip(80, code), LOW, SEA, ROAD); // a key, a spit
        stays(strip(60, GRASS), LOW, SEA, road("", "track", -2500, 2500)); // no road of note
        stays(strip(60, GRASS), LOW, SEA, road("tunnel", "motorway", -2500, 2500));
    }

    @Test void onlyTheFillBetweenIslandsGoes() throws IOException {
        BridgeWater bridges = bridges((x, z) -> Math.abs(z) < (Math.abs(x) < 400 ? 250 : 30) ? GRASS : WATER, LOW, SEA, ROAD);
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) {
            for (double x = -300; x <= 300; x += 50) assertFalse(bridges.opens(lat(0), lon(x), overview), "the island at " + x);
            for (double x = 600; x <= 1500; x += 50) assertTrue(bridges.opens(lat(0), lon(x), overview) && bridges.opens(lat(0), lon(-x), overview), "the fill at " + x);
        }
    }

    @Test void aCarParkOnTheFillGoesWithIt() throws IOException {
        goes((x, z) -> Math.abs(z) < (Math.abs(x) < 40 ? 85 : 30) ? GRASS : WATER, LOW, SEA, ROAD);
    }

    /** The quick look that spares ordinary land the full one never hides a place, some metres off as the land cover's warp has it. */
    @Test void theQuickLookMissesNothing() throws IOException {
        BridgeWater bridges = bridges(strip(60, GRASS), LOW, SEA, ROAD);
        int open = 0, quick = 0;
        for (double x = -4200; x <= 4200; x += 20) for (double z = -600; z <= 600; z += 20) for (int overview = 0; overview <= 2; overview++) {
            if (!bridges.mayOpen(lat(z), lon(x), overview)) quick++;
            if (!bridges.opens(lat(z), lon(x), overview)) continue;
            open++;
            for (int k = 0; k < 4; k++) assertTrue(bridges.mayOpen(lat(z + (k < 2 ? -10 : 10)), lon(x + (k % 2 == 0 ? -10 : 10)), overview), "at " + x + ", " + z);
        }
        assertTrue(open > 1000, "opened " + open);
        assertTrue(quick > 30_000, "spared " + quick);
    }

    @Test void theAnswerIsTheSameWhoeverAsksFirst() throws Exception {
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(z) < 30 + 60 * Math.sin(x / 200) ? GRASS : WATER;
        BridgeWater one = bridges(codes, LOW, SEA, ROAD), other = bridges(codes, LOW, SEA, ROAD);
        List<double[]> places = new ArrayList<>();
        for (double x = -2400; x <= 2400; x += 60) for (double z = -90; z <= 90; z += 15) for (int overview = 0; overview <= 2; overview++) places.add(new double[] {lat(z), lon(x), overview});
        boolean[] answers = new boolean[places.size()];
        for (int k = 0; k < answers.length; k++) answers[k] = one.opens(places.get(k)[0], places.get(k)[1], (int) places.get(k)[2]);
        List<Callable<Void>> asks = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            int from = t;
            asks.add(() -> {
                for (int k = answers.length - 1 - from; k >= 0; k -= 8) assertEquals(answers[k], other.opens(places.get(k)[0], places.get(k)[1], (int) places.get(k)[2]));
                return null;
            });
        }
        try (var pool = Executors.newFixedThreadPool(8)) { for (var done : pool.invokeAll(asks)) done.get(); }
    }
}
