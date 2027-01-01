package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CitySource.Building;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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

    private static byte[] point(String kind, String subclass, int... points) {
        return CityFixture.layer("poi", 1, new String[]{"class", kind, "subclass", subclass}, points);
    }

    /** The kind is that of the points that decide the use, from either side of a tile's edge, and the use is what it was without it. */
    @Test void aBuildingKeepsItsExactKind() throws Exception {
        byte[] west = CityFixture.building(30, box(4016, 100, 4160, 160)), east = CityFixture.building(30, box(-64, 100, 80, 160));
        record Case(CityUse use, CityKind kind, byte[] west, byte[] east) {}
        for (Case c : List.of(
                new Case(CityUse.RETAIL, CityKind.CLOTHES, point("clothing_store", "clothes", 4020, 130), new byte[0]),
                // More of one kind than of another, each on its own side.
                new Case(CityUse.RETAIL, CityKind.BOOKS, point("clothing_store", "clothes", 4020, 130), point("library", "books", 70, 130, 60, 120)),
                // As many of each: the earlier kind.
                new Case(CityUse.RETAIL, CityKind.CLOTHES, point("library", "books", 4020, 130), point("clothing_store", "shoes", 70, 130)),
                // Bars that outvote a shop say what the bar is, and the shop does not count.
                new Case(CityUse.FOOD, CityKind.BAR, point("beer", "pub", 4020, 130, 4030, 130), point("shop", "hardware", 70, 130)),
                // A shop of a kind without rooms of its own, alone and beside one with them.
                new Case(CityUse.RETAIL, CityKind.OTHER, point("shop", "florist", 4020, 130), new byte[0]),
                new Case(CityUse.RETAIL, CityKind.SALON, point("shop", "florist", 4020, 130, 4030, 130), point("hairdresser", "hairdresser", 70, 130)),
                // A point in the overlap of both tiles is one point, so there are two of each, and cafes come first.
                new Case(CityUse.FOOD, CityKind.CAFE, point("bakery", "bakery", 4090, 130, 4030, 130), CityFixture.join(point("bakery", "bakery", -6, 130), point("cafe", "cafe", 70, 130, 60, 130))),
                // The hotel names the building, and its restaurant does not.
                new Case(CityUse.LODGING, CityKind.OTHER, point("lodging", "hotel", 4020, 130), point("restaurant", "restaurant", 70, 130, 60, 130)),
                // Land says what it is for and no more.
                new Case(CityUse.RETAIL, CityKind.NONE, new byte[0], landuse("retail", 0, 0, 400, 400)))) {
            byte[] longEast = c.kind == CityKind.NONE ? CityFixture.building(30, box(-64, 100, 96, 160)) : east;
            Path world = world(CityFixture.join(west, c.west), CityFixture.join(longEast, c.east));
            bothSides(c.use, world, -40, 30, 75);
            for (int x : new int[]{-40, 30}) {
                assertEquals(c.kind, source(world, true).query(x, 75, 4).buildings().getFirst().kind(), c.use + " from " + x);
                assertEquals(CityKind.NONE, source(world, false).query(x, 75, 4).buildings().getFirst().kind(), "older styles don't read it");
            }
        }
        Building shop = new Building(1, List.of(new double[]{0, 0, 9, 0, 9, 9}), 9, 0, "", null, CityUse.RETAIL, CityKind.BOOKS);
        Building part = new Building(2, shop.rings(), 20, 9, "", shop);
        assertEquals(CityKind.BOOKS, part.kind(), "a part is what the whole is");
        assertEquals(CityUse.RETAIL, part.use());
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

    @Test void tilesOfTwoMapEditionsStillShareABuilding() throws Exception {
        byte[] west = CityFixture.building(30, box(4016, 100, 4160, 160)), east = CityFixture.building(30, box(-64, 100, 80, 160));
        byte[] hospital = CityFixture.join(west, poi("hospital", 4020, 130));
        for (boolean older : new boolean[]{true, false}) {
            Path world = world(hospital, east);
            CityFixture.write(world, older ? 8192 : 8191, 8192, older ? east : hospital, "20260401_000000_pt");
            bothSides(CityUse.HEALTH, world, -40, 30, 75);
            // One outline too, also when a world is opened again and the other side is asked first.
            Set<String> outlines = new HashSet<>();
            for (int[] order : new int[][]{{-40, 30}, {30, -40}}) {
                CitySource source = source(world, true);
                for (int x : order) {
                    var found = source.query(x, 75, 4).buildings();
                    assertEquals(1, found.size());
                    outlines.add(found.getFirst().id() + Arrays.toString(found.getFirst().rings().getFirst()));
                }
            }
            assertEquals(1, outlines.size(), outlines.toString());
            // Saved worlds of older styles keep their two halves.
            CitySource before = source(world, false);
            assertNotEquals(before.query(-40, 75, 4).buildings().getFirst().id(), before.query(30, 75, 4).buildings().getFirst().id());
        }
    }

    @Test void theArmsOfABuildingCutOffByATileEdgeAreNoBuildingsOfTheirOwn() throws Exception {
        // A U open to the east. The next tile has only the ends of its arms, as two footprints; the smaller covers less than half.
        int[] whole = {3990,100, 4110,100, 4110,112, 4010,112, 4010,130, 4110,130, 4110,160, 3990,160};
        int[] thin = box(-64, 100, 14, 112), thick = box(-64, 130, 14, 160);
        for (int height : new int[]{15, 30}) {
            Path world = world(CityFixture.building(height, whole), CityFixture.join(CityFixture.building(height, thin), CityFixture.building(height, thick)));
            Set<Long> ids = new HashSet<>();
            for (int[] order : new int[][]{{-70, 1}, {1, -70}}) {
                CitySource source = source(world, true);
                for (int x : order) source.query(x, 55, 60).buildings().forEach(b -> ids.add(b.id()));
                assertEquals(1, source.query(-70, 55, 90).buildings().size());
            }
            assertEquals(1, ids.size(), "height " + height);
        }
        // Two houses with a party wall, whose copies lap over each other where the cut was rounded, are still two.
        Path row = world(CityFixture.join(CityFixture.building(9, box(4030, 100, 4110, 120)), CityFixture.building(9, box(4030, 120, 4094, 140))),
                CityFixture.join(CityFixture.building(9, box(-64, 100, 14, 120)), CityFixture.building(9, box(-64, 119, -2, 140))));
        for (int x : new int[]{-39, 1}) assertEquals(2, source(row, true).query(-39, 55, 50).buildings().size());
        // Nor is a strip along the party wall, all that this tile has of the house next door, an arm of this one.
        Path strip = world(CityFixture.building(9, box(4030, 100, 4110, 120)),
                CityFixture.join(CityFixture.building(9, box(-64, 100, 14, 120)), CityFixture.building(9, box(-5, 118, 14, 120))));
        assertEquals(2, source(strip, true).query(-39, 55, 50).buildings().size());
    }

    /** The buildings met anywhere along the edge, asked from one side to the other and back, each way in a fresh source. */
    private static Set<Long> along(Path world, boolean uses) {
        Set<Long> ids = new HashSet<>();
        for (int way : new int[]{1, -1}) {
            CitySource source = source(world, uses);
            for (int k = -75; k <= 45; k += 5) source.query(k * way, 55, 20).buildings().forEach(b -> ids.add(b.id()));
        }
        return ids;
    }

    @Test void piecesOnTheNeighboursGroundAreNoBuildings() throws Exception {
        // The U ends before the edge, so the tile next door has only bits of its arms, in the overlap.
        int[] whole = {3990,100, 4090,100, 4090,112, 4010,112, 4010,130, 4090,130, 4090,160, 3990,160};
        byte[] arms = CityFixture.join(CityFixture.building(9, box(-64, 100, -6, 112)), CityFixture.building(9, box(-64, 130, -6, 160)));
        Path world = world(CityFixture.building(9, whole), arms);
        assertEquals(1, along(world, true).size());
        assertEquals(1, source(world, true).query(-25, 55, 20).buildings().size());
        // A house that ends at the edge to the unit is on one side only, and one just over it on both.
        assertEquals(1, along(world(CityFixture.building(9, box(4060, 100, 4096, 130)), CityFixture.building(9, box(-36, 100, 0, 130))), true).size());
        assertEquals(1, along(world(CityFixture.building(9, box(4060, 100, 4097, 130)), CityFixture.building(9, box(-36, 100, 1, 130))), true).size());
    }

    @Test void aBuildingThatChangedBetweenTwoMapEditionsHasOneOwner() throws Exception {
        int[] west = box(4030, 100, 4110, 120), east = box(-66, 100, 14, 120);
        for (byte[][] pair : new byte[][][]{
                {CityFixture.building(9, west), CityFixture.building(10, east)},
                {CityFixture.building(10, west), CityFixture.building(9, east)},
                {CityFixture.building(12, 3, new int[][]{west}), CityFixture.building(12, 4, new int[][]{east})},
                {CityFixture.building(12, 0, new int[][]{west}), CityFixture.building(12, 3, new int[][]{east})}}) {
            Path world = world(pair[0], pair[1]);
            assertEquals(2, along(world, true).size(), "two things in one edition");
            for (int newer : new int[]{8191, 8192}) {
                Path mixed = world(pair[0], pair[1]);
                CityFixture.write(mixed, newer, 8192, pair[newer - 8191], "20260401_000000_pt");
                assertEquals(1, along(mixed, true).size(), "newer " + newer);
            }
        }
        // A tower over a hall of the same outline. Both can have changed, or just one, but they stay two, also asked so far from the edge that one tile is read alone.
        west = box(4050, 100, 4150, 120);
        east = box(-46, 100, 54, 120);
        for (int[] later : new int[][]{{10, 30}, {11, 31}, {10, 31}, {11, 30}}) {
            Path world = world(CityFixture.join(CityFixture.building(10, west), CityFixture.building(30, 10, new int[][]{west})), new byte[0]);
            CityFixture.write(world, 8192, 8192, CityFixture.join(CityFixture.building(later[0], east), CityFixture.building(later[1], 10, new int[][]{east})), "20260401_000000_pt");
            assertEquals(2, along(world, true).size(), later[0] + " and " + later[1]);
            for (int x : new int[]{-30, 22}) assertEquals(2, source(world, true).query(x, 60, 6).buildings().size(), later[0] + " and " + later[1] + " from " + x);
        }
    }

    /** Parts on one outline, each from its base to its height. */
    private static byte[] stack(int[] outline, int... parts) {
        byte[][] layers = new byte[parts.length / 2][];
        for (int i = 0; i < layers.length; i++) layers[i] = CityFixture.building(parts[2 * i + 1], parts[2 * i], new int[][]{outline});
        return CityFixture.join(layers);
    }

    /** Tiles from two editions of the map. */
    private Path mixed(byte[] west, byte[] east, int newer) throws IOException {
        Path world = world(west, east);
        CityFixture.write(world, newer, 8192, newer == 8191 ? west : east, "20260401_000000_pt");
        return world;
    }

    /** Every place along the edge has the same buildings whichever chunk asks, in either order. Returns how many there are in all. */
    private static int agreed(Path world, String what) { return agreed(world, what, false); }

    /** {@code down}: along an edge between a northern and a southern tile. */
    private static int agreed(Path world, String what, boolean down) {
        Set<Long> all = new HashSet<>();
        List<java.util.Map<Integer, Set<Long>>> ways = new ArrayList<>();
        for (int way : new int[]{1, -1}) {
            CitySource source = source(world, true);
            var at = new java.util.TreeMap<Integer, Set<Long>>();
            for (int k = -12; k <= 12; k++) {
                int x = k * way * 8;
                var found = source.query(down ? 64 : x, down ? x : 64, 16).buildings();
                for (int px = x; px < x + 16; px += 2) {
                    Set<Long> here = new HashSet<>();
                    for (var b : found) if (contains(b.rings().getFirst(), down ? 72.5 : px + .5, down ? px + .5 : 72.5)) here.add(b.id());
                    Set<Long> before = at.putIfAbsent(px, here);
                    if (before != null) assertEquals(before, here, what + ": at " + px + " from the chunk at " + x);
                    all.addAll(here);
                }
            }
            ways.add(at);
        }
        for (int px : ways.getFirst().keySet()) if (ways.getLast().containsKey(px))
            assertEquals(ways.getFirst().get(px), ways.getLast().get(px), what + ": at " + px + " in the other order");
        return all.size();
    }

    private static boolean contains(double[] ring, double x, double z) {
        boolean in = false;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
            if (ring[i + 1] > z != ring[j + 1] > z && x < (ring[j] - ring[i]) * (z - ring[i + 1]) / (ring[j + 1] - ring[i + 1]) + ring[i]) in = !in;
        return in;
    }

    @Test void stackedPartsThatChangedTogetherStayApart() throws Exception {
        int[] west = box(4036, 100, 4158, 130), east = box(-60, 100, 62, 130);
        int[] old = {0, 10, 10, 20, 20, 30};
        for (int[] later : new int[][]{{0, 10, 10, 21, 21, 31}, {0, 11, 10, 21, 20, 31}, {20, 31, 10, 21, 0, 11}, {0, 13, 13, 26, 26, 39},
                {0, 10, 10, 30}, {0, 11, 11, 31}, {0, 10, 10, 20, 20, 30, 30, 40}, {0, 11, 11, 21, 21, 31, 31, 41}, {0, 31}}) {
            int parts = Math.max(3, later.length / 2);
            for (int newer : new int[]{8191, 8192}) {
                for (Path world : new Path[]{mixed(stack(west, old), stack(east, later), newer), mixed(stack(west, later), stack(east, old), newer)}) {
                    String what = Arrays.toString(later) + ", newer " + newer;
                    for (int[] order : new int[][]{{-48, -32, 16}, {16, -32, -48}}) {
                        CitySource source = source(world, true);
                        for (int x : order) assertEquals(parts, source.query(x, 64, 16).buildings().size(), what + " from " + x);
                    }
                    assertEquals(parts, agreed(world, what), what);
                }
            }
        }
        // With the middle part gone, the top still goes with the top.
        Path gone = mixed(stack(box(4050, 100, 4160, 130), old), stack(box(-46, 100, 80, 130), 0, 10, 20, 31), 8192);
        List<String> parts = source(gone, true).query(-8, 64, 16).buildings().stream().map(b -> b.base() + "-" + b.height()).sorted().toList();
        assertEquals(List.of("0-10", "10-20", "20-31"), parts);
    }

    @Test void alikePiecesThatLapOverAreOneBuildingInTwoEditionsToo() throws Exception {
        // One footprint in the west; the east has it as two of the same height, one partly on the other.
        byte[] west = CityFixture.building(9, box(4030, 100, 4120, 160));
        for (int height : new int[]{9, 10}) {
            byte[] east = CityFixture.join(CityFixture.building(height, box(-66, 100, 24, 140)), CityFixture.building(height, box(-66, 120, 24, 160)));
            if (height == 9) assertEquals(1, along(world(west, east), true).size());
            for (int newer : new int[]{8191, 8192}) assertEquals(1, along(mixed(west, east, newer), true).size(), height + ", newer " + newer);
        }
    }

    @Test void aPartThatEndsBeforeTheEdgeDoesNotComeBetweenTwoHalves() throws Exception {
        int[] a = {4080, 100, 4150, 200}, b = {-16, 100, 54, 200};
        for (int inner : new int[]{4095, 4096}) for (int newer : new int[]{8191, 8192}) {
            byte[] west = CityFixture.join(CityFixture.building(10, box(a[0], a[1], a[2], a[3])), CityFixture.building(11, box(4082, 110, inner, 140)));
            byte[] east = CityFixture.building(11, box(b[0], b[1], b[2], b[3]));
            // The same with the tiles changed over.
            byte[] mirroredWest = CityFixture.building(11, box(4096 - b[2], b[1], 4096 - b[0], b[3]));
            byte[] mirroredEast = CityFixture.join(CityFixture.building(10, box(4096 - a[2], a[1], 4096 - a[0], a[3])), CityFixture.building(11, box(4096 - inner, 110, 14, 140)));
            for (Path world : new Path[]{mixed(west, east, newer), mixed(mirroredWest, mirroredEast, newer)}) {
                assertEquals(2, source(world, true).query(-15, 55, 50).buildings().size());
                assertEquals(2, source(world, true).query(-35, 55, 50).buildings().size());
                assertEquals(2, along(world, true).size(), "inner part up to " + inner + ", newer " + newer);
            }
        }
    }

    private static int[] span(int from, int to, boolean down) { return down ? box(100, from, 140, to) : box(from, 100, to, 140); }

    @Test void anyStackOnATileEdgeIsTheSameFromEveryChunk() throws Exception {
        var random = new java.util.Random(440);
        for (int run = 0; run < 150; run++) {
            boolean mixed = run % 3 != 0, down = run % 2 == 1;
            List<byte[]> west = new ArrayList<>(), east = new ArrayList<>();
            int from = 3990 + random.nextInt(90), to = 4106 + random.nextInt(90), base = 0, later = 0;
            StringBuilder what = new StringBuilder("run " + run + (mixed ? " mixed" : "") + (down ? " down" : ""));
            for (int part = 0, parts = 1 + random.nextInt(5); part < parts; part++) {
                int top = base + 3 + random.nextInt(12), top2 = mixed && random.nextInt(3) > 0 ? later + 3 + random.nextInt(12) : later + top - base;
                // Most parts share the outline; some cover a bit of it, over the edge or on one side.
                int x0 = from, x1 = to;
                if (random.nextInt(4) == 0) { x0 = from + random.nextInt(4085 - from); x1 = random.nextInt(3) == 0 ? 4090 : 4102 + random.nextInt(to - 4101); }
                int base2 = mixed ? later : base;
                if (!mixed) top2 = top;
                boolean inWest = !mixed || random.nextInt(8) > 0, inEast = !mixed || !inWest || random.nextInt(8) > 0;
                if (inWest) west.add(random.nextInt(west.size() + 1), CityFixture.building(top, base, new int[][]{span(x0, Math.min(4160, x1), down)}));
                if (inEast && x1 > 4032) east.add(random.nextInt(east.size() + 1), CityFixture.building(top2, base2, new int[][]{span(Math.max(4032, x0) - 4096, x1 - 4096, down)}));
                what.append(", ").append(x0).append("-").append(x1).append(inWest ? " west " + base + "/" + top : "").append(inEast ? " east " + base2 + "/" + top2 : "");
                base = top;
                later = top2;
            }
            byte[] w = CityFixture.join(west.toArray(byte[][]::new)), e = CityFixture.join(east.toArray(byte[][]::new));
            Path world = down ? world(new byte[0], e) : world(w, e);
            if (down) CityFixture.write(world, 8192, 8191, w);
            if (mixed && down) CityFixture.write(world, 8192, 8191, w, "20260401_000000_pt");
            else if (mixed) CityFixture.write(world, 8191, 8192, w, "20260401_000000_pt");
            agreed(world, what.toString(), down);
        }
    }

    @Test void theBuildingsAloneAreTheSameAsWithTheRest() throws Exception {
        byte[] west = CityFixture.join(CityFixture.building(9, box(4030, 100, 4110, 120)), CityFixture.road("", "residential", 3900, 90, 4160, 90));
        Path world = world(west, CityFixture.join(CityFixture.building(9, box(-64, 100, 14, 120)), CityFixture.building(8, box(40, 100, 60, 130))));
        for (int x = -60; x < 40; x += 9) {
            CitySource source = source(world, true);
            assertEquals(source.query(x, 50, 26).buildings().stream().map(CitySource.Building::id).toList(),
                    source.buildings(x, 50, 26).stream().map(CitySource.Building::id).toList());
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

    /** Cathedrals are mapped as an outline that is hidden in 3D, with the point that says what they are, and as parts that say nothing. */
    @Test void partsOfAChurchKnowTheirPlaceFromEitherTile() throws Exception {
        byte[] nave = CityFixture.join(CityFixture.building(30, box(4016, 120, 4160, 140)), CityFixture.outline(30, box(4016, 100, 4160, 160)), CityFixture.building(12, box(4116, 100, 4136, 120)));
        byte[] east = CityFixture.join(CityFixture.building(30, box(-64, 120, 80, 140)), CityFixture.outline(30, box(-64, 100, 80, 160)), CityFixture.building(12, box(20, 100, 40, 120)),
                CityFixture.building(6, box(100, 100, 130, 130)));
        for (boolean first : new boolean[]{true, false}) {
            // The point is in one tile only, beside all parts, and further from the other than it reaches.
            byte[] point = tagged("place_of_worship", "christian", first ? 4020 : 75, 105);
            Path world = first ? world(CityFixture.join(nave, point), east) : world(nave, CityFixture.join(east, point));
            Set<Long> places = new HashSet<>();
            for (int[] order : new int[][]{{-40, 30}, {30, -40}}) {
                CitySource source = source(world, true);
                for (int x : order) {
                    Building part = source.query(x, 79, 2).buildings().getFirst();
                    assertEquals(CityUse.WORSHIP, part.use());
                    assertEquals(CityKind.CHURCH, part.kind());
                    assertNotNull(part.place(), "from " + x);
                    places.add(part.place().id());
                    // Joined outlines can begin at any corner.
                    double[] ring = part.place().rings().getFirst();
                    double left = ring[0], right = left;
                    for (int i = 2; i < ring.length; i += 2) { left = Math.min(left, ring[i]); right = Math.max(right, ring[i]); }
                    assertEquals(96, right - left, 8, "all of the outline");
                }
                // The chapel is another part of the same place. The house next door is none, and the outline itself is no building.
                var all = source.query(-60, 50, 160).buildings();
                assertEquals(3, all.size());
                assertEquals(2, all.stream().filter(b -> b.place() != null && places.contains(b.place().id())).count());
            }
            assertEquals(1, places.size(), "one place, whichever tile asks");
            assertTrue(source(world, false).query(-60, 50, 160).buildings().stream().allMatch(b -> b.place() == null && b.use() == CityUse.UNKNOWN), "older styles see no outlines");
        }
        // Only places of worship, and only by a point that names them.
        for (byte[] other : new byte[][]{tagged("hospital", "hospital", 75, 105), landuse("cemetery", 0, 0, 400, 400), new byte[0]})
            assertTrue(source(world(nave, CityFixture.join(east, other)), true).query(-60, 50, 160).buildings().stream().allMatch(b -> b.place() == null));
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

    private static CitySource ruins(Path world) { return new CitySource(world, MercatorGrid.UNIT, false, null, true, true); }

    @Test void ruinsAreOnlyKnownWhereTheyAreAskedFor() throws Exception {
        byte[] point = tagged("castle", "ruins", 110, 110), town = CityFixture.building(9, box(100, 100, 130, 130));
        Path world = world(new byte[0], CityFixture.join(town, point)), bare = world(new byte[0], town);
        assertEquals(CityUse.RUINS, only(ruins(world), 62, 62, 8));
        // As if the point were not there.
        assertEquals(CityUse.HOME, only(ruins(bare), 62, 62, 8));
        assertEquals(CityUse.HOME, only(source(world, true), 62, 62, 8));
        // Styles that read no uses know of no ruins either, whatever they ask for.
        assertEquals(CityUse.UNKNOWN, only(new CitySource(world, MercatorGrid.UNIT, false, null, false, true), 62, 62, 8));
        // A broken one is stepped over unread where nobody asks for it, and the hospital beside it stays.
        byte[] broken = CityFixture.points(new String[][]{{"hospital", "hospital"}, {"castle", "ruins"}}, new int[][]{{110, 110}, {}});
        assertEquals(CityUse.HEALTH, only(source(world(new byte[0], CityFixture.join(town, broken)), true), 62, 62, 8));
    }

    /** A copy that lies wholly in a tile's overlap has no point of its own, and its owner need not cross the edge. */
    @Test void aRuinIsOneFromEverySide() throws Exception {
        byte[] point = tagged("castle", "ruins", 4060, 130), beside = CityFixture.building(9, box(4040, 100, 4090, 160)), copy = CityFixture.building(9, box(-56, 100, -6, 160));
        byte[] west = CityFixture.building(9, box(4016, 100, 4160, 160)), east = CityFixture.building(9, box(-64, 100, 80, 160));
        for (Path edge : List.of(world(CityFixture.join(beside, point), copy), world(CityFixture.join(west, point), east), world(west, CityFixture.join(east, tagged("castle", "ruins", 70, 130)))))
            for (int[] order : new int[][]{{-14, -4}, {-4, -14}}) {
                CitySource source = ruins(edge);
                for (int x : order) {
                    assertEquals(CityUse.RUINS, only(source, x, 75, 4), "from " + x);
                    assertEquals(CityUse.RUINS, only(ruins(edge), x, 75, 4), "from " + x + " alone");
                }
            }
    }

    @Test void whatStandsIsNoRuin() throws Exception {
        byte[] point = tagged("castle", "ruins", 110, 110, 112, 112, 114, 114), low = CityFixture.building(9, box(100, 100, 130, 130));
        assertEquals(CityUse.RUINS, only(ruins(world(new byte[0], CityFixture.join(CityFixture.building(20, box(100, 100, 130, 130)), point))), 62, 62, 8));
        // Too high, and a part that starts higher up.
        assertEquals(CityUse.UNKNOWN, only(ruins(world(new byte[0], CityFixture.join(CityFixture.building(21, box(100, 100, 130, 130)), point))), 62, 62, 8));
        assertEquals(CityUse.UNKNOWN, only(ruins(world(new byte[0], CityFixture.join(CityFixture.building(9, 3, new int[][]{box(100, 100, 130, 130)}), point))), 62, 62, 8));
        // The land it stands on says nothing for or against.
        assertEquals(CityUse.RUINS, only(ruins(world(new byte[0], CityFixture.join(low, point, landuse("residential", 0, 0, 300, 300)))), 62, 62, 8));
        // A roof mapped over it, larger or smaller than the walls.
        for (int[] roof : List.of(box(98, 98, 132, 132), box(110, 110, 120, 120)))
            for (var b : ruins(world(new byte[0], CityFixture.join(low, CityFixture.building(12, 8, new int[][]{roof}), point))).query(62, 62, 8).buildings())
                assertNotEquals(CityUse.RUINS, b.use());
        // Whether a part lies over it goes by the ground they share, not by the middles of their boxes, nor by an edge they share.
        byte[] in = tagged("castle", "ruins", 110, 110);
        int[] outer = box(100, 100, 160, 160), court = {120, 120, 120, 140, 140, 140, 140, 120};
        byte[] round = CityFixture.building(9, outer, court);
        for (var c : List.of(Map.entry(new int[][]{outer, court}, true), Map.entry(new int[][]{box(125, 125, 135, 135)}, false), Map.entry(new int[][]{box(120, 120, 140, 140)}, false),
                Map.entry(new int[][]{box(90, 110, 106, 150)}, true), Map.entry(new int[][]{box(80, 100, 100, 160)}, false), Map.entry(new int[][]{box(102, 130, 104, 132)}, true)))
            for (byte[] tile : List.of(CityFixture.join(round, CityFixture.building(12, 9, c.getKey()), in), CityFixture.join(CityFixture.building(12, 9, c.getKey()), round, in)))
                assertEquals(c.getValue() ? CityUse.UNKNOWN : CityUse.RUINS, ruins(world(new byte[0], tile)).query(62, 62, 40).buildings().stream()
                        .filter(b -> b.base() == 0).findFirst().orElseThrow().use(), Arrays.deepToString(c.getKey()));
        assertEquals(CityUse.UNKNOWN, ruins(world(new byte[0], CityFixture.join(CityFixture.building(9, box(-318, -53, 181, 42)), CityFixture.building(12, 9, new int[][]{box(-144, 28, -106, 69)}), tagged("castle", "ruins", 110, 10))))
                .query(62, 2, 8).buildings().stream().filter(b -> b.base() == 0).findFirst().orElseThrow().use());
        Object[][] standing = {{"castle", "castle", CityUse.CULTURE}, {"shop", "shoes", CityUse.RETAIL}, {"cafe", "cafe", CityUse.FOOD}, {"museum", "museum", CityUse.CULTURE},
                {"place_of_worship", "christian", CityUse.WORSHIP}, {"railway", "station", CityUse.HOME}, {"bus", "bus_station", CityUse.HOME}, {"monument", "monument", CityUse.HOME},
                {"castle", "fort", CityUse.CULTURE}, {"palace", "palace", CityUse.HOME}};
        for (Object[] s : standing) assertEquals(s[2], only(ruins(world(new byte[0], CityFixture.join(low, point, tagged((String) s[0], (String) s[1], 120, 120)))), 62, 62, 8), s[1] + "");
        // A church in ruins is one, though its class would name the whole building.
        assertEquals(CityUse.RUINS, only(ruins(world(new byte[0], CityFixture.join(low, tagged("place_of_worship", "ruins", 110, 110)))), 62, 62, 8));
        assertEquals(CityUse.LODGING, only(ruins(world(new byte[0], CityFixture.join(low, tagged("place_of_worship", "ruins", 110, 110, 111, 111), tagged("lodging", "hotel", 120, 120)))), 62, 62, 8));
        // A stop in the street is no station.
        assertEquals(CityUse.RUINS, only(ruins(world(new byte[0], CityFixture.join(low, point, tagged("bus", "bus_stop", 120, 120)))), 62, 62, 8));
        // The whole castle, however many shops are in it.
        assertEquals(CityUse.CULTURE, only(source(world(new byte[0], CityFixture.join(low, tagged("castle", "castle", 105, 105), tagged("shop", "gift", 110, 110, 112, 112, 114, 114))), true), 62, 62, 8));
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
