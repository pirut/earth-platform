package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.FieldFixture.box;
import static io.earthplatform.geography.globe.FieldFixture.gzip;
import static io.earthplatform.geography.globe.FieldFixture.one;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The field boundary reader: the PMTiles file, its tiles, failed downloads and which field a point is in. */
class FieldShapesTest {
    private static final double WORLD = 8192 * 4096.0;
    /** The tile just south of the equator and east of Greenwich, and its eastern neighbour. */
    private static final int X = 4096, Y = 4096;
    /** Ground metres to a tile unit there. */
    private static final double UNIT = 40_075_016.686 / WORLD;

    private static double longitude(int tileX, double local) { return (tileX * 4096.0 + local) / WORLD * 360 - 180; }

    private static double latitude(int tileY, double local) { return Mercator.latitude(tileY * 4096.0 + local, WORLD); }

    private static FieldShapes.Area area(FieldShapes shapes, int x0, double fromX, double fromY, int x1, double toX, double toY) {
        return shapes.area(latitude(Y, toY), longitude(x0, fromX), latitude(Y, fromY), longitude(x1, toX));
    }

    private static FieldShapes.Hit at(FieldShapes.Area area, int tileX, double x, double y) {
        return area.at(latitude(Y, y), longitude(tileX, x));
    }

    private static FieldShapes.Hit at(FieldShapes shapes, int tileX, double x, double y) {
        return at(area(shapes, tileX, x, y, tileX, x, y), tileX, x, y);
    }

    private static FieldShapes open(FieldFixture.Server server, Path cache) {
        // Generous: a loaded machine can take a second to accept even a local connection.
        return new FieldShapes(server.uri, cache, true, Duration.ofSeconds(5), FieldShapes.ZOOM);
    }

    private static Map<int[], byte[]> tiles(Object... atAndBytes) {
        Map<int[], byte[]> tiles = new LinkedHashMap<>();
        for (int i = 0; i < atAndBytes.length; i += 2) tiles.put((int[]) atAndBytes[i], gzip((byte[]) atAndBytes[i + 1]));
        return tiles;
    }

    /** A wide field over the side between two tiles, each drawn with the margin the real tiles have. */
    private static byte[] twoTiles() {
        return FieldFixture.archive(tiles(
                new int[] {X, Y}, FieldFixture.tile(one("30ABC_0_0-7", box(3000, 1000, 4224, 3000))),
                new int[] {X + 1, Y}, FieldFixture.tile(one("30ABC_0_0-7", box(-128, 1000, 900, 3000)))), true);
    }

    private static long files(Path folder) throws IOException {
        if (!Files.exists(folder)) return 0;
        try (Stream<Path> all = Files.walk(folder)) { return all.filter(Files::isRegularFile).count(); }
    }

    @Test void tileNumbersFollowTheSpecification() {
        assertEquals(0, PmTiles.tileId(0, 0, 0));
        assertEquals(1, PmTiles.tileId(1, 0, 0));
        assertEquals(2, PmTiles.tileId(1, 0, 1));
        assertEquals(3, PmTiles.tileId(1, 1, 1));
        assertEquals(4, PmTiles.tileId(1, 1, 0));
        assertEquals(5, PmTiles.tileId(2, 0, 0));
        assertEquals(19078479, PmTiles.tileId(12, 3423, 1763));
        assertThrows(IllegalArgumentException.class, () -> PmTiles.tileId(2, 4, 0));
    }

    @Test void directoriesCoverRunsAndReadOffsets() throws IOException {
        PmTiles.Directory directory = PmTiles.directory(FieldFixture.directory(List.of(
                new long[] {5, 3, 10, 0}, new long[] {9, 1, 20, 10}, new long[] {100, 0, 30, 0})));
        assertEquals(-1, directory.find(4));
        assertEquals(0, directory.find(7));
        assertEquals(-1, directory.find(8));
        assertEquals(1, directory.find(9));
        assertEquals(10, directory.offsets()[1]);
        assertEquals(2, directory.find(5000), "a leaf leads to every later tile");
    }

    @Test void damagedDirectoriesAndHeadersFailCleanly() throws IOException {
        byte[] good = FieldFixture.directory(List.of(new long[] {5, 1, 10, 0}, new long[] {9, 1, 20, 10}));
        assertThrows(IOException.class, () -> PmTiles.directory(java.util.Arrays.copyOf(good, good.length - 1)));
        assertThrows(IOException.class, () -> PmTiles.directory(new byte[] {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 7, 1, 1}),
                "a count far past the bytes that follow");
        assertThrows(IOException.class, () -> PmTiles.directory(new byte[0]));
        assertThrows(IOException.class, () -> PmTiles.decompress(new byte[] {1, 2, 3, 4}, 2, 100));
        assertThrows(IOException.class, () -> PmTiles.decompress(gzip(new byte[101]), 2, 100), "larger than allowed once opened");
        byte[] file = twoTiles();
        assertEquals(13, PmTiles.header(file, file.length).maxZoom());
        assertThrows(IOException.class, () -> PmTiles.header(file, file.length - 1), "cut short");
        byte[] other = file.clone();
        other[0] = 'X';
        assertThrows(IOException.class, () -> PmTiles.header(other, other.length));
        byte[] huge = file.clone();
        huge[23] = 0x7f;
        assertThrows(IOException.class, () -> PmTiles.header(huge, huge.length), "a root directory of exabytes");
    }

    @Test void aDamagedIndexOnTheServerIsAFailureNotAnEmptyPlace(@TempDir Path cache) throws Exception {
        byte[] file = twoTiles();
        int leafAt = (int) java.nio.ByteBuffer.wrap(file).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong(40);
        file[leafAt] = 0;
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            assertThrows(MissingTerrainException.class, () -> at(shapes, X, 3500, 2000));
            assertEquals(2, files(cache), "the header and the version note, never the damaged leaf");
        }
    }

    /** The one answer of a cut field: its number's, whatever its shape and whichever tile is asked. */
    private static void assertByNumber(FieldShapes.Hit hit) {
        assertEquals((hit.id() >>> 33 & 1) == 0, hit.eastWest(), hit.name());
    }

    /** Names enough that their numbers give both answers, for a long field over two tiles. */
    @Test void aCutFieldOverTwoTilesGoesByItsNumberInBothAndReadsNoFurtherTile(@TempDir Path cache) throws Exception {
        Set<Boolean> answers = new HashSet<>();
        for (int n = 0; n < 8; n++) {
            String name = "30ABC_0_0-" + n;
            byte[] file = FieldFixture.archive(tiles(
                    new int[] {X, Y}, FieldFixture.tile(one(name, box(3900, 1000, 4224, 2000))),
                    new int[] {X + 1, Y}, FieldFixture.tile(one(name, box(-128, 1000, 1500, 2000)))), true);
            try (FieldFixture.Server server = new FieldFixture.Server(file)) {
                for (int side = 0; side < 2; side++) {
                    // Each side from a session and a cache of its own.
                    try (FieldShapes shapes = open(server, cache.resolve(n + "-" + side))) {
                        int before = server.asked.size();
                        FieldShapes.Hit hit = at(shapes, X + side, side == 0 ? 3950 : 1000, 1500);
                        assertEquals(name, hit.name());
                        assertByNumber(hit);
                        answers.add(hit.eastWest());
                        assertEquals(3, server.asked.size() - before, "the header, the leaf directory and its own tile");
                    }
                }
            }
        }
        assertEquals(2, answers.size());
    }

    @Test void aCutFieldOverFourTilesGoesByItsNumberInAll(@TempDir Path cache) throws Exception {
        for (int n = 0; n < 8; n++) {
            String name = "30ABC_0_0-" + n;
            byte[] file = FieldFixture.archive(tiles(
                    new int[] {X, Y}, FieldFixture.tile(one(name, box(3000, 3900, 4224, 4224))),
                    new int[] {X + 1, Y}, FieldFixture.tile(one(name, box(-128, 3900, 1000, 4224))),
                    new int[] {X, Y + 1}, FieldFixture.tile(one(name, box(3000, -128, 4224, 200))),
                    new int[] {X + 1, Y + 1}, FieldFixture.tile(one(name, box(-128, -128, 1000, 200)))), true);
            try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache.resolve("" + n))) {
                for (int tile = 0; tile < 4; tile++) {
                    double x = tile % 2 == 0 ? 3500 : 500, y = tile < 2 ? 4000 : 100;
                    FieldShapes.Area one = shapes.area(latitude(Y + tile / 2, y + 1), longitude(X + tile % 2, x), latitude(Y + tile / 2, y - 1), longitude(X + tile % 2, x));
                    FieldShapes.Hit hit = one.at(latitude(Y + tile / 2, y), longitude(X + tile % 2, x));
                    assertEquals(name, hit.name());
                    assertByNumber(hit);
                }
            }
        }
    }

    /** The two outlines nearest to a point, the same from both sides of a tile line and whatever box was asked for. */
    @Test void theTwoNearestOutlinesAreTheSameFromEitherTile(@TempDir Path cache) throws Exception {
        // One field in the first tile, its neighbour to the east wholly in the second, their outlines 12 units apart.
        byte[] file = FieldFixture.archive(tiles(
                new int[] {X, Y}, FieldFixture.tile(one("a", box(3000, 1000, 4090, 3000))),
                new int[] {X + 1, Y}, FieldFixture.tile(one("b", box(6, 1000, 900, 3000)))), true);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Area both = area(shapes, X, 4000, 1900, X + 1, 100, 2100);
            for (double[] at : new double[][] {{X, 4092}, {X + 1, 4}}) {
                double lat = latitude(Y, 2000), lon = longitude((int) at[0], at[1]);
                FieldShapes.Border border = both.border(lat, lon, 30 * UNIT);
                FieldShapes.Border alone = area(shapes, (int) at[0], at[1], 2000, (int) at[0], at[1], 2000).border(lat, lon, 30 * UNIT);
                assertEquals(border, alone);
                assertEquals((int) at[0] == X ? "a" : "b", border.name());
                assertEquals((int) at[0] == X ? "b" : "a", border.otherName());
                assertFalse(border.eastWest(), "the outlines here run north and south");
                assertEquals(12 * UNIT, border.metres() + border.otherMetres(), 0.05);
            }
            // Inside a field its distance is negative, and a neighbour out of reach is not told.
            FieldShapes.Border inside = both.border(latitude(Y, 2000), longitude(X, 4070), 30 * UNIT);
            assertEquals(-20 * UNIT, inside.metres(), 0.05);
            assertNull(inside.otherName());
            assertEquals(FieldShapes.Border.NONE, area(shapes, X, 2000, 2000, X, 2000, 2000).border(latitude(Y, 2000), longitude(X, 2000), 30 * UNIT));
        }
    }

    /** Deep inside one predicted field, the outline of another that laps over it is still the nearest. */
    /** Pasture is told from places inside a field, so a field the tiles cut needs them too. */
    @Test void aFieldTheTilesCutStillHasPlacesInside(@TempDir Path cache) throws Exception {
        var boxes = new java.util.LinkedHashMap<String, int[]>();
        boxes.put("cut", new int[] {3000, 1000, 6000, 3000});
        try (var squares = FieldSquares.open(cache, 38.5, -98.5, boxes)) {
            var border = squares.shapes.area(squares.latitude(2000) - 0.01, squares.longitude(3000) - 0.01,
                    squares.latitude(2000) + 0.01, squares.longitude(3000) + 0.01).border(squares.latitude(2000), squares.longitude(3002), 8);
            assertEquals("cut", border.name());
            assertFalse(border.within().isEmpty(), "places inside");
        }
    }

    @Test void anOutlineInsideAnotherFieldIsNotLost(@TempDir Path cache) throws Exception {
        Map<String, List<int[]>> two = new LinkedHashMap<>();
        two.put("a", List.of(box(1000, 1000, 3000, 3000)));
        two.put("b", List.of(box(2000, 1000, 3900, 3000)));
        byte[] file = FieldFixture.archive(tiles(new int[] {X, Y}, FieldFixture.tile(two)), true);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Border border = area(shapes, X, 1998, 2000, X, 1998, 2000).border(latitude(Y, 2000), longitude(X, 1998), 30 * UNIT);
            assertEquals("b", border.name());
            assertEquals(2 * UNIT, border.metres(), 0.05);
            assertNull(border.otherName(), "a's own outline is far out of reach");
        }
    }

    @Test void aFieldHigherThanItIsWideRunsNorthAndSouth(@TempDir Path cache) throws Exception {
        byte[] high = FieldFixture.archive(tiles(
                new int[] {X, Y}, FieldFixture.tile(one("30ABC_0_0-8", box(1000, 500, 1400, 3000)))), true);
        try (FieldFixture.Server server = new FieldFixture.Server(high); FieldShapes shapes = open(server, cache)) {
            assertFalse(at(shapes, X, 1200, 1500).eastWest());
        }
    }

    @Test void aFieldAcrossATileSideIsOneFieldWithNoEdgeThere(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles()); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Area both = area(shapes, X, 2900, 900, X + 1, 1000, 3100);
            FieldShapes.Hit west = at(both, X, 4095, 2000), east = at(both, X + 1, 1, 2000);
            assertEquals("30ABC_0_0-7", west.name());
            assertEquals(west.id(), east.id());
            assertEquals(FieldShapes.REACH, west.edgeMetres(), 1e-9, "the tile's cut is not the field's edge");
            assertEquals(FieldShapes.REACH, east.edgeMetres(), 1e-9);
            // Near the field's true north side, a step from the tile side, from both tiles.
            assertEquals(20 * UNIT, at(both, X, 4090, 1020).edgeMetres(), 0.05);
            assertEquals(20 * UNIT, at(both, X + 1, 6, 1020).edgeMetres(), 0.05);
            // Looked for only a little way: the same within it, none beyond it, and the same field either way.
            double lat = latitude(Y, 1020), lon = longitude(X, 4090);
            assertEquals(both.at(lat, lon), both.at(lat, lon, 25 * UNIT));
            assertEquals(FieldShapes.REACH, both.at(lat, lon, 10 * UNIT).edgeMetres());
            assertEquals(FieldShapes.REACH, both.at(lat, lon, 0).edgeMetres());
            assertEquals(both.at(lat, lon).id(), both.at(lat, lon, 0).id());
            // The true western end is in the first tile; the second tile's margin must not add one.
            assertEquals(10 * UNIT, at(both, X, 3010, 2000).edgeMetres(), 0.05);
            assertEquals(5 * UNIT, at(both, X + 1, 895, 2000).edgeMetres(), 0.05);
            assertFalse(at(both, X + 1, 905, 2000).inField());
            assertEquals(FieldShapes.Hit.NONE, at(both, X, 2990, 2000));
            // Asked alone, each side answers exactly as it did with both.
            assertEquals(at(both, X, 4090, 1020), at(shapes, X, 4090, 1020));
            assertEquals(at(both, X + 1, 6, 1020), at(shapes, X + 1, 6, 1020));
            assertThrows(IllegalArgumentException.class, () -> at(area(shapes, X, 0, 0, X, 1, 1), X, 100, 100));
        }
    }

    @Test void theEdgeOfAFieldAcrossTheSideIsFoundFromTheOtherTile(@TempDir Path cache) throws Exception {
        // The field ends 30 units into the second tile; a point in the first is that far from its edge.
        byte[] file = FieldFixture.archive(tiles(
                new int[] {X, Y}, FieldFixture.tile(one("a", box(3000, 1000, 4126, 3000))),
                new int[] {X + 1, Y}, FieldFixture.tile(one("a", box(-128, 1000, 30, 3000)))), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            assertEquals(40 * UNIT, at(shapes, X, 4086, 2000).edgeMetres(), 0.05);
        }
    }

    @Test void holesAreOutsideAndTheirSidesAreEdges(@TempDir Path cache) throws Exception {
        int[] hole = {1400, 1400, 1400, 1600, 1600, 1600, 1600, 1400};
        byte[] file = FieldFixture.archive(tiles(new int[] {X, Y}, FieldFixture.tile(one("ring", box(1000, 1000, 2000, 2000), hole))), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            assertFalse(at(shapes, X, 1500, 1500).inField());
            assertTrue(at(shapes, X, 1200, 1500).inField());
            assertEquals(10 * UNIT, at(shapes, X, 1390, 1500).edgeMetres(), 0.05);
        }
    }

    @Test void tinyFieldsAreFoundAndOverlapsAreSettledByName(@TempDir Path cache) throws Exception {
        Map<String, List<int[]>> fields = new LinkedHashMap<>();
        fields.put("z-tiny", List.of(box(2000, 2000, 2004, 2004)));
        fields.put("b", List.of(box(100, 100, 300, 300)));
        fields.put("a", List.of(box(200, 200, 400, 400)));
        byte[] file = FieldFixture.archive(tiles(new int[] {X, Y}, FieldFixture.tile(fields)), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Hit tiny = at(shapes, X, 2002, 2002);
            assertEquals("z-tiny", tiny.name());
            assertEquals(2 * UNIT, tiny.edgeMetres(), 0.05);
            assertFalse(at(shapes, X, 2006, 2002).inField());
            assertEquals("a", at(shapes, X, 250, 250).name());
            assertNotEquals(at(shapes, X, 150, 150).id(), at(shapes, X, 350, 350).id());
        }
    }

    @Test void aTileTheFileDoesNotListHasNoFieldsAndIsNotDownloaded(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles()); FieldShapes shapes = open(server, cache)) {
            assertEquals(FieldShapes.Hit.NONE, at(shapes, X + 200, 2000, 2000));
            assertEquals(2, server.asked.size(), "the header and the leaf that lacks the tile");
        }
    }

    @Test void anEmptyTileHasNoFields(@TempDir Path cache) throws Exception {
        byte[] file = FieldFixture.archive(tiles(new int[] {X, Y}, new byte[0]), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            assertEquals(FieldShapes.Hit.NONE, at(shapes, X, 2000, 2000));
        }
    }

    @Test void failedDownloadsAreNeverKeptAsNoFields(@TempDir Path cache) throws Exception {
        for (String failure : new String[] {"500", "429", "404", "403", "timeout"}) {
            Path folder = cache.resolve(failure);
            try (FieldFixture.Server server = new FieldFixture.Server(twoTiles());
                 FieldShapes shapes = failure.equals("timeout")
                         ? new FieldShapes(server.uri, folder, true, Duration.ofSeconds(2), FieldShapes.ZOOM) : open(server, folder)) {
                assertFalse(at(shapes, X + 200, 2000, 2000).inField(), "open the file first");
                long kept = files(folder);
                if (failure.equals("timeout")) server.delay = 3500;
                else server.status = Integer.parseInt(failure);
                assertThrows(MissingTerrainException.class, () -> at(shapes, X, 3500, 2000), failure);
                assertEquals(kept, files(folder), failure);
                server.delay = 0;
                server.status = 0;
                HostBackoff.clear(server.uri);
                assertEquals("30ABC_0_0-7", at(shapes, X, 3500, 2000).name(), failure);
            }
        }
    }

    @Test void theCacheAnswersWithoutTheServerAndADamagedCopyIsFetchedAgain(@TempDir Path cache) throws Exception {
        URI uri;
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles())) {
            uri = server.uri;
            try (FieldShapes shapes = open(server, cache)) {
                assertTrue(at(shapes, X, 3500, 2000).inField());
                assertTrue(shapes.replies() > 0, "it came from the server");
            }
            int before = server.asked.size();
            try (FieldShapes shapes = open(server, cache)) {
                assertTrue(at(shapes, X, 3500, 2000).inField());
                assertEquals(0, shapes.replies(), "the cache is not a reply");
            }
            assertEquals(before, server.asked.size());

            Path tile;
            try (Stream<Path> all = Files.walk(cache)) {
                tile = all.filter(path -> path.getFileName().toString().equals(Y + ".mvt")).findFirst().orElseThrow();
            }
            byte[] damaged = Files.readAllBytes(tile);
            damaged[damaged.length - 5] ^= 1;
            Files.write(tile, damaged);
            try (FieldShapes shapes = open(server, cache)) { assertTrue(at(shapes, X, 3500, 2000).inField()); }
            assertEquals(before + 1, server.asked.size());
        }
        try (FieldShapes offline = new FieldShapes(uri, cache, false, Duration.ofSeconds(1), FieldShapes.ZOOM)) {
            assertTrue(at(offline, X, 3500, 2000).inField());
            assertThrows(MissingTerrainException.class, () -> at(offline, X + 1, 500, 2000), "offline, and never read");
        }
    }

    @Test void aReplacedFileStartsOverInsteadOfMixingWithTheOldIndex(@TempDir Path cache) throws Exception {
        byte[] replacement = FieldFixture.archive(tiles(
                new int[] {X, Y}, FieldFixture.tile(one("new", box(3000, 1000, 4224, 3000))),
                new int[] {X + 1, Y}, FieldFixture.tile(one("new", box(-128, 1000, 900, 3000)))), false);
        for (boolean sameTag : new boolean[] {false, true}) {
            try (FieldFixture.Server server = new FieldFixture.Server(twoTiles());
                 FieldShapes shapes = open(server, cache.resolve(Boolean.toString(sameTag)))) {
                assertEquals("30ABC_0_0-7", at(shapes, X, 3500, 2000).name());
                server.file = replacement;
                if (!sameTag) server.etag = "\"two\"";
                assertNotEquals(twoTiles().length, replacement.length, "a new length alone must be noticed");
                // The second tile is not cached, so it is asked for, and the reply shows the file has changed.
                assertEquals("new", at(shapes, X + 1, 500, 2000).name());
                assertEquals("new", at(shapes, X, 3500, 2000).name(), "the old file's cached tile is not reused");
            }
        }
    }

    @Test void aFileReplacedByAShorterOneIsNoticed(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles()); FieldShapes shapes = open(server, cache)) {
            assertFalse(at(shapes, X + 200, 2000, 2000).inField(), "the old index is now held");
            // Too short for the old offsets: the server can only answer that there is no such range.
            server.file = FieldFixture.archive(tiles(new int[] {X, Y}, new byte[0]), false);
            assertTrue(server.file.length < twoTiles().length);
            assertEquals(FieldShapes.Hit.NONE, at(shapes, X, 3500, 2000));
        }
    }

    @Test void answersDoNotDependOnOrderOrThread(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles());
             FieldShapes first = open(server, cache.resolve("first")); FieldShapes second = open(server, cache.resolve("second"));
             ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<double[]> points = new ArrayList<>();
            for (int i = 0; i < 64; i++) points.add(new double[] {i % 2, 10 + i * 61 % 4000, 990 + i * 37 % 2100});
            List<FieldShapes.Hit> inOrder = new ArrayList<>();
            for (double[] p : points) inOrder.add(at(first, X + (int) p[0], p[1], p[2]));
            List<Future<FieldShapes.Hit>> running = new ArrayList<>();
            for (int i = points.size() - 1; i >= 0; i--) {
                double[] p = points.get(i);
                running.add(0, threads.submit(() -> at(second, X + (int) p[0], p[1], p[2])));
            }
            for (int i = 0; i < points.size(); i++) assertEquals(inOrder.get(i), running.get(i).get());
        }
    }

    /** Nine tiles in a row, each with one field of this name, listed through a leaf. */
    private static byte[] row(String name) {
        Object[] tiles = new Object[18];
        for (int i = 0; i < 9; i++) {
            tiles[i * 2] = new int[] {X + i, Y};
            tiles[i * 2 + 1] = FieldFixture.tile(one(name, box(100, 100, 4000, 4000)));
        }
        return FieldFixture.archive(tiles(tiles), true);
    }

    /** Eight threads, each loading several tiles at once, against four transfers; returns each one's field or failure. */
    private static List<String> crowd(FieldShapes shapes) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(8, work -> {
            Thread thread = new Thread(work);
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Future<String>> running = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                int from = X + 1 + i % 3;
                running.add(threads.submit(() -> {
                    try { return at(area(shapes, from, 2000, 2000, from + 5, 2000, 2000), from, 2000, 2000).name(); }
                    catch (MissingTerrainException missing) { return "missing"; }
                }));
            }
            List<String> answers = new ArrayList<>();
            // A hang fails here rather than holding up the whole run.
            for (Future<String> answer : running) answers.add(answer.get(40, TimeUnit.SECONDS));
            return answers;
        } finally {
            threads.shutdownNow();
        }
    }

    private static void until(java.util.function.BooleanSupplier met) throws InterruptedException {
        for (int i = 0; !met.getAsBoolean(); i++) {
            assertTrue(i < 2000, "waited too long");
            Thread.sleep(5);
        }
    }

    /**
     * The order that hung: one reader sees the change and goes to open the file again while the other
     * reader's replies hold all four transfers, and each of those replies then shows the change too.
     */
    @Test void reopeningWhileOtherRepliesHoldEveryTransferDoesNotHang(@TempDir Path cache) throws Exception {
        for (boolean signIn : new boolean[] {false, true}) {
            try (FieldFixture.Server server = new FieldFixture.Server(row("old"));
                 FieldShapes shapes = open(server, cache.resolve(Boolean.toString(signIn)));
                 var threads = Executors.newThreadPerTaskExecutor(Thread.ofPlatform().daemon().factory())) {
                assertEquals("old", at(shapes, X, 2000, 2000).name());
                if (signIn) server.page = "<html>Sign in</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                else {
                    server.file = row("newer");
                    server.etag = "\"two\"";
                }
                server.gate = true;
                Future<String> one = threads.submit(() -> attempt(shapes, X + 8, X + 8));
                until(() -> server.held.size() == 1);
                Future<String> four = threads.submit(() -> attempt(shapes, X + 1, X + 4));
                until(() -> server.held.size() == 4);
                server.held.get(0).countDown();
                until(() -> server.held.size() == 5);
                // Time for the first reader to reach its second try.
                Thread.sleep(300);
                server.gate = false;
                server.held.forEach(java.util.concurrent.CountDownLatch::countDown);
                String expected = signIn ? "missing" : "newer";
                try {
                    assertEquals(expected, one.get(20, TimeUnit.SECONDS));
                    assertEquals(expected, four.get(20, TimeUnit.SECONDS));
                } catch (java.util.concurrent.TimeoutException hung) {
                    threads.shutdownNow();
                    throw new AssertionError("the readers hung", hung);
                }
            }
        }
    }

    private static String attempt(FieldShapes shapes, int from, int to) {
        try { return at(area(shapes, from, 2000, 2000, to, 2000, 2000), from, 2000, 2000).name(); }
        catch (MissingTerrainException missing) { return "missing"; }
    }

    @Test void aFileReplacedUnderManyReadersDoesNotHangThem(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(row("old")); FieldShapes shapes = open(server, cache)) {
            assertEquals("old", at(shapes, X, 2000, 2000).name());
            server.file = row("newer");
            server.etag = "\"two\"";
            server.delay = 50;
            assertEquals(Collections.nCopies(8, "newer"), crowd(shapes));
        }
    }

    @Test void aSignInPageFailsTheReadersAndKeepsTheCache(@TempDir Path cache) throws Exception {
        URI uri;
        try (FieldFixture.Server server = new FieldFixture.Server(row("old")); FieldShapes shapes = open(server, cache)) {
            uri = server.uri;
            assertEquals("old", at(shapes, X, 2000, 2000).name());
            Path note;
            try (Stream<Path> all = Files.walk(cache)) {
                note = all.filter(path -> path.getFileName().toString().equals("edition")).findFirst().orElseThrow();
            }
            byte[] noted = Files.readAllBytes(note);
            server.page = "<html>Sign in to the network</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            server.delay = 50;
            assertEquals(Collections.nCopies(8, "missing"), crowd(shapes));
            assertEquals("old", at(shapes, X, 2000, 2000).name(), "the good index is still held");
            assertArrayEquals(noted, Files.readAllBytes(note));
        }
        try (FieldShapes offline = new FieldShapes(uri, cache, false, Duration.ofSeconds(1), FieldShapes.ZOOM)) {
            assertEquals("old", at(offline, X, 2000, 2000).name());
        }
    }

    @Test void callersWaitingForAFailedOpenShareIt(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(row("old")); FieldShapes shapes = open(server, cache)) {
            server.status = 500;
            server.delay = 200;
            assertEquals(Collections.nCopies(8, "missing"), crowd(shapes));
            assertEquals(3, server.asked.size(), "one download's three tries");
        }
    }

    @Test void theOldNoteStaysUntilTheNewHeaderIsReadAndTheOldFileIsNotReadAgain(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(row("old")); FieldShapes shapes = open(server, cache)) {
            assertEquals("old", at(shapes, X, 2000, 2000).name());
            Path note;
            try (Stream<Path> all = Files.walk(cache)) {
                note = all.filter(path -> path.getFileName().toString().equals("edition")).findFirst().orElseThrow();
            }
            byte[] noted = Files.readAllBytes(note);
            server.file = row("newer");
            server.etag = "\"two\"";
            server.page = new byte[] {'n', 'o'};
            server.pageAtStartOnly = true;
            assertThrows(MissingTerrainException.class, () -> at(shapes, X + 1, 2000, 2000));
            assertArrayEquals(noted, Files.readAllBytes(note));
            // The note still names the old file, whose tile is cached, but it was seen to be gone.
            assertThrows(MissingTerrainException.class, () -> at(shapes, X, 2000, 2000));
            server.page = null;
            assertEquals("newer", at(shapes, X, 2000, 2000).name());
            assertNotEquals(new String(noted), Files.readString(note));
        }
    }

    @Test void aFileWithoutAStrongTagIsNotRead(@TempDir Path cache) throws Exception {
        for (String etag : new String[] {null, "W/\"one\"", "one", "\"\""}) {
            try (FieldFixture.Server server = new FieldFixture.Server(row("old")); FieldShapes shapes = open(server, cache)) {
                server.etag = etag;
                assertThrows(MissingTerrainException.class, () -> at(shapes, X, 2000, 2000), String.valueOf(etag));
                assertEquals(0, files(cache), String.valueOf(etag));
            }
        }
        // Nor one of the same length that stops saying which it is: its tiles are not mixed with the index held.
        try (FieldFixture.Server server = new FieldFixture.Server(row("old")); FieldShapes shapes = open(server, cache)) {
            assertEquals("old", at(shapes, X, 2000, 2000).name());
            server.file = row("new");
            server.etag = "W/\"one\"";
            assertThrows(MissingTerrainException.class, () -> at(shapes, X + 1, 2000, 2000));
        }
    }

    @Test void aMalformedContentRangeIsTriedAgain(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles()); FieldShapes shapes = open(server, cache)) {
            server.badRange = "bytes nonsense";
            server.badRanges.set(2);
            assertEquals("30ABC_0_0-7", at(shapes, X, 3500, 2000).name());
            server.badRanges.set(2);
            assertEquals("30ABC_0_0-7", at(shapes, X + 1, 500, 2000).name());
        }
    }

    @Test void theAnswerIsTheSameToTheLastBitWhateverAreaWasAsked(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = normandyServer(); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Area small = shapes.area(49.095, 0.19, 49.105, 0.21);
            // Areas with corners in other tiles to the west and north, so every point sits elsewhere in them.
            FieldShapes.Area[] others = {shapes.area(49.095, 0.17, 49.125, 0.21), shapes.area(49.0, 0.13, 49.105, 0.3),
                    shapes.area(49.0951, 0.19, 49.2, 0.21)};
            assertEquals(small.at(49.09714, 0.19224), others[0].at(49.09714, 0.19224));
            int near = 0;
            java.util.Random random = new java.util.Random(436);
            for (int i = 0; i < 20_000; i++) {
                double latitude = 49.0951 + random.nextDouble() * 0.0098, longitude = 0.1901 + random.nextDouble() * 0.0198;
                FieldShapes.Hit hit = small.at(latitude, longitude);
                if (hit.inField() && hit.edgeMetres() < FieldShapes.REACH) near++;
                for (FieldShapes.Area other : others) assertEquals(hit, other.at(latitude, longitude));
            }
            assertTrue(near > 1000, near + " points near an edge");
        }
    }

    @Test void aPointHardAgainstATileLineIsStillInTheFieldThatCrossesIt(@TempDir Path cache) throws Exception {
        // One field over the corner of four tiles, on the line between tile rows 2801 and 2802.
        int x = 4100, y = 2802;
        byte[] file = FieldFixture.archive(tiles(
                new int[] {x - 1, y - 1}, FieldFixture.tile(one("a", box(3000, 3000, 4224, 4224))),
                new int[] {x, y - 1}, FieldFixture.tile(one("a", box(-128, 3000, 1000, 4224))),
                new int[] {x - 1, y}, FieldFixture.tile(one("a", box(3000, -128, 4224, 1000))),
                new int[] {x, y}, FieldFixture.tile(one("a", box(-128, -128, 1000, 1000)))), false);
        double line = longitude(x, 0), row = Mercator.latitude(2802, 8192);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Area area = shapes.area(latitude(y, 100), longitude(x, -100), latitude(y, -100), longitude(x, 100));
            for (double off : new double[] {0, 1e-12, -1e-12, 1e-9, -1e-9, 2e-8, -2e-8}) {
                // About 0.00012 units is 2.6e-9 degrees: the steps lie on both sides of it.
                for (double[] point : new double[][] {{latitude(y, 50), line + off}, {row + off, longitude(x, 50)}, {row + off, line + off}}) {
                    FieldShapes.Hit hit = area.at(point[0], point[1]);
                    assertEquals("a", hit.name(), off + " at " + point[0] + ", " + point[1]);
                    assertEquals(FieldShapes.REACH, hit.edgeMetres(), 1e-9);
                }
            }
        }
    }

    @Test void aRealEdgeAlongATileSideIsAnEdge(@TempDir Path cache) throws Exception {
        int x = 4100, y = 2809;
        byte[] file = FieldFixture.archive(tiles(
                new int[] {x, y}, FieldFixture.tile(one("west", box(0, 200, 1000, 3000))),
                // A real edge on the side of a ring that also leaves the square elsewhere, along both.
                new int[] {x + 2, y}, FieldFixture.tile(one("corner", new int[] {0, 200, 1000, 200, 1000, 4224, -128, 4224, -128, 3000, 0, 3000}))), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Hit inside = shapes.area(latitude(y, 1600), longitude(x, 1), latitude(y, 1600), longitude(x, 1))
                    .at(latitude(y, 1600), longitude(x, 1));
            double unit = 40_075_016.686 * Math.cos(Math.toRadians(latitude(y, 1600))) / WORLD;
            assertEquals(unit, inside.edgeMetres(), 1e-6);
            assertEquals(0.78, inside.edgeMetres(), 0.01);
            FieldShapes.Area corner = shapes.area(latitude(y, 4000), longitude(x + 2, 1), latitude(y, 1600), longitude(x + 2, 1));
            assertEquals(unit, corner.at(latitude(y, 1600), longitude(x + 2, 1)).edgeMetres(), 0.001, "the field's own west side");
            // Below it the field goes on to the west, so the side there is only the tile's cut.
            assertEquals(FieldShapes.REACH, corner.at(latitude(y, 3500), longitude(x + 2, 1)).edgeMetres(), 1e-9);
        }
    }

    /** A field with enough edges to have them sorted into cells answers as looking at every one would. */
    @Test void aLargeFieldsSortedEdgesGiveTheSameDistances(@TempDir Path cache) throws Exception {
        int corners = 600;
        int[] ring = new int[corners * 2];
        for (int i = 0; i < corners; i++) {
            double turn = 2 * Math.PI * i / corners, out = i % 2 == 0 ? 1500 : 1400;
            ring[i * 2] = (int) Math.round(2048 + out * Math.cos(turn));
            ring[i * 2 + 1] = (int) Math.round(2048 + out * Math.sin(turn));
        }
        byte[] file = FieldFixture.archive(tiles(new int[] {X, Y}, FieldFixture.tile(one("star", ring))), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Area area = area(shapes, X, 0, 0, X, 4095, 4095);
            java.util.Random random = new java.util.Random(7);
            int inside = 0;
            for (int i = 0; i < 4000; i++) {
                double latitude = latitude(Y, random.nextDouble() * 4095), longitude = longitude(X, random.nextDouble() * 4095);
                FieldShapes.Hit hit = area.at(latitude, longitude);
                if (!hit.inField()) continue;
                inside++;
                double x = (longitude + 180) / 360 * WORLD - X * 4096.0;
                double y = Mercator.row(Math.toRadians(latitude), WORLD) - Y * 4096.0;
                double best = Double.MAX_VALUE;
                for (int a = 0, b = ring.length - 2; a < ring.length; b = a, a += 2) {
                    best = Math.min(best, java.awt.geom.Line2D.ptSegDist(ring[b], ring[b + 1], ring[a], ring[a + 1], x, y));
                }
                double metres = best * 40_075_016.686 * Math.cos(Math.toRadians(latitude)) / WORLD;
                assertEquals(Math.min(metres, FieldShapes.REACH), hit.edgeMetres(), 1e-6);
            }
            assertTrue(inside > 1000, inside + " points inside");
        }
    }

    /** A damaged tile of long diagonals would list every edge in every cell; it is looked through instead. */
    @Test void longEdgesAreNotSortedIntoCells() throws Exception {
        int[] zigzag = new int[60_000 * 2];
        for (int i = 0; i < 60_000; i++) {
            zigzag[i * 2] = i % 2 == 0 ? i % 97 : 4095 - i % 89;
            zigzag[i * 2 + 1] = i % 2 == 0 ? i % 83 : 4095 - i % 79;
        }
        assertNull(FieldTile.read(FieldFixture.tile(one("long", zigzag))).fields.get(0).cells);
        int[] circle = new int[1000 * 2];
        for (int i = 0; i < 1000; i++) {
            double turn = 2 * Math.PI * i / 1000;
            circle[i * 2] = (int) Math.round(2048 + 1500 * Math.cos(turn));
            circle[i * 2 + 1] = (int) Math.round(2048 + 1500 * Math.sin(turn));
        }
        assertNotNull(FieldTile.read(FieldFixture.tile(one("short", circle))).fields.get(0).cells);
    }

    @Test void aRingThatCrossesItselfIsKept() throws Exception {
        // A bow tie: its two halves are wound opposite ways, so its net area is none.
        FieldTile.Field bow = FieldTile.read(FieldFixture.tile(one("bow", new int[] {100, 100, 300, 300, 300, 100, 100, 300})))
                .fields.get(0);
        assertTrue(bow.contains(120, 200));
        assertFalse(bow.contains(200, 120));
    }

    @Test void theTwoSpellingsOfAPlaceAtTheDateLineAnswerAlike(@TempDir Path cache) throws Exception {
        // A narrow field over the line, so its sides are near enough for the distance to follow the longitude.
        byte[] file = FieldFixture.archive(tiles(
                new int[] {8191, Y}, FieldFixture.tile(one("wrap", box(4090, 1000, 4224, 3000))),
                new int[] {0, Y}, FieldFixture.tile(one("wrap", box(-128, 1000, 6, 3000)))), false);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
            double south = latitude(Y, 2500), north = latitude(Y, 1500), middle = latitude(Y, 2000);
            FieldShapes.Area east = shapes.area(south, 179.99, north, 180.01);
            FieldShapes.Area west = shapes.area(south, -180.01, north, -179.99);
            java.util.Random random = new java.util.Random(180);
            for (int i = 0; i < 1000; i++) {
                double off = random.nextDouble() * 0.00005;
                for (double[] spellings : new double[][] {{180 + off, -180 + off}, {180 - off, -180 - off}}) {
                    FieldShapes.Hit hit = east.at(middle, spellings[0]);
                    assertEquals("wrap", hit.name(), "at " + spellings[0]);
                    assertTrue(hit.edgeMetres() < FieldShapes.REACH);
                    assertEquals(hit, west.at(middle, spellings[1]), "at " + spellings[1]);
                }
            }
            assertEquals(east.at(middle, 180), west.at(middle, -180));
        }
    }

    @Test void aWrongRangeOfTheSameFileIsTriedAgain(@TempDir Path cache) throws Exception {
        // Another total, and another length: each under the file's own tag.
        String[] wrong = {"bytes %1$d-%2$d/999999", "bytes %1$d-%1$d/%3$d"};
        for (int i = 0; i < wrong.length; i++) {
            try (FieldFixture.Server server = new FieldFixture.Server(twoTiles());
                 FieldShapes shapes = open(server, cache.resolve(Integer.toString(i)))) {
                assertFalse(at(shapes, X + 200, 2000, 2000).inField(), "the index is now held");
                server.badRange = wrong[i];
                server.badRanges.set(2);
                int before = server.asked.size();
                assertEquals("30ABC_0_0-7", at(shapes, X, 3500, 2000).name(), wrong[i]);
                assertEquals(3, server.asked.size() - before, "the same piece three times, and no new header");
            }
        }
    }

    @Test void onlyAnotherTotalOnEveryTryMeansTheFileWasReplaced(@TempDir Path cache) throws Exception {
        String[][] mixed = {{"total", "total", "403"}, {"total", "page"}, {"total", "500", "500"}, {"total", "total", "500"},
                {"500", "total", "total"}, {"total", "total", "range"}};
        for (int i = 0; i < mixed.length; i++) {
            String told = String.join(", ", mixed[i]);
            try (FieldFixture.Server server = new FieldFixture.Server(twoTiles());
                 FieldShapes shapes = open(server, cache.resolve(Integer.toString(i)))) {
                assertEquals("30ABC_0_0-7", at(shapes, X, 3500, 2000).name(), "the index and the first tile are now held");
                server.script.addAll(List.of(mixed[i]));
                assertThrows(MissingTerrainException.class, () -> at(shapes, X + 1, 500, 2000), told);
                server.status = 500;
                int asked = server.asked.size();
                assertEquals("30ABC_0_0-7", at(shapes, X, 3500, 2000).name(), "the cached tile still answers: " + told);
                assertEquals(asked, server.asked.size(), told);
                server.status = 0;
                server.script.clear();
                HostBackoff.clear(server.uri);
                assertEquals("30ABC_0_0-7", at(shapes, X + 1, 500, 2000).name(), told);
                assertEquals(1, server.asked.stream().filter(from -> from == 0).count(), "no new header: " + told);
            }
        }
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles()); FieldShapes shapes = open(server, cache.resolve("all"))) {
            assertFalse(at(shapes, X + 200, 2000, 2000).inField());
            server.script.addAll(List.of("total", "total", "total"));
            assertEquals("30ABC_0_0-7", at(shapes, X + 1, 500, 2000).name(), "read again from the header");
            assertEquals(2, server.asked.stream().filter(from -> from == 0).count());
        }
    }

    private static FieldTile ring(int... points) throws IOException { return FieldTile.read(FieldFixture.tile(one("a", points))); }

    @Test void ringsThatCoverNothingAreDropped() throws Exception {
        // Margin rings, beyond one side, round a corner and round three sides: cut, they only run along the sides.
        assertTrue(ring(-50, 100, 0, 100, 0, 300, -50, 300).fields.isEmpty(), "one side");
        assertTrue(ring(-50, 200, 0, 200, 0, 0, 200, 0, 200, -50, -50, -50).fields.isEmpty(), "two sides");
        assertTrue(ring(-50, 200, 0, 200, 0, 0, 4096, 0, 4096, 200, 4146, 200, 4146, -50, -50, -50).fields.isEmpty(), "three sides");
        assertTrue(ring(3900, 4146, 3900, 4096, 4096, 4096, 4096, 3933, 4146, 3933, 4146, 4146).fields.isEmpty(), "the far corner");
        assertTrue(ring(0, 100, 100, 200, 200, 300).fields.isEmpty(), "one slanted line");
        assertTrue(ring(-30, -17, 100, 200, 230, 417).fields.isEmpty(), "one slanted line, cut");
        assertEquals(1, ring(-64, -64, 4160, -64, 4160, 4160, -64, 4160).fields.size(), "the whole tile");
        assertEquals(1, ring(0, 0, 4096, 0, 4096, 4096, 0, 4096).fields.size(), "the whole tile, drawn on its sides");
        assertEquals(1, ring(100, 100, 300, 300, 300, 100, 100, 300).fields.size(), "a bow tie");
    }

    @Test void ringsThatOnlyTouchACornerAreDropped() throws Exception {
        // Cut, each is left a few 1e-16 wide by rounding, round the corner point.
        assertTrue(ring(7, -7, -18, 18, -64, -64).fields.isEmpty());
        assertTrue(ring(-1, 1, 48, -48, -11, -58).fields.isEmpty());
        for (int k = 1; k <= 64; k++) {
            for (int m = 1; m <= 64; m++) assertTrue(ring(k, -k, -m, m, -64, -64).fields.isEmpty(), k + " " + m);
        }
        // A spike with no area coming in from outside.
        assertTrue(ring(-120, -50, -100, -50, 4, 23, 108, 96, 4, 23, -100, -50, -120, -30).fields.isEmpty(), "a spike");
        // Real fields that reach only just past the same corner stay, down to a few 1e-4 of a unit.
        FieldTile.Field thin = ring(-3999, 4000, 1, -1, -64, -64).fields.get(0);
        assertTrue(thin.contains(5e-5, 5e-5));
        assertEquals(1, ring(-126, 127, 128, -129, -129, -129).fields.size());
    }

    @Test void anAreaWiderThanTheWorldIsRefused(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = new FieldFixture.Server(twoTiles());
             FieldShapes shapes = new FieldShapes(server.uri, cache, true, Duration.ofSeconds(5), 0)) {
            assertThrows(IllegalArgumentException.class, () -> shapes.area(-1, -180, 1, 180));
            assertEquals(0, server.asked.size());
        }
    }

    private static FieldFixture.Server normandyServer() throws IOException {
        byte[] stored;
        try (var in = FieldShapesTest.class.getResourceAsStream("/fields/normandy-13-4100-2809.mvt.gz")) {
            stored = in.readAllBytes();
        }
        return new FieldFixture.Server(FieldFixture.archive(Map.of(new int[] {4100, 2809}, stored), true));
    }

    /** The real zoom 13 tile holding 49.1 N, 0.2 E, in Normandy: Fields of The World, 2024, CC BY 4.0. */
    @Test void normandy(@TempDir Path cache) throws Exception {
        try (FieldFixture.Server server = normandyServer(); FieldShapes shapes = open(server, cache)) {
            FieldShapes.Area area = shapes.area(49.095, 0.19, 49.105, 0.21);
            assertEquals(142, area.names().size(), "163 in the tile, less those only in its margin");
            Set<String> met = new HashSet<>();
            int points = 0, inside = 0;
            double nearEdge = 0;
            for (double latitude = 49.095; latitude <= 49.105; latitude += 0.00002) {
                for (double longitude = 0.19; longitude <= 0.21; longitude += 0.00003) {
                    FieldShapes.Hit hit = area.at(latitude, longitude);
                    points++;
                    if (!hit.inField()) continue;
                    inside++;
                    met.add(hit.name());
                    if (hit.edgeMetres() <= 3) nearEdge++;
                }
            }
            assertEquals(16, met.size(), "fields the box meets");
            assertTrue(inside > points / 10 && inside < points * 6 / 10, inside + " of " + points);
            assertTrue(nearEdge > inside / 50.0 && nearEdge < inside / 2.0, "a band along the edges");
            assertTrue(met.iterator().next().matches("\\d\\d[A-Z]{3}_\\d_\\d-\\d+"), "the data's own names");
        }
    }
}
