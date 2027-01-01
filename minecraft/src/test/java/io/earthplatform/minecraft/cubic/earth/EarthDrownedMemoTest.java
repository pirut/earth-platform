package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import it.unimi.dsi.fastutil.HashCommon;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercises drowned support and its far-ground caller with local synthetic terrain and hydrology. */
class EarthDrownedMemoTest {
    private static final float NAN = Float.NaN;
    private static final Class<?> MEMO = nested("DrownedMemo");
    private static final Class<?> SURVEY = nested("Survey");

    @BeforeAll
    static void bootRegistries() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    @Test
    void exactLevelsAndUnderSurviveNegativeBoundariesDryHitsAndCollisions() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND)) {
            CountingGenerator generator = new CountingGenerator(world);
            Object memo = newMemo();
            // (-1,-1) packs to -1L: it must not collide with an empty-slot sentinel.
            generator.support(-1, -1, new float[] {-412.25f, -410.5f, -411f, -410.5f},
                    new float[] {NAN, NAN, NAN, NAN});
            assertAnswer(generator, memo, -32, -32, -410.5, true);
            assertEquals(5, generator.lookups, "one centre check and four corner reaches on a miss");
            assertAnswer(generator, memo, 31, 31, -410.5, true);
            assertEquals(5, generator.lookups, "opposite ends of the same support square hit");

            generator.support(0, -1, new float[] {175.125f, NAN, NAN, NAN}, new float[] {NAN, 120, 130, 180});
            assertAnswer(generator, memo, 32, -32, 175.125, false);
            assertEquals(10, generator.lookups, "crossing x=32 starts a different support square");
            assertAnswer(generator, memo, 95, 31, 175.125, false);
            assertEquals(10, generator.lookups);

            generator.support(-2, -2, new float[] {NAN, NAN, NAN, NAN}, new float[] {10, 20, 30, 40});
            assertAnswer(generator, memo, -33, -33, Double.NaN, false);
            assertEquals(15, generator.lookups, "negative coordinates floor across the -32 boundary");
            assertAnswer(generator, memo, -96, -96, Double.NaN, false);
            assertEquals(15, generator.lookups, "NaN is a cached dry result");

            // Find a different full coordinate pair occupying (-1,-1)'s direct-mapped slot.
            int collision = 20;
            while (slot(collision, -7) != slot(-1, -1)) collision++;
            generator.support(collision, -7, new float[] {42.75f, 42.75f, NAN, NAN}, new float[] {NAN, NAN, 50, 51});
            assertAnswer(generator, memo, block(collision), block(-7), 42.75, true);
            assertEquals(20, generator.lookups);
            // Restore overlapping fixture cells before recomputing the evicted original square.
            generator.support(-1, -1, new float[] {-412.25f, -410.5f, -411f, -410.5f},
                    new float[] {NAN, NAN, NAN, NAN});
            assertAnswer(generator, memo, -32, -32, -410.5, true);
            assertEquals(25, generator.lookups, "a collision evicts, never aliases the full key");
            assertEquals(0, world.terrariumRequests.get());
        }
    }

    @Test
    void failuresAreNotPublishedAndLegacyCallsStillComputeEveryTime() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND)) {
            CountingGenerator generator = new CountingGenerator(world);
            Object memo = newMemo();
            generator.support(15, -17, new float[] {80.25f, 80.25f, 80.25f, 80.25f},
                    new float[] {NAN, NAN, NAN, NAN});
            generator.failAt = 3;
            InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                    () -> lookup(generator, memo, block(15), block(-17)));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            generator.failAt = -1;
            assertAnswer(generator, memo, block(15), block(-17), 80.25, true);
            assertEquals(8, generator.lookups, "retry performs the entire five-reach walk after a partial failure");
            assertAnswer(generator, memo, block(15), block(-17), 80.25, true);
            assertEquals(8, generator.lookups);

            Method legacy = EarthGenerator.class.getDeclaredMethod("drownedLevel", int.class, int.class, boolean[].class);
            legacy.setAccessible(true);
            for (int i = 0; i < 2; i++) {
                boolean[] under = new boolean[1];
                assertEquals(80.25, (double) legacy.invoke(generator, block(15), block(-17), under));
                assertTrue(under[0]);
            }
            assertEquals(18, generator.lookups, "the uncached path used by v1/v2/off remains uncached");
            assertEquals(0, world.terrariumRequests.get());
        }
    }

    @Test
    void failedCollisionPreservesTheOccupiedAnswer() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND)) {
            CountingGenerator generator = new CountingGenerator(world);
            Object memo = newMemo();
            generator.support(-1, -1, new float[] {40, 40, 40, 40}, new float[] {NAN, NAN, NAN, NAN});
            assertAnswer(generator, memo, -32, -32, 40, true);
            int collision = 20;
            while (slot(collision, -7) != slot(-1, -1)) collision++;
            generator.support(collision, -7, new float[] {80, 80, 80, 80}, new float[] {NAN, NAN, NAN, NAN});
            int x = block(collision);
            generator.failAt = generator.lookups + 3;
            InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                    () -> lookup(generator, memo, x, block(-7)));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            generator.failAt = -1;
            assertAnswer(generator, memo, -32, -32, 40, true);
            assertEquals(8, generator.lookups, "failed collision must leave the previous answer usable without a walk");
            assertAnswer(generator, memo, x, block(-7), 80, true);
            assertEquals(13, generator.lookups, "retry must compute the colliding answer in full");
        }
    }

    @Test
    void farGroundAllocatesAndReusesDrownedMemoOnlyForV3(@TempDir Path save) throws Exception {
        for (boolean under : new boolean[] {true, false}) {
            try (SyntheticWorld world = new SyntheticWorld((x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND)) {
                EarthGenerator[] generators = new EarthGenerator[CityEarthGenerator.Style.values().length + 1];
                generators[0] = world.generator;
                for (var style : CityEarthGenerator.Style.values()) {
                    generators[style.ordinal() + 1] = new CityEarthGenerator(1234, EarthShorelineTest.biomes,
                            world.generator.settings(), world.tiles, world.cover, null, null, null, null,
                            save.resolve(under + "-" + style.name()), false, style);
                }
                // From streets-v4 on, what is land follows the canals of the map too. Here the map has none.
                GeoPoint home = world.generator.grid().tryBlockCentre(world.homeX, world.homeZ);
                int tx = (int) ((home.longitude() + 180)*16384/360);
                int ty = (int) ((.5 - Math.log(Math.tan(Math.PI/4 + Math.toRadians(home.latitude())/2))/(2*Math.PI))*16384);
                for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++)
                    CityFixture.write(save.resolve(under + "-" + CityEarthGenerator.Style.STREETS_V4.name()), tx+i, ty+j, new byte[0]);
                // Stay inside one hydrology cell, away from the support-square boundaries.
                int sx = Math.floorDiv(world.homeX, 1024) * 16 + 4;
                int sz = Math.floorDiv(world.homeZ, 1024) * 16 + 4;
                int x = block(sx) + 16, z = block(sz) + 16;
                float level = under ? 40 : 12;
                float[] ground = under ? new float[] {NAN, NAN, NAN, NAN} : new float[] {NAN, 8, 8, 8};
                for (EarthGenerator generator : generators) {
                    assertNull(read(coverMemo(generator), "drowned"), "storage starts absent");
                    seedSupport(generator, new HashMap<>(), sx, sz,
                            new float[] {level, under ? level : NAN, under ? level : NAN, under ? level : NAN}, ground);
                }
                int[] expected = {EarthGenerator.SEA + (under ? 8 : 12),
                        under ? EarthGenerator.SEA + 40 : SurfaceGenerator.DRY};
                for (int i = 0; i < generators.length; i++) {
                    EarthGenerator generator = generators[i];
                    int[] actual = new int[2];
                    generator.farGround(1, x, z, actual);
                    assertArrayEquals(expected, actual, "initial terrain: style=" + i + ", under=" + under);
                    Object memo = read(coverMemo(generator), "drowned");
                    if (i > CityEarthGenerator.Style.HORIZON_V3.ordinal()) {
                        assertNotNull(memo, "v3 and later allocate through farGround");
                        assertEquals(256, ((long[]) read(memo, "keys")).length);
                        int slot = slot(sx, sz);
                        assertTrue(((boolean[]) read(memo, "valid"))[slot]);
                        assertEquals(pack(sx, sz), ((long[]) read(memo, "keys"))[slot]);
                        assertEquals(level, ((double[]) read(memo, "levels"))[slot]);
                        assertEquals(under, ((boolean[]) read(memo, "submerged"))[slot]);
                    } else assertNull(memo, "off/v1/v2 must keep storage absent");
                }
                // Change only source hydrology. A neighbouring column must reuse v3's original support answer.
                float changed = under ? 60 : 18;
                for (int i = 0; i < generators.length; i++) {
                    EarthGenerator generator = generators[i];
                    seedSupport(generator, new HashMap<>(), sx, sz,
                            new float[] {changed, under ? changed : NAN, under ? changed : NAN, under ? changed : NAN}, ground);
                    int[] actual = new int[2];
                    generator.farGround(1, x + 2, z + 2, actual);
                    int[] recomputed = {EarthGenerator.SEA + (under ? 8 : 18),
                            under ? EarthGenerator.SEA + 60 : SurfaceGenerator.DRY};
                    assertArrayEquals(i > CityEarthGenerator.Style.HORIZON_V3.ordinal() ? expected : recomputed, actual,
                            "neighbour after source change: style=" + i + ", under=" + under);
                    if (i <= CityEarthGenerator.Style.HORIZON_V3.ordinal()) assertNull(read(coverMemo(generator), "drowned"));
                }
            }
        }
    }

    private static Object coverMemo(EarthGenerator generator) throws Exception {
        Field field = EarthGenerator.class.getDeclaredField("coverMemo");
        field.setAccessible(true);
        return ((ThreadLocal<?>) field.get(generator)).get();
    }

    @Test
    void earlyDryAndMissingDrownedLandAreCachedWithoutStaleUnderFlags() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND)) {
            CountingGenerator generator = new CountingGenerator(world);
            Object memo = newMemo();
            generator.support(0, 0, new float[] {1, 1, 1, 1}, new float[] {NAN, NAN, NAN, NAN});
            assertAnswer(generator, memo, 32, 32, 1, true);
            assertEquals(5, generator.lookups, "the zero key is not an initialized slot");
            generator.mayDrown.put(HashCommon.mix(pack(3, 3)), false);
            assertAnswer(generator, memo, block(48), block(48), Double.NaN, false);
            assertAnswer(generator, memo, block(48) + 63, block(48) + 63, Double.NaN, false);
            assertEquals(5, generator.lookups, "early dry lookup never asks for reaches");
            generator.support(64, 64, new float[] {2, 2, 2, 2}, new float[] {NAN, NAN, NAN, NAN});
            EarthGenerator.Reaches near = generator.fixtures.get(pack(4, 4));
            generator.fixtures.put(pack(4, 4), new EarthGenerator.Reaches(near.levels(), near.drownedLevels(), near.samples(),
                    near.drowned(), near.falling(), near.glacial(), near.shadow(), null));
            assertAnswer(generator, memo, block(64), block(64), Double.NaN, false);
            assertAnswer(generator, memo, block(64) + 63, block(64) + 63, Double.NaN, false);
            assertEquals(6, generator.lookups, "missing drowned land stops after the centre reach and is cached");
        }
    }

    @Test
    void coverMemosAreSeparateForGeneratorsAndThreadsAndStartWithoutDrownedStorage() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld((x, z) -> 8, (x, z) -> WorldCoverSource.GRASSLAND)) {
            CountingGenerator first = new CountingGenerator(world), second = new CountingGenerator(world);
            Field field = EarthGenerator.class.getDeclaredField("coverMemo");
            field.setAccessible(true);
            ThreadLocal<?> local = (ThreadLocal<?>) field.get(first);
            Object firstMemo = local.get();
            assertNotSame(firstMemo, ((ThreadLocal<?>) field.get(second)).get());
            AtomicReference<Object> other = new AtomicReference<>();
            Thread worker = new Thread(() -> other.set(local.get()));
            worker.start();
            worker.join();
            assertNotSame(firstMemo, other.get());
            Field drowned = firstMemo.getClass().getDeclaredField("drowned");
            drowned.setAccessible(true);
            assertNull(drowned.get(firstMemo));
            assertNull(drowned.get(other.get()));
            assertNull(drowned.get(((ThreadLocal<?>) field.get(second)).get()));
        }
    }

    private static final class CountingGenerator extends EarthGenerator {
        private final Map<Long, Reaches> fixtures = new HashMap<>();
        int lookups, failAt = -1;

        CountingGenerator(SyntheticWorld world) {
            super(1234, EarthShorelineTest.biomes, EarthSettings.at(0, 0), world.tiles, world.cover, null, null);
        }

        @Override Reaches reachLevels(int cx, int cz) {
            if (++lookups == failAt) throw new IllegalStateException("synthetic interrupted support");
            return java.util.Objects.requireNonNull(fixtures.get(pack(cx, cz)), "unexpected reach query");
        }

        void support(int sx, int sz, float[] water, float[] ground) throws Exception {
            seedSupport(this, fixtures, sx, sz, water, ground);
        }
    }

    @SuppressWarnings("unchecked")
    private static void seedSupport(EarthGenerator generator, Map<Long, EarthGenerator.Reaches> fixtures,
                                    int sx, int sz, float[] water, float[] ground) throws Exception {
        Field field = EarthGenerator.class.getDeclaredField("surveys");
        field.setAccessible(true);
        EarthGenerator.HydroCache<Object> surveys = (EarthGenerator.HydroCache<Object>) field.get(generator);
        Constructor<?> constructor = SURVEY.getDeclaredConstructor(float[].class, byte[].class, double.class, long[].class);
        constructor.setAccessible(true);
        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
            int cx = Math.floorDiv(sx + dx, 16), cz = Math.floorDiv(sz + dz, 16);
            long key = HashCommon.mix(pack(cx, cz));
            float[] samples = new float[256], land = new float[256], heights = new float[256];
            Arrays.fill(samples, NAN);
            Arrays.fill(land, NAN);
            Arrays.fill(heights, 1000);
            byte[] kinds = new byte[256];
            long[] drowned = new long[4];
            for (int c = 0; c < 4; c++) {
                int nx = sx + (c & 1), nz = sz + (c >> 1);
                if (Math.floorDiv(nx, 16) != cx || Math.floorDiv(nz, 16) != cz) continue;
                int n = Math.floorMod(nz, 16) * 16 + Math.floorMod(nx, 16);
                samples[n] = water[c];
                if (!Float.isNaN(water[c])) drowned[n >> 6] |= 1L << (n & 63);
                heights[n] = ground[c];
                kinds[n] = Float.isNaN(ground[c]) ? (byte) 1 : 0;
            }
            fixtures.put(pack(cx, cz), new EarthGenerator.Reaches(new double[0], new boolean[0], samples, drowned,
                    new long[4], new long[4], new long[4], land));
            // Replace seeded hydrology when the test changes its source data.
            generator.reaches.putOrReplace(key, fixtures.get(pack(cx, cz)));
            generator.waterCells.put(key, new EarthGenerator.WaterCell(0, 0, 0, new long[4]));
            surveys.putOrReplace(key, constructor.newInstance(heights, kinds, 0.0, new long[4]));
            generator.mayDrown.put(key, true);
            // The cheap cover predicate permits the walk; the reaches decide the actual result.
            generator.coverWater.put(key, new long[] {-1L, -1L, -1L, -1L, 0, 0, 0, 0});
        }
    }

    private static int block(int sample) { return sample * 64 + 32; }
    private static long pack(int x, int z) { return (long) x << 32 | z & 0xFFFFFFFFL; }
    private static int slot(int x, int z) { return (int) (HashCommon.mix(pack(x, z)) & 255); }

    private static Class<?> nested(String name) {
        try { return Class.forName(EarthGenerator.class.getName() + "$" + name); }
        catch (ClassNotFoundException e) { throw new ExceptionInInitializerError(e); }
    }

    private static Object newMemo() throws Exception {
        Constructor<?> constructor = MEMO.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static Object read(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static double lookup(EarthGenerator generator, Object memo, int x, int z) throws Exception {
        Method method = EarthGenerator.class.getDeclaredMethod("drownedLevel", MEMO, int.class, int.class);
        method.setAccessible(true);
        return (double) method.invoke(generator, memo, x, z);
    }

    private static void assertAnswer(EarthGenerator generator, Object memo, int x, int z, double expected, boolean under) throws Exception {
        assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(lookup(generator, memo, x, z)));
        assertEquals(under, ((boolean[]) read(memo, "under"))[0]);
    }
}
