package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.LandmarkRoof;
import io.earthplatform.geography.globe.CitySource.Use;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityLandmarkRoofTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private record Terrain(boolean overtureCities) implements CityPlan.Terrain {
        public int land(int x, int z) { return 64; }
        public int water(int x, int z) { return 0; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1.5; }
        public boolean detailedCities() { return true; }
        public boolean urbanCities() { return true; }
    }

    private static final Architecture DOME = new Architecture(Use.DOME, 0, 0, 24);
    private static final LandmarkRoof ROOF = new LandmarkRoof("dome", 33);
    private static final int[] STEPS = {1, 2, 4, 8};

    private static CityBuilding build(boolean v5, int base, BuildingShape shape) {
        double[] ring = {-24,-24, 24,-24, 24,24, -24,24};
        return new CityBuilding(new Building(1, List.of(ring), 110, base, "", null, shape), 42, new Terrain(v5));
    }

    private static BuildingShape dome(LandmarkRoof roof) {
        return new BuildingShape(1, false, true, DOME, null, roof);
    }

    @Test void verticalRiseMovesTheSkirtAndCorniceButKeepsTheLanternSeatAndRibs() {
        var b = build(true, 60, dome(ROOF));
        assertEquals(124, b.bottom);
        assertEquals(174, b.top);
        for (int step : STEPS) {
            var skirt = b.sample(23.9, 4, step);
            assertEquals(145, skirt.roof());
            assertEquals(140, skirt.eave());
            assertTrue(skirt.state(140, step).is(CUT_SANDSTONE));
            assertTrue(skirt.state(141, step).is(POLISHED_ANDESITE));
            var rib = b.sample(23.9, 0, step);
            assertEquals(skirt.roof() + 1, rib.roof());
            assertTrue(rib.state(141, step).is(POLISHED_DIORITE));
            assertEquals(174, b.sample(0, 0, step).roof());
            assertEquals(174, b.sample(6.5, 1.3, step).roof());
            assertTrue(b.sample(12, 2, step).roof() < b.top);
        }
    }

    private static void assertRise(int rise, CityBuilding b) {
        for (int step : STEPS)
            assertEquals(Math.max(b.bottom, b.top - rise - 1), b.sample(23.9, 4, step).eave());
    }

    @Test void acceptsOnlyDomeRisesWithinTheRaisedPart() {
        for (int rise : new int[]{2, 50})
            assertRise(rise, build(true, 60, dome(new LandmarkRoof("dome", rise))));
        for (int rise : new int[]{Integer.MIN_VALUE, -1, 0, 1, 51, Integer.MAX_VALUE})
            assertRise(36, build(true, 60, dome(new LandmarkRoof("dome", rise))));
        assertRise(36, build(true, 60, dome(new LandmarkRoof("gabled", 33))));
        assertRise(36, build(true, 60, dome(new LandmarkRoof(null, 33))));
    }

    @Test void incompleteOrUnverifiedDomesKeepTheRadiusEstimate() {
        assertRise(36, build(false, 60, dome(ROOF)));
        assertRise(36, build(true, 60, dome(null)));
        assertRise(36, build(true, 0, dome(ROOF)));
        assertRise(36, build(true, 60, new BuildingShape(1, false, false, DOME, null, ROOF)));
        assertRise(36, build(true, 60, new BuildingShape(1, true, true, DOME, null, ROOF)));
        for (double radius : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            var invalid = new Architecture(Use.DOME, 0, 0, radius);
            assertRise(2, build(true, 60, new BuildingShape(1, false, true, invalid, null, ROOF)));
        }
        var details = new BuildingDetails("part", "parent", false, "", "", 110, 0,
                "", "", "dome", "", "copper", 33, List.of());
        assertRise(36, build(true, 60, new BuildingShape(1, false, true, DOME, details)));
    }

    @Test void lanternKeepsItsOwnCap() {
        var lantern = new Architecture(Use.LANTERN, 0, 0, 24);
        var b = build(true, 60, new BuildingShape(1, false, true, lantern, null, ROOF));
        for (int step : STEPS) {
            var peak = b.sample(0, 0, step);
            assertEquals(b.top - 16, peak.eave());
            assertTrue(peak.state(b.top, step).is(GOLD_BLOCK));
        }
    }
}
