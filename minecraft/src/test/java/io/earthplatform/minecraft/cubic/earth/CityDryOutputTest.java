package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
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
import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityDryOutputTest {
    @BeforeAll static void bootstrap() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static Road walk(double z) {
        return new Road(-96,z,96,z,"path",false,false,false,0,0,0,
                new RoadInfo(0,false,false,1,1,0,"footway","","",true));
    }

    @Test void fourBlockCutKeepsCrownThresholdAndLandingAndDoesNotExcavateTheLot() {
        Streets t = new Streets((x,z) -> z == 7 ? 70 : z == 6 && Math.abs(x-8) > 3 ? 79 : 75,
                walk(6.5),walk(7.5));
        var before = t.layout(0).cells[P-32];
        var plan = t.build(0);
        var c = plan.cells[P-32];
        assertEquals(79, before.top());
        assertEquals(75, c.top());
        assertFalse(c.open());
        assertEquals(83, c.crownClearanceY());
        assertTrue(plan.clearance >= 44);
        assertNull(c.state(73,1));
        assertTrue(c.state(74,1).is(STONE));
        assertTrue(c.state(75,1).is(STONE_BRICKS));
        for (int y = 76; y <= 119; y++) assertTrue(c.state(y,1).isAir());
        assertNull(c.state(120,1));
    }

    @Test void flatInteriorAndTreeProbesAvoidNeighbourLayouts() {
        Streets t = new Streets((x,z) -> 76, HIGH,LOW) {
            public Cache gradeInputs() { return fail("flat chunk"); }
        };
        assertEquals(76, t.build(0).cells[P].top());
        Streets hill = new Streets(HIGH,LOW) {
            public Cache gradeInputs() { return fail("tree probe"); }
        };
        var probe = CityPlan.placementCell(8,8,hill,hill.features,b -> fail());
        assertEquals(79, probe.top());
        assertFalse(probe.keepsVegetation());
    }

    @Test void vergeLampMovesWithThePavingAndClearsItsOldTop() {
        Road street = new Road(4.5,8.5,96,8.5,"secondary",false,false,false,0,0,0,
                new RoadInfo(0,false,false,2,5,40,"","","US",true));
        Road low = new Road(-2.5,-96,-2.5,96,"track",false,false,false,0,0,0);
        Streets t = new Streets((x,z) -> x >= 4 && z == 8 ? 79 : 77, street, low);
        var before = t.layout(0).cells[128];
        var after = t.build(0).cells[128];
        assertEquals(84, before.top());
        assertEquals(83, after.top());
        for (int y = 78; y <= 83; y++) assertSame(before.state(y+1,1), after.state(y,1));
        assertTrue(after.state(82,1).is(OCHRE_FROGLIGHT));
        assertTrue(after.state(84,1).isAir());
        assertTrue(after.state(124,1).isAir());
        assertNull(after.state(125,1));
    }

    // Isolate the post-finish vetoes on real winning streets. Some combinations
    // (e.g. a retained pier or a second deck under a lamp) are culled by finish.
    private static Object replace(CityPlan.Cell cell, String name, Object value) throws Exception {
        var f = CityPlan.Cell.class.getDeclaredField(name);
        f.setAccessible(true);
        Object old = f.get(cell);
        f.set(cell,value);
        return old;
    }

    private static byte eligibility(CityPlan.Cell cell) throws Exception {
        var method = CityPlan.Cell.class.getDeclaredMethod("dryEligibility", CityWaterfront.class, int.class, int.class);
        method.setAccessible(true);
        return (byte)method.invoke(cell,CityWaterfront.EMPTY,8,8);
    }

    private static void veto(CityPlan.Cell cell, String name, Object value) throws Exception {
        Object old = replace(cell,name,value);
        assertEquals(0,eligibility(cell),name);
        replace(cell,name,old);
    }

    @Test void postFinishExclusionsAndLowDeckBedsVetoBothDirections() throws Exception {
        Streets t = new Streets(HIGH,LOW);
        var lot = new Building(1,List.of(new double[]{5,5,12,5,12,12,5,12}),24,3,"");
        var part = new CityBuilding(lot,42,t).sample(8.5,8.5,1);
        var down = t.layout(0).cells[P];
        var up = new Streets((x,z) -> z == 8 ? 77 : 79, walk(8.5),walk(9.5)).layout(0).cells[P];
        replace(up,"ground",78);
        assertEquals(LOWER, eligibility(down));
        assertEquals(LIFT, eligibility(up));
        veto(up,"lamp",true);
        var column = CityShore.Column.class.getDeclaredConstructors()[0];
        column.setAccessible(true);
        for (var c : List.of(down,up)) {
            veto(c,"wet",true);
            veto(c,"fix",new CityGround.Fix(77,70,74,false,STONE));
            veto(c,"shore",column.newInstance(77,77,77,76,null,false,STONE));
            veto(c,"spill",new CityGround.Spill(77,79));
            veto(c,"pierTop",82);
            veto(c,"ruin",SANDSTONE);
            veto(c,"pyramid",part);
            veto(c,"parts",List.of(part));
            veto(c,"suspension",slice(90));
        }

        var crossing = new Streets(HIGH,LOW,bridge(-96,96,10.5,1)).layout(0).cells[P];
        var decks = (List<?>)replace(crossing,"decks",null);
        assertEquals(0, eligibility(crossing), "old fallback");
        Object deck = decks.getFirst();
        var constructor = deck.getClass().getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var street = deck.getClass().getDeclaredMethod("street");
        street.setAccessible(true);
        for (int bed : new int[]{77,82,83,84}) {
            Object retained = constructor.newInstance(street.invoke(deck),89,bed,false);
            replace(crossing,"decks",List.of(retained));
            assertEquals(bed >= 83 ? LOWER : 0, eligibility(crossing));
            replace(up,"decks",List.of(retained));
            assertEquals(bed >= 83 ? LIFT : 0, eligibility(up));
        }
    }

    @Test void crossingPaintSurvivesWithoutASecondPavementLayer() throws Exception {
        Streets t = new Streets(HIGH,LOW);
        CityPlan plan = t.layout(0);
        var c = plan.cells[P];
        replace(c,"crossing",true);
        assertTrue(c.state(79,1).is(WHITE_CONCRETE));
        var trim = CityPlan.class.getDeclaredMethod("trim",CityGradeTrim.class);
        trim.setAccessible(true);
        trim.invoke(plan, CityGradeTrim.solve(plan,0,0,t,t.features,b -> fail()));
        assertTrue(c.state(78,1).is(WHITE_CONCRETE));
        assertTrue(c.state(79,1).isAir());
    }

    private static CityBridges.Slice slice(int deck) throws Exception {
        var volume = Class.forName(CityBridges.class.getName()+"$Volume").getDeclaredConstructors()[0];
        volume.setAccessible(true);
        var slice = CityBridges.Slice.class.getDeclaredConstructors()[0];
        slice.setAccessible(true);
        return (CityBridges.Slice)slice.newInstance(List.of(volume.newInstance(78.,80.,STONE)),deck);
    }

    @Test void onlyASuspensionDeckOnTheAdjacentColumnHoldsTheCut() throws Exception {
        for (int deck : new int[]{Integer.MAX_VALUE,79}) {
            Streets t = new Streets(HIGH,LOW);
            CityPlan plan = t.layout(0);
            CityPlan.Cell neighbor = plan.cells[P-1] = new CityPlan.Cell();
            replace(neighbor,"suspension",slice(deck));
            var result = CityGradeTrim.solve(plan,0,0,t,t.features,b -> fail());
            assertEquals(deck == 79 ? 79 : 78, result.grade(P));
        }
    }

    @SuppressWarnings("unchecked")
    @Test void nearZoomLandingAndBothLevelZeroInputsUseTheFinalPaving(@TempDir Path save) throws Exception {
        var biomes = EarthShorelineTest.biomes;
        var plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        var t = new Streets((x,z) -> z == 6 ? 79 : z == 8 ? 78 : 77, HIGH, LOW);
        var plan = t.build(0);
        var c = plan.cells[P];
        assertEquals(78,c.top());
        assertFalse(c.open());
        try (var tiles = new TerrariumTileSource(save.toUri(), null, false, 16, 1, Duration.ofSeconds(1))) {
            var city = new CityEarthGenerator(42, biomes, EarthSettings.at(0,0), tiles, null, null,
                    null, null, null, save, false, CityEarthGenerator.Style.URBAN_V5);
            var plans = CityEarthGenerator.class.getDeclaredField("plans");
            plans.setAccessible(true);
            ((RotatingCache<Long, CityPlan>)plans.get(city)).put(0L, plan);
            assertEquals(78, city.zoomRayTopY(8,8));
            assertEquals(78, city.skyTopY(8,8));
            assertFalse(city.allowsLanding(8,8));
            var stamp = CityEarthGenerator.class.getDeclaredMethod("stamp", LevelChunkSection.class, CityPlan.class, int.class);
            var overlay = CityEarthGenerator.class.getDeclaredMethod("overlay", int.class, int.class, int.class, FarColumn.class);
            stamp.setAccessible(true);
            overlay.setAccessible(true);
            for (int mode = 0; mode < 3; mode++) {
                var out = new FarColumn();
                out.bottom = 4;
                var runs = List.of(new FarSurfacePacket.Run(64, COARSE_DIRT.defaultBlockState()));
                out.packet = new FarSurfacePacket(0,4,64,out.drops,plains,Collections.nCopies(16,plains),
                        Collections.nCopies(256,runs));
                if (mode != 2) {
                    out.sections.addAll(out.packet.materialize(biomes.asHolderIdMap()));
                    out.packet = null;
                }
                if (mode == 0) {
                    for (int i = 0; i < 4; i++) stamp.invoke(null,out.sections.get(i),plan,4+i);
                } else {
                    overlay.invoke(city,0,0,0,out);
                    assertNull(out.packet);
                }
                for (int y = 76; y <= 120; y++) {
                    var block = out.sections.get((y >> 4)-4).getBlockState(8,y & 15,8);
                    assertSame(y < 77 || y > 119 ? COARSE_DIRT.defaultBlockState() : c.state(y,1), block);
                }
            }
        }
    }
}
