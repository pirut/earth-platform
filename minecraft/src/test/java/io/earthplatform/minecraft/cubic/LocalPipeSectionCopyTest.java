package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.net.LocalPipe;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Regression tests for singleplayer {@link LocalPipe} section deep-copying and token draining. */
class LocalPipeSectionCopyTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void deepCopyContainerSurvives4BitTo5BitPaletteGrowthWithoutMutatingSource() {
        Block[] paletteBlocks = {
            Blocks.AIR, Blocks.STONE, Blocks.DIRT, Blocks.GRASS_BLOCK,
            Blocks.COBBLESTONE, Blocks.OAK_PLANKS, Blocks.SAND, Blocks.GRAVEL,
            Blocks.GOLD_ORE, Blocks.IRON_ORE, Blocks.COAL_ORE, Blocks.OAK_LOG,
            Blocks.OAK_LEAVES, Blocks.SPONGE, Blocks.GLASS, Blocks.LAPIS_ORE,
            Blocks.OBSIDIAN, Blocks.NETHERRACK, Blocks.BEDROCK
        };
        PalettedContainer<BlockState> source = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        for (int i = 0; i < 16; i++) {
            source.getAndSetUnchecked(i, 0, 0, paletteBlocks[i].defaultBlockState());
        }

        PalettedContainer<BlockState> copy = ServerCubeWorld.deepCopyContainer(source);
        copy.getAndSet(0, 1, 0, paletteBlocks[16].defaultBlockState());
        copy.getAndSet(1, 1, 0, paletteBlocks[17].defaultBlockState());
        copy.getAndSet(2, 1, 0, paletteBlocks[18].defaultBlockState());

        assertEquals(paletteBlocks[16].defaultBlockState(), copy.get(0, 1, 0));
        assertEquals(paletteBlocks[17].defaultBlockState(), copy.get(1, 1, 0));
        assertEquals(paletteBlocks[18].defaultBlockState(), copy.get(2, 1, 0));
        assertEquals(Blocks.AIR.defaultBlockState(), source.get(0, 1, 0));
        assertEquals(Blocks.AIR.defaultBlockState(), source.get(1, 1, 0));
        for (int i = 0; i < 16; i++) {
            assertEquals(paletteBlocks[i].defaultBlockState(), source.get(i, 0, 0));
            assertEquals(paletteBlocks[i].defaultBlockState(), copy.get(i, 0, 0));
        }
    }

    @Test
    void singleValueStandInRecreateSurvives0BitTo4BitGrowth() {
        PalettedContainer<BlockState> standIn = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        PalettedContainer<BlockState> copy = standIn.recreate();
        copy.getAndSet(3, 4, 5, Blocks.OAK_LOG.defaultBlockState());

        assertEquals(Blocks.OAK_LOG.defaultBlockState(), copy.get(3, 4, 5));
        assertEquals(Blocks.STONE.defaultBlockState(), copy.get(0, 0, 0));
        assertEquals(Blocks.STONE.defaultBlockState(), standIn.get(3, 4, 5));
    }

    @Test
    void localPipeTokenHasAndPollsCubesInO1() {
        Object token = LocalPipe.attach(Level.OVERWORLD);
        try {
            assertFalse(LocalPipe.hasCubes(token));
            assertTrue(LocalPipe.sendCube(Level.OVERWORLD, 1, 2, 3, null, List.of()));
            assertTrue(LocalPipe.hasCubes(token));
            assertNotNull(LocalPipe.pollCube(token));
            assertFalse(LocalPipe.hasCubes(token));
        } finally {
            LocalPipe.detach(Level.OVERWORLD, token);
        }
    }

    @Test
    void localPipeDeduplicatesPendingFarRealAndReportsPresence() {
        Object token = LocalPipe.attach(Level.OVERWORLD);
        try {
            long key = 42L;
            assertFalse(LocalPipe.hasPendingFarReal(Level.OVERWORLD, key));
            LocalPipe.FarColumn first = new LocalPipe.FarColumn(key, 0, null, null, null, false, 0);
            LocalPipe.FarColumn dup = new LocalPipe.FarColumn(key, 1, null, null, null, false, 0);
            assertTrue(LocalPipe.sendFar(Level.OVERWORLD, first));
            assertTrue(LocalPipe.hasPendingFarReal(Level.OVERWORLD, key));
            // Duplicate send returns true (handled locally without Netty fallback) and does not enqueue a second copy.
            assertTrue(LocalPipe.sendFar(Level.OVERWORLD, dup));
            assertTrue(LocalPipe.hasPendingFarReal(Level.OVERWORLD, key));

            LocalPipe.FarColumn polled = LocalPipe.pollFarReal(Level.OVERWORLD);
            assertNotNull(polled);
            assertEquals(key, polled.key());
            assertFalse(LocalPipe.hasPendingFarReal(Level.OVERWORLD, key));
            assertEquals(null, LocalPipe.pollFarReal(Level.OVERWORLD), "duplicate farReal must not be queued twice");
        } finally {
            LocalPipe.detach(Level.OVERWORLD, token);
        }
    }

    @Test
    void localPipeCubeEpochAdvancesOnClearAndRejectsStaleSends() {
        Object firstToken = LocalPipe.attach(Level.OVERWORLD);
        try {
            long firstEpoch = LocalPipe.cubeEpoch(Level.OVERWORLD);
            assertTrue(firstEpoch > 0L);
            assertEquals(LocalPipe.CubeSendResult.SENT,
                    LocalPipe.sendCube(Level.OVERWORLD, firstEpoch, 1, 2, 3, null, List.of()));
            assertTrue(LocalPipe.hasCubes(firstToken));

            // Simulate ClientCubeWorld.reset() during handleRespawn after the server already pushed cubes.
            LocalPipe.clearCubes(Level.OVERWORLD);
            long secondEpoch = LocalPipe.cubeEpoch(Level.OVERWORLD);
            assertTrue(secondEpoch > firstEpoch, "clearCubes must advance cubeEpoch so ServerCubeWorld resends");
            assertFalse(LocalPipe.hasCubes(firstToken));

            assertEquals(LocalPipe.CubeSendResult.EPOCH_MISMATCH,
                    LocalPipe.sendCube(Level.OVERWORLD, firstEpoch, 4, 5, 6, null, List.of()));
            assertFalse(LocalPipe.hasCubes(firstToken), "stale epoch send must not enqueue");

            assertEquals(LocalPipe.CubeSendResult.SENT,
                    LocalPipe.sendCube(Level.OVERWORLD, secondEpoch, 7, 8, 9, null, List.of()));
            assertTrue(LocalPipe.hasCubes(firstToken));
            assertNotNull(LocalPipe.pollCube(firstToken));

            Object secondToken = LocalPipe.attach(Level.OVERWORLD);
            try {
                long thirdEpoch = LocalPipe.cubeEpoch(Level.OVERWORLD);
                assertTrue(thirdEpoch > secondEpoch, "re-attaching a fresh channel must yield a new cubeEpoch");
                assertEquals(LocalPipe.CubeSendResult.EPOCH_MISMATCH,
                        LocalPipe.sendCube(Level.OVERWORLD, secondEpoch, 10, 11, 12, null, List.of()));
            } finally {
                LocalPipe.detach(Level.OVERWORLD, secondToken);
            }
        } finally {
            LocalPipe.detach(Level.OVERWORLD, firstToken);
        }
    }
}
