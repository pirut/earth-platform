package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.function.Predicate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Ground that was asked for while a file of the map was refused is, once that has come, what it is in a world that never lacked it. */
class LateGroundTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** Low land with a shore, a hollow below the sea and a hill, all of it the sea as far as its tiles tell. */
    private static final DoubleBinaryOperator METRES = (x, z) -> x > 0 ? -6 : x < -220 ? 40 + Math.sin(z / 9) * 6 : x < -120 ? -3 : 1.3;
    private static final IntBinaryOperator COVER = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 ? WorldCoverSource.WATER
            : x > -60 ? WorldCoverSource.BARE : x < -220 ? WorldCoverSource.TREE_COVER : WorldCoverSource.GRASSLAND;

    private static EarthGenerator earth(SyntheticWorld world, WorldCoverSource cover, boolean floor) {
        EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, cover, null, null);
        EarthShoreV2Test.pin(earth, true);
        earth.enableHydrologyV4();
        if (floor) earth.enableSeaFloor();
        return earth;
    }

    private static final int X0 = -19, X1 = 6;

    private static Map<String, Integer> columns(SyntheticWorld world, EarthGenerator earth) throws Exception {
        Method highest = io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.class.getDeclaredMethod("maxGround", int.class, int.class);
        highest.setAccessible(true);
        Map<String, Integer> out = new TreeMap<>();
        int hx = world.homeX >> 4, hz = world.homeZ >> 4;
        int[] at = new int[2];
        for (int cx = X0; cx <= X1; cx++) {
            int x0 = hx + cx << 4, z0 = hz << 4, chunk = hx + cx;
            out.put("highest " + cx, EarthShoreV2Test.whenThere(() -> {
                try { return (Integer) highest.invoke(earth, chunk, hz); }
                catch (java.lang.reflect.InvocationTargetException failed) {
                    if (failed.getCause() instanceof MissingTerrainException missing) throw missing;
                    throw new AssertionError(failed.getCause());
                } catch (IllegalAccessException never) { throw new AssertionError(never); }
            }));
            for (int k = 0; k < 256; k += 5) {
                int x = x0 + (k & 15), z = z0 + (k >> 4);
                out.put("surfaceY " + (x - world.homeX) + " " + k, EarthShoreV2Test.whenThere(() -> earth.surfaceY(x, z)));
                out.put("waterY " + (x - world.homeX) + " " + k, EarthShoreV2Test.whenThere(() -> earth.waterY(x, z)));
                EarthShoreV2Test.whenThere(() -> { earth.ground(x, z, at); return null; });
                out.put("ground " + (x - world.homeX) + " " + k, at[0]);
            }
        }
        return out;
    }

    private static String cube(EarthGenerator earth, int cx, int cy, int cz) throws Exception {
        LevelChunkSection made = EarthShoreV2Test.whenThere(() -> earth.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        StringBuilder out = new StringBuilder();
        for (int i = 0; made != null && i < 4096; i++) out.append((char) Block.getId(made.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
        return Integer.toHexString(out.toString().hashCode());
    }

    private static Map<String, String> cubes(SyntheticWorld world, EarthGenerator earth) throws Exception {
        Map<String, String> out = new TreeMap<>();
        int hx = world.homeX >> 4, hz = world.homeZ >> 4;
        // From the trees on the hill down into the caves.
        for (int cx = X0; cx <= X1; cx += 2) for (int cy = -2; cy <= 7; cy++) out.put("cube " + cx + " " + cy, cube(earth, hx + cx, cy, hz));
        return out;
    }

    private static <V> Map<String, V> wrong(Map<String, V> right, Map<String, V> is) {
        Map<String, V> out = new TreeMap<>(is);
        out.entrySet().removeAll(right.entrySet());
        return out;
    }

    /** A land cover whose server refuses some of its files until it is told to give them. */
    private static final class Gate implements AutoCloseable {
        private final HttpServer server = LocalServers.create();
        private final HttpClient client = HttpClient.newHttpClient();
        final WorldCoverSource cover;
        /** Told the name of each file asked for: whether it is refused. */
        volatile Predicate<String> refused;

        Gate(SyntheticWorld world, Predicate<String> refused) throws Exception {
            this.refused = refused;
            server.createContext("/", exchange -> {
                try (exchange) {
                    String file = exchange.getRequestURI().getPath().substring(1);
                    if (this.refused.test(file)) { exchange.sendResponseHeaders(403, -1); return; }
                    var answer = client.send(HttpRequest.newBuilder(world.coverBase.resolve(file)).header("Range", exchange.getRequestHeaders().getFirst("Range")).build(),
                            HttpResponse.BodyHandlers.ofByteArray());
                    answer.headers().firstValue("Content-Range").ifPresent(range -> exchange.getResponseHeaders().set("Content-Range", range));
                    exchange.sendResponseHeaders(answer.statusCode(), answer.body().length == 0 ? -1 : answer.body().length);
                    exchange.getResponseBody().write(answer.body());
                } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            server.start();
            cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 8, Duration.ofSeconds(10));
        }

        /** Gives every file from now on, and waits until those that were refused have come. */
        void open() throws Exception {
            refused = file -> false;
            Method forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
            forget.setAccessible(true);
            forget.invoke(cover);
            int before = cover.arrivalCounter().getAsInt();
            for (int wait = 0; wait < 1000 && cover.arrivalCounter().getAsInt() == before; wait++) {
                cover.askRefused();
                Thread.sleep(10);
            }
        }

        @Override public void close() {
            cover.close();
            server.stop(0);
            client.close();
        }
    }

    private static void madeAnew(boolean floor) throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(METRES, COVER); Gate gate = new Gate(world, file -> true)) {
            EarthGenerator clean = earth(world, world.cover, floor), late = earth(world, gate.cover, floor);
            var columns = columns(world, clean);
            var cubes = cubes(world, clean);
            var columnsBefore = wrong(columns, columns(world, late));
            var cubesBefore = wrong(cubes, cubes(world, late));
            assertTrue(columnsBefore.size() > 500 && cubesBefore.size() > 25, "the land cover tells the land from the sea");
            gate.open();
            var columnsLeft = wrong(columns, columns(world, late));
            var cubesLeft = wrong(cubes, cubes(world, late));
            assertEquals(Map.of(), columnsLeft);
            assertEquals(Map.of(), cubesLeft);
        }
    }

    @Test void columnsAndCubesAreMadeAnewOnceTheLandCoverHasCome() throws Exception { madeAnew(true); }
    @Test void soTheyAreInWorldsFromBeforeTheSeaFloor() throws Exception { madeAnew(false); }

    /** Nothing is made of elevation that is refused: whoever asks waits, and then all is right from the first. */
    @Test void groundWaitsForItsElevation() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(METRES, COVER);
             TerrariumTileSource tiles = new TerrariumTileSource(world.terrariumBase, null, true, 128, 8, Duration.ofSeconds(10))) {
            EarthGenerator clean = earth(world, world.cover, true);
            var columns = columns(world, clean);
            var cubes = cubes(world, clean);
            EarthGenerator late = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), tiles, world.cover, null, null);
            EarthShoreV2Test.pin(late, true);
            late.enableHydrologyV4();
            late.enableSeaFloor();
            world.terrariumGate = tile -> false;
            int cx = world.homeX >> 4, cz = world.homeZ >> 4;
            assertThrows(MissingTerrainException.class, () -> late.surfaceY(world.homeX, world.homeZ));
            assertThrows(MissingTerrainException.class, () -> late.highestSurface(cx, cz));
            assertThrows(MissingTerrainException.class, () -> late.generate(cx, 3, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
            world.terrariumGate = tile -> true;
            assertEquals(Map.of(), wrong(columns, columns(world, late)));
            assertEquals(Map.of(), wrong(cubes, cubes(world, late)));
        }
    }

    /** Only what lies near a refused file lacks it, and a file that comes elsewhere has nothing made anew. */
    @Test void aFileRefusedElsewhereChangesNothingHere() throws Exception {
        String[] home = new String[1];
        try (SyntheticWorld world = new SyntheticWorld(METRES, COVER); Gate gate = new Gate(world, file -> !file.equals(home[0]))) {
            GeoPoint at = world.generator.grid().tryGeographic(world.homeX, world.homeZ);
            int south = Math.floorDiv((int) Math.floor(at.latitude()), 3) * 3, west = Math.floorDiv((int) Math.floor(at.longitude()), 3) * 3;
            home[0] = String.format(Locale.ROOT, "ESA_WorldCover_10m_2021_v200_%s%02d%s%03d_Map.tif", south < 0 ? "S" : "N", Math.abs(south), west < 0 ? "W" : "E", Math.abs(west));
            EarthGenerator earth = earth(world, gate.cover, true);
            assertEquals(WorldCoverSource.NO_DATA, gate.cover.code(at.latitude(), at.longitude() + 6, 0));
            assertEquals(1, gate.cover.refusedFiles().size());
            var file = gate.cover.refusedFiles().get(0);
            long mark = earth.lackMark();
            var columns = columns(world, earth);
            assertNull(earth.lackedSince(mark), "the next file but one is refused, and nothing here lacks it");
            // A column a few kilometres from the edge of the refused file, and one far inside it.
            for (double in : new double[] {-0.05, 1}) {
                double[] block = earth.grid().toBlock(new GeoPoint(at.latitude(), west + 6 + in));
                mark = earth.lackMark();
                EarthShoreV2Test.whenThere(() -> earth.surfaceY((int) block[0], world.homeZ));
                assertNotNull(earth.lackedSince(mark), in + " degrees into the file");
            }
            // What would rather wait than be made without its data does not wait for a refused file, which may never come.
            long before = earth.lackMark();
            earth.lacks(file);
            assertNotNull(earth.lackedSince(before));
            assertFalse(earth.lackedMore(before));
            earth.lacks(() -> true);
            assertTrue(earth.lackedMore(before));
            gate.open();
            assertFalse(file.getAsBoolean());
            assertEquals(List.of(), gate.cover.refusedFiles());
            mark = earth.lackMark();
            assertEquals(columns, columns(world, earth));
            assertNull(earth.lackedSince(mark));
        }
    }

    /** Files are near across the date line too. */
    @Test void nearARefusedFile() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(METRES, COVER); Gate gate = new Gate(world, file -> true)) {
            gate.cover.code(-16.5, 179.5, 0);
            var file = gate.cover.refusedFiles().get(0);
            assertTrue(file.near(-16.5, 179.5, 0, 0) && file.near(-16.5, 177.01, 0, 0));
            assertTrue(file.near(-16.5, -179.95, 0.1, 0.1) && file.near(-16.5, 176.95, 0.1, 0.1));
            assertFalse(file.near(-16.5, -179.8, 0.1, 0.1) || file.near(-16.5, 176.8, 0.1, 0.1) || file.near(-16.5, 0, 0.1, 0.1));
            assertTrue(file.near(-14.95, 178, 0.1, 0.1) && file.near(-18.05, 178, 0.1, 0.1));
            assertFalse(file.near(-14.8, 178, 0.1, 0.1) || file.near(-18.2, 178, 0.1, 0.1));
            gate.cover.code(-16.5, 178.5, 2);
            assertSame(file, gate.cover.refusedFiles().get(0));
            assertEquals(1, gate.cover.refusedFiles().size());
        }
    }
}
