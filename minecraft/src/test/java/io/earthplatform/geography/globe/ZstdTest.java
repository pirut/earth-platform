package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Frames made by the reference encoder (geography/tools/zstd-fixtures.py), and damage done to them. */
class ZstdTest {
    private static final int SIDE = 48;

    @Test void readsWhatTheReferenceEncoderWrites() throws IOException {
        for (String level : new String[] {"terrain-1", "terrain-9", "terrain-19"}) assertArrayEquals(terrain(), Zstd.decompress(frame(level), SIDE * SIDE * 4), level);
        assertArrayEquals(skewed(), Zstd.decompress(frame("skewed"), 5000));
        assertArrayEquals(words(), Zstd.decompress(frame("words"), 140_000), "a second block goes on from the first");
        assertArrayEquals(new byte[300_000], Zstd.decompress(frame("zeros"), 300_000));
        assertArrayEquals(new byte[0], Zstd.decompress(frame("empty"), 0));
    }

    @Test void undoesTheHorizontalPredictor() throws IOException {
        float[] block = CogBlocks.zstd(frame("terrain-9"), SIDE, false, 2);
        for (int j = 0; j < SIDE; j++) for (int i = 0; i < SIDE; i++) assertEquals(height(i, j), block[j * SIDE + i], 0, i + "," + j);
    }

    @Test void refusesAnotherSizeWithoutMakingRoomForIt() throws IOException {
        assertThrows(IOException.class, () -> Zstd.decompress(frame("terrain-1"), SIDE * SIDE * 4 - 4));
        assertThrows(IOException.class, () -> Zstd.decompress(frame("terrain-9"), SIDE * SIDE * 4 + 4), "its size is not in its header");
        assertThrows(IOException.class, () -> Zstd.decompress(frame("terrain-9"), 100), "its size is not in its header");
        // A header that states 2^62 bytes, and a block of 128 KiB of one byte for an output of ten.
        byte[] vast = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(0xFD2FB528).put((byte) 0xE0).putLong(1L << 62).array();
        assertThrows(IOException.class, () -> Zstd.decompress(vast, 10));
        byte[] run = {0x28, (byte) 0xB5, 0x2F, (byte) 0xFD, 0, 0, 3, 0, 0x10, 5};
        assertThrows(IOException.class, () -> Zstd.decompress(run, 10));
    }

    @Test void aFrameEndsWhereItsBytesDoAndItsChecksumHolds() throws IOException {
        int sums = 0;
        for (String name : new String[] {"terrain-1", "terrain-9", "terrain-19", "skewed", "words", "zeros", "empty"}) {
            byte[] whole = frame(name);
            int size = name.startsWith("terrain") ? SIDE * SIDE * 4 : name.equals("skewed") ? 5000 : name.equals("words") ? 140_000 : name.equals("zeros") ? 300_000 : 0;
            assertThrows(IOException.class, () -> Zstd.decompress(Arrays.copyOf(whole, whole.length + 1), size), name);
            byte[] unused = whole.clone();
            unused[4] |= 0x10;
            assertThrows(IOException.class, () -> Zstd.decompress(unused, size), name);
            if ((whole[4] & 4) == 0) continue;
            sums++;
            byte[] other = whole.clone();
            other[other.length - 1] ^= 1;
            assertThrows(IOException.class, () -> Zstd.decompress(other, size), name);
        }
        assertTrue(sums > 0, "a fixture has a checksum");
    }

    @Test void damageIsAnIoExceptionAndNothingElse() throws IOException {
        Random random = new Random(20261229);
        for (String name : new String[] {"terrain-1", "terrain-9", "terrain-19", "skewed", "words", "zeros", "empty"}) {
            byte[] whole = frame(name);
            int size = name.startsWith("terrain") ? SIDE * SIDE * 4 : name.equals("skewed") ? 5000 : name.equals("words") ? 140_000 : name.equals("zeros") ? 300_000 : 0;
            for (int cut = 0; cut < whole.length; cut += 1 + whole.length / 300) {
                byte[] part = Arrays.copyOf(whole, cut);
                assertThrows(IOException.class, () -> Zstd.decompress(part, size), name + " cut to " + cut);
            }
            for (int round = 0; round < 500; round++) {
                byte[] broken = whole.clone();
                for (int flips = random.nextInt(4); flips >= 0; flips--) broken[random.nextInt(broken.length)] ^= (byte) (1 << random.nextInt(8));
                try { assertEquals(size, Zstd.decompress(broken, size).length); }
                catch (IOException expected) { /* most damage is noticed; the rest reads as other bytes, never as more of them */ }
            }
            byte[] noise = new byte[400];
            for (int round = 0; round < 300; round++) {
                random.nextBytes(noise);
                System.arraycopy(whole, 0, noise, 0, Math.min(9, whole.length));
                try { Zstd.decompress(noise, size); } catch (IOException expected) { }
            }
        }
    }

    private static byte[] frame(String name) throws IOException {
        try (var in = ZstdTest.class.getResourceAsStream("/zstd/" + name + ".zst")) { return in.readAllBytes(); }
    }

    // The fixtures' contents, by the arithmetic of zstd-fixtures.py.

    private static float height(int i, int j) { return (i * i * 7 + i * j * 3 + j * j * 5) % 2000 / 8f; }

    private static byte[] terrain() {
        ByteBuffer out = ByteBuffer.allocate(SIDE * SIDE * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int j = 0; j < SIDE; j++) for (int i = 0, before = 0; i < SIDE; i++) {
            int bits = Float.floatToIntBits(height(i, j));
            out.putInt(bits - before);
            before = bits;
        }
        return out.array();
    }

    private static byte[] skewed() {
        byte[] out = new byte[5000];
        int state = 1;
        for (int i = 0; i < out.length; i++) {
            state = state * 1103515245 + 12345 & 0x7FFFFFFF;
            out[i] = (byte) Math.min((state >> 8 & 0xFF) * (state >> 16 & 0xFF) >> 10, 63);
        }
        return out;
    }

    private static byte[] words() {
        String[] names = {"glacier ", "fjord ", "lava ", "sand ", "waterfall ", "moss ", "a ", "heath\n"};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int state = 7; out.size() < 140_000; ) {
            state = state * 1103515245 + 12345 & 0x7FFFFFFF;
            out.writeBytes(names[state >> 16 & 7].getBytes(StandardCharsets.US_ASCII));
        }
        return Arrays.copyOf(out.toByteArray(), 140_000);
    }
}
