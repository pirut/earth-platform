package io.earthplatform.geography.globe;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** The files of a source its server refused and has not answered for since, by number, and until when each refusal is believed. */
final class Refusals {
    private static final long ASK_NANOS = TimeUnit.SECONDS.toNanos(1);
    private final Map<Integer, Long> until = new ConcurrentHashMap<>();
    private final AtomicInteger arrivals = new AtomicInteger();
    private final AtomicLong nextAsk = new AtomicLong(System.nanoTime()), passed = new AtomicLong();

    long now() { return System.nanoTime() + passed.get(); }

    void refused(int file) { until.put(file, now() + RangeFiles.FORBIDDEN_TTL_NANOS); }

    /** When a file may be asked for again; now where it was not refused. */
    long until(int file) {
        Long end = until.get(file);
        return end == null ? now() : end;
    }

    /** Told once a file's answer can be read by all; that it is absent is an answer too. */
    void answered(int file) { if (until.remove(file) != null) arrivals.incrementAndGet(); }

    /** How many refused files have since been answered for. Holds the counter alone, for whoever keeps it longer than the source. */
    IntSupplier arrivalCounter() { return arrivals::get; }

    /** Has every file whose wait is over read in the background, looking at most once a second. */
    void ask(IntConsumer read) {
        if (until.isEmpty()) return;
        long now = now(), next = nextAsk.get();
        if (now - next < 0 || !nextAsk.compareAndSet(next, now + ASK_NANOS)) return;
        until.forEach((file, end) -> {
            if (now - end >= 0) Thread.ofVirtual().name("earth-refused").start(() -> {
                try { read.accept(file); }
                catch (RuntimeException unanswered) { /* Asked again by whoever still wants it. */ }
            });
        });
    }

    /** For tests: as when so much time has gone by. */
    void pass(long nanos) { passed.addAndGet(nanos); }
}
