package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FarScheduleTest {
    private static List<Long> drain(FarSchedule schedule) {
        List<Long> out = new ArrayList<>();
        for (long key; (key = schedule.take()) != FarSchedule.NONE; ) out.add(key);
        return out;
    }

    @Test void aClientThatNeverPlansAgainGetsItsColumnsInTheOrderAsked() {
        FarSchedule schedule = new FarSchedule();
        for (long key : new long[] {5, 3, 9, 1}) schedule.put(key, false);
        assertEquals(List.of(5L, 3L, 9L, 1L), drain(schedule));
    }

    @Test void aNewPlanComesBeforeAllThatWaitsAndItsTopUpsAfterItsHead() {
        FarSchedule schedule = new FarSchedule();
        for (long key = 1; key <= 6; key++) schedule.put(key, false);
        assertEquals(1, schedule.take());
        // The player turned: 20 and 21 are in view now, 5 still matters, the rest fell behind.
        schedule.again();
        schedule.put(20, false);
        schedule.put(5, false);
        schedule.put(21, false);
        // Topping up further down the same plan.
        schedule.put(22, false);
        assertEquals(List.of(20L, 5L, 21L, 22L, 2L, 3L, 4L, 6L), drain(schedule));
    }

    @Test void aColumnWaitsOnceHoweverOftenItIsAskedFor() {
        FarSchedule schedule = new FarSchedule();
        for (int round = 0; round < 5000; round++) {
            schedule.again();
            for (long key = 0; key < 8; key++) schedule.put((key + round) % 8, key == 0);
        }
        assertEquals(8, schedule.size());
        assertTrue(schedule.waits(3));
        List<Long> order = drain(schedule);
        assertEquals(8, order.size());
        assertEquals(4999 % 8, order.get(0));
        assertFalse(schedule.waits(3));
    }

    @Test void aZoomedViewsColumnIsKnownWhenTaken() {
        FarSchedule schedule = new FarSchedule();
        schedule.put(7, true);
        schedule.put(8, false);
        assertEquals(7, schedule.take());
        assertTrue(schedule.zoomedTaken());
        assertEquals(8, schedule.take());
        assertFalse(schedule.zoomedTaken());
    }

    @Test void rootAtOriginCannotEndTheQueue() {
        long origin = Far.key(Far.MAX_LEVEL, 0, 0);
        assertEquals(Long.MIN_VALUE, origin);
        assertFalse(Far.valid(FarSchedule.NONE));
        FarSchedule queue = new FarSchedule();
        queue.put(origin, true);
        queue.put(0, false);
        assertEquals(List.of(origin, 0L), drain(queue));
    }

    @Test void arbitraryTurnsTakesAndTopUpsMatchAReferenceList() {
        var random = new java.util.Random(3891);
        FarSchedule queue = new FarSchedule();
        var expected = new ArrayList<Long>();
        var flags = new java.util.HashMap<Long, Boolean>();
        int cursor = 0;
        for (int step = 0; step < 100000; step++) {
            int action = random.nextInt(14);
            if (action >= 12) {
                long key = random.nextInt(640);
                int at = expected.indexOf(key);
                assertEquals(at >= 0, queue.drop(key));
                if (at >= 0) {
                    expected.remove(at);
                    flags.remove(key);
                    if (at < cursor) cursor--;
                }
            } else if (action == 0) {
                queue.again();
                cursor = 0;
            } else if (action <= 3 && !expected.isEmpty()) {
                long key = expected.removeFirst();
                cursor = Math.max(0, cursor - 1);
                assertEquals(key, queue.take());
                assertEquals(flags.remove(key).booleanValue(), queue.zoomedTaken());
                assertFalse(queue.waits(key));
            } else {
                long key = random.nextInt(640);
                boolean zoom = random.nextBoolean();
                int previous = expected.indexOf(key);
                if (previous >= 0) {
                    expected.remove(previous);
                    if (previous < cursor) cursor--;
                }
                expected.add(cursor++, key);
                flags.put(key, zoom);
                queue.put(key, zoom);
            }
            assertEquals(expected.size(), queue.size());
        }
        assertEquals(expected, drain(queue));
        for (long key = 0; key < 100; key++) queue.put(key, false);
        queue.again();
        assertEquals(100, queue.clear());
        assertEquals(FarSchedule.NONE, queue.take());
        queue.put(7, false);
        queue.put(3, true);
        assertEquals(List.of(7L, 3L), drain(queue));
    }
}
