package io.earthplatform.geography;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The Java 18 to 21 library calls the mod used before it targeted Minecraft 1.20.1, which ships
 * Java 17. Each one behaves exactly as the JDK method it stands in for ({@code Math.clamp},
 * {@code Math.ceilDiv}, {@code ExecutorService.close}), except that virtual threads become daemon
 * platform threads: each started task still gets a thread of its own, so a task that waits on
 * another never starves a pool.
 */
public final class Java17 {
    private Java17() {}

    // Math.clamp (Java 21) -----------------------------------------------------------------------

    /** {@code Math.clamp(long, int, int)}: {@code value} held to {@code [min, max]}; throws when {@code min > max}. */
    public static int clamp(long value, int min, int max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return (int) Math.min(max, Math.max(value, min));
    }

    /** As {@link #clamp(long, int, int)}, for an int value; resolves the same way {@code Math.clamp(int, int, int)} does. */
    public static int clamp(int value, int min, int max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    /** {@code Math.clamp(long, long, long)}. */
    public static long clamp(long value, long min, long max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    /** {@code Math.clamp(double, double, double)}: NaN in, NaN out; a NaN bound or {@code min > max} (with -0.0 below +0.0) throws. */
    public static double clamp(double value, double min, double max) {
        if (!(min < max)) {
            if (Double.isNaN(min)) throw new IllegalArgumentException("min is NaN");
            if (Double.isNaN(max)) throw new IllegalArgumentException("max is NaN");
            if (Double.compare(min, max) > 0) throw new IllegalArgumentException(min + " > " + max);
        }
        return Math.min(max, Math.max(value, min));
    }

    /** {@code Math.clamp(float, float, float)}. */
    public static float clamp(float value, float min, float max) {
        if (!(min < max)) {
            if (Float.isNaN(min)) throw new IllegalArgumentException("min is NaN");
            if (Float.isNaN(max)) throw new IllegalArgumentException("max is NaN");
            if (Float.compare(min, max) > 0) throw new IllegalArgumentException(min + " > " + max);
        }
        return Math.min(max, Math.max(value, min));
    }

    // Math.ceilDiv (Java 18) ---------------------------------------------------------------------

    /** {@code Math.ceilDiv(int, int)}: the quotient rounded towards positive infinity; {@code MIN_VALUE / -1} overflows to {@code MIN_VALUE}. */
    public static int ceilDiv(int x, int y) {
        int q = x / y;
        // Round up when the signs agree and the division was inexact.
        if ((x ^ y) >= 0 && q * y != x) return q + 1;
        return q;
    }

    /** {@code Math.ceilDiv(long, long)}. */
    public static long ceilDiv(long x, long y) {
        long q = x / y;
        if ((x ^ y) >= 0 && q * y != x) return q + 1;
        return q;
    }

    // Threads (virtual threads, Java 21) ----------------------------------------------------------

    /** Daemon threads called {@code prefix} followed by a space and 1, 2, 3 and so on, at their inherited priority. */
    public static ThreadFactory newThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + " " + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * Runs {@code task} on a new daemon thread called {@code name}, in place of
     * {@code Thread.ofVirtual().start(task)}. Like a virtual thread it never keeps the game from
     * exiting and inherits the starting thread's context class loader.
     */
    public static Thread startDaemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    /**
     * An executor that runs every task at once on a daemon thread of its own, in place of
     * {@code Executors.newVirtualThreadPerTaskExecutor()}. Threads are reused while busy work
     * keeps arriving and end after a minute idle. Nothing queues, so tasks that wait on each other
     * cannot deadlock it. Close it with {@link #closeExecutor}.
     */
    public static ExecutorService newTaskExecutor(String prefix) {
        return new ThreadPoolExecutor(0, Integer.MAX_VALUE, 60L, TimeUnit.SECONDS, new SynchronousQueue<>(), newThreadFactory(prefix));
    }

    /**
     * {@code ExecutorService.close()} (Java 19): stops new tasks, waits for the running ones to
     * finish, and if interrupted while waiting cancels them, keeps waiting, then re-asserts the
     * interrupt.
     */
    public static void closeExecutor(ExecutorService executor) {
        if (executor.isTerminated()) return;
        executor.shutdown();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try {
                executor.awaitTermination(1L, TimeUnit.DAYS);
            } catch (InterruptedException e) {
                if (!interrupted) {
                    executor.shutdownNow();
                    interrupted = true;
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
