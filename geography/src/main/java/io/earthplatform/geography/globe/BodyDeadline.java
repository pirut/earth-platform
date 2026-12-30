package io.earthplatform.geography.globe;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Stops a download whose body has stalled. The JDK client's request timeout ends once the response
 * headers are in, and it has no socket read timeout, so a connection that goes quiet mid-body
 * (Wi-Fi change, VPN reconnect, a NAT dropping the flow) would otherwise hold its reader forever.
 *
 * <p>The deadline is an idle one: it closes the stream only when no byte has arrived for the whole
 * timeout. A slow line that keeps delivering is left to finish, so big blocks are not cut and
 * downloaded again from zero. A body that trickles is still bounded, at {@link #TOTAL_FACTOR} times
 * the timeout in all.
 *
 * <p>What arrives also tells {@link HostBackoff} that the body's host and the line are alive.
 *
 * <p>Closing the stream makes a blocked read return end-of-stream or throw, depending on where it
 * waits, so callers must ask {@link #timedOut()} after reading and never trust a short body.
 */
final class BodyDeadline implements AutoCloseable {
    /** A body may take this many idle timeouts in all, however steadily it trickles. */
    static final int TOTAL_FACTOR = 10;

    /** How often at most the host is told of as heard: a body comes in many small reads. */
    private static final long TELL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private static final ScheduledExecutorService TIMER = timer();

    private static ScheduledExecutorService timer() {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1, NamedThreads.daemon("earth-range-timeout"));
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    private final InputStream raw;
    private final URI uri;
    private final long idleNanos, endNanos;
    private long told; // the reader's own
    private volatile long lastProgress;
    private volatile boolean timedOut, finished;
    private volatile ScheduledFuture<?> check;

    BodyDeadline(InputStream raw, Duration idle, URI uri) { this(raw, idle, idle.multipliedBy(TOTAL_FACTOR), uri); }

    BodyDeadline(InputStream raw, Duration idle, Duration total, URI uri) {
        this.raw = raw;
        this.uri = uri;
        this.idleNanos = Math.max(1L, idle.toNanos());
        long now = System.nanoTime();
        this.lastProgress = now;
        this.told = now - TELL_NANOS;
        this.endNanos = now + total.toNanos();
        this.check = TIMER.schedule(this::check, Math.min(idleNanos, total.toNanos()), TimeUnit.NANOSECONDS);
    }

    private void check() {
        if (finished) return;
        long now = System.nanoTime();
        long quietLeft = idleNanos - (now - lastProgress), totalLeft = endNanos - now;
        if (quietLeft <= 0 || totalLeft <= 0) {
            timedOut = true;
            try { raw.close(); }
            catch (IOException | RuntimeException ignored) { /* already closed */ }
            return;
        }
        check = TIMER.schedule(this::check, Math.min(quietLeft, totalLeft), TimeUnit.NANOSECONDS);
        // Finished between the test above and the schedule: do not leave a check behind.
        if (finished) check.cancel(false);
    }

    /** The body, read through this deadline: every byte that arrives pushes the idle deadline back. */
    InputStream stream() {
        return new InputStream() {
            @Override public int read() throws IOException {
                int value = raw.read();
                if (value >= 0) progress();
                return value;
            }

            @Override public int read(byte[] into, int offset, int length) throws IOException {
                int read = raw.read(into, offset, length);
                if (read > 0) progress();
                return read;
            }

            @Override public void close() throws IOException { raw.close(); }
        };
    }

    private void progress() {
        long now = System.nanoTime();
        lastProgress = now;
        if (now - told < TELL_NANOS) return;
        told = now;
        HostBackoff.heard(uri);
    }

    /** Whether this deadline closed the stream: whatever was read before then is not a whole body. */
    boolean timedOut() { return timedOut; }

    /** Ends the watch; the stream itself is the caller's to close. */
    @Override public void close() {
        finished = true;
        ScheduledFuture<?> pending = check;
        if (pending != null) pending.cancel(false);
    }
}
