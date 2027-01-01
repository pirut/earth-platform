package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.MercatorGrid;
import java.util.List;
import java.util.ArrayList;
import java.util.function.IntBinaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.geography.globe.CityWaterfront.*;
import static org.junit.jupiter.api.Assertions.*;

class CityShoreTest {
    private static final int SEA = EarthGenerator.SEA;
    private static final CitySource.Road STREET = new CitySource.Road(-128,8.5,256,8.5,
            "secondary",false,false,false,0,0,0);

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Terrain implements CityPlan.Terrain, CityShore.Urban {
        int heights, waters, climates, contexts;
        final java.util.Set<Long> climateGroups=new java.util.HashSet<>();
        boolean detailed = true, warm, harbours, walled;
        @Override public boolean harbours() { return harbours; }
        @Override public boolean walled(int x,int z) { return walled; }
        IntBinaryOperator joined = (x,z) -> 1, bare = (x,z) -> 0;
        @Override public boolean harbour(int x,int z) { return harbours && joined.applyAsInt(x,z) != 0; }
        @Override public boolean bare(int x,int z) { return bare.applyAsInt(x,z) != 0; }
        IntBinaryOperator height = (x,z) -> SEA+3;
        IntBinaryOperator water = (x,z) -> -100;
        CitySource.Features surroundings;
        ContextQuery query;
        final List<int[]> requests = new ArrayList<>();
        IntBinaryOperator built = (x,z) -> 0;
        @Override public boolean builtUp(int x,int z) { return built.applyAsInt(x,z) != 0; }
        @Override public int land(int x,int z) { heights++; return height.applyAsInt(x,z); }
        @Override public int water(int x,int z) { waters++; return water.applyAsInt(x,z); }
        @Override public double latitude(int x,int z) { return 26; }
        @Override public double scale(int x,int z) { return 1; }
        @Override public boolean detailedCities() { return detailed; }
        @Override public boolean warmCoast(int x,int z) {
            climates++;
            climateGroups.add(((long)x << 32) ^ (z & 0xffffffffL));
            assertEquals(64,Math.floorMod(x,128));
            assertEquals(64,Math.floorMod(z,128));
            return warm;
        }
        @Override public CitySource.Features surroundings(int x,int z,int width) {
            contexts++;
            assertEquals(512,width);
            requests.add(new int[]{x,z,width});
            return query == null ? surroundings : query.at(x,z,width);
        }
    }

    private interface ContextQuery { CitySource.Features at(int x,int z,int width); }

    private static CityWaterfront map(IntBinaryOperator flags) { return map(-128,-128,384,flags); }
    private static CityWaterfront map(int x0,int z0,int width,IntBinaryOperator flags) {
        int[] cells = new int[width*width];
        for (int z=0; z<width; z++) for (int x=0; x<width; x++) cells[z*width+x] = flags.applyAsInt(x+x0,z+z0);
        return CityWaterfront.raster(x0,z0,width,cells);
    }

    private static CitySource.Features features(CityWaterfront map,CitySource.Road... roads) {
        return new CitySource.Features(List.of(),List.of(roads),map);
    }

    @Test void mappedOceanRemovesLowFalseSandIslandsAndHasAContinuousBedAndWaterStack() {
        var terrain = new Terrain();
        terrain.height = (x,z) -> x < 8 ? SEA+3 : SEA-1;
        var features = features(map((x,z) -> OCEAN),STREET);
        var plan = CityShore.plan(0,0,1,terrain,features);
        assertNotNull(plan);
        for (var c : plan) {
            assertNotNull(c);
            assertEquals(SEA,c.top());
            assertTrue(c.overWater());
            assertFalse(c.open());
            assertEquals(SEA,c.waterLevel());
            assertTrue(c.state(SEA-7,1).is(Blocks.GRAVEL) || c.state(SEA-7,1).is(Blocks.COARSE_DIRT));
            for (int y=c.low(); y<=SEA; y++) {
                assertNotNull(c.state(y,1));
                assertFalse(c.state(y,1).isAir(), "carving may not leave air beneath water");
                if (y > SEA-7) assertTrue(c.state(y,1).is(Blocks.WATER));
            }
            assertTrue(c.state(SEA+1,1).isAir());
            assertTrue(c.state(SEA+20,1).isAir(), "old seagrass and vegetation must be removed");
            assertNull(c.state(c.low()-1,1));
        }
        assertEquals(0,terrain.waters, "ocean correction must not expand fine hydrology probes");
        assertEquals(0,terrain.climates);
    }

    /** Yellow sandstone round every quay read as a strip of sand. The grounds of a landmark have stone in every world. */
    @Test void quaysAreStoneInShoreV2AndSandstoneBefore() {
        for (int step : new int[] {1, 2, 4}) for (boolean harbours : new boolean[] {false, true}) for (boolean walled : new boolean[] {false, true}) {
            var terrain = new Terrain();
            terrain.harbours = harbours;
            terrain.walled = walled;
            var plan = CityShore.plan(0,0,step,terrain,features(map((x,z) -> x >= 8 ? OCEAN : 0),STREET));
            int i = 8/step-1+3*16;
            assertNotNull(plan[i],"no quay at step " + step);
            assertEquals(SEA+2,plan[i].top());
            assertTrue(plan[i].state(SEA+2,step).is(harbours || walled ? Blocks.POLISHED_ANDESITE : Blocks.SMOOTH_SANDSTONE));
            for (int y=SEA; y<SEA+2; y++) assertTrue(plan[i].state(y,step).is(harbours || walled ? Blocks.STONE_BRICKS : Blocks.SANDSTONE));
            assertTrue(plan[i].state(SEA-3,step).is(Blocks.STONE));
        }
    }

    /** A dozen sheds round the origin, clear of the water. */
    private static List<CitySource.Building> sheds() {
        List<CitySource.Building> sheds = new ArrayList<>();
        for (int i=0; i<12; i++) {
            double x=-100+(i%4)*20, z=-60+(i/4)*40;
            sheds.add(new CitySource.Building(i+1,List.of(new double[] {x,z,x+10,z,x+10,z+10,x,z+10,x,z}),8,0,""));
        }
        return sheds;
    }

    /** Off Copenhagen's piers the land cover has water where the map has land, and a pale shelf stood there with the map's straight edge. */
    @Test void harbourBedIsEvenWhereTheMapHasLand() {
        for (int step : new int[] {1, 2}) for (boolean harbours : new boolean[] {false, true}) {
            var terrain = new Terrain();
            terrain.harbours = harbours;
            // Water from x = 4 on, a block or two deep; the map's sea only starts at 12.
            terrain.height = (x,z) -> x >= 4 ? SEA-2 : SEA+1;
            terrain.water = (x,z) -> x >= 4 ? SEA : -100;
            var features = new CitySource.Features(sheds(),List.of(STREET),map((x,z) -> x >= 12 ? OCEAN : 0));
            terrain.surroundings = features;
            var plan = CityShore.plan(0,0,step,terrain,features);
            for (int i=0; i<256; i++) {
                int x = (i & 15)*step+(step >> 1);
                if (x < 4 || x >= 12) continue;
                if (!harbours) { assertTrue(plan[i] == null || !plan[i].overWater()); continue; }
                assertTrue(plan[i].overWater());
                assertTrue(plan[i].state(SEA-6,step).is(Blocks.WATER),"shallow at " + x);
                assertTrue(plan[i].state(SEA-7,step).is(Blocks.COARSE_DIRT));
            }
            if (!harbours) continue;
            var quay = plan[4/step-1+5*16];
            assertTrue(quay.quayEdge(),"the quay stands where the water ends");
            assertTrue(quay.state(SEA+2,step).is(Blocks.POLISHED_ANDESITE));
            assertTrue(quay.state(SEA-1,step).is(Blocks.STONE_BRICKS));
        }
    }

    /** A canal at the sea's level is joined to the harbour, and would get the harbour's deep bed and high quays. */
    @Test void aCanalInAHarbourKeepsItsOwnBedAndBanks() {
        IntBinaryOperator band = (x,z) -> z >= 2 && z < 12 ? LAKE : 0, dry = (x,z) -> SEA+1, none = (x,z) -> -100;
        var canals = CityCanalsTest.canals(List.of(new double[] {-3000,7,3000,7}),band,dry,none);
        IntBinaryOperator laid = (x,z) -> {
            int[] out = {SEA+1,-100};
            canals.lay(1,x,z,out);
            return out[0] << 16 | out[1] & 0xffff;
        };
        for (boolean canal : new boolean[] {false, true}) {
            var terrain = new Terrain() {
                @Override public CityCanals canals() { return canal ? canals : null; }
            };
            terrain.harbours = true;
            terrain.height = (x,z) -> laid.applyAsInt(x,z) >> 16;
            terrain.water = (x,z) -> (short) laid.applyAsInt(x,z);
            var features = new CitySource.Features(sheds(),List.of(STREET),map(band));
            terrain.surroundings = features;
            var plan = CityShore.plan(0,0,1,terrain,features);
            int beds = 0, quays = 0, water = 0;
            for (int i=0; i<256; i++) {
                if (terrain.water.applyAsInt(i & 15,i >> 4) == SEA) water++;
                if (plan == null || plan[i] == null) continue;
                if (plan[i].overWater()) beds++;
                if (plan[i].quayEdge()) quays++;
            }
            assertEquals(160,water,"a canal at the sea's level");
            if (canal) assertEquals(0,beds+quays);
            else assertTrue(beds == 160 && quays > 0,beds + " columns of bed, " + quays + " of quay");
        }
    }

    @Test void harbourBedNeedsATownAndMappedWaterNearAndKeepsBeaches() {
        var terrain = new Terrain();
        terrain.harbours = true;
        terrain.height = (x,z) -> SEA-2;
        terrain.water = (x,z) -> SEA;
        var town = new CitySource.Features(sheds(),List.of(),map((x,z) -> x >= 200 ? OCEAN : 0));
        terrain.surroundings = town;
        assertNull(CityShore.plan(0,0,1,terrain,town),"water among towers far from any on the map is a shadow");
        var wild = features(map((x,z) -> x >= 20 ? OCEAN : 0),STREET);
        terrain.surroundings = wild;
        var untouched = CityShore.plan(0,0,1,terrain,wild);
        assertTrue(untouched == null || untouched[0] == null || !untouched[0].overWater(),"a road alone is no town");
        var beach = new CitySource.Features(sheds(),List.of(),map((x,z) -> x < -2 ? SAND : x >= 40 ? OCEAN : 0));
        terrain.surroundings = beach;
        var shelf = CityShore.plan(0,0,1,terrain,beach);
        assertTrue(shelf[5*16].state(SEA-2,1).is(Blocks.SAND),"a beach keeps its sandy shallows");
        assertNull(shelf[5*16].state(SEA-6,1),"nothing is dug there");
    }

    /** A park's lake and the shadows among towers are no harbours, whatever mapped water lies near. */
    @Test void waterTheSeaDoesNotReachIsNoHarbour() {
        for (int mapped : new int[] {OCEAN, LAKE}) {
            var terrain = new Terrain();
            terrain.harbours = true;
            terrain.joined = (x,z) -> 0;
            terrain.height = (x,z) -> x >= 4 ? SEA-2 : SEA+1;
            terrain.water = (x,z) -> x >= 4 ? SEA : -100;
            var town = new CitySource.Features(sheds(),List.of(),map((x,z) -> x >= 12 ? mapped : 0));
            terrain.surroundings = town;
            var plan = CityShore.plan(0,0,1,terrain,town);
            for (int i=0; plan != null && i<256; i++) if ((i & 15) < 8) assertNull(plan[i],"at " + (i & 15));
        }
    }

    /** Pebbles are no sand on the city's map, and a beach of them is no quay. */
    @Test void aBeachOfPebblesHasNoQuay() {
        for (boolean pebbles : new boolean[] {false, true}) {
            var terrain = new Terrain();
            terrain.harbours = true;
            if (pebbles) terrain.bare = (x,z) -> x < 8 ? 1 : 0;
            terrain.height = (x,z) -> x >= 8 ? SEA-2 : SEA+1;
            terrain.water = (x,z) -> x >= 8 ? SEA : -100;
            for (int edge : new int[] {8, 12}) {
                var town = new CitySource.Features(sheds(),List.of(STREET),map((x,z) -> x >= edge ? OCEAN : 0));
                terrain.surroundings = town;
                var plan = CityShore.plan(0,0,1,terrain,town);
                var land = plan == null ? null : plan[7+5*16];
                assertEquals(!pebbles,land != null && land.quayEdge(),"edge " + edge);
                var water = plan == null ? null : plan[8+5*16];
                // The mapped sea is dug as it always was; only water the map does not have is left alone.
                assertEquals(!pebbles || edge == 8,water != null && water.state(SEA-6,1) != null,"edge " + edge);
            }
        }
    }

    /** Most of a city lies far from water, and its ground is not read to learn that. */
    @Test void dryTownsAreNotSearchedForHarbours() {
        var terrain = new Terrain();
        terrain.harbours = true;
        var town = new CitySource.Features(sheds(),List.of(),map((x,z) -> 0));
        terrain.surroundings = town;
        assertNull(CityShore.plan(0,0,1,terrain,town));
        assertEquals(0,terrain.heights);
    }

    @Test void townIsTheSameSeenFromAnySquare() {
        var all = new CitySource.Features(sheds(),List.of(),CityWaterfront.EMPTY);
        for (int z=-128; z<=128; z+=16) for (int side : new int[] {-128, 0, 128})
            assertEquals(new CityShore.Town(side-128,z & ~127,all).at(side,z),new CityShore.Town(side,z & ~127,all).at(side,z),1e-12);
    }

    /** High in the Alps a mapped area of grass lay as a straight-edged green sheet over rock. */
    @Test void mappedGrassIsALawnButNotOnThinMountainTurf() {
        for (int step : new int[] {1, 2}) {
            var plain = new Terrain();
            var alp = new Terrain() { @Override public boolean wildTurf(int x,int z,int y) { return x < 8 && y == land(x,z); } };
            var features = features(map((x,z) -> GRASS),STREET);
            var lawn = CityShore.plan(0,0,step,plain,features);
            var turf = CityShore.plan(0,0,step,alp,features);
            int laid = 0;
            for (int i=0; i<256; i++) {
                if ((i & 15)*step < 8) { assertNull(turf[i],"a lawn on thin turf"); if (lawn[i] != null) laid++; }
                else assertEquals(lawn[i] == null,turf[i] == null);
            }
            assertTrue(laid > 40,"the fixture has a lawn there: " + laid);
        }
    }

    @Test void naturalShoreMappedSandAndInlandHeightsAreProtected() {
        var ocean = map((x,z) -> OCEAN);
        assertNull(CityShore.plan(0,0,1,new Terrain(),features(ocean)));
        var terrain = new Terrain();
        terrain.height = (x,z) -> SEA+18;
        assertNull(CityShore.plan(0,0,1,terrain,features(ocean,STREET)));
        assertEquals(0,terrain.contexts);
        assertNull(CityShore.plan(0,0,1,new Terrain(),features(map((x,z) -> SAND),STREET)));
        assertNull(CityShore.plan(0,0,1,new Terrain(),features(map((x,z) -> x>=8 ? OCEAN : SAND),STREET))[0]);
    }

    @Test void deepOceanCoarseWorldAndOldCityStyleAvoidContextAndClimateLookups() {
        var terrain = new Terrain();
        terrain.height = (x,z) -> SEA-80;
        var features = features(map((x,z) -> OCEAN),STREET);
        assertNull(CityShore.plan(0,0,1,terrain,features));
        assertTrue(terrain.heights <= 5);
        assertEquals(0,terrain.contexts);
        assertEquals(0,terrain.waters);
        assertEquals(0,terrain.climates);
        terrain.heights = 0;
        assertNull(CityShore.plan(0,0,16,terrain,features));
        assertEquals(0,terrain.heights);
        terrain.detailed = false;
        assertNull(CityShore.plan(0,0,1,terrain,features));
        assertEquals(0,terrain.heights);
        terrain.detailed = true;
        assertNull(CityShore.plan(0,0,1,terrain,features(CityWaterfront.EMPTY)));
        assertEquals(0,terrain.heights);
    }

    @Test void bridgeContextCanCorrectAFalseBarWithoutInventingADryCauseway() {
        var bridge = new CitySource.Road(-128,8.5,256,8.5,"secondary",false,true,false,1,0,0);
        var plan = CityShore.plan(0,0,1,new Terrain(),features(map((x,z) -> OCEAN),bridge));
        assertNotNull(plan);
        assertTrue(plan[128+8].state(SEA,1).is(Blocks.WATER));
        assertTrue(plan[128+8].state(SEA+1,1).isAir());
        assertTrue(plan[128+8].overWater());
    }

    @Test void sameUrbanHaloCorrectsWaterForNearAndZoomColumns() {
        var ocean = map((x,z) -> OCEAN);
        for (int step : new int[]{1,2,4,8}) {
            var terrain = new Terrain();
            terrain.surroundings = features(CityWaterfront.EMPTY,STREET);
            var plan = CityShore.plan(0,0,step,terrain,features(ocean));
            assertNotNull(plan);
            var c = plan[0];
            assertNotNull(c);
            assertEquals(SEA,c.top());
            assertTrue(c.state(SEA,step).is(Blocks.WATER));
            assertFalse(c.state(c.low(),step).isAir());
            assertEquals(1,terrain.contexts);
        }
    }

    @Test void mappedPierHasFingerDecksDiscretePostsAndWaterBetweenThem() {
        var terrain = new Terrain();
        terrain.height = (x,z) -> SEA-2;
        var pier = map((x,z) -> OCEAN | (x>=8 && x<=9 ? PIER : 0));
        var plan = CityShore.plan(0,0,1,terrain,features(pier));
        assertNotNull(plan);
        var post = plan[6*16+8];
        var span = plan[7*16+8];
        assertTrue(post.state(post.top(),1).is(Blocks.SPRUCE_PLANKS));
        assertTrue(post.state(SEA,1).is(Blocks.STRIPPED_SPRUCE_LOG));
        assertTrue(span.state(SEA,1).is(Blocks.WATER));
        assertTrue(span.state(SEA+1,1).isAir());
        assertFalse(span.open());
        assertTrue(span.overWater());
        assertNull(plan[7*16+7], "a pier alone must not terraform adjacent wilderness water");
        assertEquals(SEA,post.waterLevel());
        for (int step : new int[]{2,4,8}) {
            var coarse = CityShore.plan(0,0,step,terrain,features(pier));
            assertNotNull(coarse);
            assertTrue(java.util.Arrays.stream(coarse).filter(java.util.Objects::nonNull)
                    .anyMatch(c -> c.state(c.top(),step).is(Blocks.SPRUCE_PLANKS)), "thin pier should survive zoom "+step);
        }
    }

    @Test void aNarrowPierRemainsPresentOverADeepBedAtZoomEight() {
        var terrain = new Terrain();
        terrain.height = (x,z) -> SEA-80;
        var pier = map((x,z) -> OCEAN | (x==8 ? PIER : 0));
        var plan = CityShore.plan(0,0,8,terrain,features(pier));
        assertNotNull(plan);
        var deck = plan[1]; // Centre x=12, containing the x=8 finger pier.
        assertNotNull(deck);
        assertTrue(deck.state(deck.top(),8).is(Blocks.SPRUCE_PLANKS));
        assertEquals(SEA-81,deck.low());
        assertFalse(deck.state(deck.low(),8).isAir());
    }

    @Test void developedEdgeHasPaleVerticalCapWhileMappedParkKeepsItsHeight() {
        var terrain = new Terrain();
        var coast = map((x,z) -> x>=8 ? OCEAN : GRASS);
        var plan = CityShore.plan(0,0,1,terrain,features(coast,STREET));
        var edge = plan[7];
        assertEquals(SEA+2,edge.top());
        assertTrue(edge.state(edge.top(),1).is(Blocks.SMOOTH_SANDSTONE));
        assertTrue(edge.state(SEA,1).is(Blocks.SANDSTONE));
        assertTrue(edge.state(edge.low(),1).is(Blocks.STONE));
        assertTrue(plan[0].state(SEA+3,1).is(Blocks.GRASS_BLOCK));
        assertTrue(plan[8].state(SEA,1).is(Blocks.WATER));
        terrain.height = (x,z) -> SEA-1;
        terrain.water = (x,z) -> SEA;
        var shallow = CityShore.plan(0,0,1,terrain,features(coast,STREET));
        assertTrue(shallow[7].state(SEA+2,1).is(Blocks.SMOOTH_SANDSTONE),
                "mapped developed edge can correct a one-block low terrain shore");
        terrain.height = (x,z) -> 150+x;
        var inland = CityShore.plan(0,0,1,terrain,features(map((x,z) -> GRASS),STREET));
        assertEquals(150,inland[0].top());
        assertEquals(165,inland[15].top());
    }

    @Test void mappedPoolsHaveSolidWhiteBottomsLotsStayQuietAndLakeWaterIsUntouched() {
        var terrain = new Terrain();
        var plan = CityShore.plan(0,0,1,terrain,features(map((x,z) -> x<4 ? POOL : x<8 ? PARKING : x<12 ? PITCH : LAKE)));
        assertNotNull(plan);
        var pool = plan[8*16+2];
        assertEquals(SEA+2,pool.top());
        assertFalse(pool.open());
        assertEquals(SEA+2,pool.waterLevel());
        assertTrue(pool.state(SEA+2,1).is(Blocks.WATER));
        assertTrue(pool.state(SEA,1).is(Blocks.WHITE_CONCRETE));
        assertTrue(pool.state(SEA+3,1).isAir());
        assertTrue(plan[8*16+3].state(SEA+3,1).is(Blocks.WHITE_CONCRETE));
        assertTrue(plan[8*16+6].state(SEA+3,1).is(Blocks.ANDESITE));
        assertEquals(Integer.MIN_VALUE,plan[8*16+6].waterLevel());
        assertTrue(plan[8*16+10].state(SEA+3,1).is(Blocks.MOSS_BLOCK));
        assertNull(plan[8*16+14]);
    }

    @Test void broadDevelopedLakeDeepensOnlyWetShallowsAndPreservesTheSurfaceAtEveryZoom() {
        var lake=features(map(-192,-192,512,(x,z) -> x>=-8 && x<192 ? LAKE : 0),STREET);
        for (int step : new int[]{1,2,4,8}) {
            var terrain=new Terrain();
            terrain.height=(x,z) -> SEA-1-Math.floorMod(x+z,6);
            terrain.water=(x,z) -> SEA;
            terrain.surroundings=lake;
            var plan=CityShore.plan(0,0,step,terrain,lake);
            assertNotNull(plan);
            for (var c : plan) {
                assertNotNull(c);
                assertEquals(SEA-8,c.low());
                assertEquals(SEA,c.top());
                assertEquals(SEA,c.waterLevel());
                assertTrue(c.state(SEA-7,step).is(Blocks.COARSE_DIRT));
                for (int y=SEA-6;y<=SEA;y++) assertTrue(c.state(y,step).is(Blocks.WATER));
                assertNull(c.state(SEA+1,step),"bed correction leaves everything above the water unchanged");
            }
            assertEquals(1,terrain.contexts);
        }
    }

    @Test void developedLakeNeverFloodsDryGroundOrChangesRaisedLowerOrDeepWater() {
        var lake=features(map((x,z) -> LAKE),STREET);
        for (int bed : new int[]{SEA-30,SEA-7,SEA,SEA+3,SEA+25}) {
            var terrain=new Terrain();
            terrain.height=(x,z) -> bed;
            terrain.water=(x,z) -> SEA;
            assertNull(CityShore.plan(0,0,1,terrain,lake),"protected bed "+bed);
        }
        for (int water : new int[]{-100,SEA-1,SEA+1,SEA+30}) {
            var terrain=new Terrain();
            terrain.height=(x,z) -> SEA-2;
            terrain.water=(x,z) -> water;
            assertNull(CityShore.plan(0,0,1,terrain,lake),"water must already be at sea level");
        }
        var terrain=new Terrain();
        terrain.height=(x,z) -> x<8 ? SEA+2 : SEA-2;
        terrain.water=(x,z) -> x<8 ? -100 : SEA;
        var mixed=CityShore.plan(0,0,1,terrain,lake);
        assertNotNull(mixed);
        assertNull(mixed[7],"a mapped dry bar stays dry");
        assertNotNull(mixed[8]);
        terrain.detailed=false;
        assertNull(CityShore.plan(0,0,1,terrain,lake),"older styles stay unchanged");
    }

    @Test void lakeRequiresBroadWaterAndLocalNonBridgeDevelopment() {
        var terrain=new Terrain();
        terrain.height=(x,z) -> SEA-2;
        terrain.water=(x,z) -> SEA;
        for (var small : List.of(map((x,z) -> Math.abs(x)<48 && Math.abs(z)<48 ? LAKE : 0),
                map((x,z) -> Math.abs(x)<24 ? LAKE : 0))) {
            assertNull(CityShore.plan(0,0,1,terrain,features(small,STREET)),"ponds and narrow streams stay unchanged");
        }
        var broad=map((x,z) -> LAKE);
        var natural=new Terrain();
        natural.height=terrain.height;
        natural.water=terrain.water;
        assertNull(CityShore.plan(0,0,1,natural,features(broad)));
        assertEquals(0,natural.heights,"natural lakes stop before fine terrain probes");
        assertEquals(0,natural.waters);
        var bridge=new CitySource.Road(-128,8,256,8,"primary",false,true,false,1,0,0);
        assertNull(CityShore.plan(0,0,1,terrain,features(broad,bridge)));
        var remote=new CitySource.Road(-384,-128,-384,256,"residential",false,false,false,0,0,0);
        assertNull(CityShore.plan(0,0,1,terrain,features(broad,remote)),"isolated water needs nearby frontage");
        assertNull(CityShore.plan(0,0,1,terrain,features(map((x,z) -> LAKE | SAND),STREET)));
    }

    @Test void warmWaterfrontPalmsHaveStableTrunksAndNoRepeatedClimateCalls() {
        var terrain = new Terrain();
        terrain.warm = true;
        var features = features(map((x,z) -> GRASS),STREET);
        var a = CityShore.plan(0,0,1,terrain,features);
        assertNotNull(a);
        var trunk = a[5*16+5]; // World seed of the (0,0) palm grid cell is zero.
        assertTrue(trunk.state(SEA+4,1).is(Blocks.STRIPPED_BIRCH_LOG));
        assertTrue(trunk.state(trunk.top(),1).is(Blocks.JUNGLE_LEAVES));
        assertFalse(trunk.open());
        assertEquals(terrain.climateGroups.size(),terrain.climates,"one climate read per distinct root group");
        assertTrue(terrain.climates >= 1 && terrain.climates <= 4);
        var b = CityShore.plan(0,0,1,terrain,features);
        for (int i=0; i<256; i++) {
            assertEquals(a[i].top(),b[i].top());
            for (int y=SEA; y<=SEA+16; y++) assertEquals(a[i].state(y,1),b[i].state(y,1));
        }
        var cold = CityShore.plan(0,0,1,new Terrain(),features);
        assertTrue(cold[5*16+5].open());
        assertNull(cold[5*16+5].state(SEA+4,1),"original park vegetation survives");
    }
    @Test void mappedWaterWithoutDevelopmentNeverSurveysAll256Heights() {
        for (int step : new int[]{1,2,4,8}) {
            var terrain=new Terrain();
            var ocean=features(map((x,z) -> OCEAN));
            assertNull(CityShore.plan(0,0,step,terrain,ocean));
            assertTrue(terrain.heights <= 5,"wilderness ocean must stop before full hydrology probes");
            assertEquals(0,terrain.waters);
            assertEquals(0,terrain.climates);
            assertTrue(terrain.contexts <= 9,"context search must have a fixed bounded budget");
        }
    }

    @Test void entireUrbanInletUsesRemoteDevelopmentWithinBoundedAlignedContext() {
        // 480 m offshore: outside the former 192 m radius and its 512 m query window.
        var shore=new CitySource.Road(-480,-128,-480,256,"residential",false,false,false,0,0,0);
        var ocean=features(map((x,z) -> OCEAN));
        List<int[]> reference=null;
        for (int step : new int[]{1,2,4,8}) {
            var terrain=new Terrain();
            terrain.query=(x,z,width) -> features(CityWaterfront.EMPTY,
                    x <= -480 && x+width > -480 ? new CitySource.Road[]{shore} : new CitySource.Road[0]);
            var plan=CityShore.plan(0,0,step,terrain,ocean);
            assertNotNull(plan);
            for (var c : plan) {
                assertNotNull(c);
                assertEquals(SEA-8,c.low());
                assertTrue(c.state(SEA-7,step).is(Blocks.COARSE_DIRT),"uniform quiet sediment under piers");
                assertTrue(c.state(SEA,step).is(Blocks.WATER));
            }
            assertTrue(terrain.contexts <= 9);
            for (int[] request : terrain.requests) {
                assertEquals(64,Math.floorMod(request[0],128));
                assertEquals(64,Math.floorMod(request[1],128));
                assertEquals(512,request[2]);
            }
            if (reference == null) reference=terrain.requests;
            else {
                assertEquals(reference.size(),terrain.requests.size());
                for (int i=0;i<reference.size();i++) assertArrayEquals(reference.get(i),terrain.requests.get(i));
            }
        }
    }

    @Test void evidenceHasNoCliffAtTheOldCircularCutoffOrAtAPlanBoundary() {
        var street=new CitySource.Road(0,-128,0,256,"secondary",false,false,false,0,0,0);
        var ocean=features(map(0,-128,1024,(x,z) -> OCEAN));
        var terrain=new Terrain();
        terrain.query=(x,z,width) -> features(CityWaterfront.EMPTY,
                x <= 0 && x+width > 0 ? new CitySource.Road[]{street} : new CitySource.Road[0]);
        int previous=SEA-7;
        for (int x0=176;x0<832;x0+=16) {
            var plan=CityShore.plan(x0,0,1,terrain,ocean);
            for (int x=0;x<16;x++) {
                int bed=plan == null || plan[x] == null ? SEA+3 : plan[x].low()+1;
                assertTrue(Math.abs(bed-previous) <= 1,"bed must not jump at x="+(x0+x));
                if (x0+x < 512) assertEquals(SEA-7,bed);
                previous=bed;
            }
        }
        assertEquals(SEA+3,previous,"undeveloped coast beyond the bounded evidence field is unchanged");
    }

    @Test void existingUrbanLandCoverCanSupplyWaterEvidenceWithoutMappedBuildings() {
        var terrain=new Terrain();
        terrain.built=(x,z) -> x == -256 && z == 256 ? 1 : 0;
        terrain.surroundings=features(CityWaterfront.EMPTY);
        var plan=CityShore.plan(0,0,1,terrain,features(map((x,z) -> OCEAN)));
        assertNotNull(plan);
        for (var c : plan) assertTrue(c.state(SEA,1).is(Blocks.WATER));
    }

    @Test void pathToPromenadeKeepsTheOuterSeawallIntact() {
        var terrain = new Terrain();
        terrain.surroundings = features(CityWaterfront.EMPTY, STREET);
        var path = new CitySource.Road(-10,8.5,7.5,8.5,"path",false,false,false,0,0,0);
        var plan = CityPlan.build(0,0,1,terrain,features(map((x,z) -> x>=8 ? OCEAN : GRASS),path),
                b -> new CityBuilding(b,1234,terrain));
        assertTrue(plan.cells[8*16+7].state(SEA+2, 1, CitySampling.NEAR).is(Blocks.SMOOTH_SANDSTONE));
        assertTrue(plan.cells[8*16+7].state(SEA, 1, CitySampling.NEAR).is(Blocks.SANDSTONE));
        assertTrue(plan.cells[8*16+4].state(SEA+3, 1, CitySampling.NEAR).is(Blocks.STONE_BRICKS));
    }

    @Test void capRemainsContinuousBetweenSeparatedUrbanLotsAndStopsAtNaturalSand() {
        var street=new CitySource.Road(-72,-128,-72,256,"residential",false,false,false,0,0,0);
        var terrain=new Terrain();
        var coast=features(map((x,z) -> x>=8 ? OCEAN : GRASS),street);
        var plan=CityShore.plan(0,0,1,terrain,coast);
        assertTrue(plan[7].state(SEA+2,1).is(Blocks.SMOOTH_SANDSTONE));
        var sand=CityShore.plan(0,0,1,terrain,features(map((x,z) -> x>=8 ? OCEAN : SAND),street));
        assertNull(sand[7]);
    }

    @Test void royalPalmsAreTallFullDroopingAndKeepTheirTrunkAtEveryZoom() {
        var terrain=new Terrain();
        terrain.warm=true;
        var grass=features(map((x,z) -> GRASS),STREET);
        var fine=CityShore.plan(0,0,1,terrain,grass);
        var root=fine[5*16+5];
        assertTrue(root.top() >= SEA+3+16);
        assertTrue(root.state(SEA+15,1).is(Blocks.STRIPPED_BIRCH_LOG));
        var tip=fine[5*16+10];
        assertTrue(tip.state(tip.top(),1).is(Blocks.JUNGLE_LEAVES));
        assertNull(fine[5*16+11].state(SEA+15,1),"the crown fits within a five-block radius");
        assertNull(fine[6*16+9].state(SEA+15,1),"air between fronds");
        assertTrue(tip.top() < root.top()-2,"outer fronds must droop below the crown");
        assertNull(tip.state(SEA+11,1),"keep neighboring canopy beneath overhanging fronds");
        assertTrue(fine[7*16+7].top()-fine[8*16+8].top() <= 1,"diagonal fronds stay connected");
        for (int step : new int[]{2,4,8}) {
            var coarse=CityShore.plan(0,0,step,terrain,grass);
            int index=(5/step)*16+5/step;
            assertTrue(coarse[index].state(SEA+10,step).is(Blocks.STRIPPED_BIRCH_LOG),"no floating coarse crown");
        }
    }

    @Test void neighboringFinePlansUseTheSameRootContextForCrownsAcrossTheirBoundary() {
        var terrain=new Terrain();
        terrain.warm=true;
        var broad=map((x,z) -> GRASS);
        terrain.surroundings=features(broad,STREET);
        var left=CityShore.plan(112,0,1,terrain,features(map(100,-12,40,(x,z) -> GRASS)));
        var right=CityShore.plan(128,0,1,terrain,features(map(116,-12,40,(x,z) -> GRASS)));
        // The palm rooted at (125,8) has its eastern tip at (130,8).
        var tip=right[8*16+2];
        assertTrue(tip.state(tip.top(),1).is(Blocks.JUNGLE_LEAVES));
        assertTrue(left[8*16+13].state(SEA+10,1).is(Blocks.STRIPPED_BIRCH_LOG));
        assertArrayEquals(new int[]{-192,-192,512},terrain.requests.getFirst());
        assertArrayEquals(new int[]{-64,-192,512},terrain.requests.getLast());
    }

    @Test void parkTreatmentKeepsUnderstoryAndCanopyWhileParkingClearsHeadroom() {
        var terrain = new Terrain();
        var areas = features(map((x,z) -> x < 5 ? GRASS : x < 10 ? PITCH : PARKING));
        var plan = CityPlan.build(0,0,1,terrain,areas,b -> new CityBuilding(b,1234,terrain));
        for (int x : new int[]{2,7}) {
            var cell = plan.cells[x];
            assertTrue(cell.keepsVegetation());
            assertTrue(cell.state(SEA+3, 1, CitySampling.NEAR).is(x == 2 ? Blocks.GRASS_BLOCK : Blocks.MOSS_BLOCK));
            assertNull(cell.state(SEA+4, 1, CitySampling.NEAR));
            assertNull(cell.state(SEA+15, 1, CitySampling.NEAR));
        }
        assertFalse(plan.cells[12].keepsVegetation());
        assertTrue(plan.cells[12].state(SEA+4, 1, CitySampling.NEAR).isAir());
        assertNull(plan.cells[12].state(SEA+15, 1, CitySampling.NEAR),"branches may extend over the lot");
        var path = new CitySource.Road(-32,8.5,48,8.5,"path",true,false,false,0,0,0);
        var park = CityPlan.build(0,0,1,terrain,features(map((x,z) -> GRASS),path),
                b -> new CityBuilding(b,1234,terrain));
        var crossing = park.cells[8*16+8];
        assertFalse(crossing.keepsVegetation());
        assertTrue(crossing.state(SEA+7, 1, CitySampling.NEAR).isAir(),"four clear blocks above the pavement");
        assertNull(crossing.state(SEA+8, 1, CitySampling.NEAR),"path must not shear off higher branches");
        var beside = CityPlan.build(0,0,1,terrain,features(map((x,z) -> x<0 ? GRASS : PARKING)),
                b -> new CityBuilding(b,1234,terrain));
        assertNull(beside.cells[0].state(SEA+12, 1, CitySampling.NEAR),"park across a chunk edge");
        assertTrue(beside.cells[15].state(SEA+12, 1, CitySampling.NEAR).isAir(),"isolated parking still clears");
        assertTrue(CityShore.nearPark(map((x,z) -> x<0 && z<0 ? GRASS : PARKING),3,3));
    }

    @Test void dryBoardwalksDoNotDigCanalsEvenOnRaisedBanks() {
        var terrain = new Terrain();
        terrain.water = (x,z) -> x < 8 ? -100 : SEA+3;
        var walk = CityShore.plan(0,0,1,terrain,features(map((x,z) -> PIER)));
        for (var c : walk) {
            assertFalse(c.overWater());
            assertNull(c.state(SEA+3,1));
            assertNull(c.state(SEA+2,1));
            assertTrue(c.state(c.top(),1).is(Blocks.SPRUCE_PLANKS));
            for (int y=SEA+4; y<c.top(); y++) assertFalse(c.state(y,1).is(Blocks.WATER));
        }
    }

    @Test void mappedBeachHasSandyShallowsBeforeTheDeeperChannel() {
        var terrain = new Terrain();
        terrain.warm = true;
        terrain.height = (x,z) -> SEA+1;
        // The ocean starts 20 blocks inland of the seaward edge of the beach.
        var shore = features(map((x,z) -> (x < 8 ? SAND : 0) | (x >= -12 ? OCEAN : 0)),STREET);
        for (int x0=0; x0<48; x0+=16) {
            var beach = CityShore.plan(x0,0,1,terrain,shore);
            if (x0 == 0) assertNull(beach[7]);
            for (int x=Math.max(x0,8); x<x0+16; x++) {
                int bed = SEA-Math.min(7,1+Math.round((x-8)/6f));
                assertTrue(beach[x-x0].state(bed,1).is(Blocks.SAND));
                assertTrue(beach[x-x0].state(bed+1,1).is(Blocks.WATER));
            }
        }
    }

    @Test void beachPierFollowsTheSameShelfAsAdjacentWaterAtEveryZoom() {
        for (int step : new int[]{1,2,4,8}) {
            var terrain = new Terrain();
            terrain.height = (x,z) -> x < 8 ? SEA+1 : SEA-1;
            var map = map((x,z) -> OCEAN | (x<8 ? SAND : 0) | (z==0 ? PIER : 0));
            var plan = CityShore.plan(0,0,step,terrain,features(map,STREET));
            assertNull(plan[0].state(SEA+1,step),"boardwalk leaves the beach intact");
            assertTrue(plan[0].state(plan[0].top(),step).is(Blocks.SPRUCE_PLANKS));
            for (int i=8/step; i<16; i++) {
                var pier=plan[i];
                var water=plan[i+16];
                assertTrue(pier.state(pier.top(),step).is(Blocks.SPRUCE_PLANKS));
                assertEquals(water.low(),pier.low(),"pier cannot cut a slot in the shelf");
                assertSame(water.state(water.low()+1,step),pier.state(pier.low()+1,step));
            }
        }
    }

    @Test void coastalArchitectureReachesDowntownWithASmallFixedWaterBudget() {
        assertTrue(CityEarthGenerator.coastalWater(0,0,(x,z) -> x == 1024 && z == 0 ? SEA : -100));
        assertTrue(CityEarthGenerator.coastalWater(0,0,(x,z) -> x == 768 && z == 768 ? SEA : -100));
        int[] probes={0};
        assertFalse(CityEarthGenerator.coastalWater(0,0,(x,z) -> {
            probes[0]++;
            assertTrue(Math.hypot(x,z) <= 1280);
            return x == 1536 ? SEA : -100;
        }));
        assertEquals(32,probes[0]);
    }


    @Test void vectorAndRasterWaterfrontsPlanIdenticalColumnsAtEveryZoomAndSeam(@org.junit.jupiter.api.io.TempDir java.nio.file.Path world) throws Exception {
        // Two tiles meet at block x = 0. The east tile also holds a long jagged coast with a beach strip,
        // a park, a pier and a pool, so every probe of plan() runs against polygons and strokes.
        var rnd = new java.util.Random(11);
        int n = 500;
        int[] coast = new int[(n + 4) * 2];
        int k = 0;
        coast[k++] = 0; coast[k++] = 0;
        for (int i = 0; i < n; i++) {
            coast[k++] = 1700 + (int) (260 * Math.sin(i * 0.06) + 50 * Math.sin(i * 0.8) + rnd.nextInt(24));
            coast[k++] = i * 4096 / n;
        }
        coast[k++] = 1700; coast[k++] = 4096;
        coast[k++] = 0; coast[k++] = 4096;
        int m = 120;
        int[] beach = new int[m * 4];
        int b = 0;
        for (int i = 0; i < m; i++) { beach[b++] = 1700 + (int) (260 * Math.sin(i * 5 * 0.06)) - 70; beach[b++] = i * 4096 / m; }
        for (int i = m - 1; i >= 0; i--) { beach[b++] = 1700 + (int) (260 * Math.sin(i * 5 * 0.06)) + 40; beach[b++] = i * 4096 / m; }
        byte[] east = new Tile()
                .polygon("water","ocean",java.util.Arrays.copyOf(coast,k),rect(300,300,420,380))
                .polygon("landcover","sand",beach)
                .polygon("landcover","grass",rect(1000,1200,1400,1500))
                .polygon("landuse","park",rect(900,2000,1300,2300))
                .polygon("landuse","parking",rect(1100,2600,1300,2700))
                .polygon("water","swimming_pool",rect(1450,1700,1500,1760))
                .polygon("transportation","pier",rect(1850,1300,1950,1330))
                .line("transportation","pier",new int[]{1900,1500,2300,1500,2300,1540})
                .build();
        byte[] west = new Tile()
                .polygon("water","ocean",rect(3500,200,4096,1400))
                .polygon("landcover","sand",rect(3300,200,3500,1400))
                .polygon("landcover","grass",rect(3000,1600,3400,2000))
                .line("transportation","pier",new int[]{3700,900,4090,900})
                .build();
        CityFixture.write(world,8192,8192,east);
        CityFixture.write(world,8191,8192,west);
        CityFixture.write(world,8191,8191,new byte[0]);
        CityFixture.write(world,8192,8191,new byte[0]);
        var source = new CitySource(world,MercatorGrid.UNIT,false);
        double unit = MercatorGrid.UNIT.worldWidthBlocks() / (16384.0 * 4096.0);
        int compared = 0;
        for (int step : new int[]{1,2,4,8}) {
            int span = 16*step;
            int[][] anchors = {
                    {-span/2,(int)(400*unit)}, {-span,(int)(700*unit)}, {0,(int)(900*unit)},
                    {(int)(1500*unit)-span/2,(int)(1500*unit)}, {(int)(1700*unit),(int)(2200*unit)},
                    {(int)(1800*unit),(int)(300*unit)}, {(int)(1550*unit),(int)(1400*unit)}, {(int)(1900*unit),(int)(1420*unit)},
                    {(int)(1000*unit),(int)(1200*unit)}, {(int)(2000*unit),(int)(3000*unit)}};
            for (int[] at : anchors) {
                int x0 = Math.floorDiv(at[0],span)*span, z0 = Math.floorDiv(at[1],span)*span;
                var vector = new Terrain();
                var raster = new Terrain();
                for (var t : new Terrain[]{vector,raster}) {
                    t.height = (x,z) -> SEA + ((x*31 + z*17) & 7) - 2;
                    t.built = (x,z) -> 1;
                }
                CityWaterfront map = source.query(x0,z0,span,true).waterfront();
                vector.query = (x,z,w) -> features(source.query(x,z,w,true).waterfront(),STREET);
                raster.query = (x,z,w) -> features(rasterOf(source.query(x,z,w,true).waterfront(),x,z,w),STREET);
                var expected = CityShore.plan(x0,z0,step,raster,features(rasterOf(map,x0,z0,span),STREET));
                var actual = CityShore.plan(x0,z0,step,vector,features(map,STREET));
                String label = "step " + step + " at " + x0 + "," + z0;
                if (expected == null) { assertNull(actual,label); continue; }
                assertNotNull(actual,label);
                compared++;
                for (int i = 0; i < 256; i++) {
                    var e = expected[i];
                    var a = actual[i];
                    assertEquals(e == null,a == null,label + " column " + i);
                    if (e == null) continue;
                    assertEquals(e.low(),a.low(),label + " low " + i);
                    assertEquals(e.top(),a.top(),label + " top " + i);
                    assertEquals(e.waterLevel(),a.waterLevel(),label + " water " + i);
                    assertEquals(e.overWater(),a.overWater(),label + " overWater " + i);
                    assertEquals(e.open(),a.open(),label + " open " + i);
                    assertEquals(e.quayEdge(),a.quayEdge(),label + " quay " + i);
                    assertEquals(e.keepsVegetation(),a.keepsVegetation(),label + " vegetation " + i);
                    for (int y = e.low()-1; y <= e.top()+2; y++)
                        assertSame(e.state(y,step),a.state(y,step),label + " state " + i + " y " + y);
                }
                // Park edges read the same neighbourhoods through the same lookups.
                var exactMap = rasterOf(map,x0,z0,span);
                for (int z = z0; z < z0 + span; z += step) for (int x = x0; x < x0 + span; x += step)
                    assertEquals(CityShore.nearPark(exactMap,x,z),CityShore.nearPark(map,x,z),label + " park " + x + "," + z);
            }
        }
        assertTrue(compared >= 12,"fixture should plan shore columns, compared " + compared);
    }

    /** Every block of a vector query, including its twelve-block halo, as an exact raster. */
    private static CityWaterfront rasterOf(CityWaterfront vector,int x,int z,int width) {
        int halo = 12, span = width + 2*halo;
        int[] cells = new int[span*span];
        for (int j=0; j<span; j++) for (int i=0; i<span; i++) cells[j*span+i] = vector.flags(x-halo+i,z-halo+j);
        return CityWaterfront.raster(x-halo,z-halo,span,cells);
    }

    private static int[] rect(int x0,int y0,int x1,int y1) { return new int[]{x0,y0,x1,y0,x1,y1,x0,y1}; }

    /** Just enough Mapbox vector tile to carry polygons and lines with one string tag. */
    private static final class Tile {
        private final java.util.Map<String,java.io.ByteArrayOutputStream> layers = new java.util.LinkedHashMap<>();
        private final java.util.Map<String,java.util.List<byte[]>> features = new java.util.LinkedHashMap<>();
        private final java.util.Map<String,java.util.List<String>> values = new java.util.LinkedHashMap<>();

        Tile polygon(String layer,String cls,int[]... rings) {
            java.io.ByteArrayOutputStream geom = new java.io.ByteArrayOutputStream();
            int x = 0, y = 0;
            for (int[] ring : rings) {
                if (ring.length < 6) continue;
                number(geom,9); delta(geom,ring[0]-x); delta(geom,ring[1]-y);
                number(geom,((ring.length/2-1) << 3) | 2);
                x = ring[0]; y = ring[1];
                for (int i = 2; i < ring.length; i += 2) {
                    delta(geom,ring[i]-x); delta(geom,ring[i+1]-y);
                    x = ring[i]; y = ring[i+1];
                }
                number(geom,15);
            }
            return add(layer,cls,3,geom);
        }

        Tile line(String layer,String cls,int[] line) {
            java.io.ByteArrayOutputStream geom = new java.io.ByteArrayOutputStream();
            number(geom,9); delta(geom,line[0]); delta(geom,line[1]);
            number(geom,((line.length/2-1) << 3) | 2);
            for (int i = 2; i < line.length; i += 2) { delta(geom,line[i]-line[i-2]); delta(geom,line[i+1]-line[i-1]); }
            return add(layer,cls,2,geom);
        }

        private Tile add(String layer,String cls,int type,java.io.ByteArrayOutputStream geom) {
            var vals = values.computeIfAbsent(layer,l -> new java.util.ArrayList<>());
            if (!vals.contains(cls)) vals.add(cls);
            java.io.ByteArrayOutputStream feature = new java.io.ByteArrayOutputStream();
            field(feature,18,new byte[]{0,(byte) vals.indexOf(cls)});
            number(feature,24); number(feature,type);
            field(feature,34,geom.toByteArray());
            features.computeIfAbsent(layer,l -> new java.util.ArrayList<>()).add(feature.toByteArray());
            return this;
        }

        byte[] build() {
            java.io.ByteArrayOutputStream tile = new java.io.ByteArrayOutputStream();
            for (String name : features.keySet()) {
                java.io.ByteArrayOutputStream layer = new java.io.ByteArrayOutputStream();
                field(layer,10,name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for (byte[] f : features.get(name)) field(layer,18,f);
                field(layer,26,"class".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for (String v : values.get(name)) field(layer,34,tagged(v));
                number(layer,40); number(layer,4096);
                number(layer,120); number(layer,2);
                field(tile,26,layer.toByteArray());
            }
            return tile.toByteArray();
        }

        private static byte[] tagged(String v) {
            java.io.ByteArrayOutputStream value = new java.io.ByteArrayOutputStream();
            field(value,10,v.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return value.toByteArray();
        }

        private static void number(java.io.ByteArrayOutputStream out,int n) {
            while ((n & ~127) != 0) { out.write(128 | n & 127); n >>>= 7; }
            out.write(n);
        }
        private static void delta(java.io.ByteArrayOutputStream out,int d) { number(out,(d << 1) ^ (d >> 31)); }
        private static void field(java.io.ByteArrayOutputStream out,int tag,byte[] bytes) {
            number(out,tag); number(out,bytes.length); out.writeBytes(bytes);
        }
    }
}
