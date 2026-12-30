package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Relief v3's lake ice: the rule at real lakes, one answer over a whole lake, and a generator's lakes at every depth and distance. */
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

    /** A climate that grows colder to the east through the line, so the columns of a wide lake would not agree. */
    private static final LakeIce.Climate SLOPING = (x, z) -> new double[] {-6 - x / 10000.0, 4.8 - x / 10000.0};

    private static boolean oneAnswer(LakeIce.Water water, List<int[]> columns, double metres) {
        LakeIce first = new LakeIce(water, SLOPING);
        double answer = first.margin(columns.get(0)[0], columns.get(0)[1], metres);
        List<int[]> shuffled = new ArrayList<>(columns);
        for (int seed = 0; seed < 3; seed++) {
            Collections.shuffle(shuffled, new Random(seed));
            LakeIce ice = new LakeIce(water, SLOPING);
            // The answer must not lean on who came first, nor on which threads did.
            assertTrue(shuffled.parallelStream().allMatch(at -> ice.margin(at[0], at[1], metres) == answer));
        }
        return answer < 0;
    }

    private static List<int[]> columns(LakeIce.Water water, int x0, int x1, int z0, int z1, int step) {
        List<int[]> found = new ArrayList<>();
        for (int z = z0; z < z1; z += step) for (int x = x0; x < x1; x += step) if (water.at(x, z, 1)) found.add(new int[] {x, z});
        return found;
    }

    @Test void aLakeIsAllIceOrAllOpen() {
        // Two arms round a spit, 5 km long; and one 20 km long, too large for the fine cells.
        LakeIce.Water arms = (x, z, cell) -> x > -2500 && x < 2500 && Math.abs(z) < 400 && !(x > -2000 && Math.abs(z) < 60);
        LakeIce.Water broad = (x, z, cell) -> x * (double) x / (10000.0 * 10000) + z * (double) z / (2500.0 * 2500) < 1;
        for (LakeIce.Water water : List.of(arms, broad)) {
            int half = water == arms ? 2600 : 10100, step = water == arms ? 19 : 101;
            List<int[]> columns = columns(water, -half, half, -2600, 2600, step);
            assertTrue(columns.size() > 2000);
            assertTrue(columns.stream().anyMatch(at -> own(at) < 0) && columns.stream().anyMatch(at -> own(at) > 0), "its columns alone would split it");
            assertFalse(oneAnswer(water, columns, 0));
            // The same water higher up is colder, and all of it freezes.
            assertTrue(oneAnswer(water, columns, 60));
        }
    }

    private static double own(int[] at) { double[] c = SLOPING.at(at[0], at[1]); return LakeIce.margin(c[0], c[1]); }

    @Test void eachLakeAnswersForItselfAndWaterWithoutCellsStillAnswers() {
        LakeIce.Water two = (x, z, cell) -> Math.abs(z) < 200 && (x > -4000 && x < -3000 || x > 3000 && x < 4000);
        LakeIce ice = new LakeIce(two, SLOPING);
        assertTrue(ice.margin(-3500, 0, 0) > 0);
        assertTrue(ice.margin(3500, 0, 0) < 0);
        // A tarn in no cell, and water without an end, take the climate of the country round them.
        LakeIce none = new LakeIce((x, z, cell) -> false, SLOPING), sea = new LakeIce((x, z, cell) -> true, SLOPING);
        assertEquals(none.margin(100, 100, 0), none.margin(140, 90, 0));
        assertEquals(none.margin(100, 100, 0), sea.margin(100, 100, 0));
        assertTrue(Double.isNaN(new LakeIce(two, (x, z) -> null).margin(3500, 0, 0)));
    }

    /** A lake over all the country at the climate map's own height, with a climate there. */
    private static void lake(double year, double warmest, java.util.function.Consumer<EarthGenerator> use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round(2731.5 + year * 10), (int) Math.round(2731.5 + warmest * 10), 8000, ClimateSource.ET);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> EarthForestPlacementTest.HEIGHT, (dx, dz) -> WorldCoverSource.WATER);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            use.accept(new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(46, 8), world.tiles, world.cover, climate, null));
        } finally { chelsa.stop(0); }
    }

    private static long iced(EarthGenerator earth) {
        int[] home = earth.block(46, 8);
        int level = EarthGenerator.SEA + (int) EarthForestPlacementTest.HEIGHT;
        return IntStream.range(0, 4 * 6 * 25).filter(k -> {
            int voxel = 1 << 2 * (k % 4), depth = new int[] {1, 5, 15, 30, 80, 200}[k / 4 % 6], x = home[0] + k / 24 % 5 * 61, z = home[1] + k / 120 * 61;
            Surface s = earth.surface(x, z, level - depth, level, 0, voxel, null);
            return earth.iced(s, x, z);
        }).count();
    }

    @Test void depthAndDistanceDoNotChangeTheIce() throws Exception {
        lake(-2.2, 7.4, earth -> {
            // Goillet's climate. Relief v2 reads it at the bed, so its shallows alone froze.
            earth.enableReliefV2();
            long before = iced(earth);
            assertTrue(before > 0 && before < 600, "v2 iced " + before);
            earth.enableReliefV3();
            assertEquals(0, iced(earth));
        });
        lake(-16, 5.2, earth -> { earth.enableReliefV3(); assertEquals(600, iced(earth), "Hazen's climate, over beds of any depth"); });
        // Right at the line the columns' own climate frays; the lake still has one answer.
        lake(-5, 4.6, earth -> { earth.enableReliefV3(); long iced = iced(earth); assertTrue(iced == 0 || iced == 600, "iced " + iced); });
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
            for (int k = 0; k < 400; k++) assertTrue(top(earth, world, alpine, k % 20 * 64, k / 20 * 64, 16).is(Blocks.GRASS_BLOCK));
        }
    }

    private static net.minecraft.world.level.block.state.BlockState top(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, EarthGenerator.Local local, int dx, int dz, int voxel) {
        return earth.covered(WorldCoverSource.GRASSLAND, world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + 1700, local, 0.02, 99, 0, voxel).top();
    }
}
