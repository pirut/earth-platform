package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.CubeWorld;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** #344: an HBM nuclear blast in the cubic level works within its own reach, not the 16-block carrier. */
class HbmCompatTest {
    @Test void blastRangeFollowsTheBlastNotTheCarrier() {
        // A blast high on a mountain reaches the ground around it, far outside Y 0..15.
        assertTrue(HbmCompat.blastBottom(2400, 120) <= 2400 - 120);
        assertTrue(HbmCompat.blastTop(2400, 120) > 2400 + 120);
        // HBM keeps one bit per block of the range for every chunk it touches: the range must stay near the blast.
        assertTrue(HbmCompat.blastTop(64, 250) - HbmCompat.blastBottom(64, 250) <= 2 * 250 + 64);
    }

    @Test void blastRangeStaysInsideTheWorld() {
        assertEquals(CubeWorld.MIN_Y, HbmCompat.blastBottom(CubeWorld.MIN_Y + 5, 300));
        assertEquals(CubeWorld.MAX_Y + 1, HbmCompat.blastTop(CubeWorld.MAX_Y - 5, 300));
        assertTrue(HbmCompat.blastBottom(Integer.MIN_VALUE, 10) >= CubeWorld.MIN_Y);
        assertTrue(HbmCompat.blastTop(Integer.MAX_VALUE, 10) <= CubeWorld.MAX_Y + 1);
        assertTrue(HbmCompat.blastBottom(0, -5) < HbmCompat.blastTop(0, -5));
    }
}
