package io.earthplatform.geography.globe;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static io.earthplatform.geography.globe.TerrariumTileSource.TILE_SIZE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Far north the band of pixels round a parallel grows past a tile, so {@link TileSeams#seams} must read
 * tiles more than one away: it threw reading past the next one.
 */
class TileSeamsReachTest {
    /** Ground the same everywhere, so the sweep spends its time in the lines and not on making tiles. */
    private static final float[] LAND = flat(10);

    private static float[] flat(float metres) {
        float[] tile = new float[TILE_SIZE * TILE_SIZE];
        Arrays.fill(tile, metres);
        return tile;
    }

    private static int row(double latitude, int zoom) {
        return (int) Math.floor(Mercator.row(Math.toRadians(latitude), (double) ((long) TILE_SIZE << zoom)));
    }

    @Test
    void theTileOnLakeInariIsRead() {
        assertDoesNotThrow(() -> TileSeams.seams(LAND.clone(), 15, 18913, 7592, (z, x, y) -> LAND));
    }

    @Test
    void everyWholeDegreeLineTo84IsReadAtEveryZoom() {
        for (int zoom = TileSeams.SEAM_ZOOM; zoom <= TerrariumTileSource.MAX_ZOOM; zoom++) {
            int z = zoom, across = 1 << zoom;
            for (int latitude = -84; latitude <= 84; latitude++) {
                int line = Math.floorDiv(row(latitude, zoom), TILE_SIZE);
                for (int dy = -5; dy <= 5; dy++) {
                    int y = line + dy;
                    if (y < 0 || y >= across) continue;
                    // On a whole meridian too, the date line among them.
                    for (int x : new int[]{0, across / 360 * 207, across - 1}) {
                        assertDoesNotThrow(() -> TileSeams.seams(LAND, z, x, y, (nz, nx, ny) -> ny < 0 || ny >= 1 << nz ? null : LAND),
                                "zoom " + z + " tile " + x + "/" + y);
                    }
                }
            }
        }
    }

    @Test
    void seamNeighboursNamesEveryNeighbourThatIsRead() {
        for (int zoom = TileSeams.SEAM_ZOOM; zoom <= TerrariumTileSource.MAX_ZOOM; zoom++) {
            for (int latitude : new int[]{-84, -78, -69, -31, 0, 47, 63, 69, 76, 78, 84}) {
                int line = Math.floorDiv(row(latitude, zoom), TILE_SIZE), across = 1 << zoom;
                for (int dy = -5; dy <= 5; dy++) {
                    int y = line + dy;
                    if (y < 0 || y >= across) continue;
                    for (int x : new int[]{0, across / 360 * 207, across - 1}) {
                        Set<String> named = new HashSet<>(), read = new HashSet<>();
                        TileSeams.seamNeighbours(zoom, x, y, (nz, nx, ny) -> named.add(nx + "/" + ny));
                        TileSeams.seams(LAND, zoom, x, y, (nz, nx, ny) -> { read.add(nx + "/" + ny); return LAND; });
                        Set<String> unnamed = new HashSet<>(read);
                        unnamed.removeAll(named);
                        assertEquals(Set.of(), unnamed, "zoom " + zoom + " tile " + x + "/" + y);
                    }
                }
            }
        }
    }

    /**
     * A void slot along a parallel over open sea, a few arc-seconds south of it, is filled whole in every tile it
     * lies in: both sides of a border between them agree. The slot stays within five arc-seconds of the parallel,
     * as far north {@link TileSeams} looks for a parallel only that far from a tile (four meridian bands), though
     * the pass itself reaches twelve.
     */
    @Test
    void bothSidesOfABorderFillTheSameSlot() {
        int crossed = 0;
        for (int zoom = 12; zoom <= TerrariumTileSource.MAX_ZOOM; zoom++) {
            for (int latitude = -84; latitude <= 84; latitude++) {
                double degrees = 360.0 / ((long) TILE_SIZE << zoom) * Math.cos(Math.toRadians(latitude));
                int parallel = row(latitude, zoom);
                int from = parallel + (int) Math.ceil(2.0 / 3600 / degrees), to = parallel + (int) Math.floor(5.0 / 3600 / degrees);
                int first = Math.floorDiv(from, TILE_SIZE), last = Math.floorDiv(to, TILE_SIZE);
                if (first == last) continue;
                crossed++;
                Map<Integer, float[]> made = new HashMap<>();
                TerrariumTileSource.Neighbours world = (nz, nx, ny) -> made.computeIfAbsent(ny, y -> {
                    float[] tile = new float[TILE_SIZE * TILE_SIZE];
                    for (int j = 0; j < TILE_SIZE; j++) {
                        int global = y * TILE_SIZE + j;
                        if (global >= from && global <= to) Arrays.fill(tile, j * TILE_SIZE, (j + 1) * TILE_SIZE, -500);
                    }
                    return tile;
                });
                for (int y = first; y <= last; y++) {
                    float[] mended = TileSeams.seams(world.tile(zoom, 100, y).clone(), zoom, 100, y, world);
                    for (int j = 0; j < TILE_SIZE; j++) {
                        assertEquals(0f, mended[j * TILE_SIZE + 128], "zoom " + zoom + " at " + latitude + " tile row " + y + " pixel " + j);
                    }
                }
            }
        }
        assertTrue(crossed > 30, "slots across a tile border: " + crossed);
    }
}
