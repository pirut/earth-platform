package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.OvertureFeatures.Feature;
import java.util.*;
import org.junit.jupiter.api.Test;

import static io.earthplatform.geography.globe.OvertureBuildings.matchDecoded;
import static org.junit.jupiter.api.Assertions.*;

class OvertureBuildingsTest {
    private static int[] box(int x, int y, int size) {
        return new int[]{x,y, x+size,y, x+size,y+size, x,y+size};
    }

    private static int[] hole(int x, int y) {
        return new int[]{x,y, x,y+12, x+12,y+12, x+12,y};
    }

    private static CityTile tile(int height, int base, int[]... rings) {
        CityTile tile = new CityTile();
        tile.buildings.add(new CityTile.Building(List.of(rings), height, base, ""));
        return tile;
    }

    private static Feature feature(String id, int height, int base, int[]... rings) {
        return new Feature(List.of(rings), base, new BuildingDetails(id, "", false, "building", "",
                height, 0, "", "", "hipped", "", "", 0, List.of()));
    }

    @Test void quantizedCornersAcrossBinsAndExtraStraightVerticesKeepOriginalOrdinals() throws Exception {
        // Two OFM polygons share a single MVT feature. Only the second has a counterpart.
        var city = CityTile.read(CityFixture.building(5, box(500, 310, 24), box(127, 191, 24)), true);
        var f = feature("house", 18, 0, new int[]{152,216, 128,216, 128,192, 140,192, 152,192});
        var matched = matchDecoded(city, List.of(f));
        assertEquals(Map.of(1, f.details()), matched);
        assertThrows(UnsupportedOperationException.class, matched::clear);
        assertEquals(5, city.buildings.get(1).height());
        assertArrayEquals(box(127, 191, 24), city.buildings.get(1).rings().getFirst());
    }

    @Test void emptyDetailsStillVetoAnAmbiguousMatchInEitherOrder() {
        int[] ring = box(200, 400, 32);
        var city = tile(5, 0, ring);
        var empty = new Feature(List.of(ring), 0, new BuildingDetails("empty", "", false, "", "",
                0, 0, "", "", "", "", "", 0, List.of("source")));
        var house = feature("house", 18, 0, ring);
        assertTrue(matchDecoded(city, List.of(empty)).isEmpty());
        assertEquals(Map.of(0, house.details()), matchDecoded(city, List.of(house)));
        assertTrue(matchDecoded(city, List.of(empty, house)).isEmpty());
        assertTrue(matchDecoded(city, List.of(house, empty)).isEmpty());
    }

    @Test void anySingleBuildingAttributeKeepsTheMatchAndItsAttribution() {
        int[] ring = box(200, 400, 32);
        var city = tile(5, 0, ring);
        var sources = List.of("source");
        for (var details : List.of(
                new BuildingDetails("id", "parent", false, "", "", 0, 0, "", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", true, "", "", 0, 0, "", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "house", "", 0, 0, "", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "residential", 0, 0, "", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 18, 0, "", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 3, "", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 0, "red", "", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 0, "", "brick", "", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 0, "", "", "hipped", "", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 0, "", "", "", "blue", "", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 0, "", "", "", "", "tile", 0, sources),
                new BuildingDetails("id", "", false, "", "", 0, 0, "", "", "", "", "", 2, sources))) {
            var candidate = new Feature(List.of(ring), 0, details);
            assertEquals(Map.of(0, details), matchDecoded(city, List.of(candidate)));
        }
    }

    @Test void exactDoesNotWinOverANearTieInEitherDirection() {
        var a = box(127, 191, 26);
        var b = box(128, 192, 26);
        var first = feature("first", 12, 0, a);
        var second = feature("second", 12, 0, b);
        var city = tile(12, 0, a);
        assertTrue(matchDecoded(city, List.of(first, second)).isEmpty());
        assertTrue(matchDecoded(city, List.of(second, first)).isEmpty());
        assertTrue(matchDecoded(city, List.of(first, first)).isEmpty());
        city.buildings.addAll(tile(12, 0, b).buildings);
        assertTrue(matchDecoded(city, List.of(first)).isEmpty());
        Collections.reverse(city.buildings);
        assertTrue(matchDecoded(city, List.of(first)).isEmpty());
    }

    @Test void fullBoundaryAndCourtyardsMustMatch() {
        int[] shell = box(200, 200, 80), a = hole(210, 220), b = hole(250, 240);
        var city = tile(15, 0, shell, a, b);
        var reordered = feature("court", 15, 0, shell, hole(251, 240), a);
        assertEquals(Map.of(0, reordered.details()), matchDecoded(city, List.of(reordered)));
        for (var wrong : List.of(feature("filled", 15, 0, shell),
                feature("moved", 15, 0, shell, a, hole(250, 220)),
                feature("multi", 15, 0, shell, a, box(250, 240, 12))))
            assertTrue(matchDecoded(city, List.of(wrong)).isEmpty(), wrong.details().id());

        // Equal bounds, area, perimeter and vertex count, with the notch on opposite walls.
        int[] north = {100,100, 120,100, 120,124, 136,124, 136,100, 160,100, 160,160, 100,160};
        int[] south = {100,100, 160,100, 160,160, 136,160, 136,136, 120,136, 120,160, 100,160};
        assertTrue(matchDecoded(tile(15, 0, north), List.of(feature("wrong", 15, 0, south))).isEmpty());
        var tiny = tile(5, 0, box(400, 500, 3));
        assertTrue(matchDecoded(tiny, List.of(feature("offset", 5, 0, box(401, 500, 3)))).isEmpty());
        assertEquals(1, matchDecoded(tiny, List.of(feature("exact", 5, 0, box(400, 500, 3)))).size());
    }

    @Test void strictInteriorExcludesAllFourBufferBoundariesOnBothSources() {
        for (int[] edge : List.of(box(64, 500, 24), box(500, 64, 24), box(4008, 500, 24), box(500, 4008, 24))) {
            int[] inside = edge.clone();
            for (int i = 0; i < inside.length; i++) inside[i] = Math.clamp(inside[i], 65, 4031);
            var near = feature("near", 5, 0, inside);
            var clipped = feature("clipped", 5, 0, edge);
            assertEquals(1, matchDecoded(tile(5, 0, inside), List.of(near)).size());
            assertTrue(matchDecoded(tile(5, 0, edge), List.of(near)).isEmpty());
            assertTrue(matchDecoded(tile(5, 0, inside), List.of(clipped)).isEmpty());
        }
    }

    @Test void onlyNominalGroundHeightCanDisagree() {
        var ring = box(200, 400, 32);
        var ground = feature("ground", 26, 0, ring);
        var raised = feature("raised", 26, 10, ring);
        assertEquals(Map.of(0, ground.details()), matchDecoded(tile(5, 0, ring), List.of(ground, raised)));
        assertEquals(Map.of(0, raised.details()), matchDecoded(tile(25, 10, ring), List.of(ground, raised)));
        assertTrue(matchDecoded(tile(12, 0, ring), List.of(ground)).isEmpty());
        assertTrue(matchDecoded(tile(26, 0, ring), List.of(raised)).isEmpty());
        assertTrue(matchDecoded(tile(26, 8, ring), List.of(raised)).isEmpty());
        assertTrue(matchDecoded(tile(5, 2, ring), List.of(feature("high", 26, 2, ring))).isEmpty());
        assertTrue(matchDecoded(tile(26, 0, ring), List.of(feature("unknown", 0, 0, ring))).isEmpty());
    }

    @Test void capsRejectWholeCrowdedNeighbourhoodWithoutLosingUnrelatedMatches() {
        var city = tile(18, 0, box(400, 400, 20));
        city.buildings.addAll(tile(18, 0, box(800, 800, 20)).buildings);
        var alone = feature("alone", 18, 0, box(800, 800, 20));
        var peers = new ArrayList<>(List.of(alone, feature("crowded", 18, 0, box(400, 400, 20))));
        for (int i = 0; i < 1000; i++) peers.add(feature("other" + i, 30, 0, box(400, 400, 20)));
        assertEquals(Map.of(1, alone.details()), matchDecoded(city, peers));
        Collections.reverse(peers);
        assertEquals(Map.of(1, alone.details()), matchDecoded(city, peers));
        int[] huge = Arrays.copyOf(box(400, 400, 20), 1024);
        Arrays.fill(huge, 8, huge.length, 400);
        assertTrue(matchDecoded(tile(18, 0, huge), List.of(feature("huge", 18, 0, huge))).isEmpty());
    }

    private static CityTiles.Snapshot snapshot(CityTile tile, Map<Integer, BuildingDetails> details) {
        return new CityTiles.Snapshot("20260101_000000_pt", tile, details);
    }

    private static CitySource.Building one(CitySource source, int x, int z) {
        var buildings = source.query(x, z, 4).buildings();
        assertEquals(1, buildings.size());
        return buildings.getFirst();
    }

    private static void assertOriginal(CitySource.Building before, CitySource.Building after) {
        assertEquals(before.id(), after.id());
        assertEquals(before.height(), after.height());
        assertEquals(before.base(), after.base());
        assertEquals(before.colour(), after.colour());
        assertEquals(before.parent(), after.parent());
        assertEquals(before.architecture(), after.architecture());
        assertEquals(before.rings().size(), after.rings().size());
        for (int i = 0; i < before.rings().size(); i++) assertArrayEquals(before.rings().get(i), after.rings().get(i));
    }

    @Test void sameOrdinalAndArchitectureInHaloMercatorAndDymaxion() {
        var city = tile(5, 0, box(500, 400, 40));
        int[] target = box(200, 400, 40);
        city.buildings.add(new CityTile.Building(List.of(target), 5, 0, "red", 42, false));
        city.uses.put(42L, CitySource.Use.CIVIC);
        var f = feature("hall", 17, 0, target);
        var data = snapshot(city, matchDecoded(city, List.of(f)));
        for (var projection : List.<GlobeProjection>of(MercatorGrid.UNIT, new BteDymaxionProjection(1))) {
            var original = new CitySource((x, y) -> snapshot(city, Map.of()), projection, true, null, true);
            var source = new CitySource((x, y) -> {
                assertEquals(8192, x);
                assertEquals(8192, y);
                return data;
            }, projection, true, null, true);
            var centre = projection.toBlock(MercatorGrid.UNIT.geographic(131, 250));
            int x = (int) centre[0], z = (int) centre[1];
            var hall = one(source, x, z);
            assertEquals(CitySource.Use.CIVIC, hall.architecture().use());
            assertEquals(f.details(), hall.details());
            assertOriginal(one(original, x, z), hall);
            if (projection.isWebMercator()) assertSame(hall, one(source, 148, 250));
        }
    }

    @Test void evenAnIncorrectSnapshotCannotDecorateTheOverlapOrItsHalo() {
        var f = feature("buffered", 5, 0, box(64, 400, 32));
        for (int left : new int[]{64, -64}) {
            var city = tile(5, 0, box(left, 400, 96 - left));
            var data = snapshot(city, Map.of(0, f.details()));
            var source = new CitySource((x, y) -> {
                assertEquals(8192, x, "halo must never read a neighbour");
                return data;
            }, MercatorGrid.UNIT, true, null, true);
            assertNull(one(source, 64, 250).details());
            if (left == 64) assertNull(one(source, 44, 250).details());
        }
    }

    @Test void mixedSnapshotsKeepSeamsBareFromEitherSideAndAfterIndexEviction() throws Exception {
        var west = CityTile.read(CityFixture.building(5,
                new int[]{3936,400, 4160,400, 4160,440, 3936,440}, box(3856, 400, 40)), true);
        var east = CityTile.read(CityFixture.building(5,
                new int[]{-64,400, 160,400, 160,440, -64,440}, box(200, 400, 40)), true);
        var f = feature("house", 20, 0, box(200, 400, 40));
        var eastData = snapshot(east, matchDecoded(east, List.of(f)));
        var westData = snapshot(west, Map.of());
        var empty = snapshot(new CityTile(), Map.of());
        var plain = new CitySource((x, y) -> x == 8191 ? westData : snapshot(east, Map.of()),
                MercatorGrid.UNIT, true, null, true);
        for (int first : new int[]{-1, 1}) {
            List<Integer> reads = new ArrayList<>();
            var source = new CitySource((x, y) -> {
                assertEquals(8192, y);
                reads.add(x);
                return x == 8191 ? westData : x == 8192 ? eastData : empty;
            }, MercatorGrid.UNIT, true, null, true);
            for (int pass = 0; pass < 2; pass++) {
                reads.clear();
                for (int side : new int[]{first, -first}) {
                    var interior = one(source, side * 131, 250);
                    assertEquals(side > 0 ? f.details() : null, interior.details());
                    assertOriginal(one(plain, side * 131, 250), interior);
                    var seam = one(source, side * 48, 250);
                    assertNull(seam.details());
                    assertOriginal(one(plain, side * 48, 250), seam);
                    assertEquals(one(plain, 0, 250).id(), seam.id());
                }
                assertEquals(Set.of(8191, 8192), Set.copyOf(reads));
                if (pass == 0) for (int i = 1; i <= 40; i++)
                    source.query((int) ((i + .5) * MercatorGrid.UNIT.worldWidthBlocks() / CityTiles.SIDE), 250, 4);
            }
        }
    }
}
