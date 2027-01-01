package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Rooms up in the roof, seen block by block: nothing is open to the sky, and the windows outside belong to rooms inside. */
class CityLoftTest {
    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    /** Two wings, three, a bay, and plain boxes. */
    private static final Map<String, double[]> OUTLINES = new LinkedHashMap<>();
    static {
        OUTLINES.put("L 12x12+6x4", new double[]{0, 0, 18, 0, 18, 4, 12, 4, 12, 12, 0, 12});
        OUTLINES.put("L 12x10+5x5", new double[]{0, 0, 17, 0, 17, 5, 12, 5, 12, 10, 0, 10});
        OUTLINES.put("T 15x8+7x7", new double[]{0, 0, 15, 0, 15, 8, 11, 8, 11, 15, 4, 15, 4, 8, 0, 8});
        OUTLINES.put("bay 12x10+4x2", new double[]{0, 2, 4, 2, 4, 0, 8, 0, 8, 2, 12, 2, 12, 12, 0, 12});
        OUTLINES.put("5x8", box(5, 8));
        OUTLINES.put("9x11", box(9, 11));
        OUTLINES.put("10x12", box(10, 12));
        OUTLINES.put("12.8x15", box(12.8, 15));
        OUTLINES.put("13.5x14.5", box(13.5, 14.5));
    }
    private static double[] box(double w, double d) { return new double[]{0, 0, w, 0, w, d, 0, d}; }

    /** One home on flat land, beside houses that are so high if the map has no height for it. */
    private record Land(CityFront.Kit kit, CityRoofKit roofs, int typical, List<Building> buildings) implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public int typicalHeight(int x, int z) { return typical; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return roofs; }
        @Override public CityFront.Kit fronts(int x, int z, CityRoofKit roofs) { return kit; }
        /** Every tower stands as a block of 7 m on the same outline. */
        @Override public List<Building> parts(Building mapped) {
            return mapped.height() < CityMassing.MIN_HEIGHT ? List.of() : List.of(new Building(~mapped.id(), mapped.rings(), 7, 0, "", null, mapped.use()));
        }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            return new CitySource.Features(buildings, List.of(new Road(-60, -14, 80, -14, "residential", false, false, false, 0, 0, 0)));
        }
    }

    /** One of the homes looked at, with its plan. A second one is the same home for somebody who only sees it from afar. */
    private record Home(String what, CityBuilding built, CityBuilding afar, HomePlan plan) {
        CityBuilding.Slice at(int x, int z) { return built.sample(x + .5, z + .5, 1); }
        int level(int floor) { return built.bottom() + plan.level(floor); }
        /** Whether a storey more than fits under the eaves lies in the roof. */
        boolean loft() { return built.roof != null && level(plan.floors()) > built.top - built.rise + 1; }
        int x0() { return (int) Math.floor(built.minX) - 1; }
        int x1() { return (int) Math.floor(built.maxX) + 1; }
        int z0() { return (int) Math.floor(built.minZ) - 1; }
        int z1() { return (int) Math.floor(built.maxZ) + 1; }
    }

    private static List<Home> all;
    private static synchronized List<Home> homes() {
        if (all != null) return all;
        List<Home> found = new ArrayList<>();
        for (CityFront.Kit kit : List.of(CityFront.GERMAN, CityFront.BRITISH, CityFront.AMERICAN, CityFront.JAPANESE))
            for (var outline : OUTLINES.entrySet()) for (int angle : new int[]{0, 15, 30, 45}) for (boolean mapped : new boolean[]{true, false})
                for (int height : new int[]{8, 11, 12, 16}) for (int id = 1; id <= 2; id++) {
                    Building made = new Building(id * 7919L + height * 31L + angle, List.of(turned(outline.getValue(), angle)), mapped ? height : 5, 0, "", null, CityUse.HOME);
                    Land land = new Land(kit, CityFrontTest.KITS.get(kit), mapped ? 0 : height, List.of(made));
                    CityBuilding home = new CityBuilding(made, 1234, land);
                    if (!home.home || home.roof == null || home.rooms().plan == null || !home.rooms().plan.furnished()) continue;
                    found.add(new Home(outline.getKey() + " at " + angle + ", " + (mapped ? "" : "guessed beside ") + height + " m, "
                             + home.height + " high, rise " + home.rise + ", id " + id, home, new CityBuilding(made, 1234, land), home.rooms().plan));
                }
        return all = found;
    }

    private static double[] turned(double[] ring, double degrees) {
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        double[] out = new double[ring.length];
        for (int i = 0; i < ring.length; i += 2) {
            out[i] = ring[i] * cos - ring[i + 1] * sin + (degrees == 0 ? 0 : .37);
            out[i + 1] = ring[i] * sin + ring[i + 1] * cos + (degrees == 0 ? 0 : .21);
        }
        return out;
    }

    private static boolean full(BlockState state) { return state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO); }
    private static boolean shuts(BlockState state, Direction side) { return state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, side); }
    private static BlockState near(CityBuilding.Slice s, int y) { return s.state(y, 1, CitySampling.NEAR); }
    /** Under the roof of a column, where a room can be. */
    private static boolean under(Home home, CityBuilding.Slice s, int y) { return s != null && home.plan.inside(s.x(), s.z()) && y < (s.chimney() ? s.eave() : s.roof()); }

    private static void none(Map<String, Integer> faults, int homes, String what) {
        int sum = faults.values().stream().mapToInt(Integer::intValue).sum();
        assertTrue(faults.isEmpty(), sum + " " + what + " in " + faults.size() + " of " + homes + " homes: " + faults.entrySet().stream().limit(4).toList());
    }

    /** A lower roof beside a room must not leave a hole, nor a stair or a slab half of one. */
    @Test void noRoomIsOpenToTheSky() {
        Map<String, Integer> open = new TreeMap<>();
        int lofts = 0, blocks = 0;
        for (Home home : homes()) {
            if (home.loft()) lofts++;
            for (int z = home.z0(); z <= home.z1(); z++) for (int x = home.x0(); x <= home.x1(); x++) {
                var s = home.at(x, z);
                for (int y = home.built.bottom() + 1; under(home, s, y); y++) {
                    if (full(near(s, y))) continue;
                    blocks++;
                    for (Direction side : Direction.values()) {
                        if (side == Direction.DOWN) continue;
                        int to = y + side.getStepY();
                        var next = side == Direction.UP ? s : home.at(x + side.getStepX(), z + side.getStepZ());
                        if (under(home, next, to)) continue;
                        // The way out through the front door.
                        if (next != null && next.door() != 0 && to <= home.built.bottom() + 2) continue;
                        if (next == null || !shuts(near(next, to), side.getOpposite())) open.merge(home.what + " at " + x + ", " + y + ", " + z + " " + side, 1, Integer::sum);
                    }
                }
            }
        }
        assertTrue(homes().size() > 1000 && lofts > 200 && blocks > 500000, homes().size() + " homes, " + lofts + " with a storey in the roof, " + blocks + " blocks");
        none(open, homes().size(), "holes");
    }

    /** People who go up do not hit their heads, and find a storey up there, not a corner of one. */
    @Test void stairsUpIntoTheRoofHaveHeadroom() {
        Map<String, Integer> low = new TreeMap<>();
        int steps = 0;
        for (Home home : homes()) for (int f = 0; f < home.plan.floors(); f++) {
            int high = 0;
            for (int z = home.z0(); z <= home.z1(); z++) for (int x = home.x0(); x <= home.x1(); x++) {
                if (!home.plan.inside(x, z)) continue;
                if (HomeCell.element(home.plan.at(x, f, 2, z)) != Element.EMPTY) high++;
                var s = home.at(x, z);
                for (int h = 0; h < home.plan.floorHeight(f); h++) if (HomeCell.element(home.plan.at(x, f, h, z)) == Element.STAIR) {
                    steps++;
                    for (int y = home.level(f) + h + 1; y <= home.level(f) + h + 2; y++)
                        if (!near(s, y).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() || !under(home, s, y)) low.merge(home.what, 1, Integer::sum);
                }
            }
            assertTrue(high >= 12, "a storey of " + high + " blocks in " + home.what);
        }
        assertTrue(steps > 5000, steps + " steps");
        none(low, homes().size(), "steps without headroom");
    }

    /** Glass where no room is looks into the filled roof, and a room without any is dark. */
    @Test void windowsInTheRoofBelongToRooms() {
        Map<String, Integer> blind = new TreeMap<>(), dark = new TreeMap<>(), other = new TreeMap<>();
        int panes = 0, lofts = 0, upper = 0, ends = 0;
        for (Home home : homes()) {
            int last = home.plan.floors() - 1, floor = home.level(last), lit = 0;
            for (int z = home.z0(); z <= home.z1(); z++) for (int x = home.x0(); x <= home.x1(); x++) {
                var s = home.at(x, z);
                if (s == null || home.plan.inside(x, z)) continue;
                var far = home.afar.sample(x + .5, z + .5, 1);
                for (int y = home.built.bottom() + 1; y <= s.roof(); y++) {
                    boolean glass = near(s, y).is(home.built.glazing());
                    if (glass != far.state(y, 1, CitySampling.FAR).is(home.built.glazing())) other.merge(home.what, 1, Integer::sum);
                    if (!glass || s.door() != 0) continue;
                    panes++;
                    int f = home.plan.floorAt(y - home.built.bottom());
                    boolean up = f == last && home.loft(), seen = false, air = false;
                    for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                        // A slanted wall goes in steps, so below the roof a pane at the corner of one can have its room across the corner.
                        var next = dx == 0 || dz == 0 || !up ? home.at(x + dx, z + dz) : null;
                        if (f > last || !under(home, next, y)) continue;
                        Element cell = HomeCell.element(home.plan.at(next.x(), f, y - home.level(f), next.z()));
                        seen |= cell != Element.EMPTY;
                        air |= cell != Element.EMPTY && cell != Element.WALL;
                    }
                    if (!seen) blind.merge(home.what, 1, Integer::sum);
                    if (air && y > floor) lit++;
                    if (up) upper++;
                    // The wall between two rooms can end at a window, as it can below. A front is the same from both ends whatever is inside.
                    if (up && !air) ends++;
                }
            }
            if (!home.loft()) continue;
            lofts++;
            if (lit == 0) dark.merge(home.what, 1, Integer::sum);
        }
        assertTrue(lofts > 200 && panes > 20000, lofts + " storeys in the roof, " + panes + " panes");
        none(blind, homes().size(), "panes with no room behind them");
        none(dark, lofts, "dark storeys");
        assertTrue(ends <= .05 * upper, "inner walls end at " + ends + " of " + upper + " panes in the roof");
        none(other, homes().size(), "panes that look different from afar");
    }

    /** In a row a window has to look past the houses next door, not at their walls. */
    @Test void windowsInTheRoofLookPastTheNeighbours() {
        int lofts = 0, blind = 0;
        for (CityFront.Kit kit : List.of(CityFront.GERMAN, CityFront.BRITISH)) for (int wide : new int[]{9, 11, 13, 16}) for (int beside : new int[]{11, 20}) for (long id : new long[]{25823880, 7, 8, 9, 10, 11, 12, 13, 14, 15}) {
            Building made = new Building(id, List.of(new double[]{0, 0, wide, 0, wide, 15, 0, 15}), 5, 0, "", null, CityUse.HOME);
            List<Building> row = new ArrayList<>(List.of(made));
            for (int side : new int[]{-10, wide}) row.add(new Building(id + 1000 + side, List.of(new double[]{side, 0, side + 10, 0, side + 10, 15, side, 15}), beside, 0, "", null, CityUse.HOME));
            Land land = new Land(kit, CityFrontTest.KITS.get(kit), 7, row);
            CityBuilding home = new CityBuilding(made, 1234, land);
            if (!home.home || home.roof == null || home.rooms().plan == null || !home.front().loft().any()) continue;
            lofts++;
            boolean open = false;
            List<CityBuilding> others = row.stream().skip(1).map(b -> new CityBuilding(b, 1234, land)).toList();
            for (int z = 0; z < 15; z++) for (int x = 0; x < wide; x++) for (int y = home.bottom() + home.front().loft().floor() + 1; y <= home.top; y++) {
                if (!home.front().loft().glass(x, y - home.bottom() - home.front().loft().floor(), z)) continue;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    int nx = x + side.getStepX(), nz = z + side.getStepZ(), at = y;
                    open |= home.sample(nx + .5, nz + .5, 1) == null && others.stream().map(o -> o.sample(nx + .5, nz + .5, 1)).noneMatch(s -> s != null && s.roof() >= at);
                }
            }
            if (!open) blind++;
        }
        assertTrue(lofts > 10, lofts + " storeys in the roof");
        assertEquals(0, blind, "storeys in the roof with glass against the neighbours only, of " + lofts);
    }

    /** A wall next door that ends halfway up the storey takes the lower panes only, whatever that building is, and one that ends below it none. */
    @Test void wallsNextDoorTakeThePanesTheyReach() {
        int halfway = 0, shops = 0, towers = 0, panes = 0;
        Map<String, Integer> blind = new TreeMap<>(), blank = new TreeMap<>(), missing = new TreeMap<>(), dark = new TreeMap<>(), other = new TreeMap<>();
        for (CityFront.Kit kit : List.of(CityFront.GERMAN, CityFront.BRITISH)) for (int[] size : new int[][]{{9, 15}, {13, 15}, {15, 8}, {16, 9}, {15, 11}}) for (CityUse use : List.of(CityUse.HOME, CityUse.OFFICE, CityUse.INDUSTRIAL))
            for (int beside : new int[]{4, 5, 6, 7, 8, 9, 10, 12, 14, 60}) for (long id = 7; id <= 10; id++) {
                int wide = size[0], deep = size[1];
                Building made = new Building(id, List.of(box(wide, deep)), 5, 0, "", null, CityUse.HOME);
                List<Building> row = new ArrayList<>(List.of(made));
                for (int side : new int[]{-10, wide}) row.add(new Building(id + 1000 + side, List.of(new double[]{side, 0, side + 10, 0, side + 10, deep, side, deep}), beside, 0, "", null, use));
                Land land = new Land(kit, CityFrontTest.KITS.get(kit), 7, row);
                CityBuilding home = new CityBuilding(made, 1234, land), alone = new CityBuilding(made, 1234, new Land(kit, CityFrontTest.KITS.get(kit), 7, List.of(made)));
                if (!home.home || home.roof == null || home.rooms().plan == null || !home.front().loft().any() || alone.rooms().plan == null || !alone.front().loft().any()) continue;
                String what = wide + " by " + deep + " beside " + use + " of " + beside + ", id " + id;
                var loft = home.front().loft();
                int floor = home.bottom() + loft.floor(), lit = 0;
                boolean reached = false;
                List<CityBuilding> others = row.stream().skip(1).map(b -> land.parts(b).isEmpty() ? b : land.parts(b).getFirst()).map(b -> new CityBuilding(b, 1234, land)).toList();
                if (!java.util.Arrays.equals(loft.panes(), new CityBuilding(made, 1234, land).front().loft().panes())) other.merge(what, 1, Integer::sum);
                for (int z = 0; z < deep; z++) for (int x = 0; x < wide; x++) for (int y = floor + 1; y <= home.top; y++) {
                    boolean open = false;
                    for (Direction side : Direction.Plane.HORIZONTAL) {
                        int nx = x + side.getStepX(), nz = z + side.getStepZ(), at = y;
                        if (home.sample(nx + .5, nz + .5, 1) != null) continue;
                        boolean shut = others.stream().map(o -> o.sample(nx + .5, nz + .5, 1)).anyMatch(s -> s != null && s.roof() >= at);
                        open |= !shut;
                        reached |= shut;
                    }
                    if (loft.glass(x, y - floor, z)) {
                        panes++;
                        if (open) lit++; else (use == CityUse.HOME ? blind : blank).merge(what, 1, Integer::sum);
                    } else if (open && alone.front().loft().floor() == loft.floor() && alone.front().loft().glass(x, y - floor, z)) missing.merge(what, 1, Integer::sum);
                }
                if (lit == 0) dark.merge(what, 1, Integer::sum);
                if (reached && others.getFirst().top < home.top - 1) halfway++;
                if (use != CityUse.HOME && reached) shops++;
                if (beside == 60) towers++;
            }
        assertTrue(halfway > 20 && shops > 20 && towers > 5 && panes > 1000, halfway + " beside a wall that ends halfway, " + shops + " beside no home, " + towers + " beside a tower, " + panes + " panes");
        int homes = halfway;
        org.junit.jupiter.api.Assertions.assertAll(() -> none(blind, homes, "panes against the wall of a home"), () -> none(blank, homes, "panes against the wall of no home"));
        none(missing, halfway, "panes gone over the neighbour's roof");
        none(dark, halfway, "dark storeys");
        none(other, halfway, "storeys that look different from afar");
    }

    /** Bits of the highest storey that are cut off from it are filled, and what is filled has no window; nor is there glass in the middle of a house. */
    @Test void noGlassBelongsToWhatIsFilled() {
        int cut = 0, filled = 0, within = 0;
        List<Home> seen = new ArrayList<>(homes());
        for (var outline : Map.of("L 10x10+4x2.5", new double[]{0, 0, 14, 0, 14, 2.5, 10, 2.5, 10, 10, 0, 10}, "L 12x12+6x4", OUTLINES.get("L 12x12+6x4"),
                "U 12.3x11", new double[]{0, 0, 12.3, 0, 12.3, 11, 8.5, 11, 8.5, 5, 3.8, 5, 3.8, 11, 0, 11}).entrySet())
            for (int angle = 0; angle < 90; angle += outline.getKey().startsWith("U") ? 11 : 15) for (int height : new int[]{8, 11, 12}) for (int id = 1; id <= 6; id++) {
                Building made = new Building(id * 7919L + angle, List.of(turned(outline.getValue(), angle)), height, 0, "", null, CityUse.HOME);
                Land land = new Land(CityFront.GERMAN, CityFrontTest.KITS.get(CityFront.GERMAN), 0, List.of(made));
                CityBuilding home = new CityBuilding(made, 1234, land);
                if (home.home && home.roof != null && home.rooms().plan != null && home.rooms().plan.furnished()) seen.add(new Home(outline.getKey() + " at " + angle + ", " + height + " m, id " + id, home, home, home.rooms().plan));
            }
        Map<String, Integer> faults = new TreeMap<>(), inner = new TreeMap<>(), sealed = new TreeMap<>();
        for (Home home : seen) {
            sealed(home).forEach(at -> sealed.merge(home.what + " at " + at, 1, Integer::sum));
            int wide = home.x1() - home.x0() + 3, last = home.plan.floors() - 1;
            int[] piece = new int[wide * (home.z1() - home.z0() + 3)], size = new int[piece.length + 1];
            int pieces = 0;
            for (int z = home.z0(); z <= home.z1(); z++) for (int x = home.x0(); x <= home.x1(); x++) {
                var s = home.at(x, z);
                if (home.plan.inside(x, z) && s != null) for (int y = home.built.bottom() + 1; y < s.roof(); y++) {
                    within++;
                    if (near(s, y).is(home.built.glazing()) && HomeCell.element(home.plan.at(x, Math.min(last, home.plan.floorAt(y - home.built.bottom())), 1, z)) != Element.GLASS) inner.merge(home.what + " at " + x + ", " + y + ", " + z, 1, Integer::sum);
                }
                int from = (z - home.z0() + 1) * wide + x - home.x0() + 1;
                if (piece[from] != 0 || !home.plan.inside(x, z)) continue;
                var todo = new java.util.ArrayDeque<Integer>(List.of(from));
                piece[from] = ++pieces;
                while (!todo.isEmpty()) {
                    int at = todo.pop();
                    size[pieces]++;
                    for (int step : new int[]{1, -1, wide, -wide}) if (piece[at + step] == 0 && home.plan.inside((at + step) % wide + home.x0() - 1, (at + step) / wide + home.z0() - 1)) {
                        piece[at + step] = pieces;
                        todo.push(at + step);
                    }
                }
            }
            if (pieces < 2) continue;
            cut++;
            int main = 1;
            for (int p = 2; p <= pieces; p++) if (size[p] > size[main]) main = p;
            for (int z = home.z0(); z <= home.z1(); z++) for (int x = home.x0(); x <= home.x1(); x++) {
                if (!home.built.front().loft().window(x, z)) continue;
                int at = (z - home.z0() + 1) * wide + x - home.x0() + 1, rooms = 0, scraps = 0;
                for (int step : new int[]{1, -1, wide, -wide}) if (piece[at + step] == main) rooms++; else if (piece[at + step] != 0) scraps++;
                filled += scraps;
                if (scraps > 0 && rooms == 0) faults.merge(home.what + " at " + x + ", " + z, 1, Integer::sum);
            }
        }
        assertTrue(cut > 20 && within > 500000, cut + " homes with a bit cut off, " + within + " blocks");
        none(faults, cut, "windows of what is filled");
        none(inner, seen.size(), "blocks of glass inside a home");
        none(sealed, seen.size(), "blocks of air shut in under the roof");
    }

    /** Air on the highest floor that has no way to the rest of it, not even through a door, nor is the shallow place of a window before an inner wall of it. */
    private static List<String> sealed(Home home) {
        int last = home.plan.floors() - 1;
        List<java.util.Set<BlockPos>> pieces = new ArrayList<>();
        java.util.Set<BlockPos> done = new java.util.HashSet<>();
        for (int z = home.z0(); z <= home.z1(); z++) for (int x = home.x0(); x <= home.x1(); x++) {
            BlockPos from = new BlockPos(x, 0, z);
            if (!free(home, last, from) || !done.add(from)) continue;
            java.util.Set<BlockPos> piece = new java.util.LinkedHashSet<>(List.of(from));
            var todo = new java.util.ArrayDeque<>(piece);
            while (!todo.isEmpty()) {
                BlockPos at = todo.pop();
                for (Direction side : Direction.Plane.HORIZONTAL) if (free(home, last, at.relative(side)) && done.add(at.relative(side))) {
                    piece.add(at.relative(side));
                    todo.push(at.relative(side));
                }
            }
            pieces.add(piece);
        }
        pieces.sort(java.util.Comparator.comparingInt(java.util.Set::size));
        return pieces.stream().limit(Math.max(0, pieces.size() - 1)).filter(piece -> piece.stream().noneMatch(at -> beside(home, done, piece, at))).flatMap(java.util.Set::stream).map(at -> at.getX() + ", " + at.getZ()).toList();
    }

    /** Whether other air is on the far side of a wall one block thick. */
    private static boolean beside(Home home, java.util.Set<BlockPos> air, java.util.Set<BlockPos> piece, BlockPos at) {
        for (Direction side : Direction.Plane.HORIZONTAL) if (home.plan.inside(at.getX() + side.getStepX(), at.getZ() + side.getStepZ())) for (Direction on : Direction.Plane.HORIZONTAL) {
            BlockPos next = at.relative(side).relative(on);
            if (air.contains(next) && !piece.contains(next)) return true;
        }
        return false;
    }

    private static boolean free(Home home, int floor, BlockPos at) {
        if (home.plan.inside(at.getX(), at.getZ())) for (int h = 1; h < home.plan.floorHeight(floor); h++) {
            Element cell = HomeCell.element(home.plan.at(at.getX(), floor, h, at.getZ()));
            if (cell != Element.EMPTY && cell != Element.WALL) return true;
        }
        return false;
    }

    /** Three blocks left under the eaves are a storey, and no other one starts above it in the slope. */
    @Test void noStoreyStartsOverTheEaves() {
        int homes = 0;
        for (double w = 12.7; w < 12.95; w += .1) for (int d = 14; d <= 16; d++) for (CityFront.Kit kit : List.of(CityFront.GERMAN, CityFront.BRITISH)) for (int id = 1; id <= 6; id++) {
            Building made = new Building(id * 7919L, List.of(box(w, d)), 16, 0, "", null, CityUse.HOME);
            CityBuilding home = new CityBuilding(made, 1234, new Land(kit, CityFrontTest.KITS.get(kit), 0, List.of(made)));
            if (!home.home || home.roof == null || home.rooms().plan == null) continue;
            homes++;
            HomePlan plan = home.rooms().plan;
            assertTrue(plan.level(plan.floors() - 1) <= home.top - home.rise - home.bottom(), "floor " + plan.level(plan.floors() - 1) + " of " + plan.floors() + " in "
                    + w + " by " + d + ", eaves at " + (home.top - home.rise - home.bottom()));
            CityHomeTest.staysUnderTheRoof(home);
        }
        assertTrue(homes > 60, homes + " homes");
    }
}
