package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RiverWindowTest {
    @TempDir Path root;

    private SurfaceWaterSource source() throws Exception {
        return new SurfaceWaterSource(SurfaceWaterSource.JRC_GSW, root, false, 32, 1, Duration.ofSeconds(5));
    }

    // A 40,000-pixel TIFF ends in a 64-pixel strip, then the block grid resets.
    private void square(int row, int col, boolean dry) throws Exception {
        String name = SurfaceWaterSource.name(row, col);
        try (var out = new DataOutputStream(new DeflaterOutputStream(Files.newOutputStream(root.resolve(name + ".index"))))) {
            out.writeInt(40000);
            out.writeInt(40000);
            out.writeInt(1);
            out.writeInt(157 * 157);
            out.write(new byte[157 * 157 * 12]);
        }
        Path dir = Files.createDirectories(root.resolve(name.replace(".tif", "")));
        for (int y : new int[]{0, 1, 155, 156}) for (int x : new int[]{0, 1, 155, 156}) {
            byte[] data = new byte[256 * 256];
            if (dry) Arrays.fill(data, (byte) 255);
            else new Random(1000000L * row + col * 30000L + y * 157 + x).nextBytes(data);
            Files.write(dir.resolve((y * 157 + x) + ".lzw"), data);
        }
    }

    @Test
    void matchesScalarReadsAcrossFilesDateLineAndDataLimits() throws Exception {
        for (int row : new int[]{0, 1, 13}) for (int col : new int[]{0, 1, 35}) square(row, col, false);
        try (var source = source()) {
            for (int x : new int[]{-180, 39820, SurfaceWaterSource.ACROSS - 180})
                for (int y : new int[]{-180, 39820, SurfaceWaterSource.DOWN - 180}) {
                    int span = RiverMap.V2_SPAN;
                    int[] expected = new int[span * span];
                    for (int j = 0; j < span; j++) for (int i = 0; i < span; i++) {
                        int v = source.occurrence(x + i, y + j);
                        expected[j * span + i] = v <= RiverMap.NONE ? 0 : v;
                    }
                    assertArrayEquals(expected, source.riverWindow(x, y, span, RiverMap.NONE));
                }
        }
    }

    @Test
    void retainsWeakReadingsAndDistinguishesMissingDataFromDryGround() throws Exception {
        square(0, 0, true);
        Path dir = root.resolve(SurfaceWaterSource.name(0, 0).replace(".tif", ""));
        byte[] data = new byte[65536];
        data[0] = 1;
        data[1] = (byte) RiverMap.NONE;
        data[2] = (byte) (RiverMap.NONE + 1);
        Files.write(dir.resolve("0.lzw"), data);
        try (var source = source()) {
            assertEquals(1, source.occurrence(0, 0));
            assertEquals(RiverMap.NONE, source.occurrence(1, 0));
            assertNull(source.riverWindow(0, 0, 2, RiverMap.NONE));
            assertEquals(4, source.riverWindow(0, 0, 3, RiverMap.NONE)[2]);
            assertNull(source.riverWindow(256, 0, 256, RiverMap.NONE));
            assertThrows(MissingTerrainException.class, () -> source.riverWindow(40000, 0, 8, RiverMap.NONE));
        }
    }

    @Test
    void dryTerrainNeedsNoFineDemAndSavedRiversPrefetchWithoutSources() throws Exception {
        square(0, 0, true);
        AtomicInteger coarse = new AtomicInteger();
        Drainage flat = new Drainage((zoom, x, y) -> {
            assertEquals(Drainage.ZOOM, zoom, "unneeded fine elevation");
            coarse.incrementAndGet();
            return new float[65536];
        }, (lat, lon) -> 0, 16);
        double lat = 78.3, lon = -177.2;
        Path cache = root.resolve("rivers");
        try (var source = source()) {
            RiverMap map = new RiverMap(source, flat, 8, true, cache, "flat");
            map.prefetch(lat, lon, lat, lon);
            assertEquals(0, map.strength(lat, lon));
            assertFalse(map.drained(lat, lon));
            assertTrue(coarse.get() > 0);
        }
        Files.delete(root.resolve(SurfaceWaterSource.name(0, 0) + ".index"));
        Drainage offline = new Drainage((zoom, x, y) -> { throw new AssertionError("unneeded drainage"); }, null, 16);
        try (var source = source()) {
            RiverMap map = new RiverMap(source, offline, 8, true, cache, "flat");
            map.prefetch(lat, lon, lat, lon);
            assertEquals(0, map.strength(lat, lon));
            assertFalse(map.drained(lat, lon));
        }
    }

    @Test
    void drainageAloneKeepsTheSameStreamsWithoutChangingBacking() {
        int span = 128;
        float[] streams = new float[span * span];
        for (int y = 0; y < span; y++) if (y < 60 || y > 65) streams[y * span + 55] = 0.75f;
        float[] original = streams.clone();
        for (boolean global : new boolean[]{false, true}) {
            float[] expected = RiverMap.trace(new int[streams.length], streams, span, -50, 20, global);
            assertTrue(expected[44 * span + 55] > 0);
            assertArrayEquals(expected, RiverMap.trace(null, streams, span, -50, 20, global));
            assertArrayEquals(original, streams);
        }
    }

    @Test
    void discRunsMatchExplicitDiscsIncludingBorderAndSolidWindows() {
        Random random = new Random(515);
        for (int span : new int[]{1, 5, 17, 64}) for (int radius = 0; radius <= 5; radius++)
            for (double density : new double[]{0, 0.1, 0.7, 0.98, 1}) {
                boolean[] mask = new boolean[span * span], expected = new boolean[mask.length];
                for (int i = 0; i < mask.length; i++) mask[i] = random.nextDouble() < density;
                for (int y = 0; y < span; y++) for (int x = 0; x < span; x++) {
                    boolean fits = true;
                    for (int j = -radius; j <= radius; j++) for (int i = -radius; i <= radius; i++)
                        if (i*i + j*j <= radius*radius + radius) fits &= Morphology.at(mask, span, x+i, y+j);
                    if (fits) for (int j = -radius; j <= radius; j++) for (int i = -radius; i <= radius; i++)
                        if (i*i + j*j <= radius*radius + radius) expected[(y+j)*span + x+i] = true;
                }
                assertArrayEquals(expected, Morphology.open(mask, span, radius));
            }
    }
}
