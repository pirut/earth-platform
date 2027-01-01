package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.MercatorGrid;
import java.nio.file.Path;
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
import org.junit.jupiter.api.io.TempDir;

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
    static final IntBinaryOperator FLAT = (x, z) -> 64;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    static final class Town implements CityPlan.Terrain {
        final IntBinaryOperator land;
        final String country;
        final double latitude;
        final Features features;
        final CityStreets streets;
        IntBinaryOperator water = (x, z) -> -100;
        java.util.function.IntFunction<String> border;
        /** With {@code homes} houses have rooms, and so a front door with steps. */
        boolean shore, dry, homes;
        double leafy = .3;
        /** In place of {@link #leafy} and {@link #dry}, by column, where they aren't the same everywhere. */
        java.util.function.IntFunction<Double> leaves;
        java.util.function.IntPredicate arid;
        CityPlots.Wood wood;
        boolean paved;
        /** Railway tracks, on developed ground everywhere. */
        List<double[]> tracks = List.of();
        /** What stands over the town, on ground as high as here. */
        Landmarks marks;
        int ice = Integer.MAX_VALUE;
        CityStreets.Query map;
        /** Squares the map was read for, and squares from which something kept was given: x, z, width. Null where no test asks, as some use threads. */
        List<int[]> read, kept;
        /** Moves when the houses of {@link #map} are laid again. */
        int laid;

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
        @Override public boolean dry(int x, int z) { return arid == null ? dry : arid.test(x); }
        @Override public double leafy(int x, int z) { return leaves == null ? leafy : leaves.apply(x); }
        @Override public CityPlots.Wood wood(int x, int z) { return wood == null ? CityPlan.Terrain.super.wood(x, z) : wood; }
        @Override public boolean streetCities() { return homes; }
        @Override public CityWaterfront mapped(int x0, int z0, int width) { return features.waterfront(); }
        @Override public boolean townPaved(int x, int z, int step) { return paved; }
        @Override public List<double[]> tracks(int x0, int z0, int width) { return tracks; }
        @Override public boolean inBuiltUp(int x, int z, int step) { return true; }
        @Override public Landmarks.Stamp landmarks(int x0, int z0, int step) { return marks == null ? null : marks.stamp(x0, z0, step, (x, z) -> land(x, z)); }
        @Override public boolean detailedCities() { return shore; }
        @Override public boolean pathless(int x, int z, int step) { return x >= ice; }
        @Override public int housesLaid() { return laid; }
        @Override public void housesKept(int laid, int x, int z, int width) { if (kept != null) kept.add(new int[] {x, z, width}); }

        /** What the map gives for a square: as in the game, buildings that touch it and roads up to 18 blocks away. */
        Features local(int x0, int z0, int width) {
            if (read != null) read.add(new int[] {x0, z0, width});
            if (map != null) return map.at(x0, z0, width);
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

    static Road road(double x, double z, double endX, double endZ, String kind, boolean bridge, boolean urban, String country) {
        return new Road(x, z, endX, endZ, kind, false, bridge, false, bridge ? 1 : 0, 0, 0,
                new RoadInfo(0, false, false, 0, 0, 0, "", "", country, urban));
    }

    static Building house(int id, int x, int z, int width, int depth, int height) {
        return new Building(id, List.of(new double[]{x, z, x + width, z, x + width, z + depth, x, z + depth}), height, 0, "");
    }

    /** Blocks of houses of 40 by 40 with streets 12 wide between them; the streets' centre lines are at multiples of 52. */
    static List<Building> centre(int height) {
        List<Building> out = new ArrayList<>();
        for (int i = -4; i < 6; i++) for (int j = -4; j < 6; j++) out.add(house(out.size() + 1, i * 52 + 6, j * 52 + 6, 40, 40, height));
        return out;
    }

    private static boolean inHouse(int x, int z) {
        return Math.floorMod(x, 52) >= 6 && Math.floorMod(x, 52) < 46 && Math.floorMod(z, 52) >= 6 && Math.floorMod(z, 52) < 46;
    }

    /** Height of the paving in half blocks, or {@link #NONE}. */
    static int halves(CityPlan.Cell cell) {
        if (cell == null) return NONE;
        for (int y = cell.top() + 2; y > 40; y--) {
            BlockState state = cell.state(y, 1, CitySampling.NEAR);
            if (state != null && PAVING.contains(state.getBlock())) return 2 * y - (state.getBlock() instanceof SlabBlock ? 1 : 0);
        }
        return NONE;
    }

    static Block paving(CityPlan.Cell cell) {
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

    @Test void streetsMeetWithoutAStepAtCrossingsAndBridges() throws Exception {
        // The bridge runs on from the street over a cut, and a second street crosses at a slant.
        IntBinaryOperator land = (x, z) -> x >= 70 && x < 110 ? 50 : BUMPY.applyAsInt(Math.min(x, 60), z);
        var town = new Town(land, "Italy", new Features(List.of(), List.of(
                road(-80, 24.5, 60, 24.5, "primary", false, true, "Italy"),
                road(60, 24.5, 120, 24.5, "primary", true, true, "Italy"),
                road(-30, -50, 70, 90, "secondary", false, true, "Italy"))));
        var cells = town.area(0, 0, 80, 48);
        for (int x = 0; x < 80; x++) for (int z = 22; z <= 26; z++) {
            int here = height(cells[x][z]), most = BRIDGE.get(cells[x][z]) == null ? 1 : 2;
            // Along its first blocks a deck lies on the ground, however uneven that is.
            if (x > 56) continue;
            assertNotEquals(NONE, here, "no gap at " + x + ", " + z);
            if (x > 0) assertTrue(Math.abs(here - height(cells[x - 1][z])) <= most, "step along at " + x + ", " + z + ": " + height(cells[x - 1][z]) + " " + here);
            if (z > 22) assertTrue(Math.abs(here - height(cells[x][z - 1])) <= most, "step across at " + x + ", " + z + ": " + here + " " + height(cells[x][z - 1]));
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

    static Block base(Block paving) {
        return paving == TUFF_BRICK_SLAB ? TUFF_BRICKS : paving == STONE_BRICK_SLAB ? STONE_BRICKS : paving == POLISHED_ANDESITE_SLAB ? POLISHED_ANDESITE : paving == COBBLESTONE_SLAB ? COBBLESTONE : paving == BRICK_SLAB ? BRICKS : paving == DEEPSLATE_TILE_SLAB ? GRAY_CONCRETE
                : paving == SMOOTH_STONE_SLAB ? SMOOTH_STONE : paving;
    }

    @Test void suburbKeepsItsGardens() {
        List<Building> houses = new ArrayList<>();
        for (int i = -5; i < 12; i++) {
            houses.add(house(houses.size() + 1, i * 24, 22, 10, 10, 7));
            houses.add(house(houses.size() + 1, i * 24, -16, 10, 10, 7));
            houses.add(house(houses.size() + 1, i * 24, 54, 10, 10, 7));
            houses.add(house(houses.size() + 1, i * 24, -48, 10, 10, 7));
        }
        int lawns = 0;
        var cells = new Town(FLAT, "Germany", new Features(houses, List.of(road(-120, 8.5, 260, 8.5, "minor", false, true, "Germany")))).area(0, -4, 96, 30);
        for (int x = 0; x < 96; x++) {
            assertEquals(GRAY_CONCRETE, base(paving(cells[x][12])), "carriageway at " + x);
            assertTrue(paving(cells[x][8]) != null || pit(cells[x][8]), "pavement at " + x);
            assertTrue(paving(cells[x][17]) != null || pit(cells[x][17]), "pavement at " + x);
            // A lawn behind the pavement but for the band round a house, and a drive or a path across it.
            for (int z : new int[]{1, 2, 3, 23, 24}) assertNotNull(cells[x][z], "garden at " + x + ", " + z);
            if (lawn(cells[x][3])) lawns++;
            if (lawn(cells[x][23])) lawns++;
        }
        assertTrue(lawns > 120, "" + lawns);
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
            // But for the band of stone round the house.
            if (x == 67) assertNotNull(paving(garden[x - 48][z]));
            else assertNull(garden[x - 48][z], "garden at " + x + ", " + (z + 62));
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

    @Test void minecraftsBuildingsKeepClearOfStreetsAsWideAsTheyAre() {
        for (String kind : new String[] {"motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "track", "path"})
            for (boolean urban : new boolean[] {false, true}) for (boolean oneWay : new boolean[] {false, true}) for (boolean bridge : new boolean[] {false, true}) {
                Road road = new Road(0, 0, 90, 0, kind, kind.equals("track"), bridge, oneWay, bridge ? 1 : 0, 0, 0, info("Germany", urban));
                var town = new Town(FLAT, "Germany", new Features(List.of(), List.of(road)));
                double drawn = (bridge ? CityRoads.design(road, CityPlan.rank(kind), 1) : town.streets.design(road, CityPlan.rank(kind))).extent;
                double kept = StructureSites.halfWidth(road, 1, true);
                assertEquals(drawn, kept, kind + ", " + urban + ", " + oneWay + ", " + bridge);
            }
        Road main = road(0, 0, 90, 0, "primary", false, true, "Germany");
        assertTrue(StructureSites.halfWidth(main, 1, true) > StructureSites.halfWidth(main, 1) + 1);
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

    static void same(CityPlan.Cell a, CityPlan.Cell b, String where) {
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

    /** Blocks of air between the surface of a street and the bed of a deck over it, which can be none, or 99 without both. */
    static int air(CityPlan.Cell cell) {
        try {
            return cell == null || BRIDGE.get(cell) == null || ROAD.get(cell) == null ? 99 : (int) DECK.get(cell) - 2 - (int) SURFACE.get(cell) - ((boolean) SLAB.get(cell) ? 1 : 0);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static final java.lang.reflect.Field DECK = part("deck"), BRIDGE = part("bridge"), ROAD = part("road"), SURFACE = part("roadY"), SLAB = part("roadSlab");
    private static java.lang.reflect.Field part(String name) {
        try {
            var field = CityPlan.Cell.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) { throw new AssertionError(e); }
    }

    /** Where people walk in half blocks: a deck, or the paving. */
    private static int height(CityPlan.Cell cell) throws ReflectiveOperationException {
        return cell != null && BRIDGE.get(cell) != null ? 2 * (int) DECK.get(cell) : halves(cell);
    }

    @Test void bridgesAreThoseOfHorizonV3NearAndFar() throws Exception {
        List<Road> roads = new ArrayList<>(List.of(road(-90, 40, 0, 40, "primary", false, true, "Italy"), road(200, 60, 300, 70, "primary", false, true, "Italy"),
                road(60, -60, 75, 200, "minor", false, true, "Italy"), road(-60, 100, 260, 20, "secondary", false, true, "Italy")));
        String[] kinds = {"primary", "motorway", "path", "service"};
        for (int i = 0; i < 4; i++) roads.add(new Road(i * 50, 40 + i * 5, i * 50 + 50, 45 + i * 5, kinds[i], false, true, i == 1, 1 + i % 2, i == 2 ? 0 : i * 50, 150 - i * 50, info("Italy", i != 1)));
        var features = new Features(List.of(), roads);
        IntBinaryOperator land = (x, z) -> BUMPY.applyAsInt(x, z) - (x > 80 && x < 150 ? 12 : 0);
        Town now = new Town(land, "Italy", 48, true, features), old = new Town(land, "Italy", 48, false, features);
        now.water = old.water = (x, z) -> x > 100 && x < 130 ? 60 : -100;
        for (int level = 0; level <= 3; level++) {
            int step = 1 << level, seen = 0;
            for (int cx = -1; cx <= 224 / (16 * step); cx++) for (int cz = 0; cz <= 96 / (16 * step); cz++) {
                CityPlan a = now.plan(cx, cz, level), b = old.plan(cx, cz, level);
                for (int i = 0; i < 256; i++) {
                    String where = "level " + level + ", " + cx + "/" + cz + "/" + i;
                    boolean here = a.cells[i] != null && BRIDGE.get(a.cells[i]) != null;
                    assertEquals(b.cells[i] != null && BRIDGE.get(b.cells[i]) != null, here, where);
                    if (!here) continue;
                    seen++;
                    int deck = (int) DECK.get(b.cells[i]);
                    assertEquals(deck, DECK.get(a.cells[i]), where);
                    // An old street could stick out of the deck it ends on.
                    int top = halves(b.cells[i]) > 2 * deck && b.cells[i].top() > deck && !b.cells[i].state(deck + 1, step, CitySampling.FAR).is(STONE_BRICK_WALL) ? deck : deck + 3;
                    for (int y = deck - 1; y <= top; y++) assertEquals(b.cells[i].state(y, step, level == 0 ? CitySampling.NEAR : CitySampling.FAR),
                            a.cells[i].state(y, step, level == 0 ? CitySampling.NEAR : CitySampling.FAR), where + " y " + y);
                }
            }
            assertTrue(seen > 1000 / (step * step), level + ": " + seen);
        }
    }

    @Test void streetGoesOverToTheEndOfADeck() throws Exception {
        for (int drop : new int[] {-9, 0, 9}) for (boolean copies : new boolean[] {false, true}) {
            // The ground breaks off, or rises, right behind the end of the bridge, so the smoothed ground isn't at the deck's height there.
            List<Road> roads = new ArrayList<>(List.of(road(-120, 24.5, 32, 24.5, "minor", false, true, "Italy")));
            if (!copies) roads.add(road(32, 24.5, 90, 24.5, "minor", true, true, "Italy"));
            else {
                roads.add(new Road(32, 24.5, 60, 24.5, "minor", false, true, false, 1, 0, 100, info("Italy", true)));
                roads.add(new Road(50, 24.5, 90, 24.5, "minor", false, true, false, 1, 100, 0, info("Italy", true)));
            }
            var town = new Town((x, z) -> x < 33 ? 64 : 64 + drop, "Italy", new Features(List.of(), roads));
            var cells = town.area(-32, 16, 96, 16);
            int last = NONE, streets = 0;
            for (int x = -32; x < 33; x++) {
                var cell = cells[x + 32][8];
                int here = height(cell);
                boolean deck = BRIDGE.get(cell) != null;
                if (!deck) streets++;
                String where = drop + ", " + copies + ": " + last + " to " + here + " at " + x;
                if (last != NONE) assertTrue(Math.abs(here - last) <= (deck ? 2 : 1), where);
                last = here;
                if (x == 26) assertTrue(!deck && Math.abs(here - 2 * (int) DECK.get(cells[64][8])) <= 1, where + ", deck at " + DECK.get(cells[64][8]));
            }
            assertTrue(streets > 55, "" + streets);
            // The same height for whoever asks, from however far away, and none of it further off.
            assertEquals(town.streets.field(-160, 0, 16).at(-150, 24.5), 64, .01);
            assertEquals(town.streets.field(16, 16, 16).at(20, 24.5), town.streets.field(-48, -48, 128).at(20, 24.5));
        }
    }

    @Test void onlyTheRealEndOfABridgeBendsAStreet() {
        IntBinaryOperator land = (x, z) -> 64;
        Road over = road(-60, 24.5, 32, 24.5, "minor", false, true, "Italy"), apart = road(-60, 30, 90, 30, "minor", false, true, "Italy");
        Road cut = new Road(32, 24.5, 90, 24.5, "minor", false, true, false, 1, 100, 100, info("Italy", true)), whole = road(32, 24.5, 90, 24.5, "minor", true, true, "Italy");
        assertEquals(65, new Town(land, "Italy", new Features(List.of(), List.of(over, whole))).streets.smooth(32, 24.5), 1e-9);
        assertEquals(64, new Town(land, "Italy", new Features(List.of(), List.of(over, cut))).streets.smooth(32, 24.5), 1e-9);
        assertEquals(64, new Town(land, "Italy", new Features(List.of(), List.of(apart, whole))).streets.smooth(32, 24.5), 1e-9);
    }

    @Test void everyChunkNearATileBorderSeesTheStreetsOfAllTiles(@TempDir Path save) throws Exception {
        // Each tile has its own piece of a line, cut 64 units past its edge and rounded there, as in the map.
        String[][] lines = {{"", "primary", "-600", "300", "600", "700"}, {"", "secondary", "-500", "900", "500", "150"}, {"", "minor", "-600", "250", "620", "380"},
                {"", "minor", "40", "0", "90", "900"}, {"bridge", "minor", "-180", "620", "160", "260"}, {"", "minor", "160", "260", "400", "40"}};
        for (int tile = -1; tile <= 0; tile++) {
            List<byte[]> layers = new ArrayList<>();
            int west = tile * 4096 - 64, east = west + 4224;
            for (String[] line : lines) {
                double x = Integer.parseInt(line[2]), z = Integer.parseInt(line[3]), endX = Integer.parseInt(line[4]), endZ = Integer.parseInt(line[5]);
                double from = Math.max(x, west), to = Math.min(endX, east), slope = (endZ - z) / (endX - x);
                if (from < to) layers.add(CityFixture.road(line[0], line[1], (int) from - tile * 4096, (int) Math.round(z + (from - x) * slope),
                        (int) to - tile * 4096, (int) Math.round(z + (to - x) * slope)));
            }
            CityFixture.write(save, 8192 + tile, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
            CityFixture.write(save, 8192 + tile, 8191, new byte[0]);
        }
        var source = new CitySource(save, MercatorGrid.UNIT, false, (latitude, longitude) -> "Italy", true);
        IntBinaryOperator land = (x, z) -> BUMPY.applyAsInt(x + z / 2, z);
        Town each = new Town(land, "Italy", null), all = new Town(land, "Italy", null);
        each.map = source::query;
        Features whole = source.query(-256, 0, 512);
        Town filter = new Town(land, "Italy", whole);
        all.map = filter::local;
        int seen = 0, bridges = 0;
        for (int level = 0; level < 3; level++) for (int cx = -(160 >> 4 + level); cx < 160 >> 4 + level; cx++) for (int cz = 1; cz <= 480 >> 4 + level; cz++) {
            String where = level + ": " + cx + ", " + cz;
            CityPlan own = each.plan(cx, cz, level), full = all.plan(cx, cz, level);
            for (int i = 0; i < 256; i++) {
                int here = halves(full.cells[i]);
                assertEquals(here, halves(own.cells[i]), where + " column " + i);
                if (here == NONE) continue;
                seen++;
                if (BRIDGE.get(full.cells[i]) != null) bridges++;
                for (int y = full.cells[i].top() - 8; y <= full.cells[i].top() + 1; y++)
                    assertEquals(full.cells[i].state(y, 1 << level, CitySampling.NEAR), own.cells[i].state(y, 1 << level, CitySampling.NEAR), where + " column " + i + " y " + y);
            }
        }
        assertTrue(seen > 8000 && bridges > 500, seen + ", " + bridges);
    }

    @Test void pieceOfAStreetFromTheNextTileCountsOnce() {
        IntBinaryOperator land = (x, z) -> 64 + Math.floorDiv(x + 3 * z, 9);
        List<Road> roads = List.of(road(-100, 20, 120, 44, "secondary", false, true, "Italy"), road(30, -80, 38, 120, "minor", false, true, "Italy"));
        // The piece ends beyond the crossing.
        List<Road> twice = new ArrayList<>(roads);
        twice.add(road(-100, 20, 75, 20 + 24 * 175 / 220.0, "secondary", false, true, "Italy"));
        var one = new Town(land, "Italy", new Features(List.of(), roads)).area(0, 0, 64, 64);
        var two = new Town(land, "Italy", new Features(List.of(), twice)).area(0, 0, 64, 64);
        int other = 0;
        for (int x = 0; x < 64; x++) for (int z = 0; z < 64; z++) if (halves(one[x][z]) != halves(two[x][z])) other++;
        assertTrue(other <= 6, "only by rounding: " + other);
        Road a = roads.getFirst();
        assertTrue(CityStreets.Grade.copies(a, twice.getLast()) && CityStreets.Grade.copies(twice.getLast(), a));
        // Neither the next piece of a street nor the other half of a divided one is a copy.
        assertFalse(CityStreets.Grade.copies(a, road(120, 44, 230, 56, "secondary", false, true, "Italy")));
        assertFalse(CityStreets.Grade.copies(a, road(120, 47, -100, 23, "secondary", false, true, "Italy")));
        assertFalse(CityStreets.Grade.copies(a, roads.getLast()));
    }

    @Test void wetStreetNeverGoesThroughADeck() throws Exception {
        // A brook in a cleft: the smoothed ground is level with its banks, far above the water and the deck.
        IntBinaryOperator land = (x, z) -> z >= 14 && z <= 17 ? 62 : z >= 12 && z <= 19 ? 64 : 72;
        var town = new Town(land, "Italy", new Features(List.of(), List.of(road(24.5, -80, 24.5, 120, "secondary", false, true, "Italy"),
                road(-40, 16, 90, 16, "minor", true, true, "Italy"))));
        town.water = (x, z) -> z >= 14 && z <= 17 ? 64 : -100;
        for (int level = 0; level < 2; level++) {
            int wet = 0, step = 1 << level;
            var plan = town.plan(1 >> level, 0, level);
            for (int i = 0; i < 256; i++) {
                var cell = plan.cells[i];
                int x = (level == 0 ? 16 : 0) + (i & 15) * step + step / 2, z = (i >> 4) * step + step / 2;
                if (cell == null || BRIDGE.get(cell) == null || Math.abs(x + .5 - 24.5) > 3) continue;
                int deck = (int) DECK.get(cell);
                if (town.water(x, z) > 0) wet++;
                if (ROAD.get(cell) != null) assertTrue((int) SURFACE.get(cell) < deck, level + ": through the deck at " + x + ", " + z);
                BlockState above = cell.state(deck + 1, 1, CitySampling.NEAR);
                assertTrue(above == null || above.isAir() || !PAVING.contains(above.getBlock()), level + ": paving on the deck at " + x + ", " + z);
            }
            assertTrue(wet > 4, level + ": " + wet);
        }
    }

    @Test void streetInANarrowCuttingPassesUnderTheDeck() throws Exception {
        IntBinaryOperator land = (x, z) -> Math.min(69, 64 + Math.max(0, Math.abs(z - 8) - 3));
        for (double slant : new double[] {0, 25}) {
            var town = new Town(land, "Italy", new Features(List.of(), List.of(road(-120, 8.5, 160, 8.5, "minor", false, true, "Italy"),
                    road(24.5 - slant, -60, 24.5 + slant, 77, "minor", true, true, "Italy"))));
            var cells = town.area(-48, 0, 144, 16);
            int under = 0, last = NONE;
            for (int x = 0; x < 144; x++) {
                String where = slant + ": " + (x - 48);
                assertNotNull(ROAD.get(cells[x][8]), where);
                int surface = (int) SURFACE.get(cells[x][8]);
                if (BRIDGE.get(cells[x][8]) != null) {
                    under++;
                    assertEquals(64, surface, where);
                    assertEquals(69, (int) DECK.get(cells[x][8]), where);
                    for (int z = 7; z <= 10; z++) assertTrue(air(cells[x][z]) >= 3, where + ": " + air(cells[x][z]));
                } else {
                    int here = halves(cells[x][8]);
                    if (last != NONE) assertTrue(Math.abs(here - last) <= 1, where + ": " + last + " to " + here);
                }
                last = BRIDGE.get(cells[x][8]) != null ? 128 : halves(cells[x][8]);
            }
            assertTrue(under >= 5, "" + under);
            // Away from the bridge the street lies where it would without one, and so do one along the bridge and one beside this.
            assertTrue(halves(cells[0][8]) > 132, "" + halves(cells[0][8]));
            var field = town.streets.field(0, 0, 64);
            assertEquals(64, field.at(24.5, 8.5) + field.dip(town.features.roads().getFirst(), 24.5, 8.5), .5);
            assertTrue(Double.isNaN(field.dip(town.features.roads().getLast(), 24.5, 8.5)));
            for (int level = 1; level < 3; level++) for (int cx = -(48 >> 4 + level); cx < 96 >> 4 + level; cx++) {
                int step = 1 << level;
                var far = town.plan(cx, 0, level);
                for (int i = 0; i < 256; i++) {
                    int x = (cx * 16 + (i & 15)) * step + step / 2, z = (i >> 4) * step + step / 2;
                    if (z < 7 || z > 10) continue;
                    assertNotNull(ROAD.get(far.cells[i]), level + ": " + x);
                    assertEquals(SURFACE.get(cells[x + 48][z]), SURFACE.get(far.cells[i]), level + ": " + x + ", " + z);
                }
            }
        }
    }

    /** Whoever is given something kept learns of all the ground that it was made of, not only of what lies close to it. */
    @Test void whatIsKeptSaysFromHowFarItsHousesCome() {
        IntBinaryOperator land = (x, z) -> Math.min(69, 64 + Math.max(0, Math.abs(z) - 3));
        Road shortOne = road(134, 0, 154, 0, "minor", false, true, "Italy"), lower = road(-160, 0, 190, 0, "minor", false, true, "Italy");
        Road away = road(-160, -120, -160, 0, "minor", false, true, "Italy"), bridge = road(26, -60, 26, 77, "minor", true, true, "Italy");
        List<Road> roads = List.of(shortOne, lower, away, bridge);
        // Works, as homes find a place for their doors themselves. They are a little longer along the streets, where their doors then are.
        List<Building> works = centre(12).stream().map(b -> {
            double[] at = b.rings().getFirst();
            return new Building(b.id(), List.of(new double[] {at[0], at[1], at[0] + 42, at[1], at[0] + 42, at[5], at[0], at[5]}), b.height(), 0, "", null, CityUse.INDUSTRIAL);
        }).toList();
        var asks = new java.util.LinkedHashMap<String, java.util.function.Consumer<CityStreets>>();
        asks.put("a short street", streets -> streets.design(shortOne, CityPlan.rank("minor")));
        asks.put("a long street", streets -> streets.design(lower, CityPlan.rank("minor")));
        asks.put("the way under a bridge", streets -> assertTrue(streets.field(16, 0, 16).dip(lower, 26, 0) < -1));
        asks.put("how much is built on", streets -> streets.coverage(144, 0));
        asks.put("whether there are courts", streets -> streets.centre(128, 0, 16));
        asks.put("the doors", streets -> assertNotNull(streets.entrances(128, 0, -1)));
        asks.forEach((what, ask) -> keptSaysWhatItIsMadeOf(new Town(land, "Italy", new Features(works, roads)), what, ask));
    }

    /** Asks twice: the second time nothing may be read, and all that was read the first time has to be told. */
    static void keptSaysWhatItIsMadeOf(Town town, String what, java.util.function.Consumer<CityStreets> ask) {
        town.read = new ArrayList<>();
        town.kept = new ArrayList<>();
        ask.accept(town.streets);
        var made = List.copyOf(town.read);
        assertFalse(made.isEmpty(), what + " takes no houses");
        town.read.clear();
        town.kept.clear();
        ask.accept(town.streets);
        assertEquals(0, town.read.size(), what + " was not kept");
        for (int[] from : made) assertTrue(town.kept.stream().anyMatch(k -> k[0] <= from[0] && k[1] <= from[1] && k[0] + k[2] >= from[0] + from[2] && k[1] + k[2] >= from[1] + from[2]),
                what + " is made of what stands at " + java.util.Arrays.toString(from) + " and does not say so: " + town.kept.stream().map(java.util.Arrays::toString).toList());
    }

    @Test void streetAcrossTheVeryEndOfABridgeMakesWayForTheDeck() throws Exception {
        IntBinaryOperator land = (x, z) -> Math.min(69, 64 + Math.max(0, Math.abs(z - 8) - 3));
        var town = new Town(land, "Italy", new Features(List.of(), List.of(road(-120, 8.5, 160, 8.5, "minor", false, true, "Italy"),
                road(24.5, 8.5, 24.5, 77, "minor", true, true, "Italy"))));
        // A block above the ground there is no room for a street under it.
        assertEquals(65, (int) DECK.get(town.cell(24, 8)));
        assertNull(ROAD.get(town.cell(24, 8)));
        assertNotNull(ROAD.get(town.cell(18, 8)));
        // Nor is one brought down that crosses right beside the end.
        Road past = road(-120, 8.5, 160, 8.5, "minor", false, true, "Italy");
        town = new Town(land, "Italy", new Features(List.of(), List.of(past, road(24.5, 6.5, 24.5, 77, "minor", true, true, "Italy"))));
        assertTrue(Double.isNaN(town.streets.field(0, 0, 64).dip(past, 24.5, 8.5)));
    }

    /**
     * Streets with a bridge over them at x = 24.5 against the same without it: no step of more than a block that isn't there
     * without, and the same far away. Gives the least air under the deck, or 99 if the streets end at it.
     */
    private static int underpass(String name, IntBinaryOperator land, Road bridge, Road... streets) throws Exception {
        List<Road> roads = new ArrayList<>(List.of(streets));
        var without = new Town(land, "Italy", new Features(List.of(), List.copyOf(roads))).area(-112, 0, 272, 32);
        roads.add(bridge);
        var town = new Town(land, "Italy", new Features(List.of(), List.copyOf(roads)));
        var with = town.area(-112, 0, 272, 32);
        int least = 99, under = 0, gone = 0;
        for (int x = 0; x < 272; x++) for (int z = 0; z < 32; z++) {
            String where = name + ": " + (x - 112) + ", " + z;
            var cell = with[x][z];
            if (cell == null || without[x][z] == null || ROAD.get(without[x][z]) == null) continue;
            if (ROAD.get(cell) == null) {
                assertNotNull(BRIDGE.get(cell), where);
                gone++;
                continue;
            }
            if (BRIDGE.get(cell) != null) {
                under++;
                least = Math.min(least, air(cell));
            }
            for (int side = 0; side < 2; side++) {
                int nx = x + 1 - side, nz = z + side;
                if (nx == 272 || nz == 32 || with[nx][nz] == null || without[nx][nz] == null || ROAD.get(with[nx][nz]) == null || ROAD.get(without[nx][nz]) == null) continue;
                int step = Math.abs((int) SURFACE.get(with[nx][nz]) - (int) SURFACE.get(cell)), before = Math.abs((int) SURFACE.get(without[nx][nz]) - (int) SURFACE.get(without[x][z]));
                assertTrue(step <= Math.max(1, before), where + ": a step of " + step + ", not " + before);
            }
        }
        assertTrue(under == 0 || gone == 0, name + ": " + under + " columns under the deck and " + gone + " gone");
        for (int cx = -3; cx < 5; cx++) {
            var far = town.plan(cx, 0, 1);
            for (int i = 0; i < 256; i++) {
                int x = (cx * 16 + (i & 15)) * 2 + 1 + 112, z = (i >> 4) * 2 + 1;
                if (x < 0 || x >= 272 || far.cells[i] == null || with[x][z] == null || ROAD.get(far.cells[i]) == null || ROAD.get(with[x][z]) == null) continue;
                assertEquals(SURFACE.get(with[x][z]), SURFACE.get(far.cells[i]), name + " far: " + (x - 112) + ", " + z);
            }
        }
        return under == 0 ? 99 : least;
    }

    @Test void streetInACuttingOfAnyDepthPassesUnderTheDeckOrEndsAtIt() throws Exception {
        for (int depth : new int[] {4, 8, 12, 20}) for (int steep : new int[] {1, 2, 4}) for (double slant : new double[] {0, 20}) for (int rise : new int[] {0, 24}) {
            String name = depth + " deep, " + steep + " steep, " + slant + ", " + rise;
            // With a slope along the street one edge of the deck has less room than the other.
            IntBinaryOperator land = (x, z) -> (rise == 0 ? 0 : Math.floorDiv(x, rise)) + Math.min(60 + depth, 60 + steep * Math.max(0, Math.abs(z - 8) - 3));
            int air = underpass(name, land, road(24.5 - slant, -60, 24.5 + slant, 77, "minor", true, true, "Italy"), road(-160, 8.5, 190, 8.5, "minor", false, true, "Italy"));
            if (depth < 20) assertTrue(air >= 3 && air < 99, name + ": " + air);
            else if (steep == 4) assertEquals(99, air, name);
        }
    }

    @Test void streetUnderABridgeHasItsThreeBlocksWhereTheGroundHasThem() throws Exception {
        IntBinaryOperator land = (x, z) -> Math.min(71, 60 + 4 * Math.max(0, Math.abs(z - 8) - 3));
        assertEquals(3, underpass("71", land, road(24.5, -60, 24.5, 77, "minor", true, true, "Italy"), road(-160, 8.5, 190, 8.5, "minor", false, true, "Italy")));
    }

    @Test void onlyTheStreetUnderABridgeAndWhatItLeadsToGoDown() throws Exception {
        IntBinaryOperator land = (x, z) -> Math.min(68, 60 + 2 * Math.max(0, Math.abs(z - 8) - 3));
        Road bridge = road(24.5, -60, 24.5, 77, "minor", true, true, "Italy"), lower = road(-160, 8.5, 190, 8.5, "minor", false, true, "Italy");
        Road upper = road(-160, 20.5, 190, 20.5, "minor", false, true, "Italy");
        assertTrue(underpass("beside", land, bridge, lower, upper) >= 3);
        var town = new Town(land, "Italy", new Features(List.of(), List.of(lower, upper, bridge)));
        var alone = new Town(land, "Italy", new Features(List.of(), List.of(lower, upper)));
        var with = town.area(-112, 16, 272, 16);
        var without = alone.area(-112, 16, 272, 16);
        for (int x = 0; x < 272; x++) for (int z = 2; z < 7; z++) if (BRIDGE.get(with[x][z]) == null)
            assertEquals(halves(without[x][z]), halves(with[x][z]), (x - 112) + ", " + (z + 16));
        // In pieces, with a bend, and one that turns off into it: each goes down as far as it is from the bridge over the streets.
        Road[] pieces = {road(-160, 8.5, 10, 8.5, "minor", false, true, "Italy"), road(10, 8.5, 34, 8.5, "minor", false, true, "Italy"),
                road(34, 8.5, 44, 10.5, "minor", false, true, "Italy"), road(44, 10.5, 190, 10.5, "minor", false, true, "Italy"), road(40, 9.7, 40, 90, "minor", false, true, "Italy")};
        assertTrue(underpass("pieces", land, bridge, pieces) >= 3);
        var joined = new Town(land, "Italy", new Features(List.of(), List.of(pieces[0], pieces[1], pieces[2], pieces[3], pieces[4], upper, bridge)));
        var field = joined.streets.field(0, 0, 64);
        assertTrue(Double.isNaN(field.dip(upper, 24.5, 20.5)) || field.dip(upper, 24.5, 20.5) > field.dip(pieces[1], 24.5, 8.5) + 2);
        assertEquals(field.dip(pieces[1], 34, 8.5), field.dip(pieces[2], 34, 8.5), 1e-9);
        assertEquals(field.dip(pieces[2], 44, 10.5), field.dip(pieces[3], 44, 10.5), 1e-9);
        assertEquals(field.dip(pieces[2], 40, 9.7), field.dip(pieces[4], 40, 9.7), .05);
        assertTrue(field.dip(pieces[4], 40, 9.7) < -1);
        // One that the map ends at the edge of its paving goes down too. One beside it doesn't, even if it ends right there.
        Road side = road(36, 13, 36, 90, "minor", false, true, "Italy"), along = road(30, 16.5, 190, 16.5, "minor", false, true, "Italy");
        field = new Town(land, "Italy", new Features(List.of(), List.of(lower, along, bridge))).streets.field(0, 0, 64);
        assertTrue(Double.isNaN(field.dip(along, 30, 16.5)));
        field = new Town(land, "Italy", new Features(List.of(), List.of(lower, side, bridge))).streets.field(0, 0, 64);
        assertEquals(field.dip(lower, 36, 8.5), field.dip(side, 36, 13), 1e-9);
        assertTrue(field.dip(side, 36, 13) < -1);
    }

    @Test void streetThatLeadsToTheNextBridgeIsUpAgainBeforeIt() throws Exception {
        IntBinaryOperator land = (x, z) -> Math.min(68, 60 + 2 * Math.max(0, Math.abs(z - 8) - 3));
        Road bridge = road(24.5, -60, 24.5, 77, "minor", true, true, "Italy");
        int down = 0, stay = 0, close = 0;
        for (int end = 34; end < 76; end++) {
            Road lower = road(-160, 8.5, end, 8.5, "minor", false, true, "Italy"), next = road(end, 8.5, end + 90, 8.5, "minor", true, true, "Italy");
            var town = new Town(land, "Italy", new Features(List.of(), List.of(lower, next, bridge)));
            var field = town.streets.field(0, 0, 96);
            double under = field.dip(lower, 24.5, 8.5);
            if (under < 0) down++;
            else stay++;
            for (double x = end - town.streets.design(lower, 3).extent; x <= end; x += .5) assertFalse(field.dip(lower, x, 8.5) < -1e-9, end + ": " + x);
            for (int x = 20; x < end; x++) assertTrue(Math.abs(field.dip(lower, x + 1, 8.5) - field.dip(lower, x, 8.5)) <= .2501 || Double.isNaN(under), end + ": " + x);
            if (under < 0 && field.dip(lower, end - 6, 8.5) < 0) close++;
            // Where there is no way down it isn't taken through the deck either.
            var cell = town.cell(24, 8);
            assertTrue(ROAD.get(cell) == null || air(cell) >= 0, end + ": " + air(cell));
            if (under < 0) assertTrue(air(cell) >= 3, end + ": " + air(cell));
        }
        assertTrue(down > 9 && stay > 9 && close > 0, down + ", " + stay + ", " + close);
    }

    @Test void streetPastTheEndOfABridgeIsNotLiftedWithTheOneThatLeadsToIt() {
        // The bank is four blocks above the smoothed ground; below it a street passes 14 blocks on, under the deck.
        IntBinaryOperator land = (x, z) -> x >= 26 && x < 33 ? 68 : 60;
        Road up = road(-90, 24.5, 32, 24.5, "minor", false, true, "Italy"), over = road(32, 24.5, 120, 24.5, "minor", true, true, "Italy");
        Road below = road(46, -90, 46, 120, "minor", false, true, "Italy");
        var with = new Town(land, "Italy", new Features(List.of(), List.of(up, over, below))).streets;
        var without = new Town(land, "Italy", new Features(List.of(), List.of(over, below))).streets;
        assertTrue(with.smooth(29, 24.5) > without.smooth(29, 24.5) + 3, "the street up to it is lifted");
        for (double z = 0; z < 50; z += 2.5) assertEquals(without.smooth(46, z), with.smooth(46, z), 1e-9, "" + z);
        // A step would be left if it stopped at the end at once.
        for (double x = 20; x < 46; x += .5) assertTrue(Math.abs(with.smooth(x + .5, 24.5) - with.smooth(x, 24.5)) < .75, "" + x);
    }

    @Test void joinedBridgesHaveOneDeckNearAndFar() throws Exception {
        // Two pieces of one line that overlap, of which one comes down at x = 50 and the other runs on.
        List<Road> roads = new ArrayList<>(List.of(road(-60, 20, 50, 20, "primary", true, true, "Italy"),
                new Road(20, 20, 110, 20, "primary", false, true, false, 1, 100, 0, info("Italy", true))));
        IntBinaryOperator land = (x, z) -> z < 24 ? 60 : 64;
        for (int turn = 0; turn < 2; turn++, Collections.reverse(roads)) {
            var town = new Town(land, "Italy", new Features(List.of(), List.copyOf(roads)));
            var cells = town.area(0, 0, 64, 64);
            for (int level = 1; level <= 3; level++) {
                int step = 1 << level, seen = 0;
                for (int cx = 0; cx < 64 >> 4 + level || cx == 0; cx++) for (int cz = 0; cz < 64 >> 4 + level || cz == 0; cz++) {
                    var far = town.plan(cx, cz, level);
                    for (int i = 0; i < 256; i++) {
                        int x = (cx * 16 + (i & 15)) * step + step / 2, z = (cz * 16 + (i >> 4)) * step + step / 2;
                        if (x >= 64 || z >= 64 || far.cells[i] == null || BRIDGE.get(far.cells[i]) == null) continue;
                        seen++;
                        assertEquals(DECK.get(cells[x][z]), DECK.get(far.cells[i]), level + ": " + x + ", " + z);
                    }
                }
                assertTrue(seen > 0, "" + level);
            }
        }
    }

    @Test void streetUnderALowDeckHasNoHalfBlocksInTheWay() {
        // The street climbs slowly, so half of it would be slabs.
        var town = new Town((x, z) -> 64 + Math.floorDiv(z + 6, 20), "Italy", new Features(List.of(), List.of(road(48, -80, 48, 160, "secondary", false, true, "Italy"),
                road(0, 32, 96, 32, "minor", true, true, "Italy"))));
        var cells = town.area(40, 0, 16, 64);
        int under = 0, slabs = 0;
        for (int x = 4; x < 12; x++) for (int z = 0; z < 64; z++) {
            int air = air(cells[x][z]);
            if (air == 99) { if ((halves(cells[x][z]) & 1) != 0) slabs++; }
            else {
                under++;
                assertTrue(air >= 3, air + " at " + x + ", " + z);
            }
        }
        assertTrue(under > 40 && slabs > 40, under + ", " + slabs);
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
            // Each house has one kind of ground round it, up to halfway to the next.
            for (int x = -64; x < 64; x++) if (x < -1 || x > 0) assertEquals(x < 0, !lawn(cells[x + 64][0]), "at " + x + ", " + z);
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

    static RoadInfo info(String country, boolean urban) { return new RoadInfo(0, false, false, 0, 0, 0, "", "", country, urban); }

    static boolean carriage(CityPlan.Cell cell) {
        Block block = cell == null ? null : paving(cell);
        return block != null && Set.of(GRAY_CONCRETE, WHITE_CONCRETE, DEEPSLATE_TILE_SLAB, SMOOTH_QUARTZ_SLAB, COBBLESTONE, COBBLESTONE_SLAB).contains(block);
    }

    /** Whether a planted tree stands in a pavement. */
    static boolean pit(CityPlan.Cell cell) { return cell != null && cell.state(cell.sky(), 1, CitySampling.NEAR) == COARSE_DIRT.defaultBlockState(); }

    /** Whether a column is a lawn that a house's plot has. */
    static boolean lawn(CityPlan.Cell cell) {
        return cell != null && cell.state(cell.sky(), 1, CitySampling.NEAR) == GRASS_BLOCK.defaultBlockState();
    }

    /** The highest block that isn't air or part of a tree, looking down from well above. */
    private static int highest(CityPlan.Cell cell, int ground) {
        for (int y = 130; y > 40; y--) {
            BlockState state = cell.state(y, 1, CitySampling.NEAR);
            if (state == null ? y <= ground : !state.isAir() && !state.ignitedByLava()) return y;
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
                assertNotNull(paving(cells[x][7]), country + " front at " + x);
                if (lawn(cells[x][24])) garden++;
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
            // The band round a shed is no yard.
            if ((x + 1) % 34 < 28 && (z + 1) % 34 < 28 || block == null) continue;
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
