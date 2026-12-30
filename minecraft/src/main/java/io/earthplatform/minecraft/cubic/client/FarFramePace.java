package io.earthplatform.minecraft.cubic.client;

/**
 * Smoothed frame time that far terrain's budgets follow, damping single-frame hitches while adapting
 * cleanly to sustained frame-rate changes. Render thread only.
 */
final class FarFramePace {
    static final long START = 16_000_000L, MOST = 250_000_000L;
    static final int SMOOTHING = 8;
    static final int MESH_GROWTH = 128;

    private long last = START, previous = START, smoothed = START;

    void frame(long nanos) {
        previous = last;
        last = Math.clamp(nanos, 0, 1_000_000_000L);
        long paced = Math.min(CubeWorkBudget.pace(last, previous), MOST);
        smoothed += (paced - smoothed) / SMOOTHING;
    }

    long smoothed() { return smoothed; }

    /**
     * A slow driver can spend the whole normal deadline synchronizing the first
     * write, then leave hundreds of completed meshes waiting. Allow up to 1/8 of
     * sustained slow frames while the queue is at least half full. A single hitch
     * cannot engage it and one fast frame immediately restores the normal budget.
     * The byte limit and the deadlines between upload slices still apply.
     */
    long uploadNanos(long normal, int pending, int capacity) {
        if (pending < capacity / 2 || capacity <= 0) return normal;
        long sustained = Math.min(smoothed, Math.min(last, previous));
        if (sustained < 48_000_000L) return normal;
        return Math.max(normal, sustained / 8);
    }

    /** The frame time the far upload bytes are given for, 60 frames a second (see {@link #uploadBytes}). */
    static final long FRAME_60 = 16_666_667L;

    static long uploadBytes(long per60, long smoothed) {
        return Math.max(per60 / 16, (long) (per60 * (double) smoothed / FRAME_60));
    }

    static int meshCap(int previous, int target) {
        return target <= previous ? target : Math.min(target, previous + MESH_GROWTH);
    }

    /** The meshes {@link #meshCap} grows toward: one a mesher thread a smoothed millisecond, {@code floor} to 2,048. */
    static int meshTarget(long smoothed, int threads, int floor) {
        return Math.max(floor, (int) Math.min(2048, smoothed / 1_000_000L * threads));
    }
}
