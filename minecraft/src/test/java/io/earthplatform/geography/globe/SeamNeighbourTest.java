package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A tile mended without a neighbour that could not be had is used, but never saved: a short network failure must not
 * leave its mistake in the processed cache. Offline sources stand for failed downloads: a missing file is one.
 */
class SeamNeighbourTest {
    @TempDir Path folder;

    @Test
    void aTileMendedWithoutItsNeighbourIsUsedButNotSaved() throws Exception {
        write(12, 2000, 1500, zerosAtTheWestEdge());
        try (var source = source(List.of())) {
            var reading = source.reading(12, 2000, 1500);
            assertEquals(0f, reading.values()[PIXEL], "without the neighbour the zeros may be the sea");
            assertFalse(reading.clean());
            assertFalse(source.reading(12, 2000, 1500).clean(), "the copy in memory keeps the flag");
            assertFalse(saved(12, 2000, 1500));
        }
        write(12, 1999, 1500, ground());
        try (var source = source(List.of())) {
            var reading = source.reading(12, 2000, 1500);
            assertEquals(100f, reading.values()[PIXEL], "the next game mends it");
            assertTrue(reading.clean());
            assertTrue(saved(12, 2000, 1500));
        }
    }

    @Test
    void theCleanedCopyInMemoryIsNotKeptUnmended() throws Exception {
        write(12, 2000, 1500, zerosAtTheWestEdge());
        try (var source = source(List.of())) {
            assertEquals(0f, source.cleaned(12, 2000, 1500)[PIXEL]);
            write(12, 1999, 1500, ground());
            assertEquals(100f, source.cleaned(12, 2000, 1500)[PIXEL], "asked again once the neighbour can be had");
        }
    }

    @Test
    void aFineTileRepairedAgainstAnUnmendedReferenceIsNotSaved() throws Exception {
        write(13, 4001, 3001, ground());
        write(11, 1000, 750, fewZerosAtTheWestEdge());
        for (boolean v2 : new boolean[] {false, true}) {
            try (var source = source(List.of(), v2)) {
                assertFalse(source.reading(13, 4001, 3001).clean(), "v2=" + v2);
                assertFalse(saved(13, 4001, 3001), "v2=" + v2);
            }
        }
        write(11, 999, 750, ground());
        try (var source = source(List.of(), true)) {
            assertTrue(source.reading(13, 4001, 3001).clean());
            assertTrue(saved(13, 4001, 3001));
        }
    }

    /** As the Copernicus fill does: a layer works its values out from {@code cleaned} tiles and keeps them. */
    @Test
    void aTileALayerWorkedOutFromAnUnmendedTileIsNotSaved() throws Exception {
        write(12, 2001, 1500, ground());
        write(11, 1000, 750, fewZerosAtTheWestEdge());
        TerrariumTileSource[] made = new TerrariumTileSource[1];
        ElevationLayer layer = new ElevationLayer() {
            private float[] kept;

            @Override public String id() { return "checks-z11"; }

            @Override public boolean covers(int zoom, int x, int y) { return zoom == 12; }

            @Override public synchronized void refine(int zoom, int x, int y, float[] values) {
                if (kept == null) kept = made[0].cleaned(11, 1000, 750);
            }
        };
        try (var source = source(List.of(layer))) {
            made[0] = source;
            assertFalse(source.reading(12, 2001, 1500).clean());
            assertFalse(saved(12, 2001, 1500));
        }
    }

    /** There is no tile north of the top row, so nothing is missing there. */
    @Test
    void aTileAtTheEdgeOfTheMapStaysClean() throws Exception {
        float[] metres = ground();
        for (int y = 0; y < 3; y++) for (int x = 100; x < 103; x++) metres[y * 256 + x] = 0f;
        write(12, 2000, 0, metres);
        try (var source = source(List.of())) {
            assertTrue(source.reading(12, 2000, 0).clean());
            assertTrue(saved(12, 2000, 0));
        }
    }

    private static final int PIXEL = 101 * 256 + 1;

    private static float[] ground() {
        float[] metres = new float[256 * 256];
        java.util.Arrays.fill(metres, 100f);
        return metres;
    }

    /** Too few zeros to be sea, unless they go on into the tile to the west. */
    private static float[] zerosAtTheWestEdge() {
        float[] metres = ground();
        for (int y = 100; y < 103; y++) for (int x = 0; x < 3; x++) metres[y * 256 + x] = 0f;
        return metres;
    }

    /** Zoom 11 pixels are wider: four zeros are sea there, so the reference tiles hold three. */
    private static float[] fewZerosAtTheWestEdge() {
        float[] metres = ground();
        for (int y = 100; y < 103; y++) metres[y * 256] = 0f;
        return metres;
    }

    private void write(int zoom, int x, int y, float[] metres) throws IOException {
        Path file = folder.resolve("raw/" + zoom + "/" + x + "/" + y + ".png");
        Files.createDirectories(file.getParent());
        Files.write(file, TerrariumTileSource.encode(metres));
    }

    private boolean saved(int zoom, int x, int y) {
        return Files.exists(folder.resolve("processed/" + zoom + "/" + x + "/" + y + ".ptile"));
    }

    private TerrariumTileSource source(List<ElevationLayer> layers) throws IOException {
        return source(layers, false);
    }

    private TerrariumTileSource source(List<ElevationLayer> layers, boolean v2) throws IOException {
        return new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), folder.resolve("raw"), false, 4, 1, Duration.ofSeconds(5), layers, v2)
                .withProcessedCache(folder.resolve("processed"), "test");
    }
}
