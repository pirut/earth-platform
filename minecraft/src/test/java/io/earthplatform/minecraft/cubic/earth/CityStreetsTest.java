package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityStreetsTest {
    private static final int NONE = Integer.MIN_VALUE;
    /** What a street's surface is made of; lamps, railings and houses are left out. */
    private static final Set<Block> PAVING = Set.of(GRAY_CONCRETE, WHITE_CONCRETE, YELLOW_TERRACOTTA, SMOOTH_STONE, POLISHED_ANDESITE,
            ANDESITE, COBBLESTONE, BRICKS, DEEPSLATE_TILE_SLAB, SMOOTH_QUARTZ_SLAB, BAMBOO_MOSAIC_SLAB, SMOOTH_STONE_SLAB,
            POLISHED_ANDESITE_SLAB, ANDESITE_SLAB, COBBLESTONE_SLAB, BRICK_SLAB);
    /** A slope of one in ten with bumps two blocks up and down on it. */
    private static final IntBinaryOperator BUMPY = (x, z) -> 64 + Math.floorDiv(x, 10) + Math.floorMod(x * 31 + z * 17 ^ x * z, 5) - 2;
    private static final IntBinaryOperator FLAT = (x, z) -> 64;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final class Town implements CityPlan.Terrain {
        final IntBinaryOperator land;
        final String country;
        final double latitude;
        final Features features;
        final CityStreets streets;
        IntBinaryOperator water = (x, z) -> -100;

        Town(IntBinaryOperator land, String country, double latitude, boolean streets, Features features) {
            this.land = land;
            this.country = country;
            this.latitude = latitude;
            this.features = features;
            this.streets = streets ? new CityStreets(this, (x, z, width) -> features) : null;
        }
        Town(IntBinaryOperator land, String country, Features features) { this(land, country, 48, true, features); }

        @Override public int land(int x, int z) { return land.applyAsInt(x, z); }
        @Override public int water(int x, int z) { return water.applyAsInt(x, z); }
        @Override public double latitude(int x, int z) { return latitude; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean horizonCities() { return true; }
        @Override public CityStreets streets() { return streets; }
        @Override public String country(int x, int z) { return country; }

        CityPlan plan(int cx, int cz, int level) {
            int width = 16 << level;
            return CityPlan.build(cx * width, cz * width, 1 << level, this, features, f -> new CityBuilding(f, 1234, this));
        }
        CityPlan.Cell cell(int x, int z) { return plan(x >> 4, z >> 4, 0).cells[(z & 15) * 16 + (x & 15)]; }
        /** The cells of an area, a chunk made once. */
        CityPlan.Cell[][] area(int x0, int z0, int width, int depth) {
            CityPlan.Cell[][] out = new CityPlan.Cell[width][depth];
            for (int cx = x0 >> 4; cx << 4 < x0 + width; cx++) for (int cz = z0 >> 4; cz << 4 < z0 + depth; cz++) {
                CityPlan plan = plan(cx, cz, 0);
                for (int i = 0; i < 256; i++) {
                    int x = cx * 16 + (i & 15) - x0, z = cz * 16 + (i >> 4) - z0;
                    if (x >= 0 && z >= 0 && x < width && z < depth) out[x][z] = plan.cells[i];
                }
            }
            return out;
        }
    }

    private static Road road(double x, double z, double endX, double endZ, String kind, boolean bridge, boolean urban, String country) {
        return new Road(x, z, endX, endZ, kind, false, bridge, false, bridge ? 1 : 0, 0, 0,
                new RoadInfo(0, false, false, 0, 0, 0, "", "", country, urban));
    }

    private static Building house(int id, int x, int z, int width, int depth, int height) {
        return new Building(id, List.of(new double[]{x, z, x + width, z, x + width, z + depth, x, z + depth}), height, 0, "");
    }

    /** Blocks of houses of 40 by 40 with streets 12 wide between them; the streets' centre lines are at multiples of 52. */
    private static List<Building> centre(int height) {
        List<Building> out = new ArrayList<>();
        for (int i = -4; i < 6; i++) for (int j = -4; j < 6; j++) out.add(house(out.size() + 1, i * 52 + 6, j * 52 + 6, 40, 40, height));
        return out;
    }

    private static boolean inHouse(int x, int z) {
        return Math.floorMod(x, 52) >= 6 && Math.floorMod(x, 52) < 46 && Math.floorMod(z, 52) >= 6 && Math.floorMod(z, 52) < 46;
    }

    /** Height of the paving in half blocks, or {@link #NONE}. */
    private static int halves(CityPlan.Cell cell) {
        if (cell == null) return NONE;
        for (int y = cell.top() + 2; y > 40; y--) {
            BlockState state = cell.state(y, 1, CitySampling.NEAR);
            if (state != null && PAVING.contains(state.getBlock())) return 2 * y - (state.getBlock() instanceof SlabBlock ? 1 : 0);
        }
        return NONE;
    }

    private static Block paving(CityPlan.Cell cell) {
        int halves = halves(cell);
        return halves == NONE ? null : cell.state(halves + 1 >> 1, 1, CitySampling.NEAR).getBlock();
    }

    @Test void streetIsLevelAcrossAndClimbsInHalfBlocks() {
        var features = new Features(List.of(), List.of(road(-80, 8.5, 176, 8.5, "primary", false, true, "Italy")));
        var cells = new Town(BUMPY, "Italy", features).area(0, 0, 96, 16);
        int climbed = halves(cells[95][8]) - halves(cells[0][8]);
        assertTrue(climbed >= 16 && climbed <= 22, "follows the slope: " + climbed);
        for (int x = 0; x < 96; x++) {
            int here = halves(cells[x][8]);
            for (int z = 3; z <= 13; z++) assertEquals(here, halves(cells[x][z]), "level across at " + x + ", " + z);
            if (x > 0) {
                int step = here - halves(cells[x - 1][8]);
                assertTrue(step == 0 || step == 1, "climbs evenly at " + x + ": " + step);
            }
        }
        var old = new Town(BUMPY, "Italy", 48, false, features).area(0, 0, 96, 16);
        assertTrue(IntStream.range(1, 96).anyMatch(x -> Math.abs(halves(old[x][8]) - halves(old[x - 1][8])) >= 2),
                "the ground must be rough enough to tell");
    }

    @Test void streetsMeetWithoutAStepAtCrossingsAndBridges() {
        // The bridge runs on from the street over a cut, and a second street crosses at a slant.
        IntBinaryOperator land = (x, z) -> x >= 70 && x < 110 ? 50 : BUMPY.applyAsInt(Math.min(x, 60), z);
        var town = new Town(land, "Italy", new Features(List.of(), List.of(
                road(-80, 24.5, 60, 24.5, "primary", false, true, "Italy"),
                road(60, 24.5, 120, 24.5, "primary", true, true, "Italy"),
                road(-30, -50, 70, 90, "secondary", false, true, "Italy"))));
        var cells = town.area(0, 0, 80, 48);
        for (int x = 0; x < 80; x++) for (int z = 22; z <= 26; z++) {
            int here = halves(cells[x][z]);
            assertNotEquals(NONE, here, "no gap at " + x + ", " + z);
            if (x > 0) assertTrue(Math.abs(here - halves(cells[x - 1][z])) <= 1, "step along at " + x + ", " + z);
            if (z > 22) assertTrue(Math.abs(here - halves(cells[x][z - 1])) <= 1, "step across at " + x + ", " + z + ": " + here + " " + halves(cells[x][z - 1]));
        }
    }

    @Test void centreIsPavedFrontToFrontAndNeverThroughAHouse() {
        List<Road> roads = new ArrayList<>();
        for (int i = -3; i < 6; i++) {
            roads.add(road(i * 52, -200, i * 52, 300, "minor", false, true, "Italy"));
            roads.add(road(-200, i * 52, 300, i * 52, "minor", false, true, "Italy"));
        }
        var houses = centre(9);
        var town = new Town(BUMPY, "Italy", new Features(houses, roads));
        var bare = new Town(BUMPY, "Italy", new Features(houses, List.of()));
        var cells = town.area(0, 0, 104, 104);
        var without = bare.area(0, 0, 104, 104);
        for (int x = 0; x < 104; x++) for (int z = 0; z < 104; z++) {
            if (!inHouse(x, z)) {
                assertEquals(COBBLESTONE, base(paving(cells[x][z])), "paved at " + x + ", " + z);
                continue;
            }
            for (int y = 55; y < 90; y++)
                assertEquals(without[x][z].state(y, 1, CitySampling.NEAR), cells[x][z].state(y, 1, CitySampling.NEAR), "house at " + x + ", " + z);
        }
    }

    private static Block base(Block paving) {
        return paving == COBBLESTONE_SLAB ? COBBLESTONE : paving == BRICK_SLAB ? BRICKS : paving == DEEPSLATE_TILE_SLAB ? GRAY_CONCRETE
                : paving == SMOOTH_STONE_SLAB ? SMOOTH_STONE : paving;
    }

    @Test void suburbKeepsItsGardens() {
        List<Building> houses = new ArrayList<>();
        for (int i = -5; i < 12; i++) {
            houses.add(house(houses.size() + 1, i * 24, 22, 10, 10, 7));
            houses.add(house(houses.size() + 1, i * 24, -16, 10, 10, 7));
        }
        var cells = new Town(FLAT, "Italy", new Features(houses, List.of(road(-120, 8.5, 260, 8.5, "minor", false, true, "Italy")))).area(0, -4, 96, 26);
        for (int x = 0; x < 96; x++) {
            assertEquals(GRAY_CONCRETE, base(paving(cells[x][12])), "carriageway at " + x);
            assertNotNull(paving(cells[x][8]), "pavement at " + x);
            assertNotNull(paving(cells[x][17]), "pavement at " + x);
            for (int z : new int[]{0, 1, 2, 22, 23, 24}) assertNull(cells[x][z], "garden at " + x + ", " + z);
        }
    }

    @Test void mappedParkInACentreStaysGreen() {
        // The middle block of houses is a park that reaches to the pavement.
        var houses = new ArrayList<>(centre(9));
        houses.removeIf(b -> b.rings().getFirst()[0] == 58 && b.rings().getFirst()[1] == 58);
        int[] flags = new int[160 * 160];
        for (int z = 57; z < 99; z++) for (int x = 57; x < 99; x++) flags[z * 160 + x] = CityWaterfront.GRASS;
        var roads = List.of(road(52, -200, 52, 58, "minor", false, true, "Italy"),
                road(52, 58, 52, 98, "minor", false, true, "Italy"), road(52, 98, 52, 300, "minor", false, true, "Italy"), road(-200, 52, 300, 52, "minor", false, true, "Italy"));
        var cells = new Town(FLAT, "Italy", new Features(houses, roads, CityWaterfront.raster(0, 0, 160, flags))).area(0, 0, 112, 112);
        for (int z = 62; z < 94; z++) for (int x = 62; x < 94; x++) assertNull(cells[x][z], "park at " + x + ", " + z);
        // A front garden mapped as a lawn, between the pavement and a house further back.
        var set = new ArrayList<>(houses);
        set.add(house(999, 68, 58, 30, 40, 9));
        var garden = new Town(FLAT, "Italy", new Features(set, roads, CityWaterfront.raster(0, 0, 160, flags))).area(48, 62, 32, 32);
        var court = new Town(FLAT, "Italy", new Features(set, roads)).area(48, 62, 32, 32);
        for (int z = 0; z < 32; z++) for (int x = 60; x < 68; x++) {
            assertNull(garden[x - 48][z], "garden at " + x + ", " + (z + 62));
            assertNotNull(paving(court[x - 48][z]));
        }
        var unmapped = new Town(FLAT, "Italy", new Features(houses, roads)).area(48, 48, 32, 32);
        assertNotNull(paving(unmapped[16][16]), "a court without a mapped lawn is paved");
    }

    private static Block street(String country, double latitude, String kind, int height) {
        var town = new Town(FLAT, country, latitude, true, new Features(centre(height), List.of(road(0, -200, 0, 300, kind, false, true, country))));
        return base(paving(town.cell(-1, 26)));
    }

    @Test void surfaceFollowsTheCountryAndTheTown() {
        assertEquals(COBBLESTONE, street("Germany", 49.4, "minor", 9));
        assertEquals(BRICKS, street("Germany", 53.5, "minor", 9));
        assertEquals(BRICKS, street("Netherlands", 52.5, "minor", 9));
        assertEquals(GRAY_CONCRETE, street("Netherlands", 52.5, "primary", 9));
        assertEquals(GRAY_CONCRETE, street("Italy", 45, "minor", 40), "a new centre of tall buildings");
        assertEquals(GRAY_CONCRETE, street("Australia", -33.9, "minor", 9));
        assertEquals(GRAY_CONCRETE, street("Italy", 45, "primary", 9));
    }

    @Test void carriagewayIsAsWideAsItsClassAndTheHousesAllow() {
        // Nothing beside it, then houses 12 apart: room for the carriageway and a pavement on each side.
        var open = new Town(FLAT, "Australia", new Features(List.of(), List.of(road(0, -200, 0, 300, "primary", false, true, "Australia"))));
        var tight = new Town(FLAT, "Australia", new Features(centre(40), List.of(road(0, -200, 0, 300, "primary", false, true, "Australia"))));
        assertEquals(13, carriageway(open), 1);
        assertEquals(8, carriageway(tight), 1);
        assertNotNull(paving(tight.cell(-6, 26)));
        assertNotNull(paving(tight.cell(5, 26)));
        assertNotEquals(GRAY_CONCRETE, base(paving(tight.cell(-6, 26))));
        assertNotEquals(GRAY_CONCRETE, base(paving(tight.cell(5, 26))));
    }

    private static long carriageway(Town town) {
        return IntStream.range(-16, 16).mapToObj(x -> town.cell(x, 26)).filter(c -> c != null)
                .map(c -> paving(c)).filter(b -> b != null && !Set.of(SMOOTH_STONE, SMOOTH_STONE_SLAB, POLISHED_ANDESITE, POLISHED_ANDESITE_SLAB).contains(b)).count();
    }

    @Test void placeIsTheSameInEveryOrderThreadAndTreeLookup() {
        List<Road> roads = new ArrayList<>();
        for (int i = -2; i < 4; i++) {
            roads.add(road(i * 52, -200, i * 52 + 9, 300, i == 1 ? "primary" : "minor", false, true, "Netherlands"));
            roads.add(road(-200, i * 52 + 3, 300, i * 52, "tertiary", false, true, "Netherlands"));
        }
        var houses = centre(9);
        var first = new Town(BUMPY, "Netherlands", new Features(houses, roads));
        var shuffledHouses = new ArrayList<>(houses);
        var shuffledRoads = new ArrayList<>(roads);
        Collections.shuffle(shuffledHouses, new Random(5));
        Collections.shuffle(shuffledRoads, new Random(6));
        var second = new Town(BUMPY, "Netherlands", new Features(shuffledHouses, shuffledRoads));
        var backwards = IntStream.range(0, 49).parallel().mapToObj(i -> second.plan((48 - i) % 7 - 2, (48 - i) / 7 - 2, 0)).toList();
        for (int i = 0; i < 49; i++) {
            int cx = i % 7 - 2, cz = i / 7 - 2;
            CityPlan a = first.plan(cx, cz, 0), b = backwards.get(48 - i);
            for (int k = 0; k < 256; k++) same(a.cells[k], b.cells[k], cx + "/" + cz + "/" + k);
            for (int k = i % 5; k < 256; k += 5) {
                int x = cx * 16 + (k & 15), z = cz * 16 + (k >> 4);
                same(a.cells[k], CityPlan.placementCell(x, z, first, new CityPlan.PlacementInput(x, z, first.features),
                        f -> new CityBuilding(f, 1234, first)), "alone " + x + ", " + z);
            }
        }
    }

    private static void same(CityPlan.Cell a, CityPlan.Cell b, String where) {
        assertEquals(a == null, b == null, where);
        if (a == null) return;
        assertEquals(a.top(), b.top(), where);
        for (int y = 50; y < 95; y++) assertEquals(a.state(y, 1, CitySampling.NEAR), b.state(y, 1, CitySampling.NEAR), where + " y " + y);
    }

    @Test void distantStreetsShowTheNearOnes() {
        for (boolean dense : new boolean[]{true, false}) {
            List<Road> roads = new ArrayList<>();
            for (int i = -2; i < 4; i++) roads.add(road(i * 52, -200, i * 52, 300, i == 1 ? "primary" : "minor", false, true, "Germany"));
            roads.add(road(-200, 52, 300, 52, "secondary", false, true, "Germany"));
            var town = new Town(BUMPY, "Germany", new Features(dense ? centre(9) : List.of(), roads));
            for (int level = 1; level <= (dense ? 3 : 1); level++) {
                int step = 1 << level, streets = 0;
                CityPlan far = town.plan(0, 0, level);
                for (int i = 0; i < 256; i++) {
                    int x = (i & 15) * step + step / 2, z = (i >> 4) * step + step / 2;
                    if (x > 100 || z > 100) continue;
                    if (dense && inHouse(x, z)) continue;
                    var near = town.cell(x, z);
                    int halves = halves(near);
                    if (halves == NONE) continue;
                    streets++;
                    var cell = far.cells[i];
                    String where = "level " + level + " at " + x + ", " + z;
                    assertNotNull(cell, where);
                    assertEquals(near.top(), cell.top(), where);
                    BlockState seen = cell.state(halves >> 1, step, CitySampling.FAR);
                    Block shown = base(paving(near));
                    // Paint and kerbstones are narrower than a voxel.
                    if (shown != WHITE_CONCRETE && shown != YELLOW_TERRACOTTA && shown != SMOOTH_QUARTZ_SLAB && shown != BAMBOO_MOSAIC_SLAB
                            && shown != POLISHED_ANDESITE && shown != POLISHED_ANDESITE_SLAB) assertEquals(shown, seen.getBlock(), where);
                    BlockState above = cell.state((halves >> 1) + 1, step, CitySampling.FAR);
                    assertTrue(above == null || above.isAir(), "slabs would stand a voxel high: " + where);
                }
                assertTrue(streets >= 20, "streets to compare at level " + level + ": " + streets);
            }
        }
    }

    @Test void houseStandsLevelWithTheStreetButNeverSinksIntoAHill() {
        var house = house(1, 20, 20, 30, 12, 9);
        var flat = new Town(BUMPY, "Italy", new Features(List.of(house), List.of()));
        var built = new CityBuilding(house, 1234, flat);
        assertTrue(Math.abs(built.ground - 67) <= 2, "" + built.ground);
        // Twenty blocks down to the front.
        var hill = new Town((x, z) -> 64 + 2 * Math.abs(z - 26), "Italy", new Features(List.of(house), List.of()));
        assertTrue(Math.abs(new CityBuilding(house, 1234, hill).ground - 64) <= 3);
        // The bank beside a street in a cutting is brought to it within a few blocks.
        var cells = new Town((x, z) -> z < 0 ? 64 : 64 + Math.min(8, z / 2), "Italy", new Features(List.of(),
                List.of(road(-100, -6, 200, -6, "minor", false, true, "Italy")))).area(0, -16, 16, 32);
        for (int z = 1; z < 32; z++) {
            int a = cells[8][z - 1] == null ? 64 + Math.clamp((z - 17) / 2, 0, 8) : cells[8][z - 1].top();
            int b = cells[8][z] == null ? 64 + Math.clamp((z - 16) / 2, 0, 8) : cells[8][z].top();
            assertTrue(Math.abs(a - b) <= 1, "step beside the street at " + (z - 16) + ": " + a + " to " + b);
        }
    }
}
