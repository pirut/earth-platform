package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Recovery of saved builds must preserve later live edits, including demolition. */
class FarServerEditsTest {
    private static Registry<Biome> biomes;
    private static Holder<Biome> forest;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        biomes = registry.freeze();
        forest = biomes.getHolderOrThrow(Biomes.FOREST);
    }

    private static final int GROUND = 63;

    /** Flat grass up to {@link #GROUND} beneath the saved builds. */
    private record Forest(String mode) implements CubeGenerator {
        @Override public String id() { return "forest-test"; }
        @Override public LevelChunkSection generate(int cubeX, int cubeY, int cubeZ) { return section(); }
        @Override public int surfaceY(int x, int z) { return GROUND; }
        @Override public int seaLevel() { return 0; }
        @Override public String farFingerprint() { return mode; }
        @Override public void farColumn(int level, int columnX, int columnZ, FarColumn out) {
            int voxel = 1 << level, groundTop = Math.floorDiv(GROUND + 1, voxel) - 1;
            out.bottom = 0;
            for (int sy = 0; sy <= groundTop >> 4; sy++) out.sections.add(section());
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) for (int y = 0; y <= groundTop; y++)
                out.sections.get(y >> 4).setBlockState(x, y & 15, z, y == groundTop ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.DIRT.defaultBlockState(), false);
            for (LevelChunkSection section : out.sections) section.recalcBlockCounts();
        }
    }

    private static LevelChunkSection section() {
        return new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES),
                new PalettedContainer<>(biomes.asHolderIdMap(), forest, PalettedContainer.Strategy.SECTION_BIOMES));
    }

    private static LocalPipe.FarColumn generate(FarServer server, long key) throws Exception {
        var make = FarServer.class.getDeclaredMethod("make", long.class, boolean.class);
        make.setAccessible(true);
        var entry = make.invoke(server, key, false);
        var local = entry.getClass().getDeclaredMethod("toLocal", io.earthplatform.minecraft.cubic.net.CubePayloads.FarAsOf.class);
        local.setAccessible(true);
        return (LocalPipe.FarColumn) local.invoke(entry, (Object) null);
    }

    private static void settle(FarServer server) throws Exception {
        var field = FarServer.class.getDeclaredField("summarizer");
        field.setAccessible(true);
        ((java.util.concurrent.ExecutorService) field.get(server)).submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test void undergroundEditsStayOutOfSurfaceWorkButHighBuildsSurvive(@TempDir Path world) throws Exception {
        var registry = SurfacePacketFixtures.biomes();
        var storage = new CubeStorage(world.resolve("cubes"));
        var codec = new CubeCodec(registry);
        var server = new FarServer(new SurfacePacketFixtures.Country(5), storage, codec, registry);
        long key = Far.key(0, 0, 0);
        try {
            settle(server);
            var cube = new LevelChunkSection(registry);
            cube.setBlockState(2, 7, 4, Blocks.GOLD_BLOCK.defaultBlockState(), false);
            var deep = codec.writeGenerated(0, -12000, 0, cube, java.util.List.of());
            deep.remove(CubeCodec.UNTOUCHED);
            storage.put(CubeKey.pack(0, -12000, 0), deep);
            var ground = generate(server, key);
            assertTrue(ground.packet() != null);
            int y = ground.bottom() + Far.MAX_SECTIONS - 1;
            var tower = codec.writeGenerated(0, y, 0, cube, java.util.List.of());
            tower.remove(CubeCodec.UNTOUCHED);
            storage.put(CubeKey.pack(0, y, 0), tower);
            var built = generate(server, key);
            assertEquals(Far.MAX_SECTIONS, built.sections().length);
            assertTrue(built.sections()[Far.MAX_SECTIONS - 1].getBlockState(2, 7, 4).is(Blocks.GOLD_BLOCK));
            assertTrue(built.sections()[0] != null && !built.sections()[0].hasOnlyAir());
        } finally {
            server.close();
            storage.close();
        }
    }

    /** A solid 16-cube at height 144: large enough to fill one coarse voxel's eighth-volume threshold. */
    private static LevelChunkSection solid(BlockState state) {
        LevelChunkSection cube = section();
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
            cube.setBlockState(x, y, z, state, false);
        cube.recalcBlockCounts();
        return cube;
    }

    private static boolean contains(LocalPipe.FarColumn column, BlockState state) {
        for (LevelChunkSection section : column.sections()) {
            if (section == null) continue;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                if (section.getBlockState(x, y, z) == state) return true;
        }
        return false;
    }

    private static void save(CubeStorage storage, CubeCodec codec, long key, LevelChunkSection cube) throws Exception {
        var tag = codec.writeGenerated(CubeKey.x(key), CubeKey.y(key), CubeKey.z(key), cube, java.util.List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        storage.put(key, tag);
    }

    private static void scanOldSaves(FarServer server) throws Exception {
        var method = FarServer.class.getDeclaredMethod("scanOldSaves");
        method.setAccessible(true);
        method.invoke(server);
    }

    @Test void oldSaveScanKeepsAnUnchangedBuildAfterReopening(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3), coarse = Far.key(5, -1, 0);
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, cubeKey, solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        storage.close();
        // Invoke migration directly, so this test need not race its constructor-started thread.
        new FarBuilds(world.resolve("builds")).markScanned();
        storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            scanOldSaves(server);
            assertTrue(contains(generate(server, coarse), Blocks.GOLD_BLOCK.defaultBlockState()), "migration still records unchanged saved builds");
        } finally { server.close(); storage.close(); }
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            assertTrue(contains(generate(server, coarse), Blocks.GOLD_BLOCK.defaultBlockState()), "migrated summary survives reopening");
        } finally { server.close(); storage.close(); }
    }

    @Test void oldSaveScanCannotResurrectADemolishedBuildAfterReopening(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3), coarse = Far.key(5, -1, 0), fine = Far.key(0, -2, 3);
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, cubeKey, solid(Blocks.STONE.defaultBlockState()));
        storage.close();
        // Drive the real scanner explicitly so its old snapshot can be paused without sleeps.
        new FarBuilds(world.resolve("builds")).markScanned();
        var reading = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        CubeGenerator generator = new CubeGenerator() {
            final Forest forest = new Forest("");
            @Override public String id() { return forest.id(); }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) { forest.farColumn(level, x, z, out); }
            @Override public int surfaceY(int x, int z) {
                if (first.compareAndSet(true, false)) {
                    reading.countDown();
                    try { assertTrue(resume.await(10, java.util.concurrent.TimeUnit.SECONDS), "scanner released"); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
                }
                return GROUND;
            }
        };
        storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(generator, storage, codec, biomes);
        var scanner = java.util.concurrent.Executors.newSingleThreadExecutor();
        FarServer scanningServer = server;
        try {
            var scan = scanner.submit(() -> {
                scanOldSaves(scanningServer);
                return null;
            });
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS), "scanner captured the old build");
            LevelChunkSection empty = section();
            save(storage, codec, cubeKey, empty);
            server.edited(CubeKey.x(cubeKey), CubeKey.z(cubeKey));
            server.summarize(cubeKey, empty.getStates().copy());
            settle(server);
            resume.countDown();
            scan.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(contains(generate(server, coarse), Blocks.STONE.defaultBlockState()), "old snapshot must not restore the coarse build");
            assertFalse(contains(generate(server, fine), Blocks.STONE.defaultBlockState()));
        } finally {
            resume.countDown();
            scanner.shutdownNow();
            assertTrue(scanner.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
            server.close();
            storage.close();
        }
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            assertFalse(contains(generate(server, coarse), Blocks.STONE.defaultBlockState()), "demolition survives saving and reopening");
            assertFalse(contains(generate(server, fine), Blocks.STONE.defaultBlockState()));
            assertEquals(0, new FarBuilds(world.resolve("builds")).in(-2, -2, 3, 3).size());
        } finally { server.close(); storage.close(); }
    }

    private static final int POOL = 62, BED = POOL - 8;

    /** Water eight blocks deep everywhere. */
    private static final class Pool extends io.earthplatform.minecraft.cubic.gen.SurfaceGenerator {
        private static final BlockState SAND = Blocks.SAND.defaultBlockState();
        Pool() { super(1, SurfacePacketFixtures.biomes(), net.minecraft.util.RandomSource.create(1)); }
        @Override protected void ground(int x, int z, int[] out) { out[0] = BED; out[1] = POOL; }
        @Override protected Surface surface(int x, int z, int h, int w, int slope) {
            return new Surface(SurfacePacketFixtures.biomes().getHolderOrThrow(Biomes.OCEAN), SAND, SAND, 0, 0, 0, 0, 0, false);
        }
        @Override public String id() { return "pool-test"; }
        @Override public int seaLevel() { return POOL; }
        @Override protected int shoreLevel() { return POOL; }
        @Override protected boolean emeralds(int maxGround) { return false; }
    }

    private static LevelChunkSection pool(int cubeY, int bed, int water) {
        LevelChunkSection cube = section();
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int at = cubeY * 16 + y;
            cube.setBlockState(x, y, z, (at <= bed ? Blocks.SAND : at <= water ? Blocks.WATER : Blocks.AIR).defaultBlockState(), false);
        }
        cube.recalcBlockCounts();
        return cube;
    }

    /** The depth a far column says its water has (see {@link FarColumn#depths}) follows a pool filled in, dug deeper or built over. */
    @Test void theDepthOfWaterFollowsWhatWasFilledInAndDugOut(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        FarServer server = new FarServer(new Pool(), storage, codec, biomes);
        try {
            server.settle();
            // The lower four blocks filled in; dug into the cube below, which is saved too; filled to the top; and saved with no change but a lamp under water.
            save(storage, codec, CubeKey.pack(0, 3, 0), pool(3, BED + 4, POOL));
            save(storage, codec, CubeKey.pack(1, 3, 0), pool(3, 0, POOL));
            save(storage, codec, CubeKey.pack(1, 2, 0), pool(2, 40, POOL));
            save(storage, codec, CubeKey.pack(0, 3, 1), pool(3, POOL, POOL));
            LevelChunkSection lit = pool(3, BED, POOL);
            lit.setBlockState(5, 10, 5, Blocks.SEA_LANTERN.defaultBlockState(), false);
            save(storage, codec, CubeKey.pack(1, 3, 1), lit);
            for (int level = 1; level <= Far.EDIT_LEVELS; level++) {
                byte[] depths = generate(server, Far.key(level, 0, 0)).depths();
                int cube = 16 >> level;
                for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int expected = x < cube && z < cube ? 4 : x < 2 * cube && z < cube ? POOL - 40 : x < cube && z < 2 * cube ? 0 : 8;
                    assertEquals(expected, depths[z << 4 | x], "level " + level + ", voxel column " + x + ", " + z);
                }
            }
            // Coarser, builds stand on the ground as their summaries say.
            FarColumn coarse = new FarColumn();
            new Pool().farColumn(6, 0, 0, coarse);
            var builds = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<FarBuilds.Summary>();
            for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) for (int y = 3; y < 9; y++) {
                byte[] tops = new byte[256];
                java.util.Arrays.fill(tops, (byte) 15);
                builds.put(CubeKey.pack(x, y, z), new FarBuilds.Summary(tops, 0, Blocks.BRICKS.defaultBlockState()));
            }
            assertEquals(8, coarse.depths[0]);
            assertTrue(FarBuilds.fold(6, 0, 0, builds, coarse, (column, index) -> {
                while (column.sections.size() <= index) column.sections.add(section());
                return column.sections.get(index);
            }) > 0);
            assertEquals(0, coarse.depths[0]);
            assertEquals(8, coarse.depths[1]);
        } finally { server.close(); storage.close(); }
    }

    /** The world closes while the last saved cube is read, and that one holds no build: the scan comes to its end as if all were well. */
    @Test void aScanCutShortByTheWorldClosingIsNotMarkedDone(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, CubeKey.pack(-2, 9, 3), solid(Blocks.STONE.defaultBlockState()));
        storage.close();
        FarBuilds builds = new FarBuilds(world.resolve("builds"));
        FarServer[] opened = new FarServer[1];
        boolean[] closes = {true};
        Forest forest = new Forest("");
        CubeGenerator generator = new CubeGenerator() {
            @Override public String id() { return forest.id(); }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) { forest.farColumn(level, x, z, out); }
            @Override public int surfaceY(int x, int z) {
                if (closes[0]) {
                    closes[0] = false;
                    opened[0].close();
                }
                // The cube is all ground: nothing built in it.
                return 1000;
            }
        };
        // Told it is done while the server opens, so its own scan does not run beside this one.
        builds.markScanned();
        storage = new CubeStorage(world.resolve("cubes"));
        try {
            opened[0] = new FarServer(generator, storage, codec, biomes);
            try (var files = java.nio.file.Files.list(world.resolve("builds"))) { for (Path file : files.toList()) java.nio.file.Files.delete(file); }
            scanOldSaves(opened[0]);
            assertFalse(closes[0], "the world closed during the scan");
            assertFalse(builds.scanned(), "the next opening reads the saves again");
        } finally { storage.close(); }
        storage = new CubeStorage(world.resolve("cubes"));
        builds.markScanned();
        opened[0] = new FarServer(generator, storage, codec, biomes);
        try {
            try (var files = java.nio.file.Files.list(world.resolve("builds"))) { for (Path file : files.toList()) java.nio.file.Files.delete(file); }
            scanOldSaves(opened[0]);
            assertTrue(builds.scanned(), "one that ran to its end is");
        } finally { opened[0].close(); storage.close(); }
    }

    @Test void aScanWhoseBuildsCouldNotBeWrittenIsNotMarkedDone(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3);
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, cubeKey, solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        FarBuilds builds = new FarBuilds(world.resolve("builds"));
        builds.markScanned();
        FarServer server = new FarServer(new Forest(""), storage, codec, biomes);
        try {
            java.nio.file.Files.delete(world.resolve("builds/scanned-v2"));
            // A folder with something in it stands where the build's file goes.
            Path blocked = world.resolve("builds/b.-1.0.nbt");
            java.nio.file.Files.createDirectories(blocked.resolve("in the way"));
            scanOldSaves(server);
            assertFalse(builds.scanned());
            java.nio.file.Files.delete(blocked.resolve("in the way"));
            java.nio.file.Files.delete(blocked);
            scanOldSaves(server);
            assertTrue(builds.scanned());
            assertTrue(java.nio.file.Files.isRegularFile(blocked), "written at the next try");
        } finally { server.close(); storage.close(); }
    }

    @Test void closingWaitsForTheScanAndNothingItReadsLaterIsKept(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        for (int x = 0; x < 50; x++) save(storage, codec, CubeKey.pack(x, 9, 3), solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        var reading = new java.util.concurrent.CountDownLatch(1);
        var detached = new java.util.concurrent.atomic.AtomicBoolean();
        var after = new java.util.concurrent.atomic.AtomicInteger();
        Forest forest = new Forest("");
        CubeGenerator generator = new CubeGenerator() {
            @Override public String id() { return forest.id(); }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) { forest.farColumn(level, x, z, out); }
            @Override public int surfaceY(int x, int z) {
                reading.countDown();
                if (detached.get()) after.incrementAndGet();
                if ((x & 15) == 0 && (z & 15) == 0) try { Thread.sleep(20); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                return GROUND;
            }
        };
        FarServer server = new FarServer(generator, storage, codec, biomes);
        assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
        // As the world closes: the saves, then the generator, then this.
        server.stopScan();
        storage.close();
        server.awaitScan();
        detached.set(true);
        server.close();
        assertEquals(0, after.get(), "the scan had ended before the generator went");
        assertFalse(new FarBuilds(world.resolve("builds")).scanned());
    }

    /** The world waits for the scan before it lets go of the generator, and closing the far server after that does not wait anew. */
    @Test void aScanThatHangsIsWaitedForOnce(@TempDir Path world) throws Exception {
        CubeCodec codec = new CubeCodec(biomes);
        CubeStorage storage = new CubeStorage(world.resolve("cubes"));
        save(storage, codec, CubeKey.pack(0, 9, 0), solid(Blocks.GOLD_BLOCK.defaultBlockState()));
        var reading = new java.util.concurrent.CountDownLatch(1);
        var hung = new java.util.concurrent.CountDownLatch(1);
        FarServer server = new FarServer(new CubeGenerator() {
            @Override public String id() { return "hangs"; }
            @Override public LevelChunkSection generate(int x, int y, int z) { return section(); }
            @Override public int seaLevel() { return 0; }
            @Override public void farColumn(int level, int x, int z, FarColumn out) {}
            @Override public int surfaceY(int x, int z) {
                reading.countDown();
                try { hung.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                return GROUND;
            }
        }, storage, codec, biomes);
        try {
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
            long start = System.nanoTime();
            server.awaitScan();
            server.close();
            long seconds = (System.nanoTime() - start) / 1_000_000_000;
            assertTrue(seconds >= 9 && seconds < 15, "waited " + seconds + " s in all");
        } finally {
            hung.countDown();
            storage.close();
        }
    }

    @Test void savedBuildAndItsRemovalSurviveReopeningWithoutATick(@TempDir Path world) throws Exception {
        long cubeKey = CubeKey.pack(-2, 9, 3), coarse = Far.key(5, -1, 0), fine = Far.key(0, -2, 3);
        CubeCodec codec = new CubeCodec(biomes);
        // Avoid the migration scan: this exercises current saves and the final-save summary path.
        new FarBuilds(world.resolve("builds")).markScanned();
        for (boolean built : new boolean[] {true, false}) {
            CubeStorage storage = new CubeStorage(world.resolve("cubes"));
            FarServer server = new FarServer(new Forest(""), storage, codec, biomes);
            try {
                LevelChunkSection cube = built ? solid(Blocks.GOLD_BLOCK.defaultBlockState()) : section();
                save(storage, codec, cubeKey, cube);
                server.edited(CubeKey.x(cubeKey), CubeKey.z(cubeKey));
                server.summarize(cubeKey, cube.getStates().copy());
                // No tick: close must flush the final summary even after a demolition.
            } finally { server.close(); storage.close(); }
            storage = new CubeStorage(world.resolve("cubes"));
            server = new FarServer(new Forest(""), storage, codec, biomes);
            try {
                assertEquals(built, contains(generate(server, coarse), Blocks.GOLD_BLOCK.defaultBlockState()), "coarse saved build");
                assertEquals(built, contains(generate(server, fine), Blocks.GOLD_BLOCK.defaultBlockState()), "fine saved build");
            } finally { server.close(); storage.close(); }
        }
    }

}
