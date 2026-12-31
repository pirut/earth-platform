package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** A sprite's mean colour and opacity (see {@link FarFaces#mean} and {@link FarFaces#waterMean}), from pixels read as ABGR. */
class FarWaterSpriteMeanTest {
    private static int mean(int... abgr) {
        return FarFaces.mean((x, y) -> abgr[x], abgr.length, 1);
    }

    private static int water(int... abgr) {
        return FarFaces.waterMean((x, y) -> abgr[x], abgr.length, 1);
    }

    @Test void softEdgedCutoutsKeepTheColourOfTheirOpaquePixels() {
        // One opaque red pixel among five blue ones at opacity 51: red, though water would weigh it to purple.
        int red = 0xFF0000FF, blue = 0x33FF0000;
        assertEquals(0x55FF0000, mean(red, blue, blue, blue, blue, blue));
        assertEquals(0x557F007F, water(red, blue, blue, blue, blue, blue));
    }

    @Test void clearWaterKeepsItsColour() {
        assertEquals(0x50B1B1B1, water(0x50B1B1B1, 0x50B1B1B1));
        // Clearer pixels count for less.
        assertEquals(0x28_64_00_00, water(0x14000028, 0x3C000078) & 0xFF_FF_00_00);
    }

    @Test void opaqueAndCutoutSpritesKeepTheMeanOverTheirOpaquePixels() {
        assertEquals(0xFF301810, mean(0xFF081020, 0xFF182040));
        // Half empty: the colour of the opaque pixels, the opacity of all.
        assertEquals(0x7F201008, mean(0xFF081020, 0x00FFFFFF));
        // A soft edge does not move a cutout's colour.
        assertEquals(0xAA201008, mean(0xFF081020, 0xFF081020, 0x01FFFFFF));
        assertEquals(0x00FFFFFF, mean(0, 0));
        assertEquals(0x00FFFFFF, water(0, 0));
        assertEquals(0xFF301810, water(0xFF081020, 0xFF182040));
    }
}
