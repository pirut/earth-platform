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
        var local = entry.getClass().getDeclaredMethod("toLocal");
        local.setAccessible(true);
        return (LocalPipe.FarColumn) local.invoke(entry);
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
