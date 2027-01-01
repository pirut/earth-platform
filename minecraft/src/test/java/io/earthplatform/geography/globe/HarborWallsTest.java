package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.RefusedDataException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What the land cover has of breakwaters, harbour walls and piers, and what looks like one and is none. */
class HarborWallsTest {
    private static final int WATER = WorldCoverSource.WATER, BUILT = WorldCoverSource.BUILT_UP, GRASS = WorldCoverSource.GRASSLAND, TREES = WorldCoverSource.TREE_COVER;
    /** Metres of a pixel from north to south; from west to east it is that on the equator alone, where these coasts lie. */
    private static final double PIXEL = 2 * Math.PI * MercatorGrid.RADIUS / 360 / WorldCoverSource.PIXELS_PER_DEGREE;
    /** Off the corner of a tile of pixels, so that every coast here lies on four of them. */
    private static final double LAT = 256.0 * 8 / WorldCoverSource.PIXELS_PER_DEGREE, LON = 256.0 * 400 / WorldCoverSource.PIXELS_PER_DEGREE;

    interface Place { double at(double east, double south); }

    private static double metres(double degrees) { return degrees * WorldCoverSource.PIXELS_PER_DEGREE * PIXEL; }
    private static double lat(double south) { return LAT - south / PIXEL / WorldCoverSource.PIXELS_PER_DEGREE; }
    private static double lon(double east) { return LON + east / PIXEL / WorldCoverSource.PIXELS_PER_DEGREE; }

    /** Land cover as a function of the place, in the pixels of an overview. */
    private static HarborWalls.Cover cover(Place codes) {
        return (latitude, longitude, overview) -> {
            double per = WorldCoverSource.PIXELS_PER_DEGREE / (double) (1 << overview);
            return (int) codes.at(metres((Math.floor(longitude * per) + 0.5) / per - LON), metres(LAT - (Math.ceil(latitude * per) - 0.5) / per));
        };
    }

    private static GlobalElevation.Tiles tiles(Place heights) {
        Map<Long, float[]> made = new HashMap<>();
        return (zoom, x, y) -> made.computeIfAbsent((long) zoom << 58 | (long) x << 29 | y, key -> {
            int size = TerrariumTileSource.TILE_SIZE;
            double side = (double) size * (1 << zoom);
            float[] tile = new float[size * size];
            for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
                double longitude = (x * size + i + 0.5) / side * 360 - 180, latitude = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (y * size + j + 0.5) / side))));
                tile[j * size + i] = (float) heights.at(metres(longitude - LON), metres(LAT - latitude));
            }
            return tile;
        });
    }

    private static HarborWalls walls(Place codes, Place heights) { return walls(codes, heights, (latitude, longitude, overview) -> false); }

    private static HarborWalls walls(Place codes, Place heights, HarborWalls.Bridges bridges) {
        return new HarborWalls(cover(codes), bridges, tiles(heights), () -> 0, asOf -> {});
    }

    /** A coast to the south of 600, and a wall from it to the north, {@code wide} metres across. */
    private static Place wall(double wide, int code) { return (x, z) -> z > 600 ? GRASS : Math.abs(x) < wide / 2 && z > -600 ? code : WATER; }
    private static final Place LOW = (x, z) -> z > 600 ? 5 : 1;

    private static int count(HarborWalls walls, int overview) {
        int count = 0;
        for (double x = -1500; x < 1500; x += 50) for (double z = -1500; z < 1500; z += 50) if (walls.holds(lat(z), lon(x), overview)) count++;
        return count;
    }

    @Test void aWallFromTheShoreIsOneFromEndToEndAtEveryOverview() {
        for (double wide : new double[] {40, 75, 100}) {
            HarborWalls walls = walls(wall(wide, BUILT), LOW);
            for (int overview = 0; overview <= HarborWalls.LAST_OVERVIEW; overview++) {
                if (wide < 75 && overview >= 2) continue;
                for (double z = -560; z < 480; z += 10) {
                    assertTrue(walls.holds(lat(z), lon(0), overview), wide + " m wide, at " + z + ", overview " + overview);
                    assertFalse(walls.holds(lat(z), lon(150), overview), "the water beside it");
                }
                assertFalse(walls.holds(lat(700), lon(0), overview), "the land it comes from");
            }
        }
    }

    @Test void edgesMappedAsGrassOrTreesBelongToIt() {
        HarborWalls walls = walls((x, z) -> z > 600 ? GRASS : Math.abs(x) < 40 && z > -600 ? Math.abs(x) > 25 ? z > -300 ? GRASS : TREES : BUILT : WATER, LOW);
        for (double z = -560; z < 480; z += 10) for (double x = -30; x <= 30; x += 10) assertTrue(walls.holds(lat(z), lon(x), 0), x + ", " + z);
    }

    @Test void whatIsNoWallStaysAsItIs() {
        Place low = (x, z) -> 1;
        assertEquals(0, count(walls(wall(75, WorldCoverSource.BARE), LOW), 0), "a spit of sand");
        assertEquals(0, count(walls(wall(75, TREES), LOW), 0), "a wooded point");
        assertEquals(0, count(walls(wall(200, BUILT), LOW), 0), "a town on a point");
        assertEquals(0, count(walls(wall(75, BUILT), (x, z) -> z > 600 ? 30 : 20), 0), "a street on a ridge");
        assertEquals(0, count(walls(wall(75, BUILT), (x, z) -> z > 600 ? 30 : Math.abs(x) < 60 ? 10 : 0), 0), "a street on a low ridge in the sea");
        assertEquals(0, count(walls(wall(75, BUILT), (x, z) -> z > 600 ? 8 : 5), 0), "a pier in a lake");
        assertEquals(0, count(walls((x, z) -> Math.abs(z) > 600 ? GRASS : Math.abs(x) < 20 ? BUILT : WATER, low), 0), "a bridge from bank to bank");
        assertEquals(0, count(walls((x, z) -> Math.abs(x) < 40 ? BUILT : WATER, low), 0), "a strip without an end");
        assertEquals(0, count(walls((x, z) -> z > 0 ? BUILT : z > x * x / 150 - 60 ? BUILT : WATER, low), 0), "a blunt headland");
        assertEquals(0, count(walls((x, z) -> Math.hypot(x, z) < 90 ? BUILT : WATER, low), 0), "a round islet with a village");
        // Blocks of houses between canals 30 metres wide, as in Venice.
        assertEquals(0, count(walls((x, z) -> z < -600 ? WATER : z > 500 ? BUILT : Math.floorMod((int) x, 80) >= 30 ? BUILT : WATER, low), 0), "blocks between canals");
    }

    /** As Sydney Harbour's bridge, of which the land cover has one half. */
    @Test void halfABridgeIsNoWall() {
        HarborWalls.Bridges over = (latitude, longitude, overview) -> Math.abs(metres(longitude - LON)) < 60;
        assertEquals(0, count(walls(wall(40, BUILT), LOW, over), 0));
        HarborWalls.Bridges across = (latitude, longitude, overview) -> Math.abs(metres(LAT - latitude)) < 30;
        assertTrue(walls(wall(75, BUILT), LOW, across).holds(lat(-300), lon(0), 0), "a bridge that only ends on a wall");
    }

    /** As the land dug out between the canals of Cape Coral and Saint Petersburg, built-up from side to side and as narrow as a mole. */
    @Test void aStreetOfHomesBetweenCanalsIsNoWall() {
        for (int overview = 0; overview <= HarborWalls.LAST_OVERVIEW; overview++) assertEquals(0, count(walls(wall(100, BUILT), LOW, homes(-600)), overview), "overview " + overview);
        HarborWalls mole = walls(wall(100, BUILT), LOW, homes(400));
        for (double z = -560; z < 480; z += 10) assertTrue(mole.holds(lat(z), lon(0), 0), "a mole that begins in a town");
        // Where the map has none, the trees of their gardens tell.
        assertEquals(0, count(walls((x, z) -> z <= 600 && z > -600 && x > 30 && x < 50 ? TREES : wall(100, BUILT).at(x, z), LOW), 0));
    }

    /** A map with homes to the south of a line. */
    private static HarborWalls.Bridges homes(double from) {
        return new HarborWalls.Bridges() {
            @Override public boolean opens(double latitude, double longitude, int overview) { return false; }
            @Override public boolean homes(double latitude, double longitude) { return metres(LAT - latitude) > from; }
        };
    }

    @Test void aFortAloneInTheWaterStands() {
        HarborWalls walls = walls((x, z) -> Math.abs(x) < 15 && Math.abs(z) < 35 ? BUILT : Math.hypot(x - 800, z) < 40 ? TREES : WATER, (x, z) -> 1);
        assertTrue(walls.holds(lat(0), lon(0), 0));
        assertFalse(walls.holds(lat(0), lon(800), 0), "a wooded islet is left alone");
    }

    /** The tiles one wall lies on are asked for in turn, each first once: wherever they cut it, each has the same. */
    @Test void anyOrderAndAnyPlaceOnTheTilesGivesTheSame() {
        for (double east : new double[] {0, 1170}) {
            double south = east / 2;
            Place codes = (x, z) -> {
                double a = x - east, b = z - south;
                return b > 1200 ? GRASS : Math.abs(a - b / 3) < 35 && b > -1000 ? BUILT : Math.hypot(a + 1000 / 3.0, b + 1000) < 70 ? BUILT : WATER;
            };
            String[] seen = new String[2];
            for (int way = 0; way < 2; way++) {
                HarborWalls walls = walls(codes, (x, z) -> 1);
                int n = 80;
                char[] out = new char[n * n];
                for (int k = 0; k < n * n; k++) {
                    int at = way == 0 ? k : n * n - 1 - k;
                    out[at] = walls.holds(lat(-2000 + 50.0 * (at / n)), lon(-2000 + 50.0 * (at % n)), 0) ? '#' : '.';
                }
                seen[way] = new String(out);
            }
            assertEquals(seen[0], seen[1]);
            HarborWalls walls = walls(codes, (x, z) -> 1);
            for (double b = -950; b < 1000; b += 10) assertTrue(walls.holds(lat(b + south), lon(b / 3 + east), 0), "whole at " + b + ", moved by " + east + ", " + south);
        }
    }

    @Test void mayHoldNeverMissesAWall() {
        HarborWalls walls = walls(wall(40, BUILT), LOW);
        for (int overview = 0; overview <= 1; overview++) for (double x = -1500; x < 1500; x += 100) for (double z = -1500; z < 1500; z += 100) {
            boolean any = false;
            for (double a = 0; a <= 100; a += 10) for (double b = 0; b <= 100; b += 10) any |= walls.holds(lat(z + b), lon(x + a), overview);
            if (any) assertTrue(walls.mayHold(lat(z + 100), lon(x), lat(z), lon(x + 100), overview), x + ", " + z);
        }
        assertFalse(walls.mayHold(lat(-800), lon(700), lat(-1000), lon(900), 0), "open water");
        assertFalse(walls.mayHold(lat(0), lon(-10), lat(-10), lon(10), HarborWalls.LAST_OVERVIEW + 1));
    }

    @Test void withoutTheLandCoverThereIsNoneForNowAndItIsNoted() {
        boolean[] refused = {true};
        AtomicInteger arrivals = new AtomicInteger(), noted = new AtomicInteger();
        HarborWalls.Cover codes = cover(wall(75, BUILT));
        HarborWalls walls = new HarborWalls((latitude, longitude, overview) -> {
            if (refused[0]) throw new RefusedDataException("refused");
            return codes.code(latitude, longitude, overview);
        }, (latitude, longitude, overview) -> false, tiles(LOW), arrivals::get, asOf -> noted.incrementAndGet());
        assertFalse(walls.holds(lat(0), lon(0), 0));
        assertEquals(1, noted.get());
        refused[0] = false;
        arrivals.incrementAndGet();
        assertTrue(walls.holds(lat(0), lon(0), 0));
        assertEquals(1, noted.get(), "the new answer lacks nothing");
    }

    @Test void aMissingElevationTileThrows() {
        HarborWalls walls = new HarborWalls(cover(wall(75, BUILT)), (latitude, longitude, overview) -> false, (zoom, x, y) -> { throw new IllegalStateException("no tile"); }, () -> 0, asOf -> {});
        assertThrows(IllegalStateException.class, () -> walls.holds(lat(0), lon(0), 0));
    }
}
