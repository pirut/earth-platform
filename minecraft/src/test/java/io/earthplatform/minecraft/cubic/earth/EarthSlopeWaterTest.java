package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.LocalServers;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@link SlopeWater} in the world: columns and far terrain of worlds with {@code earth.hydrology=v4}. */
@Timeout(120)
class EarthSlopeWaterTest {
    private static final int DRY = EarthGenerator.DRY, HALF = 240, STEP = 5, SIDE = 2 * HALF / STEP;
    /** Too little of a slope for the older rules, which strip from 0.15 on. */
    private static final DoubleBinaryOperator OPEN = (x, z) -> 500 + 0.13 * Math.clamp(z, -400, 400);
    /** The same under a wall that keeps the morning sun off. */
    private static final DoubleBinaryOperator SHADED = (x, z) -> OPEN.applyAsDouble(x, z) + 3 * Math.clamp(z - 230, 0, 500);
    private static final IntBinaryOperator WATER = (x, z) -> inBody(x, z) ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
    private static final IntBinaryOperator GRASS = (x, z) -> WorldCoverSource.GRASSLAND;

    private static boolean inBody(double x, double z) { return Math.abs(x) < 130 && Math.abs(z) < 200; }

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static EarthGenerator generator(SyntheticWorld world, RiverMap rivers, int hydrology) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, rivers);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        return generator;
    }

    /** A world with v4 as the game makes one: its rivers from one source, its record from another that asks again for refused files. */
    private static EarthGenerator generator(SyntheticWorld world, RiverMap rivers, SurfaceWaterSource record) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, rivers);
        generator.enableHydrologyV4(record);
        return generator;
    }

    /** Ground and water about home, by {@code order}, on one thread or many. */
    private static int[] columns(SyntheticWorld world, EarthGenerator generator, List<Integer> order, boolean parallel) {
        int[] all = new int[2 * SIDE * SIDE];
        (parallel ? order.parallelStream() : order.stream()).forEach(k -> {
            int[] out = new int[2];
            generator.ground(world.homeX - HALF + k % SIDE * STEP, world.homeZ - HALF + k / SIDE * STEP, out);
            all[2 * k] = out[0];
            all[2 * k + 1] = out[1];
        });
        return all;
    }

    private static List<Integer> inOrder() { return new ArrayList<>(IntStream.range(0, SIDE * SIDE).boxed().toList()); }

    private static int wet(int[] columns) {
        int wet = 0;
        for (int k = 1; k < columns.length; k += 2) if (columns[k] != DRY) wet++;
        return wet;
    }

    /** A wall, in metres, that shades the body from the sun of the equinox at 70 degrees, but not from the summer's. */
    private static final double LOW_WALL = 300;
    private static final int BODY = 260 * 400 / (STEP * STEP);

    @Test
    void aShadowedMountainsideTheLandCoverMapsAsWaterIsLand() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER)) {
            int before = wet(columns(world, generator(world, null, 3), inOrder(), true));
            assertTrue(before > BODY / 2, "v3 is left as it is: " + before);
            assertEquals(0, wet(columns(world, generator(world, null, 4), inOrder(), true)));
        }
    }

    @Test
    void theSameWaterUnderOpenSkyStays() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(OPEN, WATER)) {
            int wet = wet(columns(world, generator(world, null, 4), inOrder(), true));
            assertTrue(wet > BODY / 2, "a new lake on an old glacier's heights: " + wet);
        }
    }

    @Test
    void waterOfTheRecordStaysThoughItLiesInShadow() throws Exception {
        // Stigfossen at Trollstigen: the fall is a patch of the record 50 to 90 m wide on a shaded wall, rarely seen wet, with
        // no stream drained along it. Nothing tells it from a shadow, so all such water is left as v3 has it.
        try (SyntheticWorld world = new SyntheticWorld(SHADED, GRASS); Record none = new Record(world, 20, false); Record stream = new Record(world, 20, true)) {
            for (Record record : List.of(none, stream)) {
                int[] before = columns(world, generator(world, record.map, 3), inOrder(), true);
                assertTrue(wet(before) > BODY / 2, "v3: " + wet(before));
                assertArrayEquals(before, columns(world, generator(world, record.map, 4), inOrder(), true));
            }
        }
    }

    /** The land cover has the west of the body for water, and the river map the rest. */
    private static final IntBinaryOperator WEST = (x, z) -> x < 0 ? WATER.applyAsInt(x, z) : WorldCoverSource.GRASSLAND;

    @Test
    void oneShadowOnBothMapsIsLandOnBoth() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WEST); Record record = new Record(world, 20, false)) {
            int before = wet(columns(world, generator(world, record.map, 3), inOrder(), true));
            assertTrue(before > BODY / 2, "v3 is left as it is: " + before);
            int[] first = columns(world, generator(world, record.map, 4), inOrder(), true);
            assertEquals(0, wet(first));
            List<Integer> order = inOrder();
            Collections.shuffle(order, new Random(329));
            EarthGenerator generator = generator(world, record.map, 4);
            int[] out = new int[2];
            for (int far = 5; far >= 1; far--) for (int z = -HALF; z < HALF; z += 1 << far) for (int x = -HALF; x < HALF; x += 1 << far) {
                generator.farGround(far, world.homeX + x, world.homeZ + z, out);
                assertEquals(DRY, out[1], "level " + far + " at " + x + ", " + z);
            }
            assertArrayEquals(first, columns(world, generator, order, false));
        }
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WEST); Record often = new Record(world, 70, false); Record stream = new Record(world, 20, true)) {
            for (Record record : List.of(often, stream)) assertTrue(wet(columns(world, generator(world, record.map, 4), inOrder(), true)) > BODY / 4, "a real river");
        }
    }

    @Test
    void aRiverOfTheMapStaysUntilTheRecordCanBeRead() throws Exception {
        int[] status = {403};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WEST); SurfaceWaterSource source = record(server); Record record = new Record(world, 20, false)) {
            EarthGenerator generator = generator(world, record.map, source);
            FarColumn far = new FarColumn();
            generator.farColumn(1, world.homeX + 64 >> 5, world.homeZ >> 5, far);
            assertTrue(far.provisional);
            assertTrue(wet(columns(world, generator, inOrder(), false)) > BODY / 2, "as the older rules have it");
            status[0] = 404;
            SurfaceWaterServer.forget(source);
            SurfaceWaterServer.fetch(source);
            assertEquals(0, wet(columns(world, generator, inOrder(), false)), "on the same thread, whose memos held it");
            assertTrue(generator.farDataReady(1, world.homeX + 64 >> 5, world.homeZ >> 5));
        } finally { server.stop(0); }
    }

    /** The shaded body on the land cover, and beside it a strip too narrow to be told for a mountainside by itself. */
    private static final IntBinaryOperator STRIP = (x, z) -> WATER.applyAsInt(x, z) == WorldCoverSource.WATER || x >= 140 && x < 172 && Math.abs(z) < 200 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;

    @Test
    void aRiverRefusedForTheSessionLeavesNothingLackingOnceTheRecordHasCome(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = scaled(36.2, 1, SHADED, STRIP); SurfaceWaterServer server = new SurfaceWaterServer();
             SurfaceWaterSource source = server.source(folder.resolve("water"), true); SurfaceWaterSource traced = server.source(folder.resolve("water"), false)) {
            EarthGenerator generator = generator(world, new RiverMap(traced, null, 64, true, folder.resolve("rivers"), "test"), source);
            int chunkX = world.homeX + 156 >> 4, chunkZ = world.homeZ >> 4;
            assertTrue(wet(columns(world, generator, inOrder(), false)) > BODY / 2, "as the older rules have it");
            for (int round = 0; round < 2; round++) {
                for (int level = 1; level <= 4; level++) {
                    FarColumn far = new FarColumn();
                    generator.farColumn(level, chunkX >> level, chunkZ >> level, far);
                    assertEquals(round == 0, far.provisional, "level " + level + ", round " + round);
                    assertEquals(round == 1, generator.farDataReady(level, chunkX >> level, chunkZ >> level), "level " + level + ", round " + round);
                }
                if (round > 0) break;
                // The server recovers. The rivers' source has the file for dry still, and the record asks again.
                server.status = 206;
                SurfaceWaterServer.forget(traced);
                SurfaceWaterServer.forget(source);
                SurfaceWaterServer.fetch(source);
            }
            long mark = generator.lackMark();
            assertEquals(0, wet(columns(world, generator, inOrder(), false)), "the body and the strip beside it");
            assertEquals(null, generator.lackedSince(mark));
            generator.shedCaches();
            assertEquals(0, wet(columns(world, generator, inOrder(), true)), "judged again in the same session");
        }
    }

    @Test
    void elevationMendedWithoutItsNeighbourSwitchesNoVerdictOff(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = scaled(36.2, 1, SHADED, STRIP); SurfaceWaterServer server = new SurfaceWaterServer()) {
            server.status = 206;
            try (SurfaceWaterSource source = server.source(folder, true); SurfaceWaterSource traced = server.source(folder, false)) {
                int[] mended = {0};
                GlobalElevation.Tiles unclean = new GlobalElevation.Tiles() {
                    @Override public float[] tile(int zoom, int x, int y) { return world.tiles.tile(zoom, x, y); }
                    @Override public GlobalElevation.Reading reading(int zoom, int x, int y) {
                        mended[0]++;
                        return new GlobalElevation.Reading(tile(zoom, x, y), false);
                    }
                };
                EarthGenerator generator = generator(world, new RiverMap(traced, new Drainage(unclean, null, 4), 64), source);
                long mark = generator.lackMark();
                int[] all = columns(world, generator, inOrder(), false);
                assertTrue(mended[0] > 0);
                assertEquals(null, generator.lackedSince(mark));
                assertArrayEquals(columns(world, generator(world, new RiverMap(traced, new Drainage(world.tiles, null, 4), 64), source), inOrder(), true), all, "as with clean tiles");
                assertTrue(wet(all) < BODY / 10, "land but for its streams: " + wet(all));
            }
        }
    }

    /** A lake at 500 m whose western bay the survey reads up its bank, as far as x = -130. */
    private static final DoubleBinaryOperator BANK = (x, z) -> x > 0 ? 500 : 502 - 0.25 * Math.clamp(x, -400, 0);
    private static final IntBinaryOperator BAY = (x, z) -> Math.hypot(x - 260, z) < 262 || x > -130 && x <= 60 && Math.abs(z) < 70 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;

    @Test
    void aBayReadUpItsBankLiesAtItsLakesLevelWhereWaterWasSeen() throws Exception {
        int[] out = new int[2];
        int[] status = {403};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld(BANK, BAY); Record often = new Record(world, 70, false, false); SurfaceWaterSource refused = record(server)) {
            EarthGenerator generator = generator(world, often.map, 4), without = generator(world, null, 4), waiting = generator(world, null, refused);
            waiting.ground(world.homeX + 200, world.homeZ, out);
            int lake = out[1], stepped = 0, guessed = 0, at = 0;
            assertEquals(EarthGenerator.SEA + 500, lake);
            for (int z = -60; z <= 60; z += 6) for (int x = -120; x < 0; x += 6, at++) {
                generator.ground(world.homeX + x, world.homeZ + z, out);
                assertEquals(lake, out[1], "at " + x + ", " + z);
                assertTrue(out[0] < lake);
                generator.farGround(3, world.homeX + x, world.homeZ + z, out);
                assertEquals(lake, out[1], "far at " + x + ", " + z);
                without.ground(world.homeX + x, world.homeZ + z, out);
                if (out[1] != lake) stepped++;
                waiting.ground(world.homeX + x, world.homeZ + z, out);
                if (out[1] != lake) guessed++;
            }
            assertTrue(stepped > at / 5, "nothing says water was seen: " + stepped + " of " + at);
            assertEquals(stepped, guessed, "nor can it be read");
        } finally { server.stop(0); }
    }

    @Test
    void aBaysLevelFoundWithoutTheRecordIsNoted() throws Exception {
        // Only the record can say that its level is the lake's.
        int[] status = {403};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> 500, WATER); SurfaceWaterSource refused = record(server)) {
            EarthGenerator generator = generator(world, null, refused);
            Field lakes = EarthGenerator.class.getDeclaredField("lakeLevels"), memos = EarthGenerator.class.getDeclaredField("coverMemo");
            lakes.setAccessible(true);
            memos.setAccessible(true);
            var lakeLevel = EarthGenerator.class.getDeclaredMethod("lakeLevel", Class.forName(EarthGenerator.class.getName() + "$CoverMemo"), int.class, int.class, int.class);
            lakeLevel.setAccessible(true);
            // Cells fixed in the world, for the country is laid out in them.
            int homeX = Math.floorDiv(world.homeX, 64) * 64, homeZ = Math.floorDiv(world.homeZ, 64) * 64;
            LakeLevels.Ground bank = (x, z) -> Math.hypot(x - homeX - 300, z - homeZ) < 300 ? 500 : 502 - 0.3 * Math.min(x - homeX, 0);
            LakeLevels.WaterMap drawn = (x, z) -> Math.hypot(x - homeX - 300, z - homeZ) < 300 || x > homeX - 90 && x <= homeX + 30 && Math.abs(z - homeZ) < 56 ? LakeLevels.Water.LAKE : LakeLevels.Water.NONE;
            lakes.set(generator, new LakeLevels(drawn, bank));
            for (int k = 0; k < 2; k++) {
                long mark = generator.lackMark();
                assertNotEquals(EarthGenerator.SEA + 500, lakeLevel.invoke(generator, ((ThreadLocal<?>) memos.get(generator)).get(), homeX - 60, homeZ, 1));
                assertTrue(generator.lackedSince(mark) != null, "asked for the " + (k + 1) + ". time");
            }
            status[0] = 404;
            SurfaceWaterServer.forget(refused);
            SurfaceWaterServer.fetch(refused);
            long mark = generator.lackMark();
            assertNotEquals(EarthGenerator.SEA + 500, lakeLevel.invoke(generator, ((ThreadLocal<?>) memos.get(generator)).get(), homeX - 60, homeZ, 1), "never seen wet");
            assertEquals(null, generator.lackedSince(mark));
        } finally { server.stop(0); }
    }

    @Test
    void waterOfTheLandCoverThatWasSeenOrThatAStreamFollowsStays() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER); Record seldom = new Record(world, 20, false, false); Record often = new Record(world, 70, false, false); Record stream = new Record(world, 20, true, false)) {
            assertEquals(0, wet(columns(world, generator(world, seldom.map, 4), inOrder(), true)));
            assertTrue(wet(columns(world, generator(world, often.map, 4), inOrder(), true)) > BODY / 2, "seen wet most of the time");
            assertTrue(wet(columns(world, generator(world, stream.map, 4), inOrder(), true)) > BODY / 2, "a stream drained through it");
        }
    }

    /** A world whose blocks are so many metres across at home, the country laid out in metres. */
    private static SyntheticWorld scaled(double latitude, double metres, DoubleBinaryOperator ground, IntBinaryOperator water) throws Exception {
        EarthSettings settings = new EarthSettings(latitude, -75.8, metres / Math.cos(Math.toRadians(latitude)), MercatorGrid.PROJECTION_ID);
        return new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> ground.applyAsDouble(x * metres, z * metres), (x, z) -> water.applyAsInt((int) Math.round(x * metres), (int) Math.round(z * metres)));
    }

    @Test
    void aBlockOfAnotherLengthChangesNoAnswer() throws Exception {
        // The same place in worlds with their homes on the spot and far to the north or south of it, and at 2 m a block.
        for (double metres : new double[] {0.7, 1, 1.4, 2}) {
            try (SyntheticWorld world = scaled(36.2, metres, SHADED, WATER)) {
                assertEquals(0, wet(columns(world, generator(world, null, 4), inOrder(), true)), metres + " m a block");
            }
            try (SyntheticWorld world = scaled(36.2, metres, OPEN, WATER)) {
                assertTrue(wet(columns(world, generator(world, null, 4), inOrder(), true)) > BODY / 2 / (metres * metres), "under open sky, " + metres + " m a block");
            }
        }
        // South of the equator the sun stands in the north.
        try (SyntheticWorld world = scaled(-36.2, 1, (x, z) -> SHADED.applyAsDouble(x, -z), WATER)) {
            assertEquals(0, wet(columns(world, generator(world, null, 4), inOrder(), true)));
        }
    }

    private static SlopeWater slopes(EarthGenerator generator) throws Exception {
        Field field = EarthGenerator.class.getDeclaredField("coverSlopes");
        field.setAccessible(true);
        return (SlopeWater) field.get(generator);
    }

    private static void forgetRefusals(Object source) throws Exception {
        var forget = source.getClass().getDeclaredMethod("forgetRefusals");
        forget.setAccessible(true);
        forget.invoke(source);
    }

    @Test
    void whereTheRecordIsRefusedWaterStaysUntilItCanBeRead() throws Exception {
        int[] status = {403};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER); SurfaceWaterSource source = record(server); SurfaceWaterSource traced = record(server, false)) {
            RiverMap rivers = new RiverMap(traced, null, 64);
            EarthGenerator generator = generator(world, rivers, source);
            int[] refused = columns(world, generator, inOrder(), true);
            assertTrue(wet(refused) > BODY / 2, "as the older rules have it: " + wet(refused));
            assertEquals(0, slopes(generator).judged());
            // Now the server says there is no such file: water was never seen here.
            status[0] = 404;
            SurfaceWaterServer.forget(source);
            SurfaceWaterServer.fetch(source);
            assertEquals(0, wet(columns(world, generator, inOrder(), true)));
            status[0] = 403;
            SurfaceWaterServer.forget(source);
            generator.shedCaches();
            assertEquals(0, wet(columns(world, generator, inOrder(), true)), "an absent file is an answer and is kept");
        } finally { server.stop(0); }
    }

    /** A server that answers every request for the record with one status. */
    private static HttpServer answering(int[] status) throws Exception {
        HttpServer server = LocalServers.create();
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(status[0], -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static SurfaceWaterSource record(HttpServer server) throws Exception { return record(server, true); }

    private static SurfaceWaterSource record(HttpServer server, boolean asksAgain) throws Exception {
        return new SurfaceWaterSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5), asksAgain);
    }

    @Test
    void whereAServerFailsTheGroundWaitsAndNoShadowIsSavedAsWater() throws Exception {
        int[] status = {500};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER); SurfaceWaterSource source = record(server)) {
            // The river map may have the rivers from its disk cache while the record itself does not answer.
            var shadedSlope = EarthGenerator.class.getDeclaredMethod("shadedSlope", int.class, int.class, int.class);
            shadedSlope.setAccessible(true);
            EarthGenerator probe = generator(world, new RiverMap(source, null, 64), 4);
            for (int k = 0; k < 2; k++) {
                Throwable thrown = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> shadedSlope.invoke(probe, world.homeX, world.homeZ, 1)).getCause();
                assertEquals(MissingTerrainException.class, thrown.getClass());
            }
            EarthGenerator generator = generator(world, new RiverMap(source, null, 64), 4);
            int waited = 0, water = 0;
            // The server is well again half way over the body.
            for (int x = -128; x < 128; x += 16) {
                if (x == 0) status[0] = 404;
                int[] out = new int[2];
                try {
                    generator.ground(world.homeX + x + 8, world.homeZ, out);
                    if (out[1] != DRY) water++;
                } catch (MissingTerrainException missing) {
                    assertFalse(missing instanceof RefusedDataException);
                    waited++;
                }
                if (x == -128) x = -32;
            }
            assertEquals(0, water, "old water saved beside a shadow that is land");
            assertTrue(waited > 0);
            assertEquals(0, wet(columns(world, generator, inOrder(), true)), "and all of it is land once the server answers");
        } finally { server.stop(0); }
    }

    @Test
    void whatWasMadeWithoutARefusedFileIsMadeAnewWhenItComes() throws Exception {
        int[] status = {403};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER); SurfaceWaterSource source = record(server); SurfaceWaterSource traced = record(server, false)) {
            RiverMap rivers = new RiverMap(traced, null, 64);
            EarthGenerator generator = generator(world, rivers, source);
            int chunkX = world.homeX >> 4, chunkZ = world.homeZ >> 4;
            for (int level = 1; level <= 4; level++) {
                FarColumn far = new FarColumn();
                generator.farColumn(level, chunkX >> level, chunkZ >> level, far);
                assertTrue(far.provisional, "level " + level);
                assertFalse(generator.farDataReady(level, chunkX >> level, chunkZ >> level), "level " + level);
            }
            // On this thread, whose memos hold the shores.
            assertTrue(wet(columns(world, generator, inOrder(), false)) > BODY / 2);
            Field tests = EarthGenerator.class.getDeclaredField("mapLacked");
            tests.setAccessible(true);
            assertEquals(1, ((Map<?, ?>) tests.get(generator)).size(), "one test for all that lacked it");
            status[0] = 404;
            SurfaceWaterServer.forget(source);
            // Whoever draws the far view asks whether its data is there, and that has the file asked for.
            for (int wait = 0; wait < 1000 && !generator.farDataReady(1, chunkX >> 1, chunkZ >> 1); wait++) Thread.sleep(10);
            for (int level = 1; level <= 4; level++) {
                assertTrue(generator.farDataReady(level, chunkX >> level, chunkZ >> level), "level " + level);
                FarColumn far = new FarColumn();
                generator.farColumn(level, chunkX >> level, chunkZ >> level, far);
                assertFalse(far.provisional, "level " + level);
            }
            int[] anew = columns(world, generator, inOrder(), false);
            assertEquals(0, wet(anew));
            assertArrayEquals(columns(world, generator(world, rivers, source), inOrder(), true), anew, "as if the file had always been there");
        } finally { server.stop(0); }
    }

    @Test
    void heightsKeptWithoutARefusedFileAreReadAnewWhenItComes() throws Exception {
        int[] status = {403};
        HttpServer server = answering(status);
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER); SurfaceWaterSource source = record(server); SurfaceWaterSource traced = record(server, false)) {
            RiverMap rivers = new RiverMap(traced, null, 64);
            EarthGenerator generator = generator(world, rivers, source);
            assertTrue(generator.waterY(world.homeX, world.homeZ) != DRY, "asked about before its column is made");
            generator.lowestGround(world.homeX + 64 >> 4, world.homeZ >> 4);
            assertTrue(generator.waterY(world.homeX + 64, world.homeZ) != DRY, "and after");
            status[0] = 404;
            SurfaceWaterServer.forget(source);
            SurfaceWaterServer.fetch(source);
            EarthGenerator whole = generator(world, rivers, source);
            for (int x : new int[] {0, 64}) {
                assertEquals(DRY, generator.waterY(world.homeX + x, world.homeZ));
                assertEquals(whole.surfaceY(world.homeX + x, world.homeZ), generator.surfaceY(world.homeX + x, world.homeZ));
            }
        } finally { server.stop(0); }
    }

    /** Ground and water over a strip across a river, by several threads or this one, and how far terrain has it. */
    private static int[] strip(SyntheticWorld world, EarthGenerator generator, int middle, int row, boolean parallel) {
        int across = 65, down = 5;
        int[] all = new int[3 * across * down];
        var order = IntStream.range(0, across * down);
        (parallel ? order.parallel() : order).forEach(k -> {
            int x = middle + (k % across - across / 2) * 4, z = world.homeZ + row + k / across * 7;
            int[] out = new int[2];
            generator.ground(x, z, out);
            all[3 * k] = out[0];
            all[3 * k + 1] = out[1];
            generator.farGround(2, x, z, out);
            all[3 * k + 2] = out[1];
        });
        return all;
    }

    private static int wetStrip(int[] strip) {
        int wet = 0;
        for (int k = 1; k < strip.length; k += 3) if (strip[k] != DRY) wet++;
        return wet;
    }

    @Test
    void aRiverThatWasRefusedDoesNotComeUpBesideGroundMadeWithoutIt(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = scaled(36.2, 1, (x, z) -> 500, GRASS); SurfaceWaterServer server = new SurfaceWaterServer()) {
            MercatorGrid grid = new MercatorGrid(world.generator.settings().metresPerBlock());
            int middle = (int) Math.round(grid.blockX(new GeoPoint(36.2, SurfaceWaterServer.river(-75.8, 0))));
            try (SurfaceWaterSource source = server.source(folder.resolve("water"), true); SurfaceWaterSource traced = server.source(folder.resolve("water"), false)) {
                EarthGenerator generator = generator(world, new RiverMap(traced, null, 64, true, folder.resolve("rivers"), "test"), source);
                int[] here = strip(world, generator, middle, 0, false), many = strip(world, generator, middle, 0, true);
                assertArrayEquals(here, many);
                assertEquals(0, wetStrip(here), "made without the river");
                // Somewhere water is judged by the record, which has it asked for again.
                assertThrows(RefusedDataException.class, () -> source.certainOccurrence(36.2, -75.8));
                server.status = 206;
                SurfaceWaterServer.forget(traced);
                SurfaceWaterServer.forget(source);
                SurfaceWaterServer.fetch(source);
                assertArrayEquals(here, strip(world, generator, middle, 0, false), "this thread's memos");
                assertArrayEquals(here, strip(world, generator, middle, 0, true), "other threads");
                // Ground never asked for before, 200 blocks along the river and beside what was made.
                for (int row : new int[] {35, 200, 400}) assertEquals(0, wetStrip(strip(world, generator, middle, row, true)), "the river starts at " + row);
                generator.shedCaches();
                assertArrayEquals(here, strip(world, generator, middle, 0, true), "made again in the same session");
                EarthGenerator second = generator(world, new RiverMap(traced, null, 64, true, folder.resolve("rivers"), "test"), source);
                assertArrayEquals(here, strip(world, second, middle, 0, true), "left and opened again");
            }
            try (SurfaceWaterSource source = server.source(folder.resolve("water"), true); SurfaceWaterSource traced = server.source(folder.resolve("water"), false)) {
                EarthGenerator next = generator(world, new RiverMap(traced, null, 64, true, folder.resolve("rivers"), "test"), source);
                assertTrue(wetStrip(strip(world, next, middle, 0, true)) > 20, "the next session has it");
            }
        }
    }

    @Test
    void whereAPartOfTheRecordIsRefusedWaterStaysUntilItComes(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = scaled(36.2, 1, SHADED, WATER); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource source = server.source(folder, true)) {
            server.status = 206;
            server.blocks = 403;
            EarthGenerator generator = generator(world, null, source);
            assertTrue(wet(columns(world, generator, inOrder(), true)) > BODY / 2, "as the older rules have it");
            assertEquals(0, slopes(generator).judged());
            server.blocks = 206;
            SurfaceWaterServer.forget(source);
            SurfaceWaterServer.fetch(source);
            assertEquals(0, wet(columns(world, generator, inOrder(), true)), "made anew, and land");
        }
    }

    /** Under a wall so many metres high from z = 230 on. */
    private static DoubleBinaryOperator under(double wall) { return (x, z) -> OPEN.applyAsDouble(x, z) + Math.clamp(3 * (z - 230), 0, wall); }

    @Test
    void lakesUnderWallsInTheFarNorthStay() throws Exception {
        for (double latitude : new double[] {79, 80}) try (SyntheticWorld world = scaled(latitude, 1, SHADED, WATER)) {
            assertTrue(wet(columns(world, generator(world, null, 4), inOrder(), true)) > BODY / 2, "the record has nothing to say at " + latitude);
        }
        try (SyntheticWorld world = scaled(70, 1, under(LOW_WALL), WATER)) {
            assertTrue(wet(columns(world, generator(world, null, 4), inOrder(), true)) > BODY / 2, "in shadow at the equinox, in the sun when it was mapped");
        }
        try (SyntheticWorld world = scaled(70, 1, SHADED, WATER)) {
            assertEquals(0, wet(columns(world, generator(world, null, 4), inOrder(), true)), "a high wall shades it all summer");
        }
        // Where the images are of other seasons too, the low wall is enough.
        try (SyntheticWorld world = scaled(59, 1, under(500), WATER)) {
            assertEquals(0, wet(columns(world, generator(world, null, 4), inOrder(), true)));
        }
    }

    @Test
    void whereTheLandCoverIsRefusedNothingIsJudgedAndNothingKept() throws Exception {
        int[] status = {403};
        HttpServer server = LocalServers.create();
        server.start();
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER)) {
            server.createContext("/", exchange -> {
                if (status[0] != 200) exchange.sendResponseHeaders(status[0], -1);
                else {
                    var from = (java.net.HttpURLConnection) world.coverBase.resolve(exchange.getRequestURI().getPath().substring(1)).toURL().openConnection();
                    from.setRequestProperty("Range", exchange.getRequestHeaders().getFirst("Range"));
                    int code = from.getResponseCode();
                    byte[] body = code == 206 ? from.getInputStream().readAllBytes() : new byte[0];
                    if (code == 206) exchange.getResponseHeaders().set("Content-Range", from.getHeaderField("Content-Range"));
                    exchange.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            try (WorldCoverSource cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5))) {
                EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, cover, null, null, null);
                generator.enableHydrologyV4();
                SlopeWater slopes = slopes(generator);
                long[] later = {0};
                slopes.clock = () -> System.nanoTime() + later[0];
                for (int k = 0; k < 3; k++) assertThrows(MissingTerrainException.class, () -> slopes.mountainside(world.homeX, world.homeZ, 1));
                assertFalse(columns(world, generator, inOrder(), true).length == 0, "the ground does not wait");
                assertEquals(0, slopes.held());
                status[0] = 200;
                forgetRefusals(cover);
                later[0] = SlopeWater.RETRY;
                assertTrue(slopes.mountainside(world.homeX, world.homeZ, 1));
            }
        } finally { server.stop(0); }
    }

    @Test
    void waterOfAnotherBodyAcrossADryGapIsNoReasonAndNoOrderChangesIt() throws Exception {
        // Some fifteen blocks from the shaded slope lies water that joins the sea to the south and a glacier to the north, so
        // that LakeLevels tells either of the two for it, whichever it met first.
        IntBinaryOperator water = (x, z) -> x >= -145 || x < -300 ? WATER.applyAsInt(x, z)
                : z > 260 ? WorldCoverSource.NO_DATA : z < -260 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.WATER;
        var shadedSlope = EarthGenerator.class.getDeclaredMethod("shadedSlope", int.class, int.class, int.class);
        shadedSlope.setAccessible(true);
        try (SyntheticWorld world = new SyntheticWorld(SHADED, water)) {
            List<int[]> at = new ArrayList<>();
            for (int size = 1; size <= 32; size *= 2) for (int z = -200; z < 200; z += 16) for (int x = -160; x < 0; x += 5) at.add(new int[] {x, z, size});
            boolean[] want = null;
            for (int round = 0; round < 5; round++) {
                List<Integer> order = new ArrayList<>(IntStream.range(0, at.size()).boxed().toList());
                if (round == 1) Collections.reverse(order);
                if (round > 1) Collections.shuffle(order, new Random(round));
                EarthGenerator generator = generator(world, null, 4);
                // Water met first at one end or the other.
                if (round > 0) shadedSlope.invoke(generator, world.homeX - 220, world.homeZ + (round % 2 == 0 ? 250 : -250), 1);
                boolean[] got = new boolean[at.size()];
                for (int k : order) got[k] = (boolean) shadedSlope.invoke(generator, world.homeX + at.get(k)[0], world.homeZ + at.get(k)[1], at.get(k)[2]);
                if (want == null) want = got;
                for (int k = 0; k < want.length; k++) assertEquals(want[k], got[k], "round " + round + " at " + at.get(k)[0] + ", " + at.get(k)[1] + " of " + at.get(k)[2]);
            }
            for (int k = 0; k < want.length; k++) if (inBody(at.get(k)[0], at.get(k)[1])) assertTrue(want[k], "at " + at.get(k)[0] + ", " + at.get(k)[1] + " of " + at.get(k)[2]);
            // Whatever LakeLevels met first, and tells for a column at the edge of either water, is not asked.
            Field lakes = EarthGenerator.class.getDeclaredField("lakeLevels");
            lakes.setAccessible(true);
            for (LakeLevels.Water told : List.of(LakeLevels.Water.SEA, LakeLevels.Water.GLACIER)) {
                EarthGenerator generator = generator(world, null, 4);
                lakes.set(generator, new LakeLevels((x, z) -> told, (x, z) -> 500));
                for (int k = 0; k < want.length; k += 7) assertEquals(want[k], shadedSlope.invoke(generator, world.homeX + at.get(k)[0], world.homeZ + at.get(k)[1], at.get(k)[2]));
            }
        }
    }

    @Test
    void aReservoirsFillStandsBesideAShadowAndAShadowGivesNone() throws Exception {
        // A reservoir at 100 m west of home and low land its water drowned east of it. South of that a shaded wall read as water.
        IntBinaryOperator water = (x, z) -> x >= -400 && x < 0 && Math.abs(z) < 300 || x >= 30 && x < 230 && z >= 310 && z < 570 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator ground = (x, z) -> x < 6 ? 100 : 96 + 0.5 * Math.clamp(z - 300, 0, 300) + 3 * Math.clamp(z - 600, 0, 500);
        try (SyntheticWorld world = new SyntheticWorld(ground, water)) {
            EarthGenerator generator = generator(world, null, 4);
            EarthLakeLevelsTest.drown(generator, world, water, ground);
            int[] out = new int[2];
            int shaded = 0;
            for (int z = 180; z <= 250; z += 10) for (int x = 40; x < 150; x += 10) {
                generator.ground(world.homeX + x, world.homeZ + z, out);
                assertEquals(EarthGenerator.SEA + 100, out[1], "the reservoir's fill at " + x + ", " + z);
            }
            for (int far = 1; far <= 5; far++) {
                generator.farGround(far, world.homeX + 96, world.homeZ + 224, out);
                assertEquals(EarthGenerator.SEA + 100, out[1], "level " + far);
            }
            for (int z = 340; z <= 540; z += 10) for (int x = 60; x < 200; x += 10) {
                generator.ground(world.homeX + x, world.homeZ + z, out);
                assertEquals(DRY, out[1], "the wall at " + x + ", " + z);
                shaded++;
            }
            assertTrue(shaded > 0);
        }
    }

    @Test
    void nearAndFarAgreeAndNoOrderOrThreadChangesABlock() throws Exception {
        for (boolean recorded : new boolean[] {false, true}) try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER); Record record = recorded ? new Record(world, 20, false, false) : null) {
            RiverMap rivers = record == null ? null : record.map;
            int[] first = columns(world, generator(world, rivers, 4), inOrder(), false);
            List<Integer> order = inOrder();
            Collections.reverse(order);
            assertArrayEquals(first, columns(world, generator(world, rivers, 4), order, false));
            Collections.shuffle(order, new Random(448));
            EarthGenerator generator = generator(world, rivers, 4);
            int[] out = new int[2];
            // The far view first.
            for (int far = 5; far >= 1; far--) for (int z = -HALF; z < HALF; z += 1 << far) for (int x = -HALF; x < HALF; x += 1 << far) {
                generator.farGround(far, world.homeX + x, world.homeZ + z, out);
                assertEquals(DRY, out[1], "level " + far + " at " + x + ", " + z);
            }
            assertArrayEquals(first, columns(world, generator, order, true));
            assertEquals(0, wet(first));
        }
    }

    /** A surface water record with the body drawn in it, seen wet so many percent of the time, and maybe a stream down its middle. */
    private static final class Record implements AutoCloseable {
        private static final int TILE = 256, CELL = 16, SQUARE = 10;
        private final SurfaceWaterSource source = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1));
        final RiverMap map;

        @SuppressWarnings("unchecked")
        Record(SyntheticWorld world, int percent, boolean stream) throws Exception { this(world, percent, stream, true); }

        /** @param river whether the river map has it for a river, not only the record for water now and then */
        Record(SyntheticWorld world, int percent, boolean stream, boolean river) throws Exception {
            map = new RiverMap(source, new Drainage(world.tiles, null, 4), 256);
            MercatorGrid grid = new MercatorGrid(world.generator.settings().metresPerBlock());
            GeoPoint home = grid.geographic(world.homeX, world.homeZ);
            var traced = Class.forName(RiverMap.class.getName() + "$Traced").getDeclaredConstructor(long.class, byte[].class, byte[].class, long[].class);
            traced.setAccessible(true);
            Map<Long, Object> tiles = (Map<Long, Object>) memory(map);
            Map<Long, byte[]> seen = (Map<Long, byte[]>) memory(source);
            int perDegree = SurfaceWaterSource.PIXELS_PER_DEGREE, side = SQUARE * perDegree, across = Math.ceilDiv(side, TILE);
            int tx = (int) ((home.longitude() + 180) * perDegree) / TILE, ty = (int) ((SurfaceWaterSource.NORTH - home.latitude()) * perDegree) / TILE;
            for (int cy = ty - 3; cy <= ty + 3; cy++) for (int cx = tx - 3; cx <= tx + 3; cx++) {
                byte[] strength = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
                long[] drained = new long[TILE * TILE / 64];
                for (int py = 0; py < TILE; py++) for (int px = 0; px < TILE; px++) {
                    int column = cx * TILE + px, row = cy * TILE + py;
                    GeoPoint at = new GeoPoint(SurfaceWaterSource.NORTH - (row + 0.5) / perDegree, (column + 0.5) / perDegree - 180);
                    double x = grid.blockX(at) - world.homeX, z = grid.blockZ(at) - world.homeZ;
                    boolean in = inBody(x, z);
                    int k = py * TILE + px;
                    if (in && stream && Math.abs(x) < 40) drained[k >> 6] |= 1L << (k & 63);
                    if (in && river) {
                        strength[k] = (byte) 255;
                        cells[py / CELL * (TILE / CELL) + px / CELL] = (byte) 255;
                    }
                    int sx = column % side, sy = row % side;
                    long key = (long) (row / side * 64 + column / side) << 32 | sy / TILE * across + sx / TILE;
                    seen.computeIfAbsent(key, any -> new byte[TILE * TILE])[sy % TILE * TILE + sx % TILE] = (byte) (in ? percent : 0);
                }
                long key = (long) cy << 32 | cx;
                tiles.put(key, traced.newInstance(key, strength, cells, drained));
            }
        }

        private static Object memory(Object of) throws Exception {
            Field field = of.getClass().getDeclaredField("memory");
            field.setAccessible(true);
            return field.get(of);
        }

        @Override public void close() { source.close(); }
    }
}
