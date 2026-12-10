package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.zoom.ZoomRay;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileAssembler;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import io.earthplatform.minecraft.cubic.zoom.ZoomWire;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ZoomServer}: old-client compatibility, unsupported generator fallback, live-edit revision
 * invalidation + real async edit-during-generation ordering, cancelled-job slot accounting until worker exit,
 * world-wide ray admission cap + exception recovery + reconnect session isolation, strict zero-overshoot wire pacing
 * for plans and framed tiles (including nearWaiting), STATUS_TALL single-send caching, ZoomRetry recovery, bounded
 * tileRevisions pruning, churn quota, zero-copy local pipe bypass, and clean teardown.
 */
class ZoomServerTest {
    private static final class FakePlayer implements ZoomServer.PlayerHandle {
        final UUID id;
        boolean alive = true;
        boolean inDimension = true;
        boolean supportsZoom = true;
        double eyeX = 0, eyeY = 164, eyeZ = 0;
        double lookX = 1.0 / Math.hypot(1.0, -0.1), lookY = -0.1 / Math.hypot(1.0, -0.1), lookZ = 0;
        double speed = 0;
        final List<CustomPacketPayload> sent = new ArrayList<>();
        boolean localPipe = false;
        final List<CubePayloads.ZoomPlan> localPlans = new ArrayList<>();
        final List<ZoomTileData> localTiles = new ArrayList<>();
        final List<Byte> localStatuses = new ArrayList<>();

        FakePlayer() { this(UUID.randomUUID()); }
        FakePlayer(UUID id) { this.id = id; }

        @Override public UUID id() { return id; }
        @Override public boolean alive() { return alive; }
        @Override public boolean inDimension() { return inDimension; }
        @Override public double eyeX() { return eyeX; }
        @Override public double eyeY() { return eyeY; }
        @Override public double eyeZ() { return eyeZ; }
        @Override public double lookX() { return lookX; }
        @Override public double lookY() { return lookY; }
        @Override public double lookZ() { return lookZ; }
        @Override public double speedBlocksPerTick() { return speed; }
        @Override public boolean canSend(CustomPacketPayload.Type<?> type) { return supportsZoom; }
        @Override public void send(CustomPacketPayload payload) { sent.add(payload); }
        @Override public boolean isLocalPipe() { return localPipe; }
        @Override public boolean sendLocalPlan(CubePayloads.ZoomPlan plan) { localPlans.add(plan); return true; }
        @Override public boolean sendLocalTile(int cx, int cz, long revision, byte status, ZoomTileData data) {
            localStatuses.add(status);
            if (data != null) localTiles.add(data);
            return true;
        }

        List<CubePayloads.ZoomCaps> caps() {
            return sent.stream().filter(CubePayloads.ZoomCaps.class::isInstance).map(CubePayloads.ZoomCaps.class::cast).toList();
        }
        List<CubePayloads.ZoomPlan> plans() {
            return sent.stream().filter(CubePayloads.ZoomPlan.class::isInstance).map(CubePayloads.ZoomPlan.class::cast).toList();
        }
        List<CubePayloads.ZoomTile> tiles() {
            return sent.stream().filter(CubePayloads.ZoomTile.class::isInstance).map(CubePayloads.ZoomTile.class::cast).toList();
        }
    }

    private record PendingSnap(int cx, int cz, long startRevision, BooleanSupplier cancelled, LongSupplier revOnServer,
                               Consumer<ZoomSource.LiveCopyTask> copyScheduler, CompletableFuture<ZoomSource.SnapshotResult> future) {}

    private static final class FakeBackend implements ZoomServer.Backend {
        boolean offThread = true;
        boolean manualSnapshots = false;
        boolean returnTall = false;
        int tileBodyBytes = 12_000;
        double minNearReach = 0.0;
        ZoomRay.SurfaceLookup surface = (x, z) -> 64;
        final AtomicInteger snapshotCalls = new AtomicInteger();
        final AtomicInteger terrainCalls = new AtomicInteger();
        final AtomicInteger encodeCalls = new AtomicInteger();
        final java.util.Set<Long> failColumns = new java.util.HashSet<>();
        final List<PendingSnap> pending = new ArrayList<>();

        @Override public double terrainHeight(int blockX, int blockZ) { terrainCalls.incrementAndGet(); return seaLevel(); }

        @Override public boolean offThreadSupported() { return offThread; }
        @Override public double mercatorMetresPerBlock() { return 0; }
        @Override public int seaLevel() { return 64; }
        @Override public double minNearReachBlocks() { return minNearReach; }
        @Override public ZoomRay.SurfaceLookup surfaceLookup() { return surface; }

        @Override public CompletableFuture<ZoomSource.SnapshotResult> snapshot(int cx, int cz, int cap, long startRevision,
                BooleanSupplier cancelled, LongSupplier revisionOnServer, Consumer<ZoomSource.LiveCopyTask> copyScheduler) {
            snapshotCalls.incrementAndGet();
            CompletableFuture<ZoomSource.SnapshotResult> f = new CompletableFuture<>();
            PendingSnap snap = new PendingSnap(cx, cz, startRevision, cancelled, revisionOnServer, copyScheduler, f);
            if (manualSnapshots) {
                pending.add(snap);
            } else {
                completeSnap(snap);
            }
            return f;
        }

        void completeSnap(PendingSnap snap) {
            if (failColumns.contains(CubeKey.column(snap.cx, snap.cz))) {
                snap.future.complete(new ZoomSource.SnapshotResult(
                        ZoomTileData.empty(snap.cx, snap.cz, 0, -1, ZoomTileData.Status.FAILED, 100L), snap.startRevision));
                return;
            }
            if (returnTall) {
                snap.future.complete(new ZoomSource.SnapshotResult(
                        ZoomTileData.empty(snap.cx, snap.cz, 0, -1, ZoomTileData.Status.TALL, 100L), snap.startRevision));
                return;
            }
            snap.copyScheduler.accept(hasBudget -> {
                if (snap.cancelled.getAsBoolean()) {
                    snap.future.complete(new ZoomSource.SnapshotResult(
                            ZoomTileData.empty(snap.cx, snap.cz, 0, -1, ZoomTileData.Status.FAILED, 0), 0));
                    return true;
                }
                long rev = snap.revOnServer.getAsLong();
                snap.future.complete(new ZoomSource.SnapshotResult(
                        new ZoomTileData(snap.cx, snap.cz, 4, 4, ZoomTileData.Status.READY, null, null, null, 100L, 0), rev));
                return true;
            });
        }

        @Override public ZoomWire.EncodedTile encode(ZoomTileData data, long revision) {
            encodeCalls.incrementAndGet();
            if (data.status() != ZoomTileData.Status.READY) {
                byte st = data.status() == ZoomTileData.Status.TALL
                        ? CubePayloads.ZoomTile.STATUS_TALL : CubePayloads.ZoomTile.STATUS_FAILED;
                return new ZoomWire.EncodedTile(data.cx(), data.cz(), revision, st, new byte[0]);
            }
            byte[] payload = new byte[Math.max(1, tileBodyBytes)];
            payload[0] = (byte) (data.cx() ^ data.cz());
            return new ZoomWire.EncodedTile(data.cx(), data.cz(), revision, CubePayloads.ZoomTile.STATUS_READY, payload);
        }
    }

    private static final Executor DIRECT = Runnable::run;

    private static ZoomServer.Config defaultConfig(boolean enabled) {
        return new ZoomServer.Config(enabled, 48, 12, 48 * 1024, 192 * 1024, 8, 3, 2, 24, 128, 16L << 20);
    }

    private static CubePayloads.ZoomAim aimFrom(FakePlayer p, int seq, int radius, double nearReach) {
        return new CubePayloads.ZoomAim(true, p.eyeX, p.eyeY, p.eyeZ, p.lookX, p.lookY, p.lookZ, 10.0F, radius, 0.0F, nearReach, seq);
    }

    private static int wireBytes(CustomPacketPayload payload) {
        if (payload instanceof CubePayloads.ZoomPlan plan) return plan.wireSize();
        if (payload instanceof CubePayloads.ZoomTile tile) return tile.wireSize();
        return 0;
    }

    @Test void oldClientReceivesZeroZoomPacketsWhileNewClientWorks() {
        FakeBackend backend = new FakeBackend();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);

        FakePlayer oldClient = new FakePlayer();
        oldClient.supportsZoom = false;
        FakePlayer newClient = new FakePlayer();

        server.tickHandles(List.of(oldClient, newClient));
        assertTrue(oldClient.sent.isEmpty(), "old client without zoom channel receives zero zoom packets");
        assertEquals(1, newClient.caps().size());
        assertTrue(newClient.caps().get(0).enabled());

        server.handleAim(oldClient, aimFrom(oldClient, 1, 32, 64));
        server.handleAim(newClient, aimFrom(newClient, 1, 32, 64));
        for (int t = 0; t < 5; t++) server.tickHandles(List.of(oldClient, newClient));

        assertTrue(oldClient.sent.isEmpty());
        assertFalse(newClient.plans().isEmpty());
        assertFalse(newClient.tiles().isEmpty());
        server.close();
    }

    @Test void unsupportedGeneratorStaysLodAndStartsZeroJobs() {
        FakeBackend backend = new FakeBackend();
        backend.offThread = false;
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer player = new FakePlayer();

        server.tickHandles(List.of(player));
        assertEquals(1, player.caps().size());
        assertFalse(player.caps().get(0).enabled());
        assertFalse(player.caps().get(0).offThreadSupported());

        server.handleAim(player, aimFrom(player, 1, 32, 64));
        server.tickHandles(List.of(player));
        assertEquals(0, backend.snapshotCalls.get());
        assertTrue(player.tiles().isEmpty());
        server.close();
    }

    @Test void liveEditInvalidatesLruAndRealAsyncEditDuringGenerationIsNotCached() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            FakeBackend backend = new FakeBackend();
            backend.manualSnapshots = true;
            ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
            FakePlayer p1 = new FakePlayer();
            FakePlayer p2 = new FakePlayer();

            server.tickHandles(List.of(p1, p2));
            server.handleAim(p1, aimFrom(p1, 1, 16, 64));
            server.tickHandles(List.of(p1, p2));
            assertFalse(backend.pending.isEmpty());

            PendingSnap first = backend.pending.remove(0);
            backend.completeSnap(first);
            server.tickHandles(List.of(p1, p2));
            server.tickHandles(List.of(p1, p2));
            long rev1 = p1.tiles().stream().filter(t -> t.cx() == first.cx && t.cz() == first.cz).findFirst().orElseThrow().revision();
            assertTrue(server.cacheSize() >= 1);

            // Second player zooming the exact same spot gets an LRU cache hit.
            server.handleAim(p2, aimFrom(p2, 1, 16, 64));
            server.tickHandles(List.of(p1, p2));
            server.tickHandles(List.of(p1, p2));
            assertTrue(server.cacheHits() >= 1, "second player reuses server LRU entry");

            // Live edit at (first.cx, first.cz): bumps revision, evicts LRU, schedules fresh snapshot for p1!
            server.noteEdit(first.cx, first.cz);
            long revAfterFirstEdit = server.tileRevision(CubeKey.column(first.cx, first.cz));
            assertTrue(revAfterFirstEdit > rev1);
            server.tickHandles(List.of(p1, p2));

            // Real async worker thread: capture revAfterFirstEdit, pause on latch while server receives ANOTHER edit, then complete!
            PendingSnap midGen = backend.pending.stream().filter(s -> s.cx == first.cx && s.cz == first.cz).findFirst().orElseThrow();
            backend.pending.remove(midGen);
            CountDownLatch copied = new CountDownLatch(1);
            CountDownLatch releaseWorker = new CountDownLatch(1);
            midGen.copyScheduler.accept(hasBudget -> {
                long captured = midGen.revOnServer.getAsLong();
                copied.countDown();
                worker.execute(() -> {
                    try { releaseWorker.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                    midGen.future.complete(new ZoomSource.SnapshotResult(
                            new ZoomTileData(midGen.cx, midGen.cz, 4, 4, ZoomTileData.Status.READY, null, null, null, 100L, 0), captured));
                });
                return true;
            });
            server.tickHandles(List.of(p1, p2)); // runs server-thread live copy capturing revAfterFirstEdit
            assertTrue(copied.await(5, TimeUnit.SECONDS));

            // Edit fires ON SERVER THREAD while real background worker is still mid-generation!
            server.noteEdit(first.cx, first.cz);
            long revLatest = server.tileRevision(CubeKey.column(first.cx, first.cz));
            assertTrue(revLatest > revAfterFirstEdit);
            releaseWorker.countDown();
            midGen.future.get(5, TimeUnit.SECONDS);

            // Drain stale async completion: must NOT be cached or delivered at latest revision!
            server.tickHandles(List.of(p1, p2));
            assertEquals(0, p1.tiles().stream().filter(t -> t.cx() == first.cx && t.cz() == first.cz && t.revision() == revAfterFirstEdit).count(),
                    "stale mid-generation snapshot must not be delivered after newer edit");

            // Complete the fresh snapshot scheduled for revLatest -> delivered to p1!
            for (PendingSnap s : new ArrayList<>(backend.pending)) {
                if (s.cx == first.cx && s.cz == first.cz) {
                    backend.pending.remove(s);
                    backend.completeSnap(s);
                }
            }
            server.tickHandles(List.of(p1, p2));
            server.tickHandles(List.of(p1, p2));
            assertTrue(p1.tiles().stream().anyMatch(t -> t.cx() == first.cx && t.cz() == first.cz && t.revision() == revLatest),
                    "player receives refreshed tile at latest revision after async edit-during-generation");
            server.close();
            assertEquals(0, server.cacheSize());
            assertEquals(0, server.cacheBytes());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test void tileEnteringNormalRenderDistanceIsOmittedAndInFlightJobCancelled() {
        FakeBackend backend = new FakeBackend();
        backend.manualSnapshots = true;
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();

        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        server.tickHandles(List.of(p));
        int started = server.inFlightCount();
        assertTrue(started > 0);
        assertEquals(started, server.activeWorkerJobs());
        assertTrue(p.plans().get(p.plans().size() - 1).columns().length > 0);

        // Player's nearReach expands past the 1000-block hit (tile enters normal render distance).
        server.handleAim(p, aimFrom(p, 2, 16, 1500));
        server.tickHandles(List.of(p));
        assertEquals(0, server.inFlightCount(), "jobs for tiles entering normal render distance are cancelled");
        assertTrue(server.cancelledJobs() > 0);
        assertEquals(started, server.activeWorkerJobs(), "cancelled jobs stay charged to activeWorkerJobs until worker exits");
        assertFalse(p.plans().get(p.plans().size() - 1).active(), "empty plan when all tiles are within nearReach");

        // Workers finish exiting -> activeWorkerJobs drops back to 0!
        for (PendingSnap snap : new ArrayList<>(backend.pending)) {
            backend.pending.remove(snap);
            snap.future.complete(new ZoomSource.SnapshotResult(
                    ZoomTileData.empty(snap.cx, snap.cz, 0, -1, ZoomTileData.Status.FAILED, 0L), 0L));
        }
        server.tickHandles(List.of(p));
        assertEquals(0, server.activeWorkerJobs(), "activeWorkerJobs released once cancelled workers exit");
        server.close();
    }

    @Test void cancelledJobsStayChargedUntilWorkerExitAndRayCapAndExceptionAndReconnectAreSafe() {
        // Part 1: Cancelled jobs stay charged against world/player caps until workers exit!
        FakeBackend backend = new FakeBackend();
        backend.manualSnapshots = true;
        // maxInFlightWorld=2, maxInFlightPlayer=2, maxRaysWorld=1
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 48 * 1024, 192 * 1024, 2, 2, 1, 1, 100, 128, 16L << 20, 2L << 20);
        List<Runnable> rayQueue = new ArrayList<>();
        ZoomServer server = new ZoomServer(backend, () -> cfg, rayQueue::add, System::nanoTime);

        FakePlayer alice = new FakePlayer();
        FakePlayer bob = new FakePlayer();
        bob.lookX = 0; bob.lookZ = 1.0 / Math.hypot(1.0, -0.1);

        server.tickHandles(List.of(alice, bob));
        // Both submit aim simultaneously; maxRaysWorld=1 allows only 1 concurrent ray!
        server.handleAim(alice, aimFrom(alice, 1, 16, 64));
        server.handleAim(bob, aimFrom(bob, 1, 16, 64));
        server.tickHandles(List.of(alice, bob));
        assertEquals(1, server.activeRays(), "world ray cap enforces maxRaysWorld=1");
        assertEquals(1, rayQueue.size());

        // Complete Alice's ray -> Alice gets 2 snapshot jobs; next tick starts Bob's queued ray!
        rayQueue.remove(0).run();
        server.tickHandles(List.of(alice, bob));
        assertEquals(2, server.activeWorkerJobs(), "Alice fills maxInFlightWorld=2");
        assertEquals(1, server.activeRays(), "Bob's queued ray starts once Alice's finishes");

        // Alice retargets West while her 2 East worker jobs are STILL running (not exited yet):
        // Those 2 cancelled workers MUST stay charged so Alice cannot start 2 MORE concurrent workers!
        alice.lookX = -alice.lookX;
        server.handleAim(alice, aimFrom(alice, 2, 16, 64));
        rayQueue.remove(0).run(); // Bob's ray finishes
        server.tickHandles(List.of(alice, bob));
        if (!rayQueue.isEmpty()) rayQueue.remove(0).run(); // Alice's West ray finishes
        server.tickHandles(List.of(alice, bob));
        assertEquals(2, server.activeWorkerJobs(), "cancelled workers stay charged -> no worker oversubscription");
        assertEquals(2, backend.snapshotCalls.get(), "no new snapshots started while cancelled workers still occupy slots");

        // Now exit the 2 cancelled East workers -> slots free up and West/Bob snapshots can start!
        for (PendingSnap snap : new ArrayList<>(backend.pending)) {
            backend.pending.remove(snap);
            snap.future.complete(new ZoomSource.SnapshotResult(
                    ZoomTileData.empty(snap.cx, snap.cz, 0, -1, ZoomTileData.Status.FAILED, 0L), 0L));
        }
        server.tickHandles(List.of(alice, bob));
        assertTrue(backend.snapshotCalls.get() > 2, "new snapshots start once cancelled workers exit");

        // Part 2: Unchecked exception (MissingTerrainException) in ray lookup NEVER wedges rayInFlight!
        FakePlayer carol = new FakePlayer();
        backend.surface = (x, z) -> { throw new MissingTerrainException("downloading terrain"); };
        server.tickHandles(List.of(carol));
        server.handleAim(carol, aimFrom(carol, 1, 16, 64));
        server.tickHandles(List.of(carol));
        while (!rayQueue.isEmpty()) rayQueue.remove(0).run();
        server.tickHandles(List.of(carol));
        assertEquals(0, server.activeRays(), "ray slot released after MissingTerrainException");

        // The original stationary aim recovers after backoff without another packet.
        backend.surface = (x, z) -> 64;
        for (int i = 0; i < 39; i++) {
            server.tickHandles(List.of(carol));
            assertTrue(rayQueue.isEmpty());
        }
        server.tickHandles(List.of(carol));
        while (!rayQueue.isEmpty()) rayQueue.remove(0).run();
        server.tickHandles(List.of(carol));
        assertTrue(carol.plans().stream().anyMatch(CubePayloads.ZoomPlan::active), "Carol recovers after ray exception");

        // Retarget while a failed ray is waiting, then clear the replacement during its backoff.
        backend.surface = (x, z) -> { throw new MissingTerrainException("downloading terrain"); };
        carol.lookX *= -1;
        server.handleAim(carol, aimFrom(carol, 2, 16, 64));
        server.tickHandles(List.of(carol));
        rayQueue.remove(0).run();
        server.tickHandles(List.of(carol));
        carol.lookX *= -1;
        server.handleAim(carol, aimFrom(carol, 3, 16, 64));
        server.tickHandles(List.of(carol));
        rayQueue.remove(0).run();
        server.tickHandles(List.of(carol));
        server.handleAim(carol, CubePayloads.ZoomAim.clear(4));
        for (int i = 0; i < 50; i++) server.tickHandles(List.of(carol));
        assertTrue(rayQueue.isEmpty());
        backend.surface = (x, z) -> 64;

        // Part 3: Reconnecting with the SAME UUID never consumes an old session's in-flight ray completion!
        UUID daveId = UUID.randomUUID();
        FakePlayer daveOld = new FakePlayer(daveId);
        server.tickHandles(List.of(daveOld));
        server.handleAim(daveOld, aimFrom(daveOld, 1, 16, 64));
        server.tickHandles(List.of(daveOld));
        assertEquals(1, rayQueue.size());
        Runnable oldSessionRay = rayQueue.remove(0);

        // Dave disconnects and reconnects with a brand-new session object under the SAME UUID.
        server.removePlayer(daveId);
        FakePlayer daveNew = new FakePlayer(daveId);
        server.tickHandles(List.of(daveNew));
        // Now the old session's ray finishes after reconnect!
        oldSessionRay.run();
        server.tickHandles(List.of(daveNew));
        assertTrue(daveNew.plans().isEmpty(), "reconnected session must NEVER consume old session's ray completion");
        assertEquals(0, server.activeRays());
        server.close();
    }

    @Test void retargetStartsItsCrosshairBeforeColdNeighborSnapshots() {
        FakeBackend backend = new FakeBackend();
        backend.manualSnapshots = true;
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 48 * 1024, 192 * 1024,
                8, 4, 1, 16, 128, 16L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer player = new FakePlayer();
        server.tickHandles(List.of(player));
        server.handleAim(player, aimFrom(player, 1, 32, 64));
        server.tickHandles(List.of(player));
        assertEquals(4, backend.pending.size());
        player.lookX *= -1;
        server.handleAim(player, aimFrom(player, 2, 32, 64));
        server.tickHandles(List.of(player));
        var abandoned = List.copyOf(backend.pending);
        backend.pending.clear();
        for (var old : abandoned) backend.completeSnap(old);
        for (int i = 0; i < 10; i++) server.tickHandles(List.of(player));
        assertEquals(4, backend.pending.size(), "retarget launches full parallel worker throughput without stalling behind tile 0");
        assertEquals(player.plans().getLast().columns()[0], CubeKey.column(backend.pending.get(0).cx, backend.pending.get(0).cz),
                "crosshair column is still dispatched first in spiral order");
        var batch = List.copyOf(backend.pending);
        backend.pending.clear();
        for (var snap : batch) backend.completeSnap(snap);
        for (int i = 0; i < 10; i++) server.tickHandles(List.of(player));
        assertEquals(4, backend.pending.size(), "the held view sustains full parallel throughput");
        server.close();
    }

    @Test void completingWantedTilesDoesNotSpendTheRetargetBudget() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = 32;
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 48 * 1024, 192 * 1024,
                8, 3, 1000, 4, 128, 16L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 48, 64));
        for (int tick = 0; tick < 100; tick++) server.tickHandles(List.of(p));
        long[] wanted = p.plans().get(0).columns();
        assertTrue(wanted.length > cfg.churnBurst());
        assertEquals(wanted.length, p.tiles().size(), "a held aim must finish before any churn token refills");
        assertEquals(wanted[0], CubeKey.column(p.tiles().get(0).cx(), p.tiles().get(0).cz()));
        server.close();
    }

    @Test void retargetingEnforcesChurnQuotaAndCancelsStaleJobs() {
        FakeBackend backend = new FakeBackend();
        backend.manualSnapshots = true;
        // Tight churn burst=4, refillEveryTicks=1000 so rapid retargeting hits the quota deterministically.
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 48 * 1024, 192 * 1024, 8, 3, 1000, 4, 128, 16L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();

        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 32, 64));
        server.tickHandles(List.of(p));
        assertEquals(3, server.inFlightCount());
        assertEquals(3, server.startedJobs());

        // Retarget West -> cancels 3 East jobs; complete them so worker slots release, then churn burst=4 caps starts at 1 more!
        p.lookX = -p.lookX;
        server.handleAim(p, aimFrom(p, 2, 32, 64));
        server.tickHandles(List.of(p));
        assertEquals(3, server.cancelledJobs(), "all 3 stale jobs cancelled on retarget");
        for (PendingSnap snap : new ArrayList<>(backend.pending)) {
            backend.pending.remove(snap);
            snap.future.complete(new ZoomSource.SnapshotResult(
                    ZoomTileData.empty(snap.cx, snap.cz, 0, -1, ZoomTileData.Status.FAILED, 0L), 0L));
        }
        server.tickHandles(List.of(p));
        assertEquals(4, server.startedJobs(), "churn quota caps starts at burst=4");
        assertEquals(1, server.inFlightCount());
        server.close();
    }

    @Test void strictZeroOvershootWirePacingForPlansAndFramedTilesAcrossTwoPlayersAndNearWaiting() {
        FakeBackend backend = new FakeBackend();
        // 60 KiB tile body > 48 KiB player cap! Must be split into bounded wire frames that NEVER overshoot!
        backend.tileBodyBytes = 60 * 1024;
        int playerCap = 24 * 1024;
        int worldCap = 36 * 1024;
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, playerCap, worldCap, 6, 3, 1, 200, 128, 16L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);

        FakePlayer alice = new FakePlayer();
        FakePlayer bob = new FakePlayer();
        bob.lookX = 0; bob.lookZ = 1.0 / Math.hypot(1.0, -0.1);

        server.tickHandles(List.of(alice, bob));
        server.handleAim(alice, aimFrom(alice, 1, 32, 64));
        server.handleAim(bob, aimFrom(bob, 1, 32, 64));

        ZoomTileAssembler aliceAsm = new ZoomTileAssembler();
        ZoomTileAssembler bobAsm = new ZoomTileAssembler();
        int aliceCompleted = 0, bobCompleted = 0;

        int prevAliceIdx = alice.sent.size(), prevBobIdx = bob.sent.size();
        for (int t = 0; t < 40; t++) {
            // Exercise nearWaiting halving on ticks 20..39!
            boolean nw = t >= 20;
            server.nearWaiting(nw);
            int expectedPlayerCap = nw ? Math.max(4 * 1024, playerCap / 2) : playerCap;
            int expectedWorldCap = nw ? Math.max(expectedPlayerCap, worldCap / 2) : worldCap;

            server.tickHandles(List.of(alice, bob));

            int aBytes = 0;
            for (int i = prevAliceIdx; i < alice.sent.size(); i++) {
                CustomPacketPayload pkt = alice.sent.get(i);
                aBytes += wireBytes(pkt);
                if (pkt instanceof CubePayloads.ZoomTile tile && aliceAsm.accept(tile, t * 50_000_000L) != null) aliceCompleted++;
            }
            int bBytes = 0;
            for (int i = prevBobIdx; i < bob.sent.size(); i++) {
                CustomPacketPayload pkt = bob.sent.get(i);
                bBytes += wireBytes(pkt);
                if (pkt instanceof CubePayloads.ZoomTile tile && bobAsm.accept(tile, t * 50_000_000L) != null) bobCompleted++;
            }
            prevAliceIdx = alice.sent.size();
            prevBobIdx = bob.sent.size();

            // STRICT ZERO OVERSHOOT on EVERY tick for BOTH players and world (including ZoomPlan + framed ZoomTile)!
            assertTrue(aBytes <= expectedPlayerCap, "tick " + t + " aliceBytes=" + aBytes + " > " + expectedPlayerCap);
            assertTrue(bBytes <= expectedPlayerCap, "tick " + t + " bobBytes=" + bBytes + " > " + expectedPlayerCap);
            assertTrue(aBytes + bBytes <= expectedWorldCap, "tick " + t + " worldBytes=" + (aBytes + bBytes) + " > " + expectedWorldCap);
            assertTrue(server.activeWorkerJobs() <= cfg.maxInFlightWorld());
        }

        assertTrue(aliceCompleted >= 4 && bobCompleted >= 4,
                "both players complete multi-frame 60 KiB tiles: alice=" + aliceCompleted + ", bob=" + bobCompleted);
        assertTrue(Math.abs(aliceCompleted - bobCompleted) <= 2,
                "round-robin fairness between Alice and Bob: alice=" + aliceCompleted + ", bob=" + bobCompleted);
        server.close();
    }

    @Test void tallTileSentOnceAtAuthoritativeRevisionWithoutRescheduleLoop() {
        FakeBackend backend = new FakeBackend();
        backend.returnTall = true;
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();

        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        for (int t = 0; t < 20; t++) server.tickHandles(List.of(p));

        int planCount = p.plans().get(p.plans().size() - 1).columns().length;
        assertTrue(planCount > 0);
        // Every column in the plan receives STATUS_TALL with revision >= 1 ONCE, with zero infinite reschedule loop!
        assertEquals(planCount, p.tiles().size(), "each TALL column sent exactly once");
        for (CubePayloads.ZoomTile tile : p.tiles()) {
            assertEquals(CubePayloads.ZoomTile.STATUS_TALL, tile.status());
            assertTrue(tile.revision() >= 1L, "TALL carries authoritative revision >= 1");
        }
        int callsAfterSettled = backend.snapshotCalls.get();
        for (int t = 0; t < 15; t++) server.tickHandles(List.of(p));
        assertEquals(callsAfterSettled, backend.snapshotCalls.get(), "zero re-schedules after TALL delivered");
        server.close();
    }

    @Test void zoomRetryRecoversDroppedTilesInActivePlanAndIgnoresOutOfPlanAndEnforcesCooldown() {
        FakeBackend backend = new FakeBackend();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();

        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        for (int t = 0; t < 15; t++) server.tickHandles(List.of(p));

        CubePayloads.ZoomPlan plan = p.plans().get(p.plans().size() - 1);
        long inPlanCol = plan.columns()[0];
        long outOfPlanCol = CubeKey.column(9999, 9999);
        int sentBefore = p.tiles().size();

        // Client requests retry for one in-plan column + one out-of-plan column: only in-plan is re-sent!
        server.handleRetry(p.id(), new CubePayloads.ZoomRetry(plan.sequence(), new long[] {inPlanCol, outOfPlanCol}));
        for (int t = 0; t < 4; t++) server.tickHandles(List.of(p));

        List<CubePayloads.ZoomTile> resent = p.tiles().subList(sentBefore, p.tiles().size());
        assertFalse(resent.isEmpty(), "in-plan column re-delivered on ZoomRetry");
        assertTrue(resent.stream().allMatch(t -> CubeKey.column(t.cx(), t.cz()) == inPlanCol),
                "out-of-plan column must never be served by ZoomRetry");

        // Immediate second retry within cooldown (10 ticks) is rate-limited / ignored.
        int sentAfterFirstRetry = p.tiles().size();
        server.handleRetry(p.id(), new CubePayloads.ZoomRetry(plan.sequence(), new long[] {inPlanCol}));
        server.tickHandles(List.of(p));
        assertEquals(sentAfterFirstRetry, p.tiles().size(), "ZoomRetry cooldown ignores spam within 10 ticks");
        server.close();
    }

    @Test void tileRevisionsMapIsBoundedWithMonotonicBaseRevision() {
        FakeBackend backend = new FakeBackend();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        long trackedCol = CubeKey.column(5000, 5000);
        server.noteEdit(5000, 5000);
        long oldRev = server.tileRevision(trackedCol);

        // Fire edits across > MAX_TILE_REVISIONS distinct columns so pruning triggers.
        for (int i = 0; i < ZoomServer.MAX_TILE_REVISIONS / 4 + 200; i++) {
            server.noteEdit(i * 3, 0);
        }
        assertTrue(server.revisionPrunes() >= 1, "revision map pruned when exceeding cap");
        assertTrue(server.tileRevisionMapSize() <= ZoomServer.MAX_TILE_REVISIONS,
                "tileRevisions stays bounded: " + server.tileRevisionMapSize());
        assertTrue(server.tileRevision(trackedCol) >= oldRev,
                "monotonic baseRevision guarantees pruned columns never regress below oldRev");
        server.close();
    }

    @Test void serverToggleOffAndPlayerDisconnectTearDownCleanly() {
        FakeBackend backend = new FakeBackend();
        backend.manualSnapshots = true;
        AtomicBoolean enabled = new AtomicBoolean(true);
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(enabled.get()), DIRECT, System::nanoTime);

        FakePlayer alice = new FakePlayer();
        FakePlayer bob = new FakePlayer();
        server.tickHandles(List.of(alice, bob));
        server.handleAim(alice, aimFrom(alice, 1, 32, 64));
        server.handleAim(bob, aimFrom(bob, 1, 32, 64));
        server.tickHandles(List.of(alice, bob));
        assertEquals(3, server.inFlightCount());

        // Alice disconnects: shared jobs stay alive for Bob!
        server.removePlayer(alice.id());
        assertEquals(1, server.sessionCount());
        assertEquals(3, server.inFlightCount(), "shared jobs remain alive for Bob");

        // Server admin toggles zoom OFF: caps re-broadcast with enabled=false, Bob's jobs cancelled!
        enabled.set(false);
        server.tickHandles(List.of(bob));
        assertEquals(0, server.inFlightCount());
        assertEquals(2, bob.caps().size());
        assertFalse(bob.caps().get(1).enabled());
        server.close();
    }

    /** Bytes each player received this tick. */
    private static int tickBytes(FakePlayer p, int from) {
        int bytes = 0;
        for (int i = from; i < p.sent.size(); i++) bytes += wireBytes(p.sent.get(i));
        return bytes;
    }

    @Test void legalMinimumPlayerCapUnderNearWaitingSendsLargeMultiPartTilesWithoutStalling() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = 60 * 1024;
        int playerCap = 4 * 1024, worldCap = 16 * 1024; // the legal minimums
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, playerCap, worldCap, 8, 3, 1, 200, 128, 16L << 20);
        assertEquals(2 * 1024, ZoomServer.maxFrameWireBytes(cfg), "frames sized for the halved minimum cap");
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.nearWaiting(true);
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        ZoomTileAssembler asm = new ZoomTileAssembler();
        int completed = 0, idleTicksWithQueue = 0;
        for (int t = 0; t < 400; t++) {
            int from = p.sent.size();
            server.tickHandles(List.of(p));
            int bytes = tickBytes(p, from);
            assertTrue(bytes <= playerCap / 2, "tick " + t + ": " + bytes + " > " + (playerCap / 2));
            for (int i = from; i < p.sent.size(); i++) {
                if (p.sent.get(i) instanceof CubePayloads.ZoomTile tile) {
                    assertTrue(tile.wireSize() <= playerCap / 2, "frame " + tile.wireSize());
                    if (asm.accept(tile, t) != null) completed++;
                }
            }
            if (bytes == 0 && server.readyBytes(p.id()) > 0) idleTicksWithQueue++;
        }
        assertEquals(0, idleTicksWithQueue, "never a tick with queued frames and nothing sent: no head-of-line stall");
        assertTrue(completed > 0);
        assertEquals(p.plans().getLast().columns().length, completed, "every tile in the plan completes");
        server.close();
    }

    @Test void nearWaitingTurningOnMidTransferNeverStallsOrOvershoots() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = 40 * 1024;
        int playerCap = 4 * 1024, worldCap = 16 * 1024;
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, playerCap, worldCap, 8, 3, 1, 200, 128, 16L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        ZoomTileAssembler asm = new ZoomTileAssembler();
        int completed = 0, idleTicksWithQueue = 0;
        boolean sawPartialBeforeSwitch = false;
        for (int t = 0; t < 300; t++) {
            boolean nw = t >= 4; // turns on while the first multi-part tile is mid-transfer
            server.nearWaiting(nw);
            int from = p.sent.size();
            server.tickHandles(List.of(p));
            int cap = nw ? playerCap / 2 : playerCap;
            int bytes = tickBytes(p, from);
            assertTrue(bytes <= cap, "tick " + t + ": " + bytes + " > " + cap);
            for (int i = from; i < p.sent.size(); i++) {
                if (p.sent.get(i) instanceof CubePayloads.ZoomTile tile && asm.accept(tile, t) != null) completed++;
            }
            if (t == 3) sawPartialBeforeSwitch = asm.pendingCount() > 0;
            if (nw && bytes == 0 && server.readyBytes(p.id()) > 0) idleTicksWithQueue++;
        }
        assertTrue(sawPartialBeforeSwitch, "a tile was mid-transfer when nearWaiting turned on");
        assertEquals(0, idleTicksWithQueue, "already-framed frames still fit the halved cap");
        assertTrue(completed > 0);
        assertEquals(p.plans().getLast().columns().length, completed, "every tile in the plan completes");
        server.close();
    }

    @Test void aTileThatCannotBeFramedWithinMaxPartsIsRejectedCleanlyNotQueued() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES; // 2 MiB at a 512 B frame cap: > MAX_PARTS
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 1024, 1024, 8, 3, 1, 200, 128, 64L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        for (int t = 0; t < 20; t++) server.tickHandles(List.of(p));
        assertEquals(0L, server.readyBytes(p.id()), "nothing unsendable queued");
        assertTrue(p.tiles().isEmpty());
        int calls = backend.snapshotCalls.get();
        for (int t = 0; t < 20; t++) server.tickHandles(List.of(p));
        assertEquals(calls, backend.snapshotCalls.get(), "rejected columns back off instead of looping");
        server.close();
    }

    @Test void capsChangeClearsLruInFlightJobsAndQueuedTiles() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = 60 * 1024;
        int[] height = {12};
        ZoomServer server = new ZoomServer(backend,
                () -> new ZoomServer.Config(true, 48, height[0], 8 * 1024, 16 * 1024, 8, 3, 1, 200, 128, 16L << 20), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 32, 64));
        for (int t = 0; t < 3; t++) server.tickHandles(List.of(p));
        assertTrue(server.cacheSize() > 0, "tiles cached under the old caps");
        assertTrue(server.readyBytes(p.id()) > 0, "frames queued under the old caps");
        int capsBefore = server.capsRevision();

        height[0] = 8;
        int from = p.sent.size();
        server.tickHandles(List.of(p));
        assertEquals(capsBefore + 1, server.capsRevision());
        assertEquals(0, server.cacheSize(), "LRU cleared");
        assertEquals(0L, server.cacheBytes());
        assertEquals(0, server.inFlightCount(), "in-flight jobs cancelled");
        assertEquals(0L, server.readyBytes(p.id()), "queued frames built under old caps dropped");
        for (int i = from; i < p.sent.size(); i++) {
            assertFalse(p.sent.get(i) instanceof CubePayloads.ZoomTile, "no old-caps tile sent after the change");
        }
        // The client aims again under the new caps and is served afresh.
        server.handleAim(p, aimFrom(p, 2, 32, 64));
        for (int t = 0; t < 3; t++) server.tickHandles(List.of(p));
        assertTrue(p.plans().get(p.plans().size() - 1).capsRevision() == server.capsRevision());
        server.close();
    }

    @Test void clearAndIdenticalAimInOneTickResendsThePlanAndTiles() {
        ZoomServer server = new ZoomServer(new FakeBackend(), () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        for (int t = 0; t < 20; t++) server.tickHandles(List.of(p));
        int sent = p.tiles().size();
        assertTrue(sent > 0);
        server.handleAim(p, CubePayloads.ZoomAim.clear(2));
        server.handleAim(p, aimFrom(p, 3, 16, 64));
        for (int t = 0; t < 20; t++) server.tickHandles(List.of(p));
        assertEquals(3, p.plans().getLast().sequence());
        assertEquals(sent * 2, p.tiles().size());
        server.close();
    }

    @Test void aimFloodIsCoalescedWithNoPerPacketWorkAndOneProcessedPerTick() {
        FakeBackend backend = new FakeBackend();
        List<Runnable> rays = new ArrayList<>();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), rays::add, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        int before = backend.terrainCalls.get();
        for (int seq = 1; seq <= 100; seq++) {
            server.handleAim(p, aimFrom(p, seq, 32, 64));
            server.handleAim(p, CubePayloads.ZoomAim.clear(0)); // older clear: never overrides a newer aim
        }
        assertEquals(before, backend.terrainCalls.get(), "packet handler does no validation or terrain lookup");
        assertTrue(rays.isEmpty(), "no ray started from the packet handler");
        server.tickHandles(List.of(p));
        assertEquals(before + 1, backend.terrainCalls.get(), "exactly one coalesced aim validated this tick");
        assertEquals(1, rays.size());
        rays.remove(0).run();
        server.tickHandles(List.of(p));
        assertEquals(100, p.plans().get(p.plans().size() - 1).sequence(), "the latest aim won");
        // A clear is coalesced the same way and handled on the tick.
        server.handleAim(p, CubePayloads.ZoomAim.clear(101));
        server.tickHandles(List.of(p));
        server.tickHandles(List.of(p));
        CubePayloads.ZoomPlan last = p.plans().get(p.plans().size() - 1);
        assertFalse(last.active());
        assertEquals(101, last.sequence());
        server.close();
    }

    @Test void readyBytesAreStrictForTheFirstEntryToo() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = 12_000;
        long maxReady = 30_000L;
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 4 * 1024, 16 * 1024, 8, 3, 2, 1, 200, 128, 16L << 20, maxReady);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 32, 64));
        for (int t = 0; t < 60; t++) {
            server.tickHandles(List.of(p));
            assertTrue(server.readyBytes(p.id()) <= maxReady, "tick " + t + " readyBytes " + server.readyBytes(p.id()));
        }
        assertFalse(p.tiles().isEmpty(), "tiles still flow within the limit");

        // A single tile bigger than maxReadyBytes is rejected rather than bypassing the limit as the first entry.
        FakeBackend big = new FakeBackend();
        big.tileBodyBytes = 40_000;
        ZoomServer strict = new ZoomServer(big, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer q = new FakePlayer();
        strict.tickHandles(List.of(q));
        strict.handleAim(q, aimFrom(q, 1, 32, 64));
        for (int t = 0; t < 20; t++) {
            strict.tickHandles(List.of(q));
            assertEquals(0L, strict.readyBytes(q.id()));
        }
        assertTrue(q.tiles().isEmpty());
        server.close();
        strict.close();
    }

    @Test void pruningTileRevisionsKeepsActiveUneditedTilesAtTheirRevision() {
        FakeBackend backend = new FakeBackend();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        for (int t = 0; t < 20; t++) server.tickHandles(List.of(p));
        long[] wanted = p.plans().get(p.plans().size() - 1).columns();
        assertTrue(wanted.length > 0);
        long[] before = new long[wanted.length];
        for (int i = 0; i < wanted.length; i++) before[i] = server.tileRevision(wanted[i]);
        int tilesSent = p.tiles().size();
        int calls = backend.snapshotCalls.get();
        long baseBefore = server.baseRevision();

        server.pruneTileRevisions();

        assertTrue(server.baseRevision() > baseBefore, "base still advances monotonically");
        for (int i = 0; i < wanted.length; i++) {
            assertEquals(before[i], server.tileRevision(wanted[i]), "active unedited tile keeps its revision");
        }
        for (int t = 0; t < 10; t++) server.tickHandles(List.of(p));
        assertEquals(tilesSent, p.tiles().size(), "no thrash: nothing re-sent after a prune");
        assertEquals(calls, backend.snapshotCalls.get(), "no thrash: nothing re-snapshotted after a prune");
        // An unreferenced column takes the new base.
        assertEquals(server.baseRevision(), server.tileRevision(CubeKey.column(77_777, 77_777)));
        assertEquals(ZoomServer.MAX_TILE_REVISIONS + ZoomServer.MAX_TILES_PER_AIM, server.tileRevisionCeiling(),
                "ceiling scales with sessions");
        server.close();
    }

    @Test void zoomRetryNeedsTheActivePlanSequenceAndAPreviouslySentColumnAndKeepsServerBackoff() {
        FakeBackend backend = new FakeBackend();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));
        server.handleAim(p, aimFrom(p, 1, 16, 64));
        for (int t = 0; t < 3; t++) server.tickHandles(List.of(p));
        CubePayloads.ZoomPlan plan = p.plans().get(p.plans().size() - 1);
        long failing = plan.columns()[plan.columns().length - 1];
        // Re-aim with one column failing on the server so it sits in server-side backoff (never sent).
        backend.failColumns.add(failing);
        server.noteEdit(CubeKey.columnX(failing), CubeKey.columnZ(failing));
        for (int t = 0; t < 15; t++) server.tickHandles(List.of(p));
        long sentCol = plan.columns()[0];

        // Wrong plan sequence: ignored, even for a sent column.
        int sentBefore = p.tiles().size();
        server.handleRetry(p.id(), new CubePayloads.ZoomRetry(plan.sequence() + 1, new long[] {sentCol}));
        for (int t = 0; t < 4; t++) server.tickHandles(List.of(p));
        assertEquals(sentBefore, p.tiles().size(), "stale/foreign plan sequence ignored");

        // A column in backoff (never sent): the retry can't shorten the server's transient-failure backoff.
        backend.failColumns.clear();
        int callsBefore = backend.snapshotCalls.get();
        for (int t = 0; t < 12; t++) server.tickHandles(List.of(p)); // past the retry cooldown
        server.handleRetry(p.id(), new CubePayloads.ZoomRetry(plan.sequence(), new long[] {failing}));
        for (int t = 0; t < 10; t++) server.tickHandles(List.of(p));
        assertEquals(callsBefore, backend.snapshotCalls.get(), "server backoff kept: no early re-snapshot");

        // The active plan sequence and a sent column: honored.
        for (int t = 0; t < 12; t++) server.tickHandles(List.of(p));
        int before = p.tiles().size();
        server.handleRetry(p.id(), new CubePayloads.ZoomRetry(plan.sequence(), new long[] {sentCol}));
        for (int t = 0; t < 4; t++) server.tickHandles(List.of(p));
        assertTrue(p.tiles().subList(before, p.tiles().size()).stream().anyMatch(t -> CubeKey.column(t.cx(), t.cz()) == sentCol));
        server.close();
    }

    @Test void localPipeBypassesWireEncodingAndByteCapsAndServesLruZeroCopy() {
        FakeBackend backend = new FakeBackend();
        backend.tileBodyBytes = 60 * 1024;
        // Tiny wire caps would take hundreds of ticks over Netty, but ZoomLocalPipe bypasses wire framing/caps completely.
        ZoomServer.Config cfg = new ZoomServer.Config(true, 48, 12, 1024, 1024, 16, 10, 1, 64, 256, 32L << 20);
        ZoomServer server = new ZoomServer(backend, () -> cfg, DIRECT, System::nanoTime);
        FakePlayer local = new FakePlayer();
        local.localPipe = true;

        server.tickHandles(List.of(local));
        server.handleAim(local, aimFrom(local, 1, 32, 64));
        for (int t = 0; t < 10; t++) server.tickHandles(List.of(local));

        assertEquals(1, local.localPlans.size(), "plan delivered via ZoomLocalPipe");
        assertTrue(local.plans().isEmpty(), "plan did not go over wire");
        assertTrue(local.tiles().isEmpty(), "tiles did not go over wire");
        int wantedCount = local.localPlans.get(0).columns().length;
        assertTrue(wantedCount > 0);
        assertEquals(wantedCount, local.localTiles.size(), "all tiles delivered zero-copy without wire byte caps");
        assertEquals(0, backend.encodeCalls.get(), "ZoomWire.encodeTile never called for local singleplayer session");

        // Clear and re-aim at the exact same target -> served zero-copy straight from server LRU!
        int snapshotsBefore = backend.snapshotCalls.get();
        server.handleAim(local, CubePayloads.ZoomAim.clear(2));
        server.tickHandles(List.of(local));
        server.handleAim(local, aimFrom(local, 3, 32, 64));
        for (int t = 0; t < 5; t++) server.tickHandles(List.of(local));

        assertEquals(snapshotsBefore, backend.snapshotCalls.get(), "pan-back reuses cached local ZoomTileData without re-snapshotting");
        assertTrue(server.cacheHits() >= wantedCount, "LRU cache served every column zero-copy");
        assertEquals(wantedCount * 2, local.localTiles.size());
        assertEquals(0, backend.encodeCalls.get(), "still zero wire encodes");
        server.close();
    }

    @Test void highAltitudeStraightDownZoomIsNotExcludedByHorizontalNearReach() {
        FakeBackend backend = new FakeBackend();
        backend.surface = (x, z) -> 64;
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);

        // Flying high (Y=1000, cube 62) zooming straight down at Y=64 (cube 4): horizontal distance 0 < nearReach 256,
        // but vertical delta is 58 cubes > Cubic.VERTICAL_RADIUS -> MUST NOT be excluded!
        FakePlayer highFlyer = new FakePlayer();
        highFlyer.eyeX = 0; highFlyer.eyeY = 1000; highFlyer.eyeZ = 0;
        highFlyer.lookX = 0; highFlyer.lookY = -1; highFlyer.lookZ = 0;
        server.tickHandles(List.of(highFlyer));
        server.handleAim(highFlyer, aimFrom(highFlyer, 1, 32, 256));
        for (int t = 0; t < 5; t++) server.tickHandles(List.of(highFlyer));
        assertFalse(highFlyer.plans().isEmpty());
        assertTrue(highFlyer.plans().getLast().active(), "high-altitude straight-down zoom stays active");
        assertTrue(highFlyer.plans().getLast().columns().length > 0);

        // Low altitude (Y=128, cube 8) zooming straight down at Y=64 (cube 4): inside BOTH nearReach and VERTICAL_RADIUS -> excluded!
        FakePlayer lowFlyer = new FakePlayer();
        lowFlyer.eyeX = 0; lowFlyer.eyeY = 128; lowFlyer.eyeZ = 0;
        lowFlyer.lookX = 0; lowFlyer.lookY = -1; lowFlyer.lookZ = 0;
        server.tickHandles(List.of(lowFlyer));
        server.handleAim(lowFlyer, aimFrom(lowFlyer, 1, 32, 256));
        for (int t = 0; t < 5; t++) server.tickHandles(List.of(lowFlyer));
        assertFalse(lowFlyer.plans().isEmpty());
        assertFalse(lowFlyer.plans().getLast().active(), "low-altitude straight-down zoom within 3D near reach is excluded");
        server.close();
    }

    @Test void highZoomTinyPanTriggersFreshRayAndPlan() {
        FakeBackend backend = new FakeBackend();
        ZoomServer server = new ZoomServer(backend, () -> defaultConfig(true), DIRECT, System::nanoTime);
        FakePlayer p = new FakePlayer();
        server.tickHandles(List.of(p));

        CubePayloads.ZoomAim aim1 = new CubePayloads.ZoomAim(
                true, p.eyeX, p.eyeY, p.eyeZ, p.lookX, p.lookY, p.lookZ, 80.0F, 32, 0.0F, 64.0, 1);
        server.handleAim(p, aim1);
        for (int t = 0; t < 4; t++) server.tickHandles(List.of(p));
        assertEquals(1, p.plans().size());
        assertEquals(1, p.plans().get(0).sequence());

        // Rotate horizontal yaw by just 0.05 degrees (~0.00087 rad): well below the old 0.81 deg fixed deadzone,
        // but above the dynamic 80x zoom threshold (~0.021 deg), so the server MUST re-ray and emit plan seq 2!
        double yaw = Math.toRadians(0.05);
        double horiz = Math.hypot(p.lookX, p.lookZ);
        double nx = horiz * Math.cos(yaw);
        double nz = horiz * Math.sin(yaw);
        p.lookX = nx;
        p.lookZ = nz;
        CubePayloads.ZoomAim aim2 = new CubePayloads.ZoomAim(
                true, p.eyeX, p.eyeY, p.eyeZ, p.lookX, p.lookY, p.lookZ, 80.0F, 32, 0.0F, 64.0, 2);
        server.handleAim(p, aim2);
        for (int t = 0; t < 4; t++) server.tickHandles(List.of(p));
        assertEquals(2, p.plans().size(), "0.05 deg pan at 80x zoom triggers fresh ray/plan");
        assertEquals(2, p.plans().getLast().sequence());
        server.close();
    }
}
