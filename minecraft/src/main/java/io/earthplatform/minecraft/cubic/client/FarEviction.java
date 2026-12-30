package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.LongArrays;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import javax.annotation.Nullable;

/**
 * Lets far columns no longer wanted go a few at a time, the longest unwanted first, and those as long unwanted by rank. A minute after a long trip every
 * column of the place left is due at once, and sorting and freeing 17,000 in one tick stopped the game for 10 to 50
 * ms before the driver had even heard of it. The list is made and sorted once, that too a slice at a time, as reaching
 * 17,000 columns over the heap took 5 to 15 ms; each {@link #slice} goes on where the last one stopped. A column
 * wanted again, or sent again, since the list was made is passed over and stays. Render thread only.
 */
final class FarEviction<T> {
    /** The columns, their order (when each was last wanted, and its rank below that), and the place in {@link #columns} each stands for. */
    private Object[] columns = new Object[0];
    private long[] order = new long[0], at = new long[0];
    /** How many of {@link #total} columns have been looked at for the list, and whether it is still being made. */
    private int looked, total;
    private boolean listing;
    private int next, count, collected, oldest;
    /** Columns looked at between two looks at the clock. */
    private static final int HANDFUL = 32;
    /** A list longer than this is sorted by {@link #sorter}: 300,000 took 10 ms. */
    static final int SORT_HERE = 4096;
    private final Executor sorter;
    /** While {@link #order} is being sorted there, and only that thread's; else null. */
    @Nullable private CompletableFuture<Void> sorting;

    private final ToIntFunction<T> rank;

    /** Sorts long lists on {@code sorter}; of columns as long unwanted, those {@code rank} puts lowest, 0 or more, go first. */
    FarEviction(Executor sorter, ToIntFunction<T> rank) {
        this.sorter = sorter;
        this.rank = rank;
    }

    boolean running() { return listing || next < count; }

    /** Begins a list from the columns {@code held} at tick {@code now}: only copies them, for {@link #slice} to look at. */
    void collect(Collection<T> held, int now) {
        clear();
        collected = oldest = now;
        columns = held.toArray(columns);
        total = held.size();
        if (order.length < total) {
            order = new long[columns.length];
            at = new long[columns.length];
        }
        listing = total > 0;
    }

    /** Goes on listing the unwanted columns by when they were last wanted. */
    @SuppressWarnings("unchecked")
    private void list(long start, long nanos, LongSupplier clock, Predicate<T> unwanted, ToIntFunction<T> lastWanted) {
        do {
            for (int end = Math.min(total, looked + HANDFUL); looked < end; looked++) {
                T column = (T) columns[looked];
                if (!unwanted.test(column)) continue;
                order[count] = (long) lastWanted.applyAsInt(column) << 32 | rank.applyAsInt(column);
                at[count++] = looked;
            }
            if (looked == total) {
                listing = false;
                if (count > SORT_HERE) {
                    long[] list = order, places = at;
                    int length = count;
                    sorting = CompletableFuture.runAsync(() -> LongArrays.quickSort(list, places, 0, length), sorter);
                } else LongArrays.quickSort(order, at, 0, count);
                if (count == 0) clear();
                return;
            }
        } while (clock.getAsLong() - start < nanos);
    }

    /**
     * Frees columns until {@code most} have gone or {@code nanos} have passed, the first always, or until the next was
     * last wanted at a tick that may not {@code go} yet, which ends the list. While the list is being made, goes on with
     * that for {@code nanos} instead, and does nothing while it is being sorted. Returns how many went.
     */
    @SuppressWarnings("unchecked")
    int slice(int most, long nanos, LongSupplier clock, IntPredicate go, Predicate<T> unwanted, ToIntFunction<T> lastWanted, Consumer<T> free) {
        long start = clock.getAsLong();
        if (listing) {
            list(start, nanos, clock, unwanted, lastWanted);
            return 0;
        }
        if (sorting != null) {
            if (!sorting.isDone()) return 0;
            sorting.join();
            sorting = null;
        }
        int gone = 0;
        for (boolean first = true; next < count; first = false) {
            if (!first && (gone >= most || clock.getAsLong() - start >= nanos)) return gone;
            int tick = (int) (order[next] >> 32);
            if (!go.test(tick)) {
                oldest = tick;
                clear();
                return gone;
            }
            int place = (int) at[next++];
            T column = (T) columns[place];
            columns[place] = null;
            // Wanted again and left again since, it was last wanted later than listed: its time has not come.
            if (!unwanted.test(column) || lastWanted.applyAsInt(column) != tick) continue;
            free.accept(column);
            gone++;
        }
        oldest = collected;
        clear();
        return gone;
    }

    /** Once a list has ended: no column still unwanted was last wanted before this tick. */
    int oldest() { return oldest; }

    /** Drops the list, and with it every column it held on to. */
    void clear() {
        // Still being sorted, it is left to that thread.
        if (sorting != null && !sorting.isDone()) order = at = new long[0];
        sorting = null;
        java.util.Arrays.fill(columns, 0, total, null);
        next = count = looked = total = 0;
        listing = false;
    }
}
