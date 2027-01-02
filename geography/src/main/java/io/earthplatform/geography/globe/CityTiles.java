package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Immutable first-visit snapshots for unedited cubes, which can be regenerated years later.
 * The shared terrain cache is evictable. These files instead travel with the save.
 * OpenFreeMap, © OpenMapTiles, © OpenStreetMap contributors (ODbL).
 */
final class CityTiles {
    static final int ZOOM = 14, SIDE = 1 << ZOOM;
    private static final int MAX_BYTES = 8 << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final Semaphore TRANSFERS = new Semaphore(4, true);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private static final Pattern VERSION = Pattern.compile("/planet/([0-9]{8}_[0-9]{6}_pt)/");
    /**
     * In timeouts: the longest one file's tries may take together, about one reply that trickles as long as it may, and how
     * long they may have failed for another to begin, so that one which hears nothing is repeated once. Waiting for its turn
     * and pauses asked for are not counted, nor is the catalogue read before a tile.
     */
    private static final double LONGEST = 1 + BodyDeadline.TOTAL_FACTOR, REPEAT = 1.5;
    private final Duration timeout;
    private final Path path;
    private final URI planet;
    private final boolean online;
    /** Whether tiles are read with their building uses. Files on disk are the same either way. */
    private final boolean uses, ruins;
    /** The zoom read, and whether only the {@link RoadLines} of its tiles are wanted. */
    private final int zoom;
    private final boolean roads;
    /** What it is called where a file does not come. */
    private final String what;
    private final RotatingCache<Long, Snapshot> loaded = new RotatingCache<>(32);
    private final ConcurrentHashMap<Long, CompletableFuture<Snapshot>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(loaded::shed);
    private boolean noticeWritten;
    private String edition;
    private long lastRefresh;
    private static final long REFRESH_INTERVAL = Duration.ofMinutes(5).toNanos();

    /** One tile's map: the city's, or in a source of roads only its lines. */
    record Snapshot(String edition, CityTile tile, RoadLines lines) {}

    CityTiles(Path path, URI planet, boolean online) { this(path, planet, online, false); }

    CityTiles(Path path, URI planet, boolean online, boolean uses) { this(path, planet, online, uses, false); }
    CityTiles(Path path, URI planet, boolean online, boolean uses, Duration timeout) { this(path, planet, online, uses, false, timeout); }
    CityTiles(Path path, URI planet, boolean online, boolean uses, boolean ruins) { this(path, planet, online, uses, ruins, TIMEOUT); }

    CityTiles(Path path, URI planet, boolean online, boolean uses, boolean ruins, Duration timeout) {
        this(path, planet, online, uses, ruins, timeout, ZOOM, false);
    }

    /** Only the roads and railways of the tiles of {@link RoadMap#ZOOM}, or the buildings of a finer zoom's. */
    static CityTiles roads(Path path, URI planet, boolean online, int zoom, Duration timeout) {
        return new CityTiles(path, planet, online, false, false, timeout, zoom, true);
    }

    /** As {@link #at}. @param begins told each time a transfer for the tile begins: until then it waits its turn */
    Snapshot at(int x, int y, Runnable begins) {
        beginning.set(begins);
        try { return at(x, y); }
        finally { beginning.remove(); }
    }
    private final ThreadLocal<Runnable> beginning = new ThreadLocal<>();

    private CityTiles(Path path, URI planet, boolean online, boolean uses, boolean ruins, Duration timeout, int zoom, boolean roads) {
        this.zoom = zoom;
        this.roads = roads;
        this.what = roads ? "Roads" : "Cities";
        this.timeout = timeout;
        this.path = path;
        this.planet = planet;
        this.online = online;
        this.uses = uses;
        this.ruins = ruins;
    }

    Snapshot at(int x, int y) {
        int wrapped = Math.floorMod(x, 1 << zoom);
        long key = ((long) wrapped << 32) | (y & 0xffffffffL);
        Snapshot old = loaded.get(key);
        if (old != null) return old;
        return RotatingCache.singleFlight(loading, key, () -> {
            Snapshot ready = loaded.get(key);
            if (ready != null) return ready;
            try {
                Snapshot result = read(wrapped, y);
                loaded.put(key, result);
                return result;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MissingTerrainException("Interrupted reading map tile " + wrapped + "/" + y);
            } catch (IOException failed) {
                String message = (roads ? "Road" : "City") + " tile " + wrapped + "/" + y + ": " + failed.getMessage();
                if (failed instanceof NotSent not) throw HostBackoff.missing(not.uri, what, not.status, not.since, message);
                if (failed instanceof Gone gone) throw HostBackoff.missing(gone.uri, what, gone.status, HostBackoff.clock(), message);
                throw new MissingTerrainException(message);
            }
        });
    }

    private Snapshot read(int x, int y) throws IOException, InterruptedException {
        Path file = path.resolve(Integer.toString(x)).resolve(y + ".mvt.gz");
        String savedEdition = null;
        if (Files.exists(file)) {
            try (var in = open(file)) {
                String version = in.readUTF();
                if (!VERSION.matcher("/planet/" + version + "/").matches()) throw new IOException("Invalid city edition");
                savedEdition = version;
                int size = in.readInt();
                byte[] data = bounded(in, MAX_BYTES);
                if (data.length != size) throw new IOException("Incomplete city snapshot");
                return snapshot(version, data);
            } catch (IOException corrupt) {
                // Only repair a damaged payload if its original edition can still be identified.
                // Never overwrite a snapshot with a different map, or discard it on a read error.
                if (!online || savedEdition == null) throw corrupt;
            }
        }
        if (!online) throw new IOException("Unavailable offline");
        String version = savedEdition != null ? savedEdition : version(null);
        String tilePath = "/" + zoom + "/" + x + "/" + y + ".pbf";
        byte[] data;
        try {
            data = fetch(planet.resolve(version + tilePath), MAX_BYTES);
        } catch (FileNotFoundException expired) {
            if (savedEdition != null) throw expired;
            String refreshed = version(version);
            if (version.equals(refreshed)) throw expired;
            version = refreshed;
            data = fetch(planet.resolve(version + tilePath), MAX_BYTES);
        }
        URI uri = planet.resolve(version + tilePath);
        Snapshot read;
        try { read = snapshot(version, data); }
        catch (IOException unsound) { throw wrong(uri, unsound.getMessage()); }
        GroundWaits.delivered(uri, 0, HostBackoff.WHOLE);
        Files.createDirectories(file.getParent());
        ensureNotice();
        Path temp = Files.createTempFile(file.getParent(), "map-", ".part");
        try {
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(temp)))) {
                out.writeUTF(version);
                out.writeInt(data.length);
                out.write(data);
            }
            if (savedEdition == null) DiskCache.moveNew(temp, file);
            else DiskCache.moveReplacing(temp, file);
        } finally {
            Files.deleteIfExists(temp);
        }
        return read;
    }

    private static DataInputStream open(Path file) throws IOException {
        var raw = Files.newInputStream(file);
        try { return new DataInputStream(new GZIPInputStream(raw)); }
        catch (IOException | RuntimeException unreadable) {
            raw.close();
            throw unreadable;
        }
    }

    /** The bytes of a tile that {@link #at} has given, from its file. */
    byte[] saved(int x, int y) {
        Path file = path.resolve(Integer.toString(Math.floorMod(x, 1 << zoom))).resolve(y + ".mvt.gz");
        try (var in = open(file)) {
            in.readUTF();
            int size = in.readInt();
            byte[] data = bounded(in, MAX_BYTES);
            if (data.length != size) throw new IOException("Incomplete city snapshot");
            return data;
        } catch (IOException unreadable) { throw new MissingTerrainException("City tile " + file + ": " + unreadable); }
    }

    private Snapshot snapshot(String edition, byte[] data) throws IOException {
        return roads ? new Snapshot(edition, null, zoom == RoadMap.ZOOM ? RoadLines.read(data) : RoadLines.houses(data)) : new Snapshot(edition, CityTile.read(data, uses, ruins), null);
    }

    // Keep the data licence with shared saves. Offline reads never need a writable world.
    private synchronized void ensureNotice() throws IOException {
        if (noticeWritten) return;
        Path notice = path.resolve("NOTICE.txt");
        if (!Files.exists(notice)) {
            Path temp = Files.createTempFile(path, "notice-", ".part");
            try {
                Files.writeString(temp, CitySource.CREDIT + "\n"
                        + "https://openfreemap.org/\nhttps://openmaptiles.org/\n"
                        + "https://www.openstreetmap.org/copyright\n"
                        + "Open Database License 1.0 https://opendatacommons.org/licenses/odbl/1-0/\n");
                DiskCache.moveNew(temp, notice);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        noticeWritten = true;
    }

    // Only the first failed request for a retired edition refreshes TileJSON. A missing
    // tile in the current edition must not cause every worker to refresh the catalogue.
    private synchronized String version(String expired) throws IOException, InterruptedException {
        long now = System.nanoTime();
        if (edition == null || (edition.equals(expired) && (lastRefresh == 0 || now - lastRefresh >= REFRESH_INTERVAL))) {
            URI latest = planet.resolve("latest");
            String json = new String(fetch(latest, 512 * 1024), StandardCharsets.UTF_8);
            var match = VERSION.matcher(json);
            if (!match.find()) throw wrong(latest, "Unrecognized OpenFreeMap edition");
            GroundWaits.delivered(latest, 0, HostBackoff.WHOLE);
            edition = match.group(1);
            if (expired != null) lastRefresh = System.nanoTime();
        }
        return edition;
    }

    private static byte[] bounded(InputStream in, int max) throws IOException {
        byte[] data = in.readNBytes(max + 1);
        if (data.length > max) throw new IOException("City data exceeds size limit");
        return data;
    }

    /** The server did not send a file: the status it answered with, or none, and since when. */
    private static final class NotSent extends IOException {
        private static final long serialVersionUID = 1L;
        final transient URI uri;
        final int status;
        final long since;

        NotSent(URI uri, int status, long since, String message, IOException cause) {
            super(message, cause);
            this.uri = uri;
            this.status = status;
            this.since = since;
        }
    }

    /** The server has a file no longer: 404 or 410. */
    private static final class Gone extends FileNotFoundException {
        private static final long serialVersionUID = 1L;
        final transient URI uri;
        final int status;

        Gone(URI uri, int status) {
            super("HTTP " + status);
            this.uri = uri;
            this.status = status;
        }
    }

    private static NotSent wrong(URI uri, String message) { return new NotSent(uri, HostBackoff.WRONG_ANSWER, HostBackoff.clock(), message, null); }

    private byte[] fetch(URI uri, int max) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout)
                .header("User-Agent", roads ? "EarthPlatform-Roads/1" : "EarthPlatform-Cities/1 (+https://github.com/pirut/earth-platform)")
                .header("Accept-Encoding", "gzip").build();
        DataWaits.before();
        long started = HostBackoff.clock();
        try {
            // Tries for ordinary failures as the other sources'; a host asking us to slow down is waited out a few more times.
            long failing = 0; // how long failed tries took so far
            for (int attempt = 0, slowed = 0; ; attempt++) {
                if (attempt > 0) {
                    // Without a network there is nothing to wait for.
                    HostBackoff.reachable(uri, what);
                    Thread.sleep(250L << attempt);
                }
                LineLimit.LINE.acquire(TRANSFERS, uri, what, slowed > 0);
                long begun = HostBackoff.clock();
                Runnable begins = beginning.get();
                // The catalogue read before a tile is not the tile.
                if (begins != null && uri.getPath().endsWith(".pbf")) begins.run();
                try {
                    long start = System.nanoTime();
                    HttpResponse<InputStream> response;
                    byte[] body;
                    int code;
                    try {
                        response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                        HostBackoff.began(uri, response.statusCode());
                        LineLimit.LINE.began(uri, HostBackoff.clock() - begun);
                        code = response.statusCode();
                        Duration total = Duration.ofNanos((long) (LONGEST * timeout.toNanos()) - failing - (HostBackoff.clock() - begun));
                        var raw = response.body();
                        var deadline = new BodyDeadline(raw, timeout, total, uri);
                        try (raw; deadline) {
                            body = deadline.stream().readNBytes(code == 200 ? max + 1 : 4096);
                            if (deadline.timedOut()) throw new IOException("Body cut by the deadline");
                        } catch (IOException cut) {
                            // Closed by the deadline, a body fails or ends in ways that do not say so.
                            throw deadline.timedOut() ? new HttpTimeoutException("City tile response stalled") : cut;
                        }
                    } catch (InterruptedIOException interrupted) {
                        throw interrupted;
                    } catch (IOException transport) {
                        if (transport instanceof HttpTimeoutException) LineLimit.LINE.timedOut(uri);
                        HostBackoff.failed(uri, what, transport, begun);
                        failing += HostBackoff.clock() - begun;
                        if (attempt + 1 >= RangeFiles.TRIES || failing > REPEAT * timeout.toNanos())
                            throw new NotSent(uri, HostBackoff.NO_ANSWER, started, transport.getMessage(), transport);
                        continue;
                    }
                    if (code >= 500 && !HostBackoff.slowDown(code)) HostBackoff.failed(uri, what, "HTTP " + code);
                    else HostBackoff.answered(uri);
                    if (HostBackoff.slowDown(code)) {
                        HostBackoff.pause(uri, response, ++slowed, what, begun);
                        if (slowed < HostBackoff.ATTEMPTS) { attempt--; continue; }
                    }
                    if (code == 404 || code == 410) throw new Gone(uri, code);
                    if (code != 200 && code != 204) throw new NotSent(uri, code, started, "HTTP " + code, null);
                    if (body.length > max) throw wrong(uri, "City data exceeds size limit");
                    if (response.headers().firstValueAsLong("Content-Length").orElse(body.length) != body.length)
                        throw wrong(uri, "Incomplete city tile response");
                    Downloads.count(what, body.length, System.nanoTime() - start);
                    if (body.length >= 2 && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) {
                        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
                            return bounded(gzip, max);
                        } catch (IOException unsound) {
                            throw wrong(uri, unsound.getMessage());
                        }
                    }
                    return body;
                } finally {
                    LineLimit.LINE.release(TRANSFERS);
                }
            }
        } finally {
            DataWaits.after();
        }
    }
}
