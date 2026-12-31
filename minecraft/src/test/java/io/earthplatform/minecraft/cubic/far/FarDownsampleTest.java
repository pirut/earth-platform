package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;

/** Regression tests for {@link FarServer#downsample} on shallow water vs dry land and builds. */
class FarDownsampleTest {
    @Test void shallowWaterDownsamplesToWaterNotDryLandWhileBuildsAboveWaterStaySolid() {
        var sand = Blocks.SAND.defaultBlockState();
        var water = Blocks.WATER.defaultBlockState();
        var kelp = Blocks.SEAGRASS.defaultBlockState();
        var bricks = Blocks.STONE_BRICKS.defaultBlockState();
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();

        for (int size : new int[] {2, 4, 8, 16}) {
            for (int depth : new int[] {1, Math.min(2, size - 1), Math.min(5, size - 1)}) {
                LevelChunkSection cube = new LevelChunkSection(SurfacePacketFixtures.biomes());
                int waterTop = size - 1;
                int bedTop = waterTop - depth;
                for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) {
                    for (int y = 0; y <= bedTop; y++) cube.setBlockState(x, y, z, sand, false);
                    for (int y = bedTop + 1; y <= waterTop; y++) {
                        cube.setBlockState(x, y, z, y == bedTop + 1 && depth >= 2 && ((x + z) & 1) == 0 ? kelp : water, false);
                    }
                }
                var result = FarServer.downsample(cube, 0, 0, 0, size);
                assertEquals(Blocks.WATER, result.getBlock(),
                        "shallow water (depth=" + depth + ", size=" + size + ") must stay water, got " + result);
            }
        }

        LevelChunkSection solidBed = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) solidBed.setBlockState(x, y, z, sand, false);
        assertEquals(sand, FarServer.downsample(solidBed, 0, 0, 0, 16), "solid submerged seabed box with no water stays solid");

        LevelChunkSection bridge = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) {
            bridge.setBlockState(x, 0, z, sand, false);
            bridge.setBlockState(x, 1, z, water, false);
            bridge.setBlockState(x, 3, z, bricks, false);
        }
        assertEquals(bricks, FarServer.downsample(bridge, 0, 0, 0, 4), "bridge deck over water must stay solid");

        LevelChunkSection shore = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) {
            if (x < 2) {
                for (int y = 0; y < 3; y++) shore.setBlockState(x, y, z, sand, false);
                shore.setBlockState(x, 3, z, grass, false);
            } else {
                shore.setBlockState(x, 0, z, sand, false);
                shore.setBlockState(x, 1, z, sand, false);
                shore.setBlockState(x, 2, z, water, false);
            }
        }
        assertEquals(grass, FarServer.downsample(shore, 0, 0, 0, 4), "shoreline box picks dry island top, not submerged sand");
    }

    /** A meadow in a saved cube stood as a grid of cubes, one for each flower, seen from above. */
    @Test void smallPlantsStandAsNoBlockFromAfar() {
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        for (var plant : new net.minecraft.world.level.block.Block[] {Blocks.AZURE_BLUET, Blocks.OXEYE_DAISY, Blocks.POPPY, Blocks.ALLIUM,
                Blocks.SHORT_GRASS, Blocks.TALL_GRASS, Blocks.FERN, Blocks.DEAD_BUSH, Blocks.OAK_SAPLING, Blocks.WHEAT, Blocks.BROWN_MUSHROOM, Blocks.SUGAR_CANE,
                Blocks.VINE, Blocks.GLOW_LICHEN, Blocks.MOSS_CARPET, Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT, Blocks.HANGING_ROOTS, Blocks.BAMBOO_SAPLING}) {
            assertEquals(Blocks.AIR.defaultBlockState(), FarServer.blockVoxel(plant.defaultBlockState()), plant.toString());
            for (int size : new int[] {2, 4, 8}) {
                // Ground up to the middle of the box, and the plant on every column of it: the ground still shows.
                LevelChunkSection cube = new LevelChunkSection(io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures.biomes());
                for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) {
                    for (int y = 0; y < size / 2; y++) cube.setBlockState(x, y, z, grass, false);
                    cube.setBlockState(x, size / 2, z, plant.defaultBlockState(), false);
                }
                assertEquals(grass, FarServer.downsample(cube, 0, 0, 0, size), plant + " at " + size);
                // A box of nothing but plants is empty.
                LevelChunkSection above = new LevelChunkSection(io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures.biomes());
                for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) above.setBlockState(x, 0, z, plant.defaultBlockState(), false);
                assertEquals(Blocks.AIR.defaultBlockState(), FarServer.downsample(above, 0, 0, 0, size), plant + " alone at " + size);
            }
        }
        // What has a body stays.
        for (var block : new net.minecraft.world.level.block.Block[] {Blocks.AZALEA, Blocks.OAK_LEAVES, Blocks.OAK_FENCE, Blocks.SNOW}) {
            assertEquals(block.defaultBlockState(), FarServer.blockVoxel(block.defaultBlockState()), block.toString());
        }
    }
}
