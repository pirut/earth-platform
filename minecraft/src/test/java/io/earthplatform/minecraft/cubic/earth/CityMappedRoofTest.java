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
