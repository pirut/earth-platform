package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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

/** ÍslandsDEM from a server of files laid out as the real ones are, made up as they are asked for. */
class IslandsDemElevationTest {
    private static final int SIZE = 256, BLOCK = 512, SLOT = 9 + 8 * (3 + (128 << 10)), HEADER = 65536;
    private static final float NONE = -Float.MAX_VALUE;
    /** On the seam of sheets 56 and 57, beside Reykjavík. */
    private static final double EAST = 2_540_000, NORTH = 205_000;

    @TempDir Path temp;
    private HttpServer server;
    private URI base;
    private final Set<String> asked = ConcurrentHashMap.newKeySet();
    /** Metres at an east and north, NaN where the model has nothing. */
    private volatile DoubleBinaryOperator ground = IslandsDemElevationTest::slope;
    private volatile GlobalElevation.Tiles composite = (z, x, y) -> filled(30);
    private volatile int status = 206;
    private volatile String edition = "\"one\"";
    private volatile boolean breakHeaders, breakBlocks;
    private double latitude, longitude;

    @BeforeEach void serve() throws Exception {
        double[] place = new double[2];
        IslandsDemElevation.geographic(EAST, NORTH, place);
        latitude = place[0];
        longitude = place[1];
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(1), range = exchange.getRequestHeaders().getFirst("Range").substring(6);
            asked.add(name + " " + range);
            long from = Long.parseLong(range.split("-")[0]);
            int length = (int) (Long.parseLong(range.split("-")[1]) - from + 1);
            byte[] body = status == 206 ? part(name, from, length) : "no".getBytes(StandardCharsets.US_ASCII);
            exchange.getResponseHeaders().set("ETag", edition);
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + (from + body.length - 1) + "/9000000000");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    @AfterEach void stop() {
        HostBackoff.clear(base);
        server.stop(0);
    }

    @Test void projectsAsProjDoes() {
        double[] out = new double[2];
        // EPSG:8088 from PROJ 9: downtown Reykjavík, Seljalandsfoss and the far north-east.
        for (double[] known : new double[][] {{64.14586, -21.9175, 2558033.1162, 208056.3505}, {63.6157, -19.9886, 2650954.8776, 146057.1734}, {66.45, -14.6, 2896142.7223, 468512.0662}}) {
            IslandsDemElevation.project(known[0], known[1], out);
            assertEquals(known[2], out[0], 0.001);
            assertEquals(known[3], out[1], 0.001);
            IslandsDemElevation.geographic(known[2], known[3], out);
            assertEquals(known[0], out[0], 1e-8);
            assertEquals(known[1], out[1], 1e-8);
        }
    }

    @Test void theIndexNamesEveryFileAndItsVersion() throws IOException {
        int sheets = 0;
        try (var lines = new BufferedReader(new InputStreamReader(IslandsDemElevation.class.getResourceAsStream("islandsdem-v1.txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = lines.readLine()) != null; ) {
                assertTrue(line.matches("(\\d\\d|10x10|20x20|50x50) [0-9a-f]+-[0-9a-f]+ \\d+"), line);
                if (line.charAt(2) == ' ') sheets++;
                // This server's ETag ends in the file's size, so the two agree.
                assertEquals(Long.parseLong(line.split(" ")[2]), Long.parseLong(line.split(" ")[1].split("-")[1], 16), line);
            }
        }
        assertEquals(70, sheets);
    }

    @Test void everyZoomReadsTheGroundAcrossSheetsAndReplaysFromDiskAlone() throws Exception {
        Map<Integer, float[]> online = new HashMap<>();
        try (var layer = layer("a", true)) {
            for (int zoom = 9; zoom <= 15; zoom++) {
                int tx = x(zoom), ty = y(zoom);
                float[] values = refined(layer, zoom, tx, ty, 30);
                online.put(zoom, values);
                double[] at = new double[2];
                double off = 0;
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
                    place(zoom, tx, ty, i, j, at);
                    off = Math.max(off, Math.abs(values[j * SIZE + i] - slope(at[0], at[1])));
                }
                assertTrue(off < 0.05, "zoom " + zoom + " is " + off + " m off");
            }
            assertTrue(asked.stream().anyMatch(name -> name.contains("_56.tif")) && asked.stream().anyMatch(name -> name.contains("_57.tif")), "both sheets are read");
            for (String pixel : new String[] {"10x10", "20x20", "50x50"}) assertTrue(asked.stream().anyMatch(name -> name.contains(pixel)), pixel);
            int before = asked.size();
            assertArrayEquals(filled(30), refined(layer, 8, x(8), y(8), 30));
            assertEquals(before, asked.size(), "a coarser tile asks for nothing");
        }
        server.stop(0);
        try (var layer = layer("a", false)) {
            for (int zoom = 9; zoom <= 15; zoom++) assertArrayEquals(online.get(zoom), refined(layer, zoom, x(zoom), y(zoom), 30), "zoom " + zoom);
        }
    }

    @Test void landTheCompositeDrownedComesBackAndTheSeaStays() throws Exception {
        // The town west of the seam, a harbour the model holds the water of, and the open sea past it.
        ground = (east, north) -> east < EAST - 100 ? 6 : east < EAST + 100 ? 0.4 : Double.NaN;
        composite = (z, x, y) -> filled(0);
        try (var layer = layer("a", true)) {
            for (int zoom : new int[] {15, 14, 13}) {
                int tx = x(zoom), ty = y(zoom);
                float[] sea = refined(layer, zoom, tx, ty, 0), deep = refined(layer, zoom, tx, ty, -12);
                double[] at = new double[2];
                int land = 0;
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
                    place(zoom, tx, ty, i, j, at);
                    if (at[0] < EAST - 120) {
                        assertEquals(6, sea[j * SIZE + i], 1e-4);
                        assertEquals(6, deep[j * SIZE + i], 1e-4);
                        land++;
                    } else if (at[0] > EAST - 80) assertEquals(0, sea[j * SIZE + i], 0);
                    if (at[0] > EAST + 120) assertEquals(-12, deep[j * SIZE + i], 0);
                }
                assertTrue(land > 0, "the tile holds some of the town");
            }
        }
    }

    @Test void aGapOnLandHasNoCliffAndTheShoreNoRamp() throws Exception {
        int zoom = 15, tx = x(zoom), ty = y(zoom);
        ground = (east, north) -> east < EAST ? 6 : Double.NaN;
        try (var layer = layer("a", true)) {
            float[] land = refined(layer, zoom, tx, ty, 30);
            double steepest = 0;
            for (int at = 1; at < land.length; at++) if (at % SIZE != 0) steepest = Math.max(steepest, Math.abs(land[at] - land[at - 1]));
            assertTrue(steepest < 4, "a step of " + steepest + " m between two pixels");
            double[] at = new double[2];
            for (int i = 0; i < land.length; i++) {
                place(zoom, tx, ty, i % SIZE, i / SIZE, at);
                if (at[0] > EAST + 2) assertEquals(30, land[i], 0, "past the model's end the composite is untouched");
                if (at[0] < EAST - 45) assertEquals(6, land[i], 1e-3, "well inside, the model stands alone");
            }
            composite = (z, x, y) -> filled(0);
        }
        try (var layer = layer("a", true)) {
            float[] shore = refined(layer, zoom, tx, ty, 30);
            double[] at = new double[2];
            for (int i = 0; i < shore.length; i++) {
                place(zoom, tx, ty, i % SIZE, i / SIZE, at);
                if (at[0] < EAST - 3) assertEquals(6, shore[i], 1e-3, "the composite does not come back along the shore");
            }
        }
    }

    @Test void aServerInTroubleLeavesTheTileUnmadeUntilItAnswers() throws Exception {
        for (int trouble : new int[] {500, 404, 403}) for (int zoom : new int[] {15, 12}) {
            String cache = "status" + trouble + "-" + zoom;
            status = trouble;
            try (var layer = layer(cache, true)) {
                assertUnmade(layer, zoom, "status " + trouble);
                assertNothingKept(temp.resolve(cache));
                status = 206;
                HostBackoff.clear(base);
                assertNotEquals(30, refined(layer, zoom, x(zoom), y(zoom), 30)[0]);
            }
        }
    }

    @Test void damagedFilesAreNeverTerrain() throws Exception {
        breakHeaders = true;
        try (var layer = layer("header", true)) {
            assertUnmade(layer, 15, "damaged header");
            assertNothingKept(temp.resolve("header"));
            breakHeaders = false;
            breakBlocks = true;
            assertUnmade(layer, 15, "damaged blocks");
            breakBlocks = false;
            assertNotEquals(30, refined(layer, 15, x(15), y(15), 30)[0]);
        }
    }

    @Test void anotherEditionIsNotRead() throws Exception {
        edition = "\"two\"";
        try (var layer = layer("a", true)) {
            float[] values = filled(30);
            assertThrows(RangeFiles.EditionChanged.class, () -> {
                // The header's failure is reported by the read that needs it.
                layer.refine(15, x(15), y(15), values);
            });
            assertArrayEquals(filled(30), values);
            assertNothingKept(temp.resolve("a"));
        }
    }

    private void assertUnmade(IslandsDemElevation layer, int zoom, String why) {
        float[] values = filled(30);
        assertThrows(MissingTerrainException.class, () -> layer.refine(zoom, x(zoom), y(zoom), values), why);
        assertArrayEquals(filled(30), values, why);
    }

    private static void assertNothingKept(Path cache) throws IOException {
        if (!Files.exists(cache)) return;
        try (var files = Files.walk(cache)) { assertEquals(List.of(), files.filter(Files::isRegularFile).toList()); }
    }

    private IslandsDemElevation layer(String cache, boolean network) throws IOException {
        Map<String, String> versions = new HashMap<>();
        for (String name : new String[] {"45", "46", "56", "57", "67", "68", "10x10", "20x20", "50x50"}) versions.put(name, "\"one\"");
        var layer = new IslandsDemElevation(base, base, (z, x, y) -> composite.tile(z, x, y), versions, temp.resolve(cache), network, 64, 4, Duration.ofSeconds(20));
        layer.refusedFor(0);
        return layer;
    }

    private static float[] refined(IslandsDemElevation layer, int zoom, int x, int y, float own) {
        float[] values = filled(own);
        layer.refine(zoom, x, y, values, layer.plan(zoom, x, y));
        return values;
    }

    private static float[] filled(float metres) {
        float[] tile = new float[SIZE * SIZE];
        Arrays.fill(tile, metres);
        return tile;
    }

    private static double slope(double east, double north) { return 200 + (east - EAST) * 0.0011 + (north - NORTH) * 0.0007; }

    private int x(int zoom) { return (int) ((longitude + 180) / 360 * (1 << zoom)); }
    private int y(int zoom) { return (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2)) / Math.PI) / 2 * (1 << zoom)); }
    private static void place(int zoom, int x, int y, int i, int j, double[] out) {
        double world = (double) SIZE * (1 << zoom);
        IslandsDemElevation.project(MercatorTileLayer.latitude(world, (double) y * SIZE + j + 0.5), ((double) x * SIZE + i + 0.5) / world * 360 - 180, out);
    }

    // Files -----------------------------------------------------------------------------------------

    /** Part of a file: its header, or one whole block. Blocks start one byte apart, as this many stored ones would not fit in 4 GB. */
    private byte[] part(String name, long from, int length) {
        int pixel, width, height;
        double west, north;
        if (name.contains("2x2m")) {
            int sheet = Integer.parseInt(name.substring(name.length() - 6, name.length() - 4));
            pixel = 2;
            width = height = 25_000;
            west = 2_440_000 + sheet % 11 * 50_000;
            north = 480_000 - sheet / 11 * 50_000;
        } else {
            pixel = Integer.parseInt(name.substring(name.indexOf('_') + 1, name.indexOf('x', name.indexOf('_'))));
            width = 520_000 / pixel;
            height = 370_000 / pixel;
            west = 2_440_000;
            north = 480_000;
        }
        int across = Math.ceilDiv(width, BLOCK);
        if (from == 0) return breakHeaders ? new byte[length] : header(pixel, width, height, west, north, across * Math.ceilDiv(height, BLOCK));
        assertEquals(SLOT, length);
        int block = (int) (from - HEADER);
        byte[] out = block(pixel, west + block % across * BLOCK * (double) pixel, north - block / across * BLOCK * (double) pixel);
        if (breakBlocks) Arrays.fill(out, 4, 40, (byte) 0xFF);
        return out;
    }

    private static byte[] header(int pixel, int width, int height, double west, double north, int blocks) {
        int tables = 8 + 2 + 12 * 12 + 4, scale = tables + 8 * blocks, tie = scale + 24;
        ByteBuffer out = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8).putShort((short) 12);
        int[][] entries = {{256, 3, 1, width}, {257, 3, 1, height}, {258, 3, 1, 32}, {259, 3, 1, 50000}, {317, 3, 1, 2}, {322, 3, 1, BLOCK}, {323, 3, 1, BLOCK},
                {324, 4, blocks, tables}, {325, 4, blocks, tables + 4 * blocks}, {339, 3, 1, 3}, {33550, 12, 3, scale}, {33922, 12, 6, tie}};
        for (int[] entry : entries) out.putShort((short) entry[0]).putShort((short) entry[1]).putInt(entry[2]).putInt(entry[3]);
        out.putInt(0);
        for (int b = 0; b < blocks; b++) out.putInt(tables + 4 * b, HEADER + b).putInt(tables + 4 * blocks + 4 * b, SLOT);
        out.position(scale).putDouble(pixel).putDouble(pixel).putDouble(0);
        out.putDouble(0).putDouble(0).putDouble(0).putDouble(west).putDouble(north).putDouble(0);
        return out.array();
    }

    /** A block with the horizontal predictor in a Zstandard frame that stores its bytes as they are; ZstdTest reads compressed ones. */
    private byte[] block(int pixel, double west, double north) {
        ByteBuffer raw = ByteBuffer.allocate(BLOCK * BLOCK * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int j = 0; j < BLOCK; j++) for (int i = 0, before = 0; i < BLOCK; i++) {
            double metres = ground.applyAsDouble(west + (i + 0.5) * pixel, north - (j + 0.5) * pixel);
            int bits = Float.floatToRawIntBits(Double.isNaN(metres) ? NONE : (float) metres);
            raw.putInt(bits - before);
            before = bits;
        }
        ByteBuffer out = ByteBuffer.allocate(SLOT).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0xFD2FB528).put((byte) 0xA0).putInt(raw.capacity());
        for (int b = 0; b < 8; b++) {
            int header = 128 << 10 << 3 | (b == 7 ? 1 : 0);
            out.put((byte) header).put((byte) (header >> 8)).put((byte) (header >> 16)).put(raw.array(), b * (128 << 10), 128 << 10);
        }
        return out.array();
    }
}
