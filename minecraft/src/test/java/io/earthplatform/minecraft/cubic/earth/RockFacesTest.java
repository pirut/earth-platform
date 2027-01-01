package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleBinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    /** Real ground from afar, and the quick stand-ins drawn before it: black flows on Hawaii gave way to plain grey rock, and the two did not match. */
    @Test void volcanoesKeepTheirColourFromAfar() throws Exception {
        DoubleBinaryOperator cone = (dx, dz) -> 300 + Math.max(0, 2100 - 0.25 * Math.hypot(dx, dz));
        // Lava is weathered on a listed volcano such as Etna, and fresh on other warm basalt.
        for (boolean young : new boolean[] {true, false}) at(young ? lava(5400) : new double[] {37.73, 15.0}, ClimateSource.CSA, 2951, 500, cone, (world, earth) -> {
            double near = 0;
            // What the list of volcanoes calls Etna is narrower.
            int reach = young ? 5600 : 3200;
            for (int level : new int[] {0, 5, 6, 7, 8}) {
                Map<Block, Integer> seen = new HashMap<>();
                Map<List<Integer>, Block> full = new HashMap<>();
                for (int dx = -reach; dx < reach; dx += reach / 40) for (int dz = -reach; dz < reach; dz += reach / 40) {
                    Surface ground = top(world, earth, dx, dz, cone.applyAsDouble(dx, dz), 0, 1 << level);
                    if (!ground.under().is(Blocks.SMOOTH_BASALT)) continue;
                    seen.merge(ground.top().getBlock(), 1, Integer::sum);
                    full.put(List.of(dx, dz), ground.top().getBlock());
                }
                // From 128-block voxels on the quick stand-in is what comes after it. It does not know every old volcano.
                int other = 0, all = 0;
                if (level >= 7 && young) {
                    earth.previewing(level);
                    try {
                        for (var e : full.entrySet()) {
                            int dx = e.getKey().get(0), dz = e.getKey().get(1);
                            all++;
                            if (e.getValue() != earth.previewSurface(level, world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + (int) cone.applyAsDouble(dx, dz), EarthGenerator.DRY, 0).top().getBlock()) other++;
                        }
                    } finally { earth.previewing(0); }
                }
                double black = share(seen, Set.of(Blocks.BLACKSTONE)), pale = share(seen, Set.of(Blocks.TUFF, Blocks.MOSS_BLOCK)), bright = 72 - 36 * black + 37 * pale;
                String said = (young ? "young" : "old") + " volcano, level " + level + ": brightness " + bright + ", quick other " + other + " of " + all + " " + seen;
                System.out.println(said);
                assertTrue(full.size() > 1500 && other <= 0.03 * all, said);
                if (level == 0) { near = bright; assertTrue(young ? black > 0.2 : pale > 0.1, said); }
                else assertEquals(near, bright, 0.06 * near, said);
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

    /** A zoom 11 tile of the survey, read from files alone, beside a place and short of one neighbour, which comes later. */
    private interface Late { void run(EarthShorelineTest.SyntheticWorld world, EarthGenerator offline, EarthGenerator whole, Supplier<Boolean> arrive) throws Exception; }

    /**
     * @param west whether the missing tile is the one to the west; otherwise that to the east
     * @param pits whether the tile has specks of 0 m along that side, of which only the neighbour can say that they are no sea; as the bathymetry has a trench there, they are deep till then
     */
    private static void late(Path folder, double[] place, boolean west, boolean pits, int koppen, int kelvinTenths, int rain, DoubleBinaryOperator shape, Consumer<EarthGenerator> reads, Late use) throws Exception {
        int tx = (int) Math.floor((place[1] + 180) / 360 * 2048);
        double sin = Math.sin(Math.toRadians(place[0]));
        int ty = (int) Math.floor((0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * 2048);
        var chelsa = EarthForestPlacementTest.chelsa(kelvinTenths, kelvinTenths + 80, 10 * rain, koppen);
        Path raw = folder.resolve("raw"), tile = raw.resolve("11/" + tx + "/" + ty + ".png"), beside = raw.resolve("11/" + (west ? tx - 1 : tx + 1) + "/" + ty + ".png");
        Duration wait = Duration.ofSeconds(10);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, place[0], place[1], shape, (dx, dz) -> WorldCoverSource.BARE);
             var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, wait)) {
            // Everything the columns read, but the one tile, is on the disk.
            try (var online = new TerrariumTileSource(world.terrariumBase, raw, true, 128, 8, wait)) {
                EarthGenerator earth = ground(place, world, online, climate);
                round(world, earth);
                reads.accept(earth);
                online.composite(11, tx, ty);
                online.composite(11, west ? tx - 1 : tx + 1, ty);
                for (int x = -1; x <= 1; x++) online.composite(10, (tx >> 1) + x, ty >> 1);
            }
            float[] metres;
            try (var read = new TerrariumTileSource(world.terrariumBase, raw, false, 128, 8, wait)) { metres = read.composite(11, tx, ty).values().clone(); }
            for (int y = pits ? 1 : 100; y < (pits ? 255 : 101); y += 3) for (int x = 0; x < 3; x++) metres[y * 256 + (west ? x : 255 - x)] = 0;
            Files.write(tile, TerrariumTileSource.encode(metres));
            if (pits) {
                try (var read = new TerrariumTileSource(world.terrariumBase, raw, false, 128, 8, wait)) { metres = read.composite(10, tx >> 1, ty >> 1).values().clone(); }
                int from = (tx & 1) * 128 + (west ? 0 : 126);
                for (int y = 0; y < 256; y++) for (int x = from; x < from + 2; x++) metres[y * 256 + x] = -50;
                Files.write(raw.resolve("10/" + (tx >> 1) + "/" + (ty >> 1) + ".png"), TerrariumTileSource.encode(metres));
            }
            byte[] neighbour = Files.readAllBytes(beside);
            try (var full = new TerrariumTileSource(world.terrariumBase, raw, false, 128, 8, wait)) {
                EarthGenerator whole = ground(place, world, full, climate);
                reads.accept(whole);
                assertTrue(full.composite(11, tx, ty).clean());
                try (var offline = new TerrariumTileSource(world.terrariumBase, raw, false, 128, 8, wait)) {
                    // Rules that look over the whole country round a column have read theirs while the tile was there; then it is gone.
                    EarthGenerator earth = ground(place, world, offline, climate);
                    round(world, earth);
                    for (String memory : new String[] {"rawMemory", "cleanMemory", "compositeMemory"}) {
                        var field = TerrariumTileSource.class.getDeclaredField(memory);
                        field.setAccessible(true);
                        Map<?, ?> tiles = (Map<?, ?>) field.get(offline);
                        synchronized (tiles) { tiles.clear(); }
                    }
                    Files.delete(beside);
                    assertFalse(offline.composite(11, tx, ty).clean());
                    use.run(world, earth, whole, () -> {
                        try {
                            Files.write(beside, neighbour);
                            var over = TerrariumTileSource.class.getDeclaredMethod("forgetUnmended");
                            over.setAccessible(true);
                            over.invoke(offline);
                            return true;
                        } catch (Exception failed) { throw new AssertionError(failed); }
                    });
                }
            }
        } finally { chelsa.stop(0); }
    }

    private static String say(Surface s) { return s.top() + " on " + s.under() + ", " + s.biome().unwrapKey().orElseThrow().location(); }

    private static void round(EarthShorelineTest.SyntheticWorld world, EarthGenerator earth) {
        for (int dx = -800; dx <= 1400; dx += 100) for (int dz = -1400; dz <= 1400; dz += 100) earth.ground(world.homeX + dx, world.homeZ + dz, new int[2]);
    }

    private static EarthGenerator ground(double[] place, EarthShorelineTest.SyntheticWorld world, TerrariumTileSource tiles, ClimateSource climate) {
        EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place[0], place[1]), tiles, world.cover, climate, null);
        earth.enableAlpineFaces();
        earth.data(null, true, true);
        earth.enableReliefV3();
        return earth;
    }

    private static void await(BooleanSupplier done) {
        long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < until, "the neighbour has come");
            try { Thread.sleep(20); } catch (InterruptedException stop) { throw new AssertionError(stop); }
        }
    }

    /** Level country that only specks of a tile without its neighbour make look high: no wall of granite stays there once the neighbour has come. */
    @Test void aWallJudgedWithoutANeighbourTileIsJudgedAnew(@TempDir Path folder) throws Exception {
        // The tile's west side runs 1,500 m west of here. Ground 700 m up, and as good as level.
        int[] xs = IntStream.range(0, 60).map(k -> 900 - 20 * k).toArray();
        java.util.function.BiFunction<EarthGenerator, int[], Surface> wall = (earth, at) -> {
            // Where a height is read off the missing tile itself there is no answer at all, as it should be.
            try { return earth.surface(at[0], at[1], EarthGenerator.SEA + 700, EarthGenerator.DRY, 12, 1, null); } catch (io.earthplatform.geography.MissingTerrainException off) { return null; }
        };
        double[] place = {37.7459, -119.53125 + 1500 / 88000.0};
        // Heights are read round squares of 256 blocks, 1,400 m each way: one of them has its westernmost in the specks.
        while (Math.abs(Math.floorMod((long) (edge(place[0]) + 1550), 256L) - 128) > 8) place[0] += 0.0001;
        int[][] home = new int[1][];
        Function<EarthGenerator, Surface[]> faces = earth -> {
            List<Surface> made = new ArrayList<>();
            for (int dx : xs) for (int dz = -900; dz < 900; dz += 60) made.add(wall.apply(earth, new int[] {home[0][0] + dx, home[0][1] + dz}));
            return made.toArray(Surface[]::new);
        };
        double[] at = io.earthplatform.geography.globe.GlobeProjection.of(EarthSettings.at(place[0], place[1]).projection(), EarthSettings.at(place[0], place[1]).metresPerBlock())
                .toBlock(new io.earthplatform.geography.GeoPoint(place[0], place[1]));
        home[0] = new int[] {(int) Math.floor(at[0]), (int) Math.floor(at[1])};
        late(folder, place, true, true, ClimateSource.DFC, 2771, 1000, (dx, dz) -> 700 + 0.001 * dx, faces::apply, (world, earth, whole, arrive) -> {
            Surface[] want = faces.apply(whole);
            long mark = earth.lackMark();
            Surface[] first = faces.apply(earth);
            assertTrue(earth.lackMark() != mark);
            int pale = 0;
            for (int k = 0; k < want.length; k++) {
                assertFalse(PALE.contains(want[k].top().getBlock()), "level country has no granite walls");
                if (first[k] != null && PALE.contains(first[k].top().getBlock())) pale++;
            }
            Map<String, Integer> tops = new HashMap<>();
            for (Surface s : first) tops.merge(s == null ? "none" : s.top() + " " + s.under(), 1, Integer::sum);
            System.out.println("wall by the specks " + tops);
            assertTrue(pale > 50, "the specks made no high country: " + pale + " of " + want.length);
            // Those who find the answer already there lack the same.
            mark = earth.lackMark();
            faces.apply(earth);
            assertTrue(earth.lackMark() != mark);
            arrive.get();
            earthTiles(earth).askUnmended();
            await(() -> java.util.Arrays.equals(want, faces.apply(earth)));
            mark = earth.lackMark();
            faces.apply(earth);
            assertEquals(mark, earth.lackMark());
        });
    }

    /** The column of the tile's west side in a world made at a latitude. */
    private static double edge(double latitude) {
        EarthSettings settings = EarthSettings.at(latitude, -119.53125);
        return io.earthplatform.geography.globe.GlobeProjection.of(settings.projection(), settings.metresPerBlock()).toBlock(new io.earthplatform.geography.GeoPoint(latitude, -119.53125))[0];
    }

    private static TerrariumTileSource earthTiles(EarthGenerator earth) {
        try {
            var field = EarthGenerator.class.getDeclaredField("tiles");
            field.setAccessible(true);
            return (TerrariumTileSource) field.get(earth);
        } catch (ReflectiveOperationException gone) { throw new AssertionError(gone); }
    }

    /** A place on the basalt of the Columbia Plateau, so many metres west of the east side of its zoom 11 tile. */
    private static double[] lava(double metres) {
        for (double lat = 45.3; lat < 48; lat += 0.1) for (int tx = 332; tx < 358; tx++) {
            double lon = (tx + 1) * 360.0 / 2048 - 180 - metres / (111320 * Math.cos(Math.toRadians(lat)));
            boolean all = true;
            for (int k = 0; k < 9; k++) all &= EarthMaps.get().rock(lat + (k / 3 - 1) * 0.04, lon + (k % 3 - 1) * 0.04) == EarthMaps.BASIC_VOLCANIC;
            if (all) return new double[] {lat, lon};
        }
        throw new AssertionError("no basalt");
    }

    /** Far ground whose flows were followed over a tile without its neighbour is for the meantime, and is asked for again until that has come. */
    @Test void farLavaWaitsForANeighbourTile(@TempDir Path folder) throws Exception {
        // 5,400 m from the tile's east side: no flow here comes from beyond it.
        double[] place = lava(5400);
        DoubleBinaryOperator slope = (dx, dz) -> 1500 + 0.25 * dx;
        int[] home = new int[2];
        var grid = io.earthplatform.geography.globe.GlobeProjection.of(EarthSettings.at(place[0], place[1]).projection(), EarthSettings.at(place[0], place[1]).metresPerBlock());
        double[] at = grid.toBlock(new io.earthplatform.geography.GeoPoint(place[0], place[1]));
        home[0] = Math.floorDiv((int) Math.floor(at[0]), 64);
        home[1] = Math.floorDiv((int) Math.floor(at[1]), 64);
        late(folder, place, false, false, ClimateSource.CSA, 2951, 900, slope, earth -> earth.farColumn(2, home[0], home[1], new FarColumn()), (world, earth, whole, arrive) -> {
            FarColumn far = new FarColumn();
            whole.farColumn(2, home[0], home[1], far);
            assertFalse(far.provisional);
            System.out.println("lava by the edge " + say(whole.surface(world.homeX, world.homeZ, EarthGenerator.SEA + 1500, EarthGenerator.DRY, 0, 4, null)));
            for (int pass = 0; pass < 2; pass++) {
                earth.farColumn(2, home[0], home[1], far = new FarColumn());
                assertTrue(far.provisional, "pass " + pass);
            }
            assertFalse(earth.farDataReady(2, home[0], home[1]));
            arrive.get();
            await(() -> earth.farDataReady(2, home[0], home[1]));
            earth.farColumn(2, home[0], home[1], new FarColumn());
            earth.farColumn(2, home[0], home[1], far = new FarColumn());
            assertFalse(far.provisional);
        });
    }

    /** Whoever asks only for the biome, as /locate and structures do, follows no flow kilometres up the mountain, and is told the same. */
    @Test void theBiomeAloneFollowsNoFlow(@TempDir Path folder) throws Exception {
        // 1,000 m from the tile's east side, beyond which some of the flows here begin.
        double[] place = lava(1000);
        DoubleBinaryOperator slope = (dx, dz) -> 1500 + 0.25 * dx;
        int[] home = new int[2];
        Consumer<EarthGenerator> reads = earth -> {
            var grid = io.earthplatform.geography.globe.GlobeProjection.of(EarthSettings.at(place[0], place[1]).projection(), EarthSettings.at(place[0], place[1]).metresPerBlock());
            double[] at = grid.toBlock(new io.earthplatform.geography.GeoPoint(place[0], place[1]));
            home[0] = (int) Math.floor(at[0]);
            home[1] = (int) Math.floor(at[1]);
            earth.surface(home[0], home[1], EarthGenerator.SEA + 1500, EarthGenerator.DRY, 0, 1, null);
            for (int k = 0; k < 20; k++) earth.biome(home[0] + 5 * k, EarthGenerator.SEA + 1500, home[1]);
        };
        late(folder, place, false, false, ClimateSource.CSA, 2951, 900, slope, reads, (world, earth, whole, arrive) -> {
            System.out.println("biome by the edge " + say(whole.surface(home[0], home[1], EarthGenerator.SEA + 1500, EarthGenerator.DRY, 0, 1, null)));
            org.junit.jupiter.api.Assertions.assertThrows(io.earthplatform.geography.MissingTerrainException.class,
                    () -> earth.surface(home[0], home[1], EarthGenerator.SEA + 1500, EarthGenerator.DRY, 0, 1, null));
            int[] ground = new int[2];
            for (int k = 0; k < 20; k++) {
                int x = home[0] + 5 * k;
                var biome = earth.biome(x, EarthGenerator.SEA + 1500, home[1]);
                int slope4 = 0;
                for (int[] d : new int[][] {{1, 0}, {0, 1}}) {
                    whole.ground(x + d[0], home[1] + d[1], ground);
                    int one = ground[0];
                    whole.ground(x - d[0], home[1] - d[1], ground);
                    slope4 += Math.abs(one - ground[0]);
                }
                whole.ground(x, home[1], ground);
                assertSame(whole.surface(x, home[1], ground[0], ground[1], slope4, 1, null).biome(), biome);
                // Nor does the server thread at spawn, which asks whether trees grow here.
                assertEquals(whole.wooded(x, home[1]), earth.wooded(x, home[1]));
            }
        });
    }

    /** The quick stand-ins of far granite read nothing finer than their own level has loaded, and are granite all the same. */
    @Test void quickStandInsOfGraniteReadNothingFine() throws Exception {
        var zoom = EarthGenerator.class.getDeclaredMethod("zoom", int.class);
        zoom.setAccessible(true);
        DoubleBinaryOperator face = (dx, dz) -> 2600 - 2.5 * dx;
        at(HALF_DOME, ClimateSource.DFC, 2771, 1000, face, (world, earth) -> {
            for (int level = 8; level >= 5; level--) {
                int pale = 0, all = 0;
                earth.previewing(level);
                try {
                    for (int dx = 0; dx < 400; dx += 20) for (int dz = -1000; dz < 1000; dz += 100, all++)
                        if (PALE.contains(earth.previewSurface(level, world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + (int) face.applyAsDouble(dx, dz), EarthGenerator.DRY, 12 << level).top().getBlock())) pale++;
                } finally { earth.previewing(0); }
                assertTrue(world.maxTerrariumZoom.get() <= (int) zoom.invoke(earth, level), "level " + level + " read zoom " + world.maxTerrariumZoom.get());
                System.out.println("quick granite, level " + level + ": " + pale + " of " + all);
                assertTrue(pale > all / 2, "level " + level + ": " + pale + " of " + all);
            }
        });
    }

    /** A coast 165 m high, as the survey draws a cliff: a slope over 130 m, gentle at its foot and rim. */
    private static final DoubleBinaryOperator COAST = (dx, dz) -> { double t = Math.clamp(dx / 130, 0, 1); return 165 * t * t * (3 - 2 * t); };

    private static Map<Block, Integer> cliff(EarthShorelineTest.SyntheticWorld world, EarthGenerator earth, int voxel, boolean gentle) {
        Map<Block, Integer> seen = new HashMap<>();
        for (int dx = 14; dx < 116; dx += 2) for (int dz = -300; dz < 300; dz += 20) {
            double y = COAST.applyAsDouble(dx, dz), rise = (COAST.applyAsDouble(dx + 1, dz) - COAST.applyAsDouble(dx - 1, dz)) / 2;
            if (y < 8 || gentle && rise > 0.9) continue;
            seen.merge(top(world, earth, dx, dz, y, (int) Math.round(2 * rise), voxel).top().getBlock(), 1, Integer::sum);
        }
        return seen;
    }

    /** The Faroes' and Iceland's cliffs had dark walls between a grey rim and a grey foot, and chalk was grey all over. */
    @Test void aSeaCliffIsOfItsOwnRockFromRimToFoot() throws Exception {
        for (double[] place : new double[][] {{62.36, -6.8}, {65.5, -24.5}, {51.13, 1.34}}) {
            boolean chalk = place[0] < 60;
            at(place, ClimateSource.CFB, 2801, 41, 1200, COAST, (dx, dz) -> dx < 0 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, (world, earth) -> {
                for (int voxel : new int[] {1, 4}) for (boolean gentle : new boolean[] {true, false}) {
                    Map<Block, Integer> seen = cliff(world, earth, voxel, gentle);
                    System.out.println("sea cliff, " + place[0] + " voxel " + voxel + (gentle ? " rim and foot " : " ") + seen);
                    assertTrue(share(seen, chalk ? PALE : Set.of(Blocks.SMOOTH_BASALT)) > 0.75, place[0] + ", voxel " + voxel + ": " + seen);
                }
            });
        }
    }

    /** The gentle foot of a basalt cliff, where scree gathers, was a wedge of grey gravel under a dark wall. */
    @Test void theBareFootOfABasaltCliffIsBasalt() throws Exception {
        // Ground that rises 11 in 20 for 60 m, below a wall.
        DoubleBinaryOperator coast = (dx, dz) -> dx < 60 ? Math.max(0, 0.55 * dx) : Math.min(165, 33 + 1.7 * (dx - 60));
        for (double[] place : new double[][] {{62.36, -6.8}, {65.5, -24.5}})
            at(place, ClimateSource.CFB, 2801, 41, 1200, coast, (dx, dz) -> dx < 0 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, (world, earth) -> {
                for (int voxel : new int[] {1, 4}) {
                    Map<Block, Integer> seen = new HashMap<>();
                    for (int dx = 42; dx < 54; dx += 2) for (int dz = -300; dz < 300; dz += 10)
                        seen.merge(top(world, earth, dx, dz, coast.applyAsDouble(dx, dz), 1, voxel).top().getBlock(), 1, Integer::sum);
                    System.out.println("bare foot, " + place[0] + " voxel " + voxel + " " + seen);
                    assertTrue(share(seen, Set.of(Blocks.SMOOTH_BASALT)) > 0.75, place[0] + ", voxel " + voxel + ": " + seen);
                }
            });
    }

    /** Low dry land at the foot of a bluff is no sea, and the bluff keeps its grass. */
    @Test void aBluffOverAPolderKeepsItsGrass() throws Exception {
        for (boolean sea : new boolean[] {true, false})
            at(new double[] {52.97, -9.43}, ClimateSource.CFB, 2831, 41, 1200, COAST, (dx, dz) -> dx < 0 && sea ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, (world, earth) -> {
                int[] grass = new int[2];
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                    for (int dx = 14; dx < 50; dx += 2) for (int dz = -300; dz < 300; dz += 20)
                        if (top(world, earth, dx, dz, COAST.applyAsDouble(dx, dz), 1, 1).under().is(Blocks.DIRT)) grass[pass]++;
                }
                String said = "sea " + sea + ": grass v2 " + grass[0] + ", v3 " + grass[1];
                System.out.println(said);
                assertTrue(grass[0] > 100 && (sea ? grass[1] == 0 : grass[1] > 0.9 * grass[0]), said);
            });
    }

    /** In valleys the nearest solid rock counts, and it changed along the straight lines of the map's cells, 0.05 degrees apart. */
    @Test void theRockBesideAValleyHasNoStraightBorders() throws Exception {
        var wall = EarthGenerator.class.getDeclaredMethod("wallRock", int.class, int.class);
        wall.setAccessible(true);
        var rock = EarthGenerator.class.getDeclaredMethod("rock", int.class, int.class);
        rock.setAccessible(true);
        at(new double[] {45.5, 9.5}, ClimateSource.CFB, 2831, 800, (dx, dz) -> 100, (world, earth) -> {
            var grid = io.earthplatform.geography.globe.GlobeProjection.of(earth.settings().projection(), earth.settings().metresPerBlock());
            int lines = 0, pairs = 0;
            for (double lat = 44.525; lat < 46.3; lat += 0.05) for (int cell = 150; cell < 250; cell++) for (double up = -0.02; up <= 0.021; up += 0.01) {
                double[] at = grid.toBlock(new io.earthplatform.geography.GeoPoint(lat + up, cell * 0.05));
                int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
                if ((int) rock.invoke(earth, x - 3, z) != EarthMaps.SEDIMENT || (int) rock.invoke(earth, x + 3, z) != EarthMaps.SEDIMENT) continue;
                pairs++;
                if (!wall.invoke(earth, x - 3, z).equals(wall.invoke(earth, x + 3, z))) lines++;
            }
            System.out.println("nearest rock changes over a cell's border at " + lines + " of " + pairs);
            assertTrue(pairs > 1000 && lines < 0.01 * pairs, lines + " of " + pairs);
        });
    }

    /** Where red sand gives way to pale it thinned out grain by grain, and the last of it was single red blocks. */
    @Test void redSandEndsInDriftsAndNotInSingleGrains() throws Exception {
        at(new double[] {-24.75, 15.3}, ClimateSource.BWH, 2951, 60, (dx, dz) -> 120 + 0.03 * dx, (world, earth) -> {
            int n = 500, red = 0, alone = 0;
            boolean[][] is = new boolean[n][n];
            for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) is[i][j] = top(world, earth, i - 250, j - 250, 120 + 0.03 * (i - 250), 0, 1).top().is(Blocks.RED_SAND);
            for (int i = 2; i < n - 2; i++) for (int j = 2; j < n - 2; j++) {
                if (!is[i][j]) continue;
                red++;
                int round = 0;
                for (int a = -2; a <= 2; a++) for (int b = -2; b <= 2; b++) if (is[i + a][j + b]) round++;
                if (round <= 4) alone++;
            }
            System.out.println("red sand " + red + ", with at most three more of the 24 round it " + alone);
            assertTrue(red > 20000 && alone < 0.005 * red, alone + " of " + red);
        });
    }
}
