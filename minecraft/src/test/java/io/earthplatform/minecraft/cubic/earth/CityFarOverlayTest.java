package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityFarOverlayTest {
    @BeforeAll static void bootstrap() { SurfacePacketFixtures.biomes(); }

    private static class Terrain implements CityPlan.Terrain {
        final int ground, water;
        Terrain(int ground, int water) { this.ground = ground; this.water = water; }
        public int land(int x, int z) { return ground; }
        public int water(int x, int z) { return water; }
        public double latitude(int x, int z) { return 45; }
        public double scale(int x, int z) { return 1; }
    }

    private static CityPlan plan(int level, Terrain terrain, List<CitySource.Building> buildings, CitySource.Road... roads) {
        return CityPlan.build(0, 0, 1 << level, terrain, new CitySource.Features(buildings, List.of(roads)),
                f -> new CityBuilding(f, 1234, terrain));
    }

    private static CitySource.Building building(int size, int height, int base) {
        return new CitySource.Building(42, List.of(new double[]{0,0,size,0,size,size,0,size}), height, base, "beige");
    }

    private static FarColumn column(int level, int bottom, int height, int ground, int water,
                                    boolean heterogeneous, boolean scaffold) {
        var registry = SurfacePacketFixtures.biomes();
        Holder<Biome> plains = registry.getHolderOrThrow(Biomes.PLAINS);
        Holder<Biome> desert = registry.getHolderOrThrow(Biomes.DESERT);
        List<Holder<Biome>> biomes = new ArrayList<>();
        for (int i = 0; i < 16; i++) biomes.add(heterogeneous && (i & 1) != 0 ? desert : plains);
        List<List<FarSurfacePacket.Run>> columns = new ArrayList<>();
        int base = bottom << (level + 4), step = 1 << level;
        int landEnd = Math.clamp(((ground - base) >> level) + 1, 0, height);
        int waterEnd = Math.clamp(((water - base) >> level) + 1, landEnd, height);
        for (int i = 0; i < 256; i++) {
            List<FarSurfacePacket.Run> runs = new ArrayList<>();
            if (scaffold && i == 255) runs.add(new FarSurfacePacket.Run(height, Blocks.STONE.defaultBlockState()));
            else {
                if (landEnd > 0) runs.add(new FarSurfacePacket.Run(landEnd, Blocks.STONE.defaultBlockState()));
                if (waterEnd > landEnd) runs.add(new FarSurfacePacket.Run(waterEnd, Blocks.WATER.defaultBlockState()));
                if (waterEnd < height) runs.add(new FarSurfacePacket.Run(height, Blocks.AIR.defaultBlockState()));
            }
            columns.add(runs);
        }
        var out = new FarColumn(); out.bottom = bottom;
        for (int i = 0; i < 256; i++) out.drops[i] = (short) (i % 7);
        out.packet = new FarSurfacePacket(level, bottom, height, out.drops, plains, biomes, columns);
        return out;
    }

    /** Independent copy of CityEarthGenerator's dense overlay, including allocation/biome rules. */
    private static FarColumn dense(int level, CityPlan layout, FarColumn input) {
        var ids = SurfacePacketFixtures.biomes().asHolderIdMap();
        var out = new FarColumn(); out.bottom = input.bottom;
        System.arraycopy(input.drops, 0, out.drops, 0, 256);
        out.sections.addAll(input.packet.materialize(ids));
        Holder<Biome> biome = null;
        for (var s : out.sections) if (s != null) { biome = s.getNoiseBiome(0, 0, 0); break; }
        if (biome == null) biome = SurfacePacketFixtures.biomes().getHolderOrThrow(Biomes.PLAINS);
        CityEarthGenerator.fitRoof(out, level, layout.highest);
        int step = 1 << level, base = out.bottom << (level + 4);
        int last = Math.min(Far.MAX_SECTIONS * 16 - 1, (layout.highest + layout.clearance - base) >> level);
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell c = layout.cells[i];
            if (c == null) continue;
            int roof = c.top(), high = (roof - base) >> level;
            if (high < 0) continue;
            int water = c.mappedWater();
            if (water != Integer.MIN_VALUE)
                out.drops[i] = (short) Math.round((step - Math.floorMod(water, step) - Far.WATER_SURFACE) * Far.DROP_UNIT);
            else if (!c.overWater())
                out.drops[i] = (short) ((step - 1 - Math.floorMod(roof, step)) * Far.DROP_UNIT);
            for (int row = Math.max(0, (layout.lowest - base) >> level);
                 row <= Math.min(last, high + (layout.clearance >> level)); row++) {
                int y = row == high ? roof : base + row * step + (step >> 1);
                BlockState state = c.state(y, step);
                if (state == null) continue;
                int sy = row >> 4;
                LevelChunkSection section = sy < out.sections.size() ? out.sections.get(sy) : null;
                if (section == null) {
                    if (state.isAir()) continue;
                    while (out.sections.size() <= sy) out.sections.add(null);
                    section = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY,
                            Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES),
                            new PalettedContainer<>(ids, biome, PalettedContainer.Strategy.SECTION_BIOMES));
                    out.sections.set(sy, section);
                }
                section.setBlockState(i & 15, row & 15, i >> 4, state, false);
            }
        }
        for (var s : out.sections) if (s != null) s.recalcBlockCounts();
        return out;
    }

    private static void parity(int level, CityPlan plan, FarColumn compact) throws Exception {
        assertNotSame(CityPlan.EMPTY, plan);
        FarColumn expected = dense(level, plan, compact);
        assertTrue(CityFarOverlay.apply(level, plan, compact));
        assertTrue(compact.sections.isEmpty());
        assertEquals(expected.bottom, compact.bottom);
        assertEquals(compact.bottom, compact.packet.bottom());
        assertEquals(expected.sections.size() * 16, compact.packet.height());
        assertArrayEquals(expected.drops, compact.drops);
        var ids = SurfacePacketFixtures.biomes().asHolderIdMap();
        var decoded = FarSurfacePacket.decode(compact.packet.encode(ids), ids);
        var sections = decoded.materialize(ids);
        for (int i = 0; i < 256; i++) assertEquals(compact.drops[i], decoded.drop(i));
        for (int sy = 0; sy < expected.sections.size(); sy++) {
            var a = expected.sections.get(sy); var b = sections.get(sy);
            assertEquals(a == null || a.hasOnlyAir(), b == null || b.hasOnlyAir());
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                assertSame(a == null ? Blocks.AIR.defaultBlockState() : a.getBlockState(x,y,z),
                        decoded.block(x, sy * 16 + y, z), "voxel " + x + "," + (sy * 16 + y) + "," + z);
            if (a != null && !a.hasOnlyAir())
                for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++)
                    assertSame(a.getBiomes().get(x,y,z), b.getBiomes().get(x,y,z));
        }
    }

    @Test void dryBuildingsRoadsAndRaisedUnderpassesMatchAtEveryFineFarLevel() throws Exception {
        for (int level = 1; level <= 3; level++) {
            var t = new Terrain(65, -1000);
            var road = new CitySource.Road(-16, 10.5, 160, 10.5, "primary", false, false, false, 0, 0, 0);
            parity(level, plan(level, t, List.of(building(22, 57, 0)), road), column(level, 0, 96, 65, -1000, false, false));
            parity(level, plan(level, t, List.of(building(22, 57, 20))), column(level, 0, 96, 65, -1000, false, false));
        }
    }

    @Test void openFrameMatchesDenseSamplesAcrossWaterAndNegativeHeights() throws Exception {
        var details = new io.earthplatform.geography.globe.BuildingDetails("tower", "", false,
                "bridge_structure", "transportation", 110, 0, "", "", "", "", "", 0, List.of());
        var tower = new CitySource.Building(1, List.of(new double[]{-.3,6.2,33.1,6.2,33.1,10.8,-.3,10.8}),
                110, 0, "", null, new CitySource.BuildingShape(7, false, true, null, details));
        var bridge = new CitySource.Road(17,-100,17,200,"primary",false,true,false,3,100,100);
        int[] flags = new int[128*128];
        java.util.Arrays.fill(flags, CityWaterfront.WATERWAY);
        var f = new CitySource.Features(List.of(tower), List.of(bridge), CityWaterfront.raster(0,0,128,flags));
        for (int level = 1; level <= 3; level++) {
            var t = new Terrain(-29, -17) {
                public boolean detailedCities() { return true; }
                public boolean horizonCities() { return true; }
                public boolean urbanCities() { return true; }
                public boolean overtureCities() { return true; }
            };
            int step = 1 << level;
            var p = CityPlan.build(0,0,step,t,f,b -> new CityBuilding(b,1,t));
            var foot = p.cells[16*(8/step)];
            assertEquals(93,foot.top());
            assertTrue(foot.state(-16,step).is(Blocks.STONE_BRICKS));
            parity(level, p, column(level, -1, 96, -29, -17, false, false));
        }
    }

    @Test void wetBridgeLeavesWaterAndItsDropsUnderTheDeck() throws Exception {
        for (int level = 1; level <= 3; level++) {
            var t = new Terrain(55, 65);
            var bridge = new CitySource.Road(-64, 10.5, 256, 10.5, "secondary", false, true, false, 1, 100, 100);
            parity(level, plan(level, t, List.of(), bridge), column(level, 0, 96, 55, 65, false, false));
        }
    }

    @Test void nullSamplesKeepTerrainAndAirSamplesRemoveCanopy() throws Exception {
        var t = new Terrain(65, -1000);
        var road = new CitySource.Road(-16, 26.5, 64, 26.5, "primary", false, false, false, 0, 0, 0);
        var p = plan(1, t, List.of(building(22, 57, 20)), road);
        var compact = column(1, 0, 96, 65, -1000, false, false);
        var biome = compact.packet.biome(0, 0);
        var runs = List.of(new FarSurfacePacket.Run(33, Blocks.STONE.defaultBlockState()),
                new FarSurfacePacket.Run(40, Blocks.OAK_LEAVES.defaultBlockState()),
                new FarSurfacePacket.Run(44, Blocks.AIR.defaultBlockState()),
                new FarSurfacePacket.Run(46, Blocks.OAK_LEAVES.defaultBlockState()),
                new FarSurfacePacket.Run(80, Blocks.CAVE_AIR.defaultBlockState()),
                new FarSurfacePacket.Run(96, Blocks.AIR.defaultBlockState()));
        compact.packet = new FarSurfacePacket(1, 0, 96, compact.drops, biome,
                Collections.nCopies(16, biome), Collections.nCopies(256, runs));
        assertNull(p.cells[0].state(71, 2), "the raised part keeps its underpass");
        assertTrue(p.cells[13 * 16].state(71, 2).isAir(), "air above the road clears canopy");
        parity(1, p, compact);
    }

    @Test void heterogeneousExistingBiomesAndNewUniformSectionsMatch() throws Exception {
        var t = new Terrain(65, -1000);
        var p = plan(1, t, List.of(building(20, 110, 0)));
        parity(1, p, column(1, 0, 128, 65, -1000, true, true));
        parity(1, p, column(1, 0, 48, 65, -1000, false, false));
        var unsupported = column(1, 0, 48, 65, -1000, true, false);
        unchangedFailure(1, p, unsupported);
    }

    @Test void roofBudgetClipsTheBottomAndKeepsRoofSamplingAndDrops() throws Exception {
        var t = new Terrain(65, -1000);
        var p = plan(1, t, List.of(building(24, 111, 0)));
        var compact = column(1, -64, 1024, 65, -1000, false, false);
        parity(1, p, compact);
        assertTrue(compact.bottom > -64);
    }

    @Test void mappedWaterDropsMatchTheCorrectedShore() throws Exception {
        int sea = EarthGenerator.SEA;
        class Coast extends Terrain implements CityShore.Urban {
            Coast() { super(sea + 3, -1000); }
            public boolean detailedCities() { return true; }
            public boolean warmCoast(int x, int z) { return false; }
            public boolean builtUp(int x, int z) { return true; }
        }
        var t = new Coast();
        int[] flags = new int[384 * 384]; java.util.Arrays.fill(flags, CityWaterfront.OCEAN);
        var map = CityWaterfront.raster(-128, -128, 384, flags);
        var road = new CitySource.Road(-128, 8.5, 256, 8.5, "secondary", false, false, false, 0, 0, 0);
        var features = new CitySource.Features(List.of(), List.of(road), map);
        var p = CityPlan.build(0, 0, 2, t, features, f -> new CityBuilding(f, 1234, t));
        assertTrue(java.util.Arrays.stream(p.cells).anyMatch(c -> c != null && c.mappedWater() != Integer.MIN_VALUE));
        parity(1, p, column(1, Math.floorDiv(sea - 20, 32), 96, sea + 3, -1000, false, false));
    }

    private static void unchangedFailure(int level, CityPlan plan, FarColumn column) {
        var original = column.packet; int bottom = column.bottom; var drops = column.drops.clone();
        assertFalse(CityFarOverlay.apply(level, plan, column));
        assertSame(original, column.packet); assertEquals(bottom, column.bottom);
        assertArrayEquals(drops, column.drops); assertTrue(column.sections.isEmpty());
    }

    @Test void facetedShellAndRoofEquipmentMatchDenseAndRespectThePacketBudget() throws Exception {
        var map = new ArrayList<>(io.earthplatform.geography.globe.TowerFixture.parts(144,144,42,16,.25,"glass"));
        map.add(new CitySource.Building(8,List.of(new double[]{35,35,37,35,37,37,35,37}),255,212,"gray"));
        var t = CityTowerSkinTest.town(map,false,65,false);
        for (int level = 1; level <= 3; level++) {
            int step = 1 << level;
            int origin = level == 1 ? 32 : 0;
            var layout = CityTowerSkinTest.plan(t,map,origin,origin,step);
            assertEquals(320,layout.highest);
            parity(level,layout,column(level,0,64,65,-1000,false,false));
            // Keep the alternating terrain runs below the tower at every scale.
            var out = column(level,-2,64,65,-1000,false,false);
            var biome = out.packet.biome(0,0);
            List<FarSurfacePacket.Run> runs = new ArrayList<>();
            for (int i = 1; i < FarSurfacePacket.MAX_RUNS/256; i++)
                runs.add(new FarSurfacePacket.Run(i, (i%2 == 0 ? Blocks.DIRT : Blocks.STONE).defaultBlockState()));
            runs.add(new FarSurfacePacket.Run(64,Blocks.AIR.defaultBlockState()));
            out.packet = new FarSurfacePacket(level,-2,64,out.drops,biome,
                    Collections.nCopies(16,biome),Collections.nCopies(256,runs));
            unchangedFailure(level,layout,out);
        }
    }

    @Test void runBudgetAndMismatchedInputsLeaveTheOutputUntouched() {
        var t = new Terrain(140, -1000);
        var p = plan(1, t, List.of(building(3, 8, 0)));
        var out = column(1, 0, 64, 10, -1000, false, false);
        var biome = out.packet.biome(0, 0);
        List<FarSurfacePacket.Run> runs = new ArrayList<>();
        for (int i = 1; i < 32; i++) runs.add(new FarSurfacePacket.Run(i,
                (i % 2 == 0 ? Blocks.DIRT : Blocks.STONE).defaultBlockState()));
        runs.add(new FarSurfacePacket.Run(64, Blocks.AIR.defaultBlockState()));
        out.packet = new FarSurfacePacket(1, 0, 64, out.drops, biome, Collections.nCopies(16, biome), Collections.nCopies(256, runs));
        unchangedFailure(1, p, out);
        var mismatch = column(1, 0, 64, 10, -1000, false, false);
        mismatch.drops[0]++;
        unchangedFailure(1, p, mismatch);
        unchangedFailure(2, p, column(1, 0, 64, 10, -1000, false, false));
        var edited = column(1, 0, 64, 10, -1000, false, false);
        edited.packet = edited.packet.withEdits(0, 1, List.of(new FarSurfacePacket.Edit(0, 20, 0, Blocks.GLASS.defaultBlockState())));
        unchangedFailure(1, p, edited);
    }

    @Test void omittedPavedPathsClearStandingCanopyInBothOverlays() throws Exception {
        var t = new Terrain(65, Integer.MIN_VALUE) {
            public boolean detailedCities() { return true; }
            public boolean horizonCities() { return true; }
            public boolean urbanCities() { return true; }
        };
        for (int level = 1; level <= 3; level++) {
            int step = 1 << level;
            double z = 2 * step + (step >> 1) + .5;
            var road = new CitySource.Road(-16, z, 160, z, "path", false, false, false, 0, 0, 0);
            var p = plan(level, t, List.of(), road);
            var compact = column(level, 0, 96, 65, -1000, false, false);
            var biome = compact.packet.biome(0, 0);
            int base = (65 >> level) + 1, end = (98 >> level) + 1;
            var trees = List.of(new FarSurfacePacket.Run(base, Blocks.STONE.defaultBlockState()),
                    new FarSurfacePacket.Run(base + 1, Blocks.OAK_LOG.defaultBlockState()),
                    new FarSurfacePacket.Run(end, Blocks.OAK_LEAVES.defaultBlockState()),
                    new FarSurfacePacket.Run(96, Blocks.AIR.defaultBlockState()));
            compact.packet = new FarSurfacePacket(level, 0, 96, compact.drops, biome,
                    Collections.nCopies(16, biome), Collections.nCopies(256, trees));
            parity(level, p, compact);
            for (int x = 0; x < 16; x++) {
                assertFalse(compact.packet.block(x, base - 1, 2).isAir());
                for (int row = base; row < end; row++)
                    assertTrue(compact.packet.block(x, row, 2).isAir(), "path L" + level + " row " + row);
                assertTrue(compact.packet.block(x, end - 1, 3).is(Blocks.OAK_LEAVES));
            }
        }
    }
}
