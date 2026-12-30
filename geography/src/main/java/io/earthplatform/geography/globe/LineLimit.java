package io.earthplatform.geography.globe;

import java.net.URI;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * How many transfers run at once from all hosts together. As long as replies begin in time there is no limit: the
 * sources' own add up to some hundred, and on a round trip of 0.1 to 0.25 s that is what fills a fast line. On a slow one
 * the same hundred only queue up in its router: each connection takes seconds to open, some never do in time, and bodies
 * stop for so long that they are given up and fetched again. So once two hosts within {@link #WINDOW} took {@link #SLOW}
 * to begin a reply, or timed out, half as many run at once, down to {@link #LEAST}. One host alone may just be slow, and
 * is left to its source's own limit. Each reply that begins within {@link #QUICK} lets one more run again, and so does
 * any other once the line has not been full for {@link #SLOW}.
 */
final class LineLimit {
    /** More than the sources ask for together: no limit. */
    static final int OPEN = 256;
    static final int LEAST = 12;
    static final long SLOW = TimeUnit.SECONDS.toNanos(5), QUICK = TimeUnit.SECONDS.toNanos(1), WINDOW = TimeUnit.SECONDS.toNanos(10);

    /** The one line all hosts are reached over. */
    static final LineLimit LINE = new LineLimit(System::nanoTime);

    private final LongSupplier clock;
    // Not synchronized: a virtual thread waiting in a monitor would hold its carrier.
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition room = lock.newCondition();
    private int limit = OPEN, running;
    /** The host last late and when, and when one other than it last was. */
    private String lateHost;
    private long lateAt, otherLateAt;
    /** When two hosts were last late together, and when that last narrowed the limit. */
    private long fullAt, narrowedAt;

    LineLimit(LongSupplier clock) {
        this.clock = clock;
        lateAt = otherLateAt = fullAt = narrowedAt = clock.getAsLong() - WINDOW;
    }

    /**
     * Waits for a source's own turn and for room on the line, and out any pause the host asked for, also one it asked for
     * meanwhile: then both are given back, to be queued for again after it. Throws, holding neither, while the host is
     * down, or once it has asked for pause after pause while this waited ({@code waited}: also in an earlier try). Every
     * return is followed by one {@link #release}.
     */
    void acquire(Semaphore transfers, URI uri, String what, boolean waited) throws InterruptedException {
        while (true) {
            waited |= HostBackoff.await(uri, what, waited);
            HostBackoff.reachable(uri, what);
            transfers.acquire();
            try { enter(); }
            catch (InterruptedException stopped) { transfers.release(); throw stopped; }
            try {
                // Asked again: a host can go down while this transfer waited its turn.
                HostBackoff.reachable(uri, what);
            } catch (RuntimeException down) { release(transfers); throw down; }
            if (!HostBackoff.paused(uri)) return;
            release(transfers);
        }
    }

    void release(Semaphore transfers) {
        leave();
        transfers.release();
    }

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

    /** A reply of the uri's host began this long after it was asked for. */
    void began(URI uri, long nanos) {
        lock.lock();
        try {
            if (nanos >= SLOW && late(HostBackoff.hostKey(uri))) return;
            if (limit < OPEN && (nanos < QUICK || clock.getAsLong() - fullAt >= SLOW)) { limit++; room.signal(); }
        } finally { lock.unlock(); }
    }

    /** A try of the uri's host timed out. */
    void timedOut(URI uri) {
        lock.lock();
        try { late(HostBackoff.hostKey(uri)); }
        finally { lock.unlock(); }
    }

    /** Whether another host was late too, and so the line is full: then fewer run. Called with the lock held. */
    private boolean late(String host) {
        long now = clock.getAsLong();
        if (!host.equals(lateHost)) { otherLateAt = lateAt; lateHost = host; }
        lateAt = now;
        if (now - otherLateAt >= WINDOW) return false;
        fullAt = now;
        // With so few under way it is not they that fill it. And those already under way when it was last narrowed are
        // as late, and say nothing new.
        if (running > LEAST && now - narrowedAt >= SLOW) {
            narrowedAt = now;
            limit = Math.max(LEAST, Math.min(limit, running) / 2);
        }
        return true;
    }

    int limit() {
        lock.lock();
        try { return limit; }
        finally { lock.unlock(); }
    }
}
