package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

            @Override public boolean checksComposite() { return true; }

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

    /** The Copernicus fill reads zoom 13 too: such a check counts for the zoom 11 tile above it, not its own numbers. */
    @Test
    void aZoom13CheckInIcelandKeepsTilesNearItFromBeingSaved() throws Exception {
        int column = inside(column(-19.5, 13)), row = inside(row(65.52, 13));
        check(13, column, row);
        write(12, column / 2, row / 2, ground());
        try (var source = checked()) {
            source.cleaned(13, column, row);
            assertFalse(source.reading(12, column / 2, row / 2).clean());
            assertFalse(saved(12, column / 2, row / 2));
        }
    }

    @Test
    void aFarNorthCheckStopsNoSaveAcrossTheWorld() throws Exception {
        int column = inside(column(16.5, 13)), row = inside(row(80.52, 13));
        check(13, column, row);
        // The other side of the world at the check's latitude, and at the zoom 11 row that bears its zoom 13 number.
        int far = column(-163.5, 12), near = row(80.52, 12);
        write(12, far, near, ground());
        write(12, far, row * 2, ground());
        try (var source = checked()) {
            source.cleaned(13, column, row);
            assertTrue(source.reading(12, far, near).clean());
            assertTrue(saved(12, far, near));
            assertTrue(source.reading(12, far, row * 2).clean());
        }
    }

    @Test
    void aCheckReachesAcrossTheDateLine() throws Exception {
        int row = row(65.52, 12);
        // A check just east of the line and a tile just west of it, then the other way round.
        for (int[] pair : new int[][] {{1, 4093}, {4093, 1}}) {
            int column = pair[0] * 2;
            check(13, column, row * 2);
            write(12, pair[1], row, ground());
            try (var source = checked()) {
                source.cleaned(13, column, row * 2);
                assertFalse(source.reading(12, pair[1], row).clean(), "check at column " + column);
            }
        }
    }

    /** Mercator rows are short in the far north, where a Copernicus part reaches many of them. */
    @Test
    void aCheckReachesTwelveRowsInTheFarNorth() throws Exception {
        int column = column(16.5, 11), row = row(83.02, 11);
        check(11, column, row);
        write(12, column * 2, (row - 12) * 2, ground());
        try (var source = checked()) {
            source.cleaned(11, column, row);
            assertFalse(source.reading(12, column * 2, (row - 12) * 2).clean());
        }
    }

    @Test
    void checksCoarserThanTheReferenceAreRefused() throws Exception {
        try (var source = checked()) {
            assertThrows(IllegalArgumentException.class, () -> source.cleaned(10, 1, 1));
        }
    }

    /** Mending a reference ahead of a repair hands nothing to a layer, so a neighbour back in time stops no save. */
    @Test
    void aNeighbourThatFailedAPrefetchStopsNoSaveOnceBack() throws Exception {
        write(11, 1000, 750, fewZerosAtTheWestEdge());
        write(13, 4001, 3001, ground());
        write(13, 4002, 3001, ground());
        try (var source = checked()) {
            assertFalse(source.reading(13, 4001, 3001).clean());
            Thread.sleep(500); // the prefetch runs beside the tile
            write(11, 999, 750, ground());
            assertTrue(source.reading(13, 4002, 3001).clean());
            assertTrue(saved(13, 4002, 3001));
        }
    }

    /** As 3DEP does over the fill: the check's layer is not run for a tile a later layer writes whole. */
    @Test
    void aTileALaterLayerReplacesWholeIsSaved() throws Exception {
        write(11, 1000, 750, fewZerosAtTheWestEdge());
        write(12, 2001, 1500, ground());
        write(12, 2002, 1500, ground());
        ElevationLayer replacing = layer(false, 2002);
        try (var source = source(List.of(layer(true, null), replacing))) {
            source.cleaned(11, 1000, 750);
            assertFalse(source.reading(12, 2001, 1500).clean(), "the fill still makes this one");
            assertTrue(source.reading(12, 2002, 1500).clean());
            assertTrue(saved(12, 2002, 1500));
        }
    }

    @Test
    void theCopernicusFillSaysItChecksTheComposite() {
        assertTrue(new CopernicusFill(null, (zoom, x, y) -> ground(), 1).checksComposite());
    }

    /** A layer that changes nothing; with {@code replaced}, it covers that column alone and writes its tiles whole. */
    private static ElevationLayer layer(boolean checks, Integer replaced) {
        return new ElevationLayer() {
            @Override public String id() { return (checks ? "checks" : "plain") + replaced; }
            @Override public boolean covers(int zoom, int x, int y) { return replaced == null || x == replaced; }
            @Override public boolean checksComposite() { return checks; }
            @Override public boolean replaces(java.util.function.Supplier<Object> plan) { return replaced != null; }
            @Override public void refine(int zoom, int x, int y, float[] values) {}
        };
    }

    private TerrariumTileSource checked() throws IOException {
        return source(List.of(layer(true, null)), true);
    }

    /** A tile to check that lacks its western neighbour, and the zoom 11 tile a finer one is repaired against. */
    private void check(int zoom, int x, int y) throws IOException {
        float[] metres = ground();
        if (zoom == 11) for (int v = 100; v < 103; v++) metres[v * 256] = 0f;
        else {
            for (int v = 100; v < 103; v++) for (int u = 0; u < 3; u++) metres[v * 256 + u] = 0f;
            write(11, x >> (zoom - 11), y >> (zoom - 11), ground());
        }
        write(zoom, x, y, metres);
    }

    /** A zoom 13 number in the middle of its zoom 11 tile, so that repairing it needs no other reference tile. */
    private static int inside(int number) {
        return number & ~3 | 1;
    }

    private static int column(double longitude, int zoom) {
        return (int) ((longitude + 180) / 360 * (1 << zoom));
    }

    private static int row(double latitude, int zoom) {
        return (int) (Mercator.row(Math.toRadians(latitude), 1L << zoom));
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
