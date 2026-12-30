package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FarBandFadeTest {
    /** A pack's screen-space effects darken a ring drawn as two stippled surfaces, so no pack gets one by default. */
    @Test void noShaderPackGetsTheRingUnlessAskedFor() {
        assertFalse(FarRenderer.bandFades(true, true), "a pack jittered for its TAA");
        assertFalse(FarRenderer.bandFades(true, false), "a pack without");
        assertFalse(FarRenderer.bandFades(false, false), "no pack");
    }

    @Test void askedForItComesBackForAJitteredPackUnlessFadesAreOff() {
        assertTrue(FarRenderer.bandFades(true, true, true, true));
        assertFalse(FarRenderer.bandFades(true, false, true, true), "far.fade=false wins");
        assertFalse(FarRenderer.bandFades(true, true, true, false), "a pack without TAA");
        assertFalse(FarRenderer.bandFades(true, true, false, false), "no pack");
    }
}
