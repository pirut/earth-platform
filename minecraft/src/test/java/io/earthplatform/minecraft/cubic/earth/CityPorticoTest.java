package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Use;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntBinaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityPorticoTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private record Terrain(boolean overtureCities, IntBinaryOperator ground, IntBinaryOperator waterLine)
            implements CityPlan.Terrain {
        Terrain(IntBinaryOperator ground) { this(true, ground, (x,z) -> Integer.MIN_VALUE); }
        @Override public int land(int x, int z) { return ground.applyAsInt(x, z); }
        @Override public int water(int x, int z) { return waterLine.applyAsInt(x, z); }
        @Override public double latitude(int x, int z) { return 45; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean urbanCities() { return true; }
    }

    private static Building part(Use use, double radius, int base, int height) {
        double[] outline = {-30,-15, 30,-15, 30,15, -30,15};
        double[] court = {14,-4, 14,4, 20,4, 20,-4};
        return new Building(height, List.of(outline, court), height, base, "", null,
                new BuildingShape(height, false, true, new Architecture(use, .4, .8, radius)));
    }

    private static final Building NAVE = part(Use.NAVE, 35.57, 0, 40);
    private static final IntBinaryOperator HUMP = (x,z) -> Math.hypot(x,z) < 10 ? 123 : 113;

    @Test void theWholeStackMovesTogetherEvenWhenTheWingSeesOnlyASmallCupola() {
        Terrain t = new Terrain(HUMP);
        var nave = new CityBuilding(NAVE, 1, t);
        assertEquals(113, nave.ground);
        var wing = new Building(10, List.of(new double[]{30,0, 45,0, 45,12, 30,12}), 40, 0, "", null,
                new BuildingShape(10, false, true, new Architecture(Use.NAVE, .4, .8, 6.1)));
        assertEquals(nave.top, new CityBuilding(wing, 1, t).top);
        assertEquals(nave.top, new CityBuilding(part(Use.WORSHIP, 6.1, 40, 49), 1, t).bottom);
        int seat = nave.top;
        for (Building f : List.of(part(Use.DRUM, 35.57, 40, 56), part(Use.DOME, 35.57, 56, 98),
                part(Use.LANTERN, 6.1, 98, 120))) {
            var b = new CityBuilding(f, 1, t);
            assertEquals(seat, b.bottom);
            assertEquals(f.height(), b.top - nave.ground);
            for (int step : new int[]{1,2,4,8}) {
                var centre = b.sample(.5, .5, step);
                assertEquals(b.top, centre.roof());
                assertFalse(centre.state(seat, step).isAir());
            }
            seat = b.top;
        }
    }

    @Test void dryRingRejectsUnreliableGroundAndLimitsTheUphillCut() {
        for (Terrain t : List.of(
                new Terrain((x,z) -> 123),
                new Terrain((x,z) -> x == 0 && z == 0 ? 123 : 132),
                new Terrain((x,z) -> x == 0 && z == 0 ? 123 : 88),
                new Terrain((x,z) -> x > 30 ? 136 : x == 0 ? 123 : 107),
                new Terrain((x,z) -> x > 90 ? Integer.MIN_VALUE : HUMP.applyAsInt(x,z)),
                new Terrain(true, HUMP, (x,z) -> z > 90 ? 118 : 0))) {
            assertEquals(123, new CityBuilding(NAVE, 1, t).ground);
        }
        var wetCentre = new Terrain(true, HUMP, (x,z) -> x == 0 && z == 0 ? 125 : 0);
        assertEquals(CityGround.anchor(wetCentre, 0, 0), new CityBuilding(NAVE, 1, wetCentre).ground);
        var highSide = new Terrain((x,z) -> x > 30 ? 124 : HUMP.applyAsInt(x,z));
        assertEquals(116, new CityBuilding(NAVE, 1, highSide).ground);
        var drop = new Terrain((x,z) -> x == 0 && z == 0 ? 123 : 106);
        assertEquals(111, new CityBuilding(NAVE, 1, drop).ground);
    }

    @Test void samplesOncePerPartAndResistsAnIsolatedLowPoint() {
        var reads = new AtomicInteger();
        var t = new Terrain((x,z) -> {
            reads.incrementAndGet();
            return z > 90 ? 25 : HUMP.applyAsInt(x,z);
        });
        var b = new CityBuilding(NAVE, 1, t);
        assertEquals(113, b.ground);
        int probes = reads.get();
        assertTrue(probes <= 19);
        for (int step : new int[]{1,2,4,8})
            for (int x = -29; x < 30; x++) b.sample(x, -14, step).state(b.bottom + 5, step);
        assertEquals(probes, reads.get());
    }

    @Test void v4AndStandaloneHallsKeepTheirAnchorAndGlass() {
        for (var b : List.of(new CityBuilding(NAVE, 1, new Terrain(false, HUMP, (x,z) -> 0)),
                new CityBuilding(part(Use.WORSHIP, 0, 0, 40), 1, new Terrain(HUMP)))) {
            assertEquals(123, b.ground);
            assertTrue(b.sample(-27.5, -13.5, 1).state(b.ground + 10, 1).is(GRAY_STAINED_GLASS));
        }
    }

    @Test void tiersHaveStonePiersRecessedArchesAndSolidDistantWindows() {
        var b = new CityBuilding(NAVE, 1, new Terrain(HUMP));
        for (int step : new int[]{1,2,4,8}) {
            assertNull(b.sample(16, 0, step));
            var pier = b.sample(-28.5, -14.5, step);
            var face = b.sample(-25.5, -14.5, step);
            var glass = b.sample(-25.5, -13.5, step);
            assertTrue(pier.state(b.ground + 10, step).is(SMOOTH_QUARTZ));
            assertTrue(face.state(b.ground + 17, step).is(CUT_SANDSTONE));
            assertTrue(face.state(face.eave() - 1, step).is(CUT_SANDSTONE));
            assertEquals(step == 1, face.state(b.ground + 10, step).isAir());
            for (int h : new int[]{10,15,24})
                assertTrue(glass.state(b.ground + h, step).is(step == 1 ? GRAY_STAINED_GLASS : GRAY_CONCRETE));
            assertTrue(b.sample(-26.5, -13.5, step).state(b.ground + 15, step).is(CUT_SANDSTONE));
        }
        assertTrue(b.sample(.5, -14.5, 1).state(b.bottom + 2, 1).isAir());
        var span = new CityBuilding(part(Use.NAVE, 6.1, 25, 40), 1, new Terrain(HUMP));
        assertFalse(span.sample(.5, -14.5, 1).state(span.bottom + 1, 1).isAir());
    }

    @Test void steepFrontKeepsASolidPlinthAndClosedDoor() {
        IntBinaryOperator bank = (x,z) -> z == -15 ? 100 : HUMP.applyAsInt(x,z);
        for (boolean v5 : new boolean[]{false,true}) {
            var t = new Terrain(v5, bank, (x,z) -> 0);
            var b = new CityBuilding(NAVE, 1, t);
            var cell = CityPlan.placementCell(0,-15,t,new Features(List.of(NAVE), List.of()), f -> b);
            for (int y = 100; y < b.bottom; y++) assertFalse(cell.state(y,1).isAir());
            assertTrue(cell.state(b.bottom - 1,1).is(v5 ? CUT_SANDSTONE : STONE_BRICKS));
            if (v5) assertTrue(cell.state(b.bottom + 2,1).is(DARK_OAK_PLANKS));
        }
    }
}
