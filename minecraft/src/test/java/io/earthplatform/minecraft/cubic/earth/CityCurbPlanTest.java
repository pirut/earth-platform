package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.*;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.HashMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityCurb.*;
import static io.earthplatform.minecraft.cubic.earth.CityDryApproachTest.*;
import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityCurbPlanTest {
    @BeforeAll static void bootstrap() { CityPodiumTest.bootstrap(); }

    private static final int X = -6237170, Z = -3770208;
    private static final RoadInfo INFO = new RoadInfo(0,false,false,2,6,40,"","","United States",true);

    private static Road road(double x, double z, double dx, double dz) {
        return new Road(x-256*dx,z-256*dz,x+256*dx,z+256*dz,"secondary",false,false,false,0,0,0,INFO);
    }

    private static Streets midtown(int water, boolean paint) {
        double line = Z + .5 - (paint ? 0 : 2.5);
        return new Streets((x,z) -> x == X && (z == Z || !paint && z == Z + 1) ? 65
                : z == (int)Math.floor(line) ? 70 : 72, road(X,line,1,0)) {
            public int water(int x, int z) { return land(x,z) == 65 ? water : Integer.MIN_VALUE; }
        };
    }

    private static CityPlan raw(Streets t, int x, int z) {
        return CityPlan.layout(x,z,1,t,t.features,b -> fail(),-1,null);
    }

    private static CityPlan build(Streets t, int x, int z) {
        return CityPlan.build(x,z,1,t,t.features,b -> fail());
    }

    @Test void signedMidtownFillWalksFromBothAnglesAndTheWaterlineStaysFull() {
        for (int water : new int[]{69,70}) {
            var t = midtown(water,false);
            int x0 = X & ~15, i = X & 15;
            var layout = raw(t,x0,Z);
            var input = new Input(x0,Z,layout,t);
            assertEquals(72,input.height[i]);
            assertEquals(70,input.floor[i]);
            var after = build(t,x0,Z);
            var p = after.cells[i];
            var q = after.cells[i+16];
            assertEquals(71,q.top());
            assertEquals(water == 69 ? 70 : 71,p.top());
            assertTrue(p.state(p.top()-1,1).is(STONE));
            assertTrue(p.state(p.top()+1,1).isAir());
            assertTrue(p.state(p.top(),1).is(GRAY_CONCRETE));
            assertTrue(q.state(70,1).is(STONE));
            assertTrue(q.state(71,1).is(water == 69 ? POLISHED_ANDESITE_SLAB : POLISHED_ANDESITE));
            assertTrue(q.state(71,2).is(POLISHED_ANDESITE));
            assertTrue(q.state(72,1).isAir());
            var probe = CityPlan.placementCell(X,Z,t,new CityPlan.PlacementInput(x0,Z,t.features),b -> fail());
            assertEquals(72,probe.top());
            assertEquals(probe.open(),p.open());
            assertEquals(probe.keepsVegetation(),p.keepsVegetation());
            if (water == 70) continue;
            var blocks = new HashMap<BlockPos,BlockState>();
            var driver = new BlockPos(X,70,Z);
            var sidewalk = driver.offset(0,1,1);
            blocks.put(driver,p.state(70,1));
            blocks.put(sidewalk,q.state(71,1));
            for (var from : List.of(driver.north(), driver.north().east())) {
                blocks.put(from,GRAY_CONCRETE.defaultBlockState());
                assertEquals(0,CityCurbSolverTest.rise(blocks,from,driver));
                assertEquals(.5,CityCurbSolverTest.rise(blocks,driver,sidewalk));
                blocks.put(driver.above(),GRAY_CONCRETE.defaultBlockState());
                assertEquals(1,CityCurbSolverTest.rise(blocks,from,driver.above()));
                blocks.remove(driver.above());
            }
            t.cache.shed();
            t.profiles.shed();
            build(t,x0,Z-16);
            var again = build(t,x0,Z);
            assertSame(q.state(71,1),again.cells[i+16].state(71,1));
            assertSame(p.state(70,1),again.cells[i].state(70,1));
            assertEquals(72,input.height[i]);
        }
    }

    @Test void paintMovesIntactAndChunkMaximaCannotVetoAnotherOwner() {
        var t = midtown(69,true);
        int x = X & ~15, i = X & 15;
        var layout = raw(t,x,Z);
        var paint = layout.cells[i].state(72,1);
        assertTrue(paint.is(YELLOW_TERRACOTTA));
        for (int max : new int[]{72, Integer.MAX_VALUE-5}) {
            layout.highest = max;
            var inputs = CityGradeTrim.inputs(layout,x,Z,t,t.features,b -> fail());
            assertEquals(70,CityGradeTrim.solve(inputs).grade(i));
            t.cache.shed();
        }
        var c = build(t,x,Z).cells[i];
        assertSame(paint,c.state(70,1));
        assertTrue(c.state(69,1).is(STONE));
        assertTrue(c.state(71,1).isAir());
        assertTrue(c.state(72,1).isAir());
    }

    @Test void boundedWriterProofUsesLongDifferencesIncludingRunoff() {
        int low = Integer.MIN_VALUE, high = Integer.MAX_VALUE;
        assertFalse(writable(low,low+2,null));
        assertTrue(writable(low+1,low+2,null));
        assertTrue(writable(high-42,high-40,null));
        assertFalse(writable(high-42,high-39,null));
        assertFalse(writable(70,72,new CityGround.Fix(72,60,high,false,STONE)));
        assertFalse(writable(-1,0,new CityGround.Fix(0,-8,high-1,false,STONE)));
        assertTrue(writable(0,1,new CityGround.Fix(1,-8,high-1,false,STONE)));
        assertFalse(writable(low+1,0,new CityGround.Fix(0,low,-2,false,STONE)));
    }

    @Test void nullCellsUseTheirOwnProtectedMapEvenAfterEviction() {
        int[] mask = new int[256];
        mask[0] = CityWaterfront.POOL;
        var empty = new Features(List.of(),List.of());
        var owner = new Features(List.of(),List.of(),CityWaterfront.raster(0,0,16,mask));
        var t = new CityPodiumTest.Plain();
        t.cache = new Cache((x,z) -> x == 0 && z == 0 ? owner : empty);
        for (int n = 0; n < 2; n++) {
            var inputs = CityGradeTrim.inputs(CityPlan.EMPTY,-16,0,t,empty,b -> fail());
            var right = inputs.at(1,0);
            assertEquals(BLOCK_ARM | BLOCK_DIAGONAL,right.curb[0]);
            assertEquals(0,right.curb[1]);
            assertEquals(0,inputs.at(0,0).curb[0]);
            t.cache.shed();
            assertSame(right,inputs.at(1,0));
        }
    }

    @Test void exactSourceApproachVetoesFixedWinnerWithNoDryMoves() {
        Road approach = new Road(-20,6.5,96,6.5,"track",false,false,false,0,0,0);
        Road parallel = new Road(-96,6.5,96,6.5,"path",false,false,false,0,0,0);
        for (boolean bridge : new boolean[]{false,true}) {
            var t = new Streets((x,z) -> 70, bridge
                    ? new Road[]{parallel,approach,bridge(-85,-20,6.5,1)} : new Road[]{parallel,approach});
            var sampler = t.profiles.sampler(0,0);
            var profile = sampler.sample(approach,8.5,8.5,t.features);
            assertFalse(profile.approach());
            assertEquals(bridge,sampler.evidence(approach,8.5,8.5,profile,false,false).approach());
            for (int x : new int[]{0,-8}) {
                var input = t.input(x);
                assertEquals(0,input.moves[P]);
                assertEquals(DRIVER,input.role[P]);
                assertEquals(!bridge,(input.curb[P] & SAFE) != 0);
            }
        }
    }

    @Test void targetCoreWinsAndMissingSegmentCannotBorrowMatchingTerrain() {
        var r = road(0,.5,1,0);
        var t = new Streets((x,z) -> z == 8 ? 75 : 70,r) {
            public Features surroundings(int x, int z, int width) {
                if (x == -192) return features;
                if (x < -192) return new Features(List.of(),List.of(road(0,8.5,1,0)));
                return new Features(List.of(),List.of());
            }
        };
        assertEquals(70,t.profiles.projectedHeight(r,0,0,t.features).orElseThrow());
        assertEquals(75,t.profiles.projectedHeight(r,-1,0,t.features).orElseThrow());
        assertEquals(70,t.profile(r,128.5,.5).y());
        assertTrue(t.profiles.projectedHeight(r,128,0,t.features).isEmpty());
    }

    @Test void flatFixedSidewalksNeverFetchLayoutsEvenAtCoreCorners() {
        for (int x : new int[]{-1,0,32,47,127,128}) for (int z : new int[]{-1,0,32,47,127,128}) {
            var t = new Streets((a,b) -> 70,road(x,z-3,1,0)) {
                int reads;
                public Cache gradeInputs() { return fail("flat street requested a grade layout"); }
                public Features surroundings(int a, int b, int width) { reads++; return features; }
            };
            int x0 = x & ~15, z0 = z & ~15;
            var plan = build(t,x0,z0);
            var c = plan.cells[(x&15)+16*(z&15)];
            assertTrue(c.state(70,1).is(POLISHED_ANDESITE));
            boolean corner = (x&127) == 0 || (x&127) == 127;
            corner &= (z&127) == 0 || (z&127) == 127;
            assertTrue(t.reads >= 1 && t.reads <= (corner ? 2 : 1), x+","+z+" reads "+t.reads);
        }
    }

    @Test void fixedDiagonalSlopeNeedsTwoMatchingLowsAndOnlyFullV5ChangesTheTile() {
        var r = road(0,5.6,1,1);
        var t = new Streets((x,z) -> 70+Math.floorDiv(x+z,16),r);
        var layout = t.layout(0);
        assertFalse(layout.needsTrim());
        int i = 193;
        assertTrue(layout.cells[i].state(71,1).is(SMOOTH_STONE));
        assertEquals(5,projectedLows(layout,i,0,0,71,r,t.profiles,t.features));
        var conflict = new Streets((x,z) -> 71,r);
        assertEquals(0,projectedLows(layout,i,0,0,71,r,conflict.profiles,conflict.features));
        var c = t.build(0).cells[i];
        assertTrue(c.state(71,1).is(SMOOTH_STONE_SLAB));
        for (int y = 68; y < 75; y++) if (y != 71) assertSame(layout.cells[i].state(y,1),c.state(y,1));
        assertEquals(layout.cells[i].top(),c.top());
        for (int v = 1; v <= 5; v++) {
            int version = v;
            var old = new Streets(t.ground,r) {
                public boolean urbanCities() { return version >= 4; }
                public boolean detailedCities() { return version >= 2; }
                public boolean horizonCities() { return version >= 3; }
                public boolean overtureCities() { return version == 5; }
                public Cache gradeInputs() { return fail("unexpected curb check"); }
            };
            for (int step : new int[]{1,2,4,8}) if (v != 5 || step != 1) {
                var plan = CityPlan.build(0,0,step,old,old.features,b -> fail());
                for (var cell : plan.cells) if (cell != null) {
                    var state = cell.state(cell.top(),step);
                    if (state != null) assertFalse(state.is(SMOOTH_STONE_SLAB) || state.is(POLISHED_ANDESITE_SLAB)
                            || state.is(STONE_STAIRS) || state.is(POLISHED_ANDESITE_STAIRS));
                }
            }
        }
    }

    @Test void fixedCornersUseTheOwningChunkAcrossProfileSeamsInEitherOrder() {
        for (int z : new int[]{-1,0,15,16,127,128}) {
            int offset = z-12;
            var r = new Road(-96,offset-90.4,96,offset+101.6,"secondary",false,false,false,0,0,0,INFO);
            var t = new Streets((x,b) -> 70+Math.floorDiv(x+b-offset,16),r);
            int origin = z & ~15, i = 1+16*(z&15);
            var first = build(t,0,origin);
            assertTrue(first.cells[i].state(71,1).is(SMOOTH_STONE_SLAB));
            t.cache.shed();
            t.profiles.shed();
            build(t,0,origin + ((z&15) == 0 ? -16 : 16));
            assertSame(first.cells[i].state(71,1),build(t,0,origin).cells[i].state(71,1));
        }
    }

    private static Road motorway(int layer, double z, boolean ramp) {
        var info = new RoadInfo(1,ramp,false,0,0,0,"","","",true);
        return new Road(-96,z,96,z,"motorway",false,true,true,layer,100,100,info);
    }

    @Test void oneBuildFinishesStreetFloorAndForkInEitherSourceOrder() {
        var podium = new Building(1,List.of(new double[]{-32,-19,32,-19,32,2,-32,2}),11,7,"black",null,
                CityPodiumTest.P.shape());
        var low = motorway(1,11.75,true);
        var high = motorway(2,18,false);
        var street = new Road(-96,4.5,96,4.5,"track",false,false,false,0,0,0);
        var f = new Features(List.of(podium),List.of(low,high,street));
        var t = new CityPodiumTest.Plain() {
            public int land(int x, int z) {
                if (z == 24) return 62;
                if (z == 4) return x == 8 ? 60 : 64;
                return z >= 7 ? 64 : 66;
            }
            public int water(int x, int z) { return x == 8 && z == 4 ? 63 : Integer.MIN_VALUE; }
            public Features surroundings(int x, int z, int width) {
                return new Features(List.of(),List.of(motorway(1,-8,true),motorway(2,24,false),street));
            }
        };
        var original = CityPlan.layout(0,0,1,t,f,b -> new CityBuilding(b,42,t),-1,null);
        assertTrue(original.hasFloor && original.needsTrim());
        int lane = 4*16+8, split = 14*16+8;
        assertEquals(66,original.cells[lane].top());
        assertTrue(original.cells[split].state(72,1).is(GRAY_CONCRETE));

        for (var order : List.of(f,new Features(f.buildings(),f.roads().reversed()))) {
            var seen = new java.util.HashSet<List<Integer>>();
            t.cache = new Cache((x,z) -> {
                assertTrue(seen.add(List.of(x,z)));
                return order;
            });
            var plan = CityPodiumTest.plan(0,0,t,order);
            assertTrue(plan.cells[0].state(67,1).is(STONE_STAIRS));
            assertEquals(64,plan.cells[lane].top());
            assertTrue(plan.cells[split].state(72,1).isAir());
            assertTrue(plan.cells[split].state(73,1).is(STONE_BRICKS));
            assertSame(original.cells[split].state(74,1),plan.cells[split].state(74,1));
        }
    }
}
