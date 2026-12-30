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
}
