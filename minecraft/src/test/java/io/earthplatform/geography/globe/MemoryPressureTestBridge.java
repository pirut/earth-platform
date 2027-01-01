package io.earthplatform.geography.globe;

/** Test-only bridge exposing package-private {@link MemoryPressure} hooks to cross-package tests. */
public final class MemoryPressureTestBridge {
    private MemoryPressureTestBridge() {}

    public static void triggerHigh() {
        long max = 4L << 30;
        new MemoryPressure.Judge(MemoryPressure.Judge.Kind.G1, max, max, msg -> {}).collected("G1 Old Generation", "System.gc()", max / 10 * 9, -1, 10, System.nanoTime());
    }

    public static void awaitShrinks() {
        MemoryPressure.awaitShrink();
    }

    public static void reset() {
        MemoryPressure.reset();
    }
}
