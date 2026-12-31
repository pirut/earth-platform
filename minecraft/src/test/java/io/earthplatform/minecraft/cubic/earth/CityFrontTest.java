package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.play.EarthCountries;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The walls and windows of streets-v4. */
class CityFrontTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    private static final Map<CityFront.Kit, CityRoofKit> KITS = new java.util.LinkedHashMap<>();
    static {
        KITS.put(CityFront.DUTCH, CityRoofKit.RED_TILE);
        KITS.put(CityFront.GERMAN, CityRoofKit.RED_TILE);
        KITS.put(CityFront.DANISH, CityRoofKit.RED_TILE);
        KITS.put(CityFront.NORDIC, CityRoofKit.NORTHERN);
        KITS.put(CityFront.BRITISH, CityRoofKit.SLATES);
        KITS.put(CityFront.FRENCH, CityRoofKit.SLATES);
        KITS.put(CityFront.MEDITERRANEAN, CityRoofKit.SOUTHERN);
        KITS.put(CityFront.AMERICAN, CityRoofKit.AMERICAN);
        KITS.put(CityFront.LATIN, CityRoofKit.LATIN);
        KITS.put(CityFront.ANDEAN, CityRoofKit.ANDEAN);
        KITS.put(CityFront.AFRICAN, CityRoofKit.AFRICAN);
        KITS.put(CityFront.DESERT, CityRoofKit.DESERT);
        KITS.put(CityFront.MOROCCAN, CityRoofKit.DESERT);
        KITS.put(CityFront.INDIAN, CityRoofKit.INDIAN);
        KITS.put(CityFront.TROPICAL, CityRoofKit.TROPICAL);
        KITS.put(CityFront.CHINESE, CityRoofKit.CHINESE);
        KITS.put(CityFront.JAPANESE, CityRoofKit.JAPANESE);
        KITS.put(CityFront.AUSTRALIAN, CityRoofKit.AUSTRALIAN);
    }

    /** Land that rises to the south, with one street {@code street} blocks north of the front walls at z = 0. */
    private static class Land implements CityPlan.Terrain {
        final CityFront.Kit kit;
        final double slope;
        final List<Building> buildings = new ArrayList<>();
        final List<Road> roads = new ArrayList<>();
        Land(CityFront.Kit kit) { this(kit, 14, 0); }
        Land(CityFront.Kit kit, double street, double slope) {
            this.kit = kit;
            this.slope = slope;
            roads.add(road("residential", street, null));
        }
        @Override public int land(int x, int z) { return 64 + (int) Math.floor(z * slope); }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return KITS.get(kit); }
        @Override public CityFront.Kit fronts(int x, int z, CityRoofKit roofs) { return kit; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) { return new CitySource.Features(buildings, roads); }
        CityBuilding add(long id, int height, CityUse use, String colour, double... outline) {
            Building made = new Building(id, List.of(outline), height, 0, colour == null ? "" : colour, null, use);
            buildings.add(made);
            return new CityBuilding(made, 1234, this);
        }
    }

    /** A road from west to east, so many blocks north of the fronts at z = 0. */
    private static Road road(String kind, double north, CitySource.RoadInfo info) {
        return new Road(-10000, -north, 10000, -north, kind, false, false, false, 0, 0, 0, info);
    }

    private static double[] box(double x, double z, double w, double d) { return new double[]{x, z, x + w, z, x + w, z + d, x, z + d}; }

    /** Buildings of every size, height and use a town has, square to the axes. */
    private static List<CityBuilding> town(CityFront.Kit kit) {
        List<CityBuilding> out = new ArrayList<>();
        CityUse[] uses = {CityUse.UNKNOWN, CityUse.HOME, CityUse.HOME, CityUse.OFFICE, CityUse.INDUSTRIAL, CityUse.RETAIL, CityUse.UNKNOWN, CityUse.EDUCATION};
        int[] heights = {5, 7, 9, 11, 14, 20, 28};
        for (int i = 0; i < 224; i++)
            out.add(new Land(kit).add(100 + i * 31L, heights[i % 7], uses[i % 8], null, box(i % 16 * 60, i / 16 * 60, 7 + i % 5 * 6, 8 + i % 3 * 8)));
        return out.stream().filter(b -> b.facade != null).toList();
    }

    /** The blocks of one column of the north wall over the lowest floor, up to the eaves. */
    private static List<Block> column(CityBuilding b, int x) {
        var s = b.column(x + .5, b.minZ + .5, 1);
        List<Block> out = new ArrayList<>();
        if (s != null && s.edge()) for (int y = b.bottom() + 1; y < s.eave(); y++) out.add(s.shell(y).getBlock());
        return out;
    }

    private static boolean glass(Block block) { return block instanceof StainedGlassBlock; }

    /** A box of w by d about a point, turned by so many degrees, with its corners in one order or the other. */
    private static double[] turned(double x, double z, double w, double d, double degrees, boolean back) {
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        double[] out = new double[8];
        for (int i = 0; i < 4; i++) {
            double u = i == 0 || i == 3 ? -w/2 : w/2, v = i < 2 ? -d/2 : d/2;
            int at = back ? 6 - 2*i : 2*i;
            out[at] = x + u*cos - v*sin;
            out[at+1] = z + u*sin + v*cos;
        }
        return out;
    }

    private static String wall(CityBuilding b, CityBuilding.Slice s) {
        StringBuilder out = new StringBuilder();
        for (int y = b.bottom() + 1; y < s.eave(); y++) out.append(glass(s.shell(y).getBlock()) ? 'W' : '.');
        return out.toString();
    }

    @Test void windowsKeepOffTheCornersWhicheverWayTheMapDrewTheHouse() {
        int fronts = 0, blank = 0, corners = 0;
        List<String> wrong = new ArrayList<>();
        for (CityFront.Kit kit : List.of(CityFront.AMERICAN, CityFront.DUTCH, CityFront.GERMAN, CityFront.JAPANESE)) for (double degrees : new double[]{0, 20, 45})
            for (int length = 3; length <= 20; length++) for (int id = 0; id < 24; id++) {
                CityUse use = id % 3 == 0 ? CityUse.OFFICE : CityUse.HOME;
                int height = 8 + id % 5 * 3;
                // At 0 degrees the walls lie between blocks, so the columns are sampled at exact halves.
                double at = length % 2 / 2.0;
                Land land = new Land(kit);
                CityBuilding one = land.add(id, height, use, null, turned(at, 0, length, 12, degrees, false));
                land.buildings.clear();
                CityBuilding two = land.add(id, height, use, null, turned(at, 0, length, 12, degrees, true));
                if (one.facade == null) continue;
                String what = one.facade.kind() + " " + length + " long at " + degrees + " degrees";
                Map<Integer, int[]> walls = new HashMap<>();
                for (int z = -20; z < 20; z++) for (int x = -20; x < 20; x++) {
                    var s = one.column(x + .5, z + .5, 1);
                    var t = two.column(x + .5, z + .5, 1);
                    if (s == null || !s.edge()) continue;
                    // The doorway of a larger building is cut out of its first longest wall.
                    boolean doorway = s.entry() || t.entry();
                    String here = wall(one, s);
                    if (!doorway && !here.equals(wall(two, t))) wrong.add(what + ": " + here + " or " + wall(two, t) + " by the order of the corners");
                    if (degrees == 0 && one.facade.look().beam() == null) {
                        var across = one.column(2*at - x - .5, z + .5, 1);
                        if (!doorway && !across.entry() && !here.equals(wall(one, across))) wrong.add(what + " is not the same from both ends");
                    }
                    if (s.corner()) {
                        corners++;
                        if (here.contains("W")) wrong.add(what + ": glass in the corner");
                    }
                    int[] seen = walls.computeIfAbsent(s.face(), k -> new int[2]);
                    seen[0]++;
                    if (here.contains("W")) seen[1]++;
                }
                for (var face : walls.values()) if (face[0] >= 3 && one.facade.kind() != CityFront.Kind.ROW) {
                    fronts++;
                    if (face[1] == 0) { blank++; wrong.add(what + ", " + one.height + " high: blank, " + face[0]); }
                }
            }
        assertTrue(fronts > 5000 && corners > 5000, fronts + " walls, " + corners + " corner columns");
        assertTrue(wrong.isEmpty(), blank + " of " + fronts + " walls blank, " + wrong.size() + " faults: " + new HashSet<>(wrong).stream().limit(12).toList());
    }

    @Test void noSideOfASmallSlantedHouseIsBlank() {
        int walls = 0;
        List<String> blank = new ArrayList<>();
        for (CityFront.Kit kit : List.of(CityFront.MOROCCAN, CityFront.JAPANESE, CityFront.GERMAN)) for (int degrees = 0; degrees < 90; degrees += 7) for (double length = 5; length < 9; length += .7) for (int id = 0; id < 30; id++) {
            CityBuilding b = new Land(kit).add(id, 5 + id % 3 * 3, CityUse.HOME, null, turned(id * .137, id * .311, length, length + 1.3, degrees, false));
            if (b.facade == null || b.facade.kind() != CityFront.Kind.HOUSE || b.facade.look().beam() != null) continue;
            Map<Integer, Boolean> open = new HashMap<>();
            for (int z = -10; z < 20; z++) for (int x = -10; x < 20; x++) {
                var s = b.column(x + .5, z + .5, 1);
                // Where the plain doorway is, a home has its window.
                if (s != null && s.edge()) open.merge(s.face(), s.entry() || wall(b, s).contains("W"), Boolean::logicalOr);
            }
            for (boolean seen : open.values()) { walls++; if (!seen) blank.add(length + " long at " + degrees); }
        }
        assertTrue(walls > 5000, "walls " + walls);
        assertTrue(blank.isEmpty(), blank.size() + " of " + walls + " walls blank: " + blank.stream().distinct().limit(9).toList());
    }

    @Test void aSlantedWallHasAsManyWindowsAsAStraightOne() {
        int walls = 0;
        List<String> uneven = new ArrayList<>();
        for (CityFront.Kit kit : List.of(CityFront.AMERICAN, CityFront.DANISH, CityFront.JAPANESE)) for (int degrees = 0; degrees < 90; degrees += 7) for (int length = 12; length < 40; length += 5) for (int id = 0; id < 12; id++) {
            CityBuilding b = new Land(kit).add(id, 14, id % 2 == 0 ? CityUse.OFFICE : CityUse.HOME, null, turned(id * .137, id * .311, length, length + 9.7, degrees, false));
            if (b.facade.kind() == CityFront.Kind.ROW) continue;
            double[] ring = b.rings.getFirst();
            for (int i = 0; i < ring.length; i += 2) {
                int j = (i - 2 + ring.length) % ring.length, face = i;
                boolean wide = Math.abs(ring[i] - ring[j]) >= Math.abs(ring[i+1] - ring[j+1]);
                // One block after the other along the way the wall mostly runs.
                Map<Integer, Boolean> open = new java.util.TreeMap<>();
                for (int z = -45; z < 45; z++) for (int x = -45; x < 45; x++) {
                    var s = b.column(x + .5, z + .5, 1);
                    if (s != null && s.edge() && s.face() == face) open.merge(wide ? x : z, (s.pane() & 3) == CityFront.WINDOW, Boolean::logicalOr);
                }
                walls++;
                int gap = 0, longest = 0;
                for (boolean window : open.values()) longest = Math.max(longest, gap = window ? 0 : gap + 1);
                if (longest > Math.ceil(b.facade.bay() * 1.5)) uneven.add(b.facade.kind() + " " + length + " long at " + degrees + ": " + longest);
            }
        }
        assertTrue(walls > 1000, "walls " + walls);
        assertTrue(uneven.isEmpty(), uneven.size() + " of " + walls + " walls miss windows: " + uneven.stream().distinct().limit(9).toList());
    }

    /** Whether a building stands on the block next to a wall column, by its place alone. */
    private static boolean beside(CityBuilding b, List<CityBuilding> others, CityBuilding.Slice s) {
        double x = s.x() + .5 + s.wall().getStepX(), z = s.z() + .5 + s.wall().getStepZ();
        return b.column(x, z, 1) == null && others.stream().anyMatch(o -> o != b && o.column(x, z, 1) != null);
    }

    @Test void theWallsBetweenTownHousesHaveNoWindows() {
        betweenTownHouses(6, 14);
        // Those that are as wide as deep, or wider, too.
        betweenTownHouses(8, 8);
        betweenTownHouses(8, 9);
        betweenTownHouses(10, 8);
    }

    private static void betweenTownHouses(int wide, int deep) {
        String size = wide + " x " + deep + ": ";
        Land land = new Land(CityFront.AMERICAN);
        List<CityBuilding> all = new ArrayList<>();
        // Every other house is higher, and one is not as deep.
        for (int i = 0; i < 9; i++) for (long id = 1000 + i * 100; all.size() == i; id++) {
            CityBuilding b = land.add(id, 11 + i % 2 * 3, CityUse.HOME, null, box(i * wide, 0, wide, i == 4 ? deep * 5 / 7 : deep));
            if (b.facade.kind() == CityFront.Kind.ROW) all.add(b);
            else land.buildings.removeLast();
        }
        // The first ones asked for did not know their neighbours yet.
        all.replaceAll(b -> new CityBuilding(land.buildings.stream().filter(f -> f.id() == b.id).findFirst().orElseThrow(), 1234, land));
        int walls = 0, furnished = 0, rows = 0;
        for (CityBuilding b : all) {
            var plan = b.rooms().plan;
            if (plan != null && plan.furnished()) furnished++;
            if (b.facade.kind() == CityFront.Kind.ROW) rows++;
            for (int z = 0; z < deep; z++) for (int x = (int) b.minX; x < b.maxX; x++) {
                var s = b.column(x + .5, z + .5, 1);
                if (s == null || !s.edge() || s.corner() || s.wall().getStepX() == 0 || b.facade.kind() != CityFront.Kind.ROW || !beside(b, all, s)) continue;
                walls++;
                for (int y = b.bottom() + 1; y <= s.roof(); y++) {
                    assertFalse(glass(s.shell(y).getBlock()), size + "a window in the wall next door, " + x + " " + y + " " + z);
                    assertFalse(glass(s.state(y, 1, CitySampling.NEAR).getBlock()), size + "a window in the furnished wall next door, " + x + " " + y + " " + z);
                }
            }
        }
        assertTrue(rows >= 7 && furnished >= 7 && walls > 80, size + rows + " town houses, " + furnished + " furnished, " + walls + " columns between them");
        // The last house of a row, at a corner, looks out at the side street.
        for (CityBuilding b : List.of(all.getFirst(), all.getLast())) {
            int panes = 0;
            for (int z = 0; z < deep; z++) {
                var s = b.column(b == all.getFirst() ? .5 : b.maxX - .5, z + .5, 1);
                panes += (int) wall(b, s).chars().filter(c -> c == 'W').count();
            }
            assertTrue(panes > deep / 2, size + "a blank wall at the end of the row: " + panes);
        }
        // Each has a door in its front, with windows over it.
        for (CityBuilding b : all) {
            assertTrue(b.door().any(), size + "a front door");
            int panes = 0;
            for (int x = (int) b.minX; x < b.maxX; x++) panes += (int) wall(b, b.column(x + .5, .5, 1)).chars().filter(c -> c == 'W').count();
            assertTrue(panes > 3, size + "a blank street front: " + panes);
        }
    }

    @Test void aWindowNeverStandsBeforeACeiling() {
        int panes = 0, stoops = 0;
        for (CityFront.Kit kit : List.of(CityFront.AMERICAN, CityFront.DESERT, CityFront.DUTCH)) for (int height = 5; height <= 16; height++) for (int id = 0; id < 40; id++) {
            CityBuilding b = new Land(kit).add(id, height, CityUse.HOME, null, box(id * 40, 0, 6 + id % 3, 11));
            if (!b.home) continue;
            var plan = b.rooms().plan;
            if (b.stoop() > 0) stoops++;
            for (int z = 0; z < 11; z++) for (int x = (int) b.minX; x < b.maxX; x++) {
                var s = b.column(x + .5, z + .5, 1);
                if (s == null || !s.edge()) continue;
                for (int y = b.bottom() + 1; y <= s.roof(); y++) if (glass(s.shell(y).getBlock())) {
                    panes++;
                    if (plan != null) assertTrue((y - b.bottom()) / b.storey < plan.floors(), height + " high with a stoop of " + b.stoop() + ": a window " + (y - b.bottom()) + " up, and " + plan.floors() + " storeys");
                }
            }
        }
        assertTrue(panes > 10000 && stoops > 50, panes + " panes, " + stoops + " stoops");
    }

    @Test void aHouseWithoutRoomForStepsKeepsItsLevelDoor() {
        for (int id = 0; id < 20; id++) {
            // Two blocks of alley before the front, another building across it, and the street behind that one.
            Land land = new Land(CityFront.AMERICAN);
            land.add(1, 12, CityUse.HOME, null, box(-20, 0, 20, 15));
            land.add(2, 12, CityUse.HOME, null, box(6, 0, 20, 15));
            land.add(3, 12, CityUse.HOME, null, box(-20, 15, 46, 10));
            land.add(4, 12, CityUse.OFFICE, null, box(-20, -12, 46, 10));
            CityBuilding b = land.add(100 + id, 12, CityUse.HOME, null, box(0, 0, 6, 15));
            if (b.roof != null) continue;
            assertEquals(0, b.stoop(), "steps that do not fit into the alley");
            assertTrue(b.door().any(), "a front door");
            assertTrue(b.rooms().plan != null && b.rooms().plan.floors() == 3, "rooms");
        }
        // A shed before a part of the front, beside which the street is in plain sight.
        for (boolean shed : new boolean[]{false, true}) {
            Land land = new Land(CityFront.AMERICAN);
            if (shed) land.add(1, 3, CityUse.UNKNOWN, null, box(44.6, -3, 3, 1.5));
            CityBuilding b = house(land, 1);
            assertEquals(shed ? 0 : CityFront.STOOP, b.stoop(), "with a shed: " + shed);
        }
        // A footway is no street, and a wide road leaves no room.
        for (String kind : new String[]{"path", "footway", "service", "track"}) {
            Land land = new Land(CityFront.AMERICAN);
            land.roads.set(0, road(kind, 14, null));
            assertEquals(0, house(land, 1).stoop(), kind);
        }
        for (int lanes : new int[]{2, 6}) {
            Land land = new Land(CityFront.AMERICAN);
            land.roads.set(0, road("residential", 11, new CitySource.RoadInfo(0, false, false, lanes, 0, 0, "", "", "United States of America", true)));
            assertEquals(lanes == 2 ? CityFront.STOOP : 0, house(land, 1).stoop(), lanes + " lanes");
        }
        // The sidewalk of the plan stays clear.
        for (boolean urban : new boolean[]{false, true}) {
            Land land = new Land(CityFront.AMERICAN);
            land.roads.set(0, road("residential", 6.5, new CitySource.RoadInfo(0, false, false, 0, 7, 0, "", "", "", urban)));
            assertEquals(urban ? 0 : CityFront.STOOP, house(land, 1).stoop(), "with a sidewalk: " + urban);
        }
        // Nor do steps stand in water, or on one side only.
        for (int ditch : new int[]{1, 5}) {
            Land land = new Land(CityFront.AMERICAN) {
                @Override public int water(int x, int z) { return z == -2 && Math.floorMod(x, 40) == ditch ? 65 : -100; }
            };
            assertEquals(0, house(land, 1).stoop(), "a ditch at " + ditch);
        }
        // Where the ground before the house lies a block lower there is a third step, which keeps off the sidewalk like the others.
        CitySource.RoadInfo paved = new CitySource.RoadInfo(0, false, false, 0, 7, 0, "", "", "", true);
        double extent = CityRoads.design(road("residential", 9, paved), CityPlan.rank("residential"), 1).extent;
        for (int lower : new int[]{0, 1}) for (double off : new double[]{extent + 2.5, extent + 3.5}) {
            Land land = new Land(CityFront.AMERICAN) {
                @Override public int land(int x, int z) { return z < 0 ? 64 - lower : 64; }
            };
            land.roads.set(0, road("residential", off, paved));
            assertEquals(lower == 1 && off < extent + 3 ? 0 : CityFront.STOOP, house(land, 1).stoop(), lower + " lower, a road " + off + " off");
        }
    }

    @Test void aHouseUnderACanopyKeepsItsFrontDoor() {
        int homes = 0;
        for (int id = 0; id < 12; id++) for (int over = 4; over <= 8; over++) {
            // Closed in on three sides, with a street 14 blocks ahead.
            Land land = new Land(CityFront.AMERICAN);
            land.add(1, 12, CityUse.HOME, null, box(-20, 0, 20, 15));
            land.add(2, 12, CityUse.HOME, null, box(6, 0, 20, 15));
            land.add(3, 12, CityUse.HOME, null, box(-20, 15, 46, 10));
            land.buildings.add(new Building(4, List.of(box(-1, -4, 8, 4)), 9, over, "", null, CityUse.UNKNOWN));
            CityBuilding b = land.add(100 + id, 12, CityUse.HOME, null, box(0, 0, 6, 15));
            if (b.roof != null) continue;
            homes++;
            assertTrue(b.door().any(), "a front door under a canopy " + over + " up");
            // Two steps up there have to be three blocks of air over the upper one.
            assertEquals(over < 6 ? 0 : CityFront.STOOP, b.stoop(), "a canopy " + over + " up");
            assertEquals(over >= 6, b.porch().built());
        }
        assertTrue(homes > 20, homes + " homes");
    }

    @Test void theCornersOfAWallHaveOneBound() {
        int corners = 0;
        for (double off : new double[]{-2e-6, -5e-7, 0, 5e-7, 2e-6}) for (int length = 3; length <= 16; length++) for (int id = 0; id < 12; id++) {
            CityBuilding b = new Land(CityFront.AMERICAN).add(id, 11, CityUse.HOME, null, box(off - .5, off - .5, length, 14));
            if (b.facade == null) continue;
            for (int z = -1; z < 15; z++) for (int x = -1; x < length; x++) {
                var s = b.column(x + .5, z + .5, 1);
                if (s == null || !s.edge() || !s.corner()) continue;
                corners++;
                assertFalse(wall(b, s).contains("W"), "glass in a corner " + s.end() + " from the end");
            }
        }
        assertTrue(corners > 1000, corners + " corners");
    }

    @Test void theWindowsOfARoundBuildingDoNotDependOnHowTheMapDrewIt() {
        for (int sides : new int[]{12, 17, 24}) for (int id = 0; id < 12; id++) {
            double[][] rings = new double[4][2*sides];
            for (int i = 0; i < sides; i++) for (int way = 0; way < 4; way++) {
                int at = ((way < 2 ? i : -i) + (way % 2 == 0 ? 0 : 5) + sides) % sides;
                rings[way][2*at] = 5 * Math.cos(2*Math.PI*i/sides + .3);
                rings[way][2*at+1] = 5 * Math.sin(2*Math.PI*i/sides + .3);
            }
            CityBuilding first = null;
            for (double[] ring : rings) {
                CityBuilding b = new Land(CityFront.GERMAN).add(id, 12, CityUse.OFFICE, null, ring);
                if (first == null) first = b;
                for (int z = -6; z < 6; z++) for (int x = -6; x < 6; x++) {
                    var s = first.column(x + .5, z + .5, 1);
                    if (s != null) assertEquals(s.pane(), b.column(x + .5, z + .5, 1).pane(), sides + " sides, at " + x + " " + z);
                }
            }
        }
    }

    @Test void roundBuildingsHaveWindowsToo() {
        for (CityFront.Kit kit : KITS.keySet()) for (int sides = 12; sides <= 24; sides += 4) for (int id = 0; id < 6; id++) {
            double radius = 5;
            double[] ring = new double[2*sides];
            for (int i = 0; i < sides; i++) {
                ring[2*i] = radius * Math.cos(2*Math.PI*i/sides);
                ring[2*i+1] = radius * Math.sin(2*Math.PI*i/sides);
            }
            CityBuilding b = new Land(kit).add(id, 12, id % 2 == 0 ? CityUse.HOME : CityUse.OFFICE, null, ring);
            if (b.facade == null) continue;
            int edge = 0, open = 0;
            for (int z = -6; z < 6; z++) for (int x = -6; x < 6; x++) {
                var s = b.column(x + .5, z + .5, 1);
                if (s == null || !s.edge()) continue;
                edge++;
                assertFalse(s.corner());
                if (wall(b, s).substring(b.storey).contains("W")) open++;
            }
            assertTrue(open > edge * .12 && open < edge * .8, b.facade.kind() + " with " + sides + " sides: windows in " + open + " of " + edge + " columns");
        }
    }

    @Test void theSidesOfARowArePlainFromAfarToo() {
        for (int voxel : new int[]{1, 2, 4}) {
            int brown = 0, all = 0;
            for (int i = 0; i < 60; i++) {
                CityBuilding b = new Land(CityFront.AMERICAN).add(i, 12, CityUse.HOME, null, box(i * 8, 0, 8, 16));
                if (b.facade.kind() != CityFront.Kind.ROW) continue;
                for (double z = voxel * .5; z < 16; z += voxel) for (double x = b.minX + voxel * .5; x < b.maxX; x += voxel) {
                    var s = b.column(x, z, voxel);
                    all++;
                    if (s.state(s.roof(), voxel, CitySampling.FAR).is(b.facade.look().cornice())) brown++;
                }
            }
            assertTrue(all > 0 && brown < all * .3, "voxels of " + voxel + ": a cornice on " + brown + " of " + all + " roof columns");
        }
    }

    @Test void aHouseFarAwayNeverAsksForItsNeighbours() {
        int[] asked = {0};
        Land land = new Land(CityFront.AMERICAN) {
            @Override public CitySource.Features nearby(int x0, int z0, int width) {
                asked[0]++;
                return super.nearby(x0, z0, width);
            }
        };
        CityBuilding b = house(land, 1);
        for (int voxel : new int[]{2, 4, 8}) for (double z = .5; z < 13; z++) for (double x = b.minX + .5; x < b.maxX; x++) {
            var s = b.column(x, z, voxel);
            for (int y = s.bottom(); y <= s.roof(); y++) s.state(y, voxel, CitySampling.FAR);
        }
        assertEquals(0, asked[0]);
        assertEquals(CityFront.STOOP, b.stoop());
        assertTrue(asked[0] > 0);
    }

    @Test void blocksOfFlatsAndOfficesHaveWindowsFromAStreetAway() {
        for (CityFront.Kit kit : KITS.keySet()) for (CityUse use : new CityUse[]{CityUse.HOME, CityUse.OFFICE}) {
            int windows = 0, all = 0, columns = 0, striped = 0;
            for (int i = 0; i < 40; i++) {
                CityBuilding b = new Land(kit).add(i, 18 + i % 3 * 4, use, null, box(i * 60, 0, 28, 24));
                for (double x = b.minX + 1; x < b.maxX; x += 2) {
                    var s = b.column(x, 1, 2);
                    if (s == null || !s.edge()) continue;
                    Map<Block, Integer> seen = new HashMap<>();
                    int high = 0;
                    for (int y = (b.bottom() / 2 + 1) * 2; y < s.eave() - 2; y += 2, high++) seen.merge(s.state(y, 2, CitySampling.FAR).getBlock(), 1, Integer::sum);
                    int other = high - seen.getOrDefault(b.wall, 0);
                    all += high;
                    windows += other;
                    columns++;
                    for (var e : seen.entrySet()) {
                        assertTrue(e.getKey().defaultBlockState().canOcclude(), "see-through from afar: " + e.getKey());
                        if (e.getKey() != b.wall && e.getValue() > high * .7) striped++;
                    }
                }
            }
            assertTrue(windows > all * .08 && windows < all * .45, use + ": windows on " + windows + " of " + all);
            assertTrue(striped < columns * .01, striped + " of " + columns + " columns in one other block");
        }
    }

    @Test void noTimberInTheNorthAndLittleOcherInDanishBlocks() {
        for (CityFront.Look[] set : CityFront.kit("", 55, CityRoofKit.NORTHERN).homes()) for (CityFront.Look look : set) assertNull(look.beam());
        for (CityFront.Look look : CityFront.DANISH.blocks()[0]) assertNotSame(Blocks.YELLOW_TERRACOTTA, look.wall());
        assertTrue(java.util.Arrays.stream(CityFront.DANISH.homes()[0]).anyMatch(look -> look.wall() == Blocks.YELLOW_TERRACOTTA));
        long light = java.util.Arrays.stream(CityFront.AMERICAN.rows()[0]).filter(look -> look.cornice() != Blocks.BROWN_TERRACOTTA).distinct().count();
        assertTrue(light >= 3, "town houses with a light cornice " + light);
        for (CityFront.Kit kit : KITS.keySet()) for (CityFront.Look[][] looks : new CityFront.Look[][][]{kit.homes(), kit.blocks()})
            for (CityFront.Look[] set : looks) for (CityFront.Look look : set) assertNotSame(Blocks.MUSHROOM_STEM, look.wall(), "shows pores inside");
    }

    @Test void windowsStandOverEachOtherWithoutStripesBetweenThem() {
        int columns = 0;
        for (CityFront.Kit kit : KITS.keySet()) for (CityBuilding b : town(kit)) for (int x = (int) b.minX; x < b.maxX; x++) {
            List<Block> up = column(b, x);
            if (up.size() < 6) continue;
            columns++;
            Map<Block, Integer> count = new HashMap<>();
            for (Block block : up) if (!glass(block) && block != b.wall) count.merge(block, 1, Integer::sum);
            var look = b.facade.look();
            for (var e : count.entrySet()) if (e.getKey() != look.beam())
                assertTrue(e.getValue() <= up.size() * .5, e.getKey() + " is " + e.getValue() + " of " + up.size() + " blocks of a wall of " + b.wall);
            // Over the ground floor a column has a window on every storey or on none.
            if (b.facade.kind() == CityFront.Kind.HALL || up.size() < b.storey * 3) continue;
            Set<Boolean> open = new HashSet<>();
            for (int f = 1; (f + 1) * b.storey <= up.size(); f++) {
                boolean pane = false;
                for (int y = f * b.storey; y < (f + 1) * b.storey - 1; y++) pane |= glass(up.get(y));
                open.add(pane);
                if (pane) assertSame(look.beam() != null ? look.beam() : look.lintel(), up.get((f + 1) * b.storey - 1), "a lintel over the window");
            }
            assertEquals(1, open.size(), "windows on some storeys only: " + up);
        }
        assertTrue(columns > 20000, "columns " + columns);
    }

    @Test void noStreetFrontIsBlank() {
        for (CityFront.Kit kit : KITS.keySet()) for (CityBuilding b : town(kit)) {
            int panes = 0;
            for (int x = (int) b.minX; x < b.maxX; x++) panes += (int) column(b, x).stream().filter(CityFrontTest::glass).count();
            assertTrue(panes > 0, b.facade.kind() + ", " + b.use + ", " + b.height + " high, " + (b.maxX - b.minX) + " wide");
        }
    }

    /** The share of glass in the north wall from one height to another. */
    private static double glass(List<CityBuilding> from, int low, int high) {
        int panes = 0, all = 0;
        for (CityBuilding b : from) for (int x = (int) b.minX; x < b.maxX; x++) {
            List<Block> up = column(b, x);
            for (int y = low; y < Math.min(high, up.size() - 1); y++) {
                all++;
                if (glass(up.get(y))) panes++;
            }
        }
        return (double) panes / all;
    }

    @Test void shopsOfficesFlatsAndHallsHaveWindowsThatFit() {
        for (CityFront.Kit kit : KITS.keySet()) {
            Land land = new Land(kit);
            List<CityBuilding> shops = new ArrayList<>(), offices = new ArrayList<>(), flats = new ArrayList<>(), halls = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                double x = i * 60;
                shops.add(land.add(i, 16, CityUse.RETAIL, null, box(x, 0, 24, 24)));
                offices.add(land.add(100 + i, 18, CityUse.OFFICE, null, box(x, 0, 24, 24)));
                flats.add(land.add(200 + i, 18, CityUse.HOME, null, box(x, 0, 24, 24)));
                halls.add(land.add(300 + i, 9, CityUse.INDUSTRIAL, null, box(x, 0, 40, 30)));
            }
            for (var b : shops) assertTrue(b.facade.shop());
            for (var b : offices) assertSame(CityFront.Kind.OFFICE, b.facade.kind());
            for (var b : flats) assertSame(CityFront.Kind.FLATS, b.facade.kind());
            for (var b : halls) assertSame(CityFront.Kind.HALL, b.facade.kind());
            double street = glass(shops, 0, 3), up = glass(shops, 4, 99);
            assertTrue(street > .5 && street > up * 1.5, "shop windows " + street + ", over them " + up);
            double office = glass(offices, 0, 99), flat = glass(flats, 0, 99), hall = glass(halls, 0, 99);
            assertTrue(office > flat && office < .5, "offices " + office + ", flats " + flat);
            assertTrue(flat > .1, "flats " + flat);
            assertTrue(hall > .1 && glass(halls, 0, 1) == 0, "halls " + hall);
        }
    }

    private static final Set<Block> BROWN_AND_RED = Set.of(Blocks.BRICKS, Blocks.TERRACOTTA, Blocks.LIGHT_GRAY_TERRACOTTA, Blocks.PACKED_MUD, Blocks.MUD_BRICKS);

    @Test void rowsInNewYorkAreBrownstoneAndBrickWithACornice() {
        Land land = new Land(CityFront.AMERICAN);
        Map<Block, Integer> walls = new HashMap<>();
        int rows = 0, changes = 0;
        Block last = null;
        for (int i = 0; i < 1200; i++) {
            CityBuilding b = land.add(i * 7L, 11 + i % 3, CityUse.HOME, null, box(i * 6, 0, 6, 14));
            if (b.facade.kind() != CityFront.Kind.ROW) { assertNotNull(b.roof); continue; }
            rows++;
            walls.merge(b.wall, 1, Integer::sum);
            if (last != null && last != b.wall) changes++;
            last = b.wall;
            for (int x = (int) b.minX; x < b.maxX; x++) {
                var s = b.column(x + .5, .5, 1);
                assertSame(b.facade.look().cornice(), s.shell(s.roof()).getBlock(), "a cornice along the street");
            }
            // The wall against the next house has none of it.
            var side = b.column(b.minX + .5, 7.5, 1);
            assertSame(b.wall, side.shell(side.roof()).getBlock());
            assertSame(b.wall, side.shell(side.roof() - 1).getBlock());
        }
        int warm = walls.entrySet().stream().filter(e -> BROWN_AND_RED.contains(e.getKey())).mapToInt(Map.Entry::getValue).sum();
        assertTrue(rows > 900, "rows " + rows);
        assertTrue(warm > rows * .88 && warm < rows, warm + " of " + rows + " in brown and red: " + walls);
        assertTrue(walls.size() >= 6, walls.toString());
        assertTrue(changes > rows * .3 && changes < rows * .85, changes + " changes along " + rows + " houses");
    }

    @Test void theColourOfTheMapWinsAndShowsFromAfar() {
        for (String colour : new String[]{"#7a2f22", "#e8dcc0", "#6f6f6f", "white"}) {
            Set<Block> walls = new HashSet<>();
            for (CityFront.Kit kit : KITS.keySet()) for (int i = 0; i < 20; i++) for (int height : new int[]{7, 12, 18}) {
                CityBuilding b = new Land(kit).add(i, height, CityUse.HOME, colour, box(i * 100, 0, 9 + height, 12));
                walls.add(b.wall);
                assertSame(b.wall, b.facade.look().wall());
                assertNull(b.facade.look().beam());
                assertNotSame(b.wall, b.facade.look().lintel(), "a lintel that shows");
            }
            assertEquals(1, walls.size(), colour + " came out as " + walls);
        }
    }

    @Test void fromAfarAWallHasItsOwnColour() {
        for (int voxel : new int[]{2, 4, 8}) {
            int seen = 0;
            for (CityFront.Kit kit : KITS.keySet()) for (CityBuilding b : town(kit)) for (double x = b.minX + .5; x < b.maxX; x++) {
                var s = b.column(x, b.minZ + .5, voxel);
                if (s == null || !s.edge() || s.eave() - b.bottom() < 4) continue;
                if (voxel == 2 && (b.facade.kind() == CityFront.Kind.FLATS || b.facade.kind() == CityFront.Kind.OFFICE)) continue;
                assertTrue(s.state(b.bottom() + 2, voxel, CitySampling.FAR).is(b.wall), "voxels of " + voxel);
                seen++;
            }
            assertTrue(seen > 10000, "columns " + seen);
        }
        for (CityFront.Kit kit : KITS.keySet()) {
            Set<Block> homes = walls(kit.homes()[0]), blocks = walls(kit.blocks()[0]);
            if (kit.rows() != null) homes.addAll(walls(kit.rows()[0]));
            for (int i = 1; i <= 8; i++) assertTrue((i <= 4 ? homes : blocks).contains(CityFront.unders(kit)[i].getBlock()), "raised ground " + i);
        }
    }

    private static Set<Block> walls(CityFront.Look[] looks) { return java.util.Arrays.stream(looks).map(CityFront.Look::wall).collect(Collectors.toSet()); }

    @Test void frontsAreMadeOfWholeBlocks() {
        for (CityFront.Kit kit : KITS.keySet()) for (CityFront.Look[][] looks : new CityFront.Look[][][]{kit.homes(), kit.blocks(), kit.rows()}) {
            if (looks == null) continue;
            assertEquals(2, looks.length);
            for (CityFront.Look[] set : looks) for (CityFront.Look look : set)
                for (Block block : new Block[]{look.wall(), look.lintel(), look.sill(), look.cornice(), look.beam(), kit.plinth()}) {
                    if (block == null) continue;
                    BlockState state = block.defaultBlockState();
                    assertTrue(state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) && state.canOcclude(), block.toString());
                    assertNotSame(look.wall(), look.lintel());
                }
        }
    }

    @Test void beamsStandUnderSlopesOnly() {
        int beams = 0;
        for (CityFront.Kit kit : List.of(CityFront.GERMAN, CityFront.FRENCH)) for (int i = 0; i < 400; i++) {
            CityBuilding b = new Land(kit).add(i, 7 + i % 4 * 5, CityUse.HOME, null, box(i * 50, 0, 12, 10));
            if (b.facade == null || b.facade.look().beam() == null) continue;
            beams++;
            assertNotNull(b.roof);
            assertTrue(b.height <= 16);
        }
        assertTrue(beams > 20, "half-timbered houses " + beams);
        for (CityFront.Kit kit : KITS.keySet()) if (kit != CityFront.GERMAN && kit != CityFront.FRENCH)
            for (CityBuilding b : town(kit)) assertNull(b.facade.look().beam());
    }

    @Test void stoopsStandOnlyWhereTheStepsFit() {
        for (int id = 0; id < 30; id++) {
            assertEquals(CityFront.STOOP, house(new Land(CityFront.AMERICAN), id).stoop());
            // The kerb is too close, there is no street, or the street lies lower.
            assertEquals(0, house(new Land(CityFront.AMERICAN, 5, 0), id).stoop());
            assertEquals(0, house(new Land(CityFront.AMERICAN, 40, 0), id).stoop());
            assertEquals(0, house(new Land(CityFront.AMERICAN, 14, .4), id).stoop());
            for (CityFront.Kit kit : KITS.keySet()) if (kit != CityFront.AMERICAN) assertEquals(0, house(new Land(kit), id).stoop());
        }
    }

    /** A narrow house of three storeys under a flat roof, whatever its number says. */
    private static CityBuilding house(Land land, int id) {
        for (long i = id * 100L; ; i++) {
            CityBuilding b = land.add(i, 12, CityUse.HOME, null, box(id * 40, 0, 7, 13));
            if (b.roof == null) return b;
            land.buildings.removeLast();
        }
    }

    @Test void roomsAndFrontDoorsFitBehindEveryFront() {
        int homes = 0, stoops = 0;
        for (CityFront.Kit kit : KITS.keySet()) for (int height : new int[]{7, 8, 10, 12, 15}) for (int id = 0; id < 8; id++) {
            CityBuilding home = new Land(kit).add(id, height, CityUse.HOME, null, box(id * 50, 0, 7 + id % 3 * 2, 12));
            var plan = home.home ? home.rooms().plan : null;
            if (plan == null) continue;
            homes++;
            int above = home.bottom() + plan.floors() * home.storey, doors = 0;
            for (int z = -10; z < 24; z++) for (int x = id * 50 - 10; x < id * 50 + 24; x++) {
                if (HomeCell.element(home.door().at(x, 0, 1, z)) == Element.DOOR) doors++;
                var s = home.sample(x + .5, z + .5, 1);
                if (s != null && plan.inside(x, z)) assertTrue(above <= Math.min(s.roof(), s.eave()), "a room reaches into the roof");
            }
            assertEquals(1, doors, "front doors");
            if (home.stoop() == 0) continue;
            stoops++;
            assertEquals(66, home.bottom());
            assertTrue(home.porch().built() && home.porch().length() == CityFront.STOOP, "steps: " + home.porch().length());
        }
        assertTrue(homes > 500 && stoops > 15, homes + " homes, " + stoops + " with a stoop");
    }

    @Test void placesGetTheWallsTheyAreKnownFor() {
        assertSame(CityFront.AMERICAN, at(40.67, -73.98)); // Brooklyn
        assertSame(CityFront.DUTCH, at(52.512, 5.048)); // Edam
        assertSame(CityFront.GERMAN, at(49.377, 10.179)); // Rothenburg
        assertSame(CityFront.DANISH, at(55.68, 12.57)); // Copenhagen
        assertSame(CityFront.BRITISH, at(51.5, -.1)); // London
        assertSame(CityFront.FRENCH, at(49.18, -.37)); // Caen
        assertSame(CityFront.AUSTRALIAN, at(-33.88, 151.21)); // Sydney
        assertSame(CityFront.JAPANESE, at(35.0, 135.77)); // Kyoto
        assertSame(CityFront.MOROCCAN, at(31.63, -7.98)); // Marrakesh
        assertSame(CityFront.LATIN, at(12.15, -68.27)); // Bonaire
        Set<String> known = EarthCountries.all().stream().map(EarthCountries.Country::name).collect(Collectors.toSet()), wrong = new HashSet<>(CityFront.countries());
        wrong.removeAll(known);
        assertTrue(wrong.isEmpty(), "not in EPC3: " + wrong);
        for (CityRoofKit roofs : new HashSet<>(KITS.values())) assertNotNull(CityFront.kit("", 10, roofs));
        assertNotNull(CityFront.kit("", 10, CityRoofKit.HIGHLAND));
    }

    private static CityFront.Kit at(double latitude, double longitude) {
        String country = CityRegions.at(latitude, longitude);
        return CityFront.kit(country, latitude, CityRoofKit.of(country, latitude, () -> { throw new AssertionError("only asked where no country is known"); }, () -> false));
    }
}
