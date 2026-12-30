package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FarEvictionTest {
    private static final long US = 1_000L, MS = 1_000_000L;
    private static final int KEEP = 1200;

    private record Held(int key) {}

    private final Map<Integer, Held> held = new LinkedHashMap<>();
    private final Map<Held, Integer> lastWanted = new java.util.IdentityHashMap<>();
    private final Set<Integer> wanted = new HashSet<>();
    private final List<Integer> freed = new ArrayList<>();
    private final FarEviction<Held> eviction = new FarEviction<>(Runnable::run, column -> 0);
    private long clock, cost = 2 * US;
    private int ticks, listed, room = Integer.MAX_VALUE;

    private void hold(int key, int tick) {
        Held column = new Held(key);
        held.put(key, column);
        lastWanted.put(column, tick);
    }

    private void collect() {
        listed++;
        eviction.collect(held.values(), ticks);
        // The clock stands still for listing here: one slice does it, and frees nothing.
        assertEquals(0, slice(1, MS));
    }

    private int slice(int most, long nanos) {
        return eviction.slice(most, nanos, () -> clock, tick -> held.size() > room || ticks - tick > KEEP,
                column -> held.get(column.key) == column && !wanted.contains(column.key), lastWanted::get, column -> {
                    held.remove(column.key);
                    freed.add(column.key);
                    clock += cost;
                });
    }

    @Test void seventeenThousandGoInSlicesOfAMillisecondFromOneList() {
        for (int i = 0; i < 17_000; i++) hold(i, i % 100);
        ticks = 100 + KEEP;
        int[] walked = {0};
        var source = held.values();
        eviction.collect(new AbstractCollection<>() {
            @Override public Iterator<Held> iterator() { walked[0]++; return source.iterator(); }
            @Override public int size() { return source.size(); }
        }, ticks);
        // Looking at one takes a third of a microsecond: 17,000 take six slices, none over a millisecond by more than a handful.
        int listing = 0;
        while (eviction.running() && freed.isEmpty() && listing < 6) {
            long before = clock;
            assertEquals(0, eviction.slice(512, MS, () -> clock, tick -> true, column -> true, column -> { clock += 333; return lastWanted.get(column); }, column -> fail()));
            assertTrue(clock - before <= MS + 32 * 333, "listing took " + (clock - before));
            listing++;
        }
        assertEquals(6, listing);
        int slices = 0;
        while (eviction.running()) {
            long before = clock;
            int gone = slice(512, MS);
            assertTrue(gone <= 512 && clock - before <= MS + cost, "slice " + slices + " freed " + gone + " in " + (clock - before));
            slices++;
            ticks++;
        }
        assertEquals(17_000, freed.size());
        assertEquals(1, walked[0], "the columns are gone over once");
        assertEquals(34, slices);
        // The longest unwanted first.
        for (int i = 1; i < freed.size(); i++) assertTrue(freed.get(i - 1) % 100 <= freed.get(i) % 100);
    }

    /** A list too long to sort in a frame: nothing goes until another thread has, and then in the same order. */
    @Test void aLongListIsSortedElsewhereAndGoesInTheSameOrder() {
        int n = 3 * FarEviction.SORT_HERE;
        List<Runnable> given = new ArrayList<>();
        var sorted = new FarEviction<Held>(given::add, column -> 0);
        Random random = new Random(3);
        for (int i = 0; i < n; i++) hold(i, random.nextInt(500));
        List<Integer> expected = held.values().stream().sorted(Comparator.comparingInt(lastWanted::get)).map(Held::key).toList();
        List<Integer> gone = new ArrayList<>();
        java.util.function.IntSupplier slice = () -> sorted.slice(512, MS, () -> 0, tick -> true, column -> true, lastWanted::get, column -> gone.add(column.key));
        // Dropped while it is sorted, as when the world closes: that thread keeps its list, and the next starts afresh.
        sorted.collect(held.values(), 1000);
        assertEquals(0, slice.getAsInt());
        assertEquals(1, given.size());
        sorted.clear();
        assertFalse(sorted.running());
        sorted.collect(held.values(), 1000);
        assertEquals(0, slice.getAsInt());
        assertEquals(2, given.size());
        given.get(0).run();
        for (int i = 0; i < 5; i++) assertEquals(0, slice.getAsInt(), "not sorted yet");
        assertTrue(sorted.running() && gone.isEmpty());
        given.get(1).run();
        while (sorted.running()) assertTrue(slice.getAsInt() <= 512);
        assertEquals(expected, gone);
    }

    @Test void theCapsHoldEachOnItsOwn() {
        for (int i = 0; i < 1000; i++) hold(i, 0);
        ticks = 5000;
        collect();
        assertEquals(100, slice(100, Long.MAX_VALUE / 2));
        cost = 300 * US;
        // A fourth begins at 0.9 ms, and ends past the millisecond.
        assertEquals(4, slice(512, MS));
        cost = 40 * MS;
        assertEquals(1, slice(512, MS), "one always goes, however slow");
    }

    @Test void oneWantedAgainHalfwayStays() {
        for (int i = 0; i < 100; i++) hold(i, 0);
        ticks = 5000;
        collect();
        slice(50, MS);
        assertEquals(50, freed.size());
        // Turned back: the plan wants some again; one more was wanted and left again; and one was sent again.
        for (int i = 60; i < 70; i++) wanted.add(i);
        lastWanted.put(held.get(75), ticks);
        Held old = held.get(80);
        hold(80, ticks);
        ticks++;
        while (eviction.running()) slice(50, MS);
        assertEquals(88, freed.size());
        for (int i = 60; i < 70; i++) assertTrue(held.containsKey(i), "wanted again: " + i);
        assertTrue(held.containsKey(75), "wanted and left again since");
        assertNotSame(old, held.get(80), "the one sent again stays");
        assertEquals(12, held.size());
    }

    @Test void oneLeftSinceTheListIsNotLookedAtUntilTheNext() {
        for (int i = 0; i < 10; i++) hold(i, 0);
        hold(10, 4500);
        ticks = 5000;
        collect();
        slice(50, MS);
        assertFalse(eviction.running());
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), freed);
        // The next look can wait until the oldest left is old enough.
        assertEquals(4500, eviction.oldest());
        lastWanted.put(held.get(10), 0);
        collect();
        slice(50, MS);
        assertEquals(5000, eviction.oldest());
        assertTrue(held.isEmpty());
    }

    @Test void inSlicesTheSameColumnsGoAsAllAtOnce() {
        Random random = new Random(77);
        for (int round = 0; round < 200; round++) {
            held.clear(); lastWanted.clear(); wanted.clear(); freed.clear();
            ticks = 6000;
            int n = 1 + random.nextInt(400);
            for (int i = 0; i < n; i++) {
                hold(i, random.nextInt(6000));
                if (random.nextInt(3) == 0) wanted.add(i);
            }
            room = random.nextBoolean() ? Integer.MAX_VALUE : random.nextInt(n + 1);
            // As it was: sorted by when each was last wanted, and gone through until one may stay.
            List<Held> old = new ArrayList<>();
            for (Held column : held.values()) if (!wanted.contains(column.key)) old.add(column);
            old.sort(Comparator.comparingInt(lastWanted::get));
            List<Integer> expected = new ArrayList<>();
            int excess = room == Integer.MAX_VALUE ? 0 : n - room;
            for (Held column : old) {
                if (excess <= 0 && ticks - lastWanted.get(column) <= KEEP) break;
                expected.add(column.key);
                excess--;
            }
            collect();
            while (eviction.running()) slice(1 + random.nextInt(20), MS);
            assertEquals(expected, freed, "round " + round);
        }
    }
}
