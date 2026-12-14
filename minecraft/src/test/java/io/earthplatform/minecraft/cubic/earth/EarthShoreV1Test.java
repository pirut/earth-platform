package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.lang.reflect.Field;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Integration checks run after the pin owner's shoreV1 wiring is applied. */
class EarthShoreV1Test {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static void pin(EarthGenerator generator, boolean value) throws Exception {
        Field field = EarthGenerator.class.getDeclaredField("shoreV1");
        field.setAccessible(true);
        field.setBoolean(generator, value);
    }

    @Test void optionalShorePinPreservesLakeAndSeaSurfacesAndDryBanks() throws Exception {
        DoubleBinaryOperator elevation = (x, z) -> x > 600 ? -30 : x > 350 ? -5 : x > 180 ? 4
                : Math.abs(x) < 100 && Math.abs(z) < 200 ? 20 : 24;
        IntBinaryOperator cover = (x, z) -> x > 600 ? WorldCoverSource.NO_DATA
                : x > 350 || Math.abs(x) < 100 && Math.abs(z) < 200 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (var old = new EarthShorelineTest.SyntheticWorld(elevation, cover);
             var revised = new EarthShorelineTest.SyntheticWorld(elevation, cover)) {
            pin(old.generator, false);
            pin(revised.generator, true);
            for (int level : new int[]{0, 3, 7}) {
                for (int x : new int[]{-130, -80, 0, 80, 130, 250, 450, 800}) {
                    int[] before = new int[2], after = new int[2];
                    old.generator.farGround(level, old.homeX + x, old.homeZ, before);
                    revised.generator.farGround(level, revised.homeX + x, revised.homeZ, after);
                    assertEquals(before[1], after[1], "water level at " + x + " L" + level);
                    if (before[1] == EarthGenerator.DRY || x == 800)
                        assertEquals(before[0], after[0], "dry banks and measured bathymetry remain intact");
                    else assertTrue(after[0] < after[1], "water retains a submerged bed");
                }
            }
        }
    }

    @Test void protectedFallsAndGlacialBedPathIsBitExact() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> 120,
                (x, z) -> Math.abs(x) < 30 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            var depth = EarthGenerator.class.getDeclaredMethod("inlandLakeDepth", int.class, int.class, int.class, int.class, boolean.class);
            depth.setAccessible(true);
            pin(world.generator, false);
            int before = (int) depth.invoke(world.generator, world.homeX, world.homeZ, EarthGenerator.SEA + 120, 1, false);
            pin(world.generator, true);
            int after = (int) depth.invoke(world.generator, world.homeX, world.homeZ, EarthGenerator.SEA + 120, 1, false);
            assertEquals(before, after, "falling and glacial reaches bypass shallow-bed reshaping");
        }
    }

    @Test void disabledPinKeepsSurfacePaletteAndPolarIceBiome() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> -80, (x, z) -> WorldCoverSource.NO_DATA)) {
            EarthGenerator generator = world.generator;
            pin(generator, false);
            int x = world.homeX, z = world.homeZ;
            var baseline = generator.surface(x, z, EarthGenerator.SEA - 40, EarthGenerator.SEA, 4, 1, null);
            assertTrue(baseline.top().is(Blocks.GRAVEL));
            pin(generator, true);
            var cliff = generator.surface(x, z, EarthGenerator.SEA - 40, EarthGenerator.SEA, 4, 1, null);
            assertTrue(cliff.top().is(Blocks.STONE), "submerged cliff keeps a rock face");
            pin(generator, false);
            assertEquals(baseline, generator.surface(x, z, EarthGenerator.SEA - 40, EarthGenerator.SEA, 4, 1, null));
        }
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 80, -75.8,
                (x, z) -> -20, (x, z) -> WorldCoverSource.NO_DATA)) {
            int x = world.homeX, z = world.homeZ;
            pin(world.generator, false);
            var before = world.generator.surface(x, z, EarthGenerator.SEA - 5, EarthGenerator.SEA, 0, 1, null);
            pin(world.generator, true);
            var after = world.generator.surface(x, z, EarthGenerator.SEA - 5, EarthGenerator.SEA, 0, 1, null);
            assertEquals(before, after, "polar substrate, colour and ice biome are unchanged");
        }
    }
}
