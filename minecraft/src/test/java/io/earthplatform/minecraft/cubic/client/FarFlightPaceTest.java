package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FarFlightPaceTest {
    private static final long SMOOTH = 16_000_000L, SLOW_FRAME = 60_000_000L;

    private static void run(FarFlightPace pace, int ticks, double speed, long frame) {
        for (int i = 0; i < ticks; i++) pace.tick(speed, frame);
    }

    @Test void needsBothFlightAndSlowFrames() {
        var pace = new FarFlightPace();
        run(pace, 200, 33, SMOOTH);
        assertFalse(pace.holding(), "fast on a smooth game keeps the full queue");
        run(pace, 200, 0, SLOW_FRAME);
        assertFalse(pace.holding(), "a slow game at rest keeps the full queue");
        assertEquals(2048, pace.meshCap(2048, 256));
    }

    @Test void startsAndStopsOnlyAfterAChangeHasLasted() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS - 1, 33, SLOW_FRAME);
        assertFalse(pace.holding());
        pace.tick(33, SLOW_FRAME);
        assertTrue(pace.holding());
        run(pace, FarFlightPace.STOP_TICKS - 1, 0, SLOW_FRAME);
        assertTrue(pace.holding());
        pace.tick(0, SLOW_FRAME);
        assertFalse(pace.holding());
    }

    @Test void valuesAroundTheThresholdsDoNotFlap() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        for (int i = 0; i < 400; i++) {
            pace.tick(i % 2 == 0 ? FarFlightPace.SLOW + 1 : FarFlightPace.FAST + 1,
                    i % 3 == 0 ? FarFlightPace.EASED + 1 : FarFlightPace.PRESSED + 1);
            assertTrue(pace.holding());
        }
        // Short dips below the stop thresholds do not let go either.
        for (int i = 0; i < 10; i++) {
            run(pace, FarFlightPace.STOP_TICKS - 1, 0, SMOOTH);
            pace.tick(33, SLOW_FRAME);
            assertTrue(pace.holding());
        }
    }

    @Test void aShortBurstDoesNotStartIt() {
        var pace = new FarFlightPace();
        for (int i = 0; i < 20; i++) {
            run(pace, FarFlightPace.START_TICKS - 1, 33, SLOW_FRAME);
            pace.tick(0, SMOOTH);
        }
        assertFalse(pace.holding());
    }

    @Test void theShorterQueueLeavesTheUploadDeadlineAsItWas() {
        var pace = new FarFramePace();
        for (int i = 0; i < 100; i++) pace.frame(SLOW_FRAME);
        var flight = new FarFlightPace();
        assertEquals(100, flight.backlog(100, 5000, 2048));
        run(flight, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        long normal = 3_000_000L;
        // A backlog held back from the queue still counts, so the deadline is as long as with a full queue.
        assertEquals(pace.uploadNanos(normal, 2048, 2048), pace.uploadNanos(normal, flight.backlog(256, 5000, 2048), 2048));
        assertTrue(pace.uploadNanos(normal, flight.backlog(256, 5000, 2048), 2048) > normal);
        // Half of the short queue is no backlog by itself.
        assertEquals(normal, pace.uploadNanos(normal, flight.backlog(200, 0, 2048), 2048));
    }

    @Test void onlyEverShortensTheQueueAndNeverEmptiesIt() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        assertEquals(256, pace.meshCap(2048, 256));
        assertEquals(256, pace.meshCap(512, 256));
        assertEquals(100, pace.meshCap(100, 256));
    }
}
