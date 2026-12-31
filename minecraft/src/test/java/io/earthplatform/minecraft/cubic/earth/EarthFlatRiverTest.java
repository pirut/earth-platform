package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import java.util.Arrays;
import java.util.TreeSet;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A wide flat river with treetops in it is no drowned valley in worlds with {@code earth.hydrology=v4}; a reservoir over its old valley still is. */
@Timeout(120)
class EarthFlatRiverTest {
    private static final int SPAN = 24, DRY = EarthGenerator.DRY, SEA = EarthGenerator.SEA;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /** Water from row 5 to 18 with columns of treetops in it, so many each time, and shores of a height. */
    private static EarthGenerator.SteppedWater window(int treetops, float shores, boolean flatRivers) {
        float[] water = new float[SPAN * SPAN], ground = new float[SPAN * SPAN];
        Arrays.fill(water, Float.NaN);
        Arrays.fill(ground, Float.NaN);
        for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) {
            if (j < 5 || j > 18) ground[j * SPAN + i] = shores;
            else water[j * SPAN + i] = i % 10 < treetops ? 20 + i % 3 * 3 : 8 + i % 2 * 0.4F;
        }
        return EarthGenerator.drownedGround(SPAN, water, ground, new boolean[SPAN * SPAN], () -> {}, new boolean[SPAN * SPAN],
                (wi, wj, di, dj) -> ground[dj * SPAN + di], new IntArrayFIFOQueue(), true, 64, flatRivers);
    }

    @Test
    void flatWaterUnderLowShoresIsNoDrownedValley() {
        assertNull(window(3, 12, true).sunk());
        float[] before = window(3, 12, false).sunk();
        assertNotNull(before, "older worlds keep theirs");
        assertEquals(12, before[10 * SPAN + 5], "as high as its shores");
    }

    @Test
    void waterFarUnderItsShoresOrMostlyNotLevelStaysDrowned() {
        assertNotNull(window(3, 17, true).sunk(), "a valley floor, filled 9 m deep since");
        assertNotNull(window(6, 12, true).sunk(), "less than half of it level");
    }

    @Test
    void halfOfTheWaterLevelAndShoresAsHighAsADropAreEnough() {
        assertTrue(EarthGenerator.flatRiver(new double[] {7, 8.2, 8.8, 9, 30, 40}, 17));
        assertFalse(EarthGenerator.flatRiver(new double[] {7, 8.2, 8.8, 9, 30, 40}, 17.2));
        assertFalse(EarthGenerator.flatRiver(new double[] {7, 7.9, 8.8, 9, 30, 40}, 9));
    }

    private static int[] surface(SyntheticWorld world, int hydrology, int half, int step) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        int side = 2 * half / step;
        int[] all = new int[side * side];
        IntStream.range(0, side * side).parallel().forEach(k -> {
            int[] out = new int[2];
            generator.ground(world.homeX - half + k % side * step, world.homeZ - half + k / side * step, out);
            all[k] = out[1];
        });
        return all;
    }

    private static TreeSet<Integer> levels(int[] surface) {
        TreeSet<Integer> levels = new TreeSet<>();
        for (int level : surface) if (level != DRY) levels.add(level);
        return levels;
    }

    /** A river 3 km wide from one side of the world to the other, so that it is no lake, with the water as told between its banks. */
    private static final IntBinaryOperator RIVER = (x, z) -> Math.abs(z) < 1500 ? WorldCoverSource.WATER : WorldCoverSource.TREE_COVER;

    @Test
    void aFloodedForestDoesNotLiftTheRiver() throws Exception {
        DoubleBinaryOperator metres = (x, z) -> Math.abs(z) >= 1500 ? 34 : Math.floorMod((int) Math.floor(x / 200), 5) == 0 && Math.abs(z) < 900 ? 48 : 30;
        try (SyntheticWorld world = new SyntheticWorld(metres, RIVER)) {
            int[] older = surface(world, 3, 1000, 25);
            assertTrue(Arrays.stream(older).filter(level -> level > SEA + 30 && level <= SEA + 34).count() * 3 > older.length, "older worlds lift it toward the trees on its banks: " + levels(older));
            int[] now = surface(world, 4, 1000, 25);
            assertEquals(SEA + 30, levels(now).first());
            assertTrue(Arrays.stream(now).filter(level -> level == SEA + 30).count() * 2 > now.length, "the river lies where it was seen: " + levels(now));
        }
    }

    @Test
    void aReservoirOverItsOldValleyKeepsItsShoresLevel() throws Exception {
        // From the old river, 300 blocks wide, the valley climbs in terraces to today's shores.
        DoubleBinaryOperator metres = (x, z) -> Math.abs(z) >= 1500 ? 122 : 30 + 10 * Math.floor(Math.max(0, Math.abs(z) - 150) / 150);
        try (SyntheticWorld world = new SyntheticWorld(metres, RIVER)) {
            int[] before = surface(world, 3, 1000, 25), now = surface(world, 4, 1000, 25);
            assertEquals(levels(before), levels(now));
            assertTrue(levels(now).first() >= SEA + 100, "at its shores: " + levels(now));
        }
    }
}
