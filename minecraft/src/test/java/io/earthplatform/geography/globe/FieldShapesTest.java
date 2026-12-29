package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.FieldFixture.box;
import static io.earthplatform.geography.globe.FieldFixture.gzip;
import static io.earthplatform.geography.globe.FieldFixture.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
        return new FieldShapes(server.uri, cache, true, Duration.ofMillis(600), FieldShapes.ZOOM);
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
            try (FieldFixture.Server server = new FieldFixture.Server(twoTiles()); FieldShapes shapes = open(server, folder)) {
                assertFalse(at(shapes, X + 200, 2000, 2000).inField(), "open the file first");
                long kept = files(folder);
                if (failure.equals("timeout")) server.delay = 1500;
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
            try (FieldShapes shapes = open(server, cache)) { assertTrue(at(shapes, X, 3500, 2000).inField()); }
            int before = server.asked.size();
            try (FieldShapes shapes = open(server, cache)) { assertTrue(at(shapes, X, 3500, 2000).inField()); }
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

    /** The real zoom 13 tile holding 49.1 N, 0.2 E, in Normandy: Fields of The World, 2024, CC BY 4.0. */
    @Test void normandy(@TempDir Path cache) throws Exception {
        byte[] stored;
        try (var in = FieldShapesTest.class.getResourceAsStream("/fields/normandy-13-4100-2809.mvt.gz")) {
            stored = in.readAllBytes();
        }
        byte[] file = FieldFixture.archive(Map.of(new int[] {4100, 2809}, stored), true);
        try (FieldFixture.Server server = new FieldFixture.Server(file); FieldShapes shapes = open(server, cache)) {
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
