package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CityShopPointTest {
    private static final Map<String, Object> CAFE = Map.of("class", "cafe", "subclass", "cafe");
    private static final int[] LOT = rect(100, 100, 120, 120);

    private static int[] rect(int x, int z, int right, int bottom) {
        return new int[]{x,z, right,z, right,bottom, x,bottom};
    }

    private static CityTile tile(Mvt.LayerBuilder layer) throws Exception {
        return CityTile.read(layer.build(), true, true);
    }

    private static Mvt.LayerBuilder lot() {
        return new Mvt().layer("building").polygon(7, Map.of(), LOT);
    }

    private static CitySource source(CityTile tile, Map<Integer, BuildingDetails> details, boolean v5) {
        return new CitySource((x, y) -> new CityTiles.Snapshot("edition", tile, details),
                MercatorGrid.UNIT, true, null, true, v5);
    }

    private static CitySource.Building building(CityTile tile) {
        return source(tile, Map.of(), true).query(65, 65, 2).buildings().getFirst();
    }

    private static boolean accepts(Map<String, Object> tags) throws Exception {
        return building(tile(lot().layer("poi").point(1, tags, 110, 110))).shape().shopfront();
    }

    @Test void onlyKnownPairsWithUnambiguousGroundTags() throws Exception {
        for (String kind : List.of("restaurant", "cafe", "fast_food", "bakery", "ice_cream", "hairdresser"))
            assertTrue(accepts(Map.of("class", kind, "subclass", kind)), kind);
        for (String sub : List.of("convenience", "florist"))
            assertTrue(accepts(Map.of("class", "shop", "subclass", sub)));
        for (var tags : List.<Map<String, Object>>of(Map.of(), Map.of("name", "Cafe"), Map.of("class", "shop"),
                Map.of("class", "cafe"), Map.of("class", "shop", "subclass", "bakery"),
                Map.of("class", "cafe", "subclass", "restaurant"), Map.of("class", "Cafe", "subclass", "cafe")))
            assertFalse(accepts(tags), tags.toString());

        for (String key : List.of("floor", "level", "layer")) {
            for (Object value : List.of(0, "0", 1, -1, "", "0.0", "00", " 0", "-1", "0;1", "G", "unknown")) {
                var tags = new HashMap<>(CAFE);
                tags.put(key, value);
                assertEquals(value.equals(0) || value.equals("0"), accepts(tags), tags.toString());
            }
        }
        for (String key : List.of("indoor", "brunnel", "tunnel", "covered", "underground", "location")) {
            var tags = new HashMap<>(CAFE);
            tags.put(key, key.equals("location") ? "surface" : "no");
            assertTrue(accepts(tags));
            for (Object value : List.of("tunnel", "underground", "yes", 1, "unknown", "")) {
                tags.put(key, value);
                assertFalse(accepts(tags), tags.toString());
            }
        }
    }

    @Test void fractionalAndRepeatedTagsCannotRoundOrOverwriteTheirWayToZero() throws Exception {
        // Encode doubles and duplicate dictionary references directly, beyond the map-based fixture.
        for (double level : new double[]{0, .1, -.1, Double.NaN}) for (boolean repeat : List.of(false, true)) {
            var value = new Mvt.Msg().number(25);
            for (int i = 0; i < 64; i += 8) value.write((int) (Double.doubleToLongBits(level) >>> i));
            var tags = new Mvt.Msg().number(0).number(0).number(1).number(0).number(2).number(1);
            if (repeat) tags.number(2).number(1);
            var feature = new Mvt.Msg().field(18, tags).number(24).number(1)
                    .field(34, new Mvt.Msg().number(9).delta(110).delta(110));
            var poi = new Mvt.Msg().text(10, "poi").field(18, feature)
                    .text(26, "class").text(26, "subclass").text(26, "level")
                    .field(34, new Mvt.Msg().text(10, "cafe")).field(34, value);
            var bytes = new Mvt.Msg().field(26, lot().encode()).field(26, poi).toByteArray();
            assertEquals(level == 0 && !repeat, building(CityTile.read(bytes, true, true)).shape().shopfront());
        }
    }

    @Test void booleanFalseAndConflictingDictionaryValuesAreNotNumericFloors() throws Exception {
        for (var value : List.of(new Mvt.Msg().number(56).number(0),
                new Mvt.Msg().number(40).number(0).number(40).number(1))) {
            var feature = new Mvt.Msg().field(18, new byte[]{0,0, 1,0, 2,1}).number(24).number(1)
                    .field(34, new Mvt.Msg().number(9).delta(110).delta(110));
            var poi = new Mvt.Msg().text(10, "poi").field(18, feature)
                    .text(26, "class").text(26, "subclass").text(26, "level")
                    .field(34, new Mvt.Msg().text(10, "cafe")).field(34, value);
            var bytes = new Mvt.Msg().field(26, lot().encode()).field(26, poi).toByteArray();
            assertTrue(CityTile.read(bytes, true, true).shops.isEmpty());
        }
    }

    @Test void pointBelongsToOneOriginalRingEvenWithSharedIdsAndReorderedFeatures() throws Exception {
        for (boolean first : List.of(true, false)) for (int pointId : List.of(0, 7, 23)) {
            var mvt = new Mvt();
            var poi = first ? mvt.layer("poi") : null;
            int[] other = rect(200, 100, 220, 120);
            var lots = mvt.layer("building").polygon(7, Map.of(), first ? LOT : other, first ? other : LOT);
            if (!first) poi = lots.layer("poi");
            poi.point(pointId, CAFE, 110, 110);
            var bytes = mvt.build();
            var tile = CityTile.read(bytes, true, true);
            assertTrue(tile.matches.isEmpty() && tile.uses.isEmpty() && tile.structures(8192).isEmpty());
            assertEquals(1, tile.shops.size());
            var b = tile.buildings.get(first ? 0 : 1);
            assertEquals(new CityPoints.Shop(110, 110), tile.shops.get(b));
            var equal = new CityTile.Building(b.rings(), b.height(), b.base(), b.colour(), b.sourceId(), b.pyramid());
            assertEquals(b, equal);
            assertNull(tile.shops.get(equal));
            assertTrue(CityTile.read(bytes, true).shops.isEmpty());
            assertFalse(source(tile, Map.of(), false).query(65, 65, 2).buildings().getFirst().shape().shopfront());
            var src = source(tile, Map.of(), true);
            var core = src.query(65, 65, 2).buildings().getFirst();
            assertTrue(core.shape().shopfront());
            assertSame(core, src.query(78, 65, 2).buildings().getFirst());
            assertFalse(src.query(125, 65, 2).buildings().getFirst().shape().shopfront());
        }
    }

    @Test void allLabelsAndVisiblePartsCountBeforeFiltering() throws Exception {
        for (var second : List.<Map<String, Object>>of(Map.of(), CAFE, Map.of("class", "bank"),
                Map.of("class", "cafe", "subclass", "cafe", "level", 1), Map.of("indoor", 1))) {
            for (boolean first : List.of(true, false)) {
                var poi = lot().layer("poi");
                poi.point(7, first ? CAFE : second, 110, 110).point(7, first ? second : CAFE, 110, 110);
                assertTrue(tile(poi).shops.isEmpty());
            }
        }
        for (var buildings : List.of(lot().polygon(Map.of(), LOT),
                lot().polygon(Map.of("render_min_height", 3), LOT),
                lot().polygon(Map.of(), rect(-64, 90, 130, 120)),
                lot().polygon(Map.of("hide_3d", 1), rect(90, 90, 130, 130)),
                new Mvt().layer("building").polygon(7, Map.of("render_height", 25), LOT),
                new Mvt().layer("building").polygon(7, Map.of("render_min_height", 1), LOT),
                new Mvt().layer("building").polygon(7, Map.of(), LOT, new int[]{101,101, 101,105, 105,105, 105,101}))) {
            var tile = tile(buildings.layer("poi").point(1, CAFE, 110, 110));
            assertTrue(tile.shops.isEmpty());
            assertTrue(tile.outlines.isEmpty());
        }
        for (String use : List.of("attraction", "library", "church", "industrial")) {
            var tile = tile(lot().layer("poi").point(1, CAFE, 110, 110).point(7, Map.of("class", use), 500, 500));
            assertTrue(tile.shops.isEmpty(), use);
        }
        var pyramid = tile(lot().layer("poi").point(7, CAFE, 110, 110).point(7,
                Map.of("class", "attraction", "subclass", "attraction", "name", "Pyramid of Dawn"), 500, 500));
        assertTrue(pyramid.buildings.getFirst().pyramid());
        assertTrue(pyramid.shops.isEmpty());
    }

    @Test void strictBufferHeightAreaAndInsetUseSourceLatitude() throws Exception {
        for (int left : List.of(64, 65, 4011, 4012)) {
            var tile = tile(new Mvt().layer("building").polygon(7, Map.of("render_height", 24),
                    rect(left, 100, left + 20, 120)).layer("poi").point(1, CAFE, left + 10, 110));
            assertEquals(left > 64 && left + 20 < 4032, !tile.shops.isEmpty());
        }
        for (int side : List.of(10, 11, 37, 38)) {
            var tile = tile(new Mvt().layer("building").polygon(7, Map.of(), rect(100, 100, 100 + side, 100 + side))
                    .layer("poi").point(1, CAFE, 105, 105));
            assertEquals(side == 11 || side == 37, building(tile).shape().shopfront());
        }
        for (int x : List.of(101, 102, 110)) {
            var tile = tile(lot().layer("poi").point(1, CAFE, x, 110));
            assertEquals(x > 101, building(tile).shape().shopfront());
            // The same projected lot at high latitude is smaller than 38 square metres.
            int z = (int) ((4000 - 8192 + 110.0 / 4096) * MercatorGrid.UNIT.worldWidthBlocks() / CityTiles.SIDE);
            assertFalse(source(tile, Map.of(), true).query(65, z, 2).buildings().getFirst().shape().shopfront());
        }
    }

    private static BuildingDetails details(String parent, boolean parts, String kind, String subtype) {
        return new BuildingDetails("id", parent, parts, kind, subtype, 8, 2, "", "", "", "", "", 0, List.of());
    }

    @Test void onlyNeutralExistingShapesCanCarryTheClue() throws Exception {
        var tile = tile(new Mvt().layer("building").polygon(Map.of(), LOT).layer("poi").point(1, CAFE, 110, 110));
        assertNull(building(tile).shape());
        var neutral = details("", false, "", "");
        for (var d : List.of(neutral, details("parent", false, "", ""), details("", true, "", ""),
                details("", false, "retail", ""), details("", false, "", "residential"))) {
            var shape = source(tile, Map.of(0, d), true).query(65, 65, 2).buildings().getFirst().shape();
            assertEquals(d, shape.details());
            assertEquals(d == neutral, shape.shopfront());
        }
        var roof = new CitySource.LandmarkRoof("dome", 12);
        for (var shape : List.of(new BuildingShape(7, false, true), new BuildingShape(7, false, true, null),
                new BuildingShape(7, false, true, null, neutral), new BuildingShape(7, false, true, null, null, roof)))
            assertFalse(shape.shopfront());
    }

    @Test void shopsLeaveTheOriginalUsesAndSpatialMatchesAlone() throws Exception {
        var bytes = lot().polygon(8, Map.of(), rect(200, 100, 260, 160))
                .polygon(9, Map.of(), rect(300, 100, 360, 160))
                .polygon(10, Map.of(), rect(400, 100, 460, 160))
                .polygon(11, Map.of(), rect(500, 100, 580, 180))
                .layer("poi").point(7, CAFE, 110, 110)
                .point(1, Map.of("class", "church"), 230, 130)
                .point(2, Map.of("class", "library"), 330, 130)
                .point(3, Map.of("class", "castle", "subclass", "ruins"), 430, 130)
                .point(11, Map.of("class", "industrial"), 540, 140).build();
        var tile = CityTile.read(bytes, true, true);
        assertEquals(CityTile.read(bytes, true).uses, tile.uses);
        assertEquals(3, tile.matches.size());
        assertEquals(1, tile.shops.size());
        assertTrue(building(tile).shape().shopfront());
        var parts = tile.structures(8192);
        assertEquals(4, parts.size());
        var expected = List.of(Use.WORSHIP, Use.CIVIC, Use.RUINS, Use.SHED);
        for (int i = 0; i < expected.size(); i++)
            assertEquals(expected.get(i), parts.get(tile.buildings.get(i + 1)).use());
    }

    @Test void readExistingSidecarByOriginalOrdinalWithoutRematching(@TempDir Path world) throws Exception {
        var bytes = new Mvt().layer("building")
                .polygon(5, Map.of(), rect(20, 100, 40, 120))
                .polygon(6, Map.of("hide_3d", 1), rect(180, 100, 200, 120))
                .polygon(7, Map.of(), rect(300, 100, 320, 120), LOT)
                .layer("poi").point(7, CAFE, 110, 110).build();
        var original = CityTile.read(bytes, true);
        var saved = Map.of(1, details("", false, "house", ""), 2, details("", false, "", ""));
        var snapshots = new OvertureSnapshots(world, true,
                (x, y) -> new OvertureArchive.Tile("2026-01-01.0", OvertureArchive.Outcome.DATA, new byte[0]),
                (tile, ty, data) -> saved);
        snapshots.resolve(8192, 8192, "edition", bytes, original, () -> fail());
        var file = world.resolve("cities/overture-buildings-v1/8192/8192.ovb");
        byte[] before = Files.readAllBytes(file);
        var decoded = CityTile.read(bytes, true, true);
        var offline = new OvertureSnapshots(world, false, (x, y) -> fail(), (b, ty, data) -> fail());
        var restored = offline.resolve(8192, 8192, "edition", bytes, decoded, () -> fail());
        assertEquals(saved, restored);
        assertEquals(3, decoded.buildings.size());
        for (int i = 0; i < 3; i++) assertArrayEquals(original.buildings.get(i).rings().getFirst(),
                decoded.buildings.get(i).rings().getFirst());
        var src = source(decoded, restored, true);
        assertEquals(new BuildingShape(7, false, true, null, saved.get(2), null, true),
                src.query(65, 65, 2).buildings().getFirst().shape());
        assertEquals(new BuildingShape(7, false, true, null, saved.get(1)),
                src.query(185, 65, 2).buildings().getFirst().shape());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void noClueFromNeighbourOrRestrictedJoin() throws Exception {
        var west = tile(new Mvt().layer("building").polygon(7, Map.of(), rect(4086, 100, 4106, 120))
                .layer("poi").point(7, CAFE, 4091, 110));
        var east = tile(new Mvt().layer("building").polygon(7, Map.of(), rect(-10, 100, 10, 120), LOT)
                .layer("poi").point(7, CAFE, 110, 110));
        assertTrue(west.shops.isEmpty());
        assertEquals(1, east.shops.size());
        var src = new CitySource((x, y) -> new CityTiles.Snapshot("edition", x == 8191 ? west : east),
                MercatorGrid.UNIT, true, null, true, true);
        for (int x : List.of(-12, 10, -2, 2)) {
            var lots = src.query(x, 65, 2).buildings();
            assertEquals(1, lots.size());
            assertFalse(lots.getFirst().shape().shopfront());
        }
        assertTrue(src.query(65, 65, 2).buildings().getFirst().shape().shopfront());
    }

    @Test void missingOrRepeatedGeometryVetoesOnlyTheOptionalClue() throws Exception {
        var point = new Mvt.Msg().number(9).delta(110).delta(110);
        for (var bad : List.of(new Mvt.Msg().number(24).number(1),
                new Mvt.Msg().number(24).number(1).field(34, point)
                        .field(34, new Mvt.Msg().number(9).delta(500).delta(500)))) {
            var poi = lot().polygon(8, Map.of(), rect(200, 200, 260, 260)).layer("poi")
                    .point(1, CAFE, 110, 110).point(2, Map.of("class", "church"), 230, 230);
            poi.features.add(bad);
            var decoded = tile(poi);
            assertTrue(decoded.shops.isEmpty());
            assertEquals(1, decoded.matches.size());
        }
    }

    @Test void malformedOrExhaustedScansDiscardAllSpatialEvidence() throws Exception {
        for (int mode = 0; mode < 3; mode++) {
            var buildings = lot().polygon(8, Map.of(), rect(200, 200, 260, 260));
            // Each triangle visits every bin, without covering either point.
            if (mode == 2) for (int i = 0; i < 490; i++)
                buildings.polygon(Map.of(), new int[]{4096,0, 4096,4096, 0,4096});
            var poi = buildings.layer("poi").point(1, CAFE, 110, 110)
                    .point(2, Map.of("class", "church"), 230, 230);
            if (mode == 0) poi.addFeature(3, 1, Map.of(), new Mvt.Msg().number(9).delta(110));
            if (mode == 1) for (int i = 0; i < 32767; i++) poi.point(0, Map.of(), 400, 400);
            var decoded = tile(poi);
            assertTrue(decoded.matches.isEmpty());
            assertTrue(decoded.shops.isEmpty());
        }
    }

    @Test void outlineCostCannotWrapAnInt() throws Exception {
        var buildings = lot();
        var poi = buildings.layer("poi").point(1, CAFE, 110, 110);
        for (int i = 1; i < 4096; i++) {
            int x = 300 + i % 64 * 32, z = 300 + i / 64 * 32;
            buildings.polygon(7, Map.of(), rect(x, z, x + 20, z + 20));
            poi.point(0, CAFE, x + 10, z + 10);
        }
        // 4096 merchants times 524288 hidden vertices is 2^31, within the tile decoder's limits.
        var ring = Arrays.copyOf(rect(50, 50, 60, 60), 65536 * 2);
        for (int i = 8; i < ring.length; i += 2) {
            ring[i] = 50;
            ring[i+1] = 60;
        }
        for (int i = 0; i < 8; i++) buildings.polygon(Map.of("hide_3d", 1), ring);
        assertTrue(tile(poi).shops.isEmpty());
    }

    @Test void hiddenBudgetIsUpfrontAndIndependentOfArchitecture() throws Exception {
        for (int outlines : List.of(500, 501)) {
            var buildings = lot().polygon(8, Map.of(), rect(200, 200, 260, 260));
            var poi = buildings.layer("poi").point(1, CAFE, 110, 110)
                    .point(2, Map.of("class", "church"), 230, 230);
            for (int i = 1; i < 1000; i++) {
                int x = 400 + i % 50 * 32, z = 400 + i / 50 * 32;
                buildings.polygon(7, Map.of(), rect(x, z, x + 20, z + 20));
                poi.point(0, CAFE, x + 10, z + 10);
            }
            // The first hidden parent eliminates a merchant. Still charge all 1000 before removal.
            for (int i = 0; i < outlines; i++) buildings.polygon(Map.of("hide_3d", 1),
                    i < 5 ? rect(432 + i * 32, 400, 452 + i * 32, 420) : rect(50, 50, 60, 60));
            var decoded = tile(poi);
            assertEquals(outlines == 500 ? 995 : 0, decoded.shops.size());
            assertEquals(1, decoded.matches.size());
            assertEquals(Use.WORSHIP, decoded.structures(8192).get(decoded.buildings.get(1)).use());
        }
    }
}
