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

    /** Where the map names the same water on both sides it is a bridge, however its deck is smeared over the heights beside it. */
    @Test void aBridgeOverOneWaterIsNoDamWhateverTheHeightsSay() throws IOException {
        RoadlessGroundTest.Place smeared = (x, z) -> z < 0 ? 12 : 1;
        for (byte[] water : new byte[][] {named("lake", 9542146, -2000, -2000, 2000, 2000), named("ocean", 0, -2000, -2000, 2000, 2000)}) {
            View cover = view(river(12), smeared, water, bridge("primary", 0));
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -140; x <= 140; x += 20) assertEquals(WATER, cover.code(lat(0), lon(x), overview), "at " + x + ", overview " + overview);
        }
        // With a name on one side alone, or none, the heights tell.
        for (byte[] water : new byte[][] {named("lake", 7, -2000, -2000, 2000, 0), new byte[0]}) assertEquals(BUILT, view(river(12), smeared, water, bridge("primary", 0)).code(lat(0), lon(0), 0));
    }

    /** A longer bridge close by a dam lets no water through the dam. */
    @Test void aBridgeBesideADamOpensOnlyItself() throws IOException {
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(x) > 400 ? GRASS : Math.abs(z) < 10 && Math.abs(x) < 75 || Math.abs(z - 35) < 8 ? BUILT : WATER;
        BridgeWater.Cover raw = drawn(codes);
        BridgeWater bridges = new BridgeWater(raw, RoadlessGroundTest.map(folder, RoadlessGroundTest.road("bridge", "primary", -75, 0, 75, 0), RoadlessGroundTest.road("bridge", "motorway", -430, 35, 430, 35)),
                RoadlessGroundTest.tiles((x, z) -> z < 5 && Math.abs(x) < 90 ? 40 : 28));
        int dam = 0;
        for (double x = -70; x <= 70; x += 5) for (double z = -8; z <= 8; z += 4) for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) {
            dam++;
            assertFalse(bridges.opens(lat(z), lon(x), overview), "the dam at " + x + ", " + z + ", overview " + overview);
        }
        assertTrue(dam > 400);
        for (double x = -380; x <= 380; x += 10) assertEquals(raw.code(lat(35), lon(x), 0) != WATER, bridges.opens(lat(35), lon(x), 0), "the bridge at " + x);
    }

    /** What waters a bridge parts is not known while a tile beside it is lacking: it stays shut, and the ground is known to lack something. */
    @Test void aBridgeWhoseWatersAreLackingStaysShut() throws IOException {
        double edge = RoadlessGroundTest.METRES / 2, middle = edge - 30;
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(x) > 150 ? GRASS : Math.abs(z - middle) < 12 ? BUILT : WATER;
        for (boolean whole : new boolean[] {true, false}) {
            Path world = folder.resolve("whole" + whole);
            RoadFixture.map(world, new Object[][] {{"lake", 7, lat(0), lon(-900), lat(middle), lon(900)}, {"lake", 8, lat(edge), lon(-900), lat(edge + 900), lon(900)}},
                    new Object[] {"bridge", "primary", lat(middle), lon(-190), lat(middle), lon(190)}, new Object[] {"bridge", "primary", lat(400), lon(-190), lat(400), lon(190)});
            if (!whole) java.nio.file.Files.delete(world.resolve("roads").resolve(CitySource.ID).resolve(RoadlessGroundTest.X + "/" + (RoadlessGroundTest.Y + 1) + ".mvt.gz"));
            RoadMap map = new RoadMap(world, false);
            BridgeWater bridges = new BridgeWater(drawn((x, z) -> Math.abs(x) < 150 && Math.abs(z - 400) < 12 ? BUILT : codes.at(x, z)), map, RoadlessGroundTest.tiles((x, z) -> 1));
            for (double x = -140; x <= 140; x += 10) {
                assertFalse(bridges.opens(lat(middle), lon(x), 0), "at " + x + (whole ? "" : ", a tile missing"));
                assertTrue(bridges.opens(lat(400), lon(x), 0), "the one whose waters are there");
            }
            assertEquals(!whole, map.lacking(lat(middle), lon(0)));
        }
    }

    /** What stands in the water beside a bridge is an island, wherever the looks across the bridge reach. */
    @Test void anIsletBesideABridgeStays() throws IOException {
        for (double north : new double[] {24, 30, 45}) {
            RoadlessGroundTest.Place codes = (x, z) -> Math.abs(x) < 60 && z > north && z < north + 14 ? WorldCoverSource.TREE_COVER : river(8).at(x, z);
            BridgeWater.Cover raw = drawn(codes);
            BridgeWater bridges = new BridgeWater(raw, RoadlessGroundTest.map(folder.resolve("islet" + north), bridge("primary", 0)), RoadlessGroundTest.tiles((x, z) -> 5));
            int trees = 0;
            for (double x = -60; x <= 60; x += 4) for (double z = -40; z <= 70; z += 3) {
                if (raw.code(lat(z), lon(x), 0) == WorldCoverSource.TREE_COVER) {
                    trees++;
                    assertFalse(bridges.opens(lat(z), lon(x), 0), "the islet " + north + " m off at " + x + ", " + z);
                } else if (raw.code(lat(z), lon(x), 0) == BUILT) assertTrue(bridges.opens(lat(z), lon(x), 0), "the deck at " + x + ", " + z);
            }
            assertTrue(trees > 50);
        }
    }

    /** The river below a dam may be hardly wider than a pixel, and lost in the coarser ones: the bridge over the dam is shut near and far. */
    @Test void aDamWithANarrowRiverBelowItIsShutAtEveryOverview() throws IOException {
        for (double wide : new double[] {0, 8, 15, 25, 60}) {
            RoadlessGroundTest.Place codes = (x, z) -> Math.abs(x) > 150 ? GRASS : z < -12 ? WATER : z < 12 ? BUILT : z < 12 + wide ? WATER : GRASS;
            BridgeWater bridges = new BridgeWater(drawn(codes), RoadlessGroundTest.map(folder.resolve("dam" + wide), bridge("primary", 0)), RoadlessGroundTest.tiles((x, z) -> z < -12 ? 40 : z < 12 ? 41 : 28));
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) for (double x = -140; x <= 140; x += 10) for (double z = -30; z <= 30; z += 5)
                assertFalse(bridges.opens(lat(z), lon(x), overview), "at " + x + ", " + z + ", " + wide + " m below, overview " + overview);
        }
    }

    /** An answer made without a refused file is not kept, whoever is given it hears so each time, and it is made anew once files come. */
    @Test void whatWasJudgedWithoutTheLandCoverIsToldAndMadeAnew() throws IOException {
        BridgeWater.Cover drawn = drawn(river(12));
        int[] arrivals = {3}, asked = {0};
        boolean[] refused = {true};
        List<Integer> told = new java.util.ArrayList<>();
        BridgeWater bridges = new BridgeWater((latitude, longitude, overview) -> {
            asked[0]++;
            if (refused[0]) throw new io.earthplatform.geography.RefusedDataException("refused");
            return drawn.code(latitude, longitude, overview);
        }, RoadlessGroundTest.map(folder, bridge("motorway", 0)), RoadlessGroundTest.tiles((x, z) -> 5), () -> arrivals[0], told::add);
        for (int k = 1; k <= 3; k++) {
            assertFalse(bridges.opens(lat(0), lon(0), 0));
            assertEquals(java.util.Collections.nCopies(k, 3), told);
        }
        assertTrue(asked[0] < 10, "a refused place is not looked at again and again: " + asked[0]);
        assertFalse(bridges.mayOpen(lat(0), lon(0), 0));
        assertEquals(4, told.size(), "the quick look tells it too");
        // Something came, but not this: told anew with the new number.
        arrivals[0] = 4;
        assertFalse(bridges.opens(lat(0), lon(0), 0));
        assertEquals(4, told.get(4));
        arrivals[0] = 5;
        refused[0] = false;
        assertTrue(bridges.mayOpen(lat(0), lon(0), 0));
        for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) assertTrue(drawn.code(lat(0), lon(0), overview) == WATER || bridges.opens(lat(0), lon(0), overview), "overview " + overview);
        assertEquals(5, told.size());
        // What was made with everything there is stays, whatever comes or goes.
        arrivals[0] = 6;
        refused[0] = true;
        assertTrue(bridges.opens(lat(0), lon(0), 0));
        assertEquals(5, told.size());
    }

    /** The road over a lock at the end of a sea dyke, whose canal and chambers the map gives no lake's name: the lake lies past them. */
    @Test void aLockBetweenTheSeaAndALakeStaysShut() throws IOException {
        byte[] sea = named("ocean", 0, -400, -3000, 400, 0), canal = named("river", 9, -60, 0, 60, 140), lake = named("lake", 7, -900, 150, 900, 900), pond = named("lake", 8, -50, 150, 50, 230);
        RoadlessGroundTest.Place codes = (x, z) -> Math.abs(z) < 12 ? BUILT : z < 0 || Math.abs(x) < 60 && z < 140 || z > 150 ? WATER : GRASS;
        BridgeWater.Cover raw = drawn(codes);
        for (boolean lock : new boolean[] {true, false}) {
            BridgeWater bridges = new BridgeWater(raw, RoadlessGroundTest.map(folder.resolve("lock" + lock), sea, canal, lock ? lake : pond, RoadlessGroundTest.road("bridge", "motorway", -80, 0, 80, 0)), RoadlessGroundTest.tiles((x, z) -> 1));
            for (int overview = 0; overview <= BridgeWater.LAST_OVERVIEW; overview++) assertEquals(lock || raw.code(lat(0), lon(0), overview) == WATER, !bridges.opens(lat(0), lon(0), overview), "overview " + overview);
        }
    }

    private static byte[] named(String kind, int id, double west, double north, double east, double south) {
        int w = RoadlessGroundTest.unit(west), n = RoadlessGroundTest.unit(north), e = RoadlessGroundTest.unit(east), s = RoadlessGroundTest.unit(south);
        return CityFixture.water(kind, id, w, n, e, n, e, s, w, s);
    }
}
