package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A full line gets fewer transfers at once, a fast one all of them. */
class LineLimitTest {
    @Test
    void aFastLineIsNeverHeldBack() throws Exception {
        LineLimit line = new LineLimit();
        for (int i = 0; i < 200; i++) { line.enter(); line.took(LineLimit.QUICK / 2); }
        line.took(LineLimit.SLOW - 1);
        assertEquals(LineLimit.OPEN, line.limit());
        for (int i = 0; i < 200; i++) line.leave();
    }

    @Test
    void aLateReplyHalvesWhatRunsAndQuickOnesLetMoreRunAgain() throws Exception {
        LineLimit line = new LineLimit();
        for (int i = 0; i < 100; i++) line.enter();
        line.took(LineLimit.SLOW);
        assertEquals(50, line.limit());
        line.took(4 * LineLimit.SLOW);
        assertEquals(50, line.limit(), "the rest of the same rush are late too, and say nothing new");

        CountDownLatch in = new CountDownLatch(1);
        Thread waiting = Thread.ofVirtual().start(() -> {
            try { line.enter(); in.countDown(); } catch (InterruptedException stopped) { /* the test failed */ }
        });
        try {
            for (int i = 0; i < 50; i++) line.leave();
            assertFalse(in.await(200, TimeUnit.MILLISECONDS), "50 still run");
            line.took(LineLimit.QUICK / 2);
            assertTrue(in.await(10, TimeUnit.SECONDS), "a quick reply makes room for one more");
        } finally {
            waiting.interrupt();
        }
    }

    @Test
    void someAlwaysRun() throws Exception {
        LineLimit line = new LineLimit();
        for (int i = 0; i <= LineLimit.LEAST; i++) line.enter();
        line.took(LineLimit.SLOW);
        assertEquals(LineLimit.LEAST, line.limit());
    }

    @Test
    void aSlowServerAskedForLittleNarrowsNothing() throws Exception {
        LineLimit line = new LineLimit();
        line.enter();
        line.took(4 * LineLimit.SLOW);
        assertEquals(LineLimit.OPEN, line.limit());
    }
}
