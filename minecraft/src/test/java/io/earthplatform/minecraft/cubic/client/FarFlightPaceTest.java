package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import org.junit.jupiter.api.Test;

class FarFlightPaceTest {
    private static final long SMOOTH = 16_000_000L, SLOW_FRAME = 60_000_000L;

    private static void run(FarFlightPace pace, int ticks, double speed, long frame) {
        for (int i = 0; i < ticks; i++) pace.tick(speed, frame);
    }

    @Test void isOnByDefaultAboveTheQueueKeptAtAnyFrameRate() {
        assertTrue(FarFlightPace.ENABLED, "no flag needed");
        assertEquals(512, FarFlightPace.FLOOR);
    }

    @Test void needsBothFlightAndSlowFrames() {
        var pace = new FarFlightPace();
        run(pace, 200, 33, SMOOTH);
        assertFalse(pace.holding(), "fast on a smooth game keeps the full queue");
        run(pace, 200, 0, SLOW_FRAME);
        assertFalse(pace.holding(), "a slow game at rest keeps the full queue");
        assertEquals(2048, pace.meshCap(2048));
    }

    @Test void startsAndStopsOnlyAfterAChangeHasLasted() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS - 1, 33, SLOW_FRAME);
        assertFalse(pace.holding());
        pace.tick(33, SLOW_FRAME);
        assertTrue(pace.holding());
        run(pace, FarFlightPace.STOP_TICKS - 1, 0, SLOW_FRAME);
        assertTrue(pace.holding());
        pace.tick(0, SLOW_FRAME);
        assertFalse(pace.holding());
    }

    @Test void aPausedGameIsNotInFlight() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS, FarFlightPace.speed(33, false), SLOW_FRAME);
        assertTrue(pace.holding());
        // Paused in flight, the player keeps the motion it had: that is no reason to go on holding the queue back.
        run(pace, FarFlightPace.STOP_TICKS, FarFlightPace.speed(33, true), SLOW_FRAME);
        assertFalse(pace.holding());
        run(pace, 200, FarFlightPace.speed(33, true), SLOW_FRAME);
        assertFalse(pace.holding());
    }

    @Test void valuesAroundTheThresholdsDoNotFlap() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        for (int i = 0; i < 400; i++) {
            pace.tick(i % 2 == 0 ? FarFlightPace.SLOW + 1 : FarFlightPace.FAST + 1,
                    i % 3 == 0 ? FarFlightPace.EASED + 1 : FarFlightPace.PRESSED + 1);
            assertTrue(pace.holding());
        }
        // Short dips below the stop thresholds do not let go either.
        for (int i = 0; i < 10; i++) {
            run(pace, FarFlightPace.STOP_TICKS - 1, 0, SMOOTH);
            pace.tick(33, SLOW_FRAME);
            assertTrue(pace.holding());
        }
    }

    @Test void aShortBurstDoesNotStartIt() {
        var pace = new FarFlightPace();
        for (int i = 0; i < 20; i++) {
            run(pace, FarFlightPace.START_TICKS - 1, 33, SLOW_FRAME);
            pace.tick(0, SMOOTH);
        }
        assertFalse(pace.holding());
    }

    @Test void theShorterQueueLeavesTheUploadDeadlineAsItWas() {
        var pace = new FarFramePace();
        for (int i = 0; i < 100; i++) pace.frame(SLOW_FRAME);
        var flight = new FarFlightPace();
        assertEquals(100, flight.backlog(100, 5000, 2048));
        run(flight, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        long normal = 3_000_000L;
        // A backlog held back from the queue still counts, so the deadline is as long as with a full queue.
        assertEquals(pace.uploadNanos(normal, 2048, 2048), pace.uploadNanos(normal, flight.backlog(512, 5000, 2048), 2048));
        assertTrue(pace.uploadNanos(normal, flight.backlog(512, 5000, 2048), 2048) > normal);
        // A few meshes with nothing waiting are no backlog.
        assertEquals(normal, pace.uploadNanos(normal, flight.backlog(200, 0, 2048), 2048));
        // A queue that never grew is not held back, so what waits counts no more than without this.
        assertEquals(200, flight.backlog(200, 5000, FarFlightPace.FLOOR));
    }

    private record Due(int at, boolean building) {}

    /** Synthetic hidden remeshes, retries and in-progress remeshes in the admission scan. */
    private static int waitingAfterAdmission(int ticks, int meshing, int cap, Due... columns) {
        var admission = new FarAdmission<Due>();
        int free = cap - meshing, eligible = 0;
        admission.begin(Math.min(free, columns.length));
        for (Due column : columns) {
            if (column.at() > ticks || column.building()) continue;
            eligible++;
            if (free > 0) admission.offer(0, column);
        }
        int waiting = eligible - admission.size();
        admission.clear();
        return waiting;
    }

    @Test void delayedHiddenRemeshesRetriesAndBuildingColumnsCannotExtendTheDeadline() {
        var pace = new FarFramePace();
        for (int i = 0; i < 100; i++) pace.frame(SLOW_FRAME);
        var flight = new FarFlightPace();
        run(flight, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        Due[] delayed = new Due[6000];
        for (int i = 0; i < delayed.length; i++) delayed[i] = switch (i % 3) {
            case 0 -> new Due(140, false); // hidden remesh, not yet due at tick 100
            case 1 -> new Due(300, false); // retry backoff
            default -> new Due(100, true); // already in meshing, with another change due
        };
        int waiting = waitingAfterAdmission(100, 512, 512, delayed);
        assertEquals(0, waiting);
        assertEquals(512, flight.backlog(512, waiting, 2048));
        assertEquals(3_000_000L, pace.uploadNanos(3_000_000L, flight.backlog(512, waiting, 2048), 2048));
        assertEquals(0, waitingAfterAdmission(100, 512, 512), "empty scan clears the previous count");
    }

    @Test void countsReadyWorkEvenWithNoFreeSlotAndSubtractsTheAdmittedBatch() {
        var pace = new FarFramePace();
        for (int i = 0; i < 100; i++) pace.frame(SLOW_FRAME);
        var flight = new FarFlightPace();
        run(flight, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        Due[] ready = new Due[1024];
        java.util.Arrays.fill(ready, new Due(100, false));
        int waiting = waitingAfterAdmission(100, 0, 512, ready);
        assertEquals(512, waiting, "the 512 submitted columns already count in meshing");
        assertEquals(1024, flight.backlog(512, waiting, 2048));
        assertTrue(pace.uploadNanos(3_000_000L, flight.backlog(512, waiting, 2048), 2048) > 3_000_000L);
        assertEquals(1024, waitingAfterAdmission(100, 512, 512, ready), "full queue still counts eligible work");
        Due[] oneLess = java.util.Arrays.copyOf(ready, ready.length - 1);
        assertEquals(511, waitingAfterAdmission(100, 0, 512, oneLess));
        assertEquals(3_000_000L, pace.uploadNanos(3_000_000L,
                flight.backlog(512, waitingAfterAdmission(100, 0, 512, oneLess), 2048), 2048));
        assertEquals(1024, waitingAfterAdmission(140, 512, 512, ready), "past-due work stays eligible");
        // A hidden remesh/retry joins the count only once its delay has elapsed.
        assertEquals(0, waitingAfterAdmission(99, 512, 512, ready));
    }

    @Test void releasingFlightOrKeepingTheFixedQueueIgnoresWaitingWork() {
        var flight = new FarFlightPace();
        run(flight, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        assertEquals(2048, flight.backlog(512, 5000, 2048));
        assertEquals(512, flight.backlog(512, 5000, 512), "meshQueue=false keeps the fixed floor");
        run(flight, FarFlightPace.STOP_TICKS, 0, SLOW_FRAME);
        assertFalse(flight.holding());
        assertEquals(512, flight.backlog(512, 5000, 2048), "released flight ignores a previous scan");
    }

    @Test void onlyTrimsAGrownQueueAndNeverGoesUnderTheFloor() {
        var pace = new FarFlightPace();
        run(pace, FarFlightPace.START_TICKS, 33, SLOW_FRAME);
        assertEquals(512, pace.meshCap(2048));
        assertEquals(512, pace.meshCap(513));
        assertEquals(512, pace.meshCap(512));
        assertEquals(100, pace.meshCap(100));
    }

    @Test void theTargetQueueIsAsItWas() {
        assertEquals(512, FarFramePace.meshTarget(16_000_000L, 12, 512));
        assertEquals(512, FarFramePace.meshTarget(85_000_000L, 6, 512));
        assertEquals(516, FarFramePace.meshTarget(86_000_000L, 6, 512));
        assertEquals(1188, FarFramePace.meshTarget(99_999_999L, 12, 512));
        assertEquals(2048, FarFramePace.meshTarget(250_000_000L, 12, 512));
        assertEquals(512, FarFramePace.meshTarget(250_000_000L, 2, 512));
    }

    /** The renderer's queue frame by frame, with its own pace, controller and admission; a tick a frame. */
    private static final class Meshes {
        private final FarFramePace pace = new FarFramePace();
        final FarFlightPace flight = new FarFlightPace();
        private final FarAdmission<Integer> admission = new FarAdmission<>();
        private final LinkedHashSet<Integer> due = new LinkedHashSet<>();
        private final ArrayDeque<Integer> meshing = new ArrayDeque<>();
        final LinkedHashSet<Integer> done = new LinkedHashSet<>();
        private int pacedCap = FarFlightPace.FLOOR;
        int cap = FarFlightPace.FLOOR, wanted;

        void frame(long nanos, double speed, int threads, int arriving, int finishing) {
            for (int i = 0; i < arriving; i++) due.add(wanted++);
            pace.frame(nanos);
            flight.tick(speed, pace.smoothed());
            int before = cap;
            pacedCap = FarFramePace.meshCap(pacedCap, FarFramePace.meshTarget(pace.smoothed(), threads, FarFlightPace.FLOOR));
            cap = FarFramePace.meshCap(cap, flight.meshCap(pacedCap));
            assertTrue(cap >= FarFlightPace.FLOOR && cap <= 2048, "cap " + cap);
            assertTrue(cap <= before + FarFramePace.MESH_GROWTH, "grows a step at a time");
            if (flight.holding()) assertEquals(FarFlightPace.FLOOR, cap);
            else assertEquals(pacedCap, Math.max(pacedCap, cap), "never over the adaptive queue");
            int free = cap - meshing.size();
            admission.begin(Math.min(free, due.size()));
            for (int column : due) admission.offer(column, column);
            admission.sort();
            var started = new ArrayList<Integer>();
            for (int i = 0; i < admission.size(); i++) started.add(admission.get(i));
            admission.clear();
            assertEquals(Math.max(0, Math.min(free, due.size())), started.size(), "the queue is filled, never overfilled");
            for (int column : started) {
                assertTrue(due.remove(column));
                meshing.add(column);
            }
            for (int i = 0; i < finishing && !meshing.isEmpty(); i++) assertTrue(done.add(meshing.remove()), "meshed once");
        }

        int queued() { return meshing.size(); }

        boolean idle() { return due.isEmpty() && meshing.isEmpty(); }
    }

    @Test void overManyFramesOfFlightTheQueueKeepsItsBoundsAndLosesNothing() {
        var meshes = new Meshes();
        for (int i = 0; i < 200; i++) meshes.frame(SMOOTH, 33, 12, 40, 200);
        assertEquals(512, meshes.cap, "fast but smooth");
        for (int i = 0; i < 200; i++) meshes.frame(100_000_000L, 0, 12, 400, 300);
        assertEquals(1188, meshes.cap, "slow at rest keeps the adaptive queue");
        assertEquals(1188, meshes.queued() + 300);
        for (int i = 0; i < 400; i++) meshes.frame(100_000_000L, 33, 12, 400, 100);
        assertTrue(meshes.flight.holding());
        assertEquals(512, meshes.cap);
        assertEquals(412, meshes.queued(), "drained to the floor and refilled to it");
        // Frame times and speeds wandering between the thresholds keep it held.
        for (int i = 0; i < 400; i++) meshes.frame(i % 40 < 20 ? 36_000_000L : 46_000_000L, i % 2 == 0 ? 15 : 33, 12, 100, 100);
        assertTrue(meshes.flight.holding());
        for (int i = 0; i < 200; i++) meshes.frame(100_000_000L, 0, 12, 400, 300);
        assertFalse(meshes.flight.holding());
        assertEquals(1188, meshes.cap, "grown back after landing");
        for (int i = 0; i < 200; i++) meshes.frame(SMOOTH, 33, 12, 0, 300);
        for (int i = 0; i < 2000 && !meshes.idle(); i++) meshes.frame(SMOOTH, 0, 12, 0, 300);
        assertTrue(meshes.idle());
        assertEquals(meshes.wanted, meshes.done.size(), "every column wanted was meshed");
    }
}
