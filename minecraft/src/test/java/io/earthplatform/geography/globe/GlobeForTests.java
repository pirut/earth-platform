package io.earthplatform.geography.globe;

import java.net.URI;

/** What tests, also of other packages, need of this package's inside. */
public final class GlobeForTests {
    private GlobeForTests() {}

    /** Plays a reader that has accepted a file. */
    public static void delivers(URI uri) { GroundWaits.delivered(uri, 0, HostBackoff.WHOLE); }

    /** Plays a world that starts, by a clock of the test's own. */
    public static GroundWaits world(java.util.function.LongSupplier clock) { return GroundWaits.begin(clock); }

    /** Plays any data host being heard. */
    public static void heard(URI uri) { HostBackoff.heard(uri); }

    /** Plays a host that sent something whole. */
    public static void answered(URI uri) { HostBackoff.answered(uri); }

    public static void clear(URI uri) { HostBackoff.clear(uri); }

    /**
     * Waits, at most ten seconds, for the reads begun ahead of need. Nobody else waits for them, and each may still write
     * to the disk cache: call it before a test's folder is deleted, and before its sources are closed where it can be, as
     * a read cut off by that is tried again for a while.
     */
    public static void settle() {
        long until = System.nanoTime() + 10_000_000_000L;
        try { while (ReadAhead.running() > 0 && System.nanoTime() < until) Thread.sleep(5); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
    }
}
