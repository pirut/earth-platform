package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.GlobeForTests;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.MapterhornElevation;
import io.earthplatform.geography.globe.MapterhornElevationTest;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicEvents;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a landing on Husum's coast reads from Mapterhorn comes with the fetch before it, each file once, and changes nothing in it. */
class EarthMapterhornArrivalTest {
    private static final double LAT = 54.47, LON = 9.05;
    @TempDir Path disk;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** The survey's height so many degrees east of the place: water read at 2 m, a quay and ground rising from it. */
    private static double survey(double east) { return east < -.006 ? 2 : east < 0 ? 3 : 3 + east * 1500; }

    private String land(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world) throws Exception {
        var landing = CubicEvents.class.getDeclaredMethod("landing", CubeGenerator.class, int[].class, int.class, boolean.class);
        landing.setAccessible(true);
        int[] spot = (int[]) landing.invoke(null, earth, new int[] {world.homeX, world.homeZ}, 2048, true);
        int ground = Math.max(earth.surfaceY(spot[0], spot[1]), earth.waterY(spot[0], spot[1]));
        long hash = 7;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            LevelChunkSection cube = earth.generate((spot[0] >> 4) + dx, (ground >> 4) + dy, (spot[1] >> 4) + dz);
            for (int i = 0; i < 4096; i++) hash = hash * 31 + (cube == null ? 0 : Block.getId(cube.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
        }
        return spot[0] + "," + spot[1] + " at " + ground + ": " + Long.toHexString(hash);
    }

    @Test void aLandingsSurveyIsFetchedAheadAndOnce() throws Exception {
        Map<String, AtomicInteger> asked = new ConcurrentHashMap<>();
        Map<String, byte[]> made = new ConcurrentHashMap<>();
        HttpServer server = LocalServers.create();
        try (var threads = Executors.newFixedThreadPool(4)) {
            server.setExecutor(threads);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                asked.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
                String[] at = path.split("[/.]");
                double across = 360.0 / (1 << Integer.parseInt(at[1])), west = Integer.parseInt(at[2]) * across - 180 - LON;
                // The heights depend on longitude alone, so a column of tiles shares its bytes.
                byte[] body = made.computeIfAbsent(at[1] + "/" + at[2], key -> MapterhornElevationTest.webp((i, j) -> survey(west + (i + .5) / 512 * across)));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            String[] landed = new String[2];
            Set<String> read = new TreeSet<>();
            for (int visit = 0; visit < 2; visit++) {
                asked.clear();
                // The composite: a bed at -8 m, and the same land some metres too high.
                try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, LAT, LON,
                            (dx, dz) -> dx < -400 ? -8 : 12 + Math.max(0, dx) / 45, (dx, dz) -> dx < -400 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND);
                     var layer = new MapterhornElevation(base, world.cover::certainCode, disk.resolve("survey" + visit), true, 32, 8, Duration.ofSeconds(20))) {
                    TerrariumTileSource tiles = TerrariumTileSource.overlay(world.tiles, layer);
                    var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(LAT, LON), tiles, world.cover, null, null, null,
                            new BareEarth(tiles, world.cover, disk.resolve("ground" + visit)));
                    if (visit == 0) {
                        landed[0] = land(earth, world);
                        read.addAll(asked.keySet());
                        assertTrue(earth.credits().contains(MapterhornElevation.CREDIT));
                    } else {
                        earth.prepareNear(world.homeX, world.homeZ);
                        Set<String> late = new TreeSet<>(read);
                        late.removeAll(asked.keySet());
                        assertEquals(Set.of(), late, "read by the landing, not fetched ahead");
                        Set<String> ahead = Set.copyOf(asked.keySet());
                        landed[1] = land(earth, world);
                        late = new TreeSet<>(asked.keySet());
                        late.removeAll(ahead);
                        assertEquals(Set.of(), late, "still asked for by the landing");
                    }
                    GlobeForTests.settle();
                    // A read that failed is asked for again, as it should be: a busy machine may have no room for one tile's heights
                    // just then. So whole answers are counted, not requests, and one more is allowed for each failed read only.
                    var reads = layer.stats();
                    assertTrue(reads.downloads() <= asked.size() + reads.failures(), () -> "fetched twice: " + reads + " for " + asked);
                }
            }
            assertFalse(read.isEmpty());
            assertEquals(landed[0], landed[1]);
        } finally { server.stop(0); }
    }
}
