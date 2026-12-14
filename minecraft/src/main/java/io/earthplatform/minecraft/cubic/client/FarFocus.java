package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;

/**
 * Carry the first zoom requests through scheduling, decoding and meshing. Include each
 * ancestor's other children: even one missing sibling can keep the parent on screen.
 * The normal rings often own those siblings, so they don't appear in the zoom list.
 * Only promote work that was already wanted. Keep this smaller than a mesh window.
 */
final class FarFocus {
    static final int LIMIT = 256;
    static final FarFocus EMPTY = new FarFocus();
    private final Long2IntOpenHashMap ranks = new Long2IntOpenHashMap();
    private final LongArrayList order = new LongArrayList();

    private FarFocus() { ranks.defaultReturnValue(-1); }

    static FarFocus from(LongList zoom) { return from(zoom, LongList.of()); }

    static FarFocus from(LongList zoom, LongList aim) {
        if (zoom.isEmpty()) return EMPTY;
        FarFocus focus = new FarFocus();
        focus.include(aim);
        focus.include(zoom);
        return focus;
    }

    private void include(LongList keys) {
        for (int i = 0; i < keys.size() && size() <= LIMIT - 4; i++) {
            long key = keys.getLong(i);
            if (rank(key) < 0) path(Far.level(key), Far.x(key), Far.z(key));
        }
    }

    private void path(int level, int x, int z) {
        if (level == Far.MAX_LEVEL) {
            add(Far.key(level, x, z));
            return;
        }
        long parent = Far.key(level + 1, x >> 1, z >> 1);
        if (rank(parent) < 0) path(level + 1, x >> 1, z >> 1);
        if (size() + 4 > LIMIT) return;
        for (int q = 0; q < 4; q++) add(Far.key(level, (x & ~1) + (q & 1), (z & ~1) + (q >> 1)));
    }

    private void add(long key) {
        if (ranks.putIfAbsent(key, order.size()) == -1) order.add(key);
    }

    int rank(long key) { return ranks.get(key); }
    int size() { return order.size(); }
    long key(int i) { return order.getLong(i); }

    /** Stable outside the focus. A lead key repeated by zoom needs just one request. */
    void promote(LongArrayList work) {
        if (work.isEmpty() || size() == 0) return;
        boolean[] found = new boolean[size()];
        int remaining = 0;
        long[] keys = work.elements();
        for (int i = 0; i < work.size(); i++) {
            long key = keys[i];
            int rank = rank(key);
            if (rank < 0) keys[remaining++] = key;
            else found[rank] = true;
        }
        int n = 0;
        for (boolean present : found) if (present) n++;
        if (n == 0) return;
        System.arraycopy(keys, 0, keys, n, remaining);
        work.size(n + remaining);
        for (int i = 0, j = 0; i < found.length; i++) if (found[i]) keys[j++] = key(i);
    }
}
