package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.earthplatform.geography.globe.BuildingHeightMap.Cells;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The heights kept in memory, against a local server and made-up maps. */
class BuildingHeightMapTest {
    private static final double CELL = HeightMapFixture.TOWN_CELL, WEST = HeightMapFixture.TOWN_WEST, NORTH = HeightMapFixture.NORTH;
    @TempDir Path cache;

    private static int height(int column, int row) { return (column * 7 + row * 13) % 3000; }

    private static HeightMapFixture town() throws Exception { return HeightMapFixture.town(BuildingHeightMapTest::height); }

    /** The middle of a cell of the town map. */
    private static double[] place(int column, int row) { return new double[] {NORTH - (row + 0.5) * CELL, WEST + (column + 0.5) * CELL}; }

    /** Asks until everything is there, as a column that is tried again does. */
    private static Cells whole(BuildingHeightMap map, List<double[]> places, int margin) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; System.nanoTime() < end; Thread.sleep(5)) {
            Cells cells = map.cells(places, margin, 0);
            if (cells.whole()) return cells;
            cells.request();
        }
        throw new AssertionError("The heights never came");
    }

    @Test void cellsOfFourSheetsReadAsTheMapHasThem() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            List<double[]> places = List.of(place(500, 500), place(530, 500), place(500, 530), place(530, 530));
            assertFalse(map.cells(places, 3, 0).whole(), "nothing is there at first");
            assertEquals(0, server.requests.get(), "looking does not ask");
            Cells cells = whole(map, places, 3);
            for (int row = 497; row <= 533; row++) for (int column = 497; column <= 533; column++) {
                double[] at = place(column, row);
                assertEquals(column, cells.column(at[1]));
                assertEquals(row, cells.row(at[0]));
                assertEquals(height(column, row), cells.decimetres(column, row));
            }
            assertEquals(CELL / 2, cells.east(500, place(500, 500)[1]), 1e-9);
            assertEquals(CELL / 2, cells.south(500, place(500, 500)[0]), 1e-9);
            assertEquals(place(500, 500)[0], cells.latitude(500), 1e-9);
            assertEquals(BuildingHeightMap.UNREAD, cells.decimetres(1100, 500), "not asked for");
        }
    }

    @Test void aSheetOnDiskComesWithinTheWait() throws Exception {
        try (var server = town()) {
            try (var map = server.map(cache, true)) { whole(map, List.of(place(600, 600)), 3); }
            int before = server.requests.get();
            try (var map = server.map(cache, false)) {
                assertTrue(map.cells(List.of(place(600, 600)), 3, 10_000).whole(), "offline, from disk");
                assertFalse(map.cells(List.of(place(100, 100)), 3, 2_000).whole(), "offline, never saved");
            }
            assertEquals(before, server.requests.get(), "offline asks nobody");
        }
    }

    @Test void neighboursComeInOneDownload() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            whole(map, List.of(place(100, 1100)), 0);
            int before = server.requests.get();
            map.hold();
            map.cells(List.of(place(500, 100), place(530, 100)), 0, 0).request();
            map.release();
            whole(map, List.of(place(500, 100), place(530, 100)), 0);
            assertEquals(1, server.requests.get() - before);
        }
    }

    @Test void nothingIsDownloadedWhileHeld() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            map.hold();
            map.hold();
            assertFalse(map.cells(List.of(place(5, 5)), 0, 200).whole());
            map.release();
            Thread.sleep(100);
            assertEquals(0, server.requests.get(), "one of two still holds");
            map.release();
            whole(map, List.of(place(5, 5)), 0);
        }
    }

    /** Houses near the player stand on theirs, and that ground is made while the far skyline is held back. */
    @Test void whatIsUrgentIsDownloadedDuringAHoldAndNothingElse() throws Exception {
        try (HeightMapFixture server = HeightMapFixture.town((x, y) -> 50); BuildingHeightMap map = server.map(cache, true)) {
            double[] near = {49.9, 10.1}, far = {49.1, 10.9};
            map.hold();
            map.cells(List.of(far), 0, 1);
            Thread.sleep(50);
            assertEquals(0, server.requests.get());
            for (long end = System.nanoTime() + 10_000_000_000L; !map.cells(List.of(near), 0, 50, true).whole(); Thread.sleep(5)) assertTrue(System.nanoTime() < end, "held back");
            map.cells(List.of(far), 0, 1);
            int asked = server.requests.get();
            Thread.sleep(100);
            assertEquals(asked, server.requests.get());
            assertFalse(map.cells(List.of(far), 0, 0).whole());
            map.release();
            awaitReady(map, far);
        }
    }

    @Test void aFailureIsForgottenOnceTheHostAnswers() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            server.down = true;
            assertFalse(map.cells(List.of(place(5, 5)), 0, 2_000).whole());
            awaitRequests(server, 1);
            server.up();
            assertEquals(height(5, 5), whole(map, List.of(place(5, 5)), 0).decimetres(5, 5));
        }
    }

    /** Keeps replies back until told, for a test that looks at what happens meanwhile. */
    private static CountDownLatch blocked(HeightMapFixture server) {
        CountDownLatch reply = new CountDownLatch(1);
        server.before = () -> {
            try { reply.await(20, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        };
        return reply;
    }

    private static void awaitRequests(HeightMapFixture server, int count) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; server.requests.get() < count; Thread.sleep(2))
            assertTrue(System.nanoTime() < end, "never asked");
    }

    @Test void savedSheetsDoNotWaitForDownloadsOrHolds() throws Exception {
        try (var server = town()) {
            try (var map = server.map(cache, true)) { whole(map, List.of(place(600, 600)), 0); }
            try (var map = server.map(cache, true)) {
                int before = server.requests.get();
                CountDownLatch reply = blocked(server);
                assertFalse(map.cells(List.of(place(100, 100)), 0, 5_000).whole());
                awaitRequests(server, before + 1);
                map.hold();
                assertTrue(map.cells(List.of(place(600, 600)), 0, 5_000).whole(), "saved, with a download running and more held back");
                assertEquals(before + 1, server.requests.get());
                map.release();
                reply.countDown();
                whole(map, List.of(place(100, 100)), 0);
            }
        }
    }

    /** A first sheet takes the header, two pieces of table and a tile. */
    @Test void aHoldStopsTheNextTransferAndNoTwoRunTogether() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            // The header comes on its own; the sheet then takes three transfers, and the hold begins during the first of them.
            CountDownLatch reply = new CountDownLatch(1);
            server.before = () -> {
                if (server.requests.get() != 2) return;
                try { reply.await(20, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            };
            for (long end = System.nanoTime() + 20_000_000_000L; server.requests.get() < 2; Thread.sleep(2)) {
                assertTrue(System.nanoTime() < end, "never asked");
                map.cells(List.of(place(5, 5)), 0, 0).request();
            }
            map.hold();
            reply.countDown();
            for (int i = 0; i < 40; i++, Thread.sleep(5)) map.cells(List.of(place(5, 5)), 0, 0).request();
            assertEquals(2, server.requests.get(), "only the one that was on its way");
            map.release();
            whole(map, List.of(place(5, 5), place(600, 5)), 0);
            assertTrue(server.requests.get() >= 4, "header, two pieces of table, a tile");
            assertEquals(1, server.together.get());
        }
    }

    @Test void aServerThatRefusesIsAskedOnceAndThenLeftAlone() throws Exception {
        try (var server = town(); var map = server.map(cache, true, Duration.ofMinutes(1).toNanos())) {
            server.down = true;
            for (int i = 0; i < 40; i++) assertFalse(map.cells(List.of(place(30 * i, 5)), 0, 200).whole());
            awaitRequests(server, 1);
            Thread.sleep(50);
            for (int i = 0; i < 40; i++) assertFalse(map.cells(List.of(place(30 * i, 5)), 0, 200).whole());
            assertEquals(1, server.requests.get());
        }
        // Knowing how the map lies, every sheet asks for itself.
        try (var server = town(); var map = server.map(cache.resolve("two"), true, Duration.ofMinutes(1).toNanos())) {
            whole(map, List.of(place(5, 5)), 0);
            int before = server.requests.get();
            server.down = true;
            for (int round = 0; round < 3; round++) {
                for (int i = 0; i < 3; i++) assertFalse(map.cells(List.of(place(5 + 512 * (i % 2), 600 + 500 * (i / 2))), 0, 200).whole());
                awaitRequests(server, before + 1);
                Thread.sleep(50);
            }
            assertEquals(1, server.requests.get() - before);
        }
    }

    @Test void thePauseGrows() {
        long first = TimeUnit.SECONDS.toNanos(30), hour = TimeUnit.HOURS.toNanos(1);
        List<Long> seconds = List.of(30L, 120L, 480L, 1920L, 3600L, 3600L);
        for (int i = 0; i < seconds.size(); i++)
            assertEquals(seconds.get(i), TimeUnit.NANOSECONDS.toSeconds(BuildingHeightSource.pauseAfter(i + 1, first, 4, hour)));
        assertEquals(hour, BuildingHeightSource.pauseAfter(Integer.MAX_VALUE, first, 4, hour));
    }

    @Test void offlineAnUnsavedSheetIsLookedForOnce() throws Exception {
        try (var server = town()) {
            try (var map = server.map(cache, true)) { whole(map, List.of(place(5, 5)), 0); }
            try (var map = server.map(cache, false)) {
                assertFalse(map.cells(List.of(place(600, 600)), 0, 5_000).whole());
                try (var online = server.map(cache, true)) { whole(online, List.of(place(600, 600)), 0); }
                assertFalse(map.cells(List.of(place(600, 600)), 0, 200).whole(), "not looked for again");
                assertTrue(map.cells(List.of(place(5, 5)), 0, 5_000).whole());
            }
        }
    }

    /** At the scale of DLR's map: its cells are 2.8 arc-seconds. */
    @Test void anAreaIsNeverCutShort() {
        double cell = 2.8 / 3600;
        int last = (int) Math.floor(Math.nextDown(360.0) / cell);
        var grid = new BuildingHeightMap.Grid(-180, 84, cell, cell, 0, last);
        Random random = new Random(7);
        for (int i = 0; i < 20_000; i++) {
            double north = -50 + random.nextDouble() * 130, west = i % 4 == 0 ? 179 + random.nextDouble() * 1.2 : -180 + random.nextDouble() * 360;
            double side = BuildingHeightMap.WIDEST_DEGREES * (i % 2 == 0 ? 1 : random.nextDouble());
            long[] keys = BuildingHeightMap.sheets(grid, List.of(new double[] {north, west}, new double[] {north - side, west + side}), 3);
            assertNotNull(keys, () -> north + ", " + west);
            for (int j = 0; j <= 4; j++) for (int k = 0; k <= 4; k++) {
                long key = (long) (grid.column(west + side * k / 4) >> 9) << 32 | grid.row(north - side * j / 4) >> 9;
                assertTrue(java.util.Arrays.stream(keys).anyMatch(have -> have == key), () -> north + ", " + west);
            }
        }
        assertNull(BuildingHeightMap.sheets(grid, List.of(new double[] {50, 10}, new double[] {48, 12}), 3), "refused, not shortened");
    }

    @Test void tooLargeAnAreaIsNeverWhole() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            whole(map, List.of(place(5, 5)), 0);
            int before = server.requests.get();
            Cells cells = map.cells(List.of(new double[] {50, 5}, new double[] {45, 15}), 3, 1_000);
            assertTrue(cells.tooMany());
            assertFalse(cells.whole());
            assertEquals(before, server.requests.get());
        }
    }

    /** What is missing is known by its number: the map's last, narrow sheet and rows past a pole have no middle to ask by. */
    @Test void theMapsLastSheetAndPlacesPastAPoleAreRead() throws Exception {
        try (var server = new HeightMapFixture(-180, 0.1, 3600, 520, BuildingHeightMapTest::height); var map = server.map(cache, true)) {
            assertEquals(height(3599, 400), whole(map, List.of(new double[] {NORTH - 40.05, 179.95}), 0).decimetres(3599, 400));
            for (double latitude : new double[] {89.99, 90, -89.99, -90}) whole(map, List.of(new double[] {latitude, 20}), 3);
        }
    }

    /** The last sheet of a map of the whole globe is narrower than the others, and the next one is the first. */
    @Test void cellsRunOnAcrossTheDateLine() throws Exception {
        try (var server = new HeightMapFixture(-180, 0.1, 3600, 520, BuildingHeightMapTest::height); var map = server.map(cache, true)) {
            List<double[]> places = List.of(new double[] {10.05, 179.75}, new double[] {10.05, -179.75});
            Cells cells = whole(map, places, 3);
            int row = cells.row(10.05), column = cells.column(179.75);
            for (int i = -3; i <= 8; i++) {
                int expected = Math.floorMod(3597 + i, 3600), beside = cells.beside(column, i);
                assertEquals(expected, beside);
                assertEquals(height(expected, row), cells.decimetres(beside, row), "column " + expected);
            }
            assertEquals(0.05, cells.east(cells.column(-179.75), -179.75), 1e-6);
        }
    }

    @Test void memoryStaysBoundedAndPlacesInUseStay() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            Cells first = whole(map, List.of(place(5, 5)), 0);
            for (int i = 0; i < 70; i++) {
                whole(map, List.of(new double[] {-60 + i % 10 * 6, -170 + i / 10 * 6}), 0);
                assertTrue(map.size() <= 48, "sheets " + map.size());
            }
            assertEquals(height(5, 5), first.decimetres(5, 5), "cells handed out do not change");
            assertFalse(map.cells(List.of(place(5, 5)), 0, 0).whole(), "the oldest went");
        }
    }

    /** A map of 52 sheets, which is more than memory keeps. The last of each row and column are cut off early. */
    private static HeightMapFixture country() throws Exception { return new HeightMapFixture(WEST, CELL, 12 * 512 + 100, 3 * 512 + 100, BuildingHeightMapTest::height); }

    /** A place in each of its sheets. */
    private static List<double[]> all() {
        List<double[]> places = new ArrayList<>();
        for (int row = 0; row < 4; row++) for (int column = 0; column < 13; column++) places.add(place(5 + 512 * column, 5 + 512 * row));
        return places;
    }

    private static void awaitReady(BuildingHeightMap map, double[] place) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; !map.laidOut() || !map.ready(map.needs(List.of(place), 0)); Thread.sleep(2))
            assertTrue(System.nanoTime() < end, "never ready");
    }

    @Test void moreWaitingSheetsThanAreKeptAllBecomeReadyAndStayIt() throws Exception {
        try (var server = country()) {
            for (boolean network : new boolean[] {true, false}) try (var map = server.map(cache, network, 0)) {
                for (double[] place : all()) awaitReady(map, place);
                int asked = server.requests.get();
                for (int i = 0; i < 100; i++) for (double[] place : all()) assertTrue(map.ready(map.needs(List.of(place), 0)), "all at once");
                assertTrue(map.size() <= 48, "sheets " + map.size());
                for (double[] place : all()) assertTrue(map.cells(List.of(place), 0, 10_000).whole());
                assertEquals(asked, server.requests.get());
            }
        }
    }

    /** The folder the source made for this edition of the map. */
    private static Path saved(Path cache) throws Exception {
        try (var files = Files.walk(cache)) { return files.filter(f -> f.endsWith("header.bin")).findFirst().orElseThrow().getParent(); }
    }

    /** Takes away the right to change a folder's files, or skips the test where there is no such thing, and gives the rights it had. */
    private static Set<PosixFilePermission> readOnly(Path folder) throws Exception {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"), "no POSIX permissions");
        var before = Files.getPosixFilePermissions(folder);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
        return before;
    }

    @Test void aSheetThatCannotBeSavedIsNotCountedAsSavedNorFetchedOverAndOver() throws Exception {
        // Within the wait after a sheet that could not be saved, and once that is over.
        for (long retry : new long[] {Duration.ofMinutes(1).toNanos(), 0}) try (var server = country(); var map = server.map(cache.resolve("retry" + retry), true, retry)) {
            awaitReady(map, place(5, 5));
            Path folder = saved(cache.resolve("retry" + retry));
            var before = readOnly(folder);
            try {
                assumeFalse(Files.isWritable(folder), "running with rights that ignore permissions");
                // The cut-off sheets first, so that they are the ones dropped from memory.
                for (double[] place : all().subList(1, 52).reversed()) awaitReady(map, place);
                if (retry == 0) map.hold();
                int asked = server.requests.get(), ready = 0;
                for (int i = 0; i < 50; i++, Thread.sleep(2)) {
                    ready = 0;
                    for (double[] place : all()) if (map.ready(map.needs(List.of(place), 0))) ready++;
                }
                assertTrue(ready <= 49, "only what is in memory, and the one that was saved: " + ready);
                assertEquals(asked, server.requests.get());
            } finally { Files.setPosixFilePermissions(folder, before); }
        }
    }

    /** The file is there all along, so only the source knows that nothing was written to it. */
    @Test void aBadFileThatCannotBeReplacedIsNotDownloadedAtEveryTurn() throws Exception {
        try (var server = country()) {
            try (var map = server.map(cache, true)) { for (double[] place : all()) awaitReady(map, place); }
            Path folder = saved(cache), bad = folder.resolve("tile-0.bin");
            Files.write(bad, new byte[] {1});
            var before = readOnly(folder);
            Files.setPosixFilePermissions(bad, PosixFilePermissions.fromString("r--------"));
            try (var map = server.map(cache, true, Duration.ofMinutes(1).toNanos())) {
                assumeFalse(Files.isWritable(folder), "running with rights that ignore permissions");
                int asked = server.requests.get();
                for (int turn = 0; turn < 4; turn++) for (double[] place : all()) {
                    if (turn == 0) awaitReady(map, place);
                    else map.ready(map.needs(List.of(place), 0));
                    map.cells(List.of(place), 0, 10_000);
                }
                assertFalse(map.ready(map.needs(List.of(place(5, 5)), 0)), "neither in memory nor saved");
                assertEquals(asked + 1, server.requests.get());
                assertArrayEquals(new byte[] {1}, Files.readAllBytes(bad));
            } finally { Files.setPosixFilePermissions(folder, before); }
        }
    }

    @Test void neighboursThatAreWaitedForComeInOneDownload() throws Exception {
        try (var server = country(); var map = server.map(cache, true)) {
            awaitReady(map, place(5, 5));
            for (int row = 0; row < 3; row++) for (int column = 1; column < 11; column += 2) {
                long[] pair = map.needs(List.of(place(512 * column + 500, 512 * row + 5), place(512 * column + 520, 512 * row + 5)), 0);
                assertEquals(2, pair.length);
                int asked = server.requests.get();
                for (long end = System.nanoTime() + 20_000_000_000L; !map.ready(pair); Thread.sleep(2)) assertTrue(System.nanoTime() < end, "never ready");
                assertEquals(1, server.requests.get() - asked, "row " + row + ", column " + column);
            }
        }
    }

    /** A file that is there but can't be read counts as saved until it is looked at, and again once a good one is written. */
    @Test void aSavedSheetThatTurnsOutBadIsFetchedAgain() throws Exception {
        try (var server = country(); var map = server.map(cache, true, 0)) {
            for (double[] place : all()) awaitReady(map, place);
            assertFalse(map.cells(List.of(place(5, 5)), 0, 0).whole(), "dropped from memory");
            try (var files = Files.list(saved(cache))) {
                for (Path file : files.filter(f -> f.getFileName().toString().startsWith("tile-")).toList()) Files.write(file, new byte[] {1});
            }
            int asked = server.requests.get();
            assertEquals(height(5, 5), whole(map, List.of(place(5, 5)), 0).decimetres(5, 5));
            assertEquals(asked + 1, server.requests.get());
            for (double[] place : all()) whole(map, List.of(place), 0);
            asked = server.requests.get();
            for (double[] place : all()) assertTrue(map.ready(map.needs(List.of(place), 0)), "saved again, though memory has not room for all");
            assertEquals(asked, server.requests.get());
        }
    }

    @Test void afterClosingNothingIsWaitedFor() throws Exception {
        try (var server = town()) {
            var map = server.map(cache, true);
            map.hold();
            map.cells(List.of(place(5, 5)), 0, 0).request();
            map.close();
            assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    assertFalse(map.cells(List.of(place(5, 5)), 0, 60_000).whole()));
        }
    }
}
