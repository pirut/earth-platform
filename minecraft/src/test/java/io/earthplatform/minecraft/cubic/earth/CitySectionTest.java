package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A cube of the city is made at once and has to be the same as one filled block by block. */
class CitySectionTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    private static LevelChunkSection terrain() {
        LevelChunkSection section = new LevelChunkSection(EarthShorelineTest.biomes);
        for (int i = 0; i < 4096; i++) if ((i >> 8) < 5)
            section.setBlockState(i & 15, i >> 8, i >> 4 & 15, (i >> 8 < 4 ? Blocks.STONE : i % 3 == 0 ? Blocks.WATER : Blocks.GRASS_BLOCK).defaultBlockState(), false);
        section.recalcBlockCounts();
        return section;
    }

    @Test void theSameAsBlockByBlockWithAnyNumberOfKinds() {
        // One kind, a short list, longer ones, the longest a section has, and more than that.
        for (int kinds : new int[]{1, 2, 14, 15, 30, 200, 253, 256, 900}) for (int every : new int[]{1, 7}) {
            LevelChunkSection section = terrain(), slow = terrain();
            BlockState[] city = new BlockState[4096];
            for (int i = 0; i < 4096; i += every) {
                city[i] = Block.stateById(i / every % kinds);
                slow.setBlockState(i & 15, i >> 8, i >> 4 & 15, city[i], false);
            }
            slow.recalcBlockCounts();
            LevelChunkSection made = CityEarthGenerator.filled(section, city);
            for (int i = 0; i < 4096; i++)
                assertSame(slow.getBlockState(i & 15, i >> 8, i >> 4 & 15), made.getBlockState(i & 15, i >> 8, i >> 4 & 15), kinds + " kinds, block " + i);
            assertEquals(slow.hasOnlyAir(), made.hasOnlyAir());
            assertEquals(slow.isRandomlyTickingBlocks(), made.isRandomlyTickingBlocks());
            assertEquals(slow.isRandomlyTickingFluids(), made.isRandomlyTickingFluids());
            assertSame(section.getBiomes(), made.getBiomes());
            // A player can go on building in it.
            made.setBlockState(3, 3, 3, Blocks.DIAMOND_BLOCK.defaultBlockState(), false);
            assertSame(Blocks.DIAMOND_BLOCK, made.getBlockState(3, 3, 3).getBlock());
        }
    }
}
