package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicEvents;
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

/**
 * What a travel fetches before the player lands: every elevation tile the landing reads, none twice, none that only
 * far columns read; and the same landing and blocks when nothing was fetched ahead, a tile is late, or one fails once.
 */
class EarthArrivalFetchTest {
    private static final double LAT = 50.3, LON = 9.3;
    @TempDir Path disk;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** Hills with a town on the landing and one six kilometres east, a lake, and forest. */
    private static EarthShorelineTest.SyntheticWorld world() throws Exception {
        return new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, LAT, LON,
                (dx, dz) -> 200 + 40 * Math.sin(dx / 900) * Math.cos(dz / 700) + 6 * Math.sin(dx / 60) * Math.sin(dz / 45),
                (dx, dz) -> Math.hypot(dx - 1500, dz) < 400 ? WorldCoverSource.WATER
                        : Math.hypot(dx, dz) < 900 || Math.hypot(dx - 6000, dz) < 900 ? WorldCoverSource.BUILT_UP
                        : dz < -1200 ? WorldCoverSource.TREE_COVER : WorldCoverSource.GRASSLAND);
    }

    /**
     * A generator of its own on the world's server, with nothing read yet. What it reads stays on its own disk cache and
     * little of it in memory: the whole suite shares one small heap.
     */
    private static final class Visitor implements AutoCloseable {
        final EarthShorelineTest.SyntheticWorld world;
        final TerrariumTileSource tiles;
        final WorldCoverSource cover;
        final ClimateSource climate;
        final EarthGenerator earth;

        Visitor(EarthShorelineTest.SyntheticWorld world, HttpServer chelsa, Path disk) throws Exception {
            this.world = world;
            tiles = new TerrariumTileSource(world.terrariumBase, disk.resolve("tiles"), true, 32, 8, Duration.ofSeconds(20));
            cover = new WorldCoverSource(world.coverBase, disk.resolve("cover"), true, 8, 2, Duration.ofSeconds(20));
            climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), disk.resolve("climate"), true, 32, 4, Duration.ofSeconds(20));
            earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(LAT, LON), tiles, cover, climate, null, null,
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
            tiles.close();
            cover.close();
            climate.close();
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

    private <T> T visit(EarthShorelineTest.SyntheticWorld world, HttpServer chelsa, Visit<T> visit) throws Exception {
        try (var visitor = new Visitor(world, chelsa, Files.createTempDirectory(disk, "visit"))) { return visit.of(visitor); }
    }

    @Test void theFetchBeforeALandingHasEveryTileItReadsOnceAndNoneOfTheFarColumnsOwn() throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa(2832, 2912, 22000, ClimateSource.CFB);
        try (var world = world()) {
            Set<String> read = new TreeSet<>();
            String alone = visit(world, chelsa, visitor -> {
                String landed = visitor.land();
                read.addAll(visitor.asked());
                return landed;
            });
            assertFalse(read.isEmpty());
            assertEquals(Set.of(), atZoom(read, 14), "a landing reads no tile of the zoom left to the far columns");
            visit(world, chelsa, visitor -> {
                visitor.earth.prepareNear(world.homeX, world.homeZ);
                Set<String> fetched = visitor.asked();
                assertEquals(Set.of(), atZoom(fetched, 14), "only far columns read zoom 14");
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
            visit(world, chelsa, visitor -> {
                visitor.earth.farColumn(3, world.homeX >> 7, world.homeZ >> 7, new FarColumn());
                assertFalse(atZoom(visitor.asked(), 14).isEmpty(), "a far column loads its own zoom 14 tile");
                assertEquals(Map.of(), askedTwice(world));
                return null;
            });
        } finally {
            chelsa.stop(0);
        }
    }

    @Test void aLateTileOrOneThatFailsOnceLeavesTheSameLandingAndBlocks() throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa(2832, 2912, 22000, ClimateSource.CFB);
        try (var world = world()) {
            List<String> one = new ArrayList<>();
            String expected = visit(world, chelsa, visitor -> {
                visitor.earth.prepareNear(world.homeX, world.homeZ);
                String landed = visitor.land();
                for (int zoom : new int[] {11, 12, 13, 15}) atZoom(visitor.asked(), zoom).stream().findFirst().ifPresent(one::add);
                return landed;
            });
            assertEquals(4, one.size(), "a tile of each zoom fetched: " + one);
            for (String tile : one) {
                world.terrariumGate = asked -> {
                    if (asked.equals(tile)) {
                        try { Thread.sleep(700); }
                        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                    }
                    return true;
                };
                visit(world, chelsa, visitor -> {
                    visitor.earth.prepareNear(world.homeX, world.homeZ);
                    assertEquals(expected, visitor.land(), tile + " late");
                    assertEquals(Map.of(), askedTwice(world), tile + " late");
                    return null;
                });
                AtomicInteger refusals = new AtomicInteger();
                world.terrariumGate = asked -> !asked.equals(tile) || refusals.getAndIncrement() > 0;
                visit(world, chelsa, visitor -> {
                    visitor.earth.prepareNear(world.homeX, world.homeZ);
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
