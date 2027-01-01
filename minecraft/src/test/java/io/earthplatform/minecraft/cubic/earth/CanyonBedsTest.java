package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.Strata;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.function.DoubleBinaryOperator;
import java.util.function.Predicate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What relief v3 makes layered country's walls of, on synthetic ground laid at real places. */
class CanyonBedsTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static final double[] CANYON = {36.1, -112.1}, ULURU = {-25.345, 131.03}, KATA_TJUTA = {-25.30, 130.73}, MONUMENT_VALLEY = {36.98, -110.10};
    private static final int SEA = EarthGenerator.SEA;

    interface Use { void run(EarthGenerator v2, EarthGenerator v3, int x, int z) throws Exception; }

    static void worlds(double[] at, DoubleBinaryOperator heights, int koppen, int rain, int cover, Use use) throws Exception { worlds(at, heights, koppen, 20, 25, rain, cover, use); }

    static void worlds(double[] at, DoubleBinaryOperator heights, int koppen, double mean, double warmest, int rain, int cover, Use use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round((273.15 + mean) * 10), (int) Math.round((273.15 + warmest) * 10), rain * 10, koppen);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], heights, (dx, dz) -> cover);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            var made = new ArrayList<EarthGenerator>();
            for (int k = 0; k < 2; k++) {
                var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null);
                earth.data(null, true, false);
                if (k == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                made.add(earth);
            }
            // On threads of its own, few and gone afterwards: each thread that asked a generator keeps what it read, and the common pool's outlive every world.
            try (var threads = new ForkJoinPool(8)) { threads.submit(() -> { use.run(made.get(0), made.get(1), world.homeX, world.homeZ); return null; }).get(); }
            catch (ExecutionException e) { for (Throwable t = e.getCause(); ; t = t.getCause()) { if (t instanceof Error error) throw error; if (t.getCause() == null) throw (Exception) t; } }
        } finally { chelsa.stop(0); }
    }

    /** A plateau at 2,200 m cut by a valley down to 700 m, deep enough for the Grand Canyon's sequence. */
    private static double canyon(double dx, double dz) { return Math.max(700, Math.min(2200, 700 + (Math.abs(dz) - 200) * 1.0)); }

    private static void grandCanyon(Use use) throws Exception { worlds(CANYON, CanyonBedsTest::canyon, ClimateSource.BSH, 380, WorldCoverSource.SHRUBLAND, use); }

    /** The block height of a column's datum, where its first formation starts. */
    private static double datum(Strata.Layers layers) throws Exception {
        var field = Strata.Layers.class.getDeclaredField("datum");
        field.setAccessible(true);
        return field.getDouble(layers) + SEA + 0.5;
    }

    private static BlockState at(EarthGenerator earth, int x, int z, int depth) throws Exception {
        var layers = earth.layers(x, z);
        return layers.at((int) Math.floor(datum(layers)) - depth);
    }

    /** The runs of one rock down a column, in blocks. */
    private static List<Integer> runs(EarthGenerator earth, int x, int z, int from, int to) throws Exception {
        var runs = new ArrayList<Integer>();
        for (int d = from, n = 0; d < to; d++) {
            n++;
            if (d + 1 == to || at(earth, x, z, d) != at(earth, x, z, d + 1)) { runs.add(n); n = 0; }
        }
        return runs;
    }

    private static double spread(List<Integer> runs) {
        double mean = runs.stream().mapToInt(n -> n).average().orElseThrow();
        return Math.sqrt(runs.stream().mapToDouble(n -> (n - mean) * (n - mean)).average().orElseThrow()) / mean;
    }

    @Test void bedsDifferInThickness() throws Exception {
        grandCanyon((v2, v3, x, z) -> {
            var all = new ArrayList<Integer>();
            for (int k = 0; k < 6; k++) all.addAll(runs(v3, x + k * 311, z + 700, 0, 1090));
            assertTrue(spread(all) > 0.9, "spread " + spread(all));
            // Thin partings and thick ledges, both.
            assertTrue(all.stream().filter(n -> n <= 3).count() > all.size() * 0.15, all.toString());
            assertTrue(all.stream().filter(n -> n >= 15).count() > all.size() * 0.12, all.toString());
        });
    }

    @Test void bedsRunOnAlongTheWallAndPinchOut() throws Exception {
        grandCanyon((v2, v3, x, z) -> {
            int same = 0, all = 0, change = 0, depths = 0;
            for (int d = 5; d < 1090; d += 3) {
                var seen = new HashSet<Block>();
                BlockState last = null;
                for (int k = 0; k < 1600; k += 4) {
                    BlockState here = at(v3, x + k, z + 700, d);
                    seen.add(here.getBlock());
                    if (last != null) { all++; if (last == here) same++; }
                    last = here;
                }
                depths++;
                if (seen.size() > 1) change++;
            }
            assertTrue(same > all * 0.985, "torn: " + (1 - same / (double) all));
            // The bands 8 blocks high and more never end; the thinner beds do.
            assertTrue(change > depths * 0.12, "beds that end somewhere along the wall: " + change + " of " + depths);
        });
    }

    /** Each formation is its own rock, at the depth the U.S. Geological Survey's thicknesses put it. */
    @Test void theGrandCanyonHasItsColumn() throws Exception {
        grandCanyon((v2, v3, x, z) -> {
            assertMostly(v3, x, z, 0, 90, 0.6, Blocks.WHITE_TERRACOTTA, Blocks.SANDSTONE);
            assertMostly(v3, x, z, 160, 260, 0.8, Blocks.SANDSTONE, Blocks.SMOOTH_SANDSTONE);
            assertMostly(v3, x, z, 260, 360, 0.6, Blocks.RED_TERRACOTTA);
            assertMostly(v3, x, z, 360, 660, 0.9, Blocks.TERRACOTTA, Blocks.PACKED_MUD, Blocks.RED_TERRACOTTA, Blocks.ORANGE_TERRACOTTA);
            assertMostly(v3, x, z, 660, 810, 0.85, Blocks.TERRACOTTA);
            // The Hermit is deep red and the ledges under it have bands of that, but no more: behind a few miles of blue air dark red is purple.
            int red = 0;
            for (int k = 0; k < 24; k++) for (int d = 360; d < 810; d++) if (at(v3, x + k * 97, z + 700, d).is(Blocks.RED_TERRACOTTA)) red++;
            assertTrue(red > 0.04 * 24 * 450 && red < 0.2 * 24 * 450, "red " + red);
            assertMostly(v3, x, z, 810, 930, 0.45, Blocks.LIGHT_GRAY_TERRACOTTA);
            assertMostly(v3, x, z, 930, 1030, 0.55, Blocks.TUFF);
            assertMostly(v3, x, z, 930, 1030, 0.95, Blocks.TUFF, Blocks.DRIPSTONE_BLOCK, Blocks.LIGHT_GRAY_TERRACOTTA, Blocks.BROWN_TERRACOTTA);
            assertMostly(v3, x, z, 1030, 1100, 0.5, Blocks.BROWN_TERRACOTTA);
            assertMostly(v3, x, z, 1100, 1700, 0.7, Blocks.DEEPSLATE);
            for (int k = 0; k < 40; k++) for (int d = 0; d < 1800; d++) {
                BlockState rock = at(v3, x + k * 53, z + 700, d);
                assertTrue(!rock.is(Blocks.GREEN_TERRACOTTA) && !rock.is(Blocks.CYAN_TERRACOTTA), "bright shale at " + d);
            }
            // Worlds that have the green keep it.
            int green = 0;
            for (int d = 930; d < 1030; d++) if (at(v2, x, z + 700, d).is(Blocks.GREEN_TERRACOTTA)) green++;
            assertTrue(green > 5, "v2 " + green);
        });
    }

/** From across a canyon its walls are bands of different rocks, 8 blocks high and more, that run on along the wall: with nothing but thin beds in them they were one brown. */
@Test void wallsHaveBandsToBeSeenFromAfar() {
    var noise = new net.minecraft.world.level.levelgen.synth.SimplexNoise(new net.minecraft.world.level.levelgen.LegacyRandomSource(5));
    var beds = new CanyonBeds(noise::getValue);
    // Where the red rock of each lies, and how many bands it has at least.
    Object[][] walls = {{"Grand Canyon", 260, 660, 14}, {"Zion", 690, 980, 9}, {"Zion", 1100, 1400, 9}, {"Monument Valley", 300, 500, 6}, {"Canyonlands", 500, 620, 5}};
    for (Object[] wall : walls) for (int k = 0; k < 40; k++) {
        var rock = beds.at((String) wall[0], k * 171, 500 - k * 33);
        int bands = 0, from = (int) wall[1], to = (int) wall[2];
        BlockState last = null;
        for (int d = from, n = 1; d < to; d++, n++) if (d + 1 == to || rock.at(d) != rock.at(d + 1)) {
            if (n >= 8 && rock.at(d) != last) { bands++; last = rock.at(d); }
            n = 0;
        }
        assertTrue(bands >= (int) wall[3], wall[0] + " from " + from + ": " + bands + " bands at " + k);
    }
}

/** The grass and trees on the canyon's benches and slopes are where the land cover has them, as they were. */
@Test void plantsStayOnTheCanyonsSlopes() throws Exception {
    worlds(CANYON, (dx, dz) -> Math.max(700, Math.min(2200, 700 + (Math.abs(dz) - 200) * 0.45)), ClimateSource.BSK, 10, 22, 380, WorldCoverSource.GRASSLAND, (v2, v3, x, z) -> {
        int before = 0, after = 0;
        for (int k = 0; k < 2500; k++) {
            int bx = x + k % 50 * 13, bz = z + 400 + k / 50 * 23, y = v3.surfaceY(bx, bz);
            boolean was = v2.surface(bx, bz, y, Integer.MIN_VALUE, 1, 1, null).top().is(Blocks.GRASS_BLOCK);
            if (!was) continue;
            before++;
            if (v3.surface(bx, bz, y, Integer.MIN_VALUE, 1, 1, null).top().is(Blocks.GRASS_BLOCK)) after++;
        }
        assertTrue(before > 300 && after > 0.9 * before, before + " before, " + after + " after");
    });
}

private static void assertMostly(EarthGenerator earth, int x, int z, int from, int to, double share, Block... rocks) throws Exception {
        int of = 0, all = 0;
        for (int k = 0; k < 24; k++) for (int d = from; d < to; d++) {
            BlockState s = at(earth, x + k * 97, z + 700, d);
            all++;
            for (Block rock : rocks) if (s.is(rock)) { of++; break; }
        }
        assertTrue(of >= share * all, rocks[0] + " from " + from + " to " + to + ": " + of / (double) all);
    }

    /** The formations end where the engine's do, to which the cliffs and benches are cut. */
    @Test void formationsKeepTheEnginesDepths() throws Exception {
        var field = Strata.class.getDeclaredField("SEQUENCES");
        field.setAccessible(true);
        for (Object sequence : (List<?>) field.get(null)) {
            var name = sequence.getClass().getDeclaredMethod("name"); name.setAccessible(true);
            var formations = sequence.getClass().getDeclaredMethod("formations"); formations.setAccessible(true);
            var feet = new HashSet<Integer>();
            int foot = 0;
            for (int thick : CanyonBeds.thicknesses((String) name.invoke(sequence))) feet.add(foot += thick);
            int depth = 0;
            for (Object formation : (List<?>) formations.invoke(sequence)) {
                var thickness = formation.getClass().getDeclaredMethod("thickness"); thickness.setAccessible(true);
                depth += (int) thickness.invoke(formation);
                assertTrue(feet.contains(depth), name.invoke(sequence) + " at " + depth);
            }
            assertEquals(depth, foot, name.invoke(sequence) + "");
        }
    }

    /** Walking up a far column band by band gives the rock of every voxel's middle, as looking each one up does. */
    @Test void bandsAgreeWithEveryDepth() throws Exception {
        var noise = new net.minecraft.world.level.levelgen.synth.SimplexNoise(new net.minecraft.world.level.levelgen.LegacyRandomSource(5));
        var beds = new CanyonBeds(noise::getValue);
        for (String sequence : List.of("Grand Canyon", "Zion", "Bryce Canyon", "Monument Valley", "Canyonlands", CanyonBeds.PALE_LIMESTONE, CanyonBeds.GREY_LIMESTONE, CanyonBeds.TAN_SANDSTONE, CanyonBeds.RED_BEDS)) for (int k = 0; k < 200; k++) {
            var rock = k == 199 ? beds.ribbed(k, k) : beds.at(sequence, k * 37 - 3000, k * 91 + 77);
            for (int d = 0; d < 1900; d++) {
                int top = rock.top(d);
                assertTrue(top <= d && top >= 0);
                for (int u = top; u < d; u++) if (rock.at(u) != rock.at(d)) throw new AssertionError(sequence + " " + k + ": " + top + " to " + d + " differs at " + u);
            }
        }
        assertNull(beds.at("Nowhere", 0, 0));
    }

    /** Cubes and far voxels are made of the same rock: what lies at a voxel's middle. */
    @Test void nearAndFarShowTheSameBeds() throws Exception {
        grandCanyon((v2, v3, x, z) -> {
            int[] at = new int[2];
            var cubes = new HashMap<Long, LevelChunkSection>();
            int walls = 0, own = 0;
            for (int d = 260; d < 1500; d += 9) for (int k = 0; k < 48; k += 5) {
                int bx = x + k, bz = z + d;
                v3.ground(bx, bz, at);
                int y = at[0] - 1;
                BlockState near = cubes.computeIfAbsent((long) (bx >> 4) << 42 | (long) (y >> 4 & 0xFFFFF) << 21 | bz >> 4 & 0x1FFFFF, c -> v3.generate(bx >> 4, y >> 4, bz >> 4)).getBlockState(bx & 15, y & 15, bz & 15);
                if (near.is(Blocks.WATER) || near.getBlock().getDescriptionId().endsWith("_ore") || y > datum(v3.layers(bx, bz)) - 40) continue;
                walls++;
                if (v3.layers(bx, bz).at(y) == near) own++;
            }
            // The rest is gravel and the like, which lies in any rock.
            assertTrue(walls > 800 && own > walls * 0.97, "walls " + walls + ", of its beds " + own);
            for (int level = 1; level <= 3; level++) {
                int v = 1 << level, width = 16 * v, of = 0, all = 0;
                for (int d = 300; d < 1400; d += width) {
                    int cx = Math.floorDiv(x, width), cz = Math.floorDiv(z + d, width);
                    var column = new FarColumn();
                    v3.farColumn(level, cx, cz, column);
                    for (int i = 0; i < 256; i++) {
                        int bx = cx * width + (i & 15) * v + v / 2, bz = cz * width + (i >> 4) * v + v / 2, top = column.sections.size() * 16 - 1;
                        while (top >= 0 && voxel(column, i, top).isAir()) top--;
                        // Under the top, whose block the ground's own rules may choose.
                        if (top < 1) continue;
                        int y = (column.bottom * 16 + top - 1) * v + v / 2;
                        if (y > datum(v3.layers(bx, bz)) - 40) continue;
                        all++;
                        if (voxel(column, i, top - 1) == v3.layers(bx, bz).at(y)) of++;
                    }
                }
                assertTrue(all > 1000 && of == all, "level " + level + ": " + of + " of " + all);
            }
        });
    }

    private static BlockState voxel(FarColumn column, int i, int y) {
        var section = column.sections.get(y >> 4);
        return section == null ? Blocks.AIR.defaultBlockState() : section.getBlockState(i & 15, y & 15, i >> 4);
    }

    @Test void theGroundKeepsItsShape() throws Exception {
        grandCanyon((v2, v3, x, z) -> {
            int[] before = new int[2], after = new int[2];
            for (int d = -1800; d < 1800; d += 7) {
                v2.ground(x + d / 3, z + d, before);
                v3.ground(x + d / 3, z + d, after);
                assertArrayEquals(before, after, "at " + d);
            }
        });
    }

    /** A lone rock like Uluru, 300 m high with steep sides, on a plain of sand at 500 m, with a few hills far off that make the country layered. */
    private static double loneRock(double dx, double dz) {
        double r = Math.hypot(dx, dz * 1.4), far = Math.hypot(dx - 5200, dz);
        return 500 + 300 * Math.max(0, Math.min(1, (900 - r) / 220)) + 300 * Math.max(0, Math.min(1, (900 - far) / 220));
    }

    /** Uluru is one colour with upright ribs; Monument Valley, as red but mapped as sandstone and not as a plain of sand, has its beds. */
    @Test void aLoneRockOnASandPlainHasNoLevelBeds() throws Exception {
        for (double[] at : new double[][] {ULURU, KATA_TJUTA}) worlds(at, CanyonBedsTest::loneRock, ClimateSource.BWH, 300, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) -> {
            var seen = new HashMap<Block, Integer>();
            int checked = 0, layered = 0;
            for (int k = 0; k < 900; k++) {
                int bx = x - 900 + k % 30 * 60, bz = z - 700 + k / 30 * 47;
                var rock = v3.layers(bx, bz);
                if (rock == null) continue;
                checked++;
                BlockState first = rock.at(SEA + 520);
                for (int y = SEA + 500; y < SEA + 800; y++) assertEquals(first, rock.at(y), "a bed at " + y);
                seen.merge(first.getBlock(), 1, Integer::sum);
                var was = new HashSet<BlockState>();
                for (int y = SEA + 500; y < SEA + 800; y++) was.add(v2.layers(bx, bz).at(y));
                if (was.size() > 1) layered++;
            }
            assertTrue(checked > 300 && layered > checked / 3, checked + " " + layered);
            assertEquals(2, seen.size(), seen.toString());
            assertTrue(seen.get(Blocks.ORANGE_TERRACOTTA) > 0.6 * checked, seen.toString());
        });
        worlds(MONUMENT_VALLEY, CanyonBedsTest::loneRock, ClimateSource.BWH, 300, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) -> {
            var rocks = new HashSet<Block>();
            for (int k = 0; k < 40; k++) if (v3.layers(x + k * 20, z) != null) for (int y = SEA + 500; y < SEA + 800; y++) rocks.add(v3.layers(x + k * 20, z).at(y).getBlock());
            assertTrue(rocks.size() >= 3, rocks.toString());
        });
    }

    /** The share of the ground's top blocks of one kind in the 256 blocks round a point: of the cubes, or of a far level's columns. */
    private static double tops(EarthGenerator earth, int x, int z, int level, Predicate<BlockState> kind) {
        int all = 0, of = 0, width = 16 << level;
        int[] at = new int[2];
        for (int cz = Math.floorDiv(z - 128, width); cz < Math.floorDiv(z + 128, width); cz++) for (int cx = Math.floorDiv(x - 128, width); cx < Math.floorDiv(x + 128, width); cx++) {
            if (level == 0) {
                if ((cx + cz) % 3 != 0) continue;
                var cubes = new HashMap<Integer, LevelChunkSection>();
                for (int k = 0; k < 256; k += 3) {
                    earth.ground((cx << 4) + (k & 15), (cz << 4) + (k >> 4), at);
                    int bx = cx, bz = cz;
                    all++;
                    if (kind.test(cubes.computeIfAbsent(at[0] >> 4, cy -> earth.generate(bx, cy, bz)).getBlockState(k & 15, at[0] & 15, k >> 4))) of++;
                }
                continue;
            }
            var column = new FarColumn();
            earth.farColumn(level, cx, cz, column);
            for (int i = 0; i < 256; i++) {
                int top = column.sections.size() * 16 - 1;
                while (top >= 0 && voxel(column, i, top).isAir()) top--;
                if (top < 0) continue;
                all++;
                if (kind.test(voxel(column, i, top))) of++;
            }
        }
        return of / (double) all;
    }

    private static boolean ribs(BlockState s) { return s.is(Blocks.ORANGE_TERRACOTTA) || s.is(Blocks.TERRACOTTA); }

    /** A lone rock is bare on its flat top too, and the plain round it is sand. Before, its top was sand up close. */
    @Test void aLoneRockIsBareAndItsPlainIsSand() throws Exception {
        for (double[] at : new double[][] {ULURU, KATA_TJUTA}) worlds(at, CanyonBedsTest::loneRock, ClimateSource.BWH, 300, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double rock = tops(v3, x, z, level, CanyonBedsTest::ribs), sand = tops(v3, x - 2600, z, level, s -> s.is(Blocks.RED_SAND));
                // Deep red earth lies among the sand of Australia's centre.
                double plain = sand + tops(v3, x - 2600, z, level, CanyonBedsTest::ribs);
                assertTrue(rock > 0.95, "level " + level + " rock " + rock);
                assertTrue(sand > 0.35 && plain > 0.95, "level " + level + " sand " + sand + ", with earth " + plain);
            }
            assertTrue(tops(v2, x, z, 0, CanyonBedsTest::ribs) < 0.1);
        });
    }

    private static boolean rock(BlockState s) { return s.getBlock().getDescriptionId().endsWith("terracotta") || s.getBlock().getDescriptionId().endsWith("sandstone"); }

    /** A gentle slope of sand, one block up in eight, keeps its sand at the first far level as it does up close; a steep one shows its rock at both. */
    @Test void gentleSlopesHaveNoRockLinesAtTheFirstFarLevel() throws Exception {
        for (double rise : new double[] {0.09, 0.24, 1.2}) worlds(MONUMENT_VALLEY, (dx, dz) -> 1500 + Math.max(-400, Math.min(400, (dx + dz) * rise)), ClimateSource.BWK, 200, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) -> {
            double near = tops(v3, x, z, 0, CanyonBedsTest::rock), first = tops(v3, x, z, 1, CanyonBedsTest::rock), before = tops(v2, x, z, 1, CanyonBedsTest::rock);
            // The red earth among its sand lies in the same clumps at both.
            if (rise < 1) assertTrue((rise > 0.1 ? before > 0.1 : near < 0.25) && Math.abs(first - near) < 0.05, rise + ": " + near + " " + first + " " + before);
            else assertTrue(near > 0.7 && first > 0.7, near + " " + first);
        });
    }

    /** Dunes 280 m high with slopes of sliding sand, one after the other, on a plain at 560 m. */
    private static double dunes(double dx, double dz) {
        double wave = Math.abs(Math.floorMod((long) Math.floor(dx + dz * 0.1), 1800L) - 900);
        return 560 + Math.max(0, 280 - wave * 0.4);
    }

    private static int bedrock(EarthGenerator earth, int x, int z) throws Exception {
        var bedrock = EarthGenerator.class.getDeclaredMethod("bedrock", int.class, int.class);
        bedrock.setAccessible(true);
        return (int) bedrock.invoke(earth, x, z);
    }

    /** The Namib's great dunes lie on red sand as Uluru does, but where it hardly ever rains: they are sand, near and far, and no rock. */
    @Test void redDunesAreSandAndNoRock() throws Exception {
        for (double[] at : new double[][] {{-24.73, 15.47}, {-24.765, 15.295}}) worlds(at, CanyonBedsTest::dunes, ClimateSource.BWH, 30, 33, 45, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            assertNotNull(v2.layers(x, z));
            for (int d = -900; d <= 900; d += 50) assertNull(v3.layers(x + d, z + d));
            for (int level = 0; level <= 3; level++) {
                for (int flank : new int[] {500, 900}) assertTrue(tops(v3, x + flank, z, level, CanyonBedsTest::rock) < 0.01, "level " + level + " at " + flank);
                if (level > 0) assertTrue(tops(v2, x + 500, z, level, CanyonBedsTest::rock) > 0.25, "v2 level " + level);
            }
        });
        // So is every step the canyon ledges cut in one, and the steepest face the survey has: there is no rock in a dune.
        for (double rise : new double[] {0.5, 1.2}) worlds(new double[] {-24.73, 15.47}, (dx, dz) -> 900 + dx * rise + dz * 0.25, ClimateSource.BWH, 30, 33, 45, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            int sand = 0;
            for (int k = 0; k < 400; k++) {
                int bx = x + k % 20 * 5, bz = z + k / 20 * 5;
                if (v3.surface(bx, bz, v3.surfaceY(bx, bz), Integer.MIN_VALUE, 4, 1, null).top().is(Blocks.RED_SAND)) sand++;
                assertTrue(!v2.surface(bx, bz, v2.surfaceY(bx, bz), Integer.MIN_VALUE, 4, 1, null).top().is(Blocks.RED_SAND));
            }
            assertEquals(400, sand, "rise " + rise);
        });
        // The same place with Uluru's rain has its bare rock.
        worlds(new double[] {-24.73, 15.47}, CanyonBedsTest::loneRock, ClimateSource.BWH, 300, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) ->
            assertTrue(tops(v3, x, z, 0, CanyonBedsTest::ribs) > 0.95));
    }

    /**
     * The rock map calls the sandstone of southern Wadi Rum and the Hisma loose sand as well, and it hardly ever rains there either. Only
     * its paler red tells it from the Namib's dunes: all of it keeps its beds, but for the granite under it, which has none.
     */
    @Test void desertSandstoneIsNoDune() throws Exception {
        for (double[] at : new double[][] {{29.45, 35.35}, {29.28, 35.35}, {29.20, 35.28}, {28.55, 35.85}, {28.6, 35.9}}) worlds(at, CanyonBedsTest::canyon, ClimateSource.BWH, 35, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            int layered = 0;
            for (int dx = -6000; dx <= 6000; dx += 400) for (int dz = -6000; dz <= 6000; dz += 400) {
                if (v2.layers(x + dx, z + dz) == null) continue;
                layered++;
                int rock = bedrock(v3, x + dx, z + dz);
                assertEquals(rock == DryMaps.UNKNOWN || DryMaps.bedded(rock), v3.layers(x + dx, z + dz) != null, at[0] + ", " + at[1] + ": " + dx + ", " + dz + " on " + rock);
            }
            assertTrue(layered > 500, "layered " + layered);
            // The valley's side shows them, at the far levels too.
            for (int voxel = 1; voxel <= 8; voxel *= 2) for (int k = 0; k < 400; k++) {
                int bx = x + k % 20 * 45, bz = z + 400 + k / 20 * 40, y = v3.surfaceY(bx, bz);
                if (v3.layers(bx, bz) != null) assertEquals(v3.layers(bx, bz).at(y), v3.surface(bx, bz, y, Integer.MIN_VALUE, 4, voxel, null).top(), "voxel " + voxel);
            }
        });
    }

    /** A dune is sand whichever way it faces and however steep it is, and the line where it rains too much for dunes is
     * frayed. That line is asked for in the Simpson Desert: the baked map names the sand sea of the Namib, whatever the rain. */
    @Test void dunesEndAtAFrayedLine() throws Exception {
        for (double rise : new double[] {0.62, 0.73}) for (double turn : new double[] {0, 45, 90}) {
            double east = rise * Math.cos(Math.toRadians(turn)), south = rise * Math.sin(Math.toRadians(turn));
            worlds(new double[] {-24.73, 15.47}, (dx, dz) -> 900 + dx * east + dz * south, ClimateSource.BWH, 30, 33, 45, WorldCoverSource.BARE, (v2, v3, x, z) -> {
                int sand = 0;
                for (int k = 0; k < 400; k++) {
                    int bx = x + k % 20 * 5, bz = z + k / 20 * 5;
                    if (v3.surface(bx, bz, v3.surfaceY(bx, bz), Integer.MIN_VALUE, 4, 1, null).top().is(Blocks.RED_SAND)) sand++;
                }
                assertEquals(400, sand, rise + " towards " + turn);
            });
        }
        for (int rain : new int[] {130, 150, 170}) worlds(new double[] {-24.5, 137.5}, CanyonBedsTest::dunes, ClimateSource.BWH, 30, 33, rain, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            int dunes = 0, all = 0;
            for (int k = 0; k < 900; k++) {
                int bx = x + k % 30 * 97, bz = z + k / 30 * 97;
                if (v2.layers(bx, bz) == null) continue;
                all++;
                if (v3.layers(bx, bz) == null) dunes++;
            }
            assertTrue(all > 800 && (rain == 130 ? dunes == all : rain == 170 ? dunes == 0 : dunes > 150 && dunes < 750), rain + " mm: " + dunes + " of " + all);
        });
    }

    /** A sand plain that climbs a few metres in a hundred is no lone rock over its own low side. */
    @Test void aSlopingPlainStaysSand() throws Exception {
        worlds(ULURU, (dx, dz) -> loneRock(dx, dz) + Math.max(-150, Math.min(150, dz * 0.03)), ClimateSource.BWH, 300, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) -> {
            assertTrue(tops(v3, x, z, 0, CanyonBedsTest::ribs) > 0.95);
            for (int level = 0; level <= 1; level++) {
                double sand = tops(v3, x - 2600, z, level, s -> s.is(Blocks.RED_SAND));
                assertTrue(sand > 0.35, "level " + level + " " + sand);
            }
        });
    }

    /**
     * A quick stand-in of an island without a rock class asks for no elevation finer than its own level's and no climate row it does not
     * hold, and still shows the lava the finished terrain has. Low islands no map knows, as sand on a reef, are no lava.
     */
    @Test void quickStandInsOfUnmappedIslandsReadNothingFine() throws Exception {
        var zoom = EarthGenerator.class.getDeclaredMethod("zoom", int.class);
        zoom.setAccessible(true);
        for (int height : new int[] {600, 40}) for (int cover : new int[] {WorldCoverSource.BARE, WorldCoverSource.SHRUBLAND}) {
            // Shrubland in a climate of dry summers, whose pale rock asks for lava too.
            boolean shrubs = cover == WorldCoverSource.SHRUBLAND;
            HttpServer chelsa = EarthForestPlacementTest.chelsa(2932, 2982, 3000, shrubs ? ClimateSource.CSA : ClimateSource.BSH);
            double[] at = height > 100 ? new double[] {17.07, -25.17} : new double[] {1.87, -157.4};
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], (dx, dz) -> height, (dx, dz) -> cover);
                 var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
                var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null);
                earth.data(null, true, false);
                earth.enableReliefV3();
                climate.prefetchCoarse(at[0] - 4, at[1] - 4, at[0] + 4, at[1] + 4);
                long rows = climate.stats().downloads();
                for (int level = 8; level >= 5; level--) {
                    int black = 0, all = 0;
                    earth.previewing(level);
                    try {
                        for (int k = 0; k < 400; k++) {
                            var top = earth.previewSurface(level, world.homeX + k % 20 * 97, world.homeZ + k / 20 * 89, SEA + height, Integer.MIN_VALUE, 0).top();
                            all++;
                            if (top.is(Blocks.SMOOTH_BASALT) || top.is(Blocks.BLACKSTONE)) black++;
                        }
                    } finally { earth.previewing(0); }
                    assertTrue(world.maxTerrariumZoom.get() <= (int) zoom.invoke(earth, level), "level " + level + " read zoom " + world.maxTerrariumZoom.get());
                    assertEquals(rows, climate.stats().downloads(), "level " + level + " asked for climate");
                    if (!shrubs) assertTrue(height > 100 ? black > all / 2 : black == 0, "level " + level + ", " + height + " m: " + black);
                }
            } finally { chelsa.stop(0); }
        }
    }

    /** Volcanic islands the rock map leaves out altogether have no beds; an island it knows as sediment keeps them. */
    @Test void islandsWithoutAnyRockClassAreVolcanoes() throws Exception {
        for (double[] at : new double[][] {{17.07, -25.17}, {16.6, -24.27}}) worlds(at, CanyonBedsTest::canyon, ClimateSource.BSH, 300, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            assertNotNull(v2.layers(x, z + 700));
            for (int d = -900; d <= 900; d += 50) assertNull(v3.layers(x + d, z + d));
            int black = 0, all = 0;
            for (int k = 0; k < 400; k++) {
                BlockState top = v3.surface(x + k * 3, z + 700 + k % 7, SEA + 1200, Integer.MIN_VALUE, 5, 1, null).top();
                assertTrue(!top.getBlock().getDescriptionId().endsWith("terracotta"), top.toString());
                all++;
                if (top.is(Blocks.SMOOTH_BASALT) || top.is(Blocks.BLACKSTONE) || top.is(Blocks.TUFF)) black++;
            }
            assertTrue(black > all / 2, black + " of " + all);
        });
        // Qeshm, in the Persian Gulf: salt and sandstone, and on the map.
        worlds(new double[] {26.8, 55.9}, CanyonBedsTest::canyon, ClimateSource.BWH, 150, WorldCoverSource.BARE, (v2, v3, x, z) -> assertNotNull(v3.layers(x, z + 700)));
    }

    private static int count(EarthGenerator earth, int x, int z, Block... of) {
        int n = 0;
        for (int k = 0; k < 6000; k++) {
            BlockState top = earth.surface(x + k % 80 * 7, z + k / 80 * 7, SEA + (int) EarthForestPlacementTest.HEIGHT, Integer.MIN_VALUE, 0, 1 << k % 4, null).top();
            for (Block b : of) if (top.is(b)) { n++; break; }
        }
        return n;
    }

    private static final Block[] DRY = {Blocks.COARSE_DIRT, Blocks.DIRT, Blocks.GRAVEL, Blocks.TUFF, Blocks.ANDESITE, Blocks.PACKED_MUD, Blocks.DIORITE};

    /** The climate map calls the wet high Andes Mediterranean. They are green; the lands with a dry summer, and the Andes' own dry valleys, are not. */
    @Test void wetTropicalHighlandsAreGreenAndSummerDryCountryIsNot() throws Exception {
        DoubleBinaryOperator level = (dx, dz) -> EarthForestPlacementTest.HEIGHT;
        for (int cover : new int[] {WorldCoverSource.GRASSLAND, WorldCoverSource.SHRUBLAND, WorldCoverSource.CROPLAND})
            for (double[] at : new double[][] {{4.98, -73.77}, {-13.2, -72.2}}) worlds(at, level, ClimateSource.CSB, 12, 13, 1200, cover, (v2, v3, x, z) -> {
                assertEquals(0, count(v3, x, z, DRY), "cover " + cover);
                assertTrue(count(v2, x, z, DRY) > (cover == WorldCoverSource.CROPLAND ? 0 : 900), "v2 cover " + cover + " " + count(v2, x, z, DRY));
            });
        // The same climate and rain where summers are dry, and the tropics where the year brings little rain.
        for (double[] at : new double[][] {{38.4, -122.7, 1200}, {37.39, -5.99, 1200}, {37.35, 22.35, 1200}, {-34.1, -70.95, 1200}, {-33.75, 19.1, 1200}, {-31.95, 116.1, 1200}, {-13.2, -72.2, 500}})
            worlds(at, level, ClimateSource.CSB, 12, 13, (int) at[2], WorldCoverSource.GRASSLAND, (v2, v3, x, z) ->
                assertTrue(count(v3, x, z, DRY) > 1500, at[0] + ": " + count(v3, x, z, DRY)));
        // Clearings in mapped forest, which forest v2 opens where the canopy map reads bare, and warm slopes that would be garrigue where summers are dry.
        for (double[] at : new double[][] {{4.98, -73.77}, {-13.2, -72.2}}) worlds(at, level, ClimateSource.CSB, 12, 13, 1200, WorldCoverSource.TREE_COVER, (v2, v3, x, z) -> {
            for (EarthGenerator earth : List.of(v2, v3)) { earth.setCanopyReadings((cx, cz) -> 0); earth.enableForestV2(); }
            assertEquals(0, count(v3, x, z, DRY));
            assertTrue(count(v2, x, z, DRY) > 900, "v2 clearings " + count(v2, x, z, DRY));
        });
        for (int cover : new int[] {WorldCoverSource.SHRUBLAND, WorldCoverSource.GRASSLAND}) worlds(new double[] {-7.2, -78.5}, level, ClimateSource.CSB, 17, 20, 900, cover, (v2, v3, x, z) -> {
            assertEquals(0, count(v3, x, z, DRY), "warm, cover " + cover);
            assertTrue(count(v2, x, z, DRY) > 900);
        });
        // Just inside the tropics but with real summers, as the north of the Sierra Madre Occidental has, it is dry; and no line runs along the tropic.
        for (double lat : new double[] {23.2, 23.6}) worlds(new double[] {lat, -104.5}, level, ClimateSource.CSB, 14, 18.5, 1000, WorldCoverSource.GRASSLAND, (v2, v3, x, z) ->
            assertTrue(count(v3, x, z, DRY) > 1500, lat + ": " + count(v3, x, z, DRY)));
        // Bare ground up there stays bare.
        worlds(new double[] {4.98, -73.77}, level, ClimateSource.CSB, 12, 13, 1200, WorldCoverSource.BARE, (v2, v3, x, z) -> assertTrue(count(v3, x, z, Blocks.GRASS_BLOCK) < 3000));
    }
}
