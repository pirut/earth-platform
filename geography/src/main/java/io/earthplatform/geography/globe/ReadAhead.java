package io.earthplatform.geography.globe;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reads begun ahead of need, each on a virtual thread nobody waits for: whoever needs the piece later finds it, or joins
 * the read under way. Closing a source does not wait for them either.
 */
final class ReadAhead {
    private static final AtomicInteger RUNNING = new AtomicInteger();

    private ReadAhead() {}

    static void start(Runnable read) {
        Runnable child = MemoryPressure.wrapChild(read);
        RUNNING.incrementAndGet();
        boolean started = false;
        try {
            Thread.ofVirtual().start(() -> {
                try { child.run(); }
                finally { RUNNING.decrementAndGet(); }
            });
            started = true;
        } finally { if (!started) RUNNING.decrementAndGet(); }
    }

    /** For tests: reads not finished yet. One may still write to the disk cache. */
    static int running() { return RUNNING.get(); }
}
