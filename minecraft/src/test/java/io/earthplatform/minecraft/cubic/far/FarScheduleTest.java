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
}
