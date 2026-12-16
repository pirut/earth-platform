package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.BuildingShape;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Use;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityGalleryRoofTest {
    @BeforeAll static void boot() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private record Hill(int grade, int style, boolean transpose) implements CityPlan.Terrain {
        Hill(int grade, int style) { this(grade,style,false); }
        public int land(int x, int z) { return (transpose ? x : z) < 20 ? grade : 90; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return style >= 2; }
        public boolean horizonCities() { return style >= 3; }
        public boolean urbanCities() { return style >= 4; }
        public boolean overtureCities() { return style >= 5; }
    }

    private static double[] arc() {
        double[] ring = new double[68];
        for (int i = -8; i <= 8; i++) {
            int a = (i+8)*2, b = ring.length-2-a;
            ring[a] = ring[b] = i*8;
            ring[a+1] = i*i;
            ring[b+1] = i*i+16;
        }
        return ring;
    }

    private static final Building SPAN = new Building(1,List.of(arc()),17,15,"cream",null,new BuildingShape(1,false,true));
    private static final double[] PANEL = {-8,2, 8,2, 8,14, -8,14};
    private static Building panel(int base, BuildingDetails details) {
        return new Building(2,List.of(PANEL),21,base,"cream",null,new BuildingShape(2,false,true,null,details));
    }

    @Test void solidCoursesShareOneGradeAcrossTheCutAndLeaveTheCachedPanelAlone() {
        var panel = panel(17,null);
        for (int grade : new int[]{82,98}) {
            var t = new Hill(grade,5);
            var cache = new HashMap<Building, CityBuilding>();
            Function<Building,CityBuilding> resolve = f -> cache.computeIfAbsent(f,k -> new CityBuilding(k,42,t));
            var original = resolve.apply(panel);
            for (int step : new int[]{1,2,4,8}) for (int x : new int[]{-16*step,0}) {
                int i = 4/step*16 + (x < 0 ? 15 : 0);
                for (var order : List.of(List.of(SPAN,panel),List.of(panel,SPAN))) {
                    var f = new Features(order,List.of());
                    var cell = CityPlan.build(x,0,step,t,f,resolve).cells[i];
                    assertEquals(111,cell.top());
                    for (int y = 105; y <= 111; y++) assertTrue(cell.state(y,step).is(SMOOTH_SANDSTONE));
                    assertNull(cell.state(104,step));
                    assertTrue(cell.state(112,step).isAir());
                    if (step == 1) {
                        var probe = CityPlan.placementCell(x < 0 ? -1 : 0,4,t,f,resolve);
                        assertEquals(cell.top(),probe.top());
                    }
                }
            }
            var alone = CityPlan.build(0,0,1,t,new Features(List.of(panel),List.of()),resolve).cells[64];
            assertSame(original,resolve.apply(panel));
            assertEquals(grade + 21,alone.top());
            assertEquals(grade + 17,original.bottom);
        }
    }

    @Test void aProjectingEndCornerUsesTheSameGradeBeyondTheSpanWithoutGrowingItsFootprint() {
        var end = new Building(2,List.of(new double[]{-8,2, 8,2, 8,13, 0,20}),21,17,"cream",null,
                new BuildingShape(2,false,true));
        var t = new Hill(98,5);
        var calls = new HashMap<Building,Integer>();
        var plan = CityPlan.build(0,16,1,t,new Features(List.of(end,SPAN),List.of()),f -> {
            assertNull(calls.put(f,1));
            return new CityBuilding(f,42,t);
        });
        assertEquals(2,calls.size());
        var corner = plan.cells[32];
        assertEquals(111,corner.top());
        assertNull(corner.state(106,1));
        assertTrue(corner.state(107,1).is(SMOOTH_SANDSTONE));
        assertNull(plan.cells[32+5]);
    }

    @Test void aMappedCopperGableKeepsItsPitchAndStoneUnderside() {
        var d = new BuildingDetails("panel","host",false,"","",21,0,"","stone","gabled","","copper",4,List.of());
        var gable = panel(15,d);
        var t = new Hill(98,5);
        var f = new Features(List.of(gable,SPAN),List.of());
        var plan = CityPlan.build(0,0,1,t,f,b -> new CityBuilding(b,42,t));
        assertEquals(107,plan.cells[32].top());
        assertEquals(111,plan.cells[128].top());
        for (int z = 2; z < 14; z++) {
            var cell = plan.cells[z*16];
            for (int y = 105; y < 107; y++) assertTrue(cell.state(y,1).is(SMOOTH_SANDSTONE));
            for (int y = 107; y <= cell.top(); y++) assertTrue(cell.state(y,1).is(WAXED_CUT_COPPER));
        }
        assertEquals(107,plan.cells[128+8].top());
    }

    @Test void weakOrCompetingEvidenceAndOlderStylesKeepTheIndependentGrade() {
        var t = new Hill(98,5);
        var panel = panel(17,null);
        var other = new Building(3,List.of(arc()),17,15,"cream",null,new BuildingShape(3,false,true));
        var conflict = new BuildingDetails("id","",false,"apartments","",21,2,"","","gabled","","metal",3,List.of());
        for (var f : List.of(panel(16,null),panel(17,conflict),
                new Building(2,List.of(PANEL),21,17,"white",null,panel.shape()),
                new Building(2,List.of(PANEL),21,17,"",null,panel.shape()),
                new Building(2,List.of(PANEL),21,17,"cream",null,new BuildingShape(2,false,false)),
                new Building(2,List.of(new double[]{-8,2,8,2,8,21,-8,21}),21,17,"cream",null,panel.shape()),
                new Building(2,List.of(new double[]{-16,2,16,2,16,14,-16,14}),21,17,"cream",null,panel.shape()))) {
            independent(t,List.of(f,SPAN),f);
        }
        var civic = new BuildingShape(1,false,true,new Architecture(Use.CIVIC,0,0,0));
        for (var shape : List.of(civic,new BuildingShape(1,false,false),new BuildingShape(1,true,true)))
            independent(t,List.of(panel,new Building(1,SPAN.rings(),17,15,"cream",null,shape)),panel);
        double[] elbow = {-64,0, -48,0, -32,0, -16,0, 0,0, 16,0, 32,0, 48,0, 64,0,
                64,16, 64,32, 64,48, 64,64, 48,64, 48,48, 48,32, 48,16, 32,16, 16,16, 0,16, -64,16};
        independent(t,List.of(panel,new Building(1,List.of(elbow),17,15,"cream",null,SPAN.shape())),panel);
        independent(t,List.of(SPAN,other,panel),panel);
        independent(t,List.of(panel,other,SPAN),panel);
        for (int style = 1; style <= 4; style++) independent(new Hill(98,style),List.of(panel,SPAN),panel);
    }

    private static void independent(Hill t, List<Building> list, Building panel) {
        var cell = CityPlan.build(0,0,1,t,new Features(list,List.of()),f -> new CityBuilding(f,42,t)).cells[64];
        var original = new CityBuilding(panel,42,t).sample(.5,4.5,1);
        assertEquals(original.roof(),cell.top());
        for (int y = original.bottom(); y <= original.roof(); y++) assertSame(original.state(y,1),cell.state(y,1));
    }

    @Test void crowdedPanelsKeepTheirGradeAndOutlyingGroupsDoNotConsumeLocalMatches() {
        var t = new Hill(98,5);
        var panel = panel(17,null);
        var dense = new ArrayList<Building>(List.of(SPAN,panel));
        var broad = new ArrayList<>(dense);
        for (int i = 0; i < 512; i++) {
            dense.add(new Building(100+i,List.of(arc()),18,16,"cream",null,SPAN.shape()));
            var r = arc();
            for (int j = 0; j < r.length; j += 2) r[j] += 144;
            broad.add(new Building(700+i,List.of(r),17,15,"cream",null,SPAN.shape()));
        }
        for (var list : List.of(dense,broad)) for (var order : List.of(list,list.reversed())) {
            var calls = new HashMap<Building,Integer>();
            var bound = CityGalleryRoof.bind(order,f -> {
                assertTrue(f == panel || f == SPAN);
                assertNull(calls.put(f,1));
                return new CityBuilding(f,42,t);
            },-16,0,128);
            assertEquals(list == dense ? 98 : 90,bound.apply(panel).ground);
            var span = bound.apply(SPAN);
            assertEquals(90,span.ground);
            assertTrue(span.sample(-.5,4.5,1).state(105,1).is(SMOOTH_SANDSTONE));
            assertEquals(2,calls.size());
        }
        for (var order : List.of(broad,broad.reversed())) {
            var features = new Features(order,List.of());
            var full = CityPlan.build(-16,0,1,t,features,b -> new CityBuilding(b,42,t)).cells[79];
            var probe = CityPlan.placementCell(-1,4,t,features,b -> new CityBuilding(b,42,t));
            assertEquals(111,full.top());
            assertEquals(full.top(),probe.top());
            for (int y = 105; y <= 111; y++) assertSame(full.state(y,1),probe.state(y,1));
        }
    }

    private static Building transpose(Building f) {
        var r = f.rings().getFirst().clone();
        for (int i = 0; i < r.length; i += 2) {
            double x = r[i];
            r[i] = r[i+1];
            r[i+1] = x;
        }
        return new Building(f.id(),List.of(r),f.height(),f.base(),f.colour(),null,f.shape());
    }

    @Test void aCrowdOnOneSideOfThePanelCannotSplitItsGrade() {
        for (boolean swap : new boolean[]{false,true}) {
            var t = new Hill(98,5,swap);
            var span = swap ? transpose(SPAN) : SPAN;
            var panel = swap ? transpose(panel(17,null)) : panel(17,null);
            for (int offset : new int[]{64,65,67,71}) {
                var parts = new ArrayList<>(List.of(span,panel));
                for (int i = 0; i < 9; i++) {
                    var r = arc();
                    for (int j = 0; j < r.length; j += 2) {
                        r[j] += offset;
                        r[j+1] += .01*i;
                    }
                    var decoy = new Building(3+i,List.of(r),18,16,"cream",null,SPAN.shape());
                    parts.add(swap ? transpose(decoy) : decoy);
                }
                for (int width : new int[]{16,32,64,128}) for (int origin : new int[]{-width,0}) {
                    int x = swap ? 0 : origin, z = swap ? origin : 0;
                    var narrow = parts.stream().filter(f -> !CityPlan.outside(f,x,z,width)).toList();
                    var eightDecoys = parts.subList(0,parts.size()-1);
                    for (var list : List.of(narrow,eightDecoys,parts)) {
                        for (var order : List.of(list,list.reversed())) {
                            var bound = CityGalleryRoof.bind(order,f -> {
                                assertTrue(f == panel || f == span);
                                return new CityBuilding(f,42,t);
                            },x,z,width);
                            assertEquals(90,bound.apply(panel).ground);
                        }
                    }
                }
            }
        }
    }

    @Test void overlappingColoursResolveOnlyTheMatchingSpan() {
        var t = new Hill(98,5);
        var cream = panel(17,null);
        var red = new Building(20,List.of(arc()),17,15,"red",null,SPAN.shape());
        var tile = new Building(21,List.of(PANEL),21,17,"RED",null,cream.shape());
        var pieces = List.of(red,cream,SPAN,tile);
        for (var order : List.of(pieces,pieces.reversed())) {
            var calls = new ArrayList<Building>();
            var bound = CityGalleryRoof.bind(order,f -> {
                calls.add(f);
                return new CityBuilding(f,42,t);
            },-16,0,16);
            assertEquals(90,bound.apply(cream).ground);
            assertEquals(List.of(cream,SPAN),calls);
            assertEquals(90,bound.apply(tile).ground);
            assertEquals(List.of(cream,SPAN,tile,red),calls);
        }
    }
}
