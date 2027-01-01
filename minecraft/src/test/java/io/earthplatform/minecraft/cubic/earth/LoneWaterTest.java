package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** {@link LoneWater} on drawn ground. */
class LoneWaterTest {
    private static final int TOP = 10000 * LoneWater.CELL + 5, BARE = WorldCoverSource.BARE, WATER = WorldCoverSource.WATER, FIELDS = WorldCoverSource.CROPLAND;

    /** Metres across a pixel. */
    private static final double PIXEL = Math.PI / 180 * 6_371_008.8 / SurfaceWaterSource.PIXELS_PER_DEGREE;

    private interface Pixel<V> { V at(int x, int y); }

    /** Shade at the foot of a rock, 12 pixels by 6, that only the record has: the ground rises by a given percent to the south. */
    private static final class Ground implements LoneWater.Site {
        int west = 1000 * LoneWater.CELL, top = TOP;
        double percent = 30;
        boolean refused;
        Pixel<Boolean> river = Ground::shade, drained = (x, y) -> false;
        Pixel<Integer> seen = (x, y) -> shade(x, y) ? 40 : 0, cover = (x, y) -> BARE;
        Pixel<Double> slope = (x, y) -> percent;
        Pixel<Double> metres = (x, y) -> 500 + PIXEL * percent / 100 * y;

        static boolean shade(int x, int y) { return x >= 0 && x < 12 && y >= 0 && y < 6; }

        private int x(int column) { return Math.floorMod(column - west + 5000, SurfaceWaterSource.ACROSS) - 5000; }

        @Override public double strength(int column, int row) { return river.at(x(column), row - top) ? 0.7 : 0; }
        @Override public int seen(int column, int row) { return seen.at(x(column), row - top); }
        @Override public boolean drained(int column, int row) { return drained.at(x(column), row - top); }
        @Override public int cover(int column, int row, int part) { return cover.at(x(column), row - top); }
        @Override public double metres(int column, int row, int part) {
            if (refused) throw new RefusedDataException("refused");
            return metres.at(x(column), row - top) + PIXEL * slope.at(x(column), row - top) / 100 * (part / 3 - 1) / 3;
        }
        @Override public double partEast(int row) { return PIXEL / 3; }

        double latitude(double y) { return SurfaceWaterSource.NORTH - (top + y + 0.5) / SurfaceWaterSource.PIXELS_PER_DEGREE; }
        double longitude(double x) { return Math.floorMod((long) Math.floor(west + x), (long) SurfaceWaterSource.ACROSS) / (double) SurfaceWaterSource.PIXELS_PER_DEGREE + (x - Math.floor(x) + 0.5) / SurfaceWaterSource.PIXELS_PER_DEGREE - 180; }
        boolean river(LoneWater water, double x, double y) { return water.river(latitude(y), longitude(x)); }
        int cover(LoneWater water, double x, double y) { return water.cover(latitude(y), longitude(x)); }

        /** How many pixels of the river are land. */
        int dry() {
            LoneWater water = new LoneWater(this);
            int dry = 0;
            for (int y = -20; y < 40; y++) for (int x = -40; x < 60; x++) if (river.at(x, y) && river(water, x, y)) dry++;
            return dry;
        }
    }

    @Test
    void shadeThatOnlyTheRecordHasIsLand() {
        Ground rock = new Ground();
        assertEquals(72, rock.dry());
        LoneWater water = new LoneWater(rock);
        assertTrue(rock.river(water, 5, 5.9), "its smooth outline too");
        assertFalse(rock.river(water, 30, 3), "there is no river to be land");
        rock.west = SurfaceWaterSource.ACROSS - 5;
        assertEquals(72, rock.dry(), "across the date line");
    }

    @Test
    void whateverSpeaksForWaterKeepsIt() {
        Ground both = new Ground(), level = new Ground(), low = new Ground(), stream = new Ground(), rice = new Ground();
        // In specks that do not touch: together they would be a lake.
        both.cover = (x, y) -> Ground.shade(x, y) && (x % 2 == 0 && y % 2 == 0 || x == 1 && y == 0) ? WATER : BARE;
        assertEquals(0, both.dry(), "more than a quarter of it is on the other map too");
        both.cover = (x, y) -> Ground.shade(x, y) && x % 2 == 0 && y % 2 == 0 ? WATER : BARE;
        assertEquals(72 - 18, both.dry(), "a quarter: the shade goes, the pools in it stay on ground that may be a tarn's");
        both.percent = LoneWater.CLIFF + 5;
        assertEquals(72, both.dry(), "on a cliff they go with it");
        level.percent = LoneWater.STEEP - 1;
        assertEquals(0, level.dry(), "salt pans and lakes lie level");
        low.river = (x, y) -> x >= 0 && x < 12 && y == 0;
        low.seen = (x, y) -> x >= 0 && x < 12 && y == 0 ? 40 : 0;
        low.percent = 20;
        assertEquals(0, low.dry(), "a bank four metres high");
        low.percent = 30;
        assertEquals(12, low.dry());
        // A stream in a valley, as wide as it is marked.
        stream.drained = Ground::shade;
        stream.metres = (x, y) -> 500 + 9.0 * y + (Ground.shade(x, y) ? 0 : 60);
        assertEquals(0, stream.dry(), "a stream drains to it, in a valley");
        stream.metres = (x, y) -> 500 + 9.0 * y;
        assertEquals(72, stream.dry(), "a stream's wide mark over the shade of a rock that stands in no valley");
        stream.drained = (x, y) -> Ground.shade(x, y) && y == 3;
        stream.seen = (x, y) -> Ground.shade(x, y) && y % 2 == 0 ? 40 : 0;
        assertEquals(0, stream.dry(), "nothing of it as wide as shade");
        rice.cover = (x, y) -> FIELDS;
        assertEquals(0, rice.dry(), "rice on terraces");
    }

    @Test
    void aWidePatchStays() {
        Ground lake = new Ground();
        lake.river = (x, y) -> x >= 0 && x < 32 && y >= 0 && y < 32;
        lake.seen = (x, y) -> lake.river.at(x, y) ? 40 : 0;
        assertEquals(LoneWater.MOST, lake.dry());
        lake.river = (x, y) -> x >= 0 && x < 32 && y >= 0 && y < 32 || x == 32 && y == 0;
        assertEquals(0, lake.dry(), "one pixel more");
    }

    @Test
    void waterLaidToJoinShadeGoesWithIt() {
        // The river map ran a line from a stream in the north past the rock.
        Ground line = new Ground();
        line.river = (x, y) -> Ground.shade(x, y) || x >= 12 && x < 40 && y == 2;
        line.drained = (x, y) -> x >= 20 && x < 60 && Math.abs(y - 2) <= 3;
        LoneWater water = new LoneWater(line);
        for (int x = 0; x < 15; x++) assertTrue(line.river(water, x, 2), "pixel " + x);
        for (int x = 15; x < 40; x++) assertFalse(line.river(water, x, 2), "pixel " + x);
        Ground drained = new Ground();
        drained.river = line.river;
        drained.drained = (x, y) -> x >= 10 && x < 60 && Math.abs(y - 2) <= 3;
        water = new LoneWater(drained);
        for (int x = 0; x < 12; x++) assertTrue(drained.river(water, x, 2), "shade beside a stream, pixel " + x);
        for (int x = 12; x < 40; x++) assertFalse(drained.river(water, x, 2), "a stream's own water stays, pixel " + x);
    }

    @Test
    void specksOfTheLandCoverOnACliffAreLand() {
        Ground cliff = new Ground();
        cliff.river = (x, y) -> false;
        cliff.seen = (x, y) -> 0;
        cliff.cover = (x, y) -> x == 3 && y == 3 ? WATER : x > 2 ? WorldCoverSource.SHRUBLAND : BARE;
        cliff.percent = 60;
        assertEquals(WorldCoverSource.SHRUBLAND, cliff.cover(new LoneWater(cliff), 3, 3), "the land round it");
        cliff.drained = (x, y) -> true;
        assertEquals(WorldCoverSource.SHRUBLAND, cliff.cover(new LoneWater(cliff), 3, 3), "a stream runs by, but not here");
        cliff.river = (x, y) -> x == 3;
        assertEquals(WATER, cliff.cover(new LoneWater(cliff), 3, 3), "a pool in a stream");
        cliff.river = (x, y) -> false;
        cliff.seen = (x, y) -> x == 3 && y == 3 ? 3 : 0;
        assertEquals(WATER, cliff.cover(new LoneWater(cliff), 3, 3), "both maps have it");
        cliff.seen = (x, y) -> 0;
        cliff.percent = LoneWater.CLIFF - 1;
        assertEquals(WATER, cliff.cover(new LoneWater(cliff), 3, 3), "a tarn that the record is too coarse for");
        cliff.percent = 60;
        cliff.cover = (x, y) -> x == 3 && y == 3 ? WATER : WorldCoverSource.NO_DATA;
        assertEquals(BARE, cliff.cover(new LoneWater(cliff), 3, 3), "no land known round it");
    }

    @Test
    void waterOfTheLandCoverInAGorgeStays() {
        Ground gorge = new Ground();
        gorge.river = (x, y) -> false;
        gorge.seen = (x, y) -> 0;
        gorge.percent = 60;
        for (int wide : new int[] {2, 3}) {
            gorge.cover = (x, y) -> x >= 0 && x < wide && y >= 0 && y < 4 - wide / 3 ? WATER : BARE;
            gorge.metres = (x, y) -> 500 + 17.0 * y + (gorge.cover.at(x, y) == WATER ? 0 : 60);
            assertEquals(wide == 2 ? BARE : WATER, gorge.cover(new LoneWater(gorge), 1, 1), wide == 2 ? "eight pixels are a speck" : "nine are a river's");
        }
        gorge.metres = (x, y) -> 500 + 17.0 * y;
        assertEquals(BARE, gorge.cover(new LoneWater(gorge), 1, 1), "on an open slope");
    }

    /** A lake nine pixels by eight that both maps have, level, and shade only the record has on the wall over it, over three times its size. */
    private static Ground lakeUnderAWall() {
        Ground ground = new Ground();
        Pixel<Boolean> lake = (x, y) -> x >= 0 && x < 9 && y >= 0 && y < 8;
        ground.river = (x, y) -> x >= 0 && x < 20 && y >= 0 && y < 20;
        ground.seen = (x, y) -> ground.river.at(x, y) ? 60 : 0;
        ground.cover = (x, y) -> lake.at(x, y) ? WATER : BARE;
        ground.metres = (x, y) -> 500 + (lake.at(x, y) ? 0 : PIXEL * 0.6 * (x + y));
        ground.percent = LoneWater.CLIFF + 5;
        return ground;
    }

    @Test
    void aLakeOnBothMapsStaysWhateverShadeLiesAgainstIt() {
        Ground ground = lakeUnderAWall();
        LoneWater water = new LoneWater(ground);
        for (int y = 0; y < 20; y++) for (int x = 0; x < 20; x++) assertEquals(x > 9 || y > 8, ground.river(water, x, y), "river at " + x + " " + y);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 9; x++) assertEquals(WATER, ground.cover(water, x, y), "cover at " + x + " " + y);
        // Two specks that both maps have by chance are no lake.
        ground.cover = (x, y) -> x >= 0 && x < 4 && y >= 0 && y < 2 ? WATER : BARE;
        assertTrue(ground.river(new LoneWater(ground), 1, 1), "eight pixels");
    }

    @Test
    void aLakeOfTheLandCoverOnADrainedStreamStays() {
        Ground ground = new Ground();
        ground.river = (x, y) -> x >= 5 && x < 2055 && y == 2;
        ground.drained = (x, y) -> x >= 2 && x < 2060 && Math.abs(y - 2) <= 3;
        ground.seen = (x, y) -> 0;
        ground.cover = (x, y) -> x >= 0 && x < 5 && y >= 0 && y < 5 ? WATER : BARE;
        ground.percent = 60;
        LoneWater water = new LoneWater(ground);
        for (int y = 0; y < 5; y++) for (int x = 0; x < 5; x++) assertEquals(WATER, ground.cover(water, x, y), x + " " + y);
        ground.river = (x, y) -> x >= 5 && x < 105 && y == 2;
        assertEquals(WATER, ground.cover(new LoneWater(ground), 2, 2), "a short one");
        ground.drained = (x, y) -> x >= 7 && x < 2060 && y == 2;
        assertEquals(WATER, ground.cover(new LoneWater(ground), 2, 2), "one whose mark begins two pixels off");
        ground.river = (x, y) -> false;
        assertEquals(BARE, ground.cover(new LoneWater(ground), 2, 2), "none at all");
    }

    /** A lake of the land cover, four pixels by four, that a drained stream runs to, on ground that is steep by the elevation, and the shade of a wall beside it. */
    @Test
    void aLakeOfTheLandCoverOnADrainedStreamStaysWithShadeBesideIt() {
        Ground ground = new Ground();
        Pixel<Boolean> shade = (x, y) -> x >= -8 && x < 4 && y >= 4 && y < 10;
        ground.cover = (x, y) -> x >= 0 && x < 4 && y >= 0 && y < 4 ? WATER : BARE;
        ground.percent = 60;
        for (int length : new int[] {2050, 3}) {
            Pixel<Boolean> stream = (x, y) -> x >= 4 && x < 4 + length && y == 1;
            ground.drained = stream;
            ground.river = (x, y) -> shade.at(x, y) || stream.at(x, y);
            ground.seen = (x, y) -> shade.at(x, y) ? 40 : 0;
            LoneWater water = new LoneWater(ground);
            for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) assertEquals(WATER, ground.cover(water, x, y), length + " at " + x + " " + y);
            assertTrue(ground.river(water, -5, 8), "the shade goes");
        }
        ground.river = shade;
        assertEquals(BARE, ground.cover(new LoneWater(ground), 2, 2), "with no stream it goes too");
    }

    /** A patch over the date line of more pixels than are read, steep in the one half and not in the other, asked from both sides. */
    @Test
    void overTheDateLineItDoesNotMatterWhoAsks() {
        int gone = 0, kept = 0;
        for (int flat = 0; flat < 40; flat++) {
            Random random = new Random(flat);
            boolean[] level = new boolean[21 * 13];
            for (int k = 0; k < level.length; k++) level[k] = random.nextBoolean();
            boolean[][] answers = new boolean[2][];
            for (int side = 0; side < 2; side++) {
                Ground ground = new Ground();
                ground.west = SurfaceWaterSource.ACROSS - 10;
                ground.river = (x, y) -> x >= 0 && x < 21 && y >= 0 && y < 13;
                ground.seen = (x, y) -> ground.river.at(x, y) ? 40 : 0;
                // Half of its pixels are level, at random: whether that is most of those read hangs on which are.
                ground.slope = (x, y) -> ground.river.at(x, y) && level[y * 21 + x] ? 0.0 : 30;
                LoneWater water = new LoneWater(ground);
                int[] order = side == 0 ? new int[] {2, 18} : new int[] {18, 2};
                answers[side] = new boolean[2];
                for (int x : order) answers[side][x == 2 ? 0 : 1] = ground.river(water, x, 6);
            }
            assertEquals(answers[0][0], answers[1][0], "west, " + flat);
            assertEquals(answers[0][1], answers[1][1], "east, " + flat);
            assertEquals(answers[0][0], answers[0][1], "one patch, one answer, " + flat);
            if (answers[0][0]) gone++; else kept++;
        }
        assertTrue(gone > 0 && kept > 0, gone + " gone, " + kept + " kept");
    }

    @Test
    void whereTheRecordHasNoDataTheLandCoverIsRight() {
        Ground ground = new Ground();
        ground.river = (x, y) -> false;
        ground.seen = (x, y) -> 0;
        ground.cover = (x, y) -> x == 3 && y == 3 ? WATER : BARE;
        ground.percent = 60;
        for (int row : new int[] {(80 - 79) * SurfaceWaterSource.PIXELS_PER_DEGREE, LoneWater.FIRST - 4, LoneWater.LAST - 3, LoneWater.LAST + 50000, -40000}) {
            ground.top = row;
            assertEquals(WATER, ground.cover(new LoneWater(ground), 3, 3), "row " + row);
        }
        for (int row : new int[] {LoneWater.FIRST - 3, LoneWater.LAST - 4}) {
            ground.top = row;
            assertEquals(BARE, ground.cover(new LoneWater(ground), 3, 3), "row " + row);
        }
        ground.cover = (x, y) -> x == 3 && y >= 2 && y <= 3 ? WATER : BARE;
        ground.top = LoneWater.FIRST - 3;
        assertEquals(WATER, ground.cover(new LoneWater(ground), 3, 3), "a patch over the edge stays whole");
    }

    @Test
    void terracesThatAreWaterThroughoutStayAmongFields() {
        Ground rice = new Ground();
        rice.river = (x, y) -> false;
        rice.seen = (x, y) -> 0;
        rice.percent = 60;
        for (int beside : new int[] {FIELDS, BARE, WorldCoverSource.NO_DATA}) {
            rice.cover = (x, y) -> Ground.shade(x, y) ? WATER : beside;
            assertEquals(beside == FIELDS ? WATER : BARE, rice.cover(new LoneWater(rice), 3, 3), "beside " + beside);
        }
    }

    @Test
    void aCoveStays() {
        Ground cove = new Ground();
        cove.river = (x, y) -> false;
        cove.seen = (x, y) -> 0;
        cove.percent = 60;
        cove.cover = (x, y) -> y < 0 ? WorldCoverSource.NO_DATA : Ground.shade(x, y) ? WATER : BARE;
        cove.metres = (x, y) -> PIXEL * 0.6 * y;
        assertEquals(WATER, cove.cover(new LoneWater(cove), 3, 5), "the sea goes on where the map ends");
        cove.metres = (x, y) -> 500 + PIXEL * 0.6 * y;
        assertEquals(BARE, cove.cover(new LoneWater(cove), 3, 5), "a mountain by a gap in the map");
        // Four pixels by two, and shade of a wall that only the record has beside it.
        cove.cover = (x, y) -> y < 0 ? WorldCoverSource.NO_DATA : x >= 0 && x < 4 && y < 2 ? WATER : BARE;
        cove.river = (x, y) -> x == 4 && y == 0;
        cove.metres = (x, y) -> 6 + PIXEL * 0.6 * y;
        assertFalse(cove.river(new LoneWater(cove), 4, 0), "the river map's water in it stays too");
        cove.river = (x, y) -> x >= 4 && x < 16 && y >= 0 && y < 6;
        cove.seen = (x, y) -> cove.river.at(x, y) ? 40 : 0;
        cove.metres = (x, y) -> 6 + PIXEL * 0.6 * y;
        LoneWater beside = new LoneWater(cove);
        assertEquals(WATER, cove.cover(beside, 1, 0), "with shade beside it");
        assertEquals(WATER, cove.cover(beside, 3, 1), "with shade beside it");
        assertTrue(cove.river(beside, 10, 3), "the shade goes");
        cove.river = (x, y) -> false;
        cove.seen = (x, y) -> 0;
        cove.cover = (x, y) -> Ground.shade(x, y) ? WATER : BARE;
        cove.metres = (x, y) -> PIXEL * 0.6 * y;
        assertEquals(BARE, cove.cover(new LoneWater(cove), 3, 5), "a low slope without sea");
    }

    @Test
    void waterDrawnBesideItsPixelFromAfarIsLandIfAllNextToItIs() {
        Ground cliff = new Ground();
        cliff.river = (x, y) -> false;
        cliff.seen = (x, y) -> 0;
        cliff.cover = (x, y) -> y == 3 && (x == 3 || x == 5) ? WATER : BARE;
        cliff.percent = 60;
        assertEquals(BARE, cliff.cover(new LoneWater(cliff), 2, 3), "beside a speck");
        assertEquals(WATER, cliff.cover(new LoneWater(cliff), 9, 3), "nothing near to judge by");
        // A stream joins the one in the east, so that one stays.
        cliff.river = (x, y) -> x == 6 && y == 3;
        cliff.drained = cliff.river;
        assertEquals(BARE, cliff.cover(new LoneWater(cliff), 2, 3));
        assertEquals(WATER, cliff.cover(new LoneWater(cliff), 4, 3), "between shade and a pool");
    }

    /** Shade, lines and specks at random: every pixel answers the same whoever asks first. */
    @Test
    void theAnswerIsTheSameInAnyOrder() {
        Random random = new Random(7);
        int across = 96;
        int[] kind = new int[across * across];
        for (int k = 0; k < 60; k++) {
            int left = random.nextInt(across), top = random.nextInt(across), wide = 1 + random.nextInt(12), high = 1 + random.nextInt(8), what = 1 + random.nextInt(7);
            for (int y = top; y < Math.min(across, top + high); y++) for (int x = left; x < Math.min(across, left + wide); x++) kind[y * across + x] |= what;
        }
        Ground ground = new Ground();
        Pixel<Integer> at = (x, y) -> x < 0 || y < 0 || x >= across || y >= across ? 0 : kind[y * across + x];
        ground.river = (x, y) -> (at.at(x, y) & 1) != 0;
        ground.seen = (x, y) -> (at.at(x, y) & 3) == 3 ? 30 : 0;
        ground.cover = (x, y) -> at.at(x, y) == 4 ? WATER : BARE;
        ground.drained = (x, y) -> x > 60 && y > 30;
        ground.metres = (x, y) -> 500 + 15.0 * y + 20 * Math.sin(x / 9.0);
        ground.percent = 50;
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < kind.length; k++) order.add(k);
        boolean[][] dry = new boolean[3][kind.length];
        int wet = 0, gone = 0;
        for (int run = 0; run < dry.length; run++) {
            LoneWater water = new LoneWater(ground);
            for (int k : order) dry[run][k] = ground.river(water, k % across, k / across) | ground.cover(water, k % across, k / across) != WATER;
            if (run == 0) Collections.reverse(order); else Collections.shuffle(order, random);
        }
        for (int k = 0; k < kind.length; k++) {
            assertEquals(dry[0][k], dry[1][k], "backward at " + k);
            assertEquals(dry[0][k], dry[2][k], "at random at " + k);
            if (kind[k] != 0) { wet++; if (dry[0][k]) gone++; }
        }
        assertTrue(gone > 100 && gone < wet - 100, gone + " of " + wet);
    }

    @Test
    void levelWaterAndWaterPastTheRecordTakeNoRivers() {
        Ground level = new Ground();
        level.river = (x, y) -> { throw new AssertionError("the river map was asked"); };
        level.drained = (x, y) -> { throw new AssertionError("the streams were asked"); };
        level.seen = (x, y) -> { throw new AssertionError("the record was asked"); };
        level.cover = (x, y) -> Ground.shade(x, y) ? WATER : BARE;
        level.percent = LoneWater.CLIFF - 1;
        assertEquals(WATER, level.cover(new LoneWater(level), 3, 3));
        assertEquals(WATER, level.cover(new LoneWater(level), -1, 3), "beside it");
        level.cover = (x, y) -> { throw new AssertionError("the land cover was asked"); };
        for (int row : new int[] {LoneWater.FIRST - 2, LoneWater.LAST + 1}) {
            level.top = row;
            assertEquals(WATER, level.cover(new LoneWater(level), 0, 0), "row " + row);
        }
    }

    @Test
    void refusedGroundIsNotKept() {
        Ground rock = new Ground();
        LoneWater water = new LoneWater(rock);
        rock.refused = true;
        assertThrows(RefusedDataException.class, () -> rock.river(water, 5, 3));
        rock.refused = false;
        assertTrue(rock.river(water, 5, 3));
    }
}
