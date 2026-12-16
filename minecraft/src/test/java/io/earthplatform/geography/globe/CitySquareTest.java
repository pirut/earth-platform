package io.earthplatform.geography.globe;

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

class CitySquareTest {
    private static final Map<String, Object> SQUARE = Map.of("class", "path", "subclass", "pedestrian", "layer", 1);
    private static final Map<String, Object> WALK = Map.of("class", "path", "subclass", "footway", "surface", "paved");
    private static final int[] RING = {200,200, 264,200, 264,264, 200,264, 200,200};
    private static final int[] LOT = {200,180, 284,180, 284,264, 264,264, 264,200, 200,200};
    private static final int[] PATH = {150,264, 200,264, 200,300};
    private static final double UNIT = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);
    private static final int PLAZA = CityWaterfront.PEDESTRIAN | CityWaterfront.PEDESTRIAN_FRONTAGE;

    private static LayerBuilder roads() { return new Mvt().layer("transportation"); }
    private static LayerBuilder square() { return roads().line(SQUARE, RING).line(WALK, PATH); }
    private static byte[] lots(LayerBuilder layer) { return layer.layer("building").polygon(7, Map.of(), LOT).build(); }
    private static CityTile read(byte[] bytes) throws IOException { return CityTile.read(bytes, true, true); }

    @Test void groundedFrontageAndPavedFootwayTurnTheRaisedLoopIntoOnePlaza() throws IOException {
        byte[] bytes = lots(square());
        for (boolean urban : List.of(false, true)) for (boolean v5 : List.of(false, true)) {
            if (urban && v5) continue;
            var old = CityTile.read(bytes, urban, v5);
            assertTrue(old.areas.isEmpty());
            assertEquals(2, old.roads.size());
            assertTrue(old.roads.getFirst().bridge());
            assertArrayEquals(RING, old.roads.getFirst().line());
        }
        var tile = read(bytes);
        assertEquals(1, tile.roads.size(), "the raised loop survived as a bridge");
        assertArrayEquals(PATH, tile.roads.getFirst().line());
        assertEquals(1, tile.areas.size());
        assertEquals(PLAZA, tile.areas.getFirst().flags());
        assertArrayEquals(Arrays.copyOf(RING, 8), tile.areas.getFirst().rings().getFirst());
    }

    private static void expect(int count, byte[] bytes) throws IOException {
        var tile = read(bytes);
        assertEquals(count, tile.areas.stream().filter(a -> a.flags() == PLAZA).count());
        assertEquals(CityTile.read(bytes, true, false).roads.size() - count, tile.roads.size());
    }

    private static void bothOrders(int count, LayerBuilder roads) throws IOException {
        expect(count, lots(roads));
        Collections.reverse(roads.features);
        expect(count, roads.build());
    }

    private static int[] shift(int[] points, int x, int y) {
        int[] result = points.clone();
        for (int i = 0; i < result.length; i += 2) {
            result[i] += x;
            result[i+1] += y;
        }
        return result;
    }

    private static int[] rectangle(int x, int y, int w, int h) {
        return new int[]{x,y, x+w,y, x+w,y+h, x,y+h, x,y};
    }

    @Test void windingStartAndLayerOrderLeaveTheSamePositiveExterior() throws IOException {
        for (int step : new int[]{-1, 1}) for (int start = 0; start < 4; start++) {
            int[] ring = new int[10], positive = new int[8];
            for (int i = 0; i < 5; i++) {
                System.arraycopy(RING, 2 * Math.floorMod(start + i * step, 4), ring, 2*i, 2);
                if (i < 4) System.arraycopy(RING, 2 * ((start+i) % 4), positive, 2*i, 2);
            }
            var layer = new Mvt().layer("building").polygon(Map.of(), LOT).layer("transportation")
                    .line(WALK, new int[]{100,100, 100,110}, PATH).line(SQUARE, ring);
            assertArrayEquals(positive, read(layer.build()).areas.getFirst().rings().getFirst());
        }
    }

    @Test void strictInteriorAndInclusiveSpanAreaAndVertexLimits() throws IOException {
        for (int x : new int[]{64, 65, 3967, 3968}) for (boolean horizontal : List.of(true, false)) {
            int dx = horizontal ? x-200 : 0, dy = horizontal ? 0 : x-200;
            var layer = roads().line(SQUARE, shift(RING, dx, dy)).line(WALK, shift(PATH, dx, dy));
            expect(x == 65 || x == 3967 ? 1 : 0, layer.layer("building").polygon(Map.of(), shift(LOT, dx, dy)).build());
        }
        for (int[] size : List.of(new int[]{16,32,1}, new int[]{16,31,0}, new int[]{15,64,0},
                new int[]{512,256,1}, new int[]{512,257,0}, new int[]{513,64,0})) {
            int w = size[0], h = size[1];
            var layer = roads().line(SQUARE, rectangle(200,200,w,h)).line(WALK, new int[]{150,200,200,200});
            expect(size[2], layer.layer("building").polygon(Map.of(),
                    new int[]{200,180, 220+w,180, 220+w,200+h, 200+w,200+h, 200+w,200, 200,200}).build());
        }
        for (int n : new int[]{64, 65}) {
            int[] line = Arrays.copyOf(RING, (n+1)*2);
            for (int i = 4; i < n; i++) {
                line[2*i] = 200;
                line[2*i+1] = 267-i;
            }
            line[2*n] = line[2*n+1] = 200;
            bothOrders(n == 64 ? 1 : 0, roads().line(SQUARE, line).line(WALK, PATH));
        }
    }

    @Test void rejectOpenThinRepeatedTouchingCrossedAndBacktrackingLines() throws IOException {
        for (int[] line : List.of(Arrays.copyOf(RING, 8),
                new int[]{200,200,264,200,264,264,200,264,200,201},
                new int[]{200,200,264,200,264,264,200,264,200,264,200,200},
                new int[]{200,200,264,200,264,264,200,264,210,240,200,264,200,200},
                new int[]{200,200,264,200,264,264,200,264,230,200,200,200},
                new int[]{200,200,264,200,264,264,200,264,230,180,200,200},
                new int[]{200,200,264,200,264,264,200,264,200,240,200,250,200,200},
                new int[]{200,200,264,200,264,264,200,264,200,250,70,600,200,248,200,200}))
            bothOrders(0, roads().line(SQUARE, line).line(WALK, PATH));
        bothOrders(0, roads().line(SQUARE, RING, shift(RING,500,0)).line(WALK, PATH));
    }

    @Test void threeDistinctVisibleGroundVerticesAndOneWholeOpposedEdgeAreRequired() throws IOException {
        expect(0, square().build());
        for (String tag : List.of("hide_3d", "render_min_height"))
            expect(0, square().layer("building").polygon(Map.of(tag, 1), LOT).build());
        int[] outside = {100,100, 300,100, 300,300, 100,300};
        int[] hole = {200,200, 200,264, 264,264, 264,200};
        expect(0, square().layer("building").polygon(Map.of(), outside, hole).build());
        int[] two = {200,180, 264,180, 264,200, 200,200};
        expect(0, square().layer("building").polygon(Map.of(), two, two, two).build());
        for (int[] lot : List.of(Arrays.copyOf(RING, 8), new int[]{200,200,264,200,264,264,220,240},
                new int[]{200,180,284,180,284,264,264,264,264,232,264,200,232,200,200,200}))
            expect(0, square().layer("building").polygon(Map.of(), lot).build());
        // Only the last-to-first edge of each exterior matches, in opposite directions.
        int[] west = {200,264, 180,264, 180,180, 264,180, 264,200, 232,200, 200,200};
        expect(1, square().layer("building").polygon(Map.of(), west).build());
    }

    @Test void exactPavedIncidenceIsRequiredAndOtherGroundRoadsKeepTheirOrder() throws IOException {
        for (int[] line : List.of(new int[]{200,264,200,264}, shift(PATH,1,0), shift(PATH,0,-1),
                shift(PATH,0,4096), new int[]{150,220,200,220}))
            bothOrders(0, roads().line(SQUARE, RING).line(WALK, line));
        bothOrders(0, roads().line(SQUARE, RING));
        var service = Map.<String,Object>of("class","service","service","driveway");
        bothOrders(0, square().line(service, PATH));
        bothOrders(0, square().line(Map.of("class","path","layer",1), PATH));
        int[] cross = {140,220,300,220}, end = {150,230,200,230};
        var layer = roads().line(service, cross).line(SQUARE, RING).line(WALK, PATH).line(service, end);
        var tile = read(lots(layer));
        assertEquals(3, tile.roads.size());
        assertArrayEquals(cross, tile.roads.get(0).line());
        assertArrayEquals(PATH, tile.roads.get(1).line());
        assertArrayEquals(end, tile.roads.get(2).line());
    }

    @Test void elevatedIntersectionsAndThreeUnitClearanceWorkInBothDirections() throws IOException {
        for (var tags : List.of(Map.<String,Object>of("class","path","brunnel","bridge"),
                Map.<String,Object>of("class","minor","layer",2))) {
            for (int d = 0; d <= 4; d++) {
                for (int[] line : List.of(new int[]{232,100,232,200-d}, new int[]{200-d,232,100,232},
                        new int[]{140,200-d,320,200-d}, new int[]{200-d,320,200-d,140},
                        new int[]{232,200-d,232,200-d}, new int[]{250,200-d,220,200-d}))
                    bothOrders(d == 4 ? 1 : 0, square().line(tags, line));
            }
            for (int[] line : List.of(new int[]{100,232,320,232}, new int[]{232,320,232,100},
                    new int[]{100,100,198,198}, new int[]{180,216,216,180}))
                bothOrders(0, square().line(tags, line));
            bothOrders(1, square().line(tags, new int[]{100,100,197,198}));
            bothOrders(1, square().line(tags, new int[]{180,215,215,180}));
        }
    }

    @Test void waterGuardUsesEntireDecodedBoxesIncludingStrayHoles() throws IOException {
        int[] touch = {280,210,300,210,300,240,280,240};
        for (String kind : List.of("ocean","lake","swimming_pool","pier")) {
            for (int dx : new int[]{0,1}) {
                var layer = square();
                if (!kind.equals("pier")) layer = layer.layer("water");
                expect(dx, lots(layer.polygon(Map.of("class",kind), shift(touch,dx,0))));
            }
        }
        expect(0, lots(square().layer("water").polygon(Map.of("class","lake"), shift(touch,300,0),
                new int[]{100,210,100,240,120,240,120,210})));
        for (int dx : new int[]{0,1}) {
            int[] line = {280+dx,180,280+dx,260};
            expect(dx, lots(square().line(Map.of("class","pier"), line)));
            expect(dx, lots(square().layer("waterway").line(Map.of("class","river"), line)));
        }
    }

    private static Map<String,Object> change(Map<String,Object> tags, String key, Object value) {
        var changed = new HashMap<>(tags);
        if (value == null) changed.remove(key);
        else changed.put(key, value);
        return changed;
    }

    private static byte[] wire(Object original, Msg replacement) {
        var layer = square();
        var message = new Msg().text(10, "transportation");
        for (var feature : layer.features) message.field(18, feature);
        for (var key : layer.keys.keySet()) message.text(26, key);
        for (var v : layer.values.keySet())
            message.field(34, v.equals(original) ? replacement : v instanceof String s
                    ? new Msg().text(10, s) : new Msg().number(40).number(1));
        message.field(34, new byte[]{40,1,56,(byte)128});
        var tile = new Msg().field(26, message);
        tile.writeBytes(CityFixture.building(8, LOT));
        return tile.toByteArray();
    }

    private static Msg decimal(double n, boolean single) {
        long bits = single ? Float.floatToIntBits((float) n) : Double.doubleToLongBits(n);
        var value = new Msg().number(single ? 21 : 25);
        for (int i = 0; i < (single ? 32 : 64); i += 8) value.write((int) (bits >>> i));
        return value;
    }

    @Test void noCoercionOfBooleansStringsFractionsOrMalformedValues() throws IOException {
        for (var valid : List.of(new Msg().number(32).number(1), new Msg().number(40).number(1),
                new Msg().number(48).number(2), decimal(1,true), decimal(1,false))) expect(1, wire(1, valid));
        for (var invalid : List.of(new Msg(), new Msg().text(10,"1"), new Msg().number(56).number(1),
                new Msg().number(40).number(2), decimal(1.01,true), decimal(.999,false), decimal(Double.NaN,false),
                new Msg().number(64).number(0).number(40).number(1), new Msg().number(40).number(1).number(56),
                new Msg().number(40).number(1).number(40).number(1), new Msg().field(42, new byte[]{1}))) {
            byte[] bytes = wire(1, invalid);
            expect(0, bytes);
            assertEquals(CityTile.read(bytes, true, false).roads.getFirst().layer(), read(bytes).roads.getFirst().layer());
        }
        for (String value : List.of("path","pedestrian","footway","paved"))
            expect(0, wire(value, new Msg().text(10, value).number(56)));
        for (boolean urban : List.of(false,true)) for (boolean v5 : List.of(false,true))
            assertThrows(IOException.class, () -> CityTile.read(wire(1, new Msg().number(56)), urban, v5));
    }

    @Test void bothTagSetsMustBeExactAndUnique() throws IOException {
        for (String key : SQUARE.keySet())
            bothOrders(0, roads().line(change(SQUARE,key,null), RING).line(WALK, PATH));
        for (String key : WALK.keySet())
            bothOrders(0, roads().line(SQUARE, RING).line(change(WALK,key,null), PATH));
        for (String key : List.of("brunnel","access","indoor","service","extra","surface","layer")) {
            bothOrders(0, roads().line(change(SQUARE,key,0), RING).line(WALK, PATH));
            bothOrders(0, roads().line(SQUARE, RING).line(change(WALK,key,0), PATH));
        }
        for (int index : new int[]{0,1}) {
            var layer = square();
            var original = layer.features.get(index).toByteArray();
            // All fixture key/value indices and the packed tag length fit in a single byte.
            var duplicate = new Msg().number(18).number(original[1]+2).number(original[2]).number(original[3]);
            duplicate.write(original, 2, original.length-2);
            layer.features.set(index, duplicate);
            bothOrders(0, layer);
        }
    }

    @Test void ambiguousFieldsOrDisabledPassagesVetoTheTileWithoutChangingOrdinaryDecoding() throws IOException {
        for (int tag : new int[]{18,24,34,16,26,32}) {
            var layer = square().point(8, Map.of(), 70,70);
            var extra = layer.features.getLast();
            if ((tag & 7) == 2) extra.field(tag, new Msg());
            else extra.number(tag).number(1);
            bothOrders(0, layer);
        }
        bothOrders(0, square().layer("transportation"));
        bothOrders(0, roads().layer("transportation").line(SQUARE, RING).line(WALK, PATH));
        for (int level : new int[]{0,1}) {
            var layer = square();
            layer.addFeature(0, 2, Map.of("class","rail","brunnel","tunnel","layer",level), new Msg().number(9));
            bothOrders(1-level, layer);
        }
        var broken = square();
        broken.addFeature(0, 2, SQUARE, new Msg().number(9));
        byte[] bytes = lots(broken);
        for (boolean urban : List.of(false,true)) for (boolean v5 : List.of(false,true))
            assertThrows(IOException.class, () -> CityTile.read(bytes, urban, v5));
    }

    @Test void everyOverlappingBoxCountsEvenWithoutFrontageOrAnActualIntersection() throws IOException {
        // Cut the southwest corner so neighbouring boxes touch or overlap but their edges stay apart.
        int[] cut = {200,200,264,200,264,264,230,264,200,234,200,200};
        int[] walk = {150,200,200,200};
        for (int step : new int[]{60,64,65}) {
            var layer = roads().line(SQUARE, cut).line(WALK, walk).line(SQUARE, shift(cut,-step,step));
            bothOrders(step == 65 ? 1 : 0, layer);
            var chain = roads().line(SQUARE, cut).line(WALK, walk).line(SQUARE, shift(cut,-step,step))
                    .line(SQUARE, shift(cut,-2*step,2*step)).line(WALK, shift(walk,-2*step,2*step));
            chain.layer("building").polygon(Map.of(), shift(LOT,-2*step,2*step));
            bothOrders(step == 65 ? 2 : 0, chain);
        }
    }

    private static LayerBuilder passage(LayerBuilder layer, int y) {
        var bridge = Map.<String,Object>of("class","trunk","brunnel","bridge","surface","paved","layer",1);
        return layer.line(bridge, new int[]{120,y,192,y}, new int[]{208,y,244,y})
                .line(change(bridge,"brunnel","tunnel"), new int[]{192,y,208,y});
    }

    @Test void restoredPassageAloneCanVetoAndOriginalIncidenceStillCounts() throws IOException {
        for (int y : new int[]{232,400}) {
            // Both anchors stay clear. At y=232 only the restored gap crosses the west edge.
            var layer = passage(square(), y);
            bothOrders(y == 232 ? 0 : 1, layer);
            assertEquals(1, read(layer.build()).passages.size());
        }
        var layer = passage(square(),200);
        bothOrders(0, layer);
        assertEquals(1, read(layer.build()).passages.size());
        var incident = passage(square(),200).line(Map.of("class","path"), new int[]{192,200,192,150});
        bothOrders(0, incident);
        assertTrue(read(incident.build()).passages.isEmpty());
    }

    private static int[][] copies(int n, int[] path) {
        int[][] paths = new int[n][];
        Arrays.fill(paths, path);
        return paths;
    }

    @Test void ringSlotAndFootwayCapsAreWholeTileAndNeverDisablePassages() throws IOException {
        for (int excess : new int[]{0,1}) {
            var rings = passage(square(),400);
            for (int i = 0; i < 7 + excess; i++) rings.line(SQUARE, new int[10]);
            rings.line(SQUARE, new int[10], new int[10]);
            var slots = passage(square(),400);
            for (int n : new int[]{64,64,64,60+excess}) slots.line(SQUARE, new int[2*(n+1)]);
            var walks = passage(square(),400).line(WALK, copies(4095+excess, new int[]{700,700,800,800}));
            for (var layer : List.of(rings, slots, walks)) {
                bothOrders(1-excess, layer);
                assertEquals(1, read(layer.build()).passages.size());
            }
        }
    }

    @Test void passagePathPointAndAnchorOverflowAlsoDisableSquares() throws IOException {
        var rail = Map.<String,Object>of("class","rail","brunnel","tunnel","layer",1);
        var deck = Map.<String,Object>of("class","trunk","brunnel","bridge","layer",1,"surface","paved");
        for (int excess : new int[]{0,1}) {
            var paths = passage(square(),400).line(rail, copies(255+excess, new int[]{700,700,800,800}));
            var points = passage(square(),400).line(rail, new int[(2046+excess)*2]);
            var anchors = passage(square(),400).line(deck, copies(4094+excess, new int[]{700,700,800,800}));
            for (var layer : List.of(paths, points, anchors)) {
                bothOrders(1-excess, layer);
                assertEquals(1-excess, read(layer.build()).passages.size());
            }
        }
    }

    @Test void everyElevatedBoxHitCostsAllEdgesEvenAfterAVeto() throws IOException {
        for (int excess : new int[]{0,1}) {
            var layer = passage(square(),400).line(SQUARE, shift(RING,500,0));
            // Four edges per hit. The second box has no frontage and is vetoed on the first hit.
            layer.line(Map.of("class","path","layer",1), copies(16383+excess, new int[]{720,180,720,280}));
            layer.line(Map.of("class","path","brunnel","bridge"), new int[]{220,220,240,240});
            bothOrders(1-excess, layer);
            assertEquals(1, read(layer.build()).passages.size());
        }
    }

    @Test void savedOrdinalAndSnapshotSurviveInBothQueryOrders(@TempDir Path world) throws Exception {
        byte[] bytes = square().layer("building").polygon(6, Map.of(), shift(LOT,100,0))
                .polygon(7, Map.of(), LOT).build();
        CityFixture.write(world, 8192, 8192, bytes);
        Path base = world.resolve("cities").resolve(CitySource.ID).resolve("8192/8192.mvt.gz");
        byte[] original = Files.readAllBytes(base);
        var details = new BuildingDetails("test", "", false, "house", "", 8, 2, "", "", "", "", "", 0, List.of());
        var snapshots = new OvertureSnapshots(world, true,
                (x,y) -> new OvertureArchive.Tile("2026-01-01.0", OvertureArchive.Outcome.DATA, new byte[0]),
                (tile,ty,data) -> Map.of(1, details));
        snapshots.resolve(8192, 8192, "20260101_000000_pt", bytes, CityTile.read(bytes,true,false), () -> fail());
        Path file = world.resolve("cities/overture-buildings-v1/8192/8192.ovb");
        byte[] sidecar = Files.readAllBytes(file);
        int mid = (int) (232 * UNIT);
        for (int first : new int[]{16,128}) {
            var src = new CitySource(world, MercatorGrid.UNIT, false, null, true, true);
            for (int width : new int[]{first, first == 16 ? 128 : 16, first}) {
                var query = src.query(mid-8,mid-8,width,true);
                assertEquals(PLAZA, query.waterfront().flags(mid,mid));
                assertTrue(query.roads().stream().noneMatch(CitySource.Road::bridge));
            }
            var all = src.query(80,80,180,true);
            assertEquals(2, all.roads().size());
            assertEquals(details, all.buildings().stream().filter(b -> b.shape().sourceId() == 7)
                    .findFirst().orElseThrow().details());
        }
        assertArrayEquals(original, Files.readAllBytes(base));
        assertArrayEquals(sidecar, Files.readAllBytes(file));
    }

    @Test void bufferedCopiesStayRoadsAndInteriorCoverSurvivesAcrossTheSeam() throws IOException {
        int dx = 65 - 200;
        var east = read(roads().line(SQUARE, shift(RING,dx,0)).line(WALK, shift(PATH,dx,0))
                .layer("building").polygon(Map.of(), shift(LOT,dx,0))
                .layer("landcover").polygon(Map.of("class","wood"), shift(Arrays.copyOf(RING,8),dx,0)).build());
        var west = read(roads().line(SQUARE, shift(RING,4096-220,0)).line(WALK, shift(PATH,4096-220,0))
                .layer("building").polygon(Map.of(), shift(LOT,4096-220,0)).build());
        assertEquals(2, west.roads.size());
        assertTrue(west.areas.isEmpty());
        int mid = (int) (232 * UNIT), x = (int) (97 * UNIT);
        for (boolean across : List.of(false,true)) {
            var src = new CitySource((tx,ty) -> new CityTiles.Snapshot("test", tx == 8191 ? west : east),
                    MercatorGrid.UNIT, true, null, true, true);
            for (boolean broad : List.of(across,!across)) {
                var query = src.query(broad ? -16 : x-8, mid-8, broad ? 128 : 16, true);
                assertEquals(PLAZA | CityWaterfront.WOOD, query.waterfront().flags(x,mid));
                if (broad) assertEquals(0, query.waterfront().flags(0,mid) & PLAZA);
            }
        }
    }

    @Test void wetAndCoveredSamplesKeepTheirOwnFlagsAndTypeThreeRules() throws IOException {
        int[] rect = Arrays.copyOf(RING,8);
        int mid = (int) (232 * UNIT);
        for (boolean wet : List.of(false,true)) {
            var layer = square().polygon(SQUARE, rect).polygon(change(SQUARE,"layer",null), shift(rect,120,0));
            if (wet) layer.layer("water").polygon(Map.of("class","lake"), rect);
            else layer.layer("landuse").polygon(Map.of("class","park"), rect);
            var tile = read(lots(layer));
            assertEquals(wet ? 2 : 1, tile.roads.size());
            var src = new CitySource((x,y) -> new CityTiles.Snapshot("test", tile),
                    MercatorGrid.UNIT, true, null, true, true);
            for (int width : new int[]{16,64,128}) {
                var mask = src.query(mid-8,mid-8,width,true).waterfront();
                assertEquals(wet ? CityWaterfront.LAKE : PLAZA | CityWaterfront.GRASS | CityWaterfront.PARK,
                        mask.flags(mid,mid));
                if (width == 128) assertEquals(CityWaterfront.PEDESTRIAN, mask.flags((int)(352*UNIT),mid));
            }
        }
    }
}
