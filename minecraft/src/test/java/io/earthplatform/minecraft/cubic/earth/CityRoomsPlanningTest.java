package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.TerrainNotYetException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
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
        volatile boolean missing, refusing;
        RoomPlans kept;

        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public Executor roomWorkers() { return Thread.currentThread() == server ? this::queue : null; }
        private void queue(Runnable job) {
            if (refusing) throw new RejectedExecutionException("The workers are shutting down");
            jobs.add(job);
        }
        @Override public RoomPlans roomPlans() { return kept; }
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

    /** Told to ask again in a moment: a worker is on it. */
    private static void awaits(CityBuilding building) {
        assertThrowsExactly(TerrainNotYetException.class, building::rooms);
    }
    /** Told only that they are missing, as a worker just could not plan them: nobody waits for that. */
    private static void lacks(CityBuilding building) {
        assertThrowsExactly(MissingTerrainException.class, building::rooms);
    }

    /** As if the time a failure counts for had passed since. */
    private static void later(CityBuilding building) throws Exception {
        var failed = CityBuilding.class.getDeclaredField("roomsFailed");
        failed.setAccessible(true);
        Long at = (Long) failed.get(building);
        if (at != null) failed.set(building, at - AskedLater.PAUSE);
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

    @Test void aFailedPlanCanBeTriedAgain() throws Exception {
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
            for (int tick = 0; tick < 3; tick++) lacks(home);
            assertTrue(town.jobs.isEmpty(), "and no worker is asked while it counts");
            later(home);
        }
        town.missing = false;
        awaits(home);
        town.work();
        assertNotNull(home.rooms());
        assertEquals(3, town.plans.get());
    }

    @Test void aCubeWithOneHomeNobodyCouldPlanIsNotWaitedFor() throws Exception {
        Town town = new Town();
        town.arrived.countDown();
        java.util.Map<Long, CityBuilding> homes = new java.util.concurrent.ConcurrentHashMap<>();
        CityPlan plan = row(town, homes);
        assertThrowsExactly(TerrainNotYetException.class, () -> plan.rooms(64, 79));
        // One of the three fails, and the other two are still to come.
        town.missing = true;
        CompletableFuture.runAsync(town.jobs.poll()).join();
        assertThrowsExactly(MissingTerrainException.class, () -> plan.rooms(64, 79));
        town.missing = false;
        town.work();
        assertThrowsExactly(MissingTerrainException.class, () -> plan.rooms(64, 79), "the one that failed is not asked for yet");
        assertTrue(town.jobs.isEmpty());
        for (CityBuilding home : homes.values()) later(home);
        assertThrowsExactly(TerrainNotYetException.class, () -> plan.rooms(64, 79));
        town.work();
        assertEquals(3, plan.rooms(64, 79).size());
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
        plan.rooms(-64, -49);
        assertTrue(town.jobs.isEmpty(), "a cube far below needs no rooms");
        assertThrowsExactly(TerrainNotYetException.class, () -> plan.rooms(64, 79));
        assertEquals(4, town.jobs.size());
        town.work();
        plan.rooms(64, 79);
        assertEquals(4, town.plans.get());
    }

    @Test void aRefusedRequestCanBeMadeAgain() throws Exception {
        Town town = new Town();
        town.arrived.countDown();
        town.refusing = true;
        List<CityBuilding> street = new ArrayList<>();
        // More than fit in the queue: were a refused one still counted, the last could never ask.
        for (int i = 0; i < CityBuilding.MAX_REQUESTED + 1; i++) street.add(town.building(200 + i));
        for (CityBuilding home : street) lacks(home);
        assertTrue(town.jobs.isEmpty());
        town.refusing = false;
        CityBuilding last = street.getLast();
        later(last);
        awaits(last);
        assertEquals(1, town.jobs.size());
        town.work();
        assertNotNull(last.rooms());
    }

    @Test void aBuildingNobodyCanEnterNeverTakesAWorker() {
        Town town = new Town();
        CityBuilding shed = new CityBuilding(new Building(300, List.of(new double[]{0,0, 4,0, 4,4, 0,4}), 2, 0, ""), 1234, town);
        assertFalse(shed.home || shed.entered, "too low to stand in");
        assertNull(shed.rooms().plan);
        assertTrue(town.jobs.isEmpty());
        assertEquals(0, town.plans.get());
    }

    @Test void aBuildingThatIsNoHomeIsPlannedOnceLikeOne() {
        Town town = new Town();
        town.arrived.countDown();
        CityBuilding office = new CityBuilding(new Building(301, List.of(new double[]{0,0, 40,0, 40,30, 0,30}), 60, 0, ""), 1234, town);
        assertTrue(office.entered && !office.home);
        for (int tick = 0; tick < 3; tick++) awaits(office);
        assertEquals(1, town.jobs.size());
        town.work();
        assertNotNull(office.rooms().storeys);
        assertEquals(1, town.plans.get());
    }

    /** The storeys of a large building are made by workers too, those a cube reads before it is filled. */
    @Test void theServerThreadNeverPlansAStorey() {
        for (io.earthplatform.geography.globe.CityUse use : new io.earthplatform.geography.globe.CityUse[]{io.earthplatform.geography.globe.CityUse.HOME, io.earthplatform.geography.globe.CityUse.OFFICE}) {
            Town town = new Town();
            town.arrived.countDown();
            town.kept = new RoomPlans(RoomPlans.LIMIT);
            Building mapped = new Building(302, List.of(new double[]{0,0, 90,0, 90,60, 0,60}), 60, 0, "", null, use);
            CityBuilding tower = new CityBuilding(mapped, 1234, town);
            CityPlan plan = CompletableFuture.supplyAsync(() -> CityPlan.build(32, 16, 1, town, new CitySource.Features(List.of(mapped), List.of()), b -> tower)).join();
            for (int y = 64; y < 128; y += 16) {
                int from = y;
                // From the ninth storey on they share the plans of those below.
                if (from < 96) assertThrowsExactly(TerrainNotYetException.class, () -> plan.rooms(from, from + 15), "nobody has planned these storeys");
                else try { plan.rooms(from, from + 15); } catch (MissingTerrainException later) { assertEquals(112, from, "only the highest storey is one of its own"); }
                town.work();
                CityRooms rooms = plan.rooms(from, from + 15).getFirst();
                long before = rooms.storeys.bytes();
                for (CityPlan.Cell cell : plan.cells) for (int k = 0; k < 16; k++) cell.state(from + k, 1, CitySampling.NEAR);
                assertEquals(before, rooms.storeys.bytes(), "filling a cube plans nothing more");
                assertTrue(town.jobs.isEmpty());
                assertEquals(rooms.bytes(), town.kept.awaitedBytes(), "what came later is counted too");
            }
            assertDoesNotThrow(() -> plan.rooms(64, 127), "all of them stay");
            assertEquals(1, town.plans.get());
        }
    }

    @Test void roomsThatGrowAreCountedAsTheyAre() {
        Town town = new Town();
        RoomPlans plans = new RoomPlans(5000, 5000);
        long[] size = {1000};
        CityRooms rooms = new CityRooms(town.building(1), null) {
            @Override long bytes() { return size[0]; }
        };
        plans.use(rooms);
        size[0] = 3_000;
        assertEquals(1000, plans.bytes());
        plans.use(rooms);
        assertEquals(3000, plans.bytes());
        plans.await(rooms);
        size[0] = 4000;
        plans.use(rooms);
        assertEquals(4000, plans.awaitedBytes());
        size[0] = 9000;
        plans.release(List.of(rooms));
        assertEquals(0, plans.awaitedBytes());
        plans.shed();
        assertEquals(0, plans.bytes());
    }

    /** Rooms of a given size without a plan. */
    private static CityRooms sized(Town town, int id, int bytes) {
        return new CityRooms(town.building(id), null) {
            @Override long bytes() { return bytes; }
        };
    }

    @Test void plansStayWithinTheirLimitAndTheLastUsedStayLongest() {
        Town town = new Town();
        RoomPlans plans = new RoomPlans(1000);
        List<CityRooms> all = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            CityRooms next = sized(town, i, 200);
            all.add(next);
            plans.use(next);
            // One home every cube uses.
            plans.use(all.getFirst());
            assertTrue(plans.bytes() <= 1000 && plans.bytes() == 200L * plans.size(), plans.bytes() + " bytes");
            assertTrue(next.kept && all.getFirst().kept);
        }
        assertEquals(5, plans.size());
        CityRooms huge = sized(town, 99, 5000);
        plans.use(huge);
        assertTrue(huge.kept, "a home over the limit is still there for its own cube");
        plans.use(all.getFirst());
        plans.shed();
        assertEquals(0, plans.bytes());
        assertEquals(0, plans.size());
        assertFalse(huge.kept);
    }

    @Test void aCubeOfManyHomesIsMadeHoweverShortMemoryIs() {
        Town town = new Town();
        town.arrived.countDown();
        // Not even room for one home.
        town.kept = new RoomPlans(1);
        List<Building> street = new ArrayList<>();
        int homes = CityBuilding.MAX_REQUESTED + 4;
        for (int i = 0; i < homes; i++) street.add(new Building(i + 1, List.of(new double[]{i*4,0, i*4+4,0, i*4+4,12, i*4,12}), 9, 0, ""));
        java.util.Map<Long, CityBuilding> made = new java.util.concurrent.ConcurrentHashMap<>();
        List<CityPlan> plans = new ArrayList<>();
        // Every cube along the street, asked for by turns as the server does.
        for (int cx = 0; cx * 4 < homes; cx++) {
            int x = cx * 16;
            plans.add(CompletableFuture.supplyAsync(() -> CityPlan.build(x, 0, 1, town, new CitySource.Features(street, List.of()),
                    b -> made.computeIfAbsent(b.id(), id -> new CityBuilding(b, 1234, town)))).join());
        }
        int ticks = 0;
        for (List<CityPlan> waiting = plans; !waiting.isEmpty(); ticks++) {
            assertTrue(ticks < 10, "asked for and dropped over and over");
            List<CityPlan> next = new ArrayList<>();
            for (CityPlan plan : waiting) try { assertFalse(plan.rooms(64, 79).isEmpty()); } catch (MissingTerrainException pending) { next.add(plan); }
            town.work();
            town.kept.shed();
            System.gc();
            waiting = next;
        }
        assertEquals(homes, town.plans.get(), "each once");
    }

    /** Three homes in one cube, on a worker's plan. */
    private static CityPlan row(Town town) { return row(town, new java.util.concurrent.ConcurrentHashMap<>()); }
    private static CityPlan row(Town town, java.util.Map<Long, CityBuilding> made) {
        List<Building> street = new ArrayList<>();
        for (int i = 0; i < 3; i++) street.add(new Building(i + 1, List.of(new double[]{i*4,0, i*4+4,0, i*4+4,12, i*4,12}), 9, 0, ""));
        return CompletableFuture.supplyAsync(() -> CityPlan.build(0, 0, 1, town, new CitySource.Features(street, List.of()),
                b -> made.computeIfAbsent(b.id(), id -> new CityBuilding(b, 1234, town)))).join();
    }

    @Test void onlyACubeThatHasToComeBackKeepsRoomsWaiting() {
        Town town = new Town();
        town.arrived.countDown();
        town.kept = new RoomPlans(RoomPlans.LIMIT);
        CityPlan plan = row(town);
        // Workers have made all rooms already, so the server's cube is made at once.
        CompletableFuture.runAsync(() -> plan.rooms(64, 79)).join();
        assertEquals(3, plan.rooms(64, 79).size());
        assertEquals(0, town.kept.awaitedBytes(), "nobody waits for these");
        town.kept.shed();
        assertEquals(0, town.kept.size());

        Town other = new Town();
        other.arrived.countDown();
        other.kept = new RoomPlans(RoomPlans.LIMIT);
        CityPlan later = row(other);
        assertThrowsExactly(TerrainNotYetException.class, () -> later.rooms(64, 79));
        other.work();
        long waiting = other.kept.awaitedBytes();
        assertTrue(waiting > 0);
        other.kept.shed();
        assertEquals(waiting, other.kept.bytes(), "they stay for the cube that comes back");
        List<CityRooms> made = later.rooms(64, 79);
        assertEquals(3, made.size());
        other.kept.release(made);
        assertEquals(0, other.kept.awaitedBytes());
        assertEquals(3, other.kept.size(), "the next cube can use them");
        other.kept.shed();
        assertEquals(0, other.kept.bytes());
        assertEquals(3, other.plans.get());
    }

    @Test void waitingRoomsHaveAShareAndTheLastOneAlwaysFits() {
        Town town = new Town();
        RoomPlans plans = new RoomPlans(1000, 400);
        List<CityRooms> all = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            CityRooms next = sized(town, i, 100);
            all.add(next);
            plans.await(next);
            assertTrue(plans.awaitedBytes() <= 400 && plans.bytes() <= 1000, plans.awaitedBytes() + " of " + plans.bytes());
            assertTrue(next.kept);
        }
        plans.shed();
        assertEquals(400, plans.bytes(), "all but what the server waits for");
        for (int i = 36; i < 40; i++) assertTrue(all.get(i).kept);
        CityRooms huge = sized(town, 99, 5000);
        plans.await(huge);
        plans.shed();
        assertTrue(huge.kept, "or it would be planned over and over");
        // Homes in use push out neither it nor each other's last.
        CityRooms used = sized(town, 100, 200);
        plans.use(used);
        assertTrue(huge.kept && used.kept);
        plans.release(List.of(huge));
        plans.use(used);
        assertFalse(huge.kept);
        assertEquals(200, plans.bytes());
    }

    @Test void waitingRoomsCostTheOthersNoTime() {
        Town town = new Town();
        CityBuilding home = town.building(1);
        // Past the limit with rooms that must not go: looking for one to drop has to be quick.
        RoomPlans plans = new RoomPlans(1, Long.MAX_VALUE);
        int[] asked = new int[1];
        for (int i = 0; i < 4000; i++) plans.await(new CityRooms(home, null) {
            @Override long bytes() { asked[0]++; return 100; }
        });
        asked[0] = 0;
        for (int i = 0; i < 1000; i++) plans.use(new CityRooms(home, null) {
            @Override long bytes() { return 100; }
        });
        assertEquals(4001, plans.size());
        assertEquals(0, asked[0]);
        long start = System.nanoTime();
        for (int i = 0; i < 20000; i++) plans.use(new CityRooms(home, null));
        assertTrue(System.nanoTime() - start < 2_000_000_000L, "every use walks the whole list");
    }

    @Test void aWorkerHoldsTheRoomsItIsUsing() {
        Town town = new Town();
        town.arrived.countDown();
        town.kept = new RoomPlans(1);
        CityBuilding a = town.building(1), b = town.building(2);
        CityRooms first = CompletableFuture.supplyAsync(a::takeRooms).join();
        CompletableFuture.runAsync(b::takeRooms).join();
        assertFalse(first.kept, "dropped for the next home");
        assertSame(first, CompletableFuture.supplyAsync(a::rooms).join(), "but not from under a cube that has it");
        assertEquals(2, town.plans.get());
    }
}
