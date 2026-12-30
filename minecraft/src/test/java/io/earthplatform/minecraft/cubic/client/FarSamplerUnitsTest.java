package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.util.BitSet;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;

/** Where far terrain's texture array goes (mc-mods#218); {@link FarSamplerUnitsGlTest} checks it on a driver. */
class FarSamplerUnitsTest {
    private static BitSet taken(int... units) {
        BitSet set = new BitSet();
        for (int unit : units) set.set(unit);
        return set;
    }

    /** With nothing else on unit 0, as under Photon or no pack, the array stays where it was. */
    @Test void theArrayKeepsItsUnitWhenNothingElseReadsIt() {
        assertEquals(0, FarSamplerUnits.free(taken(1, 2, 3, 4, 5, 8, 9), 0, 16, 80));
    }

    /** A pack's {@code tex} on unit 0 moves it to the top, clear of the pack's units from 8 up. */
    @Test void aPacksSamplerOnUnitZeroMovesTheArrayToTheHighestFreeUnit() {
        assertEquals(15, FarSamplerUnits.free(taken(0, 2, 3, 4, 5, 8, 9), 0, 16, 80));
        assertEquals(31, FarSamplerUnits.free(taken(0), 0, 32, 192));
        // macOS's 16 units, the pack filling every one from 8 up: one of far terrain's own that this program leaves.
        assertEquals(7, FarSamplerUnits.free(taken(0, 1, 2, 3, 4, 5, 6, 8, 9, 10, 11, 12, 13, 14, 15), 0, 16, 80));
    }

    /** Far terrain's own 1 to 7, a pack's eight from 8 and its tex on 0: all 16 fragment units. */
    @Test void withEveryFragmentUnitReadTheArrayGoesAboveThem() {
        BitSet full = taken();
        full.set(0, 16);
        assertEquals(16, FarSamplerUnits.free(full, 0, 16, 80));
        full.set(16);
        assertEquals(17, FarSamplerUnits.free(full, 0, 16, 80));
    }

    @Test void withEveryUnitReadThereIsNoneForTheArray() {
        BitSet full = taken();
        full.set(0, 80);
        assertEquals(FarSamplerUnits.NONE, FarSamplerUnits.free(full, 0, 16, 80));
    }

    @Test void aNegativeSamplerValueIsNoUnit() {
        BitSet set = taken();
        FarSamplerUnits.take(set, -1);
        FarSamplerUnits.take(set, 3);
        assertEquals(taken(3), set);
    }

    @Test void onlySamplersCountAsReadingAUnit() {
        for (int type : new int[] {GL20C.GL_SAMPLER_2D, GL20C.GL_SAMPLER_3D, GL20C.GL_SAMPLER_2D_SHADOW, GL30C.GL_SAMPLER_2D_ARRAY,
                GL30C.GL_INT_SAMPLER_2D, GL30C.GL_UNSIGNED_INT_SAMPLER_2D_ARRAY, GL31C.GL_SAMPLER_BUFFER}) assertTrue(FarSamplerUnits.sampler(type), "type " + type);
        for (int type : new int[] {GL20C.GL_FLOAT_VEC4, GL20C.GL_FLOAT_MAT4, GL20C.GL_INT_VEC2, GL20C.GL_BOOL}) assertFalse(FarSamplerUnits.sampler(type), "type " + type);
    }
}
