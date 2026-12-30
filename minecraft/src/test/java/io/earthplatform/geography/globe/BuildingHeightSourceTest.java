package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.HeightFixture.CELL;
import static io.earthplatform.geography.globe.HeightFixture.NORTH;
import static io.earthplatform.geography.globe.HeightFixture.WEST;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The building height reader against a local server and small generated maps. */
class BuildingHeightSourceTest {
    private enum Mode { OK, IGNORES_RANGE, WRONG_LENGTH, SHORT_BODY, ERROR, NOT_FOUND, NO_ETAG, WEAK_ETAG, IGNORES_RANGE_NO_ETAG, STALL }

    /** Seconds to wait for something that is sure to happen, however busy the machine. */
    private static final int PATIENCE = 120;

    private final HeightFixture fixture = new HeightFixture();
    private final List<long[]> requests = Collections.synchronizedList(new ArrayList<>());
    private volatile byte[] file;
    private volatile Mode mode = Mode.OK;
    private volatile String etag = "\"one\"";
    private volatile LongConsumer hold = from -> {};
    private final CountDownLatch stalled = new CountDownLatch(1), release = new CountDownLatch(1);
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
        release.countDown();
        server.stop(0);
        HostBackoff.clear(uri);
    }

    private void serve(HttpExchange exchange) throws IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        long from = Long.parseLong(range.substring(6, range.indexOf('-')));
        long to = Long.parseLong(range.substring(range.indexOf('-') + 1));
        requests.add(new long[] {from, to - from + 1});
        hold.accept(from);
        Mode now = mode;
        byte[] whole = file;
        if (now == Mode.WEAK_ETAG) exchange.getResponseHeaders().set("ETag", "W/" + etag);
        else if (now != Mode.NO_ETAG && now != Mode.IGNORES_RANGE_NO_ETAG) exchange.getResponseHeaders().set("ETag", etag);
        try (exchange; OutputStream out = exchange.getResponseBody()) {
            if (now == Mode.STALL) {
                stalled.countDown();
                try { release.await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                return;
            }
            if (now == Mode.ERROR || now == Mode.NOT_FOUND) {
                exchange.sendResponseHeaders(now == Mode.ERROR ? 500 : 404, -1);
                return;
            }
            if (now == Mode.IGNORES_RANGE || now == Mode.IGNORES_RANGE_NO_ETAG) {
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

    @Test void asksForAPieceOfEachTableAndThenTheTile() throws Exception {
        fixture.width = 16 * 1100;
        fixture.height = 16;
        fixture.sample = (x, y) -> x % 100;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            // Tile 1030 is in the second piece: entries 1024 to the last, not the whole table.
            cell(source, 1030 * 16, 0);
            assertEquals(4, requests.size(), "header, a piece of each table, tile");
            assertArrayEquals(new long[] {0, 16384}, requests.get(0));
            List<List<Long>> pieces = requests.subList(1, 3).stream().map(r -> List.of(r[0], r[1])).toList();
            assertTrue(pieces.contains(List.of(fixture.offsetTable + 1024 * 8, 76 * 8L)), "offsets");
            assertTrue(pieces.contains(List.of(fixture.countTable + 1024 * 4, 76 * 4L)), "sizes");
            assertArrayEquals(fixture.blocks.get(1030), requests.get(3));
            cell(source, 1031 * 16, 0);
            assertEquals(5, requests.size(), "the piece is kept");
            assertEquals(5, source.stats().requests());
        }
    }

    @Test void neighbouringTilesOfARowComeInOneRange() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            BuildingHeightSource.Heights area = source.area(latitude(20), longitude(0), latitude(0), longitude(39));
            assertEquals(3 + 2, requests.size(), "header, two table pieces, one range for each of two rows");
            for (int y : new int[] {0, 15, 16, 20}) {
                for (int x : new int[] {0, 15, 16, 31, 32, 39}) assertEquals((y * 100 + x) * 0.1, area.cell(x, y), 1e-4);
            }
        }
        int before = requests.size();
        try (BuildingHeightSource source = source(false)) {
            source.area(latitude(20), longitude(0), latitude(0), longitude(39));
        }
        assertEquals(before, requests.size(), "every tile of a range is cached on its own");
    }

    /** Cell lines on a map with DLR's cell size, where rounding used to move a point to the next cell. */
    @Test void aPointIsTheSameCellHoweverItIsAsked() throws Exception {
        fixture.west = -180.0015;
        fixture.cell = 0.0007777777777777778;
        fixture.width = 96;
        fixture.height = 80;
        file = fixture.build();
        double west = fixture.west, size = fixture.cell;
        try (BuildingHeightSource source = source(true)) {
            BuildingHeightSource.Heights one = source.area(NORTH - 70 * size, west + 7.5 * size, NORTH - 3.5 * size, west + 80.5 * size);
            BuildingHeightSource.Heights two = source.area(NORTH - 75 * size, west + 23.5 * size, NORTH - 11.5 * size, west + 90.5 * size);
            for (int i = 24; i < 80; i++) {
                for (int j = 12; j < 70; j++) {
                    double latitude = NORTH - j * size, longitude = west + i * size;
                    float direct = (float) source.metres(latitude, longitude).orElse(Float.NaN);
                    assertEquals(direct, one.at(latitude, longitude), "column " + i + " row " + j);
                    assertEquals(direct, two.at(latitude, longitude), "column " + i + " row " + j);
                }
            }
            for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                assertTrue(Float.isNaN(one.at(bad, west + 30 * size)));
                assertTrue(Float.isNaN(one.at(NORTH - 30 * size, bad)));
            }
        }
    }

    @Test void aLongitudeThatRoundsToAWholeTurnIsTheMapsEdge() throws Exception {
        fixture.sample = (x, y) -> 70;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            assertEquals(7, source.metres(latitude(0), Math.nextDown(WEST)).orElseThrow(), 1e-4);
        }
    }

    /** 360 degrees is not a whole number of cells, as in DLR's file, so cells past the line need their own columns. */
    @Test void anAreaAcrossTheDateLineAgreesWithSinglePoints() throws Exception {
        fixture.west = -180.0015;
        fixture.cell = 0.0107;
        fixture.width = 33646;
        fixture.height = 16;
        fixture.sample = (x, y) -> x % 1000 + 1;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            double latitude = NORTH - 0.02;
            BuildingHeightSource.Heights area = source.area(latitude, 179.8, latitude, -179.8);
            for (int step = 0; step <= 4000; step++) {
                double longitude = 179.8 + step * 0.0001;
                // Cell lines are the test above; this one is about which column lies past the line.
                double cells = (longitude >= 0 ? longitude - 179.9985 + 360 : longitude + 180.0015) / fixture.cell;
                if (Math.abs(cells - Math.rint(cells)) < 1e-6) continue;
                if (longitude >= 180) longitude -= 360;
                assertEquals((float) source.metres(latitude, longitude).orElse(Float.NaN), area.at(latitude, longitude), "at " + longitude);
            }
        }
    }

    @Test void anAreaOverTheWestEdgeOfTheMapHasNoDataBeyondIt() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            BuildingHeightSource.Heights area = source.area(latitude(1), longitude(-2), latitude(1), longitude(1));
            assertEquals(4, area.width());
            assertTrue(Float.isNaN(area.cell(0, 0)) && Float.isNaN(area.cell(1, 0)));
            assertEquals(10.0, area.cell(2, 0), 1e-4);
            assertEquals(10.1, area.at(latitude(1), longitude(1)), 1e-4);
        }
    }

    @Test void aDamagedCacheFileThatCannotBeDeletedDoesNotBlockItsPlace() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 5, 5);
        }
        Path tile = cachedFile("tile-0.bin"), folder = tile.getParent();
        Files.write(tile, new byte[3]);
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"), "no POSIX permissions");
        Set<PosixFilePermission> before = Files.getPosixFilePermissions(folder);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
        try {
            assumeFalse(Files.isWritable(folder), "running with rights that ignore permissions");
            try (BuildingHeightSource source = source(true)) {
                assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
            }
            // The file itself could be written, so it is whole again.
            try (BuildingHeightSource source = source(false)) {
                assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
            }
        } finally {
            Files.setPosixFilePermissions(folder, before);
        }
    }

    @Test void aReplyWithoutAStrongETagIsRefusedOnceAndAskedAgain() throws Exception {
        for (Mode odd : new Mode[] {Mode.NO_ETAG, Mode.WEAK_ETAG, Mode.IGNORES_RANGE_NO_ETAG}) {
            try (BuildingHeightSource source = source(true)) {
                cell(source, 0, 0);
                mode = odd;
                assertThrows(MissingTerrainException.class, () -> cell(source, 0, 16), odd.name());
                mode = Mode.OK;
                assertEquals(160.0, cell(source, 0, 16).orElseThrow(), 1e-4, odd.name());
            }
            try (Stream<Path> files = Files.walk(cache)) {
                for (Path path : files.filter(Files::isRegularFile).toList()) Files.delete(path);
            }
        }
    }

    @Test void anEditionMustBeNamedStrongly() {
        for (String weak : new String[] {null, "", "W/\"one\""}) {
            assertThrows(RuntimeException.class,
                    () -> new BuildingHeightSource(uri, weak, cache, true, 4, 2, Duration.ofSeconds(5)).close(), String.valueOf(weak));
        }
    }

    @Test void tagsThatArePresentButUnreadableAreRefused() throws Exception {
        String item = "<GDALMetadata><Item name=\"SCALE\" role=\"scale\" sample=\"0\">%s</Item></GDALMetadata>";
        fixture.metadata = item.formatted("0.1");
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4, "role before other attributes");
        }
        List<Consumer<HeightFixture>> bad = List.of(
                f -> f.metadata = item.formatted("a tenth"),
                f -> f.metadata = item.formatted("0.1") + " ".repeat(9000),
                f -> f.metadata = "<GDALMetadata><Item role=\"scale\"/></GDALMetadata>",
                f -> f.noData = "none",
                f -> f.noData = "",
                f -> f.noData = "-32767" + " ".repeat(9000),
                f -> f.wideBits = (1L << 32) + 16,
                f -> f.offsetPointer = Long.MAX_VALUE - 4,
                f -> f.modelType = 1,
                // A scale that was cut off, in the text itself or by the tag's count.
                f -> f.metadata = "<GDALMetadata><Item name=\"SCALE\" role=\"sca",
                f -> f.mislabelled.put(42112, new long[] {2, 60}),
                f -> f.mislabelled.put(42113, new long[] {2, 5}),
                f -> f.mislabelled.put(34735, new long[] {3, 8}));
        for (int i = 0; i < bad.size(); i++) {
            HeightFixture broken = new HeightFixture();
            broken.noData = "-32767";
            broken.build();
            bad.get(i).accept(broken);
            // The fixture fills beyond its edges with the no-data number, so build those cases without edges.
            broken.width = 32;
            broken.height = 16;
            file = broken.build();
            Path own = cache.resolve("bad" + i);
            try (BuildingHeightSource source = new BuildingHeightSource(uri, "\"one\"", own, true, 4, 2, Duration.ofSeconds(5))) {
                assertThrows(MissingTerrainException.class, () -> cell(source, 5, 5), "case " + i);
            }
        }
    }

    @Test void aTagThatCannotBeReadIsNotTakenForAnAbsentOne() throws Exception {
        long[][] labels = {{99, 1}, {3, 0}, {3, -1L << 32}, {3, 2}};
        for (int tag : new int[] {259, 277, 317, 339}) {
            for (long[] label : labels) {
                fixture.mislabelled.clear();
                fixture.mislabelled.put(tag, label);
                file = fixture.build();
                try (BuildingHeightSource source = new BuildingHeightSource(uri, "\"one\"", null, true, 4, 2, Duration.ofSeconds(5))) {
                    assertThrows(MissingTerrainException.class, () -> cell(source, 5, 5), tag + " " + Arrays.toString(label));
                }
            }
        }
    }

    @Test void aScaleInSingleQuotesIsRead() throws Exception {
        fixture.metadata = "<GDALMetadata><Item name='SCALE' sample='0' role='scale'>0.1</Item></GDALMetadata>";
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            assertEquals(50.5, cell(source, 5, 5).orElseThrow(), 1e-4);
        }
    }

    @Test void aMapThatStartsEastOfTheAntimeridianIsRefused() throws Exception {
        fixture.west = 180.5;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            assertThrows(MissingTerrainException.class, () -> source.area(latitude(1), 180, latitude(1), 180));
        }
    }

    @Test void wrappingIsSteadyRightBesideTheAntimeridian() {
        for (double edge : new double[] {-540, -180, 180, 540}) {
            double below = edge, above = edge;
            for (int i = 0; i < 4; i++) {
                for (double longitude : new double[] {below, above}) {
                    double once = BuildingHeightSource.wrap(longitude);
                    assertTrue(once >= -180 && once < 180, longitude + " gave " + once);
                    assertEquals(once, BuildingHeightSource.wrap(once), longitude + " twice");
                }
                below = Math.nextDown(below);
                above = Math.nextUp(above);
            }
        }
    }

    @Test void anAreaAndASinglePointAgreeRightBesideTheAntimeridian() throws Exception {
        fixture.west = -180.0015;
        fixture.cell = 0.0107;
        fixture.width = 33646;
        fixture.height = 16;
        fixture.sample = (x, y) -> x % 1000 + 1;
        file = fixture.build();
        double below = Math.nextDown(180.0), above = Math.nextUp(-180.0);
        double[] beside = {180, -180, below, Math.nextDown(below), Math.nextUp(180.0), above, Math.nextDown(-180.0)};
        try (BuildingHeightSource source = source(true)) {
            double latitude = NORTH - 0.02;
            BuildingHeightSource.Heights across = source.area(latitude, 179.8, latitude, -179.8);
            for (double longitude : beside) {
                float point = (float) source.metres(latitude, longitude).orElse(Float.NaN);
                assertEquals(point, across.at(latitude, longitude), "across, at " + longitude);
                assertEquals(point, source.area(latitude, longitude, latitude, longitude).at(latitude, longitude), "alone, at " + longitude);
            }
        }
    }

    @Test void oneDamagedTileDoesNotPutItsNeighboursOnTheWait() throws Exception {
        long[] block = fixture.blocks.get(1);
        byte[] damaged = file.clone();
        Arrays.fill(damaged, (int) block[0], (int) (block[0] + block[1]), (byte) 0xFF);
        file = damaged;
        try (BuildingHeightSource source = source(true)) {
            source.retryNanos = Duration.ofMinutes(1).toNanos();
            assertThrows(MissingTerrainException.class,
                    () -> source.area(latitude(0), longitude(0), latitude(0), longitude(39)), "never a partial area");
            assertEquals(List.of("header.bin", "tile-0.bin", "tile-2.bin"), cached());
            int before = requests.size();
            assertEquals(0.5, cell(source, 5, 0).orElseThrow(), 1e-4);
            assertEquals(3.5, cell(source, 35, 0).orElseThrow(), 1e-4);
            assertThrows(MissingTerrainException.class, () -> cell(source, 20, 0), "the damaged one waits");
            assertEquals(before, requests.size());
        }
    }

    @Test void aSavedTileIsReadWhileItsDownloadWaits() throws Exception {
        try (BuildingHeightSource waiting = source(true)) {
            waiting.retryNanos = Duration.ofMinutes(1).toNanos();
            cell(waiting, 5, 5);
            mode = Mode.NOT_FOUND;
            assertThrows(MissingTerrainException.class, () -> cell(waiting, 20, 5));
            mode = Mode.OK;
            try (BuildingHeightSource other = source(true)) {
                cell(other, 20, 5);
            }
            int before = requests.size();
            assertEquals(52.0, cell(waiting, 20, 5).orElseThrow(), 1e-4);
            assertEquals(52.0, waiting.area(latitude(5), longitude(20), latitude(5), longitude(20)).cell(0, 0), 1e-4);
            assertEquals(before, requests.size());
        }
    }

    /** B loads a table piece, A wants a tile and joins that load, C waits on A's tile, and A is interrupted. */
    @Test void interruptingACallerThatWaitsForATableDoesNotFailThoseWaitingOnIt() throws Exception {
        for (boolean areaForA : new boolean[] {false, true}) {
            for (boolean areaForC : new boolean[] {false, true}) {
                CountDownLatch asked = new CountDownLatch(1), reply = new CountDownLatch(1);
                // The table's reply is held until everyone waits, so on a busy machine the request must not time out first.
                try (BuildingHeightSource source = new BuildingHeightSource(uri, "\"one\"", null, true, 4, 2, Duration.ofSeconds(PATIENCE))) {
                    hold = from -> {
                        if (from != fixture.offsetTable) return;
                        asked.countDown();
                        try { reply.await(); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    };
                    CompletableFuture<Float> a = new CompletableFuture<>(), b = new CompletableFuture<>(), c = new CompletableFuture<>();
                    start(b, () -> read(source, 0, false));
                    assertTrue(asked.await(PATIENCE, TimeUnit.SECONDS));
                    Thread waitsForTable = start(a, () -> read(source, 16, areaForA));
                    awaitJoined(source, 1);
                    start(c, () -> read(source, 17, areaForC));
                    awaitJoined(source, 2);
                    waitsForTable.interrupt();
                    assertThrows(ExecutionException.class, () -> a.get(PATIENCE, TimeUnit.SECONDS));
                    reply.countDown();
                    String how = "A by area " + areaForA + ", C by area " + areaForC;
                    assertEquals(0f, b.get(PATIENCE, TimeUnit.SECONDS), 1e-4, how);
                    assertEquals(1.7f, c.get(PATIENCE, TimeUnit.SECONDS), 1e-4, how);
                } finally {
                    reply.countDown();
                    hold = from -> {};
                }
            }
        }
    }

    private static float read(BuildingHeightSource source, int x, boolean area) {
        return area ? source.area(latitude(0), longitude(x), latitude(0), longitude(x)).cell(0, 0)
                : (float) cell(source, x, 0).orElseThrow();
    }

    private static Thread start(CompletableFuture<Float> result, Supplier<Float> work) {
        return Thread.ofPlatform().start(() -> {
            try { result.complete(work.get()); }
            catch (Throwable failed) { result.completeExceptionally(failed); }
        });
    }

    /** Returns once this many callers wait for something another one is reading. An area waits on threads of its own. */
    private static void awaitJoined(BuildingHeightSource source, int callers) throws InterruptedException {
        for (long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(PATIENCE); source.joined() < callers; Thread.sleep(5))
            assertTrue(System.nanoTime() < end, source.joined() + " of " + callers + " wait");
    }

    @Test void aMapExactlyOneTurnWideHasOneLastColumn() throws Exception {
        fixture.west = -180;
        fixture.width = 36000;
        fixture.height = 16;
        fixture.sample = (x, y) -> x % 1000 + 1;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            double latitude = NORTH - 0.005, last = Math.nextDown(180.0);
            assertEquals(100.0, source.metres(latitude, last).orElseThrow(), 1e-4);
            assertEquals(100.0, source.area(latitude, 179.9, latitude, -179.9).at(latitude, last), 1e-4);
            assertEquals(100.0, source.area(latitude, last, latitude, last).at(latitude, last), 1e-4);
        }
    }

    @Test void deeplyNestedMetadataIsRefusedOnASmallStack() throws Exception {
        fixture.metadata = "<GDALMetadata><Item role=\"scale\">" + "<a>".repeat(1150) + "1" + "</a>".repeat(1150)
                + "</Item></GDALMetadata>";
        file = fixture.build();
        CompletableFuture<Void> done = new CompletableFuture<>();
        try (BuildingHeightSource source = source(true)) {
            new Thread(null, () -> {
                try {
                    cell(source, 5, 5);
                    done.completeExceptionally(new AssertionError("read"));
                } catch (MissingTerrainException refused) {
                    if (refused.getMessage().contains("Unreadable height scale")) done.complete(null);
                    else done.completeExceptionally(refused);
                } catch (Throwable other) {
                    done.completeExceptionally(other);
                }
            }, "small stack", 256 * 1024).start();
            done.get(20, TimeUnit.SECONDS);
        }
    }

    @Test void closingDuringAReadStopsItWithoutBlamingTheHost() throws Exception {
        BuildingHeightSource source = source(true);
        cell(source, 0, 0);
        mode = Mode.STALL;
        CompletableFuture<Void> reading = CompletableFuture.runAsync(() -> cell(source, 0, 16));
        assertTrue(stalled.await(5, TimeUnit.SECONDS));
        int before = requests.size();
        source.close();
        assertThrows(ExecutionException.class, () -> reading.get(10, TimeUnit.SECONDS));
        assertEquals(before, requests.size(), "not asked again");
        assertFalse(HostBackoff.isDown(uri));
    }

    @Test void tellsACertificateRefusalFromOtherFailures() {
        assertTrue(BuildingHeightSource.certificateFailure("javax.net.ssl.SSLHandshakeException: PKIX path building failed"));
        assertFalse(BuildingHeightSource.certificateFailure("java.net.ConnectException"));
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

    @Test void anEntryOfNothingIsUnreadableNotNoData() throws Exception {
        fixture.sparseLast = true;
        file = fixture.build();
        try (BuildingHeightSource source = source(true)) {
            assertThrows(MissingTerrainException.class, () -> cell(source, 33, 17));
            assertEquals(List.of("header.bin"), cached());
            assertEquals(OptionalDouble.of(0), cell(source, 0, 0), "the others still read");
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
        for (String name : new String[] {"header.bin", "index-0.bin", "tile-0.bin"}) {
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
            assertEquals(List.of("header.bin", "index-0.bin", "tile-0.bin"), cached());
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
        assertEquals(List.of("header.bin", "index-0.bin", "tile-0.bin"), cached());
    }

    @Test void aFailedPieceIsLeftAloneForAWhile() throws Exception {
        mode = Mode.NOT_FOUND;
        try (BuildingHeightSource source = source(true)) {
            source.retryNanos = Duration.ofMinutes(1).toNanos();
            for (int i = 0; i < 20; i++) assertThrows(MissingTerrainException.class, () -> cell(source, 0, 0));
            assertEquals(1, requests.size());
        }
    }

    @Test void aServerThatRefusesAPieceOfTheTableIsAskedOnce() throws Exception {
        try (BuildingHeightSource source = source(true)) { cell(source, 0, 0); }
        Files.delete(cachedFile("index-0.bin"));
        Files.delete(cachedFile("tile-0.bin"));
        requests.clear();
        mode = Mode.NOT_FOUND;
        try (BuildingHeightSource source = source(true)) {
            source.retryNanos = TimeUnit.SECONDS.toNanos(30);
            assertThrows(MissingTerrainException.class, () -> cell(source, 0, 0));
            assertEquals(1, requests.size());
            long pause = TimeUnit.NANOSECONDS.toSeconds(source.pause());
            assertTrue(pause > 0 && pause <= 30, "the first pause, not the second: " + pause);
        }
    }

    @Test void anotherEditionOfTheFileIsNeverMixedIn() throws Exception {
        try (BuildingHeightSource source = source(true)) {
            cell(source, 0, 0);
            etag = "\"two\"";
            assertThrows(MissingTerrainException.class, () -> cell(source, 20, 0));
        }
        assertEquals(List.of("header.bin", "index-0.bin", "tile-0.bin"), cached());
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
