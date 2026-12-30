package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

class CitySourceTest {
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_CITY_TEST", matches = ".+")
    void realCityCentres() {
        Path world = Path.of(System.getenv("EARTH_CITY_TEST"));
        for (double[] place : List.of(new double[]{40.7484, -73.9857}, new double[]{35.6595, 139.7005},
                new double[]{48.854, 2.34}, new double[]{-33.868, 151.21}, new double[]{26.7135, -80.052},
                new double[]{25.1972, 55.2744})) {
            for (GlobeProjection grid : List.of(new MercatorGrid(1 / Math.cos(Math.toRadians(place[0]))),
                    GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1))) {
                var source = new CitySource(world, grid, true);
                double[] centre = grid.toBlock(place[0], place[1]);
                int x = (int) centre[0] - 128, z = (int) centre[1] - 128;
                var features = source.query(x, z, 256);
                int max = features.buildings().stream().mapToInt(CitySource.Building::height).max().orElse(0);
                System.out.printf("%s %.4f, %.4f: %d footprints, %d segments, tallest %d m%n", grid.id(),
                        place[0], place[1], features.buildings().size(), features.roads().size(), max);
                assertFalse(features.buildings().isEmpty());
                assertFalse(features.roads().isEmpty());
                if (place[0] == 40.7484) assertTrue(max >= 350);
                if (place[0] == 25.1972) assertTrue(max >= 800);
                var reloaded = new CitySource(world, grid, false).query(x, z, 256);
                assertEquals(features.roads(), reloaded.roads());
                assertEquals(features.buildings().stream().map(CitySource.Building::id).toList(),
                        reloaded.buildings().stream().map(CitySource.Building::id).toList());
            }
        }
    }

    @Test void holesPartsAndUndergroundRoads() throws Exception {
        byte[] bytes = CityFixture.building(120, new int[]{0,0, 40,0, 40,40, 0,40},
                new int[]{10,10, 10,20, 20,20, 20,10}, new int[]{60,60, 70,60, 70,80, 60,80});
        var tile = CityTile.read(bytes);
        assertEquals(2, tile.buildings.size());
        assertEquals(2, tile.buildings.getFirst().rings().size());
        assertEquals(1, tile.buildings.getLast().rings().size());
        assertThrows(IOException.class, () -> CityTile.read(Arrays.copyOf(bytes, bytes.length - 1)));
        assertTrue(CityTile.read(CityFixture.road("tunnel", "primary")).roads.isEmpty());
        assertTrue(CityTile.read(CityFixture.road("", "ferry")).roads.isEmpty());
        var road = CityTile.read(CityFixture.road("bridge", "primary")).roads.getFirst();
        assertTrue(road.bridge());
        assertArrayEquals(new int[]{70,64, -50,104}, road.line());
    }

    @Test void fourClippedQuartersGiveOneFootprintFromEveryDirection(@TempDir Path world) throws Exception {
        for (int x = -1; x <= 0; x++) for (int z = -1; z <= 0; z++) {
            int left = x < 0 ? 4016 : -8, right = x < 0 ? 4104 : 80;
            int north = z < 0 ? 4016 : -8, south = z < 0 ? 4104 : 80;
            CityFixture.write(world, 8192+x, 8192+z, CityFixture.building(85,
                    new int[]{left,north, right,north, right,south, left,south}));
        }
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        var joined = source.query(-36,-36,72).buildings();
        assertEquals(1, joined.size());
        for (int x : new int[]{-25,20}) for (int z : new int[]{-25,20}) {
            var part = source.query(x,z,4).buildings().getFirst();
            assertEquals(joined.getFirst().id(), part.id());
            assertEquals(85, part.height());
            assertTrue(Arrays.stream(part.rings().getFirst()).min().orElseThrow() < -45);
            assertTrue(Arrays.stream(part.rings().getFirst()).max().orElseThrow() > 45);
        }
    }

    @Test void globeWrapIsLocalAndDymaxionCutDoesNotDrawASpanningRoad(@TempDir Path world) throws Exception {
        // Both copies of a street crossing the antimeridian should be locally continuous.
        CityFixture.write(world,16383,8192, CityFixture.road("","minor",4048,200,4144,200));
        CityFixture.write(world,0,8192, CityFixture.road("","minor",-48,200,48,200));
        int edge = (int)(MercatorGrid.UNIT.worldWidthBlocks()/2);
        var mercator = new CitySource(world,MercatorGrid.UNIT,false);
        for (int x : new int[]{edge,-edge}) {
            var roads = mercator.query(x-8,115,16).roads();
            assertEquals(1,roads.size());
            assertTrue(Math.abs(roads.getFirst().x()-x) < 31);
            assertTrue(Math.abs(roads.getFirst().endX()-x) < 31);
        }
        // Tile 31/7800 straddles a cut through the Pacific in the BTE net.
        CityFixture.write(world,31,7800, CityFixture.road("","primary",410,2048,3686,2048));
        var grid = new BteDymaxionProjection(1);
        double[] west = grid.toBlock(8.570157714682571,31.1*360/16384-180);
        double[] east = grid.toBlock(8.570157714682571,31.9*360/16384-180);
        assertTrue(Math.hypot(east[0]-west[0],east[1]-west[1]) > 100000);
        var dymaxion = new CitySource(world,grid,false);
        assertTrue(dymaxion.query((int)west[0]-8,(int)west[1]-8,16).roads().isEmpty());
    }

    @Test void bentBuildingStitchesThroughTheMiddleTile(@TempDir Path world) throws Exception {
        CityFixture.write(world,8191,8191,CityFixture.building(28,
                new int[]{3896,3896, 4160,3896, 4160,3956, 3896,3956}));
        CityFixture.write(world,8192,8191,CityFixture.building(28,
                new int[]{-64,3896, 200,3896, 200,4160, 140,4160, 140,3956, -64,3956}));
        CityFixture.write(world,8192,8192,CityFixture.building(28,
                new int[]{140,-64, 200,-64, 200,200, 140,200}));
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        long id = source.query(-100,-100,8).buildings().getFirst().id();
        assertEquals(id, source.query(92,-100,8).buildings().getFirst().id());
        assertEquals(id, source.query(92,92,8).buildings().getFirst().id());
    }

    @Test void bridgeInOverlapKeepsOneRealAbutment(@TempDir Path world) throws Exception {
        for (int dx : new int[]{0,4096}) {
            CityFixture.write(world,8192-dx/4096,8192, CityFixture.road("bridge","primary",dx-10,200,dx+48,200));
        }
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        var roads = source.query(-5,115,16).roads();
        assertEquals(1,roads.size());
        assertEquals(0,roads.getFirst().before());
        assertEquals(0,roads.getFirst().after());
        assertEquals(roads,source.query(20,115,4).roads());
    }

    @Test void narrowPolarOverlapIncludesRoadAcrossSeam(@TempDir Path world) throws Exception {
        var grid = new MercatorGrid(6);
        int ty = 2300;
        int z = (int)Math.floor((ty + .5 - 8192) * grid.worldWidthBlocks() / CityTiles.SIDE);
        CityFixture.write(world,8191,ty, CityFixture.road("","motorway",4026,1600,4026,2400));
        CityFixture.write(world,8192,ty, new byte[0]);
        var roads = new CitySource(world,grid,false).query(1,z,4).roads();
        assertEquals(1,roads.size());
        assertTrue(roads.getFirst().x() < -6);
    }

    @Test void retiredEditionRefreshesOnceAndSlowdownsDoNotPoisonTheHost(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        var versions = new AtomicInteger();
        var replies = new AtomicInteger();
        server.createContext("/planet/", request -> {
            String path = request.getRequestURI().getPath();
            int status = 200;
            byte[] answer = {};
            if (path.endsWith("latest")) {
                answer = ("/planet/2026010" + versions.incrementAndGet() + "_000000_pt/").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            } else if (path.contains("20260101")) status = 410;
            else if (path.endsWith("2.pbf")) status = 500;
            else if (path.endsWith("3.pbf")) status = 404;
            else {
                status = switch (replies.incrementAndGet()) { case 1 -> 429; case 2 -> 503; default -> 200; };
                request.getResponseHeaders().add("Retry-After", "1");
                if (status == 200) answer = CityFixture.road("", "primary");
            }
            request.sendResponseHeaders(status, answer.length);
            try (var out = request.getResponseBody()) { out.write(answer); }
        });
        server.start();
        try {
            var tiles = new CityTiles(cache,uri,true);
            assertEquals("20260102_000000_pt", tiles.at(1,1).edition());
            assertEquals(3, replies.get());
            String notice = java.nio.file.Files.readString(cache.resolve("NOTICE.txt"));
            assertTrue(notice.contains(CitySource.CREDIT));
            assertTrue(notice.contains("https://opendatacommons.org/licenses/odbl/1-0/"));
            for (int y : new int[]{2,3}) for (int i=0; i<4; i++) {
                assertThrows(MissingTerrainException.class, () -> tiles.at(1,y));
                assertFalse(HostBackoff.isDown(uri));
            }
            assertEquals(2, versions.get());
            assertFalse(java.nio.file.Files.exists(cache.resolve("1/3.mvt.gz")));
        } finally {
            server.stop(0);
            HostBackoff.clear(uri);
        }
    }

    @Test void failedEditionLookupDoesNotSuppressTheNextRetry(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        var versions = new AtomicInteger();
        server.createContext("/planet/", request -> {
            String path = request.getRequestURI().getPath();
            int code = path.contains("20260101") ? 404 : 200;
            byte[] data = {};
            if (path.endsWith("latest")) {
                int n = versions.incrementAndGet();
                if (n == 2) code = 500;
                else data = ("/planet/2026010" + n + "_000000_pt/").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            } else if (code == 200) data = CityFixture.road("", "minor");
            request.sendResponseHeaders(code,data.length);
            try (var out = request.getResponseBody()) { out.write(data); }
        });
        server.start();
        try {
            var tiles = new CityTiles(cache,uri,true);
            assertThrows(MissingTerrainException.class, () -> tiles.at(1,1));
            assertEquals("20260103_000000_pt",tiles.at(1,1).edition());
            assertEquals(3,versions.get());
        } finally {
            server.stop(0);
            HostBackoff.clear(uri);
        }
    }

    @Test void corruptResponseIsRetriedAndOnlyGoodDataIsFrozen(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var count = new AtomicInteger();
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        server.createContext("/planet/", request -> {
            byte[] answer = request.getRequestURI().getPath().endsWith("latest")
                    ? "/planet/20260102_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    : count.incrementAndGet() == 1 ? new byte[]{26,45} : CityFixture.road("bridge", "minor");
            request.sendResponseHeaders(200, answer.length);
            try (var out = request.getResponseBody()) { out.write(answer); }
        });
        server.start();
        try {
            CityTiles tiles = new CityTiles(cache, uri, true);
            assertThrows(MissingTerrainException.class, () -> tiles.at(5,7));
            assertEquals(1, tiles.at(5,7).tile().roads.size());
            assertEquals(2, count.get());
            Path file = cache.resolve("5/7.mvt.gz");
            var bytes = java.nio.file.Files.readAllBytes(file);
            java.nio.file.Files.write(file,Arrays.copyOf(bytes, bytes.length - 6));
            assertThrows(MissingTerrainException.class, () -> new CityTiles(cache,uri,false).at(5,7));
            assertEquals(1,new CityTiles(cache,uri,true).at(5,7).tile().roads.size());
            assertEquals(3,count.get());
        } finally {
            server.stop(0);
        }
        var snapshot = new CityTiles(cache, uri, false).at(5,7);
        assertEquals("20260102_000000_pt", snapshot.edition());
        assertTrue(snapshot.tile().roads.getFirst().bridge());
    }

    @Test void aTileBrokenOffOnTheWayIsAskedForAgain(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var count = new AtomicInteger();
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        server.createContext("/planet/", request -> {
            boolean latest = request.getRequestURI().getPath().endsWith("latest");
            byte[] answer = latest ? "/planet/20260102_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8) : CityFixture.road("", "minor");
            request.sendResponseHeaders(200, answer.length);
            if (!latest && count.incrementAndGet() % 4 != 3) {
                request.getResponseBody().write(answer, 0, answer.length / 2);
                request.close();
                return;
            }
            try (var out = request.getResponseBody()) { out.write(answer); }
        });
        server.start();
        try {
            assertEquals(1, new CityTiles(cache, uri, true).at(5,7).tile().roads.size());
            assertEquals(3, count.get());
        } finally {
            server.stop(0);
            HostBackoff.clear(uri);
        }
    }

    /** The city host is asked for little: its one connection timing out on a full line is no outage. Takes its 12 s. */
    @Test void aConnectionThatDoesNotOpenIsTriedAgain(@TempDir Path cache) throws Exception {
        URI other = URI.create("https://other.example/tile");
        try (var server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
             var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var uri = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/planet/");
            // With its queue full, whoever connects next hears nothing.
            var queued = new java.util.ArrayList<java.net.Socket>();
            for (int i = 0; i < 4; i++) {
                var socket = new java.net.Socket();
                queued.add(socket);
                try { socket.connect(server.getLocalSocketAddress(), 200); } catch (java.net.SocketTimeoutException full) { break; }
            }
            try {
                var tile = threads.submit(() -> new CityTiles(cache, uri, true).at(5,7));
                for (int i = 0; i < 123; i++) { Thread.sleep(100); HostBackoff.heard(other); }
                threads.submit(() -> {
                    while (true) {
                        var socket = server.accept();
                        threads.submit(() -> { serve(socket); return null; });
                    }
                });
                assertEquals(1, tile.get(20, java.util.concurrent.TimeUnit.SECONDS).tile().roads.size());
            } finally {
                for (var socket : queued) socket.close();
                server.close();
                HostBackoff.clear(uri);
                HostBackoff.clear(other);
            }
        }
    }

    /** One request to a connection. */
    private static void serve(java.net.Socket socket) throws IOException {
        try (socket) {
            var in = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
            String first = in.readLine();
            if (first == null) return;
            for (String line = in.readLine(); line != null && !line.isEmpty(); ) line = in.readLine();
            byte[] answer = first.contains("latest") ? "/planet/20260102_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8) : CityFixture.road("", "minor");
            var out = socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: " + answer.length + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(answer);
        }
    }

    /** The tries for a tile are bounded in time, but the catalogue read before it takes nothing from them. */
    @Test void aCityTileTakesNoLongerThanItsBudget(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        var count = new AtomicInteger();
        byte[] tile = CityFixture.road("", "minor");
        // 0: no reply to the tile. 1: a body that stops. 2: a tile that trickles for ever. 3 and 4: as 0, and a tile that takes 6.5 s,
        // after an edition that takes 2 and 3.5 s.
        var kind = new AtomicInteger();
        server.createContext("/planet/", request -> {
            boolean latest = request.getRequestURI().getPath().endsWith("latest");
            byte[] edition = "/planet/20260102_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (request) {
                if (!latest) count.incrementAndGet();
                if (!latest && kind.get() % 3 == 0) Thread.sleep(3000);
                request.sendResponseHeaders(200, latest ? edition.length : kind.get() == 4 ? tile.length : 100_000);
                var out = request.getResponseBody();
                if (latest) {
                    for (byte b : edition) { out.write(b); out.flush(); if (kind.get() >= 3) Thread.sleep((kind.get() == 3 ? 2000 : 3500) / edition.length); }
                    out.close();
                    return;
                }
                if (kind.get() == 4) {
                    for (int i = 0; i < 30; i++) { out.write(tile, i, 1); out.flush(); Thread.sleep(217); }
                    out.write(tile, 30, tile.length - 30);
                    out.close();
                    return;
                }
                out.write(new byte[100]);
                out.flush();
                if (kind.get() == 1) Thread.sleep(3000);
                for (int i = 0; i < 400; i++) { out.write(0); out.flush(); Thread.sleep(50); }
            } catch (InterruptedException stopped) { throw new IOException(stopped); }
        });
        server.start();
        // The timeout here is 0.8 s for the real 12, so 8.8 s for a file. A third try would take 1.8 s more.
        try {
            int[] tries = {2, 2, 1, 2, 1};
            long[] least = {1900, 1900, 8000, 3700, 9000}, most = {3800, 3800, 14000, 5800, 20000};
            for (int k = 0; k < 5; k++) {
                kind.set(k);
                count.set(0);
                HostBackoff.clear(uri);
                var tiles = new CityTiles(cache, uri, true, false, java.time.Duration.ofMillis(800));
                long start = System.nanoTime();
                MissingTerrainException failed = null;
                if (k == 4) assertEquals(1, tiles.at(5,7).tile().roads.size());
                else failed = assertThrows(MissingTerrainException.class, () -> tiles.at(5,7));
                long took = (System.nanoTime() - start) / 1_000_000;
                assertEquals(tries[k], count.get(), "tries of kind " + k);
                assertTrue(took >= least[k] && took < most[k], "kind " + k + " took " + took + " ms");
                if (k == 1 || k == 2) assertTrue(failed.getMessage().endsWith("City tile response stalled"), failed.getMessage());
            }
        } finally {
            server.stop(0);
            HostBackoff.clear(uri);
        }
    }

    @Test void aReplyThatBeganSaysTheCityHostIsUp(@TempDir Path cache) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        var down = new java.util.concurrent.atomic.AtomicBoolean();
        server.createContext("/planet/", request -> {
            boolean latest = request.getRequestURI().getPath().endsWith("latest");
            byte[] answer = latest ? "/planet/20260102_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8) : CityFixture.road("", "minor");
            try (var out = request.getResponseBody()) {
                if (!latest) Thread.sleep(20);
                long begun = HostBackoff.clock();
                if (!latest) Thread.sleep(1000);
                request.sendResponseHeaders(200, answer.length);
                out.flush();
                if (!latest) {
                    Thread.sleep(800);
                    HostBackoff.failed(uri, "Cities", new java.net.http.HttpConnectTimeoutException("another's"), begun);
                    down.set(HostBackoff.isDown(uri));
                }
                out.write(answer);
            } catch (InterruptedException stopped) { throw new IOException(stopped); }
        });
        server.start();
        try {
            assertEquals(1, new CityTiles(cache, uri, true).at(5,7).tile().roads.size());
            assertFalse(down.get());
        } finally {
            server.stop(0);
            HostBackoff.clear(uri);
        }
    }

    @Test void missingOfflineDataNeverBecomesAnEmptyCity(@TempDir Path world) {
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        assertThrows(MissingTerrainException.class, () -> source.query(0, 0, 16));
        assertThrows(MissingTerrainException.class, () -> source.query(0, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> source.query(0, 0, 1000000));
    }
}
