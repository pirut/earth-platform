package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.*;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityPodiumTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    static class Plain implements CityPlan.Terrain {
        CityGradeTrim.Cache cache;
        public int land(int x, int z) { return 60; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return 46; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean horizonCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
        public CityGradeTrim.Cache gradeInputs() { return cache; }
    }

    private static final long KEY = -6000000001L;
    static final Plain FLAT = new Plain();
    private static final List<double[]> LOT = box(-32, -24, 32, 24);
    static final Building P = part(1, LOT, 7, 11, new Podium(KEY, true));
    private static final Building T = part(2, box(-12, -12, 12, 12), 13, 96, new Podium(KEY, false));

    private static List<double[]> box(double x, double z, double right, double south) {
        return List.of(new double[]{x,z, right,z, right,south, x,south});
    }

    private static Building part(long id, List<double[]> rings, int base, int height, Podium tag) {
        return new Building(id, rings, height, base, "black", null,
                new BuildingShape(id == 1 ? KEY : id, false, true, null, null, null, false, tag));
    }

    static CityPlan plan(int x, int z, Plain t, Features f) {
        return CityPlan.build(x, z, 1, t, f, b -> new CityBuilding(b, 42, t));
    }

    private static CityPlan.Cell cell(Plain t, Building... parts) {
        return plan(0, 0, t, new Features(List.of(parts), List.of())).cells[3 * 16 + 9];
    }

    private static void same(CityPlan.Cell a, CityPlan.Cell b, int voxel) {
        assertEquals(a.top(), b.top());
        assertEquals(a.open(), b.open());
        assertEquals(a.crownClearanceY(), b.crownClearanceY());
        assertEquals(a.keepsVegetation(), b.keepsVegetation());
        assertEquals(a.mappedWater(), b.mappedWater());
        for (int y = 48; y <= a.top() + 41; y++) assertSame(a.state(y, voxel), b.state(y, voxel), "y=" + y);
    }

    @Test void joinedTowerSitsOnGlazedRoofAndUpperPartsKeepTheirOwnAir() {
        var wing = part(3, box(12, -12, 36, 12), 13, 90, null);
        var mast = part(4, box(8, 2, 11, 5), 93, 120, null);
        var buildings = List.of(P, T, wing, mast);
        var towers = new CityTowers((x,z,w) -> buildings);
        var t = new Plain() {
            public CityTowers.Member tower(Building b) { return towers.member(b); }
        };
        assertEquals(CityTowers.Role.JOINED, towers.member(T).role());
        assertEquals(CityTowers.Role.SPIRE, towers.member(mast).role());
        var f = new Features(buildings, List.of());
        var before = CityPlan.placementCell(9, 3, t, f, b -> new CityBuilding(b, 42, t));
        var c = cell(t, P, T, wing, mast);
        same(c, cell(t, mast, wing, T, P), 1);
        assertTrue(before.state(71, 1).is(LIGHT_BLUE_STAINED_GLASS));
        assertTrue(before.state(72, 1).isAir());
        assertTrue(c.state(72, 1).is(POLISHED_DEEPSLATE));
        assertEquals(before.top(), c.top());
        assertEquals(before.open(), c.open());
        assertEquals(before.keepsVegetation(), c.keepsVegetation());
        assertEquals(before.crownClearanceY(), c.crownClearanceY());
        for (int y = 68; y <= c.top() + 40; y++) if (y != 72) assertSame(before.state(y, 1), c.state(y, 1));
        for (int voxel : new int[]{2,4,8}) same(before, c, voxel);
        assertTrue(c.state(62, 1).is(SMOOTH_STONE));
        assertNull(c.state(59, 1));
        for (int y = 63; y < 67; y++) assertTrue(c.state(y, 1).isAir());
    }

    @Test void onlyOneAirCourseBetweenActualWinnersCanBeSeated() {
        for (int delta = -2; delta <= 2; delta++) {
            var tower = part(2, T.rings(), 13 + delta, 96, T.shape().podium());
            assertEquals(delta == 0, cell(FLAT, P, tower).state(72, 1).is(POLISHED_DEEPSLATE));
        }
        var wrong = part(2, T.rings(), 13, 96, new Podium(KEY + 1, false));
        assertTrue(cell(FLAT, P, wrong).state(72, 1).isAir());
        var extra = part(3, T.rings(), 15, 52, T.shape().podium());
        assertTrue(cell(FLAT, P, T, extra).state(72, 1).isAir());
        for (Building owner : List.of(part(4, LOT, 9, 11, null), part(5, LOT, 13, 110, null),
                part(6, LOT, 10, 21, null), part(7, LOT, 12, 16, null))) {
            var c = cell(FLAT, P, T, owner);
            var old = CityPlan.placementCell(9, 3, FLAT, new Features(List.of(P,T,owner), List.of()),
                    b -> new CityBuilding(b, 42, FLAT));
            assertFalse(c.state(72, 1).is(POLISHED_DEEPSLATE));
            assertSame(old.state(72, 1), c.state(72, 1));
            assertTrue(c.state(62, 1).is(SMOOTH_STONE));
        }
        for (int base : new int[]{0, 6, 7}) {
            var lower = part(8, LOT, base, 29, null);
            same(cell(FLAT, P, lower, T), cell(FLAT, part(1, LOT, 7, 11, null), lower, T), 1);
        }
        assertNull(cell(FLAT, T).state(60, 1));
        assertNull(cell(FLAT, part(1, LOT, 7, 11, null), T).state(60, 1));
    }

    @Test void culledSlicesHaveNoVoteAndAFittedTowerCapCannotClaimASeat() {
        // This footprint has a much lower datum than the platform. Finish culls
        // its entire column, leaving the two raised slices in their original order.
        var hill = new Plain() {
            public int land(int x, int z) { return x == 20 && z == 4 ? 25 : 60; }
        };
        var buried = part(20, box(8,0,32,8), 0, 8, null);
        assertTrue(new CityBuilding(buried,42,hill).top < hill.land(9,3) - 1);
        same(cell(hill,P,T), cell(hill,T,buried,P), 1);
        var details = new BuildingDetails("roof","",false,"","",96,0,"","","hipped","","",4,List.of());
        var cap = new Building(2,T.rings(),96,13,"black",null,
                new BuildingShape(2,false,true,null,details,null,false,T.shape().podium()));
        assertNotNull(new CityBuilding(cap,42,FLAT).cap);
        var c = cell(FLAT,cap,P);
        assertTrue(c.state(72,1).isAir());
        assertTrue(c.state(62,1).is(SMOOTH_STONE));
    }

    @Test void rotatedNegativeGridSupportsTheCeilingAndLeavesTheRestOpen() {
        var rotated = part(1, List.of(new double[]{-26,-48, 14,-18, -10,14, -50,-16}), 7, 11, P.shape().podium());
        var b = new CityBuilding(rotated, 42, FLAT);
        var f = new Features(List.of(rotated), List.of());
        int shafts = 0, lights = 0, open = 0;
        for (int x0 : new int[]{-32,-16}) for (int z0 : new int[]{-32,-16}) {
            var plan = plan(x0, z0, FLAT, f);
            assertEquals(60, plan.lowest);
            for (int i = 0; i < 256; i++) {
                var s = b.sample(x0 + (i & 15) + .5, z0 + (i >> 4) + .5, 1);
                if (s == null) continue;
                var c = plan.cells[i];
                int u = Math.floorMod(s.u(), 10), v = Math.floorMod(s.v(), 10);
                assertEquals(s.roof(), c.top());
                assertNull(c.state(59, 1));
                assertTrue(c.replaced(60));
                int level = 60;
                while (c.state(level, 1).is(STONE)) level++;
                assertTrue(level <= 62);
                if (s.inset() >= 1.75 && u < 2 && v < 2) {
                    shafts++;
                    assertTrue(c.state(level, 1).is(POLISHED_ANDESITE));
                    assertTrue(c.state(level + 1, 1).is(POLISHED_ANDESITE));
                    for (int y = level + 2; y < 66; y++) assertTrue(c.state(y, 1).is(QUARTZ_PILLAR));
                    assertTrue(c.state(66, 1).is(CUT_SANDSTONE));
                } else {
                    open++;
                    for (int y = level + 1; y < 67; y++) assertTrue(c.state(y, 1).isAir());
                }
                if (s.inset() >= 1.75 && u == 5 && v == 5) {
                    lights++;
                    assertTrue(c.state(67, 1).is(OCHRE_FROGLIGHT));
                } else assertTrue(c.state(67, 1).is(SMOOTH_QUARTZ) || c.state(67, 1).is(SMOOTH_SANDSTONE));
                for (int y = 68; y <= c.top(); y++) assertSame(s.state(y, 1), c.state(y, 1));
            }
        }
        assertTrue(shafts > 20 && lights > 4 && open > 800);
    }

    @Test void tightBaysLightsAndOverflowLimits() {
        var b = new CityBuilding(P, 42, FLAT);
        for (double inset : new double[]{1.749, 1.75}) for (int gap : new int[]{2,3,4,5,6,14,15}) {
            var s = new CityBuilding.Slice(b, 71, 71, 0, -5, -15, false,false,false,false,false,inset,0,0);
            int ground = 67 - gap;
            var bay = CityPodium.prepare(List.of(s), ground, Integer.MIN_VALUE);
            if (gap < 3 || gap > 14) {
                assertNull(bay);
                continue;
            }
            assertEquals(Math.max(ground, Math.min(ground + 3, 62)), bay.target);
            assertEquals(gap >= 4 && inset >= 1.75, bay.state(67).is(OCHRE_FROGLIGHT));
            for (int y = ground + 1; y < 67; y++) assertTrue(bay.state(y).isAir());
        }
        var p = b.sample(9.5, 3.5, 1);
        var tower = new CityBuilding(T, 42, FLAT).sample(9.5, 3.5, 1);
        for (int water : new int[]{68,69}) {
            var bay = CityPodium.prepare(List.of(tower,p), 66, water);
            if (water == 68) {
                assertFalse(bay.floor);
                assertEquals(72, bay.seat);
            } else assertNull(bay);
        }
        for (int g : new int[]{Integer.MIN_VALUE, Integer.MAX_VALUE})
            assertNull(CityPodium.prepare(List.of(tower,p), g, Integer.MIN_VALUE));
    }

    @Test void streetsBridgesMappedWaterAndSpecialOwnersStayIntact() {
        var plain = part(1, LOT, 7, 11, null);
        for (var kind : List.of("track", "path", "minor")) for (int layer : new int[]{0,1,2}) {
            var road = new Road(-80,3.5,80,3.5,kind,false,layer == 1,layer == 0,layer,90,90);
            var f = new Features(List.of(P,T), List.of(road));
            var before = new Features(List.of(plain,T), List.of(road));
            same(plan(0,0,FLAT,before).cells[57], plan(0,0,FLAT,f).cells[57], 1);
        }
        for (int flag : new int[]{CityWaterfront.OCEAN, CityWaterfront.LAKE, CityWaterfront.POOL,
                CityWaterfront.PIER, CityWaterfront.WATERWAY}) {
            int[] raster = new int[256];
            raster[57] = flag;
            var map = CityWaterfront.raster(0,0,16,raster);
            var f = new Features(List.of(P,T), List.of(), map);
            var before = new Features(List.of(plain,T), List.of(), map);
            same(plan(0,0,FLAT,before).cells[57], plan(0,0,FLAT,f).cells[57], 1);
        }
        var ruins = new Building(30, box(9,0,15,8), 16, 9, "", null,
                new BuildingShape(30, false, true, new Architecture(Use.RUINS,0,0,0)));
        var frame = new Building(31, box(-8,1,26,6), 110, 0, "", null, new BuildingShape(31,false,true,null,
                new BuildingDetails("tower","",false,"bridge_structure","transportation",110,
                        0,"","","","","",0,List.of())));
        assertNotNull(new CityBuilding(frame, 42, FLAT).frame);
        assertTrue(new CityBuilding(ruins, 42, FLAT).ruins());
        for (var owner : List.of(frame, ruins)) {
            assertNotNull(new CityBuilding(owner,42,FLAT).sample(9.5,3.5,1));
            same(cell(FLAT, plain,T,owner), cell(FLAT,P,T,owner), 1);
        }
    }

    @Test void retainedWaterGetsOnlyAHighSeatAndDryRepairsKeepTheirFill() {
        var plain = part(1, LOT, 7, 11, null);
        var water = new Plain() {
            public int water(int x, int z) { return 62; }
            public CityGradeTrim.Cache gradeInputs() { return fail("seat alone must not solve"); }
        };
        var before = cell(water, plain, T);
        var wet = cell(water, P, T);
        for (int y = 50; y <= wet.top(); y++) {
            if (y == 74) assertTrue(wet.state(y, 1).is(POLISHED_DEEPSLATE));
            else assertSame(before.state(y, 1), wet.state(y, 1));
        }
        var repair = new Plain() {
            public int land(int x, int z) { return x == 9 && z == 3 ? 55 : 60; }
            public int water(int x, int z) { return x == 9 && z == 3 ? 59 : Integer.MIN_VALUE; }
        };
        int[] flags = new int[256];
        flags[57] = CityWaterfront.PARKING;
        var map = CityWaterfront.raster(0,0,16,flags);
        before = plan(0,0,repair,new Features(List.of(plain,T), List.of(), map)).cells[57];
        var dry = plan(0,0,repair,new Features(List.of(P,T), List.of(), map)).cells[57];
        assertNotNull(before.state(57, 1));
        for (int y = 50; y < 60; y++) assertSame(before.state(y, 1), dry.state(y, 1));
        for (int y = 60; y <= 62; y++) assertFalse(dry.state(y, 1).isAir());
    }

    @Test void placementCoarseLegacyAndDerivedPartsNeverBuildTheArcade() {
        var t = new Plain() {
            public CityGradeTrim.Cache gradeInputs() { return fail("unexpected grade input"); }
        };
        var b = new CityBuilding(P, 42, t);
        assertNull(new CityBuilding(b, P, b).podium);
        assertNull(new CityBuilding(new Building(2,LOT,11,7,"black",P,P.shape()), 42, t).podium);
        var f = new Features(List.of(P,T), List.of());
        assertNull(CityPlan.placementCell(9,3,t,f,x -> new CityBuilding(x,42,t)).state(60,1));
        for (int step : new int[]{2,4,8}) {
            var coarse = CityPlan.build(0,0,step,t,f,x -> new CityBuilding(x,42,t));
            assertFalse(coarse.hasFloor);
            assertNull(coarse.cells[0].state(60,step));
        }
        for (int v = 1; v <= 4; v++) {
            int style = v;
            var old = new Plain() {
                public boolean detailedCities() { return style >= 2; }
                public boolean horizonCities() { return style >= 3; }
                public boolean urbanCities() { return style >= 4; }
                public boolean overtureCities() { return false; }
            };
            assertNull(new CityBuilding(P,42,old).podium);
            assertNull(cell(old,P,T).state(60,1));
        }
        var street = new Road(-96,6.5,96,6.5,"track",false,false,false,0,0,0);
        var ordinary = CityPlan.layout(0,0,1,t,new Features(List.of(T), List.of(street)),
                x -> new CityBuilding(x,42,t),-1,null);
        assertNull(new CityGradeTrim.Input(0,0,ordinary,t).sites);
    }

    @Test void sharedStreetAndFloorInputsSurviveRotationAndReverseChunkOrder() throws Exception {
        var platform = part(1,box(-32,-19,32,3),7,11,P.shape().podium());
        var roads = List.of(new Road(-96,6.5,96,6.5,"track",false,false,false,0,0,0),
                new Road(-96,11.5,96,11.5,"track",false,false,false,0,0,0));
        var f = new Features(List.of(platform),roads);
        var t = new Plain() {
            public int land(int x, int z) { return z == 6 ? 79 : 77; }
        };
        var left = plan(-16,0,t,f);
        var right = plan(0,0,t,f);
        var visits = ConcurrentHashMap.newKeySet();
        t.cache = new CityGradeTrim.Cache((x,z) -> {
            assertTrue(visits.add(List.of(x,z)), "layout fetched twice in one solve");
            return f;
        });
        var raw = CityPlan.layout(0,0,1,t,f,b -> new CityBuilding(b,42,t),-1,null);
        assertTrue(raw.hasFloor && raw.needsTrim());
        var inputs = CityGradeTrim.inputs(raw,0,0,t,f,b -> new CityBuilding(b,42,t));
        var center = inputs.at(0,0);
        assertEquals(79, center.height[136]);
        assertEquals(77, center.height[0]);
        assertEquals(78, CityGradeTrim.solve(inputs).grade(136));
        assertTrue(visits.contains(List.of(-16,0)));
        try (var workers = Executors.newFixedThreadPool(2)) {
            workers.submit(() -> {
                for (int k = 100; k < 420; k++)
                    CityGradeTrim.inputs(CityPlan.EMPTY,16*k,0,t,f,b -> fail());
                t.cache.shed();
            }).get();
            var grade = new CityPodiumGrade(inputs);
            assertSame(center, inputs.at(0,0));
            assertEquals(78, grade.level(0));
            assertEquals(77, grade.level(32));
            assertEquals(77, center.height[0]);
            assertEquals(79, center.height[136]);
            assertFalse(visits.contains(List.of(0,0)));
            t.cache = new CityGradeTrim.Cache((x,z) -> f);
            var reversed = new Features(List.of(platform),roads.reversed());
            var east = workers.submit(() -> plan(0,0,t,reversed));
            var west = workers.submit(() -> plan(-16,0,t,reversed));
            for (var pair : List.of(List.of(right,east.get()),List.of(left,west.get()))) {
                var result = pair.getLast();
                assertEquals(78, result.cells[136].top());
                assertEquals(76, result.lowest); // Street bed below the floor.
                for (int i = 0; i < 256; i++) {
                    var expected = pair.getFirst().cells[i];
                    if (expected == null) assertNull(result.cells[i]);
                    else same(expected, result.cells[i], 1);
                }
            }
        }
        assertTrue(left.cells[31].state(78,1).is(STONE_STAIRS));
        assertSame(left.cells[31].state(78,1), right.cells[16].state(78,1));
    }
}
