package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.LocalServers;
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
            // Goillet's climate. The older pins, or none, read it at the bed, so its shallows alone froze; they go on doing so.
            for (int relief = 0; relief <= 2; relief++) {
                if (relief == 1) earth.enableReliefV1();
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
                // The experimental shore may make a bed anew: the floe stays.
                if (shuffle == 2) earth.enableShoreV2();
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

    /**
     * The surveyed Pirita in Estonia, under a climate that warms eastwards through the line. Along it the land cover has
     * water and grass in turn, so its cover changes between WATER and RIVER; a second world is all WATER.
     */
    @Test void aRiverBreaksUpAsALakeDoesWhicheverMapHasIt() throws Exception {
        double latitude = 59.4354, longitude = 24.927;
        int row = (int) Math.floor((84 - latitude) * 120), column = (int) Math.floor((longitude + 180) * 120);
        short[] warming = new short[43200];
        // A tenth of a degree for each pixel, some 470 m.
        for (int c = 0; c < warming.length; c++) warming[c] = (short) (2732 + 46 + Math.clamp(c - column, -40, 40));
        Map<Integer, short[]> rows = new HashMap<>();
        for (int r = row - 20; r <= row + 20; r++) rows.put(r, warming);
        HttpServer chelsa = EarthForestPlacementTest.chelsa(2682, 2778, rows, 8000, ClimateSource.ET), empty = LocalServers.create();
        empty.createContext("/", exchange -> { exchange.sendResponseHeaders(404, -1); exchange.close(); });
        empty.start();
        var settings = EarthSettings.at(latitude, longitude);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude, (dx, dz) -> HEIGHT, (dx, dz) -> Math.floorMod(dz, 600) < 300 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND);
             var all = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude, (dx, dz) -> HEIGHT, (dx, dz) -> WorldCoverSource.WATER);
             var climate = climate(chelsa);
             var water = new SurfaceWaterSource(URI.create("http://127.0.0.1:" + empty.getAddress().getPort() + "/"), null, true, 8, 2, Duration.ofSeconds(10))) {
            var river = new EarthGenerator(1234L, EarthShorelineTest.biomes, settings, world.tiles, world.cover, climate, null, new RiverMap(water, 16), null);
            river.enableSurveyedRivers();
            river.enableReliefV3();
            var lake = new EarthGenerator(1234L, EarthShorelineTest.biomes, settings, all.tiles, all.cover, climate, null);
            lake.enableReliefV3();
            var raw = EarthGenerator.class.getDeclaredMethod("rawCover", double.class, double.class, int.class);
            raw.setAccessible(true);
            // Columns by the cover they have and by ice.
            int[][] seen = new int[2][2];
            for (int dz = -2400; dz < 2400; dz += 3) for (int dx = -2400; dx < 2400; dx += 3) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                boolean mapped = Math.floorMod(dz, 600) < 300;
                if (mapped && (dz % 5 != 0 || dx % 5 != 0) || river.cover(x, z, 1) != WorldCoverSource.WATER) continue;
                boolean traced = (int) raw.invoke(river, (double) x, (double) z, 1) != WorldCoverSource.WATER;
                Surface here = river.surface(x, z, LEVEL - 3, LEVEL, 0, 1, null), there = lake.surface(x, z, LEVEL - 3, LEVEL, 0, 1, null);
                assertEquals(there, here, "the same water at " + dx + ", " + dz + (traced ? " in a river" : " in the land cover's water"));
                seen[traced ? 1 : 0][river.iced(here, x, z) ? 1 : 0]++;
            }
            String counts = java.util.Arrays.deepToString(seen);
            System.out.println("RIVER cover's and the river map's columns, open and ice: " + counts);
            for (int[] part : seen) assertTrue(part[0] > 100 && part[1] > 100, counts);

            // A biome is stored four blocks wide: the frozen river's, dark, must not reach open water anywhere in the band.
            int n = 1200, sheet = 0, open = 0;
            Surface[] made = new Surface[n * 300];
            boolean[] ice = new boolean[made.length];
            IntStream.range(0, made.length).parallel().forEach(k -> {
                int x = world.homeX + (k % n - n / 2) * 4, z = world.homeZ + (k / n - 150) * 4;
                made[k] = lake.surface(x, z, LEVEL - 3, LEVEL, 0, 1, null);
                ice[k] = lake.iced(made[k], x, z);
            });
            for (int k = 0; k < made.length; k++) {
                if (!ice[k]) open++;
                if (made[k].biome().value().getBaseTemperature() > 0.15) continue;
                sheet++;
                assertTrue((k % n == 0 || ice[k - 1]) && (k % n == n - 1 || ice[k + 1]) && (k < n || ice[k - n]) && (k + n >= made.length || ice[k + n]), "a sheet of ice against open water");
            }
            assertTrue(sheet > 1000 && open > 1000, "sheet " + sheet + ", open " + open);
        } finally { chelsa.stop(0); empty.stop(0); }
    }

    /** No lily pads or weed between floes, nor in water that is ice for most of the year. The older pins keep theirs. */
    @Test void plantsGrowInWaterWithAYearlyMeanAboveFreezing() throws Exception {
        for (double year : new double[] {-1.05, 1.05}) lake(year, 9.05, (earth, x, z) -> {
            assertEquals(LEVEL, earth.waterY(x, z));
            for (int relief = 0; relief < 4; relief++) {
                if (relief == 1) earth.enableReliefV1();
                if (relief == 2) earth.enableReliefV2();
                if (relief == 3) earth.enableReliefV3();
                Surface shallow = earth.surface(x, z, LEVEL - 2, LEVEL, 0, 1, null);
                assertEquals(relief < 3 || year > 0, earth.underwaterPlants(shallow, x, z), "relief " + relief + " at " + year);
            }
        });
    }

    /**
     * Where a column reads the climate, warped and frayed, to the last bit as in every world made so far: the formula is
     * written out here as it was. The grain is a whole number, so adding the parts in another order moves few columns by a
     * bit, near the map's origin most: the climate would hardly tell, and the sum is held by itself as well.
     */
    @Test void theFrayedClimateKeepsEveryBit() throws Exception {
        short[][] saw = new short[2][43200];
        for (int c = 0; c < 43200; c++) for (int k = 0; k < 2; k++) saw[k][c] = (short) (2732 + (c * 37 + k * 61) % 97);
        Map<Integer, short[]> rows = new HashMap<>();
        for (int r = 0; r < 20880; r++) rows.put(r, saw[r & 1]);
        HttpServer chelsa = EarthForestPlacementTest.chelsa(2732, 2832, rows, 8000, ClimateSource.ET);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> HEIGHT, (dx, dz) -> WorldCoverSource.GRASSLAND);
             var climate = climate(chelsa)) {
            var settings = EarthSettings.at(46, 8);
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, settings, world.tiles, world.cover, climate, null);
            var grid = new io.earthplatform.geography.globe.MercatorGrid(settings.metresPerBlock());
            var local = EarthGenerator.class.getDeclaredMethod("local", int.class, int.class, int.class);
            var grain = EarthGenerator.class.getDeclaredMethod("grain", int.class, int.class, long.class);
            var warps = new net.minecraft.world.level.levelgen.synth.SimplexNoise[2];
            local.setAccessible(true);
            grain.setAccessible(true);
            for (int k = 0; k < 2; k++) {
                var field = EarthGenerator.class.getDeclaredField(k == 0 ? "warpX" : "warpZ");
                field.setAccessible(true);
                warps[k] = (net.minecraft.world.level.levelgen.synth.SimplexNoise) field.get(earth);
            }
            var warpX = warps[0];
            var warpZ = warps[1];
            Random random = new Random(7);
            int turned = 0, reordered = 0;
            for (int k = 0; k < 200_000; k++) {
                int block = random.nextInt(2 << 6 + k % 19) - (1 << 6 + k % 19), rough = random.nextInt(3) - 1;
                double metres = random.nextDouble() * 892 - 446, perBlock = 0.3 + random.nextDouble() * 3;
                double old = block + 0.5 + metres * perBlock + rough * 3, other = block + 0.5 + (metres * perBlock + rough * 3);
                assertEquals(Double.doubleToLongBits(old), Double.doubleToLongBits(EarthGenerator.frayed(block, metres, perBlock, rough)));
                if (other != old) reordered++;
            }
            assertTrue(reordered > 50, "sums that tell the order: " + reordered);
            for (int k = 0; k < 6000; k++) {
                // Far out on the map, in strips, so that few of the climate's rows are read.
                double latitude = new double[] {-68, -41, -12, 3, 27, 52, 71, 80}[k * 8 / 6000];
                int x = (int) grid.blockX(new io.earthplatform.geography.GeoPoint(latitude, random.nextDouble() * 358 - 179));
                int z = (int) grid.blockZ(new io.earthplatform.geography.GeoPoint(latitude, 0)) + random.nextInt(500);
                double perBlock = 1 / grid.groundMetresPerBlock(x, z);
                double wx = x + 0.5 + (warpX.getValue(x / 900.0, z / 900.0) * 350 + warpX.getValue(x / 190.0 + 9.4, z / 190.0 - 3.8) * 80
                        + warpX.getValue(x / 37.0 - 5.2, z / 37.0 + 1.7) * 16) * perBlock + (int) grain.invoke(earth, x, z, 0x434C58L) * 3;
                double wz = z + 0.5 + (warpZ.getValue(x / 900.0, z / 900.0) * 350 + warpZ.getValue(x / 190.0 + 9.4, z / 190.0 - 3.8) * 80
                        + warpZ.getValue(x / 37.0 - 5.2, z / 37.0 + 1.7) * 16) * perBlock + (int) grain.invoke(earth, x, z, 0x434C5AL) * 3;
                var there = climate.at(grid.latitude(wz), grid.longitude(wx), 1000);
                var got = (EarthGenerator.Local) local.invoke(earth, x, z, EarthGenerator.SEA + 1000);
                assertEquals(Double.doubleToLongBits(there.warmestQuarter()), Double.doubleToLongBits(got.warmest()), "column " + x + ", " + z);
                assertEquals(Double.doubleToLongBits(there.meanTemperature()), Double.doubleToLongBits(got.temperature()));
                if (climate.at(grid.latitude(wz), grid.longitude(Math.nextUp(wx)), 1000).warmestQuarter() != there.warmestQuarter()) turned++;
            }
            assertTrue(turned > 1000, "columns whose climate tells one bit of their place: " + turned);
        } finally { chelsa.stop(0); }
    }

    /** Through each rule that lays open boreal ground: grassland, scrub, and a clearing above the tree line in a forest v2 world. */
    @Test void openAlpineTurfIsGrassWithSmallTufts() throws Exception {
        var alpine = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 3, 9.5, 1600, ClimateSource.DFC);
        turf(WorldCoverSource.GRASSLAND, alpine);
        turf(WorldCoverSource.SHRUBLAND, alpine);
        turf(WorldCoverSource.TREE_COVER, new EarthGenerator.Local(ClimateZone.TUNDRA, -6, 1.5, 1600, ClimateSource.ET));
    }

    private static void turf(int code, EarthGenerator.Local alpine) throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 49.23, 20, (dx, dz) -> 1700, (dx, dz) -> WorldCoverSource.GRASSLAND)) {
            EarthGenerator earth = world.generator;
            if (code == WorldCoverSource.TREE_COVER) earth.enableForestV2();
            int n = 256;
            double[][] share = new double[2][2];
            int[] longest = new int[2];
            for (int v3 = 0; v3 < 2; v3++) {
                if (v3 == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                for (int dz = 0; dz < n; dz++) for (int dx = 0, run = 0; dx < n; dx++) {
                    var top = top(earth, world, code, alpine, dx, dz, 1);
                    if (top.is(Blocks.MOSS_BLOCK)) share[v3][0] += 100.0 / n / n;
                    if (top.is(Blocks.PODZOL)) share[v3][1] += 100.0 / n / n;
                    run = top.is(Blocks.PODZOL) ? run + 1 : 0;
                    longest[v3] = Math.max(longest[v3], run);
                }
            }
            String seen = "TURF " + code + " before and now, moss and peat " + java.util.Arrays.deepToString(share) + ", widest peat " + java.util.Arrays.toString(longest);
            System.out.println(seen);
            // Heath keeps its moss and peat, but no sheets of them.
            for (double part : share[1]) assertTrue(part > 0.5 && part < 9, seen);
            assertTrue(share[1][0] + share[1][1] < 0.6 * (share[0][0] + share[0][1]), seen);
            assertTrue(longest[1] <= 9 && longest[0] > 12, seen);
            for (int k = 0; k < 400; k++) {
                var top = top(earth, world, code, alpine, k % 20 * 64, k / 20 * 64, 4 << k % 5);
                // Scrub has bare earth of its own.
                assertTrue(top.is(Blocks.GRASS_BLOCK) || code == WorldCoverSource.SHRUBLAND && top.is(Blocks.COARSE_DIRT), top::toString);
            }
        }
    }

    private static net.minecraft.world.level.block.state.BlockState top(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, int code, EarthGenerator.Local local, int dx, int dz, int voxel) {
        return earth.covered(code, world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + 1700, local, 0.02, 99, 0, voxel).top();
    }
}
