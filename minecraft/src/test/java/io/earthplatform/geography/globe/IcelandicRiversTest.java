package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class IcelandicRiversTest {
    private static final double[] SCALES = {1, 1.265, 2};
    private static final GeoPoint SELJALANDSFOSS = new GeoPoint(63.6156, -19.9889);
    private static final GeoPoint SKOGAFOSS = new GeoPoint(63.5321, -19.5114);
    /** Mercator metres per stored step of the bundled data. */
    private static final double UNIT = 4;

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
        assertEquals(183_870, IcelandicRivers.lineCount());
        assertEquals(1_410_120, IcelandicRivers.vertexCount());
        assertEquals(1_362, IcelandicRivers.waterfallCount());
    }

    /** A loader of its own for the river classes, so that nothing is already in memory from another test. */
    private static ClassLoader fresh(boolean withData) {
        return new ClassLoader(IcelandicRiversTest.class.getClassLoader()) {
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

            @Override public java.net.URL getResource(String name) {
                return !withData && name.endsWith(".bin.gz") ? null : super.getResource(name);
            }

            @Override public InputStream getResourceAsStream(String name) {
                return !withData && name.endsWith(".bin.gz") ? null : super.getResourceAsStream(name);
            }
        };
    }

    private static java.lang.reflect.Method method(Class<?> type, String name, Class<?>... parameters) throws Exception {
        var method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    @Test void twoThreadsCanLoadItTogether() throws Exception {
        var count = method(fresh(true).loadClass(IcelandicRivers.class.getName()), "vertexCount");
        CountDownLatch start = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            Future<Object> first = threads.submit(() -> { start.await(); return count.invoke(null); });
            Future<Object> second = threads.submit(() -> { start.await(); return count.invoke(null); });
            start.countDown();
            assertEquals(IcelandicRivers.vertexCount(), first.get());
            assertEquals(IcelandicRivers.vertexCount(), second.get());
        }
    }

    @Test void aMissingDataFileIsAnOrdinaryExceptionEveryTime() throws Exception {
        var preload = method(fresh(false).loadClass(IcelandicRivers.class.getName()), "preload");
        for (int i = 0; i < 2; i++) {
            var thrown = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> preload.invoke(null));
            assertInstanceOf(IllegalStateException.class, thrown.getCause());
            assertTrue(thrown.getCause().getMessage().contains(IcelandicRivers.ID), thrown.getCause().getMessage());
        }
    }

    @Test void nothingLoadsForNaNOrForNorway() throws Exception {
        ClassLoader loader = fresh(true);
        Class<?> rivers = loader.loadClass(IcelandicRivers.class.getName());
        Class<?> projection = loader.loadClass(GlobeProjection.class.getName());
        Object mercator = loader.loadClass(MercatorGrid.class.getName()).getConstructor(double.class).newInstance(1.0);
        Object dymaxion = loader.loadClass(BteDymaxionProjection.class.getName()).getConstructor(double.class)
                .newInstance(1.0);
        var contains = rivers.getMethod("contains", projection, double.class, double.class, int.class);
        var nearest = rivers.getMethod("nearest", projection, double.class, double.class, double.class);
        var falls = rivers.getMethod("waterfalls", projection, double.class, double.class, double.class, double.class);
        for (Object grid : new Object[]{mercator, dymaxion}) {
            assertEquals(false, contains.invoke(null, grid, Double.NaN, 0.0, 1));
            assertEquals(java.util.Optional.empty(), nearest.invoke(null, grid, 0.0, Double.NaN, 100.0));
            assertEquals(java.util.List.of(), falls.invoke(null, grid, Double.NaN, 0.0, 1.0, 1.0));
        }
        for (double longitude : new double[]{12, 23}) {
            double[] norway = new BteDymaxionProjection().toBlock(65, longitude);
            assertEquals(java.util.List.of(), falls.invoke(null, dymaxion, norway[0] - 5_000, norway[1] - 5_000,
                    norway[0] + 5_000, norway[1] + 5_000));
        }
        assertEquals(false, method(rivers, "isLoaded").invoke(null));
    }

    /** The same answer whatever rows this thread asked the grid about before. */
    @Test void containsDoesNotDependOnEarlierQueries() {
        for (double scale : SCALES) {
            MercatorGrid grid = new MercatorGrid(scale);
            var river = at(grid, SELJALANDSFOSS, 100);
            for (int voxel : new int[]{4, 8}) {
                for (double out = 0; out < voxel * 1.5; out += 0.01) {
                    double x = river.x() - river.downstreamZ() * out, z = river.z() + river.downstreamX() * out;
                    grid.groundMetresPerBlock(x, z + 1900 / scale);
                    boolean north = IcelandicRivers.contains(grid, x, z, voxel);
                    grid.groundMetresPerBlock(x, z - 1900 / scale);
                    assertEquals(north, IcelandicRivers.contains(grid, x, z, voxel), voxel + " " + out);
                }
            }
        }
    }

    @Test void pointsWellOutsideABankAreDry() {
        for (double scale : SCALES) {
            MercatorGrid grid = new MercatorGrid(scale);
            for (GeoPoint dry : new GeoPoint[]{new GeoPoint(63.8834, -21.2596), new GeoPoint(63.8377, -17.4514),
                    new GeoPoint(65.5662, -20.3598), new GeoPoint(64.3247, -15.3256)}) {
                double[] block = grid.toBlock(dry);
                assertFalse(IcelandicRivers.contains(grid, block[0], block[1], 1), dry.toString());
                assertTrue(IcelandicRivers.covering(grid, block[0], block[1]).isEmpty(), dry.toString());
            }
        }
    }

    @Test void nearestSearchesAsFarAsItsRadiusFromOutsideIceland() {
        MercatorGrid grid = new MercatorGrid(1);
        double[] atSea = grid.toBlock(new GeoPoint(65.5, -25.5));
        assertTrue(IcelandicRivers.nearest(grid, atSea[0], atSea[1], 100_000).isPresent());
        assertTrue(IcelandicRivers.nearest(grid, atSea[0], atSea[1], 1_000).isEmpty());
    }

    /** Points on the middle of a wide river answer with that river, not with a wider stretch up or down it. */
    @Test void coveringAnswersWithTheRiverUnderThePoint() {
        MercatorGrid grid = new MercatorGrid(1);
        for (GeoPoint falls : new GeoPoint[]{new GeoPoint(65.8147, -16.3846), new GeoPoint(65.8051, -16.3869),
                new GeoPoint(64.3261, -20.1199), SKOGAFOSS}) {
            double[] at = grid.toBlock(falls);
            var river = IcelandicRivers.nearest(grid, at[0], at[1], 300).orElseThrow();
            double x = river.x(), z = river.z();
            int measured = 0;
            for (int step = 0; step < 40; step++) {
                var here = IcelandicRivers.covering(grid, x, z).orElseThrow();
                assertTrue(here.distanceMetres() < 1, falls + " step " + step + ": " + here);
                if (here.widthMetres().isPresent()) measured++;
                // On to the next point of this line's middle.
                var next = IcelandicRivers.nearest(grid, x + here.downstreamX() * 25, z + here.downstreamZ() * 25, 200)
                        .orElseThrow();
                x = next.x();
                z = next.z();
            }
            assertTrue(measured > 0, falls.toString());
        }
    }

    /**
     * The Jokulsa a Fjollum flows north. Where the data claims to know its direction it must never point the other
     * way; where the terrain model cannot tell, it has to say so.
     */
    @Test void theUpperJokulsaIsRightOrUnknown() {
        MercatorGrid grid = new MercatorGrid(1);
        // Along the river from below Vatnajokull to Dettifoss, and the branch the last version turned round.
        for (GeoPoint point : new GeoPoint[]{new GeoPoint(65.16, -16.20), new GeoPoint(65.40, -16.20),
                new GeoPoint(65.64, -16.20), new GeoPoint(65.70, -16.33), new GeoPoint(65.75, -16.35),
                new GeoPoint(65.7938, -16.38), new GeoPoint(65.8147, -16.3846)}) {
            double[] at = grid.toBlock(point);
            for (int east = -20; east <= 20; east++) {
                for (int south = -20; south <= 20; south++) {
                    var here = IcelandicRivers.covering(grid, at[0] + east * 40, at[1] + south * 40).orElse(null);
                    if (here != null && here.flowKnown() && here.widthMetres().orElse(0) > 100)
                        assertTrue(here.downstreamZ() < 0.7, point + " " + here);
                }
            }
        }
    }

    /** Where the terrain model shows the fall, the direction is stored as known and points down it. */
    @Test void theRiverAtDettifossIsKnownToFlowNorth() {
        MercatorGrid grid = new MercatorGrid(1);
        double[] at = grid.toBlock(new GeoPoint(65.8147, -16.3846));
        var river = IcelandicRivers.nearest(grid, at[0], at[1], 300).orElseThrow();
        assertTrue(river.flowKnown() && river.downstreamZ() < 0, river.toString());
    }

    @Test void aNegativeRadiusFindsNothing() {
        MercatorGrid grid = new MercatorGrid(1);
        var river = at(grid, SELJALANDSFOSS, 100);
        assertTrue(IcelandicRivers.nearest(grid, river.x(), river.z(), -1).isEmpty());
        assertTrue(IcelandicRivers.nearest(grid, river.x(), river.z(), 0).isPresent());
    }

    /** A box far bigger than Iceland, whose middle the projection cannot turn back into a place, still has it all. */
    @Test void aHugeDymaxionBoxHasEveryFall() {
        BteDymaxionProjection grid = new BteDymaxionProjection();
        double[] iceland = grid.toBlock(65, -19);
        for (double[] shift : new double[][]{{0, 0}, {15_000_000, 0}, {-15_000_000, 0}, {0, 15_000_000},
                {0, -15_000_000}, {25_000_000, 25_000_000}}) {
            var found = IcelandicRivers.waterfalls(grid, Math.min(iceland[0], iceland[0] + 2 * shift[0]) - 2_000_000,
                    Math.min(iceland[1], iceland[1] + 2 * shift[1]) - 2_000_000,
                    Math.max(iceland[0], iceland[0] + 2 * shift[0]) + 2_000_000,
                    Math.max(iceland[1], iceland[1] + 2 * shift[1]) + 2_000_000);
            assertEquals(IcelandicRivers.waterfallCount(), found.size(), shift[0] + " " + shift[1]);
        }
    }

    /** Follows the lines downstream from the river at {@code from} until one ends within 1.5 km of {@code mouth}. */
    private static void assertRunsTo(String name, GeoPoint from, GeoPoint mouth) {
        MercatorGrid grid = new MercatorGrid(1);
        Map<Long, List<Integer>> starting = new HashMap<>();
        for (int line = 0; line < IcelandicRivers.lineCount(); line++)
            starting.computeIfAbsent(IcelandicRivers.end(line, false), key -> new ArrayList<>()).add(line);
        double[] start = grid.toBlock(from), goal = grid.toBlock(mouth);
        // The widest channel within 800 m: the river, not a brook beside it.
        IcelandicRivers.Nearest river = null;
        double step = 20 / grid.groundMetresPerBlock(start[0], start[1]);
        for (int east = -40; east <= 40; east++) {
            for (int south = -40; south <= 40; south++) {
                var here = IcelandicRivers.covering(grid, start[0] + east * step, start[1] + south * step).orElse(null);
                if (here != null && (river == null
                        || here.widthMetres().orElse(0) > river.widthMetres().orElse(0))) river = here;
            }
        }
        assertNotNull(river, name);
        Deque<Integer> open = new ArrayDeque<>(List.of(river.line()));
        Set<Integer> seen = new HashSet<>(open);
        double closest = Double.POSITIVE_INFINITY;
        while (!open.isEmpty()) {
            long end = IcelandicRivers.end(open.poll(), true);
            // Stored steps are Mercator metres divided by the data's unit, which block coordinates of scale 1 are not.
            double x = (int) (end >> 32) * UNIT, z = (int) end * UNIT;
            closest = Math.min(closest, Math.hypot(x - goal[0], z - goal[1])
                    * grid.groundMetresPerBlock(goal[0], goal[1]));
            if (closest < 1500) return;
            for (int next : starting.getOrDefault(end, List.of())) if (seen.add(next)) open.add(next);
        }
        fail(name + " stops " + Math.round(closest) + " m from its mouth");
    }

    @Test void theGreatRiversRunToTheSea() {
        GeoPoint olfusa = new GeoPoint(63.8871, -21.2166);
        assertRunsTo("Thjorsa", new GeoPoint(63.9302, -20.6446), new GeoPoint(63.7795, -20.7935));
        assertRunsTo("Olfusa", new GeoPoint(63.93661, -21.07994), olfusa);
        assertRunsTo("Hvita", new GeoPoint(64.3261, -20.1199), olfusa);
        assertRunsTo("Skjalfandafljot", new GeoPoint(65.6828, -17.5502), new GeoPoint(65.9838, -17.5757));
        assertRunsTo("Jokulsa a Fjollum", new GeoPoint(65.8146, -16.3846), new GeoPoint(66.2051, -16.4762));
        assertRunsTo("Markarfljot", new GeoPoint(63.70, -19.70), new GeoPoint(63.5316, -20.0614));
        assertRunsTo("Skafta", new GeoPoint(63.79, -18.06), new GeoPoint(63.6607, -17.7965));
        // Lagarfljot is mostly a lake on the map: the river into it, and the river out of it to the sea.
        assertRunsTo("Jokulsa i Fljotsdal", new GeoPoint(65.06848, -14.86327), new GeoPoint(65.0755, -14.8322));
        assertRunsTo("Lagarfljot", new GeoPoint(65.63, -14.33), new GeoPoint(65.6681, -14.2785));
    }

    /** The same from the glacier or the source, not from below the falls. */
    @Test void theGreatRiversRunToTheSeaFromFarUpstream() {
        GeoPoint jokulsa = new GeoPoint(66.1491, -16.7151);
        assertRunsTo("Jokulsa a Fjollum", new GeoPoint(65.0109, -16.2403), jokulsa);
        assertRunsTo("Kreppa", new GeoPoint(65.2005, -16.0445), jokulsa);
        assertRunsTo("Skjalfandafljot", new GeoPoint(64.9631, -17.6340), new GeoPoint(65.9846, -17.5722));
        assertRunsTo("Hvita", new GeoPoint(64.5602, -19.7886), new GeoPoint(63.8790, -21.2092));
        assertRunsTo("Skafta", new GeoPoint(63.7854, -18.0544), new GeoPoint(63.6606, -17.7915));
        assertRunsTo("Kudafljot", new GeoPoint(63.6206, -18.1234), new GeoPoint(63.6398, -17.8165));
        assertRunsTo("Skeidara", new GeoPoint(63.9539, -16.9305), new GeoPoint(63.7826, -16.9195));
        // Tungnaa and the upper Thjorsa end in reservoirs; below them the Thjorsa runs on to the sea.
        assertRunsTo("Tungnaa", new GeoPoint(64.0802, -19.0005), new GeoPoint(64.1443, -19.0760));
        assertRunsTo("upper Thjorsa", new GeoPoint(64.5750, -18.6134), new GeoPoint(64.2742, -19.3299));
        assertRunsTo("lower Thjorsa", new GeoPoint(64.1636, -19.6078), new GeoPoint(63.7747, -20.8053));
    }
}
