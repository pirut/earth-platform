package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityWaterfront;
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
        boolean urban = true;
        CityPlan.Terrain lattice;
        Ground(IntBinaryOperator height, IntBinaryOperator water) { this.height = height; this.water = water; }
        @Override public int land(int x, int z) { return height.applyAsInt(x, z); }
        @Override public int water(int x, int z) { return water.applyAsInt(x, z); }
        @Override public double latitude(int x, int z) { return 41; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean urbanCities() { return urban; }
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
}
