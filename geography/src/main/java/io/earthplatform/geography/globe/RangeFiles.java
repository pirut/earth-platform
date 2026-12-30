package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP range reads for the globe's streamed rasters: bounded in concurrency, retried, shared by
 * every caller waiting on the same piece (single flight). Their disk caches are written through
 * {@link DiskCache#write(java.nio.file.Path, byte[])}.
 */
final class RangeFiles implements AutoCloseable {
    interface Load<T> { T get() throws IOException, InterruptedException; }
    /** Passed by every transfer, retries included, once it has its slot and right before it asks the server. */
    interface Gate { void pass() throws InterruptedException; }

    /** Response-validation failure on HTTP 206 (missing/malformed Content-Range or unexpected length); tile-specific, not a host transport outage. */
    static final class InvalidRangeResponseException extends IOException {
        InvalidRangeResponseException(String message) { super(message); }
        InvalidRangeResponseException(String message, Throwable cause) { super(message, cause); }
    }

    /** Distinguishes confirmed missing (404) from forbidden (403) so callers never poison disk caches on transient 403s. */
    enum FetchStatus { OK, NOT_FOUND, FORBIDDEN }

    record FetchResult(FetchStatus status, byte[] bytes) {
        static final FetchResult NOT_FOUND = new FetchResult(FetchStatus.NOT_FOUND, null);
        static final FetchResult FORBIDDEN = new FetchResult(FetchStatus.FORBIDDEN, null);

        static FetchResult ok(byte[] bytes) { return new FetchResult(FetchStatus.OK, bytes); }
        boolean isOk() { return status == FetchStatus.OK; }
        boolean isNotFound() { return status == FetchStatus.NOT_FOUND; }
        boolean isForbidden() { return status == FetchStatus.FORBIDDEN; }
    }

    /** Hard cap on full-body HTTP 200 fallback responses when a server ignores {@code Range}. */
    static final long MAX_FALLBACK_BYTES = 32L << 20;
    /** Alias for {@link #MAX_FALLBACK_BYTES}. */
    static final long MAX_UNRANGED_BODY_BYTES = MAX_FALLBACK_BYTES;
    /** Maximum error body bytes drained to keep HTTP/1.1 connections reusable across 403/404/5xx responses. */
    private static final int MAX_ERROR_DRAIN_BYTES = 65_536;

    /** Versioned marker written to {@code .none} disk cache files on confirmed HTTP 404 responses. */
    static final byte[] CONFIRMED_NOT_FOUND_MARKER = new byte[] {'4', '0', '4', '\n'};

    /** Whether {@code path} holds a versioned confirmed-404 marker rather than a legacy 0-byte {@code .none} file. */
    static boolean isConfirmedNotFoundMarker(Path path) {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
            if (Files.size(path) != CONFIRMED_NOT_FOUND_MARKER.length) return false;
            return Arrays.equals(DiskCache.read(path), CONFIRMED_NOT_FOUND_MARKER);
        } catch (IOException unreadable) {
            return false;
        }
    }

    private final String what, agent;
    private final String expectedETag;
    private volatile EditionChanged editionChanged;

    /** An optional mosaic was replaced in place. Never decode its new bytes with old offsets. */
    static final class EditionChanged extends RuntimeException {
        private static final long serialVersionUID = 1L;
        EditionChanged(String message) { super(message); }
    }
    private final Duration timeout;
    private final long maxFallbackBytes;
    /** Times a read is tried before it fails. */
    static final int TRIES = 3;
    private final HttpClient http;
    private final Semaphore transfers;
    private final ExecutorService executor;
    private volatile boolean closed;
    /** Lets a source keep its transfers back for a while. */
    volatile Gate gate = () -> {};
    private final boolean strict;
    final AtomicLong downloads = new AtomicLong(), diskHits = new AtomicLong(), failures = new AtomicLong();

    /** @param what what is read, for messages ("Land cover"); {@code agent} names the dataset to servers */
    RangeFiles(String what, String agent, String threadName, int maxConcurrentTransfers, Duration timeout) {
        this(what, agent, threadName, maxConcurrentTransfers, timeout, MAX_FALLBACK_BYTES);
    }

    RangeFiles(String what, String agent, String threadName, int maxConcurrentTransfers, Duration timeout, long maxFallbackBytes) {
        this(what, agent, threadName, maxConcurrentTransfers, timeout, maxFallbackBytes, null);
    }

    RangeFiles(String what, String agent, String threadName, int maxConcurrentTransfers, Duration timeout,
               long maxFallbackBytes, String expectedETag) {
        this(what, agent, threadName, maxConcurrentTransfers, timeout, maxFallbackBytes, expectedETag, false);
    }
    /**
     * @param strict only a ranged reply naming another strong ETag says the file was replaced (one with a weak
     *               ETag or none is refused and asked again), and a transfer broken off by {@link #close} is
     *               not retried or held against the host
     */
    RangeFiles(String what, String agent, String threadName, int maxConcurrentTransfers, Duration timeout,
               long maxFallbackBytes, String expectedETag, boolean strict) {
        this.strict = strict;
        this.expectedETag = expectedETag;
        this.what = what;
        this.agent = agent;
        this.timeout = timeout;
        this.maxFallbackBytes = Math.max(1L, maxFallbackBytes);
        this.transfers = new Semaphore(maxConcurrentTransfers);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                maxConcurrentTransfers, maxConcurrentTransfers, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), NamedThreads.daemon(threadName));
        pool.allowCoreThreadTimeOut(true);
        this.executor = pool;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).executor(executor).build();
    }

    /** The bytes of a file from offset, or null when the file does not exist (404 or 403). */
    byte[] fetch(URI uri, long offset, int length) throws IOException, InterruptedException {
        FetchResult result = fetchResult(uri, offset, length);
        return result.isOk() ? result.bytes() : null;
    }

    /** The bytes of a file ground cannot do without: exactly {@code length} of them, or a {@link MissingTerrainException} that says which host did not send them and why. */
    byte[] fetchNeeded(URI uri, long offset, int length, String message) throws IOException, InterruptedException {
        FetchResult result = fetchResult(uri, offset, length, response -> {
            // Not the range asked for but some page, as a filtered network's or a sign-in's: asking again brings the same.
            if (response.statusCode() == 200) throw wrong(uri, offset, length, message + ": the server sent something else");
        });
        if (!result.isOk() || result.bytes().length != length) throw missing(uri, offset, length, result, message);
        return result.bytes();
    }

    /** Makes something of a piece of a file, or fails when it cannot be that piece. */
    interface Reader<T> { T read(byte[] bytes) throws IOException; }

    /** As {@link #fetchNeeded(URI, long, int, String)}, read: bytes that cannot be made anything of are no answer either. The caller caches them only after this. */
    <T> T fetchNeeded(URI uri, long offset, int length, String message, Reader<T> reader) throws IOException, InterruptedException {
        return accept(uri, offset, length, message, fetchNeeded(uri, offset, length, message), reader);
    }

    /** Reads bytes that came for part of a file. Only once they are read has the file been delivered. */
    <T> T accept(URI uri, long offset, long length, String message, byte[] bytes, Reader<T> reader) {
        T read;
        try { read = reader.read(bytes); }
        catch (IOException | RuntimeException unsound) { throw wrong(uri, offset, length, message + ": " + unsound); }
        accepted(uri, offset, length);
        return read;
    }

    /** These bytes of a file came and were read. */
    void accepted(URI uri, long offset, long length) { GroundWaits.delivered(uri, offset, length); }

    /** The exception for part of a file in whose place the host sent something else. */
    MissingTerrainException wrong(URI uri, long offset, long length, String message) {
        return HostBackoff.missing(uri, offset, length, what, HostBackoff.WRONG_ANSWER, HostBackoff.clock(), message);
    }

    /** The exception for a reply that is not the file asked for, naming its host. */
    MissingTerrainException missing(URI uri, long offset, long length, FetchResult result, String message) {
        int status = result.isForbidden() ? 403 : result.isNotFound() ? 404 : HostBackoff.WRONG_ANSWER;
        return HostBackoff.missing(uri, offset, length, what, status, HostBackoff.clock(), message);
    }

    /** How long a 403 is believed before the file is asked for again. */
    static final long FORBIDDEN_TTL_NANOS = TimeUnit.MINUTES.toNanos(10);
    private static final int MAX_FORBIDDEN_ENTRIES = 4096;
    private final ConcurrentHashMap<URI, Long> forbiddenUntil = new ConcurrentHashMap<>();

    /**
     * Whether a {@code .none} marker settles that a file is absent. A versioned marker (written on a
     * confirmed 404) does. An older empty marker was also written on 403, which a filtered network
     * (school, office, a virus scanner's web shield) answers for files that do exist, so online it is
     * asked again once; offline it is all there is and is believed.
     */
    static boolean settledMissing(Path missing, boolean allowNetwork) {
        if (missing == null || !Files.exists(missing, LinkOption.NOFOLLOW_LINKS)) return false;
        return !allowNetwork || isConfirmedNotFoundMarker(missing);
    }

    /** Marks a file absent for good: only for a confirmed 404, or data that was read whole and holds nothing. */
    static void markMissing(Path missing) {
        if (missing != null) DiskCache.save(missing, CONFIRMED_NOT_FOUND_MARKER);
    }

    /**
     * As {@link #fetch}, for sources that keep a {@code .none} marker beside absent files: null when
     * the file is absent. Only a 404 writes the marker. A 403 is remembered in memory for a while and
     * then asked again, so one session on a filtered network does not blank those places for good.
     */
    byte[] fetchOrMark(URI uri, long offset, int length, Path missing) throws IOException, InterruptedException {
        return fetchOrMarkResult(uri, offset, length, missing).bytes();
    }

    /** As {@link #fetchOrMark}, telling an absent file from a refused one whether or not the marker can be written. */
    FetchResult fetchOrMarkResult(URI uri, long offset, int length, Path missing) throws IOException, InterruptedException {
        Long until = forbiddenUntil.get(uri);
        if (until != null) {
            if (System.nanoTime() - until < 0) return FetchResult.FORBIDDEN;
            forbiddenUntil.remove(uri, until);
        }
        FetchResult result = fetchResult(uri, offset, length);
        if (result.isOk()) {
            // An older build's empty marker may sit here from a refusal: left, it would be believed again offline.
            try { java.nio.file.Files.deleteIfExists(missing); } catch (IOException | RuntimeException ignored) { }
            return result;
        }
        if (result.isNotFound()) {
            markMissing(missing);
        } else {
            long now = System.nanoTime();
            if (forbiddenUntil.size() >= MAX_FORBIDDEN_ENTRIES) {
                forbiddenUntil.values().removeIf(end -> now - end >= 0);
                if (forbiddenUntil.size() >= MAX_FORBIDDEN_ENTRIES) forbiddenUntil.clear();
            }
            forbiddenUntil.put(uri, now + FORBIDDEN_TTL_NANOS);
        }
        return result;
    }

    /** For tests: as when {@link #FORBIDDEN_TTL_NANOS} have gone by. */
    void forgetRefusals() { forbiddenUntil.clear(); }

    /** Typed range read distinguishing 200/206 bytes from 404 (not found) and 403 (forbidden). */
    FetchResult fetchResult(URI uri, long offset, int length) throws IOException, InterruptedException {
        return fetchResult(uri, offset, length, response -> {});
    }

    /** As above, showing each 200, 206 or 416 reply to {@code check} before it is used; what it throws ends the read, an {@link UncheckedIOException} only that try. */
    FetchResult fetchResult(URI uri, long offset, int length, Consumer<HttpResponse<?>> check) throws IOException, InterruptedException {
        DataWaits.before();
        try { return transfer(uri, offset, length, check); }
        catch (MissingTerrainException missing) {
            // What fails before anything is asked for knows the host alone.
            HostBackoff.Trouble trouble = missing.trouble();
            if (trouble == null || trouble.length() != HostBackoff.WHOLE) throw missing;
            throw new MissingTerrainException(missing.getMessage(), trouble.of(offset, length));
        }
        finally { DataWaits.after(); }
    }

    /**
     * As above, from the edition of the file with the ETag given. An answer with another, as a login page or a file uploaded
     * again gives, fails this read alone: the terrain waits.
     */
    FetchResult fetchResult(URI uri, long offset, int length, String edition) throws IOException, InterruptedException {
        return fetchResult(uri, offset, length, response -> {
            if (!edition.equals(response.headers().firstValue("ETag").orElse(""))) throw wrong(uri, offset, length, what + " server answered " + uri + " with something else, or another edition");
        });
    }

    private FetchResult transfer(URI uri, long offset, int length, Consumer<HttpResponse<?>> check) throws IOException, InterruptedException {
        if (offset < 0 || length <= 0 || offset > Long.MAX_VALUE - (long) length) {
            throw new IllegalArgumentException("Invalid range " + offset + "+" + length);
        }
        checkEdition();
        long rangeEnd = offset + (long) length - 1;
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "earth-platform/" + agent)
                .header("Range", "bytes=" + offset + "-" + rangeEnd).GET().build();
        IOException last = null;
        int lastStatus = HostBackoff.NO_ANSWER;
        long started = HostBackoff.clock();
        // TRIES tries for ordinary failures; a host asking us to slow down is waited out a few more times.
        for (int attempt = 0, slowed = 0; attempt < TRIES; attempt++) {
            checkEdition();
            if (attempt > 0) Thread.sleep(250L << attempt);
            LineLimit.LINE.acquire(transfers, uri, what, slowed > 0);
            long begun = HostBackoff.clock();
            try {
                gate.pass();
                checkEdition();
                long start = System.nanoTime();
                HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                HostBackoff.began(uri, response.statusCode());
                LineLimit.LINE.began(uri, HostBackoff.clock() - begun);
                InputStream rawStream = response.body();
                BodyDeadline bodyDeadline = new BodyDeadline(rawStream, timeout, uri);
                try (rawStream; InputStream bodyStream = bodyDeadline.stream()) {
                    int status = response.statusCode();
                    if (status == 206 || status == 200) {
                        // A mutable mosaic can get a completely different block directory on update.
                        // Never combine its new ranges with an earlier edition's cached offsets.
                        String tag = response.headers().firstValue("ETag").orElse("");
                        if (expectedETag != null && !expectedETag.equals(tag)) {
                            if (strict && (status != 206 || tag.isEmpty() || tag.startsWith("W/"))) {
                                drainSmall(bodyStream, MAX_ERROR_DRAIN_BYTES);
                                throw new InvalidRangeResponseException("Reply does not name the pinned edition of " + uri);
                            }
                            editionChanged = new EditionChanged(what + " edition changed at " + uri);
                            drainSmall(bodyStream, MAX_ERROR_DRAIN_BYTES);
                            throw editionChanged;
                        }
                        check.accept(response);
                        byte[] body = readBoundedBody(
                                uri,
                                status,
                                offset,
                                length,
                                response.headers().firstValueAsLong("Content-Length"),
                                response.headers().allValues("Content-Range"),
                                bodyStream);
                        // A stream closed by the deadline can read as a clean end: never pass a cut body on as whole.
                        if (bodyDeadline.timedOut()) throw new IOException("Body cut by the deadline");
                        HostBackoff.answered(uri);
                        downloads.incrementAndGet();
                        Downloads.count(what, body.length, System.nanoTime() - start);
                        return FetchResult.ok(body);
                    }
                    // Drain small error bodies so HTTP/1.1 keep-alive connections remain reusable.
                    drainSmall(bodyStream, MAX_ERROR_DRAIN_BYTES);
                    // "No such range" from a file that should hold it: a caller tracking the file's version wants to know.
                    if (status == 416) check.accept(response);
                    if (status >= 500 && !HostBackoff.slowDown(status)) HostBackoff.failed(uri, what, "HTTP " + status);
                    else HostBackoff.answered(uri);
                    if (status == 404) return FetchResult.NOT_FOUND;
                    if (status == 403) {
                        HostBackoff.refused(uri, what);
                        return FetchResult.FORBIDDEN;
                    }
                    last = new IOException("HTTP " + status + " for " + uri);
                    lastStatus = status;
                    if (HostBackoff.slowDown(status) && ++slowed < HostBackoff.ATTEMPTS) {
                        HostBackoff.pause(uri, response, slowed, what, begun);
                        attempt--;
                    }
                } catch (IOException bodyFailure) {
                    if (bodyDeadline.timedOut()) {
                        throw new HttpTimeoutException("Body read stalled for " + timeout.toMillis() + " ms for " + uri);
                    }
                    throw bodyFailure;
                } finally {
                    bodyDeadline.close();
                }
            } catch (InterruptedIOException interrupted) {
                throw interrupted;
            } catch (InvalidRangeResponseException invalid) {
                last = invalid;
                lastStatus = HostBackoff.WRONG_ANSWER;
                // Tile-specific response validation failure: never count as a host-wide transport failure.
            } catch (UncheckedIOException refused) {
                lastStatus = HostBackoff.WRONG_ANSWER;
                last = refused.getCause(); // The check refused this reply: tried again, and no fault of the host.
            } catch (IOException failure) {
                // Our own close broke it off: no retry, and nothing to hold against the host.
                if (strict && closed) throw new MissingTerrainException(what + " reader was closed");
                last = failure;
                lastStatus = HostBackoff.NO_ANSWER;
                if (failure instanceof HttpTimeoutException) LineLimit.LINE.timedOut(uri);
                HostBackoff.failed(uri, what, failure, begun);
            } finally {
                LineLimit.LINE.release(transfers);
            }
        }
        throw HostBackoff.missing(uri, what, lastStatus, started, what + " download failed after retries: " + uri + " (" + last + ")");
    }

    /** Disk caches are checked by callers first; only new transfers are suppressed for this session. */
    private void checkEdition() {
        EditionChanged changed = editionChanged;
        if (changed != null) throw changed;
    }

    private static void drainSmall(InputStream stream, int maxBytes) {
        byte[] scratch = new byte[Math.min(4096, maxBytes)];
        int remaining = maxBytes;
        try {
            while (remaining > 0) {
                int read = stream.read(scratch, 0, Math.min(scratch.length, remaining));
                if (read < 0) return;
                remaining -= read;
            }
        } catch (IOException ignored) {
            // Best-effort drain for connection reuse; status code is already known.
        }
    }

    record ContentRange(long start, long end, long total) {
        long length() { return end - start + 1; }
    }

    private static boolean isAsciiDigits(String text, int start, int end) {
        if (start >= end) return false;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isAsciiBytesPrefix(String header) {
        return header.length() >= 6
                && (header.charAt(0) == 'b' || header.charAt(0) == 'B')
                && (header.charAt(1) == 'y' || header.charAt(1) == 'Y')
                && (header.charAt(2) == 't' || header.charAt(2) == 'T')
                && (header.charAt(3) == 'e' || header.charAt(3) == 'E')
                && (header.charAt(4) == 's' || header.charAt(4) == 'S')
                && header.charAt(5) == ' ';
    }

    /**
     * Validates strict RFC 9110 §14.4 {@code bytes <digits>-<digits>/(<digits>|*)} ASCII grammar
     * (matching the {@code bytes} range unit ASCII case-insensitively per RFC 9110 §14.1 while
     * rejecting signs, extra spaces, leading/trailing whitespace, and non-ASCII digits). Unknown
     * totals ({@code /*}) return {@code total = -1L} and are rejected on short reads where EOF cannot be proven.
     */
    static ContentRange parseContentRange(String header, URI uri) throws InvalidRangeResponseException {
        if (header == null || !isAsciiBytesPrefix(header)) {
            throw new InvalidRangeResponseException("Unsupported HTTP 206 Content-Range '" + header + "' for " + uri);
        }
        int startPos = 6;
        int dash = header.indexOf('-', startPos);
        int slash = header.indexOf('/', dash + 1);
        if (dash <= startPos || slash <= dash + 1 || slash >= header.length() - 1) {
            throw new InvalidRangeResponseException("Malformed HTTP 206 Content-Range '" + header + "' for " + uri);
        }
        if (!isAsciiDigits(header, startPos, dash) || !isAsciiDigits(header, dash + 1, slash)) {
            throw new InvalidRangeResponseException("Malformed HTTP 206 Content-Range '" + header + "' for " + uri);
        }
        boolean unknownTotal = slash + 2 == header.length() && header.charAt(slash + 1) == '*';
        if (!unknownTotal && !isAsciiDigits(header, slash + 1, header.length())) {
            throw new InvalidRangeResponseException("Malformed HTTP 206 Content-Range '" + header + "' for " + uri);
        }
        try {
            long start = Long.parseLong(header, startPos, dash, 10);
            long end = Long.parseLong(header, dash + 1, slash, 10);
            long total;
            if (unknownTotal) {
                total = -1L;
            } else {
                total = Long.parseLong(header, slash + 1, header.length(), 10);
                if (total <= 0) {
                    throw new InvalidRangeResponseException("Non-positive HTTP 206 Content-Range total '" + header + "' for " + uri);
                }
            }
            if (start < 0 || end < start || end == Long.MAX_VALUE) {
                throw new InvalidRangeResponseException("Invalid HTTP 206 Content-Range bounds '" + header + "' for " + uri);
            }
            if (total > 0 && end >= total) {
                throw new InvalidRangeResponseException("Out-of-bounds HTTP 206 Content-Range '" + header + "' for " + uri);
            }
            return new ContentRange(start, end, total);
        } catch (NumberFormatException malformed) {
            throw new InvalidRangeResponseException("Malformed HTTP 206 Content-Range '" + header + "' for " + uri, malformed);
        }
    }

    private byte[] readBoundedBody(URI uri, int status, long offset, int length,
                                   OptionalLong contentLength, List<String> contentRangeHeaders,
                                   InputStream stream) throws IOException {
        if (status == 200) {
            // Strictly enforce the independent HTTP 200 fallback cap regardless of requested length.
            long limit = maxFallbackBytes;
            if (contentLength.isPresent() && contentLength.getAsLong() > limit) {
                throw wrong(uri, offset, length, what + " server returned oversized HTTP 200 body (" + contentLength.getAsLong() + " bytes, limit " + limit + "): " + uri);
            }
            if (offset > limit || offset + (long) length > limit) {
                throw wrong(uri, offset, length, what + " server ignored Range request (HTTP 200) for oversized range " + offset + "+" + length + " exceeding limit " + limit + ": " + uri);
            }
            byte[] scratch = new byte[8192];
            // Skip prefix up to offset without buffering it.
            long remainingSkip = offset;
            while (remainingSkip > 0) {
                int want = (int) Math.min(scratch.length, remainingSkip);
                int read = stream.read(scratch, 0, want);
                if (read < 0) {
                    // A whole file shorter than the offset has nothing there; a body that ended early is not that.
                    if (contentLength.isPresent() && contentLength.getAsLong() > offset - remainingSkip) {
                        throw new InvalidRangeResponseException("Truncated HTTP 200 body (" + (offset - remainingSkip) + " of " + contentLength.getAsLong() + " bytes) for " + uri);
                    }
                    return new byte[0];
                }
                remainingSkip -= read;
            }
            // Buffer at most the requested length bytes and return immediately once filled.
            int initialCap = Math.min(length, 65536);
            ByteArrayOutputStream out = new ByteArrayOutputStream(initialCap);
            int remainingTake = length;
            while (remainingTake > 0) {
                int want = Math.min(scratch.length, remainingTake);
                int read = stream.read(scratch, 0, want);
                if (read < 0) break;
                out.write(scratch, 0, read);
                remainingTake -= read;
            }
            if (contentLength.isPresent()) {
                long expected = Math.max(0L, Math.min((long) length, contentLength.getAsLong() - offset));
                if (out.size() != expected) {
                    throw new InvalidRangeResponseException("Truncated HTTP 200 body (" + out.size() + " of " + expected + " bytes wanted) for " + uri);
                }
            }
            return out.toByteArray();
        }
        // HTTP 206 partial content: require exactly one valid Content-Range header and enforce exact length & EOF rules.
        if (contentRangeHeaders.size() != 1) {
            throw new InvalidRangeResponseException(contentRangeHeaders.isEmpty()
                    ? "HTTP 206 missing Content-Range header for " + uri
                    : "HTTP 206 duplicate Content-Range headers (" + contentRangeHeaders.size() + ") for " + uri);
        }
        String contentRangeHeader = contentRangeHeaders.get(0);
        ContentRange range = parseContentRange(contentRangeHeader, uri);
        if (range.start() != offset) {
            throw new InvalidRangeResponseException("HTTP 206 Content-Range start " + range.start() + " != requested offset " + offset + " for " + uri);
        }
        long rangeLength = range.length();
        if (rangeLength > (long) length) {
            throw new InvalidRangeResponseException("HTTP 206 Content-Range length " + rangeLength + " exceeds requested " + length + " for " + uri);
        }
        if (rangeLength < (long) length && (range.total() <= 0 || range.end() + 1 != range.total())) {
            throw new InvalidRangeResponseException("Short HTTP 206 Content-Range '" + contentRangeHeader + "' before EOF (requested " + length + " bytes from " + offset + ") for " + uri);
        }
        if (contentLength.isPresent() && contentLength.getAsLong() != rangeLength) {
            throw new InvalidRangeResponseException("HTTP 206 Content-Length " + contentLength.getAsLong() + " != Content-Range length " + rangeLength + " for " + uri);
        }
        long expectedLength = rangeLength;
        byte[] scratch = new byte[8192];
        int initialCap = (int) Math.min(Math.max(0L, expectedLength), 65536L);
        ByteArrayOutputStream out = new ByteArrayOutputStream(initialCap);
        long totalRead = 0;
        while (true) {
            int read = stream.read(scratch, 0, scratch.length);
            if (read < 0) break;
            totalRead += read;
            if (totalRead > expectedLength) {
                throw new InvalidRangeResponseException("HTTP 206 body exceeded expected length (" + expectedLength + " bytes) for " + uri);
            }
            out.write(scratch, 0, read);
        }
        if (totalRead != expectedLength) {
            throw new InvalidRangeResponseException("Truncated HTTP 206 body (" + totalRead + " of " + expectedLength + " bytes) for " + uri);
        }
        return out.toByteArray();
    }

    /**
     * Runs loads all at once, each on its own virtual thread, so as many transfers run together as
     * the transfer limit allows (a parallel stream would stop at the processor count). Waits for
     * all of them, then rethrows the first failure.
     */
    static void all(java.util.List<Runnable> loads) {
        RuntimeException first = null;
        boolean inherited = MemoryPressure.inHeavy();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.List<Future<?>> running = new java.util.ArrayList<>(loads.size());
            for (Runnable load : loads) {
                running.add(threads.submit(() -> MemoryPressure.runWithInheritedHeavy(inherited, () -> MemoryPressure.runHeavy(load))));
            }
            for (Future<?> load : running) {
                try { DataWaits.get(load); }
                catch (ExecutionException failed) {
                    if (first == null) first = failed.getCause() instanceof RuntimeException runtime ? runtime : new MissingTerrainException(String.valueOf(failed.getCause()));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new MissingTerrainException("Interrupted while prefetching");
                }
            }
        }
        if (first != null) throw first;
    }

    /** Loads a piece once however many callers want it at the same time; a failure is retried by the next caller. */
    <K, T> T singleFlight(Map<K, CompletableFuture<T>> flights, K key, Load<T> load, String piece) {
        TickShare.giveWay();
        CompletableFuture<T> mine = new CompletableFuture<>(), shared = flights.putIfAbsent(key, mine);
        if (shared == null) {
            try {
                MemoryPressure.runHeavy(() -> {
                    try { mine.complete(load.get()); }
                    catch (Throwable failure) { failures.incrementAndGet(); mine.completeExceptionally(failure); }
                });
            } finally { flights.remove(key, mine); }
            shared = mine;
        }
        return await(shared, piece);
    }

    <T> T await(CompletableFuture<T> future, String piece) {
        try {
            return DataWaits.get(future, timeout.toMillis() * 4, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted waiting for " + piece);
        } catch (TimeoutException late) {
            throw new MissingTerrainException("Timed out waiting for " + piece);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof EditionChanged changed) throw changed;
            if (failed.getCause() instanceof MissingTerrainException missing) throw missing;
            throw new MissingTerrainException(piece + " failed: " + failed.getCause());
        }
    }

    @Override public void close() {
        closed = true;
        try { http.shutdownNow(); } catch (Throwable ignored) { /* best-effort shutdown */ }
        executor.shutdownNow();
    }
}
