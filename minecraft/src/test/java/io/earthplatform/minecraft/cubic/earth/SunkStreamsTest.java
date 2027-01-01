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
        Pixel<Boolean> rock = (x, y) -> true;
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
        @Override public boolean basalt(int column, int row) { return basalt && rock.at(x(column), row - LINE); }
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
        grass.cover = (x, y) -> Math.abs(y) <= SunkStreams.BESIDE ? WorldCoverSource.NO_DATA : Math.floorMod(x, 16) < 5 ? GRASS : Math.floorMod(x, 16) < 11 ? BARE : x % 2 == 0 ? WorldCoverSource.WATER : WorldCoverSource.NO_DATA;
        assertEquals(LENGTH, grass.sunk(), "water is no land that could be bare");
        grass.cover = (x, y) -> WorldCoverSource.NO_DATA;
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
        ground.stream = (x, y) -> x >= 0 && x < 100 && y >= 0 && y < 12;
        SunkStreams streams = new SunkStreams(ground);
        for (int y = 1; y < 11; y++) assertTrue(ground.ground(streams, 50, y), "row " + y);
        // Seen anywhere, it is a river that the streams run beside, and stays as far as it reaches.
        ground.seen = (x, y) -> y > 5 && x == 90 ? SunkStreams.SEEN : 0;
        streams = new SunkStreams(ground);
        for (int y = 1; y < 11; y++) assertEquals(y < 2, ground.ground(streams, 50, y), "row " + y);
        ground.seen = (x, y) -> 0;
        ground.drained = (x, y) -> false;
        for (boolean surveyed : new boolean[] {false, true}) {
            ground.surveyed = surveyed;
            assertFalse(ground.ground(new SunkStreams(ground), 50, 8), "no stream it could go with");
        }
        // Not joined to the stream, but laid as near to it as the map lays any.
        ground.surveyed = false;
        ground.drained = (x, y) -> y == 0;
        for (int away = 2; away < 6; away++) {
            int row = away;
            ground.stream = (x, y) -> x >= 0 && x < LENGTH && (y == 0 || y == row && x >= 50 && x < 60);
            assertEquals(away <= 3, ground.ground(new SunkStreams(ground), 55, away), away + " pixels away");
        }
    }

    /** A river that was seen has its say wherever it is, beside a stream that sinks or across it. */
    @Test
    void aSeenRiverByASunkStreamStays() {
        for (int away : new int[] {3, 20}) {
            Ground ground = new Ground();
            ground.stream = (x, y) -> x >= 0 && x < LENGTH && (y == 0 || y >= away && y < away + 4);
            ground.drained = (x, y) -> y == 0;
            // Nine pixels in ten.
            ground.seen = (x, y) -> y > 0 && (x * 7 + y * 3) % 10 != 0 ? 100 : 0;
            SunkStreams streams = new SunkStreams(ground);
            for (int x = 2; x < LENGTH - 2; x++) {
                assertTrue(ground.ground(streams, x, 0), "the stream at " + x);
                for (double y = away - 1; y < away + 5; y += 0.5) assertFalse(ground.ground(streams, x, y), away + " away: the river at " + x + ", " + y);
            }
        }
        // A broad river keeps the cells at its crossing as they are, a narrow one only its own pixels.
        for (int wide : new int[] {2, 4}) {
            Ground crossed = new Ground();
            crossed.stream = (x, y) -> y == 0 && x >= 0 && x < LENGTH || x >= 100 && x < 100 + wide && Math.abs(y) < 60;
            // The river map marks the pixels three to each side of a stream as drained too, and so a piece of the river it crosses.
            crossed.drained = (x, y) -> Math.abs(y) <= 3;
            crossed.seen = (x, y) -> x >= 100 && x < 100 + wide ? 100 : 0;
            SunkStreams streams = new SunkStreams(crossed);
            for (int y = -58; y < 58; y++) for (int x = 100; x < 100 + wide; x++) assertFalse(crossed.ground(streams, x, y), wide + " wide: the river at " + x + ", " + y);
            for (int x : wide == 2 ? new int[] {70, 90, 110, 140} : new int[] {70, 140}) assertTrue(crossed.ground(streams, x, 0), wide + " wide: the stream at " + x);
        }
    }

    /** A river the record saw in stretches, whose course the elevation has too, beside a stream as long that nobody saw: too few are seen for the cells, and what was seen in one run has its say. */
    @Test
    void whatWasSeenInOneRunStays() {
        Ground ground = new Ground();
        ground.stream = (x, y) -> x >= 0 && x < LENGTH && (y == 0 || y == 20);
        ground.drained = (x, y) -> Math.abs(y) <= 3 || Math.abs(y - 20) <= 3;
        ground.metres = (x, y) -> y == 0 || y == 20 ? 91.0 : 100;
        ground.seen = (x, y) -> y == 20 && x % 50 < 14 ? 80 : 0;
        SunkStreams streams = new SunkStreams(ground);
        for (int x = 0; x < LENGTH; x++) {
            if (x % 50 < 14) assertFalse(ground.ground(streams, x, 20), "the river at " + x);
            assertTrue(ground.ground(streams, x, 0), "the stream at " + x);
        }
        for (int length : new int[] {SunkStreams.RUN, SunkStreams.RUN + 1}) {
            // Across the edge of a cell at 80.
            ground.seen = (x, y) -> y == 20 && x >= 75 && x < 75 + length ? 80 : 0;
            SunkStreams there = new SunkStreams(ground), back = new SunkStreams(ground);
            for (int k = 0; k < length; k++) {
                assertEquals(length == SunkStreams.RUN, ground.ground(there, 75 + k, 20), length + " pixels, at " + k);
                assertEquals(length == SunkStreams.RUN, ground.ground(back, 75 + length - 1 - k, 20), length + " pixels, backwards, at " + k);
            }
        }
    }

    /** A short piece that runs on over rock that is not judged is left whole, not cut where the rock changes. */
    @Test
    void aPieceIsNotCutWhereTheRockChanges() {
        for (int edge : new int[] {1000, 88}) {
            Ground ground = new Ground();
            ground.metres = (x, y) -> y != 0 ? 100.0 : x >= 64 && x < 76 || x >= 100 && x < 112 ? 90.0 : 91;
            ground.rock = (x, y) -> x != edge;
            SunkStreams streams = new SunkStreams(ground);
            for (int x = 80; x < 96; x++) assertEquals(edge != 88, ground.ground(streams, x, 0), "edge " + edge + ", at " + x);
        }
    }

    /** Cloud or a bridge hid some pixels of it, and a dry gully runs 700 metres away. */
    @Test
    void aSeenRiverIsNotCutWhereItWasHidden() {
        Ground ground = new Ground();
        ground.stream = (x, y) -> x >= 0 && x < LENGTH && (y == 0 || y >= 23 && y < 26);
        ground.drained = (x, y) -> y == 0;
        ground.seen = (x, y) -> y > 0 && x % 50 >= 6 ? 80 : 0;
        SunkStreams streams = new SunkStreams(ground);
        for (int x = 0; x < LENGTH; x++) {
            assertFalse(ground.ground(streams, x, 24), "the river at " + x);
            assertTrue(ground.ground(streams, x, 0), "the gully at " + x);
        }
    }

    /** The land cover saw the Suguta here and there under its bare banks, where the record of the water never did. */
    @Test
    void waterOfTheLandCoverKeepsAStream() {
        Ground ground = new Ground();
        ground.cover = (x, y) -> y == 0 && x % 32 == 8 ? WorldCoverSource.WATER : BARE;
        assertEquals(0, ground.sunk(), "by nine pixels in 32");
        ground.cover = (x, y) -> y == SunkStreams.BESIDE && Math.floorMod(x, 4) == 0 ? WorldCoverSource.WATER : BARE;
        assertEquals(0, ground.sunk(), "close beside it");
        ground.cover = (x, y) -> y > SunkStreams.BESIDE ? WorldCoverSource.WATER : BARE;
        assertEquals(LENGTH, ground.sunk(), "farther off");
        ground.cover = (x, y) -> y == 0 && x == 50 ? WorldCoverSource.WATER : BARE;
        assertEquals(LENGTH, ground.sunk(), "a pond or a shadow here and there");
        ground.cover = (x, y) -> y == 0 && x % 32 == 8 ? WorldCoverSource.WATER : BARE;
        ground.metres = (x, y) -> y == 0 ? SunkStreams.SEA - 0.1 : 10;
        assertEquals(LENGTH, ground.sunk(), "the sea");
    }

    /** A short piece that the rules for a cell leave has nowhere to come from, or to go to. */
    @Test
    void aShortPieceBetweenTwoThatSinkGoesToo() {
        Ground ground = new Ground();
        // Valleys on both sides of the fifth cell, each too short for its own, and enough for the one between them.
        ground.metres = (x, y) -> y != 0 ? 100.0 : x >= 64 && x < 76 || x >= 100 && x < 112 ? 90.0 : 91;
        assertEquals(LENGTH, ground.sunk());
        ground.cover = (x, y) -> y == 0 && x == 88 ? WorldCoverSource.WATER : BARE;
        assertTrue(ground.sunk() < LENGTH, "the land cover has water in it");
        ground.cover = (x, y) -> BARE;
        ground.seen = (x, y) -> x == 88 ? 50 : 0;
        assertTrue(ground.sunk() < LENGTH, "the record has");
        ground.seen = (x, y) -> 0;
        ground.stream = (x, y) -> x >= 0 && x < LENGTH && y == 0 || x == 88 && y >= 0 && y < 100;
        ground.drained = (x, y) -> true;
        ground.metres = (x, y) -> y > 0 && x == 88 ? 80.0 : y != 0 ? 100.0 : x >= 64 && x < 76 || x >= 100 && x < 112 ? 90.0 : 91;
        assertTrue(ground.sunk() < LENGTH, "a brook joins it");
        Ground spring = new Ground();
        spring.metres = (x, y) -> y != 0 ? 100.0 : x < 16 ? 90.0 : 91;
        SunkStreams streams = new SunkStreams(spring);
        assertFalse(spring.ground(streams, 5, 0), "a stream that starts there, and sinks farther down");
        assertTrue(spring.ground(streams, 40, 0));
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

    /** The course drained from the elevation strays from the mapped one, by 457 metres on the Hvítá's own plain. */
    @Test
    void aSurveyedRiverIsNotCutWhereItsCourseStrays() {
        Ground iceland = new Ground();
        iceland.surveyed = true;
        iceland.mapped = (x, y) -> Math.abs(457 * Math.sin(x / 20.0)) <= iceland.asked;
        assertEquals(0, iceland.sunk());
        iceland.mapped = (x, y) -> 600 <= iceland.asked;
        assertEquals(LENGTH, iceland.sunk());
        double[][] strays = {{64.3587, -20.2251}, {64.3690, -20.2357}, {63.7451, -19.5137}, {65.5777, -19.5530}};
        for (double[] at : strays) {
            assertFalse(io.earthplatform.geography.globe.IcelandicRivers.near(at[0], at[1], 250), "at " + at[0]);
            assertTrue(io.earthplatform.geography.globe.IcelandicRivers.near(at[0], at[1], SunkStreams.MAPPED), "at " + at[0]);
        }
    }

    @Test
    void theOrderOfQuestionsChangesNoAnswer() {
        for (int round = 0; round < 8; round++) {
            int seed = round;
            Ground ground = new Ground();
            ground.surveyed = round == 0;
            ground.mapped = (x, y) -> (x >> 5) % 2 == 0;
            ground.stream = (x, y) -> x >= 0 && x < LENGTH && y >= 0 && y < LENGTH && (x + y * 3) % 37 < 2;
            ground.drained = (x, y) -> new Random(seed + (x >> 4) * 13 + (y >> 4) * 29L).nextInt(5) > 0;
            ground.seen = (x, y) -> new Random(seed + (x >> 5) * 31 + (y >> 5) * 7L).nextInt(3) == 0 ? 50 : 0;
            ground.cover = (x, y) -> new Random(seed + (x >> 6) * 17 + (y >> 6) * 5L).nextInt(5) < 3 ? (x * 5 + y) % 97 == 0 && new Random(seed + (x >> 5) * 11 + (y >> 5) * 3L).nextInt(40) == 0 ? WorldCoverSource.WATER : BARE : GRASS;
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
            SunkStreams together = new SunkStreams(ground);
            java.util.stream.IntStream.range(0, first.length).parallel().filter(k -> ground.stream.at(k % LENGTH, k / LENGTH))
                    .forEach(k -> assertEquals(first[k], ground.ground(together, k % LENGTH, k / LENGTH), "many threads"));
        }
    }

    /** Workers side by side want the same cells: each is judged by one of them. */
    @Test
    void oneWorkerJudgesACellForAll() throws Exception {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        Ground alone = new Ground(), many = new Ground();
        for (Ground ground : new Ground[] {alone, many}) ground.seen = (x, y) -> {
            asked.incrementAndGet();
            try { Thread.sleep(0, 100_000); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return 0;
        };
        assertTrue(alone.ground(new SunkStreams(alone), 52, 0));
        int once = asked.getAndSet(0);
        SunkStreams streams = new SunkStreams(many);
        var start = new java.util.concurrent.CyclicBarrier(8);
        var failed = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        Thread[] workers = new Thread[8];
        for (int k = 0; k < workers.length; k++) (workers[k] = new Thread(() -> {
            try {
                start.await();
                assertTrue(many.ground(streams, 52, 0));
            } catch (Throwable problem) { failed.add(problem); }
        })).start();
        for (Thread worker : workers) worker.join();
        assertEquals(java.util.List.of(), java.util.List.copyOf(failed));
        assertEquals(once, asked.get());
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
