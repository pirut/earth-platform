package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.HostBackoff.Lacking;
import io.earthplatform.geography.globe.HostBackoff.Why;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What is told of a data host that ground waits on, and a second address with the same files. Local servers only. */
class NeededHostTest {
    /** A data host that answers with {@code status}, and with the bytes asked for when that is 206. */
    private static final class Host implements AutoCloseable {
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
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

    private static List<Lacking> lacking(String host, int seconds, long now) {
        return HostBackoff.lacking(seconds, now).stream().filter(one -> one.host().equals(host)).toList();
    }

    private static MissingTerrainException missing(RangeFiles files, URI uri) {
        return assertThrows(MissingTerrainException.class, () -> files.fetchNeeded(uri, 0, 8, "missing"));
    }

    private static long seconds(long n) { return TimeUnit.SECONDS.toNanos(n); }

    @Test void aRefusalIsToldAfterFifteenSecondsAndNotBefore() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            var failure = missing(files, host.uri().resolve("a"));
            long now = HostBackoff.clock();
            HostBackoff.needed(new CompletionException(new RuntimeException(failure)), now);
            assertEquals(List.of(), lacking(host.name(), HostBackoff.TELL_SECONDS, now + seconds(13)));
            // Asked again every few seconds: the wait is counted from the first failure.
            HostBackoff.needed(failure, now + seconds(10));
            var told = lacking(host.name(), HostBackoff.TELL_SECONDS, now + seconds(16)).getFirst();
            assertEquals("Climate", told.what());
            assertEquals(Why.REFUSED, told.why());
            assertEquals(403, told.status());
        }
    }

    @Test void aRefusalNoGroundWaitsOnIsNotTold() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            assertNull(files.fetch(host.uri().resolve("a"), 0, 8));
            assertEquals(List.of(), lacking(host.name(), 0, HostBackoff.clock()));
        }
    }

    @Test void eachReasonIsNamed() throws Exception {
        record Case(int status, Why why) {}
        for (var one : List.of(new Case(404, Why.GONE), new Case(500, Why.ERROR), new Case(302, Why.ERROR), new Case(429, Why.SLOW))) {
            try (var files = files(); var host = new Host(one.status)) {
                HostBackoff.needed(missing(files, host.uri().resolve("a")));
                var told = lacking(host.name(), 0, HostBackoff.clock()).getFirst();
                assertEquals(one.why, told.why());
                assertEquals(one.status, told.status());
            }
        }
    }

    @Test void aDeadHostIsToldWithoutAnAnswer() throws Exception {
        int port;
        try (var free = new ServerSocket(0)) { port = free.getLocalPort(); }
        URI dead = URI.create("http://127.0.0.1:" + port + "/");
        try (var files = files()) {
            // The first try fails on its own, the next at once as the host is down: both name it.
            for (int i = 0; i < 2; i++) {
                HostBackoff.needed(missing(files, dead.resolve("a")));
                assertEquals(Why.SILENT, lacking(dead.getAuthority(), 0, HostBackoff.clock()).getFirst().why());
            }
            assertTrue(HostBackoff.isDown(dead));
        } finally { HostBackoff.clear(dead); }
    }

    @Test void theFileComingAgainEndsIt() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            URI file = host.uri().resolve("a");
            long begun = HostBackoff.clock();
            HostBackoff.needed(missing(files, file));
            assertFalse(HostBackoff.deliveredSince(host.name(), begun));
            host.status = 206;
            files.fetchNeeded(file, 0, 8, "missing");
            assertEquals(List.of(), lacking(host.name(), 0, HostBackoff.clock()));
            assertTrue(HostBackoff.deliveredSince(host.name(), begun));
        }
    }

    @Test void otherFilesComingDoNotHideOneThatIsGone() throws Exception {
        try (var files = files(); var host = new Host(404)) {
            URI gone = host.uri().resolve("gone"), other = host.uri().resolve("other");
            var failure = missing(files, gone);
            long now = HostBackoff.clock();
            HostBackoff.needed(failure, now);
            HostBackoff.delivered(other, now + seconds(5));
            assertEquals(1, lacking(host.name(), HostBackoff.TELL_SECONDS, now + seconds(20)).size());
            HostBackoff.needed(failure, now + seconds(60));
            HostBackoff.delivered(other, now + seconds(61));
            assertEquals(1, lacking(host.name(), HostBackoff.TELL_SECONDS, now + seconds(120)).size());
            // Not asked for again: whoever needed it has left.
            assertEquals(0, lacking(host.name(), HostBackoff.TELL_SECONDS, now + seconds(132)).size());
        }
    }

    @Test void aNeedNobodyRepeatsLapses() throws Exception {
        try (var files = files(); var host = new Host(403)) {
            long now = HostBackoff.clock();
            HostBackoff.needed(missing(files, host.uri().resolve("a")), now);
            assertEquals(1, lacking(host.name(), 0, now + seconds(149)).size());
            assertEquals(0, lacking(host.name(), 0, now + seconds(151)).size());
        }
    }

    @Test void theNextAddressServesWhenTheFirstRefusesAndIsRemembered() throws Exception {
        for (int status : new int[]{403, 404, 500}) {
            try (var files = files(); var first = new Host(status); var second = new Host(206)) {
                var addresses = new Mirrors(files, "Climate", List.of(first.uri(), second.uri()));
                assertEquals(8, addresses.fetchNeeded("a", 0, 8, "missing").length);
                int asked = first.asked.get();
                assertTrue(asked > 0);
                for (int i = 0; i < 5; i++) addresses.fetchNeeded("b" + i, 0, 8, "missing");
                assertEquals(asked, first.asked.get(), "the working address is asked first from then on");
                // And back, when the second goes and the first works again.
                first.status = 206;
                second.status = 403;
                assertEquals(8, addresses.fetchNeeded("c", 0, 8, "missing").length);
            }
        }
    }

    @Test void aDeadFirstAddressIsPassedOverAndNoLongerCountsAsDown() throws Exception {
        int port;
        try (var free = new ServerSocket(0)) { port = free.getLocalPort(); }
        URI dead = URI.create("http://127.0.0.1:" + port + "/");
        try (var files = files(); var second = new Host(206)) {
            HostBackoff.needed(missing(files, dead.resolve("a")));
            assertTrue(HostBackoff.isDown(dead));
            long told = HostBackoff.clock();
            var addresses = new Mirrors(files, "Climate", List.of(dead, second.uri()));
            assertEquals(8, addresses.fetchNeeded("a", 0, 8, "missing").length);
            assertFalse(HostBackoff.isDown(dead), "nothing asks it any more, so it would be down for ever");
            assertEquals(List.of(), lacking(dead.getAuthority(), 0, HostBackoff.clock()));
            assertTrue(HostBackoff.deliveredSince(dead.getAuthority(), told), "its data is coming again");
        } finally { HostBackoff.clear(dead); }
    }

    @Test void withEveryAddressRefusingTheFirstOneIsNamed() throws Exception {
        try (var files = files(); var first = new Host(403); var second = new Host(404)) {
            var addresses = new Mirrors(files, "Climate", List.of(first.uri(), second.uri()));
            var failure = assertThrows(MissingTerrainException.class, () -> addresses.fetchNeeded("a", 0, 8, "missing"));
            assertEquals(Why.REFUSED, failure.trouble().why());
            assertEquals(first.name(), failure.trouble().uri().getAuthority());
            assertEquals(1, second.asked.get());
        }
    }
}
