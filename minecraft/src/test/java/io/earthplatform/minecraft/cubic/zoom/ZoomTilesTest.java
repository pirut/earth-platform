package io.earthplatform.minecraft.cubic.zoom;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.CubeKey;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

class ZoomTilesTest {
    @Test void rangeRunsFromTheLowestTopsCubeToACubeOverTheHighest() {
        // Ground or water from Y 62 to Y 100: cubes 3 (48-63) to 6 (96-111), plus one cube of headroom.
        assertArrayEquals(new int[] {3, 7}, ZoomTiles.range(62, 100));
        assertArrayEquals(new int[] {3, 7}, ZoomTiles.range(100, 62));
        // Below Y 0 the cubes are negative, and still floor.
        assertArrayEquals(new int[] {-1, 0}, ZoomTiles.range(-1, -1));
    }

    @Test void editedCubesAboveRaiseTheTopAndNothingLowersTheBottom() {
        int[] range = ZoomTiles.range(64, 70);
        assertArrayEquals(new int[] {4, 5}, range);
        assertArrayEquals(new int[] {4, 9}, ZoomTiles.raise(range, 9));
        // A deep mine, or a cube inside the range, changes nothing.
        assertSame(range, ZoomTiles.raise(range, -40));
        assertSame(range, ZoomTiles.raise(range, 5));
    }

    @Test void aRangePastTheCapStaysFarTerrain() {
        assertFalse(ZoomTiles.tooTall(new int[] {0, 11}, 12));
        assertTrue(ZoomTiles.tooTall(new int[] {0, 12}, 12));
        // A 60-block cliff over a tile's neighbours: 64 to 124 is cubes 4 to 8, five tall.
        assertFalse(ZoomTiles.tooTall(ZoomTiles.range(64, 124), 12));
    }

    @Test void spiralHoldsTheColumnsWithinTheRadiusNearestFirst() {
        LongArrayList tiles = ZoomTiles.spiral(1000.5, -2000.5, 48);
        // The spot's own column first.
        assertEquals(CubeKey.column(1000 >> 4, -2001 >> 4), tiles.getLong(0));
        double last = -1;
        LongOpenHashSet seen = new LongOpenHashSet();
        for (int i = 0; i < tiles.size(); i++) {
            long column = tiles.getLong(i);
            assertTrue(seen.add(column), "each tile once");
            double ox = (CubeKey.columnX(column) << 4) + 8 - 1000.5, oz = (CubeKey.columnZ(column) << 4) + 8 - -2000.5;
            double distance = Math.sqrt(ox * ox + oz * oz);
            assertTrue(i == 0 || distance <= 48, "within the radius");
            assertTrue(distance >= last - 1e-9, "nearest first");
            last = distance;
        }
        // About pi * 48^2 / 256 columns.
        assertTrue(tiles.size() >= 24 && tiles.size() <= 36, "tiles: " + tiles.size());
        assertEquals(tiles, ZoomTiles.spiral(1000.5, -2000.5, 48), "the same aim asks in the same order");
    }

    @Test void spiralFarFromTheOriginIsTheSameShape() {
        assertEquals(ZoomTiles.spiral(8.0, 8.0, 48).size(), ZoomTiles.spiral(20_000_008.0, -20_000_008.0, 48).size());
    }

    @Test void clampCentersWindowAroundFocusAndStaysInsideBounds() {
        int[] small = new int[] {4, 7};
        assertSame(small, ZoomTiles.clamp(small, 5, 12), "range within cap is returned unchanged");

        int[] cliff = new int[] {0, 21}; // 22 cubes tall
        assertArrayEquals(new int[] {4, 15}, ZoomTiles.clamp(cliff, 10, 12), "mid-cliff centered on focusCy");
        assertArrayEquals(new int[] {0, 11}, ZoomTiles.clamp(cliff, 2, 12), "low focus clamps to bottom bound");
        assertArrayEquals(new int[] {10, 21}, ZoomTiles.clamp(cliff, 20, 12), "high focus clamps to top bound");
        assertArrayEquals(new int[] {10, 21}, ZoomTiles.clamp(cliff, 50, 12), "focus above range clamps to top bound");
        assertArrayEquals(new int[] {0, 11}, ZoomTiles.clamp(cliff, -5, 12), "focus below range clamps to bottom bound");
    }
}
