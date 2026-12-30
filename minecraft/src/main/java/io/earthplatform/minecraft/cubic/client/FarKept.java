package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.client.FarRenderer.Column;
import javax.annotation.Nullable;

/**
 * The columns kept though the view has not wanted them for a while, the longest unwanted first, so that the next to go
 * is known without looking for it. A chain through the columns themselves: one wanted again leaves it in no time.
 * Render thread only.
 */
final class FarKept {
    @Nullable private Column first, last;
    private int size;

    /** Adds a column last wanted at {@code tick}, after all the others. */
    void add(Column column, int tick) {
        column.kept = true;
        column.keptSince = tick;
        column.before = last;
        if (last == null) first = column;
        else last.after = column;
        last = column;
        size++;
    }

    void remove(Column column) {
        if (!column.kept) return;
        if (column.before == null) first = column.after;
        else column.before.after = column.after;
        if (column.after == null) last = column.before;
        else column.after.before = column.before;
        column.before = column.after = null;
        column.kept = false;
        size--;
    }

    @Nullable Column first() { return first; }

    int size() { return size; }

    void clear() { while (first != null) remove(first); }
}
