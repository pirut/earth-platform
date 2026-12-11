package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Regression test for {@link StrayZeros#strayZeros} at zoom 15 where {@code SEA_PIXELS > TILE_SIZE}. */
class StrayZerosTest {
    @Test void wideBeyondDoesNotOverflow3x3NeighbourGridAtZoom15() {
        int size = TerrariumTileSource.TILE_SIZE;
        float[] centre = new float[size * size];
        java.util.Arrays.fill(centre, 2.0F);
        // Small open-sea zero patch touching the west edge (x = 0..5, y = 100..109: 60 pixels < SEA_PIXELS=1024,
        // wide enough for OPEN=2 so it survives morphological opening and triggers wideBeyond into x < 0).
        for (int y = 100; y < 110; y++) for (int x = 0; x < 6; x++) centre[y * size + x] = 0.0F;

        // Neighbour tile to the west has a narrow zero channel spanning all 256 pixels across (x = 0..255),
        // which reaches x = -256 before collecting 1024 pixels and previously threw ArrayIndexOutOfBoundsException(-2).
        float[] west = new float[size * size];
        java.util.Arrays.fill(west, 2.0F);
        for (int y = 103; y < 106; y++) for (int x = 0; x < size; x++) west[y * size + x] = 0.0F;

        TerrariumTileSource.Neighbours neighbours = (z, tx, ty) -> tx == 99 && ty == 100 ? west : null;
        float[] cleaned = StrayZeros.strayZeros(centre, TerrariumTileSource.MAX_ZOOM, 100, 100, neighbours);
        // Because the zero strip spans the entire west neighbour tile, it is treated as open sea (stays 0.0f).
        assertEquals(0.0F, cleaned[104 * size + 2], "open-sea strip spanning neighbour tile remains 0 m");
        assertTrue(cleaned[0] == 2.0F, "non-zero land untouched");
    }
}
