package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class WorldCoverRowCacheTest {
    @Test void repeatedRowsKeepExactPixelsAcrossOverviewsBoundariesAndThreads() throws Exception {
        byte[] tiff = GlobeTest.syntheticCover();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String range = exchange.getRequestHeaders().getFirst("Range");
            String[] span = range.substring("bytes=".length()).split("-");
            int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
            byte[] body = Arrays.copyOfRange(tiff, from, to + 1);
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
            exchange.sendResponseHeaders(206, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var cover = new WorldCoverSource(base, null, true, 16, 2, Duration.ofSeconds(5))) {
            List<Double> rows = new ArrayList<>(List.of(-90.0, -3.0, -0.0, 0.0, 36.0, 39.0, 90.0));
            for (double pixel : new double[]{2048, 2048.5, 2049, 3071.5, 3072, 35999, 36000}) {
                double latitude = 39 - pixel / 12000;
                rows.add(Math.nextDown(latitude));
                rows.add(latitude);
                rows.add(Math.nextUp(latitude));
            }
            double[] columns = {-180, -120, -119.744, -119.72, -119.701, -117.00001, 180, 240.28};
            // Reverse overview order on the second pass: a row address must be full resolution.
            for (int pass = 0; pass < 2; pass++) for (double latitude : rows) {
                for (int k = 0; k <= WorldCoverSource.MAX_OVERVIEW; k++) {
                    int overview = pass == 0 ? k : WorldCoverSource.MAX_OVERVIEW - k;
                    for (double longitude : columns) {
                        assertEquals(reference(latitude, longitude, overview), cover.code(latitude, longitude, overview),
                                "lat=" + latitude + " lon=" + longitude + " overview=" + overview);
                    }
                }
            }
            assertThrows(IllegalArgumentException.class, () -> cover.code(Double.NaN, -119.72, 0));
            assertThrows(IllegalArgumentException.class, () -> cover.code(90.01, -119.72, 0));
            assertThrows(IllegalArgumentException.class, () -> cover.code(38.8, Double.POSITIVE_INFINITY, 0));
            assertThrows(IllegalArgumentException.class, () -> cover.code(38.8, -119.72, 7));
            // Each worker alternates two distinct rows while sharing the same source.
            try (var pool = Executors.newFixedThreadPool(4)) {
                List<java.util.concurrent.Callable<Void>> work = new ArrayList<>();
                for (int worker = 0; worker < 4; worker++) {
                    final int id = worker;
                    work.add(() -> {
                        for (int k = 0; k < 1000; k++) {
                            double latitude = (k + id) % 2 == 0 ? 39 - 2148.5 / 12000 : 37.5;
                            assertEquals(reference(latitude, -119.72, k % 7), cover.code(latitude, -119.72, k % 7));
                        }
                        return null;
                    });
                }
                for (var result : pool.invokeAll(work)) result.get();
            }
        } finally {
            server.stop(0);
        }
    }

    /** A refused file (403) is not a place without water: what is kept once made waits until the file is had or known to be absent. */
    @Test void waterIsMissingWhileTheServerRefusesAndKnownOnceItAnswers(@org.junit.jupiter.api.io.TempDir java.nio.file.Path cache) throws Exception {
        byte[] tiff = GlobeTest.syntheticCover();
        double latitude = 39 - 2148.5 / 12000, dry = -119.72, wet = -119.70;
        assertEquals(WorldCoverSource.WATER, reference(latitude, wet, 0));
        int[] status = {403};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if (status[0] != 206) exchange.sendResponseHeaders(status[0], -1);
            else {
                String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
                int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
                byte[] body = Arrays.copyOfRange(tiff, from, to + 1);
                exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
                exchange.sendResponseHeaders(206, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try {
            try (var cover = new WorldCoverSource(base, cache.resolve("refused"), true, 16, 2, Duration.ofSeconds(5))) {
                assertEquals(WorldCoverSource.NO_DATA, cover.code(latitude, wet, 0), "as before for all who only look");
                for (int i = 0; i < 2; i++)
                    assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> cover.certainCode(latitude, wet, 0));
            }
            // Refused is remembered for a while in one session; the next one asks again.
            status[0] = 206;
            try (var cover = new WorldCoverSource(base, cache.resolve("refused"), true, 16, 2, Duration.ofSeconds(5))) {
                assertEquals(WorldCoverSource.WATER, cover.certainCode(latitude, wet, 0));
                assertEquals(WorldCoverSource.TREE_COVER, cover.certainCode(latitude, dry, 0));
                assertEquals(WorldCoverSource.NO_DATA, cover.certainCode(37.5, dry, 0), "the map holds nothing off the coast");
            }
            status[0] = 404;
            try (var cover = new WorldCoverSource(base, cache.resolve("absent"), true, 16, 2, Duration.ofSeconds(5))) {
                assertEquals(WorldCoverSource.NO_DATA, cover.certainCode(latitude, dry, 0), "no file is an answer: open sea");
            }
        } finally { server.stop(0); }
    }

    /**
     * Without a cache folder, or with one that takes no marker, a refusal is no absent file and an absent file no refusal; and no
     * thread keeps what a refusal gave it: all get the same once the server answers.
     */
    @Test void refusedAndAbsentAreToldApartWithoutAMarker(@org.junit.jupiter.api.io.TempDir java.nio.file.Path cache) throws Exception {
        byte[] tiff = GlobeTest.syntheticCover();
        double latitude = 39 - 2148.5 / 12000, wet = -119.70;
        int[] status = {403};
        var asked = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            if (status[0] != 206) exchange.sendResponseHeaders(status[0], -1);
            else {
                String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
                int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
                byte[] body = Arrays.copyOfRange(tiff, from, to + 1);
                exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
                exchange.sendResponseHeaders(206, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        // A folder in the marker's place cannot be written over.
        java.nio.file.Path blocked = cache.resolve("blocked");
        java.nio.file.Files.createDirectories(blocked.resolve(WorldCoverSource.name(36, -120) + ".none").resolve("full"));
        try (var other = Executors.newSingleThreadExecutor()) {
            for (java.nio.file.Path folder : new java.nio.file.Path[] {null, blocked}) {
                status[0] = 403;
                asked.set(0);
                try (var cover = new WorldCoverSource(base, folder, true, 16, 2, Duration.ofSeconds(5))) {
                    for (int i = 0; i < 3; i++) {
                        assertEquals(WorldCoverSource.NO_DATA, cover.code(latitude, wet, 0));
                        assertEquals(WorldCoverSource.NO_DATA, other.submit(() -> cover.code(latitude, wet, 0)).get());
                        assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> cover.certainCode(latitude, wet, 0));
                    }
                    assertEquals(1, asked.get(), "asked once, then left alone until the wait is over");
                    status[0] = 206;
                    cover.forgetRefusals();
                    assertEquals(WorldCoverSource.WATER, cover.certainCode(latitude, wet, 0));
                    assertEquals(WorldCoverSource.WATER, cover.code(latitude, wet, 0));
                    assertEquals(WorldCoverSource.WATER, other.submit(() -> cover.code(latitude, wet, 0)).get(), "another thread remembers no refusal");
                }
                status[0] = 404;
                if (folder != null) java.nio.file.Files.deleteIfExists(folder.resolve(WorldCoverSource.name(36, -120) + ".header"));
                try (var cover = new WorldCoverSource(base, folder, true, 16, 2, Duration.ofSeconds(5))) {
                    assertEquals(WorldCoverSource.NO_DATA, cover.certainCode(latitude, wet, 0), "absent, marker or not");
                }
            }
        } finally { server.stop(0); }
    }

    /** Original coordinate calculation, then the documented pixels of GlobeTest.syntheticCover(). */
    private static int reference(double latitude, double longitude, int overview) {
        longitude = ((longitude + 180) % 360 + 360) % 360 - 180;
        int south = Math.floorDiv((int) Math.floor(latitude), 3) * 3;
        int west = Math.floorDiv((int) Math.floor(longitude), 3) * 3;
        if (south >= 90) south = 87;
        double fx = (longitude - west) * 12000, fy = (south + 3 - latitude) * 12000;
        long last = (36000L >> overview) - 1;
        long px = Math.min(last, Math.min(35999, (long) fx) >> overview);
        long py = Math.min(last, Math.min(35999, Math.max(0, (long) fy)) >> overview);
        if (overview == 6) return WorldCoverSource.GRASSLAND;
        if (overview != 0 || py >> 10 != 2 || px >> 10 != 3) return WorldCoverSource.NO_DATA;
        return (px & 1023) < 512 ? WorldCoverSource.TREE_COVER : WorldCoverSource.WATER;
    }
}
