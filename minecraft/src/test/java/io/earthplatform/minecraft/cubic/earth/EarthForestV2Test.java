package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CanopyFile;
import io.earthplatform.geography.globe.CanopySource;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.featuresize.TwoLayersFeatureSize;
import net.minecraft.world.level.levelgen.feature.foliageplacers.BlobFoliagePlacer;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.feature.trunkplacers.StraightTrunkPlacer;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code earth.forest=v2}: clearings the canopy map shows inside mapped forest, and the tree line. */
class EarthForestV2Test {
    private static final int KELVIN = 2732;

    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void restoreTags() { EarthForestPlacementTest.restoreTags(); }

    /** Forest everywhere on level ground under one climate, with canopy readings chosen by the test. */
    static final class Forest implements AutoCloseable {
        final HttpServer chelsa;
        final EarthShorelineTest.SyntheticWorld world;
        final ClimateSource climate;
        final double latitude;
        final Registry<Biome> biomes;
        /** The middle of a 16-block canopy column near home, where the test's clearing is centred. */
        final int x, z;

        Forest(double latitude, double longitude, double mean, double warmest, double rain, int koppen) throws Exception {
            this(latitude, longitude, mean, warmest, rain, koppen, WorldCoverSource.TREE_COVER, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes);
        }

        Forest(double latitude, double longitude, double mean, double warmest, double rain, int koppen, int code,
               DoubleBinaryOperator height, Registry<Biome> biomes) throws Exception {
            this(latitude, longitude, mean, warmest, rain, koppen, (dx, dz) -> code, height, biomes);
        }

        Forest(double latitude, double longitude, double mean, double warmest, double rain, int koppen, IntBinaryOperator code,
               DoubleBinaryOperator height, Registry<Biome> biomes) throws Exception {
            this.latitude = latitude;
            this.biomes = biomes;
            chelsa = EarthForestPlacementTest.chelsa((int) (KELVIN + mean * 10), (int) (KELVIN + warmest * 10), (int) (rain * 10), koppen);
            world = new EarthShorelineTest.SyntheticWorld(biomes, latitude, longitude, height, code);
            climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10));
            x = (world.homeX >> 4 << 4) + 8;
            z = (world.homeZ >> 4 << 4) + 8;
        }

        EarthGenerator generator(int version, IntBinaryOperator canopy) {
            EarthGenerator earth = new EarthGenerator(1234L, biomes, EarthSettings.at(latitude, 9.3),
                    world.tiles, world.cover, climate, null);
            earth.customTrees(true);
            earth.setCanopyReadings(canopy);
            if (version == 1) earth.enableForestV1();
            if (version == 2) earth.enableForestV2();
            return earth;
        }

        /** 20 m of canopy with a 40-block square of another reading: its middle three columns each way. */
        IntBinaryOperator hole(int metres) {
            return (cx, cz) -> Math.abs((cx << 4) + 8 - x) <= 20 && Math.abs((cz << 4) + 8 - z) <= 20 ? metres : 20;
        }

        /** Trunks in the {@code width} blocks square round the clearing's middle. */
        EarthForestPlacementTest.Count trees(EarthGenerator earth, int width) {
            return EarthForestPlacementTest.near(earth, x - width / 2, x + width / 2 - 1, z - width / 2, z + width / 2);
        }

        Surface surface(EarthGenerator earth, int x, int z) {
            int[] at = new int[2];
            earth.ground(x, z, at);
            return earth.surface(x, z, at[0], at[1], 0, 1, null);
        }

        /** The surface as cubes get it, with the ground's own steps. */
        Surface placed(EarthGenerator earth, int x, int z) {
            int steps = Math.abs(earth.surfaceY(x + 1, z) - earth.surfaceY(x - 1, z)) + Math.abs(earth.surfaceY(x, z + 1) - earth.surfaceY(x, z - 1));
            return earth.surface(x, z, earth.surfaceY(x, z), Integer.MIN_VALUE, steps, 1, null);
        }

        @Override public void close() {
            climate.close();
            world.close();
            chelsa.stop(0);
        }
    }

    private static Forest temperate() throws Exception { return new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB); }
    private static Forest boreal() throws Exception { return new Forest(62, 9.3, -4, 14, 600, ClimateSource.DFC); }

    @Test void farVoxelsOfSixteenBlocksAndMoreOpenTheSameClearing() throws Exception {
        try (Forest at = temperate()) {
            int[] y = new int[2];
            EarthGenerator v1 = at.generator(1, at.hole(0)), v2 = at.generator(2, at.hole(0));
            for (int voxel : new int[] {16, 32, 64, 128}) {
                v2.ground(at.x, at.z, y);
                assertEquals(0, v2.surface(at.x, at.z, y[0], y[1], 0, voxel, null).trees(), "clearing at " + voxel);
                assertTrue(v2.surface(at.x + 100, at.z, y[0], y[1], 0, voxel, null).trees() > 0, "forest at " + voxel);
                assertTrue(v1.surface(at.x, at.z, y[0], y[1], 0, voxel, null).trees() > 0, "older worlds keep it wooded at " + voxel);
            }
        }
    }

    @Test void aFarColumnMadeBeforeItsCanopyIsHereIsAGuess(@TempDir Path cache) throws Exception {
        try (Forest at = temperate();
             var canopy = new CanopySource(CanopySource.AWS_CANOPY, cache, false, 4, 1, Duration.ofSeconds(1))) {
            EarthGenerator v2 = at.generator(2, null), v1 = at.generator(1, null);
            v2.data(canopy, false, false);
            v1.data(canopy, false, false);
            int cx = Math.floorDiv(at.x, 256), cz = Math.floorDiv(at.z, 256);
            FarColumn guess = new FarColumn(), older = new FarColumn();
            v2.farColumn(4, cx, cz, guess);
            v1.farColumn(4, cx, cz, older);
            assertTrue(guess.provisional);
            assertFalse(v2.farDataReady(4, cx, cz));
            assertFalse(older.provisional, "older worlds read no canopy this far out");
            assertTrue(v1.farDataReady(4, cx, cz));
        }
    }

    /** Columns whose guesses nine sample points round them could not settle: one reads at the meridian, one a block none of them was in. */
    @Test void aGuessIsReadyWhenTheBlocksItsColumnMissedAreHere(@TempDir Path cache) throws Exception {
        record Guessed(String projection, int level, int x, int z) {}
        byte[] file = CanopyFile.bytes();
        HttpServer server = CanopyFile.serve(file);
        try (Forest at = temperate()) {
            for (Guessed g : new Guessed[]{new Guessed(MercatorGrid.PROJECTION_ID, 5, 0, 1), new Guessed(BteDymaxionProjection.PROJECTION_ID, 8, 1254, -1533)}) {
                URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
                try (var canopy = new CanopySource(base, cache.resolve(g.projection().replace(':', '_')), true, 16, 4, Duration.ofSeconds(10))) {
                    EarthGenerator earth = new EarthGenerator(1234L, at.biomes, EarthSettings.at(at.latitude, 9.3, g.projection()),
                            at.world.tiles, at.world.cover, at.climate, null);
                    earth.enableForestV2();
                    earth.data(canopy, false, false);
                    FarColumn column = new FarColumn();
                    earth.farColumn(g.level(), g.x(), g.z(), column);
                    assertTrue(column.provisional, g.toString());
                    int remade = 0;
                    while (column.provisional && remade < 3) {
                        for (int i = 0; i < 2000 && !earth.farDataReady(g.level(), g.x(), g.z()); i++) Thread.sleep(5);
                        assertTrue(earth.farDataReady(g.level(), g.x(), g.z()), g.toString());
                        column = new FarColumn();
                        earth.farColumn(g.level(), g.x(), g.z(), column);
                        remade++;
                    }
                    assertFalse(column.provisional, g.toString());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    /** A refusal is no reading for now: nothing made from one may be kept, by the thread it was told to or by all. */
    @Test void aRefusedReadingIsNeverKept(@TempDir Path cache) throws Exception {
        var status = new AtomicInteger();
        HttpServer server = CanopyFile.serve(CanopyFile.bytes(), status::get);
        // In the top left corner of a canopy file, where the test's file holds trees.
        try (Forest at = new Forest(50.70, 8.47, 10, 18, 2200, ClimateSource.CFB)) {
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            for (boolean nearFirst : new boolean[] {true, false}) {
                status.set(403);
                var first = Executors.newSingleThreadExecutor();
                var fresh = Executors.newSingleThreadExecutor();
                try (var canopy = new CanopySource(base, cache.resolve("near-first-" + nearFirst), true, 16, 4, Duration.ofSeconds(10))) {
                    EarthGenerator earth = new EarthGenerator(1234L, at.biomes, EarthSettings.at(at.latitude, 8.47),
                            at.world.tiles, at.world.cover, at.climate, null);
                    earth.enableForestV2();
                    earth.data(canopy, false, false);
                    CanopyFile.forgetRefusals(canopy);
                    Callable<List<Integer>> read = () -> {
                        int near, far;
                        if (nearFirst) {
                            near = earth.canopy(at.x, at.z);
                            far = earth.farCanopy(at.x, at.z, 16);
                        } else {
                            far = earth.farCanopy(at.x, at.z, 16);
                            near = earth.canopy(at.x, at.z);
                        }
                        return List.of(near, far);
                    };
                    assertEquals(List.of(-1, -1), first.submit(read).get(), "refused");
                    status.set(206);
                    CanopyFile.forgetRefusals(canopy);
                    for (int i = 0; i < 2000 && earth.farCanopy(at.x, at.z, 16) < 0; i++) Thread.sleep(5);
                    List<Integer> again = first.submit(read).get();
                    assertTrue(again.get(0) > 0 && again.get(1) > 0, again.toString());
                    assertEquals(again, fresh.submit(read).get(), "near first: " + nearFirst);
                } finally {
                    first.shutdownNow();
                    fresh.shutdownNow();
                }
            }
        } finally {
            server.stop(0);
        }
    }

    /** A forest asked while its canopy was refused is the clearing it turns out to be, on the thread that asked too. */
    @Test void aColumnDecidedWithoutItsCanopyIsKeptUntilItComes() throws Exception {
        try (Forest at = temperate()) {
            var reading = new AtomicInteger(CanopySource.NOT_LOADED);
            var arrivals = new AtomicInteger();
            EarthGenerator old = at.generator(2, (cx, cz) -> reading.get());
            old.setCanopyArrivals(arrivals::get);
            assertTrue(at.trees(old, 32).trunks() > 0, "forest while nothing says otherwise");
            assertTrue(old.canopy(at.x, at.z) != 0);
            for (int cy = 2; cy <= 16; cy++) old.isPureSky(at.x >> 4, cy, at.z >> 4);
            reading.set(2);
            arrivals.incrementAndGet();
            EarthGenerator fresh = at.generator(2, (cx, cz) -> reading.get());
            assertEquals(0, fresh.canopy(at.x, at.z), "a clearing");
            assertEquals(0, old.canopy(at.x, at.z), "the near memo");
            assertEquals(at.trees(fresh, 32), at.trees(old, 32), "columns and tree lists");
            int cx = at.x >> 4, cz = at.z >> 4;
            for (int cy = 2; cy <= 16; cy++) assertEquals(fresh.isPureSky(cx, cy, cz), old.isPureSky(cx, cy, cz), "ceilings at " + cy);
        }
    }

    /** A refusal that lasts costs nothing: columns and tree lists are made once, and again only once the file is had. */
    @Test void aRefusedColumnIsMadeOnce() throws Exception {
        try (Forest at = temperate()) {
            for (int version : new int[] {2, 1}) {
                var reads = new AtomicInteger();
                var arrivals = new AtomicInteger();
                EarthGenerator earth = at.generator(version, (cx, cz) -> {
                    reads.incrementAndGet();
                    return CanopySource.NOT_LOADED;
                });
                earth.setCanopyArrivals(arrivals::get);
                int cx = at.x >> 4, cz = at.z >> 4;
                Object column = column(earth, cx, cz), list = treeList(earth, cx, cz);
                int read = reads.get();
                for (int again = 0; again < 3; again++) {
                    assertSame(column, column(earth, cx, cz), "v" + version);
                    assertSame(list, treeList(earth, cx, cz), "v" + version);
                }
                assertEquals(read, reads.get(), "nor is the map read again, v" + version);
                arrivals.incrementAndGet();
                if (version == 2) {
                    assertNotSame(column, column(earth, cx, cz));
                    assertNotSame(list, treeList(earth, cx, cz));
                } else {
                    assertSame(column, column(earth, cx, cz), "older worlds keep what they made");
                    assertSame(list, treeList(earth, cx, cz));
                }
            }
        }
    }

    /** A far column made while the canopy is refused is a guess, which is never kept, and is made again once the file is had. */
    @Test void aFarColumnMadeWhileRefusedIsAGuessUntilTheFileIsHad() throws Exception {
        try (Forest at = temperate()) {
            var reading = new AtomicInteger(CanopySource.NOT_LOADED);
            var arrivals = new AtomicInteger();
            EarthGenerator old = at.generator(2, (cx, cz) -> reading.get()), older = at.generator(1, (cx, cz) -> reading.get());
            old.setCanopyArrivals(arrivals::get);
            older.setCanopyArrivals(arrivals::get);
            for (int level : new int[] {0, 1, 2, 3}) {
                int cx = Math.floorDiv(at.x, 16 << level), cz = Math.floorDiv(at.z, 16 << level);
                reading.set(CanopySource.NOT_LOADED);
                FarColumn guess = farColumn(old, level, cx, cz);
                assertTrue(guess.provisional, "level " + level);
                assertFalse(farColumn(older, level, cx, cz).provisional, "older worlds keep theirs, level " + level);
                assertTrue(older.farDataReady(level, cx, cz));
                assertFalse(old.farDataReady(level, cx, cz), "nothing has come, level " + level);
                reading.set(2);
                arrivals.incrementAndGet();
                assertTrue(old.farDataReady(level, cx, cz), "level " + level);
                FarColumn made = farColumn(old, level, cx, cz);
                assertFalse(made.provisional, "level " + level);
                assertEquals(blocks(farColumn(at.generator(2, (i, j) -> reading.get()), level, cx, cz)), blocks(made), "level " + level);
            }
        }
    }

    private static FarColumn farColumn(EarthGenerator earth, int level, int x, int z) {
        FarColumn column = new FarColumn();
        earth.farColumn(level, x, z, column);
        return column;
    }

    private static List<BlockState> blocks(FarColumn column) {
        List<BlockState> all = new ArrayList<>();
        for (LevelChunkSection section : column.sections)
            for (int i = 0; i < 4096; i++) all.add(section == null ? null : section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
        return all;
    }

    /** A column's middle in a file that is here, its west neighbours in one that is refused. */
    @Test void aGuessAsksForTheRefusedFileAcrossTheEdge(@TempDir Path cache) throws Exception {
        // 8.4375 E is the edge between two canopy files; the western one is refused.
        String west = CanopyFile.name(50.70, 8.43), east = CanopyFile.name(50.70, 8.44);
        var refuse = new AtomicBoolean(true);
        var asked = new AtomicInteger();
        HttpServer server = CanopyFile.serveByPath(CanopyFile.bytes(), path -> {
            if (!path.endsWith(west)) return 206;
            asked.incrementAndGet();
            return refuse.get() ? 403 : 206;
        });
        try (Forest at = new Forest(50.70, 8.4376, 10, 18, 2200, ClimateSource.CFB);
             var canopy = new CanopySource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), cache, true, 16, 4, Duration.ofSeconds(10))) {
            assertFalse(west.equals(east));
            EarthGenerator earth = new EarthGenerator(1234L, at.biomes, EarthSettings.at(at.latitude, 8.4376),
                    at.world.tiles, at.world.cover, at.climate, null);
            earth.enableForestV2();
            earth.data(canopy, false, false);
            CanopyFile.forgetRefusals(canopy);
            // The first column whose middle is east of the edge.
            int x = Math.floorDiv(earth.block(50.70, 8.4375)[0] + 8, 16), z = Math.floorDiv(at.z, 16);
            assertTrue(farColumn(earth, 0, x, z).provisional);
            CanopyFile.forgetRefusals(canopy);
            int before = asked.get();
            for (int i = 0; i < 200 && asked.get() == before; i++) {
                assertFalse(earth.farDataReady(0, x, z));
                Thread.sleep(10);
            }
            assertTrue(asked.get() > before, "the refused file is asked for again");
            refuse.set(false);
            boolean ready = false;
            for (int i = 0; i < 1000 && !ready; i++) {
                CanopyFile.forgetRefusals(canopy);
                ready = earth.farDataReady(0, x, z);
                if (!ready) Thread.sleep(10);
            }
            assertTrue(ready);
            assertFalse(farColumn(earth, 0, x, z).provisional);
        } finally {
            server.stop(0);
        }
    }

    /** A worker thread outlives a world, and many files arrive in one: its list of lacks holds no generator and stays short. */
    @Test void whatAThreadLackedHoldsNoGeneratorAndStaysShort() throws Exception {
        try (Forest at = temperate()) {
            var arrivals = new AtomicInteger();
            EarthGenerator earth = at.generator(2, (cx, cz) -> CanopySource.NOT_LOADED);
            earth.setCanopyArrivals(arrivals::get);
            earth.canopy(at.x, at.z);
            long mark = earth.lackMark();
            earth.canopy(at.x + 64, at.z);
            var before = earth.lackedSince(mark);
            assertTrue(before.getAsBoolean());
            for (int i = 0; i < 10; i++) {
                arrivals.incrementAndGet();
                earth.canopy(at.x + i, at.z);
            }
            assertFalse(before.getAsBoolean());
            assertFalse(earth.lackedSince(mark).getAsBoolean(), "what lacked before the files came is still not whole");
            Object lacks = field(earth, "lacks"), memo = field(earth, "columnMemo");
            var all = (List<?>) field(((ThreadLocal<?>) lacks).get(), "all");
            assertTrue(all.size() <= 2, "tests kept: " + all.size());
            List<Object> tests = new ArrayList<>((List<?>) field(((ThreadLocal<?>) memo).get(), "nearLacked"));
            for (Object lack : all) tests.add(field(lack, "good"));
            for (Object test : tests)
                for (var held : test.getClass().getDeclaredFields()) {
                    held.setAccessible(true);
                    assertFalse(held.get(test) instanceof EarthGenerator, "a test holds the generator");
                }
        }
    }

    private static Object field(Object of, String name) throws Exception {
        var field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    /** The file comes while one thread is making a column: what it makes is given to it and not used again. */
    @Test void aFileHadWhileAColumnIsMadeIsNotMissed() throws Exception {
        try (Forest at = temperate()) {
            var reading = new AtomicInteger(CanopySource.NOT_LOADED);
            var arrivals = new AtomicInteger();
            var reads = new AtomicInteger();
            var asked = new CountDownLatch(1);
            var here = new CountDownLatch(1);
            EarthGenerator old = at.generator(2, (cx, cz) -> {
                int now = reading.get();
                // Held on a later read, so that ground has been decided without the map by then.
                if (reads.incrementAndGet() != 8) return now;
                asked.countDown();
                try { here.await(60, TimeUnit.SECONDS); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return now;
            });
            old.setCanopyArrivals(arrivals::get);
            var maker = Executors.newSingleThreadExecutor();
            try {
                int cx = at.x >> 4, cz = at.z >> 4;
                Future<Object> made = maker.submit(() -> column(old, cx, cz));
                assertTrue(asked.await(60, TimeUnit.SECONDS));
                reading.set(2);
                arrivals.incrementAndGet();
                here.countDown();
                Object given = made.get(120, TimeUnit.SECONDS);
                assertNotSame(given, maker.submit(() -> column(old, cx, cz)).get(120, TimeUnit.SECONDS), "given, not used again");
                EarthGenerator fresh = at.generator(2, (i, j) -> reading.get());
                var want = at.trees(fresh, 32);
                assertEquals(want, maker.submit(() -> at.trees(old, 32)).get(120, TimeUnit.SECONDS), "the thread that made it");
                assertEquals(want, at.trees(old, 32), "another");
            } finally {
                maker.shutdownNow();
            }
        }
    }

    /** A column as the generator keeps it, made if it has to be. */
    private static Object column(EarthGenerator earth, int cx, int cz) throws Exception {
        var column = SurfaceGenerator.class.getDeclaredMethod("column", int.class, int.class);
        column.setAccessible(true);
        return column.invoke(earth, cx, cz);
    }

    /** A chunk column's ordinary trees as the generator keeps them. */
    private static Object treeList(EarthGenerator earth, int cx, int cz) throws Exception {
        var vegetation = SurfaceGenerator.class.getDeclaredField("vegetation");
        vegetation.setAccessible(true);
        Object plants = vegetation.get(earth);
        var held = plants.getClass().getDeclaredField("trees");
        held.setAccessible(true);
        Object trees = held.get(plants);
        var chunk = trees.getClass().getDeclaredMethod("chunk", int.class, int.class);
        chunk.setAccessible(true);
        return chunk.invoke(trees, cx, cz);
    }

    /** Like the tree line's: no flag, in every new world, and a world without it keeps what it has. */
    @Test void onlyNewWorldsKeepPumpkinsToFields(@TempDir Path folder) throws Exception {
        CubicSettings.pinEarth(folder, EarthSettings.defaults(), "", false);
        Path file = folder.resolve("generator.properties");
        List<String> lines = java.nio.file.Files.readAllLines(file);
        assertTrue(lines.contains("earth.pumpkins=fields"));
        assertTrue(((EarthGenerator) CubicSettings.open(folder, 1, EarthShorelineTest.biomes)).fieldPumpkins());
        java.nio.file.Files.write(file, lines.stream().filter(line -> !line.startsWith("earth.pumpkins")).toList());
        assertFalse(((EarthGenerator) CubicSettings.open(folder, 1, EarthShorelineTest.biomes)).fieldPumpkins());
    }

    /** Pumpkins are a crop: one square in ninety of all grass had a patch of them, from Easter Island to the steppe. Now only farmland does. */
    @Test void pumpkinsGrowWildOnlyAmongFields() throws Exception {
        try (Forest at = new Forest(50.3, 9.3, 10, 18, 700, ClimateSource.CFB,
                (dx, dz) -> dx < 0 ? WorldCoverSource.CROPLAND : WorldCoverSource.GRASSLAND,
                (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            for (int version = 0; version <= 2; version++) for (boolean pinned : new boolean[] {false, true}) {
                EarthGenerator earth = at.generator(version, (cx, cz) -> 0);
                // Older farmland is half stubble, where no pumpkin grows.
                earth.enableGreenFarmland();
                if (pinned) earth.enableFieldPumpkins();
                int field = 0, grass = 0;
                for (int cz = (at.z >> 4) - 20; cz < (at.z >> 4) + 20; cz++) for (int cx = (at.x >> 4) - 20; cx < (at.x >> 4) + 20; cx++) {
                    // The two kinds meet in the middle, where the map's edge is blurred.
                    if (Math.abs(cx - (at.x >> 4)) < 3) continue;
                    var section = earth.generate(cx, earth.surfaceY((cx << 4) + 8, (cz << 4) + 8) + 1 >> 4, cz);
                    for (int i = 0; i < 4096; i++) if (section.getBlockState(i & 15, i >> 8, i >> 4 & 15).is(Blocks.PUMPKIN)) {
                        if (cx < at.x >> 4) field++;
                        else grass++;
                    }
                }
                assertTrue(field > 0, "among fields, v" + version + ": " + field);
                assertEquals(!pinned, grass > 0, "in wild grass, v" + version + ": " + grass);
            }
        }
    }

    /** A far column that lacked its canopy and its fields waits for both; one that lacked its canopy alone for that. */
    @Test void aGuessWaitsForWhatItsColumnLacked(@TempDir Path cache) throws Exception {
        var open = new AtomicReference<>(new CountDownLatch(0));
        HttpServer server = CanopyFile.serve(CanopyFile.bytes(), () -> {
            open.get().await(60, TimeUnit.SECONDS);
            return 206;
        });
        try (Forest at = new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB,
                (dx, dz) -> dx < 0 ? WorldCoverSource.TREE_COVER : WorldCoverSource.CROPLAND,
                (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            int both = Math.floorDiv(at.x, 256), wood = Math.floorDiv(at.x - 1500, 256), z = Math.floorDiv(at.z, 256);
            for (String first : new String[] {"canopy", "fields", "never fields"}) {
                open.set(new CountDownLatch(1));
                var fieldsHere = new AtomicBoolean();
                var later = new AtomicLong();
                try (var canopy = new CanopySource(base, cache.resolve(first.replace(' ', '-')), true, 16, 4, Duration.ofSeconds(90))) {
                    EarthGenerator earth = at.generator(2, null);
                    earth.data(canopy, false, false);
                    earth.enableFields((south, west, north, east) -> {
                        if (!fieldsHere.get()) throw new MissingTerrainException("no fields yet");
                        return (lat, lon) -> FieldShapes.Hit.NONE;
                    }, true);
                    earth.rules().clock = () -> System.nanoTime() / 1_000_000 + later.get();
                    int x = first.equals("never fields") ? wood : both;
                    FarColumn column = new FarColumn();
                    earth.farColumn(4, x, z, column);
                    assertTrue(column.provisional, first);
                    Runnable fieldsArrive = () -> {
                        fieldsHere.set(true);
                        later.addAndGet(3_600_000);
                    };
                    if (!first.equals("never fields")) {
                        assertFalse(earth.farDataReady(4, x, z), "neither is here");
                        if (first.equals("canopy")) open.get().countDown(); else fieldsArrive.run();
                        for (int i = 0; i < 200; i++) {
                            assertFalse(earth.farDataReady(4, x, z), "only the " + first + " is here");
                            Thread.sleep(5);
                        }
                        if (first.equals("canopy")) fieldsArrive.run(); else open.get().countDown();
                    } else {
                        assertFalse(earth.farDataReady(4, x, z), "no canopy yet");
                        open.get().countDown();
                    }
                    for (int i = 0; i < 2000 && !earth.farDataReady(4, x, z); i++) Thread.sleep(5);
                    assertTrue(earth.farDataReady(4, x, z), first);
                    column = new FarColumn();
                    earth.farColumn(4, x, z, column);
                    assertFalse(column.provisional, first);
                }
            }
        } finally {
            server.stop(0);
        }
    }

    // Canopy and fields lacking at once ----------------------------------------------------------

    /** Woods and cropland in turns, four blocks each, so that every column reads both the canopy map and the fields. */
    private static Forest farmedWood() throws Exception {
        return new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB,
                (dx, dz) -> Math.floorMod(dx, 8) < 4 ? WorldCoverSource.TREE_COVER : WorldCoverSource.CROPLAND,
                (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes);
    }

    /** A world with fields whose canopy map and field host can each be here or not. */
    private static final class Farmed {
        final AtomicInteger reading = new AtomicInteger(20), arrivals = new AtomicInteger();
        final AtomicBoolean fields = new AtomicBoolean(true);
        final AtomicLong now = new AtomicLong(1_000_000);
        final EarthGenerator earth;

        Farmed(Forest at) {
            earth = at.generator(2, (cx, cz) -> reading.get());
            earth.setCanopyArrivals(arrivals::get);
            earth.enableFields((south, west, north, east) -> {
                if (!fields.get()) throw new MissingTerrainException("field host is down");
                return (lat, lon) -> FieldShapes.Hit.NONE;
            }, true);
            earth.enableGreenFarmland();
            earth.rules().clock = now::get;
        }

        void lack(boolean canopy, boolean field) {
            if (canopy) reading.set(CanopySource.NOT_LOADED);
            fields.set(!field);
        }

        void canopyComes() {
            reading.set(20);
            arrivals.incrementAndGet();
        }

        /** The field host answers for a square far off, with no time passing. */
        void fieldsAnswer(Forest at) throws Exception {
            fields.set(true);
            for (int i = 0; i < 2000 && !earth.rules().ready(at.x + 20_000, at.z, 16); i++) Thread.sleep(5);
            assertTrue(earth.rules().ready(at.x + 20_000, at.z, 16));
        }

        /** The column once its ground is made: while the field host may only have hiccuped, it waits. */
        Object settled(int cx, int cz) throws Exception {
            for (int tries = 0; tries < 20; tries++) {
                try { return column(earth, cx, cz); }
                catch (java.lang.reflect.InvocationTargetException waiting) {
                    if (!(waiting.getCause() instanceof MissingTerrainException)) throw waiting;
                    now.addAndGet(FieldRules.SHORT_PAUSE);
                }
            }
            throw new AssertionError("never made without its fields");
        }
    }

    private static final String[] LACKS = {"both, canopy first", "both, fields first", "canopy", "fields"};

    @Test void groundThatLacksCanopyAndFieldsIsMadeAnewWhenEitherComes() throws Exception {
        try (Forest at = farmedWood()) {
            int cx = at.x >> 4, cz = at.z >> 4;
            Farmed whole = new Farmed(at);
            for (String lacks : LACKS) {
                Farmed farm = new Farmed(at);
                boolean canopy = !lacks.equals("fields"), fields = !lacks.equals("canopy");
                farm.lack(canopy, fields);
                Object made = farm.settled(cx, cz);
                assertSame(made, column(farm.earth, cx, cz), lacks + ": kept while nothing has come");
                Runnable canopyComes = farm::canopyComes;
                if (canopy && !lacks.endsWith("fields first")) {
                    canopyComes.run();
                    Object next = column(farm.earth, cx, cz);
                    assertNotSame(made, next, lacks + ": the canopy came");
                    assertSame(next, column(farm.earth, cx, cz), lacks);
                    made = next;
                }
                if (fields) {
                    farm.fieldsAnswer(at);
                    Object next = column(farm.earth, cx, cz);
                    assertNotSame(made, next, lacks + ": the fields came");
                    assertSame(next, column(farm.earth, cx, cz), lacks);
                    made = next;
                }
                if (lacks.endsWith("fields first")) {
                    canopyComes.run();
                    assertNotSame(made, column(farm.earth, cx, cz), lacks + ": the canopy came");
                }
                int cy = whole.earth.surfaceY(at.x, at.z) >> 4;
                for (int y = cy; y <= cy + 1; y++) assertEquals(states(whole.earth.generate(cx, y, cz)), states(farm.earth.generate(cx, y, cz)), lacks);
            }
        }
    }

    private static List<BlockState> states(LevelChunkSection section) {
        List<BlockState> all = new ArrayList<>(4096);
        for (int i = 0; i < 4096; i++) all.add(section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
        return all;
    }

    /** A far column that lacks both waits for both, as {@link #aGuessWaitsForWhatItsColumnLacked} has it further out. */
    @Test void aFarColumnThatLacksCanopyAndFieldsWaitsForBothAndKeepsNeitherLack() throws Exception {
        try (Forest at = farmedWood()) {
            int x = at.x >> 5, z = at.z >> 5;
            Farmed whole = new Farmed(at);
            var expected = blocks(farColumn(whole.earth, 1, x, z));
            for (String lacks : LACKS) {
                Farmed farm = new Farmed(at);
                boolean canopy = !lacks.equals("fields"), fields = !lacks.equals("canopy");
                farm.lack(canopy, fields);
                assertTrue(farColumn(farm.earth, 1, x, z).provisional, lacks);
                assertFalse(farm.earth.farDataReady(1, x, z), lacks + ": nothing has come");
                Runnable fieldsCome = () -> {
                    farm.fields.set(true);
                    farm.now.addAndGet(FieldRules.LONGEST_PAUSE);
                };
                if (canopy && fields) {
                    boolean canopyFirst = lacks.endsWith("canopy first");
                    if (canopyFirst) farm.canopyComes(); else fieldsCome.run();
                    for (int i = 0; i < 100; i++) {
                        assertFalse(farm.earth.farDataReady(1, x, z), lacks + ": only one is here");
                        Thread.sleep(5);
                    }
                    // Made again all the same, it is still a guess.
                    assertTrue(farColumn(farm.earth, 1, x, z).provisional, lacks);
                    assertFalse(farm.earth.farDataReady(1, x, z), lacks);
                    if (canopyFirst) fieldsCome.run(); else farm.canopyComes();
                } else if (canopy) farm.canopyComes();
                else fieldsCome.run();
                ready(farm.earth, 1, x, z);
                FarColumn made = farColumn(farm.earth, 1, x, z);
                assertFalse(made.provisional, lacks);
                assertEquals(expected, blocks(made), lacks);
            }
        }
    }

    private static void ready(EarthGenerator earth, int level, int x, int z) throws Exception {
        for (int i = 0; i < 2000 && !earth.farDataReady(level, x, z); i++) Thread.sleep(5);
        assertTrue(earth.farDataReady(level, x, z));
    }

    @Test void birchesAreAsNarrowAsConifersAndGumsAreNot() {
        Surface birch = new Surface(null, null, null, 80, 0, 10, 0, 0, false), oak = new Surface(null, null, null, 80, 0, 0, 0, 0, false);
        assertEquals(EarthForestV2.farCrowns(oak, 16, false).trees(), EarthForestV2.farCrowns(birch, 16, true).trees(), "gums");
        assertTrue(EarthForestV2.farCrowns(birch, 16, false).trees() < 50, "birch wood");
        // The needle share crossing from none to a tenth changes nothing but by a tree or so.
        Surface none = new Surface(null, null, null, 80, 0, 9, 0, 0, false), tenth = new Surface(null, null, null, 80, 1, 8, 0, 0, false);
        assertEquals(EarthForestV2.farCrowns(none, 16, false).trees(), EarthForestV2.farCrowns(tenth, 16, false).trees());
    }

    @Test void sparseGroundStaysSparseInCrownsAtEightBlocks() {
        Surface sparse = new Surface(null, null, null, 6, 0, 0, 0, 0, false), wood = new Surface(null, null, null, 11, 10, 0, 0, 0, false);
        for (int voxel : new int[]{8, 16, 64}) {
            assertTrue(EarthForestV2.farCrowns(sparse, voxel, false).trees() <= 10, "cleared where the canopy reads nothing, at " + voxel);
            assertTrue(EarthForestV2.farCrowns(wood, voxel, false).trees() > 10, "woodland at " + voxel);
        }
    }

    /** Forest to the west of the clearing's middle and Normandy's maize to its east, with both rules on. */
    @Test void farFieldsAndFarCrownsBothHold() throws Exception {
        try (Forest at = new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB,
                (dx, dz) -> dx < 0 ? WorldCoverSource.TREE_COVER : WorldCoverSource.CROPLAND,
                (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            long maize = 0;
            var random = new java.util.Random(7);
            while (FieldRules.Region.BOCAGE.crop(maize) != FieldRules.Crop.MAIZE || FieldRules.Region.BOCAGE.bound(maize) != FieldRules.Bound.NONE)
                maize = random.nextLong();
            long id = maize;
            EarthGenerator plain = at.generator(2, (cx, cz) -> 20), fields = at.generator(2, (cx, cz) -> 20);
            fields.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id, "30UYV_0_0-35518", 40), true);
            int[] y = new int[2];
            for (int level : new int[]{3, 4, 5}) {
                int x = at.x + 600, z = at.z, wood = at.x - 600;
                fields.ground(x, z, y);
                Surface field = fields.farSurface(level, x, z, y[0], y[1], 0);
                assertEquals(0, field.trees(), "no crowns on a field at level " + level);
                assertFalse(field.top().is(plain.farSurface(level, x, z, y[0], y[1], 0).top().getBlock()), "the field shows at level " + level);
                if (level == 3) {
                    // Decided on the same surface as near by, so the far column takes that plot's colour.
                    int fx = x, fz = z;
                    FieldRules.Plot plot = fields.rules().decided(fx, fz, () -> fields.surface(fx, fz, y[0], y[1], 0, 8, null)).plot();
                    assertTrue(plot.soil() != null && plot.farTop() != null, plot.toString());
                    assertEquals(plot.farTop(), field.top());
                }
                fields.ground(wood, z, y);
                Surface forest = fields.farSurface(level, wood, z, y[0], y[1], 0);
                assertEquals(plain.farSurface(level, wood, z, y[0], y[1], 0), forest, "the wood beside the field at level " + level);
                assertEquals(EarthForestV2.farCrowns(fields.surface(wood, z, y[0], y[1], 0, 1 << level, null), 1 << level, false).trees(),
                        forest.trees(), "its crowns are converted at level " + level);
                assertTrue(forest.trees() > 0);
            }
        }
    }

    @Test void farCrownsCoverLessWhereTheWoodIsConifers() {
        Surface oak = new Surface(null, null, null, 80, 0, 0, 0, 0, false), spruce = new Surface(null, null, null, 80, 10, 0, 0, 0, false);
        assertEquals(80, EarthForestV2.farCrowns(oak, 16, false).trees());
        assertTrue(EarthForestV2.farCrowns(spruce, 16, false).trees() < 50);
        // Standing crowns at 8 blocks cover three quarters of the attempts: as many thousandths as the flat ones do.
        double flat = 1 - Math.exp(-80 * 9 / 320.0);
        assertEquals(flat, EarthForestV2.farCrowns(oak, 8, false).trees() * 9 * 0.75 / 1000, 0.01);
        Surface bare = new Surface(null, null, null, 0, 0, 0, 0, 0, false);
        assertEquals(0, EarthForestV2.farCrowns(bare, 16, false).trees());
    }

    @Test void aFortyBlockClearingInTallForestHasNoTrunksInItsMiddle() throws Exception {
        try (Forest at = temperate()) {
            var v1 = at.trees(at.generator(1, at.hole(0)), 24);
            assertTrue(v1.trunks() > 0, "the fixture is wooded without v2: " + v1);
            EarthGenerator earth = at.generator(2, at.hole(0));
            assertEquals(0, at.trees(earth, 24).trunks());
            Surface meadow = at.surface(earth, at.x, at.z);
            assertTrue(meadow.trees() == 0 && meadow.grass() > 0 && meadow.top().is(Blocks.GRASS_BLOCK), meadow.toString());
            // The forest round it stands as v1 grows it.
            for (int d = -200; d <= 200; d += 7) if (Math.abs(d) > 48) {
                Surface old = at.surface(at.generator(1, at.hole(0)), at.x + d, at.z);
                // Only more of them, where the map reads closed forest.
                Surface now = at.surface(earth, at.x + d, at.z);
                assertTrue(now.trees() >= old.trees(), "at " + d);
                assertEquals(EarthForestV2.withTrees(old, now.trees()), now, "at " + d);
            }
            // The clearing shows in the distance too, wherever a canopy reading is used.
            int[] ground = new int[2];
            earth.ground(at.x, at.z, ground);
            for (int voxel : new int[]{2, 4, 8}) assertEquals(0, earth.surface(at.x, at.z, ground[0], ground[1], 0, voxel, null).trees());
            for (int voxel : new int[]{16, 32, 64, 128, 256}) assertEquals(0, earth.surface(at.x, at.z, ground[0], ground[1], 0, voxel, null).trees(), "coarse canopy at " + voxel);
        }
    }

    @Test void missingReadingsLeaveTheForestAsItWas() throws Exception {
        try (Forest at = temperate()) {
            EarthGenerator v1 = at.generator(1, (cx, cz) -> -1), v2 = at.generator(2, (cx, cz) -> -1);
            var before = at.trees(v1, 64);
            var trees = at.trees(v2, 64);
            assertTrue(trees.trunks() > 0);
            assertEquals(before.density(), trees.density());
            for (int dx = -32; dx < 32; dx++) for (int dz = -32; dz < 32; dz++) assertEquals(at.surface(v1, at.x + dx, at.z + dz), at.surface(v2, at.x + dx, at.z + dz));
            // The same trees stand in the same places; only a broad oak whose leaves are another kind's has another shape.
            var stands = EarthRegionalWoodsTest.origins(v1, at.x, at.z, 6);
            assertTrue(stands.size() > 100, "" + stands.size());
            assertEquals(stands, EarthRegionalWoodsTest.origins(v2, at.x, at.z, 6));
        }
    }

    @Test void theNorthClearsToBorealGroundAndKeepsItsLowForest() throws Exception {
        try (Forest at = boreal()) {
            EarthGenerator clearing = at.generator(2, at.hole(0));
            assertEquals(0, at.trees(clearing, 24).trunks());
            Surface ground = at.surface(clearing, at.x, at.z);
            assertTrue(ground.biome().is(Biomes.TAIGA), ground.toString());
            assertTrue(ground.top().is(Blocks.GRASS_BLOCK) || ground.top().is(Blocks.MOSS_BLOCK) || ground.top().is(Blocks.PODZOL), ground.toString());

            EarthGenerator v1 = at.generator(1, (cx, cz) -> 2), v2 = at.generator(2, (cx, cz) -> 2);
            var before = at.trees(v1, 96);
            var low = at.trees(v2, 96);
            assertTrue(low.trunks() > 0, "2 m of canopy in the taiga is forest");
            assertTrue(low.density() > before.density() * 0.4 && low.density() < before.density() * 0.6, before + " / " + low);
            // Low even beside tall trees, whose height the readings round it would lend it.
            int x = at.x + 12;
            EarthGenerator beside = at.generator(2, at.hole(2));
            assertTrue(at.surface(beside, x, at.z).trees() > 0, at.surface(beside, x, at.z).toString());
            assertTrue(beside.canopy(x, at.z) >= 1 && beside.canopy(x, at.z) <= 5, "aims for " + beside.canopy(x, at.z));
            assertTrue(at.generator(1, at.hole(2)).canopy(x, at.z) > 10);
        }
    }

    @Test void aBitterlyColdClearingLiesUnderSnowLikeTheForestRoundIt() throws Exception {
        try (Forest at = new Forest(62, 9.3, -12, 14, 400, ClimateSource.DFD)) {
            Surface ground = at.surface(at.generator(2, at.hole(0)), at.x, at.z);
            assertEquals(0, ground.trees());
            assertTrue(ground.biome().is(Biomes.SNOWY_PLAINS), ground.toString());
        }
    }

    @Test void noTreeGrowsUnderSixDegreesOfSummer() throws Exception {
        try (Forest at = new Forest(50.3, 9.3, -2, 5, 1200, ClimateSource.ET)) {
            assertTrue(at.trees(at.generator(1, (cx, cz) -> 10), 96).trunks() > 0);
            for (int reading : new int[]{10, -1}) assertEquals(new EarthForestPlacementTest.Count(0, 0), at.trees(at.generator(2, (cx, cz) -> reading), 96));
        }
        try (Forest at = new Forest(50.3, 9.3, -1, 7, 1200, ClimateSource.ET)) {
            assertTrue(at.trees(at.generator(2, (cx, cz) -> 10), 96).trunks() > 0, "tall trees stand down to seven");
        }
    }

    /** The surface of mapped cover at home with a canopy reading, for a climate handed in rather than read. */
    private static Surface covered(Forest at, int version, int code, int reading, double steep, int metres, EarthGenerator.Local local) {
        return at.generator(version, (cx, cz) -> reading).covered(code, at.x, at.z, EarthGenerator.SEA + metres, local, steep, 50, 0, 1);
    }

    private static Surface wood(Forest at, int version, int reading, double steep, int metres, EarthGenerator.Local local) {
        return covered(at, version, WorldCoverSource.TREE_COVER, reading, steep, metres, local);
    }

    private static final EarthGenerator.Local MILD = new EarthGenerator.Local(ClimateZone.OCEANIC, 10, 17, 1000, ClimateSource.CFB);

    @Test void densityRisesFromHalfToFullBetweenThreeAndFiveMetres() throws Exception {
        try (Forest at = temperate()) {
            int full = wood(at, 1, 20, 0.1, 300, MILD).trees();
            assertEquals(0, wood(at, 2, 2, 0.1, 300, MILD).trees());
            assertEquals(full * 0.5, wood(at, 2, 3, 0.1, 300, MILD).trees(), 0.6);
            assertEquals(full * 0.75, wood(at, 2, 4, 0.1, 300, MILD).trees(), 0.6);
            assertEquals(wood(at, 1, 5, 0.1, 300, MILD), wood(at, 2, 5, 0.1, 300, MILD));
        }
    }

    @Test void tallForestNearTheTreeLineIsMadeOfTheMapsOwnKinds() throws Exception {
        // Broadleaf country: Mercator keeps x and z near this place whatever climate the test hands in.
        double[] mix = new double[2];
        assertTrue(ForestTypes.get().at(LEAFY_LAT, LEAFY_LON, mix) && mix[0] < 0.01, "needle share " + mix[0]);
        EarthGenerator.Local high = new EarthGenerator.Local(ClimateZone.TUNDRA, 1, 8, 1200, ClimateSource.ET);
        try (Forest at = new Forest(LEAFY_LAT, LEAFY_LON, 10, 18, 1200, ClimateSource.CFB)) {
            for (int reading : new int[]{12, 5, 4, -1}) {
                EarthGenerator v1 = at.generator(1, (cx, cz) -> reading), v2 = at.generator(2, (cx, cz) -> reading);
                v1.enableForestTypes();
                v2.enableForestTypes();
                Surface before = v1.covered(WorldCoverSource.TREE_COVER, at.x, at.z, EarthGenerator.SEA + 1200, high, 0.1, 50, 0, 1);
                Surface after = v2.covered(WorldCoverSource.TREE_COVER, at.x, at.z, EarthGenerator.SEA + 1200, high, 0.1, 50, 0, 1);
                assertEquals(10, before.spruce());
                assertEquals(0, after.spruce(), after.toString());
                assertTrue(after.trees() > before.trees() * (reading == 4 ? 1 : 1.5), before + " / " + after);
            }
        }
    }

    private static final double LEAFY_LAT = 44.0, LEAFY_LON = 12.5;

    @Test void lowGrowthOnCoolMountainsIsTheDwarfBeltAndInTheTaigaIsForest() throws Exception {
        try (Forest at = temperate()) {
            for (double warmest : new double[]{7, 9.5, 10.8}) {
                ClimateZone zone = ClimateZone.of(ClimateSource.DFC, 1, warmest);
                Surface belt = wood(at, 2, 2, 0.1, 1700, new EarthGenerator.Local(zone, 1, warmest, 1400, ClimateSource.DFC));
                assertTrue(belt.trees() == 0 && belt.ferns() && belt.grass() > 0 && belt.top().is(Blocks.GRASS_BLOCK), warmest + ": " + belt);
                assertTrue(wood(at, 2, 6, 0.1, 1700, new EarthGenerator.Local(zone, 1, warmest, 1400, ClimateSource.DFC)).trees() > 0);
            }
            // Taimyr and northern Quebec have summers as cool, and their low larch and spruce are the forest itself.
            EarthGenerator.Local edge = new EarthGenerator.Local(ClimateZone.SUBARCTIC, -12, 10, 300, ClimateSource.DFC);
            assertTrue(wood(at, 2, 2, 0.1, 60, edge).trees() > 0);
            assertTrue(wood(at, 2, 2, 0.1, 1700, edge).trees() > 0);
        }
    }

    @Test void thinWoodlandOfDryCountryClearsOnlyWhereItReadsBare() throws Exception {
        try (Forest at = temperate()) {
            EarthGenerator.Local cerrado = new EarthGenerator.Local(ClimateZone.TROPICAL_DRY, 22, 24, 1500, ClimateSource.AW);
            EarthGenerator.Local dehesa = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 16, 25, 600, ClimateSource.CSA);
            for (EarthGenerator.Local local : List.of(cerrado, dehesa)) {
                int before = wood(at, 1, 2, 0.1, 300, local).trees();
                assertEquals(before / 2.0, wood(at, 2, 2, 0.1, 300, local).trees(), 0.6, local.toString());
                assertEquals(0, wood(at, 2, 0, 0.1, 300, local).trees(), local.toString());
            }
            EarthGenerator.Local pinyon = new EarthGenerator.Local(ClimateZone.COLD_STEPPE, 9, 20, 350, ClimateSource.BSK);
            assertTrue(wood(at, 2, 0, 0.1, 300, pinyon).trees() > 0, "steppe woods read bare where they stand");
            EarthGenerator.Local highDry = new EarthGenerator.Local(ClimateZone.COLD_STEPPE, 5, 10, 350, ClimateSource.BSK);
            assertTrue(wood(at, 2, 2, 0.1, 3400, highDry).trees() > 0, "nor does juniper on dry plateaus make way for dwarf pine");
            EarthGenerator.Local avila = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 11.7, 20, 450, ClimateSource.CSB);
            assertEquals(wood(at, 1, 2, 0.1, 1100, avila).trees() / 2.0, wood(at, 2, 2, 0.1, 1100, avila).trees(), 0.6, "open oak woods on a cool plateau thin");
            EarthGenerator.Local cascades = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 4, 13, 2000, ClimateSource.CSB);
            assertEquals(0, wood(at, 2, 2, 0.1, 300, cascades).trees(), "mountain conifers have real meadows");
        }
    }

    /** A plane rising east, or north-east, by {@code rise} blocks a block, near home. */
    private static Forest slope(double rise, boolean diagonal) throws Exception {
        return new Forest(50.3, 9.3, 10, 18, 1200, ClimateSource.CFB, WorldCoverSource.TREE_COVER, (dx, dz) ->
                Math.max(50, Math.min(900, 400 + rise * (diagonal ? (dx - dz) / Math.sqrt(2) : dx))), EarthShorelineTest.biomes);
    }

    /** Share of the columns round home with no trees at a voxel size, its steps taken over the real ground. */
    private static double bare(Forest at, EarthGenerator earth, int voxel) {
        int bare = 0, all = 0;
        for (int dx = -40; dx < 40; dx += 2) for (int dz = -40; dz < 40; dz += 2, all++) {
            int x = at.x + dx, z = at.z + dz, y = earth.surfaceY(x, z);
            int steps = Math.abs(earth.surfaceY(x + voxel, z) - earth.surfaceY(x - voxel, z)) + Math.abs(earth.surfaceY(x, z + voxel) - earth.surfaceY(x, z - voxel));
            if (earth.surface(x, z, y, Integer.MIN_VALUE, Math.round((float) steps / voxel), voxel, null).trees() == 0) bare++;
        }
        return (double) bare / all;
    }

    @Test void aMeadowOnASlopeIsOpenAtEveryDistanceAndAWallKeepsItsForest() throws Exception {
        for (boolean diagonal : new boolean[]{false, true}) {
            try (Forest at = slope(0.7, diagonal)) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> 0);
                for (int voxel : new int[]{1, 2, 4, 8}) assertEquals(1, bare(at, earth, voxel), "35 degrees at voxel " + voxel + ", diagonal " + diagonal);
                int rock = 0;
                for (int d = -40; d < 40; d++) if (at.placed(earth, at.x + d, at.z + d).top().is(Blocks.STONE)) rock++;
                assertEquals(0, rock, "a meadow, not outcrops");
                assertEquals(0, at.trees(earth, 48).trunks());
            }
            // A fjord wall, whose forest the map reads low for its shade.
            try (Forest at = slope(1.3, diagonal)) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> 0);
                // Its rock is v1's, and no column more is bare.
                for (int voxel : new int[]{1, 2, 4, 8}) assertEquals(bare(at, at.generator(1, (cx, cz) -> 0), voxel), bare(at, earth, voxel), "52 degrees at voxel " + voxel);
                assertTrue(bare(at, earth, 1) < 0.6);
            }
        }
    }

    @Test void coldMarshAboveTheTreeLineHasNoTrees() throws Exception {
        try (Forest at = new Forest(50.3, 9.3, -2, 5, 1200, ClimateSource.ET, WorldCoverSource.WETLAND, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            assertTrue(at.trees(at.generator(1, (cx, cz) -> 8), 256).trunks() > 0, "the fixture grows trees without v2");
            assertEquals(new EarthForestPlacementTest.Count(0, 0), at.trees(at.generator(2, (cx, cz) -> 8), 256));
        }
    }

    @Test void theReadingNeverChoosesSnowOrKindNearTheTreeLine() throws Exception {
        try (Forest at = temperate()) {
            for (double mean : new double[]{1, -4, -7, -11}) {
                EarthGenerator.Local high = new EarthGenerator.Local(ClimateZone.TUNDRA, mean, 8, 1200, ClimateSource.ET);
                Surface full = wood(at, 2, 5, 0.1, 1700, high);
                assertEquals(mean < -10, snowy(full), mean + ": " + full);
                for (int reading : new int[]{-1, 3, 4, 12}) {
                    Surface other = wood(at, 2, reading, 0.1, 1700, high);
                    assertEquals(full, EarthForestV2.withTrees(other, full.trees()), "only the density follows the reading, at " + reading);
                    assertEquals(full.trees() * EarthForestV2.density(reading), other.trees(), 0.6, "at " + reading);
                }
                assertEquals(snowy(full), snowy(wood(at, 2, 0, 0.1, 1700, high)), "a clearing lies under snow if its woods do: " + mean);
                // Levels with no reading show the same woods.
                assertEquals(full, at.generator(2, (cx, cz) -> 5).covered(WorldCoverSource.TREE_COVER, at.x, at.z, EarthGenerator.SEA + 1700, high, 0.1, 50, 0, 16));
            }
        }
    }

    private static boolean snowy(Surface s) { return s.biome().value().getBaseTemperature() < 0.15f; }

    @Test void clearingsAmongColdConifersFollowTheirSnow() throws Exception {
        double[] mix = new double[2];
        assertTrue(ForestTypes.get().at(62, 30, mix) && mix[0] > 0.5, "needle share " + mix[0]);
        EarthGenerator.Local cold = new EarthGenerator.Local(ClimateZone.CONTINENTAL, -3, 14, 700, ClimateSource.DFB);
        try (Forest at = new Forest(62, 30, 2, 14, 700, ClimateSource.DFC)) {
            EarthGenerator woods = at.generator(2, (cx, cz) -> 12), open = at.generator(2, (cx, cz) -> 0);
            woods.enableForestTypes();
            open.enableForestTypes();
            int white = 0;
            for (int d = 0; d < 1000; d += 25) {
                Surface tree = woods.covered(WorldCoverSource.TREE_COVER, at.x + d, at.z, EarthGenerator.SEA + 300, cold, 0.1, 50, 0, 1);
                Surface gap = open.covered(WorldCoverSource.TREE_COVER, at.x + d, at.z, EarthGenerator.SEA + 300, cold, 0.1, 50, 0, 1);
                assertEquals(0, gap.trees());
                assertEquals(snowy(tree), snowy(gap), tree + " / " + gap);
                if (snowy(gap)) white++;
            }
            assertTrue(white > 0);
        }
    }

    /** Heights of the logs over ground in the 96 blocks square round the middle: how many stand at each block over it. */
    private static int[] trunks(Forest at, EarthGenerator earth) {
        int[] logs = new int[64];
        int y = earth.surfaceY(at.x, at.z);
        for (int cx = (at.x >> 4) - 3; cx < (at.x >> 4) + 3; cx++) for (int cz = (at.z >> 4) - 3; cz < (at.z >> 4) + 3; cz++)
            for (int cy = y >> 4; cy <= y + 40 >> 4; cy++) {
                LevelChunkSection cube = earth.generate(cx, cy, cz);
                for (int i = 0; i < 4096; i++) {
                    int up = (cy << 4) + (i >> 8) - y;
                    if (up > 0 && cube.getBlockState(i & 15, i >> 8, i >> 4 & 15).getBlock() instanceof net.minecraft.world.level.block.RotatedPillarBlock) logs[up]++;
                }
            }
        return logs;
    }

    private static int tallest(int[] logs) {
        int top = logs.length - 1;
        while (top > 0 && logs[top] == 0) top--;
        return top;
    }

    @Test void lowTaigaGrowsNoTallPines() throws Exception {
        try (Forest at = boreal()) {
            assertTrue(tallest(trunks(at, at.generator(1, (cx, cz) -> 2))) >= 14, "v1 plants the tall regional pines");
            int[] low = trunks(at, at.generator(2, (cx, cz) -> 2));
            // Vanilla's pine, the tallest shape left, has at most ten blocks of trunk, and the choice favours the shortest.
            assertTrue(low[1] > 0 && tallest(low) <= 10, java.util.Arrays.toString(low));
            assertTrue(low[9] * 10 < low[1], "few are that tall: " + java.util.Arrays.toString(low));
            assertTrue(tallest(trunks(at, at.generator(2, (cx, cz) -> 18))) >= 14, "tall taiga keeps them");
        }
    }

    @Test void otherModsTreesStayOutOfClearings() throws Exception {
        var tree = new ConfiguredFeature<>(Feature.TREE, new TreeConfiguration.TreeConfigurationBuilder(
                BlockStateProvider.simple(Blocks.ACACIA_LOG), new StraightTrunkPlacer(4, 1, 0), BlockStateProvider.simple(Blocks.ACACIA_LEAVES),
                new BlobFoliagePlacer(ConstantInt.of(2), ConstantInt.of(0), 3), new TwoLayersFeatureSize(1, 0, 1)).build());
        PlacedFeature added = new PlacedFeature(Holder.direct(tree), List.of(CountPlacement.of(8)));
        // The clearing's biome with another mod's tree and none of vanilla's.
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        EarthShorelineTest.biomes.holders().forEach(h -> {
            Biome biome = h.value();
            if (h.is(Biomes.PLAINS)) biome = new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0.8f).downfall(0.4f)
                    .specialEffects(biome.getSpecialEffects()).mobSpawnSettings(biome.getMobSettings())
                    .generationSettings(new BiomeGenerationSettings.PlainBuilder().addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, Holder.direct(added)).build()).build();
            biomes.register(h.key(), biome, RegistrationInfo.BUILT_IN);
        });
        biomes.freeze();
        try (Forest at = new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB, WorldCoverSource.TREE_COVER, (dx, dz) -> EarthForestPlacementTest.HEIGHT, biomes)) {
            EarthGenerator earth = at.generator(2, at.hole(0));
            assertTrue(at.surface(earth, at.x, at.z).biome().is(Biomes.PLAINS), "the fixture's clearing is the biome with the added tree");
            assertEquals(0, at.trees(earth, 24).trunks());
        }
        try (Forest at = new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB, WorldCoverSource.GRASSLAND, (dx, dz) -> EarthForestPlacementTest.HEIGHT, biomes)) {
            EarthGenerator v1 = at.generator(1, at.hole(0)), v2 = at.generator(2, at.hole(0));
            assertTrue(at.trees(v1, 64).trunks() > 0, "open grass outside mapped forest keeps them");
            assertEquals(at.trees(v1, 64), at.trees(v2, 64));
        }
    }

    @Test void wetForestsOfTheSouthOpenToo() throws Exception {
        // The Everglades, a Louisiana floodplain and Georgia's flatwoods, by their real ecoregions.
        double[][] places = {{25.7, -80.8}, {30.3, -91.6}, {31.2, -84.5}};
        EarthGenerator.Local warm = new EarthGenerator.Local(ClimateZone.SUBTROPICAL, 20, 27, 1400, ClimateSource.CFA);
        for (double[] place : places) try (Forest at = new Forest(place[0], place[1], 20, 27, 1400, ClimateSource.CFA)) {
            for (int d = 0; d < 400; d += 10) {
                int[] trees = new int[3];
                for (int k = 0; k < 3; k++) {
                    int reading = new int[]{12, 0, 3}[k];
                    trees[k] = at.generator(2, (cx, cz) -> reading).covered(WorldCoverSource.TREE_COVER, at.x + d, at.z, EarthGenerator.SEA + 10, warm, 0.1, 50, 0, 1).trees();
                }
                assertEquals(0, trees[1], place[0] + " at " + d);
                assertEquals(trees[0] / 2.0, trees[2], 0.6, place[0] + " at " + d);
            }
        }
    }

    @Test void highMeadowsGrowSpruceOnlyWhereSomethingStands() throws Exception {
        EarthGenerator.Local alp = new EarthGenerator.Local(ClimateZone.CONTINENTAL, 3, 12, 1500, ClimateSource.DFB);
        try (Forest at = temperate()) {
            for (int reading : new int[]{0, 2, 3, 12, -1}) {
                Surface before = covered(at, 1, WorldCoverSource.GRASSLAND, reading, 0.1, 1600, alp);
                Surface after = covered(at, 2, WorldCoverSource.GRASSLAND, reading, 0.1, 1600, alp);
                assertEquals(12, before.trees());
                assertEquals(reading >= 0 && reading < 3 ? 0 : 12, after.trees(), "at " + reading + " m");
                assertEquals(before.biome(), after.biome());
            }
        }
    }

    @Test void aClearingIsTheSameWhicheverCubeOrThreadAsksFirst() throws Exception {
        try (Forest at = temperate()) {
            EarthGenerator one = at.generator(2, at.hole(0)), many = at.generator(2, at.hole(0));
            int cy = one.surfaceY(at.x, at.z) >> 4;
            // Cubes across the clearing and past its edges on every side.
            List<int[]> cubes = new ArrayList<>();
            for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) for (int k = 0; k <= 1; k++) cubes.add(new int[]{(at.x >> 4) + i, cy + k, (at.z >> 4) + j});
            List<LevelChunkSection> forward = new ArrayList<>();
            for (int[] c : cubes) forward.add(one.generate(c[0], c[1], c[2]));
            List<int[]> backward = new ArrayList<>(cubes);
            Collections.reverse(backward);
            List<LevelChunkSection> shuffled = new ArrayList<>();
            try (var pool = Executors.newFixedThreadPool(8)) {
                List<Future<LevelChunkSection>> jobs = new ArrayList<>();
                for (int[] c : backward) jobs.add(pool.submit(() -> many.generate(c[0], c[1], c[2])));
                for (var job : jobs) shuffled.add(job.get());
            }
            Collections.reverse(shuffled);
            for (int c = 0; c < cubes.size(); c++) for (int i = 0; i < 4096; i++) {
                int x = i & 15, y = i >> 8, z = i >> 4 & 15;
                assertEquals(forward.get(c).getBlockState(x, y, z), shuffled.get(c).getBlockState(x, y, z), "cube " + c + " block " + i);
            }
        }
    }

    @Test void everySpeciesTellsHowTallItsShortestShapeStands() {
        for (RegionalTrees.Species species : RegionalTrees.Species.values()) {
            int shortest = RegionalTrees.shortestShape(species);
            assertTrue(shortest > 0 && shortest < 32, species + " " + shortest);
            for (int target = -1; target < 40; target++) {
                boolean fits = species == RegionalTrees.Species.PALM || target < 0 || target >= EarthForestV2.LOW_STAND || shortest <= target * 1.25;
                assertEquals(!fits, EarthForestV2.tooTall(species, target), species + " for " + target + " m");
            }
        }
        assertEquals(14, RegionalTrees.shortestShape(RegionalTrees.Species.EUCALYPT));
        assertEquals(5, RegionalTrees.shortestShape(RegionalTrees.Species.MALLEE));
        assertEquals(2, RegionalTrees.shortestShape(RegionalTrees.Species.DWARF_PINE));
    }

    @Test void lowStandsAreNeverOldGrowth() throws Exception {
        EarthGenerator.Local taiga = new EarthGenerator.Local(ClimateZone.SUBARCTIC, -2, 14, 700, ClimateSource.DFC);
        try (Forest at = boreal()) {
            EarthGenerator v1 = at.generator(1, (cx, cz) -> 7);
            int old = 0;
            for (int d = 0; d < 600; d += 5) {
                Surface before = v1.covered(WorldCoverSource.TREE_COVER, at.x + d, at.z, EarthGenerator.SEA + 200, taiga, 0.1, 50, 0, 1);
                if (!before.biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA)) continue;
                old++;
                for (int reading : new int[]{0, 2, 3, 4, 7, 8, 12}) {
                    Surface after = at.generator(2, (cx, cz) -> reading).covered(WorldCoverSource.TREE_COVER, at.x + d, at.z, EarthGenerator.SEA + 200, taiga, 0.1, 50, 0, 1);
                    assertEquals(reading >= 8, after.biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA), reading + " m: " + after);
                    if (reading > 0) assertEquals(before.top(), after.top(), "the ground stays");
                }
            }
            assertTrue(old > 10, "old growth patches walked: " + old);
        }
    }

    /** A column whose own canopy cells have no reading, beside cells that do: the height measured beside it decides. */
    @Test void aColumnWithNoReadingBesideALowStandIsNotOldGrowth() throws Exception {
        EarthGenerator.Local taiga = new EarthGenerator.Local(ClimateZone.SUBARCTIC, -2, 14, 700, ClimateSource.DFC);
        try (Forest at = boreal()) {
            int old = 0;
            for (int d = 0; d < 600; d += 5) {
                int x = at.x + d, ix = x - 8 >> 4, iz = at.z - 8 >> 4;
                Surface[][] of = new Surface[2][];
                int[] beside = {0, 7, 8, 12, -1};
                for (int version = 1; version <= 2; version++) {
                    of[version - 1] = new Surface[beside.length];
                    for (int i = 0; i < beside.length; i++) {
                        int metres = beside[i];
                        IntBinaryOperator canopy = (cx, cz) -> (cx == ix || cx == ix + 1) && (cz == iz || cz == iz + 1) ? -1 : metres;
                        of[version - 1][i] = at.generator(version, canopy)
                                .covered(WorldCoverSource.TREE_COVER, x, at.z, EarthGenerator.SEA + 200, taiga, 0.1, 50, 0, 1);
                    }
                }
                if (!of[0][0].biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA)) continue;
                old++;
                for (int i = 0; i < beside.length; i++) {
                    Surface before = of[0][i], after = of[1][i];
                    boolean low = beside[i] >= 0 && beside[i] < 8;
                    assertTrue(before.biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA), "v1 keeps old growth beside " + beside[i] + " m");
                    assertEquals(!low, after.biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA), "beside " + beside[i] + " m: " + after);
                    assertTrue(!low || after.biome().is(Biomes.TAIGA), "beside " + beside[i] + " m: " + after);
                    assertEquals(before.top(), after.top(), "the ground stays");
                    assertEquals(before.trees(), after.trees(), "nothing is thinned without a reading");
                }
            }
            assertTrue(old > 10, "old growth patches walked: " + old);
        }
    }

    /** Ground rising south by {@code rise} metres a metre, or north where negative. */
    private static Forest hillside(double latitude, double rise) throws Exception {
        return new Forest(latitude, 9.3, 10, 18, 1200, ClimateSource.CFB, WorldCoverSource.TREE_COVER,
                (dx, dz) -> Math.clamp(400 + rise * dz, 50, 900), EarthShorelineTest.biomes);
    }

    @Test void onlySlopesThatFaceThePoleCountAsShadedFromThirtyFiveDegrees() throws Exception {
        assertFalse(EarthForestV2.shaded(0.85, 0.1, 50) || EarthForestV2.shaded(-0.85, 0.1, 50) || EarthForestV2.shaded(0.85, -0.1, -44), "east and west are not the pole");
        assertTrue(EarthForestV2.shaded(0.4, 0.7, 50) && EarthForestV2.shaded(0.4, -0.7, -44) && !EarthForestV2.shaded(0.4, 0.7, -44));
        for (double latitude : new double[]{50.3, -44.6}) for (double degrees : new double[]{33, 40, 47}) for (boolean pole : new boolean[]{true, false}) {
            double rise = Math.tan(Math.toRadians(degrees)) * (pole == latitude > 0 ? 1 : -1);
            boolean keeps = degrees > (pole ? 35 : 44);
            try (Forest at = hillside(latitude, rise)) {
                // Blocks of one metre, and of two: the slope is the ground's, not the blocks'.
                for (int metres = 1; metres <= 2; metres++) {
                    EarthSettings settings = EarthSettings.at(latitude, 9.3);
                    EarthGenerator earth = new EarthGenerator(1234L, at.biomes,
                            new EarthSettings(latitude, 9.3, settings.metresPerBlock() * metres, settings.projection()), at.world.tiles, at.world.cover, at.climate, null);
                    earth.setCanopyReadings((cx, cz) -> 0);
                    earth.enableForestV2();
                    int[] home = earth.block(latitude, 9.3);
                    for (int voxel : new int[]{1, 2, 4, 8}) {
                        Surface s = earth.covered(WorldCoverSource.TREE_COVER, home[0], home[1], EarthGenerator.SEA + 400, MILD, 0.1, 50, 0, voxel);
                        assertEquals(keeps, s.trees() > 0, latitude + ", " + degrees + " degrees, facing the pole " + pole + ", " + metres + " m blocks, voxel " + voxel);
                    }
                }
            }
        }
    }

    /** A Dymaxion face lies at any angle to the compass, so a slope's facing has to be the ground's, not the blocks'. */
    @Test void aDymaxionSlopeFacesTheWayItDoesOnTheGround() throws Exception {
        // The Japan Alps, Yakutia, the Australian Alps and Zermatt. New Zealand's mapped forest never clears.
        for (double[] place : new double[][]{{36.3, 137.6}, {62.3, 125.4}, {-36.9, 147.3}, {46.0, 7.7}}) {
            double latitude = place[0], longitude = place[1];
            int turned = 0;
            for (int bearing = 10; bearing < 360; bearing += 40) {
                // The ground rises 40 degrees toward this bearing, clockwise from the way that leaves the pole.
                double away = Math.toRadians(bearing), rise = Math.tan(Math.toRadians(40)), south = Math.signum(latitude);
                boolean pole = bearing < 45 || bearing > 315;
                try (Forest at = new Forest(latitude, longitude, 10, 18, 1200, ClimateSource.CFB, WorldCoverSource.TREE_COVER,
                        (dx, dz) -> Math.clamp(400 + rise * (dx * Math.sin(away) + south * dz * Math.cos(away)), 50, 900), EarthShorelineTest.biomes)) {
                    for (String projection : new String[]{MercatorGrid.PROJECTION_ID, BteDymaxionProjection.PROJECTION_ID}) {
                        EarthSettings settings = EarthSettings.at(latitude, longitude, projection);
                        EarthGenerator earth = new EarthGenerator(1234L, at.biomes, settings, at.world.tiles, at.world.cover, at.climate, null);
                        earth.setCanopyReadings((cx, cz) -> 0);
                        earth.enableForestV2();
                        int[] home = earth.block(latitude, longitude);
                        Surface s = earth.covered(WorldCoverSource.TREE_COVER, home[0], home[1], EarthGenerator.SEA + 400, MILD, 0.1, 50, 0, 1);
                        assertEquals(pole, s.trees() > 0, projection + " at " + latitude + ", " + longitude + ", bearing " + bearing);
                        double[] unit = GlobeProjection.of(projection, settings.metresPerBlock()).eastUnit(home[0] + 0.5, home[1] + 0.5);
                        // What block +x and +z would have said.
                        double east = Math.sin(away), toSouth = south * Math.cos(away);
                        if (pole != EarthForestV2.shaded(0.8 * (east * unit[0] - toSouth * unit[1]), 0.8 * (east * unit[1] + toSouth * unit[0]), latitude)) turned++;
                    }
                }
            }
            assertTrue(turned > 0, "the blocks' own axes would be wrong somewhere at " + latitude + ", " + longitude);
        }
    }

    /** In a Mercator world the turn is by nothing at all, so every answer is the one it was. */
    @Test void mercatorSlopesAreNotTurned() {
        MercatorGrid grid = new MercatorGrid(0.7);
        java.util.Random random = new java.util.Random(428);
        for (int i = 0; i < 20000; i++) {
            double[] unit = grid.eastUnit((random.nextDouble() - 0.5) * 5e7, (random.nextDouble() - 0.5) * 5e7);
            assertTrue(unit[0] == 1 && unit[1] == 0);
            double x = i % 50 == 0 ? 0 : i % 51 == 0 ? Double.NaN : random.nextGaussian(), z = i % 52 == 0 ? 0 : i % 53 == 0 ? Double.NaN : random.nextGaussian();
            double east = x * unit[0] + z * unit[1], south = z * unit[0] - x * unit[1];
            // Adding 0.0 makes a zero's sign alike; no comparison sees it.
            if (!Double.isNaN(x) && !Double.isNaN(z)) {
                assertEquals(Double.doubleToRawLongBits(x + 0.0), Double.doubleToRawLongBits(east + 0.0));
                assertEquals(Double.doubleToRawLongBits(z + 0.0), Double.doubleToRawLongBits(south + 0.0));
            }
            double latitude = random.nextDouble() * 170 - 85;
            assertEquals(EarthForestV2.shaded(x, z, latitude), EarthForestV2.shaded(east, south, latitude));
        }
    }

    /** The elevation tiles a fresh world reads for the far columns round home at a level, or for near cubes at 0. */
    private static Set<String> tilesRead(double latitude, int version, int level, boolean relief) throws Exception {
        // Too gentle for v1's own slope rules, which read the finest tiles themselves.
        try (Forest at = new Forest(latitude, 9.3, 1, 14, 700, ClimateSource.DFC, WorldCoverSource.TREE_COVER,
                (dx, dz) -> Math.clamp(500 + 0.03 * dz, 60, 1500), EarthShorelineTest.biomes)) {
            EarthGenerator earth = at.generator(version, (cx, cz) -> 2);
            if (relief) earth.enableReliefV1();
            for (int i = -4; i < 4; i++) for (int j = -4; j < 4; j++) {
                if (level > 0) earth.farColumn(level, Math.floorDiv(at.x, 16 << level) + i, Math.floorDiv(at.z, 16 << level) + j, new FarColumn());
                else {
                    int cx = (at.x >> 4) + i, cz = (at.z >> 4) + j;
                    earth.generate(cx, earth.surfaceY(cx << 4, cz << 4) >> 4, cz);
                }
            }
            return new TreeSet<>(at.world.pngCache.keySet());
        }
    }

    /** Dwarf pine is told by the finest heights, which a far crown of the Alps must not ask for. */
    @Test void aColdFarColumnOfTheAlpsReadsNoFinerElevationThanItsLevel() throws Exception {
        for (int level : new int[] {4, 6, 8}) {
            Set<String> v1 = alpsRead(1, level), more = alpsRead(2, level);
            assertFalse(v1.isEmpty());
            more.removeAll(v1);
            assertEquals(Set.of(), more, "far level " + level);
        }
    }

    private static Set<String> alpsRead(int version, int level) throws Exception {
        try (Forest at = new Forest(47.0, 11.5, 1, 10, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER,
                (dx, dz) -> 600, EarthShorelineTest.biomes)) {
            EarthGenerator earth = at.generator(version, (cx, cz) -> 20);
            earth.farColumn(level, Math.floorDiv(at.x, 16 << level), Math.floorDiv(at.z, 16 << level), new FarColumn());
            return new TreeSet<>(at.world.pngCache.keySet());
        }
    }

    @Test void aStandInClearsWhereTheLoadedMapReadsBare() throws Exception {
        try (Forest at = temperate()) {
            for (int metres : new int[] {0, 20, CanopySource.NOT_LOADED}) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> metres);
                int[] ground = new int[2];
                earth.previewing(4);
                earth.previewGround(4, at.x, at.z, ground);
                Surface surface = earth.farSurface(4, at.x, at.z, ground[0], ground[1], 0);
                earth.previewing(0);
                // Nothing loaded leaves the forest.
                assertEquals(metres == 0, surface.trees() == 0, metres + " m: " + surface);
            }
        }
    }

    @Test void aStandInThinsLowSubpolarWoodsAsTheRealColumnDoes() throws Exception {
        try (Forest at = new Forest(64, 9.3, 4, 10, 1200, ClimateSource.DFC)) {
            for (int metres : new int[] {1, 5, 20}) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> metres);
                int[] ground = new int[2];
                earth.ground(at.x, at.z, ground);
                int real = earth.surface(at.x, at.z, ground[0], ground[1], 0, 1, null).trees();
                earth.previewing(4);
                earth.previewGround(4, at.x, at.z, ground);
                int standIn = earth.farSurface(4, at.x, at.z, ground[0], ground[1], 0).trees();
                earth.previewing(0);
                assertEquals(real == 0, standIn == 0, metres + " m: " + real + " near, " + standIn + " in the stand-in");
                assertEquals(metres == 1, standIn == 0, metres + " m");
            }
        }
    }

    @Test void theShadeRuleDownloadsNoElevationV1DoesNot() throws Exception {
        for (double latitude : new double[]{45, 62}) for (int level = 0; level <= 3; level++) for (boolean relief : new boolean[]{false, true}) {
            Set<String> v1 = tilesRead(latitude, 1, level, relief), more = tilesRead(latitude, 2, level, relief);
            assertFalse(v1.isEmpty());
            more.removeAll(v1);
            assertEquals(Set.of(), more, latitude + ", far level " + level + ", relief " + relief);
        }
    }

    @Test void otherModsTreesAreKeptOutExactlyWhereTheSurfaceMakesAClearing() throws Exception {
        int[] kinds = {WorldCoverSource.TREE_COVER, WorldCoverSource.WATER, WorldCoverSource.TREE_COVER, WorldCoverSource.NO_DATA, WorldCoverSource.TREE_COVER,
                WorldCoverSource.WETLAND, WorldCoverSource.GRASSLAND, WorldCoverSource.TREE_COVER, WorldCoverSource.BUILT_UP, WorldCoverSource.SHRUBLAND,
                WorldCoverSource.MANGROVES, WorldCoverSource.CROPLAND, WorldCoverSource.BARE, WorldCoverSource.TREE_COVER};
        // A temperate coast, Florida's flooded grassland and mangrove coasts, the same coast too cold for mangroves, a high meadow, and over the tree line.
        double[][] places = {{50.3, 9.3, 10, 18, 1200, ClimateSource.CFB, 0}, {25.6, -80.9, 24, 28, 1400, ClimateSource.AW, 0}, {25.2, -80.9, 24, 28, 1400, ClimateSource.AW, 0},
                {25.2, -80.9, 9, 24, 1400, ClimateSource.CFA, 0}, {46.5, 9.3, 9, 18, 1500, ClimateSource.DFB, 1700}, {46.5, 9.3, -2, 5, 1500, ClimateSource.ET, 1700}};
        Map<String, Integer> seen = new TreeMap<>();
        for (int p = 0; p < places.length; p++) {
            double[] q = places[p];
            DoubleBinaryOperator height = (dx, dz) -> {
                // Sea in the west, then a low shore, flats, and hills whose steepness grows eastwards.
                double inland = dx + 160;
                if (q[6] > 0) return q[6] + Math.max(0, dx) * 0.4 * Math.sin(dz / 30.0);
                return inland < 0 ? -6 : inland < 130 ? 1 + inland / 40 : 4.2 + (inland - 130) * 0.25 + Math.max(0, dx - 60) * 0.5 * (1 + Math.sin(dz / 25.0));
            };
            HttpServer chelsa = EarthForestPlacementTest.chelsa((int) (KELVIN + q[2] * 10), (int) (KELVIN + q[3] * 10), (int) (q[4] * 10), (int) q[5]);
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, q[0], q[1], height, (dx, dz) -> kinds[Math.floorMod(Math.floorDiv(dz, 40), kinds.length)]);
                 var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
                EarthGenerator[] made = new EarthGenerator[3];
                for (int version = 1; version <= 2; version++) {
                    EarthGenerator earth = made[version] = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(q[0], q[1]), world.tiles, world.cover, climate, null);
                    // Low readings with a tall tree always near, so only a clearing reads as no canopy at all.
                    earth.setCanopyReadings((cx, cz) -> Math.floorMod(cx, 3) == 0 && Math.floorMod(cz, 3) == 0 ? 20 : Math.floorMod(cx * 7 + cz * 3, 5));
                    if (version == 1) earth.enableForestV1();
                    else earth.enableForestV2();
                }
                for (int dx = -170; dx < 160; dx += 7) for (int dz = -280; dz < 280; dz += 5) {
                    int x = world.homeX + dx, z = world.homeZ + dz, y = made[2].surfaceY(x, z), water = made[2].waterY(x, z);
                    if (water > y) continue;
                    int slope = Math.abs(made[2].surfaceY(x + 1, z) - made[2].surfaceY(x - 1, z)) + Math.abs(made[2].surfaceY(x, z + 1) - made[2].surfaceY(x, z - 1));
                    Surface old = made[1].surface(x, z, y, water, slope, 1, null), now = made[2].surface(x, z, y, water, slope, 1, null);
                    // A crag is bare rock under either, whether it stands in woods or over them.
                    if (old.trees() == 0 && old.top().is(Blocks.STONE) && now.top().is(Blocks.STONE)) continue;
                    // In forest v2's open mountain ground rock follows the slope over a few blocks, not each column's step, so
                    // where nothing stood a stone and grass may have changed places.
                    if (old.trees() == 0 && now.trees() == 0 && (old.top().is(Blocks.STONE) && now.top().is(Blocks.GRASS_BLOCK)
                            || old.top().is(Blocks.GRASS_BLOCK) && now.top().is(Blocks.STONE))) continue;
                    // Brown ground turned to grass is no clearing where nothing stood before.
                    boolean greened = old.trees() == 0 && (old.top().is(Blocks.PODZOL) || old.top().is(Blocks.COARSE_DIRT)) && now.top().is(Blocks.GRASS_BLOCK) && now.biome() == old.biome();
                    boolean clearing = now.trees() == 0 && !now.equals(old) && !greened;
                    // Asked of another column first, so the answer is worked out again rather than remembered.
                    if ((dx + dz & 1) == 0) made[2].canopy(x + 1, z);
                    String kind = "place " + p + " cover " + kinds[Math.floorMod(Math.floorDiv(dz, 40), kinds.length)] + " " + now.biome().unwrapKey().orElseThrow().location().getPath();
                    assertEquals(clearing, made[2].canopy(x, z) == 0, kind + " at " + dx + ", " + dz + ": " + old + " / " + now);
                    seen.merge(kind + (clearing ? " cleared" : " kept"), 1, Integer::sum);
                }
            } finally {
                chelsa.stop(0);
            }
        }
        for (String[] kind : new String[][]{{"cover 10 beach", "kept"}, {"cover 0 beach", "kept"}, {"cover 80 plains", "cleared"}, {"cover 0 plains", "cleared"}, {"cover 50 plains", "cleared"},
                {"cover 10 mangrove_swamp", "kept"}, {"place 1 cover 10 swamp", "cleared"}, {"place 3 cover 10 plains", "cleared"}, {"place 4 cover 10 taiga", "cleared"}, {"cover 90 snowy_plains", "cleared"}})
            assertTrue(seen.entrySet().stream().anyMatch(e -> e.getKey().contains(kind[0]) && e.getKey().endsWith(kind[1]) && e.getValue() > 0), String.join(" ", kind) + " in " + seen);
        assertTrue(seen.keySet().stream().noneMatch(k -> k.contains("beach") && k.endsWith("cleared")), "a beach is no clearing");
    }

    @Test void aShoreV2BeachBesideForestIsNoClearing() throws Exception {
        // Sea in the west, 60 blocks of beach along a winding coast, and forest behind it that reads bare in places.
        DoubleBinaryOperator inland = (dx, dz) -> dx + 25 * Math.sin(dz / 60);
        DoubleBinaryOperator height = (dx, dz) -> inland.applyAsDouble(dx, dz) < 0 ? -4 : 1.5 + Math.min(6, inland.applyAsDouble(dx, dz) * 0.03);
        IntBinaryOperator cover = (dx, dz) -> {
            double in = inland.applyAsDouble(dx, dz);
            return dx < -1500 ? WorldCoverSource.NO_DATA : in < 0 ? WorldCoverSource.WATER : in < 60 ? WorldCoverSource.BARE : WorldCoverSource.TREE_COVER;
        };
        HttpServer chelsa = EarthForestPlacementTest.chelsa(KELVIN + 260, KELVIN + 270, 22000, ClimateSource.AF);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 5, 9.3, height, cover);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            EarthGenerator[] made = new EarthGenerator[3];
            for (int forest = 1; forest <= 2; forest++) {
                EarthGenerator earth = made[forest] = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(5, 9.3), world.tiles, world.cover, climate, null);
                earth.setCanopyReadings((cx, cz) -> Math.floorMod(cx, 3) == 0 && Math.floorMod(cz, 3) == 0 ? 20 : 0);
                earth.enableHydrologyV2();
                earth.enableShoreV2();
                if (forest == 1) earth.enableForestV1();
                else earth.enableForestV2();
            }
            EarthGenerator earth = made[2];
            int cleared = 0, woods = 0, wooded = 0, palms = 0;
            for (int dx = -60; dx < 140; dx += 2) for (int dz = -200; dz < 200; dz += 5) {
                int x = world.homeX + dx, z = world.homeZ + dz, y = earth.surfaceY(x, z), water = earth.waterY(x, z);
                if (water > y) continue;
                int slope = Math.abs(earth.surfaceY(x + 1, z) - earth.surfaceY(x - 1, z)) + Math.abs(earth.surfaceY(x, z + 1) - earth.surfaceY(x, z - 1));
                Surface old = made[1].surface(x, z, y, water, slope, 1, null), now = earth.surface(x, z, y, water, slope, 1, null);
                String at = dx + ", " + dz + ": " + old + " / " + now;
                boolean clearing = now.trees() == 0 && !now.equals(old);
                assertEquals(clearing, earth.canopy(x, z) == 0, at);
                if (now.top().is(Blocks.SAND)) {
                    assertEquals(old, now, at);
                    if (earth.cover(x, z, 1) == WorldCoverSource.TREE_COVER) wooded++;
                    if (now.trees() > 0) palms++;
                } else if (clearing) cleared++;
                else if (now.trees() > 0) woods++;
            }
            String seen = cleared + " cleared, " + woods + " wooded, " + palms + " under palms, " + wooded + " of sand mapped as forest";
            assertTrue(cleared > 100 && woods > 100 && palms > 100 && wooded > 20, seen);
        } finally {
            chelsa.stop(0);
        }
    }

    /** Recorded on the commit before v2, with 2 m of canopy everywhere, which v2 would clear. */
    @Test void olderAndUnpinnedWorldsKeepTheirExactBlocks() throws Exception {
        try (Forest at = temperate(); Forest north = boreal()) {
            assertEquals(OLD, List.of(blocks(at, 0), blocks(at, 1), blocks(north, 0), blocks(north, 1)));
            assertFalse(OLD.contains(blocks(at, 2)), "the readings matter to v2");
        }
    }

    private static final List<Long> OLD = List.of(8808659764435301343L, 2016675978134124840L, -8153337510356998324L, -4520072888167480365L);

    /** The same where v2's own countries are: New South Wales, Fiordland, the Alps' dwarf belt, Zambia and Kakadu; recorded on 91774f22. */
    @Test void olderWorldsKeepTheirExactBlocksInTheCountriesToo() throws Exception {
        List<Long> found = new ArrayList<>();
        for (double[] p : new double[][]{{-31.88, 152.45, 15, 21, 1300, ClimateSource.CFA, 20}, {-44.8, 167.7, 8, 13, 4000, ClimateSource.CFB, 20},
                {47.0, 11.5, 1, 10, 1400, ClimateSource.DFC, 2}, {-11.7, 24.4, 21, 24, 1300, ClimateSource.CWA, 12}, {-12.9, 132.6, 27, 30, 1400, ClimateSource.AW, 9}})
            try (Forest at = new Forest(p[0], p[1], p[2], p[3], p[4], (int) p[5])) {
                for (int version = 0; version <= 1; version++) found.add(blocks(at, version, p[6]));
            }
        assertEquals(COUNTRIES, found);
    }

    private static final List<Long> COUNTRIES = List.of(7185730893021051176L, 8306193052208035041L, -7291472859213040755L, 7785976235335407819L, -4079381200590525819L,
            -7591565464891713990L, 5092089030792059899L, 8656026142747997545L, 8827763426450907751L, 6061169874373803784L);

    private static long blocks(Forest at, int version) { return blocks(at, version, 2.0); }

    private static long blocks(Forest at, int version, double stand) {
        EarthGenerator earth = at.generator(version, null);
        earth.setStandOverride(stand);
        int cy = earth.surfaceY(at.x, at.z) >> 4;
        long hash = 7;
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) for (int k = 0; k <= 1; k++) {
            LevelChunkSection cube = earth.generate((at.x >> 4) + i, cy + k, (at.z >> 4) + j);
            for (int b = 0; b < 4096; b++) hash = hash * 31 + cube.getBlockState(b & 15, b >> 8, b >> 4 & 15).toString().hashCode();
        }
        return hash;
    }
}
