package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.Collections;
import java.util.Random;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Relief v3's wide far voxels are not left alone of their kind among others, unless their ground is. */
class FarMostlyTest {
    /** Voxels along a side of the square looked at. */
    private static final int N = 40;
    private static final int HEIGHT = 4000;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** Patches 40 blocks wide, so many in a hundred of them of one kind and the rest of another. */
    private static IntBinaryOperator patches(int percent, int one, int other) {
        return (dx, dz) -> {
            long h = (Math.floorDiv(dx, 40) * 0x9E3779B97F4A7C15L ^ Math.floorDiv(dz, 40) * 0xC2B2AE3D27D4EB4FL) * 0xD6E8FEB86659FD93L;
            h = (h ^ h >>> 32) * 0xD6E8FEB86659FD93L;
            return Math.floorMod(h >>> 20, 100) < percent ? one : other;
        };
    }

    private static EarthShorelineTest.SyntheticWorld world(IntBinaryOperator cover, boolean v3) throws Exception {
        var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> HEIGHT, cover);
        world.generator.enableAlpineFaces();
        if (v3) world.generator.enableReliefV3();
        else world.generator.enableReliefV2();
        return world;
    }

    private static Surface far(EarthShorelineTest.SyntheticWorld world, int level, int cell) {
        int voxel = 1 << level;
        return world.generator.farSurface(level, world.homeX + (cell % N - N / 2) * voxel, world.homeZ + (cell / N - N / 2) * voxel, EarthGenerator.SEA + HEIGHT, EarthGenerator.DRY, 0);
    }

    private static Surface middle(EarthShorelineTest.SyntheticWorld world, int level, int cell) {
        int voxel = 1 << level;
        return world.generator.surface(world.homeX + (cell % N - N / 2) * voxel, world.homeZ + (cell / N - N / 2) * voxel, EarthGenerator.SEA + HEIGHT, EarthGenerator.DRY, 0, voxel, null);
    }

    /** Percent of the far voxels that are snow. */
    private static double snow(EarthShorelineTest.SyntheticWorld world, int level) {
        return 100.0 * IntStream.range(0, N * N).filter(cell -> far(world, level, cell).top().is(Blocks.SNOW_BLOCK)).count() / (N * N);
    }

    /** Percent of the far voxels whose top is unlike all four beside them. */
    private static double alone(EarthShorelineTest.SyntheticWorld world, int level, boolean asMade) {
        var tops = IntStream.range(0, N * N).mapToObj(cell -> (asMade ? far(world, level, cell) : middle(world, level, cell)).top().is(Blocks.SNOW_BLOCK)).toList();
        int alone = 0;
        for (int z = 1; z < N - 1; z++) for (int x = 1; x < N - 1; x++) {
            int at = z * N + x;
            boolean snow = tops.get(at);
            if (tops.get(at - 1) != snow && tops.get(at + 1) != snow && tops.get(at - N) != snow && tops.get(at + N) != snow) alone++;
        }
        return 100.0 * alone / ((N - 2) * (N - 2));
    }

    /**
     * Most single voxels are gone: two thirds from 128 blocks on. In one of 64 the second place asked is 27 blocks off, so often
     * in the same patch of 40, and more of them stay.
     */
    @Test void aFewRocksDoNotSpeckleFarSnowNorFewSnowPatchesFarRock() throws Exception {
        StringBuilder seen = new StringBuilder();
        boolean held = true;
        for (int level = 6; level <= 8; level++) for (int percent : new int[] {85, 15}) {
            try (var world = world(patches(percent, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), true)) {
                double before = alone(world, level, false), after = alone(world, level, true);
                seen.append(String.format(java.util.Locale.ROOT, "level %d, %d %% snow: alone %.1f %%, were %.1f %%; ", level, percent, after, before));
                held &= before > 4 && after < before * (level == 6 ? 0.5 : 0.34);
            }
        }
        System.out.println(seen);
        assertTrue(held, seen.toString());
    }

    /** A voxel changes only where none beside it is of its kind, and only to the ground of one of them, whose kind two or more have. */
    @Test void onlyVoxelsAloneOfTheirKindChange() throws Exception {
        try (var world = world(patches(70, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), true)) {
            int changed = 0;
            for (int z = 1; z < N - 1; z++) for (int x = 1; x < N - 1; x++) {
                int at = z * N + x;
                Surface was = middle(world, 7, at), is = far(world, 7, at);
                if (was.equals(is)) continue;
                changed++;
                int like = 0;
                boolean one = false;
                for (int beside : new int[] {at - 1, at + 1, at - N, at + N}) {
                    Surface there = middle(world, 7, beside);
                    assertTrue(there.top() != was.top(), "voxel " + at + " had its like beside it");
                    if (there.top().is(Blocks.SNOW_BLOCK) == is.top().is(Blocks.SNOW_BLOCK)) like++;
                    one |= there.equals(is);
                }
                assertTrue(one && like >= 2, "voxel " + at + " shows what too few beside it do");
            }
            assertTrue(changed > 10, "changed " + changed);
        }
    }

    /** A whole column, which keeps its middles, says what each voxel says asked by itself, its edges too. */
    @Test void aColumnSaysWhatItsVoxelsSay() throws Exception {
        try (var world = world(patches(70, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), true)) {
            int level = 7, voxel = 1 << level, width = 16 * voxel;
            for (int k = 0; k < 4; k++) {
                int cx = Math.floorDiv(world.homeX, width) + k % 2, cz = Math.floorDiv(world.homeZ, width) + k / 2;
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                world.generator.farColumnCompact(level, cx, cz, out);
                for (int cell = 0; cell < 256; cell++) {
                    int x = cx * width + (cell & 15) * voxel + voxel / 2, z = cz * width + (cell >> 4) * voxel + voxel / 2;
                    boolean snow = world.generator.farSurface(level, x, z, EarthGenerator.SEA + HEIGHT, EarthGenerator.DRY, 0).top().is(Blocks.SNOW_BLOCK);
                    int y = out.packet.height() - 1;
                    while (out.packet.block(cell & 15, y, cell >> 4).isAir()) y--;
                    assertEquals(snow, out.packet.block(cell & 15, y, cell >> 4).is(Blocks.SNOW_BLOCK), "column " + k + ", cell " + cell);
                }
            }
        }
    }

    @Test void halfSnowStaysHalfSnow() throws Exception {
        for (int level = 6; level <= 8; level++) try (var world = world(patches(50, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), true)) {
            assertEquals(50, snow(world, level), 6, "level " + level);
        }
    }

    /** Town, field and water keep what lies at a voxel's middle, and are not spread over the wild ground beside them. */
    @Test void townsFieldsAndWaterHaveNoSay() throws Exception {
        for (int kind : new int[] {WorldCoverSource.BUILT_UP, WorldCoverSource.CROPLAND, WorldCoverSource.WATER}) {
            try (var world = world(patches(70, kind, WorldCoverSource.SNOW_AND_ICE), true)) {
                for (int cell = 0; cell < N * N; cell += 3) assertEquals(middle(world, 7, cell), far(world, 7, cell), "cover " + kind + ", voxel " + cell);
            }
        }
    }

    @Test void finerVoxelsAndOlderWorldsKeepTheirMiddle() throws Exception {
        for (boolean v3 : new boolean[] {true, false}) try (var world = world(patches(70, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), v3)) {
            for (int level = 1; level <= (v3 ? 5 : 8); level++) for (int cell = 0; cell < N * N; cell += 7)
                assertEquals(middle(world, level, cell), far(world, level, cell), (v3 ? "relief v3" : "relief v2") + " level " + level + ", voxel " + cell);
        }
    }

    /** Any other place asked lies in tiles its middle and its neighbours' read already. */
    @Test void noMoreElevationIsFetched() throws Exception {
        for (int level = 6; level <= 8; level++) try (var world = world(patches(50, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), true)) {
            for (int cell = 0; cell < N * N; cell++) middle(world, level, cell);
            int fetched = world.terrariumAsked.size();
            for (int cell = 0; cell < N * N; cell++) if (cell % N > 0 && cell % N < N - 1 && cell / N > 0 && cell / N < N - 1) far(world, level, cell);
            assertTrue(fetched > 0);
            assertEquals(fetched, world.terrariumAsked.size(), "level " + level);
        }
    }

    @Test void theAnswerIsTheSameInAnyOrderAndOnAnyThread() throws Exception {
        try (var world = world(patches(50, WorldCoverSource.SNOW_AND_ICE, WorldCoverSource.BARE), true)) {
            Surface[] inOrder = IntStream.range(0, N * N).mapToObj(cell -> far(world, 7, cell)).toArray(Surface[]::new);
            var cells = new java.util.ArrayList<>(IntStream.range(0, N * N).boxed().toList());
            Collections.shuffle(cells, new Random(7));
            cells.parallelStream().forEach(cell -> assertEquals(inOrder[cell], far(world, 7, cell), "voxel " + cell));
        }
    }
}
