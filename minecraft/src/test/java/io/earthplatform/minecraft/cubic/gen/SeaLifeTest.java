package io.earthplatform.minecraft.cubic.gen;

import java.util.Arrays;
import java.util.List;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shapes of reefs, meadows and kelp, and how they are planted. */
class SeaLifeTest {
    private static final SimplexNoise SIMPLEX = new SimplexNoise(new LegacyRandomSource(42));
    private static final SeaLife.Noise NOISE = SIMPLEX::getValue;
    /** Chunks along a side of the sea bed planted here, and its depth. */
    private static final int SIDE = 24, DEPTH = 10;

    /** What a generator answers for a column, or null for none. */
    private interface Life { SeaLife.Growth at(int x, int z); }

    /** Plants a flat sand bed, and gives every column's blocks from the bed up. */
    private static BlockState[][] planted(ResourceKey<Biome> key, Life life) { return planted(key, DEPTH, life); }

    private static BlockState[][] planted(ResourceKey<Biome> key, int deep, Life life) {
        var biomes = SurfacePacketFixtures.biomes();
        var sand = Blocks.SAND.defaultBlockState();
        var bed = new SurfaceGenerator.Surface(biomes.getHolderOrThrow(key), sand, sand, 0, 0, 0, 0, 0, false);
        var generator = new SurfaceGenerator(42, biomes, RandomSource.create(42)) {
            @Override protected void ground(int x, int z, int[] out) { out[0] = 0; out[1] = deep; }
            @Override protected Surface surface(int x, int z, int ground, int water, int slope) { return bed; }
            @Override protected SeaLife.Growth seaLife(Surface surface, int x, int z, int depth, int water) {
                assertEquals(deep, water, "the level the water stands at");
                return life == null ? super.seaLife(surface, x, z, depth, water) : life.at(x, z);
            }
            @Override public String id() { return "test_sea_life"; }
            @Override public int seaLevel() { return deep; }
            @Override protected int shoreLevel() { return deep; }
            @Override protected boolean emeralds(int maxGround) { return false; }
        };
        int[] height = new int[18 * 18], water = new int[18 * 18];
        Arrays.fill(water, deep);
        var surfaces = new SurfaceGenerator.Surface[256];
        Arrays.fill(surfaces, bed);
        var all = new BlockState[SIDE * 16 * SIDE * 16][];
        var vegetation = new Vegetation(generator);
        for (int cz = 0; cz < SIDE; cz++) for (int cx = 0; cx < SIDE; cx++) {
            var section = new LevelChunkSection(biomes);
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                section.setBlockState(x, 0, z, sand, false);
                for (int y = 1; y <= deep; y++) section.setBlockState(x, y, z, Blocks.WATER.defaultBlockState(), false);
            }
            vegetation.decorate(section, cx * 16, 0, cz * 16, height, water, surfaces);
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                var column = new BlockState[deep];
                for (int y = 0; y < deep; y++) column[y] = section.getBlockState(x, y + 1, z);
                all[(cz * 16 + z) * SIDE * 16 + cx * 16 + x] = column;
            }
        }
        return all;
    }

    private static boolean coral(BlockState[] column) { return column[0].toString().contains("coral"); }
    private static boolean kelp(BlockState[] column) { return column[0].is(Blocks.KELP) || column[0].is(Blocks.KELP_PLANT); }
    private static boolean grass(BlockState[] column) { return column[0].is(Blocks.SEAGRASS) || column[0].is(Blocks.TALL_SEAGRASS); }

    /** Of the places where a reef ends going east, the share that lie on the lines of squares of four. */
    private static double onLines(BlockState[][] bed) {
        int side = SIDE * 16, ends = 0, lines = 0;
        for (int z = 0; z < side; z++) for (int x = 1; x < side; x++) if (coral(bed[z * side + x]) != coral(bed[z * side + x - 1])) {
            ends++;
            if (x % 4 == 0) lines++;
        }
        assertTrue(ends > 500, "reefs to measure: " + ends);
        return lines / (double) ends;
    }

    private static SeaLife.Growth reefs(int x, int z) {
        double reef = SeaLife.reef(NOISE, x, z, DEPTH, 1, 0, 0);
        return reef > 0 ? new SeaLife.Growth(SeaLife.height(NOISE, x, z, DEPTH, reef), SeaLife.kind(NOISE, x, z, x * 31L + z), 0, 0)
                : new SeaLife.Growth(-1, 0, (int) (760 * SeaLife.meadow(NOISE, x, z, DEPTH, reef)), 0);
    }

    @Test void aGeneratorThatAnswersNothingKeepsTheStrewingAsItWas() {
        // Taken with the code from before there was anything to answer.
        assertEquals(WARM, hash(planted(Biomes.WARM_OCEAN, null)));
        assertEquals(MILD, hash(planted(Biomes.OCEAN, null)));
        assertEquals(1, onLines(planted(Biomes.WARM_OCEAN, null)), "every reef of it is a square of four");
    }
    private static final int WARM = -498628133, MILD = 284788864;

    private static int hash(BlockState[][] bed) {
        int hash = 1;
        for (var column : bed) for (var block : column) hash = 31 * hash + block.toString().hashCode();
        return hash;
    }

    @Test void waterStandsOverCoralHoweverHighItIsAskedFor() {
        for (var column : planted(Biomes.WARM_OCEAN, (x, z) -> new SeaLife.Growth(DEPTH + 5, 1, 0, 0))) {
            assertTrue(column[DEPTH - 3].is(SeaLife.coralBlock(1).getBlock()));
            assertFalse(column[DEPTH - 2].is(SeaLife.coralBlock(1).getBlock()));
            assertTrue(column[DEPTH - 1].is(Blocks.WATER), "the sea's surface stays clear");
        }
    }

    @Test void waterTooShallowForCoralKeepsItsSurface() {
        for (int deep = 1; deep <= 3; deep++) for (int asked : new int[] {0, 1, 5}) {
            int corals = 0;
            for (var column : planted(Biomes.WARM_OCEAN, deep, (x, z) -> new SeaLife.Growth(asked, 1, 0, 0))) {
                assertTrue(column[column.length - 1].is(Blocks.WATER), deep + " deep: " + column[column.length - 1]);
                if (coral(column)) corals++;
            }
            assertEquals(deep > 1, corals > 0, "coral " + deep + " deep");
        }
    }

    @Test void bladesOfSeagrassStandOnlyWhereThereIsLightAndNoReefBy() {
        assertEquals(6, SeaLife.seagrass(20, -1, 0));
        assertEquals(766, SeaLife.seagrass(5, Double.NEGATIVE_INFINITY, 1));
        for (int depth : new int[] {1, 21, 40, 3000}) assertEquals(0, SeaLife.seagrass(depth, -1, 0), "none at " + depth);
        assertEquals(0, SeaLife.seagrass(10, -0.1, 0), "none in the sand round a reef");
    }

    @Test void reefsAreInNoSquaresAndOfMixedKinds() {
        var bed = planted(Biomes.WARM_OCEAN, SeaLifeTest::reefs);
        assertEquals(0.25, onLines(bed), 0.04, "a reef ends anywhere");
        int[] kinds = new int[SeaLife.KINDS], heights = new int[4];
        int corals = 0;
        for (var column : bed) {
            for (int kind = 0; kind < kinds.length; kind++) if (column[0].is(SeaLife.coralBlock(kind).getBlock())) kinds[kind]++;
            if (!coral(column)) continue;
            corals++;
            int blocks = 0;
            while (blocks < 3 && column[blocks].toString().contains("coral_block")) blocks++;
            heights[blocks]++;
            assertFalse(column[DEPTH - 1].toString().contains("coral"), "it stays under water");
        }
        assertTrue(corals > bed.length / 10, "reefs: " + corals + " of " + bed.length);
        for (int blocks : heights) assertTrue(blocks > corals / 50, "of every height: " + Arrays.toString(heights));
        for (int kind : kinds) assertTrue(kind > corals / 25, "of every kind: " + Arrays.toString(kinds));
    }

    @Test void spursRunDownTheSlope() {
        // The bed falls to the east: going down along a spur, coral ends seldom; going across, often.
        int down = 0, across = 0, corals = 0;
        for (int z = 0; z < 400; z++) for (int x = 0; x < 400; x++) {
            boolean here = SeaLife.reef(NOISE, x, z, DEPTH, 1, 0.08, 0) > 0;
            if (here) corals++;
            if (here != SeaLife.reef(NOISE, x + 1, z, DEPTH, 1, 0.08, 0) > 0) down++;
            if (here != SeaLife.reef(NOISE, x, z + 1, DEPTH, 1, 0.08, 0) > 0) across++;
        }
        assertTrue(corals > 160_000 / 8, "reefs: " + corals);
        assertTrue(across > 3 * down, across + " ends across the slope, " + down + " down it");
    }

    @Test void poorerWaterHasFewerReefsAndNoneHasNone() {
        int[] corals = new int[3];
        double[] shares = {1, 0.6, 0};
        for (int k = 0; k < 3; k++) for (int z = 0; z < 6000; z += 15) for (int x = 0; x < 6000; x += 15) {
            if (SeaLife.reef(NOISE, x, z, DEPTH, shares[k], 0, 0) > 0) corals[k]++;
            assertFalse(SeaLife.reef(NOISE, x, z, SeaLife.REEF_FOOT + 1, 1, 0, 0) > 0 || SeaLife.reef(NOISE, x, z, SeaLife.REEF_TOP - 1, 1, 0, 0) > 0);
        }
        assertTrue(corals[0] > 160_000 / 5 && corals[0] < 160_000 * 3 / 5, "reefs, and sand between them: " + corals[0]);
        assertTrue(corals[1] < corals[0] / 2 && corals[1] > 0 && corals[2] == 0, Arrays.toString(corals));
    }

    @Test void seagrassGrowsInMeadowsWithBareSandBetween() {
        // Over the old strewing every square of sixteen had about as much as any other: a third.
        int thick = 0, bare = 0, all = 0;
        for (int z = 0; z < 42_000; z += 211) for (int x = 0; x < 42_000; x += 211) {
            double sum = 0;
            for (int k = 0; k < 16; k++) sum += SeaLife.meadow(NOISE, x + k % 4 * 4, z + k / 4 * 4, 4, Double.NEGATIVE_INFINITY) / 16;
            all++;
            if (sum > 0.85) thick++;
            if (sum < 0.05) bare++;
        }
        assertTrue(thick > all / 5 && bare > all / 5, thick + " squares of meadow and " + bare + " of sand among " + all);
        assertTrue(thick + bare > all * 0.6, "and few that are neither: " + (all - thick - bare));
        assertEquals(0, SeaLife.meadow(NOISE, 7, 9, 4, 0.2), "none on a reef");
        for (int x = 0; x < 400; x++) assertEquals(0, SeaLife.meadow(NOISE, x, 9, 21, Double.NEGATIVE_INFINITY), "none where it is dark");
    }

    @Test void whatIsAnsweredIsPlanted() {
        for (var bed : List.of(planted(Biomes.WARM_OCEAN, (x, z) -> new SeaLife.Growth(-1, 0, 0, 0)), planted(Biomes.OCEAN, (x, z) -> new SeaLife.Growth(-1, 0, 0, 0))))
            for (var column : bed) assertTrue(column[0].is(Blocks.WATER), "bare sand is bare, whatever the biome");
        int grass = 0, kelp = 0, side = SIDE * 16;
        var bed = planted(Biomes.OCEAN, (x, z) -> x < side / 2 ? new SeaLife.Growth(-1, 0, 500, 0) : new SeaLife.Growth(-1, 0, 0, 200));
        for (int k = 0; k < bed.length; k++) {
            boolean west = k % side < side / 2;
            if (grass(bed[k])) { grass++; assertTrue(west); }
            if (kelp(bed[k])) { kelp++; assertFalse(west); }
        }
        assertEquals(0.5, grass / (bed.length / 2.0), 0.02);
        assertEquals(0.2, kelp / (bed.length / 2.0), 0.02);
    }
}
