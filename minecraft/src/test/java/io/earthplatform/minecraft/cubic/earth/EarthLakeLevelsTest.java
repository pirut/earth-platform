package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.geography.globe.LocalServers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@link LakeLevels} in the world: columns, shores and the far terrain of worlds with {@code earth.hydrology=v4} (#329, #400). */
@Timeout(120)
class EarthLakeLevelsTest {
    private static final int DRY = EarthGenerator.DRY, SEA = EarthGenerator.SEA, HALF = 200;
    private static final double RADIUS = 160;
    /** Inkerman (#329): a lake whose ground, water and shore alike, the survey climbs by 15 m from west to east. */
    private static final DoubleBinaryOperator CLIMBS = (x, z) -> 100 + 7.5 * Math.clamp(x / RADIUS, -1, 1);
    private static final IntBinaryOperator LAKE = (x, z) ->
            x * x + z * z < RADIUS * RADIUS ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static EarthGenerator generator(SyntheticWorld world, TerrariumTileSource tiles, WorldCoverSource cover, int hydrology) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), tiles, cover, null, null);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        return generator;
    }

    private static EarthGenerator generator(SyntheticWorld world, int hydrology) { return generator(world, world.tiles, world.cover, hydrology); }

    /** Ground and water of every column within {@link #HALF} blocks of home, asked in an order of its own. */
    private static int[] columns(SyntheticWorld world, EarthGenerator generator, List<Integer> order, int threads) throws Exception {
        int side = 2 * HALF;
        int[] all = new int[2 * side * side];
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> parts = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int from = t;
                parts.add(pool.submit(() -> {
                    int[] out = new int[2];
                    for (int k = from; k < order.size(); k += threads) {
                        int at = order.get(k);
                        generator.ground(world.homeX - HALF + at % side, world.homeZ - HALF + at / side, out);
                        all[2 * at] = out[0];
                        all[2 * at + 1] = out[1];
                    }
                }));
            }
            for (Future<?> part : parts) part.get();
        }
        return all;
    }

    private static List<Integer> inOrder() {
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < 4 * HALF * HALF; k++) order.add(k);
        return order;
    }

    private static Set<Integer> levels(int[] columns) {
        Set<Integer> levels = new HashSet<>();
        for (int k = 1; k < columns.length; k += 2) if (columns[k] != DRY) levels.add(columns[k]);
        return levels;
    }

    /** Dry columns beside water that stands over them. */
    private static int under(int[] columns) {
        int side = 2 * HALF, under = 0;
        for (int j = 1; j < side - 1; j++) for (int i = 1; i < side - 1; i++) {
            int k = j * side + i;
            if (columns[2 * k + 1] != DRY) continue;
            for (int o : new int[] {k + 1, k - 1, k + side, k - side}) if (columns[2 * o + 1] != DRY && columns[2 * k] < columns[2 * o + 1]) { under++; break; }
        }
        return under;
    }

    @Test
    void aLakeOnClimbingGroundLiesLevelAndItsShoreMeetsIt() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(CLIMBS, LAKE)) {
            int[] before = columns(world, generator(world, 3), inOrder(), 4), after = columns(world, generator(world, 4), inOrder(), 4);
            assertTrue(levels(before).size() > 1, "v3 keeps its steps: " + levels(before));
            assertEquals(1, levels(after).size(), "one level, got " + levels(after));
            assertEquals(0, under(after), "no shore lies under the water");
            for (int k = 0; k < after.length; k += 2) if (after[k + 1] != DRY) assertTrue(after[k] < after[k + 1], "water over its bed");
        }
    }

    @Test
    void nearAndFarTerrainHaveTheSameLake() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(CLIMBS, LAKE)) {
            EarthGenerator generator = generator(world, 4);
            int[] out = new int[2];
            generator.ground(world.homeX, world.homeZ, out);
            int level = out[1];
            for (int far = 1; far <= 5; far++) {
                int voxel = 1 << far, water = 0;
                for (int dz = -HALF; dz < HALF; dz += voxel) for (int dx = -HALF; dx < HALF; dx += voxel) {
                    generator.farGround(far, world.homeX + dx, world.homeZ + dz, out);
                    if (out[1] == DRY) continue;
                    water++;
                    assertEquals(level, out[1], "level " + far + " at " + dx + ", " + dz);
                }
                assertTrue(water > 0);
            }
        }
    }

    @Test
    void theSameBlocksComeFromAnyOrderAndAnyThread() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(CLIMBS, LAKE)) {
            int[] first = columns(world, generator(world, 4), inOrder(), 1);
            List<Integer> order = inOrder();
            Collections.reverse(order);
            assertArrayEquals(first, columns(world, generator(world, 4), order, 1));
            Collections.shuffle(order, new Random(329));
            assertArrayEquals(first, columns(world, generator(world, 4), order, 8));
        }
    }

    @Test
    void aRestartAndAMissingTileChangeNoLake(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(CLIMBS, LAKE)) {
            Path heights = folder.resolve("heights"), land = folder.resolve("cover"), away = folder.resolve("away");
            int[] first;
            try (var tiles = new TerrariumTileSource(world.terrariumBase, heights, true, 128, 8, Duration.ofSeconds(10));
                 var cover = new WorldCoverSource(world.coverBase, land, true, 64, 8, Duration.ofSeconds(10))) {
                first = columns(world, generator(world, tiles, cover, 4), inOrder(), 4);
            }
            // Started again, without a network and with one height tile of the finder's zoom gone.
            Path gone;
            try (var files = Files.walk(heights)) {
                List<Path> twelve = files.filter(Files::isRegularFile).filter(file -> heights.relativize(file).toString().replace('\\', '/').matches("(.*/)?12/.*")).sorted().toList();
                assertFalse(twelve.isEmpty(), "heights of zoom 12 are cached");
                gone = twelve.getFirst();
                for (Path file : twelve) {
                    Path to = away.resolve(heights.relativize(file));
                    Files.createDirectories(to.getParent());
                    Files.move(file, to);
                }
            }
            try (var tiles = new TerrariumTileSource(world.terrariumBase, heights, false, 128, 8, Duration.ofSeconds(10));
                 var cover = new WorldCoverSource(world.coverBase, land, false, 64, 8, Duration.ofSeconds(10))) {
                EarthGenerator again = generator(world, tiles, cover, 4);
                assertThrows(MissingTerrainException.class, () -> again.ground(world.homeX, world.homeZ, new int[2]));
                assertThrows(MissingTerrainException.class, () -> again.ground(world.homeX + 40, world.homeZ, new int[2]), "nothing half known is kept");
                try (var files = Files.walk(away)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) Files.move(file, heights.resolve(away.relativize(file)));
                }
                assertTrue(Files.exists(gone));
                assertArrayEquals(first, columns(world, again, inOrder(), 4));
            }
        }
    }

    @Test
    void aLakeUnderTheSeasLevelKeepsItsOwn() throws Exception {
        // A polder's lake, a pit in high country, Badwater in Death Valley, and Lake Assal's shape, far below its banks: 30 m, up a slope of one in six that the water laps onto.
        for (int[] of : new int[][] {{-5, -3}, {-2, 5}, {-86, -80}, {-155, -125}}) {
            int level = of[0], bank = of[1];
            try (SyntheticWorld world = new SyntheticWorld((x, z) -> Math.clamp(level + (Math.hypot(x, z) - RADIUS + 24) / 6, level, bank), LAKE)) {
                int[] columns = columns(world, generator(world, 4), inOrder(), 4);
                assertEquals(Set.of(SEA + level), levels(columns), "banks at " + bank);
                assertEquals(0, under(columns));
            }
        }
    }

    @Test
    void aPondBehindABarOfTheSeaHasOneLevel() throws Exception {
        // The sea lies 20 blocks south of a pond whose water the survey reads at 1.6 m.
        IntBinaryOperator water = (x, z) -> z >= 120 ? WorldCoverSource.NO_DATA : Math.abs(x) < 150 && z >= -150 && z < 100 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> z >= 120 ? -10 : z >= 100 ? 3 : 1.6, water)) {
            int[] columns = columns(world, generator(world, 4), inOrder(), 4);
            Set<Integer> levels = new HashSet<>();
            int side = 2 * HALF;
            for (int k = 0; k < side * side; k++) if (k / side - HALF < 108 && columns[2 * k + 1] != DRY) levels.add(columns[2 * k + 1]);
            assertEquals(1, levels.size(), "levels " + levels);
        }
    }

    @Test
    void anInterruptedThreadLeavesItsTerrainForLater() throws Exception {
        // A lake with a hole in its bed, whose depth is asked for beside the level.
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> Math.hypot(x, z) < 60 ? 85 : 100, LAKE)) {
            EarthGenerator generator = generator(world, 4);
            var field = EarthGenerator.class.getDeclaredField("lakeLevels");
            field.setAccessible(true);
            LakeLevels real = (LakeLevels) field.get(generator);
            int[] out = new int[2];
            // The lake's level at this column is in the thread's memo now, so the next question is for its lowest bed.
            generator.ground(world.homeX, world.homeZ, out);
            CountDownLatch reading = new CountDownLatch(1), go = new CountDownLatch(1);
            LakeLevels slow = new LakeLevels((x, z) -> Math.hypot(x - world.homeX, z - world.homeZ) < RADIUS ? LakeLevels.Water.LAKE : LakeLevels.Water.NONE, (x, z) -> {
                reading.countDown();
                try { go.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                return 100;
            });
            field.set(generator, slow);
            Thread other = Thread.ofVirtual().start(() -> slow.at(world.homeX, world.homeZ));
            reading.await();
            Thread.currentThread().interrupt();
            assertThrows(MissingTerrainException.class, () -> generator.ground(world.homeX, world.homeZ, out));
            Thread.interrupted();
            go.countDown();
            other.join();
            field.set(generator, real);
        }
    }

    @Test
    void farTerrainOfLevelLakesIsKeptApart() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(CLIMBS, LAKE)) {
            assertEquals("", generator(world, 3).farFingerprint());
            assertEquals("hydrology=v4", generator(world, 4).farFingerprint());
        }
    }

    @Test
    void aSliverBesideALakeHasTheLakesLevel() throws Exception {
        // A strip 16 blocks wide lies 10 off the lake's east shore, on ground 4 m higher.
        IntBinaryOperator water = (x, z) -> x >= -120 && x < 80 && Math.abs(z) < 120 || x >= 90 && x < 106 && Math.abs(z) < 16
                ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x < 84 ? 100 : 104, water)) {
            assertEquals(Set.of(SEA + 100), levels(columns(world, generator(world, 4), inOrder(), 4)));
        }
    }

    @Test
    void previewsAndOlderWorldsKeepTheirRules() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(CLIMBS, LAKE)) {
            EarthGenerator old = generator(world, 3), now = generator(world, 4);
            assertFalse(old.levelLakes());
            assertTrue(now.levelLakes());
            int[] a = new int[2], b = new int[2];
            old.previewing(3);
            now.previewing(3);
            try {
                for (int d = -HALF; d < HALF; d += 8) {
                    old.farGround(3, world.homeX + d, world.homeZ, a);
                    now.farGround(3, world.homeX + d, world.homeZ, b);
                    assertArrayEquals(a, b, "preview at " + d);
                }
            } finally {
                old.previewing(0);
                now.previewing(0);
            }
        }
    }

    @Test
    void aTidalRiverJoinsTheSeaHoweverLongAndWhoeverAsksFirst() throws Exception {
        // The sea lies east of home, and a river a kilometre wide runs 150 km inland, farther than v3's search follows it.
        int mouth = 2000, spring = -150_000;
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x >= mouth ? -10 : Math.abs(z) < 512 ? 1.4 : 9,
                (x, z) -> x >= mouth ? WorldCoverSource.NO_DATA : x >= spring && Math.abs(z) < 512 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            // v3's search ends some 130 km from the sea, and what it finds there stands for the cells round it.
            int[] far = {-128_000, -134_000, -140_000, -129_500, -127_000, -30_000};
            EarthGenerator up = generator(world, 4), down = generator(world, 4), old = generator(world, 3);
            int[] out = new int[2];
            for (int k = 0; k < far.length; k++) {
                up.ground(world.homeX + far[k], world.homeZ, out);
                assertEquals(SEA, out[1], "at " + far[k]);
                down.ground(world.homeX + far[far.length - 1 - k], world.homeZ, out);
                assertEquals(SEA, out[1], "at " + far[far.length - 1 - k]);
            }
            old.ground(world.homeX - 140_000, world.homeZ, out);
            assertEquals(SEA + 1, out[1], "v3 is left as it is");
        }
    }

    @Test
    void drownedLandTakesItsOwnReservoirsLevelRightUpToIt() throws Exception {
        // A reservoir at 100 m west of home, low land east of it that its water drowned, and beyond that a pond at 125 m
        // on the rim. A gap 30 blocks wide in the bank leads from the reservoir down to that land.
        IntBinaryOperator water = (x, z) -> x >= -400 && x < 0 && Math.abs(z) < 300 || x >= 250 && x < 400 && Math.abs(z) < 100 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator ground = (x, z) -> x >= 225 ? 125 : x < 6 ? 100 : Math.abs(z) < 15 ? 90 : x < 30 ? 101 : 96;
        try (SyntheticWorld world = new SyntheticWorld(ground, water)) {
            EarthGenerator generator = generator(world, 4);
            drown(generator, world, water, ground);
            int[] out = new int[2];
            generator.ground(world.homeX - 150, world.homeZ, out);
            assertEquals(SEA + 100, out[1]);
            generator.ground(world.homeX + 320, world.homeZ, out);
            assertEquals(SEA + 125, out[1]);
            for (int z = -50; z <= 50; z += 25) for (int x = 0; x < 150; x++) {
                if (z != 0 && x < 40) continue;
                generator.ground(world.homeX + x, world.homeZ + z, out);
                // Right at the shore the survey's ground still climbs.
                if (out[1] == DRY) assertTrue(x < 12 && out[0] >= SEA + 100 && out[0] <= SEA + 101 && ground.applyAsDouble(x, z) > 99, "dry at " + x + ", " + z + ": " + out[0]);
                else assertEquals(SEA + 100, out[1], "at " + x + ", " + z);
            }
        }
    }

    /** Has the generator take both waters for drowned, and the land between them for land under the reservoir. */
    static void drown(EarthGenerator generator, SyntheticWorld world, IntBinaryOperator water, DoubleBinaryOperator ground) throws Exception {
        drown(generator, world, water, ground, (x, z) -> x < 0 ? 100 : 125, (x, z) -> x >= 0 && x < 225 && Math.abs(z) < 290 ? 100 : Double.NaN);
    }

    /** As above, with the level each sample of water drowned at, and each of land was drowned to, or NaN. */
    @SuppressWarnings("unchecked")
    private static void drown(EarthGenerator generator, SyntheticWorld world, IntBinaryOperator water, DoubleBinaryOperator ground, DoubleBinaryOperator levels, DoubleBinaryOperator lands) throws Exception {
        var field = EarthGenerator.class.getDeclaredField("surveys");
        field.setAccessible(true);
        var surveys = (EarthGenerator.HydroCache<Object>) field.get(generator);
        var survey = Class.forName(EarthGenerator.class.getName() + "$Survey").getDeclaredConstructor(float[].class, byte[].class, double.class, long[].class);
        survey.setAccessible(true);
        int homeX = Math.floorDiv(world.homeX, 1024), homeZ = Math.floorDiv(world.homeZ, 1024);
        for (int cz = homeZ - 2; cz <= homeZ + 2; cz++) for (int cx = homeX - 2; cx <= homeX + 2; cx++) {
            float[] samples = new float[256], land = new float[256], heights = new float[256];
            byte[] kinds = new byte[256];
            long[] drowned = new long[4], mapped = new long[8];
            for (int k = 0; k < 256; k++) {
                int x = cx * 1024 + k % 16 * 64 + 32 - world.homeX, z = cz * 1024 + k / 16 * 64 + 32 - world.homeZ;
                int code = water.applyAsInt(x, z);
                if (code == WorldCoverSource.NO_DATA) mapped[4 + (k >> 6)] |= 1L << (k & 63);
                boolean wet = code == WorldCoverSource.WATER;
                double level = wet ? levels.applyAsDouble(x, z) : Double.NaN;
                heights[k] = (float) ground.applyAsDouble(x, z);
                samples[k] = (float) level;
                land[k] = wet ? Float.NaN : (float) lands.applyAsDouble(x, z);
                kinds[k] = (byte) (wet ? 1 : 0);
                if (!wet) continue;
                if (!Double.isNaN(level)) drowned[k >> 6] |= 1L << (k & 63);
                mapped[k >> 6] |= 1L << (k & 63);
            }
            long key = it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL);
            generator.reaches.put(key, new EarthGenerator.Reaches(new double[0], new boolean[0], samples, drowned, new long[4], new long[4], new long[4], land));
            generator.waterCells.put(key, new EarthGenerator.WaterCell(100, 1, 0, new long[4]));
            surveys.put(key, survey.newInstance(heights, kinds, 0.0, new long[4]));
            generator.mayDrown.put(key, true);
            generator.coverWater.put(key, mapped);
        }
    }

    /** A lagoon whose ground the survey reads up to 30 m high and low, a beach and a town 440 m wide, and the ocean; hills on its other side. */
    private static final IntBinaryOperator LAGOON = (x, z) -> x >= 600 ? WorldCoverSource.NO_DATA : LAKE.applyAsInt(x, z);
    private static final DoubleBinaryOperator BLURRED = (x, z) -> x >= 600 ? -10 : x < -300 ? 5 + 0.3 * (-300 - x) : Math.hypot(x, z) > RADIUS + 8 ? 5 : 2 + 26 * Math.sin(x / 19 + 1) * Math.cos(z / 23);

    @Test
    void aLagoonWhoseGroundTellsNothingIsTheSeasNearAndFar() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(BLURRED, LAGOON)) {
            int[] before = columns(world, generator(world, 3), inOrder(), 4), after = columns(world, generator(world, 4), inOrder(), 4);
            assertTrue(levels(before).size() > 3, "v3 keeps its steps: " + levels(before));
            assertEquals(Set.of(SEA), levels(after));
            assertEquals(0, under(after), "its banks hold it");
            int side = 2 * HALF;
            for (int k = 0; k < side * side; k++) if (after[2 * k + 1] != DRY) assertTrue(after[2 * k] < SEA && after[2 * k] > SEA - 30, "no bed is the survey's: " + after[2 * k]);
            List<Integer> order = inOrder();
            Collections.shuffle(order, new Random(329));
            assertArrayEquals(after, columns(world, generator(world, 4), order, 8));
            EarthGenerator generator = generator(world, 4);
            int[] out = new int[2];
            for (int far = 1; far <= 7; far++) {
                int voxel = 1 << far, water = 0;
                for (int dz = -128; dz < 128; dz += voxel) for (int dx = -128; dx < 128; dx += voxel) {
                    generator.farGround(far, world.homeX + dx, world.homeZ + dz, out);
                    if (out[1] == DRY) continue;
                    water++;
                    assertEquals(SEA, out[1], "level " + far + " at " + dx + ", " + dz);
                }
                assertTrue(water > 0, "level " + far);
            }
            // One sheet has one color, the sea's.
            Set<String> colors = new HashSet<>();
            for (int k = 0; k < side * side; k += 97) if (after[2 * k + 1] != DRY)
                colors.add(generator.surface(world.homeX - HALF + k % side, world.homeZ - HALF + k / side, after[2 * k], after[2 * k + 1], 0).biome().unwrapKey().orElseThrow().location().getPath());
            assertFalse(colors.contains("river"), "colors " + colors);
        }
    }

    /**
     * Each cell judges drowned water by its own surroundings, so the land beside a lagoon may have been drowned to a level none of the lagoon's
     * samples has, or none of them may be drowned in the next cell, or those nearest may have their middle on land. It is the lagoon's
     * bank all the same. Land another water drowned to that very level stays that water's.
     */
    @Test
    void aBankIsTheLagoonsWhateverTheNextCellReadUnlessAnotherWaterDrownedIt() throws Exception {
        for (double level : new double[] {8.5, 6.8, Double.NaN}) for (int coarse : new int[] {0, 24}) for (boolean pond : new boolean[] {false, true}) {
            IntBinaryOperator seen = (x, z) -> x >= 600 ? WorldCoverSource.NO_DATA : Math.hypot(x, z) < RADIUS + coarse || pond && x < -350 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
            DoubleBinaryOperator ground = (x, z) -> x < -300 ? 5 : BLURRED.applyAsDouble(x, z);
            try (SyntheticWorld world = new SyntheticWorld(ground, (x, z) -> pond && x < -350 && x > -900 ? WorldCoverSource.WATER : LAGOON.applyAsInt(x, z))) {
                EarthGenerator generator = generator(world, 4);
                drown(generator, world, seen, ground, (x, z) -> x < -300 ? 8.5 : level, (x, z) -> x < 250 ? 8.5 : Double.NaN);
                int[] out = new int[2];
                int flooded = 0;
                for (int z = -240; z <= 240; z += 8) for (int x = -300; x <= 200; x += 4) {
                    double off = Math.hypot(x, z);
                    if (off < RADIUS + 12 || off > 230) continue;
                    generator.ground(world.homeX + x, world.homeZ + z, out);
                    if (out[1] != DRY) { flooded++; if (!pond) fail("lagoon at " + level + ", coarse " + coarse + ": water " + out[1] + " at " + x + ", " + z); }
                }
                if (pond && level != 8.5) assertTrue(flooded > 0, "the other water keeps its land");
            }
        }
    }

    @Test
    void aLagoonInTheTropicsHasOneColor() throws Exception {
        // Rio's stood in two: turquoise over what passed for shallows along its banks, blue in its middle.
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, -22.973, -43.212, BLURRED, LAGOON)) {
            EarthGenerator generator = generator(world, 4);
            int[] out = new int[2];
            for (int voxel = 1, level = 0; level <= 4; voxel *= 2, level++) {
                Set<String> colors = new HashSet<>();
                for (int dz = -170; dz < 170; dz += Math.max(7, voxel)) for (int dx = -170; dx < 170; dx += Math.max(7, voxel)) {
                    int x = world.homeX + dx, z = world.homeZ + dz;
                    if (level == 0) generator.ground(x, z, out); else generator.farGround(level, x, z, out);
                    if (out[1] == DRY) continue;
                    colors.add(String.valueOf((level == 0 ? generator.surface(x, z, out[0], out[1], 0) : generator.farSurface(level, x, z, out[0], out[1], 0)).biome().value().getWaterColor()));
                }
                assertEquals(1, colors.size(), "level " + level + " " + colors);
            }
        }
    }

    /** A barrier lagoon on a flat coast, read a block under the sea, with no hill anywhere. */
    @Test
    void aLagoonOnAFlatCoastIsTheSeasFromEveryDistance() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> x >= 1100 ? -10 : Math.hypot(x, z) < 708 ? -1.5 : 3,
                (x, z) -> x >= 1100 ? WorldCoverSource.NO_DATA : Math.hypot(x, z) < 700 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            EarthGenerator generator = generator(world, 4);
            int[] out = new int[2];
            generator.ground(world.homeX, world.homeZ, out);
            assertEquals(SEA, out[1]);
            for (int far = 1; far <= 8; far++) for (int dz = -512; dz <= 512; dz += 128) for (int dx = -512; dx <= 512; dx += 128) {
                if (Math.hypot(dx, dz) > 540) continue;
                generator.farGround(far, world.homeX + dx, world.homeZ + dz, out);
                assertEquals(SEA, out[1], "level " + far + " at " + dx + ", " + dz);
            }
        }
    }

    /** Under a mountain, over ground that reads as steep as one: no shadow takes the water away from afar, and the island in it, which reads far under the sea, stays land. */
    @Test
    void aLagoonUnderAMountainKeepsItsWaterAndItsIslandFromEveryDistance() throws Exception {
        IntBinaryOperator water = (x, z) -> x >= 1100 ? WorldCoverSource.NO_DATA : Math.hypot(x, z) < 700 && !(Math.abs(x) < 130 && Math.abs(z) < 130) ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator ground = (x, z) -> x >= 1100 ? -10 : Math.hypot(x, z) > 708 ? x < -500 ? 5 + 0.9 * (-500 - x) : 5
                : Math.abs(x) < 140 && Math.abs(z) < 140 ? -25 : 2 + 30 * Math.sin(x / 55.0 + 1) * Math.cos(z / 60.0);
        try (SyntheticWorld world = new SyntheticWorld(ground, water)) {
            EarthGenerator generator = generator(world, 4);
            int[] out = new int[2], near = new int[2];
            for (int far = 0; far <= 7; far++) for (int dz = -576; dz <= 576; dz += 64) for (int dx = -576; dx <= 576; dx += 64) {
                double off = Math.hypot(dx, dz);
                if (far == 0) generator.ground(world.homeX + dx, world.homeZ + dz, out); else generator.farGround(far, world.homeX + dx, world.homeZ + dz, out);
                String at = "level " + far + " at " + dx + ", " + dz + ": " + out[0] + " " + out[1];
                if (off < 560 && Math.max(Math.abs(dx), Math.abs(dz)) > 200) assertEquals(SEA, out[1], at);
                // And its own bed, not the shallows of a sea, whose color is another.
                if (far > 5 && off < 560 && Math.max(Math.abs(dx), Math.abs(dz)) > 200) {
                    generator.farGround(5, world.homeX + dx, world.homeZ + dz, near);
                    assertEquals(near[0], out[0], 3, at);
                }
                if (Math.max(Math.abs(dx), Math.abs(dz)) <= 64) assertTrue(out[1] == DRY && out[0] >= SEA, at);
            }
        }
    }

    /** A tidal river 384 m wide is no open sea, though it joins it: a lake beside it keeps its level. */
    @Test
    void aTidalRiverIsNoOpenSea() throws Exception {
        for (int wide : new int[] {470, 1400}) {
            int bank = 700;
            try (SyntheticWorld world = new SyntheticWorld((x, z) -> z >= 4000 ? -10 : x >= bank && x < bank + wide ? -2 : Math.hypot(x, z) < RADIUS + 8 ? -1.3 : 4,
                    (x, z) -> z >= 4000 ? WorldCoverSource.NO_DATA : x >= bank && x < bank + wide ? WorldCoverSource.WATER : LAKE.applyAsInt(x, z))) {
                int[] out = new int[2];
                generator(world, 4).ground(world.homeX, world.homeZ, out);
                assertEquals(wide < 1000 ? SEA - 1 : SEA, out[1], wide + " blocks wide");
            }
        }
    }

    /**
     * A lake 900 m from the edge of a land cover file, whose neighbor the server refuses. Nobody can tell whether the sea lies there, so the lake is no
     * lagoon that stays one: with the file it is what it is in a world that never lacked it, whether that holds land or the sea. The same where an arm
     * of the lake itself runs into that file.
     */
    @Test
    void aLakeBesideARefusedFileIsJudgedAnewOnceTheFileComes() throws Exception {
        for (boolean arm : new boolean[] {false, true}) for (boolean ocean : new boolean[] {false, true}) for (int shore = 0; shore <= 2; shore++) {
            IntBinaryOperator water = (x, z) -> arm && x > 0 && Math.abs(z) < 48 ? WorldCoverSource.WATER : LAKE.applyAsInt(x, z);
            DoubleBinaryOperator lagoon = (x, z) -> Math.hypot(x, z) < RADIUS + 8 || arm && x > 0 && Math.abs(z) < 56 ? -1.3 : 5;
            try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, 36.2, -75.01, lagoon, water);
                 SyntheticWorld east = new SyntheticWorld(EarthShorelineTest.biomes, 36.2, -74.99, (x, z) -> 5, (x, z) -> ocean ? WorldCoverSource.NO_DATA : WorldCoverSource.GRASSLAND)) {
                int pinned = shore;
                withNeighbor(world, east, (cover, arrive) -> {
                    EarthGenerator late = generator(world, world.tiles, cover, 4);
                    if (pinned == 1) late.enableShoreV1();
                    if (pinned == 2) late.enableShoreV2();
                    int x = world.homeX, z = world.homeZ;
                    int[] out = new int[2], far = new int[2];
                    long mark = late.lackMark();
                    late.ground(x, z, out);
                    String of = (arm ? "an arm, " : "") + "shore v" + pinned + (ocean ? " by the sea" : " inland");
                    assertTrue(late.lackedSince(mark) != null, of + ": what is made of it hears that a file is lacking");
                    mark = late.lackMark();
                    late.ground(x - 40, z + 40, out);
                    assertTrue(late.lackedSince(mark) != null, of + ": and so does what is made of it later");
                    if (arm) {
                        // Neither the lake nor the water in that file is the sea for certain.
                        var answer = EarthGenerator.class.getDeclaredMethod("foundLake", int.class, int.class, int.class);
                        answer.setAccessible(true);
                        for (int dx : new int[] {0, 1200}) assertEquals(LakeLevels.UNKNOWN, answer.invoke(late, x + dx, z, 1), of + " at " + dx);
                    }
                    late.farGround(6, x, z, far);
                    arrive.call();
                    late.ground(x, z, out);
                    late.farGround(6, x, z, far);
                    assertEquals(ocean ? SEA : SEA - 1, out[1], of);
                    assertEquals(ocean ? SEA : SEA - 1, far[1], of + " from afar");
                    mark = late.lackMark();
                    late.ground(x + 1, z, out);
                    assertTrue(late.lackedSince(mark) == null, of + ": nothing is lacking any more");
                    EarthGenerator clean = generator(world, world.tiles, cover, 4);
                    if (pinned == 1) clean.enableShoreV1();
                    if (pinned == 2) clean.enableShoreV2();
                    int[] there = new int[2];
                    for (int dz = -200; dz <= 200; dz += 20) for (int dx = -200; dx <= 200; dx += 20) {
                        late.ground(x + dx, z + dz, out);
                        clean.ground(x + dx, z + dz, there);
                        assertArrayEquals(there, out, of + " at " + dx + ", " + dz);
                    }
                });
            }
        }
    }

    private interface Neighbor { void test(WorldCoverSource cover, java.util.concurrent.Callable<Void> arrive) throws Exception; }

    /** A world's land cover with its neighbor to the east, whose file the server refuses until told that it does so no more. */
    private static void withNeighbor(SyntheticWorld world, SyntheticWorld east, Neighbor test) throws Exception {
        var refused = new java.util.concurrent.atomic.AtomicBoolean(true);
        var gate = LocalServers.create();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            gate.createContext("/", exchange -> {
                try (exchange) {
                    String path = exchange.getRequestURI().getPath().substring(1);
                    boolean beside = path.contains("N36W075");
                    if (beside && refused.get()) { exchange.sendResponseHeaders(403, -1); return; }
                    var ask = java.net.http.HttpRequest.newBuilder((beside ? east : world).coverBase.resolve(path));
                    String range = exchange.getRequestHeaders().getFirst("Range");
                    if (range != null) ask.header("Range", range);
                    var answer = client.send(ask.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                    answer.headers().firstValue("Content-Range").ifPresent(value -> exchange.getResponseHeaders().set("Content-Range", value));
                    exchange.sendResponseHeaders(answer.statusCode(), answer.body().length == 0 ? -1 : answer.body().length);
                    exchange.getResponseBody().write(answer.body());
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            gate.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            gate.start();
            var base = java.net.URI.create("http://127.0.0.1:" + gate.getAddress().getPort() + "/");
            try (WorldCoverSource cover = new WorldCoverSource(base, null, true, 64, 8, Duration.ofSeconds(10))) {
                test.test(cover, () -> {
                    refused.set(false);
                    var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                    forget.setAccessible(true);
                    forget.invoke(cover);
                    int before = cover.arrivalCounter().getAsInt();
                    for (int wait = 0; wait < 1000 && cover.arrivalCounter().getAsInt() == before; wait++) {
                        cover.askRefused();
                        Thread.sleep(10);
                    }
                    return null;
                });
            }
        } finally { gate.stop(0); }
    }
}
