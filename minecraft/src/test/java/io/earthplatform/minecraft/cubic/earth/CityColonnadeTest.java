package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityColonnadeTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Hill implements CityPlan.Terrain {
        public int land(int x, int z) { return x >= 0 ? 90 : x < -10 ? 80 : 84; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
    }

    private static final Hill HILL = new Hill();
    private static final double[] FACE = {-38,-16, 2,-16, 2,-5, -38,-5};
    private static final Building SPAN = hall(FACE, Use.NAVE, 26, 9);
    private static final Building SMALL = shaft(-12.95, -15.8, .2, 26);
    private static final Building WIDE = shaft(-5.5, -15.5, .55, 26);
    private static final Building BASE = shaft(-12.95, -15.8, .9, 2);

    private static Building hall(double[] ring, Use use, int base, double radius) {
        return new Building(1, List.of(ring), 40, base, "", null,
                new BuildingShape(1, false, true, new Architecture(use, 32, 0, radius)));
    }

    private static Building shaft(double x, double z, double r, int height) {
        return new Building(0, List.of(new double[]{x-r,z, x,z+r, x+r,z, x,z-r, x-r,z}), height, 0, "",
                null, new BuildingShape(0, false, true));
    }

    private static CityPlan plan(int x, int z, int step, Hill t, Features features) {
        return CityPlan.build(x, z, step, t, features, f -> new CityBuilding(f, 42, t));
    }

    private static boolean open(CityPlan.Cell cell, int y, int step) {
        return cell == null || cell.state(y,step) == null || cell.state(y,step).isAir();
    }

    @Test void followsLocalGroundToTheSharedUndersideAndLeavesTheBaysOpen() {
        var buildings = List.of(SMALL, SPAN, BASE, WIDE);
        assertNull(new CityBuilding(SMALL, 42, HILL).sample(-12.5,-15.5,1));
        assertEquals(116, new CityBuilding(SPAN,42,HILL).bottom);
        for (int step : new int[]{1,2,4,8}) {
            var f = new Features(buildings, List.of());
            var plan = plan(-16,-16,step,HILL,f);
            var reverse = plan(-16,-16,step,HILL,new Features(buildings.reversed(),List.of()));
            int shafts = 0;
            for (int i = 0; i < 256; i++) {
                var cell = plan.cells[i];
                var other = reverse.cells[i];
                if (cell == null) { assertNull(other); continue; }
                assertNotNull(other);
                for (int y = 80; y <= 130; y++) assertSame(cell.state(y,step), other.state(y,step));
                if (open(cell,100,step)) continue;
                shafts++;
                int x = -16 + (i%16)*step + step/2;
                int ground = HILL.land(x,-16);
                for (int y = ground + 1; y < 116; y++)
                    assertTrue(cell.state(y,step).is(step == 1 && (y <= ground+2 || y == 115)
                            ? CUT_SANDSTONE : SMOOTH_QUARTZ));
                assertTrue(cell.state(116,step).is(SMOOTH_STONE));
                if (step == 1) {
                    assertTrue(x == -13 || x == -6);
                    var probe = CityPlan.placementCell(x,-16,HILL,f,b -> new CityBuilding(b,42,HILL));
                    assertSame(cell.state(115,1), probe.state(115,1));
                }
            }
            assertEquals(step <= 2 ? 2 : 0, shafts);
            assertTrue(open(plan.cells[8/step],100,step));
        }
    }

    @Test void aCoarseCentreOutsideTheSpanUsesOnlyAnIntersectedNeighbourAcrossTheCut() {
        var face = hall(new double[]{-27,-25, -15,-25, -15,20, -27,20}, Use.NAVE, 26, 9);
        var pier = shaft(-15.9,-6.5,.45,26);
        var d = new BuildingDetails("part","parent",false,"","",26,0,"","stone","","","",0,List.of());
        var stone = new Building(7,pier.rings(),26,0,"",null,new BuildingShape(0,false,true,null,d));
        var f = new Features(List.of(face,stone),List.of());
        var west = plan(-48,-32,2,HILL,f);
        var east = plan(-16,-32,2,HILL,f);
        assertTrue(west.cells[12*16+15].state(115,2).is(SMOOTH_QUARTZ));
        assertTrue(open(east.cells[12*16],100,2));
        for (int step : new int[]{4,8}) {
            var hit = plan(-16-step/2, -7-step/2, step, HILL, f);
            assertTrue(open(hit.cells[0],100,step));
        }
    }

    @Test void isolatedOldConflictingAndOffEdgePartsKeepTheirOriginalHeight() {
        var old = new Hill() { public boolean overtureCities() { return false; } };
        for (var t : List.of(HILL,old)) {
            var lone = plan(-16,-16,1,t,new Features(List.of(WIDE),List.of())).cells[10];
            assertNotNull(lone);
            assertEquals(new CityBuilding(WIDE,42,t).sample(-5.5,-15.5,1).roof(),lone.top());
            if (t == old) {
                var c = plan(-16,-16,1,t,new Features(List.of(WIDE,SPAN),List.of())).cells[10];
                assertTrue(open(c,115,1));
            }
        }
        for (var hall : List.of(hall(FACE,Use.NAVE,26,0), hall(FACE,Use.WORSHIP,26,9),
                hall(FACE,Use.NAVE,25,9), hall(new double[]{-38,-16, 2,-16, -3,-5, -38,-5},Use.NAVE,26,9))) {
            var c = plan(-16,-16,1,HILL,new Features(List.of(WIDE,hall),List.of())).cells[10];
            var lone = plan(-16,-16,1,HILL,new Features(List.of(WIDE),List.of())).cells[10];
            for (int y = 84; y < 105; y++) assertSame(lone.state(y,1), c.state(y,1));
        }
        var conflict = new Building(8,WIDE.rings(),26,0,"",null,
                new BuildingShape(0,false,true,new Architecture(Use.CIVIC,0,0,0)));
        var f = new Features(List.of(SPAN,conflict,shaft(-9.5,-12.5,.5,26),
                shaft(-37.9,-15.8,.2,26),shaft(-37.5,-9.5,.5,26)),List.of());
        for (int[] p : new int[][]{{-6,-16},{-10,-13},{-38,-16},{-38,-10}})
            assertTrue(open(plan(p[0],p[1],1,HILL,f).cells[0],115,1));
    }

    @Test void overlappingSpansAndUnreliableGradesDoNotCreateSupports() {
        var second = hall(FACE.clone(),Use.NAVE,26,7);
        var overlaps = List.of(SMALL, SPAN, second);
        for (var list : List.of(overlaps, overlaps.reversed())) {
            var c = plan(-16,-16,1,HILL,new Features(list,List.of())).cells[3];
            assertTrue(open(c,100,1));
        }
        var cliff = new Hill() { public int land(int x, int z) { return x >= 0 ? 90 : 20; } };
        var pieces = new Features(List.of(SMALL,SPAN),List.of());
        assertTrue(open(plan(-16,-16,1,cliff,pieces).cells[3],100,1));
        var wet = new Hill() { public int water(int x, int z) { return x == -13 && z == -16 ? 81 : 0; } };
        assertTrue(open(plan(-16,-16,1,wet,pieces).cells[3],100,1));
    }

    @Test void keepsWaterDoorsAndTravelLanesClear() {
        var pieces = List.of(SMALL,SPAN,BASE);
        for (boolean bridge : new boolean[]{false,true}) {
            var road = new Road(-40,-15.5,10,-15.5,"residential",false,bridge,false,bridge ? 1 : 0,50,50);
            var actual = plan(-16,-16,1,HILL,new Features(pieces,List.of(road))).cells[3];
            var control = plan(-16,-16,1,HILL,new Features(List.of(SPAN),List.of(road))).cells[3];
            for (int y = 80; y < 116; y++) assertSame(control.state(y,1),actual.state(y,1));
        }
        int[] water = new int[256];
        java.util.Arrays.fill(water, CityWaterfront.LAKE);
        var wet = new Hill() { public int water(int x, int z) { return 81; } };
        var lake = new Features(pieces,List.of(),CityWaterfront.raster(-16,-16,16,water));
        assertTrue(open(plan(-16,-16,1,wet,lake).cells[3],100,1));

        var flat = new Hill() { public int land(int x, int z) { return 90; } };
        var door = new Features(List.of(hall(FACE,Use.NAVE,0,9),SPAN,shaft(-18.5,-15.5,.5,26)),List.of());
        assertTrue(plan(-19,-16,1,flat,door).cells[0].state(92,1).isAir());
    }
}
