package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.*;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.MercatorGrid;
import java.awt.geom.Path2D;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityBridgeFrameTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Terrain implements CityPlan.Terrain {
        public int land(int x, int z) { return 64; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean horizonCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
    }

    private static double[] quad(double x, double z, double length, double width, int degrees) {
        double a = Math.toRadians(degrees), c = Math.cos(a), s = Math.sin(a);
        double[] points = new double[8];
        for (int i = 0; i < 4; i++) {
            double u = (i == 0 || i == 3 ? -.5 : .5)*length, v = (i < 2 ? -.5 : .5)*width;
            points[2*i] = x + c*u - s*v;
            points[2*i+1] = z + s*u + c*v;
        }
        return points;
    }

    private static BuildingDetails details(int height) {
        return new BuildingDetails("tower", "", false, "bridge_structure", "transportation", height,
                0, "", "", "", "", "", 0, List.of());
    }

    private static Building tower(double[] q, int height) {
        return new Building(1, List.of(q), height, 0, "", null, new BuildingShape(7, false, true, null, details(height)));
    }

    private static final Building FRAME = tower(quad(0, 8.5, 33.4, 4.6, 0), 110);

    private static CityPlan plan(int x, int z, int step, Terrain t, Features f) {
        return CityPlan.build(x, z, step, t, f, b -> new CityBuilding(b, 1, t));
    }

    @Test void requiresTheExactUncontestedMatchAndV5() {
        assertNotNull(new CityBuilding(FRAME, 1, new Terrain()).frame);
        assertNull(new CityBuilding(FRAME, 1, new Terrain() {
            public boolean overtureCities() { return false; }
        }).frame);
        for (var role : CityTowers.Role.values()) {
            assertNull(new CityBuilding(FRAME, 1, new Terrain() {
                public CityTowers.Member tower(Building b) {
                    return new CityTowers.Member(role, 1, 0, 0, 200, 1, 0, null);
                }
            }).frame);
        }
        var rings = FRAME.rings();
        var shape = FRAME.shape();
        var d = FRAME.details();
        for (var b : List.of(new Building(1, rings, 110, 0, ""),
                new Building(1, rings, 110, 1, "", null, shape),
                new Building(1, rings, 110, 0, "white", null, shape),
                new Building(1, rings, 110, 0, "", FRAME, shape),
                new Building(1, rings, 109, 0, "", null, shape),
                new Building(1, List.of(rings.getFirst(), quad(0,8,2,1,0)), 110, 0, "", null, shape)))
            assertNull(CityBridgeFrame.prepare(b, 1));
        for (var other : List.of(new BuildingShape(7, false, false, null, d),
                new BuildingShape(7, true, true, null, d),
                new BuildingShape(7, false, true, new Architecture(Use.SHED, 0, 0, 0), d),
                new BuildingShape(7, false, true, null, d, new LandmarkRoof("round", 2)),
                new BuildingShape(7, false, true, null, d, null, true)))
            assertNull(CityBridgeFrame.prepare(new Building(1, rings, 110, 0, "", null, other), 1));
        // Mutate each independent detail, leaving all other evidence intact.
        for (int i = 0; i < 12; i++) {
            var conflict = new BuildingDetails(i == 0 ? " " : "tower", i == 1 ? "parent" : "", i == 2,
                    i == 3 ? "bridge" : d.kind(), i == 4 ? "transport" : d.subtype(), 110, i == 5 ? 1 : 0,
                    i == 6 ? "red" : "", i == 7 ? "metal" : "", i == 8 ? "flat" : "",
                    i == 9 ? "tan" : "", i == 10 ? "tile" : "", i == 11 ? 1 : 0, List.of());
            assertNull(CityBridgeFrame.prepare(new Building(1, rings, 110, 0, "", null,
                    new BuildingShape(7, false, true, null, conflict)), 1));
        }
    }

    @Test void validatesShapeInMetresAndResolutionInBlocks() {
        for (double scale : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY, .4, 2})
            assertNull(CityBridgeFrame.prepare(FRAME, scale));
        for (double[] bad : List.of(quad(0,0,17.9,3,0), quad(0,0,64.1,5,30),
                quad(0,0,30,2.99,45), quad(0,0,46,10.1,45), quad(0,0,30,8,30),
                new double[]{0,0,30,0,30,5,30,5}, new double[]{0,0,30,5,30,0,0,5},
                new double[]{0,0,30,0,10,2,0,5}, new double[]{0,0,30,0,33,5,3,5},
                new double[]{0,0,30,0,30,4,0,5}, new double[]{0,0,30,0,30,5,0,5,0,3},
                new double[]{0,0,30,0,30,5,0,Double.NaN}))
            assertNull(CityBridgeFrame.prepare(tower(bad, 110), 1), Arrays.toString(bad));
        assertNull(CityBridgeFrame.prepare(tower(quad(0,0,15.9,3,0), 110), 2));
        assertNull(CityBridgeFrame.prepare(tower(quad(0,0,36,3,0), 110), .5));
        assertNull(CityBridgeFrame.prepare(tower(quad(0,0,35,5,0), 48), 1));
        assertNotNull(CityBridgeFrame.prepare(tower(quad(0,0,35,5,0), 49), 1));
        assertNotNull(CityBridgeFrame.prepare(tower(quad(0,0,16,4,0), 48), 2));
        assertNotNull(CityBridgeFrame.prepare(tower(quad(0,0,36,4,0), 200), .5));
        for (int h : new int[]{47, 201}) assertNull(CityBridgeFrame.prepare(tower(FRAME.rings().getFirst(), h), 1));
    }

    @Test void aSurveySplitRetainsItsOrdinaryPaletteAndNoFrame() {
        var lot = tower(quad(32,-5,62,10,0), 110);
        assertNotNull(new CityBuilding(lot, 1, new Terrain()).frame);
        short[] heights = new short[64*10];
        Arrays.fill(heights, (short)180);
        for (int r = 0; r < 10; r++) Arrays.fill(heights, r*64+20, r*64+44, (short)1100);
        var parts = CityMassing.parts(lot, new MercatorGrid(1), new CityHeights.Raster(0,0,1,64,10,heights));
        assertEquals(2, parts.size());
        for (var part : parts) {
            var b = new CityBuilding(part, 1, new Terrain());
            assertNull(b.frame);
            var slice = b.sample(32.5,-4.5,1);
            for (int y = b.bottom; y <= slice.roof(); y++) assertNotNull(slice.state(y,1));
            assertFalse(slice.state(slice.roof(),1).isAir());
        }
    }

    @Test void independentOutlinesWithOneSourceIdHaveTwoFeetAndRepeatedCrossBracingEach() {
        var d = new BuildingDetails("other", "", false, "bridge_structure", "transportation",
                110, 0, "", "", "", "", "", 0, List.of());
        var other = new Building(2, List.of(quad(0,32.5,33.4,4.6,0)), 110, 0, "", null,
                new BuildingShape(FRAME.shape().sourceId(),false,true,null,d));
        var towers = new CityTowers((x,z,w) -> List.of(FRAME,other));
        var t = new Terrain() { public CityTowers.Member tower(Building b) { return towers.member(b); } };
        for (var feature : List.of(FRAME,other)) {
            var b = new CityBuilding(feature, 1, t);
            double z = (b.minZ+b.maxZ)/2;
            assertNotNull(b.frame);
            int feet = 0;
            for (int x = -17; x < 17; x++) {
                var s = b.sample(x+.5,z,1);
                if (s.state(64,1).is(STONE_BRICKS)) feet++;
                assertEquals(s.state(64,1).isAir(), s.state(109,1).isAir());
                assertSame(s.state(85,1),b.sample(-x-.5,z,1).state(85,1));
            }
            assertEquals(12,feet);
            var centre = b.sample(.5,z,1);
            int crossings = 0;
            for (int y = centre.eave()+2; y < b.top-1; y++)
                if (centre.state(y,1).is(CYAN_TERRACOTTA) && centre.state(y-1,1).isAir()) crossings++;
            assertEquals(3,crossings);
            assertTrue(b.sample(10,z,1).portal());
            assertFalse(b.sampleThinCell(8,Math.floor(z/4)*4,4,false).portal());
        }
    }

    @Test void windingAndClosingPointDoNotMoveTheBraces() {
        double[] q = quad(-20_000_000.3, -10_000_000.7, 33.4, 4.6, 37);
        q[0] += .12;
        var b = new CityBuilding(tower(q,110), 1, new Terrain());
        assertNotNull(b.frame);
        for (int start = 0; start < 8; start += 2) for (int dir : new int[]{2,6}) {
            double[] ring = new double[10];
            for (int i = 0; i < 5; i++) System.arraycopy(q, (start+i*dir)%8, ring, 2*i, 2);
            var other = new CityBuilding(tower(ring,110), 2, new Terrain());
            for (int x = (int)b.minX-1; x <= b.maxX; x++) for (int z = (int)b.minZ-1; z <= b.maxZ; z++) {
                var a = b.sample(x+.5,z+.5,1);
                var c = other.sample(x+.5,z+.5,1);
                if (a == null) assertNull(c);
                else for (int y = b.bottom; y <= b.top; y++) assertSame(a.state(y,1), c.state(y,1));
            }
        }
    }

    // Flood-fill a padded volume by shared faces only. A single slice tests the two independent feet.
    private static int components(boolean[] solid, int width, int area) {
        int count = 0;
        int[] offsets = {1,-1,width,-width,area,-area}, queue = new int[solid.length];
        for (int i = 0; i < solid.length; i++) if (solid[i]) {
            count++;
            queue[0] = i;
            solid[i] = false;
            int tail = 1;
            for (int head = 0; head < tail; head++) for (int d : offsets) {
                int next = queue[head]+d;
                if (next >= 0 && next < solid.length && solid[next]) {
                    solid[next] = false;
                    queue[tail++] = next;
                }
            }
        }
        return count;
    }

    @Test void rotatedFeetRemainDistinctAndUpperWorkIsConnected() {
        for (int step : new int[]{1,2,4,8}) for (int angle = 0; angle < 180; angle += 5)
            for (double offset : new double[]{0, .3, 2.6, 4, 6.9}) for (double length : new double[]{18,33.4}) {
                double[] q = quad(-128+offset, -128-offset*.73, length, length == 18 ? 3 : 4.6, angle);
                var b = new CityBuilding(tower(q,110), 1, new Terrain());
                assertNotNull(b.frame);
                String label = "step="+step+" angle="+angle+" offset="+offset+" length="+length;
                Path2D outline = new Path2D.Double();
                outline.moveTo(q[0],q[1]);
                for (int i = 2; i < 8; i += 2) outline.lineTo(q[i],q[i+1]);
                outline.closePath();
                int width = 48/step+3, area = width*width;
                boolean[] volume = new boolean[area*(1+b.height/step)], feet = new boolean[area];
                int portal = 0;
                for (int i = 1; i < width-1; i++) for (int j = 1; j < width-1; j++) {
                    int x = -152+(i-1)*step, z = -152+(j-1)*step;
                    var s = b.sampleThinCell(x,z,step,false);
                    boolean inside = step == 1 ? outline.contains(x+.5,z+.5) : outline.intersects(x,z,step,step);
                    assertEquals(inside, s != null, label);
                    if (s == null) continue;
                    int k = j*width+i;
                    feet[k] = s.state(b.bottom,step).is(STONE_BRICKS);
                    assertEquals(feet[k], !s.state(b.bottom+16,step).isAir(), label);
                    if (!feet[k]) portal++;
                    assertTrue(s.state(b.top,step).is(IRON_BLOCK));
                    assertTrue(s.state(s.eave(),step).is(IRON_BLOCK));
                    for (int y = 0; y <= b.height; y += step) {
                        var block = s.state(b.bottom+y+step/2,step);
                        if (block.isAir()) continue;
                        assertTrue(block.is(IRON_BLOCK) || block.is(STONE_BRICKS) || block.is(CYAN_TERRACOTTA)
                                || block.is(POLISHED_DEEPSLATE));
                        volume[k + (y/step)*area] = true;
                    }
                }
                assertTrue(portal > 0, label);
                assertEquals(2, components(feet,width,area), label);
                assertEquals(1, components(volume,width,area), label);
            }
    }

    @Test void adjacentPlansMatchTheAlignedFootprintAndPlacementProbe() {
        var t = new Terrain();
        for (double length : new double[]{18,33.4}) for (int angle : new int[]{0,31,90,143}) {
            var f = tower(quad(-128.3, -127.1, length, length == 18 ? 3 : 4.6, angle), 110);
            var features = new Features(List.of(f), List.of());
            var b = new CityBuilding(f, 1, t);
            for (int step : new int[]{1,2,4,8}) for (int dx : new int[]{-16,0}) for (int dz : new int[]{-16,0}) {
                int x0 = -128+dx*step, z0 = -128+dz*step;
                var layout = plan(x0,z0,step,t,features);
                for (int i = 0; i < 256; i++) {
                    int x = x0+(i%16)*step, z = z0+(i/16)*step;
                    var s = b.sampleThinCell(x,z,step,false);
                    var cell = layout.cells[i];
                    if (s == null) { assertNull(cell); continue; }
                    assertEquals(b.top, cell.top());
                    if (s.portal()) assertNull(cell.state(b.bottom,step));
                    else assertSame(s.state(b.bottom,step), cell.state(b.bottom,step));
                    for (int y = b.bottom+step; y <= b.top; y += step)
                        assertSame(s.state(y,step), cell.state(y,step));
                    if (step == 1 && (x == -128 || z == -129)) {
                        var probe = CityPlan.placementCell(x,z,t,features,lot -> b);
                        for (int y = b.bottom; y <= b.top; y++) assertSame(cell.state(y,1), probe.state(y,1));
                    }
                }
            }
        }
    }

    private static CityWaterfront map(int flag) {
        int[] flags = new int[128*128];
        Arrays.fill(flags,flag);
        return CityWaterfront.raster(-64,-64,128,flags);
    }

    @Test void negativeVoxelResiduesKeepTheFootAndCapBelowAnIndependentHigherOwner() {
        var upper = new Building(2, List.of(quad(0,8,64,32,0)), 150, 126, "white");
        for (int step : new int[]{2,4,8}) for (int r = 0; r < step; r++) {
            int base = -160+r, top = base+110;
            var t = new Terrain() { public int land(int x, int z) { return base; } };
            for (var lots : List.of(List.of(FRAME,upper),List.of(upper,FRAME))) {
                var f = new Features(lots, List.of(), map(CityWaterfront.PARKING));
                var p = plan(0,0,step,t,f);
                var foot = p.cells[16*(8/step)+12/step];
                var portal = p.cells[16*(8/step)];
                int footY = Math.floorDiv(base,step)*step+step/2;
                int capY = Math.floorDiv(top,step)*step+step/2;
                assertTrue(foot.top() > top);
                assertTrue(foot.state(footY,step).is(STONE_BRICKS));
                assertTrue(portal.state(base,step).is(ANDESITE));
                assertTrue(foot.state(capY,step).is(IRON_BLOCK));
                assertTrue(portal.state(capY,step).is(IRON_BLOCK));
                assertTrue(portal.state(capY+step,step).isAir());
            }
        }
    }

    @Test void aSlopingBankKeepsItsGroundAndAFootingOnlyUnderTheLegs() {
        var t = new Terrain() { public int land(int x, int z) { return 64+Math.floorDiv(x,2); } };
        var p = plan(-16,0,1,t,new Features(List.of(FRAME),List.of()));
        assertTrue(p.cells[128+2].state(58,1).is(STONE_BRICKS));
        var opening = p.cells[128+8];
        assertNull(opening.state(60,1));
        for (int y = 61; y <= 109; y++) assertTrue(opening.state(y,1).isAir());
        var uphill = plan(0,0,1,t,new Features(List.of(FRAME),List.of())).cells[128+8];
        for (int y = 64; y <= 68; y++) assertNull(uphill.state(y,1));
        assertTrue(uphill.state(69,1).isAir());
        var ditch = new Terrain() {
            public int land(int x, int z) { return x == 4 ? 58 : 64; }
            public int water(int x, int z) { return x == 4 ? 63 : Integer.MIN_VALUE; }
        };
        var features = new Features(List.of(FRAME),List.of());
        var fix = CityGround.survey(0,0,1,ditch,features).fix(128+4);
        var fixed = plan(0,0,1,ditch,features).cells[128+4];
        assertEquals(64,fix.grade());
        for (int y = 58; y <= 64; y++) assertSame(fix.bare(y,1),fixed.state(y,1));
        assertTrue(fixed.state(65,1).isAir());
    }

    @Test void shallowAndDeepWaterSurviveUnderBothFeetAndTheOpening() {
        var t = new Terrain() {
            public int land(int x, int z) { return x == 0 ? 70 : Math.abs(x) < 8 ? 62 : 40; }
            public int water(int x, int z) { return x == 0 ? Integer.MIN_VALUE : 64; }
        };
        var ordinary = new Building(2, FRAME.rings(), 160, 0, "");
        for (int x0 : new int[]{-16,0}) {
            var f = new Features(List.of(FRAME), List.of(), map(CityWaterfront.WATERWAY));
            var p = plan(x0,0,1,t,f);
            var other = plan(x0,0,1,t,new Features(List.of(ordinary), List.of(), f.waterfront()));
            for (int x = x0; x < x0+16; x++) {
                var c = p.cells[128+x-x0];
                assertEquals(180,c.top());
                if (x == 0) { assertNull(c.state(70,1)); continue; }
                assertTrue(c.overWater());
                for (int y = t.land(x,8); y <= 64; y++) assertNull(c.state(y,1));
                boolean foot = Math.abs(x+.5) >= 11.4;
                if (foot) assertNull(other.cells[128+x-x0]);
                for (int y = 65; y <= 74; y++) assertEquals(foot,c.state(y,1).is(STONE_BRICKS));
                assertEquals(foot,!c.state(90,1).isAir());
                assertTrue(c.state(180,1).is(IRON_BLOCK));
            }
        }
    }

    private static Road crossing(double x, int layer, boolean path) {
        return new Road(x,-240,x,240,path ? "path" : "primary",false,layer > 0,false,layer,100,100,
                new RoadInfo(0,false,false,path ? 0 : 2,path ? 0 : 7,0,path ? "footway" : "","","",true));
    }

    @Test void roadsAndFootwaysKeepTheirBedOnlyThroughAnUnclaimedPortal() {
        var t = new Terrain();
        var lot = new Building(2, List.of(quad(2,8.5,10,5,0)), 18, 0, "white");
        for (boolean path : new boolean[]{false,true}) {
            var roads = List.of(crossing(2.5,0,path),crossing(13.5,0,path));
            var original = plan(0,0,1,t,new Features(List.of(),roads));
            var p = plan(0,0,1,t,new Features(List.of(FRAME),roads));
            for (int y = 63; y <= 64; y++) assertSame(original.cells[130].state(y,1),p.cells[130].state(y,1));
            for (int y = 65; y <= 68; y++) assertTrue(p.cells[130].state(y,1).isAir());
            assertTrue(p.cells[141].state(64,1).is(STONE_BRICKS));
            assertFalse(p.cells[141].state(65,1).isAir());
            var building = plan(0,0,1,t,new Features(List.of(lot),roads));
            for (var lots : List.of(List.of(FRAME,lot),List.of(lot,FRAME))) {
                var both = plan(0,0,1,t,new Features(lots,roads));
                for (int x = 0; x < 7; x++) for (int z = 6; z <= 10; z++) {
                    int i = z*16+x;
                    for (int y = 64; y <= building.cells[i].top(); y++)
                        assertSame(building.cells[i].state(y,1),both.cells[i].state(y,1));
                }
            }
        }
        var ditch = new Terrain() {
            public int land(int x, int z) { return z == 8 ? 62 : 64; }
            public int water(int x, int z) { return z == 8 ? 64 : Integer.MIN_VALUE; }
        };
        var culvert = plan(0,0,1,ditch,new Features(List.of(FRAME), List.of(crossing(2.5,0,false)),
                map(CityWaterfront.WATERWAY))).cells[130];
        assertTrue(culvert.state(65,1).is(GRAY_CONCRETE));
        assertNull(culvert.state(64,1));
        assertNull(culvert.state(63,1));
    }

    @Test void wetDeckPreservesTheRiverAndASeparateOwnerStillFillsTheBand() {
        var river = new Terrain() {
            public int land(int x, int z) { return 50; }
            public int water(int x, int z) { return 64; }
        };
        var roads = List.of(crossing(13.5,2,false),crossing(13.5,3,false));
        var f = new Features(List.of(FRAME),roads,map(CityWaterfront.WATERWAY));
        var c = plan(0,0,1,river,f).cells[141];
        for (int y = 50; y <= 64; y++) assertNull(c.state(y,1));
        for (int deck : new int[]{76,82}) {
            assertFalse(c.state(deck,1).isAir());
            for (int y = deck+1; y <= deck+4; y++) assertTrue(c.state(y,1).isAir());
        }
        assertTrue(c.state(88,1).isAir());
        assertFalse(c.state(89,1).isAir());
        var t = new Terrain();
        var other = new Building(2, List.of(quad(13,8,10,8,0)), 24, 0, "white");
        var building = plan(0,0,1,t,new Features(List.of(other),roads)).cells[141];
        var overlap = plan(0,0,1,t,new Features(List.of(FRAME,other),roads)).cells[141];
        int roof = building.top();
        assertTrue(roof > 86 && roof <= 88);
        assertFalse(building.state(roof,1).isAir());
        assertSame(building.state(roof,1),overlap.state(roof,1));
    }

    @Test void stackedTiltedHighAndLengthwiseDecksReserveTheirTravelBand() {
        var t = new Terrain();
        Road lower = crossing(13.5,2,false), upper = crossing(13.5,3,false);
        Road tilted = new Road(-226.5,-231.5,253.5,248.5,"primary",false,true,false,11,100,100,lower.info());
        Road along = new Road(-240,8.5,240,8.5,"primary",false,true,false,11,100,100,lower.info());
        for (var roads : List.of(List.of(lower,upper),List.of(upper,lower),List.of(tilted),List.of(along),
                List.of(lower,tilted),List.of(crossing(13.5,18,false)))) {
            var noFrame = plan(0,0,1,t,new Features(List.of(),roads));
            var f = new Features(List.of(FRAME),roads);
            var p = plan(0,0,1,t,f);
            var c = p.cells[141];
            int high = noFrame.cells[141].top();
            assertEquals(64+6*roads.stream().mapToInt(Road::layer).max().orElseThrow(), high);
            int low = roads.contains(lower) ? 76 : high;
            assertFalse(c.state(low-2,1).isAir());
            for (int y = low-1; y <= high+6; y++)
                assertSame(noFrame.cells[141].state(y,1), c.state(y,1), "travel y="+y);
            assertEquals(high+6 < 174, c.state(174,1).is(IRON_BLOCK));
            if (high+7 < 174) assertFalse(c.state(high+7,1).isAir());
            var probe = CityPlan.placementCell(13,8,t,f,b -> new CityBuilding(b,1,t));
            for (int y = 64; y <= 174; y++) assertSame(c.state(y,1),probe.state(y,1));
        }
        var rail = crossing(9.5,2,false);
        var edge = plan(0,0,1,t,new Features(List.of(FRAME),List.of(rail))).cells[141];
        assertTrue(edge.state(77,1).is(STONE_BRICK_WALL));
        assertFalse(edge.state(78,1).isAir(), "a verge alone does not cut the upright");
    }
}
