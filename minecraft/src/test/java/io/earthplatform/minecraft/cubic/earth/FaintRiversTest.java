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

/** {@link FaintRivers} on drawn pixels: {@code #} river, {@code ~} the land cover's water, {@code =} both, {@code .} neither. */
class FaintRiversTest {
    private static final int BUILT = WorldCoverSource.BUILT_UP, GRASS = WorldCoverSource.GRASSLAND, WATER = WorldCoverSource.WATER;

    private static final class Drawn implements FaintRivers.Site {
        final String[] rows;
        int west = 1000, seen, drainedAt = -1, land = BUILT, reads;
        boolean refused;

        Drawn(String... rows) { this.rows = rows; }

        private char at(int column, int row) {
            int x = Math.floorMod(column - west, SurfaceWaterSource.ACROSS), y = row - 1000;
            return y < 0 || y >= rows.length || x >= rows[y].length() ? '.' : rows[y].charAt(x);
        }

        @Override public double strength(int column, int row) { return at(column, row) == '#' || at(column, row) == '=' ? 0.9 : 0; }

        @Override public int seen(int column, int row) {
            reads++;
            if (refused) throw new RefusedDataException("refused");
            return seen;
        }

        @Override public boolean drained(int column, int row) { return column - west == drainedAt; }
        @Override public int cover(int column, int row, int part) { return at(column, row) == '~' || at(column, row) == '=' ? WATER : land; }

        /** The answer in the middle of a pixel. */
        boolean ground(FaintRivers rivers, int x, int y) {
            double column = Math.floorMod(west + x, SurfaceWaterSource.ACROSS) + 0.5, row = 1000 + y + 0.5;
            return rivers.ground(SurfaceWaterSource.NORTH - row / SurfaceWaterSource.PIXELS_PER_DEGREE, column / SurfaceWaterSource.PIXELS_PER_DEGREE - 180);
        }

        boolean ground(int x, int y) { return ground(new FaintRivers(this), x, y); }
    }

    /** As the pond by Fort Wood: from the harbour's edge up the lawn. */
    private static Drawn pond() { return new Drawn("~~~......", "~~~####..", "~~~......"); }

    @Test
    void waterNeverSeenThatRunsFromTheHarbourUpALawnIsGround() {
        for (int x = 3; x < 7; x++) assertTrue(pond().ground(x, 1));
        assertFalse(pond().ground(1, 1), "nor is the harbour the river map's");
    }

    @Test
    void whateverSpeaksForItKeepsIt() {
        Drawn once = pond(), seen = new Drawn("...", "####", "..."), never = new Drawn("...", "####", "..."), stream = pond(), lawn = pond();
        once.seen = FaintRivers.SEEN;
        assertFalse(once.ground(4, 1), "by a shore, and seen now and then");
        never.seen = FaintRivers.SEEN - 1;
        assertTrue(never.ground(1, 1), "a yard between towers");
        seen.seen = FaintRivers.SEEN;
        assertFalse(seen.ground(1, 1), "a canal between houses, or a shadow: in doubt");
        stream.drainedAt = 6;
        assertFalse(stream.ground(3, 1), "a stream at its far end");
        lawn.land = GRASS;
        assertFalse(lawn.ground(4, 1), "no buildings");
        assertFalse(new Drawn("~~~......", "~~~###=..", "~~~......").ground(4, 1), "the land cover has some of it");
        assertFalse(new Drawn("~~.........~~", "~~#########~~", "~~.........~~").ground(6, 1), "it leads from one shore to another");
        assertFalse(new Drawn("~~~....", "~~~##..", "~~~....").ground(4, 1), "a rim along the shore, not a way inland");
    }

    @Test
    void partsWithAGapBetweenThemAreOneBody() {
        for (int gap = 0; gap <= 3; gap++) {
            Drawn drawn = new Drawn("####" + ".".repeat(gap) + "####");
            drawn.drainedAt = 7 + gap;
            assertEquals(gap >= FaintRivers.LINK, drawn.ground(0, 0), "gap of " + gap);
        }
    }

    @Test
    void betweenTwoBodiesOneThatStaysKeepsTheWater() {
        Drawn drawn = new Drawn("####..####");
        drawn.drainedAt = 9;
        double column = drawn.west + 5, row = 1000.5;
        assertTrue(drawn.ground(1, 0), "the one is ground");
        assertFalse(drawn.ground(7, 0), "the other a stream");
        assertFalse(new FaintRivers(drawn).ground(SurfaceWaterSource.NORTH - row / SurfaceWaterSource.PIXELS_PER_DEGREE, column / SurfaceWaterSource.PIXELS_PER_DEGREE - 180));
    }

    @Test
    void aLargeBodyIsNotJudgedFromEitherEnd() {
        for (int length : new int[] {FaintRivers.MOST, FaintRivers.MOST + 1}) for (int x : new int[] {0, length / 2, length - 1})
            assertEquals(length == FaintRivers.MOST, new Drawn("#".repeat(length)).ground(x, 0), length + " from " + x);
    }

    @Test
    void theOrderOfQuestionsChangesNoAnswer() {
        Random random = new Random(18);
        for (int round = 0; round < 60; round++) {
            String[] rows = new String[40];
            for (int j = 0; j < rows.length; j++) {
                StringBuilder row = new StringBuilder();
                for (int i = 0; i < 40; i++) row.append(random.nextInt(100) < 9 ? '#' : random.nextInt(100) < 2 ? '~' : '.');
                rows[j] = row.toString();
            }
            Drawn drawn = new Drawn(rows);
            // Across the date line too.
            if (round % 2 == 1) drawn.west = SurfaceWaterSource.ACROSS - 20;
            List<Integer> order = new ArrayList<>();
            for (int k = 0; k < 1600; k++) order.add(k);
            Collections.shuffle(order, random);
            FaintRivers one = new FaintRivers(drawn);
            int ground = 0;
            for (int k : order) {
                boolean answer = drawn.ground(one, k % 40, k / 40);
                assertEquals(drawn.ground(k % 40, k / 40), answer, "round " + round + " at " + k % 40 + ", " + k / 40);
                if (answer) ground++;
            }
            assertTrue(ground > 0 && ground < 1600);
        }
    }

    @Test
    void whatIsRefusedIsNotKept() {
        Drawn pond = pond();
        FaintRivers rivers = new FaintRivers(pond);
        pond.refused = true;
        assertThrows(RefusedDataException.class, () -> pond.ground(rivers, 4, 1));
        assertEquals(0, rivers.held());
        pond.refused = false;
        assertTrue(pond.ground(rivers, 4, 1));
        assertEquals(4, rivers.held());
        int reads = pond.reads;
        assertTrue(pond.ground(rivers, 6, 1));
        assertEquals(reads, pond.reads, "one walk for the whole body");
    }
}
