package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.*;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityRoadHeadroomTest {
    @BeforeAll static void boot() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private static class Plain implements CityPlan.Terrain {
        public int land(int x, int z) { return 80; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean horizonCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
    }

    private static final Plain V5 = new Plain();
    private static final Road STREET = new Road(-48,8.5,64,8.5,"minor",false,false,false,0,0,0,
            new RoadInfo(0,false,false,2,6,0,"","","Japan",true));
    private static final Building FLOOR = floor(1,1,20);

    private static Building floor(int id, int base, int height) {
        return new Building(id,List.of(new double[]{-2,8, 22,8, 22,20, -2,20}),height,base,"");
    }

    private static CityBuilding.Slice slice(Building f) {
        return new CityBuilding(f,42,V5).sample(8.5,8.5,1);
    }

    private static CityPlan.Cell near(Plain t, Features f, int x, int z) {
        var cell = CityPlan.build(x & ~15,z & ~15,1,t,f,b -> new CityBuilding(b,42,t)).cells[(z & 15)*16+(x & 15)];
        var probe = CityPlan.placementCell(x,z,t,f,b -> new CityBuilding(b,42,t));
        assertEquals(cell.top(),probe.top());
        for (int y=76; y<=cell.top()+1; y++) assertSame(cell.state(y,1),probe.state(y,1),"placement at " + y);
        return cell;
    }

    private static void opening(CityPlan.Cell cell, int grade, int gap, CityBuilding.Slice owner) {
        for (int y=grade+1; y<=grade+gap; y++) assertTrue(cell.state(y,1).isAir(),"blocked at " + y);
        assertSame(owner.state(owner.bottom(),1),cell.state(grade+gap+1,1));
    }

    @Test void oneBlockUpAtTheTokyoGradeReplacesGlassWithTheOriginalFloor() {
        // Synthetic facade at the reported column, with a window where the new underside belongs.
        int x = 12635528, z = -3456214;
        var lot = new Building(1,List.of(new double[]{x-10,z, x+14,z, x+14,z+12, x-10,z+12}),20,1,"metal");
        var road = new Road(x-48,z+.5,x+48,z+.5,"service",false,false,false,0,0,0);
        var original = new CityBuilding(lot,42,V5).sample(x+.5,z+.5,1);
        assertEquals(81,original.bottom());
        assertTrue(original.state(85,1).is(LIGHT_GRAY_STAINED_GLASS));
        var cell = near(V5,new Features(List.of(lot),List.of(road)),x,z);
        assertTrue(cell.state(80,1).is(ANDESITE));
        opening(cell,80,4,original);
        assertEquals(original.roof(),cell.top());
        for (int voxel : new int[]{2,4,8}) {
            for (int y=81; y<=85; y++) assertSame(original.state(y,voxel),cell.state(y,voxel));
        }
        for (int y=86; y<=cell.top(); y++) assertSame(original.state(y,1),cell.state(y,1));
    }

    @Test void gradeFollowsTheStreetAcrossTheChunkBoundary() {
        var hill = new Plain() { public int land(int x, int z) { return 80 + Math.floorDiv(x-8,8); } };
        var part = floor(1,3,20);
        var f = new Features(List.of(part),List.of(STREET));
        var street = new Features(List.of(),List.of(STREET));
        for (int x : new int[]{8,15,16}) {
            var original = near(hill,street,x,8);
            var cell = near(hill,f,x,8);
            int grade = original.top();
            if (x != 15) assertEquals(hill.land(x,8),grade);
            assertSame(original.state(grade,1),cell.state(grade,1));
            opening(cell,grade,4,new CityBuilding(part,42,hill).sample(x+.5,8.5,1));
        }
    }

    @Test void sidewalkGetsTwoBlocks() {
        var f = new Features(List.of(FLOOR),List.of(STREET));
        var sidewalk = near(V5,f,8,12);
        assertTrue(sidewalk.state(80,1).is(SMOOTH_STONE));
        opening(sidewalk,80,2,new CityBuilding(FLOOR,42,V5).sample(8.5,12.5,1));
    }

    @Test void onlyTheWinningNarrowFootwayGetsTwoBlocks() {
        for (String kind : List.of("footway","pedestrian","platform","")) {
            var path = new Road(-48,8.5,64,8.5,"path",false,false,false,0,0,0,
                    new RoadInfo(0,false,false,0,2,0,kind,"","",true));
            var cell = near(V5,new Features(List.of(FLOOR),List.of(path)),8,8);
            assertTrue(cell.state(80,1).is(STONE_BRICKS));
            if (kind.equals("footway") || kind.equals("pedestrian")) opening(cell,80,2,slice(FLOOR));
            else assertSame(slice(FLOOR).state(81,1),cell.state(81,1));
            opening(near(V5,new Features(List.of(FLOOR),List.of(path,STREET)),8,8),80,4,slice(FLOOR));
        }
    }

    @Test void partOrderChoosesTheUndersideEvenWhenAnotherFloorStartsExactlyThere() {
        var upper = floor(2,4,18);
        var independent = floor(4,5,14);
        assertNotSame(slice(FLOOR).state(81,1),slice(upper).state(84,1));
        assertNotSame(slice(upper).state(84,1),slice(independent).state(85,1));
        for (var parts : List.of(List.of(FLOOR,upper),List.of(FLOOR,upper,independent,floor(5,6,22)))) {
            var owner = parts.contains(independent) ? independent : upper;
            for (var order : List.of(parts,parts.reversed())) {
                var cell = near(V5,new Features(order,List.of(STREET)),8,8);
                opening(cell,80,4,slice(owner));
                var original = near(V5,new Features(order,List.of()),8,8);
                for (int y=86; y<=original.top(); y++) assertSame(original.state(y,1),cell.state(y,1));
            }
        }
    }

    @Test void aConflictingSliceVetoesTheWholeOpening() {
        var hall = new BuildingShape(3,false,true,new Architecture(Use.CIVIC,0,0,0));
        var details = new BuildingDetails("id","",false,"","",20,0,"","stone","gabled","","copper",4,List.of());
        var roof = new Building(3,FLOOR.rings(),20,2,"",null,new BuildingShape(3,false,true,null,details));
        assertNotNull(new CityBuilding(roof,42,V5).cap);
        for (var conflict : List.of(floor(3,0,12),floor(3,2,5),roof,new Building(3,FLOOR.rings(),20,2,"",null,hall))) {
            var parts = List.of(FLOOR,conflict,floor(4,4,22));
            for (var order : List.of(parts,parts.reversed())) {
                var original = near(V5,new Features(order,List.of()),8,8);
                var cell = near(V5,new Features(order,List.of(STREET)),8,8);
                for (int y=81; y<=original.top(); y++) assertSame(original.state(y,1),cell.state(y,1));
            }
        }
    }

    @Test void floorsAtOrBelowGradeAndUphillFoundationsStayIntact() {
        var f = new Features(List.of(FLOOR),List.of(STREET));
        for (int anchor : new int[]{78,79}) {
            var hill = new Plain() { public int land(int x, int z) { return z >= 14 ? anchor : 80; } };
            var cell = near(hill,f,8,8);
            var original = new CityBuilding(FLOOR,42,hill).sample(8.5,8.5,1);
            for (int y=80; y<=85; y++) assertSame(original.state(y,1),cell.state(y,1));
        }
        var hill = new Plain() { public int land(int x, int z) { return z >= 18 ? 83 : 80; } };
        var uphill = new Building(3,List.of(new double[]{-2,8, 22,8, 22,28, -2,28}),16,0,"");
        var cell = near(hill,new Features(List.of(FLOOR,uphill),List.of(STREET)),8,8);
        assertTrue(cell.state(81,1).is(STONE_BRICKS));
    }

    @Test void galleriesAndTowerMembersKeepTheirOwnBlocks() {
        var f = new Features(List.of(FLOOR),List.of(STREET));
        var ordinary = new CityBuilding(FLOOR,42,V5);
        var gallery = new CityBuilding(ordinary,FLOOR,ordinary);
        var cell = CityPlan.build(0,0,1,V5,f,b -> gallery).cells[136];
        assertSame(gallery.sample(8.5,8.5,1).state(81,1),cell.state(81,1));
        for (var role : CityTowers.Role.values()) {
            var tower = new Plain() {
                public CityTowers.Member tower(Building b) {
                    return new CityTowers.Member(role,9,8,8,288,1,0,null);
                }
            };
            var members = List.of(FLOOR,floor(3,2,110));
            assertSame(slice(FLOOR).state(81,1),near(tower,new Features(members,List.of(STREET)),8,8).state(81,1));
        }
    }

    @Test void unpavedAndNonzeroLayersKeepTheOriginalFloor() {
        for (var road : List.of(new Road(-48,8.5,64,8.5,"minor",true,false,false,0,0,0),
                new Road(-48,8.5,64,8.5,"minor",false,false,false,-1,0,0),
                new Road(-48,8.5,64,8.5,"primary",false,true,false,1,0,0))) {
            var route = near(V5,new Features(List.of(FLOOR),List.of(road)),8,8);
            assertSame(slice(FLOOR).state(81,1),route.state(81,1));
        }
    }

    @Test void aBridgeOverTheRoadKeepsItsExistingClearanceAndTheFacadeAboveIt() {
        var deck = new Road(8.5,-64,8.5,64,"primary",false,true,false,2,100,100);
        for (var roads : List.of(List.of(STREET,deck),List.of(deck,STREET))) {
            var cell = near(V5,new Features(List.of(FLOOR),roads),8,8);
            assertTrue(cell.state(80,1).is(GRAY_CONCRETE));
            for (int y=81; y<=84; y++) assertTrue(cell.state(y,1).isAir());
            assertNotSame(slice(FLOOR).state(81,1),slice(FLOOR).state(85,1));
            assertSame(slice(FLOOR).state(85,1),cell.state(85,1));
        }
    }

    @Test void wideLaneKeepsTheDryBankRepair() {
        var bank = new Plain() {
            public int land(int x, int z) { return x == 8 ? 78 : 80; }
            public int water(int x, int z) { return x == 8 && z == 11 ? 80 : Integer.MIN_VALUE; }
        };
        var wide = new Road(-48,1.5,64,1.5,"minor",false,false,false,0,0,0,
                new RoadInfo(0,false,false,4,16,0,"","","",true));
        var f = new Features(List.of(FLOOR),List.of(wide));
        var fix = CityGround.survey(0,0,1,bank,f).fix(136);
        assertEquals(Integer.MIN_VALUE,fix.water());
        assertEquals(80,fix.grade());
        var cell = near(bank,f,8,8);
        assertSame(fix.bare(78,1),cell.state(78,1));
        assertTrue(cell.state(80,1).is(GRAY_CONCRETE));
        opening(cell,80,4,slice(FLOOR));
    }

    private static final Plain DITCH = new Plain() {
        public int land(int x, int z) { return x == 8 ? 78 : 80; }
        public int water(int x, int z) { return x == 8 ? 80 : Integer.MIN_VALUE; }
    };

    @Test void reclaimedGroundUsesTheFinishedRoadGrade() {
        var part = floor(1,2,20);
        var f = new Features(List.of(part),List.of(STREET));
        var fix = CityGround.survey(0,0,1,DITCH,f).fix(136);
        assertEquals(80,fix.grade());
        var dry = near(DITCH,f,8,8);
        assertFalse(dry.state(78,1).isAir());
        assertTrue(dry.state(81,1).is(GRAY_CONCRETE));
        opening(dry,81,4,slice(part));
    }

    @Test void mappedWaterPiersAndShoreKeepTheirFloors() {
        for (int flag : new int[]{CityWaterfront.WATERWAY,CityWaterfront.PIER,CityWaterfront.PARKING}) {
            var map = CityWaterfront.raster(8,8,1,new int[]{flag});
            var mapped = new Features(List.of(FLOOR),List.of(STREET),map);
            assertSame(slice(FLOOR).state(81,1),near(V5,mapped,8,8).state(81,1));
            if (flag == CityWaterfront.WATERWAY) {
                var wet = near(DITCH,new Features(List.of(floor(1,2,20)),List.of(STREET),map),8,8);
                assertNull(wet.state(80,1));
                assertSame(slice(floor(1,2,20)).state(82,1),wet.state(82,1));
            }
        }
    }

    @Test void olderStylesCoarsePlansAndAlreadyClearFloorsStayIntact() {
        var old = new Plain() { public boolean overtureCities() { return false; } };
        var road = new Road(-48,8.5,64,8.5,"secondary",false,false,false,0,0,0);
        for (var t : List.of(old,V5)) for (int step : new int[]{1,2,4,8}) {
            var b = t == V5 && step == 1 ? floor(1,6,20) : FLOOR;
            var part = new CityBuilding(b,42,t);
            var f = new Features(List.of(b),List.of(road));
            var cell = CityPlan.build(8-step/2,8-step/2,step,t,f,k -> part).cells[0];
            var original = part.sample(8.5,8.5,step);
            for (int y=81; y<original.bottom(); y++) assertTrue(cell.state(y,step).isAir());
            for (int y=original.bottom(); y<=original.roof(); y++) assertSame(original.state(y,step),cell.state(y,step));
        }
    }
}
