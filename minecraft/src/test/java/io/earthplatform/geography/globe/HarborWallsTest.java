package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.RefusedDataException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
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

    /** Water is the sea's within two metres of its level; what a thread lacks is noted as the generator does. */
    private static class Lacking implements HarborWalls.World {
        private final Place heights;
        final IntSupplier arrivals;
        final List<Integer> lacked = new ArrayList<>();
        Lacking(Place heights, IntSupplier arrivals) { this.heights = heights; this.arrivals = arrivals; }

        @Override public boolean sea(double latitude, double longitude) { return Math.abs(heights.at(metres(longitude - LON), metres(LAT - latitude))) <= 2; }
        @Override public int arrivals() { return arrivals.getAsInt(); }
        @Override public void lacks(int asOf) { lacked.add(asOf); }
        @Override public long lackMark() { return lacked.size(); }
        @Override public BooleanSupplier lackedSince(long mark) {
            List<Integer> since = List.copyOf(lacked.subList((int) mark, lacked.size()));
            return since.isEmpty() ? null : () -> {
                if (since.stream().anyMatch(asOf -> asOf != arrivals())) return false;
                lacked.addAll(since);
                return true;
            };
        }
    }

    private static HarborWalls walls(Place codes, Place heights) { return walls(codes, heights, (latitude, longitude, overview) -> false); }

    private static HarborWalls walls(Place codes, Place heights, HarborWalls.Bridges bridges) {
        return new HarborWalls(cover(codes), bridges, tiles(heights), new Lacking(heights, () -> 0));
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
        AtomicInteger arrivals = new AtomicInteger();
        HarborWalls.Cover codes = cover(wall(75, BUILT));
        Lacking world = new Lacking(LOW, arrivals::get);
        HarborWalls walls = new HarborWalls((latitude, longitude, overview) -> {
            if (refused[0]) throw new RefusedDataException("refused");
            return codes.code(latitude, longitude, overview);
        }, (latitude, longitude, overview) -> false, tiles(LOW), world);
        itIsMadeAgain(walls, world, false, () -> { refused[0] = false; arrivals.incrementAndGet(); });
    }

    /** A bridge, whose land cover is refused, says for now that it opens nothing: its half deck looks like a wall until the file comes. */
    @Test void whatABridgeStoodInForIsNotedEachTimeAndMadeAgain() {
        boolean[] refused = {true};
        AtomicInteger arrivals = new AtomicInteger();
        Lacking world = new Lacking(LOW, arrivals::get);
        HarborWalls walls = new HarborWalls(cover(wall(40, BUILT)), (latitude, longitude, overview) -> {
            if (refused[0]) world.lacks(arrivals.get());
            return !refused[0] && Math.abs(metres(longitude - LON)) < 60;
        }, tiles(LOW), world);
        itIsMadeAgain(walls, world, true, () -> { refused[0] = false; arrivals.incrementAndGet(); });
    }

    /** So does the sea. */
    @Test void whatTheSeaStoodInForIsNotedEachTimeAndMadeAgain() {
        boolean[] refused = {true};
        AtomicInteger arrivals = new AtomicInteger();
        Lacking world = new Lacking(LOW, arrivals::get) {
            @Override public boolean sea(double latitude, double longitude) {
                if (refused[0]) lacks(arrivals());
                return !refused[0] && super.sea(latitude, longitude);
            }
        };
        itIsMadeAgain(new HarborWalls(cover(wall(75, BUILT)), (latitude, longitude, overview) -> false, tiles(LOW), world), world, false,
                () -> { refused[0] = false; arrivals.incrementAndGet(); });
    }

    private static void itIsMadeAgain(HarborWalls walls, Lacking world, boolean before, Runnable comes) {
        // Places of two tiles by turns, so that none is read from what a thread remembers alone.
        for (int k = 0; k < 6; k++) {
            int was = world.lacked.size();
            assertEquals(before, walls.holds(lat(k % 2 == 0 ? 100 : -100), lon(0), 0));
            assertTrue(world.lacked.size() > was, "it is told each time: " + k);
        }
        comes.run();
        for (int k = 0; k < 6; k++) {
            int was = world.lacked.size();
            assertEquals(!before, walls.holds(lat(k % 2 == 0 ? 100 : -100), lon(0), 0), "made again once it has come");
            assertEquals(was, world.lacked.size(), "the new answer lacks nothing");
        }
    }

    @Test void aMissingElevationTileThrows() {
        HarborWalls walls = new HarborWalls(cover(wall(75, BUILT)), (latitude, longitude, overview) -> false, (zoom, x, y) -> { throw new IllegalStateException("no tile"); }, new Lacking(LOW, () -> 0));
        assertThrows(IllegalStateException.class, () -> walls.holds(lat(0), lon(0), 0));
    }

    /** As the piers of Baku, 28 metres under the sea, of the Dead Sea, a polder and a lake. */
    @Test void onlyTheSeaAtItsOwnLevelHasWalls() {
        for (double level : new double[] {-430, -28, -5, 5}) for (double wide : new double[] {9, 75}) {
            HarborWalls walls = walls((x, z) -> z > 600 ? GRASS : x > 0 && x < wide && z > -600 ? BUILT : WATER, (x, z) -> level + (z > 600 ? 4 : 1));
            for (double z = -560; z < 600; z += 40) assertFalse(walls.holds(lat(z), lon(5), 0), wide + " m wide, at " + level);
        }
        assertTrue(walls((x, z) -> z > 600 ? GRASS : x > 0 && x < 9 && z > -600 ? BUILT : WATER, LOW).holds(lat(0), lon(5), 0), "a pier a pixel wide in the sea");
    }

    /** What stands for want of the map's homes or bridges makes its ground unsure from end to end, in the tiles that have the map, too. */
    @Test void aWallThatLeansOnALackingTileSaysSoEverywhere() {
        List<Double> told = new ArrayList<>();
        HarborWalls.Bridges map = new HarborWalls.Bridges() {
            @Override public boolean opens(double latitude, double longitude, int overview) { return false; }
            @Override public boolean unsure(double latitude, double longitude) { return metres(LAT - latitude) < -500; }
            @Override public void leans(double latitude, double longitude) { told.add(metres(LAT - latitude)); }
        };
        assertTrue(walls(wall(75, BUILT), LOW, map).holds(lat(500), lon(0), 0));
        assertTrue(told.stream().anyMatch(z -> z > 550) && told.stream().anyMatch(z -> z < -550), "from end to end");
        told.clear();
        assertFalse(walls(wall(200, BUILT), LOW, map).holds(lat(500), lon(0), 0));
        assertEquals(List.of(), told, "what is no wall anyhow leans on nothing");
    }

    // Any tile tells the same of a wall ---------------------------------------------------------

    /** Land cover by the finest pixels, from a corner of four tiles of every overview. */
    private interface Pixels { int at(int column, int row); }
    private static final int CORNER = 256 * 8;

    private record Scene(long column, long row, Pixels codes, Pixels heights) {
        HarborWalls walls() {
            double per = WorldCoverSource.PIXELS_PER_DEGREE;
            return new HarborWalls((latitude, longitude, overview) -> codes.at((int) ((long) Math.floor((longitude + 180) * per) - column), (int) ((long) Math.floor((90 - latitude) * per) - row)),
                    (latitude, longitude, overview) -> false, tiles(), new Lacking((x, z) -> 0, () -> 0));
        }

        private GlobalElevation.Tiles tiles() {
            Map<Long, float[]> made = new HashMap<>();
            return (zoom, x, y) -> made.computeIfAbsent((long) x << 29 | y, key -> {
                int size = TerrariumTileSource.TILE_SIZE;
                double side = (double) size * (1 << zoom), per = WorldCoverSource.PIXELS_PER_DEGREE;
                float[] tile = new float[size * size];
                for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
                    double longitude = (x * size + i + 0.5) / side * 360, latitude = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (y * size + j + 0.5) / side))));
                    tile[j * size + i] = heights.at((int) ((long) Math.floor(longitude * per) - column), (int) ((long) Math.floor((90 - latitude) * per) - row));
                }
                return tile;
            });
        }

        /** Asks every tile with something in some finest pixels round the corner: each wall found must be whole, whichever tile found it, and each tile see what it would from afar. */
        int check(int overview, int reach, int down, String name) {
            HarborWalls walls = walls(), again = walls();
            Map<String, HarborWalls.Piece> pieces = new HashMap<>();
            walls.judged = piece -> {
                HarborWalls.Piece other = pieces.put(piece.latitude() + "," + piece.longitude(), piece);
                if (other != null) assertEquals(other, piece, name);
            };
            int held = 0, tile = 256 << overview;
            boolean afar = true;
            for (long ty = Math.floorDiv(row - down, (long) tile); ty <= Math.floorDiv(row + down, (long) tile); ty++)
                for (long tx = Math.floorDiv(column - reach, (long) tile); tx <= Math.floorDiv(column + reach, (long) tile); tx++) {
                    BitSet seen = walls.make(tx * 256, ty * 256, overview, 0);
                    held += seen.cardinality();
                    // Once a scene, as it looks at a lot: with room for all of any wall at once.
                    if (afar && !seen.isEmpty()) assertEquals(again.make(tx * 256, ty * 256, overview, 2), seen, name + ", tile " + tx + "," + ty);
                    afar &= seen.isEmpty();
                }
            assertEquals(pieces.values().stream().filter(HarborWalls.Piece::wall).mapToInt(HarborWalls.Piece::pixels).sum(), held, name + ": whole or not at all");
            return held;
        }
    }

    /**
     * As wide as the longest wall: by its northern pixels a little less, by those that a tile in the south sees of it at first a
     * little more. Over its bar a stem runs north out of the first window.
     */
    @Test void aWidePieceIsMeasuredTheSameFromEveryTile() {
        int tried = 0;
        for (int wide = 340; wide <= 383; wide++) {
            // The row in whose pixels the bar is as long as that, but for some that lie between the stem's end and the window's.
            long row = Math.round((90 - Math.toDegrees(Math.acos(HarborWalls.LONGEST / wide / PIXEL))) * WorldCoverSource.PIXELS_PER_DEGREE) + 150, tile = Math.round(row / 256.0) * 256;
            if (Math.abs(tile - row) > 60) continue;
            tried++;
            int across = wide;
            Scene scene = new Scene(256 * 2000, tile, (x, y) -> y >= 0 && y < 6 && x >= -60 && x < across - 60 || y >= -240 && y < 0 && x >= 100 && x < 108 ? BUILT : WATER, (x, y) -> 1);
            assertTrue(scene.check(0, 400, 260, "a T " + wide + " pixels across") > 0, wide + " pixels");
        }
        assertTrue(tried > 5, "tried " + tried);
    }

    /** A long wall that ends at a corner of the mainland, flat or below a ridge, or has a wide head: a tile's window cuts either to any size. */
    @Test void whatAWindowCutsIsNoHeadAndNoLandYet() {
        for (int length : new int[] {86, 262}) for (int shift = length == 86 ? 32 : 216; shift < (length == 86 ? 72 : 256); shift += 3) {
            int s = shift;
            Pixels wall = (x, y) -> Math.abs(y - 100) < 4 && x > s - length && x <= s ? BUILT : WATER, corner = (x, y) -> x > s && Math.abs(y - 100) < 8 + Math.max(0, x - s - 30) ? GRASS : wall.at(x, y);
            String where = " of a wall of " + length + " pixels, moved by " + shift;
            assertTrue(new Scene(256 * 2008, 256 * 3504, corner, (x, y) -> 1).check(0, 400, 10, "a corner" + where) > 0);
            assertTrue(new Scene(256 * 2008, 256 * 3504, corner, (x, y) -> x > s + 9 ? 25 : 1).check(0, 400, 10, "a ridge" + where) > 0);
            if (length == 86) assertTrue(new Scene(256 * 2008, 256 * 3504, (x, y) -> x > s && x <= s + 16 && Math.abs(y - 100) < 8 ? BUILT : wall.at(x, y), (x, y) -> 1).check(0, 400, 10, "a head" + where) > 0);
        }
    }

    /** Far north, where pixels are a fifth as wide as they are high, a pier's round head is many of them across and lies over a tile's border. */
    @Test void aRoundHeadFarNorthIsWholeOverATilesBorder() {
        for (double latitude : new double[] {72.5, 78}) for (int shift = -60; shift <= 60; shift += 12) {
            long row = Math.round((90 - latitude) * WorldCoverSource.PIXELS_PER_DEGREE / 256) * 256;
            double east = Math.cos(Math.toRadians(latitude)) * PIXEL, half = 86;
            int s = shift;
            Pixels pier = (x, y) -> Math.hypot((x - s) * east, (y - 30) * PIXEL) < half || Math.abs((x - s) * east) < 20 && y >= 30 && y < 90 ? BUILT : WATER;
            assertTrue(new Scene(256 * 2000, row, pier, (x, y) -> 1).check(0, 300, 120, "at " + latitude + ", moved by " + shift) > 0);
        }
    }

    /** Of a pier that runs away from a tile's border, the tile has but the edge of the round head, and no narrow land at all in its first window. */
    @Test void aTileWithOnlyTheEdgeOfAHeadHoldsIt() {
        long row = Math.round((90 - 79) * (double) WorldCoverSource.PIXELS_PER_DEGREE / 256) * 256;
        double east = Math.cos(Math.toRadians(79)) * PIXEL;
        for (int shift = 30; shift <= 36; shift += 2) {
            int s = shift;
            Pixels pier = (x, y) -> Math.hypot((x - s) * east, (y - 128) * PIXEL) < 64.6 || x >= s && (x - s) * east < 600 && Math.abs(y - 128) <= 1 ? BUILT : WATER;
            Scene scene = new Scene(256 * 2000, row, pier, (x, y) -> 1);
            String name = "a head " + shift + " pixels east of the border";
            BitSet west = scene.walls().make(scene.column - 256, row, 0, 0);
            assertFalse(west.isEmpty(), name);
            assertEquals(scene.walls().make(scene.column - 256, row, 0, 2), west, name);
            assertTrue(scene.check(0, 400, 200, name) > 1000, name);
        }
    }

    /** As far to the east and the west as to the north and the south: twelve pixels are 120 metres by the equator alone. */
    @Test void theSeaIsLookedForAsFarOutFarNorth() {
        long row = Math.round((90 - 78) * WorldCoverSource.PIXELS_PER_DEGREE / 256.0) * 256 + 60;
        double east = Math.cos(Math.toRadians(78)) * PIXEL;
        // Most of the places looked from lie farther from the side than twelve pixels reach there, 23 metres.
        for (int shift = 0; shift < 12; shift++) {
            int s = shift;
            Scene scene = new Scene(256 * 2000 + 20, row, (x, y) -> y >= 0 && y < 30 && Math.abs((x - s) * east) < 50 ? BUILT : WATER, (x, y) -> 1);
            double per = WorldCoverSource.PIXELS_PER_DEGREE;
            int[] asked = {0};
            HarborWalls walls = new HarborWalls((latitude, longitude, overview) -> scene.codes.at((int) ((long) Math.floor((longitude + 180) * per) - scene.column), (int) ((long) Math.floor((90 - latitude) * per) - scene.row)),
                    (latitude, longitude, overview) -> false, scene.tiles(), new Lacking((x, z) -> 0, () -> 0) {
                @Override public boolean sea(double latitude, double longitude) {
                    asked[0]++;
                    return false;
                }
            });
            walls.make(Math.floorDiv(scene.column, 256L) * 256, Math.floorDiv(row, 256L) * 256, 0, 0);
            assertTrue(asked[0] >= 24, "each of 12 places has water to the east and the west: " + asked[0]);
        }
    }

    /** What the world keeps of the land cover may turn on a file far off, and nothing tells of that: walls go when all that goes. */
    @Test void wallsGoWithWhatTheWorldKeptOfTheLandCover() {
        int[] age = {0};
        boolean[] sea = {true}, comes = {false};
        HarborWalls walls = new HarborWalls(cover(wall(75, BUILT)), (latitude, longitude, overview) -> false, tiles(LOW), new Lacking(LOW, () -> 0) {
            @Override public boolean sea(double latitude, double longitude) {
                boolean was = sea[0];
                if (comes[0]) { comes[0] = false; sea[0] = false; age[0]++; }
                return was;
            }
            @Override public int age() { return age[0]; }
        });
        int all = count(walls, 0);
        assertTrue(all > 0);
        sea[0] = false;
        assertEquals(all, count(walls, 0), "kept while nothing has come");
        age[0]++;
        assertEquals(0, count(walls, 0), "made anew once it has");
        sea[0] = true;
        age[0]++;
        assertEquals(all, count(walls, 0));
        // And while one is being made: what it has read by then is of the old.
        sea[0] = comes[0] = true;
        age[0]++;
        assertEquals(0, count(walls, 0), "the answer it began with is not kept, by the thread that made it either");
    }

    @Test void randomHarboursAreTheSameFromEveryTileAtEveryOverview() {
        int[] held = new int[HarborWalls.LAST_OVERVIEW + 1];
        for (int seed = 0; seed < 60; seed++) {
            Random random = new Random(seed);
            int overview = seed % (HarborWalls.LAST_OVERVIEW + 1), n = 6, room = 320;
            double[][] walls = new double[n][];
            for (int k = 0; k < n; k++) {
                double turn = random.nextDouble() * 2 * Math.PI, length = 20 + random.nextInt(260), wide = (1.5 + random.nextDouble() * 4.5) * (overview < 2 ? 1 : 1.3);
                walls[k] = new double[] {random.nextInt(2 * room) - room, random.nextInt(2 * room) - room, Math.cos(turn), Math.sin(turn), length, wide};
            }
            // A mainland with a straight shore and corners, and small squares as wide as a pier's head or wider; some ground rises.
            double shore = random.nextInt(300) - 150, slope = random.nextDouble() * 2 - 1;
            int[][] blocks = new int[5][];
            for (int k = 0; k < 5; k++) blocks[k] = new int[] {random.nextInt(2 * room) - room, random.nextInt(2 * room) - room, 7 + random.nextInt(14)};
            boolean ridge = random.nextInt(3) == 0;
            Pixels codes = (x, y) -> {
                for (double[] w : walls) {
                    double a = (x - w[0]) * w[2] + (y - w[1]) * w[3], b = (y - w[1]) * w[2] - (x - w[0]) * w[3];
                    if (a >= 0 && a <= w[4] && Math.abs(b) <= w[5]) return BUILT;
                }
                for (int[] b : blocks) if (x >= b[0] && x < b[0] + b[2] && y >= b[1] && y < b[1] + b[2]) return BUILT;
                return y > shore + slope * x && x > -250 ? GRASS : WATER;
            };
            // At latitudes from 60 south to 60 north.
            long row = CORNER * (Math.round((30 + random.nextInt(121)) * 12000.0) / CORNER);
            held[overview] += new Scene(CORNER * 300L, row, codes, (x, y) -> ridge && x + y > 300 ? 25 : 1).check(overview, 620, 620, "seed " + seed + ", overview " + overview);
        }
        for (int count : held) assertTrue(count > 200, "it has walls at every overview: " + Arrays.toString(held));
    }
}
