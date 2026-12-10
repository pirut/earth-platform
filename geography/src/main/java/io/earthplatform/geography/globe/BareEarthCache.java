package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.BareEarth.Field;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.zip.InflaterInputStream;

import static io.earthplatform.geography.globe.BareEarth.GRID;
import static io.earthplatform.geography.globe.BareEarth.NONE;

/**
 * The disk cache of {@link BareEarth}'s worked-out fields: each kept compressed with
 * {@link ProcessedCache}, carrying a versioned metadata header ({@code sourceKeyHash} from
 * {@code (elevationId, coverVersion)} plus tile coordinates and input digest).
 *
 * <p>Pinned production worlds can hit the cache directly via {@link #readBySourceKey} BEFORE
 * loading all 9 zoom-12 elevation tiles, reading 262k WorldCover pixels, and hashing 524k inputs.
 * Synthetic or unkeyed callers fall back to exact input-digest verification (including backwards-
 * compatible reads of legacy {@value #LEGACY_FORMAT} files).
 */
final class BareEarthCache {
    private BareEarthCache() {}

    /** Legacy v2 format (raw zlib stream starting with format int + digest). */
    static final int LEGACY_FORMAT = 2;
    /** Versioned fast-key format wrapped in {@link ProcessedCache} (magic EPB3 + CRC32 + BEST_SPEED). */
    static final int FORMAT = 3;

    private static final int CELLS = GRID * GRID;
    /** Payload size upper bound: digest(8) + flags(1) + ground(6*CELLS) + delta(9*CELLS). */
    private static final int MAX_PAYLOAD = 9 + CELLS * 15;

    /** A 64-bit digest of a window's metres and classes. */
    static long digest(float[] dem, byte[] code) {
        long h = 0x9E3779B97F4A7C15L ^ dem.length;
        for (float m : dem) h = (h ^ Float.floatToRawIntBits(m)) * 0x100000001B3L;
        for (int k = 0; k < code.length; k += 8) {
            long word = 0;
            for (int b = 0; b < 8 && k + b < code.length; b++) word |= (code[k + b] & 0xFFL) << 8 * b;
            h = (h ^ word) * 0x100000001B3L;
        }
        return h ^ h >>> 29;
    }

    /** Encodes a field with both its source-version key hash and input digest. */
    static byte[] write(Field field, long digest, long sourceKeyHash, int tileX, int tileY) {
        boolean hasGround = field.ground() != null;
        boolean hasDelta = field.delta() != null;
        int len = 9 + (hasGround ? CELLS * 6 : 0) + (hasDelta ? CELLS * 9 : 0);
        byte[] payload = new byte[len];
        ByteBuffer out = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        out.putLong(digest);
        out.put((byte) ((hasGround ? 1 : 0) | (hasDelta ? 2 : 0)));
        if (hasGround) {
            putFloats(out, field.ground());
            out.put(field.weight());
            out.put(field.water());
        }
        if (hasDelta) {
            putFloats(out, field.delta());
            putFloats(out, field.smooth());
            out.put(field.band());
        }
        return ProcessedCache.encode(ProcessedCache.MAGIC_BARE_EARTH, FORMAT, sourceKeyHash,
                BareEarth.ZOOM, tileX, tileY, payload, len);
    }

    /** Legacy helper preserved for tests/unkeyed writes. */
    static byte[] write(Field field, long digest) {
        return write(field, digest, 0L, 0, 0);
    }

    /**
     * Fast-key cache lookup by {@code (sourceKeyHash, tileX, tileY)} before loading any elevation
     * tiles or WorldCover pixels. Returns {@code null} on miss, changed elevation/cover version,
     * legacy format, or corrupt file.
     */
    static Field readBySourceKey(Path path, long sourceKeyHash, int tileX, int tileY) {
        if (sourceKeyHash == 0L) return null;
        byte[] payload = ProcessedCache.readVariable(path, ProcessedCache.MAGIC_BARE_EARTH, FORMAT,
                sourceKeyHash, BareEarth.ZOOM, tileX, tileY, MAX_PAYLOAD);
        if (payload == null) return null;
        return decodePayload(payload, 0L, false);
    }

    /** The field kept at a path for a window with this digest, or null where there's none or it's for other data. */
    static Field read(Path path, long digest, long sourceKeyHash, int tileX, int tileY) {
        byte[] payload = ProcessedCache.readVariable(path, ProcessedCache.MAGIC_BARE_EARTH, FORMAT,
                sourceKeyHash, BareEarth.ZOOM, tileX, tileY, MAX_PAYLOAD);
        if (payload != null) return decodePayload(payload, digest, true);
        return readLegacy(path, digest);
    }

    static Field read(Path path, long digest) {
        return read(path, digest, 0L, 0, 0);
    }

    private static Field decodePayload(byte[] payload, long expectedDigest, boolean checkDigest) {
        if (payload.length < 9) return null;
        ByteBuffer in = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        long fileDigest = in.getLong();
        if (checkDigest && fileDigest != expectedDigest) return null;
        int flags = in.get() & 0xFF;
        boolean hasGround = (flags & 1) != 0;
        boolean hasDelta = (flags & 2) != 0;
        int expectedLen = 9 + (hasGround ? CELLS * 6 : 0) + (hasDelta ? CELLS * 9 : 0);
        if (payload.length != expectedLen) return null;
        float[] ground = null, delta = null, smooth = null;
        byte[] weight = null, water = null, band = null;
        if (hasGround) {
            ground = getFloats(in);
            weight = new byte[CELLS]; in.get(weight);
            water = new byte[CELLS]; in.get(water);
        }
        if (hasDelta) {
            delta = getFloats(in);
            smooth = getFloats(in);
            band = new byte[CELLS]; in.get(band);
        }
        return ground == null && delta == null ? NONE : new Field(ground, weight, water, delta, smooth, band);
    }

    /** Backwards-compatible reader for pre-v3 raw zlib {@value #LEGACY_FORMAT} cache files. */
    private static Field readLegacy(Path path, long digest) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        DiskCache.used(path);
        try (InputStream file = Files.newInputStream(path);
             DataInputStream in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(file), 1 << 16))) {
            if (in.readInt() != LEGACY_FORMAT || in.readLong() != digest) return null;
            float[] ground = null, delta = null, smooth = null;
            byte[] weight = null, water = null, band = null;
            if (in.readBoolean()) { ground = floats(in); weight = bytes(in); water = bytes(in); }
            if (in.readBoolean()) { delta = floats(in); smooth = floats(in); band = bytes(in); }
            return ground == null && delta == null ? NONE : new Field(ground, weight, water, delta, smooth, band);
        } catch (IOException | UncheckedIOException corrupt) {
            return null;
        }
    }

    private static void putFloats(ByteBuffer out, float[] values) {
        for (float v : values) out.putInt(Float.floatToRawIntBits(v));
    }

    private static float[] getFloats(ByteBuffer in) {
        float[] values = new float[CELLS];
        for (int k = 0; k < CELLS; k++) values[k] = Float.intBitsToFloat(in.getInt());
        return values;
    }

    private static float[] floats(DataInputStream in) throws IOException {
        float[] values = new float[CELLS];
        for (int k = 0; k < values.length; k++) values[k] = Float.intBitsToFloat(in.readInt());
        return values;
    }

    private static byte[] bytes(DataInputStream in) throws IOException {
        byte[] values = new byte[CELLS];
        in.readFully(values);
        return values;
    }
}
