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
        late.topsCame(-1, -1, -4, 4, 10);
        late.meshing(key, states(), tops());
        assertTrue(due(late, 100).isEmpty());
        late.meshing(key, states(0), tops(0));
        late.topsCame(-1, -1, -4, 4, 200);
        late.forget(key);
        assertTrue(due(late, 300).isEmpty());
        late.meshing(key, states(), tops(0));
        late.topsCame(-1, -1, -4, 4, 400);
        assertEquals(LongArrayList.of(key), due(late, 420));
    }

    /** The client's way from cubes arriving to meshes, for flying over ground {@code HIGH} cubes high. */
    private static final class Flight {
        static final int HIGH = 4, VIEW = 8, WORKERS = 6, MESH_TICKS = 2;
        final boolean now;
        final LateNeighbours late = new LateNeighbours();
        final Set<Long> cubes = new HashSet<>(), columns = new HashSet<>();
        final Map<Long, Integer> without = new HashMap<>();
        final LongLinkedOpenHashSet dirty = new LongLinkedOpenHashSet();
        final Long2IntOpenHashMap since = new Long2IntOpenHashMap();
        final LongOpenHashSet lit = new LongOpenHashSet();
        int meshes, tick;

        Flight(boolean now) { this.now = now; }

        void dirty(long key) { if (cubes.contains(key) && dirty.add(key)) since.put(key, tick); }

        void tops(int x, int z) {
            if (!columns.add(CubeKey.column(x, z))) return;
            if (now) { late.topsCame(x, z, 0, HIGH - 1, tick); return; }
            for (int y = 0; y < HIGH; y++) for (int c = 0; c < 9; c++) {
                long key = CubeKey.pack(x + c % 3 - 1, y, z + c / 3 - 1);
                if (lit.contains(key)) dirty(key);
            }
        }

        void cube(int x, int y, int z) {
            cubes.add(CubeKey.pack(x, y, z));
            for (int c : new int[] {13, 4, 22, 10, 16, 12, 14}) dirty(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1));
            if (now) late.came(CubeKey.pack(x, y, z), tick);
        }

        boolean ready(long key) {
            int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
            for (int c : new int[] {4, 22, 10, 16, 12, 14}) if (!cubes.contains(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1))) return tick - since.get(key) >= 4;
            return true;
        }

        void tick() {
            tick++;
            if (now) late.tick(tick, this::dirty);
            int budget = WORKERS * 2;
            for (long key : dirty.toLongArray()) {
                if (budget == 0) break;
                if (!ready(key)) continue;
                budget--;
                dirty.remove(key);
                int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key), missing = 0;
                Object[] states = new Object[27];
                int[][] tops = new int[9][];
                for (int c = 0; c < 27; c++) {
                    if (cubes.contains(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1))) states[c] = ""; else missing |= 1 << c;
                    if (c < 9 && columns.contains(CubeKey.column(x + c % 3 - 1, z + c / 3 - 1))) tops[c] = new int[0];
                }
                without.put(key, missing);
                late.meshing(key, states, tops);
                lit.add(key);
                meshes++;
            }
        }

        /** Cubes whose last mesh was made without one that is there now. */
        int stale() {
            int stale = 0;
            for (var entry : without.entrySet()) {
                int x = CubeKey.x(entry.getKey()), y = CubeKey.y(entry.getKey()), z = CubeKey.z(entry.getKey());
                for (int c = 0; c < 27; c++) if ((entry.getValue() >> c & 1) != 0 && cubes.contains(CubeKey.pack(x + c % 3 - 1, y + c / 9 - 1, z + c / 3 % 3 - 1))) { stale++; break; }
            }
            return stale;
        }
    }

    /** Columns come the nearest first, a little out of order, each with its tops and then its cubes, {@code perTick} at a time. */
    private static Flight fly(boolean now, int perTick, double speed) {
        Flight flight = new Flight(now);
        Random random = new Random(7);
        ArrayDeque<Runnable> wire = new ArrayDeque<>();
        Set<Long> sent = new HashSet<>();
        for (int t = 0; t < 900; t++) {
            int at = t < 200 ? 0 : (int) Math.min((t - 200) * speed, 40);
            if (t % 5 == 0) {
                List<long[]> next = new ArrayList<>();
                for (int z = -Flight.VIEW; z <= Flight.VIEW; z++) for (int x = at - Flight.VIEW; x <= at + Flight.VIEW; x++)
                    if ((x - at) * (x - at) + z * z <= Flight.VIEW * Flight.VIEW && sent.add(CubeKey.column(x, z)))
                        next.add(new long[] {x, z, (x - at) * (x - at) + z * z + random.nextInt(12)});
                next.sort(Comparator.comparingLong(c -> c[2]));
                List<Runnable> cubes = new ArrayList<>();
                for (long[] c : next) for (int y = 0; y < Flight.HIGH; y++) {
                    int high = y;
                    cubes.add(() -> { flight.tops((int) c[0], (int) c[1]); flight.cube((int) c[0], high, (int) c[1]); });
                }
                // Generated cubes come as they are ready, not in the order they were asked for.
                for (int i = 0; i + 1 < cubes.size(); i++) java.util.Collections.swap(cubes, i, Math.min(cubes.size() - 1, i + random.nextInt(24)));
                wire.addAll(cubes);
            }
            for (int i = 0; i < perTick && !wire.isEmpty(); i++) wire.poll().run();
            flight.tick();
        }
        for (int t = 0; t < 200; t++) flight.tick();
        assertTrue(wire.isEmpty());
        return flight;
    }

    @Test void flyingCostsNoMoreMeshesAndLeavesNoneWithoutItsNeighbors() {
        for (int perTick : new int[] {4, 10, 40}) for (double speed : new double[] {0.1, 0.5}) {
            Flight before = fly(false, perTick, speed), now = fly(true, perTick, speed);
            System.out.printf("WATER %d cubes a tick, %.1f cubes flown a tick: %d cubes, %.2f meshes each before and %.2f now; stale at the end %d before, %d now%n",
                    perTick, speed, now.cubes.size(), before.meshes / (double) now.cubes.size(), now.meshes / (double) now.cubes.size(), before.stale(), now.stale());
            assertEquals(before.cubes, now.cubes);
            assertEquals(0, now.stale());
            assertTrue(now.meshes <= before.meshes * 1.1, perTick + " cubes a tick: " + now.meshes + " meshes, before " + before.meshes);
        }
    }
}
