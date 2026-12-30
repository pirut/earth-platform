package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the client lets go of and is refused, and that no column is lost over it. */
class FarRequestLinkTest {
    private final List<CubePayloads.FarForget> told = new ArrayList<>();
    private final Long2IntOpenHashMap requested = new Long2IntOpenHashMap(), standIns = new Long2IntOpenHashMap();
    private boolean serverForgets = true;
    private final FarRequestLink link = new FarRequestLink(() -> serverForgets, told::add);
    private final LongOpenHashSet meshed = new LongOpenHashSet();

    private void planned(int tick, long... wanted) {
        var want = new LongOpenHashSet(wanted);
        link.planned(requested, standIns, key -> !want.contains(key), key -> key == 9, key -> key != 8, tick, 200, meshed::add);
    }

    @Test void onlyWhatIsNoLongerWantedIsLetGo() {
        requested.put(1, 100);
        requested.put(2, 100);
        requested.put(3, -500);
        requested.put(9, 100);
        standIns.put(4, 100);
        standIns.put(1, 100);
        planned(110, 1, 3);
        assertEquals(new LongOpenHashSet(new long[] {1, 9}), new LongOpenHashSet(requested.keySet()), "3 waited too long, 9 has come and is not read yet");
        assertEquals(new LongOpenHashSet(new long[] {1}), new LongOpenHashSet(standIns.keySet()));
        assertEquals(1, told.size());
        assertEquals(new LongOpenHashSet(new long[] {2, 4}), new LongOpenHashSet(told.get(0).keys()), "3 is still wanted, and asked for again");
        planned(120, 1, 3);
        assertEquals(1, told.size(), "said once");
    }

    @Test void manyKeysGoInPacketsTheServerTakesAndNoneToOneThatDoesNotKnowThem() {
        for (long key = 100; key < 1700; key++) requested.put(key, 0);
        planned(1);
        assertEquals(List.of(512, 512, 512, 64), told.stream().map(packet -> packet.keys().length).toList());
        told.clear();
        serverForgets = false;
        requested.put(5, 0);
        planned(2);
        assertTrue(requested.isEmpty() && told.isEmpty());
    }

    @Test void aColumnGivenUpOnThatComesAnywayIsMeshedOnceItIsWantedAgain() {
        requested.put(1, 0);
        requested.put(2, 0);
        requested.put(8, 0);
        planned(10, 2);
        assertFalse(link.holdsBack(2));
        assertTrue(link.holdsBack(1));
        assertTrue(link.holdsBack(8));
        // Long after, when nothing else remembers it was given up on.
        planned(1000, 2);
        assertTrue(meshed.isEmpty());
        planned(1010, 1, 2, 8);
        assertArrayEquals(new long[] {1}, meshed.toLongArray(), "8 is held no more");
        meshed.clear();
        planned(1020, 1, 2, 8);
        assertTrue(meshed.isEmpty());
        assertFalse(link.holdsBack(1));
    }

    @Test void whatWasRefusedIsFreeToBeAskedForAgain() {
        for (long key : new long[] {1, 2, 9}) requested.put(key, 0);
        standIns.put(1, 0);
        standIns.put(2, 0);
        link.refused(new CubePayloads.FarRefused(new long[] {1, 9, 77}, new long[] {2}));
        link.readRefusals(requested, standIns, key -> key == 9);
        assertEquals(new LongOpenHashSet(new long[] {2, 9}), new LongOpenHashSet(requested.keySet()));
        assertEquals(new LongOpenHashSet(new long[] {1}), new LongOpenHashSet(standIns.keySet()), "a stand-in refused and a column refused are not the same");
        requested.put(1, 5);
        link.readRefusals(requested, standIns, key -> false);
        assertTrue(requested.containsKey(1), "a refusal is read once");
    }

    /** Turning and travelling while a view loads, there and back, leaves no column out, with either client. */
    @Test void noColumnIsMissingHoweverOftenTheViewChanges(@TempDir Path world) throws Exception {
        int detail = Far.detail();
        Far.detail(4);
        try {
            for (boolean linked : new boolean[] {true, false})
                try (var sim = new FarViewOrderSim(new SurfacePacketFixtures.Country(0) {
                    @Override public boolean farPreviews(int level) { return true; }
                }, world.resolve("linked-" + linked), 4, linked)) {
                    for (int i = 0; i < 12; i++) {
                        for (int t = 0; t < 7; t++) sim.tick();
                        if (i % 3 == 2) sim.look(i % 2 == 0 ? 1 : -1, 0);
                        else sim.teleport(i % 3 == 0 ? 90_000 : 0, 0);
                    }
                    for (int t = 0; t < 4000 && !whole(sim); t++) sim.tick();
                    assertTrue(whole(sim), "linked " + linked + " after " + sim.ticks + " ticks, " + sim.requested.size() + " still asked for");
                    assertTrue(!linked || sim.forgotten > 0, "precondition: something was let go");
                    for (var it = sim.unmeshed.iterator(); it.hasNext(); ) {
                        long key = it.nextLong();
                        assertFalse(Far.kept(key, sim.bx, sim.bz, Far.MIN_LEVEL, Far.hole(), Far.outer()), "kept without a mesh though it is in view");
                    }
                }
        } finally { Far.detail(detail); }
    }

    private static boolean whole(FarViewOrderSim sim) {
        boolean[] whole = {true};
        Far.around(sim.bx, sim.bz, key -> whole[0] &= sim.real.contains(key));
        return whole[0];
    }
}
