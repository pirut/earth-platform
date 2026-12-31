package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Field tiles from one large PMTiles file read by byte range. The index and the tiles of an
 * {@link Edition} of the file (its ETag and length) are kept together, in memory and on disk, and
 * every response is checked against it, so a file replaced on the server is never read with the old
 * file's offsets. Only the file's own directory says a tile does not exist: a download that fails,
 * or a file that is not there, is a {@link MissingTerrainException} and nothing is saved.
 */
final class FieldArchive implements AutoCloseable {
    private interface Parser<T> { T parse(byte[] stored) throws IOException; }
    /** Far more than the two lines of the note naming the cached version. */
    private static final int MAX_NOTE = 1024;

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
    // No lock guards these: a reply is checked while its transfer holds a permit, and opening downloads.
    private final AtomicReference<Edition> current = new AtomicReference<>();
    private final ConcurrentHashMap<Boolean, CompletableFuture<Edition>> opening = new ConcurrentHashMap<>();
    /** Versions the server was seen to have replaced, never read from disk again. */
    private final Set<Version> replaced = ConcurrentHashMap.newKeySet();
    /** Good replies from the server so far; what the cache answers is not one. */
    private final AtomicLong replies = new AtomicLong();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(() -> {
        Edition edition = current.get();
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

    long replies() { return replies.get(); }

    /** The version of the file this session reads: the one last cached, or the one on the server. */
    Edition edition() {
        Edition edition = current.get();
        if (edition != null) return edition;
        // Whoever comes while it is being opened shares the outcome, a failure included.
        return files.singleFlight(opening, Boolean.TRUE, () -> {
            Edition opened = current.get();
            if (opened == null) {
                opened = stored();
                if (opened == null) opened = open();
                current.set(opened);
            }
            return opened;
        }, "Field shapes header");
    }

    /**
     * Drops a version the server no longer has, so the next {@link #edition} asks again. The note on disk
     * stays until a new header has been read and checked.
     */
    private void forget(Edition edition) {
        replaced.add(edition.version);
        current.compareAndSet(edition, null);
    }

    private Edition stored() {
        if (folder == null) return null;
        try {
            Path note = folder.resolve("edition");
            if (!Files.isRegularFile(note) || Files.size(note) > MAX_NOTE) return null;
            List<String> lines = new String(DiskCache.read(note), StandardCharsets.UTF_8).lines().toList();
            Version version = new Version(lines.get(0), Long.parseLong(lines.get(1)));
            if (!strong(version.etag()) || replaced.contains(version)) return null;
            Path head = folder.resolve(version.folder()).resolve("head");
            if (Files.size(head) > PmTiles.FIRST_BYTES) return null;
            return edition(version, DiskCache.read(head));
        } catch (IOException | RuntimeException damaged) {
            return null;
        }
    }

    private Edition open() {
        if (!online) throw new MissingTerrainException("Field shapes are not in the cache and downloads are off");
        Version[] seen = new Version[1];
        byte[] first = download(0, PmTiles.FIRST_BYTES, response -> {
            if (response.statusCode() == 200) throw files.wrong(archive, 0, PmTiles.FIRST_BYTES, "Field shapes server did not send the byte range: " + archive);
            if (response.statusCode() == 206) seen[0] = version(response, 0);
        });
        try {
            if (seen[0] == null) throw new IOException("no usable reply");
            Edition edition = edition(seen[0], first);
            files.accepted(archive, 0, PmTiles.FIRST_BYTES);
            replaced.remove(seen[0]);
            // The note names a version only once its header is really there.
            if (folder != null && DiskCache.save(folder.resolve(seen[0].folder()).resolve("head"), first))
                DiskCache.save(folder.resolve("edition"), (seen[0].etag() + "\n" + seen[0].length() + "\n").getBytes(StandardCharsets.UTF_8));
            return edition;
        } catch (IOException damaged) {
            MissingTerrainException why = files.wrong(archive, 0, PmTiles.FIRST_BYTES, "Field shapes file cannot be read: " + damaged.getMessage());
            throw new FieldShapes.Unreadable(why.getMessage(), why.trouble());
        }
    }

    private static Edition edition(Version version, byte[] first) throws IOException {
        PmTiles.Header header = PmTiles.header(first, version.length());
        byte[] root = java.util.Arrays.copyOfRange(first, (int) header.rootOffset(), (int) (header.rootOffset() + header.rootLength()));
        return new Edition(version, header, PmTiles.directory(PmTiles.decompress(root, header.internalCompression(), PmTiles.MAX_DIRECTORY_RAW)));
    }

    /** The tile, or {@link FieldTile#EMPTY} when the file's directory has none there. */
    FieldTile tile(Edition edition, int z, int x, int y) {
        if (!edition.holds(z)) throw new FieldShapes.Unreadable("Field shapes have no zoom " + z);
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
        throw new FieldShapes.Unreadable("Field shapes index is deeper than any real file's");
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
        if (length > max || offset > section - length) throw new FieldShapes.Unreadable("Field shapes index points outside the file");
    }

    /** One piece of the file from the cache, or downloaded and, once it reads, saved. A damaged copy is fetched again. */
    private <T> T piece(Edition edition, String name, long offset, int length, Parser<T> parser) {
        Path file = folder == null ? null : folder.resolve(edition.version.folder()).resolve(name);
        if (file != null && Files.isRegularFile(file)) {
            try {
                // Its size first: a wrong file is not read into memory to find that out.
                if (Files.size(file) == length) return parser.parse(DiskCache.read(file));
            } catch (IOException damaged) {
                if (!online) throw new MissingTerrainException("Cached field shapes are damaged: " + damaged.getMessage());
            }
        }
        if (!online) throw new MissingTerrainException("Field shapes are not in the cache and downloads are off");
        int[] otherTotals = new int[1];
        byte[] stored;
        try {
            stored = download(offset, length, response -> verify(edition, offset, length, otherTotals, response));
        } catch (MissingTerrainException failed) {
            // Another total under the same tag on every try: the file was replaced after all. Any other
            // outcome ends the read or uses up a try, so fewer says nothing about the file.
            if (otherTotals[0] < RangeFiles.TRIES) throw failed;
            forget(edition);
            throw new RangeFiles.EditionChanged("Field shapes file was replaced at " + archive);
        }
        try {
            T read = parser.parse(stored);
            files.accepted(archive, offset, length);
            if (file != null) DiskCache.save(file, stored);
            return read;
        } catch (IOException damaged) {
            MissingTerrainException why = files.wrong(archive, offset, length, "Field shapes file cannot be read: " + damaged.getMessage());
            throw new FieldShapes.Unreadable(why.getMessage(), why.trouble());
        }
    }

    private byte[] download(long offset, int length, java.util.function.Consumer<HttpResponse<?>> check) {
        try {
            RangeFiles.FetchResult result = files.fetchResult(archive, offset, length, check);
            // A missing or refused file is not an empty countryside.
            if (!result.isOk()) throw files.missing(archive, offset, length, result, "Field shapes file is " + (result.isNotFound() ? "missing" : "refused") + ": " + archive);
            // The first read may reach past the end of a small file; every other length is exact.
            if (offset > 0 && result.bytes().length != length) throw files.wrong(archive, offset, length, "Field shapes download came up short: " + archive);
            replies.incrementAndGet();
            return result.bytes();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted reading field shapes");
        } catch (IOException failed) {
            throw new MissingTerrainException("Field shapes: " + failed.getMessage());
        }
    }

    /**
     * Ends the read unless the reply is from the version the index came from. Only a byte range of another
     * version, or no such range, says the file was replaced; anything else, such as a sign-in page, is a
     * failed download. A range of this version that is not the one asked for is tried again.
     */
    private void verify(Edition edition, long offset, int asked, int[] otherTotals, HttpResponse<?> response) {
        if (response.statusCode() == 200) {
            long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (edition.version.equals(new Version(response.headers().firstValue("ETag").orElse(""), length))) return;
            throw files.wrong(archive, offset, asked, "Field shapes server answered with something else: " + archive);
        }
        if (response.statusCode() == 206) {
            Version now = version(response, offset);
            if (now == null) return;
            // A strong tag names the bytes, so under the same one another length or total is a bad reply.
            if (now.etag().equals(edition.version.etag())) {
                boolean otherTotal = now.length() != edition.version.length();
                if (otherTotal) otherTotals[0]++;
                if (!otherTotal && range(response).length() == asked) return;
                throw new UncheckedIOException(new RangeFiles.InvalidRangeResponseException(
                        "Field shapes server sent the wrong range of " + archive));
            }
        }
        // What is left is another version's bytes, or a 416: every range asked for lies inside this one's length.
        forget(edition);
        throw new RangeFiles.EditionChanged("Field shapes file was replaced at " + archive);
    }

    /**
     * The version a 206 reply is from, or null when its range is not usable, which the transfer then
     * refuses and tries again.
     */
    private Version version(HttpResponse<?> response, long offset) {
        RangeFiles.ContentRange range = range(response);
        if (range == null || range.start() != offset) return null;
        String etag = response.headers().firstValue("ETag").orElse("");
        // Without a strong tag two files of one length cannot be told apart.
        if (!strong(etag) || range.total() <= 0)
            throw files.wrong(archive, offset, range.length(), "Field shapes server did not say which file this is: " + archive);
        return new Version(etag, range.total());
    }

    /** The reply's one Content-Range, or null when it has none that reads. */
    private RangeFiles.ContentRange range(HttpResponse<?> response) {
        List<String> ranges = response.headers().allValues("Content-Range");
        if (ranges.size() != 1) return null;
        try { return RangeFiles.parseContentRange(ranges.get(0), archive); }
        catch (RangeFiles.InvalidRangeResponseException malformed) { return null; }
    }

    private static boolean strong(String etag) {
        return etag.length() > 2 && etag.startsWith("\"") && etag.endsWith("\"");
    }

    @Override public void close() { files.close(); }
}
