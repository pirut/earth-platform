package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityPlanTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static class Plain implements CityPlan.Terrain {
        @Override public int land(int x, int z) { return 64; }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 45; }
        @Override public double scale(int x, int z) { return 1; }
    }

    private CityPlan plan(int x, Plain terrain, List<Building> buildings, Road... roads) {
        return CityPlan.build(x, 0, 1, terrain, new Features(buildings, List.of(roads)),
                f -> new CityBuilding(f, 1234, terrain));
    }

    @Test void ruinsFollowGradeAndLeaveTheCourtAndInteriorOpenAtEveryScale() {
        var shape = new CitySource.BuildingShape(9, false, true, new CitySource.Architecture(CitySource.Use.RUINS, 0, 0, 0));
        var lot = new Building(123, List.of(new double[]{0,0, 32,0, 32,24, 0,24},
                new double[]{12,8, 12,16, 20,16, 20,8}), 5, 0, "", null, shape);
        class Hill extends Plain {
            @Override public int land(int x, int z) { return 60 + Math.floorDiv(x, 3); }
            @Override public boolean urbanCities() { return true; }
            @Override public boolean overtureCities() { return true; }
            @Override public boolean detailedCities() { return true; }
        }
        Hill hill = new Hill();
        var b = new CityBuilding(lot, 37, hill);
        assertEquals(3, b.height);
        int[] sand = new int[32 * 32];
        java.util.Arrays.fill(sand, CityWaterfront.SAND);
        var dry = new Features(List.of(lot), List.of(), CityWaterfront.raster(0, 0, 32, sand));
        var plain = new Features(List.of(lot), List.of());
        int gaps = 0, walls = 0;
        for (int x = 0; x < 32; x++) {
            var wall = b.sample(x + .5, .5, 1);
            if (wall == null) { gaps++; continue; }
            walls++;
            assertFalse(wall.entry());
            int ground = hill.land(x, 0);
            var grey = CityPlan.placementCell(x, 0, hill, plain, f -> b);
            assertTrue(grey.state(grey.top(), 1).is(Blocks.STONE_BRICKS));
            for (int step : new int[]{1, 2, 4, 8}) {
                assertNull(b.sample(12.5, 10.5, step));
                assertNull(b.sample(6.5, 6.5, step));
                var cell = CityPlan.build(x - step / 2, -step / 2, step, hill, dry, f -> b).cells[0];
                assertEquals(ground + wall.roof() - wall.bottom(), cell.top());
                assertTrue(cell.top() > ground && cell.top() <= ground + 3);
                assertNull(cell.state(ground, step));
                for (int y = ground + 1; y <= cell.top(); y++)
                    assertTrue(cell.state(y, step).is(Blocks.SANDSTONE));
                assertTrue(cell.state(cell.top() + 1, step).isAir());
            }
        }
        assertTrue(gaps > 0 && walls > gaps);
        var surveyed = new CityBuilding(lot, 37, new Hill() {
            @Override public int surveyedHeight(Building f) { return 12; }
        });
        assertEquals(12, surveyed.height);
        assertNotNull(surveyed.sample(6.5, 6.5, 1));
    }

    @Test void v5HaloSuppliesContextWithoutResolvingItsTower() {
        Plain terrain = new Plain() {
            @Override public boolean urbanCities() { return true; }
            @Override public boolean overtureCities() { return true; }
        };
        var halo = new Building(8, List.of(new double[]{20,0, 40,0, 40,12, 20,12}), 42, 0, "");
        var features = new Features(List.of(halo), List.of());
        CityPlan.build(0, 0, 1, terrain, features, f -> fail("halo-only tower resolved"));
        CityPlan.placementCell(13, 3, terrain, features, f -> fail("tree probe resolved halo-only tower"));
        assertNotNull(plan(16, terrain, features.buildings()).cells[8]);
    }

    @Test void stoneDistrictKeepsTheRooflineAndMappedSetbacksUseOneFinish() {
        Plain temperate = new Plain() {
            @Override public int realm(int x,int z) { return Ecoregions.PALEARCTIC; }
        };
        var rings = List.of(new double[]{0,0,30,0,30,16,0,16});
        for (int id = 1; id <= 20; id++) {
            var block = new CityBuilding(new Building(id,rings,20,0,""), 1234, temperate);
            var centre = block.sample(15.5,8.5,1);
            assertTrue(centre.roof() <= 84);
            var roof = block.sample(8.5,6.5,1);
            assertTrue(roof.state(roof.roof(),1).is(Blocks.STONE_BRICKS));
            assertEquals(roof.state(roof.roof(),1), roof.state(roof.roof(),4));
        }
        var lower = new CityBuilding(new Building(1,rings,90,0,"beige"),1234,temperate);
        var upper = new CityBuilding(new Building(2,rings,210,90,"beige"),1234,temperate);
        for (int x=2; x<28; x++) {
            var a = lower.sample(x+.5,.5,1);
            var b = upper.sample(x+.5,.5,1);
            assertEquals(a.state(64+19,1),b.state(64+90+19,1));
        }
        assertNull(plan(0,temperate,List.of(new Building(2,rings,210,90,"beige"))).cells[0].state(100,1));
    }

    @Test void bridgeKeepsWaterAndGradesItsApproachesAcrossChunks() {
        Plain river = new Plain() {
            @Override public int land(int x, int z) { return x >= 12 && x < 36 ? 55 : 64; }
            @Override public int water(int x, int z) { return x >= 12 && x < 36 ? 64 : -100; }
        };
        Road bridge = new Road(0,8.5,48,8.5,"secondary",false,true,false,1,0,0);
        int previous = 64;
        for (int x = 0; x < 48; x += 16) {
            var p = plan(x,river,List.of(),bridge);
            for (int i=0; i<16; i++) {
                var c = p.cells[128+i];
                assertTrue(Math.abs(c.top() - previous) <= 1);
                assertEquals(x+i >= 12 && x+i < 36, c.overWater());
                assertFalse(c.state(c.top(),1).isAir());
                previous = c.top();
            }
            if (x == 16) {
                assertEquals(69, p.cells[128+6].top());
                assertNull(p.cells[128+6].state(64,1), "water below the deck should survive");
                assertTrue(p.cells[128+8].state(64,1).is(Blocks.STONE_BRICKS), "pier reaches the bed");
            }
        }
        Road untagged = new Road(0,8.5,48,8.5,"secondary",false,false,false,0,0,0);
        assertNull(plan(16,river,List.of(),untagged).cells[128+6]);
    }

    @Test void courtyardStaysOpenAndBuildingBeatsStreetInEitherOrder() {
        Building outer = new Building(1, List.of(new double[]{0,0,32,0,32,16,0,16},
                new double[]{10,4,10,12,22,12,22,4}), 30,0,"beige");
        Building upper = new Building(2,List.of(new double[]{0,0,7,0,7,16,0,16}),72,30,"beige");
        var road = new Road(0,8.5,32,8.5,"minor",false,false,false,0,0,0);
        var a = plan(0,new Plain(),List.of(outer,upper),road);
        var b = plan(0,new Plain(),List.of(upper,outer),road);
        assertFalse(a.cells[128].open());
        assertTrue(a.cells[128+15].open());
        assertTrue(a.cells[128+15].state(64,1).is(Blocks.GRAY_CONCRETE));
        assertTrue(a.highest >= 135);
        for (int i=0; i<256; i++) for (int y=64; y<=140; y++)
            assertEquals(a.cells[i] == null ? null : a.cells[i].state(y,1),
                    b.cells[i] == null ? null : b.cells[i].state(y,1));
    }

    @Test void distantCliffKeepsTheRoofInsideTheSectionBudget() {
        var out = new FarColumn();
        out.bottom = -22;
        for (int i = 0; i < 34; i++) out.sections.add(null);
        CityEarthGenerator.fitRoof(out, 1, 891);
        assertEquals(-22, out.bottom);
        assertEquals(34, out.sections.size());
        CityEarthGenerator.fitRoof(out, 0, 891);
        assertEquals(Far.MAX_SECTIONS-1, (891 >> 4) - out.bottom);
        assertEquals(12, out.bottom + out.sections.size());
    }

    @Test void narrowRaisedPartHasNoAtticBelowItsBase() {
        var rings = List.of(new double[]{0,0,30,0,30,16,0,16});
        for (int id=1; id<=16; id++) {
            var part = new CityBuilding(new Building(id,rings,14,12,""),1234,new Plain());
            var edge = part.sample(4.5,.5,1);
            assertEquals(78, edge.roof());
            assertTrue(edge.eave() >= edge.bottom());
        }
    }

    @Test void roadGradeFiltersIsolatedSteps() {
        Plain bump = new Plain() {
            @Override public int land(int x,int z) { return x==8 ? 65 : 64; }
        };
        var street = new Road(-16,8.5,32,8.5,"primary",false,false,false,0,0,0);
        var p = plan(0,bump,List.of(),street);
        for (int i=0; i<16; i++) assertEquals(64,p.cells[128+i].top());
    }

    @Test void junctionAndSlopedStreetKeepContinuousPaving() {
        var street = new Road(-16,8.5,32,8.5,"primary",false,false,false,0,0,0);
        var cross = new Road(8.5,-16,8.5,32,"minor",false,false,false,0,0,0);
        Plain slope = new Plain() {
            @Override public int land(int x,int z) { return 64 + x/6; }
        };
        var p = plan(0,slope,List.of(),street,cross);
        assertTrue(p.cells[128].state(64,1).is(Blocks.YELLOW_TERRACOTTA));
        assertTrue(p.cells[128+8].state(65,1).is(Blocks.GRAY_CONCRETE));
        for (int x=0; x<16; x++) {
            var c = p.cells[128+x];
            assertEquals(x >= 3 && x <= 13 ? 65 : 64+x/6, c.top());
            assertTrue(c.state(c.top()+1,1).isAir());
        }
    }
}
