package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.TerrariumTileSource.TILE_SIZE;

/**
 * Repairs runs of wildly wrong pixels in the composite's finest tiles against the bilinear surface
 * of the coarser reference tile that holds them. {@link TerrariumTileSource} reads the reference
 * tile at {@link TerrariumTileSource#REFERENCE_ZOOM} and calls {@link #repair}.
 */
final class TileRepair {
    private TileRepair() {}

    /**
     * Metres a fine pixel may stray from the reference, beyond the reference's own relief nearby, before it counts as
     * broken. Real cliffs and gorges stay inside that relief; broken runs do not.
     */
    static final float BROKEN_METRES = 150f;
    /** Deeper than the Mariana Trench (~10,984 m): always a resampled -32768 void in the source composite. */
    static final float IMPOSSIBLE_DEPTH = -11_500f;
    /** Fine pixels either side along the row and column whose detail a repaired pixel borrows. */
    private static final int REPAIR_REACH = 4;

    /** Repairs {@code values}, tile (x, y) at {@code shift} zooms finer than {@code reference}, the tile holding it. */
    static void repair(float[] values, float[] reference, int shift, int x, int y) {
        // This tile covers a (256 >> shift)-pixel square of the reference tile starting at (ox, oy).
        int span = TILE_SIZE >> shift, ox = (x & ((1 << shift) - 1)) * span, oy = (y & ((1 << shift) - 1)) * span;
        repairPatch(values, reference, TILE_SIZE, TILE_SIZE, ox, oy, shift);
    }

    /**
     * Repairs {@code values} at {@code shift} zooms finer than a reference patch of size {@code refWidth} x {@code refHeight},
     * where this tile covers a {@code (256 >> shift)}-pixel square starting at {@code (ox, oy)}.
     */
    static void repairPatch(float[] values, float[] reference, int refWidth, int refHeight, int ox, int oy, int shift) {
        double scale = 1.0 / (1 << shift);
        int[] x0Arr = new int[TILE_SIZE];
        double[] fxArr = new double[TILE_SIZE];
        double maxRefX = refWidth - 1.001, maxRefY = refHeight - 1.001;
        int x0Min = Integer.MAX_VALUE, x0Max = Integer.MIN_VALUE;
        for (int px = 0; px < TILE_SIZE; px++) {
            double rx = Math.max(0, Math.min(maxRefX, ox + (px + 0.5) * scale - 0.5));
            int x0 = (int) rx;
            x0Arr[px] = x0;
            fxArr[px] = rx - x0;
            if (x0 < x0Min) x0Min = x0;
            if (x0 > x0Max) x0Max = x0;
        }
        int[] y0Arr = new int[TILE_SIZE];
        double[] fyArr = new double[TILE_SIZE];
        int y0Min = Integer.MAX_VALUE, y0Max = Integer.MIN_VALUE;
        for (int py = 0; py < TILE_SIZE; py++) {
            double ry = Math.max(0, Math.min(maxRefY, oy + (py + 0.5) * scale - 0.5));
            int y0 = (int) ry;
            y0Arr[py] = y0;
            fyArr[py] = ry - y0;
            if (y0 < y0Min) y0Min = y0;
            if (y0 > y0Max) y0Max = y0;
        }
        // Precompute the 4x4 reference relief threshold ONCE per unique coarse (x0, y0) cell
        // instead of repeating the 16-pixel min/max scan 65,536 times (16x-256x faster, bit-exact).
        int gw = x0Max - x0Min + 1, gh = y0Max - y0Min + 1;
        float[] threshold = new float[gw * gh];
        for (int gy = 0; gy < gh; gy++) {
            int y0 = y0Min + gy;
            int jMin = Math.max(0, y0 - 1), jMax = Math.min(refHeight - 1, y0 + 2);
            for (int gx = 0; gx < gw; gx++) {
                int x0 = x0Min + gx;
                int kMin = Math.max(0, x0 - 1), kMax = Math.min(refWidth - 1, x0 + 2);
                float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                for (int j = jMin; j <= jMax; j++) {
                    int row = j * refWidth;
                    for (int k = kMin; k <= kMax; k++) {
                        float r = reference[row + k];
                        if (r < low) low = r;
                        if (r > high) high = r;
                    }
                }
                threshold[gy * gw + gx] = (BROKEN_METRES + high) - low;
            }
        }
        float[] expected = new float[TILE_SIZE * TILE_SIZE];
        boolean[] broken = new boolean[TILE_SIZE * TILE_SIZE];
        boolean any = false;
        for (int py = 0; py < TILE_SIZE; py++) {
            int y0 = y0Arr[py];
            double fy = fyArr[py], oneMinusFy = 1 - fy;
            int refRow0 = y0 * refWidth, refRow1 = refRow0 + refWidth;
            int threshRow = (y0 - y0Min) * gw - x0Min;
            int rowBase = py * TILE_SIZE;
            for (int px = 0; px < TILE_SIZE; px++) {
                int x0 = x0Arr[px];
                double fx = fxArr[px], oneMinusFx = 1 - fx;
                int i = rowBase + px;
                float exp = (float) ((reference[refRow0 + x0] * oneMinusFx + reference[refRow0 + x0 + 1] * fx) * oneMinusFy
                        + (reference[refRow1 + x0] * oneMinusFx + reference[refRow1 + x0 + 1] * fx) * fy);
                expected[i] = exp;
                float val = values[i];
                boolean isBroken = val != 0f && (val < IMPOSSIBLE_DEPTH && exp >= IMPOSSIBLE_DEPTH
                        || Math.abs(val - exp) > threshold[threshRow + x0]);
                broken[i] = isBroken;
                any |= isBroken;
            }
        }
        if (!any) return;
        // A broken pixel takes the reference plus the detail its sound neighbours along the row and column show
        // over it, so a thin broken run leaves no smooth groove; a wide one falls back to the reference.
        float[] fixed = new float[TILE_SIZE * TILE_SIZE];
        for (int i = 0; i < fixed.length; i++) {
            if (!broken[i]) continue;
            int px = i % TILE_SIZE, py = i / TILE_SIZE, n = 0;
            double detail = 0;
            for (int d = -REPAIR_REACH; d <= REPAIR_REACH; d++) {
                int qx = px + d, qy = py + d;
                if (d == 0) continue;
                if (qx >= 0 && qx < TILE_SIZE && sound(values, broken, py * TILE_SIZE + qx)) { detail += values[py * TILE_SIZE + qx] - expected[py * TILE_SIZE + qx]; n++; }
                if (qy >= 0 && qy < TILE_SIZE && sound(values, broken, qy * TILE_SIZE + px)) { detail += values[qy * TILE_SIZE + px] - expected[qy * TILE_SIZE + px]; n++; }
            }
            float value = (float) (expected[i] + (n == 0 ? 0 : detail / n));
            fixed[i] = value == 0f ? Math.ulp(0f) : value;
        }
        for (int i = 0; i < fixed.length; i++) if (broken[i]) values[i] = fixed[i];
    }

    private static boolean sound(float[] values, boolean[] broken, int i) {
        return !broken[i] && values[i] != 0f && values[i] >= IMPOSSIBLE_DEPTH;
    }

    /**
     * Replaces any pixels deeper than {@value #IMPOSSIBLE_DEPTH} m — deeper than any real ocean — that survived
     * cleaning and elevation layers (for instance where no finer DEM covers the tile). Each takes the mean of the
     * nearest sound pixels along its row and column, or 0 m (open sea) when surrounded by open sea or no valid pixel.
     */
    static void repairImpossibleDepths(float[] values) {
        boolean any = false;
        for (float v : values) {
            if (v < IMPOSSIBLE_DEPTH) { any = true; break; }
        }
        if (!any) return;
        float[] fixed = values.clone();
        for (int py = 0; py < TILE_SIZE; py++) {
            for (int px = 0; px < TILE_SIZE; px++) {
                int i = py * TILE_SIZE + px;
                if (values[i] >= IMPOSSIBLE_DEPTH) continue;
                double sum = 0;
                int nonZero = 0, zeros = 0;
                for (int dir = 0; dir < 4; dir++) {
                    int dx = dir == 0 ? 1 : dir == 1 ? -1 : 0;
                    int dy = dir == 2 ? 1 : dir == 3 ? -1 : 0;
                    for (int step = 1; step < TILE_SIZE; step++) {
                        int qx = px + dx * step, qy = py + dy * step;
                        if (qx < 0 || qx >= TILE_SIZE || qy < 0 || qy >= TILE_SIZE) break;
                        float v = values[qy * TILE_SIZE + qx];
                        if (v < IMPOSSIBLE_DEPTH) continue;
                        if (v == 0f) zeros++;
                        else { sum += v; nonZero++; }
                        break;
                    }
                }
                if (nonZero > zeros) {
                    float value = (float) (sum / nonZero);
                    fixed[i] = value == 0f ? Math.ulp(0f) : value;
                } else {
                    fixed[i] = 0f;
                }
            }
        }
        System.arraycopy(fixed, 0, values, 0, values.length);
    }
}
