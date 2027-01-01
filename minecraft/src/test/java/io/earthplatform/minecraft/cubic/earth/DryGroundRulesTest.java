package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Where {@link DryGround} lays sand, how much of it and of which colour, without any terrain. */
class DryGroundRulesTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private final MountainGround.Noise noise = new SimplexNoise(new LegacyRandomSource(5))::getValue;

    @Test void sandGathersInHollowsAndOnNoSlope() {
        assertEquals(0, DryGround.gathered(3, 0));
        assertTrue(DryGround.gathered(8, 0) < DryGround.gathered(14, 0) && DryGround.gathered(14, 0) < DryGround.gathered(40, 0));
        // Never all of a hollow, and none where a slope begins to show its rock.
        assertTrue(DryGround.gathered(400, 0) < 0.7);
        for (double slope = DryGround.ROCKY; slope < 2; slope += 0.05) assertEquals(0, DryGround.gathered(40, slope));
    }

    @Test void limestonePlainsAreBrightButNotAllSand() {
        assertEquals(1, DryGround.sandy(false, 170, 0));
        assertTrue(DryGround.sandy(true, 170, 0) < 0.4);
        assertEquals(0, DryGround.sandy(false, 95, 0));
        // The Namib is darker than pale sand, and sand for all that.
        assertEquals(1, DryGround.sandy(false, 95, 0.55));
    }

    /** Half sand is a mix everywhere: no window of it is all sand or none, near or far, as the patches with an outline were. */
    @Test void sandHasNoOutline() {
        for (int voxel : new int[] {1, 2, 8}) for (int w = 0; w < 400; w++) {
            int x0 = w % 20 * 173 * voxel, z0 = w / 20 * 211 * voxel, sand = 0;
            for (int k = 0; k < 1024; k++) if (DryGround.sand(noise, x0 + k % 32 * voxel, z0 + k / 32 * voxel, 0.5, voxel)) sand++;
            assertTrue(sand > 30 && sand < 994, "voxel " + voxel + " window " + w + ": " + sand + " of 1024");
        }
    }

    private double share(Block block, boolean redRock, double red) {
        int of = 0;
        for (int k = 0; k < 10_000; k++) if (DryGround.sandOf(noise, redRock, k % 100 * 7, k / 100 * 7, red, 1).is(block)) of++;
        return of / 10_000.0;
    }

    @Test void sandIsAsRedAsItsLand() {
        assertEquals(1, share(Blocks.SAND, false, 0.1));
        // Between red rocks it is never only pale.
        double rum = share(Blocks.RED_SAND, true, 0.1);
        assertTrue(rum > 0.08 && rum < 0.45, "red " + rum);
        assertTrue(share(Blocks.WHITE_TERRACOTTA, true, 0.1) > 0.1);
        assertEquals(1, share(Blocks.RED_SAND, true, 0.58));
        double earth = 1 - share(Blocks.RED_SAND, false, 0.9);
        assertTrue(earth > 0.25 && earth < 0.75, "earth " + earth);
    }
}
