package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.MercatorGrid;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CityBridgesTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Bay implements CityPlan.Terrain {
        CityBridges bridges;
        @Override public int land(int x,int z) { return x < -500 || x > 1780 ? 64 : -20; }
        @Override public int water(int x,int z) { return x < -500 || x > 1780 ? -100 : 0; }
        @Override public double latitude(int x,int z) { return 38; }
        @Override public double scale(int x,int z) { return 1; }
        @Override public CityBridges bridges() { return bridges; }
    }

    private static Building box(long id,double x,double z,double w,double d,int height,int base,String colour) {
        return new Building(id,List.of(new double[]{x,z,x+w,z,x+w,z+d,x,z+d}),height,base,colour);
    }

    private static List<Building> towers() {
        List<Building> result=new ArrayList<>();
        long id=1;
        for (int x : new int[]{0,1280}) {
            result.add(box(id++,x-4,-15,8,5,225,13,"#bf4e3b"));
            result.add(box(id++,x-4,10,8,5,225,13,"#bf4e3b"));
            // Use the actual range of beam thicknesses, including the ten-metre upper beams.
            int[] bases={48,73,111,151,185,215},tops={52,75,121,161,193,223};
            for (int i=0;i<bases.length;i++) result.add(box(id++,x-2,-15,4,30,tops[i],bases[i],"#bf4e3b"));
            // Footings are wider than the saddle steel and must not set the cable spacing.
            result.add(box(id++,x-6,-22,12,15,13,0,"beige"));
            result.add(box(id++,x-6,7,12,15,13,0,"beige"));
        }
        return result;
    }

    private static List<Road> roads() {
        List<Road> result=new ArrayList<>();
        double[] cuts={-640,-343,-1,190,191,512,900,1280,1623,1920};
        for (double z : new double[]{-4.5,4.5,-12.5,12.5}) for (int i=1;i<cuts.length;i++)
            result.add(new Road(cuts[i-1],z,cuts[i],z,Math.abs(z)<8?"motorway":"path",false,true,true,2,100,100));
        return result;
    }

    private static Features query(List<Building> buildings,List<Road> roads,int x,int z,int width,long shuffle) {
        List<Building> bs=new ArrayList<>();
        List<Road> rs=new ArrayList<>();
        Rectangle2D region=new Rectangle2D.Double(x-18,z-18,width+36,width+36);
        for (Building b : buildings) {
            Rectangle2D bounds=null;
            for (double[] ring : b.rings()) for (int i=0;i<ring.length;i+=2) {
                if (bounds==null) bounds=new Rectangle2D.Double(ring[i],ring[i+1],0,0);
                else bounds.add(ring[i],ring[i+1]);
            }
            if (bounds.intersects(region)) bs.add(b);
        }
        for (Road r : roads) if (region.intersectsLine(r.x(),r.z(),r.endX(),r.endZ())) rs.add(r);
        Collections.shuffle(bs,new Random(shuffle));Collections.shuffle(rs,new Random(shuffle+1));
        return new Features(List.copyOf(bs),List.copyOf(rs));
    }

    private static CityBridges resolver(long shuffle,AtomicInteger reads) {
        List<Building> buildings=towers();List<Road> roads=roads();
        return new CityBridges((x,z,width) -> {
            assertTrue(width>=1 && width<=512);
            reads.incrementAndGet();
            return query(buildings,roads,x,z,width,shuffle);
        });
    }

    private static CityBridges.Span span(CityBridges bridges,Bay bay,int x) {
        List<CityBridges.Span> spans=bridges.spans(x,-16,16,bay);
        assertEquals(1,spans.size());
        return spans.getFirst();
    }

    @Test void singleTreeCellsMatchFullSuspensionPlansAtTowersDeckAndApproaches() {
        Bay bay=new Bay();
        bay.bridges=resolver(3,new AtomicInteger());
        List<Building> buildings=towers();
        List<Road> roads=roads();
        for (int x0 : new int[]{-640,0,640,1280,1792}) {
            Features features=query(buildings,roads,x0,0,16,3);
            CityPlan full=CityPlan.build(x0,0,1,bay,features,f -> new CityBuilding(f,1234,bay));
            for (int i=0; i<256; i++) {
                var actual=CityPlan.placementCell(x0+(i & 15),i >> 4,bay,features,f -> new CityBuilding(f,1234,bay));
                var expected=full.cells[i];
                String label="span at "+x0+" cell "+i;
                assertEquals(expected == null,actual == null,label);
                if (expected == null) continue;
                assertEquals(expected.keepsVegetation(),actual.keepsVegetation(),label);
                assertEquals(expected.overWater(),actual.overWater(),label);
                assertEquals(expected.top(),actual.top(),label);
                for (int y=-25; y<=240; y++) assertSame(expected.state(y, 1, CitySampling.NEAR),actual.state(y, 1, CitySampling.NEAR),label+" y="+y);
            }
        }
    }

    @Test void mappedTowersShareDatumPortalsSaddlesAndFoundations() {
        Bay bay=new Bay();CityBridges bridges=resolver(3,new AtomicInteger());
        var span=span(bridges,bay,640);
        assertEquals(1280,span.length,.001);
        assertEquals(75,span.deck);
        assertEquals(225,span.towerTop);
        assertEquals(12.5,span.cableSide,.21);
        assertTrue(span.halfWidth<16,"wide concrete footings must not widen the deck");
        var portal=span.sample(0,0,1);
        for (int y : new int[]{95,135,173,205}) assertTrue(portal.state(y,1).isAir(),"open portal at "+y);
        for (int y : new int[]{115,155,189,219}) assertTrue(portal.state(y,1).is(RED_TERRACOTTA));
        var foot=span.sample(0,12,1);
        assertTrue(foot.state(5,1).is(SMOOTH_SANDSTONE));
        assertTrue(span.sample(0,21,1).state(5,1).is(SMOOTH_SANDSTONE),"full outer footing extent");
        assertTrue(foot.state(40,1).is(RED_TERRACOTTA));
        assertTrue(span.sample(1280,12,1).state(219,1).is(RED_TERRACOTTA));
    }

    @Test void waterDatumDoesNotFollowDifferentTerrainUnderTheTwoTowers() {
        Bay bay=new Bay() {
            @Override public int water(int x,int z) { return 62; }
            @Override public int land(int x,int z) { return Math.abs(x)<16 ? 80 : -20; }
        };
        var model=span(resolver(4,new AtomicInteger()),bay,640);
        assertEquals(62,model.datum);
        assertEquals(137,model.deck);
        assertEquals(287,model.towerTop);
        assertTrue(model.sample(0,12,1).state(67,1).is(SMOOTH_SANDSTONE));
        assertTrue(model.sample(1280,12,1).state(67,1).is(SMOOTH_SANDSTONE));
    }

    @Test void mainAndSideCablesAndHangersSurviveEveryVoxelSize() {
        Bay bay=new Bay();var span=span(resolver(7,new AtomicInteger()),bay,640);
        assertEquals(span.towerTop,span.cableAt(0),.001);
        assertEquals(span.towerTop,span.cableAt(span.length),.001);
        assertTrue(span.cableAt(640)<span.cableAt(320));
        assertTrue(span.cableAt(-173)<span.cableAt(0));
        for (int step : new int[]{1,2,4,8}) for (double at : new double[]{-173.3,317.6,941.4,1453.3}) {
            int x=(int)Math.floor(at/step)*step,z=(int)Math.floor(span.cableSide/step)*step;
            var slice=span.sample(x,z,step);
            assertNotNull(slice,"cable column at step "+step);
            int y=(int)Math.floor(span.cableAt(x+step*.5));
            assertTrue(slice.state(y,step).is(RED_TERRACOTTA),"cable volume at "+at+" step "+step);
        }
        assertTrue(span.sample(400,12,1).state(90,1).is(RED_TERRACOTTA),"regular hanger");
        assertTrue(span.sample(405,12,1).state(90,1).isAir(),"space between hangers");
    }

    @Test void lowerTowerBracesUseSeparateMappedBeamPanels() {
        var model=span(resolver(8,new AtomicInteger()),new Bay(),640);
        for (int x : new int[]{0,1280}) {
            var centre=model.sample(x,0,1);
            assertTrue(centre.state(31,1).is(RED_TERRACOTTA),"lower panel crossing");
            assertTrue(centre.state(63,1).is(RED_TERRACOTTA),"upper panel crossing");
            assertNull(centre.state(42,1),"no single tall X through the opening between panel crossings");
            assertTrue(centre.state(50,1).is(RED_TERRACOTTA),"mapped intermediate crossbeam");
            assertTrue(centre.state(74,1).is(RED_TERRACOTTA),"mapped deck crossbeam");
            assertTrue(centre.state(95,1).isAir(),"upper portal stays open");
        }
    }

    @Test void approachProfilesMeetAsymmetricTerrainWithFlatTowerTangentsAndBoundedGrade() {
        Bay bay=new Bay() {
            @Override public int land(int x,int z) { return x < -500 ? 30 : x > 1780 ? 92 : -20; }
        };
        var model=span(resolver(9,new AtomicInteger()),bay,640);
        assertEquals(31,model.deckAt(model.start),.000001);
        assertEquals(93,model.deckAt(model.end),.000001);
        assertEquals(model.deck,model.deckAt(0),.000001);
        assertEquals(model.deck,model.deckAt(model.length),.000001);
        assertEquals(model.deck,model.deckAt(-.01),.00001);
        assertEquals(model.deck,model.deckAt(model.length+.01),.00001);
        for (boolean left : new boolean[]{true,false}) {
            double tower=left?0:model.length,endpoint=left?model.start:model.end;
            double elevation=left?model.startY:model.endY;
            double average=Math.abs((elevation-model.deck)/(endpoint-tower));
            double previous=model.deckAt(tower);
            for (int i=1;i<=1000;i++) {
                double next=model.deckAt(tower+(endpoint-tower)*i/1000);
                assertTrue(next>=Math.min(model.deck,elevation) && next<=Math.max(model.deck,elevation));
                double grade=Math.abs(next-previous)/(Math.abs(endpoint-tower)/1000);
                assertTrue(grade<=average*4/3+.000001,"easing must not add a steep final ramp");
                previous=next;
            }
        }
        double at=model.leftAnchor;
        double linear=model.deck+(model.startY-model.deck)*at/model.start;
        assertTrue(model.deckAt(at)>linear,"anchorage remains higher than the old straight approach grade");
    }

    @Test void backCablesPullNearlyStraightIntoAnchorsAndStopThere() {
        var model=span(resolver(10,new AtomicInteger()),new Bay(),640);
        for (boolean left : new boolean[]{true,false}) {
            double anchor=left?model.leftAnchor:model.rightAnchor,tower=left?0:model.length;
            double landing=model.deckAt(anchor)+7/model.scale;
            assertEquals(landing,model.cableAt(anchor),.000001);
            double middle=model.cableAt((tower+anchor)*.5),chord=(model.towerTop+landing)*.5;
            assertTrue(middle<chord && middle>chord-(model.towerTop-landing)*.04,
                    "back cable has shallow sag instead of the old half-height plunge");
            assertEquals(landing,model.cableAt(anchor+(left?-20:20)),.000001);
            var concrete=model.sample((int)Math.floor(anchor),10,1);
            assertTrue(concrete.state((int)landing,1).is(SMOOTH_SANDSTONE),"cable meets anchor cap");
        }
    }

    @Test void inferredApproachTrestlesStandOnDryTerrainAndLeaveWaterSpansOpen() {
        Bay shore=new Bay() {
            @Override public int land(int x,int z) { return x < -380 ? 0 : -20; }
            @Override public int water(int x,int z) { return x < -380 ? -100 : 0; }
        };
        var model=span(resolver(11,new AtomicInteger()),shore,640);
        int count=(int)Math.ceil((model.leftAnchor-model.start)/72);
        double support=model.leftAnchor+(model.start-model.leftAnchor)/count;
        int x=(int)Math.floor(support);
        assertTrue(model.sample(x,12,1).state(5,1).is(RED_TERRACOTTA),"paired steel legs over dry approach");
        assertNull(model.sample(-100,12,1).state(5,1),"no extra approach pier in the bay");
        Bay water=new Bay() {
            @Override public int land(int x,int z) { return -20; }
            @Override public int water(int x,int z) { return 0; }
        };
        var wet=span(resolver(12,new AtomicInteger()),water,640);
        assertNull(wet.sample(x,12,1).state(5,1),"same approach over water does not invent a trestle");
    }

    @Test void separateTilesShuffledFeaturesAndSampleOrdersProduceTheSameModel() {
        Bay bay=new Bay();AtomicInteger reads=new AtomicInteger();
        CityBridges first=resolver(1,reads),second=resolver(99,new AtomicInteger());
        var a=span(first,bay,-600);
        var b=span(second,bay,1800);
        assertEquals(a.identity(),b.identity());
        assertEquals(a.start,b.start);assertEquals(a.end,b.end);assertEquals(a.deck,b.deck);
        for (int x : new int[]{-600,190,191,512,640,1280,1800}) {
            var c=span(first,bay,x);var d=span(second,bay,x);
            assertEquals(c.identity(),d.identity());
            for (int step : new int[]{1,2,4,8}) {
                var one=c.sample(x,12,step);var two=d.sample(x,12,step);
                assertNotNull(one);assertNotNull(two);
                for (int y=0;y<226;y++) assertEquals(one.state(y,step),two.state(y,step));
            }
        }
        assertTrue(reads.get()<=96,"bounded corridor reads, shared across neighboring plans");
    }

    /** In a big city the same cells of a few thousand buildings were gone through for every piece of every elevated road. */
    @Test void aSearchGoesThroughTheBuildingsOnceAndOneThatIsGivenUpNotAtAll() {
        for (boolean network : new boolean[]{false,true}) {
            Map<Long,AtomicInteger> gone=new HashMap<>();
            List<Road> roads=roads();
            // An elevated road that goes on for kilometres is no suspension bridge.
            if (network) for (int x=1920;x<12000;x+=40) roads.add(new Road(x,-4.5,x+40,-4.5,"motorway",false,true,true,2,100,100));
            CityBridges bridges=new CityBridges((x,z,width) -> {
                Features found=query(towers(),roads,x,z,width,4);
                AtomicInteger times=gone.computeIfAbsent(((long)x << 32) ^ (z & 0xffffffffL),key -> new AtomicInteger());
                return new Features(new AbstractList<>() {
                    @Override public Building get(int at) { return found.buildings().get(at); }
                    @Override public int size() { return found.buildings().size(); }
                    @Override public Iterator<Building> iterator() { times.incrementAndGet();return super.iterator(); }
                },found.roads());
            });
            assertEquals(network?0:1,bridges.spans(640,-16,16,new Bay()).size());
            assertTrue(gone.size()>4);
            for (AtomicInteger times : gone.values()) assertTrue(times.get()<=(network?0:1),"gone through "+times+" times");
        }
    }

    @Test void cityPlanReplacesOrdinaryPiersAndFakeBuildingsButPreservesWater() {
        Bay bay=new Bay();bay.bridges=resolver(5,new AtomicInteger());
        Features features=query(towers(),roads(),640,0,16,2);
        var plan=CityPlan.build(640,0,1,bay,features,b -> new CityBuilding(b,1234,bay));
        var deck=plan.cells[4*16];
        assertNotNull(deck);assertFalse(deck.open());assertTrue(deck.overWater());
        assertTrue(deck.state(75, 1, CitySampling.NEAR).is(GRAY_CONCRETE));
        assertNull(deck.state(1, 1, CitySampling.NEAR),"bay survives under the high deck, without ordinary periodic piers");
        assertTrue(plan.highest>=75 && plan.highest<100);
        var tower=CityPlan.build(0,0,1,bay,query(towers(),roads(),0,0,16,3),b -> new CityBuilding(b,1234,bay));
        assertTrue(tower.cells[0].state(135, 1, CitySampling.NEAR).isAir(),"mapped bridge part is not a building shell");
        assertTrue(tower.highest>=224);
        int previous=(int)Math.round(span(bay.bridges,bay,0).deckAt(-640));
        var model=span(bay.bridges,bay,640);
        for (int x=-639;x<=1920;x++) {
            int next=(int)Math.round(model.deckAt(x));
            assertTrue(Math.abs(next-previous)<=1);
            previous=next;
        }
        assertEquals(65,previous);
    }

    @Test void surfaceRoadCrossesBelowDrySuspensionApproachAtEveryDetailLevel() {
        Bay bay=new Bay() {
            @Override public int land(int x,int z) { return x < -400 && x > -500 ? 40 : super.land(x,z); }
            @Override public int water(int x,int z) { return x < -400 ? -100 : super.water(x,z); }
        };
        bay.bridges=resolver(5,new AtomicInteger());
        var roads=roads();
        roads.add(new Road(-449,-100,-449,200,"primary",false,false,false,0,0,0));
        for (int step : new int[]{1,2,4,8}) {
            var local=query(towers(),roads,-448,0,16*step,3);
            var plan=CityPlan.build(-448,0,step,bay,local,b -> new CityBuilding(b,1234,bay));
            var crossing=plan.cells[0];
            assertTrue(crossing.top()>60);
            assertFalse(crossing.open());
            assertTrue(crossing.state(40+step/2, step, CitySampling.FAR).is(GRAY_CONCRETE));
            assertTrue(crossing.state(52, step, CitySampling.FAR).isAir());
            assertFalse(crossing.state(crossing.top(), step, CitySampling.FAR).isAir());
        }
    }

    @Test void unrelatedStreetsDoNotProbeAndMissingInputsRetryWithoutCachingAPartialBridge() {
        AtomicInteger reads=new AtomicInteger();Bay bay=new Bay();bay.bridges=resolver(1,reads);
        var street=new Road(0,8,32,8,"minor",false,false,false,0,0,0);
        CityPlan.build(0,0,1,bay,new Features(List.of(),List.of(street)),b -> new CityBuilding(b,1,bay));
        assertEquals(0,reads.get());
        AtomicBoolean missing=new AtomicBoolean(true);
        CityBridges retry=new CityBridges((x,z,width) -> {
            if (x>=768 && missing.get()) throw new MissingTerrainException("fixture pending");
            return query(towers(),roads(),x,z,width,4);
        });
        assertThrows(MissingTerrainException.class,() -> retry.spans(0,-16,16,bay));
        missing.set(false);
        assertEquals(1,retry.spans(0,-16,16,bay).size());
        List<Building> absent=towers().stream().filter(b -> b.rings().getFirst()[0]<100).toList();
        CityBridges incomplete=new CityBridges((x,z,width) -> query(absent,roads(),x,z,width,1));
        assertTrue(incomplete.spans(0,-16,16,bay).isEmpty(),"one tower is insufficient evidence");
    }

    /** Optional read-only integration test: point EARTH_CITY_BRIDGE_SAVE at an existing cubic save directory. */
    @Test void savedGoldenGateTilesProduceOne1280MetreSpan() {
        String save=System.getenv("EARTH_CITY_BRIDGE_SAVE");
        assumeTrue(save!=null && Files.isDirectory(Path.of(save)),"requires offline saved city snapshots");
        // Changing the home latitude shifts the local probe grid relative to
        // the towers. Two of these shifts used to lose a leg on the north tower.
        for (double home : new double[]{37.8069,37.808838,37.81034,37.81336,37.814})
            checkSavedSpan(Path.of(save),new MercatorGrid(1/Math.cos(Math.toRadians(home))));
    }

    private static void checkSavedSpan(Path save,MercatorGrid projection) {
        CitySource source=new CitySource(save,projection,false);
        double[] south=projection.toBlock(37.81395,-122.4779),north=projection.toBlock(37.82546,-122.4792);
        Bay bay=new Bay() {
            @Override public int land(int x,int z) { return -20; }
            @Override public int water(int x,int z) { return 0; }
        };
        CityBridges bridges=new CityBridges(source);
        var spans=bridges.spans((int)south[0],(int)south[1],16,bay);
        assertEquals(1,spans.size());
        var model=spans.getFirst();
        assertEquals(1280,model.length,10);
        assertEquals(75,model.deck);assertEquals(225,model.towerTop);
        assertTrue(model.cableSide>11 && model.cableSide<16);
        // The real uprights are stacked parts. Each crossing lies in an otherwise
        // open panel, between the mapped horizontal members at 26, 52 and 75 m.
        for (double station : new double[]{0, model.length}) {
            var centre=model.sample((int)Math.floor(model.originX+station*model.ux),
                    (int)Math.floor(model.originZ+station*model.uz),1);
            for (int crossing : new int[]{38,63}) {
                assertNotNull(centre.state(crossing,1));
                assertTrue(centre.state(crossing,1).is(RED_TERRACOTTA));
            }
            assertNull(centre.state(44,1));
        }
        assertEquals(model.identity(),bridges.spans((int)north[0],(int)north[1],16,bay).getFirst().identity());
        CityBridges fresh=new CityBridges(source);
        assertEquals(model.identity(),fresh.spans((int)north[0],(int)north[1],16,bay).getFirst().identity());
        for (int step : new int[]{1,2,4,8}) {
            double at=model.length*.31;
            double x=model.originX+at*model.ux+model.cableSide*model.uz;
            double z=model.originZ+at*model.uz-model.cableSide*model.ux;
            var slice=model.sample((int)Math.floor(x/step)*step,(int)Math.floor(z/step)*step,step);
            assertNotNull(slice);
            assertTrue(slice.state((int)model.cableAt(at),step).is(RED_TERRACOTTA));
        }
    }
}
