package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterServer;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@link FaintRivers} in the world: ground, water and far terrain where the river map has a line among buildings. */
@Timeout(120)
class EarthFaintRiversTest {
    private static final int DRY = EarthGenerator.DRY, HALF = 160, STEP = 4, SIDE = 2 * HALF / STEP;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static SyntheticWorld town(int cover) throws Exception { return town(cover, 0); }

    /** Level ground, or with a step in it along the line, which is its bank. */
    private static SyntheticWorld town(int cover, int step) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -75.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        return new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> z < 0 ? 500 : 500 + step, (x, z) -> cover);
    }

    static Object field(Object of, String name) throws Exception {
        Field field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    /** A source and a river map whose memories hold a line of the record's pixels, 12 long and one across, through home. */
    static final class Line implements AutoCloseable {
        private static final int TILE = 256, CELL = 16, SIDE_PIXELS = 10 * SurfaceWaterSource.PIXELS_PER_DEGREE;
        final SurfaceWaterSource source = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1));
        final RiverMap map;

        Line(SyntheticWorld world, int percent) throws Exception { this(world, percent, false); }

        /** @param drained whether a stream drained from the elevation runs in it */
        @SuppressWarnings("unchecked")
        Line(SyntheticWorld world, int percent, boolean drained) throws Exception {
            map = new RiverMap(source, new Drainage(world.tiles, null, 4), 64);
            GeoPoint home = world.generator.grid().tryGeographic(world.homeX, world.homeZ);
            int middle = (int) ((home.longitude() + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE), line = (int) ((SurfaceWaterSource.NORTH - home.latitude()) * SurfaceWaterSource.PIXELS_PER_DEGREE);
            var traced = Class.forName(RiverMap.class.getName() + "$Traced").getDeclaredConstructor(long.class, byte[].class, byte[].class, long[].class);
            traced.setAccessible(true);
            Map<Long, Object> tiles = (Map<Long, Object>) field(map, "memory");
            Map<Long, byte[]> seen = (Map<Long, byte[]>) field(source, "memory");
            int across = Math.ceilDiv(SIDE_PIXELS, TILE);
            for (int cy = line / TILE - 2; cy <= line / TILE + 2; cy++) for (int cx = middle / TILE - 2; cx <= middle / TILE + 2; cx++) {
                byte[] strength = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
                long[] streams = drained ? new long[TILE * TILE / 64] : null;
                for (int py = 0; py < TILE; py++) for (int px = 0; px < TILE; px++) {
                    int column = cx * TILE + px, row = cy * TILE + py;
                    boolean in = row == line && Math.abs(column - middle) < 6;
                    if (in) {
                        strength[py * TILE + px] = (byte) 255;
                        cells[py / CELL * (TILE / CELL) + px / CELL] = (byte) 255;
                    }
                    // As wide as the river map marks a stream.
                    if (drained && Math.abs(row - line) < 4 && Math.abs(column - middle) < 9) streams[py * TILE + px >> 6] |= 1L << (px & 63);
                    int sx = column % SIDE_PIXELS, sy = row % SIDE_PIXELS;
                    long key = (long) (row / SIDE_PIXELS * 64 + column / SIDE_PIXELS) << 32 | sy / TILE * across + sx / TILE;
                    seen.computeIfAbsent(key, any -> new byte[TILE * TILE])[sy % TILE * TILE + sx % TILE] = (byte) (in ? percent : 0);
                }
                long key = (long) cy << 32 | cx;
                tiles.put(key, traced.newInstance(key, strength, cells, streams));
            }
        }

        @Override public void close() { source.close(); }
    }

    private static EarthGenerator generator(SyntheticWorld world, Line line, int hydrology, SurfaceWaterSource record) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, line.map);
        if (hydrology == 4) generator.enableHydrologyV4(record); else generator.enableHydrologyV3();
        return generator;
    }

    /** Ground, water and the water of three far levels about home. */
    static int[] columns(SyntheticWorld world, EarthGenerator generator, boolean parallel) {
        int[] all = new int[5 * SIDE * SIDE];
        var order = IntStream.range(0, SIDE * SIDE);
        (parallel ? order.parallel() : order).forEach(k -> {
            int x = world.homeX - HALF + k % SIDE * STEP, z = world.homeZ - HALF + k / SIDE * STEP;
            int[] out = new int[2];
            generator.ground(x, z, out);
            all[5 * k] = out[0];
            all[5 * k + 1] = out[1];
            for (int level = 1; level <= 3; level++) {
                generator.farGround(level, x, z, out);
                all[5 * k + 1 + level] = out[1];
            }
        });
        return all;
    }

    /** Columns with water near, or at a far level. */
    static int wet(int[] columns, int level) {
        int wet = 0;
        for (int k = 1 + level; k < columns.length; k += 5) if (columns[k] != DRY) wet++;
        return wet;
    }

    @Test
    void aFaintLineAmongBuildingsIsGroundNearAndFarAndStaysInOlderWorlds() throws Exception {
        for (int step : new int[] {0, 6}) try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP, step); Line line = new Line(world, 2)) {
            int[] before = columns(world, generator(world, line, 3, null), true);
            int[] now = columns(world, generator(world, line, 4, line.source), true);
            for (int level = 0; level <= 3; level++) {
                assertTrue(wet(before, level) > 300, "v3 has it at level " + level + ": " + wet(before, level));
                assertEquals(0, wet(now, level), "level " + level);
            }
            assertArrayEquals(now, columns(world, generator(world, line, 4, line.source), false), "one thread or many");
            EarthGenerator none = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, null);
            none.enableHydrologyV4(line.source);
            assertArrayEquals(columns(world, none, true), now, "nor is a bank or a bed left of it");
        }
    }

    @Test
    void aLineSeenOftenEnoughOrOnGrassOrUnderTreesStays() throws Exception {
        for (int cover : new int[] {WorldCoverSource.BUILT_UP, WorldCoverSource.GRASSLAND, WorldCoverSource.TREE_COVER, WorldCoverSource.CROPLAND, WorldCoverSource.BARE})
            try (SyntheticWorld world = town(cover); Line line = new Line(world, cover == WorldCoverSource.BUILT_UP ? FaintRivers.SEEN : 0)) {
                assertArrayEquals(columns(world, generator(world, line, 3, null), true), columns(world, generator(world, line, 4, line.source), true), "cover " + cover);
            }
    }

    @Test
    void whereTheRecordIsRefusedItStaysUntilItComes(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true)) {
            EarthGenerator generator = generator(world, line, 4, record);
            int chunkX = world.homeX >> 4, chunkZ = world.homeZ >> 4;
            int[] home = new int[2];
            SlopeWater.Site shadows = (SlopeWater.Site) field(field(generator, "bothSlopes"), "site");
            for (int round = 0; round < 2; round++) {
                // First and last of all, so that what this thread remembers of it is asked for as soon as the record has come.
                generator.ground(world.homeX, world.homeZ, home);
                assertEquals(round == 0, home[1] != DRY, "round " + round);
                // What judges slopes in shadow keeps its verdicts, so it is told no river that is one only for now.
                if (round == 0) assertThrows(RefusedDataException.class, () -> shadows.water(world.homeX, world.homeZ));
                else assertFalse(shadows.water(world.homeX, world.homeZ));
                for (int level = 1; level <= 3; level++) {
                    FarColumn far = new FarColumn();
                    generator.farColumn(level, chunkX >> level, chunkZ >> level, far);
                    assertEquals(round == 0, far.provisional, "level " + level + ", round " + round);
                    assertEquals(round == 1, generator.farDataReady(level, chunkX >> level, chunkZ >> level), "level " + level + ", round " + round);
                }
                long mark = generator.lackMark();
                int[] columns = columns(world, generator, false);
                assertEquals(round == 0, wet(columns, 0) > 300, "round " + round);
                assertEquals(round == 0, generator.lackedSince(mark) != null);
                if (round > 0) assertArrayEquals(columns(world, generator(world, line, 4, record), true), columns, "as if it had always been there");
                if (round > 0) break;
                generator.ground(world.homeX, world.homeZ, home);
                server.status = 206;
                SurfaceWaterServer.forget(record);
                SurfaceWaterServer.fetch(record);
            }
        }
    }

    private static Object call(EarthGenerator generator, String name, Object... with) throws Exception {
        for (var method : EarthGenerator.class.getDeclaredMethods()) if (method.getName().equals(name) && method.getParameterCount() == with.length) {
            method.setAccessible(true);
            return method.invoke(generator, with);
        }
        throw new NoSuchMethodException(name);
    }

    @Test
    void withoutTheRecordItIsAsInTheWorldBefore() throws Exception {
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2)) {
            assertArrayEquals(columns(world, generator(world, line, 3, null), true), columns(world, generator(world, line, 4, null), true));
        }
    }

    /** What a shadow on a mountain keeps of the level water beside it, for a column and for the square of columns it is judged with. */
    @Test
    void whatIsKeptOfAMountainsideDoesNotOutliveTheRefusal(@TempDir Path folder) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -75.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> 500 + Math.max(0, z - 3), (x, z) -> WorldCoverSource.BUILT_UP);
             Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true)) {
            EarthGenerator generator = generator(world, line, 4, record);
            Object ground = generator.shoreElevation(1);
            Object memo = ((ThreadLocal<?>) field(generator, "coverMemo")).get();
            int x = world.homeX, z = world.homeZ + 9;
            for (int round = 0; round < 2; round++) {
                for (int again = 0; again < 2; again++) {
                    long mark = generator.lackMark();
                    assertEquals(round == 1, call(generator, "shouldStripShadowReach", ground, memo, x, z, 1, 0.0, 1.0), "round " + round);
                    assertEquals(round == 0, generator.lackMark() != mark, "a verdict found again lacks what it lacked");
                    mark = generator.lackMark();
                    assertEquals(round == 1, call(generator, "mountainsideLand", ground, memo, x, z, 1), "round " + round);
                    assertEquals(round == 0, generator.lackMark() != mark);
                }
                if (round > 0) break;
                server.status = 206;
                SurfaceWaterServer.forget(record);
                SurfaceWaterServer.fetch(record);
            }
        }
    }

    /** The shore's tiles and the cliffs' read the river too, and are shared by threads and kept. */
    @Test
    void aShoreMadeWhileTheRecordIsRefusedIsMadeAnew(@TempDir Path folder) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -75.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        // The sea begins 40 blocks to the south, and nobody mapped it a mile out. A low bank lies where the river is drawn.
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> z < 40 ? 1.2 + Math.max(0, 1 - Math.abs(z) / 20) : 0,
                (x, z) -> z < 40 ? WorldCoverSource.BUILT_UP : z < 1500 ? WorldCoverSource.WATER : WorldCoverSource.NO_DATA);
             Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true)) {
            EarthGenerator generator = generator(world, line, 4, record);
            generator.enableShoreV2();
            int[][] rounds = new int[2][];
            double[][] shores = new double[2][];
            for (int round = 0; round < 2; round++) {
                shores[round] = shore(world, generator);
                long mark = generator.lackMark();
                assertArrayEquals(shores[round], shore(world, generator));
                assertEquals(round == 0, generator.lackedSince(mark) != null, "what is found again lacks what it lacked, round " + round);
                rounds[round] = columns(world, generator, true);
                shore(world, generator);
                if (round > 0) break;
                server.status = 206;
                SurfaceWaterServer.forget(record);
                SurfaceWaterServer.fetch(record);
            }
            EarthGenerator fresh = generator(world, line, 4, record);
            fresh.enableShoreV2();
            assertArrayEquals(shore(world, fresh), shores[1]);
            assertArrayEquals(columns(world, fresh, true), rounds[1]);
            assertFalse(java.util.Arrays.equals(shores[0], shores[1]), "the river had a shore");
        }
    }

    /** The shore's planes about home, which is asked for first and last of all, so that what this thread remembers is too. */
    private static double[] shore(SyntheticWorld world, EarthGenerator generator) throws Exception {
        EarthShoreV2 shore = (EarthShoreV2) field(generator, "shoreV2");
        int points = 64 * 64;
        double[] all = new double[(points + 2) * EarthShoreV2.PLANES], one = new double[EarthShoreV2.PLANES];
        for (int k = 0; k < points + 2; k++) {
            boolean home = k == 0 || k > points;
            boolean any = home ? shore.at(world.homeX, world.homeZ, 1, one) : shore.at(world.homeX - 128 + (k - 1) % 64 * 4, world.homeZ - 128 + (k - 1) / 64 * 4, 1, one);
            for (int p = 0; p < one.length; p++) all[k * one.length + p] = any ? one[p] : Double.NaN;
        }
        return all;
    }

    @Test
    void whoWaitsForSomethingSharedLacksWhatItLacks(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true);
             var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            EarthGenerator generator = generator(world, line, 4, record);
            var kept = new io.earthplatform.geography.globe.RotatingCache<String, EarthGenerator.Shared<Integer>>(16);
            var inFlight = new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<EarthGenerator.Shared<Integer>>>();
            var made = new java.util.concurrent.atomic.AtomicInteger();
            var begun = new java.util.concurrent.CountDownLatch(1);
            var go = new java.util.concurrent.CountDownLatch(1);
            java.util.function.Supplier<Integer> make = () -> {
                begun.countDown();
                try { go.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                int[] out = new int[2];
                generator.ground(world.homeX, world.homeZ, out);
                return made.incrementAndGet();
            };
            java.util.concurrent.Callable<java.util.function.BooleanSupplier> ask = () -> {
                long mark = generator.lackMark();
                assertEquals(1, generator.shared(kept, inFlight, "tile", make).value());
                return generator.lackedSince(mark);
            };
            var maker = threads.submit(ask);
            begun.await();
            Thread[] second = new Thread[1];
            var waiter = threads.submit(() -> { second[0] = Thread.currentThread(); return ask.call(); });
            while (second[0] == null || second[0].getState() != Thread.State.WAITING) Thread.sleep(1);
            go.countDown();
            var tests = java.util.List.of(maker.get(), waiter.get(), ask.call());
            for (var test : tests) assertTrue(test.getAsBoolean(), "it does while the record is refused");
            server.status = 206;
            SurfaceWaterServer.forget(record);
            SurfaceWaterServer.fetch(record);
            for (var test : tests) assertFalse(test.getAsBoolean(), "but not once it has come");
            long mark = generator.lackMark();
            assertEquals(2, generator.shared(kept, inFlight, "tile", make).value(), "made anew");
            assertEquals(null, generator.lackedSince(mark));
        }
    }

    /** A river traced long ago is read from disk, and nothing of the record with it. */
    @Test
    void whatArrivalFetchesHoldsTheRecordOfItsRivers(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true)) {
            EarthGenerator generator = generator(world, line, 4, record);
            server.status = 206;
            call(generator, "fetchArea", world.homeX, world.homeZ, 300.0, false, true);
            server.status = 403;
            long mark = generator.lackMark();
            assertEquals(0, wet(columns(world, generator, false), 0));
            assertEquals(null, generator.lackedSince(mark));
        }
    }

    @Test
    void withoutANetworkThereIsGroundAndTheWaterStaysForNow() throws Exception {
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2);
             SurfaceWaterSource gone = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1))) {
            int[] before = columns(world, generator(world, line, 3, null), false);
            EarthGenerator generator = generator(world, line, 4, gone);
            long mark = generator.lackMark();
            assertArrayEquals(before, columns(world, generator, false));
            assertTrue(generator.lackedSince(mark) != null, "but not for good");
        }
    }

    /** The internet went away after the river was traced: no host has answered since the record's stopped. */
    @Test
    void whereNoHostAnswersThereIsGroundUntilOneDoes(@TempDir Path folder) throws Exception {
        int port;
        try (var socket = new java.net.ServerSocket(0)) { port = socket.getLocalPort(); }
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2);
             SurfaceWaterSource silent = new SurfaceWaterSource(URI.create("http://127.0.0.1:" + port + "/"), folder, true, 64, 1, Duration.ofSeconds(1), true)) {
            int[] before = columns(world, generator(world, line, 3, null), false);
            EarthGenerator generator = generator(world, line, 4, silent);
            columnsOrMissing(world, generator);
            long mark = generator.lackMark();
            assertArrayEquals(before, columns(world, generator, false));
            var test = generator.lackedSince(mark);
            assertTrue(test.getAsBoolean());
            try (SyntheticWorld other = town(WorldCoverSource.BUILT_UP)) { other.ground(0, 0, new int[2]); }
            assertFalse(test.getAsBoolean(), "a host has answered");
            // Then it is the record's own server that is down, and its ground waits as for any other.
            assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> generator.ground(world.homeX, world.homeZ, new int[2]));
        }
    }

    /** A thread remembers its last tile for longer than a world may last. */
    @Test
    void whatAThreadRemembersOfAShoreDoesNotHoldTheWorld(@TempDir Path folder) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -75.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> z < 40 ? 1.2 : 0,
                (x, z) -> z < 40 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER);
             Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true)) {
            EarthGenerator generator = generator(world, line, 4, record);
            generator.enableShoreV2();
            shore(world, generator);
            var tile = (EarthGenerator.Shared<?>) field(((ThreadLocal<?>) field(field(generator, "shoreV2"), "last")).get(), "tile");
            assertFalse(tile.lacked().isEmpty(), "made while the record was refused");
            var reached = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
            var next = new java.util.ArrayDeque<Object>(java.util.List.of(tile));
            while (!next.isEmpty()) {
                Object one = next.pop();
                if (!reached.add(one)) continue;
                assertFalse(one instanceof EarthGenerator || one instanceof EarthShoreV2 || one instanceof SurfaceWaterSource, "reaches " + one.getClass());
                if (one instanceof java.util.Collection<?> all) next.addAll(all);
                if (!one.getClass().getName().startsWith("io.earthplatform")) continue;
                for (Field field : one.getClass().getDeclaredFields()) {
                    if (field.getType().isPrimitive() || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                    field.setAccessible(true);
                    if (field.get(one) != null) next.push(field.get(one));
                }
            }
            assertTrue(reached.size() > 3, "the tests were looked into: " + reached.size());
        }
    }

    /** The rule for shadows waits a while before it reads what it lacked again; a column that meets the wait lacks the same as the first. */
    @Test
    void whoMeetsTheWaitOfASilentRecordLacksItOnlyUntilAHostAnswers(@TempDir Path folder) throws Exception {
        int port;
        try (var socket = new java.net.ServerSocket(0)) { port = socket.getLocalPort(); }
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2);
             SurfaceWaterSource silent = new SurfaceWaterSource(URI.create("http://127.0.0.1:" + port + "/"), folder, true, 64, 1, Duration.ofSeconds(1), true);
             var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            columns(world, generator(world, line, 3, null), false);
            EarthGenerator generator = generator(world, line, 4, silent);
            columnsOrMissing(world, generator);
            java.util.concurrent.Callable<java.util.function.BooleanSupplier> ask = () -> {
                long mark = generator.lackMark();
                assertEquals(false, call(generator, "shadedSlope", field(generator, "bothSlopes"), world.homeX, world.homeZ, 1));
                return generator.lackedSince(mark);
            };
            var tests = java.util.List.of(threads.submit(ask).get(), threads.submit(ask).get());
            for (var test : tests) assertTrue(test.getAsBoolean());
            try (SyntheticWorld other = town(WorldCoverSource.BUILT_UP)) { other.ground(0, 0, new int[2]); }
            for (var test : tests) assertFalse(test.getAsBoolean(), "a host has answered");
        }
    }

    private static void columnsOrMissing(SyntheticWorld world, EarthGenerator generator) {
        try { columns(world, generator, false); } catch (io.earthplatform.geography.MissingTerrainException first) { }
    }
}
