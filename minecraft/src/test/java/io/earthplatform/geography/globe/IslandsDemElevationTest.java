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
import java.util.concurrent.atomic.AtomicInteger;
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
    private final AtomicInteger requests = new AtomicInteger();
    /** Metres at an east and north, NaN where the model has nothing. */
    private volatile DoubleBinaryOperator ground = IslandsDemElevationTest::slope;
    private volatile GlobalElevation.Tiles composite = (z, x, y) -> filled(30);
    private volatile int status = 206;
    private volatile String edition = "\"one\"";
    private volatile boolean breakHeaders, breakBlocks, login, shifted;
    /** A file uploaded again: part of its name, or null. */
    private volatile String replaced;
    private volatile int longest = Integer.MAX_VALUE;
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
            requests.incrementAndGet();
            long from = Long.parseLong(range.split("-")[0]);
            int length = (int) (Long.parseLong(range.split("-")[1]) - from + 1);
            if (login) {
                byte[] page = "<html>Sign in to this network</html>".getBytes(StandardCharsets.US_ASCII);
                exchange.sendResponseHeaders(200, page.length);
                exchange.getResponseBody().write(page);
                exchange.close();
                return;
            }
            byte[] body = status == 206 ? part(name, from, length) : "no".getBytes(StandardCharsets.US_ASCII);
            if (body.length > longest) body = Arrays.copyOf(body, longest);
            exchange.getResponseHeaders().set("ETag", replaced != null && name.contains(replaced) ? "\"two\"" : edition);
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + (from + body.length - 1) + "/9000000000");
            // A server that sends less than it was asked for does so with a whole answer.
            exchange.sendResponseHeaders(longest < Integer.MAX_VALUE ? 200 : status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    @AfterEach void stop() {
        GlobeForTests.settle();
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
                    if (at[0] > EAST - 80) assertEquals(-12, deep[j * SIZE + i], 0, "a harbour keeps its bed");
                }
                assertTrue(land > 0, "the tile holds some of the town");
            }
            // The coarse tiles whose depths the finer ones take their sea bed from.
            ground = (east, north) -> 0.4;
        }
        try (var layer = layer("bed", true)) {
            for (int zoom : new int[] {9, 10}) assertArrayEquals(filled(-12), refined(layer, zoom, x(zoom), y(zoom), -12), "zoom " + zoom);
        }
    }

    @Test void aPitBelowTheSeaHasNoWallsWhereTheOldHeightCrossesZero() throws Exception {
        ground = (east, north) -> -40;
        float[] old = {5, 0, -1, -39, -40, -45};
        try (var layer = layer("a", true)) {
            for (int zoom : new int[] {15, 12}) {
                float[] values = new float[SIZE * SIZE], expected = new float[SIZE * SIZE];
                for (int at = 0; at < values.length; at++) {
                    values[at] = old[at % SIZE / 4 % old.length];
                    expected[at] = Math.min(-40, values[at]);
                }
                Object plan = layer.plan(zoom, x(zoom), y(zoom));
                assertFalse(layer.replaces(() -> plan), "an older height deeper than the model's stays");
                layer.refine(zoom, x(zoom), y(zoom), values, plan);
                assertArrayEquals(expected, values, 0.01f, "zoom " + zoom);
            }
        }
    }

    /** Where the model ends on land it has no weight, and the sea there must stay exactly 0. */
    @Test void aPitThatEasesOutLeavesTheSeaAsItWas() throws Exception {
        int zoom = 15, tx = x(zoom), ty = y(zoom);
        ground = (east, north) -> east - EAST < north - NORTH ? -40 : Double.NaN;
        try (var layer = layer("a", true)) {
            float[] values = refined(layer, zoom, tx, ty, 0);
            int sea = 0, pit = 0;
            for (float value : values) {
                assertTrue(value == 0 || value < -0.01, "a height of " + value);
                if (value == 0) sea++;
                if (value < -39.9) pit++;
            }
            assertTrue(sea > 0 && pit > 0);
        }
    }

    @Test void aHarbourKeepsItsDepthBesideAQuay() throws Exception {
        int zoom = 15, tx = x(zoom), ty = y(zoom);
        for (double water : new double[] {-1.9, 0.4}) try (var layer = layer("a" + water, true)) {
            ground = (east, north) -> east < EAST ? 3 : water;
            double[] at = new double[2];
            for (float old : new float[] {-12, 0}) {
                float[] values = refined(layer, zoom, tx, ty, old);
                for (int i = 0; i < values.length; i++) {
                    place(zoom, tx, ty, i % SIZE, i / SIZE, at);
                    if (at[0] < EAST - 3) assertEquals(3, values[i], 1e-3);
                    if (at[0] > EAST + 3) assertEquals(old, values[i], 0, "water at " + water);
                }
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

    /** The right version, but its header puts it elsewhere: kept, it would make the place wait for ever. */
    @Test void aHeaderOffItsGridIsNotKeptAndIsAskedForAgain() throws Exception {
        for (int zoom : new int[] {15, 12}) {
            String cache = "grid" + zoom;
            shifted = true;
            try (var layer = layer(cache, true)) {
                assertUnmade(layer, zoom, "off its grid");
                assertNothingKept(temp.resolve(cache));
                shifted = false;
                assertNotEquals(30, refined(layer, zoom, x(zoom), y(zoom), 30)[0]);
            }
            // Kept by an earlier run.
            List<Path> headers;
            try (var files = Files.walk(temp.resolve(cache))) { headers = files.filter(file -> file.toString().endsWith(".header")).toList(); }
            assertFalse(headers.isEmpty());
            for (Path file : headers) DiskCache.save(file, header(2, 25_000, 25_000, 0, 0, 49 * 49));
            try (var layer = layer(cache, true)) {
                assertNotEquals(30, refined(layer, zoom, x(zoom), y(zoom), 30)[0]);
            }
            try (var layer = layer(cache, false)) {
                assertNotEquals(30, refined(layer, zoom, x(zoom), y(zoom), 30)[0], "the healthy header is on the disk again");
            }
        }
    }

    @Test void anotherEditionIsNotRead() throws Exception {
        edition = "\"two\"";
        try (var layer = layer("a", true)) {
            assertUnmade(layer, 15, "another edition");
            assertNothingKept(temp.resolve("a"));
        }
    }

    @Test void aLoginPageMakesTheTileWaitAndNothingElseIsLost() throws Exception {
        serveTiles(Set.of(), (z, x, y) -> filled(30));
        int tx = x(15), ty = y(15);
        login = true;
        try (var layer = layer("a", true); var tiles = tiles(layer)) {
            assertThrows(MissingTerrainException.class, () -> tiles.tile(15, tx, ty));
            assertNothingKept(temp.resolve("a"));
            assertNothingKept(temp.resolve("processed"));
            login = false;
            double[] at = new double[2];
            place(15, tx, ty, 100, 100, at);
            assertEquals(slope(at[0], at[1]), tiles.tile(15, tx, ty)[100 * SIZE + 100], 0.05);
        }
    }

    @Test void oneSheetUploadedAgainStopsNoOther() throws Exception {
        serveTiles(Set.of(), (z, x, y) -> filled(30));
        replaced = "_57.tif";
        int ty = y(15), across = x(15), west = across - 3;
        try (var layer = layer("a", true); var tiles = tiles(layer)) {
            assertThrows(MissingTerrainException.class, () -> tiles.tile(15, across, ty));
            double[] at = new double[2];
            place(15, west, ty, 100, 100, at);
            assertTrue(at[0] < EAST);
            assertEquals(slope(at[0], at[1]), tiles.tile(15, west, ty)[100 * SIZE + 100], 0.05, "the sheet beside it still reads");
            assertThrows(MissingTerrainException.class, () -> tiles.tile(15, across, ty));
            replaced = null;
            assertNotEquals(30, tiles.tile(15, across, ty)[100 * SIZE + 100]);
        }
    }

    @Test void aRefusedFileIsLeftAloneForAWhile() throws Exception {
        for (Runnable trouble : new Runnable[] {() -> login = true, () -> status = 404, () -> status = 500, () -> breakBlocks = true, () -> shifted = true}) {
            login = breakBlocks = shifted = false;
            status = 206;
            trouble.run();
            HostBackoff.clear(base);
            asked.clear();
            try (var layer = layer("pause" + trouble.hashCode(), true)) {
                layer.refusedFor(Duration.ofMinutes(1).toNanos());
                assertUnmade(layer, 12, "trouble");
                int once = requests.get();
                for (int again = 0; again < 4; again++) assertUnmade(layer, 12, "trouble a moment ago");
                assertEquals(once, requests.get());
            }
        }
    }

    @Test void aServerThatSendsTooLittleIsNotAskedAgainAndAgain() throws Exception {
        longest = 100;
        try (var layer = layer("a", true)) {
            assertUnmade(layer, 12, "a cut header");
            assertTrue(requests.get() <= 2, requests + " requests");
        }
    }

    @Test void impossibleHeightsAreNotKept() throws Exception {
        for (double wrong : new double[] {9999, Double.POSITIVE_INFINITY}) {
            ground = (east, north) -> wrong;
            try (var layer = layer("wrong" + wrong, true)) {
                assertUnmade(layer, 12, "all " + wrong);
                ground = IslandsDemElevationTest::slope;
                assertNotEquals(30, refined(layer, 12, x(12), y(12), 30)[0]);
            }
        }
    }

    /** Inland the model decides every pixel, so what the layers before it would have downloaded stays where it is. */
    @Test void insideTheModelNoEarlierLayerIsAsked() throws Exception {
        serveTiles(Set.of(), (z, x, y) -> filled(30));
        AtomicInteger ahead = new AtomicInteger(), laid = new AtomicInteger();
        ElevationLayer before = new ElevationLayer() {
            @Override public String id() { return "before"; }
            @Override public boolean usesPlan() { return false; }
            @Override public void prefetch(int zoom, int x, int y) { ahead.incrementAndGet(); }
            @Override public void refine(int zoom, int x, int y, float[] values) { laid.incrementAndGet(); Arrays.fill(values, 44); }
        };
        try (var layer = layer("a", true); var alone = tiles(layer); var both = tiles(before, layer)) {
            for (int zoom = 9; zoom <= 15; zoom++) assertArrayEquals(alone.tile(zoom, x(zoom), y(zoom)), both.tile(zoom, x(zoom), y(zoom)), "zoom " + zoom);
            assertEquals(0, laid.get());
            assertEquals(0, ahead.get());
        }
        // At the sea it does not.
        ground = (east, north) -> east < EAST ? 6 : Double.NaN;
        try (var layer = layer("b", true); var both = tiles(before, layer)) {
            assertEquals(44, both.tile(15, x(15), y(15) + 1)[SIZE - 1], 0);
            assertEquals(1, laid.get());
            for (int i = 0; i < 100 && ahead.get() == 0; i++) Thread.sleep(20);
            assertEquals(1, ahead.get());
        }
    }

    @Test void coarsePixelsAskNothingOfTheComposite() throws Exception {
        ground = (east, north) -> east < EAST ? 6 : Double.NaN;
        AtomicInteger looked = new AtomicInteger();
        composite = (z, x, y) -> { looked.incrementAndGet(); return filled(30); };
        try (var layer = layer("a", true)) {
            for (int zoom : new int[] {9, 10}) refined(layer, zoom, x(zoom), y(zoom), 30);
            assertEquals(0, looked.get());
            refined(layer, 12, x(12), y(12), 30);
            assertTrue(looked.get() > 0 && looked.get() <= 4, looked + " tiles looked up");
        }
    }

    /** The sea is looked for in the composite; one of its tiles mended without a neighbour can show land where there is sea. */
    @Test void aCompositeTileWithoutItsNeighbourIsWaitedForAndHeals() throws Exception {
        Set<String> missing = ConcurrentHashMap.newKeySet();
        serveTiles(missing, (z, x, y) -> filled(30));
        TerrariumTileSource[] made = new TerrariumTileSource[1];
        composite = (z, x, y) -> made[0].mended(z, x, y);
        try (var layer = layer("a", true); var tiles = tiles(layer)) {
            made[0] = tiles;
            // A tile whose seam is mended with a neighbour's pixels.
            int rx = 899, ry = y(11);
            for (boolean lacks = false; !lacks; ) {
                missing.clear();
                if (++rx > 935) { rx = 900; ry--; }
                TileSeams.seamNeighbours(11, rx, ry, (z, x, y) -> missing.add(z + "/" + x + "/" + y));
                if (missing.isEmpty()) continue;
                try { tiles.mended(11, rx, ry); } catch (MissingTerrainException one) { lacks = true; }
            }
            int tx = rx * 2, ty = ry * 2;
            double[] shore = new double[2];
            place(12, tx, ty, 128, 128, shore);
            ground = (east, north) -> east < shore[0] ? 6 : Double.NaN;
            assertThrows(MissingTerrainException.class, () -> tiles.tile(12, tx, ty));
            assertNothingKept(temp.resolve("processed"));
            missing.clear();
            assertEquals(6, tiles.tile(12, tx, ty)[128 * SIZE + 60], 1e-3);
            assertTrue(Files.isRegularFile(temp.resolve("processed").resolve("12/" + tx + "/" + ty + ".ptile")), "a whole tile is kept again");
        }
    }

    private void serveTiles(Set<String> missing, GlobalElevation.Tiles heights) {
        server.createContext("/tiles/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(7).replace(".png", "");
            String[] at = name.split("/");
            byte[] png = TerrariumTileSource.encode(heights.tile(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2])));
            boolean lacking = missing.contains(name);
            exchange.sendResponseHeaders(lacking ? 404 : 200, lacking ? -1 : png.length);
            if (!lacking) exchange.getResponseBody().write(png);
            exchange.close();
        });
    }

    private TerrariumTileSource tiles(ElevationLayer... layers) throws IOException {
        return new TerrariumTileSource(base.resolve("tiles/"), temp.resolve("tiles"), true, 16, 4, Duration.ofSeconds(20), List.of(layers), true)
                .withProcessedCache(temp.resolve("processed"), String.join("+", Arrays.stream(layers).map(ElevationLayer::id).toList()));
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
        if (from == 0) return breakHeaders ? new byte[length] : header(pixel, width, height, shifted ? west + 100 : west, north, across * Math.ceilDiv(height, BLOCK));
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
