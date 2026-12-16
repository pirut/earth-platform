package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.geography.globe.CityWaterfront.*;
import static org.junit.jupiter.api.Assertions.*;

/** V4 urban ground: unmapped Earth water under mapped city ground, against true water, parks and wilderness. */
class CityGroundTest {
    private static final int DRY = Integer.MIN_VALUE, BANK = 70, BED = 62, LINE = 68;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Ground implements CityPlan.Terrain {
        IntBinaryOperator height, water;
        boolean urban = true, overture;
        CityPlan.Terrain lattice;
        Ground(IntBinaryOperator height, IntBinaryOperator water) { this.height = height; this.water = water; }
        @Override public int land(int x, int z) { return height.applyAsInt(x, z); }
        @Override public int water(int x, int z) { return water.applyAsInt(x, z); }
        @Override public double latitude(int x, int z) { return 41; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean urbanCities() { return urban; }
        @Override public boolean overtureCities() { return overture; }
        @Override public CityPlan.Terrain groundLattice(int step) { return lattice != null && step > 1 ? lattice : this; }
    }

    /** Dry street grade, with a false Earth channel between {@code from} and {@code to}. */
    private static Ground channel(int from, int to) {
        return new Ground((x, z) -> x >= from && x < to ? BED : BANK, (x, z) -> x >= from && x < to ? LINE : DRY);
    }

    private static Building box(long id, double x, double z, double w, double d, int height) {
        return new Building(id, List.of(new double[]{x, z, x + w, z, x + w, z + d, x, z + d}), height, 0, "beige");
    }

    private static Road road(double x, double z, double ex, double ez, String kind) {
        return new Road(x, z, ex, ez, kind, false, false, false, 0, 0, 0);
    }

    private static CityWaterfront map(int x0, int z0, int width, IntBinaryOperator flags) {
        int[] cells = new int[width * width];
        for (int z = 0; z < width; z++) for (int x = 0; x < width; x++) cells[z * width + x] = flags.applyAsInt(x0 + x, z0 + z);
        return CityWaterfront.raster(x0, z0, width, cells);
    }

    private static CityPlan plan(int x0, int z0, int step, CityPlan.Terrain t, Features f) {
        return CityPlan.build(x0, z0, step, t, f, b -> new CityBuilding(b, 1234, t));
    }

    private static CityPlan.Cell cell(CityPlan p, int dx, int dz) { return p.cells[dz * 16 + dx]; }

    /** Nothing in the rebuilt column below its old surface may still be Earth water or base terrain. */
    private static void assertDry(CityPlan.Cell c, int from, int to, String where) {
        assertNotNull(c, where);
        assertFalse(c.overWater(), where);
        assertEquals(Integer.MIN_VALUE, c.mappedWater(), where);
        for (int y = from; y <= to; y++) {
            BlockState s = c.state(y, 1);
            assertNotNull(s, where + " y=" + y + " keeps the old channel");
            assertTrue(s.getFluidState().isEmpty(), where + " y=" + y + " still water");
        }
    }

    private static final class DistrictGround extends Ground {
        Features context;
        int queries;

        DistrictGround(Ground terrain, Features context) {
            super(terrain.height, terrain.water);
            this.context = context;
        }

        @Override public Features surroundings(int x, int z, int width) {
            assertEquals(512, width);
            assertEquals(0, (x + 192) & 127);
            assertEquals(0, (z + 192) & 127);
            queries++;
            return context;
        }
    }

    /** A street grid enclosing a square much wider than the local evidence halo. */
    private static Features district() {
        List<Building> lots = new ArrayList<>();
        for (int x : new int[]{-108, -44, 44, 108}) for (int z : new int[]{-108, -44, 44, 108})
            lots.add(box(lots.size(), x, z, 12, 12, 24));
        List<Road> streets = new ArrayList<>();
        for (int offset : new int[]{-64, 64}) {
            streets.add(road(offset, -160, offset, 160, "minor"));
            streets.add(road(-160, offset, 160, offset, "secondary"));
        }
        return new Features(lots, streets);
    }

    @Test void lawnWithoutLocalStreetsSurvivesTheEmptyPlanCheckAndKeepsItsTrees() {
        var t = new DistrictGround(channel(-16, -4), district());
        var lawn = new Features(List.of(), List.of(), map(-140, -140, 280, (x, z) -> x < -8 ? GRASS : PARK));
        CityPlan full = plan(-16, -16, 1, t, lawn);
        var input = new CityPlan.PlacementInput(-16, -16, lawn);
        for (int x = -16; x < -4; x++) {
            var c = cell(full, x + 16, 8);
            assertDry(c, BED, BANK, "lawn x=" + x);
            assertEquals(BANK, c.top());
            assertTrue(c.keepsVegetation());
            assertTrue(c.state(BANK, 1).is(Blocks.GRASS_BLOCK));
            for (int y = BED; y <= BANK; y++) assertFalse(c.state(y, 1).isAir());
            assertNull(c.state(BANK + 6, 1));
            var root = CityPlan.placementCell(x, -8, t, input, b -> fail("no buildings on the lawn"));
            assertEquals(c.top(), root.top());
            assertTrue(root.keepsVegetation());
            for (int y = BED; y <= BANK + 6; y++) assertSame(c.state(y, 1), root.state(y, 1));
        }
        // One shore window and one ground window each for the full plan and all roots together.
        assertEquals(4, t.queries);
        t.urban = false;
        assertSame(CityPlan.EMPTY, plan(-16, -16, 1, t, lawn));
    }

    @Test void openStreetGapAndMappedGrassAgreeAtNearAndFarLevels() {
        var t = new DistrictGround(channel(-160, 160), district());
        var streets = new Features(List.of(), List.of(road(-160, 0.5, 160, 0.5, "minor")));
        var grass = new Features(List.of(), List.of(), map(-12, -12, 152, (x, z) -> GRASS));
        for (int step : new int[]{1, 2, 4, 8}) {
            int i = 12 / step;
            var plaza = cell(plan(0, 0, step, t, streets), i, i);
            assertDry(plaza, BED, LINE, "plaza at step " + step);
            assertTrue(plaza.state(LINE, step).is(Blocks.ANDESITE));
            assertFalse(plaza.keepsVegetation());
            var lawn = cell(plan(0, 0, step, t, grass), i, i);
            assertDry(lawn, BED, LINE, "grass at step " + step);
            assertTrue(lawn.state(LINE, step).is(Blocks.GRASS_BLOCK));
            assertTrue(lawn.keepsVegetation());
        }
        var dry = new DistrictGround(channel(200, 208), t.context);
        dry.lattice = t;
        var far = plan(0, 0, 4, dry, streets);
        assertDry(cell(far, 3, 3), BED, BANK, "far lattice only");
        assertNull(cell(far, 3, 14), "the street is outside this near chunk and halo");
    }

    @Test void buildingsOnOneSideSupportALawnButDoNotDrainUnmarkedWater() {
        var lots = new ArrayList<Building>();
        for (int x : new int[]{44, 76, 108}) for (int z : new int[]{-108, -44, 44, 108})
            lots.add(box(lots.size(), x, z, 12, 12, 18));
        var t = new DistrictGround(channel(-20, 40), new Features(lots, district().roads()));
        var f = new Features(List.of(), List.of(road(-40, 1.5, 40, 1.5, "minor")),
                map(-12, -12, 40, (x, z) -> x < 8 ? GRASS : 0));
        var p = plan(0, 0, 1, t, f);
        assertDry(cell(p, 5, 13), BED, LINE, "park edge");
        assertNull(cell(p, 10, 13), "open water on the same side of the road");
    }

    @Test void onlyWetLocalCandidatesConsultTheDistrictAndKeepWaterBanksAndNaturalCover() {
        var t = new DistrictGround(channel(-60, 60), district());
        var empty = new Features(List.of(), List.of());
        var grass = new Features(List.of(), List.of(), map(-12, -12, 40, (x, z) -> GRASS));
        assertNull(CityGround.survey(0, 0, 1, t, empty));
        assertEquals(0, t.queries);
        var dry = new DistrictGround(channel(60, 80), t.context);
        assertNull(CityGround.survey(0, 0, 1, dry, grass));
        assertEquals(0, dry.queries);
        for (int flag : new int[]{LAKE, OCEAN, WATERWAY, POOL, PIER, WOOD, SAND}) {
            var f = new Features(List.of(), List.of(), map(-12, -12, 40, (x, z) -> GRASS | (x == 7 ? flag : 0)));
            var survey = CityGround.survey(0, 0, 1, t, f);
            assertNull(survey.fix(7), "protected feature " + flag);
            if ((flag & CityGround.PROTECTED) != 0)
                for (int x = 5; x <= 9; x++) assertNull(survey.fix(x), "bank at " + x);
            assertNotNull(survey.fix(10));
        }
        assertEquals(7, t.queries);
        t.context = null;
        assertNull(CityGround.survey(0, 0, 1, t, grass));
        var city = district();
        t.context = new Features(List.of(), city.roads());
        assertNull(CityGround.survey(0, 0, 1, t, grass));
        var oneRoad = new ArrayList<Road>();
        for (int z = -160; z < 160; z += 8) oneRoad.add(road(12, z, 12, z + 8, "primary"));
        t.context = new Features(city.buildings(), oneRoad);
        assertNull(CityGround.survey(0, 0, 1, t, grass));
    }

    @Test void dryYardsRequireMappedDevelopmentAndKeepTheBankAtEveryFineLevel() {
        var t = new DistrictGround(channel(200, 220), district());
        var lots = List.of(box(1, -12, -12, 40, 16, 12), box(2, -12, 12, 40, 12, 12));
        var f = new Features(lots, List.of());
        assertTrue(CityGround.yards(0, 0, 1, t, f).isEmpty(), "V4");
        t.overture = true;
        assertTrue(CityGround.yards(0, 0, 16, t, f).isEmpty());
        for (var roads : List.of(List.<Road>of(), List.of(road(-40, 4, 80, 4, "minor"))))
            assertTrue(CityGround.yards(0, 0, 1, t, new Features(List.of(), roads)).isEmpty());
        assertEquals(0, t.queries, "an isolated marsh needs no district");
        for (int step : new int[]{1, 2, 4, 8}) {
            int cell = (8 / step) * 16 + 8 / step;
            assertTrue(CityGround.yards(0, 0, step, t, f).get(cell));
            for (int flag : new int[]{POOL, LAKE, OCEAN, WATERWAY, PIER, WOOD, SAND}) {
                int edge = (flag & CityGround.PROTECTED) != 0 ? 6 : 8 + step / 2;
                var bank = map(-12, -12, 152, (x, z) -> x == edge ? flag : 0);
                assertFalse(CityGround.yards(0, 0, step, t, new Features(lots, List.of(), bank)).get(cell),
                        "step " + step + " flag " + flag);
            }
        }
        var cabin = new Features(List.of(box(3, 0, 0, 4, 4, 6)), List.of());
        int before = t.queries;
        assertTrue(CityGround.yards(0, 0, 1, t, cabin).get(255), "a wide yard inside the grid");
        assertEquals(before + 1, t.queries, "one district lookup for the whole mask");
        t.context = null;
        assertTrue(CityGround.yards(0, 0, 1, t, f).get(8 * 16 + 8), "dense local evidence");
        assertTrue(CityGround.yards(0, 0, 1, t, cabin).isEmpty());
    }

    @Test void onlyProceduralWaterOnDryGroundBecomesGrass() {
        var pool = new Surface(null, Blocks.WATER.defaultBlockState(), Blocks.MUD.defaultBlockState(),
                0, 0, 0, 0, 0, false);
        int trees = WorldCoverSource.TREE_COVER;
        var grass = CityEarthGenerator.landscapePool(pool, DRY, WorldCoverSource.BUILT_UP, trees, () -> true);
        assertTrue(grass.top().is(Blocks.GRASS_BLOCK));
        assertTrue(grass.under().is(Blocks.DIRT));
        var forest = new Surface(null, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                75, 10, 20, 220, 280, true);
        java.util.function.BooleanSupplier unused = () -> fail("unexpected city query");
        assertSame(forest, CityEarthGenerator.landscapePool(forest, DRY, trees, trees, unused));
        assertSame(pool, CityEarthGenerator.landscapePool(pool, LINE, trees, trees, unused));
        assertSame(pool, CityEarthGenerator.landscapePool(pool, DRY, trees, trees, () -> false));
        for (int wet : new int[]{WorldCoverSource.WETLAND, WorldCoverSource.MANGROVES, WorldCoverSource.WATER,
                WorldCoverSource.NO_DATA}) {
            assertSame(pool, CityEarthGenerator.landscapePool(pool, DRY, wet, trees, unused));
            assertSame(pool, CityEarthGenerator.landscapePool(pool, DRY, trees, wet, unused));
        }
    }

    @Test void dryYardMudBecomesGrassWithoutChangingVegetation() {
        var mud = Blocks.MUD.defaultBlockState();
        var dirt = Blocks.DIRT.defaultBlockState();
        var wetland = new Surface(null, mud, dirt, 12, 1, 2, 400, 420, true, Tree.JUNGLE, true);
        var lawn = new Surface(null, Blocks.GRASS_BLOCK.defaultBlockState(), dirt,
                12, 1, 2, 400, 420, true, Tree.JUNGLE, true);
        int trees = WorldCoverSource.TREE_COVER;
        assertEquals(lawn, CityEarthGenerator.landscapePool(wetland, DRY, trees, trees, () -> true));
        assertSame(wetland, CityEarthGenerator.landscapePool(wetland, DRY, trees, trees, () -> false));

        java.util.function.BooleanSupplier unused = () -> fail("unexpected city query");
        assertSame(wetland, CityEarthGenerator.landscapePool(wetland, LINE, trees, trees, unused));
        for (int code : new int[]{WorldCoverSource.WETLAND, WorldCoverSource.MANGROVES, WorldCoverSource.WATER,
                WorldCoverSource.NO_DATA, WorldCoverSource.BARE, 255}) {
            assertSame(wetland, CityEarthGenerator.landscapePool(wetland, DRY, code, trees, unused));
            assertSame(wetland, CityEarthGenerator.landscapePool(wetland, DRY, trees, code, unused));
        }
        for (var other : List.of(new Surface(null, mud, mud, 45, 0, 0, 0, 0, false),
                new Surface(null, mud, dirt, 45, 0, 0, 0, 0, false, Tree.MANGROVE)))
            assertSame(other, CityEarthGenerator.landscapePool(other, DRY, trees, trees, unused));
    }

    @Test void noWaterfrontWetStreetAndLotAreRebuiltDryInV4Only() {
        Ground t = channel(20, 40);
        var features = new Features(List.of(box(1, 22, 11, 8, 4, 20)),
                List.of(road(-40, 8.5, 90, 8.5, "service")));
        assertTrue(features.waterfront().isEmpty());
        CityPlan p = plan(16, 0, 1, t, features);
        for (int x = 20; x < 32; x++) {
            var c = cell(p, x - 16, 8);
            assertDry(c, BED, LINE + 1, "street x=" + x);
            assertTrue(c.top() >= BANK - 2 && c.top() <= BANK + 2, "street grade " + c.top());
            assertFalse(c.state(c.top(), 1).isAir(), "paving at x=" + x);
        }
        var lot = cell(p, 26 - 16, 13);
        assertDry(lot, BED, LINE + 1, "lot");
        assertTrue(lot.top() >= BANK + 15, "the building on the lot survives: " + lot.top());

        // Earlier styles keep dropping the street and the lot over Earth's water.
        t.urban = false;
        CityPlan old = plan(16, 0, 1, t, features);
        assertNull(cell(old, 26 - 16, 8));
        assertNull(cell(old, 26 - 16, 13));
    }

    @Test void neighbouringChunksAgreeOnEverySharedColumn() {
        Ground t = channel(5, 30);
        List<Building> lots = new ArrayList<>();
        for (int i = 0; i < 4; i++) for (int j = -1; j < 3; j++) lots.add(box(10 + i * 4 + j, i * 9 - 4, j * 9 + 1, 5, 5, 12 + 3 * i));
        var features = new Features(lots, List.of(road(-40, 8.5, 90, 8.5, "residential"),
                road(12.5, -40, 12.5, 60, "service")));
        CityPlan a = plan(0, 0, 1, t, features), b = plan(8, 0, 1, t, features);
        int fixed = 0;
        for (int z = 0; z < 16; z++) for (int x = 8; x < 16; x++) {
            var ca = cell(a, x, z);
            var cb = cell(b, x - 8, z);
            assertEquals(ca == null, cb == null, "presence at " + x + "," + z);
            if (ca == null) continue;
            if (ca.top() <= BANK + 1 && t.water(x, z) != DRY) fixed++;
            assertEquals(ca.top(), cb.top(), "top at " + x + "," + z);
            assertEquals(ca.keepsVegetation(), cb.keepsVegetation());
            for (int y = 50; y <= 100; y++) assertEquals(ca.state(y, 1), cb.state(y, 1), "state at " + x + "," + y + "," + z);
        }
        assertTrue(fixed > 20, "the seam crosses rebuilt ground: " + fixed);
    }

    @Test void mappedPondWaterwayAndBankKeepTheirWaterWhileParkDries() {
        Ground t = channel(-20, 80);
        int x0 = 16;
        CityWaterfront map = map(x0 - 12, -12, 40, (x, z) ->
                x < 22 ? LAKE : x == 28 ? WATERWAY | PARK | GRASS : PARK | GRASS);
        var features = new Features(List.of(), List.of(road(-20, 8.5, 80, 8.5, "path")), map);
        CityPlan p = plan(x0, 0, 1, t, features);
        for (int x = 16; x < 22; x++) assertNull(cell(p, x - 16, 2), "pond at " + x);
        assertNull(cell(p, 22 - 16, 2), "bank of the pond");
        assertNull(cell(p, 23 - 16, 2), "bank of the pond");
        for (int x : new int[]{26, 27, 28, 29, 30}) assertNull(cell(p, x - 16, 2), "stream or its bank at " + x);
        for (int x : new int[]{24, 25, 31}) {
            var c = cell(p, x - 16, 2);
            assertDry(c, BED, LINE + 1, "park x=" + x);
            assertTrue(c.keepsVegetation(), "a park stays green");
            assertTrue(c.state(c.top(), 1).is(Blocks.GRASS_BLOCK));
            assertNull(c.state(LINE + 3, 1), "canopy over a park is left alone");
        }
        // A mapped path still crosses the bank, never the pond.
        assertDry(cell(p, 23 - 16, 8), BED, LINE + 1, "path on the bank");
        assertNull(cell(p, 18 - 16, 8), "no causeway across the pond");
    }

    @Test void denseBlockDriesItsVoidsButWildernessAndALoneRoadDoNot() {
        Ground t = channel(-20, 80);
        List<Building> lots = new ArrayList<>();
        for (int i = -1; i < 4; i++) for (int j = -1; j < 3; j++) lots.add(box(100 + i * 10 + j, 16 + i * 12, j * 12, 6, 6, 15));
        CityPlan dense = plan(16, 0, 1, t, new Features(lots, List.of(road(-20, 9.5, 80, 9.5, "service"))));
        var gap = cell(dense, 25 - 16, 3);
        assertDry(gap, BED, LINE + 1, "gap between buildings");
        assertTrue(gap.keepsVegetation());
        assertTrue(gap.state(gap.top(), 1).is(Blocks.GRASS_BLOCK));
        assertEquals(LINE, gap.top(), "with no dry ground in reach the old waterline is the grade");

        // No mapped development near the channel: Earth's water is the only evidence.
        assertSame(CityPlan.EMPTY, plan(16, 0, 1, t, new Features(List.of(), List.of(road(200, 9.5, 300, 9.5, "primary")))));

        // A lone rural road stays dry on its own line, but its surroundings keep Earth's water.
        CityPlan rural = plan(16, 0, 1, t, new Features(List.of(), List.of(road(-20, 9.5, 80, 9.5, "service"))));
        assertDry(cell(rural, 8, 9), BED, LINE + 1, "rural road");
        assertNull(cell(rural, 8, 1), "marsh beside a rural road");
    }

    @Test void farLevelUsesBothItsLatticeAndTheExactGround() {
        Ground exact = new Ground((x, z) -> BANK, (x, z) -> DRY);
        exact.lattice = new Ground((x, z) -> x >= 8 && x < 24 ? 64 : BANK, (x, z) -> x >= 8 && x < 24 ? 69 : DRY);
        var features = new Features(List.of(box(1, 0, 0, 6, 6, 15), box(2, 26, 26, 6, 6, 15)),
                List.of(road(-40, 16.5, 90, 16.5, "service")));
        CityPlan far = plan(0, 0, 2, exact, features);
        for (int i = 4; i < 12; i++) {
            var c = cell(far, i, 8);
            assertDry(c, 64, 70, "lattice-wet street voxel " + i);
            assertTrue(c.top() >= BANK - 2, "rebuilt to the exact grade");
        }

        // The other way round: the exact ground is wet where the far level drew land.
        Ground wet = new Ground((x, z) -> x >= 8 && x < 24 ? BED : BANK, (x, z) -> x >= 8 && x < 24 ? LINE : DRY);
        wet.lattice = new Ground((x, z) -> BANK, (x, z) -> DRY);
        CityPlan mismatch = plan(0, 0, 2, wet, features);
        for (int i = 4; i < 12; i++) assertDry(cell(mismatch, i, 8), BED, LINE + 1, "exact-wet street voxel " + i);
    }

    @Test void placementCellsMatchFullPlans() {
        Ground t = channel(20, 40);
        List<Building> lots = new ArrayList<>();
        for (int i = -1; i < 4; i++) for (int j = -1; j < 3; j++) lots.add(box(100 + i * 10 + j, 16 + i * 12, j * 12, 6, 6, 15));
        var features = new Features(lots, List.of(road(-20, 9.5, 80, 9.5, "service")),
                map(4, -12, 40, (x, z) -> x >= 36 ? PARK | GRASS : 0));
        CityPlan full = plan(16, 0, 1, t, features);
        var input = new CityPlan.PlacementInput(16, 0, features);
        int fixed = 0;
        for (int z = 0; z < 16; z++) for (int x = 16; x < 32; x++) {
            var expected = full.cells[z * 16 + x - 16];
            var actual = CityPlan.placementCell(x, z, t, input, b -> new CityBuilding(b, 1234, t));
            assertEquals(expected == null, actual == null, "presence at " + x + "," + z);
            if (expected == null) continue;
            if (t.water(x, z) != DRY) fixed++;
            assertEquals(expected.keepsVegetation(), actual.keepsVegetation());
            assertEquals(expected.top(), actual.top());
            for (int y = 50; y <= 100; y++) assertEquals(expected.state(y, 1), actual.state(y, 1), x + "," + y + "," + z);
        }
        assertTrue(fixed > 50, "placement covered rebuilt ground: " + fixed);
    }

    @Test void urbanPavementAndRoofClipBranchesAtAParkCornerButKeepTheNextTree() {
        Ground t = channel(100, 101);
        var lawn = map(-12, -12, 40, (x, z) -> x < 0 && z < 0 || x >= 5 ? PARK | GRASS : 0);
        var f = new Features(List.of(box(7, 9, 6, 6, 7, 9)),
                List.of(road(-30, 2.5, 48, 2.5, "path")), lawn);
        var p = plan(0, 0, 1, t, f);
        var input = new CityPlan.PlacementInput(0, 0, f);
        for (int[] pos : new int[][]{{1, 2}, {15, 2}, {11, 9}}) {
            int x = pos[0], z = pos[1];
            CityPlan.Cell c = cell(p, x, z);
            var root = CityPlan.placementCell(x, z, t, input, b -> new CityBuilding(b, 1234, t));
            assertFalse(c.keepsVegetation());
            assertFalse(root.keepsVegetation());
            assertEquals(c.top(), root.top());
            for (int y = c.top() + 1; y <= c.top() + 40; y++) {
                assertSame(Blocks.AIR.defaultBlockState(), c.state(y, 1), "overhead at " + x + "," + y + "," + z);
                assertSame(c.state(y, 1), root.state(y, 1));
            }
            assertNull(c.state(c.top() + 41, 1));
        }
        assertTrue(cell(p, 15, 4).keepsVegetation());
        assertNull(cell(p, 15, 4).state(BANK + 7, 1));
        assertNull(cell(p, 3, 8));
        t.urban = false;
        var previous = plan(0, 0, 1, t, f);
        assertNull(cell(previous, 1, 2).state(BANK + 5, 1));
        assertNull(cell(previous, 11, 9).state(cell(previous, 11, 9).top() + 5, 1));
        assertSame(CityPlan.EMPTY, plan(0, 0, 8, t, new Features(List.of(),
                List.of(road(-30, 4.5, 160, 4.5, "path")))));
    }

    @Test void aDenseYardLosesFalseBeachAndRunoffAcrossTheChunkEdge() {
        var lots = List.of(box(1, -12, -12, 36, 15, 16), box(2, -12, 12, 36, 16, 16));
        var f = new Features(lots, List.of());
        int sea = EarthGenerator.SEA;
        Ground sand = new Ground((x, z) -> x == -6 ? sea - 3 : sea + 1, (x, z) -> x == -6 ? sea : DRY);
        var p = plan(0, 0, 1, sand, f);
        assertNotNull(cell(p, 0, 8), "false beach reaches six blocks into the yard");
        assertTrue(cell(p, 0, 8).state(sea + 1, 1).is(Blocks.GRASS_BLOCK));
        assertNull(cell(p, 1, 8), "outside the beach reach");
        var coast = map(-12, -12, 40, (x, z) -> x == -6 ? OCEAN : 0);
        assertNull(cell(plan(0, 0, 1, sand, new Features(lots, List.of(), coast)), 0, 8));
        var beach = map(-12, -12, 40, (x, z) -> x >= 0 ? SAND : 0);
        assertNull(cell(plan(0, 0, 1, sand, new Features(lots, List.of(), beach)), 0, 8));

        Ground runoff = new Ground((x, z) -> x == -1 ? BED : BANK, (x, z) -> x == -1 ? BANK + 4 : DRY);
        var yard = cell(plan(0, 0, 1, runoff, f), 0, 8);
        assertEquals(BANK, yard.top(), "the adjacent waterline must not raise dry land");
        for (int y = BANK + 1; y <= BANK + 4; y++) assertTrue(yard.state(y, 1).isAir());
        assertNull(yard.state(BANK + 6, 1));
        assertSame(CityPlan.EMPTY, plan(0, 0, 1, runoff, new Features(List.of(), List.of())));
        Ground wet = new Ground((x, z) -> x <= 0 ? BED : BANK, (x, z) -> x < 0 ? BANK + 4 : x == 0 ? LINE : DRY);
        var lower = cell(plan(0, 0, 1, wet, f), 0, 8);
        assertEquals(BANK, lower.top());
        assertSame(Blocks.AIR.defaultBlockState(), lower.state(BANK + 4, 1));
        var pond = map(-12, -12, 40, (x, z) -> x == -1 ? LAKE : 0);
        assertNull(cell(plan(0, 0, 1, runoff, new Features(lots, List.of(), pond)), 0, 8));
    }

    @Test void aReclaimedChannelStopsPouringOntoTheLawnWithoutChangingItsSurfaceOrCanopy() {
        var t = new DistrictGround(new Ground((x, z) -> x == 7 ? BED : BANK,
                (x, z) -> x == 7 ? BANK + 4 : DRY), district());
        for (int flag : new int[]{GRASS, PITCH}) {
            var f = new Features(List.of(), List.of(), map(-12, -12, 40, (x, z) -> flag));
            var p = plan(0, 0, 1, t, f);
            assertDry(cell(p, 7, 8), BED, BANK + 4, "reclaimed source");
            var lawn = cell(p, 8, 8);
            assertTrue(lawn.keepsVegetation());
            assertEquals(BANK, lawn.top());
            assertNull(lawn.state(BANK - 1, 1));
            assertTrue(lawn.state(BANK, 1).is(flag == GRASS ? Blocks.GRASS_BLOCK : Blocks.MOSS_BLOCK));
            for (int y = BANK + 1; y <= BANK + 4; y++)
                assertSame(Blocks.AIR.defaultBlockState(), lawn.state(y, 1));
            assertNull(lawn.state(BANK + 5, 1));
            assertNull(cell(p, 9, 8).state(BANK + 1, 1));
        }
        assertEquals(4, t.queries, "only the existing shore and ground windows");
        t.urban = false;
        var grass = new Features(List.of(), List.of(), map(-12, -12, 40, (x, z) -> GRASS));
        assertNull(cell(plan(0, 0, 1, t, grass), 8, 8).state(BANK + 1, 1));
    }

    @Test void dryGroundBeyondTheActualPavementLosesOnlyTheFallAcrossAChunkSeam() {
        var t = new Ground((x, z) -> x == -1 && z == 8 ? BED : BANK,
                (x, z) -> x == -1 && z == 8 ? BANK + 6 : DRY);
        // The evidence strip reaches seven blocks from the street. The pavement ends earlier.
        var roads = List.of(road(-40, 2.5, 40, 2.5, "secondary"));
        var f = new Features(List.of(), roads);
        assertDry(cell(plan(-16, 0, 1, t, f), 15, 8), BED, BANK + 6, "street edge source");
        var p = plan(0, 0, 1, t, f);
        var edge = cell(p, 0, 8);
        assertNotNull(edge);
        assertEquals(BANK, edge.top());
        assertTrue(edge.keepsVegetation());
        assertTrue(edge.open());
        assertNull(edge.state(BANK, 1));
        for (int y = BANK + 1; y <= BANK + 6; y++) assertSame(Blocks.AIR.defaultBlockState(), edge.state(y, 1));
        assertNull(edge.state(BANK + 7, 1));
        assertNull(cell(p, 0, 7), "a diagonal neighbour cannot pour");
        var root = CityPlan.placementCell(0, 8, t, f, b -> fail("no buildings"));
        assertTrue(root.keepsVegetation());
        assertEquals(edge.top(), root.top());
        for (int y = BANK - 1; y <= BANK + 7; y++) assertSame(edge.state(y, 1), root.state(y, 1));

        for (int source : new int[]{-1, -2}) {
            var pond = map(-12, -12, 40, (x, z) -> x == source ? LAKE : 0);
            assertNull(cell(plan(0, 0, 1, t, new Features(List.of(), roads, pond)), 0, 8), "pond or bank");
        }
        t.urban = false;
        assertNull(cell(plan(0, 0, 1, t, f), 0, 8));
    }

    @Test void aSurvivingWaterSourceStillPoursOntoTheDryRoadEdge() {
        var t = new Ground((x, z) -> z == 10 ? BED : BANK, (x, z) -> z == 10 ? BANK + 3 : DRY);
        var f = new Features(List.of(), List.of(road(-40, 2.5, 40, 2.5, "secondary")));
        var p = plan(0, 0, 1, t, f);
        assertNull(cell(p, 8, 10), "unmapped marsh outside the road evidence");
        assertNull(cell(p, 8, 9), "the marsh still feeds this fall");
    }

    @Test void farRunoffCrossesAPlanBoundaryButMappedWaterKeepsItsVoxel() {
        var t = channel(200, 220);
        t.lattice = new Ground((x, z) -> x < 0 ? BED : BANK, (x, z) -> x < 0 ? 80 : DRY);
        var lots = List.of(box(1, -12, -12, 40, 16, 12), box(2, -12, 12, 40, 12, 12));
        var f = new Features(lots, List.of());
        var p = plan(0, 0, 4, t, f);
        assertSame(Blocks.AIR.defaultBlockState(), cell(p, 0, 2).state(82, 4),
                "an unprotected spill at y=80 occupies the entire far voxel");
        var stream = map(-12, -12, 152, (x, z) -> x == 0 ? WATERWAY : 0);
        var path = road(-20, 12.5, 160, 12.5, "path");
        var skipped = plan(0, 0, 8, t, new Features(List.of(), List.of(path), stream));
        assertNull(cell(skipped, 0, 1), "the mapped stream misses the centre but shares the voxel");
        assertFalse(cell(skipped, 1, 1).keepsVegetation());
    }
}
