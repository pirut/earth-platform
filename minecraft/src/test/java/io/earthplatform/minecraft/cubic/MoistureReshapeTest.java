package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FarmBlock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Rain on a field must not remake far columns. */
class MoistureReshapeTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void onlyMoistureIsNoReshape() {
        var dry = Blocks.FARMLAND.defaultBlockState();
        assertFalse(CubeWorld.reshapes(dry, dry.setValue(FarmBlock.MOISTURE, 7)));
        assertTrue(CubeWorld.reshapes(dry, Blocks.DIRT.defaultBlockState()));
        assertTrue(CubeWorld.reshapes(Blocks.GRASS_BLOCK.defaultBlockState(), dry));
    }
}
