package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import javax.annotation.Nullable;

/** Latest change per place since the last planning snapshot. Ownership passes to the
 * worker as a batch, so even a large eviction doesn't require a copy on the client. */
final class FarPlanColumns<T> {
    private final Long2ObjectOpenHashMap<T> changed = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet ready = new LongOpenHashSet();
    private boolean whole;

    /** Makes this batch the whole state: applying it first forgets every place the planner held,
     * so the caller then sets every column it has. Used after a plan that failed part way. */
    void whole() {
        whole = true;
    }

    void set(long key, @Nullable T column, boolean meshed) {
        changed.put(key, column);
        if (meshed) ready.add(key);
        else ready.remove(key);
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
