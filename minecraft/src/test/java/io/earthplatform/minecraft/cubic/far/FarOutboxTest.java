package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The order finished far columns are sent in: the newest plan's first, in its order, whenever they were finished. */
class FarOutboxTest {
    private static FarServer.Entry made(long key) { return FarServer.Entry.ofSections(key, 0, new short[256], null, new LevelChunkSection[0], false); }

    private static List<Long> drain(FarOutbox outbox) {
        List<Long> out = new ArrayList<>();
        for (FarOutbox.Item item; (item = outbox.take()) != null; ) out.add(item.key);
        return out;
    }

    @Test void columnsGoInTheOrderAskedHoweverTheyWereFinished() {
        FarOutbox outbox = new FarOutbox();
        for (long key : new long[] {5, 3, 9, 1}) outbox.ask(key, false);
        for (long key : new long[] {1, 9, 5}) assertTrue(outbox.finish(made(key)));
        assertEquals(List.of(5L, 9L, 1L), drain(outbox));
        assertEquals(1, outbox.size(), "3 is still being made");
        outbox.finish(made(3));
        assertEquals(List.of(3L), drain(outbox));
    }

    @Test void aNewPlanGoesFirstAndTakesWhatItStillWantsAlong() {
        FarOutbox outbox = new FarOutbox();
        for (long key = 1; key <= 6; key++) { outbox.ask(key, false); outbox.finish(made(key)); }
        outbox.again();
        for (long key : new long[] {20, 5, 21}) outbox.ask(key, false);
        outbox.finish(made(21));
        // 20 is not made yet: nothing waits for it.
        assertEquals(21 - 16, outbox.take().key);
        assertEquals(21, outbox.take().key);
        outbox.finish(made(20));
        assertEquals(List.of(20L, 1L, 2L, 3L, 4L, 6L), drain(outbox));
    }

    @Test void aColumnLetGoIsNotSentAndComesBackOnlyWhenAskedForAgain() {
        FarOutbox outbox = new FarOutbox();
        outbox.ask(1, true);
        outbox.ask(2, false);
        outbox.finish(made(1));
        assertEquals(1, outbox.zoomed());
        assertTrue(outbox.drop(1));
        assertFalse(outbox.drop(1));
        assertEquals(0, outbox.zoomed());
        assertFalse(outbox.finish(made(1)), "nobody's any more");
        assertNull(outbox.take());
        outbox.ask(1, false);
        FarServer.Entry first = made(1), newer = made(1);
        outbox.finish(first);
        outbox.finish(newer);
        outbox.finish(made(2));
        assertEquals(2, outbox.take().key);
        assertSame(newer, outbox.take().column, "the newest make goes");
        assertEquals(0, outbox.size());
    }

    @Test void onlyAnOlderPlansLastColumnMakesWay() {
        FarOutbox outbox = new FarOutbox();
        assertEquals(FarSchedule.NONE, outbox.outdated());
        for (long key = 1; key <= 3; key++) outbox.ask(key, false);
        assertEquals(FarSchedule.NONE, outbox.outdated(), "all of one plan");
        outbox.again();
        outbox.ask(3, false);
        assertEquals(2, outbox.outdated());
        outbox.drop(2);
        outbox.drop(1);
        assertEquals(FarSchedule.NONE, outbox.outdated());
    }

    @Test void arbitraryUseMatchesAReferenceList() {
        Random random = new Random(77);
        FarOutbox outbox = new FarOutbox();
        List<Long> order = new ArrayList<>();
        Set<Long> finished = new HashSet<>();
        int cursor = 0;
        for (int step = 0; step < 200_000; step++) {
            long key = random.nextInt(300);
            int at = order.indexOf(key), action = random.nextInt(20);
            if (action == 0) { outbox.again(); cursor = 0; }
            else if (action < 8) {
                if (at >= 0) { order.remove(at); if (at < cursor) cursor--; }
                order.add(cursor++, key);
                outbox.ask(key, false);
            } else if (action < 13) {
                assertEquals(at >= 0, outbox.finish(made(key)));
                if (at >= 0) finished.add(key);
            } else if (action < 15) {
                assertEquals(at >= 0, outbox.drop(key));
                if (at >= 0) { order.remove(at); if (at < cursor) cursor--; finished.remove(key); }
            } else {
                FarOutbox.Item item = outbox.take();
                int first = -1;
                for (int i = 0; i < order.size() && first < 0; i++) if (finished.contains(order.get(i))) first = i;
                if (first < 0) assertNull(item);
                else {
                    assertEquals(order.get(first), item.key);
                    finished.remove(order.remove(first));
                    if (first < cursor) cursor--;
                }
            }
            assertEquals(order.size(), outbox.size());
            assertEquals(finished.contains(key), outbox.finished(key));
        }
    }

    /** What the order costs with the most a player can have queued; the plain queue it replaced beside it. */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_VIEW_ORDER_BENCH", matches = "1")
    void cost() throws Exception {
        int n = FarServer.QUEUED, runs = 3000;
        List<FarServer.Entry> columns = new ArrayList<>();
        for (int i = 0; i < n; i++) columns.add(made(Far.key(3, i & 63, i >> 6)));
        List<FarServer.Entry> finishing = new ArrayList<>(columns);
        Collections.shuffle(finishing, new Random(1));
        long ordered = 0, plain = 0, again = 0, blocked = 0, sum = 0;
        for (int run = 0; run < runs; run++) {
            boolean counts = run >= runs / 2;
            long start = System.nanoTime();
            FarOutbox outbox = new FarOutbox();
            for (int i = 0; i < n; i++) outbox.ask(columns.get(i).key, false);
            for (int i = 0; i < n; i++) outbox.finish(finishing.get(i));
            for (FarOutbox.Item item; (item = outbox.take()) != null; ) sum += item.key;
            if (counts) ordered += System.nanoTime() - start;

            start = System.nanoTime();
            LongOpenHashSet queued = new LongOpenHashSet();
            ArrayDeque<FarServer.Entry> outgoing = new ArrayDeque<>();
            for (int i = 0; i < n; i++) queued.add(columns.get(i).key);
            for (int i = 0; i < n; i++) outgoing.add(finishing.get(i));
            for (FarServer.Entry entry; (entry = outgoing.poll()) != null; ) { queued.remove(entry.key); sum += entry.key; }
            if (counts) plain += System.nanoTime() - start;

            outbox = new FarOutbox();
            for (int i = 0; i < n; i++) outbox.ask(columns.get(i).key, false);
            start = System.nanoTime();
            outbox.again();
            for (int i = 0; i < 2048; i++) outbox.ask(finishing.get(i).key, false);
            if (counts) again += System.nanoTime() - start;
            outbox.finish(made(-5));
            // The one finished column stands last: the longest look there is.
            outbox = new FarOutbox();
            for (int i = 0; i < n; i++) outbox.ask(columns.get(i).key, false);
            outbox.finish(columns.get(n - 1));
            start = System.nanoTime();
            sum += outbox.take().key;
            if (counts) blocked += System.nanoTime() - start;
        }
        double each = 1000.0 * (runs - runs / 2);
        String line = String.format("%d columns asked for, finished and taken: %.0f us in order, %.0f us with the plain queue; a new plan of 2048: %.0f us; the last of %d found behind unfinished ones: %.0f us (%d)%n",
                n, ordered / each, plain / each, again / each, n, blocked / each, sum & 1);
        System.out.print(line);
        String file = System.getenv("EARTH_VIEW_ORDER_OUT");
        if (file != null) java.nio.file.Files.writeString(java.nio.file.Path.of(file), line, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
    }
}
