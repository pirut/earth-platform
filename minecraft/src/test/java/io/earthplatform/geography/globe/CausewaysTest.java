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
    private static final int WATER = WorldCoverSource.WATER, GRASS = WorldCoverSource.GRASSLAND, BUILT = WorldCoverSource.BUILT_UP, TREES = WorldCoverSource.TREE_COVER,
            BARE = WorldCoverSource.BARE, WETLAND = WorldCoverSource.WETLAND;
    private static final RoadlessGroundTest.Place LOW = (x, z) -> Math.abs(z) < 30 ? 3 : 0;
    @TempDir Path folder;
    private int worlds;

    /** A strip some metres wide from west to east, of one kind of land, with water past it. */
    private static RoadlessGroundTest.Place strip(double wide, int land) { return (x, z) -> Math.abs(z) < wide / 2 ? land : WATER; }

    /** Fill as the land cover has it: the road's own pixels built-up, and other land to each side. */
    private static RoadlessGroundTest.Place fill(double wide, int sides) { return (x, z) -> Math.abs(z) < 14 ? BUILT : Math.abs(z) < wide / 2 ? sides : WATER; }

    /** A strip across which kinds of land follow each other from north to south in some shares, beginning {@code north} metres from the road. */
    private static RoadlessGroundTest.Place shares(double north, double wide, double... kinds) {
        return (x, z) -> {
            double at = (z - north) / wide;
            if (at < 0 || at >= 1) return WATER;
            for (int k = 0; k < kinds.length; k += 2) if ((at -= kinds[k + 1]) < 0) return kinds[k];
            return kinds[kinds.length - 2];
        };
    }

    private static byte[] water(String kind, int id, double north, double south) {
        int a = RoadlessGroundTest.unit(north), b = RoadlessGroundTest.unit(south);
        return CityFixture.water(kind, id, -64, a, 4160, a, 4160, b, -64, b);
    }
    private static final byte[] SEA = water("ocean", 0, -3400, 3400), LAKE = water("lake", 7, -3400, 3400),
            NORTH = water("ocean", 0, -3400, 0), SOUTH = water("lake", 7, 0, 3400), OTHER = water("lake", 8, -3400, 0);

    /** An area of the map, in metres from the middle. */
    private static byte[] area(String layer, String kind, double west, double north, double east, double south) {
        int w = RoadlessGroundTest.unit(west), n = RoadlessGroundTest.unit(north), e = RoadlessGroundTest.unit(east), s = RoadlessGroundTest.unit(south);
        return CityFixture.layer(layer, 3, new String[] {"class", kind}, new int[] {w, n, e, n, e, s, w, s});
    }
    private static byte[] road(String brunnel, String kind, double from, double to) { return RoadlessGroundTest.road(brunnel, kind, from, 0, to, 0); }

    /** A road from end to end, and one that runs on into a bridge over the water, past the places the tests look at. */
    private static final byte[] ALONE = road("", "primary", -2500, 2500), ROAD = bridged("primary");
    private static byte[] bridged(String kind) { return CityFixture.join(road("", kind, -2500, 1700), road("bridge", kind, 1700, 1900), road("", kind, 1900, 2500)); }

    private static double lat(double south) { return RoadlessGroundTest.latitude(RoadlessGroundTest.Y + 0.5 + south / RoadlessGroundTest.METRES); }
    private static double lon(double east) { return (RoadlessGroundTest.X + 0.5 + east / RoadlessGroundTest.METRES) / (1 << RoadMap.ZOOM) * 360 - 180; }

    private static BridgeWater.Cover pixels(BareEarth.Cover at) {
        return (latitude, longitude, overview) -> {
            double per = WorldCoverSource.PIXELS_PER_DEGREE / (double) (1 << overview);
            return at.code((Math.floor(latitude * per) + 0.5) / per, (Math.floor(longitude * per) + 0.5) / per);
        };
    }

    private BridgeWater bridges(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException { return bridges(codes, heights, new int[0][], map); }

    private BridgeWater bridges(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, int[][] houses, byte[]... map) throws IOException {
        return new BridgeWater(pixels(RoadlessGroundTest.cover(codes)), RoadlessGroundTest.map(folder.resolve("world" + worlds++), houses, map), RoadlessGroundTest.tiles(heights));
    }

    private void goes(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException { all(true, bridges(codes, heights, map)); }
    private void stays(RoadlessGroundTest.Place codes, RoadlessGroundTest.Place heights, byte[]... map) throws IOException { all(false, bridges(codes, heights, map)); }

    private static void all(boolean opens, BridgeWater bridges) {
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -1500; x <= 1500; x += 50)
            assertEquals(opens, bridges.opens(lat(0), lon(x), overview), "at " + x + ", overview " + overview);
    }

    /** For {@link HarborWalls}: works and ports stand on walls, homes do not. */
    @Test void theMapTellsHomesFromWorks() throws IOException {
        BridgeWater map = bridges(fill(60, GRASS), LOW, SEA, ROAD, area("landuse", "residential", -500, -40, 0, 40), area("landuse", "industrial", 0, -40, 500, 40));
        assertTrue(map.homes(lat(0), lon(-250)));
        assertFalse(map.homes(lat(0), lon(250)), "a port");
        assertFalse(map.homes(lat(200), lon(-250)), "the water beside them");
        byte[] homes = area("landuse", "residential", -500, -40, 0, 40);
        assertTrue(bridges(fill(60, GRASS), LOW, SEA, homes).homes(lat(0), lon(-250)), "a tile without roads has them, too");
        assertTrue(bridges(fill(60, GRASS), LOW, homes).homes(lat(0), lon(-250)), "and one with nothing else");
    }

    @Test void fillThroughTheSeaOrOneLakeGoes() throws IOException {
        goes(fill(60, GRASS), LOW, SEA, ROAD);
        goes(strip(60, BUILT), LOW, LAKE, bridged("rail"));
        goes(fill(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 303 : 300, LAKE, ROAD);
        // The surveys may have the sea's floor on one side.
        goes(fill(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 3 : z < 0 ? -6 : 0, SEA, ROAD);
    }

    /** The NASA Causeway as measured: 60 to 70 m wide, 0.55 built-up, 2.2 m high, in a wildlife refuge; and Florida's others alike without one. */
    @Test void theCausewaysOfFloridaGo() throws IOException {
        RoadlessGroundTest.Place nasa = shares(-35, 70, GRASS, 0.2, BUILT, 0.6, GRASS, 0.2), high = (x, z) -> Math.abs(z) < 35 ? 2.2 : 0;
        goes(nasa, high, SEA, ROAD);
        goes(nasa, high, SEA, ROAD, area("park", "wildlife_refuge", -2500, -40, 2500, 40));
        // A refuge for the birds on the water round it is not the strip's own, however little is built.
        goes(fill(70, GRASS), high, SEA, ROAD, area("park", "wildlife_refuge", -2500, -2000, 2500, 2000));
        goes(nasa, high, SEA, ROAD, area("landuse", "suburb", -2500, -2000, 2500, 2000));
        // A toll house and a kiosk.
        all(true, bridges(nasa, high, new int[][] {house(-800, 10), house(700, -12)}, SEA, ROAD));
    }

    /** A strip 80 m wide of mown grass, the road's own pixels built-up along some of it, and some pixels beside it wild. */
    private static RoadlessGroundTest.Place mown(double built, double wild) {
        return (x, z) -> {
            if (Math.abs(z) >= 40) return WATER;
            double along = (x + 10_000) % 400 / 400;
            return Math.abs(z) < 19 ? along < built ? BUILT : GRASS : along < wild ? TREES : GRASS;
        };
    }

    /** The Memorial Causeway of Clearwater, Florida, as measured: 75 m wide, a hair under 0.3 built-up, 0.09 wild, the rest mown grass. */
    @Test void clearwatersMemorialCausewayGoes() throws IOException {
        RoadlessGroundTest.Place high = (x, z) -> Math.abs(z) < 40 ? 2 : 0;
        goes(mown(0.6, 0.15), high, SEA, ROAD);
        // Not where more of it is wild, where less of it is built-up, or without a bridge in line.
        stays(mown(0.6, 0.6), high, SEA, ROAD);
        stays(mown(0.48, 0.15), high, SEA, ROAD);
        stays(mown(0.6, 0.15), high, SEA, ALONE);
    }

    /** The spit of Notsuke, Japan: 75 m wide, low, 0.23 built-up and only 0.12 wild by its thin grass; no bridge, but it would stay with one. */
    @Test void notsukeStays() throws IOException {
        RoadlessGroundTest.Place spit = mown(0.48, 0.22), high = (x, z) -> Math.abs(z) < 40 ? 2 : 0;
        stays(spit, high, SEA, ALONE);
        stays(spit, high, SEA, ROAD);
    }

    private static int[] house(double x, double z) { return new int[] {RoadlessGroundTest.unit(x), RoadlessGroundTest.unit(z)}; }

    /**
     * Casey Key, Florida, as measured: 88 m from the gulf to the bay, 0.61 to 0.67 built-up, people's homes along 0.8 of the road, no bridge
     * in line with it.
     */
    @Test void caseyKeyStays() throws IOException {
        RoadlessGroundTest.Place key = shares(-34, 88, TREES, 0.15, BUILT, 0.66, TREES, 0.07, GRASS, 0.05, BARE, 0.07), high = (x, z) -> z > -34 && z < 54 ? 3.7 : 0;
        byte[] homes = area("landuse", "residential", -2500, -40, 1200, 60);
        stays(key, high, SEA, ALONE, homes);
        // Each of these alone keeps it, too: that there is no bridge, the homes, and the houses where nobody mapped the land's use.
        stays(key, high, SEA, ALONE);
        stays(key, high, SEA, ROAD, homes);
        int[][] houses = new int[40][];
        for (int k = 0; k < houses.length; k++) houses[k] = house(-1900 + 90 * k, k % 2 == 0 ? 30 : -20);
        all(false, bridges(key, high, houses, SEA, ROAD));
        goes(key, high, SEA, ROAD);
    }

    /** The tombolo of Nahant, Massachusetts: 115 m wide with the road 48 m off its middle, a reserve, over 0.4 of it a beach on the map, no bridge. */
    @Test void nahantStays() throws IOException {
        RoadlessGroundTest.Place neck = shares(-10, 115, BUILT, 0.37, GRASS, 0.26, BARE, 0.37), high = (x, z) -> z > -10 && z < 105 ? 3.8 : 0;
        byte[] reserve = area("park", "protected_area", -2500, -15, 2500, 110), beach = area("landcover", "sand", -2500, -5, -100, 110);
        stays(neck, high, SEA, ALONE, reserve, beach);
        stays(neck, high, SEA, ALONE);
        stays(neck, high, SEA, ROAD, reserve);
        stays(neck, high, SEA, ROAD, beach);
    }

    /** State Beach, Massachusetts: 90 m wide, a bridge over the inlet at each end, hardly built-up, sand and grass, a conservation area. */
    @Test void stateBeachStays() throws IOException {
        RoadlessGroundTest.Place beach = shares(-27, 90, GRASS, 0.24, BUILT, 0.14, GRASS, 0.2, BARE, 0.42), high = (x, z) -> z > -27 && z < 63 ? 1.8 : 0;
        byte[] road = CityFixture.join(road("", "primary", -2500, -1900), road("bridge", "primary", -1900, -1800), road("", "primary", -1800, 1800), road("bridge", "primary", 1800, 1900));
        stays(beach, high, SEA, road, area("park", "conservation", -2000, -30, 1000, 70));
        stays(beach, high, SEA, road);
    }

    /** Pea Island, North Carolina: a barrier island whose road runs straight on to a bridge over the inlet, 110 m wide by it and 300 farther off. */
    @Test void peaIslandStays() throws IOException {
        RoadlessGroundTest.Place island = (x, z) -> {
            double half = 55 + 95 * Math.clamp((1300 - x) / 2000, 0, 1);
            return Math.abs(z) >= half || x > 1700 ? WATER : Math.abs(z) < 9 ? BUILT : z > half - 40 ? BARE : z < 30 - half ? WETLAND : GRASS;
        };
        stays(island, (x, z) -> island.at(x, z) == WATER ? 0 : 2.5, SEA, ROAD, area("park", "wildlife_refuge", -2500, -160, 1700, 160));
        stays(island, (x, z) -> island.at(x, z) == WATER ? 0 : 2.5, SEA, ROAD);
    }

    /** Islands 100 m wide and 2.5 m high, whatever grows on them. */
    @Test void narrowIslandsStay() throws IOException {
        RoadlessGroundTest.Place high = (x, z) -> Math.abs(z) < 50 ? 2.5 : 0;
        for (int code : new int[] {GRASS, WorldCoverSource.SHRUBLAND, WorldCoverSource.MOSS_AND_LICHEN, WorldCoverSource.CROPLAND, BUILT, BARE, TREES}) {
            stays(strip(100, code), high, SEA, ALONE);
            if (code != BUILT) stays((x, z) -> Math.abs(z) < 10 ? BUILT : strip(100, code).at(x, z), high, SEA, ROAD);
        }
        stays(strip(100, BUILT), high, SEA, ROAD, area("landuse", "residential", -2500, -50, 2500, 50));
    }

    @Test void everyEvidenceIsNeeded() throws IOException {
        goes(fill(60, GRASS), LOW, SEA, ROAD);
        stays(fill(60, GRASS), LOW, SEA, ALONE);
        // A bridge that is not in line, one a way off, and one over other water.
        stays(fill(60, GRASS), LOW, SEA, ALONE, RoadlessGroundTest.road("bridge", "primary", 1700, 0, 1700, 200));
        stays(fill(60, GRASS), LOW, SEA, ALONE, RoadlessGroundTest.road("bridge", "primary", 1700, 150, 1900, 150));
        stays((x, z) -> x > 1650 ? WATER : fill(60, GRASS).at(x, z), LOW, CityFixture.water("ocean", 0, -64, RoadlessGroundTest.unit(-3400), RoadlessGroundTest.unit(1650), RoadlessGroundTest.unit(-3400), RoadlessGroundTest.unit(1650), RoadlessGroundTest.unit(3400), -64, RoadlessGroundTest.unit(3400)), ROAD);
        // Homes, works, graves, a beach; a park of its own where less than half is the road's.
        for (String kind : List.of("residential", "industrial", "cemetery")) stays(fill(60, GRASS), LOW, SEA, ROAD, area("landuse", kind, -2500, -32, 0, 32));
        stays(fill(60, GRASS), LOW, SEA, ROAD, area("landcover", "sand", -2500, -32, 0, 32));
        stays(fill(70, GRASS), LOW, SEA, ROAD, area("park", "nature_reserve", -2500, -38, 2500, 38));
        // Less built-up than any fill measured, or a third and more of it wild.
        stays((x, z) -> Math.abs(z) < 7 ? BUILT : strip(90, GRASS).at(x, z), LOW, SEA, ROAD);
        for (int code : new int[] {WorldCoverSource.MANGROVES, WETLAND, TREES, BARE}) stays(fill(80, code), LOW, SEA, ROAD);
        all(false, bridges(fill(60, GRASS), LOW, java.util.stream.IntStream.range(0, 14).mapToObj(k -> house(-1900 + 250 * k, 20)).toArray(int[][]::new), SEA, ROAD));
        stays(fill(60, GRASS), LOW, SEA, CityFixture.join(road("", "track", -2500, 1700), road("bridge", "track", 1700, 1900))); // no road of note
        stays(fill(60, GRASS), LOW, SEA, CityFixture.join(road("tunnel", "motorway", -2500, 1700), road("bridge", "motorway", 1700, 1900)));
    }

    /** Whoever cannot have the tile beside it, or its buildings, leaves the strip, and the ground is known to lack something. */
    @Test void aStripIsLeftWhereTheMapLacksWhatWouldTell() throws IOException {
        Path world = folder.resolve("lacking");
        RoadlessGroundTest.map(world, SEA, ROAD);
        for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++)
            java.nio.file.Files.delete(world.resolve("roads").resolve(CitySource.ID).resolve("buildings/" + (RoadlessGroundTest.X * 4 + i) + "/" + (RoadlessGroundTest.Y * 4 + j) + ".mvt.gz"));
        RoadMap map = new RoadMap(world, false);
        all(false, new BridgeWater(pixels(RoadlessGroundTest.cover(fill(60, GRASS))), map, RoadlessGroundTest.tiles(LOW)));
        assertTrue(map.lacksAny());
        assertTrue(map.lacking(lat(0), lon(0)));
        assertFalse(map.lacking(lat(0), lon(12_000)));
    }

    /** Of a strip that runs over the edge of a tile that is lacking the rest is not judged by itself, though its own part looks like fill. */
    @Test void aStripWithAPartMissingStays() throws IOException {
        double edge = RoadlessGroundTest.METRES / 2;
        RoadlessGroundTest.Place codes = (x, z) -> x < edge ? fill(60, GRASS).at(x, z) : strip(60, TREES).at(x, z);
        for (boolean whole : new boolean[] {true, false}) {
            Path world = folder.resolve("part" + whole);
            RoadFixture.atSea(world, new Object[] {"bridge", "primary", lat(0), lon(edge - 2200), lat(0), lon(edge - 2000)}, new Object[] {"", "primary", lat(0), lon(edge - 2000), lat(0), lon(edge + 2000)});
            if (!whole) java.nio.file.Files.delete(world.resolve("roads").resolve(CitySource.ID).resolve((RoadlessGroundTest.X + 1) + "/" + RoadlessGroundTest.Y + ".mvt.gz"));
            RoadMap map = new RoadMap(world, false);
            BridgeWater bridges = new BridgeWater(pixels(RoadlessGroundTest.cover(codes)), map, RoadlessGroundTest.tiles(LOW));
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = edge - 1900; x < edge - 100; x += 50) assertFalse(bridges.opens(lat(0), lon(x), overview), "at " + x + (whole ? "" : ", a tile missing"));
            assertEquals(!whole, map.lacking(lat(0), lon(edge - 1500)));
        }
    }

    /** Strips run on over every half degree of latitude, and over the line where the days change. */
    @Test void aStripIsOneWhereverItLies() throws IOException {
        double per = 2 * Math.PI * MercatorGrid.RADIUS / 360;
        for (double[] at : new double[][] {{28.5, -80.7, 90}, {25.5, -80.7, 90}, {52.5, 4.1, 90}, {28.5, -80.7, 80}, {-16.8, 180, 0}, {51.9, 180, 20}, {28.3, 180, 90}}) {
            double latitude = at[0], longitude = at[1], shrink = per * Math.cos(Math.toRadians(latitude)), east = Math.cos(Math.toRadians(at[2])), north = Math.sin(Math.toRadians(at[2]));
            BareEarth.Cover cover = (la, lo) -> {
                double x = lo - longitude;
                x -= 360 * Math.rint(x / 360);
                double off = Math.abs((la - latitude) * per * east - x * shrink * north);
                return off < 14 ? BUILT : off < 30 ? GRASS : WATER;
            };
            double[] marks = {-1700, 1500, 1700, 2000};
            Object[][] road = new Object[3][];
            for (int k = 0; k < 3; k++) road[k] = new Object[] {k == 1 ? "bridge" : "", "primary", latitude + marks[k] * north / per, longitude + marks[k] * east / shrink, latitude + marks[k + 1] * north / per, longitude + marks[k + 1] * east / shrink};
            RoadMap map = RoadFixture.atSea(folder.resolve("world" + worlds++), road);
            BridgeWater bridges = new BridgeWater(pixels(cover), map, (zoom, x, y) -> new float[256 * 256]);
            for (int overview = 0; overview <= 1; overview++) for (double along = -1600; along <= 1400; along += 10)
                assertTrue(bridges.opens(latitude + along * north / per, longitude + along * east / shrink, overview), along + " m along at " + latitude + ", " + longitude + ", overview " + overview);
            assertFalse(map.lacksAny(), "asks for a place far off at " + latitude + ", " + longitude);
        }
    }

    /** An island beside fill, across open water and with a road of its own, is not taken for the fill's good reasons. */
    @Test void aNeighbourWithARoadOfItsOwnIsJudgedByItself() throws IOException {
        RoadlessGroundTest.Place codes = (x, z) -> z > 105 && z < 185 ? z < 135 ? TREES : z < 152 ? BUILT : GRASS : strip(56, BUILT).at(x, z), high = (x, z) -> codes.at(x, z) == WATER ? 0 : 2.5;
        byte[] island = RoadlessGroundTest.road("", "primary", -2500, 145, 1600, 145);
        BridgeWater bridges = bridges(codes, high, SEA, ROAD, island);
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -1500; x <= 1500; x += 50) {
            assertTrue(bridges.opens(lat(0), lon(x), overview), "the fill at " + x);
            for (double z = 125; z <= 165; z += 10) assertFalse(bridges.opens(lat(z), lon(x), overview), "the island at " + x + ", " + z + ", overview " + overview);
        }
        // Two ways on one bank are one strip, and a road made of many pieces is one road.
        goes(fill(80, GRASS), LOW, SEA, ROAD, RoadlessGroundTest.road("", "primary", -2500, 22, 1700, 22));
        byte[] pieces = CityFixture.join(road("bridge", "primary", 1700, 1900));
        for (double x = -2500; x < 1700; x += 60) pieces = CityFixture.join(pieces, road("", x % 120 == 20 ? "primary" : "secondary", x, Math.min(1700, x + 60)));
        goes(fill(60, GRASS), LOW, SEA, pieces);
    }

    /** Houses count wherever they stand on the strip, also over the edge of the fine tile its road runs in; and once, though both tiles have them. */
    @Test void housesOverATilesEdgeCountAndCountOnce() throws IOException {
        // The middle of the test's tile is where fine tiles meet; the road runs 10 m off it.
        byte[] road = CityFixture.join(RoadlessGroundTest.road("", "primary", -2500, -10, 1700, -10), RoadlessGroundTest.road("bridge", "primary", 1700, -10, 1900, -10));
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(z + 10) < 22 ? BUILT : strip(80, GRASS).at(x, z + 10);
        all(false, bridges(codes, LOW, java.util.stream.IntStream.range(0, 20).mapToObj(k -> house(-1900 + 180 * k, 22)).toArray(int[][]::new), SEA, road));
        all(true, bridges(codes, LOW, java.util.stream.IntStream.range(0, 7).mapToObj(k -> house(-1900 + 500 * k, 5)).toArray(int[][]::new), SEA, road));
    }

    @Test void dykesAndDamsStay() throws IOException {
        stays(fill(60, GRASS), LOW, NORTH, SOUTH, ROAD); // the Afsluitdijk
        stays(fill(60, GRASS), LOW, OTHER, SOUTH, ROAD); // between two lakes
        stays(fill(60, GRASS), LOW, SOUTH, ROAD); // a lake, and water on the other side that the map does not name
        stays(fill(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 3 : z < 0 ? 1 : 0, LAKE, ROAD); // the halves of the Great Salt Lake
        stays(fill(60, GRASS), (x, z) -> Math.abs(z) < 30 ? 7 : 0, SEA, ROAD); // as high as only a sea dyke is
    }

    @Test void theSluicesOfADykeStayShut() throws IOException {
        byte[] road = CityFixture.join(road("", "motorway", -2500, -60), road("bridge", "motorway", -60, 60), road("", "motorway", 60, 2500));
        stays(fill(60, GRASS), LOW, NORTH, SOUTH, road);
        // With the same sea on both sides that is a causeway and its bridge.
        goes(fill(60, GRASS), LOW, SEA, road);
        // Between two lakes it is a sluice or a lock, with a dyke or without one.
        BridgeWater bridges = bridges((x, z) -> Math.abs(x) > 60 ? GRASS : Math.abs(z) < 12 ? BUILT : WATER, (x, z) -> 0, OTHER, SOUTH, road("bridge", "motorway", -60, 60));
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) assertFalse(bridges.opens(lat(0), lon(0), overview));
        // Over one lake it is a bridge.
        bridges = bridges((x, z) -> Math.abs(x) > 60 ? GRASS : Math.abs(z) < 12 ? BUILT : WATER, (x, z) -> 0, LAKE, road("bridge", "motorway", -60, 60));
        assertTrue(bridges.opens(lat(0), lon(0), 0));
    }

    /** Neither the length of a dyke nor an edge between two tiles of the map says that its bridge lets water through. */
    @Test void shortDykesAndThoseOverATilesEdgeStayShut() throws IOException {
        for (double middle : new double[] {0, RoadlessGroundTest.METRES / 2}) for (double half : new double[] {120, 900}) {
            // A bridge 120 m long in a dyke, with a lake that stands a metre higher to its north.
            RoadlessGroundTest.Place codes = (x, z) -> Math.abs(x - middle) > half ? GRASS : Math.abs(z) < 30 ? (Math.abs(z) < 14 ? BUILT : GRASS) : WATER;
            RoadlessGroundTest.Place heights = (x, z) -> Math.abs(x - middle) > half || Math.abs(z) < 30 ? 3 : z < 0 ? 1 : 0;
            Object[][] waters = {{"lake", 7, lat(-3000), lon(middle - half), lat(0), lon(middle + half)}, {"ocean", 0, lat(0), lon(middle - half), lat(3000), lon(middle + half)}};
            Object[][] road = {{"", "primary", lat(0), lon(middle - 2000), lat(0), lon(middle - 60)}, {"bridge", "primary", lat(0), lon(middle - 60), lat(0), lon(middle + 60)},
                    {"", "primary", lat(0), lon(middle + 60), lat(0), lon(middle + 2000)}};
            BridgeWater bridges = new BridgeWater(pixels(RoadlessGroundTest.cover(codes)), RoadFixture.map(folder.resolve("world" + worlds++), waters, road), RoadlessGroundTest.tiles(heights));
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -half; x <= half; x += 10) for (double z = -25; z <= 25; z += 5)
                assertFalse(bridges.opens(lat(z), lon(middle + x), overview), "at " + x + ", " + z + " of the dyke of " + half + " round " + middle + ", overview " + overview);
        }
    }

    /** A causeway that crosses the edge between two tiles of the map aslant goes whole. */
    @Test void noWedgeStaysWhereATilesEdgeIsCrossedAslant() throws IOException {
        for (double[] crossing : new double[][] {{28, 30}, {28, 5}, {45, 45}, {56, 15}, {-56, 60}}) {
            double per = 2 * Math.PI * MercatorGrid.RADIUS / 360, tiles = 1 << RoadMap.ZOOM, turn = Math.toRadians(crossing[1]);
            double latitude = RoadlessGroundTest.latitude(Math.floor(RoadMap.row(crossing[0]) * tiles)), longitude = (Math.floor((10 + 180) / 360.0 * tiles) + 0.4) / tiles * 360 - 180;
            double shrink = per * Math.cos(Math.toRadians(latitude)), east = Math.cos(turn), north = Math.sin(turn);
            java.util.function.DoubleFunction<Object[]> at = along -> new Object[] {latitude + along * north / per, longitude + along * east / shrink};
            BareEarth.Cover cover = (la, lo) -> {
                double off = Math.abs((la - latitude) * per * east - (lo - longitude) * shrink * north);
                return off < 14 ? BUILT : off < 45 ? GRASS : WATER;
            };
            List<Object[]> road = new ArrayList<>();
            double[] marks = {-2200, 1500, 1700, 2200};
            for (int k = 0; k < 3; k++) {
                Object[] a = at.apply(marks[k]), b = at.apply(marks[k + 1]);
                road.add(new Object[] {k == 1 ? "bridge" : "", "primary", a[0], a[1], b[0], b[1]});
            }
            BridgeWater bridges = new BridgeWater(pixels(cover), RoadFixture.atSea(folder.resolve("world" + worlds++), road.toArray(Object[][]::new)), (zoom, x, y) -> new float[256 * 256]);
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) {
                int stays = 0, land = 0;
                double pixel = 1.0 * (1 << overview) / WorldCoverSource.PIXELS_PER_DEGREE;
                for (double along = -1900; along <= 1400; along += 7) for (double off = -60; off <= 60; off += 5) {
                    double la = (Math.floor((latitude + (along * north + off * east) / per) / pixel) + 0.5) * pixel, lo = (Math.floor((longitude + (along * east - off * north) / shrink) / pixel) + 0.5) * pixel;
                    if (pixels(cover).code(la, lo, overview) == WATER) continue;
                    land++;
                    if (!bridges.opens(la, lo, overview)) stays++;
                }
                assertTrue(land > 5000);
                // A coarse pixel at the rim is land for the test by its middle, and may be mostly sea.
                assertTrue(stays <= (overview == 0 ? 0 : 0.03 * land), stays + " of " + land + " stay at latitude " + crossing[0] + ", " + crossing[1] + " degrees, overview " + overview);
            }
        }
    }

    /** Land across a little water from the strip is an island of its own. */
    @Test void anIslandBesideTheStripStays() throws IOException {
        for (double gap : new double[] {25, 42, 55, 61}) {
            RoadlessGroundTest.Place codes = (x, z) -> z > 30 + gap && z < 60 + gap && Math.abs(x) < 300 ? GRASS : fill(60, GRASS).at(x, z);
            BridgeWater bridges = bridges(codes, LOW, SEA, ROAD);
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -280; x <= 280; x += 20) for (double z = 40 + gap; z <= 50 + gap; z += 5)
                assertFalse(bridges.opens(lat(z), lon(x), overview), "the island " + gap + " m off at " + x + ", " + z + ", overview " + overview);
            assertTrue(bridges.opens(lat(0), lon(600), 0), "the strip itself");
        }
    }

    @Test void onlyTheFillBetweenIslandsGoes() throws IOException {
        // A bridge at each end: what lies past the island hangs on no evidence from beyond it.
        byte[] road = CityFixture.join(road("bridge", "primary", -1900, -1700), road("", "primary", -1700, 1700), road("bridge", "primary", 1700, 1900));
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(x) < 400 ? Math.abs(z) < 250 ? GRASS : WATER : fill(60, GRASS).at(x, z);
        BridgeWater bridges = bridges(codes, LOW, SEA, road), one = bridges(codes, LOW, SEA, ROAD);
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) {
            for (double x = -300; x <= 300; x += 50) assertFalse(bridges.opens(lat(0), lon(x), overview), "the island at " + x);
            for (double x = 600; x <= 1500; x += 50) {
                assertTrue(bridges.opens(lat(0), lon(x), overview) && bridges.opens(lat(0), lon(-x), overview), "the fill at " + x);
                assertTrue(one.opens(lat(0), lon(x), overview) && !one.opens(lat(0), lon(-x), overview), "the fill at " + x + " with one bridge");
            }
        }
    }

    /** The point at the foot of a bridge, as at Sag Harbor, New York: a piece of some hundred metres shows too little to tell it from fill. */
    @Test void aShortPieceAtABridgesFootStays() throws IOException {
        // Nor does the road past the bridge, over water in the land cover, make it longer.
        for (double from : new double[] {1580, 1200}) for (byte[] road : new byte[][] {from > 1500 ? ROAD : new byte[0], CityFixture.join(road("", "primary", -2500, 1700), road("bridge", "primary", 1700, 1900))}) {
            if (road.length == 0) continue;
            RoadlessGroundTest.Place codes = (x, z) -> x < from ? Math.abs(z) < 400 ? GRASS : WATER : x > 1700 ? WATER : fill(60, GRASS).at(x, z);
            BridgeWater bridges = bridges(codes, LOW, SEA, road);
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) assertEquals(from < 1500, bridges.opens(lat(0), lon(1650), overview), "the point from " + from + ", overview " + overview);
        }
    }

    @Test void aCarParkOnTheFillGoesWithIt() throws IOException {
        goes((x, z) -> Math.abs(x) < 40 && Math.abs(z) < 85 && Math.abs(z) >= 14 ? GRASS : fill(60, GRASS).at(x, z), LOW, SEA, ROAD);
    }

    /** The quick look that spares ordinary land the full one never hides a place, some metres off as the land cover's warp has it. */
    @Test void theQuickLookMissesNothing() throws IOException {
        BridgeWater bridges = bridges(fill(60, GRASS), LOW, SEA, ROAD);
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
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(z) < 30 + 20 * Math.sin(x / 200) ? Math.abs(z) < 15 ? BUILT : GRASS : WATER;
        BridgeWater one = bridges(codes, LOW, SEA, ROAD), other = bridges(codes, LOW, SEA, ROAD);
        List<double[]> places = new ArrayList<>();
        for (double x = -2400; x <= 2400; x += 60) for (double z = -90; z <= 90; z += 15) for (int overview = 0; overview <= 2; overview++) places.add(new double[] {lat(z), lon(x), overview});
        boolean[] answers = new boolean[places.size()];
        for (int k = 0; k < answers.length; k++) answers[k] = one.opens(places.get(k)[0], places.get(k)[1], (int) places.get(k)[2]);
        int open = 0;
        for (boolean answer : answers) if (answer) open++;
        assertTrue(open > 200, "opened " + open);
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
