package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.HostBackoff.Why;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What is told of a data host that ground waits on. Local servers only, and a clock of the test's own. */
class NeededHostTest {
    /** A data host that answers with {@code status}, and with the bytes asked for when that is 206. */
    private static final class Host implements AutoCloseable {
        final HttpServer server = LocalServers.create();
        final AtomicInteger asked = new AtomicInteger();
        volatile int status;

        Host(int status) throws IOException {
            this.status = status;
            server.createContext("/", exchange -> {
                asked.incrementAndGet();
                int answer = this.status;
                if (answer == 429) exchange.getResponseHeaders().set("Retry-After", "1");
                if (answer != 206) { exchange.sendResponseHeaders(answer, -1); exchange.close(); return; }
                String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
                byte[] body = new byte[Integer.parseInt(range[1]) - Integer.parseInt(range[0]) + 1];
                java.util.Arrays.fill(body, (byte) 7);
                exchange.getResponseHeaders().set("Content-Range", "bytes " + range[0] + "-" + range[1] + "/100000");
                exchange.sendResponseHeaders(206, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
        }

        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }
        String name() { return uri().getAuthority(); }

        @Override public void close() {
            server.stop(0);
            HostBackoff.clear(uri());
        }
    }

    private static RangeFiles files() { return new RangeFiles("Climate", "test", "needed-test-io", 2, Duration.ofSeconds(5)); }

    private final AtomicLong now = new AtomicLong(HostBackoff.clock());
    private final GroundWaits waits = GroundWaits.begin(now::get);

    @AfterEach void end() { GroundWaits.begin(); }

    private void pass(long seconds) { now.addAndGet(TimeUnit.SECONDS.toNanos(seconds)); }

    private void needed(Object waiter, Throwable failure) { waits.needed(waiter, failure, () -> true); }

    private static MissingTerrainException missing(RangeFiles files, URI uri) {
        return assertThrows(MissingTerrainException.class, () -> files.fetchNeeded(uri, 0, 8, "missing"));
    }

    @Test void aWaitIsCountedFromTheFirstFailure() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            var failure = missing(files, host.uri().resolve("a"));
            needed("cube", new CompletionException(new RuntimeException(failure)));
            pass(10);
            needed("cube", failure);
            pass(6);
            var told = waits.lacking().getFirst();
            assertEquals(host.name(), told.host());
            assertEquals("Climate", told.what());
            assertEquals(Why.REFUSED, told.why());
            assertEquals(403, told.status());
            assertEquals(16, told.seconds(now.get()));
        }
    }

    @Test void aRefusalNoGroundWaitsOnIsNotTold() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            assertNull(files.fetch(host.uri().resolve("a"), 0, 8));
            assertEquals(List.of(), waits.lacking());
        }
    }

    @Test void eachReasonIsNamed() throws Exception {
        record Case(int status, Why why) {}
        for (var one : List.of(new Case(404, Why.GONE), new Case(500, Why.ERROR), new Case(302, Why.ERROR), new Case(429, Why.SLOW), new Case(200, Why.WRONG))) {
            try (var files = files(); var host = new Host(one.status)) {
                needed("cube", missing(files, host.uri().resolve("a")));
                var told = waits.lacking().getFirst();
                assertEquals(one.why, told.why());
                if (one.status != 200) assertEquals(one.status, told.status());
                waits.done("cube");
            }
        }
    }

    @Test void aDeadHostIsToldWithoutAnAnswer() throws Exception {
        int port;
        try (var free = new ServerSocket(0)) { port = free.getLocalPort(); }
        URI dead = URI.create("http://127.0.0.1:" + port + "/");
        try (var files = files()) {
            // The first try fails on its own, the next at once as the host is down: both name it and the piece asked for.
            for (int i = 0; i < 2; i++) {
                var failure = missing(files, dead.resolve("a"));
                assertEquals(8, failure.trouble().length());
                needed("cube", failure);
                assertEquals(Why.SILENT, waits.lacking().getFirst().why());
            }
            assertTrue(HostBackoff.isDown(dead));
        } finally { HostBackoff.clear(dead); }
    }

    @Test void onlyTheAwaitedPieceReadEndsIt() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            URI file = host.uri().resolve("a");
            needed("cube", missing(files, file));
            pass(200);
            assertEquals(1, waits.lacking().size(), "it does not lapse");
            host.status = 206;
            files.fetchNeeded(host.uri().resolve("b"), 0, 8, "missing", bytes -> bytes);
            files.fetchNeeded(file, 8, 8, "missing", bytes -> bytes);
            files.fetchNeeded(file, 0, 8, "missing");
            assertThrows(MissingTerrainException.class, () -> files.fetchNeeded(file, 0, 8, "missing", bytes -> { throw new IOException("unsound"); }));
            assertEquals(1, waits.lacking().size(), "another file, another piece, bytes nobody read and bytes that were refused");
            assertEquals(Long.MIN_VALUE, waits.back(host.name()));
            files.fetchNeeded(file, 0, 8, "missing", bytes -> bytes);
            assertEquals(List.of(), waits.lacking());
            assertEquals(now.get(), waits.back(host.name()));
        }
    }

    @Test void aProbeThatFindsTheHostUpDoesNotEndIt() throws Exception {
        int port;
        try (var free = new ServerSocket(0)) { port = free.getLocalPort(); }
        URI file = URI.create("http://127.0.0.1:" + port + "/a");
        try (var files = files()) {
            needed("cube", missing(files, file));
            missing(files, file);
            HostBackoff.answered(file);
            assertFalse(HostBackoff.isDown(file));
            assertEquals(1, waits.lacking().size());
        } finally { HostBackoff.clear(file); }
    }

    @Test void groundThatIsMadeEndsItsOwnWaitAlone() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            var failure = missing(files, host.uri().resolve("a"));
            needed("one", failure);
            needed("two", failure);
            waits.done("one");
            assertEquals(1, waits.lacking().size());
            waits.done("two");
            assertEquals(List.of(), waits.lacking());
            assertEquals(Long.MIN_VALUE, waits.back(host.name()), "no bytes came");
        }
    }

    private static MissingTerrainException refused(URI file, long offset, long length) {
        return HostBackoff.missing(file, offset, length, "Climate", 403, HostBackoff.clock(), "missing");
    }

    @Test void aHostIsBackIfAnyFileOfTheSpellCame() {
        URI a = URI.create("https://data.test/a"), b = a.resolve("b");
        for (boolean cameFirst : new boolean[]{true, false}) {
            needed("one", refused(a, 0, 8));
            needed("two", refused(b, 0, 8));
            if (cameFirst) GroundWaits.delivered(a, 0, 8); else waits.done("two");
            assertEquals(Long.MIN_VALUE, waits.back("data.test"), "one is still missing");
            pass(1);
            if (cameFirst) waits.done("two"); else GroundWaits.delivered(a, 0, 8);
            assertEquals(now.get(), waits.back("data.test"));
            // The next spell is judged by its own files.
            pass(1);
            needed("three", refused(b, 0, 8));
            waits.done("three");
            assertEquals(Long.MIN_VALUE, waits.back("data.test"));
        }
    }

    @Test void onlyBytesThatCoverAllItLacksEndAWait() {
        URI file = URI.create("https://data.test/a");
        needed("part", refused(file, 100, 800));
        needed("whole", refused(file, 0, HostBackoff.WHOLE));
        GroundWaits.delivered(file, 100, 1);
        GroundWaits.delivered(file, 100, 799);
        GroundWaits.delivered(file, 101, 5000);
        assertEquals(1, waits.lacking().size());
        GroundWaits.delivered(file, 0, 900);
        waits.done("part");
        assertEquals(1, waits.lacking().size(), "the whole file is still lacking");
        GroundWaits.delivered(file, 0, HostBackoff.WHOLE);
        assertEquals(List.of(), waits.lacking());
        assertEquals(now.get(), waits.back("data.test"));
        // One path of a service may answer for every tile.
        needed("tile", refused(file.resolve("?tile=1"), 0, 8));
        GroundWaits.delivered(file.resolve("?tile=2"), 0, 8);
        assertEquals(1, waits.lacking().size());
    }

    @Test void aFailureNotedAfterItsFileCameIsNoWait() {
        URI file = URI.create("https://data.test/a");
        var failure = refused(file, 100, 800);
        now.set(HostBackoff.clock() + 1);
        GroundWaits.delivered(file, 100, 700);
        needed("part", failure);
        assertEquals(1, waits.lacking().size());
        waits.done("part");
        GroundWaits.delivered(file, 100, 800);
        needed("part", failure);
        assertEquals(List.of(), waits.lacking());
        GroundWaits.without(file, null);
        needed("block", refused(file, 5000, 10));
        assertEquals(1, waits.lacking().size(), "a failure after that is a new one");
    }

    /** A reader that goes on without a file it waited for says neither that it lacks nor that it comes again. */
    @Test void aFileDoneWithoutEndsItsWaitUnsaid() throws Exception {
        var second = Duration.ofSeconds(5);
        for (int status : new int[]{404, 403}) {
            try (var host = new Host(500);
                 var dem = new CopernicusSource(host.uri(), null, true, 4, 2, second);
                 var cover = new WorldCoverSource(host.uri(), null, true, 4, 2, second);
                 var canopy = new CanopySource(host.uri(), null, true, 4, 2, second)) {
                for (org.junit.jupiter.api.function.Executable read : List.<org.junit.jupiter.api.function.Executable>of(
                        () -> dem.metres(10.5, 20.5, 0), () -> cover.code(10.5, 20.5, 0), () -> canopy.metres(10.5, 20.5, 0))) {
                    host.status = 500;
                    needed("cube", assertThrows(MissingTerrainException.class, read));
                    HostBackoff.clear(host.uri());
                    assertEquals(Why.ERROR, waits.lacking().getFirst().why());
                    host.status = status;
                    assertDoesNotThrow(read);
                    assertEquals(List.of(), waits.lacking());
                    assertEquals(Long.MIN_VALUE, waits.back(host.name()));
                    waits.done("cube");
                }
            }
        }
    }

    /** A refused canopy file is no answer: what waits for it as refused does until it is found absent. */
    @Test void aRefusedCanopyFileStaysRefusedUntilItIsAnswered() throws Exception {
        try (var host = new Host(500); var canopy = new CanopySource(host.uri(), null, true, 4, 2, Duration.ofSeconds(5))) {
            canopy.retryNanos = 0;
            var failure = assertThrows(MissingTerrainException.class, () -> canopy.metres(10.5, 20.5, 0));
            HostBackoff.clear(host.uri());
            URI file = failure.trouble().uri();
            needed("failed", failure);
            needed("refused", refused(file, 0, 8));
            host.status = 403;
            assertEquals(CanopySource.NOT_LOADED, canopy.reading(10.5, 20.5, 0));
            assertEquals(List.of(Why.REFUSED), waits.lacking().stream().map(GroundWaits.Lacking::why).toList());
            waits.done("refused");
            assertEquals(List.of(), waits.lacking(), "the one that failed before is made without the file");
            needed("refused", refused(file, 0, 8));
            host.status = 404;
            canopy.forgetRefusals();
            canopy.askRefused();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (canopy.arrivals() == 0 && System.nanoTime() < until) Thread.sleep(5);
            assertEquals(1, canopy.arrivals());
            assertEquals(List.of(), waits.lacking());
            assertEquals(Long.MIN_VALUE, waits.back(host.name()), "absent is not coming again");
        }
    }

    @Test void groundNobodyWantsAnyMoreIsLetGoAndIsNotBack() throws Exception {
        try (var files = files(); var host = new Host(404)) {
            var failure = missing(files, host.uri().resolve("a"));
            var wanted = new AtomicBoolean(true);
            waits.needed("one", failure, wanted::get);
            waits.needed("two", failure, wanted::get);
            waits.prune();
            waits.done("one");
            assertEquals(1, waits.lacking().size());
            wanted.set(false);
            waits.prune();
            assertEquals(List.of(), waits.lacking());
            assertEquals(Long.MIN_VALUE, waits.back(host.name()));
            // Lacking again is a new time, counted from now.
            pass(100);
            needed("three", failure);
            assertEquals(0, waits.lacking().getFirst().seconds(now.get()), 100);
            assertTrue(waits.lacking().getFirst().since() >= now.get() - TimeUnit.SECONDS.toNanos(100));
        }
    }

    @Test void whatTheWorldBeforeStillFailsIsNotTheNextOnes() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            var failure = missing(files, host.uri().resolve("a"));
            needed("cube", failure);
            pass(60);
            var next = GroundWaits.begin(now::get);
            needed("late", failure);
            assertEquals(List.of(), next.lacking());
            // The same failure remembered by a source, met again in the new world, is not older than that world.
            next.needed("cube", failure, () -> true);
            assertEquals(0, next.lacking().getFirst().seconds(now.get()));
        }
    }

    /** A filtered network's page in place of every file, with nothing cached: nothing is kept of it, and the host is named. */
    @Test void aPageInPlaceOfEveryFileIsTroubleAndNeverCached(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        byte[] page = "<html>blocked</html>".repeat(500).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        HttpServer server = LocalServers.create();
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, page.length);
            exchange.getResponseBody().write(page);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        var second = Duration.ofSeconds(5);
        try (var climate = new ClimateSource(base, folder.resolve("climate"), true, 64, 2, second);
             var cover = new WorldCoverSource(base, folder.resolve("cover"), true, 8, 2, second);
             var tiles = new TerrariumTileSource(base, folder.resolve("tiles"), true, 8, 2, second)) {
            for (org.junit.jupiter.api.function.Executable read : List.<org.junit.jupiter.api.function.Executable>of(
                    () -> climate.at(34, -118, 0), () -> cover.code(34, -118, 0), () -> tiles.tile(3, 1, 1))) {
                for (int i = 0; i < 2; i++) {
                    var failure = assertThrows(MissingTerrainException.class, read);
                    assertNotNull(failure.trouble(), failure.toString());
                    assertEquals(Why.WRONG, failure.trouble().why());
                    needed(read, failure);
                    assertEquals(Why.WRONG, waits.lacking().getFirst().why());
                }
                waits.done(read);
            }
        } finally {
            server.stop(0);
            HostBackoff.clear(base);
        }
        try (var kept = java.nio.file.Files.walk(folder)) {
            assertEquals(List.of(), kept.filter(java.nio.file.Files::isRegularFile).filter(file -> !file.toString().endsWith(".txt")).toList());
        }
    }
}
