package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link OpenSea} over seas and rivers drawn here, in samples 64 blocks apart (#329, #400). */
@Timeout(60)
class OpenSeaTest {
    /** 2 for open sea, 1 for other water, 0 for land. */
    @FunctionalInterface private interface Drawn { int at(int sx, int sz); }

    private static OpenSea sea(Drawn drawn) {
        return new OpenSea((cx, cz) -> {
            long[] mask = new long[8];
            for (int k = 0; k < 256; k++) {
                int kind = drawn.at(cx * 16 + k % 16, cz * 16 + k / 16);
                if (kind != 0) mask[(kind == 2 ? 4 : 0) + (k >> 6)] |= 1L << (k & 63);
            }
            return mask;
        });
    }

    /** Asks each place alone, then all of them in several orders and from eight threads: every answer is the same. */
    private static boolean[] alwaysTheSame(Drawn drawn, List<int[]> places) throws Exception {
        boolean[] alone = new boolean[places.size()];
        for (int k = 0; k < alone.length; k++) alone[k] = sea(drawn).joins(places.get(k)[0], places.get(k)[1]);
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < alone.length; k++) order.add(k);
        for (int turn = 0; turn < 4; turn++) {
            if (turn == 1) Collections.reverse(order);
            if (turn > 1) Collections.shuffle(order, new Random(turn));
            OpenSea one = sea(drawn);
            try (ExecutorService pool = Executors.newFixedThreadPool(turn == 3 ? 8 : 1)) {
                List<Future<Boolean>> asked = new ArrayList<>();
                for (int k : order) asked.add(pool.submit(() -> one.joins(places.get(k)[0], places.get(k)[1])));
                for (int k = 0; k < alone.length; k++)
                    assertEquals(alone[order.get(k)], asked.get(k).get(), "turn " + turn + " at " + places.get(order.get(k))[0] + ", " + places.get(order.get(k))[1]);
            }
        }
        return alone;
    }

    @Test
    void aWideWaterHasTheSameAnswersInAnyOrder() throws Exception {
        // 410 by 115 km of water, open to the sea at its east end only, asked from the west.
        int wide = 6400, high = 1800;
        Drawn drawn = (x, z) -> z < 0 || z >= high || x < 0 ? 0 : x < wide ? 1 : 2;
        List<int[]> places = new ArrayList<>();
        for (int x = 0; x < wide; x += 310) places.add(new int[] {x, high / 2});
        for (int d : new int[] {1, 40, 130, 312, 700}) places.add(new int[] {wide - d, 20});
        for (boolean joins : alwaysTheSame(drawn, places)) assertTrue(joins);
    }

    @Test
    void waterTooWideToFollowHasOneBorderBetweenItsAnswers() throws Exception {
        // As high, and twice as long: from its west end the sea is out of reach, whoever asked nearer to it before.
        int wide = 12800, high = 1800;
        Drawn drawn = (x, z) -> z < 0 || z >= high || x < 0 ? 0 : x < wide ? 1 : 2;
        List<int[]> places = new ArrayList<>();
        for (int x = 0; x < wide; x += 640) places.add(new int[] {x, high / 2});
        boolean[] joins = alwaysTheSame(drawn, places);
        assertFalse(joins[0]);
        assertTrue(joins[joins.length - 1]);
        for (int k = 1; k < joins.length; k++) assertTrue(joins[k] || !joins[k - 1], "the answer changes once");
    }

    @Test
    void aGulfOpenToTheSouthJoinsTheSea() throws Exception {
        // 200 by 230 km, asked at its head, its sides and its mouth.
        int wide = 3125, high = 3594;
        Drawn drawn = (x, z) -> z >= high ? 2 : z >= 0 && x >= 0 && x < wide ? 1 : 0;
        List<int[]> places = List.of(new int[] {wide / 2, 0}, new int[] {0, 0}, new int[] {wide - 1, 0}, new int[] {0, high / 2}, new int[] {wide / 2, high / 2}, new int[] {wide / 2, high - 1});
        for (boolean joins : alwaysTheSame(drawn, places)) assertTrue(joins);
    }

    @Test
    void aRiverOneSampleWideJoinsTheSeaAcrossTheBordersOfSquares() throws Exception {
        // It winds: along odd and even rows, over every border on its way, and down a border itself.
        Drawn drawn = (x, z) -> x >= 1200 ? 2 : z == 63 && x >= 700 || x == 700 && z >= 63 && z <= 383 || z == 383 && x >= 255 && x <= 700 || x == 255 && z >= 127 && z <= 383 || z == 127 && x >= 0 && x <= 255 ? 1 : 0;
        List<int[]> places = new ArrayList<>();
        for (int x : new int[] {0, 126, 127, 128, 129, 254, 255}) places.add(new int[] {x, 127});
        for (int z : new int[] {128, 255, 256, 383}) places.add(new int[] {255, z});
        for (int x : new int[] {895, 896, 1023, 1024, 1199}) places.add(new int[] {x, 63});
        for (boolean joins : alwaysTheSame(drawn, places)) assertTrue(joins);
    }

    @Test
    void waterCutOffByOneSampleOfLandDoesNotJoinTheSea() throws Exception {
        Drawn drawn = (x, z) -> x >= 300 ? 2 : x == 299 ? 0 : x >= 0 && z >= 0 && z < 40 ? 1 : 0;
        for (boolean joins : alwaysTheSame(drawn, List.of(new int[] {0, 0}, new int[] {128, 20}, new int[] {298, 39}))) assertFalse(joins);
    }

    @Test
    void neighboursOnTheTwoSidesOfALandInOneSquareAreToldApart() throws Exception {
        // Two waters in one square: one leaves it, goes round and comes back to the sea, the other is a lake.
        Drawn drawn = (x, z) -> z == 200 ? 2 : x == 10 && z < 200 && z >= 5 ? 1 : x == 12 && z >= 5 && z < 199 ? 1 : 0;
        boolean[] joins = alwaysTheSame(drawn, List.of(new int[] {10, 5}, new int[] {12, 5}));
        assertTrue(joins[0]);
        assertFalse(joins[1]);
    }

    @Test
    void aWalkCutShortSaysNothingAboutItsNeighbours() throws Exception {
        // One water comes through a square twice: beside a sheet without end in the west, and, after a way of twenty squares,
        // as a channel to the sea in the east. From the first the sheet uses up the walk; from the second the sea is near.
        Drawn drawn = (x, z) -> x >= 3200 ? 2 : x < 0 || z == 5 && x <= 30 || x == 30 && z <= 5 && z >= -1280 || z == -1280 && x >= 30 && x <= 200
                || x == 200 && z >= -1280 && z <= 100 || z == 100 && x >= 40 ? 1 : 0;
        boolean[] joins = alwaysTheSame(drawn, List.of(new int[] {10, 5}, new int[] {50, 100}, new int[] {200, 0}, new int[] {-6000, 90}));
        assertFalse(joins[0]);
        assertTrue(joins[1]);
        assertTrue(joins[2]);
        assertFalse(joins[3]);
    }

    @Test
    void onlyTheWaterAskedAboutIsFollowed() {
        // Beside the open sea a river runs inland, and a tile of the map far up it cannot be read.
        java.util.concurrent.atomic.AtomicLong read = new java.util.concurrent.atomic.AtomicLong();
        OpenSea sea = new OpenSea((cx, cz) -> {
            read.incrementAndGet();
            if (cx < -100) throw new IllegalStateException("missing");
            long[] mask = new long[8];
            for (int k = 0; k < 256; k++) {
                int x = cx * 16 + k % 16, z = cz * 16 + k / 16, kind = x >= 100 ? 2 : z == 20 && x < 90 ? 1 : 0;
                if (kind != 0) mask[(kind == 2 ? 4 : 0) + (k >> 6)] |= 1L << (k & 63);
            }
            return mask;
        });
        assertTrue(sea.joins(110, 60));
        assertEquals(64, read.get(), "one square of 8 by 8 cells, read once");
        assertTrue(sea.joins(120, 5));
        assertEquals(64, read.get());
    }

    /** What a server refused counts as the sea for now, but nobody may keep that; what the map has settles it wherever it can. */
    @Test
    void waterThatOnlyARefusedFileCouldTellOfIsNeverAnsweredForCertain() {
        // Cells from x = 320 to 480 and z < 128 are refused. One lake touches them, one is shut in, one river runs past them to the sea, and one only ends there.
        Drawn drawn = (x, z) -> x >= 600 ? 2 : x >= 320 && x < 480 && z >= 0 && z < 128 ? 3
                : x >= 200 && x < 320 && z >= 10 && z < 20 || x >= 20 && x < 40 && z >= 10 && z < 20 || z == 128 && x >= 100 || z == 60 && x >= 60 && x < 320 || z == 60 && x >= 480 ? 1 : 0;
        for (int turn = 0; turn < 2; turn++) {
            OpenSea sea = new OpenSea((cx, cz) -> {
                boolean refused = false;
                long[] mask = new long[8];
                for (int k = 0; k < 256; k++) {
                    int kind = drawn.at(cx * 16 + k % 16, cz * 16 + k / 16);
                    refused |= kind == 3;
                    if (kind != 0) mask[(kind >= 2 ? 4 : 0) + (k >> 6)] |= 1L << (k & 63);
                }
                return refused ? java.util.Arrays.copyOf(mask, 9) : mask;
            });
            int[][] places = {{205, 15}, {400, 50}, {25, 15}, {110, 128}, {70, 60}, {490, 60}, {610, 0}};
            Boolean[] certain = {null, null, false, true, null, true, true};
            for (int at = 0; at < places.length; at++) {
                int k = turn == 0 ? at : places.length - 1 - at, x = places[k][0], z = places[k][1];
                // Asked twice: what is unknown stays so.
                for (int again = 0; again < 2; again++) {
                    if (certain[k] == null) org.junit.jupiter.api.Assertions.assertThrows(io.earthplatform.geography.RefusedDataException.class, () -> sea.certainlyJoins(x, z), x + ", " + z);
                    else assertEquals(certain[k], sea.certainlyJoins(x, z), x + ", " + z);
                    assertEquals(certain[k] == null || certain[k], sea.joins(x, z), x + ", " + z);
                }
            }
        }
    }
}
