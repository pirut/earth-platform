package io.earthplatform.minecraft.cubic.client;

/**
 * Keeps the far meshers' queue short while the player flies and frames are slow. The queue is first in, first out,
 * and at a low frame rate it grows (see {@code FarRenderer#submitDue}), up to 2,048 meshes: in flight, a column that
 * has just become urgent then waits behind work ordered for where the player was. A shorter queue lets the next
 * refill, ordered nearest first from where the player is now, take it sooner. It only says how many meshes wait at
 * the workers: the levels drawn and the columns wanted stay as they are, and nothing is dropped. So that the upload
 * deadline stays as it was too, it goes by the queue as it would be without this (see {@link #backlog}).
 * <p>
 * It takes both speed and slow frames to start, and either one to stop. Each has its own start and stop thresholds,
 * and a change has to last some ticks, so it does not flap. Render thread only.
 */
final class FarFlightPace {
    /** Horizontal speeds in blocks a second: an elytra with rockets is about 33, a sprint about 6. */
    static final double FAST = 25.0, SLOW = 12.0;
    /** Smoothed frame times (see {@link FarFramePace}): under 25 frames a second, and back at 30 (a common cap). */
    static final long PRESSED = 40_000_000L, EASED = 34_000_000L;
    /** Ticks a change must last: half a second to start, two seconds to let go. */
    static final int START_TICKS = 10, STOP_TICKS = 40;

    private boolean fast, pressed, holding;
    private int lasted;

    /** Counts a tick at a horizontal speed, with the smoothed frame time. */
    void tick(double blocksPerSecond, long frameNanos) {
        fast = blocksPerSecond >= (fast ? SLOW : FAST);
        pressed = frameNanos >= (pressed ? EASED : PRESSED);
        if ((fast && pressed) == holding) {
            lasted = 0;
        } else if (++lasted >= (holding ? STOP_TICKS : START_TICKS)) {
            holding = !holding;
            lasted = 0;
        }
    }

    boolean holding() { return holding; }

    /** The meshes to keep queued: {@code target}, or while holding, at most {@code most}. */
    int meshCap(int target, int most) {
        return holding ? Math.min(target, most) : target;
    }

    /**
     * The meshes pending as the upload deadline counts them: {@code meshing}, and while holding, the {@code waiting}
     * ones that a queue of {@code capacity} would have taken as well.
     */
    int backlog(int meshing, int waiting, int capacity) {
        return holding ? Math.max(meshing, Math.min(capacity, meshing + waiting)) : meshing;
    }
}
