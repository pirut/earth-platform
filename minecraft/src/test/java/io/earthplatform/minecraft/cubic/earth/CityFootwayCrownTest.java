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
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityFootwayCrownTest {
    @BeforeAll static void bootstrap() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static class Ground implements CityPlan.Terrain {
        public int land(int x, int z) { return 64; }
        public int water(int x, int z) { return Integer.MIN_VALUE; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1; }
        public boolean detailedCities() { return true; }
        public boolean horizonCities() { return true; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
    }

    private static final RoadInfo WALK = new RoadInfo(0, false, false, 0, 0, 0, "footway", "", "", true);

    private static Road path(RoadInfo info) {
        return new Road(-16, 8.5, 32, 8.5, "path", false, false, false, 0, 0, 0, info);
    }

    private static CityPlan plan(Ground ground, Features features) {
        return CityPlan.build(0, 0, 1, ground, features, b -> new CityBuilding(b, 1234, ground));
    }

    private static CityPlan plan(Road... roads) {
        return plan(new Ground(), new Features(List.of(), List.of(roads)));
    }

    // Feed identical pre-existing states to the shared near/zoom stamp and both L0 inputs.
    private static FarColumn trees(boolean packet) {
        var out = new FarColumn();
        out.bottom = 4;
        var plains = EarthShorelineTest.biomes.getHolderOrThrow(Biomes.PLAINS);
        var oak = OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 2);
        var runs = List.of(new FarSurfacePacket.Run(6, oak),
                new FarSurfacePacket.Run(7, OAK_LOG.defaultBlockState()),
                new FarSurfacePacket.Run(8, oak.setValue(LeavesBlock.WATERLOGGED, true)),
                new FarSurfacePacket.Run(9, WATER.defaultBlockState()),
                new FarSurfacePacket.Run(10, SNOW.defaultBlockState()),
                new FarSurfacePacket.Run(11, CHEST.defaultBlockState()),
                new FarSurfacePacket.Run(12, STONE.defaultBlockState()),
                new FarSurfacePacket.Run(13, OAK_LEAVES.defaultBlockState()), // Decaying leaves tick.
                new FarSurfacePacket.Run(16, BIRCH_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 3)));
        out.packet = new FarSurfacePacket(0, 4, 16, out.drops, plains, Collections.nCopies(16, plains),
                Collections.nCopies(256, runs));
        if (!packet) {
            out.sections.addAll(out.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()));
            out.packet = null;
        }
        return out;
    }

    private static LevelChunkSection stamp(CityPlan plan) throws Exception {
        var section = trees(false).sections.getFirst();
        var method = CityEarthGenerator.class.getDeclaredMethod("stamp", LevelChunkSection.class, CityPlan.class, int.class);
        method.setAccessible(true);
        assertEquals(true, method.invoke(null, section, plan, 4));
        return section;
    }

    private static void assertWalk(LevelChunkSection section) {
        assertTrue(section.getBlockState(8, 0, 8).is(STONE_BRICKS));
        for (int y = 1; y <= 4; y++) assertTrue(section.getBlockState(8, y, 8).isAir());
        assertSame(OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 2), section.getBlockState(8, 5, 8));
        for (int y = 6; y <= 12; y++) assertTrue(section.getBlockState(8, y, 8).isAir(), "junk at +" + y);
        assertSame(BIRCH_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 3), section.getBlockState(8, 13, 8));
        assertTrue(section.getBlockState(8, 6, 3).is(OAK_LOG), "off the path");
    }

    @Test void nearAndZoomKeepOnlyDryHighLeavesAndStillExcludeRoots() throws Exception {
        var plan = plan(path(WALK));
        var cell = plan.cells[136];
        assertFalse(cell.keepsVegetation());
        assertEquals(64, cell.top());
        assertTrue(cell.state(69, 1).isAir());
        assertTrue(cell.state(104, 1).isAir());
        assertNull(cell.state(105, 1));
        assertWalk(stamp(plan));
        assertWalk(stamp(plan(path(new RoadInfo(0, false, false, 1, 4, 0, "pedestrian", "", "", false)))));
    }

    @SuppressWarnings("unchecked")
    @Test void denseAndMaterializedLevelZeroKeepTheSameCrown(@TempDir Path save) throws Exception {
        try (var tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), null, false, 16, 1, Duration.ofSeconds(1))) {
            var city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), tiles,
                    null, null, null, null, null, save, false, CityEarthGenerator.Style.URBAN_V5);
            var plans = CityEarthGenerator.class.getDeclaredField("plans");
            plans.setAccessible(true);
            ((RotatingCache<Long, CityPlan>) plans.get(city)).put(0L, plan(path(WALK)));
            var overlay = CityEarthGenerator.class.getDeclaredMethod("overlay", int.class, int.class, int.class, FarColumn.class);
            overlay.setAccessible(true);
            for (boolean packet : new boolean[]{false, true}) {
                var out = trees(packet);
                overlay.invoke(city, 0, 0, 0, out);
                assertNull(out.packet);
                assertWalk(out.sections.getFirst());
            }
        }
    }

    @Test void aMinorRoadSidewalkVetoesEvenWhenTheFootwayWinsInEitherOrder() throws Exception {
        var minor = new Road(-16, 5.5, 32, 5.5, "minor", false, false, false, 0, 0, 0,
                new RoadInfo(0, false, false, 2, 4, 0, "", "", "", true));
        for (var p : List.of(plan(minor, path(WALK)), plan(path(WALK), minor))) {
            var section = stamp(p);
            assertTrue(section.getBlockState(8, 0, 8).is(STONE_BRICKS));
            assertTrue(section.getBlockState(8, 5, 8).isAir());
            assertTrue(section.getBlockState(8, 5, 9).is(OAK_LEAVES), "just outside the sidewalk");
        }
    }

    @Test void ambiguousAndNonPedestrianRoutesVetoEvenAsLosingOverlaps() throws Exception {
        for (var info : Arrays.asList(null, new RoadInfo(0, false, false, 0, 0, 0, "", "", "", true),
                new RoadInfo(0, false, false, 0, 0, 0, "cycleway", "", "", true),
                new RoadInfo(0, false, false, 0, 0, 0, "footway", "driveway", "", true),
                new RoadInfo(1, false, false, 0, 0, 0, "footway", "", "", true),
                new RoadInfo(0, true, false, 0, 0, 0, "footway", "", "", true),
                new RoadInfo(0, false, true, 0, 0, 0, "footway", "", "", true),
                new RoadInfo(0, false, false, 2, 0, 0, "footway", "", "", true),
                new RoadInfo(0, false, false, -1, 0, 0, "footway", "", "", true),
                new RoadInfo(0, false, false, 0, 0, 5, "footway", "", "", true),
                new RoadInfo(0, false, false, 0, 4.1, 0, "footway", "", "", true),
                new RoadInfo(0, false, false, 0, -1, 0, "footway", "", "", true),
                new RoadInfo(0, false, false, 0, Double.NaN, 0, "footway", "", "", true))) {
            assertTrue(stamp(plan(path(WALK), path(info))).getBlockState(8, 5, 8).isAir(), String.valueOf(info));
        }
        for (var road : List.of(new Road(-16, 8.5, 32, 8.5, "track", false, false, false, 0, 0, 0, WALK),
                new Road(-16, 8.5, 32, 8.5, "path", true, false, false, 0, 0, 0, WALK),
                new Road(-16, 8.5, 32, 8.5, "path", false, false, true, 0, 0, 0, WALK),
                new Road(-16, 8.5, 32, 8.5, "path", false, false, false, -1, 0, 0, WALK),
                new Road(-16, 8.5, 32, 8.5, "path", false, true, false, 0, 0, 0, WALK),
                new Road(-16, 8.5, 32, 8.5, "path", false, false, false, 1, 0, 0, WALK))) {
            assertTrue(stamp(plan(path(WALK), road)).getBlockState(8, 15, 8).isAir(), road.toString());
        }
    }

    @Test void reclaimedWaterAndItsSpillStillClear() throws Exception {
        var ditch = new Ground() {
            public int land(int x, int z) { return x == 8 ? 60 : 64; }
            public int water(int x, int z) { return x == 8 ? 65 : Integer.MIN_VALUE; }
        };
        var features = new Features(List.of(), List.of(path(WALK)));
        var layout = plan(ditch, features);
        var survey = CityGround.survey(0, 0, 1, ditch, features);
        assertNotNull(survey.fix(136));
        assertNotNull(survey.spill(137));
        var section = stamp(layout);
        assertTrue(section.getBlockState(8, 15, 8).isAir());
        assertTrue(section.getBlockState(9, 15, 8).isAir());
        assertTrue(section.getBlockState(10, 15, 8).is(BIRCH_LEAVES));
    }

    @Test void coarserPlansClearEvenWellTaggedFootways() {
        var ground = new Ground();
        for (int step : new int[]{2, 4, 8}) {
            double z = 2 * step + (step >> 1) + .5;
            var path = new Road(-16, z, 160, z, "path", false, false, false, 0, 0, 0, WALK);
            var layout = CityPlan.build(0, 0, step, ground, new Features(List.of(), List.of(path)),
                    b -> new CityBuilding(b, 1234, ground));
            var cell = layout.cells[2 * 16];
            assertEquals(Integer.MAX_VALUE, cell.crownClearanceY());
            assertTrue(cell.state(80, step).isAir());
        }
    }

    @Test void olderStyleCulledBuildingAndHardShoreStillClear() throws Exception {
        var paths = List.of(path(WALK));
        Ground old = new Ground() { public boolean overtureCities() { return false; } };
        assertTrue(stamp(plan(old, new Features(List.of(), paths))).getBlockState(8, 5, 8).isAir());
        var lot = new Building(1, List.of(new double[]{4,4,12,4,12,12,4,12}), 4, 0, "beige");
        var low = new Ground() { public int land(int x, int z) { return 40; } };
        var culled = CityPlan.build(0, 0, 1, new Ground(), new Features(List.of(lot), paths),
                b -> new CityBuilding(b, 1234, low));
        var section = stamp(culled);
        assertTrue(section.getBlockState(8, 0, 8).is(STONE_BRICKS));
        assertTrue(section.getBlockState(8, 5, 8).isAir());
        int[] flags = new int[16*16];
        flags[136] = CityWaterfront.PIER;
        flags[137] = CityWaterfront.GRASS;
        var shore = plan(new Ground(), new Features(List.of(), paths, CityWaterfront.raster(0, 0, 16, flags)));
        section = stamp(shore);
        assertTrue(section.getBlockState(8, 5, 8).isAir());
        assertTrue(section.getBlockState(9, 5, 8).is(OAK_LEAVES));
    }
}
