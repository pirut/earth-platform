package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Mapterhorn layer over a local server: real tiles of Saxony and Finland, and a made one. */
class MapterhornElevationTest {
    private static final int SIZE = 256, SOURCE = 512;
    /** The zoom-14 tile of the Bastei in Saxon Switzerland. */
    private static final int X = 8837, Y = 5486;

    @TempDir Path cache;
    private final Map<String, byte[]> tiles = new ConcurrentHashMap<>();
    private final Queue<String> asked = new ConcurrentLinkedQueue<>(), agents = new ConcurrentLinkedQueue<>();
    /** What the server answers for a tile it does not have; 0 to say nothing until the client gives up. */
    private volatile int otherwise = 404;
    private HttpServer server;
    private ExecutorService threads;
    private URI base;

    @BeforeEach void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(threads = Executors.newFixedThreadPool(4));
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            asked.add(path);
            agents.add(String.valueOf(exchange.getRequestHeaders().getFirst("User-Agent")));
            byte[] body = tiles.get(path);
            if (body != null) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else if (otherwise == 0) {
                try { Thread.sleep(1500); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            } else {
                if (otherwise == 429) exchange.getResponseHeaders().set("Retry-After", "0");
                exchange.sendResponseHeaders(otherwise, -1);
            }
            exchange.close();
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        HostBackoff.clear(base);
    }

    @AfterEach void stop() {
        HostBackoff.clear(base);
        server.stop(0);
        threads.shutdownNow();
    }

    private MapterhornElevation layer(boolean network) throws IOException { return layer(network, Duration.ofSeconds(5)); }

    private MapterhornElevation layer(boolean network, Duration timeout) throws IOException {
        return new MapterhornElevation(base, cache, network, 8, 2, timeout);
    }

    private static float[] today() {
        float[] metres = new float[SIZE * SIZE];
        Arrays.fill(metres, 200);
        return metres;
    }

    private List<String> saved() throws IOException {
        try (Stream<Path> files = Files.walk(cache)) {
            return files.filter(Files::isRegularFile).map(f -> cache.relativize(f).toString().replace('\\', '/')).sorted().toList();
        }
    }

    private static int[] tileOf(double lat, double lon, int zoom) {
        int n = 1 << zoom;
        return new int[] {(int) ((lon + 180) / 360 * n),
            (int) ((1 - Math.log(Math.tan(Math.toRadians(lat)) + 1 / Math.cos(Math.toRadians(lat))) / Math.PI) / 2 * n)};
    }

    @Test void readsOnlyWhereEverySurveyMayBeUsed() throws Exception {
        Object[][] places = {
            {"Bastei", 50.9620, 14.0730, true}, {"Zugspitze", 47.4211, 10.9853, true}, {"Koli", 63.0970, 29.8060, true},
            {"Dachstein", 47.4752, 13.6063, true}, {"Mount Cook", -43.5950, 170.1420, true}, {"Prague", 50.0875, 14.4213, true},
            {"Preikestolen", 58.9863, 6.1904, true}, {"Madrid", 40.4168, -3.7038, true},
            // Licence unproven (Carinthia's 1 m model), another layer's ground, or no survey we took.
            {"Grossglockner", 47.0742, 12.6947, false}, {"Paris", 48.8566, 2.3522, false}, {"Matterhorn", 45.9764, 7.6586, false},
            {"Fuji", 35.3606, 138.7274, false}, {"New York", 40.7128, -74.0060, false}, {"Sydney", -33.8688, 151.2093, false},
            {"Reykjavik", 64.1466, -21.9426, false}, {"Moscow", 55.7558, 37.6173, false}, {"Bratislava", 48.1486, 17.1077, false},
            {"mid Atlantic", 40.0, -40.0, false},
        };
        try (var layer = layer(false)) {
            for (Object[] place : places) for (int zoom = 12; zoom <= 15; zoom++) {
                int[] at = tileOf((double) place[1], (double) place[2], zoom);
                assertEquals(place[3], layer.covers(zoom, at[0], at[1]), place[0] + " at zoom " + zoom);
            }
            int[] coarse = tileOf(50.9620, 14.0730, 11);
            assertFalse(layer.covers(11, coarse[0], coarse[1]), "coarse tiles stay today's");
            float[] far = today();
            layer.refine(11, coarse[0], coarse[1], far);
            assertArrayEquals(today(), far);
        }
    }

    /** Four tiles take one source tile's quarters pixel for pixel, so inside it and past its edges no seam can show. */
    @Test void aTileIsAQuarterOfTheSourceTilePixelForPixel() throws Exception {
        byte[] saxony = LosslessWebpTest.fixture("14-8837-5486");
        tiles.put("/14/" + X + "/" + Y + ".webp", saxony);
        float[] source = MapterhornElevation.decode(saxony);
        // Heights as libwebp reads them.
        assertEquals(313.75f, source[0]);
        assertEquals(298.375f, source[255 * SOURCE + 255]);
        assertEquals(299.625f, source[256 * SOURCE + 256]);
        assertEquals(351f, source[300 * SOURCE + 511]);
        assertEquals(265.75f, source[400 * SOURCE + 100]);
        try (var layer = layer(true)) {
            for (int down = 0; down < 2; down++) for (int across = 0; across < 2; across++) {
                assertNull(layer.share(15, 2 * X + across, 2 * Y + down), "well inside the list");
                float[] tile = today();
                layer.refine(15, 2 * X + across, 2 * Y + down, tile);
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++)
                    assertEquals(source[(down * SIZE + j) * SOURCE + across * SIZE + i], tile[j * SIZE + i], 1e-4f, across + "," + down + " " + i + "," + j);
            }
        }
        assertEquals(List.of("/14/" + X + "/" + Y + ".webp"), List.copyOf(asked), "one download for four tiles");
        assertEquals(List.of("earth-platform/mapterhorn-v1"), List.copyOf(agents), "nothing about the player is sent");
        assertEquals(List.of("terrain/14/" + X + "/" + Y + ".tile"), saved());
        float[] offline = today(), online = today();
        try (var layer = layer(false)) { layer.refine(15, 2 * X, 2 * Y, offline); }
        try (var layer = layer(true)) { layer.refine(15, 2 * X, 2 * Y, online); }
        assertArrayEquals(online, offline);
        assertEquals(1, asked.size(), "the disk cache answers from then on");
    }

    @Test void readsFinlandsLakesAndHills() throws Exception {
        byte[] koli = LosslessWebpTest.fixture("14-9549-4461");
        tiles.put("/14/9549/4461.webp", koli);
        float[] tile = today();
        try (var layer = layer(true)) { layer.refine(15, 2 * 9549, 2 * 4461 + 1, tile); }
        assertEquals(115.5, tile[(400 - 256) * SIZE + 100], 1e-4);
        for (float metres : tile) assertTrue(metres >= 94.7 && metres <= 178.1);
    }

    /** The made tile: 300 m, but a block of zeros, a single zero, and two heights no ground has. */
    @Test void blocksOfZeroAndFaultsLeaveTodaysGround() throws Exception {
        byte[] made = LosslessWebpTest.fixture("ground-300");
        float[] source = MapterhornElevation.decode(made);
        assertTrue(Float.isNaN(source[130 * SOURCE + 80]), "a block of zeros is no data");
        assertTrue(Float.isNaN(source[100 * SOURCE + 40]), "to its corner");
        assertEquals(300, source[99 * SOURCE + 40], "and no further");
        assertEquals(0, source[300 * SOURCE + 300], "a lone zero is ground");
        assertTrue(Float.isNaN(source[20 * SOURCE + 400]) && Float.isNaN(source[21 * SOURCE + 430]), "9500 m and -900 m are faults");

        tiles.put("/14/" + X + "/" + Y + ".webp", made);
        float[] tile = today(), sea = new float[SIZE * SIZE];
        try (var layer = layer(true)) {
            layer.refine(15, 2 * X, 2 * Y, tile);
            assertEquals(300, tile[10 * SIZE + 10], 1e-4);
            assertEquals(200, tile[130 * SIZE + 80], 0, "today's ground where the source has none");
            for (int i = 1; i < SIZE; i++)
                assertTrue(Math.abs(tile[130 * SIZE + i] - tile[130 * SIZE + i - 1]) < 50, "eases into the void at " + i);
            // Seabed below the block of zeros stays seabed.
            Arrays.fill(sea, -40);
            layer.refine(15, 2 * X, 2 * Y, sea);
            assertEquals(-40, sea[130 * SIZE + 80], 0);
        }
    }

    @Test void aTileTheServerLacksIsTodaysGroundAndRemembered() throws Exception {
        float[] tile = today();
        try (var layer = layer(true)) { layer.refine(15, 2 * X, 2 * Y, tile); }
        assertArrayEquals(today(), tile);
        assertEquals(List.of("terrain/14/" + X + "/" + Y + ".none"), saved());
        try (var layer = layer(true)) { layer.refine(15, 2 * X, 2 * Y, tile); }
        assertArrayEquals(today(), tile);
        assertEquals(1, asked.size());
    }

    @Test void failedDownloadsFailTheTileAndSaveNothing() throws Exception {
        for (int status : new int[] {500, 429, 0}) {
            otherwise = status;
            HostBackoff.clear(base);
            float[] tile = today();
            try (var layer = layer(true, Duration.ofMillis(status == 0 ? 200 : 5000))) {
                assertThrows(MissingTerrainException.class, () -> layer.refine(15, 2 * X, 2 * Y, tile), "status " + status);
                assertArrayEquals(today(), tile);
                assertEquals(List.of(), saved(), "status " + status);
            }
        }
        // The server back, the same place reads as if nothing had happened.
        HostBackoff.clear(base);
        tiles.put("/14/" + X + "/" + Y + ".webp", LosslessWebpTest.fixture("ground-300"));
        float[] tile = today();
        try (var layer = layer(true)) { layer.refine(15, 2 * X, 2 * Y, tile); }
        assertEquals(300, tile[0], 1e-4);
        try (var layer = layer(false)) {
            assertThrows(MissingTerrainException.class, () -> layer.refine(15, 2 * X + 2, 2 * Y, today()), "offline without the tile");
        }
    }

    /**
     * A refusal, a web page, a lossy or a cut tile: the game goes on with today's ground, and neither the source tile nor the
     * finished tile made without it is kept, so the next session reads the survey.
     */
    @Test void aBrokenAnswerIsNeverKept(@TempDir Path finished) throws Exception {
        String path = "/14/" + X + "/" + Y + ".webp";
        byte[] whole = LosslessWebpTest.fixture("14-8837-5486"), flat = TerrariumTileSource.encode(today());
        // The composite, from the same server: 200 m everywhere.
        for (int zoom = 0; zoom <= 15; zoom++) for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++)
            tiles.put("/terrarium/" + zoom + "/" + ((2 * X >> 15 - zoom) + dx) + "/" + ((2 * Y >> 15 - zoom) + dy) + ".png", flat);
        byte[][] answers = {null, "<html>busy</html>".getBytes(), LosslessWebpTest.fixture("lossy"), Arrays.copyOf(whole, 40_000), whole};
        otherwise = 403;
        for (byte[] answer : answers) {
            if (answer == null) tiles.remove(path); else tiles.put(path, answer);
            try (var layer = layer(true);
                 var source = new TerrariumTileSource(base.resolve("terrarium/"), null, true, 64, 4, Duration.ofSeconds(5), List.of(layer), true)) {
                source.withProcessedCache(finished, "test+mapterhorn-v1");
                float[] tile = source.tile(15, 2 * X, 2 * Y);
                if (answer == whole) {
                    assertEquals(313.75, tile[0], 1e-2, "the survey once it answers");
                    assertEquals(List.of("terrain/14/" + X + "/" + Y + ".tile"), saved());
                } else {
                    assertEquals(200, tile[0], 1e-2);
                    assertEquals(List.of(), saved());
                }
            }
        }
    }

    @Test void theSourceEasesInFromTheEdgeOfTheList() throws Exception {
        TileCoverage areas = TileCoverage.load("mapterhorn-v1.txt");
        // The first listed cell with none to its west, and three of each beside them north to south.
        int[] cell = null;
        for (int y = 1300; y < 1420 && cell == null; y++) for (int x = 2100; x < 2300 && cell == null; x++) {
            boolean straight = true;
            for (int dy = -1; dy <= 1; dy++)
                straight &= !areas.covers(12, x - 1, y + dy) && areas.covers(12, x, y + dy) && areas.covers(12, x + 1, y + dy);
            if (straight) cell = new int[] {x, y};
        }
        assertNotNull(cell);
        int x = cell[0], y = cell[1];
        // At zoom 15 the cell is eight tiles wide and the easing half a tile: 0 at the edge, 1 from the middle on.
        float[] edge = MapterhornElevation.share(areas, 15, x << 3, (y << 3) + 4);
        assertNotNull(edge);
        for (int j = 0; j < SIZE; j += 51) {
            assertTrue(edge[j * SIZE] < 1e-3);
            assertEquals(0.5, edge[j * SIZE + 64], 0.02);
            for (int i = 1; i < SIZE; i++) assertTrue(edge[j * SIZE + i] >= edge[j * SIZE + i - 1] && edge[j * SIZE + i] - edge[j * SIZE + i - 1] < 0.02);
            for (int i = 128; i < SIZE; i++) assertEquals(1, edge[j * SIZE + i]);
        }
        assertNull(MapterhornElevation.share(areas, 15, (x << 3) + 1, (y << 3) + 4), "the next tile takes all of it");
        // Coarser tiles see the same ground: a zoom-14 pixel lies between two of zoom 15.
        float[] coarse = MapterhornElevation.share(areas, 14, x << 2, (y << 2) + 2);
        for (int i = 0; i < SIZE / 2; i++) assertEquals((edge[2 * i] + edge[2 * i + 1]) / 2, coarse[i], 1e-3);

        // 100 m between the source and today's ground becomes a slope of under 2 m a pixel, not a cliff.
        otherwise = 500;
        tiles.put("/14/" + (x << 2) + "/" + ((y << 2) + 2) + ".webp", LosslessWebpTest.fixture("ground-300"));
        float[] tile = today();
        try (var layer = layer(true)) {
            layer.refine(15, x << 3, (y << 3) + 4, tile);
            float[] outside = today();
            layer.refine(15, (x << 3) - 1, (y << 3) + 4, outside);
            assertArrayEquals(today(), outside);
        }
        assertEquals(200, tile[0], 0.1);
        assertEquals(300, tile[SIZE - 1], 1e-3);
        for (int i = 1; i < SIZE; i++) assertTrue(tile[i] >= tile[i - 1] - 1e-3 && tile[i] - tile[i - 1] < 2, "step at " + i);
        assertEquals(1, asked.size(), "nothing is asked for outside the list");
    }

    /** Two tiles that meet near a corner of the list agree along their shared edge. */
    @Test void easingAgreesAcrossTiles() {
        TileCoverage areas = TileCoverage.load("mapterhorn-v1.txt");
        int checked = 0;
        for (int y = 1300; y < 1420; y++) for (int x = 2100; x < 2300; x++) {
            if (!areas.covers(12, x, y) || !areas.covers(12, x + 1, y)) continue;
            float[] west = MapterhornElevation.share(areas, 13, 2 * x + 1, 2 * y), east = MapterhornElevation.share(areas, 13, 2 * x + 2, 2 * y);
            if (west == null && east == null) continue;
            checked++;
            for (int j = 0; j < SIZE; j++) {
                float a = west == null ? 1 : west[j * SIZE + SIZE - 1], b = east == null ? 1 : east[j * SIZE];
                assertEquals(a, b, 0.06, "cells " + x + " and " + (x + 1) + "," + y + " row " + j);
            }
        }
        assertTrue(checked > 20, "pairs at the list's edge: " + checked);
    }
}
