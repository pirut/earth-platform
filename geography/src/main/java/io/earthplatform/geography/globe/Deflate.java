package io.earthplatform.geography.globe;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Inflates and deflates zlib-wrapped data, as the TIFF files of the land cover, Copernicus, surface
 * water and climate sources and processed tile caches use. Pools native {@link Inflater} and
 * {@link Deflater} instances in bounded lock-free queues (safe across both platform and virtual
 * threads) to avoid native zlib malloc/free per tile.
 */
final class Deflate {
    private static final int MAX_POOLED = 32;
    private static final ConcurrentLinkedQueue<Inflater> INFLATERS = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger INFLATER_COUNT = new AtomicInteger();
    private static final ConcurrentLinkedQueue<Deflater> DEFLATERS = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger DEFLATER_COUNT = new AtomicInteger();
    private static final ConcurrentLinkedQueue<byte[]> SCRATCH = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger SCRATCH_COUNT = new AtomicInteger();
    private static final int SCRATCH_SIZE = 16384;

    private Deflate() {}

    static Inflater borrowInflater() {
        Inflater inflater = INFLATERS.poll();
        if (inflater != null) {
            INFLATER_COUNT.decrementAndGet();
            return inflater;
        }
        return new Inflater();
    }

    static void returnInflater(Inflater inflater) {
        if (inflater == null) return;
        if (INFLATER_COUNT.incrementAndGet() <= MAX_POOLED) {
            inflater.reset();
            INFLATERS.offer(inflater);
        } else {
            INFLATER_COUNT.decrementAndGet();
            inflater.end();
        }
    }

    static Deflater borrowDeflater() {
        Deflater deflater = DEFLATERS.poll();
        if (deflater != null) {
            DEFLATER_COUNT.decrementAndGet();
            return deflater;
        }
        return new Deflater(Deflater.BEST_SPEED);
    }

    static void returnDeflater(Deflater deflater) {
        if (deflater == null) return;
        if (DEFLATER_COUNT.incrementAndGet() <= MAX_POOLED) {
            deflater.reset();
            DEFLATERS.offer(deflater);
        } else {
            DEFLATER_COUNT.decrementAndGet();
            deflater.end();
        }
    }

    private static byte[] borrowScratch() {
        byte[] buf = SCRATCH.poll();
        if (buf != null) {
            SCRATCH_COUNT.decrementAndGet();
            return buf;
        }
        return new byte[SCRATCH_SIZE];
    }

    private static void returnScratch(byte[] buf) {
        if (buf == null) return;
        if (SCRATCH_COUNT.incrementAndGet() <= MAX_POOLED) {
            SCRATCH.offer(buf);
        } else {
            SCRATCH_COUNT.decrementAndGet();
        }
    }

    /**
     * Inflates {@code raw} into {@code out} until {@code out} is full, the data ends, or it needs
     * more input or a dictionary, and returns how many bytes were written.
     */
    static int inflate(byte[] raw, byte[] out) throws DataFormatException {
        return inflate(raw, 0, raw.length, out, 0, out.length);
    }

    /** Inflates {@code raw[offset..offset+length)} into {@code out[outOffset..outOffset+outLength)}. */
    static int inflate(byte[] raw, int offset, int length, byte[] out, int outOffset, int outLength) throws DataFormatException {
        Inflater inflater = borrowInflater();
        try {
            inflater.setInput(raw, offset, length);
            int done = 0;
            while (done < outLength && !inflater.finished()) {
                int n = inflater.inflate(out, outOffset + done, outLength - done);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                done += n;
            }
            return done;
        } finally {
            returnInflater(inflater);
        }
    }

    /** Inflates a variable-length zlib payload capped at {@code maxBytes}, returning null if malformed or exceeding cap. */
    static byte[] inflateBounded(byte[] raw, int offset, int length, int maxBytes) throws DataFormatException {
        Inflater inflater = borrowInflater();
        byte[] scratch = borrowScratch();
        try {
            inflater.setInput(raw, offset, length);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, Math.max(256, length * 4)));
            int total = 0;
            while (!inflater.finished()) {
                int n = inflater.inflate(scratch, 0, scratch.length);
                if (n > 0) {
                    total += n;
                    if (total > maxBytes) return null;
                    out.write(scratch, 0, n);
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break;
                }
            }
            if (!inflater.finished()) return null;
            return out.toByteArray();
        } finally {
            returnScratch(scratch);
            returnInflater(inflater);
        }
    }

    /** Deflates {@code raw[offset..offset+length)} at {@link Deflater#BEST_SPEED} into {@code out}. */
    static void deflateTo(byte[] raw, int offset, int length, ByteArrayOutputStream out) {
        Deflater deflater = borrowDeflater();
        byte[] scratch = borrowScratch();
        try {
            deflater.setInput(raw, offset, length);
            deflater.finish();
            while (!deflater.finished()) {
                int n = deflater.deflate(scratch, 0, scratch.length);
                if (n > 0) out.write(scratch, 0, n);
            }
        } finally {
            returnScratch(scratch);
            returnDeflater(deflater);
        }
    }
}
