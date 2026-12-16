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

    // A bent strip with an open court and a level middle bay across the chunk seam.
    private static final double[] CURVE = {-50,0, -38,-8, -22,-14, -10,-16, 10,-16, 22,-14, 38,-8, 50,0,
            50,6, 38,-2, 22,-8, 10,-10, -10,-10, -22,-8, -38,-2, -50,6};
    private static final Building ARCADE = painted(CURVE,17,15);
    private static final Building PIER = post(-5.05,-14.2,.2,15);
    private static final Building PLINTH = post(-5.05,-14.2,.8,2);

    private static Building painted(double[] ring, int height, int base) {
        return new Building(2,List.of(ring),height,base,"cream",null,new BuildingShape(2,false,true));
    }

    private static Building post(double x, double z, double r, int height) {
        return painted(shaft(x,z,r,height).rings().getFirst(),height,0);
    }

    @Test void paintedArcadeKeepsItsRoofAndOrnamentAndUsesOneLocalShaft() {
        var ornament = painted(new double[]{-7,-16, 7,-16, 7,-12, -7,-12},22,18);
        var stone = new BuildingDetails("part","parent",false,"","",15,0,"","stone","","","",0,List.of());
        var matched = new Building(3,PIER.rings(),15,0,"cream",null,new BuildingShape(3,false,true,null,stone));
        var bare = plan(-16,-16,1,HILL,new Features(List.of(ARCADE,ornament),List.of()));
        int cell = 16+10;
        assertEquals(105,new CityBuilding(ARCADE,42,HILL).bottom);
        for (var pier : List.of(PIER,matched)) {
            var list = List.of(PLINTH,ornament,pier,ARCADE);
            for (var order : List.of(list,list.reversed())) {
                var f = new Features(order,List.of());
                var plan = plan(-16,-16,1,HILL,f);
                for (int i = 0; i < 256; i++) assertEquals(i != cell,open(plan.cells[i],96,1));
                for (int y = 85; y < 105; y++) assertTrue(plan.cells[cell].state(y,1)
                        .is(y <= 86 || y == 104 ? CUT_SANDSTONE : SMOOTH_QUARTZ));
                for (int y = 105; y <= 110; y++) assertSame(bare.cells[cell].state(y,1),plan.cells[cell].state(y,1));
                var probe = CityPlan.placementCell(-6,-15,HILL,f,b -> new CityBuilding(b,42,HILL));
                assertSame(plan.cells[cell].state(104,1),probe.state(104,1));
            }
        }
    }

    @Test void sharedPierChoosesOneChunkAndDisappearsBeforeItCanBecomeAWall() {
        var pier = post(-.1,-14.5,.7,15);
        var pieces = List.of(ARCADE,pier,post(-.1,-14.5,.9,2));
        for (int step : new int[]{1,2,4,8}) {
            var west = plan(-16*step,-16,step,HILL,new Features(pieces,List.of()));
            var expanded = List.of(post(90,90,.8,2),pieces.getLast(),pier,ARCADE);
            var east = plan(0,-16,step,HILL,new Features(expanded,List.of()));
            int shafts = 0;
            for (int i = 0; i < 256; i++) {
                if (!open(west.cells[i],96,step)) shafts++;
                assertTrue(open(east.cells[i],96,step));
            }
            assertEquals(step <= 2 ? 1 : 0,shafts);
            if (step >= 4) {
                // Force a coarse sample inside the footprint so a generic wall would show.
                assertNotNull(new CityBuilding(pier,42,HILL).sample(-.5,-14.5,step));
                var hit = plan(-1-step/2,-15-step/2,step,HILL,new Features(pieces,List.of()));
                assertTrue(open(hit.cells[0],96,step));
            }
        }
    }

    @Test void stopsAtAnOverlappingUpperSliceAndLeavesUnrelatedGroundPartsAlone() {
        var upper = painted(new double[]{-7,-16, -3,-16, -3,-12, -7,-12},22,18);
        var plain = plan(-16,-16,1,HILL,new Features(List.of(ARCADE,upper),List.of())).cells[26];
        var parts = new Features(List.of(ARCADE,upper,PIER,PLINTH),List.of());
        var cell = plan(-16,-16,1,HILL,parts).cells[26];
        int bottom = new CityBuilding(upper,42,HILL).bottom;
        assertEquals(102,bottom);
        assertTrue(cell.state(bottom-1,1).is(CUT_SANDSTONE));
        for (int y = bottom; y <= 107; y++) assertSame(plain.state(y,1),cell.state(y,1));

        var other = post(-6,-14.5,.7,2);
        for (var list : List.of(List.of(ARCADE,PIER,PLINTH,other), List.of(other,PLINTH,PIER,ARCADE))) {
            var blocked = plan(-16,-16,1,HILL,new Features(list,List.of())).cells[26];
            assertTrue(open(blocked,96,1));
            assertFalse(open(blocked,85,1));
        }
    }

    @Test void arcadeRequiresUniqueCompleteOverheadAndMatchingGroundEvidence() {
        var offCentre = post(-4.55,-13.7,.8,2); // Bounds overlap but the diamond misses the centre.
        var clipped = new Building(4,PIER.rings(),15,0,"cream",null,new BuildingShape(4,false,false));
        var other = new Building(5,PIER.rings(),15,0,"red",null,PIER.shape());
        var wood = new BuildingDetails("part","parent",false,"","",15,0,"","wood","","","",0,List.of());
        var clash = new Building(6,PIER.rings(),15,0,"cream",null,new BuildingShape(6,false,true,null,wood));
        for (var pieces : List.of(List.of(PIER,ARCADE),List.of(PIER,ARCADE,offCentre),
                List.of(PIER,PLINTH,painted(CURVE,18,16)),List.of(PIER,PLINTH,painted(CURVE,24,15)),
                List.of(PIER,PLINTH,painted(FACE,17,15)),List.of(PIER,PLINTH,ARCADE,painted(CURVE.clone(),17,15)),
                List.of(clipped,PLINTH,ARCADE),List.of(other,PLINTH,ARCADE),List.of(clash,PLINTH,ARCADE)))
            assertTrue(open(plan(-16,-16,1,HILL,new Features(pieces,List.of())).cells[26],94,1),pieces::toString);
        var old = new Hill() { public boolean overtureCities() { return false; } };
        var wet = new Hill() { public int water(int x,int z) { return 85; } };
        var f = new Features(List.of(ARCADE,PIER,PLINTH),List.of());
        for (var terrain : List.of(old,wet))
            assertTrue(open(plan(-16,-16,1,terrain,f).cells[26],96,1));
        var road = new Road(-40,-14.5,10,-14.5,"residential",false,false,false,0,50,50);
        var street = plan(-16,-16,1,HILL,new Features(f.buildings(),List.of(road))).cells[26];
        assertTrue(open(street,96,1));
    }
}
