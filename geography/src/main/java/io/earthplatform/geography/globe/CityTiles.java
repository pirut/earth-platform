package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
    private final Path path;
    private final URI planet;
    private final boolean online;
    private final RotatingCache<Long, Snapshot> loaded = new RotatingCache<>(32);
    private final ConcurrentHashMap<Long, CompletableFuture<Snapshot>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(loaded::shed);
    private volatile String edition;

    record Snapshot(String edition, CityTile tile) {}

    CityTiles(Path path, URI planet, boolean online) {
        this.path = path;
        this.planet = planet;
        this.online = online;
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
        if (Files.exists(file)) {
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
                String version = in.readUTF();
                int size = in.readInt();
                byte[] data = bounded(in, MAX_BYTES);
                if (data.length != size) throw new IOException("Incomplete city snapshot");
                return new Snapshot(version, CityTile.read(data));
            }
        }
        if (!online) throw new IOException("Unavailable offline");
        String version = version();
        URI address = planet.resolve(version + "/14/" + x + "/" + y + ".pbf");
        byte[] data = fetch(address, MAX_BYTES);
        CityTile tile = CityTile.read(data);
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "map-", ".part");
        try {
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(temp)))) {
                out.writeUTF(version);
                out.writeInt(data.length);
                out.write(data);
            }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException unsupported) { Files.move(temp, file); }
        } finally {
            Files.deleteIfExists(temp);
        }
        return new Snapshot(version, tile);
    }

    private synchronized String version() throws IOException, InterruptedException {
        if (edition == null) {
            String json = new String(fetch(planet.resolve("latest"), 512 * 1024), StandardCharsets.UTF_8);
            var match = VERSION.matcher(json);
            if (!match.find()) throw new IOException("Unrecognized OpenFreeMap edition");
            edition = match.group(1);
        }
        return edition;
    }

    private static byte[] bounded(InputStream in, int max) throws IOException {
        byte[] data = in.readNBytes(max + 1);
        if (data.length > max) throw new IOException("City data exceeds size limit");
        return data;
    }

    private static byte[] fetch(URI uri, int max) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT)
                .header("User-Agent", "EarthPlatform-Cities/1 (+https://github.com/pirut/earth-platform)")
                .header("Accept-Encoding", "gzip").build();
        DataWaits.before();
        try {
            HostBackoff.await(uri);
            TRANSFERS.acquire();
            try {
                HostBackoff.reachable(uri, "Cities");
                long start = System.nanoTime();
                HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                try (var raw = response.body(); var deadline = new BodyDeadline(raw, TIMEOUT)) {
                    int code = response.statusCode();
                    if (HostBackoff.slowDown(code)) HostBackoff.pause(uri, response, 1, "Cities");
                    if (code != 200 && code != 204) throw new IOException("HTTP " + code);
                    byte[] body = bounded(deadline.stream(), max);
                    if (deadline.timedOut() || response.headers().firstValueAsLong("Content-Length").orElse(body.length) != body.length)
                        throw new IOException("Incomplete city tile response");
                    HostBackoff.answered(uri);
                    Downloads.count("Cities", body.length, System.nanoTime() - start);
                    if (body.length >= 2 && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) {
                        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
                            return bounded(gzip, max);
                        }
                    }
                    return body;
                }
            } catch (IOException failure) {
                HostBackoff.failed(uri, "Cities", failure);
                throw failure;
            } finally {
                TRANSFERS.release();
            }
        } finally {
            DataWaits.after();
        }
    }
}
