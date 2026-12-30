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
public class MapterhornElevationTest {
    private static final int SIZE = 256, SOURCE = 512;
    /** The zoom-14 tile of the Bastei in Saxon Switzerland. */
    private static final int X = 8837, Y = 5486;
    /** Land cover without water. */
    private static final MapterhornElevation.Cover GROUND = (latitude, longitude, overview) -> WorldCoverSource.GRASSLAND;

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
        GlobeForTests.settle();
        HostBackoff.clear(base);
        server.stop(0);
        threads.shutdownNow();
    }

    private MapterhornElevation layer(boolean network) throws IOException { return layer(network, Duration.ofSeconds(5)); }

    private MapterhornElevation layer(boolean network, Duration timeout) throws IOException {
        return new MapterhornElevation(base, GROUND, cache, network, 8, 2, timeout);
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
            int[] coarse = tileOf(50.9620, 14.0730, 10);
            assertFalse(layer.covers(10, coarse[0], coarse[1]), "coarse tiles stay today's");
            float[] far = today();
            layer.refine(10, coarse[0], coarse[1], far);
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
                assertNull(MapterhornElevation.share(TileCoverage.load("mapterhorn-v1.txt"), 15, 2 * X + across, 2 * Y + down), "well inside the list");
                float[] tile = today();
                layer.refine(15, 2 * X + across, 2 * Y + down, tile);
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++)
                    assertEquals(source[(down * SIZE + j) * SOURCE + across * SIZE + i], tile[j * SIZE + i], 1e-4f, across + "," + down + " " + i + "," + j);
            }
        }
        assertEquals(List.of("/14/" + X + "/" + Y + ".webp"), List.copyOf(asked), "one download for four tiles");
        assertEquals(List.of("earth-platform/mapterhorn-v1"), List.copyOf(agents), "nothing about the player is sent");
        assertEquals(List.of("14/" + X + "/" + Y + ".webp"), saved());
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

    /** A tile's bytes as Mapterhorn makes them, but uncompressed: a lossless WebP of 512 pixels, each the literal of its codes. */
    public static byte[] webp(Height height) {
        // One group of codes: green, red and blue of eight bits each, alpha of one symbol, and one distance symbol.
        var bits = new Object() {
            final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int held, count;
            void put(int value, int size) {
                for (int i = 0; i < size; i++) {
                    held |= (value >> i & 1) << count;
                    if (++count == 8) { out.write(held); held = count = 0; }
                }
            }
            /** 256 symbols of eight bits, the rest of the alphabet unused. */
            void bytes(int alphabet) {
                put(0, 1);
                // Lengths of code lengths, in the order 17 18 0 1 2 3 4 5 16 6 7 8: 0 and 8 take one bit each.
                put(12 - 4, 4);
                for (int symbol : new int[] {17, 18, 0, 1, 2, 3, 4, 5, 16, 6, 7, 8}) put(symbol == 0 || symbol == 8 ? 1 : 0, 3);
                put(0, 1);
                for (int symbol = 0; symbol < alphabet; symbol++) put(symbol < 256 ? 1 : 0, 1);
            }
            void one(int symbol) { put(1, 1); put(0, 1); put(1, 1); put(symbol, 8); }
        };
        bits.put(0x2F, 8);
        bits.put(SOURCE - 1, 14);
        bits.put(SOURCE - 1, 14);
        bits.put(0, 1 + 3 + 1 + 1 + 1);
        bits.bytes(256 + 24);
        bits.bytes(256);
        bits.bytes(256);
        bits.one(255);
        bits.one(0);
        for (int j = 0; j < SOURCE; j++) for (int i = 0; i < SOURCE; i++) {
            int value = (int) Math.round((height.at(i, j) + 32768) * 256);
            for (int channel : new int[] {value >> 8 & 255, value >> 16, value & 255}) bits.put(Integer.reverse(channel) >>> 24, 8);
        }
        bits.put(0, 7);
        byte[] image = bits.out.toByteArray();
        int padded = image.length + (image.length & 1);
        var file = java.nio.ByteBuffer.allocate(20 + padded).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        file.put("RIFF".getBytes()).putInt(12 + padded).put("WEBPVP8L".getBytes()).putInt(image.length).put(image);
        return file.array();
    }

    public interface Height { double at(int i, int j); }

    private static float[] tileOf(float metres) {
        float[] tile = new float[SIZE * SIZE];
        Arrays.fill(tile, metres);
        return tile;
    }

    /** The made tile: 300 m, but a block of zeros, a single zero, and two heights no ground has. */
    @Test void aHoleHighInlandIsTodaysAndLoneFaultsAreMended() throws Exception {
        byte[] made = LosslessWebpTest.fixture("ground-300");
        float[] source = MapterhornElevation.decode(made);
        assertEquals(300, source[20 * SOURCE + 400], "9500 m is a fault");
        assertEquals(300, source[21 * SOURCE + 430], "and so is -900 m");
        tiles.put("/14/" + X + "/" + Y + ".webp", made);
        try (var layer = layer(true)) {
            // High land stays in the hole, sea and sea bed stay sea, low land goes down to the sea.
            for (float[] today : new float[][] {{200, 200}, {900, 900}, {0, 0}, {-40, -40}, {8, 0}}) {
                float[] tile = tileOf(today[0]);
                layer.refine(15, 2 * X, 2 * Y, tile);
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
                    boolean hole = j >= 100 && j < 160 && i >= 40 && i < 120;
                    float got = tile[j * SIZE + i];
                    // Sea is exactly 0 and stays so to the bit; ground lowered to 0 must not read as sea.
                    if (hole && today[0] <= 0) assertEquals(Float.floatToRawIntBits(today[0]), Float.floatToRawIntBits(got), today[0] + " at " + i + "," + j);
                    else {
                        assertEquals(hole ? today[1] : 300, got, 1e-6, today[0] + " at " + i + "," + j);
                        assertNotEquals(0f, got, "ground at " + i + "," + j);
                    }
                }
            }
            // Between low and high the land gives way without a step of the rule's own.
            float[] slope = new float[SIZE * SIZE];
            for (int at = 0; at < slope.length; at++) slope[at] = at % SIZE;
            layer.refine(15, 2 * X, 2 * Y, slope);
            for (int i = 41; i < 120; i++) assertTrue(slope[130 * SIZE + i] - slope[130 * SIZE + i - 1] < 3, "at " + i);
            float[] lone = tileOf(900);
            layer.refine(15, 2 * X + 1, 2 * Y + 1, lone);
            assertEquals(900, lone[44 * SIZE + 44], 1e-6, "a lone 0 on high ground");
        }
    }

    /** The generator's view: where both have sea, its depth and its share of sea are the same with the layer as without. */
    @Test void theSeaKeepsItsDepthAndItsShare() throws Exception {
        // Survey heights, the sea to the west of column 128: open sea with a little noise, a fjord's wall, a harbour's quay.
        Map<String, Height> coasts = Map.of(
                "open sea", (i, j) -> i % 7 == 0 ? .25 : i % 11 == 0 ? -.5 : 0,
                "open sea read as the water in New Zealand", (i, j) -> -1 + (i % 3) * .125,
                "open sea read as the water in Spain", (i, j) -> .625 + (j % 5) * .125,
                "open sea read as the water by Cadiz", (i, j) -> 1.5,
                "fjord", (i, j) -> Math.max(0, i - 127) * 3,
                "harbour", (i, j) -> i < 128 ? (i + j) % 5 == 0 ? .125 : 0 : 3);
        for (var coast : coasts.entrySet()) {
            Height survey = coast.getValue();
            boolean open = coast.getKey().startsWith("open sea");
            tiles.put("/14/" + X + "/" + Y + ".webp", webp(survey));
            try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 2, Duration.ofSeconds(5))) {
                float[] today = new float[SIZE * SIZE], deep = tileOf(-14.5f);
                for (int at = 0; at < today.length; at++) today[at] = open || at % SIZE < 128 ? 0 : 12;
                float[] laid = today.clone();
                layer.refine(15, 2 * X, 2 * Y, laid);
                var grid = MercatorGrid.UNIT;
                var without = new GlobalElevation(grid, (zoom, x, y) -> zoom == 15 ? today : deep, 15);
                var with = new GlobalElevation(grid, (zoom, x, y) -> zoom == 15 ? laid : deep, 15);
                double[] a = new double[3], b = new double[3];
                double pixel = grid.blocksPerPixel(15), west = -grid.worldWidthBlocks() / 2;
                for (int j = 4; j < 252; j += 3) for (int i = 4; i < 126; i++) {
                    double x = west + (2.0 * X * SIZE + i + .5) * pixel, z = west + (2.0 * Y * SIZE + j + .5) * pixel;
                    String at = coast.getKey() + " at " + i + "," + j;
                    assertEquals(without.sample(x, z, a), with.sample(x, z, b), at);
                    assertEquals(-14.5, with.metres(x, z), 1e-4, at);
                    assertArrayEquals(a, b, at);
                    assertEquals(1, b[2], 1e-9, at);
                }
                if (!open) {
                    with.sample(west + (2.0 * X * SIZE + 180.5) * pixel, west + (2.0 * Y * SIZE + 100.5) * pixel, b);
                    assertEquals(0, b[2], 1e-9, coast.getKey() + ": land is no sea");
                }
            }
        }
    }

    /** A lone 0 in ground a little below the sea is mended, then judged like the ground beside it. */
    @Test void aMendedZeroIsNoPillarOnTheSeaBed() throws Exception {
        for (double ground : new double[] {-.6, -1, -1.4, -3}) {
            tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> i == 13 && j == 248 ? 0 : ground));
            try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 2, Duration.ofSeconds(5))) {
                for (float today : new float[] {-9.73f, -2, 0, 5}) {
                    float[] tile = tileOf(today);
                    layer.refine(15, 2 * X, 2 * Y, tile);
                    assertEquals(tile[248 * SIZE + 14], tile[248 * SIZE + 13], "ground " + ground + ", today " + today);
                }
            }
        }
        // Over an old pit of the composite's, with ground at -2 m near by, both are ground.
        tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> i == 13 && j == 248 ? 0 : i < 30 ? -1 : -2));
        try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 2, Duration.ofSeconds(5))) {
            float[] tile = tileOf(-130);
            layer.refine(15, 2 * X, 2 * Y, tile);
            assertEquals(-1, tile[248 * SIZE + 13], 0);
            assertEquals(-1, tile[248 * SIZE + 14], 0);
        }
    }

    /** Zoom 11 takes one file, but the four of zoom 12 where whole metres could hide on which side of the limit a height is. */
    @Test void zoomElevenReadsFinerTilesOnlyWhereItsRoundingDecides() throws Exception {
        int x = 1074, y = 652;
        TileCoverage areas = TileCoverage.load("mapterhorn-v1.txt");
        for (int q = 0; q < 4; q++) assertTrue(areas.covers(12, 2 * x + (q & 1), 2 * y + (q >> 1)));
        for (int q = 0; q < 4; q++) tiles.put("/12/" + (2 * x + (q & 1)) + "/" + (2 * y + (q >> 1)) + ".webp", webp((i, j) -> 1.5));
        otherwise = 404;
        // Inland, open sea and a clear shore are sure; heights that whole metres round to 1 or 2 are not.
        for (double[] land : new double[][] {{300, 299, 0}, {0, 0, 0}, {3, 3, 0}, {300, 2, 1}, {0, -1, 1}, {0, 1, 1}, {0, -2, 1}, {300, 5, 1}, {300, 6, 0}}) {
            asked.clear();
            tiles.put("/11/" + x + "/" + y + ".webp", webp((i, j) -> i >= 200 && i < 220 && j >= 200 && j < 220 ? land[1] : land[0]));
            try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 4, Duration.ofSeconds(5))) {
                float[] tile = tileOf(0);
                layer.refine(11, x, y, tile);
                List<String> own = asked.stream().filter(path -> path.startsWith("/12/") || path.equals("/11/" + x + "/" + y + ".webp")).toList();
                assertEquals(land[2] == 1 ? 2 : 1, own.size(), land[0] + " and " + land[1] + ": " + own);
                assertEquals(land[2] == 1 || land[0] == 0 ? 0 : land[0], tile[0], 0);
            }
        }
        // A quarter the server lacks leaves today's ground, as at the edge of the list.
        tiles.put("/11/" + x + "/" + y + ".webp", webp((i, j) -> 2));
        tiles.remove("/12/" + (2 * x + 1) + "/" + 2 * y + ".webp");
        try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 4, Duration.ofSeconds(5))) {
            float[] tile = tileOf(40);
            layer.refine(11, x, y, tile);
            assertEquals(40, tile[SIZE - 1], 0);
            assertEquals(1.5, tile[0], 0);
        }
        otherwise = 500;
        try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 4, Duration.ofSeconds(5))) {
            assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> layer.refine(11, x, y, tileOf(40)));
        }
    }

    /** What lies beside a tile is read only where a height near 0 reaches past its edge, and there only the part it needs. */
    @Test void onlyTheNeighboursAShoreReachesAreAskedFor() throws Exception {
        otherwise = 404;
        record Case(int i, int j, String wanted) {}
        for (Case c : List.of(new Case(100, 100, ""), new Case(3, 100, "-1,0"), new Case(100, 4, "0,-1"), new Case(3, 4, "-1,-1 -1,0 0,-1"))) {
            asked.clear();
            tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> i == c.i && j == c.j ? .25 : 40));
            try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 2, Duration.ofSeconds(5))) { layer.plan(15, 2 * X, 2 * Y); }
            String beside = asked.stream().map(path -> path.split("[/.]")).map(at -> Integer.parseInt(at[2]) - X + "," + (Integer.parseInt(at[3]) - Y))
                    .filter(at -> !at.equals("0,0")).sorted().collect(java.util.stream.Collectors.joining(" "));
            assertEquals(c.wanted, beside, c.toString());
        }
        // At zoom 11 the neighbour's finer tiles too: only the quarter the shore reaches, not all four.
        int x = 1074, y = 652;
        asked.clear();
        for (int dx = -1; dx <= 0; dx++) {
            int side = dx;
            tiles.put("/11/" + (x + dx) + "/" + y + ".webp", webp((i, j) -> side < 0 ? 1 : i < 4 && j > 300 && j < 340 ? 0 : 40));
        }
        try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 2, Duration.ofSeconds(5))) { layer.plan(11, x, y); }
        assertEquals(List.of("/12/" + (2 * x - 1) + "/" + (2 * y + 1) + ".webp"), asked.stream().filter(path -> path.startsWith("/12/")).toList());
    }

    /** Where the composite has the sea or its bed, land cover parts a harbour's water from low ground on both sides of 1.5 m and of -1.5 m. */
    @Test void aHarboursWaterStaysSeaAndItsQuaysAreGround() throws Exception {
        // Survey height; then what it becomes over today's sea and over a bed at -8 m, on water and on ground.
        double[][] cases = {
            {-10.25, -10.25, -10.25, -10.25, -10.25}, {-9.75, 0, -9.75, -9.75, -9.75}, {-1.625, 0, -1.625, -1.625, -1.625}, {0, 0, -8, 0, -8}, {.25, 0, -8, 0, .25}, {-.25, 0, -8, 0, -.25}, {-1.375, 0, -8, 0, -1.375}, {-1.5, 0, -1.5, -1.5, -1.5},
            {1, 0, -8, 0, 1}, {1.375, 0, -8, 0, 1.375}, {1.5, 0, -8, 0, 1.5}, {1.625, 0, -8, 1.625, 1.625},
            {3, 0, -8, 3, 3}, {5, 0, -8, 5, 5}, {5.125, 5.125, 5.125, 5.125, 5.125},
        };
        for (double[] c : cases) {
            tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> c[0]));
            boolean[] wet = new boolean[1];
            try (var layer = new MapterhornElevation(base, (latitude, longitude, overview) -> wet[0] ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, null, true, 8, 2, Duration.ofSeconds(5))) {
                Object plan = layer.plan(15, 2 * X, 2 * Y);
                assertEquals(c[0] < -10 || c[0] > 5, layer.replaces(() -> plan), "whole at " + c[0]);
                for (int column = 1; column <= 4; column++) {
                    wet[0] = column <= 2;
                    float today = column % 2 == 1 ? 0 : -8;
                    String what = c[0] + " m over " + today + ", water " + wet[0];
                    float[] tile = tileOf(today);
                    layer.refine(15, 2 * X, 2 * Y, tile, plan);
                    float got = tile[128 * SIZE + 128];
                    if (c[column] == today) assertEquals(Float.floatToRawIntBits(today), Float.floatToRawIntBits(got), what);
                    else assertEquals(c[column], got, 1e-3, what);
                    // The composite's own land is the survey's, whatever the land cover says.
                    float[] land = tileOf(12);
                    layer.refine(15, 2 * X, 2 * Y, land, plan);
                    if (Math.abs(c[0]) > 1.5) assertEquals(c[0], land[128 * SIZE + 128], 0, what);
                }
            }
        }
    }

    /** Survey and land cover by source pixels east and south of the corner of source tile X, Y; the composite has open sea or a bed. */
    private float[][] coast(Height survey, java.util.function.BiFunction<Integer, Integer, Integer> cover, int zoom, float today, int tx, int ty, int across, int down) throws Exception {
        int coarser = 15 - zoom, x = X >> coarser, y = Y >> coarser, each = 1 << coarser;
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            int ox = ((x + dx) << coarser) - X, oy = ((y + dy) << coarser) - Y;
            tiles.put("/" + (zoom - 1) + "/" + (x + dx) + "/" + (y + dy) + ".webp", webp((i, j) -> {
                double sum = 0;
                for (int v = 0; v < each; v++) for (int u = 0; u < each; u++) sum += survey.at(ox * SOURCE + i * each + u, oy * SOURCE + j * each + v);
                return Math.round(sum / each / each * 8) / 8.0;
            }));
        }
        double pixels = SOURCE * (double) (1 << 14);
        MapterhornElevation.Cover land = (latitude, longitude, overview) -> {
            double r = Math.toRadians(latitude), px = (longitude + 180) / 360 * pixels, py = (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * pixels;
            return cover.apply((int) Math.floor(px - (double) X * SOURCE), (int) Math.floor(py - (double) Y * SOURCE));
        };
        float[][] out = new float[across * down][];
        try (var layer = new MapterhornElevation(base, land, null, true, 32, 4, Duration.ofSeconds(5))) {
            for (int k = 0; k < out.length; k++) layer.refine(zoom, (2 * X >> coarser) + tx + k % across, (2 * Y >> coarser) + ty + k / across, out[k] = tileOf(today));
        }
        return out;
    }

    /**
     * Two decks side by side, 9 and 7 pixels wide with 5 of water between, cross the corner of four tiles on a slant, over open
     * sea and over a bed: no dam stays, at any zoom, whether the land cover calls them built-up or water.
     */
    @Test void aBridgeOverTheSeaLeavesTheSea() throws Exception {
        Height bridge = (i, j) -> { double off = (i - 256) * .6 - (j - 256) * .8; return Math.abs(off) < 4.5 || Math.abs(off - 13) < 3.5 ? 40 : .25; };
        for (int code : new int[] {WorldCoverSource.BUILT_UP, WorldCoverSource.WATER}) for (float today : new float[] {0, -20, .05f}) for (int zoom = 15; zoom >= 13; zoom--) {
            // Built-up reaches a little past the decks, as the land cover's wider pixels do, and here and there one of them is bare ground.
            float[][] made = coast(bridge, (i, j) -> { double off = (i - 256) * .6 - (j - 256) * .8; return off <= -9 || off >= 20 ? WorldCoverSource.WATER : bridge.at(i, j) > 1 && i / 4 % 9 == 0 && j / 4 % 3 == 0 ? WorldCoverSource.BARE : code; }, zoom, today, 0, 0, 2, 2);
            for (float[] tile : made) for (int at = 0; at < tile.length; at++)
                assertEquals(today, tile[at], today > 0 ? 5 : 0, "cover " + code + ", today " + today + ", zoom " + zoom + " at " + at % SIZE + "," + at / SIZE);
        }
    }

    /** As by Cadiz: a deck with a hill of 55 pixels in the survey where its pylons are, over water read at 2 m. The land cover has the deck and the pylons' feet as built-up. */
    @Test void aBridgesPylonsAreNoIsland() throws Exception {
        float[] tile = coast((i, j) -> Math.hypot(i - 250, j - 128) < 27 ? 50 : Math.abs(j - 128) < 5 ? 30 : 2, (i, j) -> Math.abs(j - 128) < 5 || Math.hypot(i - 250, j - 128) < 14 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, 15, 0, 0, 0, 1, 1)[0];
        for (float metres : tile) assertEquals(0, metres, 0);
    }

    /** What is no bridge stays: a low pier, a high skerry of rock, a wide quay, and a hill of the town with water on one side only. */
    @Test void piersSkerriesQuaysAndHillsStay() throws Exception {
        record Case(String what, Height survey, int code) {}
        Height round = (i, j) -> Math.max(0, 30 - 3 * Math.hypot(i - 128, j - 128));
        for (Case c : List.of(new Case("pier", (i, j) -> Math.abs(i - 128) < 5 ? 6 : .25, WorldCoverSource.BUILT_UP), new Case("skerry", round, WorldCoverSource.BARE),
                new Case("quay", (i, j) -> Math.abs(i - 128) < 24 ? 12 : .25, WorldCoverSource.BUILT_UP), new Case("hill", (i, j) -> j < 120 ? .25 : 20, WorldCoverSource.BUILT_UP),
                new Case("inland hill", (i, j) -> 6 + round.at(i, j), WorldCoverSource.BUILT_UP))) {
            for (float today : new float[] {0, -4}) {
                float[] tile = coast(c.survey, (i, j) -> c.survey.at(i, j) > 1.5 ? c.code : WorldCoverSource.WATER, 15, today, 0, 0, 1, 1)[0];
                assertEquals(c.survey.at(128, 128), tile[128 * SIZE + 128], .07, c.what + " over " + today);
            }
        }
        // A town's bank above a marsh has dry ground, not water, on both sides.
        float[] bank = coast((i, j) -> Math.abs(i - 128) < 5 ? 9 : 1, (i, j) -> Math.abs(i - 128) < 5 ? WorldCoverSource.BUILT_UP : WorldCoverSource.CROPLAND, 15, -2, 0, 0, 1, 1)[0];
        assertEquals(9, bank[128 * SIZE + 128], 0);
        assertEquals(1, bank[128 * SIZE + 100], 0);
    }

    /**
     * What stands in the sea and is no bridge stays, though the land cover is too coarse for it or has it as built-up: a stack and an
     * islet it has as water, a dam and a breakwater. A deck as high and as wide as the dam goes: it falls straight to the water.
     */
    @Test void stacksDamsAndBreakwatersStayAndDecksOfTheirHeightGo() throws Exception {
        java.util.function.BiFunction<Integer, Integer, Integer> sea = (i, j) -> WorldCoverSource.WATER, builtUp = (i, j) -> Math.abs(i - 128) < 12 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        record Case(String what, Height survey, java.util.function.BiFunction<Integer, Integer, Integer> cover, boolean stays) {}
        for (Case c : List.of(
                new Case("stack", (i, j) -> Math.max(.25, 47 - 4 * Math.hypot(i - 128, j - 128)), sea, true),
                new Case("flat islet", (i, j) -> Math.hypot(i - 128, j - 128) < 13 ? 30 : .25, sea, true),
                new Case("long rock", (i, j) -> Math.abs(i - 128) < 6 && Math.abs(j - 128) < 60 ? 25 + 6 * Math.sin(j) : .25, sea, true),
                new Case("dam", (i, j) -> Math.clamp(14 - 1.25 * (Math.abs(i - 128) - 3), .25, 12), builtUp, true),
                new Case("breakwater", (i, j) -> Math.max(.25, 9.5 - 1.5 * Math.abs(i - 128)), builtUp, true),
                new Case("low deck", (i, j) -> Math.abs(i - 128) < 5 ? 8 : .25, builtUp, false),
                new Case("low deck with nothing built near", (i, j) -> Math.abs(i - 128) < 5 ? 8 : .25, sea, true),
                // As over the river in Sevilla: a smooth hump, which the land cover has as mostly water.
                new Case("river bridge", (i, j) -> Math.clamp(14 - 1.25 * (Math.abs(i - 128) - 3), .25, 12), (i, j) -> Math.abs(i - 128) < 3 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, false),
                // As at Cadaques: the land cover's shore is some pixels off, so a rock with a slope is water in it, with a house near by.
                new Case("cliff", (i, j) -> Math.clamp(14 - 1.25 * (Math.abs(i - 128) - 3), .25, 12), (i, j) -> Math.abs(i - 128) < 3 && Math.abs(j - 128) == 4 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, true),
                new Case("dam with no land cover round it", (i, j) -> Math.clamp(14 - 1.25 * (Math.abs(i - 128) - 3), .25, 12), (i, j) -> Math.abs(i - 128) < 3 ? WorldCoverSource.BUILT_UP : WorldCoverSource.NO_DATA, true),
                // As at Cadiz: one row of a sea wall is flat like a low deck.
                new Case("sea wall", (i, j) -> j == 128 ? Math.abs(i - 128) < 5 ? 8 : .25 : Math.max(.25, 8.9 - 1.1 * Math.abs(i - 128)), builtUp, true),
                new Case("deck", (i, j) -> Math.abs(i - 128) < 8 ? 12 : .25, builtUp, false),
                new Case("deck on water cover", (i, j) -> Math.abs(i - 128) < 8 ? 12 : .25, sea, false))) {
            for (float today : new float[] {0, -4, .05f}) {
                float[] tile = coast(c.survey, c.cover, 15, today, 0, 0, 1, 1)[0];
                for (int j : new int[] {120, 128, 136}) assertEquals(c.stays ? c.survey.at(128, j) : today, tile[j * SIZE + 128], .07, c.what + " over " + today);
                assertEquals(today, tile[128 * SIZE + 30], 0, c.what + ", the sea beside it over " + today);
            }
        }
    }

    /** As in the Little Belt: the composite has the sound as ground at 13 m. The survey has the water there, so a deck over it goes down to the lower of its two waters. */
    @Test void aDeckOverASoundTheCompositeHasAsGroundGoesDownToTheWater() throws Exception {
        Height deck = (i, j) -> Math.abs(i - 128) < 7 ? 40 : i < 128 ? 2 : 1.75;
        java.util.function.BiFunction<Integer, Integer, Integer> cover = (i, j) -> Math.abs(i - 128) < 8 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        float[] tile = coast(deck, cover, 15, 13, 0, 0, 1, 1)[0];
        for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) assertEquals(i <= 121 ? 2 : 1.75, tile[j * SIZE + i], Math.abs(i - 128) < 7 ? .25 : 0, i + "," + j);
        assertEquals(1.75, tile[128 * SIZE + 128], 0);
        // A tower of the town by the water, real ground a little higher than the composite's, and a cliff with nothing built stay.
        for (Object[] stays : new Object[][] {{(Height) (i, j) -> Math.abs(i - 128) < 7 ? 22 : 1.75, 13f, cover}, {(Height) (i, j) -> i < 128 ? 40 : 1.75, 13f, cover},
                {deck, 13f, (java.util.function.BiFunction<Integer, Integer, Integer>) (i, j) -> WorldCoverSource.WATER}, {deck, 30f, cover}}) {
            @SuppressWarnings("unchecked") var with = (java.util.function.BiFunction<Integer, Integer, Integer>) stays[2];
            assertEquals(((Height) stays[0]).at(124, 128), coast((Height) stays[0], with, 15, (float) stays[1], 0, 0, 1, 1)[0][128 * SIZE + 124], 0);
        }
    }

    /** Over the composite's ground a coarse pixel is too wide to tell a headland with a town on it from a bridge, and at finer zooms something built must stand on it. */
    @Test void aHeadlandOverTheCompositesGroundStays() throws Exception {
        for (int zoom : new int[] {12, 13, 15}) {
            tiles.clear();
            int half = zoom == 12 ? 2 : zoom == 13 ? 4 : 7;
            int source = Math.max(12, zoom - 1), x = 2 * X >> 15 - zoom, y = 2 * Y >> 15 - zoom, each = zoom == 12 ? 2 : 1;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int tx = (zoom == 12 ? x : x >> 1) + dx, ty = (zoom == 12 ? y : y >> 1) + dy, ox = zoom == 12 ? dx * SIZE : (tx * 2 - x) * SIZE;
                tiles.put("/" + source + "/" + tx + "/" + ty + ".webp", webp((i, j) -> Math.abs(i / each + ox - 128) < half ? 40 : 2));
            }
            double pixels = SIZE * (double) (1 << zoom);
            for (boolean town : new boolean[] {true, false}) {
                MapterhornElevation.Cover cover = (latitude, longitude, overview) -> town && Math.abs((longitude + 180) / 360 * pixels - x * (double) SIZE - 128.5) < half - 1 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
                float[] tile = tileOf(13);
                try (var layer = new MapterhornElevation(base, cover, null, true, 16, 4, Duration.ofSeconds(5))) { layer.refine(zoom, x, y, tile); }
                assertEquals(town && zoom > 12 ? 2 : 40, tile[128 * SIZE + 128], 0, "zoom " + zoom + ", town " + town);
            }
        }
    }

    /** A tile mends lone zeros of its own but reads its neighbours' as they came. A bridge is told by the heights as they came on both sides, so a border through it cuts nothing in two. */
    @Test void aBridgeIsTheSameWhereATilesBorderCutsIt() throws Exception {
        Height survey = (i, j) -> j == 128 && i >= 247 && i <= 249 ? i == 249 ? 2 : 0 : i >= 250 && i <= 262 ? 12 : i < 250 ? -3 : 1.75;
        java.util.function.BiFunction<Integer, Integer, Integer> cover = (i, j) -> i >= 249 && i <= 262 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        for (boolean turned : new boolean[] {false, true}) for (boolean mirrored : new boolean[] {false, true}) {
            // Mirrored about the border, or with rows and columns changed over.
            Height lies = (i, j) -> { int u = turned ? j : i, v = turned ? i : j; return survey.at(mirrored ? SOURCE - 1 - u : u, v); };
            java.util.function.BiFunction<Integer, Integer, Integer> covers = (i, j) -> cover.apply(mirrored ? SOURCE - 1 - (turned ? j : i) : turned ? j : i, 0);
            int right = turned ? 0 : 128, down = 128 - right;
            float[][] cut = coast(lies, covers, 15, 0, 0, 0, 2, 2), whole = coast((i, j) -> lies.at(i + right, j + down), (i, j) -> covers.apply(i + right, j + down), 15, 0, 0, 0, 2, 2);
            for (int j = 0; j < 2 * SIZE - down; j++) for (int i = 0; i < 2 * SIZE - right; i++) {
                int u = i + right, v = j + down;
                assertEquals(whole[j / SIZE * 2 + i / SIZE][j % SIZE * SIZE + i % SIZE], cut[v / SIZE * 2 + u / SIZE][v % SIZE * SIZE + u % SIZE], 0, "turned " + turned + ", mirrored " + mirrored + " at " + u + "," + v);
            }
        }
    }

    /** The Fehmarnsund: the survey has the bridge taken away, about 0 under it, and the land cover still has it as built-up. A quay is as low, but wide. */
    @Test void aBridgeTheSurveyTookAwayLeavesNoCauseway() throws Exception {
        for (int zoom = 15; zoom >= 13; zoom--) {
            int half = 6;
            Height low = (i, j) -> (i / 8 + j / 8) % 2 * .5;
            float[] sound = coast(low, (i, j) -> Math.abs(i - 128) < half ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, zoom, -1, 0, 0, 1, 1)[0];
            for (float metres : sound) assertEquals(-1, metres, 0, "zoom " + zoom);
        }
        float[] quay = coast((i, j) -> (i / 8 + j / 8) % 2 * .5, (i, j) -> Math.abs(i - 128) < 40 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, 15, -1, 0, 0, 1, 1)[0];
        assertTrue(quay[128 * SIZE + 128] >= 0, "a quay");
        float[] dyke = coast((i, j) -> Math.abs(i - 128) < 3 ? 3 : (i / 8 + j / 8) % 2 * .5, (i, j) -> Math.abs(i - 128) < 6 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, 15, -1, 0, 0, 1, 1)[0];
        assertEquals(3, dyke[128 * SIZE + 128], 0, "a dyke");
        assertTrue(dyke[128 * SIZE + 124] >= 0, "its foot");
    }

    /** Along the shore at Cadiz the composite swings a few centimetres round 0, and the survey reads the water at 1.5 to 4.5 m: no pixel of it is ground by itself. */
    @Test void aShoreThatSwingsRoundZeroStaysAsItIs() throws Exception {
        for (double reading : new double[] {4.5, 1.75, .25, -.25}) {
            tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> reading + (i % 2) * .125));
            try (var layer = new MapterhornElevation(base, (latitude, longitude, overview) -> WorldCoverSource.WATER, null, true, 8, 2, Duration.ofSeconds(5))) {
                float[] today = new float[SIZE * SIZE], tile;
                for (int at = 0; at < today.length; at++) today[at] = new float[] {.004f, -.004f, .2f, 0, -.1f, .15f, .02f}[at % 7];
                layer.refine(15, 2 * X, 2 * Y, tile = today.clone());
                for (int at = 0; at < tile.length; at++) {
                    if (reading > 0) assertEquals(today[at], tile[at], 0, reading + " at " + at);
                    else assertTrue(tile[at] <= 0, "the sea a little lower than the composite's stays sea");
                }
            }
        }
    }

    /** A headland where the survey's tiles end has nothing beyond, not water. */
    @Test void aHeadlandAtTheEndOfTheSurveyStays() throws Exception {
        tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> i < 12 ? 25 : .25));
        try (var layer = new MapterhornElevation(base, (latitude, longitude, overview) -> (longitude + 180) / 360 * (1 << 14) < X + 13. / SOURCE ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER, null, true, 8, 2, Duration.ofSeconds(5))) {
            float[] tile = tileOf(0);
            layer.refine(15, 2 * X, 2 * Y, tile);
            for (int j = 0; j < SIZE; j++) for (int i = 0; i < 24; i++) assertEquals(i < 12 ? 25 : 0, tile[j * SIZE + i], 0, i + "," + j);
        }
    }

    /** A coast with a bridge, a stack, a dam, a marsh and a pit, turned round: the pixels are worked on the other way about, and each comes out the same. */
    @Test void theOrderOfThePixelsDoesNotMatter() throws Exception {
        Height survey = (i, j) -> Math.hypot(i - 90, j - 400) < 5 ? -14 : Math.hypot(i - 300, j - 60) < 9 ? 40 : Math.abs(i - 256 + (j - 256) / 8) < 7 ? 30 : Math.abs(j - 300) < 14 ? Math.min(12, 16 - Math.abs(j - 300))
                : i < 120 ? (i / 3 + j / 5) % 7 * .5 - 1.5 : i > 400 ? 8 + (i + j) % 5 : 2;
        java.util.function.BiFunction<Integer, Integer, Integer> land = (i, j) -> i < 120 && j % 40 > 8 ? WorldCoverSource.CROPLAND : i > 400 ? WorldCoverSource.GRASSLAND
                : Math.abs(i - 256 + (j - 256) / 8) < 9 || Math.abs(j - 300) < 12 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER;
        // In blocks, as the middle of a coarser pixel lies between two of zoom 15.
        java.util.function.BiFunction<Integer, Integer, Integer> cover = (i, j) -> land.apply(i & ~3, j & ~3);
        for (int zoom = 15; zoom >= 13; zoom--) for (float today : new float[] {0, -3, -14, .1f, 14}) {
            // At zoom 13 one tile is four source tiles of zoom 14, X the east one of them.
            int n = zoom == 15 ? 2 : 1, z = zoom, u = zoom == 13 ? -1 : SOURCE - 1, v = zoom == 13 ? 2 * SOURCE - 1 : SOURCE - 1;
            float[][] one = coast(survey, cover, zoom, today, 0, 0, n, n);
            float[][] other = coast((i, j) -> survey.at(u - i, v - j), (i, j) -> cover.apply(u - i, v - j), zoom, today, 0, 0, n, n);
            for (int k = 0; k < n * n; k++) for (int at = 0; at < SIZE * SIZE; at++)
                assertEquals(one[k][at], other[n * n - 1 - k][SIZE * SIZE - 1 - at], 0, "zoom " + z + ", today " + today + ", tile " + k + " at " + at % SIZE + "," + at / SIZE);
        }
    }

    /**
     * A tile that says it needs no earlier layer comes out the same over whatever those would have left, water, sea bed, low ground or
     * hills: as with {@code -Dearthplatform.earth.everyLayer=true}. Also where a bridge's water lies past two of its sides, at a corner.
     */
    @Test void aTileThatNeedsNoEarlierLayerIsTheSameOverAnyOfThem() throws Exception {
        record Case(String what, Height survey, boolean whole) {}
        int e = SIZE;
        for (Case c : List.of(
                new Case("a bank across the north-west corner", (i, j) -> i + j < -3 || i + j > 2 * e + 6 ? .25 : 25, true),
                new Case("a bank across the north-east corner", (i, j) -> i - j > e + 3 || i - j < -e - 6 ? .25 : 25, true),
                new Case("only its own pixels", (i, j) -> i >= 0 && i < e && j >= 0 && j < e ? 25 : .25, true),
                new Case("with a deep pit", (i, j) -> i >= 0 && i < e && j >= 0 && j < e ? Math.hypot(i - 9, j - 9) < 4 ? -30 : 25 : .25, true),
                new Case("a narrow bank", (i, j) -> Math.abs(i - 128) < 9 ? 25 : .25, false),
                new Case("a pixel at 5 m", (i, j) -> i == 100 && j == 100 ? 5 : 25, false),
                new Case("a pixel at -9 m", (i, j) -> i == 100 && j == 100 ? -9 : 25, false),
                new Case("low ground", (i, j) -> 3, false))) for (int code : new int[] {WorldCoverSource.WATER, WorldCoverSource.BUILT_UP}) {
            float[] first = null;
            for (float today : new float[] {0, -4, -20, .1f, 13, 200}) {
                float[] tile = coast(c.survey, (i, j) -> code, 15, today, 0, 0, 1, 1)[0];
                if (first == null) first = tile;
                else if (c.whole) assertArrayEquals(first, tile, c.what + " over " + today);
            }
            try (var layer = new MapterhornElevation(base, (latitude, longitude, overview) -> code, null, true, 32, 4, Duration.ofSeconds(5))) {
                Object plan = layer.plan(15, 2 * X, 2 * Y);
                assertEquals(c.whole, layer.replaces(() -> plan), c.what);
            }
        }
    }

    /** Husum's fields: the composite has false pits there, the survey ground within half a metre of 0 and at 0 itself, and a ditch is water. */
    @Test void aMarshIsTheSurveysAndHasNoPits() throws Exception {
        Height marsh = (i, j) -> (Math.floorMod(Math.floorDiv(i, 3) + Math.floorDiv(j, 5), 9) - 4) * .25;
        for (int zoom = 15; zoom >= 13; zoom--) {
            float[] tile = coast(marsh, (i, j) -> i >= 200 && i < 208 ? WorldCoverSource.WATER : WorldCoverSource.CROPLAND, zoom, -6, 0, 0, 1, 1)[0];
            int each = 1 << 15 - zoom;
            for (int at = 0; at < tile.length; at++) {
                int i = (at % SIZE + (2 * X >> 15 - zoom << 15 - zoom) * SIZE / each - 2 * X * SIZE / each) * each;
                if (i >= 200 && i < 208) assertEquals(-6, tile[at], 0, "ditch at zoom " + zoom);
                else if (i < 192 || i >= 216) assertTrue(tile[at] >= -1 && tile[at] <= 1, tile[at] + " at zoom " + zoom + " " + at % SIZE + "," + at / SIZE);
            }
        }
    }

    /** A dredged basin read at 1 m stays sea though the survey has a disc of it at -3.25 m near by; an old pit on dry land gives way. */
    @Test void deepHarbourWaterStaysBesideALowReading() throws Exception {
        for (int code : new int[] {WorldCoverSource.WATER, WorldCoverSource.CROPLAND}) {
            float[] tile = coast((i, j) -> Math.hypot(i - 128, j - 128) < 4 ? -3.25 : 1, (i, j) -> code, 15, -15, 0, 0, 1, 1)[0];
            for (int i : new int[] {20, 110, 140, 240}) assertEquals(code == WorldCoverSource.WATER ? -15 : 1, tile[128 * SIZE + i], 0, code + " at " + i);
            // Also where the low reading is one below any harbour's bed.
            float[] deep = coast((i, j) -> Math.hypot(i - 128, j - 128) < 4 ? -12 : 1, (i, j) -> code, 15, -15, 0, 0, 1, 1)[0];
            for (int i : new int[] {20, 110, 140, 240}) assertEquals(code == WorldCoverSource.WATER ? -15 : 1, deep[128 * SIZE + i], 0, code + " at " + i + " by -12 m");
        }
    }

    /** A refused land cover file stops only tiles where its answer would matter. */
    @Test void theLandCoverIsNotAskedWhereItCannotMatter() throws Exception {
        MapterhornElevation.Cover away = (latitude, longitude, overview) -> { throw new MissingTerrainException("land cover away"); };
        // Survey height with a little noise, today, and whether the land cover is needed.
        for (double[] c : new double[][] {{1.25, 0, 0}, {-1, 0, 0}, {40, 12, 0}, {2, 12, 0}, {4.5, 1, 1}, {.25, 1, 0}, {40, 1, 0}, {-3, -5, 0}, {2, 0, 1}, {1, -4, 1}, {-3, 0, 1}, {40, 0, 0},
                // With a strip of sea, then with one on both sides of a ridge: a plateau of 6 m has no bridge, one of 40 m only where it is narrow.
                {6, 0, 0, 1}, {40, 0, 0, 1}, {6, 0, 0, 2}, {40, 0, 1, 2}, {40, 15, 1, 2}, {40, 25, 0, 2}, {24, 15, 0, 2}}) {
            // Sea that is asked of the land cover itself would fail them all, so its strips are a little above 0.
            Height strips = c.length < 4 ? (i, j) -> c[0] + (i % 2) * .125 : (i, j) -> i < 4 || c[3] == 2 && i >= 24 && i < 28 ? .25 : c[0];
            tiles.put("/14/" + X + "/" + Y + ".webp", webp(strips));
            try (var layer = new MapterhornElevation(base, away, null, true, 8, 2, Duration.ofSeconds(5))) {
                Runnable refine = () -> layer.refine(15, 2 * X, 2 * Y, tileOf((float) c[1]));
                if (c[2] == 1) assertThrows(MissingTerrainException.class, refine::run, Arrays.toString(c));
                else assertDoesNotThrow(refine::run, Arrays.toString(c));
            }
        }
    }

    /** Each place is asked of the land cover at its own latitude and longitude, and at a pixel as fine as the tile's. */
    @Test void theLandCoverIsAskedWhereThePixelIs() throws Exception {
        for (int zoom = 11; zoom <= 15; zoom++) {
            int tx = X << 1 >> 15 - zoom, ty = Y << 1 >> 15 - zoom, z = zoom;
            tiles.put("/" + Math.max(12, zoom - 1) + "/" + (zoom > 12 ? tx >> 1 : tx) + "/" + (zoom > 12 ? ty >> 1 : ty) + ".webp", webp((i, j) -> 3));
            tiles.put("/11/" + tx + "/" + ty + ".webp", webp((i, j) -> 3));
            List<double[]> places = new java.util.ArrayList<>();
            try (var layer = new MapterhornElevation(base, (latitude, longitude, overview) -> { places.add(new double[] {latitude, longitude, overview}); return WorldCoverSource.WATER; }, null, true, 8, 2, Duration.ofSeconds(5))) {
                layer.refine(zoom, tx, ty, tileOf(0));
            }
            assertEquals(SIZE * SIZE, places.size());
            for (int at : new int[] {0, 255, 40_000, 65_535}) {
                int[] back = tileOf(places.get(at)[0], places.get(at)[1], zoom + 8);
                assertArrayEquals(new int[] {tx * SIZE + at % SIZE, ty * SIZE + at / SIZE}, back, "zoom " + z + " pixel " + at);
                assertEquals(Math.max(0, 14 - zoom), places.get(at)[2], 0);
            }
        }
    }

    /** At the edge of the list one quarter may be all there is, and its low heights are no reason to ask for the others. */
    @Test void aLowLoneQuarterAsksForNothingOutsideTheList() throws Exception {
        int x = 1072, y = 661;
        TileCoverage areas = TileCoverage.load("mapterhorn-v1.txt");
        var pieces = MapterhornElevation.pieces(areas, 11, x, y);
        assertEquals(1, pieces.size());
        var lone = pieces.get(0);
        assertEquals(12, lone.zoom());
        String path = "/12/" + lone.x() + "/" + lone.y() + ".webp";
        tiles.put(path, webp((i, j) -> 1.5));
        otherwise = 404;
        try (var layer = layer(true)) {
            float[] tile = tileOf(40);
            layer.refine(11, x, y, tile);
            int middle = ((lone.y() & 1) * 128 + 64) * SIZE + (lone.x() & 1) * 128 + 64;
            assertEquals(1.5, tile[middle], 0, "the listed quarter is read");
        }
        // Its neighbours may be asked for their heights, but only where the list has them.
        String own = "/12/(" + 2 * x + "|" + (2 * x + 1) + ")/(" + 2 * y + "|" + (2 * y + 1) + ")\\.webp";
        assertEquals(List.of(path), asked.stream().filter(file -> file.matches(own)).toList());
        for (String file : asked) {
            String[] at = file.substring(1, file.length() - ".webp".length()).split("/");
            assertTrue(areas.covers(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2])), file);
        }
    }

    /** Hambach's mine: the composite has the land before it, 0 or below in places, or a half dug pit. */
    @Test void aPitBelowTheSeaIsTheSurveys() throws Exception {
        byte[] made = LosslessWebpTest.fixture("pit");
        float[] source = MapterhornElevation.decode(made);
        assertEquals(0, source[300 * SOURCE + 400]);
        assertEquals(-165, source[300 * SOURCE + 401]);
        tiles.put("/14/" + X + "/" + Y + ".webp", made);
        try (var layer = layer(true)) {
            for (float today : new float[] {90, .53f, 0, -.01f, -142}) for (int q = 0; q < 4; q++) {
                float[] tile = tileOf(today);
                layer.refine(15, 2 * X + (q & 1), 2 * Y + (q >> 1), tile);
                for (int at = 0; at < tile.length; at++) {
                    int i = (q & 1) * SIZE + at % SIZE, j = (q >> 1) * SIZE + at / SIZE;
                    float wanted = i == 400 && j == 300 ? -165 : source[j * SOURCE + i];
                    assertEquals(wanted, tile[at], 2.1, "today " + today + " at " + i + "," + j);
                }
            }
        }
    }

    /** Ground that slopes through 0 where the composite still has a mine is ground; a fjord's shore is not. */
    @Test void aFilledPitIsNoSeaBed() throws Exception {
        // Low ground, but no reading below -10 that alone would tell it for a pit.
        Height slope = (i, j) -> Math.max(-8, (i - 128) * .5);
        tiles.put("/14/" + X + "/" + Y + ".webp", webp(slope));
        tiles.put("/14/" + (X + 1) + "/" + Y + ".webp", webp((i, j) -> Math.max(0, i - 128) * .5));
        try (var layer = layer(true)) {
            float[] pit = tileOf(-130), fjord = tileOf(-130);
            layer.refine(15, 2 * X, 2 * Y, pit);
            layer.refine(15, 2 * X + 2, 2 * Y, fjord);
            for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
                assertEquals(slope.at(i, j), pit[j * SIZE + i], 1e-6, i + "," + j);
                if (i <= 128) assertEquals(-130, fjord[j * SIZE + i], "sea bed at " + i + "," + j);
            }
        }
    }

    /** Husum's flats: ground about 0 that coarser source tiles round to 0 must not turn into the composite's at some zooms. */
    @Test void aLowCoastIsTheSameAtEveryZoom() throws Exception {
        // A z12 cell of the list with all round it listed; heights by place: a flat at 0.34 m with a bank at 1.13 m in it, one at 1.13 m that rounds to 1, water read at 1.5 m that rounds to 2, a marsh at -1.6 m and the sea.
        int cellX = 2149, cellY = 1304;
        TileCoverage areas = TileCoverage.load("mapterhorn-v1.txt");
        for (int dy = -1; dy <= 2; dy++) for (int dx = -1; dx <= 2; dx++) assertTrue(areas.covers(12, (cellX & ~1) + dx, (cellY & ~1) + dy), dx + "," + dy);
        cellX &= ~1; cellY &= ~1;
        interface Land { double at(double u, double v); }
        Land land = (u, v) -> u < .25 ? 0 : u < .5 ? u > .3 && u < .32 ? 1.13 : .34 : u < .7 ? 1.13 : u < .8 ? 1.5 : v < .5 ? -1.6 : -.2;
        for (int zoom = 11; zoom <= 14; zoom++) {
            int n = zoom == 11 ? 1 : 2, scale = 1 << (zoom - 11), far = Math.min(scale, 2);
            double step = Math.scalb(1.0, 11 - zoom), round = Math.scalb(1.0, 11 - zoom);
            for (int ty = 0; ty < far; ty++) for (int tx = 0; tx < scale; tx++) {
                int x = tx, y = ty;
                tiles.put("/" + zoom + "/" + ((cellX >> 1) * scale + tx) + "/" + ((cellY >> 1) * scale + ty) + ".webp",
                        webp((i, j) -> Math.round(land.at((x + (i + .5) / SOURCE) * step, (y + (j + .5) / SOURCE) * step) / round) * round));
            }
        }
        otherwise = 404;
        try (var layer = layer(true)) {
            for (float today : new float[] {-4, 0, 4}) {
                double[][] means = new double[16][];
                for (int zoom = 15; zoom >= 11; zoom--) {
                    // The middle of each strip, a little below the north edge, clear of what is not on the server.
                    double[] at = {.12, .4, .65, .9, .75};
                    means[zoom] = new double[at.length];
                    for (int k = 0; k < at.length; k++) {
                        double px = at[k] * SIZE * (1 << (zoom - 11)), py = .06 * SIZE * (1 << (zoom - 11));
                        float[] tile = tileOf(today);
                        layer.refine(zoom, (cellX >> 1 << (zoom - 11)) + (int) px / SIZE, (cellY >> 1 << (zoom - 11)) + (int) py / SIZE, tile);
                        means[zoom][k] = tile[(int) py % SIZE * SIZE + (int) px % SIZE];
                    }
                    assertEquals(Math.min(today, 0), means[zoom][0], .51, "sea, today " + today + ", zoom " + zoom);
                    assertEquals(means[15][2], means[zoom][2], .26, "high flat, today " + today + ", zoom " + zoom);
                    assertEquals(today < 0 ? 1.13 : today == 0 ? 0 : 1.13, means[zoom][2], .26, "high flat, today " + today + ", zoom " + zoom);
                    assertEquals(today == 0 ? 0 : .34, means[zoom][1], .51, "flat, today " + today + ", zoom " + zoom);
                    // Open sea read as the water by Cadiz; elsewhere 1.5 m is ground.
                    assertEquals(today == 0 ? 0 : 1.5, means[zoom][4], 0, "water at 1.5 m, today " + today + ", zoom " + zoom);
                    assertEquals(-1.6, means[zoom][3], .51, "marsh, today " + today + ", zoom " + zoom);
                }
            }
        }
    }

    /**
     * A harbour, and shores that cross tile and source-tile borders: every tile is the same whichever is asked for first, with
     * a source tile that fails once, or with the land cover away for a while. No source tile is asked for twice.
     */
    @Test void aCoastIsTheSameInAnyOrderAndAfterAFailure(@TempDir Path finished) throws Exception {
        byte[] sea = TerrariumTileSource.encode(tileOf(0));
        for (int zoom = 0; zoom <= 15; zoom++) for (int dy = -3; dy <= 6; dy++) for (int dx = -3; dx <= 6; dx++)
            tiles.put("/terrarium/" + zoom + "/" + ((2 * X >> 15 - zoom) + dx) + "/" + ((2 * Y >> 15 - zoom) + dy) + ".png", sea);
        // Water at 0 to the west and at 2 m in a basin, a quay at 3 m, and a dredged pit across the corner of four source tiles.
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            int ox = dx * SOURCE, oy = dy * SOURCE;
            tiles.put("/14/" + (X + dx) + "/" + (Y + dy) + ".webp", webp((i, j) -> {
                int u = i + ox, v = j + oy;
                return Math.hypot(u - 505, v - 507) < 6 ? -12 : Math.hypot(u - 508, v - 505) < 40 ? 0 : u < 100 ? (v % 9 == 0 ? .25 : 0) : u < 300 ? 2 : 3;
            }));
        }
        double west = X * 360.0 / (1 << 14) - 180, pixel = 360.0 / (1 << 14) / SOURCE;
        int[] away = {0};
        MapterhornElevation.Cover basin = (latitude, longitude, overview) -> {
            if (away[0] > 0) throw new MissingTerrainException("land cover away");
            double u = (longitude - west) / pixel;
            return u < 300 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        };
        List<int[]> places = new java.util.ArrayList<>();
        for (int dy = 0; dy < 3; dy++) for (int dx = 0; dx < 3; dx++) places.add(new int[] {2 * X + dx, 2 * Y + dy});
        Map<String, float[]> first = new java.util.HashMap<>();
        for (String how : List.of("in order", "backwards", "all at once", "a tile fails once", "land cover away")) {
            asked.clear();
            Path kept = finished.resolve(how.replace(' ', '-'));
            String path = "/14/" + (X + 1) + "/" + Y + ".webp";
            byte[] late = tiles.get(path);
            try (var layer = new MapterhornElevation(base, basin, kept.resolve("source"), true, 16, 4, Duration.ofSeconds(5));
                 var source = new TerrariumTileSource(base.resolve("terrarium/"), null, true, 64, 4, Duration.ofSeconds(5), List.of(layer), true)) {
                source.withProcessedCache(kept.resolve("made"), how);
                if (how.equals("a tile fails once")) {
                    otherwise = 403;
                    tiles.remove(path);
                    // The tile west of it needs its strip, and waits as it does.
                    for (int dx : new int[] {1, 2}) {
                        assertThrows(MissingTerrainException.class, () -> source.tile(15, 2 * X + dx, 2 * Y + 1));
                        assertFalse(Files.exists(kept.resolve("made/15/" + (2 * X + dx) + "/" + (2 * Y + 1) + ".ptile")));
                    }
                    tiles.put(path, late);
                    layer.forgetRefusals();
                    asked.removeIf(path::equals);
                } else if (how.equals("land cover away")) {
                    away[0] = 1;
                    assertThrows(MissingTerrainException.class, () -> source.tile(15, 2 * X, 2 * Y));
                    away[0] = 0;
                }
                List<int[]> order = new java.util.ArrayList<>(places);
                if (how.equals("backwards")) java.util.Collections.reverse(order);
                Map<String, float[]> made = new ConcurrentHashMap<>();
                var pool = Executors.newFixedThreadPool(how.equals("all at once") ? 9 : 1);
                try (pool) { for (int[] at : order) pool.submit(() -> made.put(at[0] + "," + at[1], source.tile(15, at[0], at[1]))); }
                assertEquals(9, made.size(), how);
                if (first.isEmpty()) first.putAll(made);
                made.forEach((at, tile) -> assertArrayEquals(first.get(at), tile, how + ", tile " + at));
                List<String> survey = asked.stream().filter(file -> file.endsWith(".webp")).toList();
                assertEquals(java.util.Set.copyOf(survey).size(), survey.size(), how + ": " + survey);
            } finally { otherwise = 404; }
        }
        float[] corner = first.get(2 * X + "," + 2 * Y);
        assertEquals(0f, corner[10 * SIZE + 50], "open sea");
        assertEquals(0f, corner[10 * SIZE + 200], "the basin");
        assertEquals(3f, first.get((2 * X + 1) + "," + 2 * Y)[10 * SIZE + 100], "the quay");
    }

    /** The basin and the quay of a harbour are the same at every zoom the far view and the blocks read. */
    @Test void aHarbourIsTheSameAtEveryZoom() throws Exception {
        int x = 1074, y = 652;
        // The north-west corner of the zoom-11 tile, water in its west at 2.25 m, quay in its east at 3.25 m.
        for (int zoom = 11; zoom <= 14; zoom++) {
            double round = Math.scalb(1.0, 11 - zoom);
            for (int ty = 0; ty <= 1; ty++) for (int tx = 0; tx < 1 << (zoom - 11); tx++) {
                double from = tx, step = Math.scalb(1.0, 11 - zoom);
                tiles.put("/" + zoom + "/" + ((x << (zoom - 11)) + tx) + "/" + ((y << (zoom - 11)) + ty) + ".webp",
                        webp((i, j) -> Math.round(((from + (i + .5) / SOURCE) * step < .5 ? 2.25 : 3.25) / round) * round));
            }
        }
        double middle = (x + .5) * 360 / (1 << 11) - 180;
        try (var layer = new MapterhornElevation(base, (latitude, longitude, overview) -> longitude < middle ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, null, true, 32, 4, Duration.ofSeconds(5))) {
            for (float today : new float[] {0, -6}) for (int zoom = 11; zoom <= 15; zoom++) {
                int across = 1 << (zoom - 11);
                float[] wet = tileOf(today), dry = tileOf(today);
                layer.refine(zoom, x << (zoom - 11), y << (zoom - 11), wet);
                layer.refine(zoom, (x << (zoom - 11)) + across - 1, y << (zoom - 11), dry);
                assertEquals(today, wet[20 * SIZE + 20], "water at zoom " + zoom);
                assertEquals(3.25, dry[20 * SIZE + 235], .26, "quay at zoom " + zoom);
            }
        }
    }

    /** Copenhagen's quay: zeros on both sides of a source tile's border get the same answer, whichever tile is asked for. */
    @Test void zerosAcrossASourceTilesBorderAgree() throws Exception {
        // North tile: ground at 0.5 m that ends in two rows of zeros; south tile: a row of zeros, then a hole or ground.
        for (double below : new double[] {.5, 0, 6}) for (float today : new float[] {8, 30, 200}) {
            tiles.put("/14/" + X + "/" + Y + ".webp", webp((i, j) -> j >= 510 ? 0 : i < 200 ? .5 : 6));
            tiles.put("/14/" + X + "/" + (Y + 1) + ".webp", webp((i, j) -> j < 1 ? 0 : below));
            try (var layer = new MapterhornElevation(base, GROUND, null, true, 8, 2, Duration.ofSeconds(5))) {
                float[] north = tileOf(today), south = tileOf(today);
                layer.refine(15, 2 * X, 2 * Y + 1, north);
                layer.refine(15, 2 * X, 2 * Y + 2, south);
                for (int i = 0; i < SIZE; i++)
                    assertEquals(north[255 * SIZE + i], south[i], 1e-6, "below " + below + ", today " + today + ", column " + i);
            }
        }
    }

    @Test void highGroundIsTakenWholeAndFillsVoids() throws Exception {
        float[] source = MapterhornElevation.decode(LosslessWebpTest.fixture("14-9549-4461"));
        tiles.put("/14/9549/4461.webp", LosslessWebpTest.fixture("14-9549-4461"));
        assertTrue(source[0] > 50);
        try (var layer = layer(true)) {
            Object plan = layer.plan(15, 2 * 9549, 2 * 4461);
            assertTrue(layer.replaces(() -> plan), "high ground with data all over needs nothing below it");
            float[] zero = new float[SIZE * SIZE];
            layer.refine(15, 2 * 9549, 2 * 4461, zero, plan);
            assertEquals(source[0], zero[0], "a void of 0 high inland is filled");
        }
    }

    @Test void onlyAWholeTileReplacesTheLayersBelow() throws Exception {
        tiles.put("/14/" + X + "/" + Y + ".webp", LosslessWebpTest.fixture("ground-300"));
        try (var layer = layer(true)) {
            Object sea = layer.plan(15, 2 * X, 2 * Y), land = layer.plan(15, 2 * X + 1, 2 * Y);
            assertFalse(layer.replaces(() -> sea), "a tile with sea in it");
            assertTrue(layer.replaces(() -> land));
            assertFalse(layer.replaces(() -> null));
            assertFalse(layer.replaces(() -> layer.plan(15, 0, 0)), "outside the list");
            Object lone = layer.plan(15, 2 * X + 1, 2 * Y + 1);
            assertFalse(layer.replaces(() -> lone), "a pixel at sea level");
            // Ground clearly below the sea needs nothing under it either.
            tiles.put("/14/" + (X + 1) + "/" + Y + ".webp", webp((i, j) -> -11.75 - i / 256));
            Object low = layer.plan(15, 2 * X + 2, 2 * Y);
            assertTrue(layer.replaces(() -> low));
            float[] tile = tileOf(0);
            layer.refine(15, 2 * X + 2, 2 * Y, tile, low);
            for (float metres : tile) assertEquals(-11.75, metres, 1e-6);
        }
    }

    @Test void aTileTheServerLacksIsTodaysGroundAndRemembered() throws Exception {
        float[] tile = today();
        try (var layer = layer(true)) { layer.refine(15, 2 * X, 2 * Y, tile); }
        assertArrayEquals(today(), tile);
        assertEquals(List.of("14/" + X + "/" + Y + ".none"), saved());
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
     * A refusal, a web page, a lossy, a cut or a damaged tile: the place waits and is asked for again, others go on, and
     * nothing is kept, neither the answer nor a finished tile without the survey.
     */
    @Test void anOddAnswerMakesOnlyItsOwnPlaceWait(@TempDir Path finished) throws Exception {
        String path = "/14/" + X + "/" + Y + ".webp";
        byte[] whole = LosslessWebpTest.fixture("14-8837-5486"), flat = TerrariumTileSource.encode(today());
        // The composite, from the same server: 200 m everywhere.
        for (int zoom = 0; zoom <= 15; zoom++) for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 3; dx++)
            tiles.put("/terrarium/" + zoom + "/" + ((2 * X >> 15 - zoom) + dx) + "/" + ((2 * Y >> 15 - zoom) + dy) + ".png", flat);
        tiles.put("/14/" + (X + 1) + "/" + Y + ".webp", LosslessWebpTest.fixture("ground-300"));
        byte[][] answers = {null, "<html>Please sign in</html>".getBytes(), LosslessWebpTest.fixture("lossy"), Arrays.copyOf(whole, 40_000),
            LosslessWebpTest.fixture("all-damaged"), whole};
        otherwise = 403;
        try (var layer = layer(true);
             var source = new TerrariumTileSource(base.resolve("terrarium/"), null, true, 64, 4, Duration.ofSeconds(5), List.of(layer), true)) {
            source.withProcessedCache(finished, "test+mapterhorn-v1");
            for (byte[] answer : answers) {
                if (answer == null) tiles.remove(path); else tiles.put(path, answer);
                if (answer == whole) {
                    float[] tile = source.tile(15, 2 * X, 2 * Y);
                    assertEquals(313.75, tile[0], 1e-2, "the survey once it answers, in the same session");
                    continue;
                }
                long before = asked.stream().filter(path::equals).count();
                for (int i = 0; i < 3; i++) assertThrows(MissingTerrainException.class, () -> source.tile(15, 2 * X, 2 * Y));
                assertEquals(before + 1, asked.stream().filter(path::equals).count(), "asked once, then left alone a while");
                assertEquals(300, source.tile(15, 2 * X + 2, 2 * Y)[0], 1e-2, "its neighbour goes on");
                assertEquals(List.of("14/" + (X + 1) + "/" + Y + ".webp"), saved());
                assertFalse(Files.exists(finished.resolve("15/" + 2 * X + "/" + 2 * Y + ".ptile")));
                layer.forgetRefusals(); // As when the wait is over.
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

    /** Zoom 11 at the edge of the list reads each listed quarter by itself, never a source tile that reaches past the list. */
    @Test void coarseTilesReadOnlyListedQuarters() throws Exception {
        TileCoverage areas = TileCoverage.load("mapterhorn-v1.txt");
        int full = 0, part = 0;
        for (int y = 640; y < 720; y++) for (int x = 1040; x < 1160; x++) {
            if (!areas.covers(11, x, y)) continue;
            List<MapterhornElevation.Piece> pieces = MapterhornElevation.pieces(areas, 11, x, y);
            if (pieces.size() == 1 && pieces.get(0).zoom() == 11) {
                full++;
                for (int q = 0; q < 4; q++) assertTrue(areas.covers(12, 2 * x + (q & 1), 2 * y + (q >> 1)));
            } else {
                part++;
                assertTrue(pieces.size() < 4);
                for (var piece : pieces) assertTrue(piece.zoom() == 12 && areas.covers(12, piece.x(), piece.y()) && piece.x() >> 1 == x && piece.y() >> 1 == y);
                if (part == 1) {
                    byte[] made = LosslessWebpTest.fixture("ground-300");
                    otherwise = 500;
                    for (var piece : pieces) tiles.put("/12/" + piece.x() + "/" + piece.y() + ".webp", made);
                    float[] tile = today();
                    try (var layer = layer(true)) { layer.refine(11, x, y, tile); }
                    assertEquals(pieces.size(), asked.size());
                    for (int q = 0; q < 4; q++) {
                        boolean listed = areas.covers(12, 2 * x + (q & 1), 2 * y + (q >> 1));
                        assertEquals(listed ? 300 : 200, tile[((q >> 1) * 128 + 64) * SIZE + (q & 1) * 128 + 64], 1e-3, "quarter " + q);
                    }
                }
            }
        }
        assertTrue(full > 100 && part > 20, full + " whole, " + part + " in part");
    }

    /** Zoom 12 is the mean of its source tile's pixels, two by two, as Mapterhorn makes its own coarser tiles. */
    @Test void zoomTwelveTakesMeans() throws Exception {
        int x = X >> 2, y = Y >> 2;
        byte[] bytes = LosslessWebpTest.fixture("14-8837-5486");
        tiles.put("/12/" + x + "/" + y + ".webp", bytes);
        float[] source = MapterhornElevation.decode(bytes), tile = today(), finer = today();
        try (var layer = layer(true)) {
            layer.refine(12, x, y, tile);
            layer.refine(13, 2 * x + 1, 2 * y, finer);
        }
        assertEquals((source[0] + source[1] + source[SOURCE] + source[SOURCE + 1]) / 4, tile[0], 1e-3);
        int at = 511 * SOURCE + 510;
        assertEquals((source[at] + source[at + 1] + source[at - SOURCE] + source[at - SOURCE + 1]) / 4, tile[SIZE * SIZE - 1], 1e-3);
        assertEquals(source[SIZE], finer[0]);
        assertEquals(1, asked.size(), "both read the same source tile");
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
