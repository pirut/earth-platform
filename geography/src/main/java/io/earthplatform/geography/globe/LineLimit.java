package io.earthplatform.geography.globe;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * How many transfers run at once from all hosts together. A fast line gets every one asked for: the sources' own limits
 * add up to some hundred, and on a round trip of 0.1 to 0.25 s that is what fills it. On a slow one the same hundred only
 * queue up in its router: each connection takes seconds to open, some never do in time, and bodies stop for so long that
 * they are given up and fetched again. So once a reply takes {@link #SLOW} to begin, or a try times out, half as many run
 * at once, down to {@link #LEAST}; each reply that begins within {@link #QUICK} lets one more run again.
 */
final class LineLimit {
    /** More than the sources ask for together: no limit. */
    static final int OPEN = 256;
    static final int LEAST = 12;
    static final long SLOW = TimeUnit.SECONDS.toNanos(5), QUICK = TimeUnit.SECONDS.toNanos(1);

    /** The one line all hosts are reached over. */
    static final LineLimit LINE = new LineLimit();

    // Not synchronized: a virtual thread waiting in a monitor would hold its carrier.
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition room = lock.newCondition();
    private int limit = OPEN, running;
    private long narrowed = System.nanoTime() - SLOW;

    /** Waits for room on the line. Every return is followed by one {@link #leave}. */
    void enter() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (running >= limit) room.await();
            running++;
        } finally { lock.unlock(); }
    }

    void leave() {
        lock.lock();
        try {
            running--;
            room.signal();
        } finally { lock.unlock(); }
    }

    /** A transfer's reply began this long after it was asked for, or it timed out after that long without one. */
    void took(long nanos) {
        if (nanos >= QUICK && nanos < SLOW) return;
        lock.lock();
        try {
            if (nanos < QUICK) {
                if (limit < OPEN) { limit++; room.signal(); }
                return;
            }
            // With so few under way it is that server's own time. And those already under way when it was last
            // narrowed are as late, and say nothing new.
            long now = System.nanoTime();
            if (running <= LEAST || now - narrowed < SLOW) return;
            narrowed = now;
            limit = Math.max(LEAST, Math.min(limit, running) / 2);
        } finally { lock.unlock(); }
    }

    int limit() {
        lock.lock();
        try { return limit; }
        finally { lock.unlock(); }
    }
}
