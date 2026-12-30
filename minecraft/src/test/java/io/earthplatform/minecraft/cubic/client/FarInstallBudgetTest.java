package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FarInstallBudgetTest {
    private static final long MS = 1_000_000L, SECOND = 1_000 * MS, PER_TICK = 8 * MS;

    private long now;
    private long largest, longestGap, lastWork;

    /** Runs frames of {@code frame} for {@code seconds}, spending every grant on columns of {@code column}; returns what was spent. */
    private long run(FarInstallBudget budget, long frame, long column, int seconds) {
        long spent = 0;
        largest = longestGap = 0;
        lastWork = now;
        for (long end = now + seconds * SECOND; now < end; now += frame) {
            long grant = budget.grant(now, frame, true), used = 0;
            while (used < grant) used += column;
            budget.spent(used);
            spent += used;
            largest = Math.max(largest, used);
            if (used > 0) {
                longestGap = Math.max(longestGap, now - lastWork);
                lastWork = now;
            }
        }
        return spent;
    }

    @ParameterizedTest @ValueSource(ints = {20, 60, 144, 240})
    void aSecondGivesTheSameAtAnyFrameRateInSharesOfAFrame(int fps) {
        var budget = new FarInstallBudget(PER_TICK);
        long frame = SECOND / fps, column = 5_000;
        long spent = run(budget, frame, column, 10);
        // 8 ms for each of a second's twenty ticks.
        assertEquals(10 * 160.0, spent / (double) MS, 10 * 160 * 0.02, fps + " frames a second");
        assertTrue(largest <= budget.share(frame) + 2 * column, fps + " frames a second: " + largest);
    }

    @Test void frameSharesAreWhatTheDocsSay() {
        var budget = new FarInstallBudget(PER_TICK);
        assertEquals(2.67, budget.share(SECOND / 60) / (double) MS, 0.01);
        assertEquals(1.11, budget.share(SECOND / 144) / (double) MS, 0.01);
        assertEquals(0.67, budget.share(SECOND / 240) / (double) MS, 0.01);
        assertEquals(PER_TICK, budget.share(SECOND / 20));
    }

    @Test void slowerThanTwentyFramesASecondAFrameStillGetsAWholeTicksWorth() {
        var budget = new FarInstallBudget(PER_TICK);
        for (int fps : new int[] {10, 4}) {
            long spent = run(budget, SECOND / fps, 5_000, 10);
            assertEquals(10.0 * fps * 8, spent / (double) MS, 10.0 * fps * 8 * 0.02, fps + " frames a second");
        }
    }

    @Test void oneVeryLongFrameIsMadeUpForOverTheNextFewNotInOne() {
        var budget = new FarInstallBudget(PER_TICK);
        long frame = SECOND / 240;
        run(budget, frame, 5_000, 2);
        now += SECOND;
        long total = 0;
        for (int i = 0; i < 48; i++, now += frame) {
            long grant = budget.grant(now, frame, true);
            assertTrue(grant <= 2 * budget.share(frame), "frame " + i + " got " + grant);
            budget.spent(grant);
            total += grant;
        }
        // The second it took earns one tick's worth, like a tick did, not twenty.
        assertTrue(total <= PER_TICK + 48 * budget.share(frame), "" + total);
        assertTrue(total >= 48 * budget.share(frame), "" + total);
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 5, 12})
    void framesLongAndShortInTurnGetTheWholeSecondToo(int shorter) {
        var budget = new FarInstallBudget(PER_TICK);
        var pace = new FarFramePace();
        long spent = 0, from = 5 * SECOND, until = 15 * SECOND;
        boolean longer = false;
        for (; now < until; longer = !longer) {
            long frame = (longer ? 25 - shorter : shorter) * MS;
            now += frame;
            pace.frame(frame);
            long grant = budget.grant(now, pace.smoothed(), true);
            budget.spent(grant);
            if (now > from) spent += grant;
        }
        assertEquals(10 * 160.0, spent / (double) MS, 10 * 160 * 0.03);
    }

    @ParameterizedTest @ValueSource(ints = {4, 20, 60, 240, 1000})
    void aColumnSlowerThanTheWholeBudgetNeverStopsTheRest(int fps) {
        var budget = new FarInstallBudget(PER_TICK);
        run(budget, SECOND / fps, 30 * MS, 5);
        // One a tick, as before: in the first frame after a tick's time at the latest.
        assertTrue(longestGap <= FarInstallBudget.TICK + 2 * SECOND / fps, fps + " frames a second waited " + longestGap / MS + " ms");
    }

    @Test void runningInTicksAndInFramesGivesNoMoreThanRunningInFrames() {
        var budget = new FarInstallBudget(PER_TICK);
        long spent = 0;
        // Twenty frames a second, each with a tick just before it.
        for (int i = 0; i < 200; i++, now += 50 * MS) for (long at : new long[] {now, now + MS}) {
            long grant = budget.grant(at, 50 * MS, true);
            budget.spent(grant);
            spent += grant;
        }
        assertEquals(1600, spent / (double) MS, 32);
    }

    @Test void nothingIsSavedUpWhileNothingWaits() {
        var budget = new FarInstallBudget(PER_TICK);
        long frame = SECOND / 60;
        for (int i = 0; i < 600; i++, now += frame) assertEquals(0, budget.grant(now, frame, false));
        // The first columns after a long quiet: a frame's share, not a tick's.
        assertEquals(budget.share(frame), budget.grant(now, frame, true));
    }
}
