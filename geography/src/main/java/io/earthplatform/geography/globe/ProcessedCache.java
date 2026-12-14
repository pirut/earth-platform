package io.earthplatform.geography.globe;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;

/**
 * Versioned, atomic, CRC-checked binary disk cache encoding for derived Earth Platform products
 * (processed elevation tiles, traced river tiles, drained z10 regions, and bare-earth fields).
 *
 * <p>Every entry starts with a fixed 36-byte big-endian header:
 * {@code magic(4) | version(4) | keyHash(8) | coordA(4) | coordB(4) | coordC(4) | rawLength(4) | crc32(4)},
 * followed by a zlib {@link java.util.zip.Deflater#BEST_SPEED} compressed payload. Any truncated,
 * corrupted, or version-mismatched file returns {@code null} safely so callers recompute cleanly.
 */
final class ProcessedCache {
    static final int HEADER_BYTES = 36;
    /** Magic tags for each derived cache family. */
    static final int MAGIC_ELEVATION = 0x45505431; // "EPT1"
    static final int MAGIC_RIVER = 0x45505231;     // "EPR1"
    static final int MAGIC_DRAINAGE = 0x45504431;  // "EPD1"
    static final int MAGIC_BARE_EARTH = 0x45504233; // "EPB3"

    private ProcessedCache() {}

    /** Deterministic non-zero 64-bit key hash (FNV-1a + SplitMix64 finalizer). */
    static long hash64(String key) {
        if (key == null) return 0L;
        byte[] utf8 = key.getBytes(StandardCharsets.UTF_8);
        long h = 0xCBF29CE484222325L ^ utf8.length;
        for (byte b : utf8) {
            h ^= (b & 0xFFL);
            h *= 0x100000001B3L;
        }
        h ^= h >>> 30;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 27;
        h *= 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return h == 0L ? 1L : h;
    }

    /** Short filesystem-safe 16-hex directory slug for a cache identity string. */
    static String slug(String key) {
        return String.format("%016x", hash64(key));
    }

    /**
     * A constant all-zero payload shared by many cache entries. Only the key and
     * coordinates differ. The CRC covers the payload alone, so reuse its zlib bytes too.
     */
    static final class ZeroTemplate {
        private final byte[] encoded;

        ZeroTemplate(int magic, int version, int length) {
            encoded = encode(magic, version, 0, 0, 0, 0, new byte[length], length);
        }

        byte[] entry(long keyHash, int a, int b, int c) {
            byte[] copy = encoded.clone();
            ByteBuffer.wrap(copy).order(ByteOrder.BIG_ENDIAN).position(2 * Integer.BYTES)
                    .putLong(keyHash).putInt(a).putInt(b).putInt(c);
            return copy;
        }
    }

    /** Encodes header + BEST_SPEED deflated payload. */
    static byte[] encode(int magic, int version, long keyHash, int a, int b, int c, byte[] payload, int payloadLen) {
        CRC32 crc = new CRC32();
        crc.update(payload, 0, payloadLen);
        int checksum = (int) crc.getValue();

        byte[] header = new byte[HEADER_BYTES];
        ByteBuffer hdr = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN);
        hdr.putInt(magic);
        hdr.putInt(version);
        hdr.putLong(keyHash);
        hdr.putInt(a);
        hdr.putInt(b);
        hdr.putInt(c);
        hdr.putInt(payloadLen);
        hdr.putInt(checksum);

        ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER_BYTES + Math.max(64, payloadLen / 3));
        out.write(header, 0, HEADER_BYTES);
        Deflate.deflateTo(payload, 0, payloadLen, out);
        return out.toByteArray();
    }

    /**
     * Reads and validates an entry with an expected exact uncompressed byte length.
     * Returns {@code null} on miss, version/key mismatch, truncation, or corruption.
     */
    static byte[] readExact(Path path, int magic, int version, long keyHash, int a, int b, int c, int expectedLength) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        byte[] raw;
        try {
            raw = DiskCache.read(path);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
        if (raw.length < HEADER_BYTES) {
            deleteQuietly(path);
            return null;
        }
        ByteBuffer hdr = ByteBuffer.wrap(raw, 0, HEADER_BYTES).order(ByteOrder.BIG_ENDIAN);
        int fileMagic = hdr.getInt();
        int fileVersion = hdr.getInt();
        long fileKey = hdr.getLong();
        int fa = hdr.getInt(), fb = hdr.getInt(), fc = hdr.getInt();
        int rawLength = hdr.getInt();
        int expectedCrc = hdr.getInt();
        if (fileMagic != magic || fileVersion != version || fileKey != keyHash) return null;
        if (fa != a || fb != b || fc != c || rawLength != expectedLength) {
            deleteQuietly(path);
            return null;
        }
        byte[] out = new byte[expectedLength];
        try {
            if (Deflate.inflate(raw, HEADER_BYTES, raw.length - HEADER_BYTES, out, 0, expectedLength) != expectedLength) {
                deleteQuietly(path);
                return null;
            }
        } catch (DataFormatException | RuntimeException corrupt) {
            deleteQuietly(path);
            return null;
        }
        CRC32 crc = new CRC32();
        crc.update(out, 0, expectedLength);
        if ((int) crc.getValue() != expectedCrc) {
            deleteQuietly(path);
            return null;
        }
        return out;
    }

    /**
     * Reads and validates an entry with a variable uncompressed length up to {@code maxLength}.
     * Returns {@code null} on miss, version/key mismatch, truncation, or corruption.
     */
    static byte[] readVariable(Path path, int magic, int version, long keyHash, int a, int b, int c, int maxLength) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        byte[] raw;
        try {
            raw = DiskCache.read(path);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
        if (raw.length < HEADER_BYTES) {
            deleteQuietly(path);
            return null;
        }
        ByteBuffer hdr = ByteBuffer.wrap(raw, 0, HEADER_BYTES).order(ByteOrder.BIG_ENDIAN);
        int fileMagic = hdr.getInt();
        int fileVersion = hdr.getInt();
        long fileKey = hdr.getLong();
        int fa = hdr.getInt(), fb = hdr.getInt(), fc = hdr.getInt();
        int rawLength = hdr.getInt();
        int expectedCrc = hdr.getInt();
        if (fileMagic != magic || fileVersion != version) return null;
        if (keyHash != 0L && fileKey != keyHash) return null;
        if (fa != a || fb != b || fc != c || rawLength < 0 || rawLength > maxLength) {
            deleteQuietly(path);
            return null;
        }
        byte[] out = new byte[rawLength];
        try {
            if (rawLength > 0 && Deflate.inflate(raw, HEADER_BYTES, raw.length - HEADER_BYTES, out, 0, rawLength) != rawLength) {
                deleteQuietly(path);
                return null;
            }
        } catch (DataFormatException | RuntimeException corrupt) {
            deleteQuietly(path);
            return null;
        }
        CRC32 crc = new CRC32();
        crc.update(out, 0, rawLength);
        if ((int) crc.getValue() != expectedCrc) {
            deleteQuietly(path);
            return null;
        }
        return out;
    }

    /** Lossless byte-plane shuffle of float[] for significantly better BEST_SPEED deflate compression. */
    static byte[] shuffleFloats(float[] values) {
        int n = values.length;
        byte[] out = new byte[n * 4];
        int o1 = n, o2 = n * 2, o3 = n * 3;
        for (int i = 0; i < n; i++) {
            int bits = Float.floatToRawIntBits(values[i]);
            out[i] = (byte) (bits >>> 24);
            out[o1 + i] = (byte) (bits >>> 16);
            out[o2 + i] = (byte) (bits >>> 8);
            out[o3 + i] = (byte) bits;
        }
        return out;
    }

    /** Inverse of {@link #shuffleFloats(float[])}; bit-for-bit identical. */
    static float[] unshuffleFloats(byte[] bytes) {
        int n = bytes.length / 4;
        float[] out = new float[n];
        int o1 = n, o2 = n * 2, o3 = n * 3;
        for (int i = 0; i < n; i++) {
            int bits = ((bytes[i] & 0xFF) << 24)
                    | ((bytes[o1 + i] & 0xFF) << 16)
                    | ((bytes[o2 + i] & 0xFF) << 8)
                    | (bytes[o3 + i] & 0xFF);
            out[i] = Float.intBitsToFloat(bits);
        }
        return out;
    }

    private static void deleteQuietly(Path path) {
        try { Files.deleteIfExists(path); } catch (IOException | RuntimeException ignored) {}
    }
}
