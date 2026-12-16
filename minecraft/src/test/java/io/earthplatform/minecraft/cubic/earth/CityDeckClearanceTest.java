package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CityRoadCutsTest;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Resolved-profile fixtures isolate deck assembly from longitudinal grade solving. */
class CityDeckClearanceTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }
    private static final CityPlan.Terrain TERRAIN = new CityPlan.Terrain() {
        public int land(int x,int z) { return 64; }
        public int water(int x,int z) { return -100; }
        public double latitude(int x,int z) { return 45; }
        public double scale(int x,int z) { return 1; }
        public boolean urbanCities() { return true; }
    };
    private static Road road(double x,double z,double u,double v,int layer,double width) {
        return new Road(x,z,u,v,"primary",false,true,false,layer,100,100,
                new RoadInfo(0,false,false,2,width,50,"","","United States of America",true));
    }
    private static Object street(Road r,double x,double z,int y) throws Exception {
        return street(r,x,z,y,false);
    }
    private static Object street(Road r,double x,double z,int y,boolean v5) throws Exception {
        r=CityRoads.canonical(r);
        double length=Math.hypot(r.endX()-r.x(),r.endZ()-r.z());
        double dx=(r.endX()-r.x())/length,dz=(r.endZ()-r.z())/length;
        double at=(x-r.x())*dx+(z-r.z())*dz,t=Math.clamp(at,0,length);
        double px=r.x()+t*dx,pz=r.z()+t*dz;
        CityRoads d=CityRoads.design(r,6,1,v5);
        Constructor<?> constructor=Class.forName(CityPlan.class.getName()+"$Street").getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return constructor.newInstance(r,6,Math.hypot(x-px,z-pz),d.radius,(x-r.x())*dz-(z-r.z())*dx,
                (int)Math.floor(Math.abs(dx)>=Math.abs(dz)?x:z),dx,dz,(int)Math.floor(px),(int)Math.floor(pz),100.,
                d,CityRoads.phase(x,z,dx,dz),length,new CityRoadProfiles.Profile(y,at<0 || at>length));
    }
    private static void field(CityPlan.Cell c,String name,Object value) throws Exception {
        Field f=CityPlan.Cell.class.getDeclaredField(name);f.setAccessible(true);f.set(c,value);
    }
    private static CityPlan.Cell assemble(List<?> streets,CityBuilding.Slice building) throws Exception {
        CityPlan.Cell c=new CityPlan.Cell();
        field(c,"elevated",new ArrayList<>(streets));field(c,"bridge",streets.getLast());
        if(building!=null) field(c,"parts",new ArrayList<>(List.of(building)));
        Method finish=CityPlan.Cell.class.getDeclaredMethod("finish",CityPlan.Terrain.class,int.class,int.class,int.class,Map.class);
        finish.setAccessible(true);assertEquals(true,finish.invoke(c,TERRAIN,0,0,1,null));
        return c;
    }
    private static CityPlan.Cell assemble(Object... streets) throws Exception { return assemble(List.of(streets),null); }
    private static void clear(CityPlan.Cell c,int y) {
        assertFalse(c.state(y,1).isAir(),"surface at "+y);
        for(int n=1;n<=4;n++) assertTrue(c.state(y+n,1).isAir(),"open travel block at "+(y+n));
    }

    private static boolean rampJoin(Road a,Road b,boolean v5) throws Exception {
        Object lane=street(a,-8,128,64,v5), deck=street(b,-8,128,67,v5);
        Method join=CityPlan.Cell.class.getDeclaredMethod("rampJoin",lane.getClass(),deck.getClass());
        join.setAccessible(true);
        return (boolean)join.invoke(null,lane,deck);
    }

    @Test void rendererKeepsParallelCutDecksSeparateButAcceptsAnUncutRamp() throws Exception {
        for (int sign : new int[]{-1,1}) {
            var source=CityRoadCutsTest.overlap(sign,true);
            for (var f : List.of(source.query(sign>0?20:-36,120,16),source.query(-64,64,128))) {
                Road lane=f.roads().getFirst(), deck=f.roads().getLast();
                assertTrue(lane.info().ramp());
                assertFalse(rampJoin(lane,deck,true));
                assertFalse(rampJoin(deck,lane,true));
                assertTrue(rampJoin(lane,deck,false));
                Road continuation=new Road(lane.x(),lane.z(),lane.x()-sign*50,lane.z(),
                        lane.kind(),false,false,true,0,0,0,lane.info());
                assertTrue(rampJoin(continuation,deck,true));
                assertTrue(rampJoin(deck,continuation,true));
            }
        }
    }

    @Test void sharedLayerChangeCapsDoNotRiseAcrossLowerLanes() throws Exception {
        double[][] examples={
                {72.507248,-14.363443,162.067831,37.654068,199.158578,57.104093,158.5,35.5},
                {126.786389,-14.815769,175.637617,13.680780,205.943471,30.869175,171.5,11.5}};
        for(double[] a:examples) {
            Object lower=street(road(a[0],a[1],a[2],a[3],1,7.4),a[6],a[7],97);
            Object cap=street(road(a[2],a[3],a[4],a[5],3,7.4),a[6],a[7],98);
            clear(assemble(lower,cap),97);clear(assemble(cap,lower),97);
        }
    }

    @Test void fiveLevelCrossingKeepsBothSurfacesAndFourClearBlocks() throws Exception {
        Object lower=street(road(174.280638,16.394737,246.652827,58.008746,2,4.96),216.5,40.5,92);
        Object upper=street(road(205.943471,30.869175,257.056329,69.316900,3,7.4),216.5,40.5,97);
        CityPlan.Cell c=assemble(lower,upper);clear(c,92);clear(c,97);
        assertFalse(c.state(97,1).isAir());
    }

    @Test void sharedInteriorRampOverlapIsOneSurface() throws Exception {
        Object a=street(road(-80,0,0,0,1,7.4),-.5,.5,97);
        Object b=street(road(0,0,80,20,3,7.4),-.5,.5,98);
        clear(assemble(a,b),97);
        // Just beyond the join the continuing interior lane wins over the first segment's cap.
        a=street(road(-80,0,0,0,1,7.4),.5,.5,97);
        b=street(road(0,0,80,20,3,7.4),.5,.5,98);
        clear(assemble(a,b),98);
    }

    @Test void overlappingInteriorLanesAtSharedJoinUseNearestCarriageway() throws Exception {
        Object a=street(road(-80,0,0,0,1,7.4),-.5,1,97);
        // A mapped ramp permits a sharp turn, but ordinary unrelated crossing arms stay separate.
        Road r=road(0,0,-10,80,3,7.4);
        r=new Road(r.x(),r.z(),r.endX(),r.endZ(),r.kind(),false,true,false,3,100,100,
                new RoadInfo(0,true,false,2,7.4,50,"","","United States of America",true));
        Object b=street(r,-.5,1,98);
        clear(assemble(a,b),98);clear(assemble(b,a),98);
    }

    @Test void shoulderCannotBlockAnUnrelatedTravelLane() throws Exception {
        Object lane=street(road(-80,.5,80,.5,1,7.4),0,.5,92);
        Object shoulder=street(road(4.5,-80,4.5,80,3,7.4),0,.5,94);
        clear(assemble(lane,shoulder),92);
    }

    @Test void buildingAndUpperSupportsCannotOccupyTravelSpace() throws Exception {
        Object lane=street(road(-80,.5,80,.5,1,7.4),0,.5,92);
        Object upper=street(road(4.5,-80,4.5,80,3,7.4),0,.5,99);
        CityBuilding building=new CityBuilding(new Building(1,List.of(new double[]{-20,-20,20,-20,20,20,-20,20}),50,0,""),1234,TERRAIN);
        clear(assemble(List.of(lane,upper),building.sample(.5,.5,1)),92);
    }

    @Test void sixLevelCrossingKeepsItsUndersideOutsideTravelSpace() throws Exception {
        Object a=street(road(-80,.5,80,.5,1,7.4),0,.5,92);
        Object b=street(road(.5,-80,.5,80,3,7.4),0,.5,98);
        CityPlan.Cell c=assemble(a,b);clear(c,92);
        assertTrue(c.state(97,1).is(net.minecraft.world.level.block.Blocks.STONE_BRICKS));
    }

    @Test void farVoxelRetainsEachCrossingSurfaceBeforeClearanceMask() throws Exception {
        Object a=street(road(-80,.5,80,.5,1,7.4),0,.5,92);
        Object b=street(road(.5,-80,.5,80,3,7.4),0,.5,97);
        CityPlan.Cell c=assemble(a,b);
        for(int voxel:new int[]{2,4,8}) for(int y:new int[]{92,97})
            assertFalse(c.state(Math.floorDiv(y,voxel)*voxel+voxel/2,voxel).isAir());
    }
    @Test void thinDeckSurvivesEveryCoarseVoxelAlignment() throws Exception {
        for(int y=80;y<112;y++) {
            Object a=street(road(-80,.5,80,.5,1,7.4),0,.5,y);
            Object b=street(road(.5,-80,.5,80,3,7.4),0,.5,y+5);
            CityPlan.Cell c=assemble(a,b);
            field(c,"parkEdge",true);
            for(int voxel:new int[]{2,4,8,16}) for(int deck:new int[]{y,y+5})
                assertFalse(c.state(Math.floorDiv(deck,voxel)*voxel+voxel/2,voxel).isAir(),
                        "deck="+deck+", voxel="+voxel);
        }
    }

    @Test void negativeWorldCoordinatesAndEndpointReversalKeepRampClearance() throws Exception {
        double x=-6236612,z=-3769900;
        Road a=road(x+72.507248,z-14.363443,x+162.067831,z+37.654068,1,7.4);
        Road b=road(x+199.158578,z+57.104093,x+162.067831,z+37.654068,3,7.4);
        clear(assemble(street(a,x+158.5,z+35.5,97),street(b,x+158.5,z+35.5,98)),97);
    }

}
