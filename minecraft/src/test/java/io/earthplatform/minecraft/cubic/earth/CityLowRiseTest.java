package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityLowRiseTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private static final class Terrain implements CityPlan.Terrain {
        final CitySource.Features context;
        boolean urban=true, warm=true;
        int survey, typical=9, queries;
        int queryX,queryZ,queryWidth;
        Terrain(List<Building> buildings,List<Road> roads) { context=new CitySource.Features(buildings,roads); }
        @Override public int land(int x,int z) { return 64; }
        @Override public int water(int x,int z) { return -100; }
        @Override public double latitude(int x,int z) { return warm?27:49; }
        @Override public int realm(int x,int z) { return Ecoregions.PALEARCTIC; }
        @Override public double scale(int x,int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean urbanCities() { return urban; }
        @Override public boolean warmCoast(int x,int z) { return warm; }
        @Override public int typicalHeight(int x,int z) { return typical; }
        @Override public int surveyedHeight(Building b) { return survey; }
        @Override public CitySource.Features surroundings(int x,int z,int width) {
            queries++;queryX=x;queryZ=z;queryWidth=width;return context;
        }
    }
    private static Building box(long id,double x,double z,double w,double d,int height) {
        return new Building(id,List.of(new double[]{x,z,x+w,z,x+w,z+d,x,z+d}),height,0,"");
    }
    private static Road road(double x,double z,double ex,double ez) {
        return new Road(x,z,ex,ez,"residential",false,false,false,0,0,0);
    }
    private static Terrain terrain(Building building,Road road) { return new Terrain(List.of(building),List.of(road)); }
    private static boolean glass(Block block) { return block==Blocks.LIGHT_GRAY_STAINED_GLASS; }

    @Test void shorterFacadeFacesItsStreetAndDoorHasFrameThresholdAndHeadroom() {
        Building f=box(1,0,0,8,20,9);
        Terrain t=terrain(f,road(-30,-6,30,-6));
        CityBuilding b=new CityBuilding(f,1234,t);
        boolean door=false,window=false;
        for(double x=.5;x<8;x++) {
            var s=b.sample(x,.5,1);
            if(s.entry()) {
                door=true;
                assertTrue(s.state(65,1).isAir());assertTrue(s.state(66,1).isAir());
                assertFalse(s.state(64,1).isAir(),"supported threshold");
                assertFalse(s.state(67,1).isAir(),"lintel");
                var back=b.sample(x,19.5,1);
                assertFalse(back.entry());assertFalse(back.state(65,1).isAir());
            }
            window|=glass(s.state(66,1).getBlock());
        }
        assertTrue(door);assertTrue(window,"narrow frontage retains a window beside the entrance");
        for(double z=1.5;z<19;z++) {
            assertFalse(b.sample(.5,z,1).entry());assertFalse(b.sample(7.5,z,1).entry());
        }
        assertEquals(1,t.queries,"no per-column context query");
        assertEquals(-192,t.queryX);assertEquals(-192,t.queryZ);assertEquals(512,t.queryWidth);
    }

    @Test void longSideStillWinsWhenItActuallyFacesStreet() {
        Building f=box(2,0,0,8,20,9);
        CityBuilding b=new CityBuilding(f,1234,terrain(f,road(-6,-30,-6,40)));
        assertTrue(b.sample(.5,9.5,1).entry());
        for(double x=.5;x<8;x++) assertFalse(b.sample(x,.5,1).entry());
    }

    @Test void diagonalStreetAndCanonicalRingOrderingGiveSameDoorAndRoof() {
        double q=Math.sqrt(.5);
        Building original=box(5,0,0,8,20,9);
        double[] a=original.rings().getFirst(),rotated=new double[a.length];
        for(int i=0;i<a.length;i+=2) { rotated[i]=(a[i]-a[i+1])*q;rotated[i+1]=(a[i]+a[i+1])*q; }
        Building f=new Building(5,List.of(rotated),9,0,"");
        double[] reverse=new double[rotated.length];
        for(int i=0;i<4;i++) { int j=(2-i+4)%4;reverse[i*2]=rotated[j*2];reverse[i*2+1]=rotated[j*2+1]; }
        Building other=new Building(5,List.of(reverse),9,0,"");
        Road street=road((-30+6)*q,(-30-6)*q,(30+6)*q,(30-6)*q);
        Terrain t=terrain(f,street),u=terrain(other,street);
        CityBuilding b=new CityBuilding(f,1234,t),c=new CityBuilding(other,1234,u);
        boolean door=false;
        for(double x=b.minX+.5;x<b.maxX;x++) for(double z=b.minZ+.5;z<b.maxZ;z++) {
            var s=b.sample(x,z,1);var r=c.sample(x,z,1);
            assertEquals(s==null,r==null);if(s==null)continue;
            assertEquals(s.entry(),r.entry());assertEquals(s.roof(),r.roof());
            for(int y=s.bottom();y<=s.roof();y++) assertSame(s.state(y,1),r.state(y,1));
            if(s.entry()) {door=true;assertTrue(s.state(65,1).isAir());assertTrue(s.state(66,1).isAir());}
        }
        assertTrue(door);
    }

    @Test void attachedRowsHaveSolidPartyWallsAndStreetFacingWindowAndDoor() {
        Building row=box(10,0,0,6,20,9),left=box(11,-6,0,6,20,9),right=box(12,6,0,6,20,9);
        Terrain t=new Terrain(List.of(right,row,left),List.of(road(-40,-6,40,-6)));
        assertEquals(CityLowRise.Kind.ROW,CityLowRise.prepare(row,1234,t).kind);
        CityBuilding b=new CityBuilding(row,1234,t);
        boolean door=false,window=false;
        for(double x=.5;x<6;x++) { var s=b.sample(x,.5,1);door|=s.entry();window|=glass(s.state(66,1).getBlock()); }
        assertTrue(door);assertTrue(window,"a six metre row has a distinct entrance and window");
        for(double z=1.5;z<18;z++) for(double x:new double[]{.5,5.5}) {
            var s=b.sample(x,z,1);assertFalse(s.entry());
            for(int y=65;y<72;y++) {assertFalse(s.state(y,1).isAir());assertFalse(glass(s.state(y,1).getBlock()));}
        }
        assertEquals(b.top,b.sample(2.5,.5,1).roof(),"row cornice is flat rather than a miniature pyramid");
    }

    @Test void interveningBuildingRejectsStreetRatherThanOpeningIntoIt() {
        Building f=box(20,0,0,8,20,9),blocker=box(21,0,-8,8,8,8);
        Terrain t=new Terrain(List.of(f,blocker),List.of(road(-30,-12,30,-12),road(-30,26,30,26)));
        CityBuilding b=new CityBuilding(f,1234,t);
        boolean rear=false;
        for(double x=.5;x<8;x++) { assertFalse(b.sample(x,.5,1).entry());rear|=b.sample(x,19.5,1).entry(); }
        assertTrue(rear);
    }

    @Test void shopNeedsDenseStreetEvidenceAndGetsMasonrySeparatedDisplayBays() {
        Building f=box(30,0,0,24,10,5);
        List<Building> district=new ArrayList<>();district.add(f);
        for(int i=0;i<6;i++) district.add(box(31+i,-24+i*10,20,7,8,8));
        Terrain t=new Terrain(district,List.of(road(-50,-7,50,-7)));
        assertEquals(CityLowRise.Kind.SHOP,CityLowRise.prepare(f,1234,t).kind);
        assertEquals(CityLowRise.Kind.HOME,CityLowRise.prepare(f,1234,terrain(f,t.context.roads().getFirst())).kind,
                "a wide isolated villa is not inferred to be a shop");
        CityBuilding b=new CityBuilding(f,1234,t);
        int glass=0,masonry=0,doors=0;
        for(double x=.5;x<24;x++) {
            var s=b.sample(x,.5,1);if(s.entry())doors++;
            if(glass(s.state(66,1).getBlock())) glass++;else if(!s.state(66,1).isAir())masonry++;
            assertFalse(glass(s.state(65,1).getBlock()),"sills prevent windows at floor level");
        }
        assertTrue(glass>=4);assertTrue(masonry>=6);assertTrue(doors>0 && doors<=2);
    }

    @Test void tinyLotsDoNotGrowNominalAtticsAndSurveyedHeightsStillWin() {
        Building tiny=box(40,0,0,4,6,5),home=box(41,20,0,10,12,5);
        Terrain t=new Terrain(List.of(tiny,home),List.of(road(-30,-7,60,-7)));t.typical=60;
        assertEquals(CityLowRise.Kind.OUTBUILDING,CityLowRise.prepare(tiny,1234,t).kind);
        assertEquals(4,new CityBuilding(tiny,1234,t).height);
        CityBuilding b=new CityBuilding(home,1234,t);assertEquals(6,b.height);
        for(double x=20.5;x<30;x++) for(double z=.5;z<12;z++) assertTrue(b.sample(x,z,1).eave()-64>=4);
        t.survey=17;assertEquals(17,new CityBuilding(home,1234,t).height);
        Building explicit=box(42,0,0,8,10,11);assertEquals(11,new CityBuilding(explicit,1234,t).height);
    }

    @Test void roofIsOneContinuousRidgeWithSameSilhouetteAtEveryVoxelLevel() {
        Building f=box(50,0,0,10,16,9);
        Terrain t=terrain(f,road(-30,-7,30,-7));t.warm=false;
        CityBuilding b=new CityBuilding(f,1234,t);
        int high=Integer.MIN_VALUE;
        for(double x=.5;x<10;x++) {
            var a=b.sample(x,4.5,1);var c=b.sample(x,11.5,1);
            assertEquals(a.roof(),c.roof(),"gable does not shrink at both ends like a wedding cake");
            high=Math.max(high,a.roof());
            for(int voxel:new int[]{2,4,8}) {
                var far=b.sample(x,4.5,voxel);assertEquals(a.roof(),far.roof());assertEquals(a.eave(),far.eave());
                for(int y=b.bottom+1;y<=far.roof();y++) assertFalse(far.state(y,voxel).isAir());
            }
        }
        assertEquals(b.top,high);
    }

    @Test void courtyardConcavityFootprintsAndMappedColourArePreserved() {
        Building f=new Building(60,List.of(new double[]{0,0,20,0,20,20,0,20},new double[]{6,6,14,6,14,14,6,14}),9,0,"red");
        Terrain t=terrain(f,road(-30,-6,40,-6));CityBuilding b=new CityBuilding(f,1234,t);
        assertNull(b.sample(10.5,10.5,1));assertNull(b.sample(-.5,2.5,1));
        for(int voxel:new int[]{1,2,4,8}) {
            var courtyard=b.sample(5.5,10.5,voxel);assertFalse(courtyard.entry());
            var corner=b.sample(.5,.5,voxel);assertTrue(corner.state(65,voxel).is(Blocks.BRICKS));
            assertEquals(b.top,b.sample(.5,10.5,voxel).roof());
        }
        Building wing=new Building(61,List.of(new double[]{0,0,12,0,12,6,6,6,6,12,0,12}),9,0,"");
        b=new CityBuilding(wing,1234,terrain(wing,t.context.roads().getFirst()));
        assertNull(b.sample(8.5,8.5,1));assertEquals(b.top,b.sample(.5,4.5,1).eave(),"no bounding-box pitch over an L plan");
    }

    @Test void evidenceOrderAndSamplingOrderDoNotChangeArchitectureOrQueryAgain() {
        Building f=box(70,-9,-4,8,20,9);
        List<Building> neighbors=List.of(f,box(71,-17,-4,8,20,9),box(72,-1,-4,8,20,9));
        List<Road> roads=List.of(road(-50,-10,50,-10),road(-50,26,50,26));
        Terrain a=new Terrain(neighbors,roads);
        List<Building> reversed=new ArrayList<>(neighbors);Collections.reverse(reversed);
        List<Road> reversedRoads=new ArrayList<>(roads);Collections.reverse(reversedRoads);
        Terrain c=new Terrain(reversed,reversedRoads);
        CityBuilding b=new CityBuilding(f,1234,a),d=new CityBuilding(f,1234,c);
        for(double z=15.5;z>-4;z--) for(double x=-8.5;x<-1;x++) for(int voxel:new int[]{8,1,4,2}) {
            var p=b.sample(x,z,voxel);var q=d.sample(x,z,voxel);assertEquals(p.roof(),q.roof());
            for(int y=p.bottom();y<=p.roof();y++) assertSame(p.state(y,voxel),q.state(y,voxel));
        }
        assertEquals(1,a.queries);assertEquals(1,c.queries);
        assertEquals(-320,a.queryX);assertEquals(-192,a.queryZ);
    }

    @Test void v1ThroughV3TowersAndMappedPartsStayOnExistingArchitecturePath() {
        Building house=box(80,0,0,8,12,9),tower=box(81,0,0,8,12,90);
        Terrain t=terrain(house,road(-30,-6,40,-6));t.urban=false;
        assertNull(CityLowRise.prepare(house,1234,t));assertEquals(0,t.queries);
        t.urban=true;
        assertNull(CityLowRise.prepare(tower,1234,t));
        Building raised=new Building(82,house.rings(),15,9,"red");assertNull(CityLowRise.prepare(raised,1234,t));
        Building part=new Building(83,house.rings(),6,0,"red",tower);assertNull(CityLowRise.prepare(part,1234,t));
        assertEquals(0,t.queries);
        t.urban=false;CityBuilding old=new CityBuilding(tower,1234,t);
        t.urban=true;CityBuilding next=new CityBuilding(tower,1234,t);
        for(double x=.5;x<8;x++) for(double z=.5;z<12;z++) for(int voxel:new int[]{1,2,4,8}) {
            var p=old.sample(x,z,voxel);var q=next.sample(x,z,voxel);assertEquals(p.roof(),q.roof());
            for(int y=p.bottom();y<=p.roof();y++) assertSame(p.state(y,voxel),q.state(y,voxel));
        }
    }
}
