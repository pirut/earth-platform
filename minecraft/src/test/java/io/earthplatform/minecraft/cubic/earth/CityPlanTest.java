package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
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
