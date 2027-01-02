package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeKey;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** When a cube meshed without some of those round it is meshed again, and how many meshes that comes to. */
class LateNeighboursTest {
    private static Object[] states(int... gone) {
        Object[] states = new Object[27];
        java.util.Arrays.fill(states, "");
        for (int c : gone) states[c] = null;
        return states;
    }

    private static int[][] tops(int... gone) {
        int[][] tops = new int[9][0];
        for (int c : gone) tops[c] = null;
        return tops;
    }

    private static LongArrayList due(LateNeighbours late, int now) {
        LongArrayList due = new LongArrayList();
        late.tick(now, due::add);
        return due;
    }

    @Test void aCubeMeshedWithoutACornerIsMeshedAgainOnce() {
        LateNeighbours late = new LateNeighbours();
        long key = CubeKey.pack(5, 3, -2);
        // Without the cubes across the south-east edge and the lower south-east corner.
        late.meshing(key, states(17, 8), tops());
        late.came(CubeKey.pack(6, 3, -1), 100);
        late.came(CubeKey.pack(6, 2, -1), 115);
        assertTrue(due(late, 100 + LateNeighbours.WAIT - 1).isEmpty());
        assertEquals(LongArrayList.of(key), due(late, 100 + LateNeighbours.WAIT));
        assertTrue(due(late, 1000).isEmpty());
        late.came(CubeKey.pack(6, 3, -1), 1000);
        assertTrue(due(late, 2000).isEmpty(), "it was there the last time");
    }

    @Test void aMeshMadeMeanwhileHasThem() {
        LateNeighbours late = new LateNeighbours();
        long key = CubeKey.pack(0, 0, 0);
        late.meshing(key, states(0), tops(0));
        late.came(CubeKey.pack(-1, -1, -1), 10);
        late.topsCame(-1, -1, 10);
        late.meshing(key, states(), tops());
        assertTrue(due(late, 100).isEmpty());
        late.meshing(key, states(0), tops(0));
        late.topsCame(-1, -1, 200);
        late.forget(key);
        assertTrue(due(late, 300).isEmpty());
        late.meshing(key, states(), tops(0));
        late.topsCame(-1, -1, 400);
        assertEquals(LongArrayList.of(key), due(late, 420));
    }

    /** The ground far below in flight, or round a portal, where nobody's height is known yet: sky tops wake a column's cubes at any height. */
    @Test void skyTopsWakeEveryCubeOfTheirColumnsThatWaits() {
        LateNeighbours late = new LateNeighbours();
        long low = CubeKey.pack(3, -120, 7), high = CubeKey.pack(4, 500, 8), has = CubeKey.pack(3, 0, 7), apart = CubeKey.pack(5, 0, 7);
        late.meshing(low, states(), tops(5));
        late.meshing(high, states(), tops(1, 2));
        late.meshing(has, states(), tops(3));
        late.meshing(apart, states(), tops(0, 1, 2, 3, 4, 5, 6, 7, 8));
        // East of the first, north of the second, and not a neighbor the third was without.
        late.topsCame(4, 7, 50);
        assertEquals(LongOpenHashSet.of(low, high, apart), new LongOpenHashSet(due(late, 50 + LateNeighbours.WAIT)));
        late.meshing(low, states(), tops());
        late.meshing(high, states(), tops(2));
        late.topsCame(4, 7, 100);
        late.topsCame(5, 7, 100);
        assertEquals(LongArrayList.of(high), due(late, 100 + LateNeighbours.WAIT));
    }

    /**
     * The client's way from cubes arriving to meshes, for flying over ground {@code HIGH} cubes high with a cube of air
     * over it. Sky tops come apart from the cubes, and what is left behind is unloaded.
     */
    private static final class Flight {
        static final int HIGH = 4;
        final boolean now;
        /** How far cubes are sent, in cubes, and how many are meshed a tick. */
        final int view, workers;
        final LateNeighbours late = new LateNeighbours();
        final Set<Long> cubes = new HashSet<>(), columns = new HashSet<>();
        final Map<Long, Integer> without = new HashMap<>();
        final Map<Long, Integer> withoutTops = new HashMap<>();
        final LongLinkedOpenHashSet dirty = new LongLinkedOpenHashSet();
        /** Of those the ones that only want new light. */
        final LongOpenHashSet relight = new LongOpenHashSet();
        final Long2IntOpenHashMap since = new Long2IntOpenHashMap();
        final LongOpenHashSet lit = new LongOpenHashSet();
        int meshes, made, tick, unloaded;
        /** The cube column the player is over, and the longest a cube waited for its new light alone, until its mesh or until it was unloaded. */
        int at, longest;

        Flight(boolean now, int view, int workers) { this.now = now; this.view = view; this.workers = workers; }

        void served(long key) { if (relight.remove(key)) longest = Math.max(longest, tick - since.get(key)); }

        /** Air needs no mesh ({@code CubeRenderer.compileEmpty}). */
        void dirty(long key) { relight.remove(key); if (CubeKey.y(key) < HIGH && cubes.contains(key) && dirty.add(key)) since.put(key, tick); }

        void relight(long key) {
            if (dirty.contains(key)) return;
            dirty(key);
            if (dirty.contains(key)) relight.add(key);
        }

        /** Takes back what is farther from a column than the server keeps. */
        void unload() {
            columns.removeIf(column -> far((int) (column >> 32), (int) (long) column));
            for (long key : cubes.toArray(new Long[0])) {
                if (!far(CubeKey.x(key), CubeKey.z(key))) continue;
                cubes.remove(key);
                unloaded++;
                late.forget(key);
                dirty.remove(key);
                served(key);
                lit.remove(key);
                without.remove(key);
                withoutTops.remove(key);
            }
        }

        private boolean far(int x, int z) { return (x - at) * (x - at) + z * z > (view + 2) * (view + 2); }

        void tops(int x, int z) {
            if (!columns.add(CubeKey.column(x, z))) return;
            if (now) { late.topsCame(x, z, tick); return; }
            for (int y = 0; y < HIGH; y++) for (int c = 0; c < 9; c++) {
                long key = CubeKey.pack(x + c % 3 - 1, y, z + c / 3 - 1);
                if (lit.contains(key)) dirty(key);
            }
        }

        void cube(int x, int y, int z) {
            cubes.add(CubeKey.pack(x, y, z));
            for (int c : new int[] {13, 4, 22, 10, 16, 12, 14}) dirty(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1));
            if (y == HIGH) dirty.remove(CubeKey.pack(x, y, z));
            // A cube of air over its column's known ground is what its neighbors took it for.
            if (now && (y < HIGH || !columns.contains(CubeKey.column(x, z)))) late.came(CubeKey.pack(x, y, z), tick);
        }

        boolean ready(long key) {
            int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
            for (int c : new int[] {4, 22, 10, 16, 12, 14}) if (!cubes.contains(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1))) return tick - since.get(key) >= 4;
            return true;
        }

        void tick() {
            tick++;
            if (now) late.tick(tick, this::relight);
            long[] waiting = dirty.toLongArray(), order = new long[waiting.length];
            int count = 0;
            for (int i = 0; i < waiting.length; i++) {
                long key = waiting[i];
                if (!ready(key)) continue;
                long x = CubeKey.x(key) - at, y = CubeKey.y(key) - HIGH, z = CubeKey.z(key), distance = x * x + 2 * y * y + z * z;
                if (relight.contains(key)) distance = CubeRenderer.afterFirst(distance, tick - since.get(key));
                order[count++] = CubeRenderer.orderEntry(distance, i);
            }
            java.util.Arrays.sort(order, 0, count);
            for (int i = 0; i < Math.min(count, workers); i++) {
                long key = waiting[(int) (order[i] & ((1 << 22) - 1))];
                dirty.remove(key);
                served(key);
                int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key), missing = 0;
                Object[] states = new Object[27];
                int[][] tops = new int[9][];
                int missingTops = 0;
                for (int c = 0; c < 27; c++) {
                    if (cubes.contains(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1))) states[c] = ""; else missing |= 1 << c;
                    if (c >= 9) continue;
                    if (columns.contains(CubeKey.column(x + c % 3 - 1, z + c / 3 - 1))) tops[c] = new int[0]; else missingTops |= 1 << c;
                }
                withoutTops.put(key, missingTops);
                without.put(key, missing);
                late.meshing(key, states, tops);
                if (lit.add(key)) made++;
                meshes++;
            }
        }

        /** Cubes whose last mesh was made without one, or without sky tops, that are there now; but for air over known ground. */
        int stale() {
            int stale = 0;
            for (var entry : without.entrySet()) {
                int x = CubeKey.x(entry.getKey()), y = CubeKey.y(entry.getKey()), z = CubeKey.z(entry.getKey());
                int missingTops = withoutTops.get(entry.getKey());
                for (int c = 0; c < 27; c++) {
                    int cx = x + c % 3 - 1, cy = y + c / 9 - 1, cz = z + c / 3 % 3 - 1;
                    boolean cube = (entry.getValue() >> c & 1) != 0 && cy < HIGH && cubes.contains(CubeKey.pack(cx, cy, cz));
                    if (cube || (missingTops >> c % 9 & 1) != 0 && columns.contains(CubeKey.column(cx, cz))) { stale++; break; }
                }
            }
            return stale;
        }
    }

    /** Columns come the nearest first, tops and cubes a little out of order, {@code perTick} at a time. */
    private static Flight fly(boolean now, int perTick, double speed) { return fly(now, perTick, speed, 8, 12, 40); }

    private static Flight fly(boolean now, int perTick, double speed, int view, int workers, int end) {
        Flight flight = new Flight(now, view, workers);
        Random random = new Random(7);
        ArrayDeque<Runnable> wire = new ArrayDeque<>();
        Set<Long> sent = new HashSet<>();
        for (int t = 0; t < 200 + end / speed + 100 || !wire.isEmpty(); t++) {
            int at = flight.at = t < 200 ? 0 : (int) Math.min((t - 200) * speed, end);
            if (t % 5 == 0) {
                List<long[]> next = new ArrayList<>();
                for (int z = -view; z <= view; z++) for (int x = at - view; x <= at + view; x++)
                    if ((x - at) * (x - at) + z * z <= view * view && sent.add(CubeKey.column(x, z)))
                        next.add(new long[] {x, z, (x - at) * (x - at) + z * z + random.nextInt(12)});
                next.sort(Comparator.comparingLong(c -> c[2]));
                List<Runnable> cubes = new ArrayList<>();
                for (long[] c : next) {
                    cubes.add(() -> flight.tops((int) c[0], (int) c[1]));
                    for (int y = 0; y <= Flight.HIGH; y++) {
                        int high = y;
                        cubes.add(() -> flight.cube((int) c[0], high, (int) c[1]));
                    }
                }
                // Generated cubes come as they are ready, not in the order they were asked for.
                for (int i = 0; i + 1 < cubes.size(); i++) java.util.Collections.swap(cubes, i, Math.min(cubes.size() - 1, i + random.nextInt(24)));
                wire.addAll(cubes);
            }
            for (int i = 0; i < perTick && !wire.isEmpty(); i++) wire.poll().run();
            if (t % 20 == 0) flight.unload();
            flight.tick();
        }
        for (int t = 0; t < 200; t++) flight.tick();
        return flight;
    }

    @Test void flyingCostsFewMoreMeshesAndLeavesNoneWithoutItsNeighbors() {
        for (int perTick : new int[] {4, 10, 40}) for (double speed : new double[] {0.1, 0.5}) {
            Flight before = fly(false, perTick, speed), now = fly(true, perTick, speed);
            assertEquals(before.cubes, now.cubes);
            assertTrue(now.unloaded > 0);
            assertEquals(0, now.stale());
            System.out.printf("FLIGHT %d cubes a tick, %.1f flown: %.2f meshes a cube before, %.2f now; %d of %d cubes left with old light before%n",
                    perTick, speed, before.meshes / (double) before.made, now.meshes / (double) now.made, before.stale(), before.without.size());
            assertTrue(now.meshes <= before.meshes * 1.15, perTick + " cubes a tick: " + now.meshes + " meshes, before " + before.meshes);
        }
    }

    /** In steady flight there are always cubes with no mesh yet: a mesh in old light came after all of them, which was when it was unloaded. */
    @Test void newLightDoesNotWaitForTheWholeFlight() {
        for (int workers : new int[] {12, 24, 48}) for (double speed : new double[] {0.05, 0.1}) {
            Flight flight = fly(true, 40, speed, 16, workers, 60);
            System.out.printf("FLIGHT view 16, %d meshes a tick, %.2f flown: the longest wait for new light %.1f s%n", workers, speed, flight.longest / 20.0);
            assertTrue(flight.longest <= 200, workers + " meshes a tick, flown " + speed + ": " + flight.longest + " ticks");
        }
    }
}
