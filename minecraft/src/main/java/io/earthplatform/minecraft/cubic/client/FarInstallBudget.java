package io.earthplatform.minecraft.cubic.client;

/**
 * How long the render thread may spend putting far columns received into the world, spread over the frames. It was
 * one block a client tick, 8 ms: at 60 frames a second half of every third frame. Here time earns it instead, at the
 * same rate ({@code perTick} for every {@link #TICK}), so each frame spends its own share: about 2.7 ms of 16.7, or
 * 0.7 of 4.2, and a second gives the same whatever the frame rate, down to 20 frames a second. Slower than that a
 * frame gets one tick's worth and no more, as it did.
 *
 * <p>A long frame's share is not spent at once in the short one after it: a frame gets at most twice the share of a
 * usual one (see {@link FarFramePace}), or {@value #ABOVE_MEAN} times that of the mean of the last frames, whichever is
 * more, and the rest goes to the next few. The mean is for frames long and short in turn, which the usual frame time
 * counts as short: 2 and 23 ms in turn got 64 of the 160 ms a second. Work past the share is taken off the next ones, but never more than a
 * tick's worth, so however slow one column is, the next comes within a tick. Nothing is saved up while nothing waits.
 * Render thread only.
 */
final class FarInstallBudget {
    /** A client tick, in nanoseconds. */
    static final long TICK = 50_000_000L;

    private final long perTick;
    /**
     * How much of the mean frame's share one frame may get, and how many frames the mean is over: at 240 frames a second
     * one hitch then moves what a frame gets to less than twice its share.
     */
    private static final double ABOVE_MEAN = 1.4;
    private static final int MEAN_FRAMES = 32;
    private long credit, last, mean;
    private boolean begun;

    FarInstallBudget(long perTick) { this.perTick = perTick; }

    /** What {@code nanos} of time earns. */
    long share(long nanos) { return (long) ((double) Math.clamp(nanos, 0L, TICK) * perTick / TICK); }

    /**
     * The nanoseconds that may be spent now, or 0: {@code smoothed} is the usual frame time (see {@link FarFramePace}),
     * and {@code waiting} whether there is anything to spend them on. What is then spent goes to {@link #spent}.
     */
    long grant(long now, long smoothed, boolean waiting) {
        long frame = Math.clamp(begun ? now - last : smoothed, 0L, TICK);
        mean = begun ? mean + (frame - mean) / MEAN_FRAMES : frame;
        credit = Math.min(perTick, credit + share(frame));
        begun = true;
        last = now;
        if (!waiting) {
            credit = Math.min(credit, 0);
            return 0;
        }
        return Math.max(0, Math.min(credit, Math.max(2 * share(smoothed), share((long) (ABOVE_MEAN * mean)))));
    }

    void spent(long nanos) { credit = Math.max(-perTick, credit - nanos); }
}
