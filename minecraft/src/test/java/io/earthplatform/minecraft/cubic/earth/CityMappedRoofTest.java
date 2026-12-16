package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityMappedRoofTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private static class Terrain implements CityPlan.Terrain {
        boolean v5 = true;
        int survey;
        CityTowers.Member member;
        public int land(int x, int z) { return 64; }
        public int water(int x, int z) { return -100; }
        public double latitude(int x, int z) { return 48; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return v5; }
        public int surveyedHeight(Building b) { return survey; }
        public CityTowers.Member tower(Building b) { return member; }
    }
    private final Terrain terrain = new Terrain();

    private static double[] box(double w, double d) { return new double[]{0,0,w,0,w,d,0,d}; }
    private static Building part(int top, int base, String shape, int rise, String material, double[]... rings) {
        var details = new BuildingDetails("id", base > 0 ? "host" : "", false, "", "", top, 0,
                "", "brick", shape, "", material, rise, List.of());
        return new Building(1, List.of(rings), top, base, "", null, new BuildingShape(1,false,true,null,details));
    }
    private CityBuilding build(Building f) { return new CityBuilding(f, 42, terrain); }

    @Test void nestedCopperCrownOccupiesExactlyItsRaisedInterval() {
        terrain.member = new CityTowers.Member(CityTowers.Role.NESTED, 8, 0, 0, 400, 1, 0, null);
        var b = build(part(160,135,"pyramidal",25,"copper",box(19,20)));
        assertNull(b.pyramid);
        assertEquals(199, b.bottom);
        assertEquals(224, b.top);
        for (int step : new int[]{1,2,4,8}) {
            var peak = b.sample(9.5,10.5,step);
            assertEquals(b.top, peak.roof());
            assertEquals(b.bottom, peak.eave());
            assertEquals(b.bottom, b.sample(.5,10.5,step).roof());
            assertEquals(212, b.sample(5,10,step).roof());
            assertNull(b.sample(-.5,10,step));
            for (int y=b.bottom; y<=peak.roof(); y++) assertTrue(peak.state(y,step).is(WAXED_CUT_COPPER));
        }
    }

    @Test void nestedGableKeepsItsOwnFinishAlongTheWholeRotatedRidge() {
        var terrain = new Terrain() {
            public int land(int x, int z) { return x == 40 && z == 40 ? 70 : 64; }
        };
        terrain.member = new CityTowers.Member(CityTowers.Role.NESTED, 8, 40, 40, 900, 1, 0, null);
        var details = new BuildingDetails("part","host",false,"","",48,0,"","glass",
                "gabled","#35303a","metal",12,List.of());
        // Local half spans 9 and 5.75, rotated along (0.8, 0.6).
        double[] ring = {-3.75,-10, 10.65,.8, 3.75,10, -10.65,-.8};
        var f = new Building(1,List.of(ring),48,36,"",null,new BuildingShape(1,false,true,null,details));
        var b = new CityBuilding(f,42,terrain);
        assertEquals(70,b.ground);
        assertEquals(106,b.bottom);
        assertEquals(118,b.top);
        for (int step : new int[]{1,2,4,8}) {
            for (int u : new int[]{-8,0,8}) {
                var ridge = b.sample(.8*u,.6*u,step);
                assertEquals(b.top,ridge.roof());
                assertEquals(b.bottom,ridge.eave());
                for (int y=b.bottom; y<=b.top; y++) assertTrue(ridge.state(y,step).is(POLISHED_BLACKSTONE));
            }
            assertEquals(b.bottom,b.sample(-3.15,4.2,step).roof());
            assertNull(b.sample(-3.6,4.8,step));
        }
        assertEquals(112,b.sample(-1.725,2.3,1).roof());
        terrain.v5 = false;
        assertNull(new CityBuilding(f,42,terrain).cap);
    }

    private CityPlan plan(int step, Building... parts) {
        return CityPlan.build(0,0,step,terrain,new CitySource.Features(List.of(parts),List.of()),this::build);
    }

    private static void sameColumn(CityPlan.Cell expected, CityPlan.Cell actual, int step) {
        assertNotNull(actual);
        assertEquals(expected.top(),actual.top());
        for (int y=64; y<=expected.top()+1; y++) assertSame(expected.state(y,step),actual.state(y,step));
    }

    @Test void raisedGableReplacesOnlyTheOverlappingPartOfAnUnmatchedOutline() {
        var gable = part(46,36,"gabled",10,"copper",box(20,12));
        double[] outline = {0,0, 24,0, 24,8, 19,8, 19,16, 2,16, 2,12, 0,12};
        var extra = new Building(2,List.of(outline),46,36,"",null,new BuildingShape(1,false,true));
        var support = new Building(3,List.of(box(24,16)),36,0,"",null,new BuildingShape(1,false,true));
        var mast = new Building(4,List.of(new double[]{4,4, 6,4, 6,6, 4,6}),120,46,"",null,extra.shape());
        for (int step : new int[]{1,2,4,8}) {
            var mapped = plan(step,gable);
            var inferred = plan(step,extra);
            var both = plan(step,extra,gable);
            var reversed = plan(step,gable,extra);
            assertTrue(mapped.cells[0].state(100,step).is(WAXED_CUT_COPPER));
            int overlap = 0, outside = 0;
            for (int i=0; i<mapped.cells.length; i++) {
                var expected = mapped.cells[i] != null ? mapped.cells[i] : inferred.cells[i];
                if (expected == null) continue;
                if (mapped.cells[i] == null) outside++;
                else if (inferred.cells[i] != null) overlap++;
                sameColumn(expected,both.cells[i],step);
                sameColumn(expected,reversed.cells[i],step);
            }
            assertTrue(overlap > 0 && outside > 0);
            var stacked = plan(step,support,extra,gable,mast);
            var reference = plan(step,support,gable,mast);
            var extension = plan(step,support,extra,mast);
            assertEquals(184,stacked.highest);
            assertFalse(stacked.cells[0].state(64,step).isAir());
            for (int i=0; i<mapped.cells.length; i++) if (mapped.cells[i] != null || inferred.cells[i] != null)
                sameColumn(mapped.cells[i] != null ? reference.cells[i] : extension.cells[i],stacked.cells[i],step);
        }
    }

    @Test void otherSourcesBandsAndMappedEvidenceKeepTheirOwnRoofs() {
        var gable = part(46,36,"gabled",10,"copper",box(20,12));
        var rings = List.of(box(22,14));
        var source = new BuildingShape(1,false,true);
        var flat = part(46,36,"flat",0,"slate",box(22,14));
        for (var other : List.of(new Building(2,rings,46,36,"",null,new BuildingShape(2,false,true)),
                new Building(2,rings,46,36,"",null,new BuildingShape(1,false,false)),
                new Building(2,rings,46,36,"red",null,source),
                new Building(2,rings,46,36,"",gable,source),
                new Building(2,rings,47,36,"",null,source),
                new Building(2,rings,46,37,"",null,source),flat)) {
            for (int step : new int[]{1,2,4,8}) {
                var expected = plan(step,other).cells[0];
                assertTrue(expected.top() > plan(step,gable).cells[0].top());
                var actual = plan(step,gable,other).cells[0];
                assertEquals(expected.top(),actual.top());
                assertSame(expected.state(expected.top(),step),actual.state(expected.top(),step));
            }
        }
    }

    @Test void aSharedBandNeedsAKnownSourceAndTheSameGround() {
        var gable = part(46,36,"gabled",10,"copper",box(20,12));
        var other = new Building(2,List.of(box(22,14)),46,36,"",null,new BuildingShape(1,false,true));
        var unknown = new Building(1,gable.rings(),46,36,"",null,new BuildingShape(0,false,true,null,gable.details()));
        var unlinked = new Building(2,other.rings(),46,36,"",null,new BuildingShape(0,false,true));
        sameColumn(plan(1,unlinked).cells[0],plan(1,unknown,unlinked).cells[0],1);

        var hill = new Terrain() {
            public int land(int x, int z) { return x == 11 ? 66 : 64; }
        };
        var features = new CitySource.Features(List.of(gable,other),List.of());
        var raised = new CityBuilding(other,42,hill);
        assertEquals(66,raised.ground);
        var mixed = CityPlan.build(0,0,1,hill,features,f -> new CityBuilding(f,42,hill));
        assertEquals(raised.top,mixed.cells[0].top());
    }

    @Test void hipsPitchEquallyFromAllFourEdgesAndLeaveALevelRidge() {
        var b = build(part(32,0,"hipped",6,"slate",box(10,22)));
        for (int step : new int[]{1,2,4,8}) {
            assertEquals(90,b.sample(.5,11,step).roof());
            assertEquals(90,b.sample(5,.5,step).roof());
            assertEquals(96,b.sample(5,6,step).roof());
            assertEquals(96,b.sample(5,16,step).roof());
            assertTrue(b.sample(5,11,step).state(90,step).is(DEEPSLATE_TILES));
        }
        assertEquals(93,b.sample(5,2.5,1).roof());
        assertEquals(93,b.sample(2.5,11,1).roof());
        for (String shape : List.of("gabled","hipped")) {
            assertNull(build(part(12,0,shape,4,"",box(10,22))).cap);
            assertNull(build(part(32,0,shape,0,"",box(10,22))).cap);
            assertNull(build(part(32,0,shape,4,"",box(10,22),box(2,2))).cap);
            assertNull(build(part(32,0,shape,14,"",box(10,22))).cap);
            assertNull(build(part(32,26,shape,7,"",box(10,22))).cap);
        }
    }

    @Test void clippedDrumKeepsItsEllipseAcrossTiedEdgesAndEitherWinding() {
        double[] drum = {0,3, 4,0, 9,0, 10,2, 10,7, 9,9, 4,9, 0,6};
        for (int dir : new int[]{-1,1}) for (int start=0; start<drum.length; start+=2) {
            double[] ring = new double[drum.length];
            for (int i=0; i<ring.length; i+=2) {
                int k = Math.floorMod(start + dir*i,ring.length);
                ring[i] = drum[k];
                ring[i+1] = drum[k+1];
            }
            var b = build(part(16,0,"dome",5,"slate",ring));
            for (int step : new int[]{1,2,4,8}) {
                var peak = b.sample(5,4.5,step);
                assertEquals(80,peak.roof());
                assertEquals(75,peak.eave());
                assertEquals(75,b.sample(.5,4.5,step).roof());
                assertTrue(peak.state(76,step).is(DEEPSLATE_TILES));
                assertNull(b.sample(.5,.5,step));
            }
            assertEquals(79,b.sample(2,4.5,1).roof());
            assertEquals(78,b.sample(2,2.5,1).roof());
        }
        assertNull(build(part(16,0,"dome",5,"",drum,box(4,4))).cap);
        double[] notch = {0,0, 8,0, 8,.5, 9,.5, 9,0, 16,0, 16,14, 0,14};
        assertNull(build(part(16,0,"dome",5,"",notch)).cap);
        assertNull(build(part(32,0,"gabled",5,"",notch)).cap);
    }

    @Test void rotatedPartKeepsTheMappedPeakOnOffsetCityGrids() {
        double[] ring = box(21,18);
        double c = Math.cos(.37), s = Math.sin(.37);
        for (int i=0; i<ring.length; i+=2) {
            double x = ring[i]-10.5, z = ring[i+1]-9;
            ring[i] = 8.2 + c*x - s*z;
            ring[i+1] = 8.7 + s*x + c*z;
        }
        var f = part(50,34,"pyramidal",16,"glass",ring);
        var b = build(f);
        var features = new CitySource.Features(List.of(f), List.of());
        for (int step : new int[]{1,2,4,8}) {
            var plan = CityPlan.build(0,0,step,terrain,features,ignored -> b);
            int high = Integer.MIN_VALUE;
            for (var cell : plan.cells) if (cell != null) {
                high = Math.max(high,cell.top());
                assertTrue(cell.state(cell.top(),step).is(step == 1 ? LIGHT_BLUE_STAINED_GLASS : CLAY));
            }
            assertEquals(114,high);
        }
    }

    @Test void domeOnAnOctagonalDrumKeepsEvenOneMetreAndUsesOpaqueDistantGlass() {
        double[] ring = {0,6,6,0,14,0,20,6,20,14,14,20,6,20,0,14};
        var b = build(part(72,71,"dome",1,"glass",ring));
        for (int step : new int[]{1,2,4,8}) {
            assertNull(b.sample(.5,.5,step));
            var peak = b.sample(10,10,step);
            assertEquals(136, peak.roof());
            assertEquals(135, b.sample(.5,10,step).roof());
            assertTrue(peak.state(136,step).is(step == 1 ? LIGHT_BLUE_STAINED_GLASS : CLAY));
        }
    }

    @Test void surveyedLowRiseKeepsItsDoorAndWallsUnderDistinctProfiles() {
        terrain.survey = 18;
        for (String shape : List.of("dome","pyramidal","mansard","round")) {
            var b = build(part(5,0,shape,6,"slate",box(30,20)));
            assertEquals(82, b.top);
            var door = b.sample(15,.5,1);
            assertTrue(door.entry());
            assertTrue(door.state(65,1).isAir());
            assertTrue(b.sample(.5,.5,1).state(65,1).is(BRICKS));
            for (int step : new int[]{1,2,4,8}) {
                assertEquals(76, b.sample(15,.5,step).roof());
                assertEquals(82, b.sample(15,10,step).roof());
                assertEquals(shape.equals("round") ? 82 : 76, b.sample(.5,10,step).roof());
                var shoulder = b.sample(15,1.5,step);
                assertEquals(76, shoulder.eave());
                assertEquals(switch (shape) {
                    case "pyramidal" -> 77;
                    case "mansard" -> 78;
                    default -> 79;
                }, shoulder.roof());
                for (int y=76; y<=shoulder.roof(); y++) assertTrue(shoulder.state(y,step).is(DEEPSLATE_TILES));
            }
        }
    }

    @Test void wholePyramidsNeedFullRiseAndDrySquareGroundEvenWithAnAttractionTag() {
        var hill = new Terrain() {
            public int land(int x, int z) { return x>=0 && x<44 && z>=0 && z<45 ? 90 : 64; }
        };
        var wet = new Terrain() { public int water(int x, int z) { return 72; } };
        for (boolean named : new boolean[]{false,true}) for (int height : new int[]{30,31}) {
            var f = part(height,0,"pyramidal",30,"stone",box(44,45));
            var lot = new Building(1,f.rings(),height,0,"",null,new BuildingShape(1,named,true,null,f.details()));
            var b = new CityBuilding(lot,42,hill);
            assertNotNull(b.pyramid);
            assertEquals(64,b.ground);
            assertEquals(64+height,b.sample(22,22.5,8).roof());
            assertEquals(64+height/2,b.sample(11,22.5,1).roof());
            var stone = b.sample(22,22.5,1).state(65,1);
            assertTrue(stone.is(SANDSTONE) || stone.is(CUT_SANDSTONE));
            assertNull(CityPyramid.prepare(lot,wet));
            terrain.v5=false;
            assertNull(CityPyramid.prepare(lot,terrain));
            terrain.v5=true;
        }
        for (var f : List.of(part(30,0,"pyramidal",4,"",box(44,45)),
                part(30,0,"pyramidal",30,"",box(44,64)), part(30,0,"pyramidal",30,"",box(25,25)),
                part(30,0,"pyramidal",30,"",box(44,45),box(5,5))))
            assertNull(build(f).pyramid);
    }

    @Test void unsupportedEvidenceLeavesLegacyAndSpecialArchitectureAlone() {
        var f = part(160,135,"pyramidal",25,"copper",box(19,20));
        terrain.v5=false;
        assertNull(build(f).cap);
        terrain.v5=true;
        var hall = new CitySource.Architecture(CitySource.Use.DOME,10,10,10);
        assertNull(build(new Building(1,f.rings(),160,135,"",null,
                new BuildingShape(1,false,true,hall,f.details()))).cap);
        assertNull(build(new Building(2,f.rings(),160,135,"",f,f.shape())).cap);
        assertNull(build(part(527,442,"pyramidal",4,"",box(4.5,4.5))).cap);
        assertNull(build(part(18,0,"round",0,"",box(20,20))).cap);
        assertNull(build(part(18,0,"dome",19,"",box(20,20))).cap);
        assertNull(build(part(18,0,"mansard",4,"",box(20,20),box(4,4))).cap);
        assertNull(build(part(18,0,"mansard",4,"",new double[]{0,0,20,0,20,20,10,20,10,6,9,6,9,20,0,20})).cap);
        for (var role : List.of(CityTowers.Role.SPIRE,CityTowers.Role.JOINED)) {
            terrain.member = new CityTowers.Member(role,8,0,0,400,1,0,null);
            assertNull(build(f).cap);
        }
    }
}
