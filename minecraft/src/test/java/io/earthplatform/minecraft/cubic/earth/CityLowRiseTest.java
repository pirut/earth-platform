package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.minecraft.cubic.earth.CityLowRise.Kind;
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
        double scale=1;
        int survey, surveys, typical=9, queries, realm=Ecoregions.PALEARCTIC;
        int queryX,queryZ,queryWidth;
        Terrain(List<Building> buildings,List<Road> roads) { context=new CitySource.Features(buildings,roads); }
        @Override public int land(int x,int z) { return 64; }
        @Override public int water(int x,int z) { return -100; }
        @Override public double latitude(int x,int z) { return warm?27:49; }
        @Override public int realm(int x,int z) { return realm; }
        @Override public double scale(int x,int z) { return scale; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean urbanCities() { return urban; }
        @Override public boolean overtureCities() { return overture; }
        @Override public boolean warmCoast(int x,int z) { return warm; }
        @Override public int typicalHeight(int x,int z) { return typical; }
        @Override public int surveyedHeight(Building b) { surveys++;return survey; }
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

    private static Terrain street(Building... neighbors) {
        Terrain t=new Terrain(List.of(neighbors),List.of(road(-40,-8,40,-8)));
        t.overture=true;
        return t;
    }

    private static Terrain dense(double distance,Building... extra) {
        List<Building> neighbors=new ArrayList<>(List.of(extra));
        for(int i=0;i<6;i++) neighbors.add(box(31+i,-16+i*8,24,6,8,8));
        Terrain t=new Terrain(neighbors,List.of(road(-40,-distance,40,-distance)));
        t.overture=true;
        return t;
    }

    private static BuildingDetails details(String kind,String subtype,int height) {
        return new BuildingDetails("match","",false,kind,subtype,height,0,"","","","","",0,List.of());
    }

    private static Building matched(Building b,BuildingDetails d,boolean merchant) {
        return new Building(b.id(),b.rings(),b.height(),0,"",null,
                new BuildingShape(b.id(),false,true,null,d,null,merchant));
    }

    private static Building lot(int width,int depth,int height,String kind,String subtype) {
        return matched(box(1,0,0,width,depth,height),details(kind,subtype,height),false);
    }

    private static Kind kind(Building b,Terrain t) { return CityLowRise.prepare(b,1234,t).kind; }

    @Test void measuredDetachedHomesKeepTheirHeightAcrossClimates() {
        for(boolean warm:new boolean[]{true,false}) for(int h:new int[]{3,4,5,6,9,10}) {
            Terrain t=dense(8);
            t.warm=warm;
            for(int width:new int[]{16,8}) {
                Building f=lot(width,14,h,"","");
                Kind prior=width==16 ? Kind.SHOP : h>=5 ? Kind.ROW : Kind.HOME;
                t.overture=false;
                assertEquals(prior,kind(f,t));
                t.overture=true;
                assertEquals(prior,kind(matched(f,f.details(),true),t));
                assertEquals(h<=9 ? Kind.HOME : prior,kind(f,t));
                CityBuilding b=new CityBuilding(f,1234,t);
                assertEquals(h,b.height);
                if(prior!=Kind.HOME) assertEquals(h==3 || h>9,b.top==b.sample(2.5,2.5,1).eave());
            }
        }
    }

    @Test void aSetbackRequiresUsableEvidenceAndNoContactEvenAtTheCorner() {
        Building f=lot(16,14,6,"","");
        assertEquals(Kind.SHOP,kind(f,dense(7)));
        assertEquals(Kind.HOME,kind(f,dense(7.01)));
        assertEquals(Kind.SHOP,kind(f,dense(8,box(2,16,13,5,6,7))));
        assertEquals(Kind.SHOP,kind(lot(16,14,6,"retail",""),dense(8)));
        assertEquals(Kind.SHOP,kind(lot(16,14,6,"industrial",""),dense(8)));
        assertEquals(Kind.SHOP,kind(lot(16,14,6,"","other"),dense(8)));
        assertEquals(Kind.BLOCK,kind(lot(16,14,6,"office",""),dense(8)));
        assertEquals(Kind.OUTBUILDING,kind(lot(16,14,6,"shed",""),dense(8)));
        for(boolean warm:new boolean[]{false,true}) for(int h:new int[]{3,4,5,6,9}) {
            Terrain t=dense(8);
            t.warm=warm;
            for(int width:new int[]{16,8}) {
                Building plain=box(1,0,0,width,14,h);
                Building unusable=matched(plain,details("","",0),false);
                assertSame(CityBuildingStyle.NONE,CityBuildingStyle.resolve(unusable));
                Kind prior=width==16 ? Kind.SHOP : h>=5 ? Kind.ROW : Kind.HOME;
                for(Building b:List.of(plain,matched(plain,null,false),unusable)) {
                    assertEquals(prior,kind(b,t));
                    if(h==5) {
                        // A survey alone cannot enable the detached rule. The old row decision
                        // uses the nominal OFM five even when the survey resolves to 3 or 4.
                        for(int survey:new int[]{3,4,5,6})
                            assertEquals(prior,CityLowRise.prepare(b,1234,t,CityBuildingStyle.NONE,survey,false).kind);
                    }
                }
            }
        }
    }

    @Test void surveyWinsOverMatchedAndNominalHeightsWithoutASecondLookup() {
        Building f=matched(box(1,0,0,16,14,5),details("","",14),false);
        Terrain t=dense(8);
        t.survey=9;
        CityBuilding b=new CityBuilding(f,1234,t);
        assertEquals(9,b.height);
        assertTrue(b.sample(5.5,5.5,1).state(b.bottom+4,1).is(Blocks.OAK_PLANKS));
        assertEquals(1,t.surveys);
        assertEquals(1,t.queries);
        assertEquals(512,t.queryWidth);
        assertEquals(Kind.BLOCK,kind(f,t));
        Building measured=matched(box(1,0,0,16,14,10),f.details(),false);
        assertEquals(10,new CityBuilding(measured,1234,t).height);
        assertEquals(1,t.surveys);
        Building estimate=matched(f,new BuildingDetails("match","",false,"","",0,0,
                "","brick","","","",0,List.of()),false);
        assertEquals(Kind.SHOP,kind(estimate,t));
        assertEquals(5,CityLowRise.prepare(estimate,1234,t).height);
    }

    @Test void onlyExplicitWholeSmallHousesOverrideTheTallCutWithoutTwoSides() {
        Building beside=box(2,-8,0,8,16,9);
        for(int h:new int[]{12,13,18,19}) {
            Building house=lot(8,16,h,"house","residential");
            assertEquals(h<=18 ? Kind.HOME : Kind.BLOCK,kind(house,street()));
            assertEquals(h<=18 ? Kind.ROW : Kind.BLOCK,kind(house,street(beside)));
            assertEquals(h<=18 ? Kind.ROW : Kind.BLOCK,kind(lot(8,16,h,"townhouse",""),street()));
            assertEquals(h==12 ? Kind.HOME : Kind.BLOCK,kind(lot(8,16,h,"residential",""),street()));
            Terrain old=street();
            old.overture=false;
            assertEquals(h==12 ? Kind.HOME : Kind.BLOCK,kind(house,old));
        }
        Building house=lot(8,16,14,"detached","");
        assertEquals(Kind.BLOCK,kind(matched(house,house.details(),true),street()));
        assertEquals(Kind.BLOCK,kind(lot(8,16,14,"house","commercial"),street()));
        for(int[] size:List.of(new int[]{4,11},new int[]{3,18},new int[]{13,33},new int[]{8,35}))
            assertEquals(Kind.BLOCK,kind(lot(size[0],size[1],14,"house",""),street()));
        for(var d:List.of(new BuildingDetails(" ","",false,"house","",14,0,"","","","","",0,List.of()),
                new BuildingDetails("id","part",false,"house","",14,0,"","","","","",0,List.of()),
                new BuildingDetails("id","",true,"house","",14,0,"","","","","",0,List.of())))
            assertEquals(Kind.BLOCK,kind(matched(house,d,false),street()));
        for(var shape:List.of(new BuildingShape(1,false,false,null,house.details()),
                new BuildingShape(1,false,true,null,house.details(),new CitySource.LandmarkRoof("dome",3))))
            assertEquals(Kind.BLOCK,kind(new Building(1,house.rings(),14,0,"",null,shape),street()));
        Building wing=new Building(3,box(3,4,4,2,2,19).rings(),19,12,"");
        assertEquals(Kind.BLOCK,kind(house,street(wing)));
        Building flush=new Building(3,box(3,8,4,2,2,19).rings(),19,12,"");
        assertEquals(Kind.HOME,kind(house,street(flush)));
    }

    @Test void reclassificationPreservesMappedAndUnsupportedRoofShapes() {
        Terrain t=street();
        t.warm=false;
        CityBuilding plain=new CityBuilding(lot(8,16,14,"house",""),1234,t);
        assertTrue(plain.sample(3.5,7.5,1).eave()<plain.top);
        for(String roof:List.of("unknown-shape","flat","gabled","hipped","mansard")) {
            int rise=switch(roof) { case "gabled","hipped","mansard" -> 3; default -> 0; };
            var d=new BuildingDetails("id","",false,"house","",14,0,"","",roof,"","",rise,List.of());
            Building f=matched(box(1,0,0,8,16,14),d,false);
            assertEquals(Kind.HOME,kind(f,t));
            CityBuilding b=new CityBuilding(f,1234,t);
            assertEquals(b.top-rise,b.sample(3.5,7.5,1).eave());
        }
    }

    @Test void onlyNeutralOrGenericResidentialLotsCanInferTallRowsFromAStreet() {
        Building left=box(2,-8,0,8,16,18),right=box(3,8,0,8,16,9);
        Terrain t=street(left,right);
        for(int h:new int[]{12,13,18,19}) {
            Building f=lot(8,16,h,"","");
            assertEquals(h<=18 ? Kind.ROW : Kind.BLOCK,kind(f,t));
            assertEquals(Kind.BLOCK,kind(matched(f,f.details(),true),t));
            assertEquals(Kind.BLOCK,kind(f,street(left)));
        }
        for(String k:List.of("","residential")) for(String sub:List.of("","residential"))
            assertEquals(Kind.ROW,kind(lot(8,16,14,k,sub),t));
        for(String k:List.of("apartments","office","commercial","industrial","garage","retail","shed","other"))
            assertEquals(Kind.BLOCK,kind(lot(8,16,14,k,"residential"),t));
        assertEquals(Kind.BLOCK,kind(lot(8,16,14,"residential","retail"),t));
        Building f=lot(8,16,14,"","");
        Terrain fallback=new Terrain(List.of(left,right),List.of());
        fallback.overture=true;
        assertTrue(CityLowRise.prepare(f,1234,fallback).front>=0);
        assertEquals(Kind.BLOCK,kind(f,fallback));
        assertEquals(Kind.BLOCK,kind(box(1,0,0,8,16,14),t));
        assertEquals(Kind.BLOCK,kind(matched(f,null,false),t));
        assertEquals(Kind.ROW,kind(matched(f,details("","",0),false),t));
        Building nominal=matched(box(1,0,0,8,16,5),details("","",0),false);
        assertSame(CityBuildingStyle.NONE,CityBuildingStyle.resolve(nominal));
        t.survey=14;
        CityBuilding surveyed=new CityBuilding(nominal,1234,t);
        assertEquals(14,surveyed.height);
        assertTrue(surveyed.sample(4.5,5.5,1).state(surveyed.bottom+4,1).is(Blocks.OAK_PLANKS));
        assertEquals(1,t.surveys);
        assertEquals(Kind.BLOCK,kind(lot(8,60,14,"residential",""),
                street(box(2,-8,0,8,60,9),box(3,8,0,8,60,9))));
        for(int width:new int[]{4,10,11})
            assertEquals(width<=10 ? Kind.ROW : Kind.BLOCK,
                    kind(lot(width,16,14,"",""),street(left,box(3,width,0,8,16,9))));
        assertEquals(Kind.BLOCK,kind(lot(8,10,14,"",""),t));
    }

    @Test void bothSidesNeedDistinctKnownGroundNeighborsAndUnambiguousContacts() {
        Building f=lot(8,16,14,"","");
        Building left=box(2,-8,0,8,16,9),right=box(3,8,0,8,16,5);
        Building counted=matched(right,new BuildingDetails("id","",false,"","",0,3,
                "","","","","",0,List.of()),false);
        for(Building b:List.of(right,counted,matched(right,details("garage","",14),false),
                matched(right,details("","",19),false),box(3,8,0,8,16,19),
                new Building(3,right.rings(),14,4,""),box(3,8,0,8,11,9)))
            assertEquals(Kind.BLOCK,kind(f,street(left,b)));
        Building known=matched(right,details("","",18),false);
        assertEquals(Kind.ROW,kind(f,street(left,known)));
        assertEquals(Kind.ROW,kind(f,street(left,box(3,8,0,8,12,9))),"75 percent is shared");
        for(int h:new int[]{5,8,24}) {
            Building extra=box(4,8,15,2,2,h);
            assertEquals(Kind.BLOCK,kind(f,street(known,left,extra)));
            assertEquals(Kind.BLOCK,kind(f,street(extra,left,known)));
        }
        Building around=new Building(4,List.of(new double[]{-8,0,0,0,0,16,8,16,8,0,16,0,16,20,-8,20}),9,0,"");
        assertEquals(Kind.BLOCK,kind(f,street(around)));
        Building[] full=new Building[256];
        full[0]=left;full[1]=known;
        for(int i=2;i<full.length;i++) full[i]=box(10+i,0,30,2,2,9);
        assertEquals(Kind.BLOCK,kind(f,street(full)));
    }

    @Test void joggedSidesSumScaledSegmentsOnceAndMustMeetBothFrontCorners() {
        Building left=box(2,-8,0,8,20,9),right=box(3,8,0,8,20,9);
        Terrain t=street(left,right);
        for(double scale:new double[]{.75,1,1.2}) for(int end:new int[]{15,16}) {
            t.scale=scale;
            // Two split segments share four metres, followed by a recess and five or six more.
            double[] ring={0,0,8,0,8,2,8,4,7,4,7,10,8,10,8,end,7,end,7,20,0,20};
            Building f=matched(new Building(1,List.of(ring),14,0,""),details("","",14),false);
            assertEquals(end==16 ? Kind.ROW : Kind.BLOCK,kind(f,t));
        }
        double[] shoulder={0,0,7,0,7,1,8,1,8,20,0,20};
        Building f=matched(new Building(1,List.of(shoulder),14,0,""),details("","",14),false);
        assertEquals(Kind.BLOCK,kind(f,street(left,right)),"rear party run misses the street corner");
    }

    @Test void splitFrontRunSurvivesRotationWindingAndNeighborOrder() {
        for(double angle:new double[]{0,.52,1.8,3.9}) {
            double c=Math.cos(angle),s=Math.sin(angle);
            double[] ring=rotate(new double[]{-40,-40,-36,-40,-32,-40,-32,-32,-32,-24,-40,-24},c,s);
            double[] r=rotate(new double[]{-60,-48,-10,-48},c,s);
            Building left=new Building(2,List.of(rotate(box(2,-48,-40,8,16,9).rings().getFirst(),c,s)),9,0,"");
            Building right=new Building(3,List.of(rotate(box(3,-32,-40,8,16,9).rings().getFirst(),c,s)),9,0,"");
            for(int step:new int[]{1,-1}) for(int start=0;start<6;start++) {
                double[] shifted=new double[ring.length];
                for(int i=0;i<6;i++) System.arraycopy(ring,2*Math.floorMod(start+i*step,6),shifted,2*i,2);
                Building f=matched(new Building(1,List.of(shifted),14,0,""),details("","",14),false);
                Terrain t=new Terrain(step>0 ? List.of(left,right) : List.of(right,left),List.of(road(r[0],r[1],r[2],r[3])));
                t.overture=true;
                assertEquals(Kind.ROW,kind(f,t));
                assertEquals(1,t.queries);
                assertEquals(0,t.surveys);
            }
        }
    }

    // The door centre (1.6) falls on the bend between two short surveyed segments.
    private static final double[] BAY={0,0,1.6,-1.4,4,0,6.4,0,6.4,16,0,16};

    private static Building bayHouse(double[] ring,String use,int height) {
        return matched(new Building(1,List.of(ring),height,0,""),new BuildingDetails(
                "match","",false,use,"",height,height/3,"","brick","flat","","",0,List.of()),false);
    }

    @Test void bayUsesOneDoorAndOneSashRhythmAcrossTheBend() {
        Building f=bayHouse(BAY,"house",15);
        Terrain t=street(box(2,-6,0,6,16,14),box(3,6.4,0,6,16,14));
        CityBuilding b=new CityBuilding(f,1234,t);
        var a=b.sample(1.35,-.95,1);
        var c=b.sample(1.85,-.95,1);
        assertTrue(a.entry() && c.entry());
        assertEquals(a.u(),c.u());
        assertEquals(-1,a.v());assertEquals(1,c.v());
        assertEquals(15,b.height);
        assertNull(b.sample(1.6,-1.45,1));
        for(var p:List.of(a,c)) {
            assertTrue(p.edge());assertFalse(p.corner());
            assertFalse(p.state(64,1).isAir());
            assertTrue(p.state(65,1).isAir());assertTrue(p.state(66,1).isAir());
            assertTrue(p.state(67,1).is(Blocks.SMOOTH_SANDSTONE));
            assertTrue(glass(p.state(68,1).getBlock()));
        }
        var sash=b.sample(4.8,.4,1);
        assertEquals(a.u(),sash.u());
        assertTrue(glass(sash.state(65,1).getBlock()));
        assertTrue(sash.state(67,1).is(Blocks.SMOOTH_SANDSTONE));
        assertTrue(b.sample(2.65,-.3,1).state(65,1).is(Blocks.SMOOTH_SANDSTONE));
        var corner=b.sample(.9,-.6,1);
        assertTrue(corner.corner());assertFalse(corner.entry());
        assertTrue(corner.state(65,1).is(Blocks.BRICKS));
        assertFalse(b.sample(1.6,1.5,1).entry());
        for(double x=.5;x<6.4;x++) {
            var back=b.sample(x,15.5,1);
            assertFalse(back.entry());assertFalse(back.state(65,1).isAir());
        }
        for(double x:new double[]{.4,6}) for(double z=1.5;z<15;z++) {
            var side=b.sample(x,z,1);
            assertTrue(side.dormer());assertFalse(side.entry());
            for(int y=65;y<=side.roof();y++) {
                assertFalse(side.state(y,1).isAir());assertFalse(glass(side.state(y,1).getBlock()));
            }
        }
        assertEquals(1,t.queries);
    }

    private static Terrain bayStreet(double c,double s,int sign,boolean reverse) {
        var left=new Building(2,List.of(bayTransform(box(2,-6,0,6,16,14).rings().getFirst(),c,s,sign)),14,0,"");
        var right=new Building(3,List.of(bayTransform(box(3,6.4,0,6,16,14).rings().getFirst(),c,s,sign)),14,0,"");
        double[] r=bayTransform(new double[]{-20,-17,24,-17},c,s,sign);
        return new Terrain(reverse ? List.of(right,left) : List.of(left,right),List.of(road(r[0],r[1],r[2],r[3])));
    }

    @Test void bayDoorFacesEitherStreetIndependentOfWindingAndStart() {
        for(double angle:new double[]{0,.46,3.6}) for(int sign:new int[]{1,-1}) {
            double c=Math.cos(angle),s=Math.sin(angle);
            double[] ring=bayTransform(BAY,c,s,sign);
            double[] door=bayTransform(new double[]{c>0 ? 1.6 : 4.8,c>0 ? -1 : .4},c,s,sign);
            for(int step:new int[]{1,-1}) for(int start=0;start<6;start++) {
                double[] shifted=new double[ring.length];
                for(int i=0;i<6;i++) System.arraycopy(ring,2*Math.floorMod(start+i*step,6),shifted,2*i,2);
                var f=bayHouse(shifted,"",15);
                Terrain t=bayStreet(c,s,sign,step<0);
                t.overture=true;
                CityLowRise plan=CityLowRise.prepare(f,1234,t);
                assertEquals(Kind.ROW,plan.kind);
                CityBuilding b=new CityBuilding(f,1234,t);
                var p=b.sample(door[0],door[1],1);
                assertTrue(p.entry());assertEquals(plan.front,p.u());
                assertEquals(0,p.v());assertTrue(p.state(65,1).isAir());
                assertTrue(p.state(67,1).is(Blocks.SMOOTH_SANDSTONE));
                assertEquals(2,t.queries);
            }
        }
    }

    @Test void streetBayOpensAContinuousTwoBlockPathThroughTheSurveyedShell() {
        record Cell(int x,int z) {}
        for(double angle:new double[]{0,.46,1.68,3.6}) for(int sign:new int[]{1,-1}) {
            double c=Math.cos(angle),s=Math.sin(angle);
            var f=bayHouse(bayTransform(BAY,c,s,sign),"house",15);
            Terrain t=bayStreet(c,s,sign,false);
            CityBuilding old=new CityBuilding(f,1234,t);
            t.overture=true;
            CityBuilding b=new CityBuilding(f,1234,t);
            Set<Cell> openings=new HashSet<>();
            boolean inside=false,outside=false;
            for(int x=(int)Math.floor(b.minX);x<=b.maxX;x++) for(int z=(int)Math.floor(b.minZ);z<=b.maxZ;z++) {
                var p=b.sample(x+.5,z+.5,1);
                var q=old.sample(x+.5,z+.5,1);
                if(p==null) { assertNull(q);continue; }
                assertEquals(q.roof(),p.roof());assertEquals(q.eave(),p.eave());
                assertEquals(q.edge(),p.edge());assertEquals(q.inset(),p.inset());
                assertEquals(p.edge() && p.state(65,1).isAir(),p.entry());
                if(!p.entry()) continue;
                assertTrue(p.state(66,1).isAir());
                assertFalse(p.state(67,1).isAir());assertFalse(p.state(64,1).isAir());
                assertFalse(b.sample(x+.5,z+.5,2).state(65,2).isAir());
                assertTrue(sign*((z+50.5)*c-(x+50.5)*s)<1.1,"no second door at the rear");
                openings.add(new Cell(x,z));
                for(Cell cell:List.of(new Cell(x-1,z),new Cell(x+1,z),new Cell(x,z-1),new Cell(x,z+1))) {
                    var near=b.sample(cell.x+.5,cell.z+.5,1);
                    if(near==null) outside=true;
                    else if(!near.edge() && near.state(65,1).isAir() && near.state(66,1).isAir()) inside=true;
                }
            }
            assertTrue(inside && outside);
            Set<Cell> reached=new HashSet<>(List.of(openings.iterator().next()));
            while(reached.size()<openings.size()) {
                int size=reached.size();
                for(Cell p:openings) if(reached.stream().anyMatch(q->Math.abs(p.x-q.x)+Math.abs(p.z-q.z)==1))
                    reached.add(p);
                assertTrue(reached.size()>size,"one connected opening");
            }
        }
    }

    private static double[] bayTransform(double[] points,double c,double s,int sign) {
        double[] p=points.clone();
        for(int i=1;i<p.length;i+=2) p[i]*=sign;
        double[] r=rotate(p,c,s);
        for(int i=0;i<r.length;i++) r[i]-=70;
        return r;
    }

    @Test void bayRequiresTwoKnownSidesOneClearStreetAndAWholeMeasuredHome() {
        var left=box(2,-6,0,6,16,14);
        var right=box(3,6.4,0,6,16,14);
        Building f=bayHouse(BAY,"house",15);
        Terrain old=street(left,right);
        old.overture=false;
        Terrain noStreet=new Terrain(List.of(left,right),List.of());
        noStreet.overture=true;
        Terrain rear=new Terrain(List.of(left,right),List.of(road(-20,22,20,22),road(-20,-8,20,-8)));
        rear.overture=true;
        Building[] full=new Building[256];
        full[0]=left;full[1]=right;
        for(int i=2;i<full.length;i++) full[i]=box(i+4,-8,30,2,2,9);
        for(Terrain t:List.of(old,noStreet,rear,street(left),dense(6,left),street(full),
                street(left,box(3,6.4,0,6,16,19)),street(left,box(3,6.4,0,6,16,5)),
                street(left,right,box(4,6.4,10,2,2,9)),street(left,right,box(4,1,-3.1,1,.5,9)),
                street(left,right,box(4,5,-1,1,1,9)))) {
            CityBuilding b=new CityBuilding(f,1234,t);
            assertFalse(b.sample(1.6,-1,1).entry());
            if(t==old || t==noStreet || t==rear) assertTrue(b.sample(1.6,15.5,1).entry());
        }
        Terrain t=street(left,right);
        for(String use:List.of("","residential","townhouse","house"))
            for(int height:new int[]{11,12,18,19})
                assertEquals(height>=12 && height<=18,new CityBuilding(bayHouse(BAY,use,height),1234,t)
                        .sample(1.6,-1,1).entry());
        for(String use:List.of("retail","office","apartments","garage","other"))
            assertEquals(Kind.BLOCK,kind(matched(f,details(use,"residential",15),false),t));
        assertEquals(Kind.BLOCK,kind(matched(f,details("","",15),true),t));
        assertEquals(Kind.BLOCK,kind(matched(f,details("","",0),false),t));
        Building wing=new Building(4,box(4,1,1,2,2,19).rings(),19,12,"");
        assertFalse(new CityBuilding(f,1234,street(left,right,wing)).sample(1.6,-1,1).entry());
    }

    @Test void bayRejectsRecessesReturnsOversizedAndAmbiguousFronts() {
        var left=box(2,-6,0,6,16,14);
        var right=box(3,6.4,0,6,16,14);
        Terrain t=street(left,right);
        for(double[] ring:List.of(
                new double[]{0,0,1.6,1.4,4,0,6.4,0,6.4,16,0,16},
                new double[]{0,0,1.6,-2.3,4,0,6.4,0,6.4,16,0,16},
                new double[]{0,0,2,-1.4,1.9,-.3,4,0,6.4,0,6.4,16,0,16},
                new double[]{0,0,1,-1,2,-1,3,-1,4,-1,6.4,0,6.4,16,0,16}))
            assertEquals(Kind.BLOCK,kind(bayHouse(ring,"",15),t));
        for(double[] ring:List.of(new double[]{0,0,3.2,-1,6.4,0,6.4,16,0,16},
                new double[]{0,0,1.6,-1.9,3.2,-1.9,4.8,0,6.4,0,6.4,16,0,16}))
            assertEquals(Kind.ROW,kind(bayHouse(ring,"",15),t));
        double[] both={0,0,1.6,-1.4,4,0,6.4,0,6.4,16,4,16,1.6,17.4,0,16};
        Terrain two=new Terrain(List.of(left,right),List.of(road(-20,-8,20,-8),road(-20,24,20,24)));
        two.overture=true;
        assertEquals(Kind.BLOCK,kind(bayHouse(both,"",15),two));
        double[] busy=java.util.Arrays.copyOf(BAY,68);
        for(int i=6;i<34;i++) busy[2*i+1]=16-(i-5)*.5;
        assertEquals(Kind.BLOCK,kind(bayHouse(busy,"",15),t));
        t.scale=1.6;
        assertEquals(Kind.BLOCK,kind(bayHouse(BAY,"",15),t));
        t.scale=.8;
        assertEquals(Kind.ROW,kind(bayHouse(BAY,"",15),t));
    }

    private static Building storeys(int width,int height,int floors,String kind,String material) {
        return matched(box(1,0,0,width,14,height),new BuildingDetails("id","",false,kind,"",height,floors,
                "","brick","flat","",material,0,List.of()),false);
    }

    // Compare every column outside the exposed ground frontage, including all L1 window accents.
    private static void compareFaces(CityBuilding before,CityBuilding after,int firstSpan) {
        assertEquals(before.height,after.height);
        int wider=0,doors=0;
        for(int step:new int[]{1,2,4,8}) for(double x=before.minX+.5;x<before.maxX;x++)
            for(double z=before.minZ+.5;z<before.maxZ;z++) {
                var a=before.sample(x,z,step);
                var b=after.sample(x,z,step);
                assertEquals(a==null,b==null);
                if(a==null) continue;
                assertEquals(a.entry(),b.entry());
                assertEquals(a.roof(),b.roof());
                assertEquals(a.eave(),b.eave());
                assertEquals(a.along(),firstSpan==0 ? b.along() : b.along()&1);
                if(b.entry() && b.edge() && step==1) doors++;
                for(int y=b.bottom();y<=b.roof();y++) {
                    int level=y-b.bottom();
                    var old=a.state(y,step);
                    var state=b.state(y,step);
                    if(step>1) {
                        assertFalse(state.isAir());
                        assertFalse(glass(state.getBlock()));
                    }
                    if(z!=.5 || !b.edge() || b.corner() || b.dormer() || level==0 || level>=firstSpan
                            || y>=b.eave() || b.entry() && level<=3 || step>2) assertSame(old,state);
                    else if(level==2 && glass(state.getBlock()) && !glass(old.getBlock())) {
                        wider++;
                        assertEquals(2,b.along());
                        assertTrue(after.sample(x,z,2).state(y,2).is(Blocks.CLAY));
                    }
                }
            }
        if(firstSpan>0) {
            assertTrue(wider>0);
            assertTrue(doors>0);
        }
    }

    @Test void tenantsChangeOnlyTheExposedGroundBaysEvenWithUnevenFloors() {
        Terrain t=street(box(2,-8,0,8,14,9),box(3,12,-3,3,3,8));
        for(int h:new int[]{9,10,11,13,16}) {
            Building lot=storeys(20,h,3,"","");
            var plain=new CityBuilding(lot,1234,t);
            var display=new CityBuilding(matched(lot,lot.details(),true),1234,t);
            int span=Math.ceilDiv(h,3);
            compareFaces(plain,display,span);
            var bay=display.sample(3.5,.5,1);
            assertTrue(glass(bay.state(66,1).getBlock()));
            assertNotEquals(Blocks.BRICKS,bay.state(65,1).getBlock());
            if(span>=5) assertSame(bay.state(65,1),bay.state(64+span-1,1));
            if(span==4) assertTrue(glass(bay.state(67,1).getBlock()));
        }
        Building plain=matched(box(1,0,0,20,14,14),null,false);
        compareFaces(new CityBuilding(plain,1234,t),new CityBuilding(matched(plain,null,true),1234,t),4);
    }

    @Test void aTenantCannotReplaceAnEstablishedShopOrUseAFallbackOrIrregularFace() {
        Building neutral=storeys(20,10,3,"","");
        Terrain fallback=new Terrain(List.of(),List.of());
        fallback.overture=true;
        Terrain old=street();
        old.overture=false;
        Terrain explicit=street();
        for(Terrain t:List.of(old,fallback,dense(8),explicit)) {
            Building f=t==explicit ? storeys(20,10,3,"retail","") : neutral;
            if(t!=old && t!=fallback) assertEquals(Kind.SHOP,kind(matched(f,f.details(),true),t));
            compareFaces(new CityBuilding(f,1234,t),new CityBuilding(matched(f,f.details(),true),1234,t),0);
        }
        Terrain t=street();
        for(Building f:List.of(storeys(20,10,3,"commercial",""),storeys(20,10,3,"apartments",""),
                lot(4,10,4,"",""),lot(12,3,8,"",""),
                matched(new Building(1,List.of(new double[]{0,0,20,0,20,6,8,6,8,14,0,14}),10,0,""),
                        neutral.details(),false)))
            compareFaces(new CityBuilding(f,1234,t),new CityBuilding(matched(f,f.details(),true),1234,t),0);
    }

    @Test void provenRowsCaseTheSideDoorAndAlignSingleSashesAtThreeMetresPerFloor() {
        Building left=box(2,-8,0,8,14,9),right=box(3,8,0,8,14,9);
        for(String use:List.of("townhouse","house","residential","")) {
            Terrain t=use.equals("townhouse") ? street() : street(left,right);
            int h=use.equals("house") || use.equals("townhouse") ? 9 : 15;
            Building f=storeys(8,h,h/3,use,"");
            assertEquals(Kind.ROW,kind(f,t));
            CityBuilding b=new CityBuilding(f,1234,t);
            for(int story=0;story<h/3;story++) {
                int y=b.bottom+3*story;
                for(int level=1;level<=2;level++) {
                    int count=0;
                    for(double x=.5;x<8;x++) {
                        var s=b.sample(x,.5,1);
                        if(glass(s.state(y+level,1).getBlock())) count++;
                        if(story==0 && s.entry()) {
                            assertTrue(s.state(y+level,1).isAir());
                            assertTrue(b.sample(x,1.5,1).state(y+level,1).isAir());
                        }
                    }
                    assertEquals(story==0 ? 1 : 2,count);
                }
                if(story>0) assertTrue(b.sample(3.5,4.5,1).state(y,1).is(Blocks.OAK_PLANKS));
            }
            var door=b.sample(1.5,.5,1);
            assertTrue(door.entry());
            assertTrue(glass(door.state(69,1).getBlock()));
            assertTrue(b.sample(.5,.5,1).state(65,1).is(Blocks.BRICKS));
            assertSame(door.state(67,1),b.sample(3.5,.5,1).state(65,1));
            assertFalse(door.state(67,1).is(Blocks.BRICKS));
            assertFalse(door.chimney());
        }
    }

    @Test void rotatedRowsKeepTheSelectedDoorAndPartyWallAtEveryLevel() {
        Building row=storeys(8,10,3,"townhouse","");
        for(double angle:new double[]{.42,2.8}) for(boolean rear:new boolean[]{true,false}) {
            double c=Math.cos(angle),s=Math.sin(angle),z=rear ? 22 : -8;
            double[] ring=rotate(row.rings().getFirst(),c,s),r=rotate(new double[]{-20,z,30,z},c,s);
            Building f=new Building(1,List.of(ring),10,0,"",null,row.shape());
            Building neighbor=new Building(2,List.of(rotate(box(2,-8,0,8,14,9).rings().getFirst(),c,s)),9,0,"");
            Terrain t=terrain(neighbor,road(r[0],r[1],r[2],r[3]));
            CityBuilding old=new CityBuilding(f,1234,t);
            t.overture=true;
            CityBuilding b=new CityBuilding(f,1234,t);
            double[] door=rotate(new double[]{c>0 ? 2 : 6,rear ? 13.5 : .5},c,s);
            assertTrue(b.sample(door[0],door[1],1).entry());
            assertTrue(b.sample(door[0],door[1],1).state(67,1).is(Blocks.SMOOTH_SANDSTONE));
            for(int step:new int[]{1,2,4,8}) for(double x=b.minX+.5;x<b.maxX;x++)
                for(double depth=b.minZ+.5;depth<b.maxZ;depth++) {
                    var a=old.sample(x,depth,step);
                    var p=b.sample(x,depth,step);
                    if(a==null) { assertNull(p); continue; }
                    assertEquals(a.entry(),p.entry());
                    if(step==1 && p.edge() && p.entry()) {
                        assertTrue(p.state(65,1).isAir());
                        assertTrue(p.state(66,1).isAir());
                    }
                    if(p.dormer()) for(int h=b.bottom;h<=p.roof();h++) assertSame(a.state(h,step),p.state(h,step));
                }
        }
    }

    @Test void corniceRequiresAnExposedUnmappedParapetAndProvenResidentialUse() {
        Building f=storeys(8,10,3,"townhouse","");
        Building left=box(2,-8,0,8,14,9);
        Terrain t=street(left);
        CityBuilding b=new CityBuilding(f,1234,t);
        var front=b.sample(4.5,.5,1);
        assertTrue(front.chimney());
        for(int step:new int[]{1,2,4,8}) {
            assertTrue(front.state(b.top,step).is(Blocks.SMOOTH_SANDSTONE));
            assertTrue(b.sample(4.5,13.5,step).state(b.top,step).is(Blocks.BRICKS));
            assertTrue(b.sample(.5,5.5,step).state(b.top-1,step).is(Blocks.COBBLED_DEEPSLATE));
            for(int y=65;y<b.top-1;y++) assertTrue(b.sample(.5,5.5,step).state(y,step).is(Blocks.BRICKS));
        }
        Building wing=new Building(4,box(4,3,3,2,2,18).rings(),18,8,"");
        for(Building lot:List.of(storeys(8,10,3,"townhouse","metal"),matched(f,f.details(),true),
                storeys(8,10,3,"",""),new Building(1,f.rings(),10,0,"",null,
                        new BuildingShape(1,false,false,null,f.details())))) {
            assertEquals(Kind.ROW,kind(lot,t));
            assertTrue(new CityBuilding(lot,1234,t).sample(4.5,.5,1).state(b.top,1).is(Blocks.BRICKS));
        }
        assertTrue(new CityBuilding(f,1234,street(wing)).sample(4.5,.5,1).state(b.top,1).is(Blocks.BRICKS));
    }

    @Test void detachedPitchesKeepThePeakClearanceAndLongAxisFromEitherStreet() {
        for(boolean warm:new boolean[]{false,true}) for(int h:new int[]{3,4,5,9}) for(int side:new int[]{0,1}) {
            Building f=lot(16,14,h,"","");
            Terrain t=dense(8);
            if(side==1) {
                f=lot(14,16,h,"","");
                t=new Terrain(List.of(),List.of(road(-40,24,40,24)));
                t.overture=true;
            }
            t.warm=warm;
            CityBuilding b=new CityBuilding(f,1234,t);
            int width=side==0 ? 16 : 14,depth=side==0 ? 14 : 16;
            for(int step:new int[]{1,2,4,8}) {
                var middle=b.sample(width/2-.5,depth/2-.5,step);
                var end=b.sample(side==0 ? .5 : 6.5,side==0 ? 6.5 : .5,step);
                assertEquals(b.top,middle.roof());
                assertEquals(h==3,b.top==middle.eave());
                assertTrue(middle.eave()>=b.bottom+3);
                assertEquals(warm ? middle.eave() : b.top,end.roof());
                assertNull(b.sample(-.5,1.5,step));
                assertEquals(middle.eave(),b.sample(.5,.5,step).roof());
                if(step>1) for(int y=65;y<=b.top;y++) assertFalse(middle.state(y,step).isAir());
            }
            int doors=0;
            for(double x=.5;x<width;x++) if(b.sample(x,side==0 ? .5 : depth-.5,1).entry()) {
                doors++;
                for(double inset:new double[]{.5,1.5,2.5}) {
                    var s=b.sample(x,side==0 ? inset : depth-inset,1);
                    assertFalse(s.state(64,1).isAir());
                    assertTrue(s.state(65,1).isAir());
                    assertTrue(s.state(66,1).isAir());
                }
            }
            assertEquals(2,doors);
        }
    }

    @Test void fallbackAndV4KeepOrdinaryRowsAndHomesEvenWithCompleteDetails() {
        Terrain fallback=new Terrain(List.of(),List.of());
        fallback.overture=true;
        Terrain v4=street();
        v4.overture=false;
        // The fallback and real street select the same long edge.
        for(Building lot:List.of(storeys(16,10,3,"townhouse",""),lot(16,14,6,"",""))) {
            assertEquals(CityLowRise.prepare(lot,1234,v4).front,CityLowRise.prepare(lot,1234,fallback).front);
            compareFaces(new CityBuilding(lot,1234,v4),new CityBuilding(lot,1234,fallback),0);
        }
    }

    @Test void aRowNeedsMoreThanDensityOrAnUnverifiedResidentialTag() {
        Terrain t=dense(7);
        for(Building lot:List.of(storeys(8,9,3,"",""),storeys(8,9,3,"residential",""),
                lot(8,14,9,"townhouse","commercial"),lot(4,10,9,"townhouse",""),
                matched(box(1,0,0,8,14,5),details("townhouse","",0),false),
                pier(1,0,9,"townhouse",null,null))) {
            assertEquals(Kind.ROW,kind(lot,t));
            Terrain old=dense(7);
            old.overture=false;
            compareFaces(new CityBuilding(lot,1234,old),new CityBuilding(lot,1234,t),0);
        }
    }

    private static BuildingDetails finish(String color,String wall,String shape,String roofColor,String roof,int rise) {
        return new BuildingDetails("id","",false,"","",9,0,color,wall,shape,roofColor,roof,rise,List.of());
    }

    @Test void detachedPitchesRequireEnrichmentAndYieldToRawFinishesAndFloorCounts() {
        Building nominal=matched(box(1,0,0,16,14,5),details("","",0),false);
        for(boolean warm:new boolean[]{false,true}) for(int h:new int[]{3,4,5}) {
            Terrain t=dense(8);
            t.warm=warm;
            t.survey=h;
            var b=new CityBuilding(nominal,1234,t);
            assertEquals(h,b.height);
            assertEquals(b.top,b.sample(7.5,6.5,1).eave());
        }
        Terrain t=dense(8);
        Building lot=lot(16,14,9,"","");
        // Even an unrecognised raw material or rejected rise is a mandate.
        for(BuildingDetails d:List.of(finish("#fefefe","","","","",0),finish("","brick","","","",0),
                finish("","","sawtooth","","",0),finish("","","","#abcdff","",0),
                finish("","","","","unknown",0),finish("","","","","",13))) {
            Building f=matched(lot,d,false);
            assertEquals(Kind.HOME,kind(f,t));
            var b=new CityBuilding(f,1234,t);
            assertEquals(b.top,b.sample(7.5,6.5,1).eave());
        }
        var red=new CityBuilding(new Building(1,lot.rings(),9,0,"red",null,lot.shape()),1234,t);
        assertEquals(red.top,red.sample(7.5,6.5,1).eave());
        for(int count:new int[]{2,3}) {
            var d=new BuildingDetails("id","",false,"","",9,count,"","","","","",0,List.of());
            var b=new CityBuilding(matched(lot,d,false),1234,t);
            var s=b.sample(7.5,6.5,1);
            assertEquals(3*count,s.eave()-b.bottom);
            for(int y=b.bottom+1;y<s.eave();y++) assertEquals((y-b.bottom)%3!=0,s.state(y,1).isAir());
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
