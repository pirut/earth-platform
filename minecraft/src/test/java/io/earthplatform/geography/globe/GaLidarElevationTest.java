package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleBinaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Geoscience Australia's lidar from a server that answers as the real one was seen to. */
class GaLidarElevationTest {
    private static final double LATITUDE = -33.86253, LONGITUDE = 151.20756;
    private static final int SIZE = 256;
    private static final float COMPOSITE = 56;

    @TempDir Path temp;
    private HttpServer server;
    private URI service;
    private final Set<String> asked = ConcurrentHashMap.newKeySet();
    /** Metres at a longitude and latitude; 0 where there is no data, as the service answers. */
    private volatile DoubleBinaryOperator ground = GaLidarElevationTest::slope;
    private volatile int status = 200;
    private volatile byte[] instead;
    private volatile int cutTo = Integer.MAX_VALUE;
    private volatile GlobalElevation.Tiles composite = (z, x, y) -> filled(COMPOSITE);
    private long refusedNanos;

    @BeforeEach void serve() throws Exception {
        refusedNanos = MercatorTileLayer.refusedNanos;
        MercatorTileLayer.refusedNanos = 0;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            asked.add(exchange.getRequestURI().getQuery());
            byte[] body = instead != null ? instead : tiff(query(exchange.getRequestURI().getQuery()));
            body = Arrays.copyOf(body, Math.min(cutTo, body.length));
            // The service sends a coverage in chunks, without a length.
            exchange.sendResponseHeaders(status, 0);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        service = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/wcs");
    }

    @AfterEach void stop() {
        MercatorTileLayer.refusedNanos = refusedNanos;
        HostBackoff.clear(service);
        server.stop(0);
    }

    @Test void theListCoversTheReportedPlaceAndNotTheDesertOrOtherCountries() {
        TileCoverage list = TileCoverage.load(GaLidarElevation.ID + ".txt");
        assertTrue(list.covers(12, x(12, LONGITUDE), y(12, LATITUDE)), "Sydney");
        assertTrue(list.covers(12, x(12, 153.0235), y(12, -27.4698)), "Brisbane");
        assertTrue(list.covers(12, x(12, 144.9631), y(12, -37.8136)), "Melbourne");
        assertFalse(list.covers(12, x(12, 131.0369), y(12, -25.3444)), "Uluru");
        assertFalse(list.covers(12, x(12, 174.7633), y(12, -36.8485)), "Auckland");
        assertFalse(list.covers(12, x(12, 2.35), y(12, 48.85)), "Paris");
    }

    @Test void everyZoomReadsTheGroundAndCoarseTilesAreLeftAlone() throws Exception {
        try (var layer = layer("a", true)) {
            for (int zoom = 12; zoom <= 15; zoom++) {
                int tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
                float[] values = filled(COMPOSITE);
                layer.refine(zoom, tx, ty, values);
                double off = 0;
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++)
                    off = Math.max(off, Math.abs(values[j * SIZE + i] - slope(longitude(zoom, tx, i), latitude(zoom, ty, j))));
                assertTrue(off < 0.05, "zoom " + zoom + " is " + off + " m off");
            }
            int before = asked.size();
            float[] coarse = filled(COMPOSITE);
            layer.refine(11, x(11, LONGITUDE), y(11, LATITUDE), coarse);
            assertArrayEquals(filled(COMPOSITE), coarse);
            assertEquals(before, asked.size(), "a coarse tile asks for nothing");
        }
    }

    @Test void neighbouringTilesShareBlocksAndReplayFromDiskAlone() throws Exception {
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        Map<String, float[]> online = new HashMap<>();
        try (var layer = layer("a", true)) {
            for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) online.put(i + "," + j, refined(layer, 15, tx + i, ty + j));
            assertTrue(asked.size() <= 16, "sixteen tiles asked for " + asked.size() + " blocks");
            assertEquals(asked.size(), layer.stats().downloads(), "no block was asked for twice");
        }
        server.stop(0);
        try (var layer = layer("a", false)) {
            for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) assertArrayEquals(online.get(i + "," + j), refined(layer, 15, tx + i, ty + j));
        }
    }

    @Test void whereTheLidarEndsOnLandItMeetsTheCompositeWithoutACliff() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double edge = longitude(zoom, tx + 1, 40);
        ground = (longitude, latitude) -> longitude < edge ? 7 : 0;
        try (var layer = layer("a", true)) {
            float[] west = refined(layer, zoom, tx, ty), east = refined(layer, zoom, tx + 1, ty);
            float before = Float.NaN;
            for (int i = 0; i < 2 * SIZE; i++) {
                float v = i < SIZE ? west[100 * SIZE + i] : east[100 * SIZE + i - SIZE];
                assertTrue(v >= 7 - 0.01 && v <= COMPOSITE + 0.01, "pixel " + i + " reads " + v);
                if (i > 0) assertTrue(Math.abs(v - before) < 2.5, "a step of " + Math.abs(v - before) + " m at pixel " + i);
                before = v;
            }
            assertEquals(7, west[100 * SIZE], 0.01, "well inside, the lidar stands alone");
            assertEquals(COMPOSITE, east[100 * SIZE + 60], 0, "past its edge the composite is untouched, not 0");
        }
    }

    @Test void allZoomsEndTheLidarAtTheSamePlace() throws Exception {
        double edge = LONGITUDE;
        ground = (longitude, latitude) -> longitude < edge ? 7 : 0;
        double[] halfway = new double[16];
        try (var layer = layer("a", true)) {
            for (int zoom = 12; zoom <= 15; zoom++) {
                // Some way west of the edge the weights cross a half, at every zoom within a pixel of zoom 12.
                int tx = x(zoom, edge - 0.0013), ty = y(zoom, LATITUDE);
                float[] values = refined(layer, zoom, tx, ty);
                for (int i = 0; i < SIZE; i++) if (values[100 * SIZE + i] < (COMPOSITE + 7) / 2) halfway[zoom] = longitude(zoom, tx, i);
            }
        }
        for (int zoom = 13; zoom <= 15; zoom++) assertEquals(halfway[12], halfway[zoom], 360.0 / (1 << 20) * 1.5, "zoom " + zoom);
    }

    @Test void atTheSeaTheLidarRunsToTheShoreAndTheSeaStaysSea() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double shore = longitude(zoom, tx, 127.5);
        ground = (longitude, latitude) -> longitude < shore ? 3 : 0;
        composite = (z, x, y) -> {
            float[] tile = filled(COMPOSITE);
            for (int at = 0; at < tile.length; at++) if (longitude(z, x, at % SIZE) > shore) tile[at] = 0;
            return tile;
        };
        try (var layer = layer("a", true)) {
            float[] values = new float[SIZE * SIZE];
            for (int at = 0; at < values.length; at++) values[at] = at % SIZE < 128 ? COMPOSITE : 0;
            layer.refine(zoom, tx, ty, values);
            assertEquals(3, values[100 * SIZE + 120], 0.01, "a quay's rooftops don't come back along the shore");
            for (int i = 128; i < SIZE; i++) assertEquals(0, values[100 * SIZE + i], 0, "sea at pixel " + i);
        }
    }

    @Test void slitsBetweenSurveysAreFilledAcross() throws Exception {
        double slit = GaLidarElevation.WEST + Math.floor((LONGITUDE - GaLidarElevation.WEST) / GaLidarElevation.ACROSS) * GaLidarElevation.ACROSS;
        ground = (longitude, latitude) -> longitude > slit && longitude < slit + 2 * GaLidarElevation.ACROSS ? 0 : 7;
        try (var layer = layer("a", true)) {
            for (int zoom = 12; zoom <= 15; zoom++)
                for (float v : refined(layer, zoom, x(zoom, LONGITUDE), y(zoom, LATITUDE))) assertEquals(7, v, 0.01, "zoom " + zoom);
        }
    }

    @Test void damagedHeightsAreNoData() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double pit = GaLidarElevation.WEST + (Math.floor((longitude(zoom, tx, 100) - GaLidarElevation.WEST) / GaLidarElevation.ACROSS) + 0.5) * GaLidarElevation.ACROSS;
        ground = (longitude, latitude) -> Math.abs(longitude - pit) < GaLidarElevation.ACROSS / 4 ? -435 : longitude > pit && longitude < pit + 1.1 * GaLidarElevation.ACROSS ? Double.NaN : 7;
        try (var layer = layer("a", true)) {
            for (float v : refined(layer, zoom, tx, ty)) assertEquals(7, v, 0.01);
        }
    }

    @Test void aPlaceWithNothingKeepsTheCompositeAndIsNotAskedForAgain() throws Exception {
        ground = (longitude, latitude) -> 0;
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        try (var layer = layer("a", true)) { assertArrayEquals(filled(COMPOSITE), refined(layer, 15, tx, ty)); }
        asked.clear();
        try (var layer = layer("a", true)) { assertArrayEquals(filled(COMPOSITE), refined(layer, 15, tx, ty)); }
        assertEquals(Set.of(), asked);
    }

    @Test void aServerInTroubleLeavesTheTileUnmadeUntilItAnswers() throws Exception {
        byte[] error = "<?xml version=\"1.0\"?><ServiceExceptionReport/>".getBytes(StandardCharsets.UTF_8);
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        for (var trouble : List.of(Map.entry(500, error), Map.entry(404, error), Map.entry(403, error), Map.entry(200, error), Map.entry(200, new byte[0]))) {
            Path cache = temp.resolve("trouble-" + trouble.getKey() + "-" + trouble.getValue().length);
            status = trouble.getKey();
            instead = trouble.getValue();
            try (var layer = layer(cache.getFileName().toString(), true)) {
                assertUnmade(layer, tx, ty, "status " + status);
                assertNothingKept(cache);
                status = 200;
                instead = null;
                HostBackoff.clear(service);
                assertEquals(slope(longitude(15, tx, 0), latitude(15, ty, 0)), refined(layer, 15, tx, ty)[0], 0.05, "after status " + trouble.getKey());
            }
        }
    }

    @Test void aCutAnswerIsNeverTerrain() throws Exception {
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        for (int length : new int[] {4, 200, 600, 400_000}) {
            cutTo = length;
            try (var layer = layer("cut" + length, true)) {
                assertUnmade(layer, tx, ty, "cut to " + length);
                assertNothingKept(temp.resolve("cut" + length));
            }
            HostBackoff.clear(service);
        }
    }

    @Test void theElevationTileWaitsForTheLidarAndIsNotKeptWithoutIt() throws Exception {
        byte[] png = TerrariumTileSource.encode(filled(COMPOSITE));
        server.createContext("/tiles/", exchange -> {
            exchange.sendResponseHeaders(200, png.length);
            exchange.getResponseBody().write(png);
            exchange.close();
        });
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        status = 404;
        try (var layer = layer("lidar", true);
             var tiles = new TerrariumTileSource(service.resolve("/tiles/"), temp.resolve("tiles"), true, 16, 4, Duration.ofSeconds(5), List.of(layer), true)
                     .withProcessedCache(temp.resolve("processed"), "pin")) {
            assertThrows(MissingTerrainException.class, () -> tiles.tile(15, tx, ty));
            assertNothingKept(temp.resolve("processed"));
            status = 200;
            assertEquals(slope(longitude(15, tx, 128), latitude(15, ty, 128)), tiles.tile(15, tx, ty)[128 * SIZE + 128], 0.05);
        }
    }

    private static void assertUnmade(GaLidarElevation layer, int tx, int ty, String why) {
        float[] values = filled(COMPOSITE);
        assertThrows(MissingTerrainException.class, () -> layer.refine(15, tx, ty, values), why);
        assertArrayEquals(filled(COMPOSITE), values, why);
    }

    private static void assertNothingKept(Path cache) throws IOException {
        if (!Files.exists(cache)) return;
        try (var files = Files.walk(cache)) { assertEquals(List.of(), files.filter(Files::isRegularFile).toList()); }
    }

    private GaLidarElevation layer(String cache, boolean network) throws IOException {
        return new GaLidarElevation(service, (z, x, y) -> composite.tile(z, x, y), temp.resolve(cache), network, 64, 4, Duration.ofSeconds(5));
    }

    private static float[] refined(GaLidarElevation layer, int zoom, int x, int y) {
        float[] values = filled(COMPOSITE);
        layer.refine(zoom, x, y, values);
        return values;
    }

    private static float[] filled(float metres) {
        float[] tile = new float[SIZE * SIZE];
        Arrays.fill(tile, metres);
        return tile;
    }

    private static double slope(double longitude, double latitude) { return 20 + (longitude - LONGITUDE) * 100 + (latitude - LATITUDE) * 80; }

    private static int x(int zoom, double longitude) { return (int) ((longitude + 180) / 360 * (1 << zoom)); }
    private static int y(int zoom, double latitude) {
        return (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2)) / Math.PI) / 2 * (1 << zoom));
    }
    private static double longitude(int zoom, int x, double i) { return ((double) x * SIZE + i + 0.5) / ((double) SIZE * (1 << zoom)) * 360 - 180; }
    private static double latitude(int zoom, int y, double j) { return MercatorTileLayer.latitude((double) SIZE * (1 << zoom), (double) y * SIZE + j + 0.5); }

    private static Map<String, String> query(String query) {
        Map<String, String> out = new HashMap<>();
        for (String pair : query.split("&")) out.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
        return out;
    }

    /** A coverage as the service writes one: float32 in tiles of 128 pixels, uncompressed, tiles of nothing but 0 left out. */
    private byte[] tiff(Map<String, String> query) {
        double[] box = Arrays.stream(query.get("BBOX").split(",")).mapToDouble(Double::parseDouble).toArray();
        int width = Integer.parseInt(query.get("WIDTH")), height = Integer.parseInt(query.get("HEIGHT")), tiles = width / 128 * (height / 128);
        double across = (box[2] - box[0]) / width, down = (box[3] - box[1]) / height;
        int tables = 8 + 2 + 11 * 12 + 4, scale = tables + 8 * tiles, tie = scale + 24, data = tie + 48;
        ByteBuffer out = ByteBuffer.allocate(data + tiles * 128 * 128 * 4).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8).putShort((short) 11);
        int[][] entries = {{256, 4, 1, width}, {257, 4, 1, height}, {258, 3, 1, 32}, {259, 3, 1, 1}, {322, 3, 1, 128}, {323, 3, 1, 128},
                {324, 4, tiles, tables}, {325, 4, tiles, tables + 4 * tiles}, {339, 3, 1, 3}, {33550, 12, 3, scale}, {33922, 12, 6, tie}};
        for (int[] entry : entries) out.putShort((short) entry[0]).putShort((short) entry[1]).putInt(entry[2]).putInt(entry[3]);
        out.putInt(0);
        out.position(scale).putDouble(across).putDouble(down).putDouble(0);
        out.putDouble(0).putDouble(0).putDouble(0).putDouble(box[0]).putDouble(box[3]).putDouble(0);
        int end = data;
        for (int t = 0; t < tiles; t++) {
            boolean any = false;
            for (int at = 0; at < 128 * 128; at++) {
                int i = t % (width / 128) * 128 + at % 128, j = t / (width / 128) * 128 + at / 128;
                float v = (float) ground.applyAsDouble(box[0] + (i + 0.5) * across, box[3] - (j + 0.5) * down);
                any |= v != 0;
                out.putFloat(end + 4 * at, v);
            }
            if (!any) continue;
            out.putInt(tables + 4 * t, end).putInt(tables + 4 * tiles + 4 * t, 128 * 128 * 4);
            end += 128 * 128 * 4;
        }
        return Arrays.copyOf(out.array(), end);
    }
}
