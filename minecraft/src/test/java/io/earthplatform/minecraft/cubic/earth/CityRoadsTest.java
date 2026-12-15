package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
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
}
