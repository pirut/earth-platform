package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The canopy height map's file names and what it answers without a network. */
class CanopySourceTest {
    @Test void filesAreNamedByQuadkey() {
        // Zoom 7 tiles (x, y) as y << 7 | x: the Sierra Nevada's sequoia groves and the middle of the Amazon.
        assertEquals("0230121.tif", CanopySource.name(50 << 7 | 21));
        assertEquals("2101003.tif", CanopySource.name(65 << 7 | 41));
        assertEquals("0000000.tif", CanopySource.name(0));
        assertEquals("3333333.tif", CanopySource.name(127 << 7 | 127));
    }

    @Test void placesWithoutAFileHaveNoReading(@TempDir Path cache) throws Exception {
        // The source remembers a file the bucket does not have, as over open ocean, and answers without asking again.
        Files.write(cache.resolve("0230121.tif.none"), new byte[0]);
        try (CanopySource canopy = new CanopySource(CanopySource.AWS_CANOPY, cache, false, 4, 1, Duration.ofSeconds(1))) {
            assertEquals(CanopySource.UNKNOWN, canopy.metres(36.5647, -118.7515, 1));
            assertEquals(CanopySource.UNKNOWN, canopy.metres(89.0, 0, 1), "past the map's northern edge");
            assertThrows(RuntimeException.class, () -> canopy.metres(-4.6, -63.2, 1), "offline, and not in the cache");
            assertThrows(IllegalArgumentException.class, () -> canopy.metres(0, 0, 7));
        }
    }

    @Test void aReadThatMayNotWaitAsksAndAnswersLater(@TempDir Path cache) throws Exception {
        byte[] file = CanopyFile.bytes();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int from = Integer.parseInt(range[0]), to = Math.min(file.length - 1, Integer.parseInt(range[1]));
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + file.length);
            exchange.sendResponseHeaders(206, to - from + 1);
            try (var out = exchange.getResponseBody()) { out.write(file, from, to - from + 1); }
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        // Tile (64, 64) begins at the equator and the meridian.
        double latitude = -0.01, longitude = 0.01;
        try (CanopySource offline = new CanopySource(base, cache, false, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(CanopySource.NOT_LOADED, offline.loadedMetres(latitude, longitude, 1), "nothing cached: no wait and no failure");
        }
        try (CanopySource canopy = new CanopySource(base, cache, true, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(CanopySource.NOT_LOADED, canopy.loadedMetres(latitude, longitude, 1));
            int metres = CanopySource.NOT_LOADED;
            for (int i = 0; i < 500 && metres == CanopySource.NOT_LOADED; i++) {
                Thread.sleep(10);
                metres = canopy.loadedMetres(latitude, longitude, 1);
            }
            assertEquals(17, metres);
        } finally {
            server.stop(0);
        }
        try (CanopySource offline = new CanopySource(base, cache, false, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(17, offline.loadedMetres(latitude, longitude, 1), "kept on disk");
        }
    }

    @Test void theReadinessCheckNeverWaitsAndATrimmedBlockIsFetchedAside(@TempDir Path cache) throws Exception {
        byte[] file = CanopyFile.bytes();
        var open = new AtomicReference<>(new CountDownLatch(0));
        HttpServer server = CanopyFile.serve(file, () -> {
            open.get().await(20, TimeUnit.SECONDS);
            return 206;
        });
        // Block 0 of the first overview holds the trees; another 0.5 degrees east holds nothing and takes its place in memory.
        double latitude = -0.01, longitude = 0.01;
        try (CanopySource canopy = new CanopySource(base(server), cache, true, 1, 2, Duration.ofSeconds(30))) {
            long trees = canopy.blockAt(latitude, longitude, 1), bare = canopy.blockAt(latitude, 0.5, 1);
            waitFor(() -> canopy.ready(trees));
            waitFor(() -> canopy.ready(bare));
            Files.delete(cache.resolve(CanopySource.name(64 << 7 | 64).replace(".tif", "") + "/1/0.z"));
            open.set(new CountDownLatch(1));
            var read = new CompletableFuture<Integer>();
            long start = System.nanoTime();
            // A thread that has not just read the block, as another worker has not.
            new Thread(() -> read.complete(canopy.loadedMetres(latitude, longitude, 1))).start();
            assertEquals(CanopySource.NOT_LOADED, read.get(5, TimeUnit.SECONDS), "gone from the disk: not fetched in line");
            assertFalse(canopy.ready(trees), "no longer remembered as here");
            assertTrue(System.nanoTime() - start < 5_000_000_000L, "neither waited for the server");
            open.get().countDown();
            waitFor(() -> canopy.ready(trees));
            assertEquals(17, canopy.loadedMetres(latitude, longitude, 1));
        } finally {
            server.stop(0);
        }
        // Kept on disk, but the check reads none of it itself: it asks, and answers later.
        try (CanopySource offline = new CanopySource(base(server), cache, false, 4, 1, Duration.ofSeconds(5))) {
            long trees = offline.blockAt(latitude, longitude, 1);
            assertFalse(offline.ready(trees));
            waitFor(() -> offline.ready(trees));
        }
    }

    @Test void aRefusedFileIsAskedForAgainAndNeverReadsAsNoTrees(@TempDir Path cache) throws Exception {
        var status = new AtomicInteger(403);
        HttpServer server = CanopyFile.serve(CanopyFile.bytes(), status::get);
        try (CanopySource canopy = new CanopySource(base(server), cache, true, 4, 1, Duration.ofSeconds(5))) {
            canopy.retryNanos = 0;
            // A read that waits, as near terrain's: no reading for now, and said to be no answer.
            assertEquals(CanopySource.UNKNOWN, canopy.metres(-0.01, 0.01, 1));
            assertEquals(CanopySource.NOT_LOADED, canopy.reading(-0.01, 0.01, 1));
            assertEquals(CanopySource.NOT_LOADED, canopy.loadedMetres(-0.01, 0.01, 1));
            waitFor(() -> canopy.farState()[2] > 0);
            assertEquals(CanopySource.NOT_LOADED, canopy.loadedMetres(-0.01, 0.01, 1), "refused is not absent");
            assertFalse(Files.exists(cache.resolve(CanopySource.name(64 << 7 | 64) + ".none")));
            assertEquals(0, canopy.arrivals(), "nothing has come yet");
            status.set(206);
            canopy.forgetRefusals();
            waitFor(() -> canopy.loadedMetres(-0.01, 0.01, 1) == 17);
            assertEquals(17, canopy.metres(-0.01, 0.01, 1), "the thread that was refused keeps no refusal");
            assertEquals(1, canopy.arrivals(), "one refused file has come");
        } finally {
            server.stop(0);
        }
    }

    /** What was made while a file was refused is made again when the answer is that there is none, too. */
    @Test void aRefusedFileFoundAbsentCountsAsAnArrival(@TempDir Path cache) throws Exception {
        for (boolean fromMarker : new boolean[] {false, true}) {
            var status = new AtomicInteger(403);
            HttpServer server = CanopyFile.serve(CanopyFile.bytes(), status::get);
            Path folder = cache.resolve("marker-" + fromMarker);
            try (CanopySource canopy = new CanopySource(base(server), folder, true, 4, 1, Duration.ofSeconds(5))) {
                canopy.retryNanos = 0;
                canopy.loadedMetres(-0.01, 0.01, 1);
                waitFor(() -> canopy.farState()[2] > 0 && canopy.farState()[1] == 0);
                assertEquals(0, canopy.arrivals());
                if (fromMarker) {
                    // Another reader of this cache heard the 404.
                    RangeFiles.markMissing(folder.resolve(CanopySource.name(64 << 7 | 64) + ".none"));
                } else {
                    status.set(404);
                    canopy.forgetRefusals();
                }
                waitFor(() -> canopy.loadedMetres(-0.01, 0.01, 1) == CanopySource.UNKNOWN);
                waitFor(() -> canopy.arrivals() == 1);
            } finally {
                server.stop(0);
            }
        }
    }

    /** While a lookup goes to the disk, a near reader is refused the file, and only then does the disk have it. */
    @Test void aHeaderFoundOnDiskTakesThePlaceOfARefusalMadeMeanwhile(@TempDir Path cache) throws Exception {
        for (boolean absent : new boolean[] {true, false}) {
            var status = new AtomicInteger(403);
            HttpServer server = CanopyFile.serve(CanopyFile.bytes(), status::get);
            Path folder = cache.resolve("absent-" + absent);
            String name = CanopySource.name(64 << 7 | 64);
            try (CanopySource canopy = new CanopySource(base(server), folder, true, 4, 1, Duration.ofSeconds(5))) {
                canopy.lookingOnDisk = () -> {
                    canopy.lookingOnDisk = () -> {};
                    assertEquals(CanopySource.NOT_LOADED, canopy.reading(-0.01, 0.01, 1));
                    // Another reader of this cache has since heard of the file.
                    if (absent) RangeFiles.markMissing(folder.resolve(name + ".none"));
                    else DiskCache.save(folder.resolve(name + ".header"), CanopyFile.bytes());
                };
                canopy.loadedMetres(-0.01, 0.01, 1);
                assertEquals(1, canopy.arrivals(), "absent: " + absent);
                if (absent) assertEquals(CanopySource.UNKNOWN, canopy.reading(-0.01, 0.01, 1), "the map holds the refusal no more");
                else {
                    status.set(206);
                    canopy.forgetRefusals();
                    assertEquals(17, canopy.reading(-0.01, 0.01, 1), "the map holds the refusal no more");
                }
            } finally {
                server.stop(0);
            }
        }
    }

    @Test void withoutADiskCacheOnlyWhatIsInMemoryCountsAsHere() throws Exception {
        HttpServer server = CanopyFile.serve(CanopyFile.bytes());
        try (CanopySource canopy = new CanopySource(base(server), null, true, 1, 2, Duration.ofSeconds(5))) {
            long trees = canopy.blockAt(-0.01, 0.01, 1), bare = canopy.blockAt(-0.01, 0.5, 1);
            waitFor(() -> canopy.ready(trees));
            assertTrue(canopy.ready(bare), "a block that holds nothing needs no memory");
            long other = canopy.blockAt(-0.01, 2.82, 1);
            waitFor(() -> canopy.ready(other));
            assertFalse(canopy.ready(trees), "gone from memory, so not here");
            waitFor(() -> canopy.ready(trees));
        } finally {
            server.stop(0);
        }
    }

    @Test void aFileKnownAbsentIsLookedForOnce(@TempDir Path cache) throws Exception {
        Path none = cache.resolve(CanopySource.name(64 << 7 | 64) + ".none");
        Files.write(none, new byte[0]);
        try (CanopySource canopy = new CanopySource(CanopySource.AWS_CANOPY, cache, false, 4, 1, Duration.ofSeconds(1))) {
            assertEquals(CanopySource.UNKNOWN, canopy.loadedMetres(-0.01, 0.01, 1));
            Files.delete(none);
            assertEquals(CanopySource.UNKNOWN, canopy.loadedMetres(-0.01, 0.01, 1), "remembered, not looked for again");
        }
    }

    @Test void aLongFlightRemembersOnlySoMuch(@TempDir Path cache) throws Exception {
        HttpServer server = CanopyFile.serve(CanopyFile.bytes(), () -> 206);
        try (CanopySource canopy = new CanopySource(base(server), cache, true, 4, 4, Duration.ofSeconds(5))) {
            // Every block of one file at its two finest overviews: more than are remembered.
            for (int overview = 0; overview < 2; overview++) {
                int across = 64 >> overview;
                for (int j = 0; j < across; j++) for (int i = 0; i < across; i++) {
                    long block = canopy.blockAt(-0.001 - 2.8 * j / across, 0.001 + 2.8125 * i / across, overview);
                    canopy.ready(block);
                    int[] state = canopy.farState();
                    assertTrue(state[0] <= CanopySource.PRESENT && state[1] <= CanopySource.QUEUE + CanopySource.LOADERS + 1, state[0] + " " + state[1]);
                    waitFor(() -> canopy.ready(block));
                }
            }
            assertEquals(CanopySource.PRESENT, canopy.farState()[0]);
        } finally {
            server.stop(0);
        }
        // Offline every load fails, and a closed source refuses them: neither piles up.
        CanopySource offline = new CanopySource(base(server), null, false, 4, 1, Duration.ofSeconds(5));
        for (int i = 0; i < 20_000; i++) offline.ready(offline.blockAt(10, -170 + i * 0.01, 0));
        waitFor(() -> offline.farState()[1] == 0);
        assertTrue(offline.farState()[2] <= CanopySource.FAILED);
        offline.close();
        offline.ready(offline.blockAt(20, 20, 0));
        assertEquals(0, offline.farState()[1], "nothing left asked for");
    }

    private static URI base(HttpServer server) { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }

    private static void waitFor(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 5000 && !done.getAsBoolean(); i++) Thread.sleep(2);
        assertTrue(done.getAsBoolean());
    }

}
