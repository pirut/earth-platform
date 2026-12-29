package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Field tiles from one large PMTiles file read by byte range. The index and the tiles of an
 * {@link Edition} of the file (its ETag and length) are kept together, in memory and on disk, and
 * every response is checked against it, so a file replaced on the server is never read with the old
 * file's offsets. Only the file's own directory says a tile does not exist: a download that fails,
 * or a file that is not there, is a {@link MissingTerrainException} and nothing is saved.
 */
final class FieldArchive implements AutoCloseable {
    private interface Parser<T> { T parse(byte[] stored) throws IOException; }

    /** One version of the file, as the server names it. */
    record Version(String etag, long length) {
        String folder() {
            long hash = 0xcbf29ce484222325L;
            for (int i = 0; i < etag.length(); i++) hash = (hash ^ etag.charAt(i)) * 0x100000001b3L;
            return String.format("%016x-%d", hash, length);
        }
    }

    /** An open version of the file: its header, its root directory and what has been read of it. */
    static final class Edition {
        final Version version;
        private final PmTiles.Header header;
        private final PmTiles.Directory root;
        private final RotatingCache<Long, PmTiles.Directory> leaves = new RotatingCache<>(64);
        private final RotatingCache<Long, FieldTile> tiles = new RotatingCache<>(64);
        private final ConcurrentHashMap<Long, CompletableFuture<PmTiles.Directory>> leafLoads = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Long, CompletableFuture<FieldTile>> tileLoads = new ConcurrentHashMap<>();

        private Edition(Version version, PmTiles.Header header, PmTiles.Directory root) {
            this.version = version;
            this.header = header;
            this.root = root;
        }

        boolean holds(int zoom) { return zoom >= header.minZoom() && zoom <= header.maxZoom(); }
    }

    private final URI archive;
    private final Path folder;
    private final boolean online;
    private final RangeFiles files;
    private volatile Edition current;
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(() -> {
        Edition edition = current;
        if (edition != null) {
            edition.leaves.shed();
            edition.tiles.shed();
        }
    });

    /** @param folder disk cache directory, or null for memory only; {@code online} false reads only the cache */
    FieldArchive(URI archive, Path folder, boolean online, Duration timeout) {
        this.archive = archive;
        this.folder = folder;
        this.online = online;
        this.files = new RangeFiles("Field shapes", "ftw-fields-v1", "earth-fields-io", 4, timeout);
    }

    /** The version of the file this session reads: the one last cached, or the one on the server. */
    Edition edition() {
        Edition edition = current;
        if (edition != null) return edition;
        synchronized (this) {
            if (current == null) current = stored();
            if (current == null) current = open();
            return current;
        }
    }

    /** Drops a version the server no longer has, so the next {@link #edition} asks again. */
    private synchronized void forget(Edition edition) {
        if (current != edition) return;
        current = null;
        if (folder != null) {
            try { Files.deleteIfExists(folder.resolve("edition")); }
            catch (IOException ignored) { /* the next open writes over it */ }
        }
    }

    private Edition stored() {
        if (folder == null) return null;
        try {
            Path note = folder.resolve("edition");
            if (!Files.isRegularFile(note)) return null;
            List<String> lines = new String(DiskCache.read(note), StandardCharsets.UTF_8).lines().toList();
            Version version = new Version(lines.get(0), Long.parseLong(lines.get(1)));
            byte[] first = DiskCache.read(folder.resolve(version.folder()).resolve("head"));
            return edition(version, first);
        } catch (IOException | RuntimeException damaged) {
            return null;
        }
    }

    private Edition open() {
        if (!online) throw new MissingTerrainException("Field shapes are not in the cache and downloads are off");
        Version[] seen = new Version[1];
        byte[] first = download(0, PmTiles.FIRST_BYTES, response -> {
            if (response.statusCode() != 416) seen[0] = version(response);
        });
        try {
            Edition edition = edition(seen[0], first);
            if (folder != null) {
                DiskCache.save(folder.resolve(seen[0].folder()).resolve("head"), first);
                DiskCache.save(folder.resolve("edition"), (seen[0].etag() + "\n" + seen[0].length() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            return edition;
        } catch (IOException damaged) {
            throw new MissingTerrainException("Field shapes file cannot be read: " + damaged.getMessage());
        }
    }

    private static Edition edition(Version version, byte[] first) throws IOException {
        PmTiles.Header header = PmTiles.header(first, version.length());
        byte[] root = java.util.Arrays.copyOfRange(first, (int) header.rootOffset(), (int) (header.rootOffset() + header.rootLength()));
        return new Edition(version, header, PmTiles.directory(PmTiles.decompress(root, header.internalCompression(), PmTiles.MAX_DIRECTORY_RAW)));
    }

    /** The tile, or {@link FieldTile#EMPTY} when the file's directory has none there. */
    FieldTile tile(Edition edition, int z, int x, int y) {
        if (!edition.holds(z)) throw new MissingTerrainException("Field shapes have no zoom " + z);
        long id = PmTiles.tileId(z, x, y);
        FieldTile ready = edition.tiles.get(id);
        if (ready != null) return ready;
        return files.singleFlight(edition.tileLoads, id, () -> {
            FieldTile loaded = load(edition, id, z + "/" + x + "/" + y);
            edition.tiles.put(id, loaded);
            return loaded;
        }, "Field tile " + z + "/" + x + "/" + y);
    }

    private FieldTile load(Edition edition, long id, String name) {
        PmTiles.Header header = edition.header;
        PmTiles.Directory directory = edition.root;
        for (int depth = 0; depth < PmTiles.MAX_DEPTH; depth++) {
            int at = directory.find(id);
            if (at < 0) return FieldTile.EMPTY;
            long offset = directory.offsets()[at];
            int length = directory.lengths()[at];
            if (directory.runs()[at] > 0) {
                within(offset, length, header.dataLength(), PmTiles.MAX_TILE);
                return piece(edition, name + ".mvt", header.dataOffset() + offset, length,
                        stored -> FieldTile.read(PmTiles.decompress(stored, header.tileCompression(), PmTiles.MAX_TILE_RAW)));
            }
            within(offset, length, header.leafLength(), PmTiles.MAX_DIRECTORY);
            directory = leaf(edition, offset, length);
        }
        throw new MissingTerrainException("Field shapes index is deeper than any real file's");
    }

    private PmTiles.Directory leaf(Edition edition, long offset, int length) {
        PmTiles.Directory ready = edition.leaves.get(offset);
        if (ready != null) return ready;
        return files.singleFlight(edition.leafLoads, offset, () -> {
            PmTiles.Directory read = piece(edition, "leaf-" + offset, edition.header.leafOffset() + offset, length,
                    stored -> PmTiles.directory(PmTiles.decompress(stored, edition.header.internalCompression(), PmTiles.MAX_DIRECTORY_RAW)));
            edition.leaves.put(offset, read);
            return read;
        }, "Field shapes index");
    }

    private static void within(long offset, int length, long section, int max) {
        if (length > max || offset > section - length) throw new MissingTerrainException("Field shapes index points outside the file");
    }

    /** One piece of the file from the cache, or downloaded and, once it reads, saved. A damaged copy is fetched again. */
    private <T> T piece(Edition edition, String name, long offset, int length, Parser<T> parser) {
        Path file = folder == null ? null : folder.resolve(edition.version.folder()).resolve(name);
        if (file != null && Files.isRegularFile(file)) {
            try {
                byte[] stored = DiskCache.read(file);
                if (stored.length == length) return parser.parse(stored);
            } catch (IOException damaged) {
                if (!online) throw new MissingTerrainException("Cached field shapes are damaged: " + damaged.getMessage());
            }
        }
        if (!online) throw new MissingTerrainException("Field shapes are not in the cache and downloads are off");
        byte[] stored = download(offset, length, response -> {
            // Every range asked for lies inside the version's length, so "no such range" is another, shorter file.
            if (response.statusCode() != 416 && version(response).equals(edition.version)) return;
            // Forgotten here, so whichever tile's failure is reported, the next lookup starts from the new file.
            forget(edition);
            throw new RangeFiles.EditionChanged("Field shapes file was replaced at " + archive);
        });
        try {
            T read = parser.parse(stored);
            if (file != null) DiskCache.save(file, stored);
            return read;
        } catch (IOException damaged) {
            throw new MissingTerrainException("Field shapes file cannot be read: " + damaged.getMessage());
        }
    }

    private byte[] download(long offset, int length, java.util.function.Consumer<HttpResponse<?>> check) {
        try {
            RangeFiles.FetchResult result = files.fetchResult(archive, offset, length, check);
            // A missing or refused file is not an empty countryside.
            if (!result.isOk()) throw new MissingTerrainException("Field shapes file is " + (result.isNotFound() ? "missing" : "refused") + ": " + archive);
            // The first read may reach past the end of a small file; every other length is exact.
            if (offset > 0 && result.bytes().length != length) throw new MissingTerrainException("Field shapes download came up short: " + archive);
            return result.bytes();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted reading field shapes");
        } catch (IOException failed) {
            throw new MissingTerrainException("Field shapes: " + failed.getMessage());
        }
    }

    private Version version(HttpResponse<?> response) {
        String etag = response.headers().firstValue("ETag").orElse("");
        long length = -1;
        try {
            length = response.statusCode() == 206
                    ? RangeFiles.parseContentRange(response.headers().firstValue("Content-Range").orElse(null), archive).total()
                    : response.headers().firstValueAsLong("Content-Length").orElse(-1);
        } catch (IOException malformed) {
            throw new MissingTerrainException("Field shapes: " + malformed.getMessage());
        }
        if (length <= 0) throw new MissingTerrainException("Field shapes server did not say how long the file is: " + archive);
        return new Version(etag, length);
    }

    @Override public void close() { files.close(); }
}
