package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Relief v3's lake ice: the rule at real lakes, and a generator's lakes and rivers on both sides of the line and right on it. */
class LakeIceTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** CHELSA's yearly and warmest-quarter means at each lake's surface, as the generator reads them. */
    @Test void lakesThatThawForAGoodPartOfTheYearAreOpen() {
        record Lake(String name, double year, double warmest, boolean frozen) {}
        for (Lake lake : List.of(new Lake("Lago Goillet", -2.12, 7.46, false), new Lake("Stellisee", -2.59, 7.01, false),
                new Lake("Lake Louise", -0.5, 10.6, false), new Lake("Tahoe", 8.1, 17.7, false), new Lake("Baikal", -0.65, 13.4, false),
                new Lake("Namtso", -1.3, 7.9, false), new Lake("Great Bear Lake", -7.1, 8.0, false), new Lake("Gokyo", -2.8, 5.1, false),
                new Lake("Tilicho", -4.2, 5.3, false), new Lake("Karakul", -5.5, 5.3, false), new Lake("Titicaca", 9.4, 10.1, false),
                new Lake("Imja Tsho", -4.8, 4.0, true), new Lake("Gurudongmar", -5.1, 3.2, true), new Lake("Lake Hazen", -16.3, 5.3, true),
                new Lake("Lake Taymyr", -15, 5, true), new Lake("Lake Vanda", -20, -8, true)))
            assertEquals(lake.frozen, LakeIce.margin(lake.year, lake.warmest) < 0, lake.name);
        // A mild year never freezes a lake, however cool its summer: an ocean coast's.
        assertTrue(LakeIce.margin(-1.9, 1) > 0);
    }

    private static final double HEIGHT = EarthForestPlacementTest.HEIGHT;
    private static final int LEVEL = EarthGenerator.SEA + (int) HEIGHT;

    private interface Use { void run(EarthGenerator earth, int x, int z) throws Exception; }

    /** A lake over all the country at the climate map's own height, with one climate there. */
    private static void lake(double year, double warmest, Use use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round(2731.5 + year * 10), (int) Math.round(2731.5 + warmest * 10), 8000, ClimateSource.ET);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> HEIGHT, (dx, dz) -> WorldCoverSource.WATER);
             var climate = climate(chelsa)) {
            use.run(new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(46, 8), world.tiles, world.cover, climate, null), world.homeX, world.homeZ);
        } finally { chelsa.stop(0); }
    }

    private static ClimateSource climate(HttpServer chelsa) throws Exception {
        return new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10));
    }

    private static boolean ice(EarthGenerator earth, int x, int z, int depth, int level, int voxel) {
        return earth.iced(earth.surface(x, z, level - depth, level, 0, voxel, null), x, z);
    }

    private static final int[] DEPTHS = {1, 5, 15, 30, 80, 200};

    private static long iced(EarthGenerator earth, int homeX, int homeZ) {
        return IntStream.range(0, 4 * 6 * 25).filter(k -> ice(earth, homeX + k / 24 % 5 * 61, homeZ + k / 120 * 61, DEPTHS[k / 4 % 6], LEVEL, 1 << 2 * (k % 4))).count();
    }

    @Test void depthAndDistanceMakeNoRingOfIce() throws Exception {
        lake(-2.15, 7.45, (earth, x, z) -> {
            // Goillet's climate. The older pins read it at the bed, so its shallows alone froze; they go on doing so.
            for (int relief = 1; relief <= 2; relief++) {
                if (relief == 2) earth.enableReliefV2();
                for (int depth : DEPTHS) for (int k = 0; k < 40; k++)
                    assertEquals(depth < 23, ice(earth, x + k * 61, z, depth, LEVEL, 1 << k % 5), "relief v" + relief + " over " + depth);
            }
            earth.enableReliefV3();
            assertEquals(0, iced(earth, x, z));
        });
        lake(-5.1, 3.2, (earth, x, z) -> { earth.enableReliefV3(); assertEquals(600, iced(earth, x, z), "Gurudongmar's climate, over beds of any depth"); });
    }

    /** The line lies at 4.35 °C for a year's mean of -2.95, so a lake at the map's own height is right on it. */
    @Test void iceBreaksUpIntoFloesAcrossTheLineAlikeNearAndFar() throws Exception {
        lake(-2.95, 4.35, (earth, homeX, homeZ) -> {
            earth.enableReliefV3();
            StringBuilder seen = new StringBuilder();
            int[] voxels = {1, 4, 16, 64};
            double[] before = {0, 0, 0, 0};
            double step = 0, apart = 0;
            for (int rise = -80; rise <= 80; rise += 10) {
                double[] share = new double[4];
                for (int k = 0; k < 4; k++) {
                    int voxel = voxels[k], level = LEVEL + rise, n = 90, wide = Math.max(41, voxel * 3);
                    share[k] = IntStream.range(0, n * n).parallel().filter(i -> ice(earth, homeX + (i % n - n / 2) * wide, homeZ + (i / n - n / 2) * wide, 9, level, voxel)).count() / (double) (n * n);
                    if (rise > -80) step = Math.max(step, Math.abs(share[k] - before[k]));
                    apart = Math.max(apart, Math.abs(share[k] - share[0]));
                    before[k] = share[k];
                }
                seen.append("ICE ").append(rise).append(" m ").append(java.util.Arrays.toString(share)).append('\n');
                if (rise == -80) for (double s : share) assertEquals(0, s);
                if (rise == 80) for (double s : share) assertEquals(1, s);
                if (rise == 0) for (double s : share) assertEquals(0.5, s, 0.06, "right on the line");
            }
            System.out.println(seen);
            assertTrue(step < 0.3 && apart < 0.08, "step " + step + " near and far apart " + apart + "\n" + seen);
        });
    }

    @Test void floesAreTensOfBlocksWideAndHideAStepInTheLevel() throws Exception {
        lake(-2.95, 4.35, (earth, homeX, homeZ) -> {
            earth.enableReliefV3();
            StringBuilder seen = new StringBuilder();
            int n = 700;
            for (int rise : new int[] {-20, 0, 20}) {
                boolean[] ice = new boolean[n * n];
                boolean[] higher = new boolean[n * n];
                IntStream.range(0, n * n).parallel().forEach(i -> {
                    ice[i] = ice(earth, homeX + i % n, homeZ + i / n, 9, LEVEL + rise, 1);
                    higher[i] = ice(earth, homeX + i % n, homeZ + i / n, 9, LEVEL + rise + 1, 1);
                });
                // Floe and lead lie over one bed in one biome: a floe's outline must not show in the water's colour or under it.
                for (int i = 0; i < 4000; i++) {
                    Surface s = earth.surface(homeX + i % 100 * 7, homeZ + i / 100 * 7, LEVEL + rise - 9, LEVEL + rise, 0, 1, null);
                    assertTrue(s.biome().value().getBaseTemperature() > 0.15, "no frozen biome among the floes");
                }
                int specks = 0, moved = 0, edges = 0;
                for (int i = 0; i < n * n; i++) {
                    if (ice[i] != higher[i]) moved++;
                    int x = i % n, z = i / n;
                    if (x == 0 || z == 0 || x == n - 1 || z == n - 1) continue;
                    if (ice[i] != ice[i + 1]) edges++;
                    if (ice[i] != ice[i + 1] && ice[i] != ice[i - 1] && ice[i] != ice[i + n] && ice[i] != ice[i - n]) specks++;
                }
                double run = (double) n * n / edges, part = (double) moved / n / n;
                seen.append("FLOES ").append(rise).append(" m, mean run ").append(run).append(" blocks, single blocks ").append(specks).append(", moved by a metre's step ").append(part).append('\n');
                assertTrue(run > 20 && run < 120 && specks == 0 && part < 0.04, seen::toString);
            }
            System.out.println(seen);
        });
    }

    @Test void aColumnAnswersAlikeInAnyOrderAndOnAnyThread() throws Exception {
        List<List<Boolean>> answers = new ArrayList<>();
        for (int seed = 0; seed < 3; seed++) {
            int shuffle = seed;
            lake(-2.95, 4.35, (earth, homeX, homeZ) -> {
                earth.enableReliefV3();
                List<Integer> order = new ArrayList<>(IntStream.range(0, 6000).boxed().toList());
                Collections.shuffle(order, new Random(shuffle));
                Boolean[] got = new Boolean[6000];
                (shuffle == 0 ? order.stream() : order.parallelStream()).forEach(k -> got[k] = ice(earth, homeX + k % 100 * 7, homeZ + k / 100 * 7, 1 + k % 40, LEVEL + k % 3, 1 << k % 7));
                answers.add(List.of(got));
            });
        }
        assertEquals(answers.get(0), answers.get(1));
        assertEquals(answers.get(0), answers.get(2));
        assertTrue(answers.get(0).contains(true) && answers.get(0).contains(false));
    }

    /** The surveyed Pirita in Estonia, under a climate that warms eastwards through the line; the country beside it is a lake. */
    @Test void aRiverOpensOnceWhereALakeBreaksUp() throws Exception {
        double latitude = 59.4354, longitude = 24.927;
        int row = (int) Math.floor((84 - latitude) * 120), column = (int) Math.floor((longitude + 180) * 120);
        short[] warming = new short[43200];
        // A tenth of a degree for each pixel, some 470 m.
        for (int c = 0; c < warming.length; c++) warming[c] = (short) (2732 + 46 + Math.clamp(c - column, -40, 40));
        Map<Integer, short[]> rows = new HashMap<>();
        for (int r = row - 20; r <= row + 20; r++) rows.put(r, warming);
        HttpServer chelsa = EarthForestPlacementTest.chelsa(2682, 2778, rows, 8000, ClimateSource.ET), empty = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        empty.createContext("/", exchange -> { exchange.sendResponseHeaders(404, -1); exchange.close(); });
        empty.start();
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude, (dx, dz) -> HEIGHT, (dx, dz) -> Math.floorMod(dz, 600) < 300 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND);
             var climate = climate(chelsa);
             var water = new SurfaceWaterSource(URI.create("http://127.0.0.1:" + empty.getAddress().getPort() + "/"), null, true, 8, 2, Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(latitude, longitude), world.tiles, world.cover, climate, null, new RiverMap(water, 16), null);
            earth.enableSurveyedRivers();
            earth.enableReliefV3();
            int[] river = new int[2], lake = new int[2];
            int lastIce = Integer.MIN_VALUE, firstOpen = Integer.MAX_VALUE, floes = 0;
            for (int dz = -2400; dz < 2400; dz += 3) for (int dx = -2400, was = -1; dx < 2400; dx += 3) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                boolean mapped = Math.floorMod(dz, 600) >= 10 && Math.floorMod(dz, 600) < 290, land = Math.floorMod(dz, 600) >= 310 && Math.floorMod(dz, 600) < 590;
                if (land && earth.cover(x, z, 1) == WorldCoverSource.WATER) {
                    boolean ice = ice(earth, x, z, 3, LEVEL, 1);
                    river[ice ? 1 : 0]++;
                    if (ice) lastIce = Math.max(lastIce, dx); else firstOpen = Math.min(firstOpen, dx);
                } else if (mapped && dz % 5 == 0) {
                    int ice = ice(earth, x, z, 3, LEVEL, 1) ? 1 : 0;
                    lake[ice]++;
                    if (was >= 0 && was != ice) floes++;
                    was = ice;
                }
            }
            String seen = "RIVER open and ice " + java.util.Arrays.toString(river) + ", last ice at " + lastIce + ", first open at " + firstOpen + "; lake " + java.util.Arrays.toString(lake) + ", changes " + floes;
            System.out.println(seen);
            assertTrue(river[0] > 100 && river[1] > 100 && lake[0] > 100 && lake[1] > 100, seen);
            assertTrue(lastIce - firstOpen < 10, seen);
            assertTrue(floes > 500, seen);
        } finally { chelsa.stop(0); empty.stop(0); }
    }

    @Test void openAlpineTurfIsGrassWithSmallTufts() throws Exception {
        var alpine = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 3, 9.5, 1600, ClimateSource.DFC);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 49.23, 20, (dx, dz) -> 1700, (dx, dz) -> WorldCoverSource.GRASSLAND)) {
            EarthGenerator earth = world.generator;
            int n = 256;
            double[][] share = new double[2][2];
            int[] longest = new int[2];
            for (int v3 = 0; v3 < 2; v3++) {
                if (v3 == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                for (int dz = 0; dz < n; dz++) for (int dx = 0, run = 0; dx < n; dx++) {
                    var top = top(earth, world, alpine, dx, dz, 1);
                    if (top.is(Blocks.MOSS_BLOCK)) share[v3][0] += 100.0 / n / n;
                    if (top.is(Blocks.PODZOL)) share[v3][1] += 100.0 / n / n;
                    run = top.is(Blocks.PODZOL) ? run + 1 : 0;
                    longest[v3] = Math.max(longest[v3], run);
                }
            }
            // Heath keeps its moss and peat, but no sheets of them.
            for (double part : share[1]) assertTrue(part > 0.5 && part < 9, "moss " + share[1][0] + "% peat " + share[1][1] + "%");
            assertTrue(share[1][0] + share[1][1] < 0.6 * (share[0][0] + share[0][1]));
            assertTrue(longest[1] <= 9 && longest[0] > 12, "widest peat " + longest[1] + " blocks, before " + longest[0]);
            for (int k = 0; k < 400; k++) assertTrue(top(earth, world, alpine, k % 20 * 64, k / 20 * 64, 4 << k % 5).is(Blocks.GRASS_BLOCK));
        }
    }

    private static net.minecraft.world.level.block.state.BlockState top(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, EarthGenerator.Local local, int dx, int dz, int voxel) {
        return earth.covered(WorldCoverSource.GRASSLAND, world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + 1700, local, 0.02, 99, 0, voxel).top();
    }
}
