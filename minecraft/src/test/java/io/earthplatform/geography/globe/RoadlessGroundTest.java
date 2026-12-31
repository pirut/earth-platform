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

/** Roads and bridges taken out of the ground, and what a road only follows left in it. */
class RoadlessGroundTest {
    /** The map tile the tests lie in, near 45 degrees north; its middle is their origin, where four finer tiles meet. */
    static final int X = 2200, Y = 1474;
    static final double METRES = 2 * Math.PI * MercatorGrid.RADIUS / (1 << RoadMap.ZOOM) * Math.cos(Math.toRadians(latitude(Y + 0.5)));

    /** Something said of a place, in metres east and south of the middle of the tile. */
    interface Place { double at(double east, double south); }

    @TempDir Path folder;
    private int worlds;

    static double latitude(double row) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * row / (1 << RoadMap.ZOOM))))); }

    /** A road from one end to the other, in metres. */
    static byte[] road(String brunnel, String kind, double x, double z, double endX, double endZ) {
        return CityFixture.road(brunnel, kind, unit(x), unit(z), unit(endX), unit(endZ));
    }

    static int unit(double metres) { return (int) Math.round(2048 + metres / METRES * 4096); }

    /** The map of a world that has the roads given in the tests' tile and none round it. */
    static RoadMap map(Path world, byte[]... roads) throws IOException { return map(world, new int[0][], roads); }

    /** The same with houses, in the units of the tile. */
    static RoadMap map(Path world, int[][] houses, byte[]... roads) throws IOException {
        for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
            boolean middle = x == 0 && y == 0;
            CityFixture.writeRoads(world, X + x, Y + y, middle ? CityFixture.join(roads) : new byte[0]);
            CityFixture.writeHouses(world, X + x, Y + y, middle ? houses : new int[0][]);
        }
        return new RoadMap(world, false);
    }

    private RoadMap map(byte[]... roads) throws IOException { return map(folder.resolve("world" + worlds++), roads); }

    static GlobalElevation.Tiles tiles(Place heights) {
        return (zoom, x, y) -> {
            float[] out = new float[256 * 256];
            for (int j = 0; j < 256; j++) for (int i = 0; i < 256; i++) out[j * 256 + i] = (float) heights.at(metres(zoom, x, i, X), metres(zoom, y, j, Y));
            return out;
        };
    }

    private static double metres(int zoom, int tile, int pixel, int middle) {
        return ((tile + (pixel + 0.5) / 256) / (1 << zoom - RoadMap.ZOOM) - middle - 0.5) * METRES;
    }

    static BareEarth.Cover cover(Place codes) {
        return (latitude, longitude) -> (int) codes.at(((longitude + 180) / 360 * (1 << RoadMap.ZOOM) - X - 0.5) * METRES,
                (RoadMap.row(latitude) * (1 << RoadMap.ZOOM) - Y - 0.5) * METRES);
    }

    private static final Place DRY = (x, z) -> WorldCoverSource.GRASSLAND;

    private static RoadlessGround ground(Place heights, Place codes, RoadMap map) { return new RoadlessGround(tiles(heights), map, cover(codes), 64); }

    /** The four tiles of a zoom from 13 that meet in the middle, or the two by two parts of zoom 12's one. */
    private static double height(RoadlessGround ground, int zoom, double x, double z) {
        double n = 1 << zoom - RoadMap.ZOOM, px = (X + 0.5 + x / METRES) * n, pz = (Y + 0.5 + z / METRES) * n;
        int tx = (int) Math.floor(px), tz = (int) Math.floor(pz);
        return ground.tile(zoom, tx, tz)[(int) ((pz - tz) * 256) * 256 + (int) ((px - tx) * 256)];
    }

    /** Whether the tiles that meet in the middle are the source's own to the bit. */
    private static void untouched(Place heights, Place codes, RoadMap map) {
        for (int zoom = 12; zoom <= 15; zoom++) {
            RoadlessGround ground = ground(heights, codes, map);
            int first = zoom == 12 ? 0 : (1 << zoom - 13) - 1, last = zoom == 12 ? 0 : first + 1;
            for (int j = first; j <= last; j++) for (int i = first; i <= last; i++) {
                int tx = (X << zoom - 12) + i, ty = (Y << zoom - 12) + j;
                float[] own = tiles(heights).tile(zoom, tx, ty);
                assertSame(own, ground.make(zoom, tx, ty, own, null), "zoom " + zoom);
                assertArrayEquals(own, ground.tile(zoom, tx, ty));
            }
        }
    }

    private static RoadlessGround.Found found(Place heights, Place codes, RoadMap map) {
        RoadlessGround.Found found = new RoadlessGround.Found();
        RoadlessGround ground = ground(heights, codes, map);
        for (int j = 1; j <= 2; j++) for (int i = 1; i <= 2; i++) {
            int tx = (X << 2) + i, ty = (Y << 2) + j;
            ground.make(14, tx, ty, tiles(heights).tile(14, tx, ty), found);
        }
        return found;
    }

    /** A road's bank or, below 0, its cutting: level over {@code half} metres to each side, then falling 1 in 2. */
    private static double bank(double off, double half, double high) {
        return Math.signum(high) * Math.max(0, Math.min(Math.abs(high), Math.abs(high) - (Math.abs(off) - half) / 2));
    }

    @Test void aBankAcrossAPlainIsTakenOutAtEveryZoom() throws IOException {
        for (String kind : List.of("motorway", "rail")) {
            RoadMap map = map(road("", kind, -2000, 0, 2000, 0));
            Place heights = (x, z) -> 20 + bank(z, 8, 6);
            for (int zoom = 12; zoom <= 15; zoom++) {
                assertTrue(height(new RoadlessGround(tiles(heights), map(), cover(DRY), 8), zoom, 40, 2) > 23, "there without a map, zoom " + zoom);
                RoadlessGround ground = ground(heights, DRY, map);
                for (double z = -60; z <= 60; z += 3) for (double x : new double[] {-700, -31, 0, 12, 500})
                    assertEquals(20, height(ground, zoom, x, z), 0.35, kind + " at zoom " + zoom + ", " + x + ", " + z);
            }
        }
    }

    @Test void aHillRunsOnOverACuttingAndASlopeThroughAShelf() throws IOException {
        RoadMap map = map(road("", "motorway", -2000, 0, 2000, 0));
        Place knoll = (x, z) -> 60 - x * x / 40000, cutting = (x, z) -> knoll.at(x, z) + bank(z, 8, -7);
        RoadlessGround ground = ground(cutting, DRY, map);
        assertEquals(53, cutting.at(0, 0), 0.1);
        for (double z = -50; z <= 50; z += 5) for (double x = -300; x <= 300; x += 50)
            assertEquals(knoll.at(x, z), height(ground, 14, x, z), 0.6, x + ", " + z);

        Place hill = (x, z) -> 200 + 0.25 * z;
        // Level for 9 m to each side; the hill is cut in on one side and filled on the other until it is met again.
        Place shelf = (x, z) -> Math.abs(z) < 9 ? 200 : Math.abs(z) < 18 ? 200 + Math.signum(z) * (Math.abs(z) - 9) * 0.5 : hill.at(x, z);
        ground = ground(shelf, DRY, map);
        for (double z = -50; z <= 50; z += 5) for (double x = -300; x <= 300; x += 50)
            assertEquals(hill.at(x, z), height(ground, 14, x, z), 1, x + ", " + z);
        assertTrue(Math.abs(height(ground, 15, 0, 8) - height(ground, 15, 0, -8)) > 2.5, "no level ribbon is left");
    }

    @Test void aValleyGoesThroughUnderABridge() throws IOException {
        // A valley from north to south, 40 m deep, with the deck across it as ground.
        Place valley = (x, z) -> 100 + Math.min(40, Math.abs(x) * 0.2), decked = (x, z) -> Math.abs(z) < 9 ? 140 : valley.at(x, z);
        for (String kind : List.of("motorway", "rail", "minor")) {
            RoadMap map = map(road("", kind, -2000, 0, -190, 0), road("bridge", kind, -190, 0, 190, 0), road("", kind, 190, 0, 2000, 0));
            for (int zoom = 13; zoom <= 15; zoom++) {
                RoadlessGround ground = ground(decked, DRY, map);
                for (double x = -150; x <= 150; x += 30) assertEquals(valley.at(x, 0), height(ground, zoom, x, 0), new double[] {5.5, 4, 3}[zoom - 13], kind + " at " + x + ", zoom " + zoom);
            }
        }
    }

    @Test void theGroundBetweenAJunctionsRoadsGoesWithThem() throws IOException {
        // Two roads 44 m apart on one level pad.
        RoadMap map = map(road("", "motorway", -2000, -22, 2000, -22), road("", "motorway", -2000, 22, 2000, 22));
        RoadlessGround ground = ground((x, z) -> 20 + bank(z, 32, 5), DRY, map);
        for (double z = -70; z <= 70; z += 5) assertEquals(20, height(ground, 14, 30, z), 0.5, "at " + z);
    }

    @Test void whatARoadOnlyFollowsStaysToTheBit() throws IOException {
        RoadMap map = map(road("", "primary", -2000, 0, 2000, 0));
        untouched((x, z) -> 300 - 0.3 * Math.abs(z), DRY, map); // a ridge
        untouched((x, z) -> 300 + 0.3 * Math.abs(z), DRY, map); // a valley
        untouched((x, z) -> 30 + 15 * Math.tanh((z - 10) / 12), DRY, map); // the foot of a bluff
        untouched((x, z) -> 30 + 15 * Math.tanh((z + 10) / 12), DRY, map); // its edge
        untouched((x, z) -> 30 + 0.02 * z + Math.sin(x / 90) * 3 + Math.cos(z / 110) * 3, DRY, map); // no mark at all
        untouched((x, z) -> 0, (x, z) -> WorldCoverSource.WATER, map); // a ferry's way over the sea
    }

    @Test void dykesAndCausewaysStay() throws IOException {
        RoadMap map = map(road("", "primary", -2000, 0, 2000, 0));
        Place dyke = (x, z) -> 1 + bank(z, 6, 6);
        Place shore = (x, z) -> z > 80 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        untouched(dyke, shore, map);
        assertTrue(found(dyke, shore, map).shores > 0);
        Place strait = (x, z) -> Math.abs(z) > 30 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        assertTrue(found(dyke, strait, map).causeways > 0);
        assertEquals(0, found(dyke, strait, map).shores);
        untouched(dyke, strait, map); // a causeway goes with the water, not with the ground
        // The same bank with no water near is a road's.
        assertTrue(found(dyke, DRY, map).banks > 0);
    }

    @Test void aDamStaysWhetherItsRoadIsMappedAsABridgeOrNot() throws IOException {
        // 60 m high, with a lake to the north almost up to its crest.
        Place dam = (x, z) -> z < -10 ? 100 : z < 10 ? 104 : Math.max(44, 104 - (z - 10));
        Place lake = (x, z) -> z < -10 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        for (String brunnel : List.of("bridge", "")) untouched(dam, lake, map(road(brunnel, "secondary", -2000, 0, 2000, 0)));
        assertTrue(found(dam, lake, map(road("bridge", "secondary", -2000, 0, 2000, 0))).dams > 0);
        // The map has it in pieces, and beside a short one the lake is not to be seen: it is one bridge with those in line with it.
        Place shoal = (x, z) -> x > 298 && x < 332 ? WorldCoverSource.GRASSLAND : lake.at(x, z);
        untouched(dam, shoal, map(road("bridge", "secondary", -2000, 0, 300, 0), road("bridge", "secondary", 300, 0, 330, 0), road("bridge", "secondary", 330, 0, 2000, 0)));
    }

    /** Reservoirs below the sea's level, as in the Jordan valley or a Dutch polder, are held as any other. */
    @Test void aDamBelowTheSeasLevelStays() throws IOException {
        for (double sea : new double[] {-390, -8}) {
            Place dam = (x, z) -> z < -10 ? sea : z < 10 ? sea + 4 : Math.max(sea - 15.5, sea + 4 - 2 * (z - 10));
            Place lake = (x, z) -> z < -10 || z > 25 && z < 60 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
            for (String brunnel : List.of("bridge", "")) untouched(dam, lake, map(road(brunnel, "secondary", -2000, 0, 2000, 0)));
            assertTrue(found(dam, lake, map(road("bridge", "secondary", -2000, 0, 2000, 0))).dams > 0);
        }
    }

    /** All grounds of a world share one memory, whose limit holds for them together. */
    @Test void theMemoryIsOneAndLimited() throws IOException {
        Place heights = (x, z) -> 20 + bank(z, 8, 6), higher = (x, z) -> 120 + bank(z, 8, 6);
        RoadlessGround one = new RoadlessGround(tiles(heights), map(road("", "motorway", -2000, 0, 2000, 0)), cover(DRY), 3), other = one.of(tiles(higher));
        for (int zoom = 13; zoom <= 15; zoom++) for (int k = -1; k <= 0; k++) {
            int tx = (X * 2 + 1 << zoom - 13) + k, ty = (Y * 2 + 1 << zoom - 13);
            float[] low = one.tile(zoom, tx, ty), high = other.tile(zoom, tx, ty);
            assertEquals(20, low[128 * 256 + 128], 1);
            assertEquals(120, high[128 * 256 + 128], 1, "each its own");
            assertSame(high, other.tile(zoom, tx, ty));
            assertTrue(one.kept() <= 3 && one.kept() == other.kept(), "kept " + one.kept());
        }
        assertEquals(3, one.kept());
    }

    /** Where the land cover is refused the roads stay for now; that is told each time, not kept, and made anew once files come. */
    @Test void whatWasMadeWithoutTheLandCoverIsToldAndMadeAnew() throws IOException {
        Place heights = (x, z) -> 20 + bank(z, 8, 6);
        int[] arrivals = {1};
        boolean[] refused = {true};
        List<Integer> told = new ArrayList<>();
        BareEarth.Cover dry = cover(DRY);
        RoadlessGround ground = new RoadlessGround(tiles(heights), map(road("", "motorway", -2000, 0, 2000, 0)), (latitude, longitude) -> {
            if (refused[0]) throw new io.earthplatform.geography.RefusedDataException("refused");
            return dry.code(latitude, longitude);
        }, () -> arrivals[0], told::add);
        for (int k = 1; k <= 2; k++) {
            assertEquals(26, height(ground, 14, 100, 2), 0.5);
            assertFalse(ground.lasting());
            assertEquals(java.util.Collections.nCopies(k, 1), told);
        }
        assertEquals(20, height(ground, 14, 100, 900), 0.1);
        arrivals[0] = 2;
        refused[0] = false;
        assertEquals(20, height(ground, 14, 100, 2), 0.5);
        assertTrue(ground.lasting());
        int count = told.size();
        refused[0] = true;
        arrivals[0] = 3;
        assertEquals(20, height(ground, 14, 100, 2), 0.5);
        assertEquals(count, told.size());
    }

    /** While one thread looks up a refused tile another may finish it: the first is given a tile all the same, and the right one. */
    @Test void aTileFinishedMeanwhileIsNeverMissing() throws Exception {
        Place heights = (x, z) -> 20 + bank(z, 8, 6);
        Thread first = Thread.currentThread();
        boolean[] refused = {true}, armed = {false};
        List<Integer> told = java.util.Collections.synchronizedList(new ArrayList<>());
        RoadlessGround[] it = new RoadlessGround[1];
        BareEarth.Cover dry = cover(DRY);
        it[0] = new RoadlessGround(tiles(heights), map(road("", "motorway", -2000, 0, 2000, 0)), (latitude, longitude) -> {
            if (refused[0]) throw new io.earthplatform.geography.RefusedDataException("refused");
            return dry.code(latitude, longitude);
        }, () -> {
            if (Thread.currentThread() != first) return 2;
            if (armed[0]) {
                armed[0] = false;
                Thread other = new Thread(() -> height(it[0], 14, 100, 2));
                other.start();
                try { other.join(); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            }
            return 1;
        }, told::add);
        assertEquals(26, height(it[0], 14, 100, 2), 0.5);
        assertFalse(it[0].lasting());
        refused[0] = false;
        armed[0] = true;
        double now = height(it[0], 14, 100, 2);
        assertFalse(armed[0]);
        assertEquals(it[0].lasting() ? 20 : 26, now, 0.5);
        assertEquals(it[0].lasting() ? 1 : 2, told.size());
        assertEquals(20, height(it[0], 14, 100, 2), 0.5);
        assertTrue(it[0].lasting());
    }

    /** A shortage of memory trims a map under the map's own lock, so that is the lock it must be used under. */
    @Test void theMemoryIsUsedUnderTheLockItIsTrimmedUnder() throws Exception {
        RoadlessGround ground = ground((x, z) -> 20 + bank(z, 8, 6), DRY, map(road("", "motorway", -2000, 0, 2000, 0)));
        var field = RoadlessGround.class.getDeclaredField("memory");
        field.setAccessible(true);
        Object memory = field.get(ground);
        for (String name : List.of("changed", "same")) {
            var map = memory.getClass().getDeclaredField(name);
            map.setAccessible(true);
            // A tile with the road in it, and one without.
            Thread asks = new Thread(() -> height(ground, 14, 100, name.equals("changed") ? 2 : 2500));
            synchronized (map.get(memory)) {
                asks.start();
                asks.join(1500);
                assertTrue(asks.isAlive(), name + " is used without its lock");
            }
            asks.join(20_000);
            assertFalse(asks.isAlive());
        }
    }

    /** The crest of a sluice between the sea and a lake stays, though both lie at 0; and where the map has one water on both sides, heights beside it say nothing. */
    @Test void aBridgesGroundIsHeldByTheWatersOnTheMap() throws IOException {
        Place heights = (x, z) -> Math.abs(z) < 14 ? 5 : 0, codes = (x, z) -> Math.abs(z) < 14 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        byte[] road = road("bridge", "motorway", -900, 0, 900, 0);
        int far = unit(-3400), near = unit(3400), middle = unit(0);
        byte[] north = CityFixture.water("ocean", 0, -64, far, 4160, far, 4160, middle, -64, middle), south = CityFixture.water("lake", 7, -64, middle, 4160, middle, 4160, near, -64, near),
                all = CityFixture.water("ocean", 0, -64, far, 4160, far, 4160, near, -64, near);
        untouched(heights, codes, map(north, south, road));
        assertEquals(0, height(ground(heights, codes, map(all, road)), 14, 100, 0), 0.5);
        Place smeared = (x, z) -> Math.abs(z) < 14 ? 14 : z < 0 && z > -90 ? 9 : 1;
        assertTrue(height(ground(smeared, codes, map(all, road)), 14, 100, 0) < 9.5);
        assertEquals(14, height(ground(smeared, codes, map(road)), 14, 100, 0), 0.5);
    }

    /** Bridges close by each other are judged each by itself: the open one goes, and its going leaves the dam as high as it was. */
    @Test void aBridgeBesideADamTakesNothingFromIt() throws IOException {
        Place heights = (x, z) -> Math.abs(z) < 14 ? 5 : Math.abs(z - 45) < 8 ? 6 : 0, codes = (x, z) -> Math.abs(z) < 14 || Math.abs(z - 45) < 8 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        int far = unit(-3400), near = unit(3400), middle = unit(0);
        byte[] waters = CityFixture.join(CityFixture.water("ocean", 0, -64, far, 4160, far, 4160, middle, -64, middle), CityFixture.water("lake", 7, -64, middle, 4160, middle, 4160, near, -64, near));
        for (String brunnel : List.of("bridge", "")) {
            byte[] dam = road(brunnel, "primary", -900, 0, 900, 0), open = road("bridge", "motorway", -900, 45, 900, 45);
            for (byte[][] roads : new byte[][][] {{waters, dam, open}, {waters, open, dam}}) for (int zoom = 13; zoom <= 15; zoom++) {
                RoadlessGround ground = ground(heights, codes, map(roads));
                String where = (roads[1] == dam ? "dam" : "bridge") + " first, '" + brunnel + "', zoom " + zoom;
                for (double x = -600; x <= 600; x += 50) {
                    assertEquals(5, height(ground, zoom, x, 0), 0.01, where + ", the dam at " + x);
                    if (zoom > 13) assertEquals(5, height(ground, zoom, x, 8), 0.01, where + ", the dam's edge at " + x);
                    assertTrue(height(ground, zoom, x, 45) < 1.5, where + ", the bridge at " + x + ": " + height(ground, zoom, x, 45));
                }
            }
        }
    }

    @Test void tunnelsLanesAndPlacesWithoutRoadsStayToTheBit() throws IOException {
        Place heights = (x, z) -> 20 + bank(z, 8, 6);
        untouched(heights, DRY, map());
        untouched(heights, DRY, map(road("tunnel", "motorway", -2000, 0, 2000, 0)));
        untouched(heights, DRY, map(road("", "service", -2000, 0, 2000, 0)));
        untouched(heights, DRY, map(CityFixture.layer("waterway", 2, new String[] {"class", "motorway"}, new int[] {0, 2048, 4096, 2048})));
    }

    @Test void theAnswerIsTheSameInAnyOrderAndFromAnyThread() throws Exception {
        Place heights = (x, z) -> 40 + 0.05 * x + 8 * Math.sin(z / 150) + bank(z - 0.3 * x, 8, 6) + bank(z + x, 7, -5);
        byte[][] roads = {road("", "motorway", -1500, -450, 1500, 450), road("", "rail", -1000, 1000, 1000, -1000), road("bridge", "primary", 200, -900, 260, 900)};
        List<int[]> asked = new ArrayList<>();
        for (int zoom = 12; zoom <= 15; zoom++) {
            int first = zoom == 12 ? 0 : (1 << zoom - 13) - 1;
            for (int j = first; j <= first + 1; j++) for (int i = first; i <= first + 1; i++) asked.add(new int[] {zoom, (X << zoom - 12) + i, (Y << zoom - 12) + j});
        }
        RoadlessGround one = ground(heights, DRY, map(roads)), many = ground(heights, DRY, map(roads));
        List<float[]> inOrder = new ArrayList<>();
        for (int[] t : asked) inOrder.add(one.tile(t[0], t[1], t[2]));
        assertFalse(java.util.Arrays.equals(inOrder.get(4), tiles(heights).tile(asked.get(4)[0], asked.get(4)[1], asked.get(4)[2])));
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Callable<float[]>> work = new ArrayList<>();
            for (int k = asked.size() - 1; k >= 0; k--) {
                int[] t = asked.get(k);
                work.add(() -> many.tile(t[0], t[1], t[2]));
            }
            var got = pool.invokeAll(work);
            for (int k = 0; k < asked.size(); k++) assertArrayEquals(inOrder.get(k), got.get(asked.size() - 1 - k).get(), "tile " + k);
        }
    }

    @Test void coarserZoomsAreTheSourcesOwn() throws IOException {
        float[] tile = new float[256 * 256];
        RoadlessGround ground = new RoadlessGround((zoom, x, y) -> tile, map(road("", "motorway", -2000, 0, 2000, 0)), cover(DRY), 8);
        assertSame(tile, ground.tile(RoadlessGround.FROM_ZOOM - 1, X >> 1, Y >> 1));
    }
}
