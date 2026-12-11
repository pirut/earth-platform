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
}
