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
                try { line.acquire(transfers, uri, "Test"); return System.nanoTime(); }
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
            HostBackoff.pause(uri, reply, 1, "Test");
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
