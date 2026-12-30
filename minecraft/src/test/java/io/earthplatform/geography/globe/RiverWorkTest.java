package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RiverWorkTest {
    @Test
    void repeatedEmptyTilesHaveIndependentHeadersAndExactlyTheOrdinaryEncoding() {
        int length = 65537;
        var template = new ProcessedCache.ZeroTemplate(ProcessedCache.MAGIC_RIVER, 1, length);
        for (int mode : new int[]{1, 2}) for (int x : new int[]{-17, 0, 5624}) {
            long key = 0x123456789abcdef0L + x;
            byte[] actual = template.entry(key, mode, x, 107);
            assertArrayEquals(ProcessedCache.encode(ProcessedCache.MAGIC_RIVER, 1,
                    key, mode, x, 107, new byte[length], length), actual);
            Arrays.fill(actual, (byte) 42);
        }
    }

    @Test
    void sparseAndDenseClosureMatchIndependentCentreScan() {
        Random random = new Random(132);
        int[][] directions = {{1,0},{0,1},{1,1},{1,-1},{2,1},{1,2},{2,-1},{1,-2}};
        for (int span : new int[]{1, 3, 6, 25, 71})
            for (double density : new double[]{0, 0.01, 0.20, 0.25, 0.32, 0.88, 1}) {
                float[] v = new float[span * span];
                for (int k = 0; k < v.length; k++)
                    if (random.nextDouble() < density) v[k] = random.nextBoolean() ? random.nextFloat() : 1;
                float[] original = v.clone(), expected = v.clone();
                for (int k = 0; k < v.length; k++) {
                    int x = k % span, y = k / span;
                    for (int[] d : directions) {
                        int steps = (int) Math.round(RiverMap.CLOSE / Math.hypot(d[0], d[1]));
                        float a = 0, b = 0;
                        for (int i = 1; i <= steps; i++) {
                            a = Math.max(a, Morphology.at(v, span, x + i * d[0], y + i * d[1]));
                            b = Math.max(b, Morphology.at(v, span, x - i * d[0], y - i * d[1]));
                        }
                        expected[k] = Math.max(expected[k], Math.min(a, b) * 0.8f);
                    }
                }
                assertArrayEquals(expected, RiverMap.close(v, span));
                assertArrayEquals(original, v);
            }
    }

    @Test
    void sparseBilinearReadsMatchFullGridAcrossDatelineAndLeaveHolesAlone() {
        AtomicInteger calls = new AtomicInteger();
        Drainage drainage = new Drainage((zoom, x, y) -> {
            calls.incrementAndGet();
            float[] pixels = new float[65536];
            for (int k = 0; k < pixels.length; k++) pixels[k] = x * 2 - y + k * 0.125f;
            return pixels;
        }, null, 8);
        double[] lat = {89, 52, 0, -52, -89}, lon = {-180, -179.99, 0, 22.12, 180};
        float[] full = new float[25], sparse = new float[25];
        drainage.metres(lat, lon, full);
        int all = calls.getAndSet(0);
        Arrays.fill(sparse, Float.NaN);
        BitSet wanted = new BitSet();
        drainage.metres(lat, lon, sparse, wanted);
        assertEquals(0, calls.get());
        for (int k : new int[]{0, 3, 4, 11, 12, 18, 24}) wanted.set(k);
        drainage.metres(lat, lon, sparse, wanted);
        assertTrue(calls.get() < all);
        for (int k = 0; k < full.length; k++) assertEquals(wanted.get(k) ? full[k] : Float.NaN, sparse[k]);
    }

    /** Longitudes and latitudes over three by two zoom-13 tiles, and the drainage reading them from {@code tiles}. */
    private static float[] sixTiles(GlobalElevation.Tiles tiles, BitSet wanted) {
        double degrees = 360.0 / (1 << Drainage.FINE_ZOOM);
        double[] lat = new double[40], lon = new double[60];
        for (int i = 0; i < lon.length; i++) lon[i] = (4000.1 + 2.8 * i / lon.length) * degrees - 180;
        for (int j = 0; j < lat.length; j++) lat[j] = Drainage.latitude((2700.1 + 1.8 * j / lat.length) * 256, Drainage.FINE_ZOOM);
        float[] out = new float[lat.length * lon.length];
        new Drainage(tiles, null, 8).metres(lat, lon, out, wanted);
        return out;
    }

    private static float[] slopes(int x, int y) {
        float[] pixels = new float[65536];
        for (int k = 0; k < pixels.length; k++) pixels[k] = x * 3 - y + (k & 255) * 0.25f + (k >> 8) * 0.5f;
        return pixels;
    }

    @Test
    void aGridsTilesAreReadTogetherAndEachOnce() throws Exception {
        var asked = new java.util.concurrent.ConcurrentHashMap<Long, AtomicInteger>();
        // Every read waits for all six: one after another, none would ever come back.
        var together = new java.util.concurrent.CountDownLatch(6);
        float[] out = sixTiles((zoom, x, y) -> {
            assertEquals(Drainage.FINE_ZOOM, zoom);
            asked.computeIfAbsent((long) x << 32 | y, k -> new AtomicInteger()).incrementAndGet();
            together.countDown();
            try { assertTrue(together.await(10, java.util.concurrent.TimeUnit.SECONDS), "the tiles are read one after another"); }
            catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            return slopes(x, y);
        }, null);
        assertEquals(6, asked.size());
        asked.forEach((tile, times) -> assertEquals(1, times.get(), "tile " + tile));
        // Late tiles, in whatever order, change nothing.
        for (int seed = 0; seed < 3; seed++) {
            Random random = new Random(seed);
            assertArrayEquals(out, sixTiles((zoom, x, y) -> {
                int late;
                synchronized (random) { late = random.nextInt(40); }
                try { Thread.sleep(late); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
                return slopes(x, y);
            }, null));
        }
    }

    @Test
    void onlyTilesUnderWantedPixelsAreRead() {
        var asked = java.util.concurrent.ConcurrentHashMap.<Integer>newKeySet();
        BitSet wanted = new BitSet();
        wanted.set(5 * 60 + 3, 5 * 60 + 10);
        sixTiles((zoom, x, y) -> { asked.add(x * 8192 + y); return slopes(x, y); }, wanted);
        assertEquals(java.util.Set.of(4000 * 8192 + 2700), asked);
    }

    @Test
    void anInterruptedThreadStartsNoReadsAndAnErrorStaysOne() {
        AtomicInteger reads = new AtomicInteger();
        Thread.currentThread().interrupt();
        try {
            assertThrows(RuntimeException.class, () -> sixTiles((zoom, x, y) -> { reads.incrementAndGet(); return slopes(x, y); }, null));
            assertTrue(Thread.currentThread().isInterrupted(), "the interruption is still to be seen");
        } finally { Thread.interrupted(); }
        assertEquals(0, reads.get());
        var broken = new StackOverflowError("too deep");
        org.junit.jupiter.api.Assertions.assertSame(broken, assertThrows(StackOverflowError.class, () -> sixTiles((zoom, x, y) -> { throw broken; }, null)));
    }

    @Test
    void aTileThatCannotBeReadFailsTheGridAndTheNextTryIsWhole() {
        float[] whole = sixTiles((zoom, x, y) -> slopes(x, y), null);
        AtomicInteger broken = new AtomicInteger(1);
        GlobalElevation.Tiles once = (zoom, x, y) -> {
            if (x == 4001 && broken.getAndDecrement() > 0) throw new io.earthplatform.geography.MissingTerrainException("no answer");
            return slopes(x, y);
        };
        assertEquals("no answer", assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> sixTiles(once, null)).getMessage());
        assertArrayEquals(whole, sixTiles(once, null));
    }

    @Test
    void cachedSearchAgreesWithAClippedFloodAtBordersAndJunctions() {
        int span = 151;
        Random random = new Random(407);
        for (double density : new double[]{0.15, 0.4, 0.8}) {
            boolean[] line = new boolean[span * span];
            for (int k = 0; k < line.length; k++) line[k] = random.nextDouble() < density;
            var connections = new RiverMap.Connections(new byte[line.length]);
            int[] grid = new int[81 * 81], queue = new int[121 * 121], stamp = {0};
            for (int i = 0; i < 50; i++) {
                int a = random.nextInt(line.length);
                if (!line[a]) continue;
                int x = a % span, y = a / span;
                for (int j = 0; j < 12; j++) {
                    int bx = Math.clamp(x + random.nextInt(81) - 40, 0, span - 1);
                    int by = Math.clamp(y + random.nextInt(81) - 40, 0, span - 1);
                    int mx = (x + bx) / 2, my = (y + by) / 2;
                    BitSet seen = new BitSet(line.length);
                    int[] stack = new int[line.length];
                    int count = 1;
                    stack[0] = a;
                    seen.set(a);
                    while (count > 0) {
                        int k = stack[--count];
                        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) {
                            int u = k % span + dx, v = k / span + dy;
                            if (Math.abs(u - mx) > 40 || Math.abs(v - my) > 40
                                    || !Morphology.at(line, span, u, v)) continue;
                            int next = v * span + u;
                            if (!seen.get(next)) {
                                seen.set(next);
                                stack[count++] = next;
                            }
                        }
                    }
                    assertEquals(seen.get(by * span + bx),
                            connections.connected(line, span, x, y, bx, by, grid, queue, stamp));
                }
            }
        }
    }

    @Test
    void aDetourOutsideTheMidpointBoxDoesNotJoinNearbyChannels() {
        int span = 151;
        for (int depth : new int[]{39, 40, 41, 55, 61}) {
            boolean[] line = new boolean[span * span];
            for (int y = 70; y <= 70 + depth; y++) line[y * span + 50] = line[y * span + 80] = true;
            Arrays.fill(line, (70 + depth) * span + 50, (70 + depth) * span + 81, true);
            var connections = new RiverMap.Connections(new byte[line.length]);
            int[] grid = new int[81 * 81], queue = new int[121 * 121], stamp = {0};
            for (int x : new int[]{50, 80, 50}) {
                assertTrue(connections.connected(line, span, x, 70, x, 88, grid, queue, stamp));
                assertFalse(connections.connected(line, span, x, 70, 65, 70, grid, queue, stamp));
                assertEquals(depth <= 40, connections.connected(line, span, x, 70, 130 - x, 70, grid, queue, stamp));
            }
        }
    }
}
