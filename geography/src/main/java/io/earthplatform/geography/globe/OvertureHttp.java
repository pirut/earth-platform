package io.earthplatform.geography.globe;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/** Only the catalog may be fetched whole. Every PMTiles read belongs to one immutable S3 object. */
final class OvertureHttp {
    private static final URI CATALOG = URI.create("https://stac.overturemaps.org/catalog.json");
    private static final String BUCKET = "https://overturemaps-extras-us-west-2.s3.us-west-2.amazonaws.com/tiles/";
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final Semaphore TRANSFERS = new Semaphore(4, true);
    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]{1,19})-([0-9]{1,19})/([1-9][0-9]{0,18})");
    private static final Pattern ETAG = Pattern.compile("\"[!#-~]{1,256}\"");

    interface Transport {
        HttpResponse<InputStream> send(HttpRequest request) throws IOException, InterruptedException;

        default void pause(URI uri, HttpResponse<?> response, int attempt) {
            HostBackoff.pause(uri, response, attempt, "Overture");
        }

        default void retryDelay() throws InterruptedException { Thread.sleep(100); }
    }

    /** Neither attempt received a usable response because of transport failures. */
    static final class Unavailable extends IOException {
        Unavailable(IOException cause) { super("Overture unavailable", cause); }
    }

    /** The host answered. Wait for the next probe before trying any release again. */
    static final class RetryableReply extends IOException {
        RetryableReply(int status) { super("Overture HTTP " + status); }
    }

    private static final class BadReply extends IOException {
        BadReply(String message) { super(message); }
    }

    record Version(URI uri, String tag, long total) {}
    record Part(Version version, byte[] bytes) {}

    private final Transport transport;

    OvertureHttp() {
        this(request -> HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream()));
    }

    OvertureHttp(Transport transport) {
        this.transport = transport;
    }

    byte[] catalog() throws IOException, InterruptedException {
        return get(CATALOG, 0, 512 * 1024, null).bytes;
    }

    Part prefix(String release) throws IOException, InterruptedException {
        return get(URI.create(BUCKET + release + "/buildings.pmtiles"), 0, 16384, null);
    }

    byte[] read(Version object, long offset, int length) throws IOException, InterruptedException {
        if (offset < 0 || length < 1 || length > (8 << 20) || offset > object.total - length)
            throw new IOException("Invalid Overture range");
        return get(object.uri, offset, length, object).bytes;
    }

    private Part get(URI uri, long offset, int length, Version pinned) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(uri).timeout(TIMEOUT)
                .header("User-Agent", "EarthPlatform-Cities/1 (+https://github.com/pirut/earth-platform)")
                .header("Accept-Encoding", "identity");
        if (!uri.equals(CATALOG)) builder.header("Range", "bytes=" + offset + "-" + (offset + length - 1));
        if (pinned != null) builder.header("If-Match", pinned.tag);
        HttpRequest request = builder.build();
        DataWaits.before();
        try {
            RetryableReply reply = null;
            for (int attempt = 1; ; attempt++) {
                HostBackoff.await(uri);
                TRANSFERS.acquire();
                try {
                    HostBackoff.await(uri);
                    long start = System.nanoTime();
                    var response = transport.send(request);
                    try (var raw = response.body()) {
                        int status = response.statusCode();
                        if (HostBackoff.slowDown(status)) transport.pause(uri, response, attempt);
                        if (status == 429 || status == 408 || status >= 500)
                            throw new RetryableReply(status);
                        if (status != (uri.equals(CATALOG) ? 200 : 206))
                            throw new BadReply("Unexpected Overture HTTP " + status);
                        Part part = readBody(uri, raw, response.headers(), offset, length, pinned);
                        Downloads.count("Overture", part.bytes.length, System.nanoTime() - start);
                        return part;
                    }
                } catch (BadReply invalid) {
                    throw invalid;
                } catch (IOException failed) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    // A connection reset on retry cannot erase the first HTTP reply.
                    if (failed instanceof RetryableReply status) reply = status;
                    if (attempt >= 2) {
                        if (reply != null) throw reply;
                        throw new Unavailable(failed);
                    }
                } finally {
                    TRANSFERS.release();
                }
                transport.retryDelay();
            }
        } finally {
            DataWaits.after();
        }
    }

    private static Part readBody(URI uri, InputStream raw, HttpHeaders headers, long offset, int length,
                                 Version pinned) throws IOException {
        if (!"identity".equalsIgnoreCase(header(headers, "Content-Encoding", "identity")))
            throw new BadReply("Encoded Overture response");
        Version version = null;
        int limit = length;
        if (!uri.equals(CATALOG)) {
            var match = RANGE.matcher(header(headers, "Content-Range", ""));
            String tag = header(headers, "ETag", "");
            if (!match.matches() || !ETAG.matcher(tag).matches())
                throw new BadReply("Missing or invalid Overture Content-Range or ETag");
            long total = number(match.group(3));
            version = new Version(uri, tag, total);
            if (pinned != null && !pinned.equals(version)) throw new BadReply("Overture archive changed");
            if (pinned == null) limit = (int) Math.min(length, total);
            if (number(match.group(1)) != offset || number(match.group(2)) != offset + limit - 1)
                throw new BadReply("Wrong Overture Content-Range");
        }
        String size = header(headers, "Content-Length", null);
        long declared = size == null ? -1 : number(size);
        if (declared > limit || (version != null && size != null && declared != limit))
            throw new BadReply("Wrong Overture Content-Length");
        try (var deadline = new BodyDeadline(raw, TIMEOUT)) {
            byte[] bytes = deadline.stream().readNBytes(limit + 1);
            if (deadline.timedOut()) throw new HttpTimeoutException("Overture body stalled");
            if (bytes.length > limit || (version != null && bytes.length != limit)
                    || (size != null && bytes.length != declared))
                throw new BadReply("Wrong Overture body length");
            return new Part(version, bytes);
        }
    }

    private static String header(HttpHeaders headers, String key, String fallback) throws IOException {
        var values = headers.allValues(key);
        if (values.size() > 1) throw new BadReply("Duplicate " + key);
        return values.isEmpty() ? fallback : values.getFirst();
    }

    private static long number(String value) throws IOException {
        try {
            if (!value.isEmpty() && value.charAt(0) >= '0' && value.charAt(0) <= '9') return Long.parseLong(value);
        } catch (NumberFormatException ignored) {}
        throw new BadReply("Invalid Overture byte count");
    }
}
