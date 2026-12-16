package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt.LayerBuilder;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt.Msg;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CityPassageTest {
    private static final double UNIT = MercatorGrid.UNIT.worldWidthBlocks() / (16384 * 4096);
    private static final Map<String, Object> BRIDGE = Map.of("brunnel", "bridge", "class", "trunk",
            "layer", 1, "surface", "paved", "network", "gb-trunk", "bicycle", "yes");
    private static final Map<String, Object> TUNNEL = change(BRIDGE, "brunnel", "tunnel");

    private static Map<String, Object> change(Map<String, Object> tags, String key, Object value) {
        var result = new HashMap<>(tags);
        if (value == null) result.remove(key);
        else result.put(key, value);
        return result;
    }

    private static LayerBuilder roads() { return new Mvt().layer("transportation"); }

    private static CitySource source(CityTile tile, GlobeProjection grid, boolean urban, boolean v5) {
        return new CitySource((x, y) -> new CityTiles.Snapshot("test", tile), grid,
                true, (lat, lon) -> "GB", urban, v5);
    }

    @Test void twoMappedPassagesSurviveGroupedPathsInEitherOrder() throws IOException {
        int[][] gaps = {{2297,1056,2287,1082}, {2383,851,2373,877}};
        int[][] decks = {{2287,1082,2172,1357}, {2373,877,2297,1056}, {2507,562,2383,851}};
        int x = (int) ((-4 * 4096 + 2200) * UNIT), z = (int) ((-2744 * 4096 + 550) * UNIT);
        for (boolean first : List.of(true, false)) {
            var layer = roads();
            if (first) layer.line(TUNNEL, gaps);
            layer.line(BRIDGE, decks);
            if (!first) layer.line(TUNNEL, gaps);
            layer.features.forEach(f -> f.number(8).number(42));
            var tile = CityTile.read(layer.build(), true, true);
            assertEquals(3, tile.roads.size());
            for (int i = 0; i < 3; i++) assertArrayEquals(decks[i], tile.roads.get(i).line());
            var src = source(tile, MercatorGrid.UNIT, true, true);
            var indexed = src.query(x, z, 512).roads();
            assertEquals(5, indexed.size());
            for (int[] gap : gaps) {
                double a = (-4 * 4096 + gap[0]) * UNIT, b = (-2744 * 4096 + gap[1]) * UNIT;
                var road = indexed.stream().filter(r -> r.x() == a && r.z() == b).findFirst().orElseThrow();
                assertEquals((-4 * 4096 + gap[2]) * UNIT, road.endX());
                assertEquals((-2744 * 4096 + gap[3]) * UNIT, road.endZ());
                assertTrue(road.bridge() && !road.oneWay() && !road.dirt());
                assertEquals(1, road.layer());
                assertEquals("trunk", road.kind());
                assertEquals(0, road.before());
                assertEquals(0, road.after());
                assertEquals(new CitySource.RoadInfo(0, false, false, 0, 0, 0, "", "", "GB", false), road.info());
                int left = Math.floorDiv((int) Math.floor(a), 16) * 16;
                for (int dx : new int[]{-16, 0, 16})
                    assertEquals(1, Collections.frequency(src.query(left + dx, (int) Math.floor(b), 16).roads(), road));
            }
        }
    }

    private static int[] line(int a, int b) { return new int[]{a, 200, b, 200}; }
    private static LayerBuilder crossing() {
        return roads().line(BRIDGE, line(100, 200), line(216, 316)).line(TUNNEL, line(200, 216));
    }
    private static CityTile read(LayerBuilder layer) throws IOException {
        return CityTile.read(layer.build(), true, true);
    }
    private static void bothOrders(int expected, LayerBuilder layer) throws IOException {
        assertEquals(expected, read(layer).passages.size());
        Collections.reverse(layer.features);
        assertEquals(expected, read(layer).passages.size());
    }

    @Test void onlyExplicitCompatibleProfilesCanJoinInEitherDirection() throws IOException {
        for (String kind : List.of("trunk", "primary", "secondary", "tertiary")) {
            var bridge = Map.<String, Object>of("class", kind, "brunnel", "bridge", "surface", "paved", "layer", 5);
            var tunnel = change(bridge, "brunnel", "tunnel");
            bothOrders(1, roads().line(bridge, line(200, 100), line(316, 216)).line(tunnel, line(216, 200)));
            bothOrders(1, roads().line(bridge, line(200, 100), line(216, 316)).line(tunnel, line(200, 216)));
        }
        for (String key : List.of("brunnel", "layer", "surface", "class", "network")) {
            bothOrders(0, roads().line(change(BRIDGE, key, null), line(100, 200))
                    .line(BRIDGE, line(216, 316)).line(TUNNEL, line(200, 216)));
            bothOrders(0, roads().line(BRIDGE, line(100, 200), line(216, 316))
                    .line(change(TUNNEL, key, null), line(200, 216)));
        }
        var bad = new LinkedHashMap<String, Object>();
        for (String key : List.of("oneway", "ramp", "expressway", "width", "lanes", "maxspeed", "service",
                "access", "covered", "indoor", "hide_3d", "unknown")) bad.put(key, 0);
        bad.putAll(Map.of("surface", "asphalt", "class", "primary", "network", "other", "bicycle", 1, "layer", 2));
        for (var e : bad.entrySet()) {
            bothOrders(0, roads().line(change(BRIDGE, e.getKey(), e.getValue()), line(100, 200))
                    .line(BRIDGE, line(216, 316)).line(TUNNEL, line(200, 216)));
            bothOrders(0, roads().line(BRIDGE, line(100, 200), line(216, 316))
                    .line(change(TUNNEL, e.getKey(), e.getValue()), line(200, 216)));
        }
        for (String kind : List.of("path", "motorway", "minor", "rail", "service", "track")) {
            bothOrders(0, roads().line(change(BRIDGE, "class", kind), line(100, 200), line(216, 316))
                    .line(change(TUNNEL, "class", kind), line(200, 216)));
        }
    }

    @Test void everyIncidentRoadAndEveryPositiveTunnelVertexCountsBeforeFiltering() throws IOException {
        for (int[] extra : List.of(line(100, 200), line(200, 200), new int[]{200,200,200,300},
                new int[]{200,180,200,200,200,220})) {
            bothOrders(0, crossing().line(BRIDGE, extra));
            bothOrders(0, crossing().line(Map.of("class", "path"), extra));
        }
        for (int[] extra : List.of(line(200, 216), line(200, 450), line(215, 216), line(216, 216),
                new int[]{200,200,200,240,250,280}, new int[]{180,180,200,200,220,180})) {
            bothOrders(0, crossing().line(TUNNEL, extra));
            bothOrders(0, crossing().line(change(TUNNEL, "class", "rail"), extra));
            bothOrders(0, crossing().line(change(TUNNEL, "access", "private"), extra));
            bothOrders(0, roads().line(BRIDGE, line(100, 200), line(216, 316))
                    .line(TUNNEL, line(200, 216), extra));
        }
        // A competing pair has both anchors, but its length will eventually exceed 16 m.
        bothOrders(0, crossing().line(TUNNEL, line(200, 450)).line(BRIDGE, line(450, 600)));
        for (var tags : List.of(change(TUNNEL, "layer", 0), change(TUNNEL, "layer", -1),
                change(TUNNEL, "indoor", 1), change(TUNNEL, "hide_3d", 1)))
            bothOrders(1, crossing().line(tags, line(200, 216)));
        bothOrders(0, roads().line(BRIDGE, line(100, 200), line(216, 316))
                .line(TUNNEL, line(200, 208), line(208, 216)));
    }

    @Test void noPartialPathsAmbiguousFeaturesClippedEndsOrBacktracking() throws IOException {
        for (int[] extra : List.of(line(400, 400), line(400, 4096), line(-1, 400),
                new int[]{300,300,330,300,330,330})) {
            bothOrders(0, roads().line(BRIDGE, line(100, 200), line(216, 316))
                    .line(TUNNEL, line(200, 216), extra));
        }
        for (int[] left : List.of(line(0, 200), line(-64, 200), line(100, 199), line(250, 200),
                new int[]{100,170,200,200}, new int[]{100,200,200,200,210,200})) {
            bothOrders(0, roads().line(BRIDGE, left, line(216, 316)).line(TUNNEL, line(200, 216)));
        }
        bothOrders(0, roads().line(BRIDGE, line(100, 200), line(216, 4096)).line(TUNNEL, line(200, 216)));
        bothOrders(0, roads().line(BRIDGE, new int[]{200,200,100,200,316,200,216,200}).line(TUNNEL, line(200, 216)));
        bothOrders(1, roads().line(BRIDGE, new int[]{90,100,100,175,200,200}, line(216, 316))
                .line(TUNNEL, line(200, 216)));
    }

    // Replace one dictionary entry for all three paths, so a bad layer cannot pass by rounding
    // or by comparing three equal clamped results. Leave an unused malformed suffix too.
    private static CityTile wire(Object original, Msg replacement) throws IOException {
        var layer = crossing();
        var msg = new Msg().text(10, "transportation");
        for (var f : layer.features) msg.field(18, f);
        for (var key : layer.keys.keySet()) msg.text(26, key);
        for (var v : layer.values.keySet())
            msg.field(34, v.equals(original) ? replacement : v instanceof String s
                    ? new Msg().text(10, s) : new Msg().number(40).number(1));
        msg.field(34, new byte[]{40,1,56,(byte) 128});
        byte[] bytes = new Msg().field(26, msg).toByteArray();
        var tile = CityTile.read(bytes, true, true);
        assertEquals(CityTile.read(bytes, true).roads.stream().map(CityTile.Road::layer).toList(),
                tile.roads.stream().map(CityTile.Road::layer).toList());
        return tile;
    }

    private static Msg decimal(double n) {
        var value = new Msg().number(25);
        for (int i = 0; i < 64; i += 8) value.write((int) (Double.doubleToLongBits(n) >>> i));
        return value;
    }

    @Test void dictionaryEvidenceMustBeOneUnambiguousFieldWithoutChangingLegacyValues() throws IOException {
        for (var valid : List.of(new Msg().number(32).number(1), new Msg().number(48).number(2), decimal(1)))
            assertEquals(1, wire(1, valid).passages.size());
        for (var invalid : List.of(new Msg(), new Msg().text(10, "1"), decimal(1.1), decimal(Double.NaN),
                decimal(Double.POSITIVE_INFINITY), new Msg().number(40).number(6), new Msg().number(56).number(0),
                new Msg().number(56).number(1), new Msg().number(56).number(2),
                new Msg().number(64).number(0).number(40).number(1),
                new Msg().number(40).number(1).number(64).number(0),
                new Msg().number(40).number(1).number(40).number(1),
                new Msg().number(40).number(1).number(56))) {
            var tile = wire(1, invalid);
            assertTrue(tile.passages.isEmpty());
        }
        assertEquals(2, wire(1, new Msg().number(56).number(2)).roads.getFirst().layer());
        assertEquals(5, wire(1, new Msg().number(40).number(6)).roads.getFirst().layer());
        for (var invalid : List.of(new Msg(), new Msg().number(40).number(1),
                new Msg().text(10, "yes").number(56), new Msg().number(64).number(0).text(10, "yes")))
            assertTrue(wire("yes", invalid).passages.isEmpty());
        assertThrows(IOException.class, () -> wire(1, new Msg().number(56)));
    }

    @Test void duplicateKeysFieldsAndLayersDoNotSelectAWinner() throws IOException {
        var duplicate = crossing();
        var tags = new Msg();
        TUNNEL.forEach((k, v) -> tags.number(duplicate.keys.get(k)).number(duplicate.values.get(v)));
        tags.number(duplicate.keys.get("class")).number(duplicate.values.get("trunk"));
        duplicate.features.set(1, new Msg().field(18, tags).number(24).number(2)
                .field(34, new Msg().number(9).delta(200).delta(200).number(10).delta(16).delta(0)));
        bothOrders(0, duplicate);
        for (int field : List.of(18, 24, 34)) {
            var layer = crossing().point(8, Map.of(), 65, 65);
            var unrelated = layer.features.getLast();
            if (field == 24) unrelated.number(24).number(1);
            else unrelated.field(field, new Msg());
            bothOrders(0, layer);
            assertEquals(2, read(layer).roads.size());
        }
        var unpacked = crossing();
        unpacked.features.getFirst().number(16).number(0);
        bothOrders(0, unpacked);
        var repeated = read(crossing().layer("transportation").line(BRIDGE, line(600, 720)));
        assertEquals(3, repeated.roads.size());
        assertTrue(repeated.passages.isEmpty());
    }

    @Test void optionalLimitsApplyToTheWholeTileInEitherOrder() throws IOException {
        var ineligible = change(TUNNEL, "class", "rail");
        for (int excess : new int[]{0, 1}) {
            int[][] extra = new int[4094 + excess][];
            Arrays.fill(extra, line(500, 600));
            var bridges = crossing().line(BRIDGE, extra);
            bothOrders(1 - excess, bridges);
            assertEquals(4096 + excess, read(bridges).roads.size());
            bothOrders(1 - excess, crossing().line(ineligible, Arrays.copyOf(extra, 255 + excess)));
            bothOrders(1 - excess, crossing().line(ineligible, new int[(2046 + excess) * 2]));
        }
    }

    @Test void corruptOptionalGeometryNeverConsumesTheOrdinaryBudgetsOrHidesOrdinaryErrors() throws Exception {
        for (var geometry : List.of(new Msg(), new Msg().number(9), new Msg().number(9).delta(9000).delta(0),
                new Msg().number(9).delta(1).delta(1).number(10).delta(10),
                new Msg().number(9).delta(1).delta(1).number(Integer.MAX_VALUE - 5))) {
            var layer = crossing();
            layer.addFeature(0, 2, TUNNEL, geometry);
            bothOrders(0, layer);
            assertEquals(2, read(layer).roads.size());
        }
        for (var tags : List.of(change(TUNNEL, "layer", 0), change(TUNNEL, "indoor", 1),
                change(TUNNEL, "hide_3d", 1))) {
            var hidden = crossing();
            hidden.addFeature(0, 2, tags, new Msg().number(9));
            bothOrders(1, hidden);
        }
        var ordinary = crossing();
        ordinary.addFeature(0, 2, BRIDGE, new Msg().number(9));
        assertThrows(IOException.class, () -> read(ordinary));
        var tile = read(crossing().line(TUNNEL, new int[4092]));
        assertEquals(1, tile.passages.size());
        for (String name : List.of("paths", "points")) {
            var counter = CityTile.class.getDeclaredField(name);
            counter.setAccessible(true);
            assertEquals(name.equals("paths") ? 2 : 4, counter.getInt(tile));
        }
    }

    private static int indexed(int ty, int start, int end, int gap) throws IOException {
        var tile = read(roads().line(BRIDGE, line(start, 200), line(200 + gap, end))
                .line(TUNNEL, line(200, 200 + gap)));
        int z = (int) (((ty - 8192) * 4096 + 200) * UNIT);
        return source(tile, MercatorGrid.UNIT, true, true).query(110, z, 32).roads().size();
    }

    @Test void metresDependOnSourceLatitudeAndOnlyTheAdjacentSegmentCounts() throws IOException {
        // At the equator 5 units fall just below 3 m, 27 just exceed 16 m.
        assertEquals(2, indexed(8192, 100, 316, 5));
        assertEquals(3, indexed(8192, 100, 316, 6));
        assertEquals(3, indexed(8192, 100, 316, 26));
        assertEquals(2, indexed(8192, 100, 316, 27));
        assertEquals(2, indexed(5448, 100, 316, 6));
        assertEquals(3, indexed(5448, 100, 316, 27));
        assertEquals(2, indexed(5448, 100, 316, 44));
        assertEquals(2, indexed(8192, 190, 316, 16));
        assertEquals(2, indexed(8192, 100, 226, 16));
        assertEquals(3, indexed(8192, 189, 227, 16));
        assertEquals(2, indexed(5448, 189, 227, 16));
        var bent = read(roads().line(BRIDGE, new int[]{100,200,198,200,200,200}, line(216, 316))
                .line(TUNNEL, line(200, 216)));
        assertEquals(source(bent, MercatorGrid.UNIT, true, false).query(110, 110, 32).roads(),
                source(bent, MercatorGrid.UNIT, true, true).query(110, 110, 32).roads());
    }

    // Move just one endpoint in projected space. Hold the tile lookup fixed at the equator.
    private record Distorted(int moved, double target) implements GlobeProjection {
        public String id() { return "test"; }
        public double metresPerBlock() { return 1; }
        public GeoPoint tryGeographic(double x, double z) { return MercatorGrid.UNIT.tryGeographic(x, z); }
        public double[] toBlock(double lat, double lon) {
            int raw = (int) Math.round(lon * 16384 * 4096 / 360);
            return new double[]{raw == moved ? target : raw / 2.0, 100};
        }
        public double groundMetresPerBlock(double x, double z) { return 1; }
        public boolean wrapsEastWest() { return false; }
        public double worldWidthBlocks() { return MercatorGrid.UNIT.worldWidthBlocks(); }
        public double[] eastUnit(double x, double z) { return new double[]{1, 0}; }
    }

    @Test void allThreeSegmentsMustSurviveProjectionAndSpanAtLeastOneBlock() throws IOException {
        var tile = read(crossing());
        for (int moved : new int[]{100, 216, 316}) {
            double fixed = moved == 316 ? 108 : 100;
            for (double length : new double[]{0, .999, 1, Double.NaN, Double.POSITIVE_INFINITY, 800}) {
                var grid = new Distorted(moved, fixed + (moved == 100 ? -length : length));
                var original = source(tile, grid, true, false).query(90, 90, 32).roads();
                var actual = source(tile, grid, true, true).query(90, 90, 32).roads();
                if (length == 1) assertEquals(original.size() + 1, actual.size());
                else assertEquals(original, actual, "endpoint " + moved + ", span " + length);
            }
        }
    }

    @Test void onlyTheInteriorTileCanSupplyAPassageInTheOverlap() throws IOException {
        var west = read(roads().line(BRIDGE, line(4098, 4110), line(4126, 4140)).line(TUNNEL, line(4110, 4126)));
        var east = read(roads().line(BRIDGE, line(2, 14), line(30, 44)).line(TUNNEL, line(14, 30)));
        for (int edge : new int[]{0, 4096}) {
            bothOrders(0, roads().line(BRIDGE, line(edge - 20, edge), line(edge + 16, edge + 36))
                    .line(TUNNEL, line(edge, edge + 16)));
        }
        assertTrue(west.passages.isEmpty());
        assertEquals(1, east.passages.size());
        var src = new CitySource((x, y) -> new CityTiles.Snapshot("test", x == 8191 ? west : east),
                MercatorGrid.UNIT, true, null, true, true);
        var across = src.query(-16, 112, 32).roads();
        assertEquals(3, across.size());
        assertEquals(1, across.stream().filter(r -> r.x() == 14 * UNIT && r.endX() == 30 * UNIT).count());
        assertEquals(across, src.query(0, 112, 16).roads());
    }

    @Test void oldStylesAndTheSavedBuildingOrdinalsIgnoreOptionalEdges(@TempDir Path world) throws Exception {
        var lots = crossing().layer("building");
        for (int x : new int[]{140, 180, 220, 260})
            lots.polygon(x, Map.of(), new int[]{x,160, x+20,160, x+20,180, x,180});
        byte[] bytes = lots.build();
        CityFixture.write(world, 8192, 8192, bytes);
        var base = world.resolve("cities").resolve(CitySource.ID).resolve("8192/8192.mvt.gz");
        byte[] payload = Files.readAllBytes(base);
        var tile = CityTile.read(bytes, true, true);
        var old = CityTile.read(bytes, true);
        for (boolean urban : List.of(false, true)) for (boolean v5 : List.of(false, true)) {
            if (urban && v5) continue;
            var decoded = CityTile.read(bytes, urban, v5);
            assertTrue(decoded.passages.isEmpty());
            for (boolean rich : List.of(false, true)) {
                var regular = new CitySource((x, y) -> new CityTiles.Snapshot("test", decoded),
                        MercatorGrid.UNIT, rich, null, urban, v5).query(90, 90, 80).roads();
                assertEquals(2, regular.size());
                assertEquals(regular, new CitySource((x, y) -> new CityTiles.Snapshot("test", tile),
                        MercatorGrid.UNIT, rich, null, urban, v5).query(90, 90, 80).roads());
            }
        }
        var saved = Map.of(2, new BuildingDetails("test", "", false, "house", "", 8, 2,
                "", "", "", "", "", 0, List.of()));
        var snapshots = new OvertureSnapshots(world, true,
                (x, y) -> new OvertureArchive.Tile("2026-01-01.0", OvertureArchive.Outcome.DATA, new byte[0]),
                (t, ty, data) -> saved);
        snapshots.resolve(8192, 8192, "20260101_000000_pt", bytes, old, () -> fail());
        var file = world.resolve("cities/overture-buildings-v1/8192/8192.ovb");
        byte[] before = Files.readAllBytes(file);
        for (var legacy : List.of(new CitySource(world, MercatorGrid.UNIT, false),
                new CitySource(world, MercatorGrid.UNIT, false, null),
                new CitySource(world, MercatorGrid.UNIT, false, null, true)))
            assertEquals(2, legacy.query(80, 80, 96).roads().size());
        var src = new CitySource(world, MercatorGrid.UNIT, false, null, true, true);
        var query = src.query(80, 80, 96);
        assertEquals(3, query.roads().size());
        assertTrue(query.roads().stream().filter(r -> r.x() == 200 * UNIT).findFirst().orElseThrow().info().urban());
        var lot = query.buildings().stream().filter(b -> b.shape().sourceId() == 220).findFirst().orElseThrow();
        assertEquals(saved.get(2), lot.shape().details());
        assertArrayEquals(before, Files.readAllBytes(file));
        assertArrayEquals(payload, Files.readAllBytes(base));
    }
}
