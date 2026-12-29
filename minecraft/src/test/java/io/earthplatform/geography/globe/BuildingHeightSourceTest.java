package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.HeightFixture.CELL;
import static io.earthplatform.geography.globe.HeightFixture.NORTH;
import static io.earthplatform.geography.globe.HeightFixture.WEST;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The building height reader against a local server and small generated maps. */
class BuildingHeightSourceTest {
    private enum Mode { OK, IGNORES_RANGE, WRONG_LENGTH, SHORT_BODY, ERROR, NOT_FOUND }

    private final HeightFixture fixture = new HeightFixture();
    private final List<long[]> requests = Collections.synchronizedList(new ArrayList<>());
    private volatile byte[] file;
    private volatile Mode mode = Mode.OK;
    private volatile String etag = "\"one\"";
    private HttpServer server;
    private URI uri;
    @TempDir Path cache;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/heights.tif");
        file = fixture.build();
    }

    @AfterEach void stop() {
        server.stop(0);
        HostBackoff.clear(uri);
    }

    private void serve(HttpExchange exchange) throws IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        long from = Long.parseLong(range.substring(6, range.indexOf('-')));
        long to = Long.parseLong(range.substring(range.indexOf('-') + 1));
        requests.add(new long[] {from, to - from + 1});
        Mode now = mode;
        byte[] whole = file;
        exchange.getResponseHeaders().set("ETag", etag);
        try (exchange; OutputStream out = exchange.getResponseBody()) {
            if (now == Mode.ERROR || now == Mode.NOT_FOUND) {
                exchange.sendResponseHeaders(now == Mode.ERROR ? 500 : 404, -1);
                return;
            }
            if (now == Mode.IGNORES_RANGE) {
                exchange.sendResponseHeaders(200, whole.length);
                out.write(whole);
                return;
            }
            if (from >= whole.length) {
                exchange.sendResponseHeaders(416, -1);
                return;
            }
            int last = (int) Math.min(to, whole.length - 1);
            byte[] part = Arrays.copyOfRange(whole, (int) from, last + 1);
            if (now == Mode.WRONG_LENGTH) part = Arrays.copyOf(part, part.length - 1);
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + last + "/" + whole.length);
            exchange.sendResponseHeaders(206, part.length);
            // Promises more than it sends, then hangs up.
            out.write(part, 0, now == Mode.SHORT_BODY ? part.length / 2 : part.length);
        }
    }

    private BuildingHeightSource source(boolean network) throws IOException {
        BuildingHeightSource source = new BuildingHeightSource(uri, "\"one\"", cache, network, 4, 2, Duration.ofSeconds(5));
        source.retryNanos = 0;
        return source;
    }

    /** The middle of a cell. */
    private static double longitude(int x) { return WEST + (x + 0.5) * CELL; }

    private static double latitude(int y) { return NORTH - (y + 0.5) * CELL; }

    private static OptionalDouble cell(BuildingHeightSource source, int x, int y) {
        return source.metres(latitude(y), longitude(x));
    }

    private List<String> cached() throws IOException {
        try (Stream<Path> files = Files.walk(cache)) {
            return files.filter(Files::isRegularFile).map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private Path cachedFile(String name) throws IOException {
        try (Stream<Path> files = Files.walk(cache)) {
            return files.filter(path -> path.getFileName().toString().equals(name)).findFirst().orElseThrow();
        }
    }

    @Test void readsScaledShortsAcrossTileEdges() throws Exception {
        fixture.sample = (x, y) -> x == 3 && y == 3 ? -32767 : x == 4 && y == 3 ? 0 : y * 100 + x;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            for (int[] at : new int[][] {{0, 0}, {15, 15}, {16, 15}, {15, 16}, {16, 16}, {31, 0}, {32, 0}, {39, 23}}) {
                assertEquals((at[1] * 100 + at[0]) * 0.1, cell(source, at[0], at[1]).orElseThrow(), 1e-4, Arrays.toString(at));
            }
            assertEquals(OptionalDouble.empty(), cell(source, 3, 3), "no data");
            assertEquals(OptionalDouble.of(0), cell(source, 4, 3), "a height of nothing is not no data");
            assertEquals(OptionalDouble.empty(), cell(source, 40, 0), "east of the map");
            assertEquals(OptionalDouble.empty(), cell(source, -1, 0), "west of the map");
            assertEquals(OptionalDouble.empty(), cell(source, 0, 24), "south of the map");
            assertEquals(OptionalDouble.empty(), cell(source, 0, -1), "north of the map");
            // Just either side of the line between two tiles.
            assertEquals(1.5, source.metres(latitude(0), WEST + 16 * CELL - 1e-9).orElseThrow(), 1e-4);
            assertEquals(1.6, source.metres(latitude(0), WEST + 16 * CELL + 1e-9).orElseThrow(), 1e-4);
        }
    }

    @Test void asksForSingleTableEntriesAndNeverTheWholeTables() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 20, 20);
            long[] block = fixture.blocks.get(4);
            assertEquals(4, requests.size(), "header, offset, size, tile");
            assertArrayEquals(new long[] {0, 16384}, requests.get(0));
            assertArrayEquals(new long[] {fixture.offsetTable + 4 * 8, 8}, requests.get(1));
            assertArrayEquals(new long[] {fixture.countTable + 4 * 4, 4}, requests.get(2));
            assertArrayEquals(block, requests.get(3));
            cell(source, 21, 21);
            assertEquals(4, requests.size(), "same tile");
            assertEquals(4, source.stats().requests());
        }
    }

    @Test void readsAnAreaAcrossTiles() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            BuildingHeightSource.Heights area = source.area(latitude(17), longitude(14), latitude(15), longitude(17));
            assertEquals(4, area.width());
            assertEquals(3, area.height());
            assertEquals(WEST + 14 * CELL, area.west(), 1e-9);
            assertEquals(NORTH - 15 * CELL, area.north(), 1e-9);
            for (int y = 0; y < 3; y++) {
                for (int x = 0; x < 4; x++) {
                    assertEquals(((15 + y) * 100 + 14 + x) * 0.1, area.cell(x, y), 1e-4);
                    assertEquals(area.cell(x, y), area.at(latitude(15 + y), longitude(14 + x)));
                }
            }
            assertTrue(Float.isNaN(area.at(latitude(0), longitude(14))));
            BuildingHeightSource.Heights edge = source.area(latitude(25), longitude(38), latitude(22), longitude(41));
            assertEquals(3.9, edge.cell(1, 0) - 220, 1e-4);
            assertTrue(Float.isNaN(edge.cell(2, 0)), "beyond the east edge");
            assertTrue(Float.isNaN(edge.cell(0, 2)), "beyond the south edge");
            assertThrows(IllegalArgumentException.class, () -> source.area(0, 0, 30, 30));
        }
    }

    @Test void readsAcrossTheAntimeridian() throws Exception {
        fixture.west = 180 - 20 * CELL;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            BuildingHeightSource.Heights area = source.area(latitude(0), 180 - 2 * CELL + 1e-6, latitude(0), -180 + CELL + 1e-6);
            assertEquals(4, area.width());
            for (int x = 0; x < 4; x++) assertEquals((18 + x) * 0.1, area.cell(x, 0), 1e-4);
            assertEquals(2.0, source.metres(latitude(0), -180 + CELL / 2).orElseThrow(), 1e-4);
        }
    }

    @Test void readsUnsignedBytesFromAClassicTiff() throws Exception {
        fixture.bits = 8;
        fixture.big = false;
        fixture.scale = null;
        fixture.noData = "255";
        fixture.sample = (x, y) -> x == 1 ? 255 : x == 2 ? 0 : 200 + x % 40;
        for (boolean compressed : new boolean[] {true, false}) {
            fixture.lzw = compressed;
            file = fixture.build();
            try (BuildingHeightSource source = new BuildingHeightSource(uri, "\"one\"", null, true, 4, 1, Duration.ofSeconds(5))) {
                assertEquals(OptionalDouble.of(200), cell(source, 0, 0));
                assertEquals(OptionalDouble.of(233), cell(source, 33, 20));
                assertEquals(OptionalDouble.empty(), cell(source, 1, 0));
                assertEquals(OptionalDouble.of(0), cell(source, 2, 0));
            }
        }
    }

    @Test void roundTripsLzwThroughManyCodeWidths() throws Exception {
        byte[] noisy = new byte[200_000];
        new java.util.Random(7).nextBytes(noisy);
        for (int i = 0; i < noisy.length; i += 3) noisy[i] = 0;
        assertArrayEquals(noisy, CogBlocks.lzw(HeightFixture.compress(noisy), noisy.length));
    }

    @Test void aSparseTileIsNoData() throws Exception {
        fixture.sparseLast = true;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            assertEquals(OptionalDouble.empty(), cell(source, 33, 17));
        }
        try (BuildingHeightSource source = source(false)) {
            assertEquals(OptionalDouble.empty(), cell(source, 33, 17));
        }
    }

    @Test void aSecondVisitComesFromTheCacheAndOfflineUsesOnlyIt() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 5, 5);
        }
        int first = requests.size();
        for (boolean network : new boolean[] {true, false}) {
            try (BuildingHeightSource source = source(network)) {
                assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
                assertEquals(2, source.stats().diskHits(), "header and tile");
            }
        }
        assertEquals(first, requests.size());
        try (BuildingHeightSource source = source(false)) {
            assertThrows(MissingTerrainException.class, () -> cell(source, 20, 5), "a tile never read");
        }
        assertEquals(first, requests.size());
    }

    @Test void damagedCacheFilesAreReadAgain() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 5, 5);
        }
        for (String name : new String[] {"header.bin", "tile-0.bin"}) {
            Path path = cachedFile(name);
            byte[] bytes = Files.readAllBytes(path);
            bytes[bytes.length - 3] ^= 1;
            Files.write(path, bytes);
        }
        try (BuildingHeightSource source = source(false)) {
            assertThrows(MissingTerrainException.class, () -> cell(source, 5, 5), "offline, damage is missing");
        }
        try (BuildingHeightSource source = source(true)) {
            assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
        }
        Files.write(cachedFile("tile-0.bin"), new byte[3]);
        try (BuildingHeightSource source = source(true)) {
            assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
        }
    }

    @Test void corruptAndTruncatedDataAreMissingAndNotCached() throws Exception {
        byte[] good = file;
        long[] block = fixture.blocks.get(0);
        // Bytes that are not LZW.
        byte[] corrupt = good.clone();
        Arrays.fill(corrupt, (int) block[0], (int) (block[0] + block[1]), (byte) 0xFF);
        // A file cut in the middle of the first tile.
        byte[] truncated = Arrays.copyOf(good, (int) (block[0] + block[1] / 2));
        // A size table that says something impossible.
        byte[] absurd = good.clone();
        Arrays.fill(absurd, (int) fixture.countTable, (int) fixture.countTable + 4, (byte) 0x7F);
        try (BuildingHeightSource source = source(true)) {
            for (byte[] bad : new byte[][] {corrupt, truncated, absurd}) {
                file = bad;
                assertThrows(MissingTerrainException.class, () -> cell(source, 0, 0));
                assertEquals(List.of("header.bin"), cached());
            }
            file = good;
            assertEquals(OptionalDouble.of(0), cell(source, 0, 0));
            assertEquals(List.of("header.bin", "tile-0.bin"), cached());
        }
    }

    @Test void aBadHeaderIsMissingAndNotCached() throws Exception {
        byte[] good = file;
        try (BuildingHeightSource source = source(true)) {
            for (byte[] bad : new byte[][] {"<html>Sorry</html>".repeat(100).getBytes(), Arrays.copyOf(good, 100), new byte[20000]}) {
                file = bad;
                assertThrows(MissingTerrainException.class, () -> cell(source, 0, 0));
                assertEquals(List.of(), cached());
            }
            file = good;
            assertEquals(OptionalDouble.of(0), cell(source, 0, 0));
        }
    }

    @Test void badResponsesAreMissingAndNotCached() throws Exception {
        for (Mode bad : new Mode[] {Mode.WRONG_LENGTH, Mode.SHORT_BODY, Mode.IGNORES_RANGE, Mode.NOT_FOUND, Mode.ERROR}) {
            mode = bad;
            try (BuildingHeightSource source = source(true)) {
                assertThrows(MissingTerrainException.class, () -> cell(source, 0, 0), bad.name());
                assertThrows(MissingTerrainException.class, () -> source.area(latitude(1), longitude(0), latitude(0), longitude(1)), bad.name());
            }
            assertEquals(List.of(), cached(), bad.name());
            HostBackoff.clear(uri);
        }
        mode = Mode.OK;
        try (BuildingHeightSource source = source(true)) {
            assertEquals(OptionalDouble.of(0), cell(source, 0, 0));
        }
    }

    @Test void anOutageIsMissingButCachedPlacesStillAnswer() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 5, 5);
        }
        server.stop(0);
        try (BuildingHeightSource source = source(true)) {
            assertThrows(MissingTerrainException.class, () -> cell(source, 20, 5));
            assertThrows(MissingTerrainException.class,
                    () -> source.area(latitude(5), longitude(5), latitude(5), longitude(20)), "never a partial area");
            assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
        }
        assertEquals(List.of("header.bin", "tile-0.bin"), cached());
    }

    @Test void aFailedPieceIsLeftAloneForAWhile() throws Exception {
        mode = Mode.NOT_FOUND;
        try (BuildingHeightSource source = source(true)) {
            source.retryNanos = Duration.ofMinutes(1).toNanos();
            for (int i = 0; i < 20; i++) assertThrows(MissingTerrainException.class, () -> cell(source, 0, 0));
            assertEquals(1, requests.size());
        }
    }

    @Test void anotherEditionOfTheFileIsNeverMixedIn() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 0, 0);
            etag = "\"two\"";
            assertThrows(MissingTerrainException.class, () -> cell(source, 20, 0));
        }
        assertEquals(List.of("header.bin", "tile-0.bin"), cached());
    }

    @Test void refusesLayoutsItCannotRead() {
        fixture.bits = 8;
        fixture.scale = "0";
        fixture.noData = "255";
        file = fixture.build();
        assertThrows(MissingTerrainException.class, () -> {
            try (BuildingHeightSource source = source(true)) {
                cell(source, 0, 0);
            }
        });
        assertThrows(IllegalArgumentException.class, () -> {
            try (BuildingHeightSource source = source(true)) {
                source.metres(91, 0);
            }
        });
    }
}
