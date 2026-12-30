package io.earthplatform.geography.globe;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/**
 * The parts of the PMTiles version 3 format needed to find one tile: the fixed header, directories
 * and the Hilbert tile number, written from the public specification
 * (github.com/protomaps/PMTiles, {@code spec/v3}). No network or disk here. Every length is checked
 * before anything is allocated from it, so a damaged file ends in an {@link IOException}.
 */
final class PmTiles {
    /** The specification keeps the header and the root directory within these first bytes. */
    static final int FIRST_BYTES = 16384;
    static final int HEADER_BYTES = 127;
    /** Largest leaf directory asked for, and largest decompressed directory. */
    static final int MAX_DIRECTORY = 1 << 20, MAX_DIRECTORY_RAW = 8 << 20;
    /** Largest tile asked for, and largest decompressed tile. */
    static final int MAX_TILE = 4 << 20, MAX_TILE_RAW = 16 << 20;
    /** Directories followed from the root before the file is taken to be damaged. */
    static final int MAX_DEPTH = 4;
    private static final int NONE = 1, GZIP = 2, MVT = 1;

    record Header(long rootOffset, long rootLength, long leafOffset, long leafLength, long dataOffset,
                  long dataLength, int internalCompression, int tileCompression, int minZoom, int maxZoom) {}

    /** Entries in tile number order. A run of 0 points at a leaf directory instead of a tile. */
    record Directory(long[] ids, long[] runs, int[] lengths, long[] offsets) {
        /** The last entry at or before {@code id} that covers it or leads to it, or -1. */
        int find(long id) {
            int at = Arrays.binarySearch(ids, id);
            if (at < 0) at = -at - 2;
            if (at < 0) return -1;
            return runs[at] == 0 || id - ids[at] < runs[at] ? at : -1;
        }
    }

    private PmTiles() {}

    /** Reads the header at the start of {@code first}, for a file {@code fileLength} bytes long. */
    static Header header(byte[] first, long fileLength) throws IOException {
        if (first.length < HEADER_BYTES || !new String(first, 0, 7, java.nio.charset.StandardCharsets.US_ASCII).equals("PMTiles")
                || first[7] != 3) throw new IOException("Not a PMTiles version 3 file");
        ByteBuffer b = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN);
        Header header = new Header(b.getLong(8), b.getLong(16), b.getLong(40), b.getLong(48), b.getLong(56), b.getLong(64),
                first[97], first[98], first[100] & 255, first[101] & 255);
        section(header.rootOffset, header.rootLength, Math.min(fileLength, first.length), "root directory");
        section(header.leafOffset, header.leafLength, fileLength, "leaf directories");
        section(header.dataOffset, header.dataLength, fileLength, "tile data");
        if (header.rootOffset < HEADER_BYTES || header.rootLength == 0) throw new IOException("Invalid PMTiles root directory");
        compression(header.internalCompression);
        compression(header.tileCompression);
        if (first[99] != MVT) throw new IOException("PMTiles file does not hold vector tiles");
        if (header.minZoom > header.maxZoom || header.maxZoom > 26) throw new IOException("Invalid PMTiles zoom range");
        return header;
    }

    private static void section(long offset, long length, long size, String what) throws IOException {
        if (offset < 0 || length < 0 || offset > size || length > size - offset) throw new IOException("PMTiles " + what + " outside the file");
    }

    private static void compression(int kind) throws IOException {
        if (kind != NONE && kind != GZIP) throw new IOException("Unsupported PMTiles compression " + kind);
    }

    /** A stored directory or tile decompressed, never past {@code max} bytes. */
    static byte[] decompress(byte[] stored, int compression, int max) throws IOException {
        if (compression == NONE) {
            if (stored.length > max) throw new IOException("PMTiles data exceeds size limit");
            return stored;
        }
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(stored))) {
            byte[] raw = in.readNBytes(max + 1);
            if (raw.length > max) throw new IOException("PMTiles data exceeds size limit");
            return raw;
        }
    }

    /** A decompressed directory: counts, then every id delta, run, length and offset, as varints. */
    static Directory directory(byte[] raw) throws IOException {
        int[] at = {0};
        long count = varint(raw, at);
        // Each entry takes at least four bytes, so the count is bounded by what was read.
        if (count < 1 || count > (raw.length - at[0]) / 4) throw new IOException("Invalid PMTiles directory size");
        int n = (int) count;
        long[] ids = new long[n], runs = new long[n], offsets = new long[n];
        int[] lengths = new int[n];
        long id = 0;
        for (int i = 0; i < n; i++) {
            long delta = varint(raw, at);
            if (i > 0 && delta <= 0 || delta < 0 || delta > Long.MAX_VALUE - id) throw new IOException("PMTiles directory out of order");
            ids[i] = id += delta;
        }
        for (int i = 0; i < n; i++) {
            runs[i] = varint(raw, at);
            if (runs[i] < 0 || runs[i] > 0xFFFF_FFFFL) throw new IOException("Invalid PMTiles run length");
        }
        for (int i = 0; i < n; i++) {
            long length = varint(raw, at);
            if (length < 1 || length > MAX_TILE) throw new IOException("Invalid PMTiles entry length");
            lengths[i] = (int) length;
        }
        for (int i = 0; i < n; i++) {
            long value = varint(raw, at);
            if (value == 0 && i > 0) offsets[i] = offsets[i - 1] + lengths[i - 1];
            else if (value > 0) offsets[i] = value - 1;
            else throw new IOException("Invalid PMTiles entry offset");
            if (offsets[i] < 0) throw new IOException("Invalid PMTiles entry offset");
        }
        if (at[0] != raw.length) throw new IOException("PMTiles directory has trailing bytes");
        return new Directory(ids, runs, lengths, offsets);
    }

    private static long varint(byte[] bytes, int[] at) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 63 && at[0] < bytes.length; shift += 7) {
            int b = bytes[at[0]++] & 255;
            value |= (long) (b & 127) << shift;
            if (b < 128) return value;
        }
        throw new IOException("Invalid PMTiles varint");
    }

    /** The number of tile {@code z/x/y}: every lower zoom's tiles first, then this zoom's along a Hilbert curve. */
    static long tileId(int z, int x, int y) {
        if (z < 0 || z > 26 || x < 0 || y < 0 || x >= 1 << z || y >= 1 << z) throw new IllegalArgumentException("No tile " + z + "/" + x + "/" + y);
        long before = ((1L << (2 * z)) - 1) / 3, along = 0;
        long col = x, row = y;
        for (long s = (1L << z) >> 1; s > 0; s >>= 1) {
            long rx = (col & s) != 0 ? 1 : 0, ry = (row & s) != 0 ? 1 : 0;
            along += s * s * ((3 * rx) ^ ry);
            if (ry == 0) {
                if (rx == 1) {
                    col = s - 1 - (col & (s - 1));
                    row = s - 1 - (row & (s - 1));
                }
                long swap = col;
                col = row;
                row = swap;
            }
        }
        return before + along;
    }
}
