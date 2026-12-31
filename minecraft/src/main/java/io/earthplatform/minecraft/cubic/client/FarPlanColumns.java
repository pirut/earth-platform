package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntMaps;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import javax.annotation.Nullable;

/** Latest change per place since the last planning snapshot. Ownership passes to the
 * worker as a batch, so even a large eviction doesn't require a copy on the client. */
final class FarPlanColumns<T> {
    private final Long2ObjectOpenHashMap<T> changed = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet ready = new LongOpenHashSet();
    /** What came of a column: see {@link FarUnsure#answered}. */
    private record Answer(boolean fresh, int first, int last, int came, int since) {}
    /** The last that came of each column, and columns to be asked for again. */
    private final Long2ObjectOpenHashMap<Answer> answered = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap left = new Long2IntOpenHashMap();
    /** Columns thrown away, whether another came after or not. */
    private final LongOpenHashSet dropped = new LongOpenHashSet();
    /** By place, how many bytes more are held there, and how many columns, 1, 0 or -1. */
    private final Long2IntOpenHashMap bytes = new Long2IntOpenHashMap(), came = new Long2IntOpenHashMap();
    /** Columns laid by, or taken back into use. */
    private final Long2BooleanOpenHashMap kept = new Long2BooleanOpenHashMap();
    private boolean whole;

    /** Makes this batch the whole state: applying it first forgets every place the planner held,
     * so the caller then sets every column it has. Used after a plan that failed part way. */
    void whole() {
        whole = true;
        bytes.clear();
        came.clear();
        kept.clear();
    }

    void set(long key, @Nullable T column, boolean meshed) {
        changed.put(key, column);
        if (column == null) dropped.add(key);
        if (meshed) ready.add(key);
        else ready.remove(key);
    }

    /** What is held at a place takes so many bytes more, and is so many columns more. */
    void grew(long key, int more, int columns) {
        if (more != 0) bytes.addTo(key, more);
        if (columns != 0) came.addTo(key, columns);
    }

    void kept(long key, boolean laidBy) { kept.put(key, laidBy); }

    /** The server sent this column, asked for or not (see {@link FarUnsure#answered}). */
    void answered(long key, boolean fresh, int first, int last, int came) { answered(key, fresh, first, last, came, FarAsks.NONE); }

    /** The same, of an answer known to have been given at tick {@code since} or later. */
    void answered(long key, boolean fresh, int first, int last, int came, int since) {
        Answer before = answered.get(key);
        answered.put(key, new Answer(fresh || before != null && before.fresh, first, last, came, before == null ? since : Math.max(since, before.since)));
    }

    /** The server sent this column, and it was thrown away without ever being held. */
    void dropped(long key) { dropped.add(key); }

    /**
     * This column is to be asked for again when it is next wanted. An answer already here or on its way at tick
     * {@code now} does not do.
     */
    void left(long key, int now) { left.put(key, now); }

    /** Whether the server sent this column since this batch was begun. Any thread, once the batch is handed over. */
    boolean hasAnswer(long key) { return answered.containsKey(key); }

    /** How many bytes more, or columns more, are held at the places {@code of} since this batch was begun. */
    long bytes(LongSet of) { return sum(bytes, of); }

    int columns(LongSet of) { return (int) sum(came, of); }

    private static long sum(Long2IntOpenHashMap map, LongSet of) {
        long sum = 0;
        for (var it = map.long2IntEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            if (of.contains(entry.getLongKey())) sum += entry.getIntValue();
        }
        return sum;
    }

    /**
     * The same as {@link #apply(Long2ObjectOpenHashMap, LongOpenHashSet)}, and brings up to date what the planner knows
     * of the columns, the player having {@code stood} where it says (see {@link FarUnsure#stood}) up to tick {@code now}.
     */
    void apply(Long2ObjectOpenHashMap<T> columns, LongOpenHashSet meshed, FarPlanHeld held, int[] stood, int now) {
        // Those the planner held and is not given are gone with the batch that was lost.
        if (whole) dropped.addAll(columns.keySet());
        apply(columns, meshed);
        // A replay asks for nothing, and is not told where the player stood: noted there, they would only pile up.
        boolean asks = stood.length > 0;
        dropped.forEach((long key) -> {
            held.unsure.gone(key);
            if (asks) held.unsure.dropped(key);
        });
        if (whole) {
            held.bytes.clear();
            held.kept.clear();
        }
        for (var it = bytes.long2IntEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            held.bytes.addTo(entry.getLongKey(), entry.getIntValue());
        }
        for (var it = kept.long2BooleanEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            if (entry.getBooleanValue()) held.kept.add(entry.getLongKey());
            else held.kept.remove(entry.getLongKey());
        }
        held.unsure.stood(columns.keySet(), stood);
        Long2IntMaps.fastForEach(left, entry -> held.unsure.left(entry.getLongKey(), entry.getIntValue()));
        Long2ObjectMaps.fastForEach(answered, entry -> {
            Answer answer = entry.getValue();
            held.unsure.answered(entry.getLongKey(), answer.fresh, answer.first, answer.last, answer.came, answer.since);
        });
        // Answers, and what was thrown away, may have been lost with the batches before.
        if (whole) held.unsure.all(columns.keySet(), now);
        Long2ObjectMaps.fastForEach(changed, entry -> {
            if (entry.getValue() != null) return;
            held.unsure.gone(entry.getLongKey());
            // Come since the last time, it was taken off that list.
            if (asks) held.unsure.dropped(entry.getLongKey());
            held.bytes.remove(entry.getLongKey());
            held.kept.remove(entry.getLongKey());
        });
    }

    void apply(Long2ObjectOpenHashMap<T> columns, LongOpenHashSet meshed) {
        if (whole) {
            columns.clear();
            meshed.clear();
        }
        Long2ObjectMaps.fastForEach(changed, entry -> {
            long key = entry.getLongKey();
            T column = entry.getValue();
            if (column == null) columns.remove(key);
            else columns.put(key, column);
            if (ready.contains(key)) meshed.add(key);
            else meshed.remove(key);
        });
    }
}
