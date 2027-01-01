package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What relief v3 paints dry country with: one plateau cut by one valley, laid at real places, looked at close by and at three far levels. */
class DryGroundTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static final int SEA = EarthGenerator.SEA;

    /** A plateau at 1,400 m and a valley across it with sides of 30 degrees and a floor 400 m wide that dips 40 m to its middle. */
    private static double valley(double dx, double dz) {
        double out = Math.abs(dz);
        return out < 200 ? 800 - 40 * Math.cos(out / 200 * Math.PI / 2) : Math.min(1400, 800 + (out - 200) * 0.58);
    }

    private static void desert(double[] at, CanyonBedsTest.Use use) throws Exception { CanyonBedsTest.worlds(at, DryGroundTest::valley, ClimateSource.BWH, 23, 32, 100, WorldCoverSource.BARE, use); }

    private static boolean orange(BlockState s) { return s.is(Blocks.RED_SAND) || s.is(Blocks.RED_SANDSTONE) || s.is(Blocks.ORANGE_TERRACOTTA) || s.is(Blocks.RED_TERRACOTTA); }

    private static boolean reddish(BlockState s) { return orange(s) || s.is(Blocks.TERRACOTTA) || s.is(Blocks.GRANITE); }

    private static boolean sand(BlockState s) { return s.is(Blocks.SAND) || s.is(Blocks.RED_SAND); }

    /** The share of a strip's ground with a top of some kind, from {@code from} to {@code to} blocks south of the valley's middle, in voxels of {@code 1 << level}. */
    private static double share(EarthGenerator earth, int x, int z, int from, int to, int level, Predicate<BlockState> kind) { return seen(earth, x, z, from, to, level).entrySet().stream().filter(e -> kind.test(e.getKey())).mapToDouble(Map.Entry::getValue).sum(); }

    private static Map<BlockState, Double> seen(EarthGenerator earth, int x, int z, int from, int to, int level) {
        var seen = new HashMap<BlockState, Double>();
        int n = 1500, voxel = 1 << level;
        for (int k = 0; k < n; k++) {
            int bx = Math.floorDiv(x - 700 + k * 389 % 1400, voxel) * voxel + voxel / 2, bz = Math.floorDiv(z + from + k * 97 % (to - from), voxel) * voxel + voxel / 2;
            seen.merge(earth.surface(bx, bz, earth.surfaceY(bx, bz), Integer.MIN_VALUE, 4, voxel, null).top(), 1.0 / n, Double::sum);
        }
        return seen;
    }

    private static final Map<String, double[]> NOT_RED = Map.of("Hoover Dam", new double[] {35.995, -114.80}, "Death Valley", new double[] {36.45, -116.87}, "Atacama coast", new double[] {-24.5, -70.3},
            "Atacama core", new double[] {-24.0, -69.3}, "Socotra", new double[] {12.50, 53.98}, "Jebel Shams", new double[] {23.24, 57.26}, "Masada", new double[] {31.32, 35.35},
            "St Catherine", new double[] {28.54, 33.95}, "Fuerteventura", new double[] {28.35, -14.05}, "Guadalupe", new double[] {29.03, -118.28});

    /** Layered country was found by its climate and shape alone, and all of it got the red canyons of the American Southwest. */
    @Test void rockThatIsNotRedHasNoRedGround() throws Exception {
        for (var place : NOT_RED.entrySet()) desert(place.getValue(), (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double orange = share(v3, x, z, -1200, 1200, level, DryGroundTest::orange);
                assertTrue(orange < 0.02, place.getKey() + " level " + level + ": " + orange + " " + seen(v3, x, z, -1200, 1200, level));
            }
        });
    }

    @Test void redRockStaysRed() throws Exception {
        for (double[] at : List.of(new double[] {36.10, -112.10}, new double[] {37.25, -112.95}, new double[] {29.57, 35.42}, new double[] {26.62, 37.93})) desert(at, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double red = share(v3, x, z, 260, 1100, level, DryGroundTest::reddish);
                assertTrue(red > 0.5, at[0] + ", " + at[1] + " level " + level + ": " + red + " " + seen(v3, x, z, 260, 1100, level));
            }
        });
    }

    /** Pale sand lay in patches with hard edges on every slope. It gathers on the valley floor, between grit, and as red as the rock. */
    @Test void sandLiesInHollowsAndNotOnSlopes() throws Exception {
        for (var at : List.of(new double[] {12.50, 53.98}, new double[] {36.10, -112.10}, new double[] {23.24, 57.26})) desert(at, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double slope = share(v3, x, z, 300, 1000, level, DryGroundTest::sand), floor = share(v3, x, z, -60, 60, level, s -> sand(s) || s.is(Blocks.WHITE_TERRACOTTA));
                assertTrue(slope < 0.01, at[0] + " level " + level + " slope " + slope);
                assertTrue(floor > 0.12 && floor < 0.85, at[0] + " level " + level + " floor " + floor);
            }
        });
    }

    /**
     * What a place is painted with does not change with the distance it is seen from. Drifts and streaks too small for the voxels of the third level
     * give way there to the ground they lie on: it may have less of them, but it is about as bright and has nothing on it that is not there close by.
     */
    @Test void nearAndFarHaveTheSameColours() throws Exception {
        for (var place : NOT_RED.entrySet()) desert(place.getValue(), (v2, v3, x, z) -> {
            var near = seen(v3, x, z, -1200, 1200, 0);
            for (int level = 1; level <= 3; level++) {
                var far = seen(v3, x, z, -1200, 1200, level);
                double apart = 0;
                for (BlockState s : near.keySet()) apart += Math.abs(near.get(s) - far.getOrDefault(s, 0.0));
                for (BlockState s : far.keySet()) if (!near.containsKey(s)) apart += far.get(s);
                double strange = far.entrySet().stream().filter(e -> near.getOrDefault(e.getKey(), 0.0) < 0.01).mapToDouble(Map.Entry::getValue).sum();
                String seen = place.getKey() + " level " + level + ": " + near + " " + far;
                assertTrue(level == 3 || apart / 2 < 0.12, apart / 2 + " " + seen);
                assertTrue(strange < 0.02, strange + " " + seen);
                assertEquals(bright(near), bright(far), 7, seen);
            }
        });
    }

    private static double bright(Map<BlockState, Double> seen) { return seen.entrySet().stream().mapToDouble(e -> e.getValue() * DryGroundRulesTest.bright(e.getKey())).sum(); }

    /** Only what the ground is made of is new, never its height. */
    @Test void theGroundKeepsItsShape() throws Exception {
        desert(NOT_RED.get("Hoover Dam"), (v2, v3, x, z) -> {
            for (int d = -1500; d < 1500; d += 7) assertEquals(v2.surfaceY(x + d / 3, z + d), v3.surfaceY(x + d / 3, z + d), "at " + d);
        });
    }

    /** The Namib's dunes are sand on their steepest faces too. */
    @Test void aDuneHasNoRockHoweverSteep() throws Exception {
        for (double rise : new double[] {0.5, 0.73, 1.2}) CanyonBedsTest.worlds(new double[] {-24.73, 15.47}, (dx, dz) -> 900 + dx * rise, ClimateSource.BWH, 30, 33, 45, WorldCoverSource.BARE, (v2, v3, x, z) ->
            assertEquals(1, share(v3, x, z, -300, 300, 0, s -> s.is(Blocks.RED_SAND)), 1e-9, "rise " + rise));
    }

    /** A world without the rock maps goes by the regions it always went by. */
    @Test void aWorldWithoutTheMapsStillHasItsOutback() throws Exception {
        var chelsa = EarthForestPlacementTest.chelsa(2962, 3052, 1000, ClimateSource.BWH);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -25.2, 131.0, (dx, dz) -> 600, (dx, dz) -> WorldCoverSource.SHRUBLAND);
             var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(-25.2, 131.0), world.tiles, world.cover, climate, null);
            earth.data(null, false, false);
            earth.enableReliefV3();
            assertTrue(share(earth, world.homeX, world.homeZ, -1200, 1200, 0, s -> s.is(Blocks.RED_SAND)) > 0.5, () -> seen(earth, world.homeX, world.homeZ, -1200, 1200, 0).toString());
        } finally { chelsa.stop(0); }
    }
}
