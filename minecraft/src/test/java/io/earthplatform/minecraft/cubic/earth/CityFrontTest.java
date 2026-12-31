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
    private record Land(CityFront.Kit kit, double street, double slope, List<Building> buildings) implements CityPlan.Terrain {
        Land(CityFront.Kit kit) { this(kit, 14, 0, new ArrayList<>()); }
        @Override public int land(int x, int z) { return 64 + (int) Math.floor(z * slope); }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 52; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean streetCities() { return true; }
        @Override public CityRoofKit roofs(int x, int z) { return KITS.get(kit); }
        @Override public CityFront.Kit fronts(int x, int z, CityRoofKit roofs) { return kit; }
        @Override public CitySource.Features nearby(int x0, int z0, int width) {
            return new CitySource.Features(buildings, List.of(new Road(-10000, -street, 10000, -street, "residential", false, false, false, 0, 0, 0)));
        }
        CityBuilding add(long id, int height, CityUse use, String colour, double... outline) {
            Building made = new Building(id, List.of(outline), height, 0, colour == null ? "" : colour, null, use);
            buildings.add(made);
            return new CityBuilding(made, 1234, this);
        }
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
        if (s != null && s.edge()) for (int y = b.bottom + 1; y < s.eave(); y++) out.add(s.shell(y).getBlock());
        return out;
    }

    private static boolean glass(Block block) { return block instanceof StainedGlassBlock; }

    @Test void windowsLieInAGridThatIsTheSameFromBothCorners() {
        for (CityFront.Kit kit : KITS.keySet()) for (CityBuilding b : town(kit)) for (double length : new double[]{3, 5.5, 6, 7.3, 9, 13, 20.4, 41}) {
            int windows = 0, last = 0;
            for (double at = .0137; at < length; at += .05) {
                int here = b.facade.place(at, length, false), there = b.facade.place(length - at, length, false);
                // A place just on an edge can fall on either side.
                if (here != b.facade.place(at + .001, length, false) || here != b.facade.place(at - .001, length, false)) continue;
                assertEquals(here, there, length + " long, at " + at);
                if (here == CityFront.WINDOW && last != here) windows++;
                last = here;
            }
            assertEquals(Math.max(1, (int) Math.floor((length + .5) / b.facade.bay())), windows, length + " long");
        }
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
                if (s == null || !s.edge() || s.eave() - b.bottom < 4) continue;
                assertTrue(s.state(b.bottom + 2, voxel, CitySampling.FAR).is(b.wall), "voxels of " + voxel);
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
            assertEquals(CityFront.STOOP, house(new Land(CityFront.AMERICAN), id).stoop);
            // The kerb is too close, there is no street, or the street lies lower.
            assertEquals(0, house(new Land(CityFront.AMERICAN, 8, 0, new ArrayList<>()), id).stoop);
            assertEquals(0, house(new Land(CityFront.AMERICAN, 40, 0, new ArrayList<>()), id).stoop);
            assertEquals(0, house(new Land(CityFront.AMERICAN, 14, .4, new ArrayList<>()), id).stoop);
            for (CityFront.Kit kit : KITS.keySet()) if (kit != CityFront.AMERICAN) assertEquals(0, house(new Land(kit), id).stoop);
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
            int above = home.bottom + plan.floors() * home.storey, doors = 0;
            for (int z = -10; z < 24; z++) for (int x = id * 50 - 10; x < id * 50 + 24; x++) {
                if (HomeCell.element(home.door().at(x, 0, 1, z)) == Element.DOOR) doors++;
                var s = home.sample(x + .5, z + .5, 1);
                if (s != null && plan.inside(x, z)) assertTrue(above <= Math.min(s.roof(), s.eave()), "a room reaches into the roof");
            }
            assertEquals(1, doors, "front doors");
            if (home.stoop == 0) continue;
            stoops++;
            assertEquals(66, home.bottom);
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
