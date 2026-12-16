package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.earthplatform.minecraft.cubic.earth.CityDryApproachTest.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityMotorwayForkTest {
    @BeforeAll static void bootstrap() throws Exception { EarthShorelineTest.bootRegistries(); }

    // At (8.5, 8.5) the ramp and through lane have travel radii 1.75 and 3.5.
    private static final Road RAMP = motorway(1, 5.75, true);
    private static final Road MAIN = motorway(2, 12, false);
    private static final Road GROUND = new Road(-96,8.5,96,8.5,"track",false,false,false,0,0,0);

    private static RoadInfo info(int direction, boolean ramp, int lanes, double width) {
        return new RoadInfo(direction,ramp,false,lanes,width,0,"","","",true);
    }

    private static Road motorway(int layer, double z, boolean ramp) {
        return new Road(-96,z,96,z,"motorway",false,true,true,layer,100,100,info(1,ramp,0,0));
    }

    private static Road reverse(Road r) {
        return new Road(r.endX(),r.endZ(),r.x(),r.z(),r.kind(),false,true,true,r.layer(),100,100,
                info(-1,r.info().ramp(),0,0));
    }

    // Keep the solved grades fixed while varying the cross section, tags or extra contenders.
    // The two parallel source profiles lift six and twelve blocks off their respective ground.
    private static Streets fixed(int lower, int gap, Road... roads) {
        return new Streets((x,z) -> z == 24 ? lower + gap - 12 : lower - 6, roads) {
            public Features surroundings(int x, int z, int width) {
                return new Features(List.of(), List.of(motorway(1,-8,true),motorway(2,24,false)));
            }
        };
    }

    private static Object get(Object object, String name) throws Exception {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object,value);
    }

    private static int count(CityPlan.Cell c) throws Exception {
        return ((List<?>)get(c,"decks")).size();
    }

    private static void separate(CityPlan plan) throws Exception {
        var method = CityPlan.class.getDeclaredMethod("separateForks");
        method.setAccessible(true);
        method.invoke(plan);
    }

    private static void same(CityPlan.Cell before, CityPlan.Cell after, int step) throws Exception {
        assertEquals(count(before),count(after));
        assertEquals(before.top(),after.top());
        for (int y = 60; y <= 115; y++) assertSame(before.state(y,step),after.state(y,step),"Y=" + y);
    }

    private static void decision(boolean removeLower, Road... roads) throws Exception {
        var t = fixed(70,4,roads);
        var original = t.layout(0).cells[P];
        assertEquals(2,count(original),List.of(roads).toString());
        var c = t.build(0).cells[P];
        assertEquals(1,count(c));
        int y = removeLower ? 74 : 70;
        assertEquals(y,c.top());
        assertEquals(y,get(c,"deck"));
        assertEquals(removeLower ? 71 : 69,get(c,"bed"));
        assertSame(get(((List<?>)get(c,"decks")).getFirst(),"street"),get(c,"bridge"));
        assertSame(original.state(y,1),c.state(y,1));
        assertEquals(original.crownClearanceY(),c.crownClearanceY());
        assertFalse(c.open());
        assertFalse(c.keepsVegetation());
    }

    private static void retained(Road... roads) throws Exception {
        var t = fixed(70,4,roads);
        var original = t.layout(0).cells[P];
        assertEquals(2,count(original),List.of(roads).toString());
        same(original,t.build(0).cells[P],1);
    }

    @Test void gapsZeroThroughFivePreservePavingReplacementBoundsAndOldCanopy() throws Exception {
        for (int gap = 0; gap <= 5; gap++) for (boolean upper : new boolean[]{false,true}) {
            Road a = upper ? RAMP : motorway(1,6.25,true);
            Road b = upper ? MAIN : motorway(2,13,false);
            var t = fixed(70,gap,a,b);
            var old = t.layout(0).cells[P];
            var plan = t.build(0);
            var c = plan.cells[P];
            if (gap == 0 || gap == 5) {
                assertEquals(2,count(old));
                same(old,c,1);
                continue;
            }
            assertEquals(1,count(c));
            assertEquals(upper ? 70+gap : 70,c.top());
            assertEquals(69,get(c,"low"));
            assertEquals(69,get(c,"structureLow"));
            assertTrue(c.replaced(69));
            assertNull(c.state(68,1));
            assertSame(old.state(c.top(),1),c.state(c.top(),1));
            if (upper) {
                assertTrue(c.state(c.top(),1).is(WHITE_CONCRETE));
                int bed = Math.min(69+gap,71);
                for (int y = 69; y < bed; y++) assertTrue(c.state(y,1).isAir());
                for (int y = bed; y < c.top(); y++) assertTrue(c.state(y,1).is(STONE_BRICKS));
            } else {
                assertTrue(c.state(69,1).is(STONE_BRICKS));
                assertTrue(plan.clearance >= 40+gap);
            }
            for (int y = c.top()+1; y <= 110+gap; y++) assertTrue(c.state(y,1).isAir());
            assertNull(c.state(111+gap,1));
        }
    }

    @Test void tiesDropEitherRampAndBothInputOrdersKeepTheSameLane() throws Exception {
        for (boolean rampBelow : new boolean[]{true,false}) {
            Road a = motorway(1,rampBelow ? 6 : 4.25,rampBelow);
            Road b = motorway(2,rampBelow ? 12.75 : 11,!rampBelow);
            decision(rampBelow,a,b);
            decision(rampBelow,b,a);
            decision(rampBelow,reverse(a),b);
            decision(rampBelow,reverse(b),a);
        }
        decision(false,motorway(1,6.25,true),motorway(2,13,false));
        decision(true,motorway(1,4,false),motorway(2,10.25,true));
        retained(RAMP,motorway(2,10.5,true));
        retained(motorway(1,4,false),MAIN);
    }

    private static Road angled(double dx, double dz, double distance, int direction) {
        double x = 8.5-distance*dz, z = 8.5+distance*dx;
        return new Road(x-32*dx,z-32*dz,x+32*dx,z+32*dz,"motorway",false,true,true,2,100,100,
                info(direction,false,0,0));
    }

    @Test void onlyCodirectionalInterveningShouldersBeyondTheLaneCanYield() throws Exception {
        decision(true,RAMP,angled(.98,Math.sqrt(1-.98*.98),3.5,1));
        retained(RAMP,angled(.97,Math.sqrt(1-.97*.97),3.5,1));
        retained(RAMP,angled(.96,.28,3.5,1));
        retained(RAMP,angled(1,0,3.5,-1));
        retained(RAMP,angled(1,0,-3.5,1));
        retained(RAMP,angled(1,0,0,1));
        retained(motorway(1,6.75,true),MAIN);
        decision(true,motorway(1,Math.nextDown(6.75),true),MAIN);
        // Both excesses are positive. The farther edge is painted, so neither may go.
        retained(motorway(1,6.7,true),motorway(2,12.125,false));
        var scaled = new Streets((x,z) -> z == 11 ? 62 : 64,motorway(1,6.5,true),motorway(2,11.5,false)) {
            public double scale(int x,int z) { return 1.5; }
        };
        assertEquals(1,count(scaled.build(0).cells[P]));
        assertTrue(scaled.build(0).cells[P].state(70,1).isAir());
    }

    @Test void nearlyVerticalForkHasOppositeCanonicalAxesButMatchingTraffic() throws Exception {
        // Both lines run west to east in canonical order. Only the ramp runs north to south.
        var a = new Road(10,-24,12,41,"motorway",false,true,true,1,100,100,RAMP.info());
        for (int direction : new int[]{-1,1}) {
            var b = new Road(4,41,6,-24,"motorway",false,true,true,2,100,100,info(direction,false,0,0));
            var t = new Streets((x,z) -> x == 24 ? 62 : 64,a,b) {
                public Features surroundings(int x, int z, int width) {
                    return new Features(List.of(),List.of(
                            new Road(-8,-96,-8,96,"motorway",false,true,true,1,100,100,a.info()),
                            new Road(24,-96,24,96,"motorway",false,true,true,2,100,100,b.info())));
                }
            };
            var original = t.layout(0).cells[P];
            assertEquals(2,count(original));
            var c = t.build(0).cells[P];
            if (direction == 1) same(original,c,1);
            else {
                assertEquals(1,count(c));
                assertTrue(c.state(70,1).isAir());
                assertSame(original.state(74,1),c.state(74,1));
            }
        }
    }

    @Test void requireActualTagsLengthAndTwoPavedBridgeMotorways() throws Exception {
        for (RoadInfo i : new RoadInfo[]{null,info(0,true,0,0),info(2,true,0,0),info(-2,true,0,0),
                info(1,true,1,0),info(1,true,0,6),info(1,true,0,-1),info(1,true,0,Double.NaN)})
            retained(new Road(-96,5.75,96,5.75,"motorway",false,true,true,1,100,100,i),MAIN);
        decision(true,new Road(-96,5.75,96,5.75,"motorway",false,true,true,1,100,100,info(1,true,-1,0)),MAIN);
        for (var r : List.of(
                new Road(-96,6.5,96,6.5,"trunk",false,true,true,1,100,100,RAMP.info()),
                new Road(-96,5.75,96,5.75,"motorway",false,false,true,1,100,100,RAMP.info()),
                new Road(-96,5.75,96,5.75,"motorway",false,true,false,1,100,100,RAMP.info()),
                new Road(-96,7,96,7,"motorway",true,true,true,1,100,100,RAMP.info()),
                new Road(5,5.75,12.99,5.75,"motorway",false,true,true,1,100,100,RAMP.info())))
            retained(r,MAIN);
        decision(true,new Road(5,5.75,13,5.75,"motorway",false,true,true,1,100,100,RAMP.info()),MAIN);
    }

    private static Road trunk(int layer, double start, double end, double z) {
        return new Road(start,z,end,z,"trunk",false,true,true,layer,100,100,
                new RoadInfo(1,false,true,0,0,0,"","","",true));
    }

    @Test void everyFoldProtectsDiscardedTravelAndSidewalksInEitherOrder() throws Exception {
        // The canonical sort puts the trunk before or after the motorway according to start X.
        for (double start : new double[]{-128,-64}) for (int layer : new int[]{1,2}) {
            Road lane = trunk(layer,start,96,8.5);
            Road verge = trunk(layer,-32,96,3);
            Road sidewalk = new Road(start,4.5,96,4.5,"primary",false,false,true,layer,100,100,
                    info(1,false,0,0));
            retained(RAMP,MAIN,lane);
            retained(motorway(1,6.25,true),motorway(2,13,false),lane);
            retained(RAMP,MAIN,lane,verge);
            retained(RAMP,MAIN,sidewalk);
            decision(true,RAMP,MAIN,verge);
            for (double distance : new double[]{2,3.5,3.625}) {
                Road cap = trunk(layer,start,8.5-distance,8.5);
                if (distance <= 3.5) retained(RAMP,MAIN,cap);
                else decision(true,RAMP,MAIN,cap);
            }
            // An interior shoulder still belongs to its segment even beyond the lane radius.
            retained(RAMP,MAIN,trunk(layer,start,96,4.875));
        }
    }

    @Test void omittedThirdDeckAndExistingCapResolutionKeepTheirOriginalOwners() throws Exception {
        for (Road third : List.of(motorway(3,8.5,false),motorway(3,3,false))) {
            var t = new Streets((x,z) -> z == 24 ? 62 : z == 48 ? 56 : 64,RAMP,MAIN,third) {
                public Features surroundings(int x, int z, int width) {
                    return new Features(List.of(),List.of(motorway(1,-8,true),motorway(2,24,false),motorway(3,48,false)));
                }
            };
            var c = t.layout(0).cells[P];
            assertEquals(3,((List<?>)get(c,"elevated")).size());
            assertEquals(third.z() == 3 ? 2 : 3,count(c));
            same(c,t.build(0).cells[P],1);
        }
        var cap = new Road(9,5.75,96,5.75,"motorway",false,true,true,1,100,100,RAMP.info());
        var joined = new Road(-96,5.75,96,19,"motorway",false,true,true,2,100,100,MAIN.info());
        for (var t : List.of(fixed(70,4,cap,MAIN),fixed(70,4,RAMP,joined))) {
            var c = t.layout(0).cells[P];
            assertEquals(1,count(c));
            same(c,t.build(0).cells[P],1);
        }
    }

    @Test void perpendicularCrossingAndLayerZeroBridgeKeepBothSurfaces() throws Exception {
        var across = new Road(12,-96,12,96,"motorway",false,true,true,2,100,100,MAIN.info());
        for (var t : List.of(
                new Streets((x,z) -> x == 24 ? 62 : 64,RAMP,across) {
                    public Features surroundings(int x, int z, int width) {
                        var crossing = new Road(24,-96,24,96,"motorway",false,true,true,2,100,100,MAIN.info());
                        return new Features(List.of(),List.of(motorway(1,-96,true),crossing));
                    }
                },
                new Streets((x,z) -> z == 12 ? 62 : 64,motorway(0,5.75,true),MAIN))) {
            var raw = t.layout(0).cells[P];
            assertEquals(2,count(raw));
            assertTrue(raw.state(70,1).is(GRAY_CONCRETE));
            assertEquals(74,raw.top());
            same(raw,t.build(0).cells[P],1);
        }
    }

    @Test void mappedWaterAndPiersVetoOnlyTheirOwnColumn() throws Exception {
        var t = fixed(70,4,RAMP,MAIN);
        for (int flag : new int[]{CityWaterfront.PIER,CityWaterfront.OCEAN,CityWaterfront.LAKE,
                CityWaterfront.POOL,CityWaterfront.WATERWAY}) {
            var f = new Features(List.of(),t.features.roads(),CityWaterfront.raster(8,8,1,new int[]{flag}));
            var p = CityPlan.build(0,0,1,t,f,b -> fail());
            same(t.layout(0).cells[P],p.cells[P],1);
            assertEquals(1,count(p.cells[P+1]));
        }
        // X=0 has a lateral pier while X=2 does not. Keep the support for either winner.
        for (double z : new double[]{12,13.5}) {
            var pier = fixed(70,4,motorway(1,5.5,true),motorway(2,z,false));
            var original = pier.layout(0);
            var result = pier.build(0);
            var supported = result.cells[128];
            assertEquals(2,count(supported));
            assertTrue(supported.state(64,1).is(STONE_BRICKS));
            same(original.cells[128],supported,1);
            assertEquals(1,count(result.cells[130]));
            // A high bank can put the foot of the pier exactly at the nominal bed.
            var high = new Streets((x,row) -> row == 8 ? 69 : row == (int)z ? 62 : 64,
                    motorway(1,5.5,true),motorway(2,z,false));
            var edge = high.layout(0).cells[128];
            assertTrue(edge.state(69,1).is(STONE_BRICKS));
            assertEquals(2,count(edge));
            same(edge,high.build(0).cells[128],1);
        }
    }

    @Test void preserveGroundTrafficAndEnforceBothSixBlockMinimums() throws Exception {
        for (boolean upper : new boolean[]{false,true}) {
            Road a = upper ? RAMP : motorway(1,6.25,true);
            Road b = upper ? MAIN : motorway(2,13,false);
            var t = new Streets((x,z) -> z == (int)b.z() ? 62 : 64,a,b,GROUND);
            var original = t.layout(0).cells[P];
            var c = t.build(0).cells[P];
            assertEquals(1,count(c));
            assertEquals(64,get(c,"roadY"));
            assertEquals(64,get(c,"ground"));
            for (int y = 59; y <= 68; y++) assertSame(original.state(y,1),c.state(y,1));
            assertTrue(c.state(64,1).is(ANDESITE));
            for (int y = 65; y <= 68; y++) assertTrue(c.state(y,1).isAir());
            for (String field : List.of("ground","roadY")) {
                var plan = t.layout(0);
                set(plan.cells[P],field,65);
                separate(plan);
                assertEquals(2,count(plan.cells[P]),field);
            }
        }
    }

    @Test void vetoConflictingOwnersMissingDecksAndForeignStreetIdentities() throws Exception {
        var t = fixed(70,4,RAMP,MAIN);
        var lot = new Building(1,List.of(new double[]{5,5,12,5,12,12,5,12}),24,3,"");
        var part = new CityBuilding(lot,42,t).sample(8.5,8.5,1);
        var shore = CityShore.Column.class.getDeclaredConstructors()[0];
        shore.setAccessible(true);
        var volume = Class.forName(CityBridges.class.getName()+"$Volume").getDeclaredConstructors()[0];
        volume.setAccessible(true);
        var span = CityBridges.Slice.class.getDeclaredConstructors()[0];
        span.setAccessible(true);
        var other = t.layout(0).cells[P];
        var pair = (List<?>)get(other,"decks");
        for (Object[] change : new Object[][]{
                {"parts",List.of(part)}, {"pyramid",part}, {"hasFrame",true}, {"ruin",STONE},
                {"lamp",true}, {"pierTop",69}, {"wet",true}, {"clearCanopy",false},
                {"fix",new CityGround.Fix(64,60,62,false,STONE)}, {"spill",new CityGround.Spill(64,67)},
                {"shore",shore.newInstance(64,64,64,63,null,false,STONE)}, {"dryMoves",CityGradeTrim.LOWER},
                {"suspension",span.newInstance(List.of(volume.newInstance(68.,70.,STONE)),70)},
                {"decks",pair}, {"decks",List.of(pair.getFirst())}, {"decks",null},
                {"elevated",get(other,"elevated")}, {"elevated",null},
                {"bridge",get(other,"bridge")}, {"top",75}, {"bed",73}, {"deck",73}}) {
            var plan = t.layout(0);
            var c = plan.cells[P];
            set(c,(String)change[0],change[1]);
            var old = get(c,"decks");
            separate(plan);
            assertSame(old,get(c,"decks"),(String)change[0]);
        }
    }

    @Test void eitherRailOrAMismatchedBedOrGradeVetoesTheWholePair() throws Exception {
        var t = fixed(70,4,RAMP,MAIN);
        for (int which : new int[]{0,1}) for (String mismatch : List.of("rail","bed","grade")) {
            var plan = t.layout(0);
            var c = plan.cells[P];
            var decks = (List<?>)get(c,"decks");
            var original = decks.get(which);
            var constructor = original.getClass().getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            int level = (int)get(original,"y") + (mismatch.equals("grade") ? -1 : 0);
            int bed = (int)get(original,"bed") + (mismatch.equals("bed") ? -1 : 0);
            var replacement = constructor.newInstance(get(original,"street"),level,bed,mismatch.equals("rail"));
            var pair = which == 0 ? List.of(replacement,decks.getLast()) : List.of(decks.getFirst(),replacement);
            set(c,"decks",pair);
            separate(plan);
            assertSame(pair,get(c,"decks"),mismatch);
        }
    }

    @Test void onlyTheVacatedNearBedClearsTerrainAndTheEdgeBlocksBothWalkOffHeights() throws Exception {
        var plan = fixed(70,4,RAMP,MAIN).build(0);
        var edge = plan.cells[P];
        assertNull(edge.state(69,2));
        assertTrue(edge.state(69,1).isAir());
        for (int h : new int[]{69,70}) {
            var lane = fixed(h,4,RAMP).build(0).cells[P];
            plan.cells[P-1] = lane;
            assertTrue(lane.state(h,1).is(GRAY_CONCRETE));
            assertTrue(lane.state(h+1,1).isAir() && lane.state(h+2,1).isAir());
            assertFalse(edge.state(h+1,1).isAir() && edge.state(h+2,1).isAir());
        }
        // An unrelated owner can lower the replacement bound on a single deck.
        var single = fixed(70,4,MAIN).build(0).cells[P];
        set(single,"low",69);
        set(single,"structureLow",69);
        set(single,"pierTop",67);
        assertTrue(single.replaced(69));
        assertNull(single.state(69,1));
    }

    @Test void signedHeightsOverflowAndOtherOwnersUseTheOriginalPlanMaximum() throws Exception {
        for (int y : new int[]{Integer.MIN_VALUE+16,-4,-1,0,Integer.MAX_VALUE-44,Integer.MAX_VALUE-43}) {
            var t = fixed(y,4,RAMP,MAIN);
            var original = t.layout(0).cells[P];
            assertEquals(y+4,original.top());
            var c = t.build(0).cells[P];
            assertEquals((long)y+44 > Integer.MAX_VALUE ? 2 : 1,count(c));
            if (count(c) == 1) {
                assertTrue(c.state(y-1,1).isAir());
                assertTrue(c.state(y+1,1).is(STONE_BRICKS));
            }
        }
        var lowerWins = fixed(96,4,motorway(1,6.25,true),motorway(2,13,false));
        for (int extra : new int[]{40,43,44}) {
            var plan = lowerWins.layout(0);
            var other = new CityPlan.Cell();
            set(other,"top",Integer.MAX_VALUE-extra);
            set(other,"low",64);
            set(other,"fix",new CityGround.Fix(64,40,63,false,STONE));
            plan.cells[0] = other;
            plan.highest = other.top();
            separate(plan);
            assertEquals(extra < 44 ? 100 : 96,plan.cells[P].top());
            assertEquals(extra < 44 ? 2 : 1,count(plan.cells[P]));
            assertEquals(other.top(),plan.highest);
            if (extra == 44) assertEquals(40,plan.lowest);
        }
        // Even a first, safely lowered maximum must not authorize a later four-block change.
        var mixed = lowerWins.layout(0);
        var tall = fixed(Integer.MAX_VALUE-44,2,motorway(1,6.25,true),motorway(2,13,false));
        mixed.cells[0] = tall.layout(0).cells[P];
        mixed.highest = mixed.cells[0].top();
        separate(mixed);
        assertEquals(Integer.MAX_VALUE-44,mixed.highest);
        assertEquals(42,mixed.clearance);
        assertEquals(2,count(mixed.cells[P]));
        // Remove every unrelated column to make the old upper shoulder the sole maximum.
        var plan = lowerWins.layout(0);
        for (int i = 0; i < 256; i++) if (i != P) plan.cells[i] = null;
        separate(plan);
        assertEquals(96,plan.highest);
        assertEquals(95,plan.lowest);
        assertEquals(44,plan.clearance);
    }

    @Test void noNeighborInputsForLocalForksAndNoChangesToPlacementV4OrCoarsePlans() throws Exception {
        var t = new Streets((x,z) -> z == 12 ? 62 : 64,RAMP,MAIN) {
            int queries;
            public Features surroundings(int x,int z,int width) { queries++; return features; }
            public CityGradeTrim.Cache gradeInputs() { return fail("unnecessary grade solve"); }
        };
        var raw = t.layout(0).cells[P];
        assertEquals(2,count(raw));
        assertEquals(1,count(t.build(0).cells[P]));
        assertEquals(1,t.queries);
        same(raw,CityPlan.placementCell(8,8,t,t.features,b -> fail()),1);
        var v4 = new Streets((x,z) -> z == 12 ? 62 : 64,RAMP,MAIN) {
            public boolean overtureCities() { return false; }
        };
        assertEquals(2,count(v4.build(0).cells[P]));
        same(v4.layout(0).cells[P],v4.build(0).cells[P],1);
        for (int step : new int[]{2,4,8}) {
            int offset = 8-step/2;
            var expected = CityPlan.layout(offset,offset,step,t,t.features,b -> fail(),-1,null);
            var actual = CityPlan.build(offset,offset,step,t,t.features,b -> fail());
            assertEquals(2,count(expected.cells[0]));
            same(expected.cells[0],actual.cells[0],step);
        }
    }

    @Test void cachedGradesSeeBothDecksAcrossTheSeamBeforeAndAfterAnUnrelatedCut() throws Exception {
        var high = new Road(-96,1.5,96,1.5,"track",false,false,false,0,0,0);
        var low = new Road(-96,6.5,96,6.5,"track",false,false,false,0,0,0);
        var t = new Streets((x,z) -> z == 1 ? 66 : z == 6 || z == 12 ? 62 : 64,
                RAMP,MAIN,high,low);
        for (int x : new int[]{0,16,16,0}) {
            var raw = t.layout(x);
            assertTrue(raw.needsTrim());
            var result = t.build(x);
            int edge = x == 0 ? 143 : 128;
            assertEquals(2,count(raw.cells[edge]));
            assertEquals(1,count(result.cells[edge]));
            assertTrue(result.cells[edge].state(69,1).isAir());
            assertTrue(result.cells[edge].state(74,1).is(WHITE_CONCRETE));
            assertEquals(66,get(raw.cells[56],"roadY"));
            assertEquals(65,get(result.cells[56],"roadY"));
            var cached = CityGradeTrim.inputs(CityPlan.EMPTY,x,0,t,t.features,b -> fail()).at(0,0);
            assertEquals(2,((byte[])get(cached,"decks"))[edge]);
            assertEquals(70,((int[])get(cached,"deck"))[edge]);
            assertEquals(66,cached.height[56]);
            if (x == 16) { t.cache.shed(); t.profiles.shed(); }
        }
    }

    @SuppressWarnings("unchecked")
    @Test void cachedSkyZoomNearAndBothLevelZeroPathsMatchTheWinningBlocks(@TempDir Path save) throws Exception {
        var biomes = EarthShorelineTest.biomes;
        var plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        try (var tiles = new TerrariumTileSource(save.toUri(),null,false,16,1,Duration.ofSeconds(1))) {
            var city = new CityEarthGenerator(42,biomes,EarthSettings.at(0,0),tiles,null,null,
                    null,null,null,save,false,CityEarthGenerator.Style.URBAN_V5);
            var plans = (RotatingCache<Long,CityPlan>)get(city,"plans");
            var stamp = CityEarthGenerator.class.getDeclaredMethod("stamp",LevelChunkSection.class,CityPlan.class,int.class);
            var overlay = CityEarthGenerator.class.getDeclaredMethod("overlay",int.class,int.class,int.class,FarColumn.class);
            stamp.setAccessible(true);
            overlay.setAccessible(true);
            for (boolean upper : new boolean[]{true,false}) {
                var t = upper ? fixed(70,4,RAMP,MAIN) : fixed(70,4,motorway(1,6.25,true),motorway(2,13,false));
                var plan = t.build(0);
                var c = plan.cells[P];
                int winner = upper ? 74 : 70;
                plans.put(0L,plan);
                assertEquals(winner,city.zoomRayTopY(8,8));
                assertEquals(winner,city.skyTopY(8,8));
                assertFalse(city.allowsLanding(8,8));
                for (String mode : List.of("near","dense","packet")) {
                    var out = new FarColumn();
                    out.bottom = 4;
                    var leaves = OAK_LEAVES.defaultBlockState();
                    var runs = List.of(new FarSurfacePacket.Run(64,leaves));
                    out.packet = new FarSurfacePacket(0,4,64,out.drops,plains,Collections.nCopies(16,plains),
                            Collections.nCopies(256,runs));
                    if (!mode.equals("packet")) {
                        out.sections.addAll(out.packet.materialize(biomes.asHolderIdMap()));
                        out.packet = null;
                    }
                    if (mode.equals("near")) {
                        for (int cy = 4; cy < 8; cy++) stamp.invoke(null,out.sections.get(cy-4),plan,cy);
                    } else {
                        overlay.invoke(city,0,0,0,out);
                        assertNull(out.packet);
                    }
                    int highest = Integer.MIN_VALUE;
                    for (int y = 68; y <= 115; y++) {
                        var block = out.sections.get((y >> 4)-4).getBlockState(8,y & 15,8);
                        assertSame(y < 69 || y > 114 ? leaves : c.state(y,1),block,mode+" Y="+y);
                        if (y <= 114 && !block.isAir()) highest = y;
                    }
                    assertEquals(winner,highest,mode);
                }
            }
        }
    }
}
