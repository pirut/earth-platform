package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityTowerParentsTest {
    private static Building part(long id, double x, double z, double w, double d, int height, int base,
                                 String mapped, String parent, String facade, String roof) {
        var ring = new double[]{x, z, x + w, z, x + w, z + d, x, z + d};
        var details = new BuildingDetails("part-" + id, parent, false, "", "", height, 0,
                facade, "", roof, "", "", 0, List.of());
        return new Building(id, List.of(ring), height, base, mapped, null,
                new BuildingShape(id, false, true, null, details));
    }

    private static Building tube(long id, int x, int height, String parent, String mapped) {
        return part(id, x, 0, 24, 24, height, 0, mapped, parent, "", "");
    }

    @Test void v5SurveyedPartsOnlyReuseTheSameParentAndCourtyards() {
        var parent = tube(1, 0, 200, "a", "");
        var other = tube(1, 0, 200, "b", "");
        var court = new double[]{3,3, 3,8, 8,8, 8,3};
        var rings = List.of(parent.rings().getFirst(), court);
        var part = new Building(3, rings, 40, 0, "", parent);
        var copy = new Building(3, List.of(rings.getFirst().clone(), court.clone()), 40, 0, "", parent);
        var differentParent = new Building(3, rings, 40, 0, "", other);
        var filled = new Building(3, parent.rings(), 40, 0, "", parent);
        assertEquals(CityBuildingKey.of(part, true), CityBuildingKey.of(copy, true));
        for (var variant : List.of(differentParent, filled)) {
            assertNotEquals(CityBuildingKey.of(part, true), CityBuildingKey.of(variant, true));
            assertEquals(CityBuildingKey.of(part, false), CityBuildingKey.of(variant, false));
        }
    }

    @Test void v5SharedWallsFollowTheRequestedVerticesAndParentInEitherOrder() {
        var left = tube(1, 0, 200, "a", "");
        var right = tube(2, 24, 355, "a", "");
        var split = new Building(1, List.of(new double[]{0,0, 24,0, 24,10, 24,24, 0,24}),
                200, 0, "", null, left.shape());
        var unrelated = tube(1, 0, 200, "b", "");
        for (var order : List.of(List.of(left, split, unrelated), List.of(unrelated, split, left))) {
            var towers = new CityTowers((x, z, width) -> List.of(left, right), true);
            for (var part : order) {
                var member = towers.member(part);
                if (part == unrelated) {
                    assertNull(member);
                    continue;
                }
                var walls = member.shared()[0];
                assertEquals(part == left ? 4 : 5, walls.length);
                assertArrayEquals(new double[]{0, part == left ? 24 : 10, 355}, walls[2]);
                if (part == split) assertArrayEquals(new double[]{0, 14, 355}, walls[3]);
            }
        }
    }

    @Test void willisPartsKeepTheirOwnHeightsAndMastsOnlyBorrowGround() {
        // The parent estimate is 31.1 m, rounded to the metre in BuildingDetails.
        var outline = new BuildingDetails("willis", "", true, "", "", 31, 0,
                "white", "", "", "", "", 0, List.of());
        var parent = new Building(1, List.of(new double[]{0,0,72,0,72,24,0,24}), 31, 0, "", null,
                new BuildingShape(1, false, true, null, outline));
        var west = part(2, 0, 0, 24, 24, 200, 0, "", "willis", " BLACK ", "");
        var centre = tube(3, 24, 442, "willis", "");
        var east = tube(4, 48, 355, "willis", "");
        var a = part(5, 27, 8, 4.5, 4.5, 527, 442, "white", "other", "", "pyramidal");
        var b = part(6, 39, 8, 4.5, 4.5, 527, 442, "white", "", "", "pyramidal");
        var map = List.of(parent, west, centre, east, a, b);
        for (var order : List.of(map, map.reversed())) {
            var towers = new CityTowers((x, z, width) -> order);
            for (var part : order) {
                var m = towers.member(part);
                if (part == parent) {
                    assertNull(m);
                    continue;
                }
                assertNotNull(m);
                assertEquals(36, m.datumX());
                assertEquals(12, m.datumZ());
                if (part == a || part == b) {
                    assertEquals(CityTowers.Role.SPIRE, m.role());
                    assertEquals(part.id(), m.key());
                    assertEquals("", m.facadeColor());
                    assertNull(m.shared());
                    assertEquals(527, part.height());
                } else {
                    assertTrue(m.joined());
                    assertEquals(centre.id(), m.key());
                    assertEquals("black", m.facadeColor());
                    assertEquals(72 * 24, m.area());
                }
            }
            // The two interior runs on the centre tube end at the actual neighbouring roofs.
            var walls = towers.member(centre).shared()[0];
            assertArrayEquals(new double[]{0, 24, 200}, walls[0]);
            assertArrayEquals(new double[]{0, 24, 355}, walls[2]);
            assertEquals(442, towers.member(west).shared()[0][2][2]);
        }
    }

    private static void separate(Building... parts) {
        var map = List.of(parts);
        for (var order : List.of(map, map.reversed())) for (var first : order) {
            var towers = new CityTowers((x, z, width) -> order);
            assertNull(towers.member(first));
            for (var b : order) assertNull(towers.member(b));
        }
    }

    @Test void aSharedParentAloneCanUnifyTheFacadeAlongAWall() {
        var left = tube(1, 0, 200, "a", "");
        var right = tube(2, 24, 355, "a", "");
        var towers = new CityTowers((x, z, w) -> List.of(right, left));
        for (var b : List.of(left, right)) {
            var member = towers.member(b);
            assertTrue(member.joined());
            assertEquals(right.id(), member.key());
            assertEquals("", member.facadeColor());
        }
    }

    @Test void aParentCannotSupplyAWallOrEraseContradictoryEvidence() {
        var left = tube(1, 0, 200, "a", "");
        separate(left, tube(2, 26, 355, "a", ""));
        separate(left, tube(2, 10, 355, "a", "")); // Overlapping, both interiors on the same side.
        separate(left, part(2, 24, 24, 24, 24, 355, 0, "", "a", "", ""));
        separate(left, part(2, 24, 0, 24, 24, 355, 10, "", "a", "", ""));
        separate(left, tube(2, 24, 31, "a", ""));
        separate(left, tube(2, 24, 355, "", ""));
        separate(tube(1, 0, 200, "a", "black"), tube(2, 24, 355, "b", "black"));
        var black = part(1, 0, 0, 24, 24, 200, 0, "black", "a", "white", "");
        var white = part(2, 24, 0, 24, 24, 355, 0, "", "a", "white", "");
        separate(black, white);
        separate(black, tube(2, 24, 355, "a", ""), tube(3, 48, 442, "a", "white"));
        var blank = tube(2, 24, 355, "a", "");
        assertEquals("black", new CityTowers((x, z, w) -> List.of(black, blank)).member(blank).facadeColor());
    }

    @Test void aColourMatchCanStillJoinUnlessItBridgesDifferentParents() {
        var left = tube(1, 0, 200, "a", "black");
        var middle = new Building(2, tube(2, 24, 442, "", "").rings(), 442, 0, " BLACK ");
        var right = tube(3, 48, 355, "b", "black");
        var pair = new CityTowers((x, z, w) -> List.of(left, middle));
        assertEquals(middle.id(), pair.member(left).key());
        separate(left, middle, right);

        // Evict windows, components and members, then enter the same chain from the other end.
        var towers = new CityTowers((x, z, w) -> x < 512 ? List.of(left, middle, right)
                : List.of(tube(x, x + 32, 100, "", "")));
        assertNull(towers.member(left));
        for (int i = 1; i <= 8300; i++) {
            int x = i * 512;
            assertNull(towers.member(tube(x, x + 32, 100, "", "")));
        }
        assertNull(towers.member(right));
        assertNull(towers.member(middle));
        assertNull(towers.member(left));
    }

    @Test void aNestedPartCannotBorrowAnUnrelatedHostOrItsGroupsAnchor() {
        var nested = part(5, 4, 4, 8, 8, 205, 0, "black", "b", "", "");
        var tagged = tube(1, 0, 200, "a", "black");
        separate(tagged, nested);
        // Even a height and colour match cannot make the nested feature a clip of its host.
        var clip = part(6, 4, 4, 8, 8, 200, 0, "black", "b", "", "");
        var host = tube(1, 0, 200, "", "black");
        var anchor = tube(2, 24, 442, "", "black");
        var end = tube(3, 48, 355, "a", "black");
        var other = tube(4, -24, 355, "c", "black");
        separate(other, host, anchor, end, nested);
        var map = List.of(host, anchor, end, nested, clip);
        for (var order : List.of(map, map.reversed())) {
            var towers = new CityTowers((x, z, w) -> order);
            for (var b : order) {
                if (b == nested || b == clip) assertNull(towers.member(b));
                else assertEquals(anchor.id(), towers.member(b).key());
            }
        }
    }
}
