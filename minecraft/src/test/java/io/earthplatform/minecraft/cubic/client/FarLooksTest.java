package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Regression tests for {@link FarLooks} 14-bit look-id overflow protection and tint quantization. */
class FarLooksTest {
    @Test void quantizeTintPreservesBlackWhiteAndQuantizesToFiveBitsPerChannel() {
        assertEquals(0xFFFFFF, FarLooks.quantizeTint(0xFFFFFF));
        assertEquals(0x000000, FarLooks.quantizeTint(0x000000));
        // Nearby 8-bit tints in the same 5-bit bucket map to the exact same quantized value.
        int a = FarLooks.quantizeTint(0x7898B8);
        int b = FarLooks.quantizeTint(0x7F9FBF);
        assertEquals(a, b);
        assertNotEquals(a, FarLooks.quantizeTint(0x80A0C0));
    }

    @Test void lookCapacityMatchesFourteenBitMask() {
        assertEquals(16_384, FarLooks.MAX_IDS);
        assertEquals(FarMesher.VOXEL_LOOK_MASK + 1, FarLooks.MAX_IDS);
        assertTrue(FarLooks.QUANTIZE_THRESHOLD > 0 && FarLooks.QUANTIZE_THRESHOLD < FarLooks.MAX_IDS);
    }
}
