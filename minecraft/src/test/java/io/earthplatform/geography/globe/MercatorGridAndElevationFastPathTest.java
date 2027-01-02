package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MercatorGridAndElevationFastPathTest {

    @Test void warmRowsRetainExactHeightGradientAndWaterAtTileSeamsAndAfterEviction() {
        var grid = new MercatorGrid(1.0);
        float[] mixed = new float[65536], deep = new float[65536], land = new float[65536];
        for (int k = 0; k < mixed.length; k++) {
            land[k] = (k % 397) * 0.125f + 1;
            mixed[k] = k % 3 == 0 ? land[k] : 0;
            deep[k] = -land[k];
        }
        GlobalElevation.Tiles tiles = (zoom, x, y) -> zoom == 10 ? deep : (x + y) % 2 == 0 ? land : mixed;
        var warm = new GlobalElevation(grid, tiles, 14);
        double[] a = new double[3], b = new double[3];
        for (int z : new int[]{-13, -12, 1, 9, 50, 1024, 9, 1}) {
            for (int x = -16; x < 16; x++) {
                double px = x + 0.5, pz = z + 0.5;
                double h = warm.sample(px, pz, a);
                var cold = new GlobalElevation(grid, tiles, 14);
                assertEquals(cold.sample(px, pz, b), h);
                assertArrayEquals(b, a);
                assertEquals(cold.metres(px, pz), h, 1e-10);
            }
        }
    }

    @Test void aMissingDepthTileCannotPublishPartialInterpolation() {
        var grid = new MercatorGrid(1.0);
        float[] mixed = new float[65536], deep = new float[65536];
        for (int k = 0; k < mixed.length; k++) {
            mixed[k] = (k & 1) == 0 ? 3 : 0;
            deep[k] = -10;
        }
        AtomicInteger attempts = new AtomicInteger();
        GlobalElevation dem = new GlobalElevation(grid, (zoom, x, z) -> {
            if (zoom != 10) return mixed;
            if (attempts.getAndIncrement() == 0) throw new IllegalStateException("depth not ready");
            return deep;
        }, 14);
        double[] sample = new double[3];
        assertThrows(IllegalStateException.class, () -> dem.sample(64, 64, sample));
        assertEquals(dem.metres(64.0, 64.0), dem.sample(64, 64, sample), 1e-10);
        assertTrue(sample[2] > 0 && sample[2] < 1);
    }

    @Test void mercatorRowCacheTaylorMatchesExactAcrossLatitudesAndScales() {
        for (double mpb : new double[]{1.0, 4.0, 25.0}) {
            MercatorGrid grid = new MercatorGrid(mpb);
            for (double baseLat : new double[]{-79.5, -45.0, 0.0, 27.5, 65.0, 79.5, 83.5}) {
                double z0 = grid.blockZ(new io.earthplatform.geography.GeoPoint(baseLat, 0.0));
                // Seed RowCache at z0.
                double lat0 = grid.latitude(z0);
                double scale0 = grid.scaleFactor(z0);
                assertEquals(baseLat, lat0, 1e-11);
                assertEquals(Math.cosh(z0 * mpb / MercatorGrid.RADIUS), scale0, 1e-12);

                // Query warped offsets within and beyond 2,000 projected metres.
                for (double deltaMetres : new double[]{-1999.0, -500.0, -37.5, 12.25, 450.0, 1999.0, 2500.0}) {
                    double z = z0 + deltaMetres / mpb;
                    if (!grid.inBounds(z)) continue;
                    double expectedLat = Math.toDegrees(2 * Math.atan(Math.exp(-z * mpb / MercatorGrid.RADIUS)) - Math.PI / 2);
                    double actualLat = grid.latitude(z);
                    assertEquals(expectedLat, actualLat, 5e-10,
                            "lat mismatch at baseLat=" + baseLat + " mpb=" + mpb + " dm=" + deltaMetres);

                    double expectedScale = Math.cosh(z * mpb / MercatorGrid.RADIUS);
                    double actualScale = grid.scaleFactor(z);
                    assertEquals(expectedScale, actualScale, Math.max(1e-9, expectedScale * 1e-9),
                            "scale mismatch at baseLat=" + baseLat + " mpb=" + mpb + " dm=" + deltaMetres);
                }
            }
        }
    }

    /** What a place reads as its latitude and scale must not depend on what the thread asked before it. */
    @Test void mercatorRowCacheAnswersTheSameWhateverWasAskedBefore() throws Exception {
        for (double mpb : new double[]{1.0, 25.0}) {
            MercatorGrid grid = new MercatorGrid(mpb);
            // Nearly the same grid, so its rows and polar latitudes land in the same cache slots.
            MercatorGrid other = new MercatorGrid(mpb * 0.999);
            double edge = grid.worldWidthBlocks() / 2;
            var rows = new java.util.ArrayList<Double>();
            for (double lat : new double[]{-79.999, -46.9175, 0.0, 46.9175, 65.0, 79.999, 80.001, 84.9})
                rows.add(grid.blockZ(new io.earthplatform.geography.GeoPoint(lat, 0.0)));
            // Either side of the border between two fixed rows, on one, and at the edges of the world.
            for (double metres : new double[]{511.999, 512.0, 512.001, 1024.0, -1536.0, 6_000_000.5}) rows.add(metres / mpb);
            rows.add(edge);
            rows.add(-edge);
            rows.add(0.0);
            rows.add(-0.0);
            for (double z : rows) {
                double[] alone = onNewThread(() -> ask(grid, z));
                for (double metres : new double[]{-1900.0, -700.0, -512.0, -3.5, 0.25, 40.0, 512.0, 600.0, 1900.0, 4096.0}) {
                    String at = " at z " + z + " mpb " + mpb;
                    assertSameBits(alone, onNewThread(() -> {
                        ask(grid, z + metres / mpb);
                        return ask(grid, z);
                    }), at + " after a row " + metres + " m away");
                    // Apart from the row above: another scale between would push that row out and hide it.
                    assertSameBits(alone, onNewThread(() -> {
                        ask(other, z);
                        // Zero's other sign compares equal to it, so the two share a cache entry.
                        if (z == 0) ask(grid, -z);
                        return ask(grid, z);
                    }), at + " after another scale");
                }
            }
        }
    }

    private static void assertSameBits(double[] alone, double[] after, String where) {
        for (int i = 0; i < alone.length; i++)
            assertEquals(Double.doubleToLongBits(alone[i]), Double.doubleToLongBits(after[i]), "answer " + i + where);
    }

    /** Latitude, scale, and both again through {@code geographic} and the ground size of a block. */
    private static double[] ask(MercatorGrid grid, double z) {
        var point = grid.tryGeographic(0.5, z);
        return new double[]{grid.latitude(z), grid.scaleFactor(z), point == null ? Double.NaN : point.latitude(),
                grid.groundMetresPerBlock(0.5, z)};
    }

    private static double[] onNewThread(java.util.concurrent.Callable<double[]> ask) throws Exception {
        var task = new java.util.concurrent.FutureTask<>(ask);
        new Thread(task).start();
        return task.get();
    }

    @Test void globalElevationAllZeroOceanFastPathEvaluatesBathymetryOnce() {
        AtomicInteger bathyTileReads = new AtomicInteger();
        float[] zeroTile = new float[256 * 256];
        float[] bathyTile = new float[256 * 256];
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                bathyTile[y * 256 + x] = -1200.0f - (x + y) * 0.5f;
            }
        }
        GlobalElevation.Tiles source = (z, tx, ty) -> {
            if (z == GlobalElevation.BATHYMETRY_ZOOM) {
                bathyTileReads.incrementAndGet();
                return bathyTile;
            }
            return zeroTile;
        };
        MercatorGrid grid = new MercatorGrid(1.0);
        GlobalElevation dem = new GlobalElevation(grid, source, 14);
        double[] out = new double[3];
        double metres = dem.sample(5000.5, 5000.5, out);
        assertTrue(metres < -1000.0, "expected ocean bathymetry depth: " + metres);
        assertEquals(1.0, out[2], 1e-12, "open ocean sea share must be 1.0");
        assertTrue(bathyTileReads.get() <= 4, "fast path should fetch bathymetry once (at most 1 kernel), got " + bathyTileReads.get());

        // Second sample in same ocean cell hits the 8-slot MRU ring with zero additional tile fetches.
        int before = bathyTileReads.get();
        double metres2 = dem.sample(5008.5, 5008.5, out);
        assertTrue(metres2 < -1000.0);
        assertEquals(1.0, out[2], 1e-12);
        assertEquals(before, bathyTileReads.get(), "MRU ring must serve repeated bathymetry reads without reloading tiles");
    }

    @Test void groundPaletteMatchUsesSquaredDistancesIdentically() {
        GroundPalette.Reading reading = new GroundPalette.Reading(55.0, 12.0, 24.0, 0.02);
        GroundPalette.Ground best = GroundPalette.match(reading, GroundPalette.DESERT_ROCK, 0.0);
        assertNotNull(best);
        double bestDist = GroundPalette.distance(reading, best);
        for (GroundPalette.Ground candidate : GroundPalette.DESERT_ROCK) {
            assertTrue(bestDist <= GroundPalette.distance(reading, candidate) + 1e-12);
        }
    }

    @Test void rotatingCachePreservesHotEntriesAcrossGenerationFlipAndCoalescesSingleFlight() throws Exception {
        RotatingCache<Integer, String> cache = new RotatingCache<>(32);
        for (int i = 0; i < 16; i++) cache.put(i, "v" + i);
        // Trigger generation rotation by exceeding half-cap (16).
        for (int i = 16; i < 20; i++) cache.put(i, "v" + i);
        // Earlier entries survive in previous generation and promote on access.
        assertEquals("v0", cache.get(0));
        assertEquals("v19", cache.get(19));

        ConcurrentHashMap<Integer, CompletableFuture<Integer>> inflight = new ConcurrentHashMap<>();
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Integer> a = CompletableFuture.supplyAsync(() -> RotatingCache.singleFlight(inflight, 7, () -> {
            runs.incrementAndGet();
            entered.countDown();
            try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return 42;
        }));
        entered.await();
        AtomicInteger bResult = new AtomicInteger(-1);
        CountDownLatch bStarted = new CountDownLatch(1);
        Thread bThread = new Thread(() -> {
            bStarted.countDown();
            bResult.set(RotatingCache.singleFlight(inflight, 7, () -> {
                runs.incrementAndGet();
                return 99;
            }));
        }, "single-flight-waiter");
        bThread.start();
        bStarted.await();
        // Wait until the waiter thread is parked inside future.join() before releasing the leader.
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (bThread.getState() != Thread.State.WAITING && bThread.getState() != Thread.State.TIMED_WAITING
                && System.nanoTime() < deadline) {
            Thread.yield();
        }
        release.countDown();
        assertEquals(42, a.join());
        bThread.join(5_000);
        assertEquals(42, bResult.get());
        assertEquals(1, runs.get());
    }

    /** Interrupted or not, the server thread asks every few milliseconds whether it may wait on, and gets the value or lets go. */
    @Test void anInterruptedServerThreadGoesOnAskingWhileItWaits() throws Exception {
        for (boolean letsGo : new boolean[] {false, true}) {
            var inflight = new ConcurrentHashMap<Integer, CompletableFuture<Integer>>();
            var held = new CompletableFuture<Integer>();
            inflight.put(7, held);
            var asks = new AtomicInteger();
            var go = new java.util.concurrent.atomic.AtomicBoolean();
            var flagged = new java.util.concurrent.atomic.AtomicBoolean();
            var got = new CompletableFuture<Object>();
            Thread server = new Thread(() -> {
                Object end;
                try {
                    end = RotatingCache.singleFlight(inflight, 7, () -> 99, () -> {
                        asks.incrementAndGet();
                        if (go.get()) throw new IllegalStateException("let go");
                    });
                } catch (RuntimeException left) { end = left.getMessage(); }
                flagged.set(Thread.currentThread().isInterrupted());
                got.complete(end);
            }, "Server thread");
            server.setDaemon(true);
            server.start();
            try {
                untilAsked(asks, 3);
                server.interrupt();
                long since = System.nanoTime();
                int before = asks.get();
                untilAsked(asks, before + 10);
                long waits = (System.nanoTime() - since) / 5_000_000 + 2;
                assertTrue(asks.get() - before <= waits, "it sleeps between two askings: " + (asks.get() - before) + " in " + waits);
                assertFalse(got.isDone());
                if (letsGo) go.set(true); else held.complete(42);
                assertEquals(letsGo ? "let go" : (Object) 42, got.get(20, java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(flagged.get(), "whoever interrupted it is heard afterwards");
            } finally { held.complete(42); }
        }
    }

    private static void untilAsked(AtomicInteger asks, int times) throws InterruptedException {
        for (int k = 0; k < 4000 && asks.get() < times; k++) Thread.sleep(5);
        assertTrue(asks.get() >= times, "asked " + asks.get() + " times, not " + times);
    }
}
