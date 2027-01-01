package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a far server sends to whom and in what order, through a player's own requests, cancels, turns and leaving. */
class FarServerSendTest {
    /** Land that can be held up while it is made, made to fail, and changed. */
    private static final class Land extends SurfacePacketFixtures.Country {
        /** Holds a column up before its ground is read, after it was, and a stand-in. */
        volatile CountDownLatch hold, holdMade, holdStandIns;
        /** Holds up the stand-ins of the coarsest level's columns 20 to 59 east: an edge whose downloads do not come. */
        volatile CountDownLatch holdEdge;
        volatile boolean missing;
        /** Whether the missing data is behind other failures, as it is when it comes off another thread. */
        volatile boolean wrapped;
        /** Takes a millisecond over each column, so that some wait while others are made. */
        volatile boolean slow;
        /** Takes a little, by chance, before and after a column's ground is read. */
        volatile boolean uneven;
        private void uneven() { if (uneven) java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.ThreadLocalRandom.current().nextInt(400_000)); }
        volatile int raised;
        /** Blocks of water over all of it, if any. */
        volatile int sunk;
        final AtomicInteger failures = new AtomicInteger(), started = new AtomicInteger();
        Land() { super(0); }
        @Override protected void ground(int x, int z, int[] out) {
            super.ground(x, z, out);
            out[0] += raised;
            if (sunk > 0) out[0] = (out[1] = seaLevel()) - sunk;
        }
        @Override public boolean farPreviews(int level) { return true; }
        private RuntimeException failure() {
            if (!missing) return new IllegalStateException("made to fail");
            var none = new MissingTerrainException("made to fail");
            return wrapped ? new java.util.concurrent.CompletionException(new IllegalStateException(none)) : none;
        }
        private static void await(CountDownLatch latch) {
            if (latch != null) try { latch.await(60, TimeUnit.SECONDS); } catch (InterruptedException closing) { Thread.currentThread().interrupt(); }
        }
        @Override public void farPreview(int level, int columnX, int columnZ, FarColumn out) {
            await(holdStandIns);
            if (level == Far.MAX_LEVEL && columnX > 20 && columnX < 60) await(holdEdge);
            super.farColumnCompact(level, columnX, columnZ, out);
        }
        @Override public void farColumnCompact(int level, int columnX, int columnZ, FarColumn out) {
            // Which one fails is settled as it starts.
            boolean fails = failures.getAndUpdate(left -> Math.max(0, left - 1)) > 0;
            CountDownLatch before = hold, after = holdMade;
            started.incrementAndGet();
            await(before);
            if (slow) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            if (fails) throw failure();
            uneven();
            super.farColumnCompact(level, columnX, columnZ, out);
            uneven();
            await(after);
        }
    }

    private final Land land = new Land();
    private CubeStorage storage;
    private FarServer server;

    @BeforeEach void open(@TempDir Path world) throws Exception {
        var biomes = SurfacePacketFixtures.biomes();
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(land, storage, new CubeCodec(biomes), biomes);
        server.settle();
    }

    @AfterEach void close() throws Exception {
        for (CountDownLatch held : new CountDownLatch[] {land.hold, land.holdMade, land.holdStandIns, land.holdEdge}) if (held != null) held.countDown();
        server.close();
        storage.close();
    }

    private static long key(int i) { return Far.key(5, i % 64 - 32, i / 64 - 32); }
    private static long[] keys(int from, int to) {
        long[] out = new long[to - from];
        for (int i = from; i < to; i++) out[i - from] = key(i);
        return out;
    }
    private static List<Long> list(long... keys) { return Arrays.stream(keys).boxed().toList(); }
    private void ask(FakeViewer viewer, long[] keys) {
        for (int from = 0; from < keys.length; from += 512) server.request(viewer, Arrays.copyOfRange(keys, from, Math.min(keys.length, from + 512)));
    }
    private void planAgain(FakeViewer viewer) { server.request(viewer, new long[0]); }
    private void made() throws InterruptedException { FakeViewer.settle(server); }

    /** A tick for these players, and what the first was sent in it. */
    private List<CustomPacketPayload> tick(FakeViewer... viewers) {
        server.tick(List.of(viewers));
        return viewers[0].take();
    }
    private static List<Long> columns(List<CustomPacketPayload> packets) {
        List<Long> out = new ArrayList<>();
        for (var packet : packets) if (packet instanceof CubePayloads.FarColumnData column && !column.preview()) out.add(column.key());
        return out;
    }
    private static List<CubePayloads.FarRefused> refusals(List<CustomPacketPayload> packets) {
        return packets.stream().filter(CubePayloads.FarRefused.class::isInstance).map(CubePayloads.FarRefused.class::cast).toList();
    }
    private int count(String name) { return ((AtomicInteger) FakeViewer.get(FarServer.class, name, server)).get(); }
    /** The workers have nothing left to do, and neither count was thrown off. */
    private void idle() throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; !FakeViewer.idle(server); Thread.sleep(1))
            assertTrue(System.nanoTime() < end, "still at work: " + FakeViewer.pools(server));
        assertEquals(0, count("waitingColumns"));
        assertEquals(0, count("waitingJobs"));
    }
    private void started(int most) throws InterruptedException { while (land.started.get() < most) Thread.sleep(1); }
    /** How many stand-ins a player waits for. */
    private int standIns(FakeViewer viewer) {
        Object session = ((java.util.Map<?, ?>) FakeViewer.get(FarServer.class, "sessions", server)).get(viewer.getUUID());
        return ((java.util.Map<?, ?>) FakeViewer.get(session.getClass(), "standIns", session)).size();
    }

    @Test void whatIsLookedAtNowGoesBeforeWhatWasFinishedForTheViewBefore() throws Exception {
        for (int round = 0; round < 2; round++) {
            // The second time everything is at hand at once, and the order is the same.
            FakeViewer viewer = FakeViewer.at(0, 0, true);
            viewer.writable(false);
            ask(viewer, keys(0, 8));
            made();
            assertEquals(List.of(), columns(tick(viewer)), "the connection is full");
            planAgain(viewer);
            ask(viewer, new long[] {key(20), key(21), key(6), key(22)});
            ask(viewer, new long[] {key(23)});
            made();
            viewer.writable(true);
            assertEquals(list(key(20), key(21), key(6), key(22), key(23), key(0), key(1), key(2), key(3), key(4), key(5), key(7)), columns(tick(viewer)));
            assertEquals(0, server.waiting(viewer.getUUID()));
        }
    }

    @Test void aClientThatNeverSpeaksOfPlansGetsTheOrderItAskedInAndNoNewPackets() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.knowsRefusals(false);
        ask(viewer, keys(0, 40));
        ask(viewer, keys(0, 40));
        made();
        assertEquals(list(keys(0, 40)), columns(tick(viewer)));
        server.requestPreviews(viewer, keys(0, 1));
        assertEquals(List.of(), tick(viewer), "a stand-in refused, which it cannot be told");
    }

    @Test void aCancelThatRacesTheColumnBeingFinished() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        // Made, and the server's tick has not taken it in yet.
        ask(viewer, keys(0, 2));
        made();
        server.forget(viewer, keys(0, 1));
        assertEquals(list(key(1)), columns(tick(viewer)));
        // Finished and waiting for the connection.
        viewer.writable(false);
        ask(viewer, keys(2, 4));
        made();
        tick(viewer);
        server.forget(viewer, keys(2, 3));
        viewer.writable(true);
        assertEquals(list(key(3)), columns(tick(viewer)));
        // Sent already: nothing is left to cancel, and it can be asked for again.
        server.forget(viewer, keys(3, 4));
        ask(viewer, new long[] {key(3), key(0), key(2)});
        made();
        assertEquals(list(key(3), key(0), key(2)), columns(tick(viewer)));
        assertEquals(0, server.waiting(viewer.getUUID()));
    }

    @Test void aColumnLetGoAndAskedForAgainWhileItIsMadeComesOnce() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        land.hold = new CountDownLatch(1);
        ask(viewer, keys(0, 1));
        while (land.started.get() == 0) Thread.sleep(1);
        server.forget(viewer, keys(0, 1));
        assertEquals(0, server.waiting(viewer.getUUID()));
        ask(viewer, keys(0, 1));
        land.hold.countDown();
        made();
        List<Long> sent = new ArrayList<>(columns(tick(viewer)));
        sent.addAll(columns(tick(viewer)));
        assertEquals(list(key(0)), sent);
    }

    @Test void oneOfTwoPlayersLettingGoOrFailingLeavesTheOthersColumnAlone() throws Exception {
        FakeViewer first = FakeViewer.at(0, 0, true), second = FakeViewer.at(0, 0, true);
        land.hold = new CountDownLatch(1);
        ask(first, keys(0, 30));
        ask(second, keys(0, 30));
        while (land.started.get() == 0) Thread.sleep(1);
        server.forget(first, keys(0, 30));
        land.hold.countDown();
        made();
        assertEquals(List.of(), columns(tick(first, second)));
        assertEquals(list(keys(0, 30)), columns(second.take()));
        idle();
        // One player's make of a column fails; the other has its own.
        land.hold = null;
        land.failures.set(1);
        ask(first, keys(40, 41));
        ask(second, keys(40, 41));
        made();
        server.tick(List.of(first, second));
        assertEquals(1, columns(first.take()).size() + columns(second.take()).size(), "one failed, and the other came all the same");
        assertEquals(0, server.waiting(first.getUUID()) + server.waiting(second.getUUID()));
    }

    @Test void leavingInTheMiddleFreesTheWorkersForWhoStays() throws Exception {
        FakeViewer leaves = FakeViewer.at(0, 0, true), stays = FakeViewer.at(0, 0, true);
        land.hold = new CountDownLatch(1);
        ask(leaves, keys(0, 2000));
        server.forget(leaves, keys(1000, 1500));
        ask(stays, keys(3000, 3010));
        server.tick(List.of(stays));
        // Said by a connection already gone: nothing to do, and no session is started for it.
        server.forget(leaves, keys(0, 10));
        assertEquals(0, server.waiting(leaves.getUUID()));
        land.hold.countDown();
        made();
        assertTrue(land.started.get() < 200, "the columns of who left are not made: " + land.started.get());
        assertEquals(list(keys(3000, 3010)), columns(tick(stays)));
        assertEquals(List.of(), columns(leaves.take()));
        idle();
    }

    @Test void aFullQueueMakesRoomForANewPlanAndSaysWhatItLetGo() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        ask(viewer, keys(0, FarServer.QUEUED));
        ask(viewer, new long[] {Far.key(6, 1, 1)});
        assertEquals(FarServer.QUEUED, server.waiting(viewer.getUUID()));
        planAgain(viewer);
        ask(viewer, new long[] {Far.key(6, 2, 2), Far.key(6, 3, 3)});
        assertEquals(FarServer.QUEUED, server.waiting(viewer.getUUID()));
        made();
        viewer.writable(true);
        var packets = tick(viewer);
        var told = refusals(packets);
        assertEquals(1, told.size(), "one packet a tick");
        assertEquals(list(Far.key(6, 1, 1), key(FarServer.QUEUED - 1), key(FarServer.QUEUED - 2)), list(told.get(0).keys()),
                "the one over the limit in its own plan, then the old plan's last");
        assertEquals(list(Far.key(6, 2, 2), Far.key(6, 3, 3), key(0)), columns(packets).subList(0, 3));
        assertEquals(List.of(), refusals(tick(viewer)));
        // There is room now for one refused before.
        viewer.writable(false);
        planAgain(viewer);
        ask(viewer, new long[] {Far.key(6, 1, 1)});
        made();
        tick(viewer);
        viewer.writable(true);
        assertEquals(Far.key(6, 1, 1), columns(tick(viewer)).get(0));
    }

    @Test void aHostileClientCannotPileUpWork() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        land.hold = new CountDownLatch(1);
        long[] some = keys(0, 512);
        for (int i = 0; i < 2000; i++) {
            server.request(viewer, some);
            server.forget(viewer, some);
        }
        int jobs = FakeViewer.pools(server).get(0).getQueue().size() + FakeViewer.pools(server).get(0).getActiveCount();
        assertTrue(jobs <= 512 + FarServer.MOST_WORKERS, jobs + " jobs for 512 columns");
        // The keys it may send are used up: what it asks for is refused, until time has passed.
        assertEquals(0, server.waiting(viewer.getUUID()));
        var told = refusals(tick(viewer));
        assertEquals(1, told.size());
        assertEquals(512, told.get(0).keys().length);
        server.request(viewer, some);
        assertEquals(512, server.waiting(viewer.getUUID()), "a tick lets it ask again");
        // Nonsense: levels there are not, places out of reach.
        server.forget(viewer, new long[] {FarSchedule.NONE, 15L << 60, Long.MAX_VALUE, Far.key(1, 1 << 28, 0)});
        server.request(viewer, new long[] {FarSchedule.NONE, 15L << 60, Far.key(1, 1 << 28, 0)});
        assertEquals(512, server.waiting(viewer.getUUID()));
        land.hold.countDown();
        made();
        List<Long> sent = new ArrayList<>();
        while (server.waiting(viewer.getUUID()) > 0) sent.addAll(columns(tick(viewer)));
        assertEquals(list(some), sent);
        idle();
    }

    @Test void anEditShowsWhileAViewIsBeingSentAndTheViewKeepsMostOfTheTick() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long[] seen = new long[64];
        for (int i = 0; i < 64; i++) seen[i] = Far.key(4, i % 8, i / 8);
        ask(viewer, seen);
        made();
        while (server.waiting(viewer.getUUID()) > 0) tick(viewer);
        viewer.take();
        // Thousands of columns to send, and then everything seen is built on.
        viewer.writable(false);
        ask(viewer, keys(0, 3000));
        made();
        land.raised = 64;
        for (int z = 0; z < 8; z++) for (int x = 0; x < 8; x++) server.edited(x * 16, z * 16);
        tick(viewer);
        made();
        viewer.writable(true);
        var packets = tick(viewer);
        var edited = new java.util.HashSet<Long>();
        int editBytes = 0, viewBytes = 0;
        boolean viewBegun = false;
        for (var packet : packets) if (packet instanceof CubePayloads.FarColumnData column) {
            if (Far.level(column.key()) == 4) {
                assertFalse(viewBegun, "edits first");
                assertTrue(edited.add(column.key()));
                editBytes += column.size();
            } else {
                viewBegun = true;
                viewBytes += column.size();
            }
        }
        assertFalse(edited.isEmpty(), "an edit goes in the first tick");
        assertTrue(edited.size() < 64 && editBytes <= 256 * 1024 / 8 + 64 * 1024, edited.size() + " edits took " + editBytes);
        assertTrue(viewBytes > 128 * 1024, "the view had " + viewBytes);
        for (int i = 0; i < 64 && edited.size() < 64; i++) for (long key : columns(tick(viewer))) if (Far.level(key) == 4) assertTrue(edited.add(key), "once");
        assertEquals(64, edited.size(), "every edit goes");
        assertTrue(server.waiting(viewer.getUUID()) > 0, "before the view is all there");
    }

    @Test void aColumnEditedBeforeItWasSentGoesOnceAsItIsNow() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long key = Far.key(4, 0, 0);
        viewer.writable(false);
        ask(viewer, new long[] {key});
        made();
        tick(viewer);
        byte[] before = FarServer.stored(server.wire(server.cache.get(key)));
        land.raised = 200;
        server.edited(3, 3);
        tick(viewer);
        made();
        viewer.writable(true);
        var sent = tick(viewer).stream().filter(CubePayloads.FarColumnData.class::isInstance).map(CubePayloads.FarColumnData.class::cast).toList();
        assertEquals(1, sent.size());
        assertFalse(Arrays.equals(before, FarServer.stored(sent.get(0))), "not as it was");
        assertArrayEquals(FarServer.stored(server.make(key, false, true).wire(SurfacePacketFixtures.biomes().asHolderIdMap())), FarServer.stored(sent.get(0)));
        assertEquals(List.of(), columns(tick(viewer)));
    }

    @Test void clientsOlderThanTheDepthsOfWaterGetTheirColumnsAsEver() throws Exception {
        land.sunk = 11;
        FakeViewer now = FakeViewer.at(0, 0, true), older = FakeViewer.at(0, 0, true);
        older.knowsDepths(false);
        for (FakeViewer viewer : List.of(now, older)) {
            ask(viewer, keys(0, 4));
            made();
            var sent = land(tick(viewer));
            assertEquals(4, sent.size());
            for (var column : sent) {
                int wet = 0;
                // Iced water has none, and nothing of it is seen.
                for (byte depth : column.depths()) if (depth != 0) { wet++; assertEquals(11, depth & 255, "blocks of water, in voxels of thirty-two"); }
                assertTrue(wet > 128, wet + " of 256 with water");
            }
            assertEquals(viewer == now ? 4 : 0, viewer.deepColumns());
        }
    }

    @Test void aStandInThatWillNotComeIsSaidAndOneLetGoIsNotSent() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        ask(viewer, keys(0, 1));
        made();
        tick(viewer);
        server.requestPreviews(viewer, keys(0, 3));
        server.forget(viewer, keys(2, 3));
        made();
        var packets = tick(viewer);
        assertEquals(list(key(0)), list(refusals(packets).get(0).standIns()));
        assertEquals(0, refusals(packets).get(0).keys().length);
        assertEquals(list(key(1)), packets.stream().filter(CubePayloads.FarColumnData.class::isInstance).map(p -> ((CubePayloads.FarColumnData) p).key()).toList());
    }

    private static List<CubePayloads.FarColumnData> land(List<CustomPacketPayload> packets) {
        return packets.stream().filter(CubePayloads.FarColumnData.class::isInstance).map(CubePayloads.FarColumnData.class::cast).toList();
    }

    @Test void aRealColumnAtHandGoesInItsStandInsPlaceAndOnlyOnce() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        server.requestPreviews(viewer, keys(0, 2));
        made();
        tick(viewer);
        ask(viewer, keys(0, 1));
        made();
        tick(viewer);
        viewer.writable(true);
        var sent = land(tick(viewer));
        assertEquals(List.of(key(0), key(1)), sent.stream().map(CubePayloads.FarColumnData::key).toList());
        assertFalse(sent.get(0).preview());
        assertTrue(sent.get(1).preview());
        assertEquals(0, server.waiting(viewer.getUUID()));
        assertEquals(List.of(), land(tick(viewer)));
    }

    @Test void standInsBehindThePlayerDoNotHoldUpTheViewAndStillCome() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.look(0, 1);
        viewer.writable(false);
        long[] behind = new long[143], ahead = new long[33], real = new long[400];
        for (int i = 0; i < behind.length; i++) behind[i] = Far.key(5, i % 13 - 6, -20 + i / 13);
        for (int i = 0; i < ahead.length; i++) ahead[i] = Far.key(5, i % 3 - 1, 10 + i / 3);
        for (int i = 0; i < real.length; i++) real[i] = Far.key(4, i % 20 - 10, i / 20);
        // Asked for first, and still not sent first.
        server.requestPreviews(viewer, behind);
        server.requestPreviews(viewer, ahead);
        ask(viewer, real);
        made();
        tick(viewer);
        made();
        viewer.writable(true);
        var first = land(tick(viewer));
        assertEquals(list(ahead), first.subList(0, ahead.length).stream().map(CubePayloads.FarColumnData::key).toList(), "those in view first");
        int at = ahead.length, bytes = 0, largest = 0;
        for (; first.get(at).preview(); at++) {
            assertEquals(behind[at - ahead.length], first.get(at).key(), "in the order asked for");
            bytes += first.get(at).size();
            largest = Math.max(largest, first.get(at).size());
        }
        assertTrue(bytes > 0 && bytes < 256 * 1024 / 8 + largest, "a share for those behind: " + bytes);
        for (; at < first.size(); at++) assertFalse(first.get(at).preview(), "then the view");
        var standIns = new java.util.HashSet<Long>();
        for (var column : first) if (column.preview()) standIns.add(column.key());
        for (int i = 0; i < 40; i++) for (var column : land(tick(viewer))) if (column.preview()) assertTrue(standIns.add(column.key()), "once");
        assertEquals(behind.length + ahead.length, standIns.size(), "every one comes");
        assertEquals(0, server.waiting(viewer.getUUID()));
    }

    @Test void whatWasFinishedForAPlaceLeftBehindIsNotSent() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        ask(viewer, keys(0, 10));
        made();
        tick(viewer);
        viewer.move(4_000_000, 0);
        viewer.writable(true);
        assertEquals(List.of(), columns(tick(viewer)));
        assertEquals(list(keys(0, 10)), list(refusals(tick(viewer)).get(0).keys()));
        assertEquals(0, server.waiting(viewer.getUUID()));
    }

    @Test void aColumnAskedForAgainWhileItWaitsHasOneJob() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long key = Far.key(4, 0, 0);
        land.hold = new CountDownLatch(1);
        ask(viewer, new long[] {key});
        started(1);
        server.forget(viewer, new long[] {key});
        ask(viewer, new long[] {key});
        server.edited(3, 3);
        tick(viewer);
        for (int i = 0; i < 5; i++) {
            ask(viewer, new long[] {key});
            server.forget(viewer, new long[] {key});
            ask(viewer, new long[] {key});
        }
        CountDownLatch hold = land.hold;
        land.hold = null;
        hold.countDown();
        idle();
        for (int i = 0; i < 3; i++) { tick(viewer); idle(); }
        assertEquals(0, server.waiting(viewer.getUUID()));
        // Every worker is free: an edited column is still made again.
        viewer.take();
        land.raised = 300;
        server.edited(3, 3);
        tick(viewer);
        idle();
        assertEquals(list(key), columns(tick(viewer)));
    }

    /** Asked for a third time once the first make has been sent, with the second still waiting for a worker. */
    @Test void aColumnSentWhileItStillWaitsForAWorkerLeavesNoJobOver() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long key = Far.key(4, 0, 0);
        CountDownLatch first = land.hold = new CountDownLatch(1);
        ask(viewer, new long[] {key});
        started(1);
        // Every worker is taken, and there is more to do.
        CountDownLatch rest = land.hold = new CountDownLatch(1);
        ask(viewer, keys(0, 200));
        var pool = FakeViewer.pools(server).get(0);
        while (pool.getActiveCount() < pool.getMaximumPoolSize() && pool.getActiveCount() < pool.getCorePoolSize()) Thread.sleep(1);
        server.forget(viewer, new long[] {key});
        ask(viewer, new long[] {key});
        server.edited(3, 3);
        tick(viewer);
        first.countDown();
        for (int i = 0; i < 50; i++) { tick(viewer); Thread.sleep(1); }
        ask(viewer, new long[] {key});
        assertTrue(server.waiting(viewer.getUUID()) > 0, "precondition: columns wait");
        land.hold = null;
        rest.countDown();
        idle();
        boolean sent = false;
        for (int i = 0; i < 5; i++) { sent |= columns(tick(viewer)).contains(key); idle(); }
        assertTrue(sent);
    }

    @Test void anyUseLeavesTheWorkersIdleAndEveryColumnWantedSent() throws Exception {
        land.slow = true;
        for (int seed = 0; seed < 60; seed++) {
            var random = new java.util.Random(seed);
            FakeViewer[] viewers = {FakeViewer.at(0, 0, true), FakeViewer.at(0, 0, true)};
            var wanted = List.of(new java.util.HashSet<Long>(), new java.util.HashSet<Long>());
            for (int step = 0; step < 300; step++) {
                int who = random.nextInt(2), action = random.nextInt(12);
                long[] some = new long[1 + random.nextInt(6)];
                for (int i = 0; i < some.length; i++) some[i] = Far.key(4, random.nextInt(6), random.nextInt(6));
                if (action < 5) { ask(viewers[who], some); wanted.get(who).addAll(list(some)); }
                else if (action < 7) { server.forget(viewers[who], some); wanted.get(who).removeAll(list(some)); }
                else if (action < 8) planAgain(viewers[who]);
                else if (action < 9) server.requestPreviews(viewers[who], some);
                else if (action < 10) { land.raised++; server.edited(random.nextInt(96), random.nextInt(96)); }
                else {
                    viewers[who].writable(random.nextInt(3) > 0);
                    Thread.sleep(1);
                    server.tick(List.of(viewers));
                }
            }
            for (FakeViewer viewer : viewers) viewer.writable(true);
            for (int i = 0; i < 6; i++) { idle(); server.tick(List.of(viewers)); }
            idle();
            for (int who = 0; who < 2; who++) {
                assertEquals(0, server.waiting(viewers[who].getUUID()), "seed " + seed);
                var got = new java.util.HashSet<>(columns(viewers[who].take()));
                wanted.get(who).removeAll(got);
                assertEquals(java.util.Set.of(), wanted.get(who), "seed " + seed);
            }
        }
    }

    /** A failed column is given back at once; one whose data could not be had is kept for some seconds first. */
    @Test void missingDataWrappedInOtherFailuresIsNotAFailedColumn() throws Exception {
        land.missing = land.wrapped = true;
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long key = key(72);
        land.failures.set(1);
        ask(viewer, new long[] {key});
        idle();
        tick(viewer);
        assertEquals(1, server.waiting(viewer.getUUID()));
        for (int i = 0; i < 100; i++) tick(viewer);
        assertEquals(0, server.waiting(viewer.getUUID()), "given back, to be asked for again");
        ask(viewer, new long[] {key});
        idle();
        assertEquals(list(key), columns(tick(viewer)));
    }

    @Test void theCausesLookedThroughAreBounded() {
        var first = new RuntimeException();
        var second = new RuntimeException(first);
        first.initCause(second);
        assertFalse(FarServer.isMissingTerrain(second), "a chain that leads back to itself");
        assertFalse(FarServer.isMissingTerrain(null));
    }

    @Test void whatAnOldRequestCameToLeavesTheNewOneAlone() throws Exception {
        for (boolean missing : new boolean[] {false, true}) {
            FakeViewer viewer = FakeViewer.at(0, 0, true);
            long key = key(missing ? 70 : 71);
            land.missing = missing;
            land.failures.set(1);
            CountDownLatch hold = land.hold = new CountDownLatch(1);
            int before = land.started.get();
            ask(viewer, new long[] {key});
            started(before + 1);
            server.forget(viewer, new long[] {key});
            land.hold = null;
            viewer.writable(false);
            ask(viewer, new long[] {key});
            started(before + 2);
            hold.countDown();
            idle();
            // Data that could not be had is given back every hundred ticks.
            for (int i = 0; i < 100; i++) tick(viewer);
            assertEquals(1, server.waiting(viewer.getUUID()));
            viewer.writable(true);
            assertEquals(list(key), columns(tick(viewer)));
        }
    }

    @Test void landMadeForAnOldRequestIsNotSentForTheNewOne() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long key = Far.key(4, 0, 0);
        CountDownLatch old = land.holdMade = new CountDownLatch(1);
        ask(viewer, new long[] {key});
        started(1);
        // Long enough for its ground to be read; the test holds either way.
        Thread.sleep(50);
        server.forget(viewer, new long[] {key});
        land.raised = 300;
        server.edited(3, 3);
        tick(viewer);
        CountDownLatch now = land.holdMade = new CountDownLatch(1);
        ask(viewer, new long[] {key});
        started(2);
        old.countDown();
        while (FakeViewer.pools(server).get(0).getActiveCount() > 1) Thread.sleep(1);
        assertEquals(List.of(), columns(tick(viewer)), "the old one is in, and is nobody's");
        land.holdMade = null;
        now.countDown();
        idle();
        var sent = land(tick(viewer));
        assertEquals(1, sent.size());
        assertArrayEquals(current(key), FarServer.stored(sent.get(0)));
    }

    private byte[] current(long key) throws Exception { return FarServer.stored(server.make(key, false, true).wire(SurfacePacketFixtures.biomes().asHolderIdMap())); }

    @Test void aColumnEditedWhileItIsMadeIsPutRight() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long key = Far.key(4, 0, 0);
        CountDownLatch hold = land.holdMade = new CountDownLatch(1);
        ask(viewer, new long[] {key});
        started(1);
        Thread.sleep(50);
        land.raised = 300;
        server.edited(3, 3);
        tick(viewer);
        land.holdMade = null;
        hold.countDown();
        var sent = new ArrayList<CubePayloads.FarColumnData>();
        for (int i = 0; i < 4; i++) { idle(); sent.addAll(land(tick(viewer))); }
        assertArrayEquals(current(key), FarServer.stored(sent.get(sent.size() - 1)));
        assertTrue(sent.size() <= 2, sent.size() + " times");
        idle();
        assertEquals(List.of(), columns(tick(viewer)), "and then no more");
    }

    @Test void whoComesBackIsNotGivenWhatWasMadeBefore() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        ask(viewer, keys(0, 4));
        made();
        assertEquals(4, columns(tick(viewer)).size());
        land.hold = new CountDownLatch(1);
        ask(viewer, keys(4, 8));
        started(8);
        // Back within the tick, before the server saw the player missing.
        FakeViewer again = viewer.rejoined();
        server.tick(List.of(again));
        assertEquals(List.of(), columns(again.take()));
        ask(again, keys(6, 10));
        ask(again, keys(0, 2));
        land.hold.countDown();
        made();
        assertEquals(list(key(6), key(7), key(8), key(9), key(0), key(1)), columns(tick(again)), "its own only, and what the last connection had once more");
        assertEquals(List.of(), columns(viewer.take()));
        idle();
    }

    @Test void askingForAndLettingGoOfStandInsIsBounded() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        land.holdStandIns = new CountDownLatch(1);
        var queue = FakeViewer.pools(server).get(1).getQueue();
        var edge = FakeViewer.pools(server).get(2).getQueue();
        for (int round = 0; round < 200; round++) {
            long[] some = new long[2048];
            for (int i = 0; i < some.length; i++) some[i] = Far.key(1, round * 64 + i % 64 - 6400, i / 64);
            server.requestPreviews(viewer, some);
            for (int from = 0; from < some.length; from += 512) server.forget(viewer, Arrays.copyOfRange(some, from, from + 512));
            tick(viewer);
            assertTrue(queue.size() + edge.size() <= FarServer.PREVIEW_QUEUE, queue.size() + edge.size() + " jobs");
            assertEquals(0, standIns(viewer));
        }
        land.holdStandIns.countDown();
        idle();
        assertTrue(server.previewCached() < 100, "nobody waited for them: " + server.previewCached() + " made");
    }

    /** Ticks until a player has been sent a column's stand-in. */
    private void standInArrives(FakeViewer viewer, long key) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; ; Thread.sleep(1)) {
            for (var column : land(tick(viewer))) if (column.preview() && column.key() == key) return;
            assertTrue(System.nanoTime() < end, "never made: " + FakeViewer.pools(server));
        }
    }

    /** Stand-ins of the edge a farther distance adds, their downloads never ending, hold their own threads only. */
    @Test void standInsNearByAreMadeWhileTheEdgesWaitForTheirData() throws Exception {
        land.holdEdge = new CountDownLatch(1);
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long[] edge = new long[256];
        for (int i = 0; i < edge.length; i++) edge[i] = Far.key(Far.MAX_LEVEL, 30 + i % 16, i / 16 - 8);
        server.requestPreviews(viewer, edge);
        server.requestPreviews(viewer, keys(0, 1));
        standInArrives(viewer, key(0));
        assertTrue(FakeViewer.pools(server).get(2).getQueue().size() > 0, "precondition: the edge still waits");
    }

    /** One still in the edge's queue for a player who has come near it does not wait there. */
    @Test void aStandInOfTheEdgeThatAPlayerComesNearLeavesItsQueue() throws Exception {
        land.holdEdge = new CountDownLatch(1);
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long[] edge = new long[256];
        for (int i = 0; i < edge.length; i++) edge[i] = Far.key(Far.MAX_LEVEL, 30 + i % 16, i / 16 - 8);
        long ahead = Far.key(Far.MAX_LEVEL, 60, 0);
        server.requestPreviews(viewer, edge);
        server.requestPreviews(viewer, new long[] {ahead});
        viewer.move(60 * Far.width(Far.MAX_LEVEL), 0);
        server.requestPreviews(viewer, new long[] {ahead});
        standInArrives(viewer, ahead);
    }

    /** The client holds a column asked for back for ten seconds: a player coming near it must not have to ask again. */
    @Test void aStandInOfTheEdgeLeavesItsQueueWhenItsPlayerComesNearWithoutAskingAgain() throws Exception {
        land.holdEdge = new CountDownLatch(1);
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        long[] edge = new long[256];
        // All still in an edge from where the player goes: only the one asked for below comes near.
        for (int i = 0; i < edge.length; i++) edge[i] = Far.key(Far.MAX_LEVEL, 30 + i % 6, i / 6 - 21);
        long ahead = Far.key(Far.MAX_LEVEL, 60, 0);
        server.requestPreviews(viewer, edge);
        server.requestPreviews(viewer, new long[] {ahead});
        viewer.move(60 * Far.width(Far.MAX_LEVEL), 0);
        standInArrives(viewer, ahead);
    }

    /** The real columns give processors to the stand-ins near by, never to the edge, which comes after everything else. */
    @Test void theEdgeTakesNoProcessorFromTheRealColumns() throws Exception {
        land.holdEdge = new CountDownLatch(1);
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        server.requestPreviews(viewer, new long[] {Far.key(Far.MAX_LEVEL, 30, 0)});
        var edge = FakeViewer.pools(server).get(2);
        for (long end = System.nanoTime() + 20_000_000_000L; edge.getActiveCount() == 0; Thread.sleep(1)) assertTrue(System.nanoTime() < end);
        Thread.sleep(50);
        assertEquals(0, count("previewsAtWork"));
        Thread thread = edge.getThreadFactory().newThread(() -> {});
        assertEquals(Thread.MIN_PRIORITY, thread.getPriority());
        // One near by still counts.
        land.holdStandIns = new CountDownLatch(1);
        server.requestPreviews(viewer, keys(0, 1));
        for (long end = System.nanoTime() + 20_000_000_000L; count("previewsAtWork") != 1; Thread.sleep(1)) assertTrue(System.nanoTime() < end);
    }

    @Test void standInsReadyAndNotSentAreBounded() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        for (int round = 0; round < 12; round++) {
            long[] some = new long[2048];
            for (int i = 0; i < some.length; i++) some[i] = Far.key(1, round * 64 + i % 64 - 400, i / 64);
            server.requestPreviews(viewer, some);
            idle();
            tick(viewer);
            assertTrue(standIns(viewer) <= FarServer.PREVIEW_QUEUE);
        }
        assertEquals(FarServer.PREVIEW_QUEUE, standIns(viewer));
        // What is over is said once there is room to say it.
        viewer.writable(true);
        assertTrue(refusals(tick(viewer)).get(0).standIns().length > 0);
    }

    @Test void standInsForAPlaceLeftBehindAreNotSent() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        server.requestPreviews(viewer, keys(0, 200));
        idle();
        tick(viewer);
        viewer.move(4_000_000, 0);
        viewer.writable(true);
        var packets = tick(viewer);
        assertEquals(List.of(), land(packets));
        assertEquals(0, standIns(viewer));
        var told = refusals(tick(viewer));
        assertEquals(200, refusals(packets).stream().mapToInt(no -> no.standIns().length).sum() + told.stream().mapToInt(no -> no.standIns().length).sum());
    }

    /** A jump that stays within what a zoomed view may ask for still leaves the old view's stand-ins behind, and no zoomed one's. */
    @Test void standInsOfTheLastViewAreNotSentThoughAZoomedOneCouldAskForThem() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        int jump = 300_000;
        long[] last = keys(0, 50);
        for (long key : last) assertTrue(Far.near(key, 0, 0) && Far.inReach(key, jump, 0) && !Far.near(key, jump, 0), "precondition");
        server.requestPreviews(viewer, last);
        idle();
        tick(viewer);
        viewer.move(jump, 0);
        // The same land asked for again from here, as a zoomed view does, is sent.
        tick(viewer);
        assertEquals(0, standIns(viewer));
        server.requestPreviews(viewer, new long[] {last[0]});
        idle();
        viewer.writable(true);
        assertEquals(List.of(last[0]), land(tick(viewer)).stream().map(CubePayloads.FarColumnData::key).toList());
    }

    /** The coarsest land of the last view is still in reach after a jump: sent, but after what the new view asks for. */
    @Test void afterAJumpTheNewViewsStandInsGoFirst() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        long[] last = new long[20], next = new long[20];
        for (int i = 0; i < 20; i++) {
            last[i] = Far.key(Far.MAX_LEVEL, i, 0);
            next[i] = Far.key(Far.MAX_LEVEL, 73 + i, 0);
        }
        server.requestPreviews(viewer, last);
        idle();
        tick(viewer);
        viewer.move(300_000, 0);
        server.requestPreviews(viewer, next);
        idle();
        viewer.writable(true);
        var sent = land(tick(viewer)).stream().map(CubePayloads.FarColumnData::key).toList();
        assertEquals(java.util.stream.LongStream.of(next).boxed().toList(), sent.subList(0, 20));
        assertEquals(java.util.stream.LongStream.of(last).boxed().toList(), sent.subList(20, 40));
    }

    @Test void aStandInMakesWayWhenItsRealColumnGoesFirst() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        land.holdStandIns = new CountDownLatch(1);
        server.requestPreviews(viewer, keys(0, 2));
        assertEquals(2, standIns(viewer));
        ask(viewer, keys(0, 1));
        while (server.cached() == 0) Thread.sleep(1);
        for (int i = 0; i < 200 && standIns(viewer) == 2; i++) { tick(viewer); Thread.sleep(1); }
        assertEquals(1, standIns(viewer));
        land.holdStandIns.countDown();
        idle();
        assertEquals(List.of(key(1)), land(tick(viewer)).stream().map(CubePayloads.FarColumnData::key).toList());
        assertEquals(0, standIns(viewer));
    }

    /** However edits, requests and makes fall together, everyone ends up with the land as it is. */
    @Test void afterAnyEditsEveryoneHoldsTheLandAsItIs() throws Exception {
        long key = Far.key(4, 0, 0);
        land.uneven = true;
        List<Integer> wrong = new ArrayList<>();
        for (int seed = 0; seed < EDIT_RUNS; seed++) {
            var random = new java.util.Random(seed);
            FakeViewer[] viewers = {FakeViewer.at(0, 0, true), FakeViewer.at(0, 0, true), FakeViewer.at(0, 0, true)};
            for (int step = 0; step < 40; step++) {
                FakeViewer viewer = viewers[random.nextInt(3)];
                switch (random.nextInt(8)) {
                    case 0, 1 -> ask(viewer, new long[] {key});
                    case 2 -> { if (random.nextInt(3) == 0) server.forget(viewer, new long[] {key}); }
                    case 3, 4 -> { land.raised = 300 * random.nextInt(3); server.edited(3, 3); }
                    case 5 -> viewer.writable(random.nextInt(3) > 0);
                    case 6 -> java.util.concurrent.locks.LockSupport.parkNanos(random.nextInt(500_000));
                    default -> server.tick(List.of(viewers));
                }
            }
            for (FakeViewer viewer : viewers) viewer.writable(true);
            for (int i = 0; i < 8; i++) { idle(); server.tick(List.of(viewers)); }
            long now = FarPrints.of(server.wire(server.make(key, false, true)));
            for (FakeViewer viewer : viewers) {
                CubePayloads.FarColumnData last = null;
                for (var packet : viewer.take()) if (packet instanceof CubePayloads.FarColumnData column && !column.preview()) last = column;
                if (last != null && FarPrints.of(last) != now) { wrong.add(seed); break; }
            }
        }
        assertEquals(List.of(), wrong);
    }
    private static final int EDIT_RUNS = Integer.getInteger("earthplatform.test.editRuns", 400);

    /** Two edits, there and back, with a second player asking in between: the remake looks as the first player has it, not the second. */
    @Test void anEditTakenBackReachesWhoAskedInBetween() throws Exception {
        FakeViewer first = FakeViewer.at(0, 0, true), second = FakeViewer.at(0, 0, true);
        long key = Far.key(4, 0, 0);
        ask(first, new long[] {key});
        idle();
        tick(first, second);
        long before = FarPrints.of(server.wire(server.make(key, true, true)));
        land.raised = 300;
        server.edited(3, 3);
        ask(second, new long[] {key});
        idle();
        land.raised = 0;
        server.edited(3, 3);
        CubePayloads.FarColumnData held = null;
        for (int i = 0; i < 4; i++) {
            server.tick(List.of(first, second));
            for (var column : land(second.take())) held = column;
            idle();
        }
        assertEquals(before, FarPrints.of(held));
    }

    @Test void afterATravelTheNewPlacesStandInsGoFirstThoughNoTickCameBetween() throws Exception {
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        viewer.writable(false);
        long[] last = new long[20];
        for (int i = 0; i < 20; i++) last[i] = Far.key(Far.MAX_LEVEL, i, 0);
        server.requestPreviews(viewer, last);
        idle();
        tick(viewer);
        int to = 300_000;
        server.warmPreviews(to, 0);
        idle();
        viewer.move(to, 0);
        assertTrue(server.sendWarmed(viewer, to, 0) >> 32 > 0, "precondition: made ahead");
        viewer.writable(true);
        var sent = new ArrayList<Long>();
        for (int i = 0; i < 100; i++) sent.addAll(land(tick(viewer)).stream().map(CubePayloads.FarColumnData::key).toList());
        int old = sent.size();
        for (long key : last) old = Math.min(old, sent.contains(key) ? sent.indexOf(key) : old);
        assertTrue(sent.size() > 20 && old == sent.size() - 20, "the last view's went at " + old + " of " + sent.size());
    }

    @Test void aPlayerWhoKeepsComingBackLeavesNoStandInJobsBehind() throws Exception {
        land.holdStandIns = new CountDownLatch(1);
        FakeViewer viewer = FakeViewer.at(0, 0, true);
        var pool = FakeViewer.pools(server).get(1);
        FakeViewer stays = FakeViewer.at(0, 0, true);
        long shared = Far.key(3, 0, 0);
        for (int time = 0; time < 4; time++) {
            long[] keys = new long[FarServer.PREVIEW_QUEUE];
            for (int i = 0; i < keys.length; i++) keys[i] = Far.key(3, i % 128 - 64, i / 128 - 64);
            for (int i = 0; i < keys.length; i += 512) server.requestPreviews(viewer, Arrays.copyOfRange(keys, i, i + 512));
            assertTrue(pool.getQueue().size() > FarServer.PREVIEW_QUEUE / 2, "precondition: jobs wait");
            if (time == 0) server.requestPreviews(stays, new long[] {shared});
            assertTrue(pool.getQueue().size() <= FarServer.PREVIEW_QUEUE + 1, pool.getQueue().size() + " jobs after " + time);
            viewer = viewer.rejoined();
            tick(viewer, stays);
        }
        assertTrue(pool.getQueue().size() <= 1, "all but the one another player wants: " + pool.getQueue().size());
        assertEquals(0, ((AtomicInteger) FakeViewer.get(FarServer.class, "previewsUnwanted", server)).get());
        land.holdStandIns.countDown();
        idle();
        assertEquals(List.of(shared), land(tick(stays, viewer)).stream().map(CubePayloads.FarColumnData::key).toList());
    }

    /** A few jobs nobody wants are skipped at their turn: a client cannot have the whole queue gone through every tick. */
    @Test void aFewUnwantedStandInJobsAreLeftToTheirTurn() throws Exception {
        land.holdStandIns = new CountDownLatch(1);
        FakeViewer viewer = FakeViewer.at(0, 0, true), stays = FakeViewer.at(0, 0, true);
        var queue = FakeViewer.pools(server).get(1).getQueue();
        for (int i = 0; i < 4096; i += 512) server.requestPreviews(stays, keys(i, i + 512));
        long[] some = new long[512];
        for (int i = 0; i < some.length; i++) some[i] = Far.key(3, i % 32, i / 32);
        server.requestPreviews(viewer, some);
        int before = queue.size();
        tick(stays);
        assertEquals(before, queue.size());
        land.holdStandIns.countDown();
        idle();
        assertEquals(0, ((AtomicInteger) FakeViewer.get(FarServer.class, "previewsUnwanted", server)).get());
    }

    @Test void aColumnThatWasToStandInForAStandInIsRefusedAsOne() throws Exception {
        FakeViewer other = FakeViewer.at(0, 0, true), viewer = FakeViewer.at(0, 0, true);
        long standIn = Far.key(5, 40, 40), both = Far.key(5, 41, 40), real = Far.key(5, 42, 40);
        ask(other, new long[] {standIn, both, real});
        idle();
        tick(other, viewer);
        viewer.writable(false);
        server.requestPreviews(viewer, new long[] {standIn, both});
        ask(viewer, new long[] {both, real});
        // A full queue of a newer plan pushes all three out.
        land.hold = new CountDownLatch(1);
        planAgain(viewer);
        ask(viewer, keys(0, FarServer.QUEUED));
        viewer.writable(true);
        var columns = new java.util.HashSet<Long>();
        var standIns = new java.util.HashSet<Long>();
        for (int i = 0; i < 20; i++) for (var no : refusals(tick(viewer, other))) {
            columns.addAll(list(no.keys()));
            standIns.addAll(list(no.standIns()));
        }
        assertEquals(java.util.Set.of(both, real), columns);
        assertEquals(java.util.Set.of(standIn, both), standIns);
    }

    /** What a viewer is told will not come, over some ticks: columns and stand-ins, each as often as it is said. */
    private List<List<Long>> told(FakeViewer viewer, FakeViewer other) {
        List<List<Long>> told = List.of(new ArrayList<>(), new ArrayList<>());
        for (int i = 0; i < 20; i++) for (var no : refusals(tick(viewer, other))) {
            told.get(0).addAll(list(no.keys()));
            told.get(1).addAll(list(no.standIns()));
        }
        return told;
    }

    /** A column refused, then queued after all as a landing's, then pushed out: the client still waits, and is told. */
    @Test void aRefusalTakenBackIsSaidIfTheColumnDoesNotGoEither() throws Exception {
        long key = Far.key(Far.MAX_LEVEL, 0, 0);
        FakeViewer other = FakeViewer.at(0, 0, true);
        ask(other, new long[] {key});
        idle();
        tick(other);
        land.hold = new CountDownLatch(1);
        for (boolean queuedBefore : new boolean[] {false, true}) {
            FakeViewer viewer = FakeViewer.at(0, 0, true);
            viewer.writable(false);
            ask(viewer, keys(0, FarServer.QUEUED));
            server.requestPreviews(viewer, new long[] {key});
            if (!queuedBefore) ask(viewer, new long[] {key});
            for (int i = 0; i < FarServer.QUEUED; i += 512) server.forget(viewer, keys(i, i + 512));
            // The stand-in's refusal is still to be said, and the outbox has the column.
            if (queuedBefore) ask(viewer, new long[] {key});
            assertTrue(server.sendWarmed(viewer, 0, 0) >> 32 > 0, "precondition: at hand");
            planAgain(viewer);
            ask(viewer, keys(0, FarServer.QUEUED));
            viewer.writable(true);
            assertEquals(List.of(List.of(key), List.of(key)), told(viewer, other), "queued before " + queuedBefore);
        }
    }

    /** The real column takes the place of a stand-in still waiting, whoever queues it, and one word answers for both. */
    @Test void aWaitingStandInGivesWayToTheRealColumnQueuedForIt() throws Exception {
        FakeViewer other = FakeViewer.at(0, 0, true);
        for (boolean landing : new boolean[] {false, true}) {
            long key = Far.key(Far.MAX_LEVEL, landing ? 1 : 0, 0);
            FakeViewer viewer = FakeViewer.at(0, 0, true);
            viewer.writable(false);
            server.requestPreviews(viewer, new long[] {key});
            idle();
            tick(viewer, other);
            assertEquals(1, standIns(viewer));
            ask(other, new long[] {key});
            idle();
            tick(viewer, other);
            if (landing) server.sendWarmed(viewer, 0, 0);
            else server.requestPreviews(viewer, new long[] {key});
            assertEquals(0, standIns(viewer));
            CountDownLatch hold = land.hold = new CountDownLatch(1);
            planAgain(viewer);
            // The landing also queued the column of the first round, which is at hand.
            ask(viewer, keys(0, FarServer.QUEUED));
            viewer.writable(true);
            assertEquals(List.of(List.of(), List.of(key)), told(viewer, other), "landing " + landing);
            land.hold = null;
            hold.countDown();
            for (int i = 0; i < FarServer.QUEUED; i += 512) server.forget(viewer, keys(i, i + 512));
            idle();
        }
    }
}
