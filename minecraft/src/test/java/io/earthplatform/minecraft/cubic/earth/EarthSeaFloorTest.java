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
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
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
            assertEquals(older + ",seaFloor=v1.2", now);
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

    @Test
    void theStripAtNahantHasNoChannelDownItsMiddle() throws Exception {
        Strip strip = new Strip();
        try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
            for (int level : new int[] {0, 3}) {
                boolean[] older = wet(world, water, false, level), now = wet(world, water, true, level);
                int before = drowned(strip, older), left = drowned(strip, now);
                assertTrue(before > 150, "level " + level + ", the channel this is about: " + before);
                assertTrue(left < before / 5, "level " + level + ": " + left + " of " + before + " columns are still water");
                for (int k = 0; k < now.length; k++) if (now[k] != older[k])
                    assertTrue(older[k] && strip.metres(x(k), z(k)) > 0, "only the strip changes, not the shore: " + x(k) + ", " + z(k));
            }
        }
    }

    @Test
    void aCreekDownTheSameStripStays() throws Exception {
        // The same ground, with water seen along the river map's line, often or but one year in five, and then with a stream drained along it.
        for (int seen : new int[] {60, 20, 0}) {
            boolean stream = seen == 0;
            Strip strip = new Strip();
            for (int k = 0; k < strip.seen.length; k++) if (strip.river[k] != 0) {
                if (stream) strip.drained[k] = 1;
                else strip.seen[k] = (byte) Math.max(strip.seen[k], seen);
            }
            try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
                int before = drowned(strip, wet(world, water, false, 0)), now = drowned(strip, wet(world, water, true, 0));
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
                GeoPoint point = world.generator.grid().tryGeographic(world.homeX + x(k) + 0.5, world.homeZ + z(k) + 0.5);
                int i = (int) ((point.longitude() + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE) - strip.column, j = (int) ((SurfaceWaterSource.NORTH - point.latitude()) * SurfaceWaterSource.PIXELS_PER_DEGREE) - strip.row;
                if (i < 0 || j < 0 || i >= strip.wide || j >= strip.high) continue;
                if (!creek[j * strip.wide + i]) {
                    if (!now[k]) beside++;
                    continue;
                }
                before++;
                if (now[k]) left++;
            }
            assertTrue(before > 40 && left > before * 9 / 10, left + " of " + before + " columns of the creek are still water, and " + beside + " beside it are land");
        }
    }

    /** The year's mean and the warmest quarter as the climate maps have them: the floors of Tampa Bay and Clearwater were reefs. */
    @Test
    void coralGrowsOnlyWhereWintersAreWarmAndInNoSquares() throws Exception {
        try (var world = new SyntheticWorld((x, z) -> -8, (x, z) -> WorldCoverSource.WATER)) {
            EarthGenerator before = generator(world, world.tiles, false), pinned = generator(world, world.tiles, true);
            double[][] reefs = {{25.0, 27.9}, {24.6, 27.6}, {24.3, 29.5}, {24.7, 26.9}, {22.8, 25.6}}, none = {{22.3, 27.4}, {22.7, 27.4}, {23.1, 28.4}, {20.4, 27.5}};
            for (double[] c : reefs) assertTrue(pinned.reefs(climate(c)), "Looe Key, Miami, Hurghada, Cairns, Heron Island: " + c[0]);
            for (double[] c : none) {
                assertFalse(pinned.reefs(climate(c)), "Tampa Bay, Sarasota, Laguna Madre, Lake Pontchartrain: " + c[0]);
                assertTrue(before.reefs(climate(c)), "worlds made before go by the mean alone");
            }
            int warm = 0, squares = 0, pairs = 0, old = 0, oldPairs = 0;
            for (int z = 0; z < 600; z++) for (int x = 0; x < 600; x++) {
                var cool = pinned.seaSurface(x, z, 7, 22.3, 0, false);
                assertFalse(coral(cool) || cool.biome().is(net.minecraft.world.level.biome.Biomes.WARM_OCEAN), "no coral, and no biome that plants it, at " + x + ", " + z);
                var here = pinned.seaSurface(x, z, 7, 25, 0, true);
                if (coral(here)) warm++;
                // Between two reef columns side by side, how many changes of kind lie on the lines of the squares of seven.
                var next = pinned.seaSurface(x + 1, z, 7, 25, 0, true);
                if (coral(here) && coral(next) && here.top() != next.top()) { pairs++; if (Math.floorMod(x + 1, 7) == 0) squares++; }
                here = before.seaSurface(x, z, 7, 25, 0, true);
                next = before.seaSurface(x + 1, z, 7, 25, 0, true);
                if (coral(here) && coral(next) && here.top() != next.top()) { oldPairs++; if (Math.floorMod(x + 1, 7) == 0) old++; }
            }
            assertTrue(warm > 3000, "reefs where they may grow: " + warm);
            assertEquals(oldPairs, old, "in worlds made before every change lies on such a line");
            assertEquals(1 / 7.0, squares / (double) pairs, 0.06, "and here no more than anywhere");
        }
    }

    private static EarthGenerator.Local climate(double[] c) { return new EarthGenerator.Local(ClimateZone.OCEANIC, c[0], c[1], 1200, 0); }
    private static boolean coral(io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface surface) { return surface.top().toString().contains("coral"); }
}
