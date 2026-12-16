package io.earthplatform.geography.globe;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityLandmarkRoofTest {
    // Make one block equal one tile unit. The two core queries each read just one index.
    private static final MercatorGrid GRID = new MercatorGrid(2 * Math.PI * MercatorGrid.RADIUS
            / (CityTiles.SIDE * (double) CityTile.EXTENT));
    private static final int SOUTH = 36, NORTH = -38;
    private static final int[] WHOLE = rect(336, -48, 464, 80);
    private static final int[] CUT = rect(336, 4048, 464, 4160);
    private static final BuildingDetails PYRAMID = details("pyramidal", 69);
    private static final BuildingDetails DOME = details("dome", 24);

    @Test void namedPyramidKeepsOnlyItsRoofFromEitherSide() {
        var roof = new CitySource.LandmarkRoof("pyramidal", 69);
        checkBothOrders(pyramid(), roof);
        var labelledCopy = pyramid();
        labelledCopy.north.buildings.set(0, part(7, true, CUT));
        checkBothOrders(labelledCopy, roof);
    }

    @Test void unlabelledClipFindsTheDomeInItsNeighboursOwnOrdinal() {
        var tiles = dome();
        assertNull(tiles.north.structures(8191).get(tiles.north.buildings.getFirst()));
        assertEquals(CitySource.Use.DOME, tiles.south.structures(8192).get(tiles.south.buildings.get(2)).use());
        checkBothOrders(tiles, new CitySource.LandmarkRoof("dome", 24));
    }

    private static void checkBothOrders(Tiles tiles, CitySource.LandmarkRoof roof) {
        for (int first : new int[]{NORTH, SOUTH}) {
            var control = tiles.withoutDetails();
            var baseline = control.source(true);
            var source = tiles.source(true);
            int before = tiles.reads;
            for (int z : new int[]{first, first == NORTH ? SOUTH : NORTH, first}) {
                var expected = building(baseline, 400, z);
                var actual = building(source, 400, z);
                assertEquals(control.reads, tiles.reads - before, "roof evidence must not trigger extra tile reads");
                assertNull(expected.shape().landmarkRoof());
                assertEquals(expected.id(), actual.id());
                assertArrayEquals(expected.rings().getFirst(), actual.rings().getFirst());
                assertEquals(new CitySource.BuildingShape(7, expected.shape().pyramid(),
                        true, expected.architecture(), null, roof), actual.shape());
                assertNull(actual.details());
                int reads = tiles.reads;
                assertSame(actual, building(source, 400, z));
                assertEquals(reads, tiles.reads);
            }
        }
    }

    @Test void restrictedJoinsCannotPopulateOrReuseTheCoreRoof() {
        for (var tiles : List.of(pyramid(), dome())) {
            var source = tiles.source(true);
            var partial = building(source, 470, NORTH);
            assertEquals(1, tiles.reads, "the halo alone must not read the other tile");
            assertFalse(partial.shape().complete());
            assertNull(partial.shape().landmarkRoof());
            for (int i = 0; i < 2; i++) {
                var halo = building(source, 470, -4);
                assertTrue(halo.shape().complete());
                assertNull(halo.shape().landmarkRoof());
                assertNull(halo.details());
                assertNotNull(building(source, 400, NORTH).shape().landmarkRoof());
            }
        }
    }

    @Test void mismatchedOrMissingCounterpartCannotCertifyAnUncutPyramid() {
        for (var copy : List.of(
                part(8, false, CUT),
                part(7, false, rect(336, 4048, 460, 4160)),
                part(7, false, rect(336, 4048, 464, 4159)),
                new CityTile.Building(List.of(CUT), 70, 0, "blue", 7, false),
                new CityTile.Building(List.of(CUT), 71, 0, "red", 7, false),
                new CityTile.Building(List.of(CUT), 70, 2, "red", 7, false))) {
            var tiles = pyramid();
            tiles.north.buildings.set(0, copy);
            assertNoRoof(tiles.source(true), SOUTH);
        }
        var tiles = pyramid();
        tiles.edition = "different";
        rejectBoth(tiles);
        tiles.north.buildings.clear();
        assertNoRoof(tiles.source(true), SOUTH);
    }

    @Test void anExtraOverlappingFragmentOrRecordVetoesTheRoof() {
        var three = pyramid();
        three.north.buildings.add(part(7, false, rect(350, 4048, 440, 4160)));
        rejectBoth(three);
        for (var tiles : List.of(pyramid(), dome())) {
            tiles.northDetails = Map.of(0, PYRAMID);
            rejectBoth(tiles);
        }
    }

    @Test void neitherAnOrdinaryLotNorAClipCanSupplyTheOwnersRole() {
        var ordinary = pyramid();
        ordinary.south.buildings.set(0, part(7, false, WHOLE));
        rejectBoth(ordinary);
        ordinary.north.buildings.set(0, part(7, true, CUT));
        rejectBoth(ordinary);
        var mixed = pyramid();
        mixed.south.buildings.set(0, part(7, false, WHOLE));
        mixed.north.buildings.set(0, part(8, false, CUT));
        rejectBoth(mixed);
        assertEquals(0, building(mixed.source(true), 400, NORTH).shape().sourceId());
        var zero = pyramid();
        zero.south.buildings.set(0, part(0, true, WHOLE));
        zero.north.buildings.set(0, part(0, false, CUT));
        rejectBoth(zero);
        var conflict = dome();
        var clip = conflict.north.buildings.getFirst();
        conflict.north.buildings.set(0, new CityTile.Building(clip.rings(), 70, 40, "red", 7, true));
        rejectBoth(conflict);
    }

    @Test void invalidOwnerRecordsAndLegacyWorldsKeepTheirOldShapes() {
        var tiles = pyramid();
        for (var invalid : List.of(DOME, details("pyramidal", 68), details("flat", 70))) {
            tiles.southDetails = Map.of(0, invalid);
            rejectBoth(tiles);
        }
        var noCrossing = dome();
        noCrossing.south.uses.clear();
        rejectBoth(noCrossing);
        for (var fixture : List.of(pyramid(), dome())) {
            assertNoRoof(fixture.source(false), SOUTH);
            assertNoRoof(fixture.source(false), NORTH);
        }
    }

    @Test void dymaxionKeepsTheUnmeasuredPyramid() {
        var grid = new BteDymaxionProjection(1);
        var source = new CitySource(pyramid(), grid, true, null, true, true);
        var centre = grid.toBlock(GRID.geographic(400, SOUTH));
        var b = building(source, (int)centre[0], (int)centre[1]);
        assertEquals(new CitySource.BuildingShape(7, true, true), b.shape());
    }

    @Test void interiorDetailsStillUseTheGeneralAccessor() {
        var tiles = new Tiles();
        tiles.south.buildings.add(part(7, true, rect(336, 120, 464, 248)));
        tiles.southDetails = Map.of(0, PYRAMID);
        var b = building(tiles.source(true), 400, 150);
        assertEquals(PYRAMID, b.details());
        assertNull(b.shape().landmarkRoof());
    }

    private static void rejectBoth(Tiles tiles) {
        var source = tiles.source(true);
        assertNoRoof(source, SOUTH);
        assertNoRoof(source, NORTH);
    }

    private static void assertNoRoof(CitySource source, int z) {
        var b = building(source, 400, z);
        assertNull(b.details());
        if (b.shape() != null) assertNull(b.shape().landmarkRoof());
    }

    private static CitySource.Building building(CitySource source, int x, int z) {
        var buildings = source.query(x, z, 8).buildings().stream().filter(b -> b.height() == 70).toList();
        assertEquals(1, buildings.size());
        return buildings.getFirst();
    }

    private static Tiles pyramid() {
        var tiles = new Tiles();
        tiles.south.buildings.add(part(7, true, WHOLE));
        tiles.north.buildings.add(part(7, false, CUT));
        tiles.southDetails = Map.of(0, PYRAMID);
        return tiles;
    }

    private static Tiles dome() {
        var tiles = new Tiles();
        int[] round = {400,-48, 445,-29, 464,16, 445,61, 400,80, 355,61, 336,16, 355,-29};
        int[] top = {400,4, 408,8, 412,16, 408,24, 400,28, 392,24, 388,16, 392,8};
        int[] clip = {400,4048, 445,4067, 464,4112, 445,4157, 438,4160, 362,4160, 355,4157, 336,4112, 355,4067};
        tiles.south.uses.put(1L, CitySource.Use.WORSHIP);
        tiles.south.buildings.add(new CityTile.Building(List.of(rect(260, -60, 540, 180)), 20, 0, "", 1, false));
        tiles.south.buildings.add(new CityTile.Building(List.of(round), 40, 20, "", 2, false));
        tiles.south.buildings.add(new CityTile.Building(List.of(round), 70, 40, "red", 7, false));
        tiles.south.buildings.add(new CityTile.Building(List.of(top), 80, 70, "", 3, false));
        tiles.north.buildings.add(new CityTile.Building(List.of(clip), 70, 40, "red", 7, false));
        tiles.southDetails = Map.of(2, DOME);
        return tiles;
    }

    private static class Tiles implements CitySource.Snapshots {
        final CityTile south = new CityTile(), north = new CityTile();
        Map<Integer, BuildingDetails> southDetails = Map.of(), northDetails = Map.of();
        String edition = "same";
        int reads;

        Tiles withoutDetails() {
            var copy = new Tiles();
            copy.south.buildings.addAll(south.buildings);
            copy.south.uses.putAll(south.uses);
            copy.north.buildings.addAll(north.buildings);
            return copy;
        }

        CitySource source(boolean v5) {
            return new CitySource(this, GRID, true, null, true, v5);
        }

        @Override public CityTiles.Snapshot at(int x, int y) {
            reads++;
            assertEquals(8192, x);
            assertTrue(y == 8191 || y == 8192);
            return y == 8192 ? new CityTiles.Snapshot("same", south, southDetails)
                    : new CityTiles.Snapshot(edition, north, northDetails);
        }
    }

    private static CityTile.Building part(long id, boolean pyramid, int[] ring) {
        return new CityTile.Building(List.of(ring), 70, 0, "red", id, pyramid);
    }

    private static int[] rect(int x, int y, int u, int v) {
        return new int[]{x,y, u,y, u,v, x,v};
    }

    private static BuildingDetails details(String shape, int rise) {
        return new BuildingDetails("owner", "", false, "monument", "", 70, 3, "blue", "stone",
                shape, "green", "metal", rise, List.of());
    }
}
