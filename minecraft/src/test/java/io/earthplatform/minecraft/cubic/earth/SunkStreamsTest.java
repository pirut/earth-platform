package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** {@link SunkStreams} on drawn ground. */
class SunkStreamsTest {
    private static final int LINE = 100 * SunkStreams.CELL + 5, LENGTH = 200, BARE = WorldCoverSource.BARE, GRASS = WorldCoverSource.GRASSLAND;

    private interface Pixel<V> { V at(int x, int y); }

    /** A stream of {@value #LENGTH} pixels from west to east over warm, bare basalt, in a hollow nine metres deep, that nobody saw. */
    private static final class Ground implements SunkStreams.Site {
        int west = 1000 * SunkStreams.CELL;
        Pixel<Boolean> stream = (x, y) -> y == 0 && x >= 0 && x < LENGTH, drained = (x, y) -> Math.abs(y) < 4, mapped = (x, y) -> false;
        Pixel<Integer> seen = (x, y) -> 0, cover = (x, y) -> BARE;
        Pixel<Double> metres = (x, y) -> y == 0 ? 91.0 : 100;
        boolean basalt = true, surveyed, refused;
        double warmth = 20, asked;

        private int x(int column) { return Math.floorMod(column - west + 5000, SurfaceWaterSource.ACROSS) - 5000; }

        @Override public double strength(int column, int row) { return stream.at(x(column), row - LINE) ? 0.7 : 0; }
        @Override public int seen(int column, int row) {
            if (refused) throw new RefusedDataException("refused");
            return seen.at(x(column), row - LINE);
        }
        @Override public boolean drained(int column, int row) { return drained.at(x(column), row - LINE); }
        @Override public int cover(int column, int row, int part) { return cover.at(x(column), row - LINE); }
        @Override public boolean basalt(int column, int row) { return basalt; }
        @Override public double warmth(int column, int row) { return warmth; }
        @Override public double metres(int column, int row) { return metres.at(x(column), row - LINE); }
        @Override public boolean surveyed(int column, int row) { return surveyed; }
        @Override public boolean mapped(int column, int row, double metres) {
            asked = metres;
            return mapped.at(x(column), row - LINE);
        }

        boolean ground(SunkStreams streams, double x, double y) {
            double column = Math.floorMod((long) Math.floor(west + x), (long) SurfaceWaterSource.ACROSS) + x - Math.floor(x) + 0.5, row = LINE + y + 0.5;
            return streams.ground(SurfaceWaterSource.NORTH - row / SurfaceWaterSource.PIXELS_PER_DEGREE, column / SurfaceWaterSource.PIXELS_PER_DEGREE - 180);
        }

        /** How many of the stream's pixels are ground. */
        int sunk() {
            SunkStreams streams = new SunkStreams(this);
            int sunk = 0;
            for (int x = 0; x < LENGTH; x++) if (ground(streams, x, 0)) sunk++;
            return sunk;
        }
    }

    @Test
    void aStreamOverLavaThatNobodySawIsGround() {
        assertEquals(LENGTH, new Ground().sunk());
        Ground line = new Ground();
        line.west = SurfaceWaterSource.ACROSS - 100;
        assertEquals(LENGTH, line.sunk(), "across the date line");
        assertFalse(line.ground(new SunkStreams(line), 50, 3), "beside it there is no stream to be ground");
        assertTrue(line.ground(new SunkStreams(line), 50, 0.9), "but its smooth outline is");
    }

    @Test
    void whateverSpeaksForAStreamKeepsIt() {
        Ground other = new Ground(), cold = new Ground(), unknown = new Ground(), grass = new Ground(), valley = new Ground(), seen = new Ground(), river = new Ground();
        other.basalt = false;
        assertEquals(0, other.sunk(), "rock that holds water");
        cold.warmth = SunkStreams.COLD - 0.1;
        assertEquals(0, cold.sunk(), "melting snow");
        unknown.warmth = Double.NaN;
        assertEquals(0, unknown.sunk(), "no climate known");
        // Repeating within a cell, so that every cell holds as many of each.
        grass.cover = (x, y) -> Math.floorMod(x, 16) < 9 ? GRASS : BARE;
        assertEquals(0, grass.sunk(), "grass over more than half the land");
        grass.cover = (x, y) -> Math.floorMod(x, 16) < 8 ? GRASS : BARE;
        assertEquals(LENGTH, grass.sunk(), "bare at least half");
        grass.cover = (x, y) -> Math.floorMod(x, 16) < 7 ? GRASS : Math.floorMod(x, 16) < 13 ? BARE : WorldCoverSource.WATER;
        assertEquals(0, grass.sunk());
        grass.cover = (x, y) -> Math.floorMod(x, 16) < 5 ? GRASS : Math.floorMod(x, 16) < 11 ? BARE : x % 2 == 0 ? WorldCoverSource.WATER : WorldCoverSource.NO_DATA;
        assertEquals(LENGTH, grass.sunk(), "water is no land that could be bare");
        grass.cover = (x, y) -> WorldCoverSource.WATER;
        assertEquals(0, grass.sunk(), "no land");
        valley.metres = (x, y) -> y == 0 ? 90.0 : 100;
        assertEquals(0, valley.sunk(), "water cut it a valley");
        seen.seen = (x, y) -> x % 5 < 2 ? SunkStreams.SEEN : 0;
        assertEquals(0, seen.sunk(), "seen at two pixels in five");
        seen.seen = (x, y) -> x % 5 < 2 ? SunkStreams.SEEN - 1 : 0;
        assertEquals(LENGTH, seen.sunk(), "the record's own noise");
        seen.seen = (x, y) -> x % 5 < 1 ? 60 : 0;
        assertEquals(LENGTH, seen.sunk(), "a shadow here and there");
        river.drained = (x, y) -> false;
        assertEquals(0, river.sunk(), "a river of the record's own");
    }

    /** The river map closes the gaps between streams that run close to each other, wider than it marks them. */
    @Test
    void waterLaidBetweenSunkStreamsGoesWithThem() {
        Ground ground = new Ground();
        ground.stream = (x, y) -> x >= 0 && x < LENGTH && y >= 0 && y < 12;
        for (int seen : new int[] {0, SunkStreams.SEEN}) {
            ground.seen = (x, y) -> y > 5 ? seen : 0;
            SunkStreams streams = new SunkStreams(ground);
            assertTrue(ground.ground(streams, 50, 1));
            assertEquals(seen == 0, ground.ground(streams, 50, 8), "seen " + seen);
        }
        ground.seen = (x, y) -> 0;
        ground.drained = (x, y) -> false;
        for (boolean surveyed : new boolean[] {false, true}) {
            ground.surveyed = surveyed;
            assertFalse(ground.ground(new SunkStreams(ground), 50, 8), "no stream it could go with");
        }
    }

    @Test
    void whereEveryBrookIsMappedTheMapDecides() {
        Ground iceland = new Ground();
        iceland.surveyed = true;
        iceland.basalt = false;
        iceland.warmth = -2;
        iceland.cover = (x, y) -> GRASS;
        iceland.metres = (x, y) -> y == 0 ? 0.0 : 100;
        iceland.mapped = (x, y) -> x >= 90;
        SunkStreams streams = new SunkStreams(iceland);
        for (int x = 0; x < 88; x++) assertTrue(iceland.ground(streams, x, 0), "at " + x);
        for (int x = 90; x < LENGTH; x++) assertFalse(iceland.ground(streams, x, 0), "mapped at " + x);
        assertEquals(SunkStreams.MAPPED, iceland.asked);
        iceland.seen = (x, y) -> 50;
        assertEquals(0, iceland.sunk(), "seen, though not mapped");
        iceland.seen = (x, y) -> 0;
        iceland.mapped = (x, y) -> true;
        assertEquals(0, iceland.sunk());
        // The rules for lava do not take what the map has.
        iceland.basalt = true;
        iceland.warmth = 20;
        iceland.cover = (x, y) -> BARE;
        iceland.metres = (x, y) -> 100.0;
        assertEquals(0, iceland.sunk());
    }

    @Test
    void theOrderOfQuestionsChangesNoAnswer() {
        for (int round = 0; round < 8; round++) {
            int seed = round;
            Ground ground = new Ground();
            ground.surveyed = round == 0;
            ground.mapped = (x, y) -> (x >> 5) % 2 == 0;
            ground.stream = (x, y) -> x >= 0 && x < LENGTH && y >= 0 && y < LENGTH && (x + y * 3) % 37 < 2;
            ground.drained = (x, y) -> true;
            ground.seen = (x, y) -> new Random(seed + (x >> 5) * 31 + (y >> 5) * 7L).nextInt(3) == 0 ? 50 : 0;
            ground.cover = (x, y) -> new Random(seed + (x >> 6) * 17 + (y >> 6) * 5L).nextInt(5) < 3 ? BARE : GRASS;
            ground.metres = (x, y) -> (x >> 6) % 3 == 0 && ground.stream.at(x, y) ? 50.0 : 100;
            SunkStreams forwards = new SunkStreams(ground), backwards = new SunkStreams(ground);
            boolean[] first = new boolean[LENGTH * LENGTH];
            int sunk = 0, pixels = 0;
            for (int k = 0; k < first.length; k++) {
                if (!ground.stream.at(k % LENGTH, k / LENGTH)) continue;
                pixels++;
                if (first[k] = ground.ground(forwards, k % LENGTH, k / LENGTH)) sunk++;
            }
            assertTrue(sunk > 0 && sunk < pixels, sunk + " of " + pixels);
            for (int k = first.length - 1; k >= 0; k--) {
                if (!ground.stream.at(k % LENGTH, k / LENGTH)) continue;
                if (k % 5000 == 0) backwards.shed();
                assertEquals(first[k], ground.ground(backwards, k % LENGTH, k / LENGTH), "round " + round);
            }
        }
    }

    @Test
    void whatWasRefusedIsNotKept() {
        Ground ground = new Ground();
        ground.refused = true;
        SunkStreams streams = new SunkStreams(ground);
        assertThrows(RefusedDataException.class, () -> ground.ground(streams, 50, 0));
        ground.refused = false;
        assertTrue(ground.ground(streams, 50, 0));
    }
}
