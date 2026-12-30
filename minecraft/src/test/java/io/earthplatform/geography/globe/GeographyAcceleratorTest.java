package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.GeoPoint;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies the geography acceleration invariants: versioned binary processed disk caches
 * ({@link ProcessedCache}, {@link TerrariumTileSource}, {@link Drainage}, {@link RiverMap},
 * {@link BareEarthCache} fast-key lookup), thin {@link TerrariumTileSource#overlay} sharing,
 * {@link ElevationLayer#covers} gating, {@link TileRepair} precomputed relief equivalence,
 * and {@link MercatorGrid} primitive helpers.
 */
class GeographyAcceleratorTest {
    /** Before the folder goes: a tile read ahead may still be saved to it. */
    @AfterEach void settle() { GlobeForTests.settle(); }

    private static final int TILE = TerrariumTileSource.TILE_SIZE;

    @Test
    void processedCacheFloatShuffleAndCorruptionFallback(@TempDir Path temp) throws Exception {
        float[] input = new float[TILE * TILE];
        for (int i = 0; i < input.length; i++) {
            input[i] = (i % 7 == 0) ? -0.0f : (float) (Math.sin(i * 0.01) * 4000.0);
        }
        input[0] = Float.NaN;
        input[1] = Float.MIN_VALUE;
        input[2] = -10994.25f;
        input[3] = 8848.86f;

        byte[] shuffled = ProcessedCache.shuffleFloats(input);
        float[] restored = ProcessedCache.unshuffleFloats(shuffled);
        assertEquals(input.length, restored.length);
        for (int i = 0; i < input.length; i++) {
            assertEquals(Float.floatToRawIntBits(input[i]), Float.floatToRawIntBits(restored[i]), "bit mismatch at " + i);
        }

        long key = ProcessedCache.hash64("unit-test-v1");
        Path file = temp.resolve("sample.ptile");
        byte[] encoded = ProcessedCache.encode(ProcessedCache.MAGIC_ELEVATION, 1, key, 12, 100, 200, shuffled, shuffled.length);
        Files.write(file, encoded);

        byte[] readOk = ProcessedCache.readExact(file, ProcessedCache.MAGIC_ELEVATION, 1, key, 12, 100, 200, shuffled.length);
        assertNotNull(readOk);
        assertArrayEquals(shuffled, readOk);

        // Key or coordinate mismatch returns null without crashing.
        assertNull(ProcessedCache.readExact(file, ProcessedCache.MAGIC_ELEVATION, 1, key + 1, 12, 100, 200, shuffled.length));
        assertNull(ProcessedCache.readExact(file, ProcessedCache.MAGIC_ELEVATION, 1, key, 12, 101, 200, shuffled.length));

        // Corrupt payload triggers CRC failure, returns null, and deletes the corrupt file.
        byte[] corrupt = encoded.clone();
        corrupt[corrupt.length - 1] ^= 0x55;
        Files.write(file, corrupt);
        assertNull(ProcessedCache.readExact(file, ProcessedCache.MAGIC_ELEVATION, 1, key, 12, 100, 200, shuffled.length));
        assertFalse(Files.exists(file), "corrupt processed cache file should be deleted");

        // Truncated file also returns null cleanly.
        Files.write(file, Arrays.copyOf(encoded, 12));
        assertNull(ProcessedCache.readExact(file, ProcessedCache.MAGIC_ELEVATION, 1, key, 12, 100, 200, shuffled.length));
        assertFalse(Files.exists(file), "truncated processed cache file should be deleted");
    }

    @Test
    void overlaySharesBaseTilesOutsideCoverageAndAppliesInside(@TempDir Path temp) throws Exception {
        float[] tilePixels = new float[TILE * TILE];
        Arrays.fill(tilePixels, 42.5f);
        byte[] png = TerrariumTileSource.encode(tilePixels);
        AtomicInteger httpHits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tiles/", exchange -> {
            httpHits.incrementAndGet();
            exchange.sendResponseHeaders(200, png.length);
            exchange.getResponseBody().write(png);
            exchange.close();
        });
        server.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/tiles/");
            AtomicInteger skippedPrefetch = new AtomicInteger();
            AtomicInteger skippedPlan = new AtomicInteger();
            AtomicInteger skippedRefine = new AtomicInteger();
            ElevationLayer nonCovering = new ElevationLayer() {
                @Override public String id() { return "never-covers"; }
                @Override public boolean covers(int zoom, int x, int y) { return false; }
                @Override public void prefetch(int zoom, int x, int y) { skippedPrefetch.incrementAndGet(); }
                @Override public Object plan(int zoom, int x, int y) { skippedPlan.incrementAndGet(); return Boolean.TRUE; }
                @Override public void refine(int zoom, int x, int y, float[] metres) { skippedRefine.incrementAndGet(); }
            };
            ElevationLayer spotOverlay = new ElevationLayer() {
                @Override public String id() { return "spot-overlay"; }
                @Override public boolean covers(int zoom, int x, int y) { return zoom == 5 && x == 10 && y == 10; }
                @Override public void refine(int zoom, int x, int y, float[] metres) {
                    for (int i = 0; i < metres.length; i++) metres[i] += 10.0f;
                }
            };

            try (TerrariumTileSource base = new TerrariumTileSource(
                         uri, temp.resolve("raw"), true, 32, 4, Duration.ofSeconds(5), List.of(nonCovering), true);
                 TerrariumTileSource wrapped = TerrariumTileSource.overlay(base, spotOverlay);
                 TerrariumTileSource direct = new TerrariumTileSource(
                         uri, temp.resolve("raw-direct"), true, 32, 4, Duration.ofSeconds(5), List.of(nonCovering, spotOverlay), true)) {

                // Outside overlay coverage: wrapped delegates directly to base and returns the exact same array reference.
                float[] baseOutside = base.tile(5, 11, 10);
                int hitsAfterBase = httpHits.get();
                float[] wrappedOutside = wrapped.tile(5, 11, 10);
                assertSame(baseOutside, wrappedOutside, "tiles outside overlay coverage must share exact base array");
                assertEquals(hitsAfterBase, httpHits.get(), "outside tile must not re-fetch");

                // Inside overlay coverage: matches direct layered source bit-for-bit.
                float[] wrappedInside = wrapped.tile(5, 10, 10);
                float[] directInside = direct.tile(5, 10, 10);
                assertArrayEquals(directInside, wrappedInside);
                assertEquals(52.5f, wrappedInside[0], 0.01f);
                assertEquals(2, wrapped.layers().size());

                // Non-covering layer must never have prefetch, plan, or refine invoked.
                assertEquals(0, skippedPrefetch.get());
                assertEquals(0, skippedPlan.get());
                assertEquals(0, skippedRefine.get());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void processedElevationCacheHitsInvalidatesRecoversAndSkipsBrokenTiles(@TempDir Path temp) throws Exception {
        float[] tilePixels = new float[TILE * TILE];
        for (int i = 0; i < tilePixels.length; i++) tilePixels[i] = 100f + (i % 64) * 0.25f;
        byte[] png = TerrariumTileSource.encode(tilePixels);
        AtomicInteger httpHits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tiles/", exchange -> {
            httpHits.incrementAndGet();
            exchange.sendResponseHeaders(200, png.length);
            exchange.getResponseBody().write(png);
            exchange.close();
        });
        server.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/tiles/");
            Path processedDir = temp.resolve("processed-elev");

            AtomicInteger layerCalls = new AtomicInteger();
            ElevationLayer adder = new ElevationLayer() {
                @Override public String id() { return "adder"; }
                @Override public void refine(int zoom, int x, int y, float[] metres) {
                    layerCalls.incrementAndGet();
                    for (int i = 0; i < metres.length; i++) metres[i] += 7.5f;
                }
            };

            float[] first;
            try (TerrariumTileSource src1 = new TerrariumTileSource(
                    uri, temp.resolve("raw1"), true, 16, 2, Duration.ofSeconds(5), List.of(adder), true)
                    .withProcessedCache(processedDir, "terrarium-v2+adder-v1")) {
                first = src1.tile(4, 3, 5);
            }
            assertEquals(1, layerCalls.get());
            int hitsAfterFirst = httpHits.get();
            Path ptile = processedDir.resolve("4/3/5.ptile");
            assertTrue(Files.isRegularFile(ptile), "clean processed tile must be written");

            // Second source with same elevationId gets a disk hit with 0 HTTP fetches and 0 layer calls.
            try (TerrariumTileSource src2 = new TerrariumTileSource(
                    uri, temp.resolve("raw2"), true, 16, 2, Duration.ofSeconds(5), List.of(adder), true)
                    .withProcessedCache(processedDir, "terrarium-v2+adder-v1")) {
                float[] second = src2.tile(4, 3, 5);
                assertArrayEquals(first, second);
                assertEquals(hitsAfterFirst, httpHits.get(), "processed cache hit must not download raw PNG");
                assertEquals(1, layerCalls.get(), "processed cache hit must not re-run layers");
                assertTrue(src2.stats().diskHits() >= 1);
            }

            // Different elevationId invalidates and recomputes cleanly.
            try (TerrariumTileSource src3 = new TerrariumTileSource(
                    uri, temp.resolve("raw3"), true, 16, 2, Duration.ofSeconds(5), List.of(adder), true)
                    .withProcessedCache(processedDir, "terrarium-v2+adder-v2")) {
                float[] third = src3.tile(4, 3, 5);
                assertArrayEquals(first, third);
                assertEquals(2, layerCalls.get(), "changed elevationId must recompute");
            }

            // Broken layer throwing RuntimeException must NOT persist a .ptile file.
            Path brokenDir = temp.resolve("processed-broken");
            ElevationLayer broken = new ElevationLayer() {
                @Override public String id() { return "broken-for-cache-test"; }
                @Override public void refine(int zoom, int x, int y, float[] metres) {
                    throw new IllegalStateException("synthetic layer bug");
                }
            };
            try (TerrariumTileSource srcBroken = new TerrariumTileSource(
                    uri, temp.resolve("raw-broken"), true, 16, 2, Duration.ofSeconds(5), List.of(broken), true)
                    .withProcessedCache(brokenDir, "terrarium-v2+broken")) {
                srcBroken.tile(4, 3, 5);
            }
            assertFalse(Files.exists(brokenDir.resolve("4/3/5.ptile")), "tile with failed layer must never be cached");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void drainageProcessedDiskCacheHitsInvalidatesAndRecovers(@TempDir Path temp) throws Exception {
        AtomicInteger tileReads = new AtomicInteger();
        GlobalElevation.Tiles valleyTiles = (zoom, tx, ty) -> {
            tileReads.incrementAndGet();
            float[] m = new float[TILE * TILE];
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    m[y * TILE + x] = 500f - y * 1.2f + Math.abs(x - 128) * 3f;
                }
            }
            return m;
        };

        Path cacheDir = temp.resolve("drainage-cache");
        Drainage first = new Drainage(valleyTiles, (lat, lon) -> 1200.0, 8, cacheDir, "elev-v2|chelsa");
        // Span a 0.4 deg box (~40 km) so it crosses the synthetic valley trough at x=128 in the z10 tile.
        List<String> firstLinks = new ArrayList<>();
        first.links(44.8, 9.8, 45.2, 10.2,
                (la, lo, tla, tlo, area) -> firstLinks.add(la + "," + lo + "," + tla + "," + tlo + "," + area));
        assertTrue(tileReads.get() > 0);
        assertFalse(firstLinks.isEmpty(), "synthetic valley must yield drainage links");

        // Second Drainage instance with same cache key loads from .drain with 0 elevation tile reads.
        tileReads.set(0);
        Drainage second = new Drainage(valleyTiles, (lat, lon) -> 1200.0, 8, cacheDir, "elev-v2|chelsa");
        List<String> secondLinks = new ArrayList<>();
        second.links(44.8, 9.8, 45.2, 10.2,
                (la, lo, tla, tlo, area) -> secondLinks.add(la + "," + lo + "," + tla + "," + tlo + "," + area));
        assertEquals(0, tileReads.get(), "cached drainage region must not read elevation tiles");
        assertEquals(firstLinks, secondLinks, "cached drainage links must match bit-for-bit");

        // Corrupt a .drain file on disk and verify graceful recovery with identical results.
        try (var stream = Files.walk(cacheDir)) {
            List<Path> drainFiles = stream.filter(p -> p.toString().endsWith(".drain")).toList();
            assertFalse(drainFiles.isEmpty(), "expected .drain cache files");
            Files.write(drainFiles.getFirst(), new byte[] {1, 2, 3, 4});
        }
        tileReads.set(0);
        Drainage recovered = new Drainage(valleyTiles, (lat, lon) -> 1200.0, 8, cacheDir, "elev-v2|chelsa");
        List<String> recoveredLinks = new ArrayList<>();
        recovered.links(44.8, 9.8, 45.2, 10.2,
                (la, lo, tla, tlo, area) -> recoveredLinks.add(la + "," + lo + "," + tla + "," + tlo + "," + area));
        assertTrue(tileReads.get() > 0, "corrupted .drain file must recompute");
        assertEquals(firstLinks, recoveredLinks, "recovered drainage links must match bit-for-bit");

        // Changed key recomputes.
        tileReads.set(0);
        Drainage changed = new Drainage(valleyTiles, (lat, lon) -> 1200.0, 8, cacheDir, "elev-v3|chelsa");
        changed.links(44.8, 9.8, 45.2, 10.2, (la, lo, tla, tlo, area) -> {});
        assertTrue(tileReads.get() > 0, "changed drainage cache key must invalidate");
    }

    @Test
    void riverMapProcessedDiskCacheHitsWithZeroUpstreamReads(@TempDir Path temp) throws Exception {
        AtomicInteger waterHttp = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/water/", exchange -> {
            waterHttp.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/water/");
            AtomicInteger elevReads = new AtomicInteger();
            GlobalElevation.Tiles valleyTiles = (zoom, tx, ty) -> {
                elevReads.incrementAndGet();
                float[] m = new float[TILE * TILE];
                for (int y = 0; y < TILE; y++) {
                    for (int x = 0; x < TILE; x++) {
                        m[y * TILE + x] = 300f - y * 1.5f + Math.abs(x - 128) * 4f;
                    }
                }
                return m;
            };
            Path riverCache = temp.resolve("river-cache");
            double lat = 45.02, lon = 10.02;
            // Either an incomplete coarse region or missing fine course data must
            // leave the trace out of the fast-key cache, even for dry output.
            for (int missing : new int[] {Drainage.ZOOM, Drainage.FINE_ZOOM}) {
                var partial = new GlobalElevation.Tiles() {
                    public float[] tile(int zoom, int x, int y) { return valleyTiles.tile(zoom, x, y); }
                    public GlobalElevation.Reading reading(int zoom, int x, int y) {
                        return new GlobalElevation.Reading(tile(zoom, x, y), zoom != missing);
                    }
                };
                try (var water = new SurfaceWaterSource(uri, temp.resolve("partial"), true, 8, 2, Duration.ofSeconds(5))) {
                    var drainage = new Drainage(partial, (la, lo) -> 1200.0, 8);
                    var rivers = new RiverMap(water, drainage, 16, true, riverCache, "rivers-v2|elev-v2");
                    rivers.strength(lat, lon);
                    assertFalse(Files.exists(riverCache), "degraded elevation at zoom " + missing);
                }
            }
            elevReads.set(0);
            double firstStrength;
            boolean firstDrained;
            try (SurfaceWaterSource sw1 = new SurfaceWaterSource(uri, temp.resolve("sw1"), true, 8, 2, Duration.ofSeconds(5))) {
                Drainage d1 = new Drainage(valleyTiles, (la, lo) -> 1200.0, 8);
                RiverMap map1 = new RiverMap(sw1, d1, 16, true, riverCache, "rivers-v2|elev-v2");
                firstStrength = map1.strength(lat, lon);
                firstDrained = map1.drained(lat, lon);
            }
            assertTrue(elevReads.get() > 0);

            // Second RiverMap with same cache dir and key must hit .river with ZERO HTTP and ZERO elevation reads.
            waterHttp.set(0);
            elevReads.set(0);
            try (SurfaceWaterSource sw2 = new SurfaceWaterSource(uri, temp.resolve("sw2"), true, 8, 2, Duration.ofSeconds(5))) {
                Drainage d2 = new Drainage(valleyTiles, (la, lo) -> 1200.0, 8);
                RiverMap map2 = new RiverMap(sw2, d2, 16, true, riverCache, "rivers-v2|elev-v2");
                assertEquals(firstStrength, map2.strength(lat, lon), 1e-12);
                assertEquals(firstDrained, map2.drained(lat, lon));
                assertEquals(0, waterHttp.get(), "cached RiverMap tile must not fetch surface water");
                assertEquals(0, elevReads.get(), "cached RiverMap tile must not compute drainage");
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void bareEarthFastKeyLookupSkipsTileAndCoverLoadsAndInvalidatesOnKeyChange(@TempDir Path temp) throws Exception {
        AtomicInteger tileReads = new AtomicInteger();
        AtomicInteger coverReads = new AtomicInteger();

        GlobalElevation.Tiles cityTiles = (zoom, tx, ty) -> {
            tileReads.incrementAndGet();
            float[] m = new float[TILE * TILE];
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    // Alternating roof heights so BareEarth sees a built-up town and produces a non-null field.
                    m[y * TILE + x] = 20f + (((x + y) & 1) == 0 ? 18f : 0f);
                }
            }
            return m;
        };
        BareEarth.Cover cityCover = (lat, lon) -> {
            coverReads.incrementAndGet();
            return WorldCoverSource.BUILT_UP;
        };

        Path cacheDir = temp.resolve("bare-earth-fast");
        int tx = 2048, ty = 1500;
        BareEarth first = new BareEarth(cityTiles, cityCover, 16, 16, cacheDir, null, "elev-v2|wc-2021");
        float[] expected = first.tile(BareEarth.ZOOM, tx, ty);
        assertTrue(tileReads.get() > 1, "first compute loads surrounding z12 tiles");
        assertTrue(coverReads.get() > 0, "first compute reads land cover");

        // Second BareEarth with same sourceKey reads .field via fast-key with 0 extra tile loads and 0 cover reads!
        tileReads.set(0);
        coverReads.set(0);
        BareEarth second = new BareEarth(cityTiles, cityCover, 16, 16, cacheDir, null, "elev-v2|wc-2021");
        float[] actual = second.tile(BareEarth.ZOOM, tx, ty);
        assertArrayEquals(expected, actual);
        // Only the 1 requested tile itself is fetched by BareEarth.tile() to apply the cached field onto; 0 neighbour tiles and 0 cover reads!
        assertEquals(1, tileReads.get(), "fast-key hit must skip loading the 8 neighbour z12 tiles");
        assertEquals(0, coverReads.get(), "fast-key hit must skip all WorldCover reads");

        // Changing sourceKey invalidates the fast-key hit and recomputes from inputs.
        tileReads.set(0);
        coverReads.set(0);
        BareEarth invalidated = new BareEarth(cityTiles, cityCover, 16, 16, cacheDir, null, "elev-v3|wc-2021");
        float[] recomputed = invalidated.tile(BareEarth.ZOOM, tx, ty);
        assertArrayEquals(expected, recomputed);
        assertTrue(tileReads.get() > 1, "changed sourceKey must recompute from neighbour tiles");
        assertTrue(coverReads.get() > 0, "changed sourceKey must re-read land cover");
    }

    @Test
    void tileRepairPrecomputedReliefMatchesReferenceFormulaBitForBit() {
        int shift = 4; // z15 vs z11 (span = 16)
        float[] ref = new float[TILE * TILE];
        for (int y = 0; y < TILE; y++) {
            for (int x = 0; x < TILE; x++) {
                ref[y * TILE + x] = (float) (400.0 + Math.sin(x * 0.25) * 300.0 + Math.cos(y * 0.2) * 250.0);
            }
        }
        float[] fine = new float[TILE * TILE];
        for (int i = 0; i < fine.length; i++) {
            fine[i] = (i % 97 == 0) ? -8000f : (i % 113 == 0 ? 0f : 420f + (i % 19) * 3f);
        }
        float[] expected = fine.clone();
        float[] actual = fine.clone();

        int tx = 5, ty = 7;
        TileRepair.repair(actual, ref, shift, tx, ty);
        naiveRepair(expected, ref, shift, tx, ty);
        assertArrayEquals(expected, actual, "precomputed coarse relief must match naive 4x4 repair bit-for-bit");
    }

    private static void naiveRepair(float[] values, float[] reference, int shift, int x, int y) {
        int span = TILE >> shift, ox = (x & ((1 << shift) - 1)) * span, oy = (y & ((1 << shift) - 1)) * span;
        double scale = 1.0 / (1 << shift);
        float[] expected = new float[TILE * TILE];
        boolean[] broken = new boolean[TILE * TILE];
        boolean any = false;
        for (int py = 0; py < TILE; py++) {
            double ry = Math.max(0, Math.min(TILE - 1.001, oy + (py + 0.5) * scale - 0.5));
            int y0 = (int) ry;
            double fy = ry - y0;
            for (int px = 0; px < TILE; px++) {
                double rx = Math.max(0, Math.min(TILE - 1.001, ox + (px + 0.5) * scale - 0.5));
                int x0 = (int) rx, at = y0 * TILE + x0;
                double fx = rx - x0;
                int i = py * TILE + px;
                expected[i] = (float) ((reference[at] * (1 - fx) + reference[at + 1] * fx) * (1 - fy)
                        + (reference[at + TILE] * (1 - fx) + reference[at + TILE + 1] * fx) * fy);
                float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                for (int j = Math.max(0, y0 - 1); j <= Math.min(TILE - 1, y0 + 2); j++) {
                    for (int k = Math.max(0, x0 - 1); k <= Math.min(TILE - 1, x0 + 2); k++) {
                        float r = reference[j * TILE + k];
                        low = Math.min(low, r);
                        high = Math.max(high, r);
                    }
                }
                broken[i] = values[i] != 0f && (values[i] < TileRepair.IMPOSSIBLE_DEPTH && expected[i] >= TileRepair.IMPOSSIBLE_DEPTH
                        || Math.abs(values[i] - expected[i]) > TileRepair.BROKEN_METRES + high - low);
                any |= broken[i];
            }
        }
        if (!any) return;
        float[] fixed = new float[TILE * TILE];
        for (int i = 0; i < fixed.length; i++) {
            if (!broken[i]) continue;
            int px = i % TILE, py = i / TILE, n = 0;
            double detail = 0;
            for (int d = -4; d <= 4; d++) {
                int qx = px + d, qy = py + d;
                if (d == 0) continue;
                int rx = py * TILE + qx;
                if (qx >= 0 && qx < TILE && !broken[rx] && values[rx] != 0f && values[rx] >= TileRepair.IMPOSSIBLE_DEPTH) {
                    detail += values[rx] - expected[rx];
                    n++;
                }
                int ry = qy * TILE + px;
                if (qy >= 0 && qy < TILE && !broken[ry] && values[ry] != 0f && values[ry] >= TileRepair.IMPOSSIBLE_DEPTH) {
                    detail += values[ry] - expected[ry];
                    n++;
                }
            }
            float value = (float) (expected[i] + (n == 0 ? 0 : detail / n));
            fixed[i] = value == 0f ? Math.ulp(0f) : value;
        }
        for (int i = 0; i < fixed.length; i++) if (broken[i]) values[i] = fixed[i];
    }

    @Test
    void mercatorGridPrimitiveHelpersMatchGeoPointAndCosh() {
        MercatorGrid grid = new MercatorGrid(1.0);
        double[] zs = {-5_000_000.5, -1000.5, 0.5, 0.5, 123456.5, 123456.5, 5_000_000.5};
        double[] xs = {-10_000_000.5, -50.5, 0.5, 9999.5, 250_000.5, -250_000.5, 10_000_000.5};
        for (int i = 0; i < zs.length; i++) {
            GeoPoint p = grid.geographic(xs[i], zs[i]);
            assertEquals(p.latitude(), grid.latitude(zs[i]), 0.0, "latitude(z) must match geographic(x,z)");
            assertEquals(p.longitude(), grid.longitude(xs[i]), 0.0, "longitude(x) must match geographic(x,z)");
            assertEquals(Math.cosh(zs[i] / MercatorGrid.RADIUS), grid.scaleFactor(zs[i]), 0.0, "scaleFactor(z) must match cosh");
        }
        assertTrue(Double.isNaN(grid.latitude(1e12)), "out-of-bounds z must return NaN");
    }
}
