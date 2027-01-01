package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;

/**
 * The files of a source its server refused and has not answered for since, by number, and until when each refusal is believed.
 * A file whose head was read may still have blocks refused: the first then stands for the file and is the one asked for.
 */
final class Refusals {
    /** The piece of a file that says what else is in it. */
    static final long HEAD = -1;
    /** The wait after a question that got no answer at all, doubled each time up to the wait after a refusal. */
    static final long FIRST_WAIT_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final long ASK_NANOS = TimeUnit.SECONDS.toNanos(1);
    /** How many of a file's other pieces are remembered. */
    private static final int MOST_OTHERS = 256;

    private static final class Refusal {
        final long piece;
        final AtomicBoolean asking = new AtomicBoolean();
        volatile long until, wait = FIRST_WAIT_NANOS;
        /** Other pieces that were refused, or left alone meanwhile. */
        final java.util.Set<Long> others = ConcurrentHashMap.newKeySet();
        Refusal(long piece) { this.piece = piece; }
    }

    interface Read { void read(int file, long piece); }

    private final Map<Integer, Refusal> refused = new ConcurrentHashMap<>();
    private final AtomicInteger arrivals = new AtomicInteger();
    private final AtomicLong nextAsk = new AtomicLong(System.nanoTime()), passed = new AtomicLong();

    long now() { return System.nanoTime() + passed.get(); }

    void refused(int file, long piece) {
        refused.compute(file, (key, known) -> {
            // One question stands for the file: another piece neither replaces it nor puts it off.
            if (known != null && known.piece != piece) {
                if (known.others.size() < MOST_OTHERS) known.others.add(piece);
                return known;
            }
            Refusal refusal = known == null ? new Refusal(piece) : known;
            refusal.until = now() + RangeFiles.FORBIDDEN_TTL_NANOS;
            refusal.wait = FIRST_WAIT_NANOS;
            return refusal;
        });
    }

    /** Whether a file was refused and is not to be asked for yet. */
    boolean waits(int file) {
        Refusal refusal = refused.get(file);
        return refusal != null && now() - refusal.until < 0;
    }

    /** Told as a piece's answer comes, while whoever asks for it waits for it: once the count has moved, nobody is told of the refusal. That the file is absent is an answer too. */
    void answered(int file, long piece) {
        Refusal refusal = refused.get(file);
        if (refusal != null && (refusal.piece == piece ? refused.remove(file, refusal) : refusal.others.remove(piece))) arrivals.incrementAndGet();
    }

    /** Told where a piece could not be had: notes a refusal, and has one that was asked for in vain wait longer. What is to be thrown. */
    MissingTerrainException failed(int file, long piece, MissingTerrainException failure) {
        if (failure instanceof RefusedDataException) {
            // Left alone for another piece's sake: who made something without it is to hear when it comes.
            Refusal other = refused.get(file);
            if (other != null && other.piece != piece) refused(file, piece);
            return failure;
        }
        HostBackoff.Trouble trouble = failure.trouble();
        if (trouble != null && trouble.status() == 403) {
            refused(file, piece);
            return new RefusedDataException(failure.getMessage(), trouble);
        }
        Refusal refusal = refused.get(file);
        if (refusal != null && refusal.piece == piece && !Thread.currentThread().isInterrupted()) {
            refusal.until = now() + refusal.wait;
            refusal.wait = Math.min(2 * refusal.wait, RangeFiles.FORBIDDEN_TTL_NANOS);
        }
        return failure;
    }

    /** How many refused files have since been answered for. Holds the counter alone, for whoever keeps it longer than the source. */
    IntSupplier arrivalCounter() { return arrivals::get; }

    /** Has every file whose wait is over read in the background, one question a file at a time, looking at most once a second. */
    void ask(Read read) {
        if (refused.isEmpty()) return;
        long now = now(), next = nextAsk.get();
        if (now - next < 0 || !nextAsk.compareAndSet(next, now + ASK_NANOS)) return;
        refused.forEach((file, refusal) -> {
            if (now - refusal.until < 0 || !refusal.asking.compareAndSet(false, true)) return;
            Thread.ofVirtual().name("earth-refused").start(() -> {
                try { read.read(file, refusal.piece); }
                catch (RuntimeException unanswered) { /* Asked again once its wait is over. */ }
                finally { refusal.asking.set(false); }
            });
        });
    }

    /** For tests: as when so much time has gone by. */
    void pass(long nanos) { passed.addAndGet(nanos); }
}
