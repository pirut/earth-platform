package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Relief v3's glaciers and summer-dry soil: the rules alone, and a whole generator on a synthetic glacier. */
class MountainGroundTest {
    private static final Set<Block> BLUE = Set.of(Blocks.PACKED_ICE, Blocks.BLUE_ICE), ROCK = Set.of(Blocks.ANDESITE, Blocks.GRAVEL, Blocks.TUFF);
    /** Mean colours of the blocks' top textures (grass as in a dry biome). */
    private static final Map<Block, int[]> COLOUR = Map.of(Blocks.SNOW_BLOCK, new int[] {249, 254, 254}, Blocks.CALCITE, new int[] {223, 224, 220},
            Blocks.DIORITE, new int[] {188, 188, 188}, Blocks.PACKED_ICE, new int[] {141, 180, 250}, Blocks.BLUE_ICE, new int[] {116, 168, 253},
            Blocks.ANDESITE, new int[] {136, 136, 136}, Blocks.GRAVEL, new int[] {131, 127, 126}, Blocks.TUFF, new int[] {108, 109, 102},
            Blocks.COARSE_DIRT, new int[] {119, 85, 59}, Blocks.GRASS_BLOCK, new int[] {120, 125, 65});
    private static final int HALF = 400;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** A tongue of ice 800 blocks wide that falls to the east between rock walls. */
    private static EarthShorelineTest.SyntheticWorld world(double latitude, double longitude) throws Exception {
        var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude,
                (dx, dz) -> 2600 - 0.12 * dx + 0.8 * Math.max(0, Math.abs(dz) - HALF),
                (dx, dz) -> Math.abs(dz) < HALF ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE);
        world.generator.enableAlpineFaces();
        world.generator.enableReliefV3();
        return world;
    }

    private static Surface at(EarthShorelineTest.SyntheticWorld world, int dx, int dz, int y, int voxel) {
        return world.generator.surface(world.homeX + dx, world.homeZ + dz, y, EarthGenerator.DRY, 0, voxel, null);
    }

    private static double share(EarthShorelineTest.SyntheticWorld world, int y, int reach, Set<Block> blocks) {
        int hits = 0, all = 0;
        for (int dz = -reach; dz < reach; dz += 5) for (int dx = -500; dx < 500; dx += 7, all++)
            if (blocks.contains(at(world, dx, dz, y, 1).top().getBlock())) hits++;
        return (double) hits / all;
    }

    /** The highest ground, in steps of 50, with next to no snow left on the ice. */
    private static int bare(EarthShorelineTest.SyntheticWorld world) {
        for (int y = EarthGenerator.SEA + 4500; y > EarthGenerator.SEA; y -= 50) if (share(world, y, 200, Set.of(Blocks.SNOW_BLOCK)) < 0.002) return y;
        throw new AssertionError("no bare ice at any height");
    }

    @Test void snowAboveTheLineAndPaleIceWithLittleBlueBelowIt() throws Exception {
        try (var world = world(46, 8)) {
            assertEquals(1, share(world, EarthGenerator.SEA + 4500, 300, Set.of(Blocks.SNOW_BLOCK)), "all snow high up");
            int bare = bare(world);
            double last = 1;
            for (int y = bare + 1000; y >= bare; y -= 100) {
                double snow = share(world, y, 200, Set.of(Blocks.SNOW_BLOCK));
                assertTrue(snow <= last + 0.02, "less snow lower down");
                last = snow;
            }
            double blue = share(world, bare, 200, BLUE), pale = share(world, bare, 200, Set.of(Blocks.CALCITE, Blocks.DIORITE));
            assertTrue(blue > 0 && blue < 0.1, "blue " + blue);
            assertTrue(pale > 0.75, "pale and grey ice " + pale);
            // The bare ice's biome has no snowfall, which would lie on it near and cover it far.
            for (int dx = 0; dx < 200; dx++) {
                Surface s = at(world, dx, 0, bare, 1);
                if (!s.top().is(Blocks.SNOW_BLOCK)) assertTrue(s.biome().value().getBaseTemperature() >= 0.15);
            }
            world.generator.enableReliefV2();
            assertTrue(share(world, bare, 200, BLUE) > 0.5, "the pinned old rule is as blue as it was");
        }
    }

    @Test void rockLiesAlongTheSides() throws Exception {
        try (var world = world(46, 8)) {
            int y = bare(world), side = 0, middle = 0;
            for (int dx = -500; dx < 500; dx += 3) for (int k = 0; k < 20; k++) {
                if (ROCK.contains(at(world, dx, HALF - 25 + k / 2, y, 1).top().getBlock())) side++;
                if (ROCK.contains(at(world, dx, -40 + 4 * k, y, 1).top().getBlock())) middle++;
            }
            assertTrue(side > 3 * middle && side > 334 * 20 / 2, "side " + side + ", middle " + middle);
        }
    }

    @Test void marksRunWithTheIceAndAreNotRoundSpots() {
        MountainGround.Noise noise = noise();
        for (double angle : new double[] {0, 0.3, 1.1, 2, 2.9, 4.4}) {
            double flowX = Math.cos(angle), flowZ = Math.sin(angle);
            int along = 0, across = 0;
            for (int k = 0; k < 20000; k++) {
                int x = (int) (k * 7919L % 6000), z = (int) (k * 104729L % 6007);
                Block here = ice(noise, x, z, flowX, flowZ);
                if (here != ice(noise, x + (int) Math.round(14 * flowX), z + (int) Math.round(14 * flowZ), flowX, flowZ)) along++;
                if (here != ice(noise, x - (int) Math.round(14 * flowZ), z + (int) Math.round(14 * flowX), flowX, flowZ)) across++;
            }
            assertTrue(across > 1.8 * along, "at " + angle + ": along " + along + ", across " + across);
        }
    }

    private static Block ice(MountainGround.Noise noise, int x, int z, double flowX, double flowZ) {
        return MountainGround.glacier(noise, x, z, flowX, flowZ, 0.1, 1, 0, false, 1).getBlock();
    }

    private static MountainGround.Noise noise() {
        var simplex = new net.minecraft.world.level.levelgen.synth.SimplexNoise(net.minecraft.util.RandomSource.create(5));
        return simplex::getValue;
    }

    @Test void farGlacierHasTheMeanColourOfTheNearOne() throws Exception {
        try (var world = world(46, 8)) {
            int bare = bare(world);
            for (int y : new int[] {bare, bare + 250}) {
                double[] near = mean(world, y, 1, 3);
                for (int voxel : new int[] {4, 16}) {
                    double[] far = mean(world, y, voxel, voxel);
                    for (int c = 0; c < 3; c++) assertEquals(near[c], far[c], 6, "voxel " + voxel + " at " + y + ": " + Arrays.toString(near) + " " + Arrays.toString(far));
                }
            }
        }
    }

    /** Mean colour of the same ice, short of the sides where the land cover frays into the walls. */
    private static double[] mean(EarthShorelineTest.SyntheticWorld world, int y, int voxel, int step) {
        double[] sum = new double[3];
        int all = 0;
        for (int dz = -320; dz < 320; dz += step) for (int dx = -1024; dx < 1024; dx += step, all++) {
            Block top = at(world, dx + voxel / 2, dz + voxel / 2, y, voxel).top().getBlock();
            int[] colour = COLOUR.get(top);
            assertTrue(colour != null, () -> top + " on a glacier");
            for (int c = 0; c < 3; c++) sum[c] += colour[c];
        }
        for (int c = 0; c < 3; c++) sum[c] /= all;
        return sum;
    }

    @Test void sameGroundInAnyOrderOnAnyThreadAndAcrossBorders() throws Exception {
        int side = 12;
        int[][] forward;
        List<Integer> order = new ArrayList<>(IntStream.range(0, side * side).boxed().toList());
        try (var world = world(46, 8)) {
            forward = new int[side * side][];
            for (int k : order) forward[k] = tops(world, k, side);
            // Across chunk borders, and the borders of the 256-block squares terrain is kept in, tops change as often as within them.
            int y = bare(world);
            int[] changes = new int[2], pairs = new int[2];
            for (int dz = -300; dz < 300; dz += 3) for (int dx = -512; dx < 512; dx++) {
                int border = (world.homeX + dx & 15) == 0 ? 1 : 0;
                pairs[border]++;
                if (at(world, dx, dz, y, 1).top() != at(world, dx - 1, dz, y, 1).top()) changes[border]++;
            }
            double inside = (double) changes[0] / pairs[0], over = (double) changes[1] / pairs[1];
            assertEquals(inside, over, 0.35 * inside, "changes inside and over chunk borders");
        }
        Collections.shuffle(order, new Random(3));
        try (var world = world(46, 8)) {
            int[][] other = new int[side * side][];
            order.parallelStream().forEach(k -> other[k] = tops(world, k, side));
            for (int k = 0; k < side * side; k++) assertArrayEquals(forward[k], other[k], "column " + k);
        }
    }

    private static int[] tops(EarthShorelineTest.SyntheticWorld world, int k, int side) {
        int cx = (world.homeX >> 4) + k % side - side / 2, cz = (world.homeZ >> 4) + k / side - side / 2;
        int[] tops = new int[257];
        for (int i = 0; i < 256; i++)
            tops[i] = Block.getId(world.generator.surface((cx << 4) + (i & 15), (cz << 4) + (i >> 4), 1500 + EarthGenerator.SEA, EarthGenerator.DRY, 0, 1, null).top());
        FarColumn far = new FarColumn();
        world.generator.farColumnCompact(2, cx, cz, far);
        int hash = far.bottom;
        if (far.packet != null) for (int cell = 0; cell < 256; cell++)
            for (int run = far.packet.firstRun(cell); run < far.packet.afterLastRun(cell); run++) hash = 31 * hash + Block.getId(far.packet.runState(run));
        tops[256] = hash;
        return tops;
    }

    @Test void summerDrySoilIsMixedGroundAndRedLandKeepsItsColour() throws Exception {
        var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        Surface soil = new Surface(plains, Blocks.COARSE_DIRT.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 7, 0, 0, 200, 210, false);
        Surface grass = new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 7, 0, 0, 200, 210, false);
        var dry = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 14, 22, 700, ClimateSource.CSA);
        var desert = new EarthGenerator.Local(ClimateZone.HOT_DESERT, 22, 32, 100, ClimateSource.BWH);
        try (var sierra = world(37.75, -119.53); var utah = world(37.2, -110)) {
            EarthGenerator earth = sierra.generator;
            double[][] means = new double[2][3];
            int coarse = 0, all = 0;
            for (int voxel : new int[] {1, 16}) {
                int count = 0;
                for (int dz = 0; dz < 1024; dz += voxel == 1 ? 5 : 16) for (int dx = 0; dx < 1024; dx += voxel == 1 ? 5 : 16, count++) {
                    int x = sierra.homeX + dx + voxel / 2, z = sierra.homeZ + dz + voxel / 2;
                    Surface s = earth.summerDrySoil(soil, WorldCoverSource.GRASSLAND, dry, x, z, voxel);
                    assertEquals(soil.trees(), s.trees());
                    assertSame(soil.biome(), s.biome());
                    if (voxel == 1) { all++; if (s.top().is(Blocks.COARSE_DIRT)) coarse++; }
                    int[] colour = COLOUR.get(s.top().getBlock());
                    for (int c = 0; c < 3; c++) means[voxel == 1 ? 0 : 1][c] += colour[c];
                    assertFalse(earth.summerDrySoil(soil, WorldCoverSource.BARE, dry, x, z, voxel).top().is(Blocks.GRASS_BLOCK), "bare ground gets no turf");
                    assertSame(soil, earth.summerDrySoil(soil, WorldCoverSource.TREE_COVER, dry, x, z, voxel), "woods keep their floor");
                    assertSame(soil, earth.summerDrySoil(soil, WorldCoverSource.CROPLAND, dry, x, z, voxel));
                    assertSame(soil, earth.summerDrySoil(soil, WorldCoverSource.GRASSLAND, desert, x, z, voxel), "deserts keep theirs");
                    assertSame(grass, earth.summerDrySoil(grass, WorldCoverSource.GRASSLAND, dry, x, z, voxel));
                    assertSame(soil, utah.generator.summerDrySoil(soil, WorldCoverSource.GRASSLAND, dry, utah.homeX + dx, utah.homeZ + dz, voxel), "red land stays red");
                }
                for (int c = 0; c < 3; c++) means[voxel == 1 ? 0 : 1][c] /= count;
            }
            assertTrue(coarse > 0 && coarse < 0.45 * all, "coarse dirt on " + coarse + " of " + all);
            assertArrayEquals(means[0], means[1], 6, "near and far");
        }
    }

    @Test void theChoiceIsPinnedAndStampsFarTerrain() throws Exception {
        try (var world = world(46, 8)) {
            EarthGenerator earth = world.generator;
            assertTrue(earth.reliefV3() && earth.reliefV2() && !earth.reliefV1());
            String v3 = earth.farFingerprint();
            assertTrue(v3.contains("relief=v3"));
            earth.enableReliefV2();
            assertFalse(earth.reliefV3());
            assertEquals(v3.replace("v3", "v2"), earth.farFingerprint());
            earth.enableReliefV3();
            earth.enableReliefV1();
            assertTrue(earth.reliefV1() && !earth.reliefV2() && !earth.reliefV3());
            assertNotEquals(v3, earth.farFingerprint());
        }
    }
}
