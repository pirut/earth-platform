package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CitySpireTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private record Town(int version, CityTowers towers) implements CityPlan.Terrain {
        public int land(int x, int z) { return x == 6 && z == 6 ? 64 : 60; }
        public int water(int x, int z) { return -100; }
        public double latitude(int x, int z) { return 42; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return version >= 2; }
        public boolean horizonCities() { return version >= 3; }
        public boolean urbanCities() { return version >= 4; }
        public boolean overtureCities() { return version >= 5; }
        public CityTowers.Member tower(Building b) { return towers.member(b); }
    }

    private static double[] box(double x, double z, double w, double d) {
        double l = x - w/2, r = x + w/2, n = z - d/2, s = z + d/2;
        return new double[]{l,n, r,n, r,s, l,s};
    }

    private static Building part(double[]... rings) {
        return new Building(1, List.of(rings), 137, 0, "white");
    }

    private record Cell(int x, int z) {}
    private record Tip(int y, Block material) {}

    // The host supplies the datum through the tower lookup. Only rasterize the part under test.
    private static Map<Cell, Tip> draw(Building part, int version, int step, boolean hosted) {
        var host = new Building(2, List.of(box(6, 6, 48, 48)), 110, 0, "black");
        var map = hosted ? List.of(host, part) : List.of(part);
        var town = new Town(version, new CityTowers((x, z, width) -> map, version == 5));
        if (hosted && town.urbanCities()) assertEquals(CityTowers.Role.SPIRE, town.tower(part).role());
        var building = new CityBuilding(part, 1, town);
        var features = new Features(List.of(part), List.of());
        Map<Cell, Tip> tips = new HashMap<>();
        int span = 16 * step;
        for (int z = -span; z <= 0; z += span) for (int x = -span; x <= 0; x += span) {
            var plan = CityPlan.build(x, z, step, town, features, f -> building);
            for (int i = 0; i < 256; i++) {
                var c = plan.cells[i];
                if (c == null) continue;
                tips.put(new Cell(x + (i % 16)*step, z + (i / 16)*step),
                        new Tip(c.top(), c.state(c.top(), step).getBlock()));
            }
        }
        return tips;
    }

    @Test void aSingleCellOwnsTheTipOnEitherSideOfEachSeamAndAtTheCorner() {
        for (int step : new int[]{2, 4, 8}) {
            for (double x : new double[]{-.25, 0, .25}) for (double z : new double[]{-.25, 0, .25}) {
                var mast = part(box(x, z, 3, 3));
                var owner = new Cell(x < 0 ? -step : 0, z < 0 ? -step : 0);
                assertEquals(Map.of(owner, new Tip(201, Blocks.WHITE_CONCRETE)), draw(mast, 5, step, true),
                        "step " + step + " at " + x + ", " + z);
            }
        }
    }

    @Test void aSubBlockMastSurvivesBetweenGridSamplesInNegativeCoordinates() {
        var needle = part(box(-8, -8.0625, .25, .25));
        for (int step : new int[]{1, 2, 4, 8}) {
            var owner = new Cell(-8, -8 - step);
            assertEquals(Map.of(owner, new Tip(201, Blocks.WHITE_CONCRETE)), draw(needle, 5, step, true));
        }
    }

    @Test void aWideMastNarrowsOnlyOnceTheGridIsCoarseEnough() {
        var mast = part(box(0, 0, 4.75, 4.5));
        for (int step : new int[]{1, 2}) {
            var tips = draw(mast, 5, step, true);
            assertEquals(step == 1 ? 16 : 4, tips.size());
            assertEquals(draw(mast, 4, step, true), tips);
        }
        for (int step : new int[]{4, 8}) {
            assertEquals(Map.of(new Cell(0, 0), new Tip(201, Blocks.WHITE_CONCRETE)), draw(mast, 5, step, true));
        }
    }

    @Test void olderStylesAndStandaloneThinTowersKeepTheirCoverage() {
        var part = part(box(.5, .5, 4.5, 4.5));
        for (int version = 1; version <= 4; version++) assertEquals(4, draw(part, version, 4, true).size());
        assertEquals(4, draw(part, 5, 4, false).size());
    }

    @Test void aHoleOrConcavityAtTheCentreRetainsTheOriginalSamples() {
        var hollow = part(box(0, 0, 4, 4), box(0, 0, 2, 2));
        var elbow = part(new double[]{-2,-2, 2,-2, 2,-1, -1,-1, -1,2, -2,2});
        for (var mast : List.of(hollow, elbow)) {
            var old = draw(mast, 4, 4, true);
            assertTrue(old.size() > 1);
            assertEquals(old, draw(mast, 5, 4, true));
        }
    }

    @Test void longSpiresKeepTheirFullRun() {
        var diagonal = part(new double[]{-10,-9, -9,-10, 10,9, 9,10});
        for (var blade : List.of(part(box(0, 0, 28, 1)), part(box(0, 0, 1, 28)), diagonal)) {
            for (int step : new int[]{2, 4, 8}) {
                var old = draw(blade, 4, step, true);
                assertTrue(old.size() >= 4);
                assertEquals(old, draw(blade, 5, step, true));
            }
        }
    }
}
