package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.BuildingHeightMap.Cells;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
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

    @Test void aFailureIsForgottenOnceTheHostAnswers() throws Exception {
        try (var server = town(); var map = server.map(cache, true)) {
            server.down = true;
            assertFalse(map.cells(List.of(place(5, 5)), 0, 2_000).whole());
            assertTrue(server.requests.get() > 0);
            server.up();
            assertEquals(height(5, 5), whole(map, List.of(place(5, 5)), 0).decimetres(5, 5));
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
