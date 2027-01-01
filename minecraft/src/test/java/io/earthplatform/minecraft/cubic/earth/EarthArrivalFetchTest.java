package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.GlobeForTests;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicEvents;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * What a travel fetches before the player lands: every elevation tile the landing reads, none twice, none that only
 * far columns read; and the same landing and blocks when nothing was fetched ahead, a tile is late, or one fails once.
 */
class EarthArrivalFetchTest {
    private static final double LAT = 50.3, LON = 9.3;
    @TempDir Path disk;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** A place to arrive at, and the climate there. */
    private enum Home {
        /** Hills with a town on the landing and one six kilometres east, a lake, and forest. */
        TOWN(LAT, LON, 2832, 2912, 22000, ClimateSource.CFB) {
            @Override double height(double dx, double dz) {
                return 200 + 40 * Math.sin(dx / 900) * Math.cos(dz / 700) + 6 * Math.sin(dx / 60) * Math.sin(dz / 45);
            }
            @Override int cover(int dx, int dz) {
                return Math.hypot(dx - 1500, dz) < 400 ? WorldCoverSource.WATER
                        : Math.hypot(dx, dz) < 900 || Math.hypot(dx - 6000, dz) < 900 ? WorldCoverSource.BUILT_UP
                        : dz < -1200 ? WorldCoverSource.TREE_COVER : WorldCoverSource.GRASSLAND;
            }
        },
        /** Bare arctic hills, where a block spans fewer of a tile's pixels and each level reads a coarser zoom. */
        ARCTIC(78.2, 15.6, 2650, 2750, 3000, ClimateSource.ET) {
            @Override double height(double dx, double dz) { return 120 + 60 * Math.sin(dx / 700) * Math.cos(dz / 500); }
            @Override int cover(int dx, int dz) {
                return Math.hypot(dx - 1500, dz) < 400 ? WorldCoverSource.WATER : dz < 0 ? WorldCoverSource.BARE : WorldCoverSource.MOSS_AND_LICHEN;
            }
        },
        /** Bare rock by the sea, which is looked at for a volcanic cone, and one inland. */
        VOLCANIC_COAST(34.6, 138.6, 2890, 2980, 20000, ClimateSource.CFA) {
            @Override double height(double dx, double dz) {
                if (dz > 900) return -30;
                return 8 + (900 - dz) / 40 + 3 * Math.sin(dx / 60) * Math.sin(dz / 45) + Math.max(0, 2600 - Math.hypot(dx, dz + 6000) * 0.4);
            }
            @Override int cover(int dx, int dz) { return dz > 900 ? WorldCoverSource.WATER : dx < 0 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND; }
        };

        final double lat, lon;
        final int mean, warmest, rain, koppen;

        Home(double lat, double lon, int mean, int warmest, int rain, int koppen) {
            this.lat = lat;
            this.lon = lon;
            this.mean = mean;
            this.warmest = warmest;
            this.rain = rain;
            this.koppen = koppen;
        }

        abstract double height(double dx, double dz);
        abstract int cover(int dx, int dz);

        EarthShorelineTest.SyntheticWorld world() throws Exception {
            return new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, lat, lon, this::height, this::cover);
        }
        HttpServer chelsa() throws Exception { return EarthForestPlacementTest.chelsa(mean, warmest, rain, koppen); }
    }

    /**
     * A generator of its own on the world's server, with nothing read yet. What it reads stays on its own disk cache and
     * little of it in memory: the whole suite shares one heap.
     */
    private static final class Visitor implements AutoCloseable {
        final EarthShorelineTest.SyntheticWorld world;
        final TerrariumTileSource tiles;
        final WorldCoverSource cover;
        final ClimateSource climate;
        final EarthGenerator earth;

        Visitor(Home home, EarthShorelineTest.SyntheticWorld world, HttpServer chelsa, Path disk, boolean network) throws Exception {
            this.world = world;
            tiles = new TerrariumTileSource(world.terrariumBase, disk.resolve("tiles"), network, 32, 8, Duration.ofSeconds(20));
            cover = new WorldCoverSource(world.coverBase, disk.resolve("cover"), network, 8, 2, Duration.ofSeconds(20));
            climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), disk.resolve("climate"), network, 32, 4, Duration.ofSeconds(20));
            earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(home.lat, home.lon), tiles, cover, climate, null, null,
                    new BareEarth(tiles, cover, disk.resolve("ground")));
            world.terrariumAsked.clear();
        }

        /** The landing's spot and the blocks of the 27 cubes about it, which a traveller waits for. */
        String land() throws Exception {
            var landing = CubicEvents.class.getDeclaredMethod("landing", CubeGenerator.class, int[].class, int.class, boolean.class);
            landing.setAccessible(true);
            int[] spot = (int[]) landing.invoke(null, earth, new int[] {world.homeX, world.homeZ}, 2048, true);
            int ground = Math.max(earth.surfaceY(spot[0], spot[1]), earth.waterY(spot[0], spot[1]));
            long hash = 1125899906842597L;
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                LevelChunkSection cube = earth.generate((spot[0] >> 4) + dx, (ground >> 4) + dy, (spot[1] >> 4) + dz);
                for (int i = 0; i < 4096; i++) hash = hash * 31 + (cube == null ? 0 : Block.getId(cube.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
            }
            return spot[0] + "," + spot[1] + " at " + ground + ": " + Long.toHexString(hash);
        }

        Set<String> asked() { return new TreeSet<>(world.terrariumAsked.keySet()); }

        @Override public void close() {
            GlobeForTests.settle(); // else a tile read ahead is saved while JUnit deletes the folder
            tiles.close();
            cover.close();
            climate.close();
            world.pngCache.clear(); // the next visit's tiles are drawn anew, the same
        }
    }

    private static Set<String> atZoom(Set<String> tiles, int zoom) {
        Set<String> out = new TreeSet<>(tiles);
        out.removeIf(tile -> !tile.startsWith(zoom + "/"));
        return out;
    }

    private static Map<String, Integer> askedTwice(EarthShorelineTest.SyntheticWorld world) {
        Map<String, Integer> out = new TreeMap<>();
        world.terrariumAsked.forEach((tile, times) -> { if (times.get() > 1) out.put(tile, times.get()); });
        return out;
    }

    /** What one visitor read or landed on. Each visit has a method's frame to itself, so what it kept is let go before the next. */
    private interface Visit<T> { T of(Visitor visitor) throws Exception; }

    private <T> T visit(Home home, EarthShorelineTest.SyntheticWorld world, HttpServer chelsa, Visit<T> visit) throws Exception {
        return visit(home, world, chelsa, Files.createTempDirectory(disk, "visit"), true, visit);
    }

    private <T> T visit(Home home, EarthShorelineTest.SyntheticWorld world, HttpServer chelsa, Path kept, boolean network, Visit<T> visit) throws Exception {
        try (var visitor = new Visitor(home, world, chelsa, kept, network)) { return visit.of(visitor); }
    }

    @ParameterizedTest @EnumSource(Home.class)
    void theFetchBeforeALandingHasEveryTileItReadsOnceAndNoneOfTheFarColumnsOwn(Home home) throws Exception {
        HttpServer chelsa = home.chelsa();
        try (var world = home.world()) {
            Set<String> read = new TreeSet<>();
            String alone = visit(home, world, chelsa, visitor -> {
                String landed = visitor.land();
                read.addAll(visitor.asked());
                return landed;
            });
            assertFalse(read.isEmpty());
            // In the arctic the cubes themselves read zoom 14, and there is none between theirs and the towers'.
            boolean between = !atZoom(read, 15).isEmpty();
            assertEquals(home != Home.ARCTIC, between);
            assertEquals(between, atZoom(read, 14).isEmpty(), "a landing reads no tile of the zoom left to the far columns");
            visit(home, world, chelsa, visitor -> {
                visitor.earth.prepareNear(world.homeX, world.homeZ, true);
                Set<String> fetched = visitor.asked();
                assertEquals(between, atZoom(fetched, 14).isEmpty(), "only far columns read zoom 14");
                Set<String> missing = new TreeSet<>(read);
                missing.removeAll(fetched);
                assertEquals(Set.of(), missing, "tiles the landing reads that were not fetched ahead");
                assertEquals(alone, visitor.land());
                Set<String> late = visitor.asked();
                late.removeAll(fetched);
                assertEquals(Set.of(), late, "tiles still asked for by the landing");
                assertEquals(Map.of(), askedTwice(world));

                // The far levels' fetch, behind the landing, still brings theirs, and nothing again.
                visitor.earth.prepareFar(world.homeX, world.homeZ);
                assertFalse(atZoom(visitor.asked(), 14).isEmpty(), "the far fetch brings zoom 14");
                assertEquals(Map.of(), askedTwice(world));
                return null;
            });
            // And a far column that reads zoom 14 before the far fetch loads it itself.
            visit(home, world, chelsa, visitor -> {
                visitor.earth.farColumn(3, world.homeX >> 7, world.homeZ >> 7, new FarColumn());
                if (between) assertFalse(atZoom(visitor.asked(), 14).isEmpty(), "a far column loads its own zoom 14 tile");
                assertEquals(Map.of(), askedTwice(world));
                return null;
            });
        } finally {
            chelsa.stop(0);
        }
    }

    /**
     * A distance past the default adds an edge the landing does not wait for the data of: the fetch ahead asks for what it
     * asks at the default, and a stand-in out there loads its own, and is the one a generator with nothing read makes.
     */
    @Test void aFartherDistanceLeavesTheEdgesDataToItsStandIns() throws Exception {
        Home home = Home.TOWN;
        HttpServer chelsa = home.chelsa();
        int before = Far.detail();
        try (var world = home.world()) {
            int east = (world.homeX >> 12) + 40, south = world.homeZ >> 12;
            Far.detail(Far.DEFAULT_DETAIL);
            Set<String> usual = visit(home, world, chelsa, visitor -> {
                visitor.earth.preparePreview(world.homeX, world.homeZ, Far.BACKDROP_LEVEL);
                return visitor.asked();
            });
            assertFalse(usual.isEmpty());
            Far.detail(48);
            String alone = visit(home, world, chelsa, visitor -> standIn(visitor.earth, east, south));
            visit(home, world, chelsa, visitor -> {
                visitor.earth.preparePreview(world.homeX, world.homeZ, Far.BACKDROP_LEVEL);
                assertEquals(usual, visitor.asked(), "fetched ahead at a farther distance");
                assertEquals(alone, standIn(visitor.earth, east, south));
                return null;
            });
        } finally {
            Far.detail(before);
            chelsa.stop(0);
        }
    }

    /** What a stand-in of the coarsest level holds. */
    private static String standIn(EarthGenerator earth, int x, int z) {
        FarColumn out = new FarColumn();
        earth.farPreview(Far.MAX_LEVEL, x, z, out);
        long hash = 31L * out.bottom + java.util.Arrays.hashCode(out.drops);
        for (LevelChunkSection section : out.sections)
            for (int i = 0; i < 4096; i++) hash = hash * 31 + Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
        if (out.packet != null) {
            for (int row = 0; row < out.packet.height(); row++)
                for (int i = 0; i < 256; i++) hash = hash * 31 + Block.getId(out.packet.block(i & 15, row, i >> 4));
        }
        assertTrue(out.packet != null || !out.sections.isEmpty(), "an empty stand-in");
        return Long.toHexString(hash);
    }

    /** Behind a landing at a farther distance, the climate as far as the default distance is in before the rest is asked for. */
    @Test void theFarClimateIsFetchedNearestFirst() {
        double width = Far.width(Far.MAX_LEVEL), usual = (Far.DEFAULT_OUTER + 1) * width + 500;
        assertArrayEquals(new double[] {24000, usual, 98 * width + 500}, EarthGenerator.farClimateReaches(97, 500));
        assertArrayEquals(new double[] {24000, usual}, EarthGenerator.farClimateReaches(Far.DEFAULT_OUTER, 500));
        assertArrayEquals(new double[] {24000, 10 * width + 500}, EarthGenerator.farClimateReaches(9, 500));
    }

    /** The world's load and the first player's wait ask for the same home; a server spawn moved elsewhere is its own fetch. */
    @Test void aNewWorldsLoadAndItsFirstPlayerShareOneFetch() throws Exception {
        Home home = Home.TOWN;
        HttpServer chelsa = home.chelsa();
        var held = new java.util.concurrent.CountDownLatch(1);
        try (var world = home.world()) {
            world.terrariumGate = asked -> {
                try { return held.await(15, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { return false; }
            };
            visit(home, world, chelsa, visitor -> {
                EarthGenerator earth = visitor.earth;
                assertArrayEquals(new int[] {world.homeX, world.homeZ}, earth.arrival());
                try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                    var load = pool.submit(() -> CubicEvents.prepareStart(earth, earth.arrival()));
                    for (int i = 0; i < 2000 && earth.preparations.isEmpty() && !load.isDone(); i++) Thread.sleep(5);
                    assertEquals(1, earth.preparations.size(), "the load's fetch is under way");
                    var flight = earth.preparations.values().iterator().next();
                    var player = pool.submit(() -> CubicEvents.prepareStart(earth, earth.arrival()));
                    for (int i = 0; i < 1000 && flight.getNumberOfDependents() == 0; i++) Thread.sleep(5);
                    assertEquals(1, flight.getNumberOfDependents(), "the player waits for the load's fetch");
                    assertEquals(1, earth.preparations.size());
                    assertTrue(earth.preparations.keySet().iterator().next().awaited());
                    held.countDown();
                    load.get(60, java.util.concurrent.TimeUnit.SECONDS);
                    player.get(60, java.util.concurrent.TimeUnit.SECONDS);
                } finally { held.countDown(); }
                assertEquals(Set.of(), atZoom(visitor.asked(), 14));
                assertEquals(Map.of(), askedTwice(world));
                CubicEvents.prepareStart(earth, new int[] {world.homeX + 16, world.homeZ});
                assertFalse(atZoom(visitor.asked(), 14).isEmpty(), "a moved spawn has no far fetch behind it");
                return null;
            });
        } finally {
            held.countDown();
            chelsa.stop(0);
        }
    }

    /** {@code /earth preload} has no far fetch behind it: the far ground must be there with the server offline. */
    @Test void aPreloadedPlaceMakesALevelThreeColumnWithTheNetworkOff() throws Exception {
        Home home = Home.TOWN;
        HttpServer chelsa = home.chelsa();
        try (var world = home.world()) {
            for (boolean awaited : new boolean[] {false, true}) {
                Path kept = Files.createTempDirectory(disk, "preload");
                visit(home, world, chelsa, kept, true, visitor -> {
                    if (awaited) visitor.earth.prepareNear(world.homeX, world.homeZ, true);
                    else visitor.earth.prepareNear(world.homeX, world.homeZ);
                    assertEquals(awaited, atZoom(visitor.asked(), 14).isEmpty());
                    return null;
                });
                visit(home, world, chelsa, kept, false, visitor -> {
                    for (int dx = -1500; dx <= 1500; dx += 1500) for (int dz = -1500; dz <= 1500; dz += 1500) {
                        int cx = world.homeX + dx >> 7, cz = world.homeZ + dz >> 7;
                        if (awaited) assertThrows(MissingTerrainException.class, () -> visitor.earth.farColumn(3, cx, cz, new FarColumn()),
                                "a landing's own fetch leaves the far ground to the far fetch");
                        else visitor.earth.farColumn(3, cx, cz, new FarColumn());
                    }
                    assertEquals(Set.of(), visitor.asked());
                    return null;
                });
            }
        } finally {
            chelsa.stop(0);
        }
    }

    @Test void aLateTileOrOneThatFailsOnceLeavesTheSameLandingAndBlocks() throws Exception {
        Home home = Home.TOWN;
        HttpServer chelsa = home.chelsa();
        try (var world = home.world()) {
            // Of each zoom, a tile the landing itself reads.
            List<String> one = new ArrayList<>();
            String expected = visit(home, world, chelsa, visitor -> {
                String landed = visitor.land();
                for (int zoom : new int[] {11, 12, 13, 15}) atZoom(visitor.asked(), zoom).stream().findFirst().ifPresent(one::add);
                return landed;
            });
            assertEquals(4, one.size(), "a tile of each zoom read: " + one);
            for (String tile : one) {
                world.terrariumGate = asked -> {
                    if (asked.equals(tile)) {
                        try { Thread.sleep(700); }
                        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                    }
                    return true;
                };
                visit(home, world, chelsa, visitor -> {
                    visitor.earth.prepareNear(world.homeX, world.homeZ, true);
                    assertEquals(expected, visitor.land(), tile + " late");
                    assertEquals(Map.of(), askedTwice(world), tile + " late");
                    return null;
                });
                AtomicInteger refusals = new AtomicInteger();
                world.terrariumGate = asked -> !asked.equals(tile) || refusals.getAndIncrement() > 0;
                visit(home, world, chelsa, visitor -> {
                    visitor.earth.prepareNear(world.homeX, world.homeZ, true);
                    assertEquals(expected, visitor.land(), tile + " failed once");
                    assertEquals(Map.of(tile, 2), askedTwice(world), tile + " failed once");
                    return null;
                });
            }
        } finally {
            chelsa.stop(0);
        }
    }
}
