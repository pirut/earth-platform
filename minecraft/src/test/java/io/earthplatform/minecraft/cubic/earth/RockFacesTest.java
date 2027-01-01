package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Relief v3's granite faces and lava flows, and pale deserts without single blocks of red sand. */
class RockFacesTest {
    private static final Set<Block> PALE = Set.of(Blocks.DIORITE, Blocks.CALCITE), DARK = Set.of(Blocks.STONE, Blocks.DEEPSLATE);
    private static final double[] HALF_DOME = {37.7459, -119.5332}, FJORD = {62.117, 7.15}, DOLOMITES = {46.38, 12.05};

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    interface Use { void run(EarthShorelineTest.SyntheticWorld world, EarthGenerator earth) throws Exception; }

    /** Bare ground of a shape at a real place, with that place's rock and a made climate: tenths of a kelvin, and millimetres of rain. */
    private static void at(double[] place, int koppen, int kelvinTenths, int rain, DoubleBinaryOperator shape, Use use) throws Exception {
        at(place, koppen, kelvinTenths, 80, rain, shape, (dx, dz) -> WorldCoverSource.BARE, use);
    }

    private static void at(double[] place, int koppen, int kelvinTenths, int summer, int rain, DoubleBinaryOperator shape, java.util.function.IntBinaryOperator cover, Use use) throws Exception {
        var chelsa = EarthForestPlacementTest.chelsa(kelvinTenths, kelvinTenths + summer, 10 * rain, koppen);

        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, place[0], place[1], shape, cover);
             var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
            EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place[0], place[1]), world.tiles, world.cover, climate, null);
            earth.enableAlpineFaces();
            earth.data(null, true, true);
            earth.enableReliefV3();
            use.run(world, earth);
        } finally { chelsa.stop(0); }
    }

    private static Surface top(EarthShorelineTest.SyntheticWorld world, EarthGenerator earth, int dx, int dz, double metres, int steps, int voxel) {
        return earth.surface(world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + (int) metres, EarthGenerator.DRY, steps, voxel, null);
    }

    private static double share(Map<Block, Integer> seen, Set<Block> of) {
        return of.stream().mapToInt(b -> seen.getOrDefault(b, 0)).sum() / (double) seen.values().stream().mapToInt(i -> i).sum();
    }

    /** Half Dome's whole face was grey stone: pale granite with dark streaks down it, near and far, on Norway's gneiss too. */
    @Test void aGraniteFaceIsPaleWithDarkStreaksDownIt() throws Exception {
        for (double[] place : new double[][] {HALF_DOME, FJORD}) {
            DoubleBinaryOperator face = (dx, dz) -> 2600 - 2.5 * dx;
            at(place, ClimateSource.DFC, 2771, 1000, face, (world, earth) -> {
                for (int voxel : new int[] {1, 2, 4, 8}) {
                    Map<Block, Integer> seen = new HashMap<>();
                    int down = 0, along = 0, pairs = 0;
                    for (int dx = 0; dx < 240; dx += 8) for (int dz = -1200; dz < 1200; dz += 8) {
                        Surface s = top(world, earth, dx, dz, face.applyAsDouble(dx, dz), 12, voxel);
                        seen.merge(s.top().getBlock(), 1, Integer::sum);
                        assertTrue(s.under() == s.top() || s.under().is(Blocks.STONE), () -> s.top() + " over " + s.under());
                        pairs++;
                        if (DARK.contains(s.top().getBlock()) != DARK.contains(top(world, earth, dx + 24, dz, face.applyAsDouble(dx + 24, dz), 12, voxel).top().getBlock())) down++;
                        if (DARK.contains(s.top().getBlock()) != DARK.contains(top(world, earth, dx, dz + 24, face.applyAsDouble(dx, dz), 12, voxel).top().getBlock())) along++;
                    }
                    String said = place[0] + " voxel " + voxel + ": " + seen + ", turns down the face " + down + ", along it " + along + " of " + pairs;
                    System.out.println("granite face, " + said);
                    boolean granite = place == HALF_DOME;
                    assertTrue(share(seen, PALE) > (granite ? 0.6 : 0.4), said);
                    if (voxel <= 4) assertTrue(share(seen, DARK) > (voxel == 4 ? 0.03 : 0.08) && share(seen, DARK) < 0.4, said);
                    // Close by, ledges cross the streaks.
                    if (voxel <= 4) assertTrue(down < (voxel == 4 ? 0.7 : 0.85) * along, said);
                }
                // The pinned older rule keeps its stone.
                earth.enableReliefV2();
                Map<Block, Integer> old = new HashMap<>();
                for (int dx = 0; dx < 240; dx += 8) for (int dz = -400; dz < 400; dz += 8) old.merge(top(world, earth, dx, dz, face.applyAsDouble(dx, dz), 12, 1).under().getBlock(), 1, Integer::sum);
                assertEquals(Set.of(Blocks.STONE), old.keySet());
            });
        }
    }

    /** Streaks, scars and ledges stay where they are at every distance: coarser voxels only leave some out. */
    @Test void aGraniteFaceDoesNotChangeOnTheWayIn() {
        var noise = new net.minecraft.world.level.levelgen.synth.SimplexNoise(net.minecraft.util.RandomSource.create(9));
        MountainGround.Noise at = noise::getValue;
        for (int voxel : new int[] {2, 4, 8}) {
            int near = 0, far = 0, moved = 0;
            for (int x = -2000; x < 2000; x += 8) for (int z = -2000; z < 2000; z += 8) {
                boolean here = DARK.contains(MountainGround.graniteWall(at, x, z, 50, 9, 0.3, false, 1).getBlock());
                boolean there = DARK.contains(MountainGround.graniteWall(at, x, z, 50, 9, 0.3, false, voxel).getBlock());
                if (here) near++;
                if (there) far++;
                if (there && !here) moved++;
            }
            assertEquals(0, moved, "dark at voxel " + voxel + " alone");
            assertTrue(far > (voxel == 2 ? 0.8 : voxel == 4 ? 0.3 : 0.05) * near, "voxel " + voxel + ": " + far + " of " + near);
        }
    }

    /** What is no massive rock keeps its own wall: the Dolomites their limestone, slate and schist slopes and shale their grey. */
    @Test void otherRockIsNotTurnedIntoGranite() throws Exception {
        double[] shale = null;
        for (double lat = 45.25; shale == null && lat < 65; lat += 0.5) for (double lon = 5.25; shale == null && lon < 60; lon += 0.5)
            if (EarthMaps.get().rock(lat, lon) == EarthMaps.SILICICLASTIC) shale = new double[] {lat, lon};
        assertNotNull(shale);
        double[] clastic = shale;
        for (double[] place : new double[][] {DOLOMITES, clastic, FJORD}) {
            // Too gentle for gneiss to stand as a wall, where slate and schist slide.
            double rise = place == FJORD ? 0.8 : 2.5;
            at(place, ClimateSource.DFC, 2741, 1000, (dx, dz) -> 1800 - rise * dx, (world, earth) -> {
                Map<Block, Integer> seen = new HashMap<>();
                for (int dx = 0; dx < 200; dx += 8) for (int dz = -800; dz < 800; dz += 8)
                    seen.merge(top(world, earth, dx, dz, 1800 - rise * dx, 12, 1).top().getBlock(), 1, Integer::sum);
                System.out.println("no granite, " + place[0] + ": " + seen);
                assertFalse(seen.containsKey(Blocks.DEEPSLATE), seen.toString());
                if (place == DOLOMITES) assertTrue(share(seen, Set.of(Blocks.CALCITE)) > 0.3, seen.toString());
                else assertEquals(0, share(seen, PALE), seen.toString());
            });
        }
    }

    private static final DoubleBinaryOperator CONE = (dx, dz) -> 300 + Math.max(0, 3000 - 0.3 * Math.hypot(dx, dz));

    /** Flows are lobes: they run downhill for a good way, are wider lower down than at the top, and most ground has one or none, not a row of stripes. */
    @Test void lavaRunsInLongLobesThatWidenDownhill() {
        LavaFlows flows = new LavaFlows(1234L);
        LavaFlows.Heights cone = CONE::applyAsDouble;
        Map<Integer, double[]> ends = new HashMap<>();
        Map<Integer, Integer> columns = new HashMap<>();
        int covered = 0, all = 0;
        for (int x = -7000; x < 7000; x += 16) for (int z = -7000; z < 7000; z += 16) {
            double r = Math.hypot(x, z);
            if (r > 7000) continue;
            all++;
            LavaFlows.Over over = flows.over(cone, (a, b) -> 1, (a, b) -> 0, x, z, 1);
            if (over == null) continue;
            covered++;
            columns.merge(over.flow(), 1, Integer::sum);
            double[] e = ends.computeIfAbsent(over.flow(), k -> new double[] {1e9, 0, 0, 0});
            e[0] = Math.min(e[0], r);
            e[1] = Math.max(e[1], r);
        }
        assertTrue(covered > 0.25 * all && covered < 0.8 * all, covered + " of " + all);
        long longOnes = ends.values().stream().filter(e -> e[1] - e[0] > 1200).count();
        assertTrue(ends.size() > 60 && longOnes > 20, ends.size() + " flows, long " + longOnes);
        // Widths and lengths differ, or they would be painted stripes again.
        var sizes = columns.values().stream().sorted().toList();
        assertTrue(sizes.get(9 * sizes.size() / 10) > 4 * sizes.get(sizes.size() / 4), sizes.toString());
        // One flow by itself, on a plane: narrow at first, broad near its front, and round at its end.
        LavaFlows one = new LavaFlows(77L);
        LavaFlows.Heights plane = (x, z) -> -0.2 * x;
        int wider = 0, narrower = 0, round = 0, blunt = 0;
        Map<Integer, Map<Integer, Set<Integer>>> across = new HashMap<>();
        for (int x = 0; x < 6000; x += 16) for (int z = 0; z < 6000; z += 8) {
            LavaFlows.Over over = one.over(plane, (a, b) -> 1, (a, b) -> 0, x, z, 1);
            if (over != null) across.computeIfAbsent(over.flow(), k -> new java.util.TreeMap<>()).computeIfAbsent(x, k -> new HashSet<>()).add(z);
        }
        for (var flow : across.values()) {
            var rows = List.copyOf(flow.values());
            if (rows.size() < 40) continue;
            int top = rows.subList(2, 10).stream().mapToInt(Set::size).sum(), low = rows.subList(rows.size() - 14, rows.size() - 6).stream().mapToInt(Set::size).sum();
            if (low > top) wider++; else narrower++;
            // Not of those the square cuts off. A younger flow may lie over a front.
            if (((java.util.TreeMap<Integer, Set<Integer>>) flow).lastKey() > 5900) continue;
            if (rows.getLast().size() < 0.9 * rows.subList(rows.size() - 14, rows.size() - 6).stream().mapToInt(Set::size).max().orElseThrow() + 1) round++; else blunt++;
        }
        assertTrue(round > 5 * blunt && round > 5, "round fronts " + round + ", blunt " + blunt);
        assertTrue(wider > 3 * narrower && wider > 5, "wider below " + wider + ", narrower " + narrower);
    }

    /** One flow over a column whoever asks first, from whichever side, at every voxel that shows it. */
    @Test void aColumnHasOneFlowInAnyOrder() {
        LavaFlows.Heights cone = CONE::applyAsDouble, metres = (x, z) -> 1 + z * 1e-5;
        LavaFlows first = new LavaFlows(5L), second = new LavaFlows(5L);
        int n = 60;
        LavaFlows.Over[] a = new LavaFlows.Over[n * n], b = new LavaFlows.Over[n * n];
        for (int k = 0; k < n * n; k++) a[k] = first.over(cone, metres, (x, z) -> 0, k % n * 90 - 2700, k / n * 90 - 2700, 1);
        IntStream.range(0, n * n).parallel().map(k -> n * n - 1 - k).forEach(k -> b[k] = second.over(cone, metres, (x, z) -> 0, k % n * 90 - 2700, k / n * 90 - 2700, 1));
        int lava = 0;
        for (int k = 0; k < n * n; k++) {
            assertEquals(a[k], b[k]);
            LavaFlows.Over far = first.over(cone, metres, (x, z) -> 0, k % n * 90 - 2700, k / n * 90 - 2700, 8);
            if (a[k] == null) { assertSame(null, far); continue; }
            lava++;
        }
        assertTrue(lava > 500, "" + lava);
        // Level ground has no flows.
        for (int x = 0; x < 4000; x += 50) assertSame(null, new LavaFlows(5L).over((p, q) -> 0.02 * p, metres, (p, q) -> 0, x, 300, 1));
    }

    /** Etna's old flows are green lower down, where it is warm, and bare in the cold. */
    @Test void oldFlowsAreGreenWhereItIsWarm() {
        MountainGround.Noise noise = (x, z) -> Math.sin(x * 2.1) * Math.cos(z * 1.7);
        int[] moss = new int[3];
        for (int x = 0; x < 100; x++) for (int z = 0; z < 100; z++) {
            if (MountainGround.flow(noise, 9 * x, 9 * z, new LavaFlows.Over(0.95, 40, 1), true, 0.6, 1).is(Blocks.MOSS_BLOCK)) moss[0]++;
            if (MountainGround.flow(noise, 9 * x, 9 * z, new LavaFlows.Over(0.95, 40, 1), true, 0, 1).is(Blocks.MOSS_BLOCK)) moss[1]++;
            if (MountainGround.flow(noise, 9 * x, 9 * z, new LavaFlows.Over(0.2, 40, 1), true, 0.6, 1).is(Blocks.MOSS_BLOCK)) moss[2]++;
        }
        assertTrue(moss[0] > 2500 && moss[1] == 0 && moss[2] == 0, java.util.Arrays.toString(moss));
    }

    /** Etna's ground itself, near and far: lobes lie on plain basalt, and the oldest are green. The older rule had no green and mixed its rocks everywhere. */
    @Test void lavaFlowsLieOnEtna() throws Exception {
        DoubleBinaryOperator cone = (dx, dz) -> 300 + Math.max(0, 1800 - 0.3 * Math.hypot(dx, dz));
        at(new double[] {37.73, 15.0}, ClimateSource.CSA, 2951, 900, cone, (world, earth) -> {
            for (int voxel : new int[] {1, 4}) {
                List<Map<Block, Integer>> seen = List.of(new HashMap<>(), new HashMap<>());
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                    for (int dx = 1600; dx < 3600; dx += 20) for (int dz = -1000; dz < 1000; dz += 20)
                        seen.get(pass).merge(top(world, earth, dx, dz, cone.applyAsDouble(dx, dz), 0, voxel).top().getBlock(), 1, Integer::sum);
                }
                System.out.println("etna, voxel " + voxel + " v2 " + seen.get(0) + " v3 " + seen.get(1));
                assertFalse(seen.get(0).containsKey(Blocks.MOSS_BLOCK), seen.toString());
                assertTrue(share(seen.get(1), Set.of(Blocks.MOSS_BLOCK)) > 0.01 && share(seen.get(1), Set.of(Blocks.SMOOTH_BASALT)) > 0.3 && share(seen.get(1), Set.of(Blocks.BLACKSTONE, Blocks.TUFF)) > 0.1, seen.toString());
            }
        });
    }

    /** Giza's plateau was strewn with single blocks of red sand. Where the land is red it stays red. */
    @Test void paleDesertsHaveNoSpecksOfRedSand() throws Exception {
        for (double[] place : new double[][] {{29.976, 31.13}, {-24.75, 15.3}}) at(place, ClimateSource.BWH, 2951, 60, (dx, dz) -> 120 + 0.03 * dx, (world, earth) -> {
            double[] red = new double[2];
            for (int voxel : new int[] {1, 4}) for (int pass = 0; pass < 2; pass++) {
                if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                Map<Block, Integer> seen = new HashMap<>();
                for (int dx = -600; dx < 600; dx += 8) for (int dz = -600; dz < 600; dz += 8) seen.merge(top(world, earth, dx, dz, 120 + 0.03 * dx, 0, voxel).top().getBlock(), 1, Integer::sum);
                red[pass] = share(seen, Set.of(Blocks.RED_SAND));
                System.out.println("red sand, " + place[0] + " voxel " + voxel + (pass == 0 ? " v2 " : " v3 ") + seen);
                if (place[0] > 0) { if (pass == 0) assertTrue(red[0] > 0.01, seen.toString()); else assertEquals(0, red[1], seen.toString()); }
            }
            if (place[0] < 0) assertTrue(red[0] > 0.3 && red[1] > 0.8 * red[0], "red country " + red[0] + " " + red[1]);
        });
    }

    /** The survey draws the Cliffs of Moher as a slope over 130 m, gentle at its foot and rim, and grass grew on both. A slope that falls no steeper than a hill's keeps its grass, and so does a warm coast. */
    @Test void aCoolSeaCliffIsBareFromRimToFoot() throws Exception {
        for (int run : new int[] {130, 400}) for (int summer : new int[] {41, 120}) {
            DoubleBinaryOperator coast = (dx, dz) -> { double t = Math.clamp(dx / run, 0, 1); return 165 * t * t * (3 - 2 * t); };
            at(new double[] {52.97, -9.43}, ClimateSource.CFB, 2831, summer, 1500, coast, (dx, dz) -> dx < 0 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, (world, earth) -> {
                for (int voxel : new int[] {1, 2, 4, 8}) {
                    int[] rock = new int[2], all = new int[2];
                    for (int pass = 0; pass < 2; pass++) {
                        if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                        for (int dx = 20; dx < run - 20; dx += 2) for (int dz = -300; dz < 300; dz += 20) {
                            double y = coast.applyAsDouble(dx, dz);
                            if (y < 8) continue;
                            all[pass]++;
                            if (top(world, earth, dx, dz, y, 3, voxel).under().is(Blocks.STONE)) rock[pass]++;
                        }
                        // The meadow behind the rim stays.
                        if (pass == 1) assertTrue(top(world, earth, run + 60, 0, 165, 0, voxel).under().is(Blocks.DIRT));
                    }
                    String said = "sea cliff over " + run + " m, warmest quarter +" + summer / 10.0 + ", voxel " + voxel + ": rock v2 " + rock[0] + ", v3 " + rock[1] + " of " + all[0];
                    System.out.println(said);
                    if (run == 130 && summer == 41) assertTrue(rock[0] < 0.85 * all[0] && rock[1] > 0.95 * all[1], said); else assertTrue(rock[1] <= rock[0], said);
                }
            });
        }
    }

    /** Hetch Hetchy's brown patches were podzol, 30 blocks and more across, in the gaps of open pine woods on granite. */
    @Test void summerDryWoodsHaveNoSheetsOfPodzol() throws Exception {
        at(new double[] {37.956, -119.78}, ClimateSource.CSB, 2811, 90, 1100, (dx, dz) -> 400 + 0.15 * dx, (dx, dz) -> WorldCoverSource.TREE_COVER, (world, earth) -> {
            for (int voxel : new int[] {1, 2, 4}) {
                double[] stays = new double[2], share = new double[2];
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                    int podzol = 0, wide = 0, all = 0;
                    for (int dx = -500; dx < 500; dx += 5) for (int dz = -500; dz < 500; dz += 5, all++) {
                        if (!top(world, earth, dx, dz, 400 + 0.15 * dx, 0, voxel).top().is(Blocks.PODZOL)) continue;
                        podzol++;
                        if (top(world, earth, dx + 12, dz, 400 + 0.15 * (dx + 12), 0, voxel).top().is(Blocks.PODZOL)) wide++;
                    }
                    share[pass] = podzol / (double) all;
                    stays[pass] = wide / (double) podzol;
                }
                String said = "podzol voxel " + voxel + ": share v2 " + share[0] + ", v3 " + share[1] + ", still podzol 12 blocks on " + stays[0] + ", " + stays[1];
                System.out.println(said);
                assertTrue(share[0] > 0.1 && share[1] > 0.02 && share[1] < 0.4 * share[0] && stays[1] < 0.6 * stays[0], said);
            }
        });
    }
}
