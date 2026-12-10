package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The zoom patch's store (see {@link ZoomTileStore}), with strings standing in for meshes. */
class ZoomTileStoreTest {
    private static final long SECTION = 10, MESH = 100;
    private final List<String> freed = new ArrayList<>();

    private ZoomTileStore<String> store(long budget, int inFlight, int cap) {
        return new ZoomTileStore<>(new ZoomMemory(budget), freed::add, inFlight, cap, SECTION, MESH);
    }

    private static LongArrayList tiles(int... xs) {
        LongArrayList out = new LongArrayList();
        for (int x : xs) out.add(CubeKey.column(x, 0));
        return out;
    }

    /** Sources and meshes an ask whole: cubes 4 to 6. */
    private static void make(ZoomTileStore<String> store, ZoomTileStore.Ask ask, long now) {
        assertTrue(store.sourced(ask.column(), ask.revision(), ZoomTileData.Status.READY, 4, 6, false, now));
        for (int y = 4; y <= 6; y++) store.meshed(ask.column(), ask.revision(), y, "mesh " + y, 50, now);
    }

    @Test void aTileDrawsOnlyOnceEveryCubeOfItsRangeIsIn() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        ZoomTileStore.Ask ask = store.want(tiles(1), 0).get(0);
        assertTrue(store.sourced(ask.column(), ask.revision(), ZoomTileData.Status.READY, 4, 6, false, 0));
        assertFalse(store.meshed(ask.column(), ask.revision(), 4, "a", 50, 1));
        assertFalse(store.meshed(ask.column(), ask.revision(), 6, "c", 50, 1));
        // Two of three: its halo and its middle are not all in, so far terrain stays unmasked there.
        assertTrue(store.active().isEmpty());
        assertTrue(store.meshed(ask.column(), ask.revision(), 5, "b", 50, 1));
        assertEquals(1, store.active().size());
        assertEquals(0, store.inFlight());
    }

    @Test void aTileTheAimLeavesStopsDrawingButIsKeptForTheWayBack() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        make(store, store.want(tiles(1), 0).get(0), 0);
        assertEquals(1, store.active().size());
        assertTrue(store.want(tiles(), 1).isEmpty());
        assertTrue(store.active().isEmpty(), "retired: the mask just stops");
        assertTrue(freed.isEmpty(), "kept");
        // Zoomed back: drawn at once, nothing asked again.
        assertTrue(store.want(tiles(1), 2).isEmpty());
        assertEquals(1, store.active().size());
    }

    @Test void tilesInFlightAreNeverAskedTwiceAndTheCapHolds() {
        ZoomTileStore<String> store = store(1 << 20, 2, 12);
        assertEquals(2, store.want(tiles(1, 2, 3), 0).size());
        assertEquals(2, store.inFlight());
        assertTrue(store.want(tiles(1, 2, 3), 1).isEmpty(), "two still in flight");
    }

    @Test void aResultForAnAskSinceDroppedIsThrownAway() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        ZoomTileStore.Ask first = store.want(tiles(1), 0).get(0);
        assertTrue(store.sourced(first.column(), first.revision(), ZoomTileData.Status.READY, 4, 6, false, 0));
        store.meshed(first.column(), first.revision(), 4, "old 4", 50, 0);
        // The tile goes (unwanted, and its memory needed), then is wanted again: a new ask, a new revision.
        store.want(tiles(), 1);
        store.evictUnwanted(Long.MAX_VALUE / 4);
        assertTrue(freed.contains("old 4"));
        ZoomTileStore.Ask second = store.want(tiles(1), 2).get(0);
        assertTrue(second.revision() > first.revision());
        assertFalse(store.sourced(first.column(), first.revision(), ZoomTileData.Status.READY, 4, 6, false, 2), "stale source");
        assertFalse(store.meshed(first.column(), first.revision(), 5, "old 5", 50, 2), "stale mesh");
        assertTrue(freed.contains("old 5"), "a stale mesh is freed");
        make(store, second, 3);
        assertEquals(1, store.active().size());
        assertEquals(List.of("mesh 4", "mesh 5", "mesh 6"), store.active().get(0).live.meshes);
    }

    @Test void aRefreshDrawsTheOldMakingUntilTheNewOneIsIn() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        make(store, store.want(tiles(1), 0).get(0), 0);
        store.refresh(CubeKey.column(1, 0));
        ZoomTileStore.Ask again = store.want(tiles(1), 1).get(0);
        assertTrue(store.sourced(again.column(), again.revision(), ZoomTileData.Status.READY, 4, 6, false, 1));
        store.meshed(again.column(), again.revision(), 4, "new 4", 50, 1);
        assertEquals(1, store.active().size(), "the old making draws on: no hole");
        assertEquals("mesh 4", store.active().get(0).live.meshes.get(0));
        store.meshed(again.column(), again.revision(), 5, "new 5", 50, 1);
        store.meshed(again.column(), again.revision(), 6, "new 6", 50, 1);
        assertEquals("new 4", store.active().get(0).live.meshes.get(0));
        assertTrue(freed.containsAll(List.of("mesh 4", "mesh 5", "mesh 6")));
    }

    @Test void memoryIsReservedBeforeAskingAndUnwantedTilesGoFirst() {
        // A tile reserves 2 cubes x (9 decoded + 1 mesh) = 2 x 190 while made; 420 holds one at a time.
        ZoomTileStore<String> store = store(420, 8, 2);
        assertEquals(380, store.estimate(2));
        List<ZoomTileStore.Ask> asks = store.want(tiles(1, 2), 0);
        assertEquals(1, asks.size(), "only one fits");
        ZoomTileStore.Ask one = asks.get(0);
        assertTrue(store.sourced(one.column(), one.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        assertTrue(store.meshed(one.column(), one.revision(), 4, "one", 40, 0));
        // Its reservation became 40 bytes of meshes: the second fits now.
        assertEquals(1, store.want(tiles(1, 2), 1).size());
    }

    @Test void anUnwantedTileGivesWayToAWantedOneLongestUnseenFirst() {
        ZoomTileStore<String> store = store(700, 8, 2);
        ZoomTileStore.Ask a = store.want(tiles(1), 0).get(0);
        store.sourced(a.column(), a.revision(), ZoomTileData.Status.READY, 4, 4, false, 0);
        store.meshed(a.column(), a.revision(), 4, "a", 200, 0);
        ZoomTileStore.Ask b = store.want(tiles(2), 1).get(0);
        store.sourced(b.column(), b.revision(), ZoomTileData.Status.READY, 4, 4, false, 1);
        store.meshed(b.column(), b.revision(), 4, "b", 200, 1);
        // Both unwanted now, 400 of 700 held: a third tile's 380 needs one to go, the one unseen longer.
        assertEquals(1, store.want(tiles(3), 2).size());
        assertEquals(List.of("a"), freed);
        assertNull(store.tile(CubeKey.column(1, 0)));
        assertNotNull(store.tile(CubeKey.column(2, 0)));
    }

    @Test void aWantedTileIsNeverEvicted() {
        ZoomTileStore<String> store = store(400, 8, 2);
        ZoomTileStore.Ask a = store.want(tiles(1), 0).get(0);
        store.sourced(a.column(), a.revision(), ZoomTileData.Status.READY, 4, 4, false, 0);
        store.meshed(a.column(), a.revision(), 4, "a", 300, 0);
        assertTrue(store.want(tiles(1, 2), 1).isEmpty(), "no room, and the drawn tile stays");
        assertTrue(freed.isEmpty());
        assertEquals(1, store.active().size());
    }

    @Test void aTileTooTallWaitsBeforeItIsAskedAgain() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        ZoomTileStore.Ask ask = store.want(tiles(1), 0).get(0);
        assertFalse(store.sourced(ask.column(), ask.revision(), ZoomTileData.Status.TALL, 0, -1, false, 0));
        assertEquals(0, store.inFlight());
        assertTrue(store.want(tiles(1), 1).isEmpty());
        assertEquals(1, store.want(tiles(1), ZoomTileStore.TALL_RETRY).size());
    }

    @Test void clearingFreesEverything() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        make(store, store.want(tiles(1), 0).get(0), 0);
        store.want(tiles(2), 1);
        store.clear();
        assertEquals(0, store.size());
        assertEquals(0, store.inFlight());
        assertEquals(3, freed.size());
    }

    @Test void aFailedMeshCancelsBuildKeepsPreviousOrLodAndRetriesLater() {
        ZoomMemory memory = new ZoomMemory(1 << 20);
        ZoomTileStore<String> store = new ZoomTileStore<>(memory, freed::add, 4, 12, SECTION, MESH);
        // First build fails mid-way after cube 4 uploaded: tile stays LOD, cube 4 freed, reservation released.
        ZoomTileStore.Ask first = store.want(tiles(1), 0).get(0);
        assertTrue(store.sourced(first.column(), first.revision(), ZoomTileData.Status.READY, 4, 5, false, 0));
        assertFalse(store.meshed(first.column(), first.revision(), 4, "partial 4", 50, 0));
        store.fail(first.column(), first.revision(), 1);
        assertTrue(store.active().isEmpty(), "stays LOD, no hole");
        assertEquals(0, store.inFlight());
        assertEquals(0, memory.used());
        assertEquals(0, memory.reserved());
        assertEquals(List.of("partial 4"), freed);
        assertTrue(store.want(tiles(1), 2).isEmpty(), "backs off before retry");

        // After retry delay, it succeeds; then a refresh fails and keeps the previous live version drawn.
        ZoomTileStore.Ask retry = store.want(tiles(1), 1 + ZoomTileStore.FAILED_RETRY).get(0);
        make(store, retry, 1 + ZoomTileStore.FAILED_RETRY);
        assertEquals(1, store.active().size());
        freed.clear();
        store.refresh(CubeKey.column(1, 0));
        ZoomTileStore.Ask refresh = store.want(tiles(1), 500).get(0);
        assertTrue(store.sourced(refresh.column(), refresh.revision(), ZoomTileData.Status.READY, 4, 5, false, 500));
        assertFalse(store.meshed(refresh.column(), refresh.revision(), 4, "refresh 4", 50, 500));
        store.fail(refresh.column(), refresh.revision(), 501);
        assertEquals(1, store.active().size(), "previous live version kept");
        assertEquals("mesh 4", store.active().get(0).live.meshes.get(0));
        assertEquals(List.of("refresh 4"), freed);
        assertEquals(0, store.inFlight());
        assertEquals(0, memory.reserved());
    }

    @Test void actualMeshBytesCannotExceedTheMemoryBudget() {
        // Budget 420; estimate(2) = 380, estimate(1) = 190.
        ZoomMemory memory = new ZoomMemory(420);
        ZoomTileStore<String> store = new ZoomTileStore<>(memory, freed::add, 4, 2, SECTION, MESH);
        ZoomTileStore.Ask ask = store.want(tiles(1), 0).get(0);
        assertTrue(store.sourced(ask.column(), ask.revision(), ZoomTileData.Status.READY, 4, 5, false, 0));
        // Cube 4 fits (200 bytes: trades 100 mesh reserve, +100 extra -> 480 > 420 -> rejected!).
        assertFalse(store.admit(ask.column(), ask.revision(), 4, 200, 0), "rejected before upload");
        assertEquals(0, store.inFlight());
        assertEquals(0, memory.used());
        assertEquals(0, memory.reserved());
        assertTrue(store.active().isEmpty(), "stays LOD");

        // Direct meshed() call also enforces budget and frees partial cubes.
        ZoomTileStore.Ask again = store.want(tiles(1), ZoomTileStore.FAILED_RETRY).get(0);
        assertTrue(store.sourced(again.column(), again.revision(), ZoomTileData.Status.READY, 4, 5, false, ZoomTileStore.FAILED_RETRY));
        assertFalse(store.meshed(again.column(), again.revision(), 4, "ok 4", 100, ZoomTileStore.FAILED_RETRY));
        assertFalse(store.meshed(again.column(), again.revision(), 5, "huge 5", 350, ZoomTileStore.FAILED_RETRY), "100 + 350 = 450 > 420");
        assertTrue(store.active().isEmpty());
        assertTrue(freed.containsAll(List.of("ok 4", "huge 5")));
        assertEquals(0, memory.used());
        assertEquals(0, memory.reserved());
        assertEquals(0, store.inFlight());
    }

    @Test void oversizedCubeEvictsUnwantedTilesToFitWithinBudget() {
        ZoomMemory memory = new ZoomMemory(500);
        ZoomTileStore<String> store = new ZoomTileStore<>(memory, freed::add, 4, 1, SECTION, MESH);
        ZoomTileStore.Ask a = store.want(tiles(1), 0).get(0);
        assertTrue(store.sourced(a.column(), a.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
        assertTrue(store.meshed(a.column(), a.revision(), 4, "a", 250, 0));
        // Tile 1 is now unwanted; tile 2 reserves 190 (250 + 190 = 440 <= 500), then needs 300 real bytes -> evicts tile 1.
        ZoomTileStore.Ask b = store.want(tiles(2), 1).get(0);
        assertTrue(store.sourced(b.column(), b.revision(), ZoomTileData.Status.READY, 4, 4, false, 1));
        assertTrue(store.admit(b.column(), b.revision(), 4, 300, 1));
        assertTrue(store.meshed(b.column(), b.revision(), 4, "b", 300, 1));
        assertEquals(List.of("a"), freed);
        assertEquals(300, memory.used());
        assertEquals(0, memory.reserved());
        assertTrue(memory.used() + memory.reserved() <= memory.budget());
    }

    @Test void wantedAndActiveSetsNeverExceedMaxWanted() {
        ZoomTileStore<String> store = new ZoomTileStore<>(new ZoomMemory(1 << 20), freed::add, 100, 1, SECTION, MESH, ZoomMask.MAX);
        LongArrayList many = new LongArrayList();
        for (int i = 0; i < 100; i++) many.add(CubeKey.column(i, 0));
        List<ZoomTileStore.Ask> asks = store.want(many, 0);
        assertEquals(ZoomMask.MAX, store.wanted().size());
        assertEquals(ZoomMask.MAX, asks.size());
        for (ZoomTileStore.Ask ask : asks) {
            assertTrue(store.sourced(ask.column(), ask.revision(), ZoomTileData.Status.READY, 4, 4, false, 0));
            assertTrue(store.meshed(ask.column(), ask.revision(), 4, "m", 10, 0));
        }
        assertEquals(ZoomMask.MAX, store.active().size());
    }

    @Test void wholeReadyCountsWantedMinusTall() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        assertFalse(store.wholeReady(), "empty");
        List<ZoomTileStore.Ask> asks = store.want(tiles(1, 2, 3), 0);
        make(store, asks.get(0), 0);
        assertFalse(store.wholeReady(), "two still building");
        // Tile 2 is TALL, tile 3 still building: not ready yet.
        assertFalse(store.sourced(asks.get(1).column(), asks.get(1).revision(), ZoomTileData.Status.TALL, 0, -1, false, 0));
        assertFalse(store.wholeReady());
        // Tile 3 finishes -> 2 active + 1 TALL == 3 wanted -> ready!
        make(store, asks.get(2), 0);
        assertTrue(store.wholeReady());
        // All-TALL patch is never "whole ready".
        List<ZoomTileStore.Ask> onlyTall = store.want(tiles(10), 1);
        assertFalse(store.sourced(onlyTall.get(0).column(), onlyTall.get(0).revision(), ZoomTileData.Status.TALL, 0, -1, false, 1));
        assertFalse(store.wholeReady());
    }

    @Test void serverDrivenTileRefreshesFlickerFreeOnHigherRevision() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        long col = CubeKey.column(10, 20);
        store.wantServerDriven(new LongArrayList(new long[] {col}), 1);

        // Revision 1 arrives and activates.
        long local1 = store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 4, false, 1);
        assertTrue(local1 > 0);
        assertTrue(store.meshed(col, local1, 4, "rev1", 100, 1));
        assertEquals(1, store.active().size());
        assertEquals("rev1", store.active().get(0).live.meshes.get(0));

        // Duplicate revision 1 is ignored.
        assertEquals(0L, store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 4, false, 2));

        // Live edit pushes revision 2: rev 1 stays drawn while rev 2 builds, then swaps atomically.
        long local2 = store.acceptServerTile(col, 2L, ZoomTileData.Status.READY, 4, 4, false, 3);
        assertTrue(local2 > local1);
        assertEquals("rev1", store.active().get(0).live.meshes.get(0), "old revision draws flicker-free during rebuild");
        assertTrue(store.meshed(col, local2, 4, "rev2", 100, 4));
        assertEquals("rev2", store.active().get(0).live.meshes.get(0));
        assertTrue(freed.contains("rev1"), "superseded mesh freed after swap");
    }

    @Test void serverTallOrInvalidatedTileImmediatelyRetiresStaleLiveMeshAndFreesGpuMemory() {
        ZoomMemory memory = new ZoomMemory(1 << 20);
        ZoomTileStore<String> store = new ZoomTileStore<>(memory, freed::add, 4, 12, SECTION, MESH);
        long col = CubeKey.column(11, 22);
        store.wantServerDriven(new LongArrayList(new long[] {col}), 1);

        // Revision 1 becomes live.
        long local1 = store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 4, false, 1);
        assertTrue(store.meshed(col, local1, 4, "live-rev1", 200, 1));
        assertEquals(1, store.active().size());
        assertEquals(200, memory.used());

        // Server sends STATUS_TALL at revision 2 (e.g. tall build placed): stale live mesh MUST retire immediately!
        assertEquals(0L, store.acceptServerTile(col, 2L, ZoomTileData.Status.TALL, 0, -1, false, 2));
        assertTrue(store.active().isEmpty(), "TALL must immediately retire stale live mesh so LOD shows");
        assertEquals(0, memory.used(), "retired live mesh GPU bytes freed");
        assertTrue(freed.contains("live-rev1"));
        // Stale duplicate revision 2 ignored
        assertEquals(0L, store.acceptServerTile(col, 2L, ZoomTileData.Status.READY, 4, 4, false, 3));

        // Revision 3 becomes live, then STATUS_INVALIDATED at revision 4 retires it immediately.
        freed.clear();
        long local3 = store.acceptServerTile(col, 3L, ZoomTileData.Status.READY, 4, 4, false, 4);
        assertTrue(store.meshed(col, local3, 4, "live-rev3", 200, 4));
        assertEquals(1, store.active().size());

        store.retireServerTile(col, 4L, 5);
        assertTrue(store.active().isEmpty(), "STATUS_INVALIDATED immediately retires stale live mesh");
        assertEquals(0, memory.used());
        assertTrue(freed.contains("live-rev3"));

        // Higher revision 5 rebuilds cleanly afterwards.
        long local5 = store.acceptServerTile(col, 5L, ZoomTileData.Status.READY, 4, 4, false, 6);
        assertTrue(local5 > local3);
        assertTrue(store.meshed(col, local5, 4, "live-rev5", 200, 6));
        assertEquals(1, store.active().size());
    }

    @Test void aTransientFailedStatusDoesNotRefuseTheReadyRetryAtTheSameRevision() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        long col = CubeKey.column(3, 4);
        store.wantServerDriven(new LongArrayList(new long[] {col}), 1);
        assertEquals(0L, store.acceptServerTile(col, 7L, ZoomTileData.Status.FAILED, 0, -1, false, 1));
        assertEquals(-1L, store.heldServerRevision(col), "FAILED retires nothing");
        long local = store.acceptServerTile(col, 7L, ZoomTileData.Status.READY, 4, 4, false, 2);
        assertTrue(local > 0, "the server's READY retry at the same revision is taken");
        assertTrue(store.meshed(col, local, 4, "m", 10, 2));
        assertEquals(7L, store.heldServerRevision(col));
        // TALL, by contrast, is terminal for its revision.
        assertEquals(0L, store.acceptServerTile(col, 8L, ZoomTileData.Status.TALL, 0, -1, false, 3));
        assertEquals(0L, store.acceptServerTile(col, 8L, ZoomTileData.Status.READY, 4, 4, false, 4));
        assertEquals(8L, store.heldServerRevision(col));
    }

    @Test void serverPushedTilesHonourTheInFlightCap() {
        ZoomTileStore<String> store = store(1 << 20, 2, 12);
        long a = CubeKey.column(1, 0), b = CubeKey.column(2, 0), c = CubeKey.column(3, 0);
        store.wantServerDriven(new LongArrayList(new long[] {a, b, c}), 1);
        long la = store.acceptServerTile(a, 1L, ZoomTileData.Status.READY, 4, 4, false, 1);
        assertTrue(la > 0);
        assertTrue(store.acceptServerTile(b, 1L, ZoomTileData.Status.READY, 4, 4, false, 1) > 0);
        assertEquals(2, store.inFlight());
        assertEquals(0L, store.acceptServerTile(c, 1L, ZoomTileData.Status.READY, 4, 4, false, 1), "cap reached");
        assertEquals(2, store.inFlight());
        // A newer revision for a tile already building replaces its own slot, never passing the cap.
        assertTrue(store.acceptServerTile(a, 2L, ZoomTileData.Status.READY, 4, 4, false, 2) > 0);
        assertEquals(2, store.inFlight());
        // Once a build lands, the slot frees.
        assertTrue(store.meshed(b, store.tile(b).building.revision, 4, "b", 10, 3));
        assertEquals(1, store.inFlight());
        assertTrue(store.acceptServerTile(c, 1L, ZoomTileData.Status.READY, 4, 4, false, 3) > 0);
    }

    @Test void aGpuCommitFailureIsReportedAsFailedAndKeepsTheLiveRevision() {
        ZoomMemory memory = new ZoomMemory(1000);
        ZoomTileStore<String> store = new ZoomTileStore<>(memory, freed::add, 4, 12, SECTION, MESH);
        long col = CubeKey.column(5, 5);
        store.wantServerDriven(new LongArrayList(new long[] {col}), 1);
        long local1 = store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, 4, 5, false, 1);
        assertEquals(ZoomTileStore.MeshOutcome.PARTIAL, store.meshedOutcome(col, local1, 4, "r1-4", 50, 0L, 1));
        assertEquals(ZoomTileStore.MeshOutcome.COMPLETE, store.meshedOutcome(col, local1, 5, "r1-5", 50, 0L, 1));
        long local2 = store.acceptServerTile(col, 2L, ZoomTileData.Status.READY, 4, 5, false, 2);
        assertTrue(local2 > local1);
        assertEquals(ZoomTileStore.MeshOutcome.FAILED, store.meshedOutcome(col, local2, 4, "huge", 1L << 30, 0L, 2));
        assertTrue(freed.contains("huge"));
        assertEquals(1, store.active().size(), "rev 1 keeps drawing");
        assertEquals("r1-4", store.active().get(0).live.meshes.get(0));
        assertEquals(0, store.inFlight());
        assertEquals(1L, store.heldServerRevision(col), "rev 2 is not held, so a retry for it is not suppressed");
        // A late cube for the cancelled build is merely stale, not another failure.
        assertEquals(ZoomTileStore.MeshOutcome.STALE, store.meshedOutcome(col, local2, 5, "late", 10, 0L, 3));
        assertTrue(freed.contains("late"));
        // And the server's rev 2 is taken again.
        assertTrue(store.acceptServerTile(col, 2L, ZoomTileData.Status.READY, 4, 5, false, 4) > 0);
    }

    @Test void anInvalidatedRevisionIsStillTakenWhenRemadeAtTheSameRevision() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        long col = CubeKey.column(6, 6);
        store.wantServerDriven(new LongArrayList(new long[] {col}), 1);
        long local1 = store.acceptServerTile(col, 3L, ZoomTileData.Status.READY, 4, 4, false, 1);
        assertTrue(store.meshed(col, local1, 4, "r3", 10, 1));
        store.retireServerTile(col, 4L, 2);
        assertTrue(store.active().isEmpty());
        assertEquals(0L, store.acceptServerTile(col, 3L, ZoomTileData.Status.READY, 4, 4, false, 3), "below the invalidated revision");
        long local4 = store.acceptServerTile(col, 4L, ZoomTileData.Status.READY, 4, 4, false, 3);
        assertTrue(local4 > 0, "READY at the invalidated revision is taken");
        assertTrue(store.meshed(col, local4, 4, "r4", 10, 3));
        assertEquals(1, store.active().size());
    }

    @Test void anImpossibleServerHeightIsRefused() {
        ZoomTileStore<String> store = store(1 << 20, 4, 12);
        long col = CubeKey.column(7, 7);
        store.wantServerDriven(new LongArrayList(new long[] {col}), 1);
        assertEquals(0L, store.acceptServerTile(col, 1L, ZoomTileData.Status.READY, Integer.MIN_VALUE, Integer.MAX_VALUE, false, 1));
        assertEquals(0, store.inFlight());
    }
}
