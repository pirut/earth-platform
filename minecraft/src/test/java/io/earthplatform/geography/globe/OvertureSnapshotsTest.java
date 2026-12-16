package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.OvertureArchive.Tile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.earthplatform.geography.globe.OvertureArchive.Outcome.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OvertureSnapshotsTest {
    private static final String RELEASE = "2026-01-01.0";
    private static final byte[] RAW = "geometry that must never be stored".getBytes(UTF_8);
    private static final Tile DATA_TILE = new Tile(RELEASE, DATA, RAW);
    private static final byte[] BASE = buildings(20);
    private static final URI UNUSED = URI.create("http://127.0.0.1:1/planet/");
    private static final OvertureSnapshots.Archive NO_LOAD = (x, y) -> { throw new AssertionError(); };
    private static final OvertureSnapshots.Matcher NO_MATCH = (tile, ty, data) -> { throw new AssertionError(); };

    @TempDir Path world;

    private static byte[] buildings(int height) {
        return CityFixture.building(height, new int[]{100,100, 200,100, 200,200, 100,200},
                new int[]{400,400, 500,400, 500,500, 400,500});
    }

    private static BuildingDetails sample(String id) {
        return new BuildingDetails(id, "parent", false, "house", "residential", 23, 6,
                "#010203", "brick", "gabled", "#abc123", "tile", 3, List.of("Esri", "OpenStreetMap"));
    }

    private Path maps() { return world.resolve("cities").resolve(CitySource.ID); }
    private Path root() { return world.resolve("cities/overture-buildings-v1"); }
    private Path file(int y) { return root().resolve("5/" + y + ".ovb"); }

    private CityTiles tiles(URI planet, boolean online, OvertureSnapshots.Archive load, OvertureSnapshots.Matcher match) {
        return new CityTiles(maps(), planet, online, true, new OvertureSnapshots(world, online, load, match));
    }

    private CityTiles offline() { return tiles(UNUSED, false, NO_LOAD, NO_MATCH); }

    @Test void freshMapPinsOnlyMatchedOrdinalsAndSurvivesEviction() throws Exception {
        try (var planet = new Planet()) {
            var calls = new AtomicInteger();
            var expected = Map.of(1, sample("building-2"));
            var city = tiles(planet.uri, true, (x, y) -> {
                assertEquals(5, x);
                assertEquals(7, y);
                calls.incrementAndGet();
                return DATA_TILE;
            }, (tile, ty, data) -> {
                assertArrayEquals(RAW, data);
                assertEquals(2, tile.buildings.size());
                return expected;
            });
            var first = city.at(5 + CityTiles.SIDE, 7);
            assertEquals(expected, first.details());
            assertThrows(UnsupportedOperationException.class, () -> first.details().clear());
            assertSame(first, city.at(5, 7));
            assertEquals(BuildingDetails.CREDIT, Files.readString(root().resolve("NOTICE.txt")));
            assertTrue(Files.readString(maps().resolve("NOTICE.txt")).contains(CitySource.CREDIT));
            Path legacy = world.resolve("legacy");
            CityFixture.write(legacy, 5, 7, BASE);
            assertEquals(-1, Files.mismatch(legacy.resolve("cities").resolve(CitySource.ID).resolve("5/7.mvt.gz"),
                    maps().resolve("5/7.mvt.gz")));
            String saved = new String(Files.readAllBytes(file(7)), UTF_8);
            assertFalse(saved.contains(new String(RAW, UTF_8)));
            assertTrue(saved.contains(RELEASE) && saved.contains("OpenStreetMap"));
            for (int y = 10; y < 50; y++) {
                CityFixture.write(world, 5, y, new byte[0]);
                city.at(5, y);
                assertFalse(Files.exists(file(y)));
            }
            var reloaded = city.at(5, 7);
            assertNotSame(first, reloaded);
            assertEquals(expected, reloaded.details());
            assertEquals(expected, offline().at(5, 7).details());
            assertEquals(1, calls.get());
            assertEquals(1, planet.latest.get());
            assertEquals(1, planet.maps.get());
        }
    }

    @Test void encodingUsesOriginalOrdinalOrderAndChecksEdition() throws Exception {
        var entries = new LinkedHashMap<Integer, BuildingDetails>();
        entries.put(1, sample("second"));
        entries.put(0, sample("first"));
        var tile = CityTile.read(BASE, true);
        Path other = world.resolve("copy");
        for (Path target : List.of(world, other)) {
            CityFixture.write(target, 5, 7, BASE);
            var saves = new OvertureSnapshots(target, true, (x, y) -> DATA_TILE,
                    (map, ty, data) -> target.equals(world) ? entries : entries.reversed());
            var city = new CityTiles(target.resolve("cities").resolve(CitySource.ID), UNUSED, true, true, saves);
            assertEquals(entries, city.at(5, 7).details());
        }
        assertEquals(-1, Files.mismatch(file(7), other.resolve(world.relativize(file(7)))));
        var saved = new OvertureSnapshots(world, true, NO_LOAD, NO_MATCH);
        assertThrows(IOException.class, () -> saved.resolve(5, 7, "20260201_000000_pt", BASE, tile, () -> fail("Unexpected probe")));
        assertEquals(entries, offline().at(5, 7).details());
    }

    @Test void offlineMissAndEmptyMapDoNotWriteOrLoad() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        CityFixture.write(world, 5, 8, CityFixture.road("", "minor"));
        assertThrows(MissingTerrainException.class, () -> offline().at(5, 7));
        assertTrue(offline().at(5, 8).details().isEmpty());
        assertTrue(tiles(UNUSED, true, NO_LOAD, NO_MATCH).at(5, 8).details().isEmpty());
        assertTrue(new CityTiles(maps(), UNUSED, false, true).at(5, 7).details().isEmpty());
        assertFalse(Files.exists(root()));
        OvertureFixture.empty(world, 5, 7, BASE);
        assertTrue(offline().at(5, 7).details().isEmpty());
    }

    @Test void mixedDecisionsAndMalformedVerifiedPayloadArePermanent() throws Exception {
        var city = tiles(UNUSED, true, (x, y) -> switch (y) {
            case 7 -> new Tile(RELEASE, EMPTY, new byte[0]);
            case 8 -> new Tile(RELEASE, UNSUPPORTED, new byte[0]);
            case 9 -> new Tile(RELEASE, DATA, new byte[0]);
            default -> DATA_TILE;
        }, (tile, ty, bytes) -> {
            if (bytes.length == 0) throw new IOException("bad MVT");
            return Map.of(0, sample("one"));
        });
        for (int y = 7; y <= 10; y++) {
            CityFixture.write(world, 5, y, BASE);
            var snapshot = city.at(5, y);
            assertEquals(y == 10 ? Map.of(0, sample("one")) : Map.of(), snapshot.details());
            assertEquals(snapshot.details(), offline().at(5, y).details());
            assertTrue(new String(Files.readAllBytes(file(y)), UTF_8).contains(switch (y) {
                case 7 -> "EMPTY";
                case 8, 9 -> "UNSUPPORTED";
                default -> "DATA";
            }));
        }
    }

    @Test void unavailableArchiveAndInterruptedMatchDoNotPinOrRepair() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        var calls = new AtomicInteger();
        var city = tiles(UNUSED, true, (x, y) -> switch (calls.incrementAndGet()) {
            case 1 -> throw new IOException("transport");
            case 2 -> throw new MissingTerrainException("backoff");
            case 3 -> throw new InterruptedException();
            default -> DATA_TILE;
        }, (tile, ty, raw) -> {
            if (calls.get() == 4) Thread.currentThread().interrupt();
            return Map.of(1, sample("ok"));
        });
        for (int i = 1; i <= 4; i++) {
            try {
                assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            } finally {
                assertEquals(i >= 3, Thread.interrupted());
            }
            assertFalse(Files.exists(file(7)));
        }
        Files.createDirectories(root());
        Files.writeString(root().resolve("NOTICE.txt"), "damaged");
        assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
        assertFalse(Files.exists(file(7)));
        assertEquals("damaged", Files.readString(root().resolve("NOTICE.txt")));
        Files.delete(root().resolve("NOTICE.txt"));
        assertEquals(sample("ok"), city.at(5, 7).details().get(1));
        assertEquals(6, calls.get());
    }

    @Test void pinnedBaseRequiresOneIntactGzipMember() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        OvertureFixture.empty(world, 5, 7, BASE);
        Path base = maps().resolve("5/7.mvt.gz");
        byte[] good = Files.readAllBytes(base);
        byte[] badCrc = good.clone();
        badCrc[good.length - 8] ^= 1;
        var joined = new ByteArrayOutputStream();
        joined.write(good);
        try (var empty = new GZIPOutputStream(joined)) { empty.finish(); }

        try (var planet = new Planet()) {
            var city = tiles(planet.uri, true, NO_LOAD, NO_MATCH);
            for (byte[] bad : List.of(Arrays.copyOf(good, good.length + 1), joined.toByteArray(),
                    badCrc, Arrays.copyOf(good, good.length - 1))) {
                Files.write(base, bad);
                var failure = assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
                assertTrue(failure.getMessage().contains(base.toString()));
                assertTrue(failure.getMessage().contains("Restore this file"));
                assertArrayEquals(bad, Files.readAllBytes(base));
            }
            Files.write(base, good);
            assertEquals(2, city.at(5, 7).tile().buildings.size());
            assertEquals(0, planet.latest.get() + planet.maps.get());
        }
    }

    @Test void emptyPinnedBaseStillHasAnEditionAndNeedsNoDetails() throws Exception {
        CityFixture.write(world, 5, 7, new byte[0]);
        var snapshot = offline().at(5, 7);
        assertEquals("20260101_000000_pt", snapshot.edition());
        assertTrue(snapshot.tile().buildings.isEmpty());
        assertTrue(snapshot.details().isEmpty());
    }

    @Test void corruptOrMismatchedSnapshotNeverContactsNetworkOrRepairs() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        OvertureFixture.empty(world, 5, 7, BASE);
        byte[] good = Files.readAllBytes(file(7));
        byte[] badChecksum = good.clone();
        badChecksum[badChecksum.length - 1] ^= 1;
        try (var planet = new Planet()) {
            var city = tiles(planet.uri, true, NO_LOAD, NO_MATCH);
            for (byte[] bad : List.of(Arrays.copyOf(good, good.length - 1), Arrays.copyOf(good, good.length + 1),
                    badChecksum, new byte[0])) {
                Files.write(file(7), bad);
                var failure = assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
                assertTrue(failure.getMessage().contains(file(7).toString()));
                assertArrayEquals(bad, Files.readAllBytes(file(7)));
            }
            Files.write(file(7), good);
            CityFixture.write(world, 5, 8, BASE);
            Files.copy(file(7), file(8));
            assertThrows(MissingTerrainException.class, () -> city.at(5, 8));
            CityFixture.write(world, 5, 7, buildings(21));
            assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            Path base = maps().resolve("5/7.mvt.gz");
            byte[] damaged = Arrays.copyOf(Files.readAllBytes(base), 31);
            Files.write(base, damaged);
            assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            assertArrayEquals(damaged, Files.readAllBytes(base));
            Files.delete(base);
            assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            assertArrayEquals(good, Files.readAllBytes(file(7)));
            assertEquals(0, planet.latest.get() + planet.maps.get());
        }
    }

    @Test void aCachedEditionDoesNotProveConnectivityAfterAnOutage() throws Exception {
        try (var planet = new Planet()) {
            var attempts = new AtomicInteger();
            var city = tiles(planet.uri, true, (x, y) -> {
                planet.response = switch (attempts.incrementAndGet()) {
                    case 1 -> "invalid latest";
                    case 3 -> null;
                    default -> Planet.VERSION;
                };
                return new Tile("", y == 7 ? UNREACHABLE : UNUSABLE, new byte[0]);
            }, NO_MATCH);
            assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            assertFalse(Files.exists(file(7)));
            assertEquals(2, planet.latest.get());
            assertTrue(city.at(5, 7).details().isEmpty());
            assertEquals(3, planet.latest.get());
            CityFixture.write(world, 5, 8, BASE);
            assertThrows(MissingTerrainException.class, () -> city.at(5, 8));
            assertFalse(Files.exists(file(8)));
            assertTrue(city.at(5, 8).details().isEmpty());
            assertEquals(5, planet.latest.get());
            assertEquals(1, planet.maps.get());
            assertTrue(offline().at(5, 7).details().isEmpty());
            assertTrue(offline().at(5, 8).details().isEmpty());
        }
    }

    @Test void disconnectedOrDownHostCannotPinFromDisk() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        try (var planet = new Planet()) {
            var city = tiles(planet.uri, true, (x, y) -> new Tile("", UNREACHABLE, new byte[0]), NO_MATCH);
            HostBackoff.failed(planet.uri, "Cities", new java.net.http.HttpConnectTimeoutException("test"));
            assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            assertEquals(0, planet.latest.get());
            HostBackoff.clear(planet.uri);
            planet.server.stop(0);
            assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
            assertFalse(Files.exists(root()));
        }
    }

    @Test void stalledCheckTimesOutAndDoesNotSuppressTheNextAttempt() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        try (var planet = new Planet()) {
            var city = tiles(planet.uri, true, (x, y) -> new Tile("", UNUSABLE, new byte[0]), NO_MATCH);
            var stall = new CountDownLatch(1);
            planet.waitFor = stall;
            try {
                var failure = assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
                assertTrue(failure.getMessage().contains("timed out"));
                assertFalse(Files.exists(root()));
            } finally { stall.countDown(); }
            assertTrue(city.at(5, 7).details().isEmpty());
            assertEquals(2, planet.latest.get());
        }
    }

    @Test void concurrentOutageChecksShareOnlyAnInFlightLatest() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        CityFixture.write(world, 5, 8, BASE);
        try (var planet = new Planet(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var waits = new CountDownLatch(2);
            planet.waitFor = waits;
            var city = tiles(planet.uri, true, (x, y) -> new Tile("", UNREACHABLE, new byte[0]), NO_MATCH);
            var futures = new ArrayList<Future<CityTiles.Snapshot>>();
            for (int y : new int[]{7, 8}) futures.add(pool.submit(() -> {
                DataWaits.watch(waiting -> { if (waiting) waits.countDown(); });
                try { return city.at(5, y); }
                finally { DataWaits.watch(null); }
            }));
            for (var future : futures) assertTrue(future.get(5, TimeUnit.SECONDS).details().isEmpty());
            assertEquals(1, planet.latest.get());
        }
    }

    @Test void interruptedWaiterLeavesTheProducerAlone() throws Exception {
        CityFixture.write(world, 5, 7, BASE);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var city = tiles(UNUSED, true, (x, y) -> {
            started.countDown();
            assertTrue(finish.await(5, TimeUnit.SECONDS));
            return DATA_TILE;
        }, (tile, ty, data) -> Map.of(0, sample("one")));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var producer = pool.submit(() -> city.at(5, 7));
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                DataWaits.watch(waiting -> { if (waiting) Thread.currentThread().interrupt(); });
                assertThrows(MissingTerrainException.class, () -> city.at(5, 7));
                assertTrue(Thread.interrupted());
                assertFalse(Files.exists(file(7)));
            } finally {
                DataWaits.watch(null);
                finish.countDown();
            }
            assertSame(producer.get(), city.at(5, 7));
        }
    }

    @Test void competingDownloadsAndMatchesBothReadTheWinner() throws Exception {
        try (var planet = new Planet(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var matching = new CountDownLatch(2);
            planet.competing = new CountDownLatch(2);
            List<Future<CityTiles.Snapshot>> futures = new ArrayList<>();
            for (String id : List.of("A", "B")) {
                var city = tiles(planet.uri, true, (x, y) -> {
                    matching.countDown();
                    assertTrue(matching.await(5, TimeUnit.SECONDS));
                    return DATA_TILE;
                }, (tile, ty, data) -> Map.of(0, sample(id)));
                futures.add(pool.submit(() -> city.at(5, 7)));
            }
            var saved = futures.getFirst().get(8, TimeUnit.SECONDS);
            for (var other : List.of(futures.getLast().get(), offline().at(5, 7))) {
                assertEquals(saved.tile().buildings.getFirst().height(), other.tile().buildings.getFirst().height());
                assertEquals(saved.details(), other.details());
            }
            assertEquals(2, planet.maps.get());
        }
    }

    @Test void linkAndFallbackWritersCannotReplaceOneAnother() throws Exception {
        Path path = world.resolve("out");
        for (CityFiles.Link unsupported : List.<CityFiles.Link>of(
                (file, temp) -> { throw new UnsupportedOperationException(); },
                (file, temp) -> { throw new FileSystemException(file.toString()); })) {
            var ready = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = pool.submit(() -> {
                    CityFiles.publish(path, temp -> Files.writeString(temp, "first"), (file, temp) -> {
                        ready.countDown();
                        await(release);
                        unsupported.create(file, temp);
                    });
                    return null;
                });
                try {
                    assertTrue(ready.await(3, TimeUnit.SECONDS));
                    var second = pool.submit(() -> {
                        CityFiles.publish(path, temp -> Files.writeString(temp, "second"));
                        return null;
                    });
                    release.countDown();
                    first.get();
                    second.get();
                    assertEquals("first", Files.readString(path));
                } finally { release.countDown(); }
            }
            Files.delete(path);
        }
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) throw new IOException("Timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static final class Planet implements AutoCloseable {
        static final String VERSION = "/planet/20260101_000000_pt/";
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        final AtomicInteger latest = new AtomicInteger(), maps = new AtomicInteger();
        final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        volatile String response = VERSION;
        volatile CountDownLatch waitFor, competing;

        Planet() throws IOException {
            server.setExecutor(pool);
            server.createContext("/planet/", request -> {
                try (request) {
                    byte[] bytes;
                    if (request.getRequestURI().getPath().endsWith("latest")) {
                        latest.incrementAndGet();
                        if (waitFor != null) await(waitFor);
                        if (response == null) {
                            request.sendResponseHeaders(500, -1);
                            return;
                        }
                        bytes = response.getBytes(UTF_8);
                    } else {
                        int n = maps.incrementAndGet();
                        if (competing != null) {
                            competing.countDown();
                            await(competing);
                        }
                        bytes = buildings(19 + n);
                    }
                    request.sendResponseHeaders(200, bytes.length);
                    request.getResponseBody().write(bytes);
                }
            });
            server.start();
        }

        @Override public void close() {
            server.stop(0);
            pool.close();
            HostBackoff.clear(uri);
        }
    }
}
