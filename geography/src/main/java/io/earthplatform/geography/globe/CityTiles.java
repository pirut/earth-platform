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
    static final int SIDE = 1 << 14;
    private static final int MAX_BYTES = 8 << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final Semaphore TRANSFERS = new Semaphore(4, true);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private static final Pattern VERSION = Pattern.compile("/planet/([0-9]{8}_[0-9]{6}_pt)/");
    /**
     * The longest one lookup may spend on the network, all its replies and tries together, waiting for its turn and a pause
     * asked for not counted: about one reply that trickles as long as it may. And how much of it may be spent for a failed
     * try to be repeated: a try that hears nothing is repeated once.
     */
    private static final double LONGEST = 1 + BodyDeadline.TOTAL_FACTOR, REPEAT = 1.5;
    private final Duration timeout;
    private final Path path;
    private final URI planet;
    private final boolean online;
    /** Whether tiles are read with their building uses. Files on disk are the same either way. */
    private final boolean uses;
    private final RotatingCache<Long, Snapshot> loaded = new RotatingCache<>(32);
    private final ConcurrentHashMap<Long, CompletableFuture<Snapshot>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(loaded::shed);
    private boolean noticeWritten;
    private String edition;
    private long lastRefresh;
    private static final long REFRESH_INTERVAL = Duration.ofMinutes(5).toNanos();

    record Snapshot(String edition, CityTile tile) {}

    CityTiles(Path path, URI planet, boolean online) { this(path, planet, online, false); }

    CityTiles(Path path, URI planet, boolean online, boolean uses) { this(path, planet, online, uses, TIMEOUT); }

    CityTiles(Path path, URI planet, boolean online, boolean uses, Duration timeout) {
        this.timeout = timeout;
        this.path = path;
        this.planet = planet;
        this.online = online;
        this.uses = uses;
    }

    Snapshot at(int x, int y) {
        int wrapped = Math.floorMod(x, SIDE);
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
                throw new MissingTerrainException("Interrupted reading city tile " + wrapped + "/" + y);
            } catch (IOException failed) {
                throw new MissingTerrainException("City tile " + wrapped + "/" + y + ": " + failed.getMessage());
            }
        });
    }

    private Snapshot read(int x, int y) throws IOException, InterruptedException {
        Path file = path.resolve(Integer.toString(x)).resolve(y + ".mvt.gz");
        String savedEdition = null;
        if (Files.exists(file)) {
            try (var raw = Files.newInputStream(file);
                 var in = new DataInputStream(new GZIPInputStream(raw))) {
                String version = in.readUTF();
                if (!VERSION.matcher("/planet/" + version + "/").matches()) throw new IOException("Invalid city edition");
                savedEdition = version;
                int size = in.readInt();
                byte[] data = bounded(in, MAX_BYTES);
                if (data.length != size) throw new IOException("Incomplete city snapshot");
                return new Snapshot(version, CityTile.read(data, uses));
            } catch (IOException corrupt) {
                // Only repair a damaged payload if its original edition can still be identified.
                // Never overwrite a snapshot with a different map, or discard it on a read error.
                if (!online || savedEdition == null) throw corrupt;
            }
        }
        if (!online) throw new IOException("Unavailable offline");
        long[] spent = {0};
        String version = savedEdition != null ? savedEdition : version(null, spent);
        String tilePath = "/14/" + x + "/" + y + ".pbf";
        byte[] data;
        try {
            data = fetch(planet.resolve(version + tilePath), MAX_BYTES, spent);
        } catch (FileNotFoundException expired) {
            if (savedEdition != null) throw expired;
            String refreshed = version(version, spent);
            if (version.equals(refreshed)) throw expired;
            version = refreshed;
            data = fetch(planet.resolve(version + tilePath), MAX_BYTES, spent);
        }
        CityTile tile = CityTile.read(data, uses);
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
        return new Snapshot(version, tile);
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
    private synchronized String version(String expired, long[] spent) throws IOException, InterruptedException {
        long now = System.nanoTime();
        if (edition == null || (edition.equals(expired) && (lastRefresh == 0 || now - lastRefresh >= REFRESH_INTERVAL))) {
            String json = new String(fetch(planet.resolve("latest"), 512 * 1024, spent), StandardCharsets.UTF_8);
            var match = VERSION.matcher(json);
            if (!match.find()) throw new IOException("Unrecognized OpenFreeMap edition");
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

    /** {@code spent}: the nanoseconds this lookup has spent on the network so far, counted on here. */
    private byte[] fetch(URI uri, int max, long[] spent) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout)
                .header("User-Agent", "EarthPlatform-Cities/1 (+https://github.com/pirut/earth-platform)")
                .header("Accept-Encoding", "gzip").build();
        DataWaits.before();
        try {
            // Tries for ordinary failures as the other sources'; a host asking us to slow down is waited out a few more times.
            for (int attempt = 0, slowed = 0; ; attempt++) {
                if (attempt > 0) {
                    // Without a network there is nothing to wait for.
                    HostBackoff.reachable(uri, "Cities");
                    Thread.sleep(250L << attempt);
                }
                long left = (long) (LONGEST * timeout.toNanos()) - spent[0];
                if (left < timeout.toNanos()) throw new HttpTimeoutException("City tile takes too long");
                LineLimit.LINE.acquire(TRANSFERS, uri, "Cities", slowed > 0);
                long begun = HostBackoff.clock();
                try {
                    long start = System.nanoTime();
                    HttpResponse<InputStream> response;
                    byte[] body;
                    int code;
                    try {
                        response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                        HostBackoff.heard(uri);
                        LineLimit.LINE.began(uri, HostBackoff.clock() - begun);
                        code = response.statusCode();
                        Duration total = Duration.ofNanos(Math.max(1, left - (HostBackoff.clock() - begun)));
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
                        HostBackoff.failed(uri, "Cities", transport, begun);
                        if (attempt + 1 >= RangeFiles.TRIES
                                || spent[0] + HostBackoff.clock() - begun > REPEAT * timeout.toNanos()) throw transport;
                        continue;
                    }
                    if (code >= 500 && !HostBackoff.slowDown(code)) HostBackoff.failed(uri, "Cities", "HTTP " + code);
                    else HostBackoff.answered(uri, code);
                    if (HostBackoff.slowDown(code)) {
                        HostBackoff.pause(uri, response, ++slowed, "Cities", begun);
                        if (slowed < HostBackoff.ATTEMPTS) { attempt--; continue; }
                    }
                    if (code == 404 || code == 410) throw new FileNotFoundException("HTTP " + code);
                    if (code != 200 && code != 204) throw new IOException("HTTP " + code);
                    if (body.length > max) throw new IOException("City data exceeds size limit");
                    if (response.headers().firstValueAsLong("Content-Length").orElse(body.length) != body.length)
                        throw new IOException("Incomplete city tile response");
                    Downloads.count("Cities", body.length, System.nanoTime() - start);
                    if (body.length >= 2 && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) {
                        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
                            return bounded(gzip, max);
                        }
                    }
                    return body;
                } finally {
                    spent[0] += HostBackoff.clock() - begun;
                    LineLimit.LINE.release(TRANSFERS);
                }
            }
        } finally {
            DataWaits.after();
        }
    }
}
