package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityGradeTrimTest {
    @BeforeAll static void bootstrap() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static class Channel implements CityPlan.Terrain {
        final int y;
        CityGradeTrim.Cache cache;
        @Override public CityGradeTrim.Cache gradeInputs() { return cache; }
        Channel(int y) { this.y = y; }
        @Override public int land(int x, int z) { return Math.abs(z) <= 5 ? y - 5 : x < 0 ? y : y + 2; }
        @Override public int water(int x, int z) { return Math.abs(z) <= 5 ? y - 1 : Integer.MIN_VALUE; }
        @Override public double latitude(int x, int z) { return 41; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean detailedCities() { return true; }
        @Override public boolean horizonCities() { return true; }
        @Override public boolean urbanCities() { return true; }
        @Override public boolean overtureCities() { return true; }
    }

    @Test void flatProfileAcrossTwoBlockMedianJump() {
        for (int y : new int[]{116, 70}) {
            var t = new Channel(y);
            var road = new Road(-64, .5, 64, .5, y == 116 ? "minor" : "secondary", false, false, false, 0, 0, 0);
            var f = new Features(List.of(), List.of(road));
            var profiles = new CityRoadProfiles(t);
            assertEquals(y, profiles.profile(road, -1.5, .5, f).y());
            assertEquals(y, profiles.profile(road, -.5, .5, f).y());
            assertEquals(y, profiles.profile(road, .5, .5, f).y());
            var left = CityPlan.build(-16, 0, 1, t, f, b -> fail());
            var right = CityPlan.build(0, 0, 1, t, f, b -> fail());
            assertEquals(y + 2, ordinary(-16, 0, t, f).cells[15].top());
            assertEquals(y, left.cells[14].top());
            assertEquals(y + 1, left.cells[15].top());
            assertEquals(y + 1, right.cells[0].top());
        }
    }

    private static Road road(String kind) {
        return new Road(-64, .5, 64, .5, kind, false, false, false, 0, 0, 0);
    }

    private static CityWaterfront map(IntBinaryOperator flags) {
        int[] cells = new int[96 * 96];
        for (int i = 0; i < cells.length; i++) cells[i] = flags.applyAsInt(i%96 - 48, i/96 - 48);
        return CityWaterfront.raster(-48, -48, 96, cells);
    }

    private static CityPlan ordinary(int x, int z, Channel t, Features f) {
        return CityPlan.layout(x, z, 1, t, f, b -> new CityBuilding(b, 42, t), -1, null);
    }

    private static CityPlan plan(int x, int z, Channel t, Features f) {
        return CityPlan.build(x, z, 1, t, f, b -> new CityBuilding(b, 42, t));
    }

    private static void same(CityPlan.Cell a, CityPlan.Cell b) {
        assertEquals(a == null, b == null);
        if (a == null) return;
        assertEquals(a.top(), b.top());
        assertEquals(a.open(), b.open());
        assertEquals(a.keepsVegetation(), b.keepsVegetation());
        assertEquals(a.mappedWater(), b.mappedWater());
        for (int y = 55; y <= 160; y++) assertSame(a.state(y, 1), b.state(y, 1));
    }

    @Test void treeProbesStopAtTheOrdinaryStageAndNeverTouchGradeInputs() {
        var t = new Channel(70) {
            final CityRoadProfiles profiles = new CityRoadProfiles(this);
            boolean probing;
            @Override public CityRoadProfiles roadProfiles() { return profiles; }
            @Override public CityGradeTrim.Cache gradeInputs() {
                assertFalse(probing);
                return super.gradeInputs();
            }
        };
        var f = new Features(List.of(), List.of(road("minor"), road("path")));
        t.cache = new CityGradeTrim.Cache((x, z) -> f);
        var before = ordinary(0, 0, t, f);
        var after = plan(0, 0, t, f);
        var input = new CityPlan.PlacementInput(0, 0, f);
        int moved = 0;
        t.probing = true;
        for (int i = 0; i < 256; i++) {
            var probe = CityPlan.placementCell(i%16, i/16, t, input, b -> fail());
            same(before.cells[i], probe);
            var cell = after.cells[i];
            assertEquals(probe == null, cell == null);
            if (cell == null) continue;
            assertEquals(probe.keepsVegetation(), cell.keepsVegetation());
            assertEquals(probe.open(), cell.open());
            if (probe.top() == cell.top()) same(cell, probe);
            else moved++;
        }
        assertTrue(moved > 0);
    }

    @Test void legacyCoarseAndDryLayoutsDoNoNeighborWork() {
        var f = new Features(List.of(), List.of(road("secondary")));
        for (int version = 1; version <= 5; version++) {
            int v = version;
            var t = new Channel(70) {
                public boolean detailedCities() { return v >= 2; }
                public boolean horizonCities() { return v >= 3; }
                public boolean urbanCities() { return v >= 4; }
                public boolean overtureCities() { return v == 5; }
                public CityGradeTrim.Cache gradeInputs() { return fail("unexpected grade inputs"); }
            };
            for (int step : new int[]{1, 2, 4, 8}) {
                if (step == 1 && v == 5) continue;
                var ordinary = CityPlan.layout(0, 0, step, t, f, b -> fail(), -1, null);
                var actual = CityPlan.build(0, 0, step, t, f, b -> fail());
                for (int i = 0; i < 256; i++) same(ordinary.cells[i], actual.cells[i]);
                if (v == 4 && step == 1) assertEquals(72, actual.cells[0].top());
            }
        }
        var dry = new Channel(70) {
            public int water(int x, int z) { return Integer.MIN_VALUE; }
            public CityGradeTrim.Cache gradeInputs() { return fail("dry chunk"); }
        };
        plan(0, 0, dry, f);
    }

    @Test void loweredStreetKeepsPaintSupportLampsAndOriginalClearance() {
        var t = new Channel(70);
        var street = new Road(-64, .5, 64, .5, "secondary", false, false, false, 0, 0, 0,
                new RoadInfo(0, false, false, 2, 6, 40, "", "", "US", true));
        var f = new Features(List.of(), List.of(street));
        var before = ordinary(0, -16, t, f);
        var after = plan(0, -16, t, f);
        int lamp = 12 * 16;
        assertEquals(77, before.cells[lamp].top());
        assertEquals(76, after.cells[lamp].top());
        assertFalse(after.cells[lamp].open());
        assertTrue(after.cells[lamp].state(75, 1).is(OCHRE_FROGLIGHT));
        assertEquals(76, after.highest);
        assertEquals(65, after.lowest);
        assertTrue(after.clearance >= 41);
        for (int p : new int[]{lamp, 15 * 16}) {
            var cell = after.cells[p];
            assertEquals(p != lamp, cell.open());
            for (int y = 65; y <= 71; y++) assertFalse(cell.state(y, 1).isAir());
            for (int y = 71; y <= cell.top(); y++) assertSame(before.cells[p].state(y+1, 1), cell.state(y, 1));
            int last = before.cells[p].top() + 40;
            assertTrue(cell.replaced(last));
            for (int y = cell.top()+1; y <= last; y++) assertTrue(cell.state(y, 1).isAir());
            assertNull(cell.state(last+1, 1));
        }
    }

    @Test void aCulledBuildingStillClearsTheCanopyAboveBareFill() {
        var t = new Channel(70) {
            public int land(int x, int z) { return super.land(x-2, z); }
        };
        var low = new Channel(35);
        var lot = new Building(4, List.of(new double[]{0,0, 4,0, 4,4, 0,4}), 6, 0, "");
        var f = new Features(List.of(lot), List.of(), map((x, z) -> CityWaterfront.PARKING));
        var plan = CityPlan.build(0, 0, 1, t, f, b -> new CityBuilding(b, 42, low));
        var cell = plan.cells[1];
        assertEquals(71, cell.top());
        assertTrue(cell.state(71, 1).is(ANDESITE));
        assertFalse(cell.keepsVegetation());
        assertTrue(cell.replaced(112));
        assertTrue(cell.state(112, 1).isAir());
        assertNull(cell.state(113, 1));
        assertTrue(plan.clearance >= 41);
    }

    @SuppressWarnings("unchecked")
    @Test void cleanupSpillDoesNotSetTheFloorOrActAsSurvivingWater(@TempDir Path save) throws Exception {
        var t = new Channel(70) {
            public int water(int x, int z) { return x == 0 && z == -1 ? 150 : super.water(x, z); }
        };
        var tower = new Building(5, List.of(new double[]{0,-5, 4,-5, 4,0, 0,0}), 120, 0, "");
        var f = new Features(List.of(tower), List.of(road("minor")));
        var foot = new Channel(70) {
            public int land(int x, int z) { return 70; }
            public int water(int x, int z) { return Integer.MIN_VALUE; }
        };
        var b = new CityBuilding(tower, 42, foot);
        var plan = CityPlan.build(0, 0, 1, t, f, feature -> b);
        var cell = plan.cells[0];
        assertEquals(71, cell.top());
        assertTrue(plan.clearance >= 80);
        assertTrue(cell.replaced(151));
        assertTrue(cell.state(151, 1).isAir());
        assertNull(cell.state(152, 1));
        var north = CityPlan.layout(0, -16, 1, t, f, feature -> b, -1, null);
        var data = new CityGradeTrim.Input(0, -16, north, t);
        assertEquals(70, data.height[240], "the base, even when a tower covers reclaimed water");
        assertEquals(Integer.MIN_VALUE, data.water[240]);
        assertEquals(CityGradeTrim.BOUNDARY, data.kind[240]);

        // Start all three stamping paths with the same water from Y=64 through 159.
        var biomes = EarthShorelineTest.biomes;
        var plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        try (var tiles = new TerrariumTileSource(save.toUri(), null, false, 16, 1, Duration.ofSeconds(1))) {
            var city = new CityEarthGenerator(42, biomes, EarthSettings.at(0, 0), tiles, null, null,
                    null, null, null, save, false, CityEarthGenerator.Style.URBAN_V5);
            var plans = CityEarthGenerator.class.getDeclaredField("plans");
            plans.setAccessible(true);
            ((RotatingCache<Long, CityPlan>)plans.get(city)).put(0L, plan);
            var stamp = CityEarthGenerator.class.getDeclaredMethod("stamp", LevelChunkSection.class, CityPlan.class, int.class);
            var overlay = CityEarthGenerator.class.getDeclaredMethod("overlay", int.class, int.class, int.class, FarColumn.class);
            stamp.setAccessible(true);
            overlay.setAccessible(true);
            for (int mode = 0; mode < 3; mode++) {
                var out = new FarColumn();
                out.bottom = 4;
                var runs = List.of(new FarSurfacePacket.Run(96, WATER.defaultBlockState()));
                out.packet = new FarSurfacePacket(0, 4, 96, out.drops, plains, Collections.nCopies(16, plains),
                        Collections.nCopies(256, runs));
                if (mode != 2) {
                    out.sections.addAll(out.packet.materialize(biomes.asHolderIdMap()));
                    out.packet = null;
                }
                if (mode == 0) {
                    for (int i = 0; i < 6; i++) stamp.invoke(null, out.sections.get(i), plan, 4+i);
                } else {
                    overlay.invoke(city, 0, 0, 0, out);
                    assertNull(out.packet);
                    assertEquals(0, out.drops[0]);
                }
                for (int y = 65; y <= 152; y++) {
                    var block = out.sections.get((y >> 4)-4).getBlockState(0, y & 15, 0);
                    assertSame(y == 152 ? WATER.defaultBlockState() : cell.state(y, 1), block);
                }
            }
        }
    }

    @Test void originalLineAboveProfileAndProtectedSourcesGuardCuts() {
        for (int line : new int[]{71, 72, 73}) {
            var t = new Channel(70) {
                public int land(int x, int z) { return Math.abs(z) > 5 && x >= 0 ? 74 : super.land(x, z); }
                public int water(int x, int z) { return x == 1 && z == 1 ? line : super.water(x, z); }
            };
            for (boolean protectedWater : new boolean[]{false, true}) {
                var f = new Features(List.of(), List.of(road("minor")), map((x,z) ->
                        protectedWater && x == 1 && z == 1 ? CityWaterfront.WATERWAY : 0));
                var plan = plan(0, 0, t, f);
                var cell = plan.cells[17];
                if (protectedWater) {
                    assertNull(cell);
                    assertTrue(plan.cells[1].top() >= line);
                    var data = new CityGradeTrim.Input(0, 0, plan, t);
                    assertEquals(line, data.water[17]);
                    assertEquals(line, data.height[17]);
                } else {
                    assertEquals(line, cell.top());
                    assertTrue(cell.open());
                    assertEquals(Math.max(t.land(1, 1), t.water(1, 1)), cell.top());
                    for (int y = 65; y <= line; y++) assertFalse(cell.state(y, 1).isAir());
                    assertTrue(cell.state(line+1, 1).isAir());
                    assertTrue(cell.state(line+2, 1).isAir());
                }
            }
        }
    }

    @Test void clippedInputsUseTheirOwnScaleAndWinnersAcrossNegativeProfileSeams() {
        // A street that ends at the seam can only get its lower continuation from the west input.
        var left = new Road(-192, .5, -128, .5, "path", false, false, false, 0, 0, 0);
        var right = new Road(-128, .5, -64, .5, "path", false, false, false, 0, 0, 0);
        var full = new Features(List.of(), List.of(left, right));
        var t = new Channel(70) {
            public int land(int x, int z) { return super.land(x+128, z); }
            public double scale(int x, int z) { return x < -128 ? .7 : 1.35; }
            public Features surroundings(int x, int z, int width) { return full; }
        };
        var expected = plan(-128, 0, t, full);
        var west = new Features(List.of(), List.of(left));
        var east = new Features(List.of(), List.of(right));
        Set<String> reached = ConcurrentHashMap.newKeySet();
        t.cache = new CityGradeTrim.Cache((x, z) -> {
            assertTrue(reached.add(x + "," + z));
            return x < -128 ? west : east;
        });
        var clipped = plan(-128, 0, t, east);
        assertTrue(reached.contains("-144,0"));
        assertTrue(reached.size() <= 8);
        assertEquals(71, clipped.cells[0].top());
        for (int i = 0; i < 256; i++) same(expected.cells[i], clipped.cells[i]);
    }

    @Test void reversingOverlapsAndAddingThe513thHiddenSegmentDoNotChangeTheWinner() {
        var t = new Channel(70);
        var street = road("secondary");
        var cross = new Road(4.5, -32, 4.5, 32, "minor", false, false, false, 0, 0, 0);
        var expected = plan(0, 0, t, new Features(List.of(), List.of(street, cross)));
        for (int n : new int[]{512, 513}) {
            var roads = new java.util.ArrayList<Road>(Collections.nCopies(n, road("path")));
            roads.add(new Road(4.5, 32, 4.5, -32, "minor", false, false, false, 0, 0, 0));
            roads.add(new Road(64, .5, -64, .5, "secondary", false, false, false, 0, 0, 0));
            // Keep the solved source profile identical. Only the overlap fold sees the extra candidates.
            var crowded = new Channel(70) {
                public Features surroundings(int x, int z, int width) {
                    return new Features(List.of(), List.of(street, cross));
                }
            };
            var actual = plan(0, 0, crowded, new Features(List.of(), roads));
            for (int i = 0; i < 256; i++) same(expected.cells[i], actual.cells[i]);
        }
    }

    @Test void aFailedNeighborCanBeRetriedAndAdjacentBuildsNeverWaitForFinalPlans() throws Exception {
        var f = new Features(List.of(), List.of(road("minor")));
        var t = new Channel(70);
        AtomicBoolean missing = new AtomicBoolean(true);
        t.cache = new CityGradeTrim.Cache((x, z) -> {
            if (x == -16 && z == 0 && missing.getAndSet(false)) throw new MissingTerrainException("west");
            return f;
        });
        assertThrows(MissingTerrainException.class, () -> plan(0, 0, t, f));
        var right = plan(0, 0, t, f);
        var left = plan(-16, 0, t, f);
        assertEquals(71, right.cells[0].top());
        assertEquals(71, left.cells[15].top());
        var reverse = new Channel(70);
        reverse.cache = new CityGradeTrim.Cache((x, z) -> f);
        var first = plan(-16, 0, reverse, f);
        var second = plan(0, 0, reverse, f);
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 4; round++) {
                t.cache = new CityGradeTrim.Cache((x, z) -> f);
                var a = executor.submit(() -> plan(-16, 0, t, f));
                var b = executor.submit(() -> plan(0, 0, t, f));
                var west = a.get(10, TimeUnit.SECONDS);
                var east = b.get(10, TimeUnit.SECONDS);
                for (int i = 0; i < 256; i++) {
                    same(first.cells[i], left.cells[i]);
                    same(second.cells[i], right.cells[i]);
                    same(left.cells[i], west.cells[i]);
                    same(right.cells[i], east.cells[i]);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Test void onlyCompleteOrdinaryInputsAreCachedAndShed() throws Exception {
        var t = new Channel(70);
        var f = new Features(List.of(), List.of(road("minor")));
        t.cache = new CityGradeTrim.Cache((x, z) -> f);
        var field = CityGradeTrim.Cache.class.getDeclaredField("inputs");
        field.setAccessible(true);
        var cache = (RotatingCache<Long, CityGradeTrim.Input>)field.get(t.cache);
        CityPlan.placementCell(0, 0, t, f, b -> fail());
        assertEquals(0, cache.size());
        assertEquals(71, plan(0, 0, t, f).cells[0].top());
        var raw = cache.get(0L);
        assertEquals(72, raw.height[0]);
        assertTrue(cache.size() > 1 && cache.size() <= 9);
        for (long i = 10; i < 420; i++) cache.put(i, raw);
        int size = cache.size();
        t.cache.shed();
        assertTrue(cache.size() < size);
        assertEquals(71, plan(0, 0, t, f).cells[0].top());
    }

    @Test void dryRimWithRunoffStaysFixedEvenWhenItWasRaisedAboveTheWater() {
        var t = new Channel(70) {
            public int land(int x, int z) { return x < 1 ? 65 : x == 1 ? 70 : 74; }
            public int water(int x, int z) { return x < 1 ? 71 : Integer.MIN_VALUE; }
        };
        var lot = new Features(List.of(), List.of(), map((x, z) -> x == 1 ? 0 : CityWaterfront.PARKING));
        var rim = CityGround.survey(0, 0, 1, t, lot).fix(1);
        assertEquals(74, rim.grade());
        assertEquals(71, rim.water());
        var before = ordinary(0, 0, t, lot);
        var data = new CityGradeTrim.Input(0, 0, before, t);
        assertEquals(74, data.floor[1]);
        assertEquals(Integer.MIN_VALUE, data.water[1]);
        same(before.cells[1], plan(0, 0, t, lot).cells[1]);
    }

    @Test void reclaimedShoreUsesActualQuayHeightAndWaterWhereTheFixWasDiscarded() {
        int sea = EarthGenerator.SEA;
        var t = new Channel(sea) {
            public int land(int x, int z) { return sea - 1; }
            public int water(int x, int z) { return sea; }
        };
        var coast = map((x, z) -> x >= 8 ? CityWaterfront.OCEAN : CityWaterfront.PARKING);
        var f = new Features(List.of(), List.of(road("minor")), coast);
        var survey = CityGround.survey(0, 0, 1, t, f);
        var plan = ordinary(0, 0, t, f);
        var data = new CityGradeTrim.Input(0, 0, plan, t);
        for (int i : new int[]{8*16+6, 8*16+7}) {
            assertNotNull(survey.fix(i));
            assertEquals(sea+2, data.height[i]);
            assertEquals(sea, data.water[i]);
            assertEquals(CityGradeTrim.BOUNDARY, data.kind[i]);
            assertTrue(plan.cells[i].state(sea+2, 1).is(SMOOTH_SANDSTONE));
        }
        assertEquals(sea, data.height[8*16+8]);
        assertEquals(sea, data.water[8*16+8]);
        assertEquals(CityGradeTrim.STREET, data.kind[7]);
        assertEquals(data.height[7], data.floor[7]);
    }

    @Test void culvertsAndOverlappingDecksKeepTheirGroundOwnersAndHeights() {
        var ditch = new Channel(70) {
            public int land(int x, int z) { return x == 1 ? 68 : 71; }
            public int water(int x, int z) { return x == 1 ? 70 : Integer.MIN_VALUE; }
        };
        var f = new Features(List.of(), List.of(road("minor")),
                map((x, z) -> x == 1 ? CityWaterfront.WATERWAY : 0));
        var inputs = new CityGradeTrim.Input(0, 0, ordinary(0, 0, ditch, f), ditch);
        assertEquals(CityGradeTrim.STREET, inputs.kind[1]);
        assertEquals(70, inputs.water[1]);
        assertEquals(inputs.height[1], inputs.floor[1]);

        var t = new Channel(70);
        for (var upper : List.of(
                new Road(.5, -64, .5, 64, "primary", false, true, false, 2, 60, 60),
                new Road(-64, .5, 0, .5, "secondary", false, true, false, 1, 60, 0))) {
            var roads = new Features(List.of(), List.of(road("minor"), upper));
            var before = ordinary(0, 0, t, roads);
            var after = plan(0, 0, t, roads);
            var data = new CityGradeTrim.Input(0, 0, before, t);
            assertEquals(72, data.height[0]);
            assertEquals(72, data.floor[0]);
            assertEquals(CityGradeTrim.STREET, data.kind[0]);
            same(before.cells[0], after.cells[0]);
        }
    }
}
