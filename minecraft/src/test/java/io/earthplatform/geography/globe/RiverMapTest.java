package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;

class RiverMapTest {
    private static final int SPAN = 256;

    @Test
    void namesTilesByTheirNorthWestCorner() {
        assertEquals("occurrence_60W_0Nv1_4_2021.tif", SurfaceWaterSource.name(8, 12));
        assertEquals("occurrence_180W_80Nv1_4_2021.tif", SurfaceWaterSource.name(0, 0));
        assertEquals("occurrence_170E_50Sv1_4_2021.tif", SurfaceWaterSource.name(13, 35));
    }

    @Test
    void decodesLzwLiterals() throws Exception {
        byte[] data = new byte[120];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 37);
        Bits bits = new Bits();
        bits.put(256, 9);
        for (byte b : data) bits.put(b & 0xFF, 9);
        bits.put(257, 9);
        assertArrayEquals(data, SurfaceWaterSource.lzw(bits.bytes(), data.length));
    }

    @Test
    void bridgesAGapInANarrowRiver() {
        int[] occurrence = new int[SPAN * SPAN];
        for (int x = 20; x < 236; x++) if (x < 100 || x >= 120) occurrence[128 * SPAN + x] = 80;
        float[] f = RiverMap.trace(occurrence, SPAN);
        assertTrue(f[128 * SPAN + 60] >= RiverMap.EDGE, "the river itself");
        float best = 0;
        for (int y = 118; y <= 138; y++) best = Math.max(best, f[y * SPAN + 110]);
        assertTrue(best >= RiverMap.EDGE, "the gap is bridged, got " + best);
        assertEquals(0, f[40 * SPAN + 110], "dry land stays dry");
    }

    @Test
    void leavesOutWideWater() {
        int[] occurrence = new int[SPAN * SPAN];
        for (int y = 100; y < 160; y++) for (int x = 100; x < 160; x++) occurrence[y * SPAN + x] = 100;
        float[] f = RiverMap.trace(occurrence, SPAN);
        assertEquals(0, f[130 * SPAN + 130], "a lake is left to the land cover");
    }

    @Test
    void streamRunsToTheShoreOfWideWater() {
        // A lake with a ragged rim: two nubs on its east shore that no disc fits in, and a stream running into it.
        int[] occurrence = new int[SPAN * SPAN];
        for (int y = 100; y < 160; y++) for (int x = 100; x < 160; x++) occurrence[y * SPAN + x] = 100;
        for (int y = 124; y < 126; y++) for (int x = 160; x < 162; x++) occurrence[y * SPAN + x] = 100;
        for (int y = 136; y < 138; y++) for (int x = 160; x < 162; x++) occurrence[y * SPAN + x] = 100;
        float[] streams = new float[SPAN * SPAN];
        for (int x = 158; x < 230; x++) streams[130 * SPAN + x] = 0.7f;
        float[] f = RiverMap.trace(occurrence, streams, SPAN, 0, 0, true);
        for (int x = 163; x < 230; x++)
            assertTrue(f[130 * SPAN + x] >= RiverMap.EDGE, "the stream runs unbroken to the lake's shore, broken at " + x);
        assertEquals(0, f[130 * SPAN + 130], "the lake is still left to the land cover");
        // Worlds pinned to the earlier tracing keep it: the rim holds the stream off.
        float[] legacy = RiverMap.trace(occurrence, streams, SPAN, 0, 0, false);
        assertEquals(0, legacy[130 * SPAN + 166], "legacy tracing is unchanged");
    }

    @Test
    void streamStillGivesWayBesideANarrowRiver() {
        // A river the surface water record shows, with a stream's course a few pixels beside it: the river is the course.
        int[] occurrence = new int[SPAN * SPAN];
        for (int x = 20; x < 236; x++) occurrence[128 * SPAN + x] = 80;
        float[] streams = new float[SPAN * SPAN];
        for (int x = 20; x < 236; x++) streams[133 * SPAN + x] = 0.7f;
        float[] f = RiverMap.trace(occurrence, streams, SPAN, 0, 0, true);
        assertTrue(f[128 * SPAN + 120] >= RiverMap.EDGE, "the river itself");
        assertEquals(0, f[133 * SPAN + 120], "no second channel beside it");
    }

    private static final class Bits {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int buffer, count;

        void put(int code, int width) {
            for (int i = width - 1; i >= 0; i--) {
                buffer = buffer << 1 | (code >> i & 1);
                if (++count == 8) { out.write(buffer); buffer = 0; count = 0; }
            }
        }

        byte[] bytes() {
            if (count > 0) out.write(buffer << (8 - count));
            return out.toByteArray();
        }
    }
}
