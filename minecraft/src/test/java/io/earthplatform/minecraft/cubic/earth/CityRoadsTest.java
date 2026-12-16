package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadCuts;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityRoadsTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Plain implements CityPlan.Terrain {
        boolean horizon = true;
        int scales;
        @Override public int land(int x,int z) { return 64; }
        @Override public int water(int x,int z) { return -100; }
        @Override public double latitude(int x,int z) { fail("Road painting must not query per-cell geography"); return 0; }
        @Override public double scale(int x,int z) { scales++; return 1; }
        @Override public boolean horizonCities() { return horizon; }
    }

    private static RoadInfo info(String country, boolean urban, int direction, int lanes, double width, int speed) {
        return new RoadInfo(direction,false,false,lanes,width,speed,"","",country,urban);
    }

    private static Road road(String kind, RoadInfo info) {
        return new Road(-64,8.5,128,8.5,kind,false,false,info != null && info.direction() != 0,0,0,0,info);
    }

    private static CityPlan plan(Plain terrain, int x, int step, Road... roads) {
        return CityPlan.build(x,0,step,terrain,new Features(List.of(),List.of(roads)),f -> {
            throw new AssertionError("No buildings in this road fixture");
        });
    }

    private static Block paint(CityRoads p,double side,double along) {
        return p.paving(Math.abs(side),side,along,1,0,false,1);
    }

    private static Road arm(double z, double dx, double dz, int layer, RoadCuts cuts) {
        return new Road(0,z,dx,z+dz,"primary",false,layer>0,false,layer,
                layer>0 && cuts!=null && cuts.start()!=0 ? 100 : 0,
                layer>0 && cuts!=null && cuts.end()!=0 ? 100 : 0,null,cuts);
    }

    private static Road reversedArm(Road a) {
        return new Road(a.endX(),a.endZ(),a.x(),a.z(),a.kind(),a.dirt(),a.bridge(),a.oneWay(),
                a.layer(),a.after(),a.before(),a.info(),new RoadCuts(a.cuts().end(),a.cuts().start()));
    }

    @Test void canonicalOrientationSwapsBothCutsAlongWithDistancesAndDirection() {
        Road input=new Road(20,-2,-8,-1,"primary",false,true,true,1,100,24,
                info("Japan",false,1,2,6,40),new RoadCuts(2,-1));
        Road r=CityRoads.canonical(input);
        assertEquals(new RoadCuts(-1,2),r.cuts());
        assertEquals(24,r.before());
        assertEquals(100,r.after());
        assertEquals(-1,r.info().direction());
        assertSame(r,CityRoads.canonical(r));
        Road plain=arm(0,32,0,0,null);
        Road first=arm(0,32,0,0,new RoadCuts(1,0));
        Road both=arm(0,32,0,0,new RoadCuts(1,2));
        Road other=arm(0,32,0,0,new RoadCuts(4,0));
        assertTrue(CityPlan.V5_ROAD_ORDER.compare(first,both)<0);
        assertTrue(CityPlan.V5_ROAD_ORDER.compare(both,other)<0);
        assertTrue(CityPlan.V5_ROAD_ORDER.compare(other,plain)<0);
    }

    @Test void parallelCutRequiresMatchingTileSideAndSignedInwardArms() {
        RoadCuts west=new RoadCuts(1,0);
        Road ground=arm(0,64,0,0,west);
        for (double z : new double[]{0,.5,.8}) {
            Road deck=arm(z,32,0,1,new RoadCuts(5,0));
            for (Road a : List.of(ground,reversedArm(ground))) for (Road b : List.of(deck,reversedArm(deck))) {
                assertFalse(CityRoads.joinedEndpoints(a,b));
                assertFalse(CityRoads.joinedEndpoints(b,a));
                assertFalse(CityRoads.joinedEndpoints(CityRoads.canonical(a),CityRoads.canonical(b)));
            }
        }
        assertTrue(CityRoads.joinedEndpoints(ground,arm(.8,32,0,1,null)));
        assertFalse(CityRoads.joinedEndpoints(ground,arm(Math.nextUp(.8),32,0,1,null)));
        for (RoadCuts cuts : List.of(new RoadCuts(0,1),new RoadCuts(-1,0),new RoadCuts(4,0),
                new RoadCuts(17,0),new RoadCuts((1L<<18)|1,0)))
            assertTrue(CityRoads.joinedEndpoints(ground,arm(0,32,0,1,cuts)));
        assertTrue(CityRoads.joinedEndpoints(ground,arm(0,-32,0,1,west)));
        assertTrue(CityRoads.joinedEndpoints(ground,arm(0,64,0,1,west)),"The other ends meet uncut");
        assertFalse(CityRoads.joinedEndpoints(arm(0,64,0,0,new RoadCuts(1,2)),
                arm(0,64,0,1,new RoadCuts(1,2))));
    }

    @Test void onlyLongParallelGroundToElevatedPairsAreSeparated() {
        RoadCuts cut=new RoadCuts(1,0);
        Road ground=arm(0,64,0,0,cut), deck=arm(0,32,0,1,cut);
        for (double length : new double[]{Math.nextDown(8d),8,Math.nextUp(8d)}) {
            assertEquals(length<8,CityRoads.joinedEndpoints(ground,arm(0,length,0,1,cut)));
            assertEquals(length<8,CityRoads.joinedEndpoints(deck,arm(0,length,0,0,cut)));
        }
        for (double dx : new double[]{96.99,97,97.01})
            assertEquals(dx<=97,CityRoads.joinedEndpoints(ground,arm(0,dx,Math.sqrt(10000-dx*dx),1,cut)));
        for (double bad : new double[]{Double.NaN,Double.POSITIVE_INFINITY})
            assertTrue(CityRoads.joinedEndpoints(ground,arm(0,bad,0,1,cut)));
        assertTrue(CityRoads.joinedEndpoints(deck,arm(0,64,0,2,cut)));
        assertTrue(CityRoads.joinedEndpoints(deck,arm(0,64,0,-1,cut)));
        assertTrue(CityRoads.joinedEndpoints(ground,arm(0,32,0,0,cut)));
        Road bridge=new Road(0,0,64,0,"primary",false,true,false,0,100,0,null,cut);
        assertTrue(CityRoads.joinedEndpoints(deck,bridge));
        assertTrue(CityRoads.joinedEndpoints(ground,bridge));
    }

    @Test void measuredWidthAndLanesOverrideFallbackAndScaleInMetres() {
        var road = road("primary",info("United States of America",true,0,4,11.2,50));
        var a = CityRoads.design(road,6,1);
        var b = CityRoads.design(road,6,2);
        assertEquals(4,a.lanes);
        assertEquals(5.6,a.radius,1e-9);
        assertEquals(2.8,a.laneWidth,1e-9);
        assertEquals(a.radius / 2,b.radius,1e-9);
        assertEquals(a.laneWidth / 2,b.laneWidth,1e-9);
        assertEquals(a.radius,a.travelRadius,"A mapped width must not gain an inferred shoulder");
    }

    @Test void suppliedSpeedSelectsTheContextualAmericanLaneWidth() {
        var low = CityRoads.design(road("primary",info("United States of America",true,0,0,0,45)),6,1);
        var medium = CityRoads.design(road("primary",info("United States of America",true,0,0,0,70)),6,1);
        var high = CityRoads.design(road("primary",info("United States of America",true,0,0,0,90)),6,1);
        assertEquals(3.048,low.laneWidth,1e-9);
        assertEquals(3.3528,medium.laneWidth,1e-9);
        assertEquals(3.6576,high.laneWidth,1e-9);
    }

    @Test void regionColoursDoNotAssumeAllLeftDrivingRoadsHaveBritishMarkings() {
        for (String country : List.of("United States of America","United Kingdom","France","Japan","Australia","")) {
            var p = CityRoads.design(road("secondary",info(country,true,0,2,7,50)),5,1);
            assertSame(country.startsWith("United States") ? YELLOW_TERRACOTTA : WHITE_CONCRETE,paint(p,0,0));
            assertEquals(List.of("United Kingdom","Japan","Australia").contains(country),p.leftDriving);
        }
    }

    @Test void americanMultilaneTwoWayCentreIsContinuousButOtherLaneLinesStayBroken() {
        for (int lanes : new int[]{4,6,8,12}) {
            var p = CityRoads.design(road("primary",info("United States of America",true,0,lanes,lanes*3.5,50)),6,1);
            for (double along : new double[]{-20,-5,0,3.048,5,12,20})
                assertSame(YELLOW_TERRACOTTA,paint(p,0,along),"Continuous opposing-flow separator: " + lanes);
            assertSame(WHITE_CONCRETE,paint(p,p.laneWidth,0));
            assertSame(GRAY_CONCRETE,paint(p,p.laneWidth,5),"Same-direction separators still have gaps");
            assertSame(GRAY_CONCRETE,p.paving(0,0,5,1,0,false,2),"No centre paint at coarse LOD");
            assertSame(GRAY_CONCRETE,p.paving(0,0,5,1,0,true,1),"No centre paint in a junction core");
        }
        var twoLane = CityRoads.design(road("secondary",info("United States of America",true,0,2,7,50)),5,1);
        assertSame(YELLOW_TERRACOTTA,paint(twoLane,0,0));
        assertSame(GRAY_CONCRETE,paint(twoLane,0,5),"Two-lane roads keep dashed yellow");
        var oneWay = CityRoads.design(road("primary",info("United States of America",true,1,4,14,50)),6,1);
        assertSame(WHITE_CONCRETE,paint(oneWay,0,0));
        assertSame(GRAY_CONCRETE,paint(oneWay,0,5));
        for (int lanes : new int[]{3,5}) {
            var odd = CityRoads.design(road("primary",info("United States of America",true,0,lanes,lanes*3.5,50)),6,1);
            assertSame(GRAY_CONCRETE,paint(odd,0,0));
            assertSame(GRAY_CONCRETE,paint(odd,1.75,0));
        }
    }

    @Test void britishCentreAndLaneDashesHaveDifferentModulesAndUseSuppliedSpeed() {
        var low = CityRoads.design(road("secondary",info("United Kingdom",true,0,4,13,50)),5,1);
        assertSame(WHITE_CONCRETE,paint(low,0,1.5)); // 2 m centre mark
        assertSame(GRAY_CONCRETE,paint(low,3.25,1.5)); // 1 m lane mark
        var high = CityRoads.design(road("secondary",info("United Kingdom",true,0,4,13,70)),5,1);
        assertSame(WHITE_CONCRETE,paint(high,0,2.5)); // 3 m centre mark above 40 mph
        assertSame(GRAY_CONCRETE,paint(high,3.25,2.5)); // 2 m lane mark
    }

    @Test void oneWayDirectionChoosesTheYellowAmericanEdgeWithoutAnOpposingCentreline() {
        for (int direction : new int[]{-1,1}) {
            var p = CityRoads.design(road("motorway",info("United States of America",false,direction,2,8,100)),8,1);
            double edge = p.travelRadius - .3;
            assertSame(YELLOW_TERRACOTTA,paint(p,edge*direction,0));
            assertSame(WHITE_CONCRETE,paint(p,-edge*direction,0));
            assertSame(WHITE_CONCRETE,paint(p,0,0),"Same-direction lanes have a white separator");
        }
    }

    @Test void drivingSideAndOneWaySignPlaceTheOuterShoulderWithoutMovingLaneCentres() {
        for (String country : List.of("United States of America","United Kingdom","Japan","Australia","India")) {
            for (int direction : new int[]{-1,1}) {
                var p = CityRoads.design(road("motorway",info(country,false,direction,2,0,100)),8,1);
                double innerSign = (p.leftDriving ? -1 : 1) * direction;
                double side = p.travelRadius + 1;
                assertFalse(p.contains(side,side*innerSign),"Narrower median-side shoulder: " + country);
                assertTrue(p.contains(side,-side*innerSign),"Wider outer shoulder: " + country);
                assertEquals(p.laneWidth,p.travelRadius,1e-9,"Two lanes remain centred on the mapped line");
            }
        }
    }

    @Test void halfOpenPaintTiesKeepExactlyOneVoxelAtIntegerAxisCentres() {
        var p = CityRoads.design(road("secondary",info("United States of America",true,0,2,7,50)),5,1);
        assertSame(YELLOW_TERRACOTTA,paint(p,-.5,0));
        assertSame(GRAY_CONCRETE,paint(p,.5,0));
        var axis = new Road(-64,8,128,8,"secondary",false,false,false,0,0,0,
                info("United States of America",true,0,2,7,50));
        var rendered = plan(new Plain(),0,1,axis);
        assertTrue(rendered.cells[8*16].state(64,1).is(YELLOW_TERRACOTTA));
        assertTrue(rendered.cells[7*16].state(64,1).is(GRAY_CONCRETE));
    }

    @Test void pathsDirtAccessLanesAndResidentialStreetsHaveNoInventedPaint() {
        var residential = CityRoads.design(road("minor",info("United States of America",true,0,0,0,30)),3,1);
        var path = CityRoads.design(road("path",info("United States of America",true,0,2,6,30)),1,1);
        var access = CityRoads.design(road("service",new RoadInfo(0,false,false,0,0,10,
                "","driveway","United States of America",true)),2,1);
        var dirtRoad = new Road(-64,8.5,128,8.5,"secondary",true,false,false,0,0,0,
                info("United States of America",true,0,2,7,50));
        var dirt = CityRoads.design(dirtRoad,5,1);
        for (CityRoads p : List.of(residential,path,access,dirt)) {
            assertFalse(p.marked);
            for (double side = -p.radius; side <= p.radius; side += .25) {
                assertNotSame(WHITE_CONCRETE,paint(p,side,0));
                assertNotSame(YELLOW_TERRACOTTA,paint(p,side,0));
            }
        }
        assertSame(COARSE_DIRT,paint(dirt,0,0));
        assertSame(STONE_BRICKS,paint(path,0,0));
        assertSame(ANDESITE,paint(access,0,0));
    }

    @Test void unknownOddTwoWayAllocationGetsNoInventedCentreTurnLane() {
        var p = CityRoads.design(road("primary",info("United States of America",true,0,3,10,50)),6,1);
        assertEquals(3,p.lanes);
        assertSame(GRAY_CONCRETE,paint(p,0,0));
        assertSame(GRAY_CONCRETE,paint(p,10.0/6,0));
    }

    @Test void rampDefaultsToOneLaneAndHasNoSidewalkOrCrosswalk() {
        var p = CityRoads.design(road("primary",new RoadInfo(1,true,false,0,0,60,
                "primary_link","","United States of America",true)),6,1);
        assertEquals(1,p.lanes);
        assertFalse(p.sidewalk);
        assertFalse(p.crossings());
        assertSame(GRAY_CONCRETE,paint(p,0,0));
    }

    @Test void profilesStayInsideTheSourceMarginEvenForOversizeMappedWidths() {
        for (double scale : new double[]{.2,.55,1,2.5,10}) for (String country : List.of("United States of America","Japan","")) {
            var p = CityRoads.design(road("primary",info(country,true,0,12,200,50)),6,scale);
            assertTrue(p.extent <= 18);
            assertTrue(p.travelRadius <= p.radius);
        }
    }

    @Test void worldProjectedPhaseIsStableThroughClippingAndGeometryReversal() {
        double dx = .6, dz = .8;
        assertEquals(CityRoads.phase(31,57,dx,dz),CityRoads.phase(31,57,-dx,-dz),1e-9);
        var info = info("United States of America",true,0,2,7,50);
        var full = new Road(-64,-64,128,128,"secondary",false,false,false,0,0,0,info);
        var clipped = new Road(-16,-16,64,64,"secondary",false,false,false,0,0,0,info);
        var reversed = new Road(64,64,-16,-16,"secondary",false,false,false,0,0,0,info);
        var a = plan(new Plain(),0,1,full);
        var b = plan(new Plain(),0,1,clipped);
        var c = plan(new Plain(),0,1,reversed);
        for (int i=0;i<256;i++) {
            assertEquals(a.cells[i] == null ? null : a.cells[i].state(64,1),b.cells[i] == null ? null : b.cells[i].state(64,1));
            // A centre stripe is half open in segment-local side, so geometry reversal changes
            // the selected neighbour only at an exact paint tie; this fixture avoids those ties.
            assertEquals(a.cells[i] == null ? null : a.cells[i].state(64,1),c.cells[i] == null ? null : c.cells[i].state(64,1));
        }
    }

    @Test void coarseRoadsAndJunctionCentresHaveSolidPaving() {
        var r = road("secondary",info("United States of America",true,0,2,7,50));
        var profile = CityRoads.design(r,5,1);
        for (int step : new int[]{2,4,8,16}) for (double side=-3;side<=3;side+=.5)
            assertSame(GRAY_CONCRETE,profile.paving(Math.abs(side),side,0,1,0,false,step));
        assertSame(GRAY_CONCRETE,profile.paving(0,0,0,1,0,true,1));
        var cross = new Road(8.5,-64,8.5,128,"secondary",false,false,false,0,0,0,r.info());
        var p = plan(new Plain(),0,1,r,cross);
        assertTrue(p.cells[8*16+8].state(64,1).is(GRAY_CONCRETE));
        assertTrue(p.cells[8*16+13].state(64,1).is(WHITE_CONCRETE),"Inferred approach crossing outside junction core");
    }

    @Test void aSimpleMappedBendDoesNotInventAnApproachCrosswalk() {
        var info = info("United States of America",true,0,2,7,50);
        var first = new Road(-64,8.5,8.5,8.5,"secondary",false,false,false,0,0,0,info);
        var second = new Road(8.5,8.5,8.5,128,"secondary",false,false,false,0,0,0,info);
        var p = plan(new Plain(),0,1,first,second);
        assertTrue(p.cells[8*16+3].state(64,1).is(GRAY_CONCRETE));
    }

    // Non-axis-aligned, shared mapped endpoints reproduce computed offsets just beyond length
    // (about 1e-14 blocks) and a reconstructed node of 7.999999999999986 instead of 8.
    private static Road[] diagonalNode(int arms) {
        double[][] ends = {{-64.123,-40.456},{80.123,56.456},{56.456,-64.123},{-40.456,80.123}};
        Road[] roads = new Road[arms];
        for (int i=0;i<arms;i++) roads[i] = new Road(ends[i][0],ends[i][1],8,8,
                "secondary",false,false,false,0,0,0,info("United States of America",true,0,2,7,50));
        return roads;
    }

    private static Road reversed(Road r) {
        return new Road(r.endX(),r.endZ(),r.x(),r.z(),r.kind(),r.dirt(),r.bridge(),r.oneWay(),
                r.layer(),r.after(),r.before(),r.info());
    }

    private static void assertSamePlan(CityPlan expected, CityPlan actual) {
        for (int i=0;i<256;i++) {
            var a = expected.cells[i];
            var b = actual.cells[i];
            assertEquals(a == null,b == null,"Cell presence: " + i);
            if (a == null) continue;
            assertEquals(a.top(),b.top(),"Surface level: " + i);
            for (int y=62;y<=70;y++) assertEquals(a.state(y,1),b.state(y,1),"Paint/grade at cell " + i + ", y=" + y);
        }
    }

    private static void assertNodeOrders(Plain terrain, CityPlan expected, Road[] roads, int at) {
        if (at == roads.length) {
            assertSamePlan(expected,plan(terrain,0,1,roads));
            return;
        }
        for (int i=at;i<roads.length;i++) {
            Road tmp = roads[at]; roads[at] = roads[i]; roads[i] = tmp;
            assertNodeOrders(terrain,expected,roads,at+1);
            tmp = roads[at]; roads[at] = roads[i]; roads[i] = tmp;
        }
    }

    @Test void sharedDiagonalTAndFourWayNodesKeepLevelUnpaintedCoresAndStripedApproaches() {
        var grade = new Plain() {
            @Override public int land(int x,int z) { return x < 8 || z < 8 ? 63 : 65; }
        };
        for (int arms : new int[]{3,4}) {
            Road[] roads = diagonalNode(arms);
            var p = plan(grade,0,1,roads);
            for (int z=7;z<=8;z++) for (int x=7;x<=8;x++) {
                assertEquals(65,p.cells[z*16+x].top(),"Grade is anchored at mapped (8,8)");
                assertTrue(p.cells[z*16+x].state(65,1).is(GRAY_CONCRETE),"No longitudinal paint in the core");
                assertTrue(p.cells[z*16+x].state(66,1).isAir());
            }
            assertTrue(p.cells[3*16+8].state(65,1).is(WHITE_CONCRETE),"White approach stripe");
            assertTrue(p.cells[3*16+9].state(65,1).is(GRAY_CONCRETE),"Asphalt gap beside the stripe");
            for (int mask=0;mask<(1<<arms);mask++) {
                Road[] directed = roads.clone();
                for (int i=0;i<arms;i++) if ((mask & (1<<i)) != 0) directed[i] = reversed(directed[i]);
                assertNodeOrders(grade,p,directed,0);
            }
        }
    }

    @Test void duplicateArmsAndIneligibleThirdArmsCannotPromoteABendToACrossing() {
        Road[] node = diagonalNode(3);
        Road a = node[0], bend = node[2], third = node[1];
        Road duplicate = new Road(-136.246,-88.912,8,8,"secondary",false,false,false,0,0,0,a.info());
        var ramp = new RoadInfo(0,true,false,2,7,50,"secondary_link","","United States of America",true);
        var expressway = new RoadInfo(0,false,true,2,7,50,"","","United States of America",true);
        for (Road extra : List.of(duplicate,
                new Road(third.x(),third.z(),8,8,"secondary",false,false,false,1,0,0,third.info()),
                new Road(third.x(),third.z(),8,8,"secondary",false,true,false,0,0,0,third.info()),
                new Road(third.x(),third.z(),8,8,"secondary",true,false,false,0,0,0,third.info()),
                new Road(third.x(),third.z(),8,8,"secondary",false,false,false,0,0,0,ramp),
                new Road(third.x(),third.z(),8,8,"secondary",false,false,false,0,0,0,expressway))) {
            var p = plan(new Plain(),0,1,a,bend,extra);
            assertTrue(p.cells[2*16+8].state(64,1).is(GRAY_CONCRETE),"Two eligible arms do not create a crossing");
            assertNodeOrders(new Plain(),p,new Road[]{a,bend,extra},0);
        }
        var simple = plan(new Plain(),0,1,a,bend);
        assertTrue(simple.cells[2*16+8].state(64,1).is(GRAY_CONCRETE));
    }

    @Test void finiteSegmentToleranceDoesNotCreateJunctionsPastMappedEnds() {
        var info = info("United States of America",true,0,2,7,50);
        for (double gap : new double[]{1e-5,.25,2}) {
            var first = new Road(-64,1.5,1.5-gap,1.5,"secondary",false,false,false,0,0,0,info);
            var second = new Road(1.5,-64,1.5,128,"secondary",false,false,false,0,0,0,info);
            var p = plan(new Plain(),0,1,first,second);
            assertTrue(p.cells[1*16+1].state(64,1).is(YELLOW_TERRACOTTA),"No paint suppression beyond end: " + gap);
            assertSamePlan(p,plan(new Plain(),0,1,second,first));
        }
    }

    @Test void shallowCulvertKeepsPlainPavingInsteadOfWaterbornePaint() {
        var ditch = new Plain() {
            @Override public int land(int x,int z) { return x == 0 ? 63 : 64; }
            @Override public int water(int x,int z) { return x == 0 ? 64 : -100; }
        };
        var r = road("secondary",info("United States of America",true,0,2,7,50));
        var p = plan(ditch,0,1,r);
        assertTrue(p.cells[8*16].state(65,1).is(GRAY_CONCRETE));
    }

    @Test void bridgeKeepsItsWaterAndDoesNotAcquireInferredCrossingsOrSidewalks() {
        var bridge = new Road(-64,8.5,128,8.5,"secondary",false,true,false,1,100,100,
                info("United States of America",true,0,2,7,50));
        var design = CityRoads.design(bridge,5,1);
        assertFalse(design.sidewalk);
        assertFalse(design.crossings());
        var river = new Plain() {
            @Override public int land(int x,int z) { return 55; }
            @Override public int water(int x,int z) { return 64; }
        };
        var p = plan(river,0,1,bridge);
        assertNull(p.cells[8*16+6].state(64,1),"Water below the genuine bridge deck survives");
        var untagged = new Road(-64,8.5,128,8.5,"secondary",false,false,false,0,0,0,bridge.info());
        assertSame(CityPlan.EMPTY,plan(river,0,1,untagged));
    }

    @Test void regionMetadataCannotChangeLegacyRenderingAndScaleIsSampledOnce() {
        var plain = new Plain();
        plain.horizon = false;
        var tagged = road("primary",info("Japan",true,0,6,20,30));
        var legacy = new Road(tagged.x(),tagged.z(),tagged.endX(),tagged.endZ(),tagged.kind(),
                false,false,false,0,0,0);
        var a = plan(plain,0,1,legacy);
        var b = plan(plain,0,1,tagged);
        for (int i=0;i<256;i++) for (int y=63;y<=70;y++)
            assertEquals(a.cells[i] == null ? null : a.cells[i].state(y,1),b.cells[i] == null ? null : b.cells[i].state(y,1));
        var horizon = new Plain();
        plan(horizon,0,1,tagged,road("secondary",info("Australia",true,0,2,7,50)));
        assertEquals(1,horizon.scales);
    }

    private static final String US = "United States";

    private static CityRoads v5(Road r, double scale) {
        return CityRoads.design(r, CityPlan.rank(r.kind()), scale, true);
    }

    @Test void onlyUnmeasuredOrdinaryUrbanOneWaySecondariesGainTwoCompactLanes() {
        for (String country : List.of(US,"Japan","")) for (int speed : new int[]{0,1,50})
            for (int direction : new int[]{-1,0,1}) {
                var i = info(country,true,direction,0,0,speed);
                var r = new Road(-64,8,64,8,"secondary",false,false,direction == 0,0,0,0,i);
                assertEquals(1,CityRoads.design(r,5,1).lanes);
                for (double scale : new double[]{.1,.5,1,2.5,10}) {
                    var p = v5(r,scale);
                    assertEquals(2,p.lanes);
                    assertEquals(Math.clamp(2.75/scale,.5,16),p.radius,1e-9);
                    assertTrue(p.extent <= 18);
                }
            }

        var i = info(US,true,1,0,0,0);
        for (Road r : List.of(new Road(0,0,64,0,"secondary",false,false,true,0,0,0),
                road("secondary",info(US,true,0,0,0,0)),
                road("secondary",info(US,false,1,0,0,0)),road("secondary",info(US,true,1,1,0,0)),
                road("secondary",info(US,true,1,3,0,0)),road("secondary",info(US,true,1,0,8,0)),
                road("secondary",info(US,true,1,-1,0,0)),road("secondary",info(US,true,1,0,-1,0)),
                road("secondary",info(US,true,1,0,Double.NaN,0)),road("secondary",info(US,true,1,0,0,-1)),
                road("secondary",info(US,true,1,0,0,51)),road("secondary",info(US,true,1,0,0,90)),
                road("secondary",new RoadInfo(1,true,false,0,0,0,"","",US,true)),
                road("secondary",new RoadInfo(1,false,true,0,0,0,"","",US,true)),
                road("secondary",new RoadInfo(1,false,false,0,0,0,"","alley",US,true)),
                road("secondary",new RoadInfo(1,false,false,0,0,0,"living_street","",US,true)),
                road("secondary",new RoadInfo(1,false,false,0,0,0,"link","",US,true)),
                road("secondary",new RoadInfo(1,false,false,0,0,0,"secondary_link","",US,true)),
                new Road(0,0,64,0,"secondary",true,false,true,0,0,0,i),
                new Road(0,0,64,0,"secondary",false,true,true,0,0,0,i),
                new Road(0,0,64,0,"secondary",false,false,true,1,0,0,i),
                new Road(0,0,64,0,"secondary",false,false,true,-1,0,0,i),
                road("path",i),road("residential",i),road("tertiary",i),road("primary",i))) {
            var old = CityRoads.design(r,CityPlan.rank(r.kind()),1);
            var now = v5(r,1);
            assertEquals(old.lanes,now.lanes,r::toString);
            assertEquals(old.radius,now.radius,r::toString);
            assertEquals(old.extent,now.extent,r::toString);
        }
        assertEquals(1,CityRoads.design(road("secondary",i),4,1,true).lanes);
        assertEquals(1,CityRoads.design(road("tertiary",i),5,1,true).lanes);
    }

    @Test void edgeLinesUseTravelAndShoulderBlocksButNeverCurbsOrRamps() {
        for (int direction : new int[]{-1,1}) {
            var rural = road("secondary",info(US,false,direction,1,0,50));
            for (var p : List.of(v5(rural,1), v5(road("secondary",info(US,false,direction,2,8.99,50)),1),
                    v5(road("primary",info(US,true,direction,3,12,90)),1),
                    v5(road("primary",new RoadInfo(direction,true,true,1,0,90,"","",US,true)),.5))) {
                assertTrue(p.marked);
                for (int sign : new int[]{-1,1}) assertSame(GRAY_CONCRETE,paint(p,sign*(p.travelRadius-.3),0));
            }
            for (var p : List.of(v5(rural,.65/.75), v5(road("secondary",info(US,false,direction,2,9,50)),1),
                    v5(road("primary",info(US,false,direction,2,7,80)),1.5),
                    v5(road("motorway",info(US,true,direction,2,0,40)),1),
                    v5(road("secondary",new RoadInfo(direction,false,true,2,7,40,"","",US,true)),1))) {
                double left = direction * (p.travelRadius - Math.min(.5,.3/p.scale));
                assertSame(YELLOW_TERRACOTTA,paint(p,left,0));
                assertSame(WHITE_CONCRETE,paint(p,-left,0));
                assertSame(p.lanes == 1 ? GRAY_CONCRETE : WHITE_CONCRETE,paint(p,0,0));
                assertSame(GRAY_CONCRETE,p.paving(Math.abs(left),left,0,1,0,false,2));
            }
        }
    }

    @Test void v5KeepsHalfOpenTiesDashPhaseAndOneBlockOfTangentAtRoundCaps() {
        var avenue = v5(road("secondary",info(US,true,1,0,0,0)),1);
        assertSame(WHITE_CONCRETE,paint(avenue,-.5,0));
        assertSame(GRAY_CONCRETE,paint(avenue,.5,0));
        assertSame(GRAY_CONCRETE,paint(avenue,0,3.048));
        assertSame(WHITE_CONCRETE,paint(avenue,0,-12.192));
        var wide = road("primary",info(US,true,0,4,14,50));
        var p = v5(wide,1);
        for (double side : new double[]{0,3.5}) {
            assertSame(side == 0 ? YELLOW_TERRACOTTA : WHITE_CONCRETE,
                    p.paving(Math.sqrt(side*side+1.0000005),side,0,.6,.8,false,1));
            assertSame(GRAY_CONCRETE,p.paving(Math.sqrt(side*side+1.000002),side,0,.6,.8,false,1));
        }
        assertSame(YELLOW_TERRACOTTA,CityRoads.design(wide,6,1).paving(3,0,0,1,0,false,1));
    }

    @Test void suppliedRoadAttributesSortBeforeUnknownsAndNumbersSortNumerically() {
        var missing = info("",false,0,0,0,0);
        assertTrue(CityRoads.INFO_ORDER.compare(missing,null)<0);
        for (var supplied : List.of(info(US,false,0,0,0,0),info("",true,0,0,0,0),info("",false,1,0,0,0),
                info("",false,0,1,0,0),info("",false,0,0,7,0),info("",false,0,0,0,40),
                new RoadInfo(0,true,false,0,0,0,null,null,null,false),
                new RoadInfo(0,false,true,0,0,0,null,null,null,false),
                new RoadInfo(0,false,false,0,0,0,"link",null,null,false),
                new RoadInfo(0,false,false,0,0,0,null,"alley",null,false))) {
            assertTrue(CityRoads.INFO_ORDER.compare(supplied,missing)<0,supplied::toString);
            assertTrue(CityRoads.INFO_ORDER.compare(missing,supplied)>0);
        }
        assertTrue(CityRoads.INFO_ORDER.compare(info("",false,0,2,0,0),info("",false,0,10,0,0))<0);
        assertTrue(CityRoads.INFO_ORDER.compare(info("",false,0,0,7,0),info("",false,0,0,12,0))<0);
    }

    private static class Urban extends Plain {
        @Override public boolean urbanCities() { return true; }
        @Override public boolean overtureCities() { return true; }
    }

    private static final int X = -20_000_000, Z = -10_000_000;

    private static CityPlan rotated(Road... roads) {
        return CityPlan.build(X,Z,1,new Urban(),new Features(List.of(),List.of(roads)),f -> {
            throw new AssertionError("No buildings");
        });
    }

    private static Road carriageway(double dx, double dz, double offset, int direction, boolean reverse) {
        double x = X+8+offset*dz, z = Z+8-offset*dx;
        int sign = reverse ? -1 : 1;
        return new Road(x-sign*64*dx,z-sign*64*dz,x+sign*64*dx,z+sign*64*dz,"secondary",false,false,true,
                0,0,0,info(US,true,sign*direction,0,0,0));
    }

    @Test void opposingCarriagewaysKeepSeparatePavementAndOnlyOneThinBrokenStripeEach() {
        for (double angle : new double[]{0,30,90,-55}) for (int spacing : new int[]{7,8}) {
            double dx = Math.cos(Math.toRadians(angle)), dz = Math.sin(Math.toRadians(angle));
            var expected = rotated(carriageway(dx,dz,-spacing*.5,1,false),carriageway(dx,dz,spacing*.5,-1,false));
            for (int mask=0;mask<4;mask++) {
                var a = carriageway(dx,dz,-spacing*.5,1,(mask&1)!=0);
                var b = carriageway(dx,dz,spacing*.5,-1,(mask&2)!=0);
                assertSamePlan(expected,rotated(a,b));
                assertSamePlan(expected,rotated(b,a));
            }
            int travel = 0, paint = 0;
            for (int scan=0;scan<16;scan++) {
                int strips = 0, left = 0, right = 0;
                boolean asphalt = false;
                for (int across=0;across<16;across++) {
                    boolean horizontal = Math.abs(dx) >= Math.abs(dz);
                    int x = horizontal ? scan : across, z = horizontal ? across : scan;
                    double side = (x-7.5)*dz - (z-7.5)*dx;
                    double distance = Math.abs(Math.abs(side)-spacing*.5);
                    var cell = expected.cells[z*16+x];
                    Block block = cell == null ? null : cell.state(64,1).getBlock();
                    boolean paved = block == GRAY_CONCRETE || block == WHITE_CONCRETE;
                    assertEquals(distance <= 2.75,paved);
                    if (!asphalt && paved) strips++;
                    asphalt = paved;
                    if (paved) travel++;
                    if (block == WHITE_CONCRETE) {
                        assertTrue(distance <= .5+1e-8,"Unexpected stripe at offset " + distance);
                        if (side < 0) left++; else right++;
                        paint++;
                    }
                }
                if (scan >= 6 && scan <= 9) assertEquals(2,strips,"A gap between carriageways");
                assertTrue(left <= 1 && right <= 1,"At most one painted block across each stripe");
            }
            assertTrue(paint > 0 && paint*10 <= travel);
        }
    }

    @Test void rotatedDeadEndAndClippedContinuationAgreeUpToTheTangentLimit() {
        var i = info(US,true,0,4,14,50);
        // Cell (8,8) lies one block past the endpoint. Subtracting world coordinates loses a few ulps.
        double x = X+8.5-.8, z = Z+8.5-.6;
        var whole = new Road(x-64,z-48,x+64,z+48,"primary",false,false,false,0,0,0,i);
        var next = new Road(x,z,x+64,z+48,"primary",false,false,false,0,80,0,i);
        for (int remaining : new int[]{0,80}) {
            var end = new Road(x-64,z-48,x,z,"primary",false,false,false,0,0,remaining,i);
            var p = rotated(end);
            assertTrue(p.cells[8*16+8].state(64,1).is(YELLOW_TERRACOTTA));
            assertTrue(p.cells[9*16+9].state(64,1).is(GRAY_CONCRETE));
            assertSamePlan(p,rotated(reversed(end)));
            assertSamePlan(rotated(whole),rotated(end,next));
            assertSamePlan(rotated(whole),rotated(reversed(next),reversed(end)));
        }
    }

    @Test void shallowBendsKeepTheOutsideHighwayEdgeAndSolidMedianContinuous() {
        for (int angle : new int[]{10,30}) for (boolean motorway : new boolean[]{false,true}) {
            double slope = Math.tan(Math.toRadians(angle));
            String kind = motorway ? "motorway" : "primary";
            var i = motorway ? info(US,false,1,2,0,100) : info(US,true,0,4,14,50);
            var a = new Road(-64,8.5,7.5,8.5,kind,false,false,motorway,0,0,0,i);
            var b = new Road(7.5,8.5,71.5,8.5+64*slope,kind,false,false,motorway,0,0,0,i);
            var p = plan(new Urban(),0,1,a,b);
            assertSamePlan(p,plan(new Urban(),0,1,b,a));
            int gaps = 0;
            for (int x=0;x<16;x++) {
                boolean solid = false;
                for (int z=0;z<16;z++) {
                    var cell = p.cells[z*16+x];
                    if (cell != null && cell.state(64,1).is(YELLOW_TERRACOTTA)) solid = true;
                }
                if (!solid) gaps++;
            }
            assertTrue(gaps <= 1,"Outside edge or solid centre at " + angle + " degrees");
        }
    }
}
