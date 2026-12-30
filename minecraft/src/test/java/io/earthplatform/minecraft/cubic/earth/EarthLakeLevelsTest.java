package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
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
            try (var tiles = new TerrariumTileSource(world.base.resolve("terrarium/"), heights, true, 128, 8, Duration.ofSeconds(10));
                 var cover = new WorldCoverSource(world.base.resolve("worldcover/"), land, true, 64, 8, Duration.ofSeconds(10))) {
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
            try (var tiles = new TerrariumTileSource(world.base.resolve("terrarium/"), heights, false, 128, 8, Duration.ofSeconds(10));
                 var cover = new WorldCoverSource(world.base.resolve("worldcover/"), land, false, 64, 8, Duration.ofSeconds(10))) {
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
    void aLakeSurveyedUnderTheSeaRisesAsOne() throws Exception {
        // Its ground reads 1 to 3 m under the sea's level, in country 5 m above it.
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> Math.hypot(x, z) < RADIUS - 40 ? -2 + Math.clamp(x / RADIUS, -1, 1) : 5, LAKE)) {
            int[] columns = columns(world, generator(world, 4), inOrder(), 4);
            assertEquals(Set.of(SEA), levels(columns));
            assertEquals(0, under(columns));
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
}
