package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.earth.EarthFaintRiversTest.columns;
import static io.earthplatform.minecraft.cubic.earth.EarthFaintRiversTest.wet;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthFaintRiversTest.Line;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link LoneWater} in the world: ground, water and far terrain where only one map has water on a slope. */
@Timeout(120)
class EarthLoneWaterTest {
    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /** Level ground with two ledges, sixty blocks wide, that rise by a given percent to the south: along the line at home, and where the speck lies. */
    private static SyntheticWorld slope(int percent, IntBinaryOperator cover) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -105.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        return new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> 500 + percent / 100.0 * (ledge(z) + ledge(z - 105)), cover::applyAsInt);
    }

    private static double ledge(double z) { return Math.max(-30, Math.min(30, z)); }

    private static EarthGenerator generator(SyntheticWorld world, Line line, int hydrology) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, line.map);
        if (hydrology == 4) generator.enableHydrologyV4(line.source); else generator.enableHydrologyV3();
        return generator;
    }

    /** Columns with water near, and at three far levels. */
    private static int[] wetColumns(SyntheticWorld world, Line line, int hydrology) {
        int[] all = columns(world, generator(world, line, hydrology), true);
        assertArrayEquals(all, columns(world, generator(world, line, hydrology), false), "one thread or many");
        return new int[] {wet(all, 0), wet(all, 1), wet(all, 2), wet(all, 3)};
    }

    @Test
    void shadeThatOnlyTheRecordHasIsGroundNearAndFar() throws Exception {
        try (SyntheticWorld world = slope(40, (x, z) -> WorldCoverSource.BARE); Line shade = new Line(world, 40); Line stream = new Line(world, 40, true)) {
            for (int wet : wetColumns(world, shade, 3)) assertTrue(wet > 300, "older worlds keep it: " + wet);
            assertArrayEquals(new int[4], wetColumns(world, shade, 4));
            assertArrayEquals(wetColumns(world, stream, 3), wetColumns(world, stream, 4), "a stream drains to it");
        }
        try (SyntheticWorld world = slope(10, (x, z) -> WorldCoverSource.BARE); Line pan = new Line(world, 40)) {
            assertArrayEquals(wetColumns(world, pan, 3), wetColumns(world, pan, 4), "nearly level ground");
        }
    }

    @Test
    void aSpeckOfTheLandCoverOnACliffIsGround() throws Exception {
        // The line of the river map at home, which neither map saw and no stream drains to, goes as well.
        IntBinaryOperator speck = (x, z) -> Math.abs(x) < 8 && Math.abs(z - 105) < 8 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        try (SyntheticWorld world = slope(60, speck); SyntheticWorld bare = slope(60, (x, z) -> WorldCoverSource.BARE); Line line = new Line(world, 0); Line same = new Line(bare, 0)) {
            int[] before = wetColumns(world, line, 3), without = wetColumns(bare, same, 3);
            assertTrue(before[0] > without[0] + 10, "older worlds keep it: " + before[0] + " to " + without[0]);
            assertArrayEquals(new int[4], wetColumns(world, line, 4));
        }
    }

    /** The land cover alone is asked by {@link LoneWater} as far as lakes are, where the river map is no longer drawn. */
    @Test
    void aPatchOfTheLandCoverOnACliffIsGroundFromAfarToo() throws Exception {
        IntBinaryOperator patch = (x, z) -> Math.abs(x) < 32 && Math.abs(z - 105) < 28 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        try (SyntheticWorld steep = slope(60, patch); SyntheticWorld level = slope(10, patch); Line line = new Line(steep, 0); Line same = new Line(level, 0)) {
            for (int far = 4; far <= 5; far++) {
                assertTrue(wetFrom(steep, generator(steep, line, 3), far) > 50, "older worlds keep it at level " + far);
                assertEquals(0, wetFrom(steep, generator(steep, line, 4), far), "level " + far);
                assertEquals(wetFrom(level, generator(level, same, 3), far), wetFrom(level, generator(level, same, 4), far), "nearly level ground at level " + far);
            }
        }
    }

    /** A quick stand-in leaves the speck water, and so must not answer for the ground that the same thread makes next. */
    @Test
    void aQuickStandInDoesNotAnswerForTheGround() throws Exception {
        IntBinaryOperator patch = (x, z) -> Math.abs(x) < 32 && Math.abs(z - 105) < 28 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        try (SyntheticWorld steep = slope(60, patch); Line line = new Line(steep, 0)) {
            for (int level = 3; level <= 5; level++) {
                EarthGenerator generator = generator(steep, line, 4);
                generator.enableReliefV2();
                generator.enableShoreV1();
                int quick = 0, full = 0;
                for (int z = 80; z < 130; z += 4) for (int x = -28; x < 28; x += 4) {
                    generator.previewing(level);
                    try {
                        if (generator.cover(steep.homeX + x, steep.homeZ + z, 1 << level) == WorldCoverSource.WATER) quick++;
                    } finally { generator.previewing(0); }
                    if (generator.cover(steep.homeX + x, steep.homeZ + z, 1 << level) == WorldCoverSource.WATER) full++;
                }
                assertTrue(quick > 50, "level " + level + ": " + quick);
                assertEquals(0, full, "level " + level);
            }
        }
    }

    private static int wetFrom(SyntheticWorld world, EarthGenerator generator, int level) {
        int wet = 0;
        int[] out = new int[2];
        for (int z = 60; z < 160; z += 4) for (int x = -60; x < 60; x += 4) {
            generator.farGround(level, world.homeX + x, world.homeZ + z, out);
            if (out[1] != EarthGenerator.DRY) wet++;
        }
        return wet;
    }

    /** The survey's relief, by the middle four fifths of a cell's heights, is nothing for a rock or a tower alone on a plain. */
    @Test
    void shadeByALoneRockOrTowerOnAPlainIsGroundFromEveryDistance() throws Exception {
        // A rock 300 blocks across, 60 m high, its sides as steep as 60 percent; and a tower of 56 blocks, 25 m high. One of 60 m is a building to the elevation tiles, which leave it out: shade by that stays water, at every level.
        IntBinaryOperator byRock = (x, z) -> Math.abs(x) < 32 && Math.abs(z - 105) < 28 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        IntBinaryOperator byTower = (x, z) -> Math.abs(x) < 28 && z >= 116 && z < 138 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        try (SyntheticWorld rock = plain((x, z) -> 60 * Math.clamp((150 - Math.max(Math.abs(x), Math.abs(z))) / 100, 0, 1), byRock);
                SyntheticWorld tower = plain((x, z) -> Math.max(Math.abs(x), Math.abs(z - 100)) < 28 ? 25 : 0, byTower);
                SyntheticWorld building = plain((x, z) -> Math.max(Math.abs(x), Math.abs(z - 100)) < 28 ? 60 : 0, byTower);
                SyntheticWorld flat = plain((x, z) -> 0, byRock); Line none = new Line(rock, 0); Line by = new Line(tower, 0); Line same = new Line(flat, 0); Line beside = new Line(building, 0)) {
            for (int far = 1; far <= 5; far++) {
                assertEquals(wetFrom(building, generator(building, beside, 3), far), wetFrom(building, generator(building, beside, 4), far), "by the building at level " + far);
                assertTrue(wetFrom(rock, generator(rock, none, 3), far) > 50, "older worlds keep the rock's at level " + far);
                assertEquals(0, wetFrom(rock, generator(rock, none, 4), far), "by the rock at level " + far);
                assertTrue(wetFrom(tower, generator(tower, by, 3), far) > 20, "older worlds keep the tower's at level " + far);
                assertEquals(0, wetFrom(tower, generator(tower, by, 4), far), "by the tower at level " + far);
                assertEquals(wetFrom(flat, generator(flat, same, 3), far), wetFrom(flat, generator(flat, same, 4), far), "a pond on the plain at level " + far);
            }
        }
    }

    private static SyntheticWorld plain(java.util.function.DoubleBinaryOperator over, IntBinaryOperator cover) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -105.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        return new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> 500 + over.applyAsDouble(x, z), cover::applyAsInt);
    }
}
