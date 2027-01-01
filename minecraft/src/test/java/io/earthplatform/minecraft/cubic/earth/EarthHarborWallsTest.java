package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.nio.file.Path;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A harbour wall as the generator makes it: whole, level and of bare stone, near and far. */
class EarthHarborWallsTest {
    private static final int TOP = EarthGenerator.SEA + EarthGenerator.HARBOR_WALL;
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** As Papeete's: a wall 56 blocks wide that runs out to sea aslant from a coast in the south, with grass on one of its edges. */
    private static EarthShorelineTest.SyntheticWorld wall() throws Exception {
        return new EarthShorelineTest.SyntheticWorld((x, z) -> z > 700 ? 6 : Math.abs(x - z / 2.0) < 28 && z > -700 ? 0.6 : -10,
                (x, z) -> z > 700 ? WorldCoverSource.GRASSLAND : Math.abs(x - z / 2.0) < 28 && z > -700 ? x - z / 2.0 > 18 ? WorldCoverSource.GRASSLAND : WorldCoverSource.BUILT_UP
                        : WorldCoverSource.WATER);
    }

    private EarthGenerator earth(EarthShorelineTest.SyntheticWorld world, String name, boolean v2) throws Exception {
        EarthGenerator earth = EarthRoadlessTest.earth(world, RoadFixture.atSea(folder.resolve(name), EarthRoadlessTest.piece(world, "", "motorway", -300, 300, 1000)));
        if (v2) earth.enableShoreV2(); else earth.enableShoreV1();
        earth.enableHydrologyV2();
        return earth;
    }

    @Test void itIsWholeLevelAndBareStoneNearAndFar() throws Exception {
        try (var world = wall()) {
            EarthGenerator earth = earth(world, "a", true);
            int[] at = new int[2];
            for (int level = 0; level <= 5; level++) for (int z = -640; z <= 560; z += Math.max(4, 1 << level)) {
                int x = world.homeX + z / 2, depth = world.homeZ + z;
                String where = "level " + level + " at " + z;
                earth.farGround(level, x, depth, at);
                assertEquals(DRY, at[1], where);
                assertEquals(TOP, at[0], where);
                var surface = earth.farSurface(level, x, depth, at[0], at[1], 0);
                assertEquals(Blocks.STONE, surface.top().getBlock(), where);
                assertEquals(0, surface.trees() + surface.grass() + surface.flowers(), where);
                if (level > 3) continue;
                earth.farGround(level, x + 120, depth, at);
                assertEquals(EarthGenerator.SEA, at[1], "the water beside it, " + where);
            }
            // Side by side across it there is no stripe, no step and no sand.
            for (int z = -400; z <= 400; z += 50) for (int across = -18; across <= 18; across++) {
                earth.ground(world.homeX + z / 2 + across, world.homeZ + z, at);
                assertEquals(TOP, at[0], across + " across, at " + z);
            }
        }
    }

    @Test void olderShoresKeepWhatTheyHad() throws Exception {
        try (var world = wall()) {
            EarthGenerator earth = earth(world, "a", false);
            int[] at = new int[2];
            int cut = 0;
            for (int z = -640; z <= 560; z += 4) {
                earth.ground(world.homeX + z / 2, world.homeZ + z, at);
                if (at[1] != DRY) cut++;
            }
            assertTrue(cut > 20, "cut by the rule for bridges: " + cut);
        }
    }

    /** A railway's deck that the map lacks, from bank to bank and aslant: cleared, and no speck of it left in the water. */
    @Test void aClearedDeckLeavesNoSpecks() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> Math.abs(z) > 500 ? 6 : Math.abs(x - z / 3.0) < 29 ? 0.6 : -10,
                (x, z) -> Math.abs(z) > 500 ? WorldCoverSource.GRASSLAND : Math.abs(x - z / 3.0) < 29 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            EarthGenerator earth = earth(world, "a", true);
            int n = 360, specks = 0;
            boolean[] land = new boolean[n * n];
            int[] at = new int[2];
            for (int k = 0; k < n * n; k++) {
                earth.ground(world.homeX - n / 2 + k % n, world.homeZ - n / 2 + k / n, at);
                land[k] = at[1] == DRY;
            }
            StringBuilder where = new StringBuilder();
            for (int z = 4; z < n - 4; z++) for (int x = 4; x < n - 4; x++) {
                if (!land[z * n + x]) continue;
                boolean alone = true;
                for (int d = -4; d <= 4; d++) alone &= !land[(z - 4) * n + x + d] && !land[(z + 4) * n + x + d] && !land[(z + d) * n + x - 4] && !land[(z + d) * n + x + 4];
                if (alone) { specks++; where.append(' ').append(x).append(',').append(z); }
            }
            assertEquals(0, specks, where.toString());
        }
    }

    /** Water shut in by land, as the Caspian 28 metres under the sea, the Dead Sea, a polder and a lake: its piers are no walls that stand at the sea's level. */
    @Test void waterAtAnotherLevelHasNone() throws Exception {
        for (int level : new int[] {0, -28, -430, -5, 5}) try (var world = new EarthShorelineTest.SyntheticWorld(
                (x, z) -> level + (Math.abs(x) > 2500 || z > 700 || z < -2500 ? 8 : Math.abs(x) < 28 && z > -700 ? 0.6 : -0.2),
                (x, z) -> Math.abs(x) > 2500 || z > 700 || z < -2500 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 28 && z > -700 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            EarthGenerator earth = EarthRoadlessTest.earth(world, RoadFixture.map(folder.resolve("level" + level), EarthRoadlessTest.piece(world, "", "motorway", -300, 300, 1000)));
            earth.enableShoreV2();
            earth.enableHydrologyV4();
            int[] at = new int[2];
            for (int far = 0; far <= 4; far++) for (int z = -640; z <= 560; z += 40) {
                earth.farGround(far, world.homeX, world.homeZ + z, at);
                boolean stone = at[1] == DRY && earth.farSurface(far, world.homeX, world.homeZ + z, at[0], at[1], 0).top().is(Blocks.STONE);
                assertEquals(level == 0, stone && at[0] == TOP, "water at " + level + ", far level " + far + ", at " + z + ": " + at[0] + ", " + at[1]);
                if (level != 0) assertTrue(Math.abs(at[0] - EarthGenerator.SEA - level) <= 12, "the ground there is by its own water: " + at[0]);
            }
        }
    }

    /** Walls are read from wider pixels than bridges are: a column of those that stands without the map is not for keeps. */
    @Test void theWidestVoxelsWithWallsWaitForTheMap() throws Exception {
        EarthSettings wide = new EarthSettings(36.2, -75.8, 2.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, wide, (x, z) -> z > 700 ? 6 : Math.abs(x) < 22 && z > -500 ? 0.6 : -10,
                (x, z) -> z > 700 ? WorldCoverSource.GRASSLAND : Math.abs(x) < 22 && z > -500 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
            for (boolean v2 : new boolean[] {true, false}) {
                EarthGenerator lacking = new EarthGenerator(1234L, EarthShorelineTest.biomes, wide, world.tiles, world.cover, null, null, null, null, RoadFixture.none(folder.resolve("none" + v2)));
                if (v2) lacking.enableShoreV2(); else lacking.enableShoreV1();
                int level = 6, width = io.earthplatform.minecraft.cubic.far.Far.width(level);
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                // Asked near by first, so that the map knows what it lacks.
                lacking.ground(world.homeX, world.homeZ, new int[2]);
                lacking.farColumn(level, Math.floorDiv(world.homeX, width), Math.floorDiv(world.homeZ, width), out);
                assertEquals(v2, out.provisional, v2 ? "shore v2" : "shore v1 has no walls");
            }
        }
    }

    @Test void anyOrderGivesTheSame() throws Exception {
        try (var world = wall()) {
            EarthGenerator one = earth(world, "a", true), other = earth(world, "b", true);
            int n = 200;
            int[][] was = new int[n * n][2];
            for (int k = 0; k < n * n; k++) one.farGround(k % 3, world.homeX - 500 + k % n * 5, world.homeZ - 800 + k / n * 8, was[k]);
            int[] is = new int[2];
            for (int k = n * n - 1; k >= 0; k--) {
                other.farGround(k % 3, world.homeX - 500 + k % n * 5, world.homeZ - 800 + k / n * 8, is);
                assertArrayEquals(was[k], is, "at " + k % n + ", " + k / n);
            }
        }
    }
}
