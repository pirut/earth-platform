package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.OvertureArchive.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(10)
class OvertureArchiveTest {
    private static final String CATALOG = "https://stac.overturemaps.org/catalog.json";
    private static final String BASE = "https://overturemaps-extras-us-west-2.s3.us-west-2.amazonaws.com/tiles/";
    private static final String ID = "2030-10-01.1";
    private static final String JSON = "{\"latest\":\"" + ID + "\"}";
    private static final String A = "\"abc-1\"", B = "\"abc-2\"";
    private static final byte[] PAYLOAD = {7, 8, 9};
    private long now;

    private OvertureArchive archive(OvertureHttp.Transport transport) {
        return new OvertureArchive(new OvertureHttp(transport), () -> now);
    }

    // The first three z14 IDs are (0,0), (1,0) and (1,1). Two 3-byte payloads
    // and one oversized tile start at offset 17000. The fourth ID is absent.
    private static byte[] header() {
        ByteBuffer prefix = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN);
        prefix.put(new byte[]{'P', 'M', 'T', 'i', 'l', 'e', 's', 3}).putLong(127);
        prefix.position(56).putLong(17000).putLong(9_000_000);
        prefix.position(97).put(new byte[]{1, 1, 1, 14, 14});
        prefix.position(127);
        for (int value : new int[]{3, 89478485, 1, 1, 1, 1, 1, 3, 3, 8388609, 1, 0, 0}) {
            while (value >= 128) {
                prefix.put((byte) (value | 128));
                value >>>= 7;
            }
            prefix.put((byte) value);
        }
        prefix.putLong(16, prefix.position() - 127);
        return prefix.array();
    }

    private record Reply(HttpRequest request, int statusCode, HttpHeaders headers, InputStream body)
            implements HttpResponse<InputStream> {
        public URI uri() { return request.uri(); }
        public Optional<HttpResponse<InputStream>> previousResponse() { return Optional.empty(); }
        public Optional<SSLSession> sslSession() { return Optional.empty(); }
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }

    private static Reply status(HttpRequest request, int code) {
        return new Reply(request, code, HttpHeaders.of(Map.of(), (a,b) -> true), new InputStream() {
            @Override public int read() { throw new AssertionError("Unexpected read of HTTP " + code); }
        });
    }

    private static Reply catalog(HttpRequest request, String text) {
        assertEquals(CATALOG, request.uri().toString());
        assertTrue(request.headers().allValues("Range").isEmpty());
        return new Reply(request, 200, HttpHeaders.of(Map.of(), (a,b) -> true),
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static Reply part(HttpRequest request, String range, String tag, String encoding, int size, byte[] data) {
        return new Reply(request, 206, HttpHeaders.of(Map.of("Content-Range", List.of(range),
                "ETag", List.of(tag), "Content-Encoding", List.of(encoding),
                "Content-Length", List.of(Integer.toString(size))), (a,b) -> true), new ByteArrayInputStream(data));
    }

    private static Reply prefix(HttpRequest request, String tag) {
        assertEquals("bytes=0-16383", request.headers().firstValue("Range").orElseThrow());
        assertTrue(request.headers().allValues("If-Match").isEmpty());
        return part(request, "bytes 0-16383/9017000", tag, "identity", 16384, header());
    }

    private static boolean catalog(HttpRequest request) { return request.uri().toString().equals(CATALOG); }
    private static boolean initial(HttpRequest request) { return request.headers().allValues("If-Match").isEmpty(); }

    private static Reply good(HttpRequest request) {
        if (catalog(request)) return catalog(request, JSON);
        if (initial(request)) return prefix(request, A);
        assertEquals(A, request.headers().firstValue("If-Match").orElseThrow());
        String bytes = request.headers().firstValue("Range").orElseThrow().substring(6);
        return part(request, "bytes " + bytes + "/9017000", A, "identity", 3, PAYLOAD);
    }

    @Test void onlyCanonicalChildrenAndLatestAreCandidates() throws Exception {
        String json = """
                {"latest":"2031-01-02.2","links":[
                    {"rel":"alternate","href":"https://stac.overturemaps.org/2039-01-02.0/catalog.json"},
                    {"rel":"child","href":"https://elsewhere/2038-01-02.0/catalog.json"},
                    {"rel":"child","href":"https://stac.overturemaps.org/2037-01-02.0/catalog.json?x"},
                    {"rel":"child","href":"https://stac.overturemaps.org/2031-01-02.10/catalog.json"},
                    {"href":"https://stac.overturemaps.org/2031-01-02.2/catalog.json","rel":"child"},
                    {"rel":"child","href":"https://stac.overturemaps.org/2030-12-31.21/catalog.json"},
                    {"rel":"child","href":"https://stac.overturemaps.org/2031-01-02.1/catalog.json"}],
                    "registry":{"latest":"2040-01-01.0"}}
                """;
        assertEquals(List.of("2031-01-02.10", "2031-01-02.2", "2031-01-02.1"),
                OvertureCatalog.releases(json.getBytes(StandardCharsets.UTF_8)));
        for (String malformed : List.of("{}", "[]", JSON + JSON, "{latest:'2030-11-01.1'}",
                "{\"latest\":{}}", "{\"latest\":\"2030-02-30.1\"}", "{\"latest\":\"../2030-11-01.1\"}",
                "{\"latest\":\"2030-11-01.1\",\"latest\":\"2030-11-01.2\"}"))
            assertThrows(IOException.class, () -> OvertureCatalog.releases(malformed.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void missingLatestAndBadRootTryOlderReleasesWithoutFollowingLinks() throws Exception {
        var urls = new ArrayList<String>();
        var archive = archive(request -> {
            assertEquals("identity", request.headers().firstValue("Accept-Encoding").orElseThrow());
            assertTrue(request.timeout().isPresent());
            urls.add(request.uri().toString());
            return switch (urls.size()) {
                case 1 -> catalog(request, """
                    {"latest":"2030-12-01.0","links":[
                     {"rel":"child","href":"https://stac.overturemaps.org/2030-10-01.1/catalog.json"},
                     {"rel":"child","href":"https://stac.overturemaps.org/2030-11-01.0/catalog.json"}]}
                    """);
                case 2 -> status(request, 404);
                case 3 -> {
                    byte[] bad = new byte[16384];
                    bad[0] = 1;
                    yield part(request, "bytes 0-16383/9017000", A, "identity", bad.length, bad);
                }
                default -> good(request);
            };
        });
        assertTrue(urls.isEmpty());
        var tile = archive.load(0, 0);
        assertEquals(ID, tile.release());
        assertEquals(DATA, tile.outcome());
        assertArrayEquals(new byte[]{7, 8, 9}, tile.data());
        assertEquals(EMPTY, archive.load(0, 1).outcome());
        assertEquals(UNSUPPORTED, archive.load(1, 1).outcome());
        assertEquals(List.of(CATALOG, BASE + "2030-12-01.0/buildings.pmtiles", BASE + "2030-11-01.0/buildings.pmtiles",
                BASE + ID + "/buildings.pmtiles", BASE + ID + "/buildings.pmtiles"), urls);
    }

    @Test void strictlyBoundBothCatalogAndRanges() throws Exception {
        new OvertureHttp(r -> part(r, "bytes 0-2/3", A, "identity", 3, PAYLOAD)).prefix(ID);
        assertThrows(IOException.class, () -> new OvertureHttp(r -> catalog(r, " ".repeat(524289))).catalog());
        var version = new OvertureHttp.Version(URI.create(BASE + ID + "/buildings.pmtiles"), A, 20000);
        for (OvertureHttp.Transport answer : List.<OvertureHttp.Transport>of(
                r -> status(r, 200), r -> status(r, 302), r -> status(r, 416),
                r -> part(r, "bytes 4-6/20000", A, "identity", 3, PAYLOAD),
                r -> part(r, "bytes 3-5/20001", A, "identity", 3, PAYLOAD),
                r -> part(r, "bytes 3-5/9999999999999999999", A, "identity", 3, PAYLOAD),
                r -> part(r, "bytes 3-5/20000", "W/" + A, "identity", 3, PAYLOAD),
                r -> part(r, "bytes 3-5/20000", B, "identity", 3, PAYLOAD),
                r -> part(r, "bytes 3-5/20000", A, "gzip", 3, PAYLOAD),
                r -> part(r, "bytes 3-5/20000", A, "identity", 2, PAYLOAD),
                r -> part(r, "bytes 3-5/20000", A, "identity", 3, new byte[2]),
                r -> part(r, "bytes 3-5/20000", A, "identity", 3, new byte[4]))) {
            assertThrows(IOException.class, () -> new OvertureHttp(answer).read(version, 3, 3));
        }
        var noFetch = new OvertureHttp(r -> { throw new AssertionError(); });
        assertThrows(IOException.class, () -> noFetch.read(version, Long.MAX_VALUE, 2));
        assertThrows(IOException.class, () -> noFetch.read(version, 19999, 2));
    }

    @Test void failedConditionOrChangedTagRefreshesOnceAndRetriesWholeTile() throws Exception {
        for (int code : List.of(403, 404, 410, 412, 206)) {
            AtomicInteger catalogs = new AtomicInteger();
            var archive = archive(request -> {
                if (catalog(request)) catalogs.incrementAndGet();
                if (catalog(request) || initial(request)) return good(request);
                if (catalogs.get() == 1) {
                    return code == 206 ? part(request, "bytes 17000-17002/9017000", B, "identity", 3, PAYLOAD)
                            : status(request, code);
                }
                return good(request);
            });
            assertEquals(EMPTY, archive.load(0, 1).outcome());
            assertEquals(DATA, archive.load(0, 0).outcome());
            assertEquals(2, catalogs.get());
        }
    }

    @Test void cooldownAndRetriesCannotEstablishOutageWithoutMoreAttempts() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        var archive = archive(request -> {
            if (attempts.incrementAndGet() <= 4) throw new IOException("Connection reset");
            return good(request);
        });
        assertThrows(IOException.class, () -> archive.load(0, 0));
        now = 4_999;
        assertThrows(IOException.class, () -> archive.load(0, 0));
        assertEquals(2, attempts.get());
        now = 60_000;
        var outage = archive.load(0, 0);
        assertEquals(UNREACHABLE, outage.outcome());
        assertEquals("", outage.release());
        assertEquals(0, outage.data().length);
        assertEquals(UNREACHABLE, archive.load(1, 0).outcome());
        assertEquals(4, attempts.get());
        now += 30_000;
        assertEquals(DATA, archive.load(1, 0).outcome());
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 502, 503})
    void retryableRepliesNeedTenMinutesAndNeverFanOutAcrossReleases(int code) throws Exception {
        var transport = new OvertureHttp.Transport() {
            int catalogs, failures, pauses;

            @Override public Reply send(HttpRequest request) {
                if (catalog(request)) {
                    catalogs++;
                    return catalog(request, """
                        {"latest":"2030-10-01.1","links":[
                         {"rel":"child","href":"https://stac.overturemaps.org/2030-09-01.0/catalog.json"}]}
                        """);
                }
                // Exercise both opening a release and reading a tile after a good header.
                if (now == 630_000 || (code == 502 && initial(request))) return good(request);
                failures++;
                return status(request, code);
            }

            @Override public void pause(URI uri, HttpResponse<?> response, int attempt) { pauses++; }
            @Override public void retryDelay() {}
        };
        var archive = archive(transport);
        for (long time : List.of(0L, 60_000L, 595_000L)) {
            now = time;
            assertThrows(IOException.class, () -> archive.load(0, 0), "HTTP " + code);
        }
        now = 600_000;
        assertEquals(UNUSABLE, archive.load(0, 0).outcome());
        now = 629_999;
        assertEquals(UNUSABLE, archive.load(1, 0).outcome());
        assertEquals(4, transport.catalogs);
        assertEquals(8, transport.failures);
        assertEquals(code == 429 || code == 503 ? 8 : 0, transport.pauses);
        now = 630_000;
        assertEquals(DATA, archive.load(0, 0).outcome());
        now++;
        assertThrows(IOException.class, () -> archive.load(0, 0));
    }

    @Test void slowDownPausesBeforeRetryAndDoesNotStartAnOutage() throws Exception {
        for (int code : List.of(429, 503)) {
            var attempts = new AtomicInteger();
            var archive = archive(request -> {
                if (attempts.incrementAndGet() == 1) return status(request, code);
                return good(request);
            });
            long start = System.nanoTime();
            try {
                assertEquals(DATA, archive.load(0, 0).outcome());
                assertEquals(4, attempts.get());
                assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(900));
            } finally {
                HostBackoff.clear(URI.create(CATALOG));
            }
        }
    }

    @Test void hostClocksAreIndependentAndInterruptionsNeverCount() throws Exception {
        var archive = archive(request -> {
            if (now == 0) throw new InterruptedException();
            if (now == 60_000 || !catalog(request)) throw new IOException("Connection reset");
            return good(request);
        });
        assertThrows(InterruptedException.class, () -> archive.load(0, 0));
        now = 60_000;
        assertThrows(IOException.class, () -> archive.load(0, 0));
        now = 120_000;
        assertThrows(IOException.class, () -> archive.load(0, 0));
        now += 60_000;
        assertEquals(UNREACHABLE, archive.load(0, 0).outcome());
        Thread.currentThread().interrupt();
        assertThrows(InterruptedException.class, () -> archive.load(0, 0));
    }

    @Test void schemaErrorsRetiredArchivesAndBrokenTileRepliesNeedTenMinutes() throws Exception {
        for (String problem : List.of("schema", "retired", "data")) {
            now = 0;
            var catalogs = new AtomicInteger();
            var archive = archive(request -> {
                if (catalog(request)) catalogs.incrementAndGet();
                if (now < 630_000) {
                    if (problem.equals("schema")) return catalog(request, "{\"unknown\":true}");
                    if (problem.equals("retired") && !catalog(request)) return status(request, 410);
                    if (problem.equals("data") && !initial(request)) return status(request, 200);
                }
                return good(request);
            });
            assertThrows(IOException.class, () -> archive.load(0, 0));
            assertEquals(problem.equals("schema") ? 1 : 2, catalogs.get());
            now = 595_000;
            assertThrows(IOException.class, () -> archive.load(0, 0));
            now = 600_000;
            assertEquals(UNUSABLE, archive.load(0, 0).outcome());
            now = 630_000;
            assertEquals(DATA, archive.load(0, 0).outcome());
        }
    }

    @Test void simultaneousLoadsShareHeaderAndTileAndWaitersCanLeave() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var waiting = new CountDownLatch(3);
        var interrupted = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        var archive = archive(request -> {
            attempts.incrementAndGet();
            if (catalog(request)) {
                entered.countDown();
                assertTrue(release.await(4, TimeUnit.SECONDS));
            }
            return good(request);
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> archive.load(0, 0));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var same = pool.submit(() -> {
                DataWaits.watch(wait -> { if (wait) waiting.countDown(); });
                return archive.load(0, 0);
            });
            var other = pool.submit(() -> {
                DataWaits.watch(wait -> { if (wait) waiting.countDown(); });
                return archive.load(1, 0);
            });
            var cancelled = pool.submit(() -> {
                DataWaits.watch(wait -> { if (wait) waiting.countDown(); });
                assertThrows(InterruptedException.class, () -> archive.load(0, 0));
                interrupted.countDown();
            });
            assertTrue(waiting.await(2, TimeUnit.SECONDS));
            assertTrue(cancelled.cancel(true));
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            release.countDown();
            assertEquals(DATA, first.get().outcome());
            assertSame(first.get(), same.get());
            assertEquals(DATA, other.get().outcome());
            assertEquals(4, attempts.get());
        }
    }

    @Test void lateOldTileCannotOverwriteTheReplacementSession() throws Exception {
        var oldRead = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var catalogs = new AtomicInteger();
        var archive = archive(request -> {
            if (catalog(request)) {
                catalogs.incrementAndGet();
                return good(request);
            }
            if (initial(request)) return prefix(request, catalogs.get() == 1 ? A : B);
            String range = request.headers().firstValue("Range").orElseThrow();
            if (request.headers().firstValue("If-Match").orElseThrow().equals(A)) {
                if (range.equals("bytes=17003-17005")) return status(request, 412);
                oldRead.countDown();
                assertTrue(release.await(4, TimeUnit.SECONDS));
                return good(request);
            }
            return part(request, "bytes " + range.substring(6) + "/9017000", B, "identity", 3, new byte[3]);
        });
        archive.load(0, 1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var old = pool.submit(() -> archive.load(0, 0));
            assertTrue(oldRead.await(2, TimeUnit.SECONDS));
            assertArrayEquals(new byte[3], archive.load(1, 0).data());
            release.countDown();
            assertArrayEquals(new byte[3], old.get().data());
            assertEquals(2, catalogs.get());
        }
    }
}
