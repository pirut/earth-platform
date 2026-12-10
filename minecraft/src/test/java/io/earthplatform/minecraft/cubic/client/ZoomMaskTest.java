package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ZoomMaskTest {
    @Test void theMaskIsOnOnlyWhenThePatchDrawsInFarTerrainsOwnDepth() {
        assertTrue(ZoomMask.gate(true, true, false, true));
        assertFalse(ZoomMask.gate(true, false, false, true), "far terrain not in its own depth (stand-ins, under water, begin failed)");
        assertFalse(ZoomMask.gate(true, true, true, true), "non-pack gate returns false under shader pack");
        assertFalse(ZoomMask.gate(true, true, false, false), "the patch's shader did not build");
        assertFalse(ZoomMask.gate(false, true, false, true), "zoom cubes off");
    }

    @Test void farTerrainIsLeftOutOnlyInsideATilesRange() {
        // Tile at cube column (10, 20), cubes 4 to 6 (Y 64 to 112), camera at (100, 80, 300).
        ZoomMask mask = ZoomMask.of(List.of(new ZoomMask.Box(10, 20, 4, 6, 0)), 100, 80, 300);
        float x = 160 - 100 + 8, z = 320 - 300 + 8;
        assertTrue(mask.hides(x, 90 - 80, z));
        assertFalse(mask.hides(x, 60 - 80, z), "below the range far terrain stays");
        assertFalse(mask.hides(x, 113 - 80, z), "above it too");
        assertFalse(mask.hides(x + 16, 90 - 80, z), "beside the tile");
        assertTrue(mask.hidesInMaskGrid(10, 20, 4));
        assertTrue(mask.hidesInMaskGrid(10, 20, 6));
        assertFalse(mask.hidesInMaskGrid(10, 20, 3));
        assertFalse(mask.hidesInMaskGrid(10, 20, 7));
        assertFalse(mask.hidesInMaskGrid(11, 20, 5));
    }

    @Test void aFarWallOutsideATileFacingIntoItStays() {
        // The shader tests the voxel behind a face, half a block back from its normal: a wall on the tile's west edge
        // belonging to the column west of it (facing east, into the tile) has its voxel outside.
        ZoomMask mask = ZoomMask.of(List.of(new ZoomMask.Box(0, 0, 4, 6, 0)), 0, 0, 0);
        assertFalse(mask.hides(0 - 0.5F, 70, 8), "east-facing face at the tile's west edge");
        assertTrue(mask.hides(0 + 0.5F, 70, 8), "west-facing face of a voxel inside");
    }

    @Test void theCurveLowersATilesRangeAsFarTerrainIsDrawn() {
        // 20 km off on the Earth's curve a tile is drawn about 25 blocks below its flat place, as far terrain there is.
        float curvature = EarthView.full(1);
        double drop = EarthView.drop(20_008, 8, curvature);
        assertTrue(drop > 20, "drop " + drop);
        ZoomMask mask = ZoomMask.of(List.of(new ZoomMask.Box(20_000 >> 4, 0, 4, 6, drop)), 0, 0, 0);
        assertTrue(mask.hides(20_008, (float) (105 - drop), 8));
        assertFalse(mask.hides(20_008, 105, 8), "the flat place is not where it is drawn");
    }

    @Test void farFromTheOriginTilesAndCubesArePlacedToAFractionOfABlock() {
        double camX = 20_000_000.37, camY = 71.62, camZ = -19_999_000.81;
        int cx = (int) Math.floor((camX + 2000) / 16), cz = (int) Math.floor((camZ - 1500) / 16);
        float[] at = ZoomMask.origin(cx, 4, cz, camX, camY, camZ, 0);
        assertEquals(cx * 16.0 - camX, at[0], 1e-3);
        assertEquals(64 - camY, at[1], 1e-4);
        assertEquals(cz * 16.0 - camZ, at[2], 1e-3);
        // A float of the world position first would be off by up to a block there.
        assertTrue(Math.abs(((float) camX) - camX) > 0.1);
        ZoomMask mask = ZoomMask.of(List.of(new ZoomMask.Box(cx, cz, 4, 6, 0)), camX, camY, camZ);
        assertEquals(cx * 16.0 - camX, mask.tiles()[0], 1e-3);
    }

    @Test void theMaskHoldsAtMostItsShadersTilesNearestFirstAndGridCoversHundredsOfTiles() {
        List<ZoomMask.Box> boxes = new ArrayList<>();
        // 16x16 = 256 tiles (> legacy ZoomMask.MAX == 64), all within the 64x64 RG16I mask grid.
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                boxes.add(new ZoomMask.Box(dx, dz, -2, 0, 0));
            }
        }
        ZoomMask mask = ZoomMask.of(boxes, 0, 0, 0);
        assertEquals(ZoomMask.MAX, mask.count());
        assertEquals(0, mask.tiles()[0]);
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                assertTrue(mask.hidesInMaskGrid(dx, dz, -2));
                assertTrue(mask.hidesInMaskGrid(dx, dz, 0));
                assertFalse(mask.hidesInMaskGrid(dx, dz, 1));
                short[] raw = mask.rawTexel(dx, dz);
                assertFalse(raw[0] == 0 && raw[1] == 0, "masked tile at cy=0 never collides with (0,0) sentinel");
            }
        }
        assertNull(ZoomMask.of(List.of(), 0, 0, 0));
    }

    @Test void thePatchChainsIntoTheOldPreciseDepthHookAndNeverReplacesIt() {
        boolean[] ours = {false}, theirs = {true};
        var hook = ZoomMask.chain(() -> theirs[0], () -> ours[0]);
        assertTrue(hook.getAsBoolean(), "what another mod set still reads");
        theirs[0] = false;
        assertFalse(hook.getAsBoolean());
        ours[0] = true;
        assertTrue(hook.getAsBoolean());
    }
}
