package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Podium;
import io.earthplatform.geography.globe.CityTile.Building;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CityPodiumsTest {
    private static final int[] PLATFORM = {100,100, 120,100, 140,100, 160,100, 180,100, 200,100, 200,200, 100,200};
    private static final int[] TOWER = rect(130, 130, 170, 170);
    private static final int[] FAR = rect(500, 500, 600, 600);

    private static int[] rect(int x, int z, int right, int bottom) {
        return new int[]{x,z, right,z, right,bottom, x,bottom};
    }

    private static Building part(long id, int base, int height, int[]... rings) {
        return new Building(List.of(rings), height, base, "", id, false);
    }

    private static CityTile tile(int[] platform, int[] outline, int[] tower) {
        CityTile tile = new CityTile();
        tile.buildings.add(part(1, 7, 12, platform));
        tile.outlines.add(part(2, 0, 7, outline.clone()));
        tile.buildings.add(part(3, 14, 22, tower));
        return tile;
    }

    private static CityTile tile() { return tile(PLATFORM, PLATFORM, TOWER); }

    private static List<CityPodiums.Match> match(CityTile tile) {
        return CityPodiums.match(tile, Set.of());
    }

    private static void check(CityTile tile, int expected) {
        assertEquals(expected, match(tile).size());
        Collections.reverse(tile.buildings);
        Collections.reverse(tile.outlines);
        assertEquals(expected, match(tile).size(), "reverse order");
    }

    private static Mvt.LayerBuilder fixture() {
        return new Mvt().layer("building")
                .polygon(1, Map.of("render_min_height", 7, "render_height", 12, "colour", "stone"), PLATFORM)
                .polygon(2, Map.of("hide_3d", 1, "render_height", 7), PLATFORM)
                .polygon(3, Map.of("render_min_height", 14, "render_height", 22), TOWER);
    }

    private static List<CitySource.Building> query(CityTile tile, Map<Integer, BuildingDetails> details,
                                                    boolean v5, int row) {
        var source = new CitySource((x, y) -> new CityTiles.Snapshot("test", tile, details),
                MercatorGrid.UNIT, true, null, true, v5);
        int z = (int) Math.round((row - 8192) * MercatorGrid.UNIT.worldWidthBlocks() / CityTiles.SIDE);
        return source.query(85, z + 85, 4).buildings();
    }

    @Test void onlyV5MarksBothOriginalOrdinalsAndLeavesClassificationAlone() throws Exception {
        var bytes = fixture().layer("poi").point(1, Map.of("class", "shop"), 150, 150).build();
        assertTrue(CityTile.read(bytes, false, true).podiums.isEmpty());
        assertTrue(CityTile.read(bytes, true).podiums.isEmpty());
        var tile = CityTile.read(bytes, true, true);
        assertTrue(tile.outlines.isEmpty() && tile.uses.isEmpty() && tile.structures(8192).isEmpty());
        assertTrue(tile.shops.isEmpty() && tile.matches.isEmpty());
        assertEquals(List.of(new CityPodiums.Match(0, 1, 400, 20_000, 3200)), tile.podiums);
        var before = query(tile, Map.of(), false, 8192);
        var after = query(tile, Map.of(), true, 8192);
        assertEquals(2, after.size());
        for (int i = 0; i < 2; i++) {
            var a = before.get(i);
            var b = after.get(i);
            assertNull(a.shape().podium());
            assertEquals(new Podium(1, i == 0), b.shape().podium());
            assertEquals(a.id(), b.id());
            assertEquals(a.shape().sourceId(), b.shape().sourceId());
            assertEquals(a.height(), b.height());
            assertEquals(a.base(), b.base());
            assertEquals(a.colour(), b.colour());
            assertEquals(a.parent(), b.parent());
            assertArrayEquals(a.rings().getFirst(), b.rings().getFirst());
        }
        for (var s : List.of(new BuildingShape(1, false, true), new BuildingShape(1, false, true, null),
                new BuildingShape(1, false, true, null, null), new BuildingShape(1, false, true, null, null, null),
                new BuildingShape(1, false, true, null, null, null, true))) assertNull(s.podium());
    }

    @Test void singleVisibleIdsOnlyAndPyramidEvidenceIncludesHiddenIds() throws Exception {
        for (int id : List.of(1, 2, 3)) {
            var poi = fixture().layer("poi").point(id, Map.of("class", "library"), 800, 800);
            assertTrue(CityTile.read(poi.build(), true, true).podiums.isEmpty());
            // Conflicting tags leave OTHER. Only the pyramid set still vetoes a hidden outline.
            poi.point(id, Map.of("class", "attraction", "subclass", "attraction", "name", "Stone Pyramid"), 900, 900);
            assertTrue(CityTile.read(poi.build(), true, true).podiums.isEmpty());
        }
        for (int id : List.of(1, 3)) {
            var bytes = fixture().polygon(id, Map.of(), FAR).build();
            assertTrue(CityTile.read(bytes, true, true).podiums.isEmpty());
        }
        assertEquals(1, CityTile.read(fixture().polygon(2, Map.of("hide_3d", 1, "render_height", 8), FAR)
                .build(), true, true).podiums.size());
        for (int id : List.of(0, 1, 3)) {
            var tile = tile();
            tile.outlines.set(0, part(id, 0, 8, PLATFORM));
            check(tile, 0);
        }
        var tile = tile();
        tile.buildings.set(0, part(0, 7, 12, PLATFORM));
        check(tile, 0);
        tile = tile();
        tile.buildings.set(1, part(0, 14, 22, TOWER));
        check(tile, 0);
    }

    @Test void baseAndThicknessLimitsAreInclusive() {
        for (int base : List.of(2, 3, 16, 17)) for (int depth : List.of(1, 12, 13)) {
            var tile = tile();
            int h = base + depth;
            tile.buildings.set(0, part(1, base, h, PLATFORM));
            tile.outlines.set(0, part(2, 0, base, PLATFORM.clone()));
            tile.buildings.set(1, part(3, h + 2, h + 10, TOWER));
            check(tile, base >= 3 && base <= 16 && depth <= 12 ? 1 : 0);
        }
        for (var bad : List.of(part(3, 7, 22, TOWER), part(3, 15, 22, TOWER), part(3, 14, 21, TOWER))) {
            var tile = tile();
            tile.buildings.set(1, bad);
            check(tile, 0);
        }
        for (var bad : List.of(part(2, 1, 7, PLATFORM), part(2, 0, 6, PLATFORM))) {
            var tile = tile();
            tile.outlines.set(0, bad);
            check(tile, 0);
        }
    }

    @Test void ambiguityInEitherRoleIsSimultaneousAndPrecedesMetreChecks() {
        var tile = tile();
        tile.outlines.add(part(2, 0, 7, PLATFORM.clone()));
        check(tile, 0);
        tile = tile();
        tile.buildings.add(part(4, 13, 25, rect(170, 170, 184, 190))); // 280 units², under 100 m²
        check(tile, 0);
        tile = tile();
        tile.buildings.add(part(4, 7, 12, PLATFORM.clone()));
        check(tile, 0);
        tile = tile();
        tile.buildings.add(part(4, 7, 12, PLATFORM.clone()));
        tile.buildings.add(part(5, 14, 22, TOWER.clone()));
        check(tile, 0);
    }

    @Test void noHolesNoClippedCopiesAndNoSelfContact() {
        int[] hole = {110,110, 110,115, 115,115, 115,110};
        for (int id : List.of(1, 2, 3)) {
            var tile = tile();
            if (id == 1) tile.buildings.set(0, part(1, 7, 12, PLATFORM, hole));
            if (id == 2) tile.outlines.set(0, part(2, 0, 7, PLATFORM, hole));
            if (id == 3) tile.buildings.set(1, part(3, 14, 22, TOWER, hole));
            check(tile, 0);
        }
        for (int offset : List.of(-36, -35, 3831, 3832)) {
            int[] ring = shift(PLATFORM, offset), tower = shift(TOWER, offset);
            check(tile(ring, ring, tower), offset == -35 || offset == 3831 ? 1 : 0);
        }
        for (int[] r : List.of(
                new int[]{120,120, 180,120, 120,180},
                new int[]{120,120, 120,180, 180,180, 180,120},
                new int[]{120,120, 180,120, 180,180, 120,180, 120,120},
                new int[]{120,120, 180,120, 170,120, 180,180, 120,180},
                new int[]{120,120, 180,120, 180,180, 150,120, 120,180},
                new int[]{120,120, 180,120, 180,180, 130,140, 180,120, 120,180},
                new int[]{120,120, 180,120, 140,180, 170,180, 120,150},
                rect(100, 120, 160, 180))) check(tile(PLATFORM, PLATFORM, r), 0);
        int[] malformed = {100,100, 120,100, 140,100, 160,100, 180,100, 200,100, 200,200, 100,200, 100,180, 100,190};
        check(tile(malformed, malformed, TOWER), 0);
        check(tile(PLATFORM, malformed, TOWER), 0);
    }

    private static int[] shift(int[] r, int offset) {
        return Arrays.stream(r).map(i -> i + offset).toArray();
    }

    @Test void concaveEdgesCannotLeaveEitherRingEvenWithAllTowerVerticesInside() {
        int[] notch = {100,100, 140,100, 140,150, 155,150, 155,100, 200,100, 200,200, 100,200};
        check(tile(notch, notch, TOWER), 0);
        check(tile(notch, notch, rect(120, 150, 180, 180)), 0);
        check(tile(notch, notch, rect(120, 151, 180, 180)), 1);
        int[] smallNotch = notch.clone();
        smallNotch[5] = smallNotch[7] = 151;
        check(tile(notch, smallNotch, rect(120, 151, 180, 180)), 0);
    }

    @Test void directedEdgesIncludeClosureAndHalfStepCoverageUsesExactCoordinates() {
        int[] o = {100,100, 150,100, 200,100, 200,200, 100,200};
        check(tile(o, o, TOWER), 1);
        check(tile(rect(100,100,200,200), o, TOWER), 0);
        int[] split = {100,100, 125,100, 150,100, 175,100, 200,100, 200,200, 100,200};
        assertEquals(300, match(tile(o, split, TOWER)).getFirst().shared());
        int[] twice = {100,100, 125,100, 150,100, 175,100, 200,100, 200,150, 200,200, 100,200};
        check(tile(o, twice, TOWER), 0);
        // The vertex and its two half-unit midpoints miss. Exactly 9 of 12 are still covered.
        int[] p = {100,100, 150,100, 200,100, 200,200, 151,201, 100,200};
        check(tile(p, o, TOWER), 1);
        int[] more = {100,100, 150,100, 200,100, 200,200, 155,201, 145,201, 100,200};
        check(tile(more, o, TOWER), 0);
        p[9] = 202;
        check(tile(p, o, TOWER), 0);
    }

    @Test void oneUnitSquareCanMeetADiagonalAtItsCornerAndLargeProductsStayExact() {
        int[] o = {100,100, 125,100, 150,100, 175,100, 200,100, 200,150, 150,200, 100,200};
        int[] p = {100,100, 125,100, 150,100, 175,100, 200,100, 200,150, 176,176, 150,200, 100,200};
        check(tile(p, o, TOWER), 1); // The square meets x + z = 350 only at (175,175).
        p[12]++;
        check(tile(p, o, TOWER), 0);
        // The long diagonal needs a scaled cross product larger than Integer.MAX_VALUE.
        int[] large = {65,65, 200,65, 300,65, 400,65, 4031,65, 4031,100, 100,4031, 65,4031};
        check(tile(large, large, TOWER), 1);
    }

    @Test void rejectNarrowDeepNotchesAndLobesEvenWithManySharedVertices() {
        for (int depth : List.of(1, 2, 15)) {
            int[] o = {100,100, 120,100, 140,100, 160,100, 180,100, 200,100, 200,200,
                    115,200, 115,200-depth, 114,200-depth, 114,200, 100,200};
            check(tile(PLATFORM, o, TOWER), depth == 1 ? 1 : 0);
        }
        int[] facade = new int[2 * 40];
        for (int i = 0; i < 40; i++) {
            facade[2*i] = 100 + 2*i;
            facade[2*i+1] = 100;
        }
        int[] p = Arrays.copyOf(facade, facade.length + 14);
        System.arraycopy(new int[]{200,100, 200,200, 155,200, 155,210, 145,210, 145,200, 100,200},
                0, p, facade.length, 14);
        int[] o = Arrays.copyOf(facade, facade.length + 6);
        System.arraycopy(new int[]{200,100, 200,200, 100,200}, 0, o, facade.length, 6);
        check(tile(p, o, TOWER), 0);
        check(tile(o, p, TOWER), 1);
    }

    @Test void lowerPartsMayShareOnlyOneEndpoint() {
        for (int[] lower : List.of(PLATFORM, TOWER, rect(90, 90, 210, 210), rect(200, 100, 250, 200),
                rect(180, 190, 240, 220), rect(200, 120, 240, 180), new int[]{200,150, 230,120, 230,180},
                new int[]{100,100, 120,110, 110,120}, new int[]{100,100, 130,70, 200,100, 150,90},
                new int[]{200,200, 215,210, 210,210, 220,210, 210,220})) {
            for (int base : List.of(0, 6)) {
                var tile = tile();
                tile.buildings.add(part(0, base, base + 1, lower));
                check(tile, 0);
            }
        }
        var tile = tile();
        tile.buildings.add(part(0, 0, 3, rect(70, 70, 100, 100)));
        tile.buildings.add(part(0, 0, 3, rect(200, 200, 230, 230)));
        tile.buildings.add(part(0, 7, 9, PLATFORM));
        tile.buildings.add(part(0, 0, 3, FAR, FAR));
        check(tile, 1);
        tile.buildings.add(part(0, 0, 3, FAR, TOWER));
        check(tile, 0);
    }

    private static BuildingDetails details(String parent, String except) {
        return new BuildingDetails("part", parent, except.equals("parts"), except.equals("kind") ? "office" : "",
                except.equals("subtype") ? "retail" : "", 55, 14, "grey", "glass",
                except.equals("shape") ? "flat" : "", except.equals("color") ? "blue" : "",
                except.equals("material") ? "tile" : "", except.equals("rise") ? 1 : 0, List.of("data"));
    }

    @Test void plainOverturePartsSurviveAndConflictsRejectBothWithoutRemovingDetails() throws Exception {
        var tile = CityTile.read(fixture().build(), true, true);
        var plain = details("family", "");
        for (var records : List.of(Map.of(0, plain), Map.of(1, plain), Map.of(0, plain, 1, plain))) {
            var lots = query(tile, records, true, 8192);
            assertEquals(2, lots.size());
            for (int i = 0; i < 2; i++) {
                assertSame(records.get(i), lots.get(i).details());
                assertEquals(new Podium(1, i == 0), lots.get(i).shape().podium());
            }
        }
        for (String conflict : List.of("kind", "subtype", "parts", "shape", "color", "material", "rise",
                "other", "blank", "case")) {
            String parent = switch (conflict) {
                case "other" -> "other";
                case "blank" -> "  ";
                case "case" -> "Family";
                default -> "family";
            };
            for (int side : List.of(0, 1)) {
                var records = Map.of(side, details(parent, conflict), 1-side, plain);
                var lots = query(tile, records, true, 8192);
                for (int i = 0; i < 2; i++) {
                    assertNull(lots.get(i).shape().podium(), conflict);
                    assertSame(records.get(i), lots.get(i).details());
                }
            }
        }
    }

    @Test void metreThresholdsAtTwoLatitudesAndMissingOrCutLots() throws Exception {
        var exact = new CityPodiums.Match(0, 1, 48, 2000, 800);
        assertTrue(exact.fits(.5));
        assertFalse(exact.fits(Math.nextDown(.5)));
        assertTrue(new CityPodiums.Match(0, 1, 48, 200_000, 800).fits(.5));
        assertFalse(new CityPodiums.Match(0, 1, 48, 200_001, 800).fits(.5));
        assertFalse(new CityPodiums.Match(0, 1, 48, 1999, 800).fits(.5));
        assertFalse(new CityPodiums.Match(0, 1, 48, 2000, 799).fits(.5));
        assertFalse(new CityPodiums.Match(0, 1, 47, 2000, 800).fits(.5));
        var tile = CityTile.read(fixture().build(), true, true);
        for (var m : List.of(new CityPodiums.Match(0, 1, 41, 20_000, 3200),
                new CityPodiums.Match(0, 1, 400, 1410, 600), new CityPodiums.Match(0, 1, 400, 20_000, 570))) {
            tile.podiums = List.of(m);
            assertNotNull(query(tile, Map.of(), true, 8192).getFirst().shape().podium());
            assertNull(query(tile, Map.of(), true, 6000).getFirst().shape().podium());
        }
        for (int side : List.of(0, 1)) for (int x : List.of(150, -64)) {
            var stale = CityTile.read(fixture().build(), true, true);
            var b = stale.buildings.get(side);
            stale.buildings.set(side, part(b.sourceId(), b.base(), b.height(), rect(x, 120, 150, 180)));
            var lots = query(stale, Map.of(), true, 8192);
            assertFalse(lots.isEmpty());
            for (var lot : lots) assertNull(lot.shape().podium());
        }
    }

    private static int[] traced(int start, int divisions, int step, int longer) {
        int[] r = new int[8 * divisions];
        int x = start, z = start, i = 0;
        for (int side = 0; side < 4; side++) for (int j = 0; j < divisions; j++) {
            r[i++] = x;
            r[i++] = z;
            int length = step + (side % 2 == 0 && j < longer ? 8 : 0);
            switch (side) {
                case 0 -> x += length;
                case 1 -> z += length;
                case 2 -> x -= length;
                case 3 -> z -= length;
            }
        }
        return r;
    }

    @Test void exactPrechargeForTwoLong128VertexRingsAndThirtyTwoTowerVertices() {
        // Each of the two 1,392-unit boundaries has 30 edges of length 17 and 98 of length 9.
        // Simplicity + pair + both perimeter scans + tower costs exactly 262,144.
        int samples = 30 * 6 + 98 * 4;
        assertEquals(262_144, 2 * 128 * 128 + 32 * 32 + 4 * 128 * 128 + 256 * samples + 2 * 32 * 256);
        for (int longer : List.of(15, 16)) {
            int[] p = traced(100, 32, 9, longer);
            var tile = tile(p, p, traced(150, 8, 10, 0));
            check(tile, longer == 15 ? 1 : 0);
            if (longer == 15) {
                var m = match(tile).getFirst();
                assertEquals(1392, m.shared());
                assertTrue(m.fits(.4));
            }
        }
        int[] tooMany = Arrays.copyOf(traced(100, 32, 5, 0), 258);
        tooMany[256] = 100;
        tooMany[257] = 103;
        check(tile(tooMany, tooMany, TOWER), 0);
        check(tile(PLATFORM, PLATFORM, traced(110, 32, 2, 0)), 1);
    }

    @Test void evenAnEarlyFailedSampleChargesBothPerimetersAndCancelsOtherMatches() {
        var tile = tile();
        int[] p = traced(1000, 32, 24, 0);
        int[] o = p.clone();
        p[3] -= 4;
        tile.buildings.add(part(4, 7, 12, p));
        tile.outlines.add(part(5, 0, 7, o));
        // No tower under this second pair. Geometry alone exceeds the cap before the first rejection.
        check(tile, 0);
    }

    private static CityTile budgetTile() {
        var tile = tile();
        // Keep the taller part out of the platform pool for exact candidate counts.
        tile.buildings.set(1, part(3, 14, 30, TOWER));
        return tile;
    }

    @Test void comparisonCapIncludesDisjointPairsAndEveryTowerConsidered() {
        var tile = budgetTile();
        for (int i = 0; i < 63; i++) tile.buildings.add(part(10 + i, 7, 12, FAR));
        for (int i = 0; i < 1022; i++) tile.outlines.add(part(99, 0, 7, shift(FAR, 300)));
        for (int i = 0; i < 63; i++) tile.buildings.add(part(100 + i, 14, 30, FAR));
        check(tile, 1); // 64 * 1023 + 64
        tile.buildings.add(part(999, 14, 30, FAR));
        check(tile, 0);
    }

    @Test void candidateAndSlotLimitsAreInclusive() {
        for (int cap : List.of(64, 512, 1024)) {
            var tile = budgetTile();
            for (int i = 1; i <= cap; i++) {
                if (i == cap) check(tile, 1);
                if (cap == 64) tile.buildings.add(part(10 + i, 7, 12, FAR));
                if (cap == 512) tile.buildings.add(part(10 + i, 14, 30, FAR));
                if (cap == 1024) tile.outlines.add(part(10 + i, 0, 7, FAR));
            }
            check(tile, 0);
        }
        var tile = budgetTile(); // 8 + 8 + 4
        for (int i = 0; i < 127; i++) tile.outlines.add(part(4, 0, 7, traced(600, 32, 3, 0)));
        tile.outlines.add(part(5, 0, 7, traced(600, 27, 3, 0)));
        check(tile, 1); // 20 + 127 * 128 + 108
        tile.outlines.add(part(6, 0, 7, FAR));
        check(tile, 0);
    }

    @Test void lowerRecordVisitsChargeTheWholeListButBoundsAreReadOnce() {
        var tile = tile();
        for (int i = 1; i < 4; i++) {
            int[] p = shift(PLATFORM, 200 * i);
            tile.buildings.add(part(10 + i, 7, 12, p));
            tile.outlines.add(part(20 + i, 0, 7, p.clone()));
            tile.buildings.add(part(30 + i, 14, 22, shift(TOWER, 200 * i)));
        }
        for (int i = 8; i < 65_536; i++) tile.buildings.add(part(0, 0, 6, traced(1500, 2, 4, 0)));
        check(tile, 4);
        tile.buildings.add(part(0, 0, 6, FAR));
        check(tile, 0);
    }

    @Test void lowerBoundsCoordinateLimitIsInclusiveEvenForDisjointBoxes() {
        var tile = tile();
        // Exercise the matcher limit directly, beyond the smaller MVT decoder limit.
        int[] remote = new int[100_000];
        Arrays.fill(remote, 3000);
        for (int i = 0; i < 40; i++) tile.buildings.add(part(0, 0, 5, remote));
        check(tile, 1);
        tile.buildings.add(part(0, 0, 5, FAR));
        check(tile, 0);
    }

    @Test void alreadyVetoedPlatformStillChargesEveryOverlappingLowerBox() {
        var tile = tile();
        int[] other = shift(PLATFORM, 500);
        tile.buildings.add(part(4, 7, 12, other));
        tile.outlines.add(part(5, 0, 7, other.clone()));
        tile.buildings.add(part(6, 14, 22, shift(TOWER, 500)));
        tile.buildings.add(part(0, 0, 5, TOWER));
        check(tile, 1);
        int[] dense = new int[40_000];
        Arrays.fill(dense, 150);
        tile.buildings.add(part(0, 0, 5, dense));
        check(tile, 0);
    }
}
