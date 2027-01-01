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
