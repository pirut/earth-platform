package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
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
        boolean detailed = true, warm;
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
        assertTrue(plan.cells[8*16+7].state(SEA+2,1).is(Blocks.SMOOTH_SANDSTONE));
        assertTrue(plan.cells[8*16+7].state(SEA,1).is(Blocks.SANDSTONE));
        assertTrue(plan.cells[8*16+4].state(SEA+3,1).is(Blocks.STONE_BRICKS));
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
            assertTrue(cell.state(SEA+3,1).is(x == 2 ? Blocks.GRASS_BLOCK : Blocks.MOSS_BLOCK));
            assertNull(cell.state(SEA+4,1));
            assertNull(cell.state(SEA+15,1));
        }
        assertFalse(plan.cells[12].keepsVegetation());
        assertTrue(plan.cells[12].state(SEA+4,1).isAir());
        assertNull(plan.cells[12].state(SEA+15,1),"branches may extend over the lot");
        var path = new CitySource.Road(-32,8.5,48,8.5,"path",true,false,false,0,0,0);
        var park = CityPlan.build(0,0,1,terrain,features(map((x,z) -> GRASS),path),
                b -> new CityBuilding(b,1234,terrain));
        var crossing = park.cells[8*16+8];
        assertFalse(crossing.keepsVegetation());
        assertTrue(crossing.state(SEA+7,1).isAir(),"four clear blocks above the pavement");
        assertNull(crossing.state(SEA+8,1),"path must not shear off higher branches");
        var beside = CityPlan.build(0,0,1,terrain,features(map((x,z) -> x<0 ? GRASS : PARKING)),
                b -> new CityBuilding(b,1234,terrain));
        assertNull(beside.cells[0].state(SEA+12,1),"park across a chunk edge");
        assertTrue(beside.cells[15].state(SEA+12,1).isAir(),"isolated parking still clears");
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

}
