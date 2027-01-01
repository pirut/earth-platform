package io.earthplatform.geography.globe;

/** Test-only bridge exposing package-private {@link MemoryPressure} hooks to cross-package tests. */
public final class MemoryPressureTestBridge {
    private MemoryPressureTestBridge() {}

    public static void triggerHigh() {
        long max = 4L << 30;
        new MemoryPressure.Judge(MemoryPressure.Judge.Kind.G1, max, max, msg -> {}).collected("G1 Old Generation", "System.gc()", max / 10 * 9, 10, System.nanoTime());
    }

    /** A young collection left 3.7 of 4 GB, which may be garbage. */
    public static void triggerCachesSmall() {
        long max = 4L << 30;
        new MemoryPressure.Judge(MemoryPressure.Judge.Kind.G1, max, max, msg -> {}).collected("G1 Young Generation", "G1 Evacuation Pause", max / 100 * 93, 10, System.nanoTime());
    }

    public static void awaitShrinks() {
        MemoryPressure.awaitShrink();
    }

    public static void reset() {
        MemoryPressure.reset();
    }
}
