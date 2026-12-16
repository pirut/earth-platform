package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.minecraft.world.level.biome.Biomes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityEarthGeneratorBoundsTest {
    private static final int STREET = 15 * 16 + 8;
    private static final int SPIKE = Integer.MAX_VALUE - 5;
    private static final short DROP = 37;
    private static TerrariumTileSource tiles;
    private static CityEarthGenerator city;

    @BeforeAll static void setup(@TempDir Path save) throws Exception {
        EarthShorelineTest.bootRegistries();
        tiles = new TerrariumTileSource(save.toUri(), null, false, 16, 1, Duration.ofSeconds(1));
        city = new CityEarthGenerator(42, EarthShorelineTest.biomes, EarthSettings.at(0, 0), tiles,
                null, null, null, null, null, save, false, CityEarthGenerator.Style.URBAN_V5);
    }

    @AfterAll static void close() throws Exception { if (tiles != null) tiles.close(); }

    // Isolate the output bounds from the grade solver with a flat road and a separate 64-block tower.
    private static CityPlan plan(int level, int street, int roof) {
        int step = 1 << level, origin = -16 * step;
        // Keep the first sample on the roof rim at every voxel size.
        int a = origin + (step >> 1), b = a + 6;
        var tower = new Building(42, List.of(new double[]{a,a, b,a, b,b, a,b}), 64, 0, "");
        double line = -step + (step >> 1) + .5;
        var road = new Road(origin - 16, line, 16, line, "primary", false, false, false, 0, 0, 0);
        var ground = new CityPlan.Terrain() {
            public int land(int x, int z) { return z < -8 * step ? roof - 64 : street; }
            public int water(int x, int z) { return Integer.MIN_VALUE; }
            public double latitude(int x, int z) { return 45; }
            public double scale(int x, int z) { return 1; }
        };
        var plan = CityPlan.build(origin, origin, step, ground, new Features(List.of(tower), List.of(road)),
                f -> new CityBuilding(f, 42, ground));
        assertEquals(roof, plan.cells[0].top());
        assertEquals(street, plan.cells[STREET].top());
        assertFalse(plan.cells[0].state(roof, step).isAir());
        assertFalse(plan.cells[STREET].state(street, step).isAir());
        return plan;
    }

    private static FarColumn column(int level, int bottom, boolean packet) {
        var out = new FarColumn();
        out.bottom = bottom;
        Arrays.fill(out.drops, DROP);
        var plains = EarthShorelineTest.biomes.getHolderOrThrow(Biomes.PLAINS);
        var runs = List.of(new FarSurfacePacket.Run(16, COARSE_DIRT.defaultBlockState()));
        out.packet = new FarSurfacePacket(level, bottom, 16, out.drops, plains,
                Collections.nCopies(16, plains), Collections.nCopies(256, runs));
        if (!packet) {
            out.sections.addAll(out.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()));
            out.packet = null;
        }
        return out;
    }

    private static void checkSurface(CityPlan plan, FarColumn out, int level, int i) {
        int y = plan.cells[i].top(), step = 1 << level;
        var section = out.sections.get((y >> (level + 4)) - out.bottom);
        assertSame(plan.cells[i].state(y, step), section.getBlockState(i & 15, (y >> level) & 15, i >> 4));
        assertEquals((step - 1 - Math.floorMod(y, step)) * Far.DROP_UNIT, out.drops[i]);
    }

    @Test void stampKeepsStreetsBelowAnExtremeRoofAndRejectsAliasedCubes() {
        for (int y : new int[]{70, -70, -1_500_000_007, 1_500_000_007}) {
            var plan = plan(0, y, SPIKE);
            int cy = y >> 4;
            var section = column(0, cy, false).sections.getFirst();
            assertFalse(CityEarthGenerator.stamp(section, plan, cy + (1 << 28)));
            assertFalse(CityEarthGenerator.stamp(section, plan, cy - (1 << 28)));
            assertTrue(CityEarthGenerator.stamp(section, plan, cy));
            assertSame(plan.cells[STREET].state(y, 1), section.getBlockState(8, y & 15, 15));
        }
    }

    @Test void denseAndPacketInputsKeepSignedStreetAndRoofSamples() {
        for (int y : new int[]{70, -70, -1_500_000_007, 1_500_000_007, Integer.MIN_VALUE + 7}) {
            var plan = plan(0, y, y + 73);
            for (boolean packet : new boolean[]{false, true}) {
                var out = column(0, (y >> 4) - 1, packet);
                city.overlay(0, plan, out);
                assertNull(out.packet);
                checkSurface(plan, out, 0, STREET);
                checkSurface(plan, out, 0, 0);
            }
        }
    }

    @Test void fittedRoofRetainsTheLastSectionAndSkipsDeepStreetsBeforeChangingDrops() {
        for (int level = 0; level <= 3; level++) {
            for (int roof : new int[]{1_500_000_007, SPIKE}) {
                var plan = plan(level, -1_500_000_007, roof);
                for (boolean packet : new boolean[]{false, true}) {
                    var out = column(level, -1_500_000_007 >> (level + 4), packet);
                    city.overlay(level, plan, out);
                    assertNull(out.packet);
                    assertEquals((roof >> (level + 4)) - Far.MAX_SECTIONS + 1, out.bottom);
                    assertEquals(Far.MAX_SECTIONS, out.sections.size());
                    assertEquals(DROP, out.drops[STREET]);
                    checkSurface(plan, out, level, 0);
                }
            }
        }
    }

    @Test void firstAndLastRowsRemainWritableWhenTheRoadBedIsClipped() {
        for (int level = 0; level <= 3; level++) {
            int first = 1_500_000_000;
            int last = first + (Far.MAX_SECTIONS << (level + 4)) - 1;
            var plan = plan(level, first, last);
            var out = column(level, -1, false);
            city.overlay(level, plan, out);
            assertEquals(first >> (level + 4), out.bottom);
            assertEquals(Far.MAX_SECTIONS, out.sections.size());
            checkSurface(plan, out, level, STREET);
            checkSurface(plan, out, level, 0);
        }
    }

    @Test void highStreetRemainsWhenTheTowerIsBelowTheFittedBase() {
        var plan = plan(0, 1_500_000_015, -1_500_000_007);
        var out = column(0, Integer.MIN_VALUE, false);
        city.overlay(0, plan, out);
        assertEquals(DROP, out.drops[0]);
        assertEquals(Far.MAX_SECTIONS, out.sections.size());
        checkSurface(plan, out, 0, STREET);
    }

    @Test void extremeSectionOriginsDoNotWrapIntoTheStreet() {
        var plan = plan(0, -7, 66);
        var above = column(0, Integer.MAX_VALUE, false);
        var original = above.drops.clone();
        city.overlay(0, plan, above);
        assertArrayEquals(original, above.drops);
        assertEquals(1, above.sections.size());
        assertTrue(above.sections.getFirst().getBlockState(8, 9, 15).is(COARSE_DIRT));

        var below = column(0, Integer.MIN_VALUE, false);
        city.overlay(0, plan, below);
        assertEquals((66 >> 4) - Far.MAX_SECTIONS + 1, below.bottom);
        assertNull(below.sections.getFirst());
        checkSurface(plan, below, 0, STREET);
        checkSurface(plan, below, 0, 0);
    }

    @Test void clampClearanceAfterAddingTheRoofRow() {
        var plan = plan(0, 70, 143);
        plan.clearance = Integer.MAX_VALUE;
        var out = column(0, 4, false);
        city.overlay(0, plan, out);
        checkSurface(plan, out, 0, STREET);
        checkSurface(plan, out, 0, 0);
        assertTrue(out.sections.size() <= Far.MAX_SECTIONS);
    }
}
