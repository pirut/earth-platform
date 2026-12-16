package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        boolean urban=true, warm=true, overture;
        int survey, typical=9, queries, realm=Ecoregions.PALEARCTIC;
        int queryX,queryZ,queryWidth;
        Terrain(List<Building> buildings,List<Road> roads) { context=new CitySource.Features(buildings,roads); }
        @Override public int land(int x,int z) { return 64; }
        @Override public int water(int x,int z) { return -100; }
        @Override public double latitude(int x,int z) { return warm?27:49; }
        @Override public int realm(int x,int z) { return realm; }
        @Override public double scale(int x,int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean urbanCities() { return urban; }
        @Override public boolean overtureCities() { return overture; }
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
    private static boolean glass(Block block) {
        return block==Blocks.LIGHT_GRAY_STAINED_GLASS || block==Blocks.GRAY_STAINED_GLASS;
    }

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


    private static Block wall(CityBuilding b,double x,double z) { return b.sample(x,z,1).state(b.bottom+1,1).getBlock(); }

    @Test void rowRoofsKeepDarkSeamsAtPartyWallsAndOneBlockOfMutedCopingOnlyOnExposedEdges() {
        Building row=box(10,0,0,6,20,9),left=box(11,-6,0,6,20,9),right=box(12,6,0,6,20,9);
        Terrain t=new Terrain(List.of(right,row,left),List.of(road(-40,-6,40,-6)));t.warm=false;
        CityBuilding b=new CityBuilding(row,1234,t);
        var seam=b.sample(.5,10.5,1);
        assertEquals(b.top-1,seam.roof(),"a shared wall is flush with the roof, not ringed");
        assertTrue(seam.state(seam.roof(),1).is(Blocks.COBBLED_DEEPSLATE),"dark join between neighbouring roofs");
        var edge=b.sample(2.5,.5,1);
        assertEquals(b.top,edge.roof(),"exposed edge keeps a low parapet");
        Block coping=edge.state(edge.roof(),1).getBlock();
        assertNotEquals(Blocks.SMOOTH_STONE,coping,"coping is muted stone, not a white ring");
        assertNotEquals(Blocks.COBBLED_DEEPSLATE,coping);
        var field=b.sample(2.5,1.5,1);
        assertEquals(b.top-1,field.roof(),"the parapet is a single block thick");
        assertNotEquals(coping,field.state(field.roof(),1).getBlock());
        assertNotEquals(Blocks.COBBLED_DEEPSLATE,field.state(field.roof(),1).getBlock());
        assertNotEquals(Blocks.GRAY_TERRACOTTA,field.state(field.roof(),1).getBlock(),"no solid brown roof");
    }

    @Test void upperStoreysWindowStraightAboveTheDoorAndWindowsAreTwoBlocksTall() {
        Building row=box(13,0,0,6,20,9),left=box(14,-6,0,6,20,9),right=box(15,6,0,6,20,9);
        Terrain t=new Terrain(List.of(left,row,right),List.of(road(-40,-6,40,-6)));
        assertEquals(CityLowRise.Kind.ROW,CityLowRise.prepare(row,1234,t).kind);
        CityBuilding b=new CityBuilding(row,1234,t);
        int doors=0;
        for(double x=.5;x<6;x++) {
            var s=b.sample(x,.5,1);
            if(s.entry()) {
                doors++;
                assertTrue(s.state(b.bottom+1,1).isAir());assertTrue(s.state(b.bottom+2,1).isAir());
                assertTrue(glass(s.state(b.bottom+6,1).getBlock()),"first floor window over the entrance");
                assertTrue(glass(s.state(b.bottom+7,1).getBlock()));
            }
        }
        assertEquals(1,doors);
        int tall=0;
        for(double x=.5;x<6;x++) {
            var s=b.sample(x,.5,1);
            if(glass(s.state(b.bottom+2,1).getBlock()) && glass(s.state(b.bottom+3,1).getBlock())) tall++;
        }
        assertTrue(tall>=1,"ground floor window beside the door is two blocks tall");
    }

    @Test void shortCollinearSurveySegmentsStillMakeOneRegularFacade() {
        double c=Math.cos(Math.toRadians(30)),s=Math.sin(Math.toRadians(30));
        // 16 x 10 lot, street on its first long face. The other two faces are optionally surveyed
        // as many 2 metre pieces, as mapped buildings often are.
        double[] plain={0,0,16,0,16,10,0,10},chain=new double[2*(2+1+8+1+5)];
        int n=0;
        double[][] corners={{0,0},{16,0},{16,10},{0,10}};
        for(int i=0;i<4;i++) {
            double[] a=corners[i],e=corners[(i+1)%4];
            int pieces=i>=2 ? (int)Math.round(Math.hypot(e[0]-a[0],e[1]-a[1])/2) : 1;
            for(int k=0;k<pieces;k++) { chain[n++]=a[0]+(e[0]-a[0])*k/pieces;chain[n++]=a[1]+(e[1]-a[1])*k/pieces; }
        }
        double[] rotatedPlain=rotate(plain,c,s),rotatedChain=rotate(java.util.Arrays.copyOf(chain,n),c,s);
        double[] end=rotate(new double[]{-30,-8,40,-8},c,s);
        Road street=road(end[0],end[1],end[2],end[3]);
        Building a=new Building(90,List.of(rotatedPlain),9,0,""),b=new Building(90,List.of(rotatedChain),9,0,"");
        CityBuilding whole=new CityBuilding(a,1234,terrain(a,street)),pieces=new CityBuilding(b,1234,terrain(b,street));
        int glass=0;
        for(double x=whole.minX+.5;x<whole.maxX;x++) for(double z=whole.minZ+.5;z<whole.maxZ;z++) {
            var p=whole.sample(x,z,1);var q=pieces.sample(x,z,1);
            assertEquals(p==null,q==null);if(p==null)continue;
            assertEquals(p.roof(),q.roof());
            for(int y=p.bottom()+1;y<=p.roof();y++) {
                assertSame(p.state(y,1),q.state(y,1),"surveying a wall as short pieces never changes it");
                if(glass(q.state(y,1).getBlock())) glass++;
            }
        }
        assertTrue(glass>=24,"every face is glazed, including the oblique long ones: "+glass);
        double[] shifted=new double[rotatedChain.length],reversed=new double[rotatedChain.length];
        int m=rotatedChain.length/2;
        for(int i=0;i<m;i++) { int j=(i+3)%m;shifted[2*i]=rotatedChain[2*j];shifted[2*i+1]=rotatedChain[2*j+1];
            j=m-1-i;reversed[2*i]=rotatedChain[2*j];reversed[2*i+1]=rotatedChain[2*j+1]; }
        for(double[] ring:List.of(shifted,reversed)) {
            Building o=new Building(90,List.of(ring),9,0,"");
            CityBuilding other=new CityBuilding(o,1234,terrain(o,street));
            for(double x=whole.minX+.5;x<whole.maxX;x++) for(double z=whole.minZ+.5;z<whole.maxZ;z++) {
                var p=pieces.sample(x,z,1);var q=other.sample(x,z,1);
                assertEquals(p==null,q==null);if(p==null)continue;
                for(int y=p.bottom();y<=p.roof();y++) assertSame(p.state(y,1),q.state(y,1));
            }
        }
    }
    private static double[] rotate(double[] ring,double c,double s) {
        double[] r=new double[ring.length];
        for(int i=0;i<ring.length;i+=2) { r[i]=ring[i]*c-ring[i+1]*s+20;r[i+1]=ring[i]*s+ring[i+1]*c+20; }
        return r;
    }

    @Test void aNeighbourThatOnlyPartlyTouchesAWallLeavesTheRestOpen() {
        Building house=box(95,0,0,10,12,9),neighbour=box(96,10.3,-6,8,13,9);
        Terrain t=new Terrain(List.of(house,neighbour),List.of(road(-30,-6,40,-6)));
        CityBuilding b=new CityBuilding(house,1234,t);
        for(int y=b.bottom+1;y<b.bottom+8;y++) {
            assertFalse(b.sample(9.5,3.5,1).state(y,1).isAir());assertFalse(glass(b.sample(9.5,3.5,1).state(y,1).getBlock()),
                    "the stretch that abuts the neighbour stays solid");
        }
        boolean open=false;
        for(double z=7.5;z<12;z++) for(int y=b.bottom+1;y<b.bottom+9;y++) open|=glass(b.sample(9.5,z,1).state(y,1).getBlock());
        assertTrue(open,"the free end of the wall has windows");
    }

    @Test void mappedWallsKeepTheirColourAcrossSeedsAndLots() {
        var colours=Map.of("#35303a",Blocks.POLISHED_BLACKSTONE,"#ece6df",Blocks.SMOOTH_QUARTZ,
                "#a24e4f",Blocks.PINK_TERRACOTTA,"red",Blocks.BRICKS,"brick",Blocks.BRICKS);
        for(int seed:new int[]{1,1234}) for(int id=1;id<=12;id++) {
            Building lot=box(id,0,0,9,9,5);
            Road street=road(-30,-8,30,-8);
            for(var colour:colours.entrySet()) {
                Building f=new Building(id,lot.rings(),5,0,colour.getKey());
                assertSame(colour.getValue(),wall(new CityBuilding(f,seed,terrain(f,street)),.5,.5),colour.getKey());
            }
            Building invalid=new Building(id,lot.rings(),5,0,"#xyz");
            assertSame(wall(new CityBuilding(lot,seed,terrain(lot,street)),.5,.5),
                    wall(new CityBuilding(invalid,seed,terrain(invalid,street)),.5,.5));
        }
    }

    @Test void untaggedLotsShareANeighbourhoodPaletteAndVaryTheirRoofs() {
        for(boolean warm:new boolean[]{true,false}) {
            List<Building> lots=new ArrayList<>();
            for(int i=0;i<40;i++) lots.add(box(200+i,(i%8)*14,(i/8)*14,9,9,5));
            Terrain t=new Terrain(lots,List.of(road(-30,-8,130,-8)));t.warm=warm;
            Map<Block,Integer> walls=new HashMap<>();
            Set<Block> roofs=new HashSet<>();
            int pitched=0;
            for(Building lot:lots) {
                CityBuilding b=new CityBuilding(lot,1234,t);
                var s=b.sample(lot.rings().getFirst()[0]+.5,lot.rings().getFirst()[1]+.5,1);
                walls.merge(s.state(b.bottom+1,1).getBlock(),1,Integer::sum);
                var ridge=b.sample(lot.rings().getFirst()[0]+4.5,lot.rings().getFirst()[1]+4.5,1);
                if(ridge.eave()<b.top) pitched++;
                roofs.add(ridge.state(ridge.roof(),1).getBlock());
            }
            assertFalse(walls.containsKey(Blocks.STRIPPED_SPRUCE_WOOD));
            assertFalse(walls.containsKey(Blocks.PINK_TERRACOTTA));
            assertTrue(walls.size()>=2 && walls.size()<=3,"a family of 2 or 3 materials: "+walls);
            assertTrue(walls.values().stream().mapToInt(Integer::intValue).max().orElse(0)>=14,"one dominant: "+walls);
            assertTrue(roofs.size()>=3,"roofs vary lot to lot: "+roofs);
            if(warm) assertTrue(pitched>=8 && pitched<=34,"both flat and pitched houses: "+pitched);
        }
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

    private static Building pier(long id,int x,int height,String kind,String wall,String roof) {
        var details=new BuildingDetails("part-"+id,"parent",false,kind,null,height,0,
                wall,null,null,roof,null,0,List.of());
        return new Building(id,box(id,x,0,5,7,height).rings(),height,0,"",null,
                new CitySource.BuildingShape(id,false,true,null,details));
    }

    @Test void tallLotsUseMeasuredHeightEvenWithoutStyle() {
        Building part=pier(1,0,18,null,null,null);
        Terrain t=new Terrain(List.of(),List.of());
        t.warm=false;
        assertSame(CityBuildingStyle.NONE,CityBuildingStyle.resolve(part));
        assertEquals(CityLowRise.Kind.OUTBUILDING,CityLowRise.prepare(part,1,t).kind);
        t.overture=true;
        assertEquals(CityLowRise.Kind.BLOCK,CityLowRise.prepare(part,1,t).kind);
        assertEquals(CityLowRise.Kind.BLOCK,CityLowRise.prepare(box(2,0,0,3,20,12),1,t).kind);
        assertEquals(CityLowRise.Kind.BLOCK,CityLowRise.prepare(box(3,0,0,8,10,18),1,t).kind);
        assertEquals(CityLowRise.Kind.ROW,CityLowRise.prepare(pier(4,0,12,"townhouse",null,null),1,t).kind);
        assertEquals(CityLowRise.Kind.OUTBUILDING,CityLowRise.prepare(box(5,0,0,5,7,4),1,t).kind);
        assertEquals(CityLowRise.Kind.HOME,CityLowRise.prepare(box(6,0,0,8,10,9),1,t).kind);
        t.survey=12;
        CityBuilding surveyed=new CityBuilding(box(7,0,0,5,7,5),1,t);
        assertEquals(12,surveyed.height);
        assertEquals(surveyed.top,surveyed.sample(.5,.5,1).eave());
        assertFalse(surveyed.sample(.5,3.5,1).entry());
    }

    @Test void siblingPiersShareDefaultsAcrossDistrictsButKeepMappedColours() {
        Terrain t=new Terrain(List.of(),List.of());
        t.overture=true;
        t.warm=false;
        CityBuilding a=new CityBuilding(pier(1,120,18,null,null,null),1,t);
        CityBuilding b=new CityBuilding(pier(2,130,18,null,null,null),1,t);
        assertEquals(18,a.height);
        for(double x=.5;x<5;x++) for(double z=.5;z<7;z++) {
            var p=a.sample(120+x,z,1);
            var q=b.sample(130+x,z,1);
            assertFalse(p.entry());
            assertFalse(q.entry());
            assertEquals(a.top,p.eave());
            assertEquals(p.roof(),q.roof());
            for(int y=a.bottom+1;y<=p.roof();y++) assertSame(p.state(y,1),q.state(y,1));
        }
        assertEquals(2,t.queries);
        CityBuilding red=new CityBuilding(pier(3,0,18,null,"#ff0000","#000000"),1,t);
        assertTrue(red.sample(.5,.5,1).state(red.bottom+1,1).is(CityBuilding.nearest(0xff0000)));
        var roof=red.sample(2.5,3.5,1);
        assertTrue(roof.state(roof.roof(),1).is(CityBuilding.nearest(0)));
    }
}
