package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.ElevationLayer;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.io.DataInputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleBinaryOperator;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Worlds with {@code earth.seaFloor=v1}: the floor in columns and far terrain, and the strip of land at Nahant. */
@Timeout(120)
class EarthSeaFloorTest {
    private static final int SEA = EarthGenerator.SEA, DRY = EarthGenerator.DRY;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /**
     * A survey of the land that has the flat surface of the sea over real depths, as the one at the Golden Gate, up to a line of
     * longitude: another line in every zoom.
     */
    private record Surface(double longitude) implements ElevationLayer {
        @Override public String id() { return "surface"; }
        @Override public void refine(int zoom, int tx, int ty, float[] values) {
            for (int k = 0; k < values.length; k++) {
                double at = (tx * 256.0 + k % 256 + 0.5) / (256.0 * (1 << zoom)) * 360 - 180;
                if (values[k] < 0 && at < longitude + (15 - zoom) * 0.003) values[k] = -0.3f;
            }
        }
    }

    /** Depth of the drawn sea: a shore at x = -900, and a slope from there. */
    private static double drawn(double x) { return x < -900 ? 6 : -(12 + (x + 900) / 150); }

    private static EarthGenerator generator(SyntheticWorld world, TerrariumTileSource tiles, boolean pinned) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), tiles, world.cover, null, null);
        generator.enableHydrologyV2();
        generator.enableShoreV1();
        if (pinned) generator.enableSeaFloor();
        return generator;
    }

    private static SyntheticWorld coast() throws Exception {
        return new SyntheticWorld((x, z) -> drawn(x), (x, z) -> x < -900 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER);
    }

    private static int bed(EarthGenerator generator, int level, int x, int z) {
        int[] out = new int[2];
        int voxel = 1 << level;
        generator.farGround(level, Math.floorDiv(x, voxel) * voxel + voxel / 2, Math.floorDiv(z, voxel) * voxel + voxel / 2, out);
        return out[0];
    }

    /** The highest step between neighbouring columns of near ground on a line out to sea, and the most a far level is off it. */
    private static int[] worst(SyntheticWorld world, EarthGenerator generator) {
        int step = 0, off = 0, before = 0;
        for (int dx = -700; dx <= 900; dx++) {
            int bed = bed(generator, 0, world.homeX + dx, world.homeZ);
            if (dx > -700) step = Math.max(step, Math.abs(bed - before));
            before = bed;
            if (Math.floorMod(world.homeX + dx, 64) != 32) continue;
            for (int level = 1; level <= Far.MAX_LEVEL; level++) off = Math.max(off, Math.abs(bed(generator, level, world.homeX + dx, world.homeZ) - bed));
        }
        return new int[] {step, off};
    }

    @Test
    void theFloorIsOneAtEveryLevelAndHasNoEdgeWhereASurveyEnds() throws Exception {
        try (SyntheticWorld world = coast()) {
            double longitude = world.generator.settings().longitude();
            try (TerrariumTileSource tiles = new TerrariumTileSource(world.terrariumBase, null, true, 128, 8, Duration.ofSeconds(10), List.of(new Surface(longitude)))) {
                int[] older = worst(world, generator(world, tiles, false));
                assertTrue(older[0] >= 5 && older[1] >= 5, "the edge and the levels' own floors this is about: " + older[0] + ", " + older[1]);
                int[] now = worst(world, generator(world, tiles, true));
                assertTrue(now[0] <= 2, "a step of " + now[0] + " between two columns");
                assertTrue(now[1] <= 2, "a far level " + now[1] + " off near ground");
                EarthGenerator pinned = generator(world, tiles, true);
                for (int dx : new int[] {-600, 0, 800})
                    assertEquals(drawn(dx), bed(pinned, 0, world.homeX + dx, world.homeZ) - SEA, 2, "the bathymetry's own depth at " + dx);
            }
        }
    }

    @Test
    void theFloorIsTheSameInAnyOrderAndFromManyThreads() throws Exception {
        try (SyntheticWorld world = coast()) {
            List<Integer> order = new ArrayList<>(IntStream.range(0, 50 * 50).boxed().toList());
            int[] first = beds(world, generator(world, world.tiles, true), order, false);
            for (int turn = 0; turn < 2; turn++) {
                Collections.shuffle(order, new Random(turn));
                assertArrayEquals(first, beds(world, generator(world, world.tiles, true), order, true));
            }
        }
    }

    private static int[] beds(SyntheticWorld world, EarthGenerator generator, List<Integer> order, boolean threads) {
        int[] all = new int[order.size()];
        (threads ? order.parallelStream() : order.stream()).forEach(k -> all[k] = bed(generator, k % 7, world.homeX - 1100 + k % 50 * 41, world.homeZ - 1000 + k / 50 * 43));
        return all;
    }

    @Test
    void onlyThePinnedWorldsStampNamesTheFloor() throws Exception {
        try (SyntheticWorld world = coast()) {
            String older = generator(world, world.tiles, false).farFingerprint(), now = generator(world, world.tiles, true).farFingerprint();
            assertEquals(older + ",seaFloor=v1.4", now);
        }
    }

    /** The wide deep sea is read from a box of the map. Across the date line, by the poles and where a square is wider than the map there is no such box. */
    @Test
    void theSeaHasItsFloorAtTheEdgesOfTheMap() throws Exception {
        for (double scale : new double[] {1, 20}) {
            try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, new EarthSettings(0.5, 179.99, scale), (x, z) -> -3000, (x, z) -> WorldCoverSource.NO_DATA)) {
                EarthGenerator older = generator(world, world.tiles, false), pinned = generator(world, world.tiles, true);
                int edge = (int) (20037508.34 / scale), step = 1500;
                for (int level = 5; level <= Far.MAX_LEVEL; level++) for (int k = -3; k <= 3; k++) {
                    int in = k * step;
                    // Both sides of 180 degrees, going on past it and coming to it from the other end of the map, and both poles.
                    for (int[] at : new int[][] {{edge + in, 2048}, {-edge + in, 2048}, {edge + in, edge - 9000}, {2048, edge + in}, {2048, -edge + in}, {edge + in, -edge - in}}) {
                        String where = "level " + level + " at " + at[0] + ", " + at[1] + ", " + scale + " m a block";
                        int was = bed(older, level, at[0], at[1]), is = bed(pinned, level, at[0], at[1]);
                        assertEquals(was, is, 2, where);
                    }
                }
                // The square the crash was found at.
                assertEquals(bed(older, 7, 20035584, 2048), bed(pinned, 7, 20035584, 2048), 2);
            }
        }
    }

    /** The shelf's depth at places off a beach along x = 0, with a quay north of z = 0 or without one. */
    private static double[] shelves(boolean quay) throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x < 0 || quay && z < 0 ? 3 : -40,
                (x, z) -> quay && z < 0 ? WorldCoverSource.BUILT_UP : x < 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator generator = generator(world, world.tiles, true);
            var shelf = EarthGenerator.class.getDeclaredMethod("shelf", int.class, int.class, int.class, double.class);
            shelf.setAccessible(true);
            double[] all = new double[10 * 130];
            for (int k = 0; k < all.length; k++) all[k] = (double) shelf.invoke(generator, world.homeX + 6 + k / 130 * 6, world.homeZ + 20 + k % 130, 1, 40.0);
            return all;
        }
    }

    /** A pier off Horseshoe Bay that the land cover has as built-up, over five metres of water, stood on a round shoal one block deep. */
    @Test
    void noShoalGrowsUnderAPierOverKnownDepths() throws Exception {
        // On one of the points the floor looks for the shore from: between them nothing this small is seen.
        int[] middle = new int[2];
        try (SyntheticWorld world = coast()) {
            middle[0] = Math.floorDiv(world.homeX, 64) * 64 + 32 - world.homeX;
            middle[1] = Math.floorDiv(world.homeZ, 64) * 64 + 32 - world.homeZ;
        }
        int[][] beds = new int[3][];
        for (int k = 0; k < 3; k++) {
            boolean built = k > 0;
            double ground = k < 2 ? -6 : 3;
            try (SyntheticWorld world = new SyntheticWorld((x, z) -> pier(x - middle[0], z - middle[1]) ? ground : -6,
                    (x, z) -> built && pier(x - middle[0], z - middle[1]) ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
                EarthGenerator generator = generator(world, world.tiles, true);
                beds[k] = new int[25 * 25];
                for (int i = 0; i < beds[k].length; i++)
                    beds[k][i] = bed(generator, 0, world.homeX + middle[0] + (i % 25 - 12) * 3, world.homeZ + middle[1] + (i / 25 - 12) * 3);
            }
        }
        assertArrayEquals(beds[0], beds[1], "the floor with a pier over it, and without one");
        // An island with a town on it still shelves.
        int shallower = 0;
        for (int i = 0; i < beds[0].length; i++) if (beds[2][i] > beds[0][i] && beds[2][i] < SEA) shallower++;
        assertTrue(shallower > 40, shallower + " columns of water shallower for a built-up islet");
    }

    @Test
    void theSeaDoesNotPassUnderABridgeOverWaterBelowItsLevel() throws Exception {
        for (boolean basin : new boolean[] {true, false}) {
            // Water far inland and under the sea's level, or the sea, with a bridge of sixteen blocks over it whose ground reads as deep as the sea's floor.
            try (SyntheticWorld world = new SyntheticWorld((x, z) -> !basin ? -6 : Math.max(Math.abs(x), Math.abs(z)) < 200 ? -40 : -30,
                    (x, z) -> Math.abs(z) < 8 && Math.abs(x) < 90 ? WorldCoverSource.BUILT_UP : !basin || Math.max(Math.abs(x), Math.abs(z)) < 200 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
                EarthGenerator generator = generator(world, world.tiles, true);
                int level = generator.waterLevelAt(0, world.homeX, world.homeZ + 30);
                assertTrue(basin ? level < SEA - 1 : level == SEA, "the water on both sides: " + (level - SEA));
                assertEquals(!basin, generator.noShore(world.homeX + 0.5, world.homeZ + 0.5, 1), basin ? "the bridge is a bank" : "a pier in the sea is none");
            }
        }
    }

    private static boolean pier(double x, double z) { return Math.abs(x) < 13 && Math.abs(z) < 13; }

    @Test
    void aQuayInSightDoesNotDeepenTheShelfOfTheBeach() throws Exception {
        double[] beach = shelves(false), both = shelves(true);
        for (int k = 0; k < beach.length; k++)
            assertTrue(both[k] <= beach[k] + 1e-9, 6 + k / 130 * 6 + " off the beach and " + (20 + k % 130) + " off the quay: " + both[k] + " deep, and " + beach[k] + " without the quay");
    }

    /** What the shelf reads of the shore, off a coast whose land cover is refused at first: every answer on the way to it is kept somewhere. */
    private static int[] offshore(SyntheticWorld world, EarthGenerator generator) {
        List<Integer> beds = new ArrayList<>();
        for (int level = 0; level <= Far.MAX_LEVEL; level++) for (int z = -40; z <= 40; z += 40) for (int x = 40; x <= 200; x += 8) {
            int[] out = new int[2];
            generator.farGround(level, world.homeX + x, world.homeZ + z, out);
            beds.add(out[0]);
            beds.add(out[1]);
        }
        return beds.stream().mapToInt(Integer::intValue).toArray();
    }

    // Data that a server refuses, or that is not there offline ------------------------------------------------------------------

    /** Beds of some columns at every level, and whether each was noted as made while data was lacking. */
    private static int[] made(SyntheticWorld world, EarthGenerator generator, Boolean lacking) {
        List<Integer> beds = new ArrayList<>();
        for (int level = 0; level <= Far.MAX_LEVEL; level++) for (int dx = -700; dx <= 500; dx += 300) {
            long mark = generator.lackMark();
            beds.add(bed(generator, level, world.homeX + dx, world.homeZ + 40));
            if (lacking == null) continue;
            var since = generator.lackedSince(mark);
            if (lacking) {
                assertNotNull(since, "level " + level + " at " + dx + " says that it lacks something");
                assertTrue(since.getAsBoolean(), "and may be used until that comes");
            } else assertNull(since, "level " + level + " at " + dx + " lacks nothing");
        }
        return beds.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void call(Object source, String method) throws Exception {
        var forTests = source.getClass().getDeclaredMethod(method);
        forTests.setAccessible(true);
        forTests.invoke(source);
    }

    /** Asks as the far server does until a column's data is there. */
    private static void awaitFar(EarthGenerator generator, int level, int cx, int cz) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!generator.farDataReady(level, cx, cz)) {
            assertTrue(System.nanoTime() < until, "the column's data has come");
            Thread.sleep(20);
        }
    }

    @Test
    void aFloorMadeWhileTheLandCoverWasRefusedIsNotedAndMadeAnew() throws Exception {
        int[] status = {403};
        SyntheticWorld[] behind = {null};
        HttpServer server = LocalServers.create();
        server.start();
        try (SyntheticWorld world = coast()) {
            behind[0] = world;
            server.createContext("/", exchange -> {
                if (status[0] != 200) exchange.sendResponseHeaders(status[0], -1);
                else {
                    var from = (HttpURLConnection) behind[0].coverBase.resolve(exchange.getRequestURI().getPath().substring(1)).toURL().openConnection();
                    from.setRequestProperty("Range", exchange.getRequestHeaders().getFirst("Range"));
                    int code = from.getResponseCode();
                    byte[] body = code == 206 ? from.getInputStream().readAllBytes() : new byte[0];
                    if (code == 206) exchange.getResponseHeaders().set("Content-Range", from.getHeaderField("Content-Range"));
                    exchange.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            // Worlds from before hydrology v4 keep no count of their own of what was refused.
            for (boolean v4 : new boolean[] {false, true}) {
                status[0] = 403;
                try (WorldCoverSource cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5))) {
                    EarthGenerator generator = covered(world, world.tiles, cover, v4);
                    made(world, generator, true);
                    // From what is kept too, however often it is asked for.
                    made(world, generator, true);
                    int cx = Math.floorDiv(world.homeX, 16 << 2), cz = Math.floorDiv(world.homeZ, 16 << 2);
                    FarColumn far = new FarColumn();
                    generator.farColumn(2, cx, cz, far);
                    assertTrue(far.provisional, "a far column of it is sent as one to be made again");
                    assertFalse(generator.farDataReady(2, cx, cz));
                    status[0] = 200;
                    call(cover, "forgetRefusals");
                    awaitFar(generator, 2, cx, cz);
                    // What was only just asked for again may still be on its way: other parts of the file.
                    int[] want = made(world, covered(world, world.tiles, world.cover, v4), false);
                    assertArrayEquals(want, made(world, generator, null), "as if nothing had ever been refused, v4 " + v4);
                    made(world, generator, false);
                    generator.farColumn(2, cx, cz, far = new FarColumn());
                    assertFalse(far.provisional);
                }
            }
            // The shelf goes by how far the shore is, which is read point by point: a steep coast has it over the floor as mapped.
            try (SyntheticWorld steep = new SyntheticWorld((x, z) -> x < 54 ? 6 : -40, (x, z) -> x < 54 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
                behind[0] = steep;
                for (boolean v4 : new boolean[] {false, true}) for (boolean smooth : new boolean[] {false, true}) {
                    status[0] = 403;
                    try (WorldCoverSource cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5))) {
                        EarthGenerator generator = covered(steep, steep.tiles, cover, v4), plain = covered(steep, steep.tiles, steep.cover, v4);
                        if (smooth) {
                            generator.enableShoreV2();
                            plain.enableShoreV2();
                        }
                        int[] want = offshore(steep, plain), without = offshore(steep, generator);
                        assertFalse(java.util.Arrays.equals(want, without), "the shelf hangs on the land cover");
                        int cx = Math.floorDiv(steep.homeX, 16 << 2), cz = Math.floorDiv(steep.homeZ, 16 << 2);
                        FarColumn far = new FarColumn();
                        generator.farColumn(2, cx, cz, far);
                        assertTrue(far.provisional);
                        assertFalse(generator.farDataReady(2, cx, cz));
                        status[0] = 200;
                        call(cover, "forgetRefusals");
                        awaitFar(generator, 2, cx, cz);
                        offshore(steep, generator);
                        assertArrayEquals(want, offshore(steep, generator), "the shelf as if nothing had ever been refused, v4 " + v4 + ", shore v2 " + smooth);
                    }
                }
            }
        } finally { server.stop(0); }
    }

    private static EarthGenerator covered(SyntheticWorld world, TerrariumTileSource tiles, WorldCoverSource cover, boolean v4) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), tiles, cover, null, null, null);
        if (v4) generator.enableHydrologyV4();
        else generator.enableHydrologyV2();
        generator.enableShoreV1();
        generator.enableSeaFloor();
        return generator;
    }

    @Test
    void groundMadeOfflineWithoutANeighbourTileIsNotedAndMadeAnew(@TempDir Path folder) throws Exception {
        // A few pixels of exactly 0 m at the west edge of a zoom 11 tile: whether they are sea hangs on the tile beside it.
        try (SyntheticWorld plain = coast()) {
            GeoPoint home = new GeoPoint(plain.generator.settings().latitude(), plain.generator.settings().longitude());
            double pixels = 256.0 * (1 << 11);
            int tx = (int) Math.floor((home.longitude() + 180) / 360 * pixels / 256);
            double sin = Math.sin(Math.toRadians(home.latitude()));
            int ty = (int) Math.floor((0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * pixels / 256);
            Path raw = folder.resolve("raw");
            try (TerrariumTileSource online = new TerrariumTileSource(plain.terrariumBase, raw, true, 128, 8, Duration.ofSeconds(10))) {
                EarthGenerator generator = generator(plain, online, true);
                made(plain, generator, null);
                generator.farColumn(2, Math.floorDiv(plain.homeX, 16 << 2), Math.floorDiv(plain.homeZ, 16 << 2), new FarColumn());
            }
            Path tile = raw.resolve("11/" + tx + "/" + ty + ".png"), beside = raw.resolve("11/" + (tx - 1) + "/" + ty + ".png");
            float[] metres;
            try (TerrariumTileSource read = new TerrariumTileSource(plain.terrariumBase, raw, false, 128, 8, Duration.ofSeconds(10))) { metres = read.composite(11, tx, ty).values().clone(); }
            for (int y = 100; y < 103; y++) metres[y * 256] = 0;
            Files.write(tile, TerrariumTileSource.encode(metres));
            byte[] neighbour = Files.exists(beside) ? Files.readAllBytes(beside) : null;
            if (neighbour == null) {
                try (TerrariumTileSource online = new TerrariumTileSource(plain.terrariumBase, raw, true, 128, 8, Duration.ofSeconds(10))) { online.composite(11, tx - 1, ty); }
                neighbour = Files.readAllBytes(beside);
            }
            Files.delete(beside);
            try (TerrariumTileSource offline = new TerrariumTileSource(plain.terrariumBase, raw, false, 128, 8, Duration.ofSeconds(10))) {
                assertFalse(offline.composite(11, tx, ty).clean());
                EarthGenerator generator = generator(plain, offline, true);
                made(plain, generator, true);
                made(plain, generator, true);
                int cx = Math.floorDiv(plain.homeX, 16 << 2), cz = Math.floorDiv(plain.homeZ, 16 << 2);
                FarColumn far = new FarColumn();
                generator.farColumn(2, cx, cz, far);
                assertTrue(far.provisional);
                assertFalse(generator.farDataReady(2, cx, cz));
                // Its wait is over, and it stays so for a tile that has left the memory and is read again without its neighbour.
                call(offline, "forgetUnmended");
                Field memory = TerrariumTileSource.class.getDeclaredField("compositeMemory");
                memory.setAccessible(true);
                synchronized (memory.get(offline)) { ((Map<?, ?>) memory.get(offline)).clear(); }
                assertFalse(offline.composite(11, tx, ty).clean());
                Files.write(beside, neighbour);
                awaitFar(generator, 2, cx, cz);
                int[] now = made(plain, generator, false);
                try (TerrariumTileSource whole = new TerrariumTileSource(plain.terrariumBase, raw, false, 128, 8, Duration.ofSeconds(10))) {
                    assertArrayEquals(made(plain, generator(plain, whole, true), false), now);
                }
            }
        }
    }

    // The strip of land from Lynn to Nahant, as recorded: USGS 3DEP heights, ESA WorldCover, JRC surface water -------------------

    /** What the data have round the strip, 1800 m each way. */
    private static final class Strip {
        final double latitude, longitude;
        final int step, side, column, row, wide, high;
        final byte[] decimetres, cover, seen, river, drained;

        Strip() throws Exception {
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(EarthSeaFloorTest.class.getResourceAsStream("/seafloor/nahant-strip.bin.gz")))) {
                latitude = in.readDouble();
                longitude = in.readDouble();
                step = in.readInt();
                side = in.readInt();
                decimetres = in.readNBytes(side * side);
                cover = in.readNBytes(side * side);
                column = in.readInt();
                row = in.readInt();
                wide = in.readInt();
                high = in.readInt();
                seen = in.readNBytes(wide * high);
                river = in.readNBytes(wide * high);
                drained = in.readNBytes(wide * high);
            }
        }

        /** The cell of the heights and the cover a point so many blocks, here metres, from the middle is in, or -1. */
        int cell(double x, double z) {
            int i = (int) Math.floor(x / step + side / 2.0), j = (int) Math.floor(z / step + side / 2.0);
            return i < 0 || j < 0 || i >= side || j >= side ? -1 : j * side + i;
        }

        double metres(double x, double z) {
            int k = cell(x, z);
            return k < 0 ? -5 : decimetres[k] / 10.0;
        }

        int cover(int x, int z) {
            int k = cell(x, z);
            return k < 0 ? WorldCoverSource.WATER : cover[k];
        }

        /** Whether a column is the strip's own ground: well over the sea, and no water in the land cover. */
        boolean ground(int x, int z) { return metres(x, z) >= 1.5 && cover(x, z) != WorldCoverSource.WATER; }

        SyntheticWorld world() throws Exception { return new SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude, this::metres, this::cover); }
    }

    /** The surface water record and the river map with the strip's own values, and open sea round it. */
    private static final class Water implements AutoCloseable {
        private static final int TILE = 256, CELL = 16, SQUARE = 10;
        final SurfaceWaterSource record = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1));
        final RiverMap rivers;

        @SuppressWarnings("unchecked")
        Water(SyntheticWorld world, Strip strip) throws Exception {
            rivers = new RiverMap(record, new Drainage(world.tiles, null, 4), 256);
            var traced = Class.forName(RiverMap.class.getName() + "$Traced").getDeclaredConstructor(long.class, byte[].class, byte[].class, long[].class);
            traced.setAccessible(true);
            Map<Long, Object> tiles = (Map<Long, Object>) memory(rivers);
            Map<Long, byte[]> seen = (Map<Long, byte[]>) memory(record);
            int side = SQUARE * SurfaceWaterSource.PIXELS_PER_DEGREE, across = Math.ceilDiv(side, TILE);
            int tx = strip.column / TILE, ty = strip.row / TILE;
            for (int cy = ty - 2; cy <= ty + 2; cy++) for (int cx = tx - 2; cx <= tx + 2; cx++) {
                byte[] strength = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
                long[] drained = new long[TILE * TILE / 64];
                for (int py = 0; py < TILE; py++) for (int px = 0; px < TILE; px++) {
                    int column = cx * TILE + px, row = cy * TILE + py, k = py * TILE + px, i = column - strip.column, j = row - strip.row;
                    boolean in = i >= 0 && j >= 0 && i < strip.wide && j < strip.high;
                    if (in) {
                        strength[k] = strip.river[j * strip.wide + i];
                        if (strip.drained[j * strip.wide + i] != 0) drained[k >> 6] |= 1L << (k & 63);
                        int cell = py / CELL * (TILE / CELL) + px / CELL;
                        cells[cell] = (byte) Math.max(cells[cell] & 0xFF, strength[k] & 0xFF);
                    }
                    int sx = column % side, sy = row % side;
                    long key = (long) (row / side * 64 + column / side) << 32 | sy / TILE * across + sx / TILE;
                    seen.computeIfAbsent(key, any -> new byte[TILE * TILE])[sy % TILE * TILE + sx % TILE] = in ? strip.seen[j * strip.wide + i] : 90;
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

        @Override public void close() { record.close(); }
    }

    /** Every eighth column's water round the strip, at one level. */
    private static boolean[] wet(SyntheticWorld world, Water water, boolean pinned, int level) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, water.rivers);
        generator.enableHydrologyV4(water.record);
        generator.enableShoreV1();
        if (pinned) generator.enableSeaFloor();
        boolean[] wet = new boolean[200 * 200];
        IntStream.range(0, wet.length).parallel().forEach(k -> {
            int[] out = new int[2];
            generator.farGround(level, world.homeX + x(k), world.homeZ + z(k), out);
            wet[k] = out[1] != DRY && out[1] > out[0];
        });
        return wet;
    }

    private static int x(int k) { return (k % 200 - 100) * 8 + 4; }
    private static int z(int k) { return (k / 200 - 100) * 8 + 4; }

    private static int drowned(Strip strip, boolean[] wet) {
        int drowned = 0;
        for (int k = 0; k < wet.length; k++) if (wet[k] && strip.ground(x(k), z(k))) drowned++;
        return drowned;
    }

    /** The pixel of the surface water record a column of the round lies in, or -1. */
    private static int pixel(SyntheticWorld world, Strip strip, int k) {
        GeoPoint point = world.generator.grid().tryGeographic(world.homeX + x(k) + 0.5, world.homeZ + z(k) + 0.5);
        int i = (int) ((point.longitude() + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE) - strip.column, j = (int) ((SurfaceWaterSource.NORTH - point.latitude()) * SurfaceWaterSource.PIXELS_PER_DEGREE) - strip.row;
        return i < 0 || j < 0 || i >= strip.wide || j >= strip.high ? -1 : j * strip.wide + i;
    }

    /** Whether a column or the next, eight blocks to the west or the east, is water: banks wander by some blocks from the pixels. */
    private static boolean wetBy(boolean[] wet, int k) { return wet[k] || k % 200 > 0 && wet[k - 1] || k % 200 < 199 && wet[k + 1]; }

    @Test
    void theStripAtNahantHasNoChannelDownItsMiddle() throws Exception {
        Strip strip = new Strip();
        try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
            for (int level : new int[] {0, 3}) {
                boolean[] older = wet(world, water, false, level), now = wet(world, water, true, level);
                int before = drowned(strip, older), left = drowned(strip, now);
                assertTrue(before > 150, "level " + level + ", the channel this is about: " + before);
                assertTrue(left < before / 10, "level " + level + ": " + left + " of " + before + " columns are still water");
                for (int k = 0; k < now.length; k++) if (now[k] != older[k])
                    assertTrue(older[k] && strip.metres(x(k), z(k)) > 0, "only the strip changes, not the shore: " + x(k) + ", " + z(k));
            }
        }
    }

    @Test
    void aNarrowInletThroughTheStripStaysThoughItWasSeldomSeenWet() throws Exception {
        // The same strip as bare sand that was never seen wet but for one trace across it, from the bay to the sea, which the river map has too.
        // How often it was, in percent, from one end to the other: as often all along, and least of all at its sill.
        int[][] inlets = {{3, 4, 5, 3, 4, 5, 3, 4, 5}, {2, 2, 5, 2, 2}, {20, 10, 5, 3, 2, 1, 2, 3, 5, 10, 20}, {20, 8, 5, 4, 2, 2, 4, 5, 8, 20}};
        for (int width : new int[] {1, 3}) for (int inlet = 0; inlet <= inlets.length; inlet++) {
            boolean trace = inlet < inlets.length;
            Strip strip = new Strip();
            java.util.Arrays.fill(strip.river, (byte) 0);
            int row = strip.high / 2, west = strip.wide, east = -1;
            // Over the strip's own ground, so that the sill is on it and not in the flats beside it.
            try (SyntheticWorld world = new Strip().world()) {
                for (int k = 0; k < 200 * 200; k++) {
                    int at = pixel(world, strip, k);
                    if (at < 0 || at / strip.wide != row || strip.seen[at] >= 40 || !strip.ground(x(k), z(k))) continue;
                    west = Math.min(west, at % strip.wide);
                    east = Math.max(east, at % strip.wide);
                }
            }
            for (int j = 0; j < strip.high; j++) for (int i = 0; i < strip.wide; i++) {
                int k = j * strip.wide + i;
                if (strip.seen[k] >= 40) continue;
                boolean in = Math.abs(j - row) <= width / 2;
                strip.seen[k] = (byte) (trace && in ? inlets[inlet][Math.clamp(i - (west + east) / 2 + inlets[inlet].length / 2, 0, inlets[inlet].length - 1)] : !trace ? 3 : 0);
                if (in) strip.river[k] = (byte) 220;
            }
            for (int k = 0; k < strip.cover.length; k++) if (strip.cover[k] != WorldCoverSource.WATER) strip.cover[k] = WorldCoverSource.BARE;
            try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
                boolean[] older = wet(world, water, false, 0), pinned = wet(world, water, true, 0);
                int before = 0, now = 0;
                for (int k = 0; k < older.length; k++) if (older[k] && strip.ground(x(k), z(k)) && pixel(world, strip, k) >= 0 && strip.river[pixel(world, strip, k)] != 0) {
                    before++;
                    if (wetBy(pinned, k)) now++;
                }
                assertTrue(before > 5, "the river map's water across the strip: " + before);
                if (trace) assertTrue(now > before * 9 / 10, width + " pixels wide, wet " + java.util.Arrays.toString(inlets[inlet]) + " percent, " + now + " of " + before + " are left");
                else assertTrue(now < before / 5, "sand as wet all round is no inlet: " + now + " of " + before);
            }
        }
    }

    @Test
    void aCreekDownTheSameStripStays() throws Exception {
        // The same ground, with water seen along the river map's line, often or but one year in five, and then with a stream drained along it.
        for (int seen : new int[] {60, 20, 0}) {
            boolean stream = seen == 0;
            Strip strip = new Strip(), tides = new Strip();
            for (int k = 0; k < strip.seen.length; k++) if (strip.river[k] != 0) {
                if (stream) strip.drained[k] = 1;
                else strip.seen[k] = (byte) Math.max(strip.seen[k], seen);
            }
            try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
                boolean[] older = wet(world, water, false, 0), pinned = wet(world, water, true, 0);
                int before = 0, now = 0;
                // Where the record itself saw the tides is beach, not creek.
                for (int k = 0; k < older.length; k++) if (older[k] && strip.ground(x(k), z(k)) && pixel(world, tides, k) >= 0 && tides.seen[pixel(world, tides, k)] <= 5) {
                    before++;
                    if (wetBy(pinned, k)) now++;
                }
                assertTrue(before > 150 && now > before * 9 / 10, (stream ? "a stream: " : "a creek seen " + seen + " %: ") + now + " of " + before);
            }
        }
    }

    @Test
    void aCreekOfOnePixelSeenWetButOneYearInFiveStays() throws Exception {
        Strip strip = new Strip();
        boolean[] creek = new boolean[strip.seen.length];
        for (int j = 0; j < strip.high; j++) {
            int first = -1, last = -1;
            for (int i = 0; i < strip.wide; i++) if (strip.river[j * strip.wide + i] != 0 && strip.seen[j * strip.wide + i] == 0) {
                if (first < 0) first = i;
                last = i;
            }
            if (first >= 0) creek[j * strip.wide + (first + last) / 2] = true;
        }
        for (int k = 0; k < creek.length; k++) if (creek[k]) strip.seen[k] = 20;
        try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
            boolean[] older = wet(world, water, false, 0), now = wet(world, water, true, 0);
            int before = 0, left = 0, beside = 0;
            for (int k = 0; k < now.length; k++) {
                if (!older[k] || !strip.ground(x(k), z(k))) continue;
                int pixel = pixel(world, strip, k);
                if (pixel < 0) continue;
                if (!creek[pixel]) {
                    if (!now[k]) beside++;
                    continue;
                }
                before++;
                if (wetBy(now, k)) left++;
            }
            assertTrue(before > 40 && left > before * 9 / 10, left + " of " + before + " columns of the creek are still water, and " + beside + " beside it are land");
        }
    }

    /** The year's mean and the warmest quarter as the climate maps have them. */
    @Test
    void onlySeasWithWarmWintersHaveTheWarmSeasColour() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> -8, (x, z) -> WorldCoverSource.WATER)) {
            EarthGenerator before = generator(world, world.tiles, false), pinned = generator(world, world.tiles, true);
            double[][] warm = {{25.0, 27.9}, {24.6, 27.6}, {24.3, 29.5}, {24.7, 26.9}, {22.8, 25.6}}, none = {{22.3, 27.4}, {22.7, 27.4}, {23.1, 28.4}, {20.4, 27.5}};
            for (double[] c : warm) assertTrue(pinned.reefs(climate(c)), "Looe Key, Miami, Hurghada, Cairns, Heron Island: " + c[0]);
            for (double[] c : none) {
                assertFalse(pinned.reefs(climate(c)), "Tampa Bay, Sarasota, Laguna Madre, Lake Pontchartrain: " + c[0]);
                assertTrue(before.reefs(climate(c)), "worlds made before go by the mean alone");
            }
            var cool = pinned.seaSurface(5, 9, 7, 22.3, 0, false, 0, 1);
            assertFalse(cool.biome().is(net.minecraft.world.level.biome.Biomes.WARM_OCEAN));
            assertTrue(pinned.seaSurface(5, 9, 7, 22.3, 0, false, 0.5, 1).biome().is(net.minecraft.world.level.biome.Biomes.WARM_OCEAN), "Bermuda has reefs, and their sea's colour");
        }
    }

    @Test
    void theFloorIsReefWhereTheWaterIsGoodAndMeadowsAndSandWhereItIsNot() throws Exception {
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 2, -81.4, (x, z) -> -8, (x, z) -> WorldCoverSource.WATER)) {
            EarthGenerator before = generator(world, world.tiles, false), pinned = generator(world, world.tiles, true);
            int size = 500, reef = 0, squares = 0, pairs = 0, old = 0, oldPairs = 0, meadow = 0, sand = 0;
            assertEquals(1, pinned.clean(world.homeX, world.homeZ), "a warm sea without walls is clean");
            for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
                int x = world.homeX + i, z = world.homeZ + j;
                var bay = pinned.seaSurface(x, z, 7, 25, 0, true, 0, 1);
                assertFalse(coral(bay), "no coral in a bay's water, however warm");
                if (bay.top().is(Blocks.MUD)) meadow++;
                if (bay.top().is(Blocks.SAND)) sand++;
                var here = pinned.seaSurface(x, z, 7, 25, 0, true, 1, 1);
                if (coral(here)) reef++;
                // Between two reef columns side by side, how many changes of kind lie on the lines of the squares of seven.
                var next = pinned.seaSurface(x + 1, z, 7, 25, 0, true, 1, 1);
                if (coral(here) && coral(next) && here.top() != next.top()) { pairs++; if (Math.floorMod(x + 1, 7) == 0) squares++; }
                var far = pinned.seaSurface(x, z, 7, 25, 0, true, 1, 2);
                assertEquals(coral(here) ? here.top() : null, coral(far) ? far.top() : null, "the same reef from afar");
                assertEquals(here.top().is(Blocks.MUD), far.top().is(Blocks.MOSS_BLOCK), "and meadows, which show their blades' colour there");
                here = before.seaSurface(x, z, 7, 25, 0, true, 1, 1);
                next = before.seaSurface(x + 1, z, 7, 25, 0, true, 1, 1);
                if (coral(here) && coral(next) && here.top() != next.top()) { oldPairs++; if (Math.floorMod(x + 1, 7) == 0) old++; }
            }
            int all = size * size;
            assertEquals(all, meadow + sand);
            assertTrue(meadow > all / 20 && sand > all / 20, "both: " + meadow + " of meadow, " + sand + " of sand");
            assertTrue(reef > all / 20 && reef < all * 2 / 3, "reefs, and sand between them: " + reef);
            assertEquals(oldPairs, old, "in worlds made before every change of kind lies on such a line");
            assertEquals(1 / 7.0, squares / (double) pairs, 0.04, "and here no more than anywhere");
        }
    }

    @Test
    void whatGrowsStandsOnItsOwnFloor() throws Exception {
        // Near the equator, for the climate without its map goes by latitude. Deep sea in the south, a reef's shelf before it, and an island with a harbour on the shelf.
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 2, -81.4, EarthSeaFloorTest::reefDepth, (x, z) -> reefDepth(x, z) > 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true), before = generator(world, world.tiles, false);
            assertEquals(1, pinned.reefShare(world.homeX, world.homeZ), 1e-6, "clear water by the deep");
            assertEquals(0, pinned.reefShare(world.homeX, world.homeZ - 30_000), 1e-6, "none far behind it");
            int corals = 0, near = 0, all = 0;
            int[] at = new int[2];
            for (int dz = -500; dz < 200; dz += 3) for (int dx = -400; dx < 400; dx += 3) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                pinned.farGround(0, x, z, at);
                if (at[1] <= at[0]) continue;
                all++;
                var floor = pinned.surface(x, z, at[0], at[1], 0);
                var life = pinned.seaLife(floor, x, z, at[1] - at[0], at[1]);
                assertNotNull(life);
                assertEquals(coral(floor), life.coral() >= 0, "coral on coral, and nowhere else");
                if (life.coral() >= 0) {
                    assertTrue(floor.top().is(io.earthplatform.minecraft.cubic.gen.SeaLife.coralBlock(life.kind()).getBlock()), "of its kind");
                    assertEquals(0, life.seagrass());
                    corals++;
                    if (Math.max(Math.abs(dx), Math.abs(dz + 250)) < 128 + 30) near++;
                }
                assertEquals(0, life.kelp(), "no kelp in a warm sea");
                assertNull(before.seaLife(floor, x, z, at[1] - at[0], at[1]), "worlds made before strew as they did");
            }
            assertTrue(corals > all / 20, "reefs: " + corals + " of " + all);
            assertEquals(0, near, "none in the surf of the island");
        }
    }

    @Test
    void noLevelHasCoralInTheSurfThatNearGroundHasNot() throws Exception {
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 2, -81.4, EarthSeaFloorTest::reefDepth, (x, z) -> reefDepth(x, z) > 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            double[] share = new double[7];
            int[] at = new int[2];
            for (int level = 0; level < share.length; level++) {
                int voxel = 1 << level, step = Math.max(voxel, 4), all = 0, corals = 0, surf = 0;
                for (int dz = -700; dz < 250; dz += step) for (int dx = -600; dx < 600; dx += step) {
                    int x = Math.floorDiv(world.homeX + dx, voxel) * voxel + voxel / 2, z = Math.floorDiv(world.homeZ + dz, voxel) * voxel + voxel / 2;
                    pinned.farGround(level, x, z, at);
                    if (at[1] <= at[0]) continue;
                    all++;
                    if (!coral(pinned.seaSurface(x, z, at[1] - at[0], 27, 0, true, pinned.reefShare(x, z), voxel))) continue;
                    corals++;
                    if (Math.max(Math.abs(x - world.homeX), Math.abs(z - world.homeZ + 250)) < 128 + 30) surf++;
                }
                share[level] = corals / (double) all;
                assertEquals(0, surf, "level " + level + " has coral in the surf");
            }
            for (int level = 1; level < share.length; level++)
                assertEquals(share[0], share[level], level < 5 ? 0.03 : 0.1, "coral at level " + level + ": " + java.util.Arrays.toString(share));
        }
    }

    @Test
    void coralGrowsInWaterAtTheSeasLevelAlone() throws Exception {
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 2, -81.4, (x, z) -> reefDepth(x, z), (x, z) -> reefDepth(x, z) > 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            int corals = 0;
            for (int k = 0; k < 40_000; k++) {
                int x = world.homeX + k % 200 * 3, z = world.homeZ + 50 + k / 200;
                var bed = pinned.seaSurface(x, z, 9, 27, 0, true, pinned.reefShare(x, z), 1);
                if (pinned.seaLife(bed, x, z, 9, SEA).coral() >= 0) corals++;
                for (int over : new int[] {2, 12, 24}) assertEquals(-1, pinned.seaLife(bed, x, z, 9, SEA + over).coral(), "a lagoon " + over + " blocks up is a lake");
            }
            assertTrue(corals > 1000, "reefs in the sea there: " + corals);
        }
    }

    @Test
    void aMeadowIsGreenInTheNearestFarLevelToo() throws Exception {
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 2, -81.4, (x, z) -> -8, (x, z) -> WorldCoverSource.WATER)) {
            EarthGenerator before = generator(world, world.tiles, false), pinned = generator(world, world.tiles, true);
            int meadow = 0;
            for (int k = 0; k < 40_000; k++) {
                int x = world.homeX + k % 200 * 3, z = world.homeZ + k / 200 * 3;
                var near = pinned.seaSurface(x, z, 7, 25, 0, true, 0, 1);
                var far = pinned.farCover(near, x, z);
                assertEquals(pinned.seaSurface(x, z, 7, 25, 0, true, 0, 2).top(), far.top(), "level 0 as level 1");
                if (near.top().is(Blocks.MUD)) { meadow++; assertTrue(far.top().is(Blocks.MOSS_BLOCK)); assertEquals(near, before.farCover(near, x, z), "worlds made before have no such rule"); }
                else assertEquals(near, far);
            }
            assertTrue(meadow > 1000, "meadows to look at: " + meadow);
        }
    }

    /** A basin with a narrow way out. Its floor is mud, clay, gravel and sand, the same and as brown at every distance, and next to nothing grows on it. */
    @Test
    void aHarboursFloorIsBareMudAtEveryDistance() throws Exception {
        for (int metres : new int[] {2, 8}) {
            DoubleBinaryOperator deep = (x, z) -> Math.max(Math.abs(x), Math.abs(z)) < 300 || z > 0 && Math.abs(x) < 60 || z > 2500 ? -metres : 4;
            try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 42, -60, deep, (x, z) -> deep.applyAsDouble(x, z) > 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
                EarthGenerator pinned = generator(world, world.tiles, true), before = generator(world, world.tiles, false);
                int all = 0, mud = 0;
                long grass = 0;
                for (int dz = -220; dz < 220; dz += 3) for (int dx = -220; dx < 220; dx += 3) {
                    int x = world.homeX + dx, z = world.homeZ + dz, depth = 7;
                    assertEquals(0, pinned.clean(x, z), 1e-9);
                    var near = pinned.seaSurface(x, z, depth, 12, 0, false, 0, 1);
                    for (int voxel : new int[] {2, 8, 128}) assertEquals(near.top(), pinned.seaSurface(x, z, depth, 12, 0, false, 0, voxel).top(), "the same floor from afar");
                    assertEquals(near.top(), pinned.farCover(near, x, z).top(), "and no moss in the nearest far level");
                    all++;
                    if (near.top().is(Blocks.MUD)) mud++;
                    var life = pinned.seaLife(near, x, z, metres, SEA);
                    assertEquals(0, life.kelp());
                    grass += life.seagrass();
                    assertNull(before.seaLife(near, x, z, metres, SEA));
                }
                assertTrue(mud > all / 2, "mostly mud: " + mud + " of " + all);
                if (metres == 2) assertTrue(grass > 0 && grass < 60L * all, "a few tufts in the shallows: " + grass / all); else assertEquals(0, grass);
            }
        }
    }

    /** A straight coast that shelves gently, without deep water anywhere near: its floor is sand, near and far, and there is hardly anything for seagrass. */
    @Test
    void anOpenBeachThatShelvesGentlyHasASandyFloorAtEveryDistance() throws Exception {
        DoubleBinaryOperator deep = (x, z) -> z < 0 ? 3 : -Math.min(9, 1 + z / 60);
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 43.5, -58.5, deep, (x, z) -> z < 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            int grass = 0, all = 0;
            for (int dz = 20; dz < 700; dz += 7) for (int dx = -200; dx < 200; dx += 9) {
                int x = world.homeX + dx, z = world.homeZ + dz, depth = (int) Math.min(9, 2 + dz / 60);
                double clean = pinned.clean(x, z);
                assertTrue(clean < 0.05, "no deep water and no warm banks: " + clean);
                assertEquals(1, pinned.sand(x, z, depth, clean, 1), 1e-6);
                for (int voxel : new int[] {1, 2, 8, 128}) assertTrue(pinned.seaSurface(x, z, depth, 12, 0, false, 0, voxel).top().is(Blocks.SAND), "sand at " + dz + " from the shore");
                grass += pinned.seaLife(pinned.seaSurface(x, z, depth, 12, 0, false, 0, 1), x, z, depth, SEA).seagrass();
                all++;
            }
            assertTrue(grass < 60 * all, "as little seagrass as in a harbour: " + grass / all);
        }
    }

    /** A bay with a wide mouth, too shut in for a clean floor: mud, but for the strip along its beaches. */
    @Test
    void aBaysFloorIsMudButForTheStripAlongTheBeach() throws Exception {
        // Of the half it opens to, a quarter is land.
        DoubleBinaryOperator deep = (x, z) -> z > 0 && Math.abs(x) < 1000 + 2.5 * z ? -6 : 4;
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 43.5, -58.5, deep, (x, z) -> deep.applyAsDouble(x, z) > 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            int x = world.homeX;
            double shore = pinned.sand(x, world.homeZ + 12, 3, pinned.clean(x, world.homeZ + 12), 1), last = shore;
            for (int dz = 12; dz < 200; dz++) {
                double now = pinned.sand(x, world.homeZ + dz, 3, pinned.clean(x, world.homeZ + dz), 1);
                assertTrue(Math.abs(now - last) < 0.06, "no line where the sand ends, at " + dz);
                last = now;
            }
            assertTrue(shore > last + 0.25, "sand at the shore: " + shore + ", and farther out: " + last);
            assertEquals(last, pinned.sand(x, world.homeZ + 12, 12, pinned.clean(x, world.homeZ + 12), 1), 0.1, "no beach goes down so deep");
            // Nor does it end at one depth, which would be a line along the floor.
            double above = pinned.sand(x, world.homeZ + 12, 0, pinned.clean(x, world.homeZ + 12), 1), strip = above - last;
            for (int depth = 1; depth <= 14; depth++) {
                double now = pinned.sand(x, world.homeZ + 12, depth, pinned.clean(x, world.homeZ + 12), 1);
                assertTrue(now <= above && above - now < 0.45 * strip, "from " + above + " to " + now + " at the depth of " + depth);
                above = now;
            }
        }
    }

    /** The mud of a river's mouth is for where the sea is. A frozen river has no plants, and a lake or a river far from the sea keeps its own, at whatever height it stands. */
    @Test
    void onlyRiverMouthsByTheSeaHaveTheSeasMud() throws Exception {
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 43.5, -58.5, (x, z) -> x > 2000 ? -20 : x > 1700 ? 1 : 12,
                (x, z) -> x > 2000 || Math.abs(z) < 200 && x > 1800 || Math.hypot(x, z) < 200 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            var mud = Blocks.MUD.defaultBlockState();
            java.util.function.Function<net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>, io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface> bed =
                    biome -> new io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface(EarthShorelineTest.biomes.getHolderOrThrow(biome), mud, mud, 0, 0, 0, 0, 0, false);
            var river = bed.apply(net.minecraft.world.level.biome.Biomes.RIVER);
            var frozen = bed.apply(net.minecraft.world.level.biome.Biomes.FROZEN_RIVER);
            int mouth = world.homeX + 1950, z = world.homeZ;
            for (int water : new int[] {SEA - 1, SEA + 1}) {
                assertNotNull(pinned.seaLife(river, mouth, z, 2, water), "a river's mouth");
                assertEquals(0, pinned.seaLife(river, mouth, z, 5, water).seagrass());
                assertNull(pinned.seaLife(river, world.homeX, z, 2, water), "a lake two thousand blocks from the sea");
                assertNull(pinned.seaLife(frozen, mouth, z, 2, water), "nothing under the ice");
            }
            assertNull(pinned.seaLife(river, mouth, z, 2, SEA + 2));
        }
    }

    /** A search for a wreck or a ruin has to know the floor there, so the server thread reads none of it. Without cities nothing else is searched for like that. */
    @Test
    void withoutCitiesWrecksAndRuinsAloneAreSearchedForAside() throws Exception {
        try (var world = coast()) {
            EarthGenerator pinned = generator(world, world.tiles, true), before = generator(world, world.tiles, false);
            var settings = new net.minecraft.world.level.levelgen.structure.Structure.StructureSettings(net.minecraft.core.HolderSet.direct(EarthShorelineTest.biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.OCEAN)));
            for (var lies : List.of(new net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure(settings, false),
                    new net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure(settings, net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure.Type.COLD, 0.3F, 0.9F))) {
                assertTrue(pinned.searchesAside(lies));
                assertFalse(before.searchesAside(lies), "older worlds search as ever");
            }
            for (var other : List.of(new net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure(settings), new net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure(settings)))
                assertFalse(pinned.searchesAside(other));
        }
    }

    /** A lagoon that stands over the sea is no harbour, however shut in: sand and seagrass, as ever. */
    @Test
    void aLagoonOverTheSeaIsNoHarbour() throws Exception {
        // A strip of land 300 blocks wide between it and the sea.
        DoubleBinaryOperator deep = (x, z) -> Math.max(Math.abs(x), Math.abs(z)) < 600 ? 9 : Math.max(Math.abs(x), Math.abs(z)) < 900 ? 12 : -5;
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 2, -81.4, deep, (x, z) -> deep.applyAsDouble(x, z) == 12 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            int[] at = new int[2];
            pinned.ground(world.homeX, world.homeZ, at);
            int level = at[1];
            assertTrue(level > SEA + 4, "stands over the sea: " + level);
            int meadow = 0, bare = 0;
            for (int k = 0; k < 10_000; k++) {
                int x = world.homeX - 400 + k % 100 * 8, z = world.homeZ - 400 + k / 100 * 8;
                assertEquals(0, pinned.clean(x, z), 1e-6, "a harbour, at the sea's level");
                var floor = pinned.surface(x, z, level - 6, level, 0);
                assertTrue(floor.biome().is(net.minecraft.world.level.biome.Biomes.LUKEWARM_OCEAN) || floor.biome().is(net.minecraft.world.level.biome.Biomes.WARM_OCEAN), "a lagoon: " + floor.biome());
                assertTrue(floor.top().is(Blocks.SAND) || floor.top().is(Blocks.MUD), "sand, and the mud that seagrass holds: " + floor.top());
                int life = pinned.seaLife(floor, x, z, 6, level).seagrass();
                if (floor.top().is(Blocks.MUD)) {
                    meadow++;
                    assertTrue(life > 300, "a meadow on it: " + life);
                } else bare++;
            }
            assertTrue(meadow > 50 && bare > 5000, meadow + " of meadow and " + bare + " of sand");
            assertEquals(0, pinned.seaLife(pinned.surface(world.homeX, world.homeZ, level - 1, level, 0), world.homeX, world.homeZ, 1, level).seagrass(), "nothing in water one block deep");
        }
    }

    /** Kelp goes by how steeply the coast falls round a place: in a lagoon too it is that place's, and not that of the column asked for before, or of none. */
    @Test
    void aLagoonsKelpDoesNotGoByTheColumnBefore() throws Exception {
        // A lagoon four blocks over a cold sea, whose east lies near the deep.
        DoubleBinaryOperator deep = (x, z) -> Math.max(Math.abs(x), Math.abs(z)) < 600 ? 9 : Math.max(Math.abs(x), Math.abs(z)) < 900 ? 12 : x > 0 ? -200 : -5;
        try (var world = new SyntheticWorld(EarthShorelineTest.biomes, 43.5, -58.5, deep, (x, z) -> deep.applyAsDouble(x, z) == 12 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator pinned = generator(world, world.tiles, true);
            int level = SEA + 9, kelp = 0, x = 0, z = 0;
            var floor = pinned.seaSurface(world.homeX, world.homeZ, 12, 10, 0, false, 0, 1);
            // The first lagoon column of a thread with kelp, and what it grows right after its own place was looked at.
            for (int k = 0; k < 4000 && kelp <= 20; k++) {
                x = world.homeX - 500 + k % 50 * 20;
                z = world.homeZ - 500 + k / 50 * 12;
                pinned.clean(x, z);
                kelp = pinned.seaLife(floor, x, z, 12, level).kelp();
            }
            assertTrue(kelp > 20, "a stand to look at: " + kelp);
            int atX = x, atZ = z, west = world.homeX - 200_000;
            int[] first = new int[1];
            Thread fresh = new Thread(() -> first[0] = pinned.seaLife(floor, atX, atZ, 12, level).kelp());
            fresh.start();
            fresh.join();
            assertEquals(kelp, first[0], "the first column a thread asks for");
            pinned.clean(west, z);
            pinned.seaLife(floor, west, z, 3, level);
            assertEquals(kelp, pinned.seaLife(floor, x, z, 12, level).kelp(), "after a shallow one far off");
            pinned.clean(west, z);
            pinned.seaLife(floor, west, z, 24, level);
            assertEquals(kelp, pinned.seaLife(floor, x, z, 12, level).kelp(), "after a deep one far off");
        }
    }

    /** Metres: an island 256 blocks wide, a shelf nine metres deep and the deep sea from 300 blocks to the south; the shelf runs on to the north. */
    private static double reefDepth(double x, double z) {
        if (Math.max(Math.abs(x), Math.abs(z + 250)) < 128) return 5;
        return z < 300 ? -9 : Math.max(-400, -9 - (z - 300));
    }

    private static EarthGenerator.Local climate(double[] c) { return new EarthGenerator.Local(ClimateZone.OCEANIC, c[0], c[1], 1200, 0); }
    private static boolean coral(io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface surface) { return surface.top().toString().contains("coral"); }
}
