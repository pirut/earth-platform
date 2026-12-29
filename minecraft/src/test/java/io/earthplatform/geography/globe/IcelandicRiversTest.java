package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class IcelandicRiversTest {
    private static final double[] SCALES = {1, 1.265, 2};
    private static final GeoPoint SELJALANDSFOSS = new GeoPoint(63.6156, -19.9889);
    private static final GeoPoint SKOGAFOSS = new GeoPoint(63.5321, -19.5114);

    private static IcelandicRivers.Nearest at(GlobeProjection grid, GeoPoint point, double radius) {
        double[] block = grid.toBlock(point);
        return IcelandicRivers.nearest(grid, block[0], block[1], radius)
                .orElseThrow(() -> new AssertionError("No river near " + point));
    }

    @Test void theRiverRunsOverSeljalandsfoss() {
        for (double scale : SCALES) {
            MercatorGrid grid = new MercatorGrid(scale);
            var river = at(grid, SELJALANDSFOSS, 100);
            assertTrue(river.distanceMetres() < 10, river.toString());
            // The fall drops westward off the old sea cliff.
            assertTrue(river.downstreamX() < 0, river.toString());
            assertEquals(1, Math.hypot(river.downstreamX(), river.downstreamZ()), 1e-9);
            assertTrue(river.widthMetres().isEmpty(), "A line on the map has no width");
            assertTrue(river.alongMetres() > 500 && river.alongMetres() < river.lengthMetres(), river.toString());
            assertTrue(IcelandicRivers.contains(grid, river.x(), river.z(), 1));
        }
    }

    @Test void theSkogaRunsUnbrokenFromUpstreamOverSkogafoss() {
        for (double scale : SCALES) {
            MercatorGrid grid = new MercatorGrid(scale);
            var fall = at(grid, SKOGAFOSS, 100);
            assertTrue(fall.distanceMetres() < 20, fall.toString());
            assertTrue(fall.downstreamZ() > 0, "The Skoga falls southward: " + fall);
            double width = fall.widthMetres().orElseThrow();
            assertTrue(width > 8 && width < 80, fall.toString());
            assertTrue(IcelandicRivers.contains(grid, grid.blockX(SKOGAFOSS), grid.blockZ(SKOGAFOSS), 1));

            // Walk 2 km upstream in 20 m steps: there is always a channel just behind.
            var here = fall;
            for (int step = 0; step < 100; step++) {
                double blocks = 20 / grid.groundMetresPerBlock(here.x(), here.z());
                double x = here.x() - here.downstreamX() * blocks, z = here.z() - here.downstreamZ() * blocks;
                var back = IcelandicRivers.nearest(grid, x, z, 25).orElseThrow(
                        () -> new AssertionError("The Skoga breaks " + fall));
                assertTrue(back.line() != here.line() || back.alongMetres() < here.alongMetres(),
                        "Upstream goes back along the line: " + back);
                here = back;
            }
            double away = Math.hypot(here.x() - fall.x(), here.z() - fall.z()) * grid.groundMetresPerBlock(fall.x(), fall.z());
            assertTrue(away > 1000, "Walked " + away + " m from the fall");
        }
    }

    @Test void theFallsThemselvesAreMapped() {
        MercatorGrid grid = new MercatorGrid(1);
        for (GeoPoint point : new GeoPoint[]{SELJALANDSFOSS, SKOGAFOSS}) {
            double x = grid.blockX(point), z = grid.blockZ(point), reach = 150 / grid.groundMetresPerBlock(x, z);
            assertTrue(IcelandicRivers.waterfalls(grid, x - reach, z - reach, x + reach, z + reach)
                    .stream().anyMatch(fall -> !fall.rapids()), point.toString());
        }
    }

    @Test void thereIsNoRiverInTheSeaOrOnALake() {
        for (double scale : SCALES) {
            MercatorGrid grid = new MercatorGrid(scale);
            for (GeoPoint water : new GeoPoint[]{new GeoPoint(63.40, -19.60), new GeoPoint(64.17, -21.15)}) {
                double x = grid.blockX(water), z = grid.blockZ(water);
                assertFalse(IcelandicRivers.contains(grid, x, z, 1), water.toString());
                assertEquals(java.util.Optional.empty(), IcelandicRivers.nearest(grid, x, z, 300), water.toString());
            }
        }
    }

    @Test void thereIsNothingOutsideIceland() {
        MercatorGrid grid = new MercatorGrid(1);
        for (GeoPoint outside : new GeoPoint[]{new GeoPoint(59.4354039, 24.9270203), new GeoPoint(61.9, -6.8),
                new GeoPoint(-64.0, -20.0), new GeoPoint(64.0, 20.0)}) {
            double x = grid.blockX(outside), z = grid.blockZ(outside);
            assertFalse(IcelandicRivers.contains(grid, x, z, 1), outside.toString());
            assertTrue(IcelandicRivers.nearest(grid, x, z, 5_000).isEmpty(), outside.toString());
            assertTrue(IcelandicRivers.waterfalls(grid, x - 5_000, z - 5_000, x + 5_000, z + 5_000).isEmpty());
        }
    }

    @Test void theDymaxionMapFindsTheSameRiver() {
        GlobeProjection grid = new BteDymaxionProjection();
        var river = at(grid, SELJALANDSFOSS, 100);
        assertTrue(river.distanceMetres() < 10, river.toString());
        // Downstream on this map's own axes is still toward the west on the ground.
        GeoPoint ahead = grid.tryGeographic(river.x() + river.downstreamX() * 20, river.z() + river.downstreamZ() * 20);
        GeoPoint here = grid.tryGeographic(river.x(), river.z());
        assertTrue(ahead.longitude() < here.longitude());
    }

    @Test void theBundledDataLoadsWhole() {
        assertEquals(88_907, IcelandicRivers.lineCount());
        assertEquals(1_225_382, IcelandicRivers.vertexCount());
        assertEquals(1_362, IcelandicRivers.waterfallCount());
    }

    @Test void twoThreadsCanLoadItTogether() throws Exception {
        // A loader of its own, so the data is not already in memory from another test.
        ClassLoader fresh = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith("io.earthplatform.geography.")) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded != null) return loaded;
                    try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        byte[] code = in.readAllBytes();
                        return defineClass(name, code, 0, code.length);
                    } catch (IOException failure) {
                        throw new ClassNotFoundException(name, failure);
                    }
                }
            }
        };
        var count = fresh.loadClass(IcelandicRivers.class.getName()).getDeclaredMethod("vertexCount");
        count.setAccessible(true);
        CountDownLatch start = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            Future<Object> first = threads.submit(() -> { start.await(); return count.invoke(null); });
            Future<Object> second = threads.submit(() -> { start.await(); return count.invoke(null); });
            start.countDown();
            assertEquals(IcelandicRivers.vertexCount(), first.get());
            assertEquals(IcelandicRivers.vertexCount(), second.get());
        }
    }
}
