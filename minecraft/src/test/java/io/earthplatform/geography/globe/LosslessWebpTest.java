package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Pixels against the ones Google's libwebp reads from the same files, and refusal of all that is no whole lossless WebP. */
class LosslessWebpTest {
    static byte[] fixture(String name) throws IOException {
        try (InputStream in = LosslessWebpTest.class.getResourceAsStream("mapterhorn/" + name + ".webp")) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }

    /** SHA-256 of the pixels as big-endian ARGB, made with libwebp 1.6.0 (through Pillow). */
    @ParameterizedTest
    @CsvSource({
        "14-8837-5486, 512, 512, 736802aeeda959a392ed4d34558f0f02d3456ecf44e4b2dec53dab482d02ed52",
        "14-9549-4461, 512, 512, 0a7857f84a520931528615dfaf75b8329e603695cecc4f8fc327564f765ddf9c",
        "ground-300, 512, 512, 9dc61600fe4ee660566a6f76bed066bd728aaf7c928de5afaede6359a87a6646",
        "one, 1, 1, 08bf61d9e7e92d7454038c01e1d192264636968758cc356888692f257b9b9cd3",
        "two-colours, 41, 33, 1fb6fba451e6bc8a980ffb6749f12c98ec394698feb03b8007a00d367985403d",
        "sixteen-colours, 50, 29, 3b778e1e9f6e15be607f9a0fa3edd96f436f306539645562f632a29e59765d4b",
        "many-colours, 61, 60, faae7eff0e44ed716a0daafb6806db59ec65e0502d893d5b90c763feae912dbb",
        "alpha-noise, 37, 23, 38be74afe29b01e1667e94a358884078ec5a39583e7787b2ed41fdc7e587f6b4",
        "mixed, 128, 96, 19d4104817ad1bcc239b369972c210e0e63aeb724b25ba4c5559b33827647d5f",
        "slope-fast, 130, 77, a927497134257fd14b3f45ecc8b3cd8b2e7f5e884e284384e3b4376fd87367b0",
        "slope-best, 130, 77, a927497134257fd14b3f45ecc8b3cd8b2e7f5e884e284384e3b4376fd87367b0",
    })
    void readsThePixelsLibwebpReads(String name, int width, int height, String sha256) throws Exception {
        int[] pixels = LosslessWebp.decode(fixture(name), width, height);
        assertEquals(width * height, pixels.length);
        ByteBuffer bytes = ByteBuffer.allocate(pixels.length * 4);
        bytes.asIntBuffer().put(pixels);
        assertEquals(sha256, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array())));
    }

    @Test
    void refusesWhatIsNoLosslessWebpOfTheRightSize() throws Exception {
        assertThrows(IOException.class, () -> LosslessWebp.decode(fixture("lossy"), 32, 32), "lossy");
        assertThrows(IOException.class, () -> LosslessWebp.decode(new byte[0], 512, 512), "empty");
        assertThrows(IOException.class, () -> LosslessWebp.decode("<html>Service unavailable, try again later</html>".getBytes(), 512, 512), "a web page");
        byte[] tile = fixture("14-9549-4461");
        assertThrows(IOException.class, () -> LosslessWebp.decode(tile, 256, 256), "another size than asked for");
        // The largest size the format can state, 16384 by 16384: refused before a gigabyte is set aside for it.
        byte[] huge = tile.clone();
        assertEquals(0x2F, huge[20]);
        huge[21] = huge[22] = huge[23] = (byte) 0xFF;
        huge[24] |= 0x0F;
        assertThrows(IOException.class, () -> LosslessWebp.decode(huge, 512, 512), "a huge image");
    }

    @Test
    void refusesFilesCutShort() throws Exception {
        for (String name : new String[] {"mixed", "alpha-noise", "two-colours"}) {
            byte[] whole = fixture(name);
            int[] size = switch (name) { case "mixed" -> new int[] {128, 96}; case "alpha-noise" -> new int[] {37, 23}; default -> new int[] {41, 33}; };
            for (int length = 0; length < whole.length - 1; length += 1 + whole.length / 150) {
                byte[] cut = Arrays.copyOf(whole, length);
                assertThrows(IOException.class, () -> LosslessWebp.decode(cut, size[0], size[1]), name + " at " + cut.length);
                if (length < 30) continue;
                // Cut within, its lengths made to match: only the pixels tell.
                ByteBuffer.wrap(cut).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(4, length - 8).putInt(16, length - 20);
                assertThrows(IOException.class, () -> LosslessWebp.decode(cut, size[0], size[1]), name + " relabelled at " + cut.length);
            }
        }
    }

    @Test
    void damagedFilesEndInPixelsOrAnIOException() throws Exception {
        String[] names = {"mixed", "alpha-noise", "two-colours", "sixteen-colours", "many-colours", "slope-best", "14-9549-4461"};
        int[][] sizes = {{128, 96}, {37, 23}, {41, 33}, {50, 29}, {61, 60}, {130, 77}, {512, 512}};
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            Random random = new Random(9649);
            int refused = 0;
            for (int round = 0; round < 1500; round++) {
                int at = round % names.length;
                byte[] bytes = fixture(names[at]);
                for (int flips = 1 + random.nextInt(4); flips > 0; flips--) {
                    // Mostly near the start, where the transforms and codes are.
                    int span = random.nextBoolean() ? Math.min(80, bytes.length - 20) : bytes.length - 20;
                    bytes[20 + random.nextInt(span)] ^= (byte) (1 << random.nextInt(8));
                }
                try {
                    assertEquals(sizes[at][0] * sizes[at][1], LosslessWebp.decode(bytes, sizes[at][0], sizes[at][1]).length);
                } catch (IOException expected) { refused++; }
            }
            assertTrue(refused > 300, "damage noticed " + refused + " times");
        });
    }
}
