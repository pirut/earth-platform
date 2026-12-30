package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SwissAlti3dElevationTest {
    /** Before the folder goes: a tile read ahead may still be saved to it. */
    @AfterEach void settle() { GlobeForTests.settle(); }

    @TempDir Path cache;

    @Test void projectionMatchesIndependentLv95Coordinates() {
        double[] out = new double[2];
        SwissAlti3dElevation.project(45.9764131, 7.6586139, out);
        assertEquals(2617049, out[0], 1);
        assertEquals(1091673, out[1], 1);
        SwissAlti3dElevation.project(46.951082877, 7.438632495, out);
        assertEquals(2600000, out[0], .1);
        assertEquals(1200000, out[1], .1);
    }

    @Test void projectedMeshStaysWithinOneCentimetreAtBothSupportedLods() {
        double[] e = new double[65536], n = new double[e.length], exact = new double[2];
        for (int z : new int[]{14, 15}) {
            double world = 256.0 * (1 << z);
            int tx = (int) ((7.6586139 + 180) / 360 * (1 << z));
            int ty = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(45.9764131) / 2)) / Math.PI) / 2 * (1 << z));
            SwissAlti3dElevation.positions(world, tx, ty, e, n);
            for (int j = 0; j < 256; j += 7) for (int i = 0; i < 256; i += 7) {
                SwissAlti3dElevation.project(MercatorTileLayer.latitude(world, ty * 256.0 + j + .5),
                        (tx * 256.0 + i + .5) / world * 360 - 180, exact);
                assertEquals(exact[0], e[j * 256 + i], .01);
                assertEquals(exact[1], n[j * 256 + i], .01);
            }
        }
    }

    @Test void manifestUsesPublishedEditionAndDoesNotFadeInternalSeams() {
        assertTrue(SwissAlti3dElevation.name(SwissAlti3dElevation.file(2617, 1091))
                .endsWith("_2617-1091_2_2056_5728.tif"));
        assertEquals(1, SwissAlti3dElevation.coverageWeight(2617000, 1091500), 0);
        assertEquals(0, SwissAlti3dElevation.coverageWeight(0, 0), 0);
        boolean foundEdge = false;
        for (int n = 1070; n < 1310 && !foundEdge; n++) for (int e = 2480; e < 2840; e++) {
            if (SwissTiles.year(e, n) == 0 || SwissTiles.year(e - 1, n) != 0) continue;
            double near = SwissAlti3dElevation.coverageWeight(e * 1000 + 1, n * 1000 + 500);
            double halfway = SwissAlti3dElevation.coverageWeight(e * 1000 + 120, n * 1000 + 500);
            double inside = SwissAlti3dElevation.coverageWeight(e * 1000 + 300, n * 1000 + 500);
            assertTrue(near < halfway && halfway < inside);
            assertEquals(.5, halfway, 1e-10);
            foundEdge = true;
            break;
        }
        assertTrue(foundEdge);
    }

    @Test void rangesCrossSourceSeamsAndReplayExactlyOffline() throws Exception {
        verifyRanges(15);
        verifyRanges(14);
    }

    private void verifyRanges(int z) throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            requests.incrementAndGet();
            String path = ex.getRequestURI().getPath();
            String[] parts = path.substring(path.lastIndexOf('/') + 1).split("_");
            String[] km = parts[2].split("-");
            byte[] bytes = cog(Integer.parseInt(km[0]), Integer.parseInt(km[1]));
            String[] span = ex.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int start = Integer.parseInt(span[0]), end = Math.min(bytes.length - 1, Integer.parseInt(span[1]));
            ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + bytes.length);
            ex.sendResponseHeaders(206, end - start + 1);
            ex.getResponseBody().write(bytes, start, end - start + 1);
            ex.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        int tx = (int) ((7.6586139 + 180) / 360 * (1 << z));
        int ty = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(45.9764131) / 2)) / Math.PI) / 2 * (1 << z));
        Path zoomCache = cache.resolve(Integer.toString(z));
        float[] online = new float[65536]; Arrays.fill(online, 1200);
        try (var layer = new SwissAlti3dElevation(base, zoomCache, true, 4, 2, Duration.ofSeconds(5))) {
            Object plan = layer.plan(z, tx, ty);
            layer.refine(z, tx, ty, online, plan);
            float[] sea = new float[65536]; layer.refine(z, tx, ty, sea, plan);
            assertArrayEquals(new float[65536], sea);
            double world = 256.0 * (1 << z);
            double[] xy = new double[2];
            for (int j = 0; j < 256; j += 7) for (int i = 0; i < 256; i += 7) {
                SwissAlti3dElevation.project(MercatorTileLayer.latitude(world, ty * 256.0 + j + .5),
                        (tx * 256.0 + i + .5) / world * 360 - 180, xy);
                if (xy[0] > 2617205 && xy[0] < 2617295) {
                    assertEquals(1200, online[j * 256 + i], 0, "no-data stays composite");
                } else if (xy[0] < 2617195 || xy[0] > 2617305) {
                    assertEquals(2000 + (xy[0] - 2617000) * .02 + (xy[1] - 1091000) * .03,
                            online[j * 256 + i], .002, "pixel " + i + "," + j);
                }
            }
            assertTrue(requests.get() < 100, "bounded range requests: " + requests);
            int before = requests.get();
            layer.refine(9, 0, 0, sea);
            assertEquals(before, requests.get());
        } finally { server.stop(0); }
        float[] offline = new float[65536]; Arrays.fill(offline, 1200);
        try (var layer = new SwissAlti3dElevation(base, zoomCache, false, 1, 1, Duration.ofSeconds(1))) {
            layer.refine(z, tx, ty, offline);
            assertArrayEquals(online, offline);
        }
    }

    @Test void regionalOverviewPreservesRidgeAndRejectsChangedFileOffsets() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var edition = new java.util.concurrent.atomic.AtomicReference<>("replaced");
        float[] baseline = new float[65536];
        Arrays.fill(baseline, 4300);
        byte[] png = TerrariumTileSource.encode(baseline);
        server.createContext("/tiles/", ex -> {
            ex.sendResponseHeaders(200, png.length);
            ex.getResponseBody().write(png);
            ex.close();
        });
        byte[] data = cog(2617, 1091);
        var bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        // Scale the test raster to 10 m and centre it over the ridge.
        bytes.position(512);
        bytes.putDouble(10).putDouble(10);
        bytes.position(560);
        bytes.putDouble(2614500).putDouble(1094000);
        for (int i = 1024; i < data.length; i += 4) bytes.putFloat(i, 4450);
        server.createContext("/ch.swisstopo.swissaltiregio/", ex -> {
            String[] span = ex.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int start = Integer.parseInt(span[0]), end = Math.min(data.length - 1, Integer.parseInt(span[1]));
            ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            ex.getResponseHeaders().set("ETag", edition.get());
            ex.sendResponseHeaders(206, end - start + 1);
            ex.getResponseBody().write(data, start, end - start + 1);
            ex.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try {
            int x = (int) ((7.6586139 + 180) / 360 * 8192);
            int y = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(45.9764131) / 2)) / Math.PI) * 4096);
            Path processed = cache.resolve("processed");
            Path saved = processed.resolve("13/" + x + "/" + y + ".ptile");
            // A temporary edition mismatch must leave the global grid available, without
            // writing it as a successful survey result under the same cache identity.
            for (boolean restored : new boolean[]{false, true}) {
                if (restored) edition.set(SwissAlti3dElevation.REGIONAL_ETAG);
                try (var layer = new SwissAlti3dElevation(base, cache, true, 4, 2, Duration.ofSeconds(5));
                     var tiles = new TerrariumTileSource(base.resolve("tiles/"), cache.resolve("raw"), true,
                             16, 2, Duration.ofSeconds(5), java.util.List.of(layer), true)
                             .withProcessedCache(processed, layer.id())) {
                    assertEquals(restored ? 4450 : 4300, tiles.tile(13, x, y)[128 * 256 + 128], .01);
                    assertEquals(restored, java.nio.file.Files.exists(saved));
                    // A field reads nine tiles, including ones already in the memory cache.
                    // A fast-key field saved on the first pass would mask the restored data.
                    int tx = x / 2, ty = y / 2;
                    Path fields = cache.resolve("fields");
                    var ground = new BareEarth(tiles, (lat, lon) -> WorldCoverSource.BUILT_UP,
                            8, 8, fields, null, layer.id());
                    ground.field(tx, ty);
                    assertEquals(restored, java.nio.file.Files.exists(fields.resolve("12/" + tx + "/" + ty + ".field")));
                    var drainage = new Drainage(tiles, null, 8, cache.resolve("drainage"), layer.id());
                    double lat = 45.9764, lon = 7.6586;
                    drainage.links(lat, lon, lat, lon, (a, b, c, d, area) -> {});
                    assertEquals(restored, java.nio.file.Files.exists(cache.resolve("drainage/" + x / 8 + "/" + y / 8 + ".drain")));
                }
            }
        } finally { server.stop(0); }
    }

    /** The strict ETag rule is the building height reader's alone: here such a reply still just drops the layer. */
    @Test void aWeakOrAbsentETagLeavesTheGlobalHeights() throws Exception {
        float[] baseline = new float[65536];
        Arrays.fill(baseline, 4300);
        byte[] png = TerrariumTileSource.encode(baseline);
        byte[] data = cog(2617, 1091);
        for (String tag : new String[] {"W/" + SwissAlti3dElevation.REGIONAL_ETAG, null}) {
            AtomicInteger requests = new AtomicInteger();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/tiles/", ex -> {
                ex.sendResponseHeaders(200, png.length);
                ex.getResponseBody().write(png);
                ex.close();
            });
            server.createContext("/ch.swisstopo.swissaltiregio/", ex -> {
                requests.incrementAndGet();
                String[] span = ex.getRequestHeaders().getFirst("Range").substring(6).split("-");
                int start = Integer.parseInt(span[0]), end = Math.min(data.length - 1, Integer.parseInt(span[1]));
                ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
                if (tag != null) ex.getResponseHeaders().set("ETag", tag);
                ex.sendResponseHeaders(206, end - start + 1);
                ex.getResponseBody().write(data, start, end - start + 1);
                ex.close();
            });
            server.start();
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            int x = (int) ((7.6586139 + 180) / 360 * 8192);
            int y = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(45.9764131) / 2)) / Math.PI) * 4096);
            Path own = cache.resolve(tag == null ? "absent" : "weak");
            try (var layer = new SwissAlti3dElevation(base, own, true, 4, 2, Duration.ofSeconds(5));
                 var tiles = new TerrariumTileSource(base.resolve("tiles/"), own.resolve("raw"), true,
                         16, 2, Duration.ofSeconds(5), java.util.List.of(layer), true)) {
                assertEquals(4300, tiles.tile(13, x, y)[128 * 256 + 128], .01, String.valueOf(tag));
                assertEquals(1, requests.get(), "not asked again: " + tag);
            } finally { server.stop(0); }
        }
    }

    @Test void editionMismatchSuppressesTransfersButPreservesDiskHitsUntilReopened() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        var edition = new java.util.concurrent.atomic.AtomicReference<>(SwissAlti3dElevation.REGIONAL_ETAG);
        byte[] data = cog(2617, 1091);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            requests.incrementAndGet();
            String[] span = ex.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int start = Integer.parseInt(span[0]), end = Math.min(data.length - 1, Integer.parseInt(span[1]));
            ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            ex.getResponseHeaders().set("ETag", edition.get());
            ex.sendResponseHeaders(206, end - start + 1);
            ex.getResponseBody().write(data, start, end - start + 1);
            ex.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try {
            // Seed a header and block, then reopen so the later hits must come from disk.
            try (var files = pinnedCogs(base)) {
                assertEquals(2005, readCog(files, 0), .001);
            }
            edition.set("replaced");
            try (var files = pinnedCogs(base)) {
                int before = requests.get();
                assertThrows(RangeFiles.EditionChanged.class, () -> readCog(files, 1));
                assertEquals(before + 1, requests.get(), "the mismatch must not be retried");
                edition.set(SwissAlti3dElevation.REGIONAL_ETAG);
                assertThrows(RangeFiles.EditionChanged.class, () -> readCog(files, 1));
                assertThrows(RangeFiles.EditionChanged.class, () -> readCog(files, 2));
                assertEquals(2005, readCog(files, 0), .001);
                assertTrue(files.stats().diskHits() >= 2, "cached header and block remain readable");
                assertEquals(before + 1, requests.get(), "later uncached reads stay suppressed this session");
            }
            int before = requests.get();
            try (var files = pinnedCogs(base)) {
                assertEquals(2005, readCog(files, 1), .001);
                assertTrue(requests.get() > before, "reopening retries the restored edition");
            }
        } finally { server.stop(0); }
    }

    private FloatCogs pinnedCogs(URI base) throws Exception {
        return new FloatCogs("regional test", "test", "test-swiss-io", base, id -> id + ".tif",
                -9999f, cache.resolve("pinned"), true, 1, 1, Duration.ofSeconds(5),
                0, SwissAlti3dElevation.REGIONAL_ETAG);
    }

    private static double readCog(FloatCogs files, int id) {
        var reader = files.reader();
        var grid = reader.grid(id, 0, 2617100, 1091100);
        assertNotNull(grid);
        reader.wantMetres(grid, 2617100, 1091100);
        reader.load();
        return reader.metres(grid, 2617100, 1091100);
    }

    @Test void regionalNoDataAndInvalidHeightsKeepCompositeAndExactZero() throws Exception {
        var raster = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            byte[] data = raster.get();
            String[] span = ex.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int start = Integer.parseInt(span[0]), end = Math.min(data.length - 1, Integer.parseInt(span[1]));
            ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            ex.getResponseHeaders().set("ETag", SwissAlti3dElevation.REGIONAL_ETAG);
            ex.sendResponseHeaders(206, end - start + 1);
            ex.getResponseBody().write(data, start, end - start + 1);
            ex.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        int x = (int) ((7.6586139 + 180) / 360 * 8192);
        int y = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(45.9764131) / 2)) / Math.PI) * 4096);
        double[] east = new double[65536], north = new double[65536];
        SwissAlti3dElevation.positions(256.0 * 8192, x, y, east, north);
        try {
            for (float invalid : new float[]{3.4e38f, Float.NaN, Float.POSITIVE_INFINITY, 20000, -20000}) {
                byte[] data = cog(2617, 1091);
                ByteBuffer bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                bytes.position(512); bytes.putDouble(10).putDouble(10);
                bytes.position(560); bytes.putDouble(2614500).putDouble(1094000);
                // A missing/corrupt band through the ridge, surrounded by valid heights.
                for (int row = 0; row < 512; row++) for (int col = 0; col < 512; col++) {
                    double e = 2614500 + (col + .5) * 10;
                    bytes.putFloat(1024 + (row * 512 + col) * 4, e >= 2616800 && e < 2617300 ? invalid : 4450);
                }
                raster.set(data);
                try (var layer = new SwissAlti3dElevation(base, null, true, 4, 2, Duration.ofSeconds(5))) {
                    Object plan = layer.plan(13, x, y);
                    float[] tile = new float[65536]; Arrays.fill(tile, 4300);
                    layer.refine(13, x, y, tile, plan);
                    int missing = 0, valid = 0;
                    for (int i = 0; i < tile.length; i += 13) {
                        if (SwissAlti3dElevation.coverageWeight(east[i], north[i]) != 1) continue;
                        if (east[i] > 2616820 && east[i] < 2617280) {
                            assertEquals(4300, tile[i], 0, "invalid regional data stays composite: " + invalid);
                            missing++;
                        } else if (east[i] < 2616780 || east[i] > 2617320) {
                            assertEquals(4450, tile[i], .01, "valid regional heights still refine");
                            valid++;
                        }
                    }
                    assertTrue(missing > 0 && valid > 0);
                    float[] sea = new float[65536];
                    layer.refine(13, x, y, sea, plan);
                    assertArrayEquals(new float[65536], sea, "exact zero retains its open-sea convention");
                }
            }
        } finally { server.stop(0); }
    }

    /** Small uncompressed float COG with real projected pixel centres and a 4 m overview. */
    private static byte[] cog(int east, int north) {
        int ifdSize = 2 + 13 * 12 + 4, extras = 512, data = 1024;
        int fullBytes = 512 * 512 * 4, smallBytes = 256 * 256 * 4;
        ByteBuffer b = ByteBuffer.allocate(data + fullBytes + smallBytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        for (int l = 0; l < 2; l++) {
            int block = l == 0 ? 512 : 256, width = l == 0 ? 500 : 250;
            int[][] tags = {{256,4,1,width},{257,4,1,width},{258,3,1,32},{259,3,1,1},
                    {277,3,1,1},{322,4,1,block},{323,4,1,block},
                    {324,4,1,l == 0 ? data : data + fullBytes},
                    {325,4,1,l == 0 ? fullBytes : smallBytes},{339,3,1,3},
                    {33550,12,3,extras},{33922,12,6,extras + 24},{317,3,1,1}};
            b.position(8 + l * ifdSize); b.putShort((short) tags.length);
            for (int[] t : tags) b.putShort((short) t[0]).putShort((short) t[1]).putInt(t[2]).putInt(t[3]);
            b.putInt(l == 0 ? 8 + ifdSize : 0);
            b.position(l == 0 ? data : data + fullBytes);
            for (int r = 0; r < block; r++) for (int c = 0; c < block; c++) {
                double x = east * 1000.0 + (c + .5) * 1000 / width;
                double y = (north + 1) * 1000.0 - (r + .5) * 1000 / width;
                b.putFloat(x >= 2617200 && x < 2617300 ? -9999f
                        : (float) (2000 + (x - 2617000) * .02 + (y - 1091000) * .03));
            }
        }
        b.position(extras); b.putDouble(2).putDouble(2).putDouble(0);
        b.putDouble(0).putDouble(0).putDouble(0).putDouble(east * 1000.0).putDouble((north + 1) * 1000.0).putDouble(0);
        return b.array();
    }
}
