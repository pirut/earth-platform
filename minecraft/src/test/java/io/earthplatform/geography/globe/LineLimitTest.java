package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** A full line gets fewer transfers at once, a fast one all of them, and one slow server changes nothing for the others. */
class LineLimitTest {
    private static final URI A = URI.create("https://a.example/1"), B = URI.create("https://b.example/1");
    private final AtomicLong now = new AtomicLong();
    private final LineLimit line = new LineLimit(now::get);

    private void running(int transfers) throws InterruptedException { for (int i = 0; i < transfers; i++) line.enter(); }

    @Test
    void aFastLineIsNeverHeldBack() throws Exception {
        running(200);
        for (int i = 0; i < 200; i++) line.began(i % 2 == 0 ? A : B, i % 3 == 0 ? LineLimit.SLOW - 1 : LineLimit.QUICK / 2);
        assertEquals(LineLimit.OPEN, line.limit());
    }

    @Test
    void twoLateHostsHalveWhatRunsAndQuickRepliesLetMoreRunAgain() throws Exception {
        running(100);
        line.began(A, LineLimit.SLOW);
        assertEquals(LineLimit.OPEN, line.limit());
        line.timedOut(B);
        assertEquals(50, line.limit());
        line.began(A, 4 * LineLimit.SLOW);
        assertEquals(50, line.limit(), "the rest of the same rush are late too, and say nothing new");

        CountDownLatch in = new CountDownLatch(1);
        Thread waiting = Thread.ofVirtual().start(() -> {
            try { line.enter(); in.countDown(); } catch (InterruptedException stopped) { /* the test failed */ }
        });
        try {
            for (int i = 0; i < 50; i++) line.leave();
            assertFalse(in.await(200, TimeUnit.MILLISECONDS), "50 still run");
            line.began(A, LineLimit.QUICK / 2);
            assertTrue(in.await(10, TimeUnit.SECONDS), "a quick reply makes room for one more");
        } finally {
            waiting.interrupt();
        }
    }

    @Test
    void oneSlowServerNarrowsNothingForTheOthers() throws Exception {
        running(100);
        for (int i = 0; i < 60; i++) {
            for (int k = 0; k < 12; k++) line.began(B, LineLimit.QUICK / 2);
            if (i % 2 == 0) line.began(A, 2 * LineLimit.SLOW);
            else line.timedOut(A);
            assertEquals(LineLimit.OPEN, line.limit());
            now.addAndGet(LineLimit.QUICK);
        }
        now.addAndGet(LineLimit.WINDOW);
        line.timedOut(B);
        assertEquals(LineLimit.OPEN, line.limit(), "the other was late long ago");
    }

    @Test
    void someAlwaysRunAndSoFewAreNotWhatFillsTheLine() throws Exception {
        running(LineLimit.LEAST);
        line.timedOut(A);
        line.timedOut(B);
        assertEquals(LineLimit.OPEN, line.limit());
        running(1);
        line.timedOut(A);
        assertEquals(LineLimit.LEAST, line.limit());
    }

    @Test
    void aLineNoLongerFullOpensAgainWithoutQuickReplies() throws Exception {
        running(24);
        line.timedOut(A);
        line.timedOut(B);
        assertEquals(12, line.limit());
        line.began(A, 2 * LineLimit.QUICK);
        assertEquals(12, line.limit(), "it was full just now");
        now.addAndGet(LineLimit.SLOW);
        for (int i = 0; i < 300; i++) line.began(i % 2 == 0 ? A : B, 2 * LineLimit.QUICK);
        assertEquals(LineLimit.OPEN, line.limit());
    }

    /** Both permits are given back while the host rests: others may have them, and it is queued for again after. */
    @Test
    void aPauseAskedForWhileWaitingForTheLineIsWaitedOut() throws Exception {
        try (Hosts hosts = new Hosts()) {
            URI uri = hosts.uri("tile");
            Semaphore transfers = new Semaphore(1);
            running(LineLimit.OPEN);
            var admitted = CompletableFuture.supplyAsync(() -> {
                try { line.acquire(transfers, uri, "Test", false); return System.nanoTime(); }
                catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            }, Executors.newVirtualThreadPerTaskExecutor());
            hosts.until(() -> transfers.availablePermits() == 0);
            long until = hosts.pause(uri);
            line.leave();
            hosts.until(() -> transfers.availablePermits() == 1);
            assertFalse(admitted.isDone());
            assertTrue(admitted.get(10, TimeUnit.SECONDS) >= until, "asked again before the pause was over");
            assertEquals(0, transfers.availablePermits());
            line.release(transfers);
            assertEquals(1, transfers.availablePermits());
        }
    }

    /** The sources themselves, over the line they share. */
    @Test
    void everySourceWaitsForTheLineAndOutAPauseAskedForMeanwhile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        try (Hosts hosts = new Hosts();
             RangeFiles files = new RangeFiles("Test", "test", "test-line-io", 2, Duration.ofSeconds(5));
             TerrariumTileSource tiles = new TerrariumTileSource(hosts.uri(""), dir.resolve("tiles"), true, 4, 2, Duration.ofSeconds(5));
             var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            CityTiles cities = new CityTiles(dir.resolve("cities"), hosts.uri("planet/"), true);
            java.util.List<java.util.concurrent.Callable<?>> asks = java.util.List.of(
                    () -> files.fetch(hosts.uri("file"), 0, 4), () -> tiles.tile(3, 1, 1), () -> cities.at(1, 1));
            for (var ask : asks) {
                HostBackoff.clear(hosts.uri(""));
                hosts.asked.set(0);
                int held = 0;
                java.util.concurrent.Future<?> asked;
                long until;
                try {
                    for (; held < LineLimit.LINE.limit(); held++) LineLimit.LINE.enter();
                    asked = threads.submit(ask);
                    Thread.sleep(300);
                    assertEquals(0, hosts.asked.get(), "asked past a full line");
                    until = hosts.pause(hosts.uri(""));
                    hosts.asked.set(0);
                } finally {
                    for (; held > 0; held--) LineLimit.LINE.leave();
                }
                asked.get(20, TimeUnit.SECONDS);
                assertTrue(hosts.asked.get() >= until, "asked before the pause was over");
            }
        }
    }

    /** Nobody waits on and on for a host that asks for pause after pause: about as long as one transfer's own pauses, for all. */
    @Test
    void aHostThatOnlyEverAsksForPausesFailsAllWaitersSoon() throws Exception {
        AtomicLong asked = new AtomicLong();
        assertEquals(0, served(64, 30, () -> { asked.incrementAndGet(); return -1; }));
        assertTrue(asked.get() < 5 * 64, "asked " + asked);
    }

    /** One that lets some through between its pauses serves everyone in the end. */
    @Test
    void aHostThatLetsTwentyASecondThroughServesAll() throws Exception {
        long[] window = {System.nanoTime(), 0};
        assertEquals(64, served(64, 60, () -> {
            synchronized (window) {
                long at = System.nanoTime();
                if (at - window[0] >= 1_000_000_000L) { window[0] = at; window[1] = 0; }
                return ++window[1] <= 20 ? 0 : -1;
            }
        }));
    }

    /** A good reply counts from its beginning: one takes 6 s here, while the host asks everyone else for pause after pause. */
    @Test
    void aHostThatServesLongBodiesBetweenItsPausesServesAll() throws Exception {
        long start = System.nanoTime();
        long[] served = {-1};
        assertEquals(64, served(64, 60, () -> {
            synchronized (served) {
                long second = (System.nanoTime() - start) / 1_000_000_000L;
                if (second >= 5) return 0;
                if (second == served[0]) return -2;
                served[0] = second;
                return 6000;
            }
        }));
    }

    /** One pause long after the last is the first of a new row: a short one, and whoever waits it out gets its try. */
    @Test
    void pausesOfLongAgoAreForgotten() throws Exception {
        try (Hosts hosts = new Hosts()) {
            URI uri = hosts.uri("");
            var reply = HttpClient.newHttpClient().send(HttpRequest.newBuilder(hosts.uri("plain")).build(), HttpResponse.BodyHandlers.discarding());
            for (int i = 0; i <= HostBackoff.ATTEMPTS; i++) { Thread.sleep(2); hosts.pause(uri); }
            Thread.sleep(1100);
            HostBackoff.pause(uri, reply, 1, "Test", HostBackoff.clock() + TimeUnit.MILLISECONDS.toNanos(2 * HostBackoff.MAX_PAUSE_MS));
            long start = System.nanoTime();
            line.acquire(new Semaphore(1), uri, "Test", true);
            line.leave();
            assertTrue(System.nanoTime() - start < 10_000_000_000L, "a first pause is 1 s, a sixth 30");
        }
    }

    /** After pauses in a row a new transfer still gets its try, and finds the host recovered. */
    @Test
    void aHostThatHasStoppedPausingIsFound() throws Exception {
        try (Hosts hosts = new Hosts(); RangeFiles files = new RangeFiles("Test", "test", "test-line-io", 2, Duration.ofSeconds(5))) {
            for (int i = 0; i <= HostBackoff.ATTEMPTS; i++) { Thread.sleep(2); hosts.pause(hosts.uri("")); }
            assertThrows(io.earthplatform.geography.MissingTerrainException.class,
                    () -> line.acquire(new Semaphore(1), hosts.uri(""), "Test", true), "one that has waited before");
            assertEquals(4, files.fetch(hosts.uri("file"), 0, 4).length);
            hosts.pause(hosts.uri(""));
            line.acquire(new Semaphore(1), hosts.uri(""), "Test", true);
            line.leave();
        }
    }

    /**
     * How many of so many transfers over 8 permits a host serves; all are over within the seconds given. It says how many
     * milliseconds a body takes, or below 0 a 429, at -2 one with a pause of 1 s.
     */
    private static int served(int callers, int seconds, java.util.function.IntSupplier says) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", request -> {
            int ms = says.getAsInt();
            if (ms == -2) request.getResponseHeaders().set("Retry-After", "1");
            request.sendResponseHeaders(ms >= 0 ? 200 : 429, ms >= 0 ? 4 : -1);
            try (var out = request.getResponseBody()) {
                for (int i = 0; ms >= 0 && i < 4; i++) { out.write(0); out.flush(); if (i < 3) Thread.sleep(ms / 3); }
            } catch (InterruptedException stopped) { throw new java.io.IOException(stopped); }
        });
        server.start();
        long start = System.nanoTime();
        int served = 0;
        try (RangeFiles files = new RangeFiles("Test", "test", "test-line-io", 8, Duration.ofSeconds(5)); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var asked = new java.util.ArrayList<java.util.concurrent.Future<byte[]>>();
            for (int i = 0; i < callers; i++) { int n = i; asked.add(threads.submit(() -> files.fetch(uri.resolve("/" + n), 0, 4))); }
            for (var one : asked) {
                try { one.get(Math.max(1, seconds - (System.nanoTime() - start) / 1_000_000_000L), TimeUnit.SECONDS); served++; }
                catch (java.util.concurrent.ExecutionException failed) { assertInstanceOf(io.earthplatform.geography.MissingTerrainException.class, failed.getCause()); }
                catch (java.util.concurrent.TimeoutException late) { threads.shutdownNow(); fail("still waiting after " + seconds + " s"); }
            }
        } finally {
            HostBackoff.clear(uri);
            server.stop(0);
        }
        System.out.println(served + " of " + callers + " served, all over after " + (System.nanoTime() - start) / 1_000_000 + " ms");
        return served;
    }

    /** A local server that notes when it was first asked, and asks for a second's pause at {@code /pause}. */
    private static final class Hosts implements AutoCloseable {
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final AtomicLong asked = new AtomicLong();

        Hosts() throws java.io.IOException {
            byte[] tile = TerrariumTileSource.encode(new float[256 * 256]);
            server.createContext("/", request -> {
                String path = request.getRequestURI().getPath();
                if (path.equals("/pause")) {
                    request.getResponseHeaders().set("Retry-After", "1");
                    request.sendResponseHeaders(503, -1);
                    request.close();
                    return;
                }
                asked.compareAndSet(0, System.nanoTime());
                byte[] body = path.endsWith("latest") ? "/planet/20260101_000000_pt/".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        : path.endsWith(".pbf") ? CityFixture.road("", "minor") : path.endsWith(".png") ? tile : new byte[4];
                request.sendResponseHeaders(200, body.length);
                try (var out = request.getResponseBody()) { out.write(body); }
            });
            server.start();
        }

        URI uri(String path) { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/" + path); }

        /** Pauses the host as a 503 does, and returns when the pause ends at the earliest. */
        long pause(URI uri) throws Exception {
            var reply = HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri("pause")).build(), HttpResponse.BodyHandlers.discarding());
            // The pause is kept in whole milliseconds.
            long until = System.nanoTime() + 995_000_000L;
            HostBackoff.pause(uri, reply, 1, "Test", HostBackoff.clock());
            return until;
        }

        void until(java.util.function.BooleanSupplier done) throws InterruptedException {
            long end = System.nanoTime() + 10_000_000_000L;
            while (!done.getAsBoolean()) { assertTrue(System.nanoTime() < end, "never came"); Thread.sleep(5); }
        }

        @Override public void close() {
            HostBackoff.clear(uri(""));
            server.stop(0);
        }
    }
}
