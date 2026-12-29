package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a building is used for, from hand-written tiles. One z14 tile unit is about 0.6 blocks here. */
class CityUseTest {
    @TempDir Path dir;
    private int worlds;

    private static byte[] poi(String kind, int... points) {
        return CityFixture.layer("poi", 1, new String[]{"class", kind, "subclass", kind}, points);
    }
    private static byte[] landuse(String kind, int x0, int z0, int x1, int z1) {
        return CityFixture.layer("landuse", 3, new String[]{"class", kind}, box(x0, z0, x1, z1));
    }
    private static int[] box(int x0, int z0, int x1, int z1) { return new int[]{x0,z0, x1,z0, x1,z1, x0,z1}; }

    /** Tiles either side of the meridian, south of the equator, with empty ones above. */
    private Path world(byte[] west, byte[] east) throws IOException {
        Path world = Files.createDirectories(dir.resolve("w" + worlds++));
        CityFixture.write(world, 8191, 8192, west);
        CityFixture.write(world, 8192, 8192, east);
        CityFixture.write(world, 8191, 8191, new byte[0]);
        CityFixture.write(world, 8192, 8191, new byte[0]);
        return world;
    }

    private static CitySource source(Path world, boolean uses) {
        return new CitySource(world, MercatorGrid.UNIT, false, null, uses);
    }

    private static CityUse only(CitySource source, int x, int z, int width) {
        var found = source.query(x, z, width).buildings();
        assertEquals(1, found.size(), "at " + x);
        return found.getFirst().use();
    }

    /** Asks from the west side and the east side, each first in a fresh source, then across the edge. */
    private static void bothSides(CityUse expected, Path world, int west, int east, int z) {
        for (int[] order : new int[][]{{west, east}, {east, west}}) {
            CitySource source = source(world, true);
            for (int x : order) assertEquals(expected, only(source, x, z, 4), "from " + x + " in order " + Arrays.toString(order));
        }
        assertEquals(expected, only(source(world, true), west, z, east - west + 4), "across the edge");
        assertEquals(CityUse.UNKNOWN, only(source(world, false), west, z, 4), "older styles don't read uses");
    }

    @Test void aBuildingOnATileEdgeHasOneUseFromEitherSide() throws Exception {
        // 160 x 60 units over the edge, cut by each tile at its 64-unit overlap.
        byte[] west = CityFixture.building(30, box(4016, 100, 4160, 160)), east = CityFixture.building(30, box(-64, 100, 80, 160));
        // Named in one tile only, beyond the other's overlap or not.
        bothSides(CityUse.HEALTH, world(CityFixture.join(west, poi("hospital", 4020, 130)), east), -40, 30, 75);
        bothSides(CityUse.HEALTH, world(west, CityFixture.join(east, poi("hospital", 75, 130))), -40, 30, 75);
        // Different uses each side: equal votes take the earlier use.
        bothSides(CityUse.LODGING, world(CityFixture.join(west, poi("office", 4020, 130)),
                CityFixture.join(east, poi("hotel", 70, 130))), -40, 30, 75);
        // An office in the overlap is in both tiles but is one vote, so it only ties with the shop.
        bothSides(CityUse.RETAIL, world(CityFixture.join(west, poi("office", 4090, 130)),
                CityFixture.join(east, poi("office", -6, 130), poi("shop", 70, 130))), -40, 30, 75);
        // Two offices outvote it.
        bothSides(CityUse.OFFICE, world(CityFixture.join(west, poi("office", 4090, 130, 4030, 120)),
                CityFixture.join(east, poi("office", -6, 130), poi("shop", 70, 130))), -40, 30, 75);
        // Land use is read at the whole footprint's centre, 8 units east of the edge here.
        byte[] longEast = CityFixture.building(30, box(-64, 100, 96, 160));
        bothSides(CityUse.INDUSTRIAL, world(CityFixture.join(west, landuse("residential", 3000, 0, 4096, 400)),
                CityFixture.join(longEast, landuse("industrial", 0, 0, 400, 400))), -40, 30, 75);
        // Points outside the footprint say nothing.
        bothSides(CityUse.UNKNOWN, world(CityFixture.join(west, poi("hospital", 4020, 190)), east), -40, 30, 75);
    }

    @Test void aBuildingOnATileEdgeHasOneOutlineFromEitherSide() throws Exception {
        int[][][] copies = {
                // Straight: the west has it whole, the east is cut at its overlap.
                {box(4030, 100, 4110, 120), box(-64, 100, 14, 120)},
                // Slanted, so the cut puts rounded points on the walls.
                {{4028, 100, 4118, 118, 4116, 130, 4026, 112}, {-64, 101, 22, 118, 20, 130, -64, 113}},
                // The east has it whole.
                {{4080, 100, 4160, 116, 4160, 137, 4076, 120}, {-16, 100, 104, 124, 100, 144, -20, 120}},
                // Neither has.
                {{4000, 100, 4160, 120, 4160, 140, 3998, 120}, {-64, 104, 104, 125, 102, 145, -64, 124}},
        };
        for (int i = 0; i < copies.length; i++) {
            Path world = world(CityFixture.building(9, copies[i][0]), CityFixture.building(9, copies[i][1]));
            Set<String> outlines = new HashSet<>();
            for (int[] order : new int[][]{{-20, 1}, {1, -20}}) {
                CitySource source = source(world, true);
                for (int x : order) {
                    var found = source.query(x, 58, 20).buildings();
                    assertEquals(1, found.size());
                    assertEquals(1, found.getFirst().rings().size());
                    assertTrue(found.getFirst().rings().getFirst().length <= 12, "points where the tile was cut: " + Arrays.toString(found.getFirst().rings().getFirst()));
                    outlines.add(found.getFirst().id() + Arrays.toString(found.getFirst().rings().getFirst()));
                }
            }
            assertEquals(1, outlines.size(), "case " + i + ": " + outlines);
        }
    }

    @Test void identicalFootprintsShareEvidenceMappedOnOneSideOnly() throws Exception {
        // Small enough for both tiles to hold it whole, so joining changes nothing about its shape.
        byte[] west = CityFixture.building(30, box(4066, 100, 4126, 160)), east = CityFixture.building(30, box(-30, 100, 30, 160));
        bothSides(CityUse.EDUCATION, world(CityFixture.join(west, poi("school", 4070, 130)), east), -14, 8, 75);
        bothSides(CityUse.EDUCATION, world(west, CityFixture.join(east, poi("school", 20, 130))), -14, 8, 75);
        bothSides(CityUse.CULTURE, world(CityFixture.join(west, poi("museum", 4070, 130)),
                CityFixture.join(east, poi("shop", 20, 130))), -14, 8, 75);
    }

    @Test void aBuildingInsideOneTileIgnoresItsCopyInTheNeighboursOverlap() throws Exception {
        byte[] west = CityFixture.join(CityFixture.building(30, box(4040, 100, 4090, 160)), landuse("retail", 3900, 0, 4096, 400));
        byte[] east = CityFixture.join(CityFixture.building(30, box(-56, 100, -6, 160)), poi("hospital", -20, 130));
        Path world = world(west, east);
        for (int[] order : new int[][]{{-20, 20}, {20, -20}}) {
            CitySource source = source(world, true);
            Set<CityUse> seen = new HashSet<>();
            for (int x : order) source.query(x, 62, 30).buildings().forEach(b -> seen.add(b.use()));
            assertEquals(Set.of(CityUse.RETAIL), seen);
        }
    }

    @Test void usesFallBackFromPointsToLandToSize() throws Exception {
        byte[] small = CityFixture.building(8, box(100, 100, 130, 130)), tall = CityFixture.building(30, box(100, 100, 130, 130)),
                wide = CityFixture.building(8, box(100, 100, 200, 200));
        record Case(CityUse expected, byte[] tile) {}
        for (Case c : List.of(
                new Case(CityUse.HOME, small), new Case(CityUse.UNKNOWN, tall), new Case(CityUse.UNKNOWN, wide),
                new Case(CityUse.INDUSTRIAL, CityFixture.join(small, landuse("industrial", 0, 0, 300, 300))),
                new Case(CityUse.UNKNOWN, CityFixture.join(tall, landuse("park", 0, 0, 300, 300))),
                new Case(CityUse.FOOD, CityFixture.join(small, landuse("industrial", 0, 0, 300, 300), poi("restaurant", 110, 110))),
                new Case(CityUse.HOME, CityFixture.join(small, poi("bus_stop", 110, 110))),
                // Overlapping land uses take the earlier one, whichever is drawn first.
                new Case(CityUse.EDUCATION, CityFixture.join(tall, landuse("residential", 0, 0, 300, 300), landuse("school", 50, 50, 250, 250))),
                new Case(CityUse.EDUCATION, CityFixture.join(tall, landuse("school", 50, 50, 250, 250), landuse("residential", 0, 0, 300, 300))))) {
            Path world = world(new byte[0], c.tile);
            assertEquals(c.expected, only(source(world, true), 62, 62, 8));
            assertEquals(CityUse.UNKNOWN, only(source(world, false), 62, 62, 8));
        }
    }

    private static byte[] tagged(String kind, String subclass, int... points) {
        return CityFixture.layer("poi", 1, new String[]{"class", kind, "subclass", subclass}, points);
    }

    @Test void oneTenantOrStreetObjectDoesNotRenameTheBuilding() throws Exception {
        byte[] tall = CityFixture.building(30, box(100, 100, 130, 130)), homes = landuse("residential", 0, 0, 300, 300);
        byte[] shops = tagged("shop", "shoes", 105, 105, 106, 120, 120, 106);
        record Case(CityUse expected, byte[]... layers) {}
        for (Case c : List.of(
                new Case(CityUse.LODGING, tagged("lodging", "hotel", 110, 110), tagged("restaurant", "restaurant", 105, 105),
                        tagged("bar", "bar", 106, 105), tagged("cafe", "cafe", 107, 105)),
                new Case(CityUse.RETAIL, tagged("grocery", "supermarket", 110, 110), tagged("post", "parcel_locker", 105, 105)),
                new Case(CityUse.RETAIL, tagged("shop", "mall", 110, 110), shops, tagged("dentist", "dentist", 112, 112)),
                new Case(CityUse.HOME, homes, tagged("art_gallery", "artwork", 110, 110)),
                new Case(CityUse.HOME, homes, tagged("post", "post_box", 110, 110)),
                new Case(CityUse.CIVIC, homes, tagged("post", "post_office", 110, 110)),
                new Case(CityUse.RETAIL, homes, tagged("library", "books", 110, 110)),
                new Case(CityUse.RETAIL, shops, tagged("library", "library", 110, 110)),
                new Case(CityUse.RETAIL, shops, tagged("art_gallery", "gallery", 110, 110)),
                new Case(CityUse.RETAIL, shops, tagged("hospital", "clinic", 110, 110)),
                // A clinic mapped at the very same point as its hospital, whichever comes first.
                new Case(CityUse.HEALTH, shops, tagged("hospital", "clinic", 110, 110), tagged("hospital", "hospital", 110, 110)),
                new Case(CityUse.HEALTH, shops, tagged("hospital", "hospital", 110, 110), tagged("hospital", "clinic", 110, 110)),
                // Its subclass is the religion.
                new Case(CityUse.WORSHIP, shops, tagged("place_of_worship", "christian", 110, 110)),
                new Case(CityUse.OFFICE, shops, tagged("office", "university", 101, 101, 102, 102, 103, 103, 104, 104)),
                // Two names for the whole building: most, then the earlier.
                new Case(CityUse.HEALTH, tagged("museum", "museum", 110, 110), tagged("hospital", "hospital", 111, 111)),
                new Case(CityUse.CULTURE, tagged("museum", "museum", 110, 110, 109, 109), tagged("hospital", "hospital", 111, 111)))) {
            byte[] tile = CityFixture.join(tall, CityFixture.join(c.layers));
            assertEquals(c.expected, only(source(world(new byte[0], tile), true), 62, 62, 8));
        }
    }

    @Test void partsInheritTheirParentsUse() {
        List<double[]> rings = List.of(new double[]{0,0, 9,0, 9,9});
        var whole = new CitySource.Building(1, rings, 50, 0, "", null, CityUse.OFFICE);
        assertEquals(CityUse.OFFICE, new CitySource.Building(2, rings, 80, 20, "", whole).use());
        assertEquals(CityUse.UNKNOWN, new CitySource.Building(3, rings, 80, 20, "").use());
    }

    /** The same single layer without its last {@code cut} bytes, still framed correctly in the tile. */
    private static byte[] cut(byte[] layer, int cut) {
        int start = 1;
        while (layer[start++] < 0) { /* length varint */ }
        byte[] body = Arrays.copyOfRange(layer, start, layer.length - cut);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(26);
        for (int n = body.length; ; n >>>= 7) {
            out.write(n > 127 ? n & 127 | 128 : n);
            if (n <= 127) break;
        }
        out.writeBytes(body);
        return out.toByteArray();
    }

    private static byte[] extent2048(byte[] layer) {
        byte[] out = layer.clone();
        // extent (field 5) 4096, then version 2, end every fixture layer
        assertEquals(0x20, out[out.length - 3]);
        out[out.length - 3] = 0x10;
        return out;
    }

    @Test void brokenOrOversizedUseLayersNeverStopTheTile() throws Exception {
        byte[] town = CityFixture.join(CityFixture.building(30, box(100, 100, 130, 130)), CityFixture.road("", "primary"));
        byte[] openPolygon = CityFixture.layer("landuse", 3, new String[]{"class", "park"}, new int[]{5, 5});
        int[] ring = new int[120000];
        for (int i = 0; i < 60000; i++) {
            ring[2 * i] = i < 30000 ? i / 10 : 3000;
            ring[2 * i + 1] = i < 30000 ? 0 : (i - 30000) / 10;
        }
        int[][] rings = {ring, ring, ring, ring, ring};
        List<byte[]> broken = new ArrayList<>(List.of(
                cut(poi("hospital", 110, 110), 1), extent2048(poi("hospital", 110, 110)),
                // Good points before a bad one are taken back too.
                CityFixture.layer("poi", 1, new String[]{"class", "hospital"}, new int[]{110, 110}, new int[]{}),
                CityFixture.layer("poi", 1, new String[]{"class", "hospital"}, filled(CityTile.MAX_USE_FEATURES + 1)),
                CityFixture.layer("landuse", 3, new String[]{"class", "school"}, box(0, 0, 300, 300), new int[]{5, 5}),
                CityFixture.layer("landuse", 3, new String[]{"class", "school"}, rings),
                cut(landuse("school", 0, 0, 300, 300), 1), extent2048(landuse("school", 0, 0, 300, 300)), openPolygon));
        for (int i = 0; i < broken.size(); i++) for (boolean first : new boolean[]{true, false}) {
            byte[] data = first ? CityFixture.join(broken.get(i), town) : CityFixture.join(town, broken.get(i));
            CityTile tile = CityTile.read(data, true);
            assertEquals(1, tile.buildings.size(), "case " + i);
            assertEquals(1, tile.roads.size(), "case " + i);
            assertTrue(tile.areas.isEmpty(), "case " + i);
            assertSame(CityUses.EMPTY, tile.uses, "case " + i);
            assertEquals(CityUse.UNKNOWN, only(source(world(new byte[0], data), true), 62, 62, 8));
            // One broken layer leaves the other standing.
            byte[] other = i < 4 ? landuse("industrial", 0, 0, 300, 300) : poi("hotel", 110, 110);
            assertEquals(i < 4 ? CityUse.INDUSTRIAL : CityUse.LODGING,
                    only(source(world(new byte[0], CityFixture.join(data, other)), true), 62, 62, 8), "case " + i);
        }
        // The parts of a tile a city can't do without are as strict as ever.
        assertThrows(IOException.class, () -> CityTile.read(cut(CityFixture.layer("water", 3, new String[]{"class", "ocean"}, box(0, 0, 9, 9)), 1), true));
        assertThrows(IOException.class, () -> CityTile.read(CityFixture.join(town, CityFixture.layer("water", 3, new String[]{"class", "ocean"}, new int[]{5, 5})), true));
    }

    @Test void olderStylesNeverParseUses() throws Exception {
        byte[] town = CityFixture.building(30, box(100, 100, 130, 130));
        // Contents a parser would refuse, which older styles must step over as they always have.
        byte[] bad = CityFixture.layer("poi", 1, new String[]{"class", "hospital"}, new int[]{110, 110}, new int[]{});
        for (byte[] poi : List.of(bad, extent2048(poi("hospital", 110, 110)), poi("hospital", 110, 110),
                CityFixture.layer("poi", 1, new String[]{"class", "hospital"}, filled(CityTile.MAX_USE_FEATURES + 1)))) {
            CityTile tile = CityTile.read(CityFixture.join(poi, town));
            assertEquals(1, tile.buildings.size());
            assertSame(CityUses.EMPTY, tile.uses);
        }
        assertSame(CityUses.EMPTY, CityTile.read(CityFixture.join(landuse("school", 0, 0, 300, 300), town)).uses);
        // Land use has always been part of their tiles: grass is read, and a broken layer stops the tile.
        assertEquals(1, CityTile.read(landuse("park", 0, 0, 300, 300)).areas.size());
        assertEquals(1, CityTile.read(landuse("park", 0, 0, 300, 300), true).areas.size());
        assertThrows(IOException.class, () -> CityTile.read(CityFixture.layer("landuse", 3, new String[]{"class", "park"}, new int[]{5, 5})));
    }

    private static int[] filled(int points) {
        int[] out = new int[2 * points];
        Arrays.fill(out, 110);
        return out;
    }
}
