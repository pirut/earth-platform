package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import org.junit.jupiter.api.Test;

class FarFlightDetailTest {
    @Test void lowFlightKeepsTheFinestFarVoxelsAtEverySharpness() {
        try {
            for (double scale : new double[] {0.7, 1, 2, 4}) {
                Far.sharpness(scale);
                assertEquals(Far.MIN_LEVEL, FarRenderer.finest(100, 0, Far.MIN_LEVEL));
                assertEquals(Far.MIN_LEVEL, FarRenderer.finest(100, 0, 6), "descent restores detail immediately");
                assertEquals(Far.MIN_LEVEL, FarRenderer.finest(-30, 0, Far.MIN_LEVEL));
            }
        } finally { Far.sharpness(1); }
    }

    @Test void altitudeTransitionsHaveHysteresisAndRemainBounded() {
        try {
            Far.sharpness(1);
            double threshold = (double) Far.hole() * Far.width(Far.MIN_LEVEL);
            assertEquals(1, FarRenderer.finest(threshold - 1, 0, 1));
            assertEquals(2, FarRenderer.finest(threshold + 1, 0, 1));
            assertEquals(2, FarRenderer.finest(threshold * 0.9, 0, 2));
            assertEquals(1, FarRenderer.finest(threshold * 0.79, 0, 2));
            assertEquals(Far.MAX_LEVEL, FarRenderer.finest(1e9, 0, 1));
        } finally { Far.sharpness(1); }
    }

    @Test void blockLevelInnerRingEngagesCloseToGroundWithAltitudeAndSpeedHysteresis() {
        try {
            for (double scale : new double[] {0.7, 1.0, 2.0, 4.0}) {
                Far.sharpness(scale);
                assertEquals(Far.FINEST_LEVEL, FarRenderer.finest(50, 0, Far.FINEST_LEVEL, true));
                assertEquals(Far.FINEST_LEVEL, FarRenderer.finest(50, 0, 6, true), "descent restores level 0");
                assertEquals(Far.MIN_LEVEL, FarRenderer.finest(50, 0, Far.FINEST_LEVEL, false), "blockLevel=false stays at MIN_LEVEL");
            }
            Far.sharpness(1.0);
            double blockHeight = Math.max(240.0, (double) Far.hole(Far.MIN_LEVEL) * Far.width(Far.FINEST_LEVEL));
            assertEquals(Far.FINEST_LEVEL, FarRenderer.finest(blockHeight - 1.0, 0, Far.FINEST_LEVEL, true));
            assertEquals(Far.MIN_LEVEL, FarRenderer.finest(blockHeight + 1.0, 0, Far.FINEST_LEVEL, true));
            // Hysteresis coming back down: stays at 1 above 0.8 * blockHeight, drops to 0 below it.
            assertEquals(Far.MIN_LEVEL, FarRenderer.finest(blockHeight * 0.9, 0, Far.MIN_LEVEL, true));
            assertEquals(Far.FINEST_LEVEL, FarRenderer.finest(blockHeight * 0.79, 0, Far.MIN_LEVEL, true));
            // Speed transitions and hysteresis at low altitude.
            assertEquals(Far.FINEST_LEVEL, FarRenderer.finest(20, 99.0, Far.FINEST_LEVEL, true));
            assertEquals(Far.MIN_LEVEL, FarRenderer.finest(20, 100.0, Far.FINEST_LEVEL, true));
            assertEquals(Far.MIN_LEVEL, FarRenderer.finest(20, 60.0, Far.MIN_LEVEL, true));
            assertEquals(Far.FINEST_LEVEL, FarRenderer.finest(20, 49.0, Far.MIN_LEVEL, true));
            assertEquals(3, FarRenderer.finest(20, 250.0, Far.FINEST_LEVEL, true));
            assertEquals(6, FarRenderer.finest(20, 900.0, Far.FINEST_LEVEL, true));
        } finally { Far.sharpness(1); }
    }

    @Test void visibleLevel0RingStreamsAheadOfLevel0HiddenUnderNearChunks() {
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.nearBlocks = 192.0;
            // Column at z=16 (blocks 16..32, directly under near chunks) vs z=13 (blocks 208..224, visible ring right outside near chunks).
            long hidden = Far.key(Far.FINEST_LEVEL, 0, 1);
            long visible = Far.key(Far.FINEST_LEVEL, 0, 13);
            long hiddenRank = FarRenderer.priority(hidden, 0, 0, 0, 1, Far.FINEST_LEVEL, Far.hole(), Far.outer(), (l, x, z, bx, bz) -> false);
            long visibleRank = FarRenderer.priority(visible, 0, 0, 0, 1, Far.FINEST_LEVEL, Far.hole(), Far.outer(), (l, x, z, bx, bz) -> false);
            assertTrue(visibleRank < hiddenRank, "visible L0 ring outside near chunks must stream before hidden L0 underneath near chunks");
        } finally { FarZoom.nearBlocks = prevNear; }
    }

    @Test void waterBuffersUse32MiBPagesAndRegionBucketsPreserveBackToFrontOrder() {
        assertEquals(1 << 18, FarWaterBuffers.FIRST_QUADS);
        assertEquals(3, FarRenderer.ZOOM_PLAN_TICKS);
        assertFalse(FarRenderer.ZOOM_PATCH, "ZoomPatch defaults opt-in");

        FarRenderer.WaterRegionBuckets buckets = new FarRenderer.WaterRegionBuckets();
        // Feed columns back-to-front across 3 regions interleaved by distance: R2(500), R0(400), R2(300), R1(250), R0(200), R1(100)
        long r0 = FarRenderer.waterRegionKey(0, 64, 0);
        long r1 = FarRenderer.waterRegionKey(16384, 64, 0);
        long r2 = FarRenderer.waterRegionKey(-16384, 64, 32768);
        buckets.add(r2, 500);
        buckets.add(r0, 400);
        buckets.add(r2, 300);
        buckets.add(r1, 250);
        buckets.add(r0, 200);
        buckets.add(r1, 100);
        assertEquals(3, buckets.regionCount());
        int[] emitted = new int[6];
        int n = 0;
        for (int b = 0; b < buckets.regionCount(); b++) {
            for (int s = buckets.head(b); s >= 0; s = buckets.next(s)) emitted[n++] = buckets.item(s);
        }
        assertArrayEquals(new int[] {500, 300, 400, 200, 250, 100}, emitted);

        // Reuse across frames and cross the 16-region map fallback threshold cleanly.
        buckets.reset();
        for (int r = 0; r < 24; r++) {
            long rk = FarRenderer.waterRegionKey(r * FarWaterBuffers.REGION, 64, 0);
            buckets.add(rk, 1000 + r);
        }
        for (int r = 0; r < 24; r++) {
            long rk = FarRenderer.waterRegionKey(r * FarWaterBuffers.REGION, 64, 0);
            buckets.add(rk, 2000 + r);
        }
        assertEquals(24, buckets.regionCount());
        assertEquals(48, buckets.itemCount());
        for (int b = 0; b < 24; b++) {
            int s0 = buckets.head(b);
            int s1 = buckets.next(s0);
            assertEquals(1000 + b, buckets.item(s0));
            assertEquals(2000 + b, buckets.item(s1));
            assertEquals(-1, buckets.next(s1));
        }

        // Yaw wrap & responsive zoom pose drift checks.
        assertEquals(2.0F, FarRenderer.wrapDegrees(-179.0F - 179.0F), 1e-4F);
        assertEquals(-2.0F, FarRenderer.wrapDegrees(179.0F - (-179.0F)), 1e-4F);
        double tanH = 0.12, tanV = 0.07; // ~10x zoom
        assertFalse(FarRenderer.zoomPoseDrifted(0, 100, 0, 0, 0, 5, 100, 0, 0, 0, tanH, tanV));
        assertTrue(FarRenderer.zoomPoseDrifted(9, 100, 0, 0, 0, 0, 100, 0, 0, 0, tanH, tanV), "moved > 8 blocks");
        assertTrue(FarRenderer.zoomPoseDrifted(0, 100, 0, 1.0F, 0, 0, 100, 0, 0, 0, tanH, tanV), "turned > 12% of half-FOV");
        assertTrue(FarRenderer.zoomPoseDrifted(0, 100, 0, -179.5F, 0, 0, 100, 0, 179.5F, 0, tanH, tanV), "wrapped yaw turn");
    }
}
