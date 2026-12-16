package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.minecraft.cubic.earth.CityLowRise.Kind;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityBuildingStyleTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private static final class Street implements CityPlan.Terrain {
        int survey, queries;
        CityTowers towers;
        public CityTowers.Member tower(Building b) { return towers == null ? null : towers.member(b); }
        List<Building> neighbors = List.of();
        public int land(int x, int z) { return 64; }
        public int water(int x, int z) { return -100; }
        public double latitude(int x, int z) { return 48; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean urbanCities() { return true; }
        public int surveyedHeight(Building b) { return survey; }
        public CitySource.Features surroundings(int x, int z, int width) {
            queries++;
            return new CitySource.Features(neighbors, List.of(
                    new CitySource.Road(-50,-6,50,-6,"residential",false,false,false,0,0,0)));
        }
    }

    private final Street street = new Street();
    private static double[] box(int width, int depth) {
        return new double[]{0,0,width,0,width,depth,0,depth};
    }
    private static BuildingDetails details(String kind, String subtype, int height, int floors, String shape, int rise) {
        return new BuildingDetails("id","",false,kind,subtype,height,floors,"","brick",shape,"","slate",rise,List.of());
    }
    private static Building lot(int height, BuildingDetails d, double[]... rings) {
        return new Building(1,List.of(rings),height,0,"",null,new BuildingShape(1,false,true,null,d));
    }
    private CityBuilding building(Building b) { return new CityBuilding(b,1234,street); }
    private Kind kind(BuildingDetails d) { return CityLowRise.prepare(lot(5,d,box(5,7)),1234,street).kind; }
    private static Block roof(CityBuilding.Slice s) { return s.state(s.roof(),1).getBlock(); }

    @Test void onlyAnUnsurveyedNominalLotCanTakeAMeasurementOrFloorEstimate() {
        var d=details("house","residential",10,2,"gabled",2);
        var ring=box(10,16);
        assertEquals(10,building(lot(5,d,ring)).height);
        assertEquals(5,building(lot(5,details("house","",5,1,"flat",0),ring)).height);
        assertEquals(8,building(lot(5,details("house","",9999,2,"gabled",2),ring)).height);
        assertEquals(6,building(lot(5,details("house","",0,Integer.MAX_VALUE,"",0),ring)).height);
        street.survey=7;
        assertEquals(7,building(lot(5,d,ring)).height);
        assertEquals(9,building(lot(9,d,ring)).height);
        var raised = building(new Building(2,List.of(ring),5,3,"",null,lot(5,d,ring).shape()));
        assertEquals(67,raised.bottom);
        assertEquals(69,raised.top);
    }

    @Test void inheritedPaintAndRoofDoNotTransferParentMeasurementsToParts() {
        for(boolean parent : new boolean[]{true,false}) {
            var d=new BuildingDetails("id",parent ? "" : "parent",parent,"house","",21,5,
                    "#a24e4f","metal","gabled","","roof_tiles",2,List.of());
            Building f=lot(5,d,box(10,12));
            var b=building(f);
            assertEquals(6,b.height);
            assertTrue(b.sample(.5,.5,1).state(65,1).is(PINK_TERRACOTTA));
            assertSame(BRICKS,roof(b.sample(4.5,5.5,1)));
            Building colored = new Building(2,f.rings(),9,0,"red",null,f.shape());
            assertTrue(building(colored).sample(.5,.5,1).state(65,1).is(BRICKS));
        }
    }

    @Test void purposeAndEffectiveHeightOutweighTinyAreaAndCommercialDoesNotImplyRetail() {
        assertEquals(Kind.HOME,kind(details("detached","residential",0,0,"",0)));
        assertEquals(Kind.ROW,kind(details("semidetached_house","residential",0,0,"",0)));
        assertEquals(Kind.ROW,kind(details("terrace","",0,0,"",0)));
        assertEquals(Kind.HOME,kind(details("","residential",0,0,"",0)));
        assertEquals(Kind.BLOCK,kind(details("apartments","residential",20,6,"",0)));
        assertEquals(Kind.BLOCK,kind(details("","residential",20,6,"",0)));
        assertEquals(Kind.BLOCK,kind(details("","",20,0,"",0)));
        assertEquals(Kind.OUTBUILDING,kind(details("","outbuilding",0,0,"",0)));
        assertEquals(Kind.SHOP,kind(details("retail","commercial",0,0,"",0)));
        assertEquals(Kind.BLOCK,kind(details("office","commercial",0,0,"",0)));
        assertEquals(Kind.BLOCK,kind(details("","commercial",0,0,"",0)));
    }

    @Test void threeMetreThresholdIsSupportedAndWalkableAtTheDoorAndJustInside() {
        for(String use : List.of("house","garage","shed")) {
            var b=building(lot(5,details(use,"",3,1,"hipped",3),box(12,16)));
            assertEquals(67,b.top);
            int doors=0;
            for(double x=.5;x<12;x++) {
                var s=b.sample(x,.5,1);
                if(!s.entry()) continue;
                doors++;
                for(double z : new double[]{.5,1.5,2.5}) {
                    var passage=b.sample(x,z,1);
                    assertFalse(passage.state(64,1).isAir());
                    assertTrue(passage.state(65,1).isAir());
                    assertTrue(passage.state(66,1).isAir());
                    assertFalse(passage.state(67,1).isAir());
                }
            }
            assertEquals(use.equals("garage") ? 4 : 2,doors);
        }
    }

    @Test void mappedRoofPlanesReachTheMeasuredTopAndStayInsideTheFootprintAtAllLevels() {
        for(String shape : List.of("flat","gabled","hipped","skillion")) {
            var b=building(lot(5,details("house","",10,2,shape,3),box(10,16)));
            assertEquals(74,b.top);
            for(int step : new int[]{1,2,4,8}) {
                assertNull(b.sample(-.5,.5,step));
                assertNull(b.sample(10.5,12.5,step));
                var center=b.sample(4.5,8.5,step);
                assertEquals(shape.equals("flat") ? 74 : 71,center.eave());
                int left=b.sample(.5,8.5,step).roof(), right=b.sample(9.5,8.5,step).roof();
                if(shape.equals("skillion")) {
                    assertEquals(71,Math.min(left,right)); assertEquals(74,Math.max(left,right));
                    assertTrue(center.roof()>71 && center.roof()<74);
                } else if(shape.equals("flat")) {
                    assertEquals(74,left); assertEquals(left,right);
                } else {
                    assertEquals(71,left); assertEquals(left,right);
                    assertEquals(74,center.roof());
                    assertEquals(shape.equals("gabled") ? 74 : 71,b.sample(4.5,.5,step).roof());
                    assertSame(DEEPSLATE_TILES,roof(center));
                }
            }
        }
        assertEquals(4,street.queries);
    }

    @Test void floorsStayVisibleAndSharedWallsAndCourtyardsStayClosedToEntries() {
        var d=details("apartments","residential",20,6,"gabled",5);
        street.neighbors=List.of(new Building(2,List.of(new double[]{-5,0,0,0,0,16,-5,16}),20,0,""));
        var b=building(lot(5,d,box(10,16)));
        var party=b.sample(.5,7.5,1);
        assertFalse(party.entry());
        for(int y=65;y<party.eave();y++) assertTrue(party.state(y,1).is(BRICKS));
        var open=b.sample(9.5,5.5,1);
        assertEquals(82,open.eave());
        for(int floor=0;floor<6;floor++) assertTrue(open.state(66+floor*3,1).is(LIGHT_GRAY_STAINED_GLASS));
        var court=building(lot(5,d,box(16,16),new double[]{5,5,11,5,11,11,5,11}));
        assertNull(court.sample(8.5,8.5,1));
        assertFalse(court.sample(4.5,8.5,1).entry());
        assertEquals(court.top,court.sample(4.5,8.5,1).eave());
    }

    @Test void mappedGlassUsesAnOpaqueDistantProxyAndRoofColorWinsOverMaterial() {
        var d=new BuildingDetails("id","",false,"retail","commercial",8,2,"","glass","flat",
                "#35303a","metal",0,List.of());
        var b=building(lot(5,d,box(12,16)));
        assertTrue(b.sample(.5,.5,1).state(65,1).is(LIGHT_BLUE_STAINED_GLASS));
        assertTrue(b.sample(.5,.5,4).state(65,4).is(CLAY));
        assertSame(POLISHED_BLACKSTONE,roof(b.sample(5.5,5.5,1)));
        var metal=new BuildingDetails("id","",false,"garage","",5,1,"","stone","skillion","","metal",2,List.of());
        assertSame(IRON_BLOCK,roof(building(lot(5,metal,box(8,10))).sample(3.5,4.5,1)));
    }

    @Test void groupedPartsShareTheMappedFinishButKeepTheirOwnRooflines() {
        var d=new BuildingDetails("west","parent",false,"","",31,5,"","brick","hipped","","metal",3,List.of());
        var west=lot(90,d,box(24,24));
        var other=new BuildingDetails("east","parent",false,"","",31,5,"","", "", "", "",0,List.of());
        var east=new Building(2,List.of(new double[]{24,0,48,0,48,24,24,24}),120,0,"black",null,
                new BuildingShape(2,false,true,null,other));
        street.towers=new CityTowers((x,z,width) -> List.of(west,east));
        var left=building(west);
        var right=building(east);
        assertEquals(154,left.top);
        assertEquals(184,right.top);
        boolean black=false;
        for(double x=.5;x<24;x++) {
            var a=left.sample(x,.5,1);
            var b=right.sample(x+24,.5,1);
            assertEquals(left.top,a.eave());
            for(int y=70;y<90;y++) {
                black |= a.state(y,1).is(POLISHED_BLACKSTONE);
                assertFalse(a.state(y,1).is(BRICKS));
                assertFalse(b.state(y,1).is(BRICKS));
            }
        }
        assertTrue(black);
    }

    @Test void bareMatchesAndUnsupportedShapesKeepTheOriginalBuilding() {
        var bare=new BuildingDetails("id","",false,"","",0,0,"","","pyramidal","","",0,List.of());
        for(int height : new int[]{5,9,20,120}) {
            var before=building(lot(height,null,box(10,16)));
            var after=building(lot(height,bare,box(10,16)));
            assertNull(after.pyramid);
            assertEquals(before.height,after.height);
            for(double x=.5;x<10;x++) for(double z=.5;z<16;z++) {
                var a=before.sample(x,z,1); var b=after.sample(x,z,1);
                assertEquals(a.roof(),b.roof());
                for(int y=a.bottom();y<=a.roof();y++) assertSame(a.state(y,1),b.state(y,1));
            }
        }
    }
}
