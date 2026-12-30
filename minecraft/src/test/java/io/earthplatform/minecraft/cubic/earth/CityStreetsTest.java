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
            POLISHED_ANDESITE_SLAB, ANDESITE_SLAB, COBBLESTONE_SLAB, BRICK_SLAB, TUFF_BRICKS, TUFF_BRICK_SLAB, STONE_BRICKS, STONE_BRICK_SLAB);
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
        java.util.function.IntFunction<String> border;
        boolean shore;
        int ice = Integer.MAX_VALUE;

        Town(IntBinaryOperator land, String country, double latitude, boolean streets, Features features) {
            this.land = land;
            this.country = country;
            this.latitude = latitude;
            this.features = features;
            this.streets = streets ? new CityStreets(this, this::local, this::local, f -> new CityBuilding(f, 1234, this)) : null;
        }
        Town(IntBinaryOperator land, String country, Features features) { this(land, country, 48, true, features); }

        @Override public int land(int x, int z) { return land.applyAsInt(x, z); }
        @Override public int water(int x, int z) { return water.applyAsInt(x, z); }
        @Override public double latitude(int x, int z) { return latitude; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean horizonCities() { return true; }
        @Override public CityStreets streets() { return streets; }
        @Override public String country(int x, int z) { return border == null ? country : border.apply(x); }
        @Override public boolean detailedCities() { return shore; }
        @Override public boolean pathless(int x, int z, int step) { return x >= ice; }

        /** What the map gives for a square: as in the game, buildings that touch it and roads up to 18 blocks away. */
        Features local(int x0, int z0, int width) {
            return new Features(features.buildings().stream().filter(b -> {
                double[] p = b.rings().getFirst();
                return p[0] <= x0 + width + 1 && p[4] >= x0 - 1 && p[1] <= z0 + width + 1 && p[5] >= z0 - 1;
            }).toList(), features.roads().stream().filter(r -> Math.max(r.x(), r.endX()) >= x0 - 18 && Math.min(r.x(), r.endX()) <= x0 + width + 18
                    && Math.max(r.z(), r.endZ()) >= z0 - 18 && Math.min(r.z(), r.endZ()) <= z0 + width + 18).toList(), features.waterfront());
        }

        CityPlan plan(int cx, int cz, int level) {
            int width = 16 << level;
            return CityPlan.build(cx * width, cz * width, 1 << level, this, local(cx * width, cz * width, width), f -> new CityBuilding(f, 1234, this));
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
        var cells = town.area(0, 0, 104, 104);
        for (int x = 0; x < 104; x++) for (int z = 0; z < 104; z++) {
            if (!inHouse(x, z)) {
                double off = Math.min(Math.min(Math.floorMod(x, 52) + .5, 51.5 - Math.floorMod(x, 52)), Math.min(Math.floorMod(z, 52) + .5, 51.5 - Math.floorMod(z, 52)));
                assertEquals(off <= 3.5 ? TUFF_BRICKS : off <= 4.5 ? COBBLESTONE : SMOOTH_STONE, base(paving(cells[x][z])), "paved at " + x + ", " + z);
                continue;
            }
            int hx = x, hz = z;
            var slice = houses.stream().map(b -> new CityBuilding(b, 1234, town).sample(hx + .5, hz + .5, 1)).filter(b -> b != null).findFirst().orElseThrow();
            for (int y = slice.bottom(); y <= slice.roof(); y++)
                assertEquals(slice.state(y, 1, CitySampling.NEAR), cells[x][z].state(y, 1, CitySampling.NEAR), "house at " + x + ", " + z);
        }
    }

    private static Block base(Block paving) {
        return paving == TUFF_BRICK_SLAB ? TUFF_BRICKS : paving == STONE_BRICK_SLAB ? STONE_BRICKS : paving == POLISHED_ANDESITE_SLAB ? POLISHED_ANDESITE : paving == COBBLESTONE_SLAB ? COBBLESTONE : paving == BRICK_SLAB ? BRICKS : paving == DEEPSLATE_TILE_SLAB ? GRAY_CONCRETE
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
        assertEquals(TUFF_BRICKS, street("Germany", 49.4, "minor", 9));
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
        return IntStream.range(-16, 16).mapToObj(x -> town.cell(x, 26)).filter(c -> carriage(c)).count();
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
                same(a.cells[k], CityPlan.placementCell(x, z, first, new CityPlan.PlacementInput(x, z, first.local(x & ~15, z & ~15, 16)),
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
                    // The paving gives way to a doorstep only near by: half a block for each column to the door.
                    int[][] doors = town.streets.entrances(x & ~15, z & ~15, (z & 15) * 16 + (x & 15));
                    if (doors == null) assertEquals(near.top(), cell.top(), where);
                    else assertTrue(Math.abs(near.top() - cell.top()) <= 1, where);
                    BlockState seen = cell.state(cell.top(), step, CitySampling.FAR);
                    Block shown = base(paving(near));
                    // Paint and kerbstones are narrower than a voxel.
                    if (shown != WHITE_CONCRETE && shown != YELLOW_TERRACOTTA && shown != SMOOTH_QUARTZ_SLAB && shown != BAMBOO_MOSAIC_SLAB
                            && shown != POLISHED_ANDESITE && shown != COBBLESTONE) assertEquals(shown, seen.getBlock(), where);
                    BlockState above = cell.state(Math.max(halves >> 1, cell.top()) + 1, step, CitySampling.FAR);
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

    /** The columns right outside a building's doorway. */
    private static List<int[]> doorsteps(Building house) {
        double[] p = house.rings().getFirst();
        // The first of the longest walls has the door.
        int to = 0;
        double longest = -1;
        for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
            double length = Math.hypot(p[i] - p[j], p[i + 1] - p[j + 1]);
            if (length > longest) { longest = length; to = i; }
        }
        int from = to == 0 ? p.length - 2 : to - 2;
        double ax = (p[to] - p[from]) / longest, az = (p[to + 1] - p[from + 1]) / longest;
        double mx = (p[to] + p[from]) / 2, mz = (p[to + 1] + p[from + 1]) / 2, cx = (p[0] + p[4]) / 2, cz = (p[1] + p[5]) / 2;
        int sign = az * (cx - mx) - ax * (cz - mz) > 0 ? -1 : 1;
        List<int[]> out = new ArrayList<>();
        for (int d = -1; d <= 0; d++) out.add(new int[] {(int) Math.floor(mx + (d + .5) * ax + sign * .5 * az), (int) Math.floor(mz + (d + .5) * az - sign * .5 * ax)});
        return out;
    }

    @Test void everyDoorIsReachedWithoutAStepDownOrALowLintel() {
        List<Road> roads = new ArrayList<>();
        for (int i = -3; i < 6; i++) {
            roads.add(road(i * 52, -200, i * 52, 300, "minor", false, true, "Australia"));
            roads.add(road(-200, i * 52, 300, i * 52, "minor", false, true, "Australia"));
        }
        IntBinaryOperator[] lands = {FLAT, BUMPY, (x, z) -> 100 + Math.floorDiv(x, 4), (x, z) -> 100 - Math.floorDiv(x, 4), (x, z) -> 100 + Math.floorDiv(z, 4)};
        for (int land = 0; land < lands.length; land++) for (boolean streets : new boolean[] {true, false}) {
            var town = new Town(lands[land], "Australia", new Features(centre(20), streets ? roads : List.of()));
            for (Building house : town.features.buildings()) {
                double[] p = house.rings().getFirst();
                if (p[0] < 0 || p[1] < 0 || p[0] > 110 || p[1] > 110) continue;
                int ground = new CityBuilding(house, 1234, town).ground;
                for (int[] at : doorsteps(house)) {
                    int halves = halves(town.cell(at[0], at[1])) , floor = 2 * ground;
                    assertTrue(halves == floor || halves == floor - 1, "land " + land + " at " + at[0] + ", " + at[1] + ": " + halves + " outside, " + floor + " inside");
                }
            }
        }
    }

    /** Blocks of air between a street and a deck over it, or 99 where nothing is above. */
    private static int air(CityPlan.Cell cell) {
        if (cell == null) return 99;
        int walk = -1, air = 0;
        for (int y = 40; y < 120; y++) {
            BlockState state = cell.state(y, 1, CitySampling.NEAR);
            boolean solid = state != null && !state.isAir();
            if (solid && walk < 0) walk = y;
            else if (solid && air > 0) return air;
            else if (walk >= 0 && !solid) air++;
        }
        return 99;
    }

    @Test void bridgesLeaveThreeBlocksOverTheStreetsBelow() {
        for (String kind : new String[] {"minor", "secondary", "primary"}) for (int length = 16; length <= 90; length += length < 48 ? 4 : 14)
            for (int slant : new int[] {0, 30}) for (boolean bent : new boolean[] {false, true}) {
                double from = 48 - length / 2.0, to = 48 + length / 2.0;
                List<Road> roads = new ArrayList<>(List.of(road(48 - slant, -60, 48 + slant, 124, kind, false, true, "Italy"),
                        road(-60, 32, from, 32, "minor", false, true, "Italy"), road(to, 32, 160, 32, "minor", false, true, "Italy")));
                if (bent) {
                    double first = length / 2.0, second = Math.hypot(length / 2.0, 4);
                    roads.add(new Road(from, 32, 48, 32, "minor", false, true, false, 1, 0, second, info("Italy", true)));
                    roads.add(new Road(48, 32, to, 36, "minor", false, true, false, 1, first, 0, info("Italy", true)));
                } else roads.add(road(from, 32, to, 32, "minor", true, true, "Italy"));
                var cells = new Town(FLAT, "Italy", new Features(List.of(), roads)).area(0, 0, 96, 64);
                String where = kind + ", " + length + " long, slant " + slant + (bent ? ", bent" : "");
                int under = 0;
                for (int z = 16; z < 48; z++) for (int x = 0; x < 96; x++) {
                    double sin = 184 / Math.hypot(184, 2 * slant), off = Math.abs((x + .5 - 48) - (z + .5 - 32) * slant / 92.0) * sin;
                    if (off > (kind.equals("minor") ? 3.5 : 6.5)) continue;
                    int air = air(cells[x][z]);
                    if (air == 99) continue;
                    under++;
                    assertTrue(air >= 3, where + ": " + air + " at " + x + ", " + z);
                }
                assertTrue(under > 20, where);
                // The deck starts at the street and needs no more than one block at a time where there is room for it.
                if (length < 40 || slant > 0) continue;
                for (int x = 48 - length / 2; x < 48; x++) assertTrue(Math.abs(cells[x][31].top() - cells[x - 1][31].top()) <= 1, where + " ramp at " + x);
            }
    }

    /** A bridge along these points, in pieces like the map's; {@code tile} is a tile border as x, or NaN. */
    private static List<Road> pieces(double[][] at, int[] layers, double tile) {
        double[] from = new double[at.length];
        for (int i = 1; i < at.length; i++) from[i] = from[i - 1] + Math.hypot(at[i][0] - at[i - 1][0], at[i][1] - at[i - 1][1]);
        List<Road> out = new ArrayList<>();
        double length = from[at.length - 1];
        for (int i = 1; i < at.length; i++) {
            double[] a = at[i - 1], b = at[i];
            int layer = layers[(i - 1) % layers.length];
            if (!(a[0] < tile + 38 && b[0] > tile - 38)) {
                out.add(new Road(a[0], a[1], b[0], b[1], "minor", false, true, false, layer, Math.min(100, from[i - 1]), Math.min(100, length - from[i]), info("Italy", true)));
                continue;
            }
            // Each tile has the line up to 38 blocks past its border, and its end there is rounded.
            double west = Math.max(a[0], tile - 38), east = Math.min(b[0], tile + 38), rise = (b[1] - a[1]) / (b[0] - a[0]);
            out.add(new Road(a[0], a[1], east, a[1] + (east - a[0]) * rise + (east < b[0] ? .3 : 0), "minor", false, true, false, layer,
                    Math.min(100, from[i - 1]), 100, info("Italy", true)));
            out.add(new Road(west, a[1] + (west - a[0]) * rise - (west > a[0] ? .3 : 0), b[0], b[1], "minor", false, true, false, layer,
                    100, Math.min(100, length - from[i]), info("Italy", true)));
        }
        return out;
    }

    /** A river ten or twenty blocks below its banks, with a bridge of this length from x = 0 and streets that lead to it. */
    private static Town river(int length, double turn, double bend, int[] layers, double tile, int depth, int every, List<Road> below) {
        int n = Math.max(1, (length + every - 1) / every);
        double[][] at = new double[n + 1][];
        for (int i = 0; i <= n; i++) {
            double t = Math.min(length, i * every), side = bend * Math.sin(Math.PI * t / length);
            at[i] = new double[] {t * Math.cos(turn) - side * Math.sin(turn), 32 + t * Math.sin(turn) + side * Math.cos(turn)};
        }
        List<Road> roads = new ArrayList<>(pieces(at, layers, tile));
        roads.addAll(below);
        roads.add(road(-80 * Math.cos(turn), 32 - 80 * Math.sin(turn), 0, 32, "minor", false, true, "Italy"));
        roads.add(road(at[n][0], at[n][1], at[n][0] + 80 * Math.cos(turn), at[n][1] + 80 * Math.sin(turn), "minor", false, true, "Italy"));
        IntBinaryOperator along = (x, z) -> (int) Math.round(x * Math.cos(turn) + (z - 32) * Math.sin(turn));
        var town = new Town((x, z) -> along.applyAsInt(x, z) < 12 || along.applyAsInt(x, z) > length - 12 ? 88 : 88 - depth - 6, "Italy", new Features(List.of(), roads));
        town.water = (x, z) -> along.applyAsInt(x, z) < 12 || along.applyAsInt(x, z) > length - 12 ? -100 : 88 - depth;
        return town;
    }

    @Test void bridgeIsOneFromBankToBank() {
        for (int length : new int[] {120, 250, 400, 1200}) for (int kind = 0; kind < 6; kind++) for (int depth : new int[] {8, 20}) {
            double turn = kind == 1 ? .5 : 0, bend = kind == 2 ? length / 8.0 : 0;
            int[] layers = kind == 3 ? new int[] {1, 2, 1, 1, 3} : new int[] {1};
            double tile = kind == 4 ? length * .4 : kind == 5 ? length * .5 : Double.NaN;
            int every = kind == 5 ? length : 50;
            List<Road> below = new ArrayList<>();
            for (int x = 60; x < length - 50; x += 90) below.add(road(x * Math.cos(turn) + 100 * Math.sin(turn), 32 + x * Math.sin(turn) - 100 * Math.cos(turn),
                    x * Math.cos(turn) - 100 * Math.sin(turn), 32 + x * Math.sin(turn) + 100 * Math.cos(turn), "minor", false, true, "Italy"));
            String where = length + " long, kind " + kind + ", " + depth + " deep";
            Town first = river(length, turn, bend, layers, tile, depth, every, below), second = river(length, turn, bend, layers, tile, depth, every, below);
            double[] line = new double[length + 1];
            var decks = new java.util.IdentityHashMap<CityDecks.Bridge, Boolean>();
            List<Road> bridge = first.features.roads().stream().filter(Road::bridge).toList();
            for (Road r : bridge) decks.put(first.streets.bridge(r), true);
            assertEquals(1, decks.size(), where + ": one bridge");
            for (int i = bridge.size() - 1; i >= 0; i--) {
                Road r = bridge.get(i);
                for (double t = 0; t <= 1; t += .125) for (double off = -3; off <= 3; off += 1.5) {
                    double span = Math.hypot(r.endX() - r.x(), r.endZ() - r.z()), dx = (r.endX() - r.x()) / span, dz = (r.endZ() - r.z()) / span;
                    double x = r.x() + t * span * dx - off * dz, z = r.z() + t * span * dz + off * dx;
                    assertEquals(first.streets.bridge(r).at(r, x, z), second.streets.bridge(r).at(r, x, z), 1e-9, where + ": from both ends");
                }
            }
            for (int i = 0; i <= length; i++) {
                double side = bend * Math.sin(Math.PI * i / length), x = i * Math.cos(turn) - side * Math.sin(turn), z = 32 + i * Math.sin(turn) + side * Math.cos(turn);
                Road r = bridge.stream().min(java.util.Comparator.comparingDouble(b -> java.awt.geom.Line2D.ptSegDist(b.x(), b.z(), b.endX(), b.endZ(), x, z))).orElseThrow();
                line[i] = first.streets.bridge(r).at(r, x, z);
                assertTrue(line[i] >= 87.5, where + ": as high as its banks at " + i + ": " + line[i]);
                if (i > 0) assertTrue(Math.abs(line[i] - line[i - 1]) <= .55, where + ": step at " + i + ": " + line[i - 1] + " to " + line[i]);
            }
            assertEquals(88, line[0], .6, where);
            assertEquals(88, line[length], .6, where);
            if (length > 400) continue;
            // Every column of the deck, near and far.
            int depthOf = (int) Math.ceil(length * Math.sin(turn) + bend) + 32;
            var cells = first.area(0, 16, (int) (length * Math.cos(turn)) - 1, depthOf);
            int seen = 0;
            for (int x = 1; x < cells.length; x++) for (int z = 1; z < depthOf; z++) {
                int here = deck(cells[x][z]);
                if (here == NONE) continue;
                seen++;
                for (int other : new int[] {deck(cells[x - 1][z]), deck(cells[x][z - 1])})
                    if (other != NONE) assertTrue(Math.abs(here - other) <= 1, where + ": step at " + x + ", " + (z + 16) + ": " + other + " to " + here);
                int air = air(cells[x][z]);
                assertTrue(air >= 3, where + ": " + air + " clear at " + x + ", " + (z + 16));
            }
            assertTrue(seen > length * 5, where + ": " + seen);
            for (int level = 1; level <= 3; level++) {
                int step = 1 << level;
                for (int cx = 0; cx * 16 * step < cells.length; cx++) for (int cz = 0; cz * 16 * step < depthOf; cz++) {
                    var plan = first.plan(cx, cz, level);
                    for (int i = 0; i < 256; i++) {
                        int x = (cx * 16 + (i & 15)) * step + step / 2, z = (cz * 16 + (i >> 4)) * step + step / 2 - 16;
                        if (x >= cells.length || z < 0 || z >= depthOf || plan.cells[i] == null || deck(cells[x][z]) == NONE) continue;
                        assertEquals(deck(cells[x][z]) >> 1, plan.cells[i].top(), 1, where + ": level " + level + " at " + x + ", " + z);
                    }
                }
            }
        }
    }

    /** Height of a bridge's paving in half blocks, or {@link #NONE} for a column without one or with a railing. */
    private static int deck(CityPlan.Cell cell) {
        if (cell == null || halves(cell) == NONE) return NONE;
        int y = halves(cell) + 1 >> 1;
        BlockState rail = cell.state(y + 1, 1, CitySampling.NEAR), below = cell.state(cell.top() - 1, 1, CitySampling.NEAR);
        return rail != null && !rail.isAir() || below == null || !below.is(STONE_BRICKS) ? NONE : halves(cell);
    }

    @Test void bridgeHasNoGapWhereTwoPiecesMeet() {
        var town = new Town((x, z) -> x > 10 && x < 90 ? 50 : 64, "Italy", new Features(List.of(), List.of(road(-60, 32, 0, 32, "minor", false, true, "Italy"),
                road(0, 32, 48.5, 32, "minor", true, true, "Italy"), road(48.5, 32, 100, 32, "minor", true, true, "Italy"), road(100, 32, 160, 32, "minor", false, true, "Italy"))));
        var cells = town.area(0, 24, 100, 16);
        for (int x = 0; x < 100; x++) for (int z = 5; z < 11; z++) assertNotEquals(NONE, halves(cells[x][z]), "gap at " + x + ", " + (z + 24));
    }

    @Test void bridgeClearsAStreetAtAnyAngle() {
        for (double slope : new double[] {1 / 3.0, 1 / 6.0, 1 / 12.0}) {
            var town = new Town(FLAT, "Italy", new Features(List.of(), List.of(road(-100, 32, 0, 32, "minor", false, true, "Italy"),
                    road(0, 32, 96, 32, "minor", true, true, "Italy"), road(96, 32, 200, 32, "minor", false, true, "Italy"),
                    road(48 - 150, 32 - 150 * slope, 48 + 150, 32 + 150 * slope, "minor", false, true, "Italy"))));
            var cells = town.area(0, 16, 96, 32);
            int under = 0;
            for (int x = 16; x < 80; x++) for (int z = 0; z < 32; z++) {
                double off = Math.abs((x + .5 - 48) * slope - (z + 16.5 - 32)) / Math.hypot(1, slope);
                if (off > 3.5 || Math.abs(z + 16.5 - 32) > 4) continue;
                under++;
                assertTrue(air(cells[x][z]) >= 3, slope + ": " + air(cells[x][z]) + " at " + x + ", " + (z + 16));
            }
            assertTrue(under > 60, "" + under);
        }
    }

    @Test void widthOfTheApproachesGoesOverTheBridge() {
        List<Road> roads = new ArrayList<>();
        for (double[] part : new double[][] {{-80, 20, 0}, {20, 60, 1}, {60, 100, 1}, {100, 200, 0}})
            roads.add(new Road(part[0], 32, part[1], 32, "primary", false, part[2] > 0, false, (int) part[2], 0, 0,
                    new RoadInfo(0, false, false, 0, part[2] > 0 ? 0 : 14, 0, "", "", "Italy", false)));
        var town = new Town(FLAT, "Italy", new Features(List.of(), roads));
        for (int x : new int[] {10, 40, 80}) assertEquals(14, IntStream.range(0, 64).filter(z -> carriage(town.cell(x, z))).count(), 1, "at " + x);
    }

    @Test void longerThanTheLimitEveryPieceFallsBackTheSameWay() {
        Town town = river(CityDecks.LONGEST + 800, 0, 0, new int[] {1}, Double.NaN, 8, 50, List.of());
        double last = Double.NaN;
        for (Road r : town.features.roads()) if (r.bridge()) {
            var deck = town.streets.bridge(r);
            assertEquals(0, deck.width);
            for (double x = r.x(); x < r.endX(); x++) {
                double here = deck.at(r, x, 32);
                assertTrue(here > 80, "over the water at " + x);
                if (!Double.isNaN(last)) assertEquals(last, here, .5, "step at " + x);
                last = here;
            }
        }
        assertEquals(88, last, .6);
    }

    @Test void rampEndsOnTheDeckItJoins() {
        List<Road> roads = new ArrayList<>(List.of(road(-60, 32, 0, 32, "primary", false, true, "Italy"), road(0, 32, 80, 32, "primary", true, true, "Italy"),
                road(80, 32, 160, 32, "primary", true, true, "Italy"), road(160, 32, 220, 32, "primary", false, true, "Italy"),
                road(80, 32, 130, 90, "primary", true, true, "Italy"), road(130, 90, 170, 136, "primary", false, true, "Italy")));
        var town = new Town(FLAT, "Italy", new Features(List.of(), roads));
        Road main = roads.get(2), ramp = roads.get(4);
        assertEquals(town.streets.bridge(roads.get(1)), town.streets.bridge(main));
        assertNotEquals(town.streets.bridge(main), town.streets.bridge(ramp));
        assertEquals(town.streets.bridge(main).at(main, 80, 32), town.streets.bridge(ramp).at(ramp, 80, 32), .01);
        assertEquals(69, town.streets.bridge(main).at(main, 80, 32), .01);
        assertEquals(64, town.streets.bridge(ramp).at(ramp, 130, 90), .01);
    }

    @Test void decksAboveEachOtherLeaveRoomAndMissingTilesAreNotGuessed() {
        List<Road> roads = new ArrayList<>(List.of(road(-100, 32, 0, 32, "minor", false, true, "Italy"), road(200, 32, 300, 32, "minor", false, true, "Italy"),
                road(100, -200, 100, -70, "minor", false, true, "Italy"), road(100, 130, 100, 300, "minor", false, true, "Italy"), road(-100, -68, 300, 132, "minor", false, true, "Italy")));
        for (int i = 0; i < 4; i++) roads.add(new Road(i * 50, 32, i * 50 + 50, 32, "minor", false, true, false, 1, 0, 0, info("Italy", true)));
        for (int i = 0; i < 4; i++) roads.add(new Road(100, -70 + i * 50, 100, -20 + i * 50, "minor", false, true, false, 2, 0, 0, info("Italy", true)));
        var town = new Town((x, z) -> x < 10 || x > 190 ? 72 : 64, "Italy", new Features(List.of(), roads));
        double low = town.streets.bridge(roads.get(6)).at(roads.get(6), 100, 32), high = town.streets.bridge(roads.get(11)).at(roads.get(11), 100, 32);
        assertTrue(low >= 76, "over the street: " + low);
        assertTrue(high >= low + 4.5, low + " below " + high);
        boolean[] missing = {true};
        var streets = new CityStreets(town, (x, z, width) -> {
            if (missing[0] && x + width > 170) throw new IllegalStateException("tile");
            return town.local(x, z, width);
        }, town::local, f -> new CityBuilding(f, 1234, town));
        for (int i = 5; i < 9; i++) {
            Road r = roads.get(i);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> streets.bridge(r).at(r, r.x() + 25, 32));
        }
        missing[0] = false;
        for (int i = 5; i < 9; i++) assertEquals(town.streets.bridge(roads.get(i)).at(roads.get(i), i * 50 - 225, 32), streets.bridge(roads.get(i)).at(roads.get(i), i * 50 - 225, 32));
    }

    @Test void deckHasNoStepInsideASharpBend() {
        for (int joint : new int[] {8, 12, 16, 20}) {
            var town = new Town(FLAT, "Italy", new Features(List.of(), List.of(road(-60, 32, 0, 32, "primary", false, true, "Italy"),
                    road(0, 32, joint, 32, "primary", true, true, "Italy"), road(joint, 32, joint + 30, 92, "primary", true, true, "Italy"),
                    road(joint + 30, 92, joint + 60, 152, "primary", false, true, "Italy"))));
            var cells = town.area(0, 16, 64, 64);
            for (int x = 1; x < 64; x++) for (int z = 1; z < 64; z++) for (int other : new int[] {deck(cells[x - 1][z]), deck(cells[x][z - 1])})
                if (other != NONE && deck(cells[x][z]) != NONE) assertTrue(Math.abs(deck(cells[x][z]) - other) <= 1, joint + ": step at " + x + ", " + (z + 16));
        }
    }

    @Test void bridgesThatCrossEachOtherBothWaysHaveOneHeight() {
        List<Road> roads = new ArrayList<>();
        for (int[] part : new int[][] {{0, 32, 100, 32, 2}, {100, 32, 200, 32, 1}, {50, -60, 50, 100, 1}, {50, 100, 150, 100, 1}, {150, 100, 150, -60, 2}})
            roads.add(new Road(part[0], part[1], part[2], part[3], "minor", false, true, false, part[4], 0, 0, info("Italy", true)));
        var town = new Town(FLAT, "Italy", new Features(List.of(), roads));
        var other = new Town(FLAT, "Italy", new Features(List.of(), roads));
        double[] heights = new double[5];
        for (int i = 0; i < 5; i++) heights[i] = town.streets.bridge(roads.get(i)).at(roads.get(i), i < 2 ? 50 + i * 100 : i == 2 ? 50 : 150, 32);
        for (int i = 4; i >= 0; i--) assertEquals(heights[i], other.streets.bridge(roads.get(i)).at(roads.get(i), i < 2 ? 50 + i * 100 : i == 2 ? 50 : 150, 32));
        assertTrue(heights[0] >= heights[2] + 4.5);
        assertTrue(heights[4] >= heights[1] + 4.5);
    }

    @Test void footbridgeThatStartsOnAStreetIsLevelWithIt() {
        var roads = List.of(road(17, 8, 100, 8, "minor", false, true, "Netherlands"), road(4, -60, 17, 8, "minor", false, true, "Netherlands"), road(20, 8.6, 20, 30, "path", true, true, "Netherlands"));
        var town = new Town(FLAT, "Netherlands", new Features(List.of(), roads));
        assertEquals(64, town.streets.bridge(roads.get(2)).at(roads.get(2), 20, 9), .5);
        for (int x = 18; x < 30; x++) assertTrue(town.cell(x, 8).top() <= 65, "nothing in the way at " + x);
    }

    @Test void pierNeverStandsAboveItsDeck() {
        var town = new Town((x, z) -> x > 16 && x < 34 ? 90 : 64, "Italy", new Features(List.of(), List.of(road(0, 8.5, 60, 8.5, "minor", true, true, "Italy"))));
        for (int x = 18; x < 32; x++) for (int z = 6; z < 11; z++) {
            var cell = town.cell(x, z);
            for (int y = cell.top() + 1; y <= 92; y++) {
                BlockState above = cell.state(y, 1, CitySampling.NEAR);
                assertTrue(above != null && (above.isAir() || above.getBlock() instanceof SlabBlock), "earth on the deck at " + x + ", " + y + ", " + z);
            }
        }
    }

    @Test void wideStreetsBendOthersTheSameFromEveryChunkAndLevel() {
        IntBinaryOperator land = (x, z) -> 64 + Math.floorDiv(x + 2 * z, 12);
        for (double width : new double[] {16, 24, 34}) {
            var wide = new RoadInfo(0, false, false, 0, width, 0, "", "", "Italy", true);
            var town = new Town(land, "Italy", new Features(List.of(), List.of(new Road(19, -1, 100, 5, "primary", false, false, false, 0, 0, 0, wide),
                    new Road(-80, 33, 100, 35, "primary", false, false, false, 0, 0, 0, wide), road(-3, -80, 1, 120, "minor", false, true, "Italy"),
                    road(14, -80, 17, 120, "minor", false, true, "Italy"))));
            for (int z = -8; z < 40; z++) for (int x = -8; x < 40; x++) town.streets.doorstep(x, z);
            // The widest two lie edge to edge, with their middles almost six blocks apart in height.
            var cells = town.area(0, 0, 32, 48);
            for (int x = 0; x < 32; x++) for (int z = 0; z < 48; z++) {
                int here = halves(cells[x][z]);
                if (here == NONE) continue;
                if (x > 0 && halves(cells[x - 1][z]) != NONE) assertTrue(Math.abs(here - halves(cells[x - 1][z])) <= 2, width + ": step at " + x + ", " + z);
                if (z > 0 && halves(cells[x][z - 1]) != NONE) assertTrue(Math.abs(here - halves(cells[x][z - 1])) <= 2, width + ": step at " + x + ", " + z + ": " + halves(cells[x][z - 1]) + " to " + here);
            }
            for (int level = 1; level < 3; level++) {
                int step = 1 << level;
                var far = town.plan(0, 0, level);
                for (int i = 0; i < 256; i++) {
                    int x = (i & 15) * step + step / 2, z = (i >> 4) * step + step / 2;
                    if (x >= 32 || z >= 48 || halves(cells[x][z]) == NONE || far.cells[i] == null || cells[x][z].top() != halves(cells[x][z]) >> 1) continue;
                    assertEquals(cells[x][z].top(), far.cells[i].top(), width + ": level " + level + " at " + x + ", " + z);
                }
            }
        }
    }

    @Test void courtsEndWithoutAStraightLine() {
        // Closely built all over, with tall houses only west of x = 0. The built share is between the two limits.
        List<Building> houses = new ArrayList<>();
        for (int i = -16; i < 16; i++) for (int j = -8; j < 16; j++) houses.add(house(houses.size() + 1, i * 32 + 5, j * 32 + 5, 21, 21, i < 0 ? 24 : 12));
        var town = new Town(FLAT, "Australia", new Features(houses, List.of()));
        for (int z = 0; z < 128; z++) {
            if (Math.floorMod(z, 32) >= 4 && Math.floorMod(z, 32) < 27) continue;
            var cells = town.area(-64, z, 128, 1);
            for (int x = -64; x < 64; x++) if (x < -12 || x > -4) assertEquals(x < -8, paving(cells[x + 64][0]) != null, "at " + x + ", " + z);
        }
    }

    @Test void smallStreetsAreLeftOutFarAwayUnlessPaved() {
        var roads = List.of(road(-60, 8, 200, 8, "service", false, true, "Italy"), road(60, -60, 60, 200, "primary", false, true, "Italy"));
        var open = new Town(FLAT, "Italy", new Features(List.of(), roads));
        assertFalse(open.streets.pavable(roads.getFirst(), 2));
        var far = open.plan(0, 0, 2);
        for (int i = 0; i < 256; i++) if (Math.abs((i & 15) * 4 + 2 - 60) > 12) assertNull(far.cells[i]);
        var town = new Town(FLAT, "Italy", new Features(centre(9), List.of(road(-60, 0, 200, 0, "service", false, true, "Italy"))));
        assertTrue(town.streets.pavable(town.features.roads().getFirst(), 2));
        assertNotNull(town.plan(0, 0, 2).cells[5]);
    }

    @Test void dirtHasNoHalfBlocks() {
        var info = info("Italy", false);
        var town = new Town((x, z) -> 64 + Math.floorDiv(x, 8), "Italy", new Features(List.of(), List.of(
                new Road(-60, 8, 200, 8, "track", true, false, false, 0, 0, 0, info), new Road(-60, 40, 200, 40, "track", true, true, false, 1, 0, 0, info))));
        var cells = town.area(0, 0, 64, 48);
        int seen = 0;
        for (int x = 0; x < 64; x++) for (int z = 0; z < 48; z++) if (cells[x][z] != null) {
            seen++;
            assertEquals(highest(cells[x][z], town.land(x, z)), cells[x][z].sky(), "at " + x + ", " + z);
        }
        assertTrue(seen > 300, "" + seen);
    }

    private static RoadInfo info(String country, boolean urban) { return new RoadInfo(0, false, false, 0, 0, 0, "", "", country, urban); }

    @Test void bridgeIsAsWideAsItsStreet() {
        for (boolean oneWay : new boolean[] {false, true}) {
            List<Road> roads = new ArrayList<>();
            for (double[] part : new double[][] {{-80, 30, 0}, {30, 66, 1}, {66, 180, 0}})
                roads.add(new Road(part[0], 32, part[1], 32, "primary", false, part[2] > 0, oneWay, (int) part[2], 0, 0, info("Italy", part[2] == 0)));
            var town = new Town((x, z) -> x > 34 && x < 62 ? 50 : 64, "Italy", new Features(List.of(), roads));
            town.water = (x, z) -> x > 34 && x < 62 ? 60 : -100;
            long street = IntStream.range(0, 64).filter(z -> carriage(town.cell(10, z))).count(), deck = IntStream.range(0, 64).filter(z -> carriage(town.cell(48, z))).count();
            assertTrue(Math.abs(street - deck) <= 1, "one way " + oneWay + ": " + street + " and " + deck);
            assertTrue(deck >= (oneWay ? 6 : 12), "" + deck);
        }
    }

    private static boolean carriage(CityPlan.Cell cell) {
        Block block = cell == null ? null : paving(cell);
        return block != null && Set.of(GRAY_CONCRETE, WHITE_CONCRETE, DEEPSLATE_TILE_SLAB, SMOOTH_QUARTZ_SLAB, COBBLESTONE, COBBLESTONE_SLAB).contains(block);
    }

    @Test void deckInACutIsTheTopOfItsColumn() {
        // A bank of earth twelve blocks high stands in the way of a bridge that the map draws through it.
        var town = new Town((x, z) -> x > 36 && x < 44 ? 90 : 64, "Italy", new Features(List.of(), List.of(road(0, 8.5, 80, 8.5, "minor", true, true, "Italy"))));
        for (int level = 0; level < 2; level++) {
            int step = 1 << level;
            var cell = town.plan(40 / (16 * step), 0, level).cells[(8 / step) * 16 + 40 / step % 16];
            assertTrue(cell.top() < 88, "" + cell.top());
            BlockState above = cell.state(cell.top() + 3, step, CitySampling.FAR);
            assertTrue(above != null && above.isAir());
            assertFalse(cell.state(cell.top(), step, CitySampling.FAR).isAir());
        }
    }

    /** The highest block that isn't air, looking down from well above. */
    private static int highest(CityPlan.Cell cell, int ground) {
        for (int y = 130; y > 40; y--) {
            BlockState state = cell.state(y, 1, CitySampling.NEAR);
            if (state == null ? y <= ground : !state.isAir()) return y;
        }
        return NONE;
    }

    @Test void topsAreWhereTheBlocksEnd() {
        int[] flags = new int[160 * 160];
        for (int z = 0; z < 160; z++) for (int x = 0; x < 160; x++) flags[z * 160 + x] = z > 40 && z < 90 ? x < 80 ? CityWaterfront.GRASS : CityWaterfront.PITCH : 0;
        var town = new Town((x, z) -> 64 + Math.floorDiv(z, 5) + (x * 7 + z * 3 & 1), "Italy", new Features(List.of(house(1, 20, 100, 20, 12, 9)),
                List.of(road(-60, 36, 220, 36, "secondary", false, true, "Italy"), road(-60, 94, 220, 94, "minor", false, true, "Italy")),
                CityWaterfront.raster(0, 0, 160, flags)));
        town.shore = true;
        var cells = town.area(0, 0, 144, 112);
        int lawns = 0;
        for (int x = 0; x < 144; x++) for (int z = 0; z < 112; z++) {
            var cell = cells[x][z];
            if (cell == null || cell.state(cell.top(), 1, CitySampling.NEAR) == LANTERN.defaultBlockState()) continue;
            assertEquals(highest(cell, town.land(x, z)), cell.sky(), "at " + x + ", " + z);
            if (z > 40 && z < 90 && cell.top() != town.land(x, z) && !cell.keepsVegetation()) lawns++;
        }
        assertTrue(lawns > 20, "graded lawns to compare: " + lawns);
    }

    @Test void slabsCountForTheHighestBlockOfAChunk() {
        var town = new Town(FLAT, "Italy", new Features(List.of(), List.of(road(-60, 8, 220, 8, "minor", false, true, "Italy"))));
        int slabs = 0;
        for (int cx = 0; cx < 8; cx++) {
            var plan = town.plan(cx, 0, 0);
            int most = Integer.MIN_VALUE;
            for (var cell : plan.cells) if (cell != null) most = Math.max(most, highest(cell, 64));
            assertEquals(most, plan.highest, "chunk " + cx);
            if (most == 65) slabs++;
        }
        assertTrue(slabs > 0, "a chunk whose highest block is a kerb");
    }

    @Test void kerbComesDownBeforeTheFronts() {
        List<Building> rows = new ArrayList<>();
        for (int i = -4; i < 6; i++) for (int side = -1; side <= 1; side += 2) for (int back = 0; back < 3; back++)
            rows.add(house(rows.size() + 1, side * (30 + back * 46) - 20, i * 40, 40, 40, 18));
        var cells = new Town(FLAT, "Australia", new Features(rows, List.of(road(0, -200, 0, 300, "minor", false, true, "Australia")))).area(0, 0, 10, 52);
        int kerbs = 0;
        for (int z = 0; z < 52; z++) {
            assertEquals(128, halves(cells[9][z]), "at the front, " + z);
            if (halves(cells[6][z]) == 129) kerbs++;
        }
        assertTrue(kerbs > 20, "kerbs to come down from: " + kerbs);
    }

    @Test void bridgeClimbsBetweenItsLayers() {
        List<Road> roads = new ArrayList<>(List.of(road(-100, 32, 0, 32, "primary", false, true, "Italy"), road(180, 32, 280, 32, "primary", false, true, "Italy")));
        for (double[] part : new double[][] {{0, 60, 1}, {60, 120, 2}, {120, 180, 1}})
            roads.add(new Road(part[0], 32, part[1], 32, "primary", false, true, false, (int) part[2], part[0], 180 - part[1], info("Italy", true)));
        var cells = new Town(FLAT, "Italy", new Features(List.of(), roads)).area(-16, 16, 208, 32);
        int most = 0;
        for (int x = 1; x < 208; x++) {
            int here = halves(cells[x][16]), last = halves(cells[x - 1][16]);
            assertTrue(Math.abs(here - last) <= 2, "step at " + (x - 16) + ": " + last + " to " + here);
            most = Math.max(most, here);
        }
        assertTrue(most >= 2 * 73, "" + most);
    }

    @Test void pathThroughAParkIsOnlyAPath() {
        int[] flags = new int[160 * 160];
        for (int z = 60; z < 97; z++) for (int x = 60; x < 97; x++) flags[z * 160 + x] = CityWaterfront.GRASS;
        var houses = new ArrayList<>(centre(9));
        houses.removeIf(b -> b.rings().getFirst()[0] == 58 && b.rings().getFirst()[1] == 58);
        for (String kind : new String[] {"path", "service"}) {
            var cells = new Town(FLAT, "Italy", new Features(houses, List.of(road(78, 20, 78, 130, kind, false, true, "Italy")),
                    CityWaterfront.raster(0, 0, 160, flags))).area(48, 48, 64, 64);
            for (int z = 62; z < 95; z++) {
                int wide = 0;
                for (int x = 60; x < 97; x++) if (cells[x - 48][z - 48] != null) wide++;
                assertTrue(wide >= 2 && wide <= 4, kind + " is " + wide + " wide at " + z);
            }
        }
    }

    @Test void courtWithoutAStreetOrHouseIsPavedNearAndFar() {
        // Four blocks of houses round a yard 60 wide: whole chunks of it have nothing mapped near them.
        List<Building> houses = new ArrayList<>();
        for (int i = -4; i < 6; i++) for (int j = -4; j < 6; j++) for (int k = 0; k < 4; k++) if (i != 1 || j != 1)
            houses.add(house(houses.size() + 1, i * 40 + k % 2 * 19 + 1, j * 40 + k / 2 * 19 + 1, 18, 18, 9));
        var town = new Town(FLAT, "Germany", new Features(houses, List.of()));
        assertTrue(town.local(48, 48, 16).buildings().isEmpty() && town.local(48, 48, 16).roads().isEmpty());
        for (int z = 48; z < 64; z++) for (int x = 48; x < 64; x++) assertEquals(STONE_BRICKS, base(paving(town.cell(x, z))));
        for (int level = 1; level <= 3; level++) {
            int step = 1 << level, x = 56, z = 56;
            var cell = town.plan(x / (16 * step), z / (16 * step), level).cells[z / step % 16 * 16 + x / step % 16];
            assertNotNull(cell, "level " + level);
            assertEquals(STONE_BRICKS, cell.state(64, step, CitySampling.FAR).getBlock());
        }
        // A square of level 3 that is all court, its corners and middle on the edges of the 64-block lots.
        assertTrue(town.streets.centre(0, 0, 128));
    }

    @Test void junctionOnASteepSlopeHasNoFullStep() {
        for (double[] slope : new double[][] {{.25, 0}, {0, .25}, {.18, .18}, {.2, -.1}}) for (double[] cross : new double[][] {{48, 0, 48, 96}, {20, 0, 76, 96}, {48, 48, 48, 96}}) {
            IntBinaryOperator land = (x, z) -> 100 + (int) Math.round(x * slope[0] + z * slope[1]);
            var cells = new Town(land, "Australia", new Features(List.of(), List.of(road(-60, 48, 160, 48, "primary", false, true, "Australia"),
                    road(cross[0] - 2 * (cross[2] - cross[0]) * (cross[1] == 0 ? 1 : 0), cross[1] == 0 ? -192 : 48, cross[2] + 2 * (cross[2] - cross[0]), 288, "minor", false, true, "Australia")))).area(16, 16, 64, 64);
            String where = "slope " + slope[0] + ", " + slope[1] + " with " + cross[0] + ", " + cross[1] + " at ";
            for (int x = 1; x < 64; x++) for (int z = 1; z < 64; z++) {
                if (!carriage(cells[x][z])) continue;
                int here = halves(cells[x][z]);
                if (carriage(cells[x - 1][z])) assertTrue(Math.abs(here - halves(cells[x - 1][z])) <= 1, where + x + ", " + z);
                if (carriage(cells[x][z - 1])) assertTrue(Math.abs(here - halves(cells[x][z - 1])) <= 1, where + x + ", " + z);
            }
        }
    }

    @Test void terracesKeepTheirGardensAndFarmsTheirYards() {
        // Rows of houses eight deep, 18 between the fronts and 14 of garden behind: more than a quarter is built on.
        for (String country : new String[] {"United Kingdom", "Netherlands", "Germany"}) {
            List<Building> rows = new ArrayList<>();
            List<Road> roads = new ArrayList<>();
            for (int j = -4; j < 8; j++) {
                for (int i = -30; i < 40; i++) for (int side = 0; side < 2; side++)
                    rows.add(house(rows.size() + 1, i * 6, j * 48 + (side == 0 ? -17 : 9), 6, 8, 8));
                roads.add(road(-200, j * 48, 260, j * 48, "minor", false, true, country));
            }
            var town = new Town(FLAT, country, new Features(rows, roads));
            assertTrue(town.streets.coverage(40, 48) > .28, "" + town.streets.coverage(40, 48));
            var cells = town.area(0, 48, 96, 48);
            int garden = 0;
            for (int x = 0; x < 96; x++) {
                assertNull(cells[x][7], country + " front garden at " + x);
                if (cells[x][24] == null) garden++;
            }
            assertTrue(garden > 90, country + " back gardens: " + garden);
        }
        // A farmyard: a few big sheds close together, low, with nothing round them.
        List<Building> sheds = new ArrayList<>();
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) sheds.add(house(1 + i * 3 + j, i * 34, j * 34, 26, 26, 8));
        var farm = new Town(FLAT, "Germany", new Features(sheds, List.of(road(30, -100, 30, 200, "service", false, true, "Germany"),
                road(-100, 30, 200, 30, "minor", false, true, "Germany"))));
        for (int z = 0; z < 100; z++) for (int x = 0; x < 100; x++) {
            Block block = base(paving(farm.cell(x, z)));
            if (x % 34 < 26 && z % 34 < 26 || block == null) continue;
            assertNotEquals(TUFF_BRICKS, block, "at " + x + ", " + z);
            if (x > 62 && z > 62) fail("paved yard at " + x + ", " + z);
        }
    }

    @Test void oldTownHasSettsGuttersPavementsAndYards() {
        var houses = new ArrayList<>(centre(9));
        // The street widens to a yard on one side.
        houses.removeIf(b -> b.rings().getFirst()[0] == 6 && b.rings().getFirst()[1] == 6);
        houses.add(house(500, 24, 6, 22, 40, 9));
        var cells = new Town(FLAT, "Germany", new Features(houses, List.of(road(0, 6, 0, 46, "minor", false, true, "Germany")))).area(-16, 16, 48, 16);
        for (int z = 0; z < 16; z++) {
            assertEquals(TUFF_BRICKS, base(paving(cells[16][z])));
            assertEquals(COBBLESTONE, base(paving(cells[16 - 5][z])));
            assertEquals(SMOOTH_STONE, base(paving(cells[16 - 6][z])));
            assertEquals(STONE_BRICKS, base(paving(cells[16 + 12][z])));
        }
    }

    @Test void onePlaceHasOneCountry() {
        // The border cuts a square of the map: roads and yards of it follow the same side.
        List<Road> roads = new ArrayList<>();
        for (int i = -3; i < 6; i++) roads.add(road(i * 52, -200, i * 52, 300, "minor", false, true, i % 2 == 0 ? "Netherlands" : "Germany"));
        var town = new Town(FLAT, "", new Features(centre(9), roads));
        town.border = x -> x < 90 ? "Netherlands" : "Germany";
        // Both centre lines lie in the square from 0 to 64, whose middle is Dutch.
        for (int x : new int[] {0, 52}) assertEquals(BRICKS, base(paving(town.cell(x, 26))));
        assertEquals(TUFF_BRICKS, base(paving(town.cell(156, 26))));
    }

    @Test void trackOverAGlacierLeavesNoBank() {
        for (String kind : List.of("track", "path", "service")) {
            var town = new Town((x, z) -> 64 + Math.floorMod(z, 7), "Switzerland", new Features(List.of(), List.of(road(-80, 8.5, 80, 8.5, kind, false, false, "Switzerland"))));
            town.ice = 24;
            var cells = town.area(0, 0, 48, 16);
            int before = 0, on = 0;
            for (int x = 0; x < 48; x++) for (var cell : cells[x]) if (cell != null) {
                if (x < 24) before++;
                else on++;
            }
            assertTrue(before > 24, kind + ": " + before);
            assertEquals(kind.equals("service"), on > 0, kind + ": " + on);
        }
    }

    @Test void dykeBesideAStreetIsNotCutBelowTheWater() {
        // Three blocks of dyke between a low street and a canal that stands higher than the street.
        var town = new Town((x, z) -> z < 12 ? 60 : z < 15 ? 66 : 58, "Netherlands", new Features(List.of(), List.of(road(-60, 4.5, 160, 4.5, "minor", false, true, "Netherlands"))));
        town.water = (x, z) -> z >= 15 ? 64 : -100;
        for (int x = 0; x < 32; x++) for (int z = 12; z < 15; z++) {
            var cell = town.cell(x, z);
            assertTrue((cell == null ? 66 : cell.top()) >= 65, "at " + x + ", " + z + ": " + (cell == null ? 66 : cell.top()));
        }
    }
}
