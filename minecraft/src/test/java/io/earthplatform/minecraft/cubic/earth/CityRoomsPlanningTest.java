package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Who plans a building's rooms, and who never waits for them. The test's own thread stands in for the server thread. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CityRoomsPlanningTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A streets-v4 map with a planner that asks for the surroundings, whose map can be slow or missing. */
    private static final class Town implements CityPlan.Terrain {
        final Thread server = Thread.currentThread();
        final Queue<Runnable> jobs = new ArrayDeque<>();
        final AtomicInteger plans = new AtomicInteger();
        final CountDownLatch asked = new CountDownLatch(1), arrived = new CountDownLatch(1);
        volatile boolean missing;

        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public Executor roomWorkers() { return Thread.currentThread() == server ? jobs::add : null; }
        @Override public CityRooms planRooms(CityBuilding building) {
            assertNotSame(server, Thread.currentThread());
            assertFalse(Thread.holdsLock(building));
            plans.incrementAndGet();
            building.nearby(16);
            return new CityRooms(building);
        }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            asked.countDown();
            try { assertTrue(arrived.await(20, TimeUnit.SECONDS)); }
            catch (InterruptedException stopped) { throw new AssertionError(stopped); }
            if (missing) throw new MissingTerrainException("No map");
            return new CitySource.Features(List.of(), List.of());
        }
        CityBuilding building(int id) {
            return new CityBuilding(new Building(id, List.of(new double[]{0,0, 9,0, 9,12, 0,12}), 9, 0, ""), 1234, this);
        }
        /** Runs what the server thread asked for, on a worker. */
        void work() {
            for (Runnable job; (job = jobs.poll()) != null;) CompletableFuture.runAsync(job).join();
        }
    }

    private static void awaits(CityBuilding building) {
        assertThrowsExactly(MissingTerrainException.class, building::rooms);
    }

    @Test void theServerThreadNeverWaitsForAWorker() throws Exception {
        Town town = new Town();
        CityBuilding home = town.building(1);
        var worker = CompletableFuture.supplyAsync(home::rooms);
        assertTrue(town.asked.await(20, TimeUnit.SECONDS));
        // The worker is inside nearby(), and can't leave until this thread lets it.
        for (int tick = 0; tick < 3; tick++) awaits(home);
        assertFalse(worker.isDone());
        town.arrived.countDown();
        CityRooms plan = worker.join();
        assertSame(plan, home.rooms(), "the server thread uses a finished plan");
        town.work();
        assertSame(plan, home.rooms());
        assertEquals(1, town.plans.get(), "the request left over plans nothing again");
    }

    @Test void workersAtOnceShareOnePlanOrOneFailure() throws Exception {
        for (boolean missing : new boolean[]{false, true}) {
            Town town = new Town();
            town.missing = missing;
            CityBuilding home = town.building(2);
            List<Thread> workers = new ArrayList<>();
            List<Object> results = java.util.Collections.synchronizedList(new ArrayList<>());
            Runnable ask = () -> {
                try { results.add(home.rooms()); }
                catch (MissingTerrainException failure) { results.add(failure); }
            };
            for (int i = 0; i < 4; i++) {
                Thread worker = new Thread(ask, "rooms worker " + i);
                worker.setDaemon(true);
                worker.start();
                workers.add(worker);
            }
            assertTrue(town.asked.await(20, TimeUnit.SECONDS));
            // One waits for the map, the others for that one.
            for (Thread worker : workers) while (worker.getState() != Thread.State.WAITING
                    && worker.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
            town.arrived.countDown();
            for (Thread worker : workers) worker.join();
            assertEquals(1, town.plans.get());
            assertEquals(4, results.size());
            for (Object result : results) assertSame(results.getFirst(), result);
            assertEquals(missing, results.getFirst() instanceof MissingTerrainException);
        }
    }

    @Test void aFailedPlanCanBeTriedAgain() {
        Town town = new Town();
        town.arrived.countDown();
        town.missing = true;
        CityBuilding home = town.building(3);
        for (int attempt = 1; attempt <= 2; attempt++) {
            awaits(home);
            assertEquals(1, town.jobs.size());
            town.work();
            assertEquals(attempt, town.plans.get());
            assertTrue(town.jobs.isEmpty(), "a failure doesn't queue itself again");
        }
        town.missing = false;
        awaits(home);
        town.work();
        assertNotNull(home.rooms());
        assertEquals(3, town.plans.get());
    }

    @Test void repeatedRequestsQueueOneJobAndManyBuildingsAFew() {
        Town town = new Town();
        town.arrived.countDown();
        CityBuilding home = town.building(4);
        for (int tick = 0; tick < 5; tick++) awaits(home);
        assertEquals(1, town.jobs.size());
        List<CityBuilding> street = new ArrayList<>();
        for (int i = 0; i < 40; i++) street.add(town.building(100 + i));
        for (CityBuilding next : street) awaits(next);
        assertEquals(CityBuilding.MAX_REQUESTED, town.jobs.size());
        // The rest get their turn as they ask again.
        for (int tick = 0; tick < 3; tick++) {
            town.work();
            for (CityBuilding next : street) try { next.rooms(); } catch (MissingTerrainException waiting) { /* next tick */ }
        }
        for (CityBuilding next : street) assertNotNull(next.rooms());
        assertNotNull(home.rooms());
        assertEquals(41, town.plans.get(), "each once");
        assertTrue(town.jobs.isEmpty());
    }

    @Test void theServerThreadAsksForAllHomesOfACubeAtOnce() {
        Town town = new Town();
        town.arrived.countDown();
        List<Building> street = new ArrayList<>();
        for (int i = 0; i < 4; i++) street.add(new Building(i + 1, List.of(new double[]{i*4,0, i*4+4,0, i*4+4,12, i*4,12}), 9, 0, ""));
        java.util.Map<Long, CityBuilding> made = new java.util.concurrent.ConcurrentHashMap<>();
        CityPlan plan = CompletableFuture.supplyAsync(() -> CityPlan.build(0, 0, 1, town, new CitySource.Features(street, List.of()),
                b -> made.computeIfAbsent(b.id(), id -> new CityBuilding(b, 1234, town)))).join();
        plan.awaitRooms(-64, -49);
        assertTrue(town.jobs.isEmpty(), "a cube far below needs no rooms");
        assertThrowsExactly(MissingTerrainException.class, () -> plan.awaitRooms(64, 79));
        assertEquals(4, town.jobs.size());
        town.work();
        plan.awaitRooms(64, 79);
        assertEquals(4, town.plans.get());
    }
}
