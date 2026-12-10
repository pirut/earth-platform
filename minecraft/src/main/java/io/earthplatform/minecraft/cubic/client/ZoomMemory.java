package io.earthplatform.minecraft.cubic.client;

/**
 * The zoom patch's memory budget: what its tiles' GPU meshes hold ({@link #used}), what tiles being made have set aside
 * for their decoded cubes, compile inputs and meshes to come ({@link #reserved}), and what finished CPU native meshes
 * waiting in the upload queue hold ({@link #queued}). A tile reserves before it is asked for, so the budget holds
 * whatever comes; finished worker meshes charge {@link #queued} before entering the queue and keep that charge until
 * their native buffers are freed (on upload, rejection, purge or close). Thread-safe across client and mesher threads.
 */
final class ZoomMemory {
    private final long budget;
    private long used, reserved, queued;

    ZoomMemory(long budget) { this.budget = budget; }

    long budget() { return budget; }

    synchronized long used() { return used; }

    synchronized long reserved() { return reserved; }

    synchronized long queued() { return queued; }

    synchronized long total() { return used + reserved + queued; }

    /** Whether {@code bytes} more fit in the budget now. */
    synchronized boolean fits(long bytes) { return used + reserved + queued + bytes <= budget; }

    /** Sets {@code bytes} aside if they fit; false leaves everything as it was. */
    synchronized boolean reserve(long bytes) {
        if (!fits(bytes)) return false;
        reserved += bytes;
        return true;
    }

    /** Gives back a reservation made earlier, whether or not it was used. */
    synchronized void release(long bytes) { reserved = Math.max(0, reserved - bytes); }

    /** Charges {@code bytes} of queued CPU native meshes if they fit within the budget; false leaves everything as it was. */
    synchronized boolean reserveQueued(long bytes) {
        if (bytes < 0 || used + reserved + queued + bytes > budget) return false;
        queued += bytes;
        return true;
    }

    /** Releases {@code bytes} of queued CPU native meshes once their native buffers have been freed. */
    synchronized void releaseQueued(long bytes) { queued = Math.max(0, queued - bytes); }

    /**
     * Atomically trades {@code releaseReserved} of store reservation and {@code releaseQueued} of queued CPU native
     * bytes for {@code holdUsed} of GPU memory if the resulting total stays within {@link #budget}.
     */
    synchronized boolean commit(long releaseReserved, long releaseQueued, long holdUsed) {
        long nextReserved = Math.max(0, reserved - releaseReserved);
        long nextQueued = Math.max(0, queued - releaseQueued);
        long nextUsed = used + holdUsed;
        if (nextUsed + nextReserved + nextQueued > budget) return false;
        reserved = nextReserved;
        queued = nextQueued;
        used = nextUsed;
        return true;
    }

    /** Counts meshes now held on the GPU: callers enforce the budget before holding. */
    synchronized void hold(long bytes) { used += bytes; }

    /** Meshes let go from the GPU. */
    synchronized void free(long bytes) { used = Math.max(0, used - bytes); }
}
