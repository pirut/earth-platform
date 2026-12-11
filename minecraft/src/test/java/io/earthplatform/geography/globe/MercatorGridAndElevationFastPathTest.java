package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MercatorGridAndElevationFastPathTest {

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
}
