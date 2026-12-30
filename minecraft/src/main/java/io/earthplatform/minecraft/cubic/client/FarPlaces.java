package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import java.util.Arrays;
import java.util.function.LongFunction;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import javax.annotation.Nullable;

/**
 * Held far columns by place, so the pick and the plan find a column, or that none is held there,
 * without a hash lookup each: a level's columns go in a 256 by 256 table by the low bits of their
 * coordinates, which the columns held around a player never fill twice. Where two held columns of
 * a level share a place (far apart, as after a long trip, for as long as the old ones are kept) the
 * one that came last, or came back into use last (see {@link #front}), has it, and is found directly
 * all the same; the place is marked crowded, and the map answers for the others. Flying, a sixth
 * of the render thread went on hash lookups, most of them for columns not held.
 *
 * <p>Beside each place a tag says whether a held column there is meshed, with the rest of its
 * coordinates to tell it from another place's column, so whether far terrain can be drawn at a
 * level somewhere (see {@link #meshed}), and which column is held there (see {@link #get}), are
 * answered from these tables alone, never reaching the columns themselves, spread over the heap.
 * So is when each column was last wanted (see {@link #want}), kept beside its tag rather than in
 * the column, except for the others of a crowded place. Render thread only.
 */
final class FarPlaces<T> {
    private static final int BITS = 8, MASK = (1 << BITS) - 1;
    /**
     * A tag: the coordinates above the place's bits (22 each, all a key holds), whether a column is
     * held there and meshed, and whether others share the place.
     */
    private static final long WHERE = (1L << 44) - 1, MESHED = 1L << 44, HELD = 1L << 45, CROWDED = 1L << 46;

    /** By place, the column held there. */
    private final Object[][] places = new Object[Far.MAX_LEVEL + 1][];
    /** By crowded place, the keys of the other columns that share it; a level's made when it first has one. */
    private final long[][][] others = new long[Far.MAX_LEVEL + 1][][];
    private final long[][] tags = new long[Far.MAX_LEVEL + 1][];
    /** By place, the tick the column held there was last wanted; the others of a crowded place keep their own. */
    private final int[][] wanted = new int[Far.MAX_LEVEL + 1][];
    private final ToLongFunction<T> keyOf;
    private final LongFunction<T> map;
    private final Predicate<T> meshedOf;
    private final ToIntFunction<T> wantedOf;
    private final ObjIntConsumer<T> wantedTo;

    /**
     * Places for columns whose keys {@code keyOf} gives, looking crowded places up in {@code map},
     * and whose meshes are up when {@code meshedOf} says so. A column's own last-wanted tick, which
     * {@code wantedOf} reads and {@code wantedTo} writes, is taken in when it is placed, and is the
     * one kept while another column has its place.
     */
    FarPlaces(ToLongFunction<T> keyOf, LongFunction<T> map, Predicate<T> meshedOf, ToIntFunction<T> wantedOf, ObjIntConsumer<T> wantedTo) {
        this.keyOf = keyOf;
        this.map = map;
        this.meshedOf = meshedOf;
        this.wantedOf = wantedOf;
        this.wantedTo = wantedTo;
    }

    /** Neighbors along x lie side by side, as the plan goes over a level's columns row by row. */
    private static int place(int x, int z) { return (z & MASK) << BITS | x & MASK; }

    /** A held column's tag at a level's column x, z, without whether it is meshed. */
    private static long where(int x, int z) { return HELD | (x >> BITS & 0x3FFFFF) | (long) (z >> BITS & 0x3FFFFF) << 22; }

    /** Whether a meshed column is held at a level's column x, z. */
    boolean meshed(int level, int x, int z) {
        long[] at = tags[level];
        if (at == null) return false;
        long tag = at[place(x, z)];
        if (tag == 0) return false;
        if ((tag & (WHERE | HELD)) == where(x, z)) return (tag & MESHED) != 0;
        if ((tag & CROWDED) == 0) return false;
        T column = map.apply(Far.key(level, x, z));
        return column != null && meshedOf.test(column);
    }

    /** Notes that a held column's mesh is up. */
    void meshed(T column) {
        long key = keyOf.applyAsLong(column);
        int level = Far.level(key), index = place(Far.x(key), Far.z(key));
        Object[] at = places[level];
        if (at != null && at[index] == column) tags[level][index] |= MESHED;
    }

    /**
     * The held column at a level's column x, z, or null. The place's tag tells whether it is this
     * column, so a place holding another column is answered without reaching that column for its key.
     */
    @SuppressWarnings("unchecked")
    @Nullable T get(int level, int x, int z) {
        long[] at = tags[level];
        if (at == null) return null;
        int index = place(x, z);
        long tag = at[index];
        if (tag == 0) return null;
        if ((tag & (WHERE | HELD)) == where(x, z)) return (T) places[level][index];
        return (tag & CROWDED) != 0 ? map.apply(Far.key(level, x, z)) : null;
    }

    @Nullable T get(long key) { return get(Far.level(key), Far.x(key), Far.z(key)); }

    /** Whether a column is held at a level's column x, z, as {@link #get} would answer, without reaching it. */
    boolean has(int level, int x, int z) {
        long[] at = tags[level];
        if (at == null) return false;
        long tag = at[place(x, z)];
        if (tag == 0) return false;
        return (tag & (WHERE | HELD)) == where(x, z) || (tag & CROWDED) != 0 && map.apply(Far.key(level, x, z)) != null;
    }

    /**
     * Notes that the column held at a level's column x, z, if any, is wanted at {@code tick};
     * returns whether one is held there. The plan does this for every column it wants, twice a
     * second: writing the tick into each column, spread over the heap, took most of its time.
     */
    boolean want(int level, int x, int z, int tick) {
        long[] at = tags[level];
        if (at == null) return false;
        int index = place(x, z);
        long tag = at[index];
        if (tag == 0) return false;
        if ((tag & (WHERE | HELD)) == where(x, z)) {
            wanted[level][index] = tick;
            return true;
        }
        T column = (tag & CROWDED) != 0 ? map.apply(Far.key(level, x, z)) : null;
        if (column == null) return false;
        wantedTo.accept(column, tick);
        return true;
    }

    /** The tick a held column was last wanted (see {@link #want}). */
    int lastWanted(T column) {
        long key = keyOf.applyAsLong(column);
        int level = Far.level(key), index = place(Far.x(key), Far.z(key));
        Object[] at = places[level];
        return at != null && at[index] == column ? wanted[level][index] : wantedOf.applyAsInt(column);
    }

    /** Takes a column just put in the map, in place of the one it replaces, if any. It has its place, whoever had it. */
    void add(T column) {
        int level = Far.level(keyOf.applyAsLong(column));
        if (places[level] == null) {
            places[level] = new Object[1 << 2 * BITS];
            tags[level] = new long[1 << 2 * BITS];
            wanted[level] = new int[1 << 2 * BITS];
        }
        front(column);
    }

    /** Gives a held column its place, so that it is found without the map: one of a view gone back to. */
    @SuppressWarnings("unchecked")
    void front(T column) {
        long key = keyOf.applyAsLong(column);
        int level = Far.level(key), x = Far.x(key), z = Far.z(key), index = place(x, z);
        Object[] at = places[level];
        T there = (T) at[index];
        if (there == column) return;
        if (there != null && keyOf.applyAsLong(there) != key) {
            // The column that had the place keeps its own tick from now on, as the map answers for it.
            wantedTo.accept(there, wanted[level][index]);
            long[] rest = without(level, index, key);
            if (others[level] == null) others[level] = new long[1 << 2 * BITS][];
            rest = rest == null ? new long[1] : Arrays.copyOf(rest, rest.length + 1);
            rest[rest.length - 1] = keyOf.applyAsLong(there);
            others[level][index] = rest;
        }
        put(level, index, x, z, column);
    }

    /** The other columns of a place but for one, or null for none. */
    @Nullable private long[] without(int level, int index, long key) {
        long[] keys = others[level] == null ? null : others[level][index];
        if (keys == null) return null;
        int gone = 0;
        while (gone < keys.length && keys[gone] != key) gone++;
        if (gone == keys.length) return keys;
        if (keys.length == 1) return null;
        long[] rest = Arrays.copyOf(keys, keys.length - 1);
        if (gone < rest.length) rest[gone] = keys[keys.length - 1];
        return rest;
    }

    private boolean shared(int level, int index) { return others[level] != null && others[level][index] != null; }

    /** Gives a place to one column, looked up directly from then on. */
    private void put(int level, int index, int x, int z, T column) {
        places[level][index] = column;
        tags[level][index] = where(x, z) | (meshedOf.test(column) ? MESHED : 0) | (shared(level, index) ? CROWDED : 0);
        wanted[level][index] = wantedOf.applyAsInt(column);
    }

    /**
     * Lets go of a column just taken out of the map. One that had a crowded place leaves it to another of them:
     * placing all columns afresh after the old ones had gone took 3 to 10 ms in one frame.
     */
    void remove(T column) {
        long key = keyOf.applyAsLong(column);
        int level = Far.level(key);
        Object[] at = places[level];
        if (at == null) return;
        int index = place(Far.x(key), Far.z(key));
        if (at[index] != column) {
            if (!shared(level, index)) return;
            others[level][index] = without(level, index, key);
            if (!shared(level, index)) tags[level][index] &= ~CROWDED;
        } else if (shared(level, index)) {
            long[] keys = others[level][index];
            long next = keys[keys.length - 1];
            others[level][index] = without(level, index, next);
            put(level, index, Far.x(next), Far.z(next), map.apply(next));
        } else {
            at[index] = null;
            tags[level][index] = 0;
        }
    }

    /** Whether more than one held column shares the place of a level's column x, z. */
    boolean crowded(int level, int x, int z) { return tags[level] != null && (tags[level][place(x, z)] & CROWDED) != 0; }

    void clear() {
        for (Object[] at : places) if (at != null) Arrays.fill(at, null);
        for (long[] at : tags) if (at != null) Arrays.fill(at, 0);
        Arrays.fill(others, null);
    }
}
