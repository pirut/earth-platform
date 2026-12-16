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
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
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
    // writeUTF length, ASCII edition and tile length. Allow deflate overhead for incompressible tiles.
    private static final int MAX_SNAPSHOT = MAX_BYTES + Short.BYTES + "yyyyMMdd_HHmmss_pt".length() + Integer.BYTES;
    private static final int MAX_COMPRESSED = MAX_SNAPSHOT + (64 << 10);
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final Semaphore TRANSFERS = new Semaphore(4, true);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private static final Pattern VERSION = Pattern.compile("/planet/([0-9]{8}_[0-9]{6}_pt)/");
    private final Path path;
    private final URI planet;
    private final boolean online;
    private final boolean urban;
    private final OvertureSnapshots overture;
    private FutureTask<String> liveCheck;
    private final RotatingCache<Long, Snapshot> loaded = new RotatingCache<>(32);
    private final ConcurrentHashMap<Long, CompletableFuture<Snapshot>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(loaded::shed);
    private final ReentrantLock metadata = new ReentrantLock();
    private boolean noticeWritten;
    private String edition;
    private long lastRefresh;
    private static final long REFRESH_INTERVAL = Duration.ofMinutes(5).toNanos();

    record Snapshot(String edition, CityTile tile, Map<Integer, BuildingDetails> details) {
        Snapshot(String edition, CityTile tile) { this(edition, tile, Map.of()); }
    }

    CityTiles(Path path, URI planet, boolean online) {
        this(path, planet, online, false);
    }

    CityTiles(Path path, URI planet, boolean online, boolean urban) {
        this(path, planet, online, urban, null);
    }

    CityTiles(Path path, URI planet, boolean online, boolean urban, OvertureSnapshots overture) {
        this.overture = overture;
        this.urban = urban;
        this.path = path;
        this.planet = planet;
        this.online = online;
    }

    Snapshot at(int x, int y) {
        int wrapped = Math.floorMod(x, SIDE);
        long key = ((long) wrapped << 32) | (y & 0xffffffffL);
        Snapshot old = loaded.get(key);
        if (old != null) return old;
        if (overture == null) return RotatingCache.singleFlight(loading, key, () -> load(key, wrapped, y));

        var own = new CompletableFuture<Snapshot>();
        var other = loading.putIfAbsent(key, own);
        if (other != null) {
            try {
                return DataWaits.get(other);
            } catch (InterruptedException interrupted) {
                throw interrupted(wrapped, y);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof RuntimeException e) throw e;
                if (failed.getCause() instanceof Error e) throw e;
                throw new CompletionException(failed.getCause());
            }
        }
        try {
            Snapshot result = load(key, wrapped, y);
            own.complete(result);
            return result;
        } catch (Throwable failure) {
            own.completeExceptionally(failure);
            throw failure;
        } finally {
            loading.remove(key, own);
        }
    }

    private Snapshot load(long key, int x, int y) {
        Snapshot ready = loaded.get(key);
        if (ready != null) return ready;
        try {
            Snapshot result = read(x, y);
            loaded.put(key, result);
            return result;
        } catch (InterruptedException interrupted) {
            throw interrupted(x, y);
        } catch (IOException failed) {
            throw new MissingTerrainException("City tile " + x + "/" + y + ": " + failed.getMessage());
        }
    }

    private static MissingTerrainException interrupted(int x, int y) {
        Thread.currentThread().interrupt();
        return new MissingTerrainException("Interrupted reading city tile " + x + "/" + y);
    }

    private Snapshot read(int x, int y) throws IOException, InterruptedException {
        Path file = path.resolve(Integer.toString(x)).resolve(y + ".mvt.gz");
        String savedEdition = null;
        if (overture != null) {
            CityFiles.checkInterrupted();
            if (!Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return pinned(file, x, y);
            overture.requireBase(x, y, file);
        } else if (Files.exists(file)) {
            try (var raw = Files.newInputStream(file);
                 var in = new DataInputStream(new GZIPInputStream(raw))) {
                String version = in.readUTF();
                if (!VERSION.matcher("/planet/" + version + "/").matches()) throw new IOException("Invalid city edition");
                savedEdition = version;
                int size = in.readInt();
                byte[] data = bounded(in, MAX_BYTES);
                if (data.length != size) throw new IOException("Incomplete city snapshot");
                return new Snapshot(version, CityTile.read(data, urban));
            } catch (IOException corrupt) {
                // Only repair a damaged payload if its original edition can still be identified.
                // Never overwrite a snapshot with a different map, or discard it on a read error.
                if (!online || savedEdition == null) throw corrupt;
            }
        }
        if (!online) throw new IOException("Unavailable offline");
        String version = savedEdition != null ? savedEdition : version(null);
        String tilePath = "/14/" + x + "/" + y + ".pbf";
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
        CityTile tile = CityTile.read(data, urban);
        Files.createDirectories(file.getParent());
        ensureNotice();
        if (overture != null) {
            String downloaded = version;
            byte[] bytes = data;
            CityFiles.publish(file, temp -> write(temp, downloaded, bytes));
            // Even two worlds open on the same save must match against exactly the same OFM bytes.
            return pinned(file, x, y);
        }
        Path temp = Files.createTempFile(file.getParent(), "map-", ".part");
        try {
            write(temp, version, data);
            if (savedEdition == null) DiskCache.moveNew(temp, file);
            else DiskCache.moveReplacing(temp, file);
        } finally {
            Files.deleteIfExists(temp);
        }
        return new Snapshot(version, tile);
    }

    private static void write(Path temp, String version, byte[] data) throws IOException {
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(temp)))) {
            out.writeUTF(version);
            out.writeInt(data.length);
            out.write(data);
        }
    }

    private Snapshot pinned(Path file, int x, int y) throws IOException, InterruptedException {
        String version;
        byte[] data;
        CityTile tile;
        try (var raw = Files.newInputStream(file)) {
            byte[] snapshot = OverturePMTiles.gunzip(bounded(raw, MAX_COMPRESSED), MAX_SNAPSHOT);
            var in = new DataInputStream(new ByteArrayInputStream(snapshot));
            version = in.readUTF();
            if (!VERSION.matcher("/planet/" + version + "/").matches()) throw new IOException("Invalid city edition");
            int size = in.readInt();
            data = bounded(in, MAX_BYTES);
            if (data.length != size) throw new IOException("Incomplete city snapshot");
            tile = CityTile.read(data, urban, true);
        } catch (IOException corrupt) {
            throw overture.restore(file, corrupt);
        }
        if (tile.buildings.isEmpty()) return new Snapshot(version, tile);
        return new Snapshot(version, tile, overture.resolve(x, y, version, data, tile, this::checkLive));
    }

    // Keep the data licence with shared saves. Offline reads never need a writable world.
    private void ensureNotice() throws IOException, InterruptedException {
        if (overture == null) metadata.lock();
        else metadata.lockInterruptibly();
        try {
            if (noticeWritten) return;
            Path notice = path.resolve("NOTICE.txt");
            String text = CitySource.CREDIT + "\n"
                    + "https://openfreemap.org/\nhttps://openmaptiles.org/\n"
                    + "https://www.openstreetmap.org/copyright\n"
                    + "Open Database License 1.0 https://opendatacommons.org/licenses/odbl/1-0/\n";
            if (overture != null) {
                overture.notice(notice, text);
            } else if (!Files.exists(notice)) {
                Path temp = Files.createTempFile(path, "notice-", ".part");
                try {
                    Files.writeString(temp, text);
                    DiskCache.moveNew(temp, notice);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            noticeWritten = true;
        } finally {
            metadata.unlock();
        }
    }

    // Only concurrent outage decisions can share a check. Never reuse a prior answer, a cached
    // edition, or a successful disk read as evidence that the player is still online.
    private void checkLive() throws IOException, InterruptedException {
        if (!online) throw new IOException("Unavailable offline");
        URI latest = planet.resolve("latest");
        HostBackoff.reachable(latest, "Cities");
        FutureTask<String> check;
        synchronized (loading) {
            if (liveCheck == null || liveCheck.isDone()) {
                liveCheck = new FutureTask<>(this::latest);
                Thread.ofVirtual().name("earth-city-latest").start(liveCheck);
            }
            check = liveCheck;
        }
        try {
            DataWaits.get(check, 3, TimeUnit.SECONDS);
            HostBackoff.reachable(latest, "Cities");
        } catch (InterruptedException interrupted) {
            check.cancel(true);
            throw interrupted;
        } catch (TimeoutException | CancellationException failed) {
            check.cancel(true);
            throw new IOException("OpenFreeMap availability check timed out", failed);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException e) throw e;
            if (failed.getCause() instanceof Error e) throw e;
            throw new IOException("OpenFreeMap availability check failed", failed.getCause());
        }
    }

    private String latest() throws IOException, InterruptedException {
        String json = new String(fetch(planet.resolve("latest"), 512 * 1024), StandardCharsets.UTF_8);
        var match = VERSION.matcher(json);
        if (!match.find()) throw new IOException("Unrecognized OpenFreeMap edition");
        return match.group(1);
    }

    // Only the first failed request for a retired edition refreshes TileJSON. A missing
    // tile in the current edition must not cause every worker to refresh the catalogue.
    private String version(String expired) throws IOException, InterruptedException {
        if (overture == null) metadata.lock();
        else metadata.lockInterruptibly();
        try {
            long now = System.nanoTime();
            if (edition == null || (edition.equals(expired) && (lastRefresh == 0 || now - lastRefresh >= REFRESH_INTERVAL))) {
                edition = latest();
                if (expired != null) lastRefresh = System.nanoTime();
            }
            return edition;
        } finally {
            metadata.unlock();
        }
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
            for (int attempt = 1; ; attempt++) {
                HostBackoff.await(uri);
                TRANSFERS.acquire();
                try {
                    HostBackoff.reachable(uri, "Cities");
                    long start = System.nanoTime();
                    HttpResponse<InputStream> response;
                    byte[] body;
                    int code;
                    try {
                        response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                        code = response.statusCode();
                        try (var raw = response.body(); var deadline = new BodyDeadline(raw, TIMEOUT)) {
                            body = deadline.stream().readNBytes(code == 200 ? max + 1 : 4096);
                            if (deadline.timedOut()) throw new IOException("City tile response stalled");
                        }
                    } catch (IOException transport) {
                        HostBackoff.failed(uri, "Cities", transport);
                        throw transport;
                    }
                    if (code >= 500 && !HostBackoff.slowDown(code)) HostBackoff.failed(uri, "Cities", "HTTP " + code);
                    else HostBackoff.answered(uri);
                    if (HostBackoff.slowDown(code)) {
                        HostBackoff.pause(uri, response, attempt, "Cities");
                        if (attempt < HostBackoff.ATTEMPTS) continue;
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
                    TRANSFERS.release();
                }
            }
        } finally {
            DataWaits.after();
        }
    }
}
