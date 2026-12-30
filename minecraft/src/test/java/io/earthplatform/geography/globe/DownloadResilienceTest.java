package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Downloads that stall, arrive cut short, are refused, or cannot be saved must not wedge or poison the cache. */
class DownloadResilienceTest {

    /**
     * On a full line some of a landing's many connections do not open in time while the host answers the rest. One such
     * took the host for down, and every other piece from it failed at once.
     */
    @Test
    void aConnectionThatDoesNotOpenIsNoOutageWhileTheHostAnswersOthers() throws Exception {
        java.net.URI busy = java.net.URI.create("https://busy.example/tile"), other = java.net.URI.create("https://other.example/tile");
        IOException late = new java.net.http.HttpConnectTimeoutException("HTTP connect timed out");
        try {
            long begun = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.heard(busy);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "it answered another meanwhile: the line is full");

            // Replies that begin and never end are no answers.
            IOException stalled = new java.net.http.HttpTimeoutException("Body read stalled");
            for (int i = 0; i < 3; i++) HostBackoff.failed(busy, "Test", stalled, begun);
            assertTrue(HostBackoff.isDown(busy), "nothing whole came from it");
            HostBackoff.clear(busy);

            // Only another host was heard: it is asked once more before it counts as down.
            begun = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.heard(other);
            for (int i = 0; i < 3; i++) HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "one rush of tries, all begun before the first failed");
            begun = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.heard(other);
            HostBackoff.failed(busy, "Test", late, begun);
            assertTrue(HostBackoff.isDown(busy), "silent again");
            HostBackoff.clear(busy);

            // The end of a body late in the try is as good as a beginning, for the host and for the line.
            begun = HostBackoff.clock();
            HostBackoff.heard(busy);
            Thread.sleep(200);
            HostBackoff.answered(busy);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "a whole reply came just now");

            // A thread that tells late of what it heard early takes nothing back, here nor for the line.
            long early = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.heard(other);
            HostBackoff.failed(busy, "Test", late, early);
            begun = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.heard(busy);
            HostBackoff.heard(busy, early);
            HostBackoff.heard(other);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "heard after the try began");
            begun = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.heard(busy);
            HostBackoff.heard(other, early);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "the line was heard after the try began");
            HostBackoff.clear(busy);

            // Without a network it is down at once, as ever.
            begun = HostBackoff.clock();
            Thread.sleep(20);
            HostBackoff.failed(busy, "Test", late, begun);
            assertTrue(HostBackoff.isDown(busy), "nothing heard from anyone");
            HostBackoff.clear(busy);

            // Heard from early in the try and nothing since: asked once more, and down at once if all is silent then.
            begun = HostBackoff.clock();
            HostBackoff.heard(busy);
            Thread.sleep(200);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "it answered during the try");
            begun = HostBackoff.clock();
            HostBackoff.heard(other);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "its first silent try, and others were heard");
            begun = HostBackoff.clock();
            HostBackoff.failed(busy, "Test", late, begun);
            assertTrue(HostBackoff.isDown(busy), "no new waiting once the network is gone");
            HostBackoff.clear(busy);

            // The same with another host heard early.
            begun = HostBackoff.clock();
            HostBackoff.heard(other);
            Thread.sleep(200);
            HostBackoff.failed(busy, "Test", late, begun);
            assertFalse(HostBackoff.isDown(busy), "the line carried something during the try");
            begun = HostBackoff.clock();
            HostBackoff.failed(busy, "Test", late, begun);
            assertTrue(HostBackoff.isDown(busy), "silent again");
        } finally {
            HostBackoff.clear(busy);
            HostBackoff.clear(other);
        }
    }

    @Test
    void aTotalShorterThanTheIdleTimeIsKept() throws Exception {
        PipedInputStream silent = new PipedInputStream(new PipedOutputStream());
        long start = System.nanoTime();
        try (BodyDeadline deadline = new BodyDeadline(silent, Duration.ofSeconds(20), Duration.ofMillis(50), java.net.URI.create("https://body.example/tile"))) {
            while (!deadline.timedOut()) {
                assertTrue(System.nanoTime() - start < 8_000_000_000L, "past its total");
                Thread.sleep(5);
            }
        }
    }

    /** Its one reply came early in the other connection's try, and then it was silent until that ran out. */
    @Test
    void aHostThatAnsweredEarlyInTheTryIsNotDown() throws Exception {
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(); Door door = new Door(); RangeFiles files = door.files()) {
            var first = threads.submit(() -> files.fetch(door.uri("first"), 0, 1000));
            var open = door.accept();
            door.shut();
            var second = threads.submit(() -> files.fetch(door.uri("second"), 0, 1000));
            // Long enough for the second to be under way on a slow machine, and still early in its 2 s.
            Thread.sleep(300);
            open.getOutputStream().write(Door.reply(1000));
            assertEquals(1000, first.get(10, java.util.concurrent.TimeUnit.SECONDS).length);
            Thread.sleep(Door.TIMEOUT + 200);
            assertFalse(HostBackoff.isDown(door.uri("")));
            assertFalse(second.isDone());
            door.serve(threads);
            assertEquals(1000, second.get(20, java.util.concurrent.TimeUnit.SECONDS).length);
        }
    }

    /** A long body still on its way is as good as a reply: it began before the other connection's try and ends after it. */
    @Test
    void aHostThatIsSendingABodyIsNotDown() throws Exception {
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(); Door door = new Door(); RangeFiles files = door.files()) {
            var first = threads.submit(() -> files.fetch(door.uri("first"), 0, 1000));
            var out = door.accept().getOutputStream();
            byte[] reply = Door.reply(1000);
            int head = reply.length - 1000;
            out.write(reply, 0, head);
            door.shut();
            Thread.sleep(200);
            var second = threads.submit(() -> files.fetch(door.uri("second"), 0, 1000));
            int sent = 0;
            for (long end = System.nanoTime() + (Door.TIMEOUT + 300) * 1_000_000L; System.nanoTime() < end; Thread.sleep(50)) out.write(reply, head + sent++, 1);
            assertFalse(HostBackoff.isDown(door.uri("")));
            assertFalse(second.isDone());
            out.write(reply, head + sent, 1000 - sent);
            assertEquals(1000, first.get(10, java.util.concurrent.TimeUnit.SECONDS).length);
            door.serve(threads);
            assertEquals(1000, second.get(20, java.util.concurrent.TimeUnit.SECONDS).length);
        }
    }

    /** Dead with nothing else heard: down after one timeout. Dead while another host answers: after the second. */
    @Test
    void aDeadHostIsFoundAsSoonAsEver() throws Exception {
        java.net.URI other = java.net.URI.create("https://other.example/tile");
        for (boolean alone : new boolean[]{true, false}) {
            try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(); Door door = new Door(); RangeFiles files = door.files()) {
                door.shut();
                long start = System.nanoTime();
                var asked = new java.util.ArrayList<java.util.concurrent.Future<byte[]>>();
                for (int i = 0; i < 8; i++) { int n = i; asked.add(threads.submit(() -> files.fetch(door.uri("tile" + n), 0, 1000))); }
                while (!HostBackoff.isDown(door.uri(""))) {
                    if (!alone) HostBackoff.heard(other);
                    assertTrue(System.nanoTime() - start < 20_000_000_000L, "never found");
                    Thread.sleep(20);
                }
                long took = (System.nanoTime() - start) / 1_000_000;
                int tries = alone ? 1 : 2;
                // One try more would take until 4.5 s alone, and 7.5 s with another host.
                assertTrue(took >= tries * Door.TIMEOUT - 100 && took < (alone ? 4400 : 7300), alone + " " + took + " ms");
                for (var tile : asked) assertThrows(java.util.concurrent.ExecutionException.class, () -> tile.get(10, java.util.concurrent.TimeUnit.SECONDS));
                assertTrue((System.nanoTime() - start) / 1_000_000 < (tries + 1) * Door.TIMEOUT + 6000, "the others fail with it");
            } finally {
                HostBackoff.clear(other);
            }
        }
    }

    /** A local host whose connections are let in one at a time, or not at all: with its queue full, whoever connects hears nothing. */
    private static final class Door implements AutoCloseable {
        static final long TIMEOUT = 2000;
        final java.net.ServerSocket server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        final java.util.List<java.net.Socket> open = new java.util.concurrent.CopyOnWriteArrayList<>();

        Door() throws IOException {}

        java.net.URI uri(String path) { return java.net.URI.create("http://127.0.0.1:" + server.getLocalPort() + "/" + path); }

        RangeFiles files() { return new RangeFiles("Test", "test", "test-door-io", 32, Duration.ofMillis(TIMEOUT)); }

        java.net.Socket accept() throws IOException {
            var socket = server.accept();
            open.add(socket);
            return socket;
        }

        void shut() throws IOException {
            for (int i = 0; i < 8; i++) {
                var socket = new java.net.Socket();
                open.add(socket);
                try { socket.connect(server.getLocalSocketAddress(), 100); }
                catch (java.net.SocketTimeoutException full) { return; }
            }
            org.junit.jupiter.api.Assumptions.abort("This system lets everyone into a full queue");
        }

        /** Lets everyone in from now on, one request to a connection. */
        void serve(java.util.concurrent.ExecutorService threads) {
            threads.submit(() -> {
                while (true) {
                    var socket = accept();
                    threads.submit(() -> {
                        try (socket) {
                            if (socket.getInputStream().read() >= 0) socket.getOutputStream().write(reply(1000));
                            socket.shutdownOutput();
                            socket.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
                        }
                        return null;
                    });
                }
            });
        }

        static byte[] reply(int length) {
            byte[] head = ("HTTP/1.1 206 Partial Content\r\nConnection: close\r\nContent-Length: " + length + "\r\nContent-Range: bytes 0-" + (length - 1)
                    + "/*\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            return java.util.Arrays.copyOf(head, head.length + length);
        }

        @Override public void close() throws IOException {
            server.close();
            for (var socket : open) socket.close();
            HostBackoff.clear(uri(""));
        }
    }

    @Test
    void idleDeadlineLetsASlowButSteadyBodyFinish() throws Exception {
        PipedOutputStream feed = new PipedOutputStream();
        PipedInputStream body = new PipedInputStream(feed, 1024);
        Thread writer = new Thread(() -> {
            try (feed) {
                // 8 bytes over about 640 ms: far past the 250 ms idle limit in all, never idle that long.
                for (int i = 0; i < 8; i++) { feed.write(i); feed.flush(); Thread.sleep(80); }
            } catch (IOException | InterruptedException ignored) { }
        });
        writer.start();
        BodyDeadline deadline = new BodyDeadline(body, Duration.ofMillis(250), java.net.URI.create("https://body.example/tile"));
        try (InputStream stream = deadline.stream()) {
            byte[] read = stream.readAllBytes();
            assertEquals(8, read.length);
            assertFalse(deadline.timedOut(), "a body that keeps arriving is not stalled");
        } finally {
            deadline.close();
            writer.join();
        }
    }

    @Test
    void idleDeadlineCutsABodyThatStops() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        InputStream stalls = new InputStream() {
            private boolean first = true;
            @Override public int read() throws IOException {
                if (first) { first = false; return 1; }
                try { closed.await(); } catch (InterruptedException interrupted) { throw new IOException(interrupted); }
                return -1; // What the JDK client's body stream does when closed under a blocked read.
            }
            @Override public void close() { closed.countDown(); }
        };
        long start = System.nanoTime();
        BodyDeadline deadline = new BodyDeadline(stalls, Duration.ofMillis(150), java.net.URI.create("https://body.example/tile"));
        try (InputStream stream = deadline.stream()) {
            assertEquals(1, stream.readAllBytes().length);
            assertTrue(deadline.timedOut(), "a clean-looking end after the deadline closed the stream is still a cut body");
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5_000);
        } finally {
            deadline.close();
        }
    }

    @Test
    void trickledBodyIsStillBoundedInAll() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        InputStream trickle = new InputStream() {
            @Override public int read() throws IOException {
                try { if (closed.await(10, TimeUnit.MILLISECONDS)) return -1; }
                catch (InterruptedException interrupted) { throw new IOException(interrupted); }
                return 7;
            }
            @Override public int read(byte[] into, int offset, int length) throws IOException {
                int value = read();
                if (value < 0) return -1;
                into[offset] = (byte) value;
                return 1;
            }
            @Override public void close() { closed.countDown(); }
        };
        BodyDeadline deadline = new BodyDeadline(trickle, Duration.ofMillis(40), java.net.URI.create("https://body.example/tile"));
        try (InputStream stream = deadline.stream()) {
            stream.readAllBytes();
            assertTrue(deadline.timedOut(), "a body that never ends is cut at " + BodyDeadline.TOTAL_FACTOR + " timeouts");
        } finally {
            deadline.close();
        }
    }

    @Test
    void truncatedHttp200BodyIsAnErrorNotData() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            // Announces 1,000 bytes, sends 100, then drops the connection.
            exchange.sendResponseHeaders(200, 1000);
            try (OutputStream out = exchange.getResponseBody()) { out.write(new byte[100]); out.flush(); }
            catch (IOException expected) { /* closing short of the announced length */ }
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (RangeFiles files = new RangeFiles("Test", "test-v1", "test-truncated", 2, Duration.ofSeconds(5))) {
            HostBackoff.clear(base);
            assertThrows(MissingTerrainException.class, () -> files.fetchResult(base.resolve("cut"), 0, 1000),
                    "a body shorter than its Content-Length must never be returned as whole");
        } finally {
            HostBackoff.clear(base);
            server.stop(0);
        }
    }

    @Test
    void refusalIsNotSavedAsMissingButNotFoundIs(@TempDir Path dir) throws Exception {
        AtomicInteger forbiddenHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean forbidden = exchange.getRequestURI().getPath().contains("forbidden");
            if (forbidden) forbiddenHits.incrementAndGet();
            exchange.sendResponseHeaders(forbidden ? 403 : 404, -1);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (RangeFiles files = new RangeFiles("Test", "test-v1", "test-forbidden", 2, Duration.ofSeconds(5))) {
            HostBackoff.clear(base);
            Path refused = dir.resolve("refused.none"), absent = dir.resolve("absent.none");
            assertNull(files.fetchOrMark(base.resolve("forbidden"), 0, 16, refused));
            assertFalse(Files.exists(refused), "a 403 must not leave a marker on disk");
            assertNull(files.fetchOrMark(base.resolve("forbidden"), 0, 16, refused));
            assertEquals(1, forbiddenHits.get(), "a recent 403 is remembered in memory instead of asked again at once");

            assertNull(files.fetchOrMark(base.resolve("absent"), 0, 16, absent));
            assertTrue(RangeFiles.isConfirmedNotFoundMarker(absent), "a 404 writes the versioned marker");
            assertTrue(RangeFiles.settledMissing(absent, true));

            // An empty marker from an older build may have been a 403: asked again online, believed offline.
            Path legacy = dir.resolve("legacy.none");
            Files.write(legacy, new byte[0]);
            assertFalse(RangeFiles.settledMissing(legacy, true));
            assertTrue(RangeFiles.settledMissing(legacy, false));
            assertFalse(RangeFiles.settledMissing(dir.resolve("nothing.none"), false));
        } finally {
            HostBackoff.clear(base);
            server.stop(0);
        }
    }

    @Test
    void cacheThatCannotBeWrittenDoesNotFailTheData(@TempDir Path dir) throws Exception {
        // A regular file where the cache folder should be: every write under it fails, on any system and as any user.
        Path blocked = dir.resolve("blocked");
        Files.write(blocked, new byte[] {1});
        assertFalse(DiskCache.save(blocked.resolve("sub/piece.z"), new byte[] {1, 2, 3}));
        assertThrows(IOException.class, () -> DiskCache.write(blocked.resolve("sub/piece.z"), new byte[] {1, 2, 3}));

        Path fine = dir.resolve("fine/piece.z");
        assertTrue(DiskCache.save(fine, new byte[] {1, 2, 3}));
        assertArrayEquals(new byte[] {1, 2, 3}, new ByteArrayInputStream(Files.readAllBytes(fine)).readAllBytes());
    }
}
