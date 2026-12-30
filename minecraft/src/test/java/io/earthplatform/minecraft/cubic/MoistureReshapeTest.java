package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Rain on a field must not remake far columns, nor turn generated farm cubes into edited ones. */
class MoistureReshapeTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final BlockState DRY = Blocks.FARMLAND.defaultBlockState();
    private static final BlockState WET = DRY.setValue(FarmBlock.MOISTURE, 7);

    @Test void onlyMoistureIsNoReshape() {
        assertFalse(CubeWorld.reshapes(DRY, WET));
        assertTrue(CubeWorld.reshapes(DRY, Blocks.DIRT.defaultBlockState()));
        assertTrue(CubeWorld.reshapes(Blocks.GRASS_BLOCK.defaultBlockState(), DRY));
    }

    @Test void aWettedCubeStaysAsGeneratedInTheSaveAndOffTheEditIndex(@TempDir java.nio.file.Path directory) throws Exception {
        var biomes = SurfacePacketFixtures.biomes();
        var codec = new CubeCodec(biomes);
        var states = new PalettedContainer<>(net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(),
                PalettedContainer.Strategy.SECTION_STATES);
        var biome = new PalettedContainer<>(biomes.asHolderIdMap(), biomes.holders().findFirst().orElseThrow(),
                PalettedContainer.Strategy.SECTION_BIOMES);
        Cube cube = new Cube(2, 4, 3, new LevelChunkSection(states, biome));
        var storage = new CubeStorage(directory);
        {
            CubeWorld.markChanged(cube, DRY, WET);
            assertTrue(cube.modified && cube.dirty, "saved all the same");
            assertFalse(cube.reshaped);
            var tag = codec.write(cube, RegistryAccess.EMPTY);
            assertTrue(tag.getBoolean(CubeCodec.UNTOUCHED));
            storage.put(cube.key, tag);
            assertEquals(0, storage.editedIn(2, 2, 4, 4, 3, 3).size());
            // Play changes it, and rain afterwards does not undo that.
            CubeWorld.markChanged(cube, WET, Blocks.DIRT.defaultBlockState());
            CubeWorld.markChanged(cube, DRY, WET);
            tag = codec.write(cube, RegistryAccess.EMPTY);
            assertFalse(tag.getBoolean(CubeCodec.UNTOUCHED));
            storage.put(cube.key, tag);
            assertEquals(1, storage.editedIn(2, 2, 4, 4, 3, 3).size());
            storage.close();
        }
    }

    /** A generated cube is copied and written by a worker; rain on it meanwhile must still reach the disk. */
    @Test void aCubeWettedWhileItsCopyIsStoredIsStoredAgain() {
        var biomes = SurfacePacketFixtures.biomes();
        var states = new PalettedContainer<>(net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(),
                PalettedContainer.Strategy.SECTION_STATES);
        var biome = new PalettedContainer<>(biomes.asHolderIdMap(), biomes.holders().findFirst().orElseThrow(),
                PalettedContainer.Strategy.SECTION_BIOMES);
        // Wetted before the worker ran, and after it had but before the write was made.
        for (boolean encodedFirst : new boolean[] {false, true}) {
            Cube cube = new Cube(2, 4, 3, new LevelChunkSection(states, biome));
            var disk = new java.util.HashMap<Long, Integer>();
            var workers = new java.util.ArrayDeque<Runnable>();
            var server = new java.util.ArrayDeque<Runnable>();
            var queue = new ServerCubeWorld.UntouchedStoreQueue<Integer>(() -> false, key -> cube, disk::put, entry -> true,
                    (key, failure) -> { throw new AssertionError(failure); });
            int[] live = {0};
            CubeWorld.markChanged(cube, DRY, DRY);
            Runnable store = () -> {
                int copy = live[0];
                queue.enqueue(cube, false, java.util.List.of(), () -> copy, workers::add, server::add);
            };
            store.run();
            if (encodedFirst) workers.remove().run();
            live[0] = 7;
            CubeWorld.markChanged(cube, DRY, WET);
            if (!encodedFirst) {
                // The next save comes before the older copy is written: the newer copy takes its place.
                store.run();
            }
            while (!workers.isEmpty()) workers.remove().run();
            while (!server.isEmpty()) server.remove().run();
            if (encodedFirst) {
                assertTrue(cube.dirty, "the disk is behind, so it is still to be saved");
                store.run();
                while (!workers.isEmpty()) workers.remove().run();
                while (!server.isEmpty()) server.remove().run();
            }
            assertEquals(7, disk.get(cube.key));
            assertFalse(cube.dirty);
        }
    }
}
