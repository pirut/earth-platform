package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityDryApproachTest {
    @BeforeAll static void bootstrap() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static final RoadInfo WALK = new RoadInfo(0,false,false,1,0,0,"footway","","",true);
    private static final RoadInfo RAMP = new RoadInfo(0,true,false,1,4,40,"","","",true);
    static final Road HIGH = line(-96, 96, 6.5), LOW = line(-96, 96, 11.5);
    static final int P = 8*16+8;

    private static Road line(double start, double end, double z) {
        return new Road(start,z,end,z,"track",false,false,false,0,0,0);
    }

    private static Road path(double z) {
        return new Road(-96,z,96,z,"path",false,false,false,0,0,0,WALK);
    }

    static Road bridge(double start, double end, double z, int layer) {
        return new Road(start,z,end,z,"track",false,true,false,layer,100,100);
    }

    static class Streets implements CityPlan.Terrain {
        final CityRoadProfiles profiles = new CityRoadProfiles(this);
        final Features features;
        final Cache cache;
        final IntBinaryOperator ground;

        Streets(Road... roads) { this((x,z) -> z == 6 ? 79 : 77, roads); }
        Streets(IntBinaryOperator ground, Road... roads) {
            this.ground = ground;
            features = new Features(List.of(), List.of(roads));
            cache = new Cache((x,z) -> features);
        }
        public int land(int x,int z) { return ground.applyAsInt(x,z); }
        public int water(int x,int z) { return Integer.MIN_VALUE; }
        public double latitude(int x,int z) { return 45; }
        public double scale(int x,int z) { return 1; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
        public CityRoadProfiles roadProfiles() { return profiles; }
        public Cache gradeInputs() { return cache; }
        public Features surroundings(int x,int z,int width) { return features; }

        CityRoadProfiles.Profile profile(Road r, double x, double z) {
            return profiles.profile(CityRoads.canonical(r), x, z, features);
        }
        CityPlan layout(int x) { return CityPlan.layout(x,0,1,this,features,b -> fail(),-1,null); }
        CityPlan build(int x) { return CityPlan.build(x,0,1,this,features,b -> fail()); }
        Input input(int x) { return new Input(x,0,layout(x),this); }
    }

    @Test void aPavedTrackCanDropUnderTheOriginalDeckAndSuppressedShoulder() {
        for (double z : new double[]{10.5,11.5}) {
            Streets t = new Streets(HIGH, LOW, bridge(-96,96,z,1));
            Input before = t.input(0);
            assertEquals(DRIVER, before.role[P]);
            assertEquals(79, before.height[P]);
            assertEquals(77, before.height[P+16]);
            assertEquals(78, before.floor[P]);
            CityPlan plan = t.build(0);
            var c = plan.cells[P];
            assertEquals(z == 10.5 ? 83 : 78, c.top());
            assertTrue(c.state(78,1).is(ANDESITE));
            assertTrue(c.state(77,1).is(STONE));
            assertNull(c.state(76,1));
            for (int y = 79; y <= 82; y++) assertTrue(c.state(y,1).isAir());
            assertEquals(z == 11.5, c.state(83,1).isAir());
            assertTrue(plan.cells[P+16].state(83,1).is(ANDESITE));
            assertFalse(c.open());
            assertFalse(c.keepsVegetation());
            assertEquals(Integer.MAX_VALUE, c.crownClearanceY());
        }
    }

    @Test void suppressedCapsMustBeSeparatedAndRetainedCapsStayAtTheirOriginalHeight() {
        for (int h : new int[]{79,81,82}) {
            Road cap = bridge(9.25,96,10.25,1);
            Streets t = new Streets((x,z) -> z == 6 ? h : 77, HIGH,LOW,cap);
            var profile = t.profile(cap,8.5,8.5);
            assertTrue(profile.endcap());
            assertEquals(83, profile.y());
            assertEquals(h == 82 ? 0 : LOWER, t.input(0).moves[P]);
            var after = t.build(0).cells[P];
            assertEquals(h == 82 ? h : h-1, after.top());
            assertTrue(after.state(83,1).isAir());
        }
        Streets t = new Streets(HIGH, LOW, bridge(9.25,96,10.25,2));
        var before = t.layout(0).cells[P];
        var after = t.build(0).cells[P];
        assertEquals(89, before.top());
        assertEquals(89, after.top());
        assertTrue(after.state(78,1).is(ANDESITE));
        for (int y = 80; y <= 90; y++) assertSame(before.state(y,1), after.state(y,1));
    }

    @Test void profileDistanceAndGradeThresholdsAreSeparateFromStreetOwnership() {
        Road walk = path(6.5);
        for (int delta : new int[]{-2,-1,1,2}) for (double distance : new double[]{6,6.001}) {
            Road other = line(-96,96,8.5+distance);
            Streets t = new Streets((x,z) -> z == 6 ? 79 : 79+delta, walk,other);
            var p = t.profile(walk, 8.5,8.5);
            assertEquals(79, p.y());
            assertEquals(distance == 6 && delta == -2, p.lower());
            assertEquals(distance == 6 && delta == 2, p.higher());
            assertEquals(new CityRoadProfiles.Profile(79,false), t.profiles.profile(walk,8.5,8.5,t.features,false));
        }
        Streets t = new Streets(HIGH, line(-96,96,13.5));
        assertTrue(t.profile(HIGH,8.5,8.5).lower());
        assertEquals(LOWER, t.input(0).moves[P]);
        assertEquals(79, t.build(0).cells[P].top(), "the nearby profile alone cannot pull");
        for (int fill : new int[]{3,4}) {
            Streets isolated = new Streets((x,z) -> z == 6 ? 79 : 79-fill, HIGH);
            assertEquals(fill == 4 ? LOWER : 0, isolated.input(0).moves[P]);
            assertEquals(79, isolated.build(0).cells[P].top());
        }
        assertTrue(new Streets().profile(HIGH,8.5,8.5).approach());
        // The high street is in the solved bin, but absent from the local layout.
        var hidden = new Streets((x,z) -> z == 6 ? 77 : 79, walk, line(-96,96,10.5));
        var onlyWalk = new Features(List.of(),List.of(walk));
        var plan = CityPlan.build(0,0,1,hidden,onlyWalk,b -> fail());
        assertTrue(hidden.profile(walk,8.5,7.5).higher());
        assertEquals(77, plan.cells[P-16].top());
    }

    @Test void deferredGradesUseOneCoreAndSkipAnEmptyRoadFootprint() {
        var t = new Streets(HIGH, LOW) {
            int reads;
            public Features surroundings(int x, int z, int width) {
                reads++;
                return features;
            }
        };
        assertSame(CityPlan.EMPTY, t.layout(128));
        assertEquals(0, t.reads);
        var sampler = t.profiles.sampler(-16, 0);
        assertNotNull(sampler);
        assertEquals(0, t.reads);
        var p = sampler.sample(HIGH,-.5,8.5,t.features);
        assertFalse(p.lower());
        assertEquals(1, t.reads);
        var eager = t.profile(HIGH,-.5,8.5);
        assertTrue(eager.lower());
        assertEquals(eager, sampler.evidence(HIGH,-.5,8.5,p,true,false));
        assertEquals(LOWER, t.input(-16).moves[P]);
        assertEquals(1, t.reads);
        assertNull(t.profiles.sampler(-8,0));
        assertNull(t.profiles.sampler(0,120));
        var seam = t.input(-8);
        assertEquals(LOWER, seam.moves[P-1]);
        assertEquals(LOWER, seam.moves[P]);
        assertEquals(2, t.reads);
    }

    @Test void aFootwayCanRequestEitherGradeDirectionAtTheOriginalBlockCentre() {
        Road walk = path(6.5);
        Streets t = new Streets((x,z) -> z == 4 ? 77 : z == 13 ? 81 : 79,
                walk, line(-96,96,4.5), line(-96,96,13.5));
        var sampler = t.profiles.sampler(0,0);
        var p = sampler.sample(walk,8.5,8.5,t.features);
        assertFalse(p.lower());
        assertFalse(p.higher());
        assertEquals(new CityRoadProfiles.Profile(79,false,false,true,false),
                sampler.evidence(walk,8.5,8.5,p,true,false));
        assertEquals(new CityRoadProfiles.Profile(79,false,false,false,true),
                sampler.evidence(walk,8.5,8.5,p,false,true));
        var both = sampler.evidence(walk,8.5,8.5,p,true,true);
        assertTrue(both.lower() && both.higher());
        assertEquals(t.profile(walk,8.5,8.5), both);
    }

    @Test void deepFillStillChecksTheExactApproachWhenAnotherSegmentWinsTheGrade() {
        Road approach = line(-20,96,6.5), overlap = path(6.5);
        var t = new Streets((x,z) -> z == 6 ? 79 : 75, overlap, approach, bridge(-85,-20,6.5,1));
        var sampler = t.profiles.sampler(0,0);
        var p = sampler.sample(approach,8.5,8.5,t.features);
        assertFalse(p.approach());
        assertTrue(sampler.evidence(approach,8.5,8.5,p,false,false).approach());
        assertEquals(0,t.input(0).moves[P]);
        var control = new Streets(t.ground, overlap, approach);
        assertEquals(LOWER,control.input(0).moves[P]);
    }

    @Test void protectedWaterfrontAndUntaggedDirtStayFixed() {
        for (int flag : new int[]{CityWaterfront.OCEAN, CityWaterfront.LAKE, CityWaterfront.WATERWAY,
                CityWaterfront.PIER, CityWaterfront.POOL, CityWaterfront.SAND}) {
            Streets t = new Streets(HIGH, LOW);
            int[] flags = new int[256];
            flags[P] = flag;
            var f = new Features(List.of(), t.features.roads(), CityWaterfront.raster(0,0,16,flags));
            CityPlan plan = CityPlan.build(0,0,1,t,f,b -> fail());
            assertEquals(flag == CityWaterfront.SAND ? 78 : 79, plan.cells[P].top());
        }
        var dirt = new Road(-96,6.5,96,6.5,"track",true,false,false,0,0,0);
        assertEquals(79, new Streets(dirt,LOW).build(0).cells[P].top());
    }

    @Test void rampsAndTrueBridgeApproachesHoldBesideLowerParallelTraffic() {
        Road ramp = new Road(-96,6.5,96,6.5,"track",false,false,false,0,0,0,RAMP);
        assertEquals(78, new Streets(HIGH,LOW).build(0).cells[P].top());
        for (int layer : new int[]{0,1,2}) {
            Road ground = line(-20,96,6.5);
            Road deck = bridge(-96,-20,6.5,layer);
            Streets t = new Streets(ground, LOW, deck);
            assertTrue(t.profile(ground,8.5,8.5).approach());
            assertEquals(0, t.input(0).moves[P]);
            assertEquals(t.layout(0).cells[P].top(), t.build(0).cells[P].top());
            assertEquals(t.profile(deck,-20,6.5).y(), t.profile(ground,-20,6.5).y());
        }
        for (var t : List.of(new Streets(ramp, LOW), new Streets(HIGH, LOW, ramp))) {
            assertTrue(t.profile(ramp,8.5,8.5).approach());
            assertEquals(79, t.build(0).cells[P].top());
        }
    }

    @Test void overlappingCopiesProtectTheExactSourceAndClippedTransitionsStillCount() {
        Road approach = line(-20,96,6.5);
        Road deck = bridge(-85,-20,6.5,1);
        Road overlap = path(6.5); // earlier geometry wins the profile tie
        Streets t = new Streets(overlap, approach, deck, LOW);
        assertFalse(t.profile(overlap,8.5,8.5).approach());
        assertTrue(t.profile(approach,8.5,8.5).approach());
        assertEquals(0, t.input(0).moves[P]);
        // The actual joint is west of the profile window. The clipped ends
        // are already several blocks apart and have no graph edge.
        Road clipped = line(-250,96,6.5);
        Road elevated = new Road(-250,6.5,-80,26.5,"track",false,true,false,1,0,0);
        Streets west = new Streets(clipped,elevated,LOW);
        assertTrue(west.profile(clipped,8.5,8.5).approach());
        assertEquals(0,west.input(0).moves[P]);
    }

    @Test void sameLayerFootbridgeOnlyProtectsLikeTrafficOrSharedEnds() {
        Road crossing = new Road(-16,-60,-16,70,"path",false,true,false,0,100,100,WALK);
        Streets t = new Streets(HIGH, LOW, crossing);
        assertFalse(t.profile(HIGH,8.5,8.5).approach());
        assertEquals(LOWER, t.input(0).moves[P]);
        Road approach = line(-16,16,6.5);
        Road next = line(16,60,6.5);
        for (int layer : new int[]{0,1}) {
            Road footbridge = new Road(-96,6.5,-16,6.5,"path",false,true,false,layer,0,0,WALK);
            Streets mix = new Streets(approach, next, footbridge);
            assertTrue(mix.profile(approach,8.5,6.5).approach());
            assertFalse(mix.profile(next,24,6.5).approach());
            Road foot = new Road(-16,6.5,40,6.5,"path",false,false,false,0,0,0,WALK);
            Streets walk = new Streets(foot, footbridge) {
                public int water(int x,int z) { return x <= -16 ? 80 : Integer.MIN_VALUE; }
            };
            assertTrue(walk.profile(foot,8.5,6.5).approach());
        }
    }

    @Test void unbranchedSplitsUseBothDirectionsAndTheEntireBoundedReach() {
        Road third = new Road(0,6.5,0,-48,"track",false,false,false,0,0,0);
        for (int layer : new int[]{0,1,2}) for (int split : new int[]{10,30}) {
            for (boolean reverse : new boolean[]{false,true}) {
                int end = split == 10 ? 50 : 60;
                Road first = reverse ? line(split,0,6.5) : line(0,split,6.5);
                Road second = reverse ? line(end,split,6.5) : line(split,end,6.5);
                Road last = line(end,70,6.5);
                Road deck = reverse ? bridge(0,-96,6.5,layer) : bridge(-96,0,6.5,layer);
                Streets t = new Streets((x,z) -> x < -8 ? 100 : z == 6 ? 79 : 77,
                        deck, first, second, last, third, LOW);
                assertTrue(t.profile(second,40,6.5).approach());
                assertTrue(t.profile(last,65,6.5).approach());
                assertEquals(0, t.input(32).moves[P]);
                assertEquals(t.layout(32).cells[P].top(), t.build(32).cells[P].top());
                assertEquals(layer == 0, t.profile(third,0,-12).approach());
            }
        }
        Road ramp = new Road(-96,6.5,0,6.5,"track",false,true,false,2,0,0,RAMP);
        Road thirdSplit = line(70,110,6.5);
        Streets steep = new Streets((x,z) -> x < -2 ? 106 : 77, ramp, line(0,30,6.5),
                line(30,70,6.5),thirdSplit);
        assertTrue(steep.profile(thirdSplit,100,6.5).approach());
        Road deck = bridge(-96,0,6.5,1);
        for (int split : new int[]{128,129}) {
            Road distant = line(split,180,6.5);
            Streets t = new Streets(deck,line(0,split,6.5),distant);
            assertEquals(split == 128, t.profile(distant,160,6.5).approach());
        }
        Road branch = new Road(10,6.5,10,-48,"track",false,false,false,0,0,0);
        Road beyond = line(10,50,6.5);
        Streets t = new Streets(deck,line(0,10,6.5),branch,beyond,LOW);
        assertFalse(t.profile(beyond,40,6.5).approach());
        assertEquals(LOWER, t.input(32).moves[P]);
        Road walk = new Road(10,6.5,50,6.5,"path",false,false,false,0,0,0,WALK);
        assertFalse(new Streets(deck,line(0,10,6.5),walk).profile(walk,40,6.5).approach());
    }

    @Test void aNarrowWalkMayRiseFromBelowOrAboveGroundButCannotCloseAnOpenLanding() {
        for (int g : new int[]{75,76,77,78,80}) for (boolean deck : new boolean[]{false,true}) {
            Road walk = path(11.5);
            Road[] roads = deck ? new Road[]{walk, path(8.5), bridge(-96,96,12.5,2)}
                    : new Road[]{walk, path(8.5)};
            Streets t = new Streets((x,z) -> z <= 9 ? 79 : z == 10 ? g : 77, roads);
            int i = P+32;
            var before = t.layout(0).cells[i];
            var after = t.build(0).cells[i];
            boolean raised = g >= 76 && (g != 77 || deck);
            assertEquals(raised ? LIFT : 0, t.input(0).moves[i], "g="+g+" deck="+deck);
            assertTrue(after.state(raised ? 78 : 77,1).is(STONE_BRICKS));
            assertEquals(before.open(), after.open());
            assertEquals(before.keepsVegetation(), after.keepsVegetation());
            assertEquals(deck ? Integer.MAX_VALUE : Math.max(g, raised ? 78 : 77)+4, after.crownClearanceY());
        }
    }

    @Test void fastSkipAgreesWithFullSolvesOnRandomInteriorAndPerimeterWinners() {
        Random random = new Random(811);
        int skipped = 0;
        for (int trial = 0; trial < 80; trial++) {
            int h = 76+random.nextInt(7), low = 75+random.nextInt(6);
            int start = random.nextInt(8)-3;
            Road a = line(start,16-start,6.5);
            Road b = line(start,16-start,11.5);
            Streets t = new Streets((x,z) -> z == 6 ? h : z == 11 ? low : 76, a,b);
            var layout = t.layout(0);
            if (!layout.needsTrim()) skipped++;
            var full = CityGradeTrim.solve(layout,0,0,t,t.features,f -> fail());
            var result = t.build(0);
            for (int i = 0; i < 256; i++) if (result.cells[i] != null)
                assertEquals(full.grade(i), result.cells[i].top());
        }
        assertTrue(skipped > 0 && skipped < 80);
    }

    @Test void negativeSeamReverseOrderAndConcurrentPlansShareOnlyOriginalGrades() throws Exception {
        var roads = List.of(line(-220,-40,6.5),line(-220,-40,11.5));
        Streets a = new Streets(roads.toArray(Road[]::new));
        Streets b = new Streets(roads.reversed().toArray(Road[]::new));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var left = executor.submit(() -> a.build(-144));
            var right = executor.submit(() -> a.build(-128));
            for (int x : new int[]{-128,-144}) {
                var expected = b.build(x);
                var actual = x == -128 ? right.get() : left.get();
                assertEquals(78, actual.cells[P].top());
                for (int i = 0; i < 256; i++) {
                    assertEquals(expected.cells[i] == null, actual.cells[i] == null);
                    if (actual.cells[i] == null) continue;
                    assertEquals(expected.cells[i].top(), actual.cells[i].top());
                }
            }
        }
    }
}
