package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** PMTiles v3 lookup for the z14 Overture buildings layer. All reads belong to one archive version. */
final class OverturePMTiles {
    @FunctionalInterface
    interface Ranges {
        byte[] read(long offset, int length) throws IOException, InterruptedException;
    }

    private static final int HEADER = 127, PREFIX = 16384;
    private static final int ZOOM = 14, SIDE = 1 << ZOOM;
    private static final int NONE = 1, GZIP = 2;
    private static final int MAX_DIRECTORY = 512 << 10, MAX_ENTRIES = 32768, MAX_DEPTH = 4;
    private static final int CACHED_LEAVES = 8;
    private static final int MAX_TILE = 8 << 20, MAX_DECODED = 24 << 20;
    private static final byte[] MISSING = new byte[0];

    private final Ranges ranges;
    private final Header header;
    private final Directory root;
    // LruMap also trims under MemoryPressure. At most 1 MiB of primitive arrays per directory.
    private final LruMap<Leaf, Directory> leaves = new LruMap<>(CACHED_LEAVES);
    private final Map<Leaf, FutureTask<Directory>> loading = new HashMap<>();

    private OverturePMTiles(Ranges ranges, Header header, Directory root) {
        this.ranges = ranges;
        this.header = header;
        this.root = root;
    }

    static OverturePMTiles open(byte[] prefix, long total, Ranges ranges) throws IOException, InterruptedException {
        if (total < HEADER || prefix == null || prefix.length != Math.min(PREFIX, total))
            throw new IOException("Invalid PMTiles prefix");
        Header header = Header.parse(prefix, total);
        Section root = header.root;
        byte[] bytes = new byte[(int) root.length];
        // Normally the entire root is in the prefix. Allow a bounded extension for larger roots.
        int present = (int) Math.max(0, Math.min(root.length, prefix.length - root.start));
        if (present > 0) System.arraycopy(prefix, (int) root.start, bytes, 0, present);
        if (present < bytes.length) {
            byte[] rest = exact(ranges, root.start + present, bytes.length - present);
            System.arraycopy(rest, 0, bytes, present, rest.length);
        }
        return new OverturePMTiles(ranges, header, directory(bytes, header, header.first, header.end, true));
    }

    /** Empty means absent. Null means an unusable tile. Index and transport failures propagate to the caller. */
    byte[] tile(int x, int y) throws IOException, InterruptedException {
        long id = tileId(x, y);
        Directory dir = root;
        long end = header.end;
        long[] visited = new long[MAX_DEPTH - 1];
        for (int depth = 0; ; depth++) {
            int i = Arrays.binarySearch(dir.ids, id);
            if (i < 0) i = -i - 2;
            if (i < 0) return MISSING;
            long run = dir.runs[i], offset = dir.offsets[i], length = dir.lengths[i];
            if (run > 0) {
                if (id - dir.ids[i] >= run) return MISSING;
                if (length > MAX_TILE) return null;
                byte[] bytes = exact(ranges, header.tiles.start + offset, (int) length);
                if (!header.tileGzip) return bytes;
                try {
                    return gunzip(bytes, MAX_DECODED);
                } catch (IOException malformed) {
                    return null;
                }
            }
            if (depth == visited.length) throw new IOException("PMTiles directory too deep");
            for (int j = 0; j < depth; j++)
                if (visited[j] == offset) throw new IOException("PMTiles directory cycle");
            visited[depth] = offset;
            if (i + 1 < dir.ids.length) end = dir.ids[i + 1];
            dir = leaf(new Leaf(offset, (int) length, dir.ids[i], end));
        }
    }

    private static byte[] exact(Ranges ranges, long offset, int length) throws IOException, InterruptedException {
        byte[] bytes = ranges.read(offset, length);
        if (bytes == null || bytes.length != length) throw new IOException("Wrong PMTiles range length");
        return bytes;
    }

    private record Leaf(long offset, int length, long first, long end) {}

    private Directory leaf(Leaf key) throws IOException, InterruptedException {
        FutureTask<Directory> task;
        boolean owner;
        synchronized (leaves) {
            Directory cached = leaves.get(key);
            if (cached != null) return cached;
            task = loading.get(key);
            owner = task == null;
            if (owner) {
                task = new FutureTask<>(() -> directory(exact(ranges, header.leaves.start + key.offset, key.length),
                        header, key.first, key.end, false));
                loading.put(key, task);
            }
        }
        try {
            if (owner) task.run();
            Directory dir = DataWaits.get(task);
            if (owner) synchronized (leaves) { leaves.putAndTrim(key, dir, CACHED_LEAVES); }
            return dir;
        } catch (ExecutionException failure) {
            switch (failure.getCause()) {
                case IOException io -> throw io;
                case InterruptedException interrupted -> throw interrupted;
                case RuntimeException runtime -> throw runtime;
                case Error error -> throw error;
                default -> throw new IOException(failure.getCause());
            }
        } finally {
            if (owner) synchronized (leaves) { loading.remove(key); }
        }
    }

    private record Section(long start, long length) {
        static Section read(ByteBuffer b, long total) throws IOException {
            long start = b.getLong(), length = b.getLong();
            if (start < 0 || length < 0 || (length != 0 && start < HEADER) || start > total - length)
                throw new IOException("Invalid PMTiles section");
            return new Section(start, length);
        }

        boolean overlaps(Section other) {
            return length > 0 && other.length > 0 && start < other.start + other.length && other.start < start + length;
        }
    }

    private record Header(Section root, Section leaves, Section tiles, boolean directoryGzip, boolean tileGzip,
                          long first, long end, long addressed, long entries) {
        static Header parse(byte[] prefix, long total) throws IOException {
            ByteBuffer b = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
            for (byte expected : new byte[]{'P', 'M', 'T', 'i', 'l', 'e', 's', 3})
                if (b.get() != expected) throw new IOException("Expected PMTiles v3");
            Section root = Section.read(b, total), metadata = Section.read(b, total);
            Section leaves = Section.read(b, total), tiles = Section.read(b, total);
            if (root.length == 0 || root.length > MAX_DIRECTORY || tiles.length == 0
                    || root.overlaps(metadata) || root.overlaps(leaves) || root.overlaps(tiles)
                    || metadata.overlaps(leaves) || metadata.overlaps(tiles) || leaves.overlaps(tiles))
                throw new IOException("Invalid PMTiles layout");
            long addressed = b.getLong(), entries = b.getLong(), contents = b.getLong();
            int clustered = b.get(), internal = b.get(), tile = b.get(), type = b.get();
            int min = b.get(), max = b.get();
            if ((clustered != 0 && clustered != 1) || (internal != NONE && internal != GZIP)
                    || (tile != NONE && tile != GZIP) || type != 1 || min < 0 || min > ZOOM || max < ZOOM || max > 31)
                throw new IOException("Expected z14 PMTiles vector data with gzip or no compression");
            int west = b.getInt(), south = b.getInt(), east = b.getInt(), north = b.getInt();
            int centerZoom = b.get(), lon = b.getInt(), lat = b.getInt();
            if (west < -1800000000 || east > 1800000000 || south < -900000000 || north > 900000000
                    || west > east || south > north || centerZoom < 0 || centerZoom > 31
                    || Math.abs((long) lon) > 1800000000 || Math.abs((long) lat) > 900000000)
                throw new IOException("Invalid PMTiles bounds or center");
            long first = firstId(min), end = firstId(max) + (1L << (2 * max));
            // Each count can independently be zero (unknown).
            if (addressed < 0 || addressed > end - first || entries < 0 || entries > end - first
                    || contents < 0 || contents > tiles.length || contents > end - first
                    || (addressed != 0 && (entries > addressed || contents > addressed))
                    || (entries != 0 && contents > entries))
                throw new IOException("Invalid PMTiles counts");
            return new Header(root, leaves, tiles, internal == GZIP, tile == GZIP, first, end, addressed, entries);
        }
    }

    private static long firstId(int zoom) {
        return ((1L << (2 * zoom)) - 1) / 3;
    }

    private static long tileId(int x, int y) throws IOException {
        if (x < 0 || y < 0 || x >= SIDE || y >= SIDE) throw new IOException("Outside z14 tile grid");
        long id = firstId(ZOOM);
        // At each Hilbert step, rotate the remaining low bits into the next quadrant's frame.
        for (int bit = SIDE / 2; bit > 0; bit >>= 1) {
            boolean right = (x & bit) != 0, down = (y & bit) != 0;
            int quadrant = right ? (down ? 2 : 3) : (down ? 1 : 0);
            id += (long) quadrant * bit * bit;
            if (!down) {
                int oldX = x;
                x = right ? ~y : y;
                y = right ? ~oldX : oldX;
            }
        }
        return id;
    }

    private record Directory(long[] ids, long[] runs, long[] lengths, long[] offsets) {}

    private static Directory directory(byte[] bytes, Header h, long first, long end, boolean root) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(h.directoryGzip ? gunzip(bytes, 1 << 20) : bytes);
        long count = varint(b);
        if (count == 0 || count > MAX_ENTRIES || count > b.remaining() / 4 || (h.entries != 0 && count > h.entries))
            throw new IOException("Invalid PMTiles directory size");
        int n = (int) count;
        long[] ids = new long[n], runs = new long[n], lengths = new long[n], offsets = new long[n];
        long id = 0;
        for (int i = 0; i < n; i++) {
            long delta = varint(b);
            if ((i != 0 && delta == 0) || delta >= end - id) throw new IOException("Invalid PMTiles tile ID");
            id += delta;
            ids[i] = id;
        }
        if (ids[0] < first || (!root && ids[0] != first)) throw new IOException("Wrong first PMTiles tile ID");
        long addressed = 0;
        boolean hasLeaves = false;
        for (int i = 0; i < n; i++) {
            long run = runs[i] = varint(b);
            if (run > (i + 1 < n ? ids[i + 1] : end) - ids[i]) throw new IOException("Overlapping PMTiles run");
            hasLeaves |= run == 0;
            addressed += Math.max(1, run);
        }
        if ((h.addressed != 0 && addressed > h.addressed) || (root && !hasLeaves
                && ((h.addressed != 0 && addressed != h.addressed) || (h.entries != 0 && n != h.entries))))
            throw new IOException("Inconsistent PMTiles counts");
        for (int i = 0; i < n; i++) {
            long length = lengths[i] = varint(b);
            if (length == 0 || (runs[i] == 0 && length > MAX_DIRECTORY)) throw new IOException("Invalid PMTiles length");
        }
        for (int i = 0; i < n; i++) {
            long encoded = varint(b);
            if (i == 0 && encoded == 0) throw new IOException("Missing first PMTiles offset");
            long offset = encoded == 0 ? offsets[i - 1] + lengths[i - 1] : encoded - 1;
            long limit = runs[i] == 0 ? h.leaves.length : h.tiles.length;
            if (offset > limit - lengths[i]) throw new IOException("PMTiles entry outside section");
            offsets[i] = offset;
        }
        if (b.hasRemaining()) throw new IOException("Trailing PMTiles directory bytes");
        return new Directory(ids, runs, lengths, offsets);
    }

    private static long varint(ByteBuffer b) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 63 && b.hasRemaining(); shift += 7) {
            int next = b.get() & 255;
            if (shift != 0 && next == 0) throw new IOException("Overlong PMTiles varint");
            value |= (long) (next & 127) << shift;
            if (next < 128) return value;
        }
        throw new IOException("Truncated or overflowing PMTiles varint");
    }

    // One complete gzip member. GZIPInputStream accepts trailing garbage and recurses for empty members.
    private static byte[] gunzip(byte[] bytes, int limit) throws IOException {
        if (bytes.length < 18 || bytes[0] != 31 || bytes[1] != (byte) 139 || bytes[2] != 8 || (bytes[3] & 224) != 0)
            throw new IOException("Invalid gzip header");
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int trailer = bytes.length - 8;
        int size = b.getInt(trailer + 4);
        if (size <= 0 || size > limit) throw new IOException("Invalid gzip size");
        CRC32 crc = new CRC32();
        int flags = bytes[3], start = 10;
        if ((flags & 4) != 0) start += 2 + (b.getShort(start) & 65535);
        for (int flag = 8; flag <= 16; flag <<= 1) {
            if ((flags & flag) == 0) continue;
            while (start < trailer && bytes[start] != 0) start++;
            start++;
        }
        if (start >= trailer) throw new IOException("Truncated gzip header");
        if ((flags & 2) != 0) {
            crc.update(bytes, 0, start);
            if (start + 2 >= trailer || (short) crc.getValue() != b.getShort(start)) throw new IOException("Bad gzip header CRC");
            start += 2;
            crc.reset();
        }
        byte[] out = new byte[size];
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(bytes, start, bytes.length - start);
            int done = 0;
            while (done < size && !inflater.finished()) {
                int n = inflater.inflate(out, done, size - done);
                if (n == 0) break;
                done += n;
            }
            // A final empty deflate block can follow an exactly full output buffer.
            if (done == size && !inflater.finished() && inflater.inflate(new byte[1]) != 0)
                throw new IOException("Gzip exceeds declared size");
            if (done != size || !inflater.finished() || inflater.getRemaining() != 8)
                throw new IOException("Invalid gzip stream length");
        } catch (DataFormatException bad) {
            throw new IOException("Invalid gzip stream", bad);
        } finally {
            inflater.end();
        }
        crc.update(out);
        if ((int) crc.getValue() != b.getInt(trailer)) throw new IOException("Bad gzip CRC");
        return out;
    }
}
