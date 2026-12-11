package io.earthplatform.minecraft.cubic.client;

import java.util.List;
import java.util.Queue;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;
import javax.annotation.Nullable;

/**
 * A frame's far mesh results taken off the queue. Every result taken counts against the deadline,
 * while guaranteeing at least one upload slice progresses each frame.
 */
final class FarUploadBudget {
    private final long deadline, bytes;
    private long spent;
    private boolean started, uploaded;

    FarUploadBudget(long start, long nanos, long bytes) {
        this.deadline = start + nanos;
        this.bytes = bytes;
    }

    boolean mayStart(long now, long next) {
        boolean inTime = now - deadline < 0;
        if (next <= 0) return !started || inTime;
        return !uploaded || inTime && spent + next <= bytes;
    }

    void spend(long bytes) {
        started = true;
        if (bytes <= 0) return;
        spent += bytes;
        uploaded = true;
    }

    long spent() { return spent; }

    static <T> int drain(Queue<T> queue, @Nullable FarUploadBudget budget, LongSupplier clock, ToLongFunction<T> bytes, Consumer<T> take) {
        int n = 0;
        for (T result; (result = queue.peek()) != null; n++) {
            long size = bytes.applyAsLong(result);
            if (budget != null && !budget.mayStart(clock.getAsLong(), size)) break;
            queue.poll();
            take.accept(result);
            if (budget != null) budget.spend(size);
        }
        return n;
    }

    /** A fence can release hundreds of ranges at once. Resume at this cursor next frame
     * instead of draining them all ahead of the first upload. Only signaled batches enter. */
    static int release(List<Runnable> callbacks, int first, long deadline, LongSupplier clock) {
        while (first < callbacks.size() && clock.getAsLong() - deadline < 0) callbacks.get(first++).run();
        return first;
    }
}
