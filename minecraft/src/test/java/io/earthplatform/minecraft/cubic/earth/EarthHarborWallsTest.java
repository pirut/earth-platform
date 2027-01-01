package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A harbour wall as the generator makes it: whole, level and of bare stone, near and far. */
class EarthHarborWallsTest {
    private static final int TOP = EarthGenerator.SEA + EarthGenerator.HARBOR_WALL;
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** As Papeete's: a wall 56 blocks wide that runs out to sea aslant from a coast in the south, with grass on one of its edges. */
    private static EarthShorelineTest.SyntheticWorld wall() throws Exception {
        return new EarthShorelineTest.SyntheticWorld((x, z) -> z > 700 ? 6 : Math.abs(x - z / 2.0) < 28 && z > -700 ? 0.6 : -10,
                (x, z) -> z > 700 ? WorldCoverSource.GRASSLAND : Math.abs(x - z / 2.0) < 28 && z > -700 ? x - z / 2.0 > 18 ? WorldCoverSource.GRASSLAND : WorldCoverSource.BUILT_UP
                        : WorldCoverSource.WATER);
    }

    private EarthGenerator earth(EarthShorelineTest.SyntheticWorld world, String name, boolean v2) throws Exception {
        EarthGenerator earth = EarthRoadlessTest.earth(world, RoadFixture.atSea(folder.resolve(name), EarthRoadlessTest.piece(world, "", "motorway", -300, 300, 1000)));
        if (v2) earth.enableShoreV2(); else earth.enableShoreV1();
        earth.enableHydrologyV2();
        return earth;
    }

    @Test void itIsWholeLevelAndBareStoneNearAndFar() throws Exception {
        try (var world = wall()) {
            EarthGenerator earth = earth(world, "a", true);
            int[] at = new int[2];
            for (int level = 0; level <= 5; level++) for (int z = -640; z <= 560; z += Math.max(4, 1 << level)) {
                int x = world.homeX + z / 2, depth = world.homeZ + z;
                String where = "level " + level + " at " + z;
                earth.farGround(level, x, depth, at);
                assertEquals(DRY, at[1], where);
                assertEquals(TOP, at[0], where);
                var surface = earth.farSurface(level, x, depth, at[0], at[1], 0);
                assertEquals(Blocks.STONE, surface.top().getBlock(), where);
                assertEquals(0, surface.trees() + surface.grass() + surface.flowers(), where);
                if (level > 3) continue;
                earth.farGround(level, x + 120, depth, at);
                assertEquals(EarthGenerator.SEA, at[1], "the water beside it, " + where);
            }
            // Side by side across it there is no stripe, no step and no sand.
            for (int z = -400; z <= 400; z += 50) for (int across = -18; across <= 18; across++) {
                earth.ground(world.homeX + z / 2 + across, world.homeZ + z, at);
                assertEquals(TOP, at[0], across + " across, at " + z);
            }
        }
    }

    @Test void olderShoresKeepWhatTheyHad() throws Exception {
        try (var world = wall()) {
            EarthGenerator earth = earth(world, "a", false);
            int[] at = new int[2];
            int cut = 0;
            for (int z = -640; z <= 560; z += 4) {
                earth.ground(world.homeX + z / 2, world.homeZ + z, at);
                if (at[1] != DRY) cut++;
            }
            assertTrue(cut > 20, "cut by the rule for bridges: " + cut);
        }
    }

    /** A railway's deck that the map lacks, from bank to bank and aslant: cleared, and no speck of it left in the water. */
    @Test void aClearedDeckLeavesNoSpecks() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> Math.abs(z) > 500 ? 6 : Math.abs(x - z / 3.0) < 29 ? 0.6 : -10,
                (x, z) -> Math.abs(z) > 500 ? WorldCoverSource.GRASSLAND : Math.abs(x - z / 3.0) < 29 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            EarthGenerator earth = earth(world, "a", true);
            int n = 360, specks = 0;
            boolean[] land = new boolean[n * n];
            int[] at = new int[2];
            for (int k = 0; k < n * n; k++) {
                earth.ground(world.homeX - n / 2 + k % n, world.homeZ - n / 2 + k / n, at);
                land[k] = at[1] == DRY;
            }
            StringBuilder where = new StringBuilder();
            for (int z = 4; z < n - 4; z++) for (int x = 4; x < n - 4; x++) {
                if (!land[z * n + x]) continue;
                boolean alone = true;
                for (int d = -4; d <= 4; d++) alone &= !land[(z - 4) * n + x + d] && !land[(z + 4) * n + x + d] && !land[(z + d) * n + x - 4] && !land[(z + d) * n + x + 4];
                if (alone) { specks++; where.append(' ').append(x).append(',').append(z); }
            }
            assertEquals(0, specks, where.toString());
        }
    }

    /** Water shut in by land, as the Caspian 28 metres under the sea, the Dead Sea, a polder and a lake: its piers are no walls that stand at the sea's level. */
    @Test void waterAtAnotherLevelHasNone() throws Exception {
        for (int level : new int[] {0, -28, -430, -5, 5}) try (var world = new EarthShorelineTest.SyntheticWorld(
                (x, z) -> level + (Math.abs(x) > 2500 || z > 700 || z < -2500 ? 8 : Math.abs(x) < 28 && z > -700 ? 0.6 : -0.2),
                (x, z) -> Math.abs(x) > 2500 || z > 700 || z < -2500 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 28 && z > -700 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            EarthGenerator earth = EarthRoadlessTest.earth(world, RoadFixture.map(folder.resolve("level" + level), EarthRoadlessTest.piece(world, "", "motorway", -300, 300, 1000)));
            earth.enableShoreV2();
            earth.enableHydrologyV4();
            int[] at = new int[2];
            for (int far = 0; far <= 4; far++) for (int z = -640; z <= 560; z += 40) {
                earth.farGround(far, world.homeX, world.homeZ + z, at);
                boolean stone = at[1] == DRY && earth.farSurface(far, world.homeX, world.homeZ + z, at[0], at[1], 0).top().is(Blocks.STONE);
                assertEquals(level == 0, stone && at[0] == TOP, "water at " + level + ", far level " + far + ", at " + z + ": " + at[0] + ", " + at[1]);
                if (level != 0) assertTrue(Math.abs(at[0] - EarthGenerator.SEA - level) <= 12, "the ground there is by its own water: " + at[0]);
            }
        }
    }

    /** Walls are read from wider pixels than bridges are: a column of those that stands without the map is not for keeps. */
    @Test void theWidestVoxelsWithWallsWaitForTheMap() throws Exception {
        EarthSettings wide = new EarthSettings(36.2, -75.8, 2.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, wide, (x, z) -> z > 700 ? 6 : Math.abs(x) < 22 && z > -500 ? 0.6 : -10,
                (x, z) -> z > 700 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 22 && z > -500 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            for (boolean v2 : new boolean[] {true, false}) {
                EarthGenerator lacking = new EarthGenerator(1234L, EarthShorelineTest.biomes, wide, world.tiles, world.cover, null, null, null, null, RoadFixture.none(folder.resolve("none" + v2)));
                if (v2) lacking.enableShoreV2(); else lacking.enableShoreV1();
                int level = 6, width = io.earthplatform.minecraft.cubic.far.Far.width(level);
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                // Asked near by first, so that the map knows what it lacks.
                lacking.ground(world.homeX, world.homeZ, new int[2]);
                lacking.farColumn(level, Math.floorDiv(world.homeX, width), Math.floorDiv(world.homeZ, width), out);
                assertEquals(v2, out.provisional, v2 ? "shore v2" : "shore v1 has no walls");
            }
        }
    }

    @Test void anyOrderGivesTheSame() throws Exception {
        try (var world = wall()) {
            EarthGenerator one = earth(world, "a", true), other = earth(world, "b", true);
            int n = 200;
            int[][] was = new int[n * n][2];
            for (int k = 0; k < n * n; k++) one.farGround(k % 3, world.homeX - 500 + k % n * 5, world.homeZ - 800 + k / n * 8, was[k]);
            int[] is = new int[2];
            for (int k = n * n - 1; k >= 0; k--) {
                other.farGround(k % 3, world.homeX - 500 + k % n * 5, world.homeZ - 800 + k / n * 8, is);
                assertArrayEquals(was[k], is, "at " + k % n + ", " + k / n);
            }
        }
    }

    private interface Far { void test(Sea sea) throws Exception; }
    /** @param late a land cover that lacks the file to the east until it arrives, and {@code whole} one that never does */
    private record Sea(EarthShorelineTest.SyntheticWorld world, WorldCoverSource late, WorldCoverSource whole, Callable<Void> arrive) {}

    /**
     * A sea 28 metres under the ocean with a pier in it, whose long channel to the east runs on to the edge of the land cover's file and
     * ends on land in the next. While that is refused it is taken for the open sea.
     *
     * @param away degrees from the pier to the next file
     */
    private void shutInByARefusedFile(double away, Far test) throws Exception {
        EarthSettings at = EarthSettings.at(37.5, -75 - away), beyond = EarthSettings.at(37.5, -75 + away);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at, (x, z) -> -28 + (sea(x, z) ? -0.2 : pier(x, z) ? 0.6 : 8),
                (x, z) -> pier(x, z) ? WorldCoverSource.BUILT_UP : sea(x, z) ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND);
             var next = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, beyond, (x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND);
             var client = HttpClient.newHttpClient()) {
            AtomicBoolean refused = new AtomicBoolean(true);
            var gate = LocalServers.create();
            for (boolean lacks : new boolean[] {true, false}) gate.createContext(lacks ? "/late/" : "/whole/", exchange -> {
                try (exchange) {
                    String file = exchange.getRequestURI().getPath().replaceFirst("^/[a-z]+/", "");
                    boolean east = file.contains("W075");
                    if (lacks && east && refused.get()) { exchange.sendResponseHeaders(403, -1); return; }
                    var ask = HttpRequest.newBuilder((east ? next : world).coverBase.resolve(file));
                    String range = exchange.getRequestHeaders().getFirst("Range");
                    if (range != null) ask.header("Range", range);
                    var answer = client.send(ask.build(), HttpResponse.BodyHandlers.ofByteArray());
                    answer.headers().firstValue("Content-Range").ifPresent(value -> exchange.getResponseHeaders().set("Content-Range", value));
                    exchange.sendResponseHeaders(answer.statusCode(), answer.body().length == 0 ? -1 : answer.body().length);
                    exchange.getResponseBody().write(answer.body());
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            gate.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            gate.start();
            String base = "http://127.0.0.1:" + gate.getAddress().getPort();
            try (var late = new WorldCoverSource(URI.create(base + "/late/"), null, true, 64, 8, Duration.ofSeconds(10));
                 var whole = new WorldCoverSource(URI.create(base + "/whole/"), null, true, 64, 8, Duration.ofSeconds(10))) {
                test.test(new Sea(world, late, whole, () -> {
                    refused.set(false);
                    var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                    forget.setAccessible(true);
                    forget.invoke(late);
                    int before = late.arrivalCounter().getAsInt();
                    for (int wait = 0; wait < 1000 && late.arrivalCounter().getAsInt() == before; wait++) {
                        late.askRefused();
                        Thread.sleep(10);
                    }
                    assertTrue(late.arrivalCounter().getAsInt() > before, "the file has come");
                    return null;
                }));
            } finally { gate.stop(0); }
        }
    }

    private static boolean pier(double x, double z) { return Math.abs(x) < 28 && z > -700 && z <= 700; }
    private static boolean sea(double x, double z) { return !pier(x, z) && (Math.abs(x) < 2500 && z > -2500 && z <= 700 || x >= 2500 && Math.abs(z + 1000) < 300); }

    private EarthGenerator far(Sea sea, WorldCoverSource cover, String name, boolean v4, boolean floor) throws Exception {
        EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, sea.world.generator.settings(), sea.world.tiles, cover, null, null, null, null,
                RoadFixture.map(folder.resolve(name), EarthRoadlessTest.piece(sea.world, "", "motorway", -300, 300, 1000)));
        earth.enableShoreV2();
        if (v4) earth.enableHydrologyV4(); else earth.enableHydrologyV2();
        if (floor) earth.enableSeaFloor();
        return earth;
    }

    /** The ground, water and top along the pier and beside it, near and far. */
    private static List<String> columns(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) {
        List<String> all = new ArrayList<>();
        int[] at = new int[2];
        for (int level = 0; level <= 5; level++) for (int z = -640; z <= 560; z += 80) for (int x = -60; x <= 60; x += 20) {
            earth.farGround(level, world.homeX + x, world.homeZ + z, at);
            all.add("level " + level + " at " + x + ", " + z + ": " + at[0] + " " + at[1] + " " + earth.farSurface(level, world.homeX + x, world.homeZ + z, at[0], at[1], 0).top());
        }
        return all;
    }

    private static int stone(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) {
        int[] at = new int[2];
        int stone = 0;
        for (int z = -640; z <= 560; z += 80) {
            earth.ground(world.homeX, world.homeZ + z, at);
            if (at[1] == DRY && at[0] == TOP) stone++;
        }
        return stone;
    }

    /** A file far along the water, more cells off than those read round a place, makes a shut-in sea the ocean until it comes: then nothing of that is left. */
    @Test void aWallMadeWithoutAFarFileGoesOnceItComes() throws Exception {
        for (int world = 0; world < 3; world++) {
            boolean v4 = world < 2, floor = world == 1;
            String name = "far" + world;
            shutInByARefusedFile(0.15, sea -> {
                EarthGenerator late = far(sea, sea.late, name, v4, floor), clean = far(sea, sea.whole, name + "clean", v4, floor);
                assertEquals(16, stone(late, sea.world), "a wall at the ocean's level while the file is refused");
                columns(late, sea.world);
                sea.arrive.call();
                assertEquals(columns(clean, sea.world), columns(late, sea.world), name);
                assertEquals(0, stone(late, sea.world));
            });
        }
    }

    /** The surface alone is asked for where the ground was made before, and hears of the file too. */
    @Test void theSurfaceHearsOfAFileByItself() throws Exception {
        shutInByARefusedFile(0.15, sea -> {
            EarthGenerator late = far(sea, sea.late, "surface", true, false);
            assertEquals(Blocks.STONE, late.farSurface(0, sea.world.homeX, sea.world.homeZ, TOP, DRY, 0).top().getBlock());
            sea.arrive.call();
            assertNotEquals(Blocks.STONE, late.farSurface(0, sea.world.homeX, sea.world.homeZ, TOP, DRY, 0).top().getBlock());
        });
    }

    /** One that a thread was still making when the file came is not kept, by that thread either. */
    @Test void aThreadAtWorkWhileTheFileComesPutsNoOldWallBack() throws Exception {
        shutInByARefusedFile(0.15, sea -> {
            EarthGenerator late = far(sea, sea.late, "thread", true, false), clean = far(sea, sea.whole, "threadclean", true, false);
            CountDownLatch asked = new CountDownLatch(1), go = new CountDownLatch(1);
            // The walk along the water waits once it has read a place whose file is refused.
            var water = EarthGenerator.class.getDeclaredMethod("coverWater", int.class, int.class);
            water.setAccessible(true);
            var finder = EarthGenerator.class.getDeclaredField("seaFinder");
            finder.setAccessible(true);
            var made = finder.getType().getDeclaredConstructors()[0];
            made.setAccessible(true);
            finder.set(late, made.newInstance(0, new OpenSea((cx, cz) -> {
                try {
                    long[] mask = (long[]) water.invoke(late, cx, cz);
                    if (mask.length > 2 * 16 * 16 / 64) {
                        asked.countDown();
                        assertTrue(go.await(20, TimeUnit.SECONDS));
                    }
                    return mask;
                } catch (ReflectiveOperationException | InterruptedException e) { throw new IllegalStateException(e); }
            })));
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try {
                int x = sea.world.homeX, z = sea.world.homeZ;
                Future<?> early = worker.submit(() -> late.farGround(3, x, z, new int[2]));
                assertTrue(asked.await(20, TimeUnit.SECONDS));
                sea.arrive.call();
                late.freshCover();
                go.countDown();
                early.get(60, TimeUnit.SECONDS);
                List<String> there = columns(clean, sea.world);
                assertEquals(there, worker.submit(() -> columns(late, sea.world)).get(60, TimeUnit.SECONDS), "the thread that made it");
                assertEquals(there, columns(late, sea.world), "and any other");
            } finally { go.countDown(); worker.shutdownNow(); }
        });
    }

    /** A file refused next to a wall is noted in worlds with no floor of the sea and older lakes, too. */
    @Test void aFileRefusedNearByIsNotedInOlderWorldsToo() throws Exception {
        shutInByARefusedFile(0.012, sea -> {
            EarthGenerator late = far(sea, sea.late, "near", false, false);
            var beside = late.grid().tryGeographic(sea.world.homeX + 200, sea.world.homeZ);
            long mark = late.lackMark();
            assertTrue(late.seaLevelAt(beside.latitude(), beside.longitude()));
            var still = late.lackedSince(mark);
            assertNotNull(still, "it lacks the file");
            assertTrue(still.getAsBoolean());
            sea.arrive.call();
            assertFalse(still.getAsBoolean(), "and is made again once it is there");
            mark = late.lackMark();
            assertFalse(late.seaLevelAt(beside.latitude(), beside.longitude()));
            assertNull(late.lackedSince(mark));
        });
    }
}
