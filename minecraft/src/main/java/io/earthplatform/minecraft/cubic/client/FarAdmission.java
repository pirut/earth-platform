package io.earthplatform.minecraft.cubic.client;

import java.util.Arrays;

/**
 * Stable smallest-k selection for mesh dispatch. Reuse one bounded heap per renderer
 * and only retain columns that can start. No arrays proportional to the backlog.
 */
final class FarAdmission<T> {
    private long[] ranks = new long[0];
    private int[] indices = new int[0], heap = new int[0];
    private long worst;
    private Object[] entries = new Object[0];
    private int limit, count, seen;

    void begin(int capacity) {
        clear();
        limit = Math.max(0, capacity);
        worst = Long.MAX_VALUE;
        if (limit > ranks.length) {
            ranks = new long[limit];
            indices = new int[limit];
            heap = new int[limit];
            entries = new Object[limit];
        }
    }

    void offer(long rank, T entry) {
        int index = seen++;
        if (rank < worst || count < limit) accept(rank, entry, index);
    }

    private void accept(long rank, T entry, int index) {
        if (limit == 0) return;
        // Each candidate is stored once. Only small integer handles move in the heap.
        int slot = count < limit ? count : heap[0];
        ranks[slot] = rank;
        indices[slot] = index;
        entries[slot] = entry;
        if (count < limit) {
            heap[count++] = slot;
            if (count < limit) return;
            for (int i = (count >> 1) - 1; i >= 0; i--) descend(i, count, heap[i]);
        } else descend(0, count, slot);
        worst = ranks[heap[0]];
    }

    void sort() {
        if (count < limit) {
            for (int i = (count >> 1) - 1; i >= 0; i--) descend(i, count, heap[i]);
        }
        for (int end = count - 1; end > 0; end--) {
            int slot = heap[end];
            heap[end] = heap[0];
            descend(0, end, slot);
        }
    }

    private void descend(int i, int end, int slot) {
        while (i < (end >> 1)) {
            int child = 2 * i + 1;
            if (child + 1 < end && after(heap[child + 1], heap[child])) child++;
            if (after(slot, heap[child])) break;
            heap[i] = heap[child];
            i = child;
        }
        heap[i] = slot;
    }

    private boolean after(int a, int b) {
        return ranks[a] > ranks[b] || ranks[a] == ranks[b] && indices[a] > indices[b];
    }

    int size() { return count; }
    int index(int i) { return indices[heap[i]]; }
    @SuppressWarnings("unchecked") T get(int i) { return (T) entries[heap[i]]; }
    void clear() {
        Arrays.fill(entries, 0, count, null);
        count = seen = 0;
    }
}
