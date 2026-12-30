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
import java.util.concurrent.atomic.AtomicInteger;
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
    private final AtomicInteger requests = new AtomicInteger();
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
            requests.incrementAndGet();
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
        GlobeForTests.settle();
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
            for (int zoom = 11; zoom <= 15; zoom++) {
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
            layer.refine(10, x(10, LONGITUDE), y(10, LATITUDE), coarse);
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
            for (int i = 0; i < 128; i++) assertEquals(3, values[100 * SIZE + i], 0.01, "a quay's rooftops don't come back along the shore, pixel " + i);
            for (int i = 128; i < SIZE; i++) assertEquals(0, values[100 * SIZE + i], 0, "sea at pixel " + i);
        }
    }

    @Test void aNarrowPierStandsAtItsOwnHeight() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        for (int wide : new int[] {3, 6}) {
            double west = longitude(zoom, tx, 119.5), east = longitude(zoom, tx, 119.5 + wide), quay = latitude(zoom, ty, 60);
            DoubleBinaryOperator dry = (longitude, latitude) -> latitude > quay || longitude > west && longitude < east ? 1 : 0;
            ground = (longitude, latitude) -> 3 * dry.applyAsDouble(longitude, latitude);
            composite = (z, x, y) -> sampled(z, x, y, (longitude, latitude) -> COMPOSITE * dry.applyAsDouble(longitude, latitude));
            try (var layer = layer("pier" + wide, true)) {
                float[] values = composite.tile(zoom, tx, ty);
                layer.refine(zoom, tx, ty, values);
                for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++)
                    assertEquals(j < 60 || i >= 120 && i < 120 + wide ? 3 : 0, values[j * SIZE + i], 0.01, wide + " wide, pixel " + i + "," + j);
            }
        }
    }

    @Test void aShoreAcrossTileBordersHasNoCliffOnThem() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        // Through the corner four tiles share, from the south-west to the north-east.
        double cornerX = longitude(zoom, tx + 1, -0.5), cornerY = latitude(zoom, ty + 1, -0.5), slope = 1 / Math.cos(Math.toRadians(cornerY));
        for (double lean : new double[] {0.4, 1, 2.5}) {
            DoubleBinaryOperator dry = (longitude, latitude) -> (latitude - cornerY) * slope > lean * (longitude - cornerX) ? 1 : 0;
            ground = (longitude, latitude) -> 3 * dry.applyAsDouble(longitude, latitude);
            composite = (z, x, y) -> sampled(z, x, y, (longitude, latitude) -> COMPOSITE * dry.applyAsDouble(longitude, latitude));
            try (var layer = layer("lean" + lean, true)) {
                for (int dy = 0; dy <= 1; dy++) for (int dx = 0; dx <= 1; dx++) {
                    float[] before = composite.tile(zoom, tx + dx, ty + dy), values = before.clone();
                    layer.refine(zoom, tx + dx, ty + dy, values);
                    for (int at = 0; at < values.length; at++)
                        assertEquals(before[at] == 0 ? 0 : 3, values[at], 0.01, "lean " + lean + ", tile " + dx + "," + dy + ", pixel " + at % SIZE + "," + at / SIZE);
                }
            }
        }
    }

    @Test void whereTheLidarEndsOnLandTilesAgreeAcrossBothBorders() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double cornerX = longitude(zoom, tx + 1, -0.5), cornerY = latitude(zoom, ty + 1, -0.5);
        ground = (longitude, latitude) -> latitude - cornerY > longitude - cornerX ? 7 : 0;
        try (var layer = layer("a", true)) {
            float[] whole = new float[4 * SIZE * SIZE];
            for (int dy = 0; dy <= 1; dy++) for (int dx = 0; dx <= 1; dx++) {
                float[] tile = refined(layer, zoom, tx + dx, ty + dy);
                for (int j = 0; j < SIZE; j++) System.arraycopy(tile, j * SIZE, whole, (dy * SIZE + j) * 2 * SIZE + dx * SIZE, SIZE);
            }
            for (int j = 0; j < 2 * SIZE - 1; j++) for (int i = 0; i < 2 * SIZE - 1; i++) {
                float v = whole[j * 2 * SIZE + i];
                assertEquals(v, whole[j * 2 * SIZE + i + 1], 3.5, "east of " + i + "," + j);
                assertEquals(v, whole[(j + 1) * 2 * SIZE + i], 3.5, "south of " + i + "," + j);
            }
        }
    }

    @Test void theSeaBedStaysAndAVoidInlandIsFilled() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        try (var layer = layer("a", true)) {
            ground = (longitude, latitude) -> -1;
            float[] bed = filled(-12);
            layer.refine(zoom, tx, ty, bed);
            assertArrayEquals(filled(-12), bed);
        }
        try (var layer = layer("b", true)) {
            ground = (longitude, latitude) -> 140;
            float[] hole = filled(0);
            layer.refine(zoom, tx, ty, hole);
            assertArrayEquals(filled(140), hole, 0.01f);
        }
    }

    @Test void aPitBelowTheSeaHasNoWallsWhereTheOldHeightCrossesZero() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        ground = (longitude, latitude) -> -40;
        float[] old = {5, 0, -1, -39, -45}, values = new float[256 * 256];
        for (int at = 0; at < values.length; at++) values[at] = old[at % 256 / 4 % old.length];
        try (var layer = layer("a", true)) { layer.refine(zoom, tx, ty, values); }
        assertArrayEquals(filled(-40), values, 0.01f);
    }

    /** Down a pit's side the survey crosses the tide's reach, where elsewhere the old bed stays. */
    @Test void aPitsSideHasNoWallWhereTheOldPitWasWider() throws Exception {
        for (int zoom : new int[] {15, 13}) {
            int tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
            double top = longitude(zoom, tx, 100), pixel = longitude(zoom, tx, 101) - top;
            ground = (longitude, latitude) -> Math.clamp((top - longitude) / pixel * 0.5 + 6, -40, 6);
            for (float old : new float[] {-15, 0}) try (var layer = layer("a" + zoom + old, true)) {
                float[] values = filled(old);
                layer.refine(zoom, tx, ty, values);
                for (int at = 0; at < values.length; at++) if (at % 256 > 115) {
                    assertEquals(ground.applyAsDouble(longitude(zoom, tx, at % 256), 0), values[at], 0.3, "column " + at % 256);
                }
            }
        }
    }

    /** A dock's corner on the border of two tiles: the water near it may be its side, on either tile, and no more than that. */
    @Test void aDockReachesNoFurtherThanItsSide() throws Exception {
        for (int zoom = 11; zoom <= 15; zoom++) {
            int tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
            double east = longitude(zoom, tx, 255.5), south = latitude(zoom, ty, 127.5);
            double down = 111_000, across = 111_320 * Math.cos(Math.toRadians(south));
            ground = (longitude, latitude) -> longitude < east && latitude > south ? -8 : -1;
            // Across the lidar's pixel, corner to corner: a place takes the one it lies in, whose middle is no more than half of that away.
            double pixel = Math.hypot(GaLidarElevation.ACROSS * across, GaLidarElevation.DOWN * down) * (1 << GaLidarElevation.level(zoom));
            for (float old : new float[] {-12, 0}) try (var layer = layer("dock" + zoom + old, true)) {
                for (int side = 0; side <= 1; side++) {
                    float[] values = filled(old);
                    layer.refine(zoom, tx + side, ty, values);
                    int near = 0;
                    for (int at = 0; at < values.length; at++) {
                        double away = Math.hypot(Math.max(0, longitude(zoom, tx + side, at % 256) - east) * across, Math.max(0, south - latitude(zoom, ty, at / 256)) * down);
                        String place = "zoom " + zoom + " tile " + side + " pixel " + at + ", " + away + " m away";
                        if (away > GaLidarElevation.SLOPE + pixel / 2) assertEquals(old, values[at], 0, place);
                        else if (away > pixel && away < GaLidarElevation.SLOPE - 2 * pixel) {
                            assertEquals(-1, values[at], 0.01f, place);
                            near++;
                        }
                    }
                    if (zoom >= 14) assertTrue(near > 0, "zoom " + zoom + " tile " + side);
                }
            }
        }
    }

    @Test void aHarbourKeepsItsDepthBesideAQuay() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double quay = longitude(zoom, tx, 128);
        for (double water : new double[] {-0.4, -1.9}) try (var layer = layer("a" + water, true)) {
            ground = (longitude, latitude) -> longitude < quay ? 3 : water;
            float[] values = new float[256 * 256];
            for (int at = 0; at < values.length; at++) values[at] = at % 256 < 128 ? COMPOSITE : at % 256 < 192 ? -12 : 0;
            layer.refine(zoom, tx, ty, values);
            for (int at = 0; at < values.length; at++) {
                int column = at % 256;
                if (column < 126) assertEquals(3, values[at], 0.01f);
                else if (column > 130) assertEquals(column < 192 ? -12 : 0, values[at], "column " + column + " over " + water);
            }
        }
    }

    @Test void aStrayReadingBelowTheTideDigsNoPitInOpenSea() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double west = longitude(zoom, tx, 128), east = longitude(zoom, tx, 130);
        ground = (longitude, latitude) -> longitude >= west && longitude < east ? -30 : 0;
        composite = (z, x, y) -> filled(0);
        try (var layer = layer("a", true)) {
            float[] sea = filled(0);
            layer.refine(zoom, tx, ty, sea);
            assertArrayEquals(filled(0), sea);
        }
    }

    @Test void theSeaIsNotLookedUpPixelByPixel() throws Exception {
        int zoom = 15, tx = x(zoom, LONGITUDE), ty = y(zoom, LATITUDE);
        double shore = longitude(zoom, tx, 127.5);
        ground = (longitude, latitude) -> longitude < shore ? 3 : 0;
        AtomicInteger looked = new AtomicInteger();
        composite = (z, x, y) -> {
            looked.incrementAndGet();
            return sampled(z, x, y, (longitude, latitude) -> longitude < shore ? COMPOSITE : 0);
        };
        try (var layer = layer("a", true)) { refined(layer, zoom, tx, ty); }
        assertTrue(looked.get() <= 4, looked + " tiles looked up");
    }

    @Test void nothingIsAskedForPastTheRastersEnds() throws Exception {
        double south = GaLidarElevation.NORTH - GaLidarElevation.ROWS * GaLidarElevation.DOWN, east = GaLidarElevation.WEST + GaLidarElevation.COLUMNS * GaLidarElevation.ACROSS;
        try (var layer = layer("a", true)) {
            for (int zoom : new int[] {11, 12, 15}) for (double[] place : new double[][] {{146.9, south - 0.05}, {146.9, south + 0.001}, {east + 0.05, -30}, {east - 0.001, -30}})
                for (var piece : layer.pieces(zoom, x(zoom, place[0]), y(zoom, place[1]))) {
                    double[] box = Arrays.stream(query(piece.uri().getQuery()).get("BBOX").split(",")).mapToDouble(Double::parseDouble).toArray();
                    assertTrue(box[0] < east && box[3] > south, "the service refuses " + piece.uri());
                }
            // Listed, as its zoom 12 cell reaches into the raster, but itself all past the end: its answers were once waited for without end.
            int tx = x(15, 146.9), ty = y(15, -43.51);
            assertTrue(layer.covers(15, tx, ty));
            status = 404;
            assertArrayEquals(filled(COMPOSITE), refined(layer, 15, tx, ty));
            assertEquals(Set.of(), asked);
        }
    }

    @Test void aBlockOfNothingButDamageIsNotAPlaceWithoutData() throws Exception {
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        for (double damage : new double[] {Double.NaN, 9999, -3.4e38}) {
            ground = (longitude, latitude) -> damage;
            try (var layer = layer("damage" + damage, true)) {
                assertUnmade(layer, tx, ty, "all " + damage);
                assertNothingKept(temp.resolve("damage" + damage));
                ground = GaLidarElevationTest::slope;
                assertEquals(slope(longitude(15, tx, 0), latitude(15, ty, 0)), refined(layer, 15, tx, ty)[0], 0.05);
            }
        }
        // One bad pixel in the open sea is the survey's own, and the place is still settled.
        double pit = GaLidarElevation.WEST + (Math.floor((longitude(15, tx, 100) - GaLidarElevation.WEST) / GaLidarElevation.ACROSS) + 0.5) * GaLidarElevation.ACROSS;
        ground = (longitude, latitude) -> Math.abs(longitude - pit) < GaLidarElevation.ACROSS / 4 ? Double.NaN : 0;
        try (var layer = layer("pit", true)) { assertArrayEquals(filled(COMPOSITE), refined(layer, 15, tx, ty)); }
    }

    @Test void aFailingServerIsLeftAloneForAWhile() throws Exception {
        MercatorTileLayer.refusedNanos = Duration.ofMinutes(1).toNanos();
        int tx = x(15, LONGITUDE), ty = y(15, LATITUDE);
        status = 500;
        try (var layer = layer("a", true)) {
            assertUnmade(layer, tx, ty, "a failure");
            int blocks = asked.size(), before = requests.get();
            for (int again = 0; again < 5; again++) assertUnmade(layer, tx, ty, "a failure a moment ago");
            assertEquals(blocks, asked.size());
            assertEquals(before, requests.get(), "a block that failed is not asked for again at once");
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

    /** The sea is looked for in the composite; one of its tiles mended without a neighbour can show land where there is sea. */
    @Test void aCompositeTileWithoutItsNeighbourIsWaitedForAndHeals() throws Exception {
        // A listed tile in the middle of a zoom 11 tile whose seams are mended with a neighbour's pixels.
        TileCoverage list = TileCoverage.load(GaLidarElevation.ID + ".txt");
        Set<String> all = new java.util.HashSet<>();
        int rx = x(11, 141), ry = y(11, -25);
        for (; all.isEmpty(); rx++) {
            if (rx > x(11, 153)) { rx = x(11, 141); ry++; }
            if (list.covers(15, rx * 16 + 8, ry * 16 + 8)) TileSeams.seamNeighbours(11, rx, ry, (z, x, y) -> all.add(z + "/" + x + "/" + y));
        }
        int zoom = 15, reference = --rx, below = ry, tx = rx * 16 + 8, ty = ry * 16 + 8;
        double shore = longitude(zoom, tx, 127.5);
        ground = (longitude, latitude) -> longitude < shore ? 3 : 0;
        Set<String> missing = ConcurrentHashMap.newKeySet();
        server.createContext("/tiles/", exchange -> {
            String[] name = exchange.getRequestURI().getPath().substring(7).replace(".png", "").split("/");
            byte[] png = TerrariumTileSource.encode(sampled(Integer.parseInt(name[0]), Integer.parseInt(name[1]), Integer.parseInt(name[2]), (longitude, latitude) -> longitude < shore ? COMPOSITE : 0));
            boolean lacking = missing.contains(String.join("/", name));
            exchange.sendResponseHeaders(lacking ? 404 : 200, lacking ? -1 : png.length);
            if (!lacking) exchange.getResponseBody().write(png);
            exchange.close();
        });
        missing.add(all.iterator().next());
        TerrariumTileSource[] made = new TerrariumTileSource[1];
        composite = (z, x, y) -> made[0].mended(z, x, y);
        try (var layer = layer("lidar", true);
             var tiles = new TerrariumTileSource(service.resolve("/tiles/"), temp.resolve("tiles"), true, 16, 4, Duration.ofSeconds(5), List.of(layer), true)
                     .withProcessedCache(temp.resolve("processed"), "pin")) {
            made[0] = tiles;
            assertThrows(MissingTerrainException.class, () -> tiles.mended(11, reference, below));
            assertThrows(MissingTerrainException.class, () -> tiles.tile(zoom, tx, ty));
            assertNothingKept(temp.resolve("processed"));
            missing.clear();
            float[] healed = tiles.tile(zoom, tx, ty);
            assertEquals(3, healed[100 * SIZE + 127], 0.05);
            assertEquals(0, healed[100 * SIZE + 129], 0);
            assertTrue(Files.isRegularFile(temp.resolve("processed").resolve(zoom + "/" + tx + "/" + ty + ".ptile")), "a whole tile is kept again");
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

    /** A tile of the composite with heights by place. */
    private static float[] sampled(int zoom, int x, int y, DoubleBinaryOperator metres) {
        float[] tile = new float[SIZE * SIZE];
        for (int at = 0; at < tile.length; at++) tile[at] = (float) metres.applyAsDouble(longitude(zoom, x, at % SIZE), latitude(zoom, y, at / SIZE));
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
