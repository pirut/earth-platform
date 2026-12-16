package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CityRoadCutsTest;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityRoadProfilesTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }
    private static class Terrain implements CityPlan.Terrain {
        final Features features;
        final CityRoadProfiles profiles=new CityRoadProfiles(this);
        final Set<String> probes=new HashSet<>();
        boolean urban=true;
        Terrain(Road... roads) { features=new Features(List.of(),List.of(roads)); }
        public int land(int x,int z) { return 64; }
        public int water(int x,int z) { return -100; }
        public double scale(int x,int z) { return 1; }
        public double latitude(int x,int z) { throw new AssertionError("No geographic per-column lookup"); }
        public boolean horizonCities() { return true; }
        public boolean urbanCities() { return urban; }
        public CityRoadProfiles roadProfiles() { return profiles; }
        public Features surroundings(int x,int z,int width) {
            assertEquals(512,width);assertEquals(0,Math.floorMod(x+192,128));assertEquals(0,Math.floorMod(z+192,128));
            probes.add(x+":"+z);return features;
        }
        int y(Road road,double x,double z) { return profiles.profile(road,x,z,features).y(); }
    }
    private static Road road(double x,double z,double u,double v,boolean bridge,int layer) {
        return new Road(x,z,u,v,"primary",false,bridge,false,layer,0,0,
                new RoadInfo(0,false,false,2,7,50,"","","United States of America",true));
    }
    private static Road reverse(Road r) { return new Road(r.endX(),r.endZ(),r.x(),r.z(),r.kind(),r.dirt(),r.bridge(),r.oneWay(),r.layer(),r.after(),r.before(),r.info()); }
    private static CityPlan plan(Terrain t,int x,int z,int step) {
        return CityPlan.build(x,z,step,t,t.features,b->{throw new AssertionError("No buildings");});
    }
    private static BlockState state(CityPlan plan,int x,int z,int y,int step) {
        CityPlan.Cell c=plan.cells[z*16+x];return c==null?null:c.state(y,step);
    }

    @Test void parallelRoadsClippedTogetherKeepTheGroundLaneUnderTheDeck() {
        for (int sign : new int[]{1,-1}) for (boolean rich : new boolean[]{true,false}) {
            var source = CityRoadCutsTest.overlap(sign, rich);
            var single = source.query(sign > 0 ? 20 : -36,120,16);
            var both = source.query(-64,64,128);
            for (Features f : List.of(single,both)) {
                assertEquals(2,f.roads().size());
                Road ground=f.roads().getFirst(), deck=f.roads().getLast();
                assertEquals(100,deck.before());
                assertEquals(88,new Terrain(ground,deck).y(ground,-32*sign,128),"V4 keeps its join");
                Terrain t=new Terrain(ground,deck) {
                    public boolean overtureCities() { return true; }
                };
                for (double z : new double[]{127.5,128.5}) {
                    assertEquals(64,t.y(ground,-32*sign,z));
                    assertEquals(88,t.y(deck,-32*sign,z));
                }
                CityPlan p=plan(t,-16,128,1);
                assertFalse(state(p,8,0,64,1).isAir());
                for (int y=65;y<=68;y++) assertTrue(state(p,8,0,y,1).isAir());
                assertFalse(state(p,8,0,88,1).isAir());
            }
        }
    }

    @Test void adjacentUncutArmStillJoinsAtTheAmbiguousCut() {
        for (int sign : new int[]{1,-1}) {
            var roads=CityRoadCutsTest.overlap(sign,true,true).query(-64,64,128).roads();
            assertEquals(3,roads.size());
            Road deck=roads.stream().filter(Road::bridge).findFirst().orElseThrow();
            Road arm=roads.stream().filter(r -> r.cuts()==null).findFirst().orElseThrow();
            Terrain t=new Terrain(roads.toArray(Road[]::new)) {
                public boolean overtureCities() { return true; }
            };
            // The other lower segment can add clearance. The real arm must still reach the deck.
            int y=t.y(deck,deck.x(),deck.z());
            assertTrue(y>=88);
            assertEquals(y,t.y(arm,arm.x(),arm.z()));
        }
    }

    @Test void v5UsesTheMappedEndpointAtTheJoinThreshold() {
        Road deck=new Road(0,0,320,0,"primary",false,true,false,1,100,0);
        for (double z : new double[]{.8,Math.nextUp(.8)}) {
            // Reconstructing this endpoint from the unit tangent rounds both distances below .8.
            Road lane=road(-160,-4,0,z,false,0);
            Terrain t=new Terrain(lane,deck) {
                public boolean overtureCities() { return true; }
            };
            assertEquals(z<=.8?70:64,t.y(lane,0,z));
        }
    }

    @Test void splitAndCoincidentWaterSpansNeverRestartAnApproach() {
        Road a=road(-200,8.5,-32,8.5,true,1),b=road(-32,8.5,32,8.5,true,1),c=road(32,8.5,200,8.5,true,1);
        Terrain t=new Terrain(a,b,c,reverse(b),road(-80,8.7,80,8.7,true,1)) {
            public int land(int x,int z){return 50;}public int water(int x,int z){return 64;}
        };
        for(int x=-96;x<=96;x++) assertEquals(70,t.y(x< -32?a:x<32?b:c,x+.5,8.5),"split x="+x);
        CityPlan p=plan(t,-16,0,1);
        for(int x=0;x<16;x++) {
            assertFalse(state(p,x,8,70,1).isAir());assertTrue(state(p,x,8,71,1).isAir());
            assertNull(state(p,x,8,60,1),"Water beneath the deck survives");
        }
    }

    @Test void curvedBridgeJoinsStayFlatAndOrderIndependent() {
        Road a=road(-100,-20,0,8.5,true,1),b=road(0,8.5,80,50,true,1),c=road(80,50,160,50,true,1);
        Terrain t=new Terrain(a,b,c){public int water(int x,int z){return 70;}};
        Terrain reversed=new Terrain(reverse(c),reverse(b),reverse(a)){public int water(int x,int z){return 70;}};
        for(Road r:List.of(a,b,c))for(int i=0;i<=20;i++) {
            double x=r.x()+(r.endX()-r.x())*i/20,z=r.z()+(r.endZ()-r.z())*i/20;
            assertEquals(76,t.y(r,x,z));assertEquals(t.y(r,x,z),reversed.y(reverse(r),x,z));
        }
    }

    @Test void bridgesAndMappedLayerTransitionsHaveTraversableGroundApproaches() {
        Road before=road(-240,8.5,-64,8.5,false,0),a=road(-64,8.5,0,8.5,true,1),b=road(0,8.5,64,8.5,true,1),after=road(64,8.5,240,8.5,false,0);
        Terrain t=new Terrain(before,a,b,after);
        int previous=t.y(before,-160,8.5);
        for(int x=-159;x<=160;x++) {
            Road r=x< -64?before:x<0?a:x<64?b:after;
            int y=t.y(r,x,8.5);assertTrue(Math.abs(y-previous)<=1,"ramp step x="+x);previous=y;
            if(Math.floorMod(x,8)==0) assertTrue(Math.abs(y-t.y(r,x-8,8.5))<=1,"1 in 8 grade x="+x);
        }
        assertEquals(64,t.y(before,-160,8.5));assertEquals(70,t.y(a,0,8.5));assertEquals(64,t.y(after,160,8.5));
        assertEquals(t.y(before,-64,8.5),t.y(a,-64,8.5));
        assertEquals(t.y(after,64,8.5),t.y(b,64,8.5));
    }

    @Test void isolatedDryAbutmentsAreIndependentOfWaySplits() {
        Road whole=road(-96,8.5,96,8.5,true,1),a=road(-96,8.5,-72,8.5,true,1),b=road(-72,8.5,0,8.5,true,1),c=road(0,8.5,96,8.5,true,1);
        Terrain one=new Terrain(whole),split=new Terrain(a,b,c);
        for(int x=-96;x<=96;x++) assertEquals(one.y(whole,x,8.5),split.y(x< -72?a:x<0?b:c,x,8.5),"dry split x="+x);
        assertEquals(64,split.y(a,-96,8.5));assertEquals(64,split.y(c,96,8.5));
    }

    @Test void everyCrossingLayerAndLowerRoadAreEmittedWithHeadroom() {
        Road ground=road(8.5,-200,8.5,200,false,0),a=road(-200,8.5,200,8.5,true,1),b=road(8.5,-200,8.5,200,true,2),c=road(-200,8.5,200,8.5,true,3);
        Terrain t=new Terrain(ground,a,b,c);
        CityPlan p=plan(t,0,0,1);
        for(int y:new int[]{64,70,76,82}) assertFalse(state(p,8,8,y,1).isAir(),"surface y="+y);
        for(int y:new int[]{65,66,67,68,71,72,73,74,77,78,79,80}) assertTrue(state(p,8,8,y,1).isAir(),"headroom y="+y);
        assertTrue(p.cells[8*16+8].top()>=82);
    }

    @Test void roundEndcapsAndOverlappingTravelHaveNoBarrier() {
        Road a=road(0,8.5,64,8.5,true,1),b=road(64,8.5,120,8.5,true,1),duplicate=road(0,9,120,9,true,1);
        Terrain t=new Terrain(a,b,duplicate){public int water(int x,int z){return 70;}};
        CityPlan p=plan(t,0,0,1);
        for(int z=6;z<=10;z++)for(int x=0;x<16;x++) assertFalse(state(p,x,z,77,1).is(STONE_BRICK_WALL));
        CityPlan cap=plan(t,-16,0,1);
        assertFalse(state(cap,15,8,77,1).is(STONE_BRICK_WALL),"No wall across an endcap");
        CityPlan join=plan(t,48,0,1);
        for(int z=6;z<=10;z++)assertFalse(state(join,15,z,77,1).is(STONE_BRICK_WALL));
    }

    @Test void pavementUsesSmoothedLongitudinalGradeAndAFlatCrossSection() {
        Road r=road(-256,8.5,256,8.5,false,0);
        Terrain t=new Terrain(r){public int land(int x,int z){return 64+Math.floorDiv(x,32)+(z==8 && x==0?20:0)+Math.abs(z-8)*2;}};
        CityPlan p=plan(t,0,0,1);
        int y=t.y(r,.5,8.5);
        assertTrue(y<70,"Reject the single terrain spike");
        for(int z=6;z<=10;z++) assertFalse(state(p,0,z,y,1).isAir(),"flat cross section z="+z);
        for(int x=-96;x<=96;x+=8) assertTrue(Math.abs(t.y(r,x,8.5)-t.y(r,x+8,8.5))<=1);
    }

    @Test void fixedWindowsNegativeCoordinatesAndFarPlansHaveTheSameDeck() {
        Road r=road(-1024,-7.5,1024,-7.5,true,1);
        // before/after describe clipped continuation; neither end is an invented abutment.
        r=new Road(r.x(),r.z(),r.endX(),r.endZ(),r.kind(),false,true,false,1,100,100,r.info());
        Terrain t=new Terrain(r){public int land(int x,int z){return 50;}public int water(int x,int z){return 64;}};
        for(int x:new int[]{-129,-128,-127,-1,0,1,127,128,129})assertEquals(70,t.y(r,x+.5,-7.5));
        assertEquals(4,t.probes.size(),"Nearby queries reuse their fixed context");
        CityPlan near=plan(t,-128,-16,1),far=plan(t,-128,-32,2);
        assertFalse(state(near,0,8,70,1).isAir());assertFalse(state(far,0,12,70,2).isAir());
    }

    @Test void narrowCrossingsBetweenGridSamplesUseTheActualLowerDeck() {
        Road lower=new Road(4.25,-160,4.25,160,"path",false,false,false,0,0,0);
        Road upper=new Road(-160,8.5,160,8.5,"path",false,true,false,1,100,100);
        Terrain t=new Terrain(lower,upper) {
            public int land(int x,int z){return x==4?76:64;}
        };
        int low=t.y(lower,4.25,8.5),high=t.y(upper,4.25,8.5);
        assertTrue(high-low>=6,"Crossings may fall between the eight-block profile samples");
        CityPlan p=plan(t,0,0,1);
        assertFalse(state(p,4,8,low,1).isAir());assertFalse(state(p,4,8,high,1).isAir());
        for(int y=low+1;y<high-1;y++)assertTrue(state(p,4,8,y,1).isAir());
    }

    @Test void sourceReversalPreservesEveryRenderedStateAcrossWindowEdges() {
        Road a=road(-200,-20,-128,-7.5,true,1),b=road(-128,-7.5,120,-7.5,true,1),c=road(-8,-200,-8,200,true,2);
        Terrain t=new Terrain(a,b,c){public int water(int x,int z){return 70;}};
        Terrain reversed=new Terrain(reverse(c),reverse(b),reverse(a)){public int water(int x,int z){return 70;}};
        for(int x0:new int[]{-144,-128,-16,0}) {
            CityPlan p=plan(t,x0,-16,1),q=plan(reversed,x0,-16,1);
            for(int z=0;z<16;z++)for(int x=0;x<16;x++)for(int y=64;y<88;y++)
                assertEquals(state(p,x,z,y,1),state(q,x,z,y,1),"state order at "+x0+":"+x+":"+z+":"+y);
        }
    }

    private static Road[] denseGrid() {
        List<Road> roads=new ArrayList<>();
        for (int i=-192;i<=320;i+=16) {
            roads.add(new Road(-200,i+.5,330,i+.5,"path",false,false,false,0,0,0));
            roads.add(new Road(i+.5,-200,i+.5,330,"primary",false,false,false,0,0,0));
        }
        return roads.toArray(Road[]::new);
    }

    @Test void denseFlatStreetsReuseTerrainProbesAndKeepTheirGrades() {
        denseGrades(false,3687532828842246144L);
    }

    @Test void denseSlopingStreetsKeepTheBoundedSolverFingerprint() {
        denseGrades(true,8832774642097274037L);
    }

    private static void denseGrades(boolean slope,long expected) {
        AtomicInteger terrainProbes=new AtomicInteger();
        Road[] roads=denseGrid();
        Terrain t=new Terrain(roads) {
            public int land(int x,int z) {
                terrainProbes.incrementAndGet();return 64+(slope?Math.floorDiv(x,40)+Math.floorDiv(z,80):0);
            }
            public int water(int x,int z) { terrainProbes.incrementAndGet();return -100; }
        };
        t.y(roads[0],8,8);
        long fingerprint=0;
        for (Road r : roads) for (int i=0;i<=64;i++) {
            double x=r.x()+(r.endX()-r.x())*i/64,z=r.z()+(r.endZ()-r.z())*i/64;
            if (x>=0 && x<128 && z>=0 && z<128) fingerprint=31*fingerprint+t.y(r,x,z);
        }
        // Captured from the original V4 bounded solver, including all mapped footpaths.
        assertEquals(expected,fingerprint);
        assertTrue(terrainProbes.get()<8000,"Terrain work must follow unique blocks, not smoothing-window overlap: "+terrainProbes);
    }

    @Test void aDistantHighStreetCannotReplaceTheBoundedGradeWithAnUnboundedCone() {
        Road r=road(-200,8.5,330,8.5,false,0);
        Terrain t=new Terrain(r) { public int land(int x,int z) { return x>=160?120:64; } };
        assertEquals(64,t.y(r,0,8.5));
        assertEquals(104,t.y(r,32,8.5));
    }

    @Test void junctionUsesBothCentreVotesAndTheUpperMiddleOfFourteenSamples() {
        Road east=road(0,0,1,0,false,0),south=road(0,0,0,1,false,0);
        // One-block arms keep the other nodes' windows off the junction's eight-block grid.
        // Start with six high samples, including either both centre votes or neither.
        for (boolean highCentre : new boolean[]{false,true}) for (boolean tie : new boolean[]{false,true}) {
            Terrain t=new Terrain(east,south) {
                public int land(int x,int z) {
                    if (z==0 && (Math.abs(x)==8 || Math.abs(x)==16)) return 72;
                    if (z==0 && (highCentre ? x==0 : Math.abs(x)==24)) return 72;
                    return tie && x==0 && z==8 ? 72 : 64;
                }
            };
            assertEquals(tie?72:64,t.y(east,0,0));
        }
    }

    @Test void twoCutsOnOneNodeGiveTheSegmentOnlyOneVote() {
        Road east=road(0,0,.5,0,false,0),south=road(0,0,0,1,false,0);
        Terrain t=new Terrain(east,south) {
            public int land(int x,int z) { return z==0 && x!=0 ? 72 : 64; }
        };
        // Both ends of the short arm join the origin. Its six high offsets stay a minority.
        assertEquals(64,t.y(east,0,0));
    }

    @Test void joinWithinReachOfTwoNodesInOneBucketUsesTheFirstNode() {
        // Opposite corners are more than .8 apart. The third arm can reach either corner.
        Road first=road(.05,.05,.06,.05,false,0),second=road(.75,.75,.75,.76,false,0);
        Road third=road(.76,.11,.77,.11,false,0);
        Terrain t=new Terrain(first,second,third) {
            public int land(int x,int z) { return z==0 ? 72 : 64; }
        };
        assertEquals(72,t.y(third,.76,.11));
        assertEquals(64,t.y(second,.75,.75));
    }

    @Test void smoothingReadsTheLastOffsetWhenItCanStillDecideTheMedian() {
        Road r=road(0,0,1,0,false,0);
        for (boolean high : new boolean[]{false,true}) {
            Terrain t=new Terrain(r) {
                public int land(int x,int z) {
                    return x==0 || x==-8 || x==8 || high && x==24 ? 72 : 64;
                }
            };
            assertEquals(high?72:64,t.y(r,0,0));
        }
    }

    @Test void adjacentCoresShareExactBlockPairsUntilShed() {
        Road r=road(-1024,-7.5,1024,-7.5,false,0);
        AtomicInteger land=new AtomicInteger(),water=new AtomicInteger();
        Terrain t=new Terrain(r) {
            public int land(int x,int z) {
                land.incrementAndGet();
                assertEquals(-8,z);
                return 64+Math.floorDiv(x,32);
            }
            public int water(int x,int z) { water.incrementAndGet();return Integer.MIN_VALUE; }
        };
        // All 65 centres are needed for water. The slope needs three more probes
        // at the high end, while the low end already has four equal samples.
        assertEquals(60,t.y(r,-128,-7.5));
        assertEquals(68,land.get());assertEquals(68,water.get());
        assertEquals(64,t.y(r,0,-7.5));
        assertEquals(84,land.get());assertEquals(84,water.get());
        t.profiles.shed();
        assertEquals(68,t.y(r,128,-7.5));
        assertEquals(152,land.get());assertEquals(152,water.get());
    }

    @Test void concurrentCoresShareOneProbePerBlockAcrossTheOrigin() throws Exception {
        Road r=road(-40,-.5,40,-.5,true,1);
        CountDownLatch ready=new CountDownLatch(4);
        AtomicInteger land=new AtomicInteger(),water=new AtomicInteger();
        Terrain t=new Terrain(r) {
            public Features surroundings(int x,int z,int width) {
                ready.countDown();
                try { assertTrue(ready.await(10,TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return features;
            }
            public int land(int x,int z) { land.incrementAndGet();return 50; }
            public int water(int x,int z) { water.incrementAndGet();return 64; }
        };
        try (ExecutorService workers=Executors.newFixedThreadPool(4)) {
            List<Future<Integer>> results=new ArrayList<>();
            for (int x : new int[]{-1,0}) for (int z : new int[]{-1,0})
                results.add(workers.submit(() -> t.y(r,x+.5,z+.5)));
            for (Future<Integer> result : results) assertEquals(70,result.get(10,TimeUnit.SECONDS));
        }
        // Four equal samples already fix each median, including at either end.
        // All four cores share just the eleven mandatory centres from -40 to +40.
        assertEquals(11,land.get());assertEquals(11,water.get());
    }

    @Test void failedWaterReadNeverPublishesAPartialPair() {
        Road r=road(-40,-.5,40,-.5,true,1);
        AtomicInteger water=new AtomicInteger();
        Terrain t=new Terrain(r) {
            public int water(int x,int z) {
                if (water.incrementAndGet()==1) throw new IllegalStateException("missing water");
                return 70;
            }
        };
        assertThrows(IllegalStateException.class,() -> t.y(r,0,-.5));
        assertEquals(76,t.y(r,0,-.5));
        assertEquals(76,t.y(r,-1,-.5));
        assertEquals(12,water.get());
    }

    @Test void concurrentWorkersShareOneContextConstruction() throws Exception {
        AtomicInteger contexts=new AtomicInteger();
        CountDownLatch ready=new CountDownLatch(8),start=new CountDownLatch(1);
        Terrain t=new Terrain(denseGrid()) {
            public Features surroundings(int x,int z,int width) {
                contexts.incrementAndGet();return super.surroundings(x,z,width);
            }
        };
        ExecutorService workers=Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for (int i=0;i<8;i++) results.add(workers.submit(() -> {
                ready.countDown();assertTrue(start.await(10,TimeUnit.SECONDS));
                return t.y(t.features.roads().get(0),8,8);
            }));
            assertTrue(ready.await(10,TimeUnit.SECONDS));start.countDown();
            for (Future<Integer> result : results) assertEquals(64,result.get(10,TimeUnit.SECONDS));
            assertEquals(1,contexts.get());
        } finally { start.countDown();workers.shutdownNow(); }
    }

    @Test void failedContextConstructionCanBeRetriedAndThenCached() {
        AtomicInteger contexts=new AtomicInteger();
        Road r=road(-200,8.5,330,8.5,false,0);
        Terrain t=new Terrain(r) {
            public Features surroundings(int x,int z,int width) {
                if (contexts.incrementAndGet()==1) throw new IllegalStateException("fixture source failure");
                return super.surroundings(x,z,width);
            }
        };
        assertEquals("fixture source failure",assertThrows(IllegalStateException.class,() -> t.y(r,8,8)).getMessage());
        assertEquals(64,t.y(r,8,8));assertEquals(64,t.y(r,16,8));assertEquals(2,contexts.get());
    }

    @Test void oldStylesRetainTheirOriginalBridgeRampAndNeverQueryProfiles() {
        Road r=road(0,8.5,128,8.5,true,1);
        Terrain t=new Terrain(r){public Features surroundings(int x,int z,int w){throw new AssertionError("old style queried V4 context");}};
        t.urban=false;
        CityPlan p=plan(t,0,0,1);
        assertFalse(state(p,0,8,65,1).isAir());assertTrue(state(p,0,8,66,1).isAir());
        assertFalse(state(p,15,8,69,1).isAir());
    }

    private static Road avenue(int lanes, boolean reverse) {
        return new Road(reverse ? 128 : -128,8.5,reverse ? -128 : 128,8.5,"secondary",false,false,true,0,0,0,
                new RoadInfo(reverse ? -1 : 1,false,false,lanes,0,0,"","","United States",true));
    }

    @Test void coincidentAvenuesPreferMappedLaneCountButKeepBothFootprintsAndGrades() {
        for (int mask=0;mask<4;mask++) {
            Road inferred = avenue(0,(mask&1)!=0), mapped = avenue(1,(mask&2)!=0);
            for (Road[] roads : List.of(new Road[]{mapped,inferred},new Road[]{inferred,mapped})) {
                Terrain t = new Terrain(roads) {
                    public boolean overtureCities() { return true; }
                    public int land(int x,int z) { return 64+Math.floorDiv(x,8); }
                };
                var p = plan(t,0,0,1);
                for (int x=0;x<16;x++) {
                    int y = t.y(mapped,x+.5,8.5);
                    assertEquals(64+Math.round((x+.5)/8),y,"Interpolated grade at x=" + x);
                    assertEquals(y,t.y(inferred,x+.5,8.5));
                    assertTrue(state(p,x,8,y,1).is(GRAY_CONCRETE),"One mapped lane wins the centre tie");
                    assertTrue(state(p,x,10,y,1).is(GRAY_CONCRETE),"The wider inferred lane still beats a verge");
                    assertTrue(state(p,x,11,y,1).is(SMOOTH_STONE),"Mapped sidewalk wins a verge tie");
                    assertTrue(state(p,x,12,y,1).is(SMOOTH_STONE),"Outer inferred sidewalk survives");
                }
                assertEquals(1,t.probes.size());
            }
        }
    }

    @Test void gradeClearanceUsesTheSameWiderV5RadiusAsThePavement() {
        Road lower = avenue(0,false), upper = road(0,11.75,16,11.75,true,1);
        // This short deck is within one block of the new carriageway, beyond the V4 constraint.
        assertEquals(65,new Terrain(lower,upper).y(upper,8,11.75));
        for (Road[] roads : List.of(new Road[]{lower,upper},new Road[]{reverse(upper),avenue(0,true)})) {
            Terrain t = new Terrain(roads) { public boolean overtureCities() { return true; } };
            assertEquals(70,t.y(upper,8,11.75));
            var p = plan(t,0,0,1);
            assertTrue(state(p,8,10,64,1).is(GRAY_CONCRETE));
            for (int y=65;y<=68;y++) assertTrue(state(p,8,10,y,1).isAir());
            assertFalse(state(p,8,10,70,1).isAir());
        }
    }
}
