package io.earthplatform.minecraft.cubic.client;

import java.util.Collection;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Goes over every held column a few at a time: reaching tens of thousands over the heap takes 5 to 15 ms. Render thread only. */
final class FarSweep<T> {
    private static final int HANDFUL = 32;
    private Object[] columns = new Object[0];
    private int at, count;

    /** Starts over with these. */
    void begin(Collection<T> held) {
        clear();
        columns = held.toArray(columns);
        count = held.size();
    }

    boolean running() { return at < count; }

    /** Visits the next ones for {@code nanos}, a handful at the least. */
    @SuppressWarnings("unchecked")
    void slice(long nanos, LongSupplier clock, Consumer<T> visit) {
        if (!running()) return;
        long start = clock.getAsLong();
        do {
            for (int end = Math.min(count, at + HANDFUL); at < end; at++) {
                T column = (T) columns[at];
                columns[at] = null;
                visit.accept(column);
            }
        } while (at < count && clock.getAsLong() - start < nanos);
        if (at == count) clear();
    }

    void clear() {
        java.util.Arrays.fill(columns, at, count, null);
        at = count = 0;
    }
}
