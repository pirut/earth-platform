package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CityStructures.Part;
import io.earthplatform.geography.globe.CityTile.Building;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.earthplatform.geography.globe.CitySource.Use.*;
import static io.earthplatform.geography.globe.OvertureLandmarks.validOwner;
import static org.junit.jupiter.api.Assertions.*;

class OvertureLandmarksTest {
    private static final String OSM = "[{\"dataset\":\"OpenStreetMap\",\"license\":\"ODbL-1.0\"}]";
    private static final int[] EAST = box(3684, 500, 4119, 900);
    private static final int[] WEST = box(-39, 500, 100, 640);
    private static final int[] HOUSE = box(250, 250, 275, 280);
    private static final Map<String, Object> PYRAMID = Map.of("id", "p", "height", 139, "sources", OSM,
            "roof_shape", "pyramidal", "roof_height", 138);
    private static final Map<String, Object> DOME_TAGS = Map.of("id", "d", "height", 110, "min_height", 60,
            "sources", OSM, "building_id", "hall", "roof_shape", "dome", "roof_height", 33);

    private static int[] box(int l, int t, int r, int b) {
        return new int[]{l,t, r,t, r,b, l,b};
    }

    private static Building pyramid(int[] ring) {
        return new Building(List.of(ring), 139, 0, "", 1, true);
    }

    private static CityTile city(Building... buildings) {
        var tile = new CityTile();
        tile.buildings.addAll(List.of(buildings));
        return tile;
    }

    private static byte[] feature(Map<String, Object> tags, int[]... rings) {
        return new Mvt().layer("building").polygon(tags, rings).build();
    }

    private static Map<Integer, BuildingDetails> match(CityTile city, byte[] data) throws IOException {
        return OvertureBuildings.match(city, 8192, data);
    }

    @Test void acceptsOneSignedEdgeAndCyclicRotationOnly() throws Exception {
        for (int[] ring : List.of(EAST, WEST, box(100, -63, 200, 65), box(100, 4031, 200, 4159))) {
            int[] rotated = {ring[2],ring[3], ring[4],ring[5], ring[6],ring[7], ring[0],ring[1]};
            for (int[] copy : List.of(ring, rotated)) {
                var bytes = feature(PYRAMID, copy);
                assertTrue(OvertureFeatures.read(bytes).isEmpty());
                var result = match(city(pyramid(ring)), bytes);
                assertEquals("p", result.get(0).id());
                assertEquals(List.of("OpenStreetMap"), result.get(0).datasets());
                assertThrows(UnsupportedOperationException.class, result::clear);
            }
        }
        var tile = city(pyramid(WEST));
        for (int[] near : List.of(box(-38, 500, 100, 640), box(-39, 500, 101, 640),
                new int[]{-39,500, 0,500, 100,500, 100,640, -39,640}))
            assertTrue(match(tile, feature(PYRAMID, near)).isEmpty());
        assertTrue(match(tile, new Mvt().layer("building", 8192).polygon(PYRAMID, WEST).build()).isEmpty());
    }

    @Test void limitsEvenASimpleOwnerTo192Vertices() throws Exception {
        for (int n : new int[]{192, 193}) {
            int[] ring = new int[2 * n];
            for (int i = 0; i < n - 2; i++) {
                ring[2*i] = -10 + i;
                ring[2*i+1] = 200;
            }
            ring[2*n-4] = ring[2*n-6];
            ring[2*n-3] = 300;
            ring[2*n-2] = -10;
            ring[2*n-1] = 300;
            assertEquals(n == 192, match(city(pyramid(ring)), feature(PYRAMID, ring)).containsKey(0));
        }
    }

    @Test void requiresThreeClearSidesAndASimpleClockwiseShell() throws Exception {
        for (int[] bad : List.of(box(-64, 100, 500, 200), box(3900, 200, 4160, 400),
                box(0, 100, 300, 200), box(3900, 100, 4096, 200), box(-10, -10, 300, 300),
                box(-1, 64, 500, 200), box(-1, 100, 500, 4032), box(-1, 100, 64, 200),
                box(-1, 100, 4032, 200), box(-39, 100, 38, 200), box(4073, 200, 4119, 400),
                new int[]{-10,100, -10,200, 100,200, 100,100},
                new int[]{-10,100, 100,100, 100,100, 100,200, -10,200},
                new int[]{-10,100, 100,100, 90,100, 100,200, -10,200},
                new int[]{-10,100, 100,100, 100,200, 50,100, -10,200},
                new int[]{-10,100, 100,100, 100,200, 10,80, -10,200},
                new int[]{-10,100, 100,100, 100,200, -10,200, 100,100, 50,120})) {
            assertTrue(match(city(pyramid(bad)), feature(PYRAMID, bad)).isEmpty(), Arrays.toString(bad));
        }
    }

    @Test void duplicateInEitherDirectionVetoesBeforeRoleOrRoofSelection() throws Exception {
        var other = new Building(List.of(WEST), 139, 0, "", 0, false);
        var owner = pyramid(WEST);
        for (var tile : List.of(city(owner, other), city(other, owner)))
            assertTrue(match(tile, feature(PYRAMID, WEST)).isEmpty());
        for (boolean first : List.of(true, false)) {
            for (String layer : List.of("building", "building_part")) {
                var duplicate = new HashMap<String, Object>(Map.of("id", "other", "sources", OSM,
                        "height", 139, "building_id", "parent"));
                for (int rise : new int[]{0, 140}) {
                    if (rise > 0) duplicate.put("roof_height", rise);
                    var mvt = new Mvt();
                    if (first) mvt.layer(layer).polygon(duplicate, WEST);
                    mvt.layer("building").polygon(PYRAMID, WEST);
                    if (!first) mvt.layer(layer).polygon(duplicate, WEST);
                    assertTrue(match(city(owner), mvt.build()).isEmpty());
                }
            }
        }
    }

    @Test void unsupportedSourcesAndNonCandidatesCannotVetoOrSupplyDetails() throws Exception {
        var wrong = new HashMap<>(PYRAMID);
        wrong.put("sources", OSM.replace("ODbL-1.0", "CC-BY-4.0"));
        var tile = city(pyramid(WEST));
        assertTrue(match(tile, feature(wrong, WEST)).isEmpty());
        int[] hole = {10,520, 10,550, 40,550, 40,520};
        var oversized = new int[2 * 193];
        oversized[0] = -5;
        var layer = new Mvt().layer("building").polygon(wrong, WEST).polygon(PYRAMID, WEST, hole)
                .polygon(PYRAMID, WEST, HOUSE).polygon(PYRAMID, oversized).polygon(PYRAMID, box(-64, 500, 100, 640));
        assertTrue(match(tile, layer.build()).isEmpty());
        assertEquals("p", match(tile, layer.polygon(PYRAMID, WEST).build()).get(0).id());
    }

    @Test void rechecksTheRawOwnerAndLocalRoleBeforeUsingPinnedDetails() throws Exception {
        var owner = pyramid(EAST);
        var p = match(city(owner), feature(PYRAMID, EAST)).get(0);
        assertTrue(validOwner(owner, null, p));
        assertFalse(validOwner(null, null, p));
        assertFalse(validOwner(owner, null, null));
        assertFalse(validOwner(pyramid(HOUSE), null, p));
        assertFalse(validOwner(new Building(List.of(EAST), 139, 0, "", 0, true), null, p));
        assertFalse(validOwner(new Building(List.of(EAST, HOUSE), 139, 0, "", 1, true), null, p));
        assertFalse(validOwner(new Building(List.of(EAST), 139, 1, "", 1, true), null, p));
        assertFalse(validOwner(new Building(List.of(EAST), 139, 0, "", 1, false), null, p));
        for (var change : List.of(Map.of("height", 140), Map.of("min_height", 1), Map.of("has_parts", 1),
                Map.of("roof_shape", "hipped"), Map.of("roof_height", 137))) {
            var tags = new HashMap<>(PYRAMID);
            tags.putAll(change);
            assertTrue(match(city(owner), feature(tags, EAST)).isEmpty(), change.toString());
        }
        var part = new HashMap<>(PYRAMID);
        part.put("building_id", "parent");
        assertTrue(match(city(owner), new Mvt().layer("building_part").polygon(part, EAST).build()).isEmpty());
        var b = new Building(List.of(WEST), 110, 60, "", 2, false);
        for (int rise : new int[]{1, 2, 33, 50, 51}) {
            var d = new BuildingDetails("d", "hall", false, "", "", 110, 0,
                    "", "", "dome", "", "", rise, List.of("OpenStreetMap"));
            assertEquals(rise >= 2 && rise <= 50, validOwner(b, new Part(DOME), d));
            assertFalse(validOwner(b, null, d));
            assertFalse(validOwner(b, new Part(DRUM), d));
            assertFalse(validOwner(owner, new Part(DOME), d));
        }
    }

    @Test void aNinthLocalOwnerVetoesOnlyTheEdgePass() throws Exception {
        var tile = city(new Building(List.of(HOUSE), 5, 0, ""));
        var layer = new Mvt().layer("building").polygon(Map.of("id", "house", "height", 8, "sources", OSM), HOUSE);
        for (int i = 0; i < 9; i++) {
            int[] ring = box(-20, 400 + 100*i, 90, 480 + 100*i);
            tile.buildings.add(pyramid(ring));
            layer.polygon(PYRAMID, ring);
            if (i == 7) assertEquals(9, match(tile, layer.build()).size());
        }
        for (var order : List.of(tile.buildings, tile.buildings.reversed())) {
            var result = match(city(order.toArray(Building[]::new)), layer.build());
            assertEquals(1, result.size());
            assertEquals("house", result.values().iterator().next().id());
        }
    }

    @Test void malformedRemainderCannotLoseAnInteriorMatchOrPublishAPrefix() throws Exception {
        var tile = city(pyramid(WEST), new Building(List.of(HOUSE), 5, 0, ""));
        for (boolean first : List.of(true, false)) {
            var layer = new Mvt().layer("building");
            if (first) layer.polygon(PYRAMID, WEST);
            // The strict pass exits on the first vertex. The optional pass finds a truncated delta.
            layer.addFeature(0, 3, PYRAMID, new Mvt.Msg().number(9).delta(-5).delta(200).number(26).number(128));
            layer.polygon(Map.of("id", "house", "height", 8, "sources", OSM), HOUSE);
            if (!first) layer.polygon(PYRAMID, WEST);
            var bytes = layer.build();
            assertEquals(Map.of(1, OvertureFeatures.read(bytes).getFirst().details()), match(tile, bytes));
        }
        assertThrows(IOException.class, () -> match(tile, new byte[]{26, 10}));
    }

    @Test void openRingsTrailingCommandsAndWideDeltasCannotMatch() throws Exception {
        var tile = city(pyramid(WEST));
        for (int close : new int[]{0, 7, 15}) {
            var geometry = new Mvt.Msg().number(9).delta(-39).delta(500).number(26)
                    .delta(139).delta(0).delta(0).delta(140).delta(-139).delta(0);
            if (close != 0) geometry.number(close);
            if (close == 15) geometry.number(9);
            var layer = new Mvt().layer("building");
            layer.addFeature(0, 3, PYRAMID, geometry);
            assertTrue(match(tile, layer.build()).isEmpty());
        }
        var geometry = new Mvt.Msg().number(9).delta(-39).delta(500).number(26);
        // A delta of 2^32 + 139 would become 139 if narrowed before validating.
        geometry.writeBytes(new byte[]{(byte) 0x96, (byte) 0x82, (byte) 0x80, (byte) 0x80, 32});
        geometry.delta(0).delta(0).delta(140).delta(-139).delta(0).number(15);
        var layer = new Mvt().layer("building");
        layer.addFeature(0, 3, PYRAMID, geometry);
        assertTrue(match(tile, layer.build()).isEmpty());
    }

    private static int[] octagon(int r, int a) {
        return new int[]{31-r,1000, 31-a,1000-a, 31,1000-r, 31+a,1000-a,
                31+r,1000, 31+a,1000+a, 31,1000+r, 31-a,1000+a};
    }

    @Test void realRowClassifiesTheDomeAndPinnedOrdinalsReopenWithoutRematching(@TempDir Path world)
            throws Exception {
        var ring = octagon(70, 49);
        byte[] ofm = new Mvt().layer("building")
                .polygon(1, Map.of("render_height", 36), box(-100, 800, 250, 1200))
                .polygon(2, Map.of("render_height", 60, "render_min_height", 36), ring)
                .polygon(3, Map.of("render_height", 110, "render_min_height", 60), ring)
                .polygon(4, Map.of("render_height", 116, "render_min_height", 110), octagon(10, 7))
                .polygon(5, Map.of("render_height", 139), EAST)
                .layer("poi").point(1, Map.of("class", "church"), 31, 1000)
                .point(5, Map.of("class", "attraction", "subclass", "archaeological_site", "name", "Pyramid"),
                        3900, 650).build();
        byte[] data = new Mvt().layer("building").polygon(PYRAMID, EAST)
                .layer("building_part").polygon(DOME_TAGS, ring).build();
        // At high latitude the drum is too narrow in metres for this local role.
        assertEquals(Set.of(4), OvertureBuildings.match(CityTile.read(ofm, true, true), 0, data).keySet());
        var fresh = new OvertureSnapshots(world, true,
                (x, y) -> new OvertureArchive.Tile("fixture", OvertureArchive.Outcome.DATA, data),
                OvertureBuildings::match);
        var tile = CityTile.read(ofm, true, true);
        var result = fresh.resolve(42, 8192, "edition", ofm, tile, () -> fail());
        assertEquals(Set.of(2, 4), result.keySet());
        assertEquals(DOME, tile.structures(8192).get(tile.buildings.get(2)).use());
        assertEquals("hall", result.get(2).parentId());
        assertEquals(33, result.get(2).roofHeight());
        assertEquals(138, result.get(4).roofHeight());
        Path file = world.resolve("cities/overture-buildings-v1/42/8192.ovb");
        byte[] pinned = Files.readAllBytes(file);
        var offline = new OvertureSnapshots(world, false, (x, y) -> fail(), (b, ty, raw) -> fail());
        assertEquals(result, offline.resolve(42, 8192, "edition", ofm, CityTile.read(ofm, true, true), () -> fail()));
        assertArrayEquals(pinned, Files.readAllBytes(file));
    }
}
