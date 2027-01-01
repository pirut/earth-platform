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
            else if (!c.overWater() && c.skin(step) != Integer.MIN_VALUE)
                out.drops[i] = (short) ((step - 1 - Math.floorMod(c.skin(step), step)) * Far.DROP_UNIT);
            for (int row = Math.max(0, (layout.lowest - base) >> level);
                 row <= Math.min(last, high + (layout.clearance >> level)); row++) {
                int y = c.sampled(base + row * step, step);
                BlockState state = c.state(y, step, CitySampling.FAR);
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

    /** What a far column over level ground shows with a plan laid on it, from the bottom up, as a packet or as sections. */
    static BlockState[][] shown(int level, CityPlan plan, int ground, boolean packed) throws Exception {
        FarColumn out = column(level, 0, 96, ground, -1000, false, false);
        if (packed) assertTrue(CityFarOverlay.apply(level, plan, out));
        else {
            out.sections.addAll(out.packet.materialize(SurfacePacketFixtures.biomes().asHolderIdMap()));
            out.packet = null;
            if (plan != CityPlan.EMPTY) CityEarthGenerator.overlaySections(level, plan, out, SurfacePacketFixtures.biomes());
        }
        BlockState[][] shown = new BlockState[256][96];
        for (int i = 0; i < 256; i++) for (int y = 0; y < 96; y++) {
            if (packed) shown[i][y] = y < out.packet.height() ? out.packet.block(i & 15, y, i >> 4) : Blocks.AIR.defaultBlockState();
            else {
                var section = y >> 4 < out.sections.size() ? out.sections.get(y >> 4) : null;
                shown[i][y] = section == null ? Blocks.AIR.defaultBlockState() : section.getBlockState(i & 15, y & 15, i >> 4);
            }
        }
        return shown;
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
        assertNull(p.cells[0].state(71, 2, CitySampling.FAR), "the raised part keeps its underpass");
        assertTrue(p.cells[13 * 16].state(71, 2, CitySampling.FAR).isAir(), "air above the road clears canopy");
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

    /** A harbour dredged to seven blocks is that deep from afar at every level, whatever the terrain under it had, in runs and in sections. */
    @Test void waterUnderACityIsAsDeepAsTheCityMadeIt() throws Exception {
        int sea = EarthGenerator.SEA;
        for (int shallow : new int[] {1, 2, 4, -3}) for (int level = 1; level <= 3; level++) {
            class Harbour extends Terrain implements CityShore.Urban {
                Harbour() { super(sea - shallow, shallow > 0 ? sea : -1000); }
                public boolean detailedCities() { return true; }
                public boolean warmCoast(int x, int z) { return false; }
                public boolean builtUp(int x, int z) { return true; }
            }
            var t = new Harbour();
            // Sea to the east, and a town on land to the west.
            int step = 1 << level, shore = 8 * step;
            int[] flags = new int[640 * 640];
            for (int i = 0; i < flags.length; i++) flags[i] = i % 640 - 256 >= shore ? CityWaterfront.OCEAN : 0;
            var map = CityWaterfront.raster(-256, -256, 640, flags);
            var road = new CitySource.Road(-256, 8.5, 384, 8.5, "secondary", false, false, false, 0, 0, 0);
            var p = CityPlan.build(0, 0, step, t, new CitySource.Features(List.of(), List.of(road), map), f -> new CityBuilding(f, 1234, t));
            var runs = column(level, Math.floorDiv(sea - 40, 16 * step), 96, sea - shallow, shallow > 0 ? sea : -1000, false, false);
            byte[] terrain = null;
            if (shallow > 0) java.util.Arrays.fill(terrain = new byte[256], (byte) shallow);
            runs.depths = terrain == null ? null : terrain.clone();
            FarColumn sections = dense(level, p, runs);
            assertTrue(CityFarOverlay.apply(level, p, runs));
            sections.depths = terrain == null ? null : terrain.clone();
            CityFarOverlay.depths(level, p, sections, (cell, row) -> {
                LevelChunkSection section = row >> 4 < sections.sections.size() ? sections.sections.get(row >> 4) : null;
                return section != null && section.getBlockState(cell & 15, row & 15, cell >> 4).is(Blocks.WATER);
            });
            assertArrayEquals(sections.depths, runs.depths);
            int dredged = 0, dry = 0;
            for (int i = 0; i < 256; i++) {
                var cell = p.cells[i];
                String where = "level " + level + ", terrain " + shallow + " deep, cell " + i;
                if (cell == null) { assertEquals(terrain == null ? 0 : shallow, runs.depths[i], where); continue; }
                if (cell.mappedWater() == Integer.MIN_VALUE) {
                    if (cell.overWater()) continue;
                    assertEquals(0, runs.depths[i], where);
                    dry++;
                    continue;
                }
                // The bed as the city's own blocks have it.
                int bed = sea;
                while (!cell.state(bed, 1, CitySampling.FAR).getFluidState().isEmpty()) bed--;
                assertEquals(sea - bed, runs.depths[i], where);
                if (sea - bed > Math.max(shallow, 0)) dredged++;
            }
            assertTrue(dredged > 60, dredged + " dredged at level " + level + ", terrain " + shallow);
            if (shallow < 0) assertTrue(dry > 0);
        }
    }

    private static void unchangedFailure(int level, CityPlan plan, FarColumn column) {
        var original = column.packet; int bottom = column.bottom; var drops = column.drops.clone();
        assertFalse(CityFarOverlay.apply(level, plan, column));
        assertSame(original, column.packet); assertEquals(bottom, column.bottom);
        assertArrayEquals(drops, column.drops); assertTrue(column.sections.isEmpty());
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
}
