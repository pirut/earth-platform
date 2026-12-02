package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.gen.Strata;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** #338: a salt pan on the floor of a deep dry basin keeps its crust where the strata lie under it. */
class SaltPanStrataTest {
    @BeforeAll static void registries() { net.minecraft.SharedConstants.tryDetectVersion(); net.minecraft.server.Bootstrap.bootStrap(); }

    @Test void saltPanCrustStaysOverTheStrata() {
        var biomes = SurfacePacketFixtures.biomes();
        var desert = biomes.getHolderOrThrow(Biomes.DESERT);
        // Death Valley-like: ranges at 3,000 m round a dry basin whose floor lies under the sea.
        Strata strata = new Strata(1, new Strata.Globe() {
            @Override public double metres(double x, double z) { return Math.abs(z) > 8000 ? 3000 : -80; }
            @Override public double metresPerBlock(double z) { return 1; }
            @Override public boolean arid(double x, double z) { return true; }
        }, biomes.getHolderOrThrow(Biomes.BADLANDS));
        Strata.Layers rock = strata.layers(0, 0, 62.5);
        assertNotNull(rock, "the basin lies in layered country");
        int floor = 62 - 80;
        BlockState salt = Blocks.CALCITE.defaultBlockState();
        for (BlockState top : new BlockState[] {salt, Blocks.DIORITE.defaultBlockState()}) {
            Surface pan = new Surface(desert, top, salt, 0, 0, 0, 0, 0, false);
            Surface kept = EarthGenerator.dressed(rock, pan, salt, floor, 0.05, 1);
            assertTrue(kept.top().is(top.getBlock()), "salt crust kept: " + kept.top());
        }
        // Bare gravel on the same floor is still dressed in the strata, as before.
        Surface gravel = new Surface(desert, Blocks.GRAVEL.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(), 0, 0, 0, 0, 0, false);
        assertFalse(EarthGenerator.dressed(rock, gravel, salt, floor, 0.05, 1).top().is(Blocks.GRAVEL));
    }
}
