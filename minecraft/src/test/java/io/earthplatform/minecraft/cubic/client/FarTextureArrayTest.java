package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Regression tests for {@link FarTextureArray} mip-chain alpha and colour stability on distant trees. */
class FarTextureArrayTest {
    private static int abgr(int r, int g, int b, int a) {
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private static double meanMipAlpha(byte[] mips, int mip) {
        int offset = 0;
        for (int m = 0; m < mip; m++) {
            int d = FarTextureArray.SIZE >> m;
            offset += d * d * 4;
        }
        int dim = FarTextureArray.SIZE >> mip;
        int count = dim * dim;
        double sum = 0.0;
        for (int i = 0; i < count; i++) {
            sum += (mips[offset + i * 4 + 3] & 0xFF) / 255.0;
        }
        return sum / count;
    }

    private static double meanMipGreen(byte[] mips, int mip) {
        int offset = 0;
        for (int m = 0; m < mip; m++) {
            int d = FarTextureArray.SIZE >> m;
            offset += d * d * 4;
        }
        int dim = FarTextureArray.SIZE >> mip;
        int count = dim * dim;
        double sum = 0.0;
        for (int i = 0; i < count; i++) {
            sum += (mips[offset + i * 4 + 1] & 0xFF) / 255.0;
        }
        return sum / count;
    }

    @Test void cutoutLeafMipsPreserveMeanAlphaAndAvoidMidDistanceDarkening() {
        Random rng = new Random(42L);
        int[] oakLeaves = new int[16 * 16];
        for (int i = 0; i < oakLeaves.length; i++) {
            boolean opaque = rng.nextDouble() < 0.74;
            int g = 140 + rng.nextInt(55);
            oakLeaves[i] = opaque ? abgr(g - 30, g, g - 45, 255) : abgr(0, 0, 0, 0);
        }
        byte[] mips = FarTextureArray.buildMipChain(16, 16, oakLeaves);
        assertNotNull(mips);
        double mip0Alpha = meanMipAlpha(mips, 0);
        assertTrue(mip0Alpha > 0.65 && mip0Alpha < 0.85, "expected realistic leaf coverage: " + mip0Alpha);
        double mip0Luma = 0.58 + 0.42 * mip0Alpha;
        for (int mip = 1; mip < FarTextureArray.MIP_LEVELS; mip++) {
            double alpha = meanMipAlpha(mips, mip);
            assertEquals(mip0Alpha, alpha, 0.008,
                    "mip " + mip + " mean alpha must match mip 0 so leaves do not darken at mid-distance");
            double luma = 0.58 + 0.42 * alpha;
            assertEquals(mip0Luma, luma, 0.005,
                    "mip " + mip + " blended canopy brightness must stay invariant across mip levels");
        }
    }

    @Test void grassSideOverlayMipsPreserveMeanAlphaAcrossAllLevels() {
        Random rng = new Random(7L);
        int[] overlay = new int[16 * 16];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean opaque = y < 4 || (y < 7 && rng.nextDouble() < 0.35);
                overlay[y * 16 + x] = opaque ? abgr(110, 190, 90, 255) : abgr(0, 0, 0, 0);
            }
        }
        byte[] mips = FarTextureArray.buildMipChain(16, 16, overlay);
        assertNotNull(mips);
        double mip0Alpha = meanMipAlpha(mips, 0);
        for (int mip = 1; mip < FarTextureArray.MIP_LEVELS; mip++) {
            assertEquals(mip0Alpha, meanMipAlpha(mips, mip), 0.008,
                    "mip " + mip + " mean alpha must match mip 0 for grass-side overlays");
        }
    }

    @Test void transparentLeafTexelsBleedOpaqueColourWithoutBlackFringing() {
        int[] leaves = new int[16 * 16];
        for (int i = 0; i < leaves.length; i++) {
            leaves[i] = (i & 3) == 0 ? abgr(0, 0, 0, 0) : abgr(90, 160, 70, 255);
        }
        byte[] mips = FarTextureArray.buildMipChain(16, 16, leaves);
        assertNotNull(mips);
        // Transparent texel at index 0 must be filled with opaque bleed green (~160/255), never black.
        int green0 = mips[1] & 0xFF;
        assertEquals(160, green0, 2, "transparent cutout pixel must bleed opaque leaf RGB");
        assertEquals(0, mips[3] & 0xFF, "transparent cutout pixel must retain alpha 0 at mip 0");
        for (int mip = 0; mip < FarTextureArray.MIP_LEVELS; mip++) {
            assertEquals(160.0 / 255.0, meanMipGreen(mips, mip), 0.02,
                    "mip " + mip + " green channel must not darken from black transparent texels");
        }
    }

    @Test void non16x16SpriteResamplesCleanlyToFullMipChain() {
        int[] hiRes = new int[32 * 32];
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                boolean opaque = ((x + y) & 3) != 0;
                hiRes[y * 32 + x] = opaque ? abgr(80, 170, 60, 255) : abgr(0, 0, 0, 0);
            }
        }
        byte[] mips = FarTextureArray.buildMipChain(32, 32, hiRes);
        assertNotNull(mips);
        for (int mip = 0; mip < FarTextureArray.MIP_LEVELS; mip++) {
            assertEquals(0.75, meanMipAlpha(mips, mip), 0.01, "32x32 resampled mip " + mip + " keeps 75% alpha");
        }
    }
}
