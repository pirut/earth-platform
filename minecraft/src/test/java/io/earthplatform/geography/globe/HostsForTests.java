package io.earthplatform.geography.globe;

import java.net.URI;

/** Lets tests of other packages play a data host. */
public final class HostsForTests {
    private HostsForTests() {}

    public static void delivers(URI uri) { HostBackoff.delivered(uri); }
    public static void clear(URI uri) { HostBackoff.clear(uri); }
}
