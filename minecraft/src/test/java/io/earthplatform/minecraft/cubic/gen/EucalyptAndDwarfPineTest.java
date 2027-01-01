package io.earthplatform.minecraft.cubic.gen;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.AfterAll;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The gum, dwarf pine, southern beech and podocarp shapes. */
class EucalyptAndDwarfPineTest {
    private static final int SEEDS = 500;
    private static final List<Species> FAR_SOUTH = List.of(Species.SOUTHERN_BEECH, Species.LENGA, Species.PODOCARP);
    private static final List<Species> NEW = List.of(Species.EUCALYPT, Species.MALLEE, Species.DWARF_PINE, Species.SNOW_GUM, Species.SOUTHERN_BEECH, Species.LENGA, Species.PODOCARP);
    /**
     * The nine earlier species' variants and 500 more seeds each, recorded on commit 9b3dc591, before the new shapes.
     */
    private static final String EARLIER = "bea56a6d18eb4bcf88507fb0a446cf94a6c941112e92b85d4b097a09dbd3e5b2";

    private static Map<TagKey<Block>, List<Holder<Block>>> tagsBefore;

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        SurfacePacketFixtures.biomes();
        // Trees only root in soil, and tags are empty until a world binds them.
        var registry = BuiltInRegistries.BLOCK;
        tagsBefore = io.earthplatform.minecraft.cubic.TestTags.held(registry);
        var tags = new HashMap<>(tagsBefore);
        tags.put(BlockTags.DIRT, List.of(registry.wrapAsHolder(Blocks.DIRT), registry.wrapAsHolder(Blocks.GRASS_BLOCK)));
        registry.bindTags(tags);
    }

    @AfterAll static void restoreTags() {
        if (tagsBefore != null) io.earthplatform.minecraft.cubic.TestTags.restore(BuiltInRegistries.BLOCK, tagsBefore);
    }

    private static int lowest(Species species) {
        return switch (species) { case EUCALYPT -> 14; case MALLEE, SNOW_GUM -> 5; case SOUTHERN_BEECH, LENGA -> 6; case PODOCARP -> 8; default -> 2; };
    }
    private static int highest(Species species) {
        return switch (species) { case EUCALYPT, SOUTHERN_BEECH, LENGA, PODOCARP -> 30; case MALLEE -> 8; case SNOW_GUM -> 12; default -> 2; };
    }
    /** Seeds tried at each height: fewer of the big southern trees, which come in 23 and more heights each. */
    private static int seeds(Species species) { return FAR_SOUTH.contains(species) ? 60 : SEEDS; }
    private static Tree kind(Species species) {
        return switch (species) { case DWARF_PINE, PODOCARP -> Tree.SPRUCE; case SOUTHERN_BEECH -> Tree.DARK_OAK; case LENGA -> Tree.OAK; default -> Tree.BIRCH; };
    }
    private static BlockPos root(Species species) { return species == Species.DWARF_PINE ? BlockPos.ZERO.below() : BlockPos.ZERO; }

    private static Map<BlockPos, BlockState> blocks(TreeShape shape) {
        Map<BlockPos, BlockState> out = new HashMap<>();
        shape.place(0, 0, 0, 0, 1L, false, 0, -32, -8, -32, 32, 64, 32, (x, z) -> -1,
                (x, y, z, state, kind) -> out.put(new BlockPos(x, y, z), state));
        assertEquals(shape.blocks(), out.size());
        return out;
    }

    private interface Check { void check(Species species, int height, TreeShape shape, Map<BlockPos, BlockState> blocks, String label); }

    private static void everyShape(List<Species> species, Check check) {
        for (Species s : species)
            for (int height = lowest(s); height <= highest(s); height++)
                for (int seed = 0; seed < seeds(s); seed++) {
                    TreeShape shape = RegionalTrees.growTall(seed * 0x9E3779B97F4A7C15L, s, height);
                    check.check(s, height, shape, blocks(shape), s + " seed " + seed + " height " + height);
                }
    }

    private static boolean leaf(BlockState state) { return state.getBlock() instanceof LeavesBlock; }
    private static boolean log(BlockState state) { return state.getBlock() instanceof RotatedPillarBlock; }

    @Test void eachShapeIsAsTallAsAsked() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            assertEquals(height, shape.height(), label);
            assertEquals(root(species).getY(), blocks.keySet().stream().mapToInt(BlockPos::getY).min().orElseThrow(), label);
        });
        for (Species s : NEW) {
            var heights = new ArrayList<Integer>();
            for (TreeShape shape : RegionalTrees.shapes(s)) heights.add(shape.height());
            assertEquals(lowest(s), Collections.min(heights), s + " shortest variant");
            assertEquals(highest(s), Collections.max(heights), s + " tallest variant");
            for (int seed = 0; seed < SEEDS; seed++) {
                int height = RegionalTrees.grow(seed, s).height();
                assertTrue(height >= lowest(s) && height <= highest(s), s + " seed " + seed + " height " + height);
            }
            assertThrows(IllegalArgumentException.class, () -> RegionalTrees.growTall(1, s, lowest(s) - 1));
            assertThrows(IllegalArgumentException.class, () -> RegionalTrees.growTall(1, s, highest(s) + 1));
        }
        assertThrows(IllegalArgumentException.class, () -> RegionalTrees.growTall(1, Species.PALM, 10));
    }

    @Test void theyUseOnlyTheirBlocks() {
        Set<Block> gum = Set.of(Blocks.ACACIA_LOG, Blocks.STRIPPED_BIRCH_LOG, Blocks.STRIPPED_BIRCH_WOOD, Blocks.BIRCH_LEAVES);
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            Set<Block> allowed = switch (species) {
                case DWARF_PINE, PODOCARP -> Set.of(Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES);
                case SOUTHERN_BEECH -> Set.of(Blocks.ACACIA_WOOD, Blocks.DARK_OAK_LOG, Blocks.DARK_OAK_WOOD, Blocks.DARK_OAK_LEAVES);
                case LENGA -> Set.of(Blocks.OAK_LOG, Blocks.OAK_WOOD, Blocks.OAK_LEAVES);
                default -> gum;
            };
            for (BlockState state : blocks.values()) assertTrue(allowed.contains(state.getBlock()), label + " " + state);
        });
    }

    @Test void eucalyptsAndMalleesHaveGreyFeetAndPaleStems() {
        everyShape(List.of(Species.EUCALYPT, Species.MALLEE), (species, height, shape, blocks, label) -> {
            int grey = 0;
            while (blocks.containsKey(new BlockPos(0, grey, 0)) && blocks.get(new BlockPos(0, grey, 0)).is(Blocks.ACACIA_LOG)) grey++;
            assertTrue(species == Species.EUCALYPT ? grey >= 1 && grey <= 2 : grey == 1, label + " grey foot " + grey);
            if (species == Species.EUCALYPT) assertTrue(blocks.get(new BlockPos(0, grey, 0)).is(Blocks.STRIPPED_BIRCH_LOG), label);
            for (var e : blocks.entrySet())
                assertTrue(!e.getValue().is(Blocks.ACACIA_LOG) || e.getKey().getY() < grey, label + " grey above the foot");
        });
    }

    @Test void eucalyptsStandBareForAboutHalfTheirHeight() {
        everyShape(List.of(Species.EUCALYPT), (species, height, shape, blocks, label) -> {
            int lowestLeaf = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getY()).min().orElseThrow();
            double share = lowestLeaf / (double) height;
            assertTrue(share >= 0.5 && share <= 0.65, label + " bare share " + share);
            for (BlockPos p : blocks.keySet())
                if (p.getY() < height / 2) assertTrue(p.getX() == 0 && p.getZ() == 0, label + " low branch at " + p);
        });
    }

    @Test void eucalyptCrownsAreOpenSeparateClumps() {
        Map<Integer, Integer> young = new TreeMap<>();
        everyShape(List.of(Species.EUCALYPT), (species, height, shape, blocks, label) -> {
            Set<BlockPos> leaves = new HashSet<>();
            blocks.forEach((p, s) -> { if (leaf(s)) leaves.add(p); });
            int minX = 99, maxX = -99, minZ = 99, maxZ = -99, minY = 99, maxY = -99;
            for (BlockPos p : leaves) {
                minX = Math.min(minX, p.getX()); maxX = Math.max(maxX, p.getX());
                minY = Math.min(minY, p.getY()); maxY = Math.max(maxY, p.getY());
                minZ = Math.min(minZ, p.getZ()); maxZ = Math.max(maxZ, p.getZ());
            }
            double filled = leaves.size() / (double) ((maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1));
            assertTrue(filled <= 0.33, label + " crown is a solid ball, filled " + filled);
            if (height < 20) young.merge(height, clumps(blocks), Integer::sum);
            else assertTrue(clumps(blocks) >= 2, label + " clumps " + clumps(blocks));
        });
        // The clumps of a small crown may touch in one tree, but not in most.
        young.forEach((height, sum) -> assertTrue(sum / (double) SEEDS >= 2, "mean clumps at " + height + " " + sum / (double) SEEDS));
    }

    /**
     * Grown eucalypts carry a full crown: enough leaves and separate clumps for their height, between a third and about
     * a half of it wide, and about as tall as wide or taller.
     */
    @Test void grownEucalyptsKeepAFullCrown() {
        Map<Integer, Integer> clumpsAt = new TreeMap<>();
        everyShape(List.of(Species.EUCALYPT), (species, height, shape, blocks, label) -> {
            if (height < 20) return;
            var xs = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getX()).summaryStatistics();
            var ys = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getY()).summaryStatistics();
            var zs = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getZ()).summaryStatistics();
            long leaves = xs.getCount();
            assertTrue(leaves >= (height >= 26 ? 170 : height >= 23 ? 140 : 80), label + " leaves " + leaves);
            int wide = Math.max(xs.getMax() - xs.getMin(), zs.getMax() - zs.getMin()) + 1, tall = ys.getMax() - ys.getMin() + 1;
            assertTrue(wide >= height / 3 && wide <= height / 2 + 4, label + " crown width " + wide);
            assertTrue(tall >= wide - 5, label + " crown " + wide + " wide, " + tall + " tall");
            int clumps = clumps(blocks);
            assertTrue(clumps >= (height >= 27 ? 5 : height >= 25 ? 4 : 2), label + " clumps " + clumps);
            clumpsAt.merge(height, clumps, Integer::sum);
        });
        clumpsAt.forEach((height, sum) -> {
            double mean = sum / (double) SEEDS;
            assertTrue(mean >= (height >= 27 ? 5.5 : height >= 25 ? 4.5 : 3.5), "mean clumps at " + height + " " + mean);
        });
    }

    /** Groups of at least five leaves that touch no other group by a face. */
    private static int clumps(Map<BlockPos, BlockState> blocks) {
        Set<BlockPos> leaves = new HashSet<>();
        blocks.forEach((p, s) -> { if (leaf(s)) leaves.add(p); });
        int clumps = 0;
        while (!leaves.isEmpty()) {
            var queue = new ArrayDeque<BlockPos>();
            queue.add(leaves.iterator().next());
            leaves.remove(queue.peek());
            int size = 0;
            while (!queue.isEmpty()) {
                BlockPos at = queue.poll();
                size++;
                for (Direction d : Direction.values()) if (leaves.remove(at.relative(d))) queue.add(at.relative(d));
            }
            if (size >= 5) clumps++;
        }
        return clumps;
    }

    @Test void malleesHaveSeveralStemsUnderAThinFlatCrown() {
        everyShape(List.of(Species.MALLEE), (species, height, shape, blocks, label) -> {
            long stems = blocks.entrySet().stream().filter(e -> log(e.getValue()) && e.getKey().getY() == height - 3).count();
            assertTrue(stems >= 3, label + " stems " + stems);
            var leafYs = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getY()).summaryStatistics();
            assertTrue(leafYs.getMax() - leafYs.getMin() <= 2, label + " crown layers " + leafYs);
            int width = blocks.keySet().stream().mapToInt(BlockPos::getX).max().orElseThrow()
                    - blocks.keySet().stream().mapToInt(BlockPos::getX).min().orElseThrow() + 1;
            int depth = blocks.keySet().stream().mapToInt(BlockPos::getZ).max().orElseThrow()
                    - blocks.keySet().stream().mapToInt(BlockPos::getZ).min().orElseThrow() + 1;
            assertTrue(Math.max(width, depth) >= 4, label + " spread " + width + "x" + depth);
        });
    }

    /** From straight above: the percent of a tree's columns whose highest block is wood. */
    private static double bareFromAbove(Map<BlockPos, BlockState> blocks) {
        Map<BlockPos, BlockPos> tops = new HashMap<>();
        blocks.keySet().forEach(p -> tops.merge(new BlockPos(p.getX(), 0, p.getZ()), p, (a, b) -> a.getY() > b.getY() ? a : b));
        return 100.0 * tops.values().stream().filter(p -> log(blocks.get(p))).count() / tops.size();
    }

    /** The same looking down at 45 degrees from the south, which a flight over the woods sees, trunk and all. */
    private static double bareAslant(Map<BlockPos, BlockState> blocks) {
        Map<BlockPos, BlockPos> front = new HashMap<>();
        blocks.keySet().forEach(p -> front.merge(new BlockPos(p.getX(), p.getY() - p.getZ(), 0), p, (a, b) -> a.getY() > b.getY() ? a : b));
        return 100.0 * front.values().stream().filter(p -> log(blocks.get(p))).count() / front.size();
    }

    @Test void gumsAreAllCrownFromAbove() {
        for (Species gum : List.of(Species.EUCALYPT, Species.MALLEE, Species.SNOW_GUM)) {
            double[] sum = new double[4];
            everyShape(List.of(gum), (species, height, shape, blocks, label) -> {
                double bare = bareFromAbove(blocks);
                sum[0] += bare;
                sum[1]++;
                sum[2] = Math.max(sum[2], bare);
                sum[3] += bareAslant(blocks);
            });
            System.out.printf("%s wood seen from above: mean %.2f%%, most %.2f%%; looking down at 45 degrees: mean %.1f%%%n", gum, sum[0] / sum[1], sum[2], sum[3] / sum[1]);
            assertTrue(sum[2] < 5, gum + " " + sum[2]);
            // Looking down at a slant a snow gum's stems show under its crown, but the crown stays most of the tree.
            if (gum == Species.SNOW_GUM) assertTrue(sum[3] / sum[1] < 12, gum + " " + sum[3] / sum[1]);
        }
    }

    /** A eucalypt's limb is single blocks in steps, never a wall of them: few blocks of its wood touch two others by a face. */
    @Test void gumLimbsAreThin() {
        everyShape(List.of(Species.EUCALYPT), (species, height, shape, blocks, label) -> {
            long wood = blocks.values().stream().filter(EucalyptAndDwarfPineTest::log).count();
            assertTrue(wood <= height * 2.8, label + " wood " + wood);
        });
    }

    /**
     * The low gums stand on several pale stems of full logs. Fences joined into rails where stems came side by side, so
     * no tree has a block that joins, and no log of one lies side by side with another.
     */
    @Test void lowGumStemsNeverJoin() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            for (BlockState state : blocks.values()) {
                Block block = state.getBlock();
                assertFalse(block instanceof FenceBlock || block instanceof WallBlock || block instanceof IronBarsBlock || block == Blocks.CHAIN, label + " " + state);
            }
            if (species != Species.MALLEE && species != Species.SNOW_GUM) return;
            for (var e : blocks.entrySet()) if (log(e.getValue())) for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockState beside = blocks.get(e.getKey().relative(d));
                assertFalse(beside != null && log(beside), label + " side by side at " + e.getKey() + " " + d);
            }
        });
    }

    /** Two to four stems spread like a vase from a snow gum's one stump, three or four from a mallee's. */
    @Test void lowGumStemsSpreadFromOneStump() {
        everyShape(List.of(Species.MALLEE, Species.SNOW_GUM), (species, height, shape, blocks, label) -> {
            long first = blocks.entrySet().stream().filter(e -> e.getKey().getY() == 1 && log(e.getValue())).count();
            assertTrue(first >= (species == Species.MALLEE ? 3 : 2) && first <= 4, label + " stems " + first);
            assertEquals(1, blocks.entrySet().stream().filter(e -> e.getKey().getY() == 0 && log(e.getValue())).count(), label + " stumps");
        });
    }

    /** Old beech forest is open underneath: a grown tree's crown leaves four blocks clear, and the young stay. */
    @Test void grownSouthernTreesStandClearOfTheFloor() {
        int[] young = new int[1];
        everyShape(FAR_SOUTH, (species, height, shape, blocks, label) -> {
            int lowest = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getY()).min().orElseThrow();
            if (height >= 9) assertTrue(lowest >= 4, label + " leaves from " + lowest);
            else if (lowest < 4) young[0]++;
        });
        assertTrue(young[0] > 0, "no young trees left");
    }

    /** Snow gums are low and wide with a deep crown, not a flat cap on bare posts. */
    @Test void snowGumsHaveALowWideCrownOnSeveralStems() {
        everyShape(List.of(Species.SNOW_GUM), (species, height, shape, blocks, label) -> {
            var ys = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getY()).summaryStatistics();
            var xs = blocks.keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
            var zs = blocks.keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
            assertTrue(ys.getMin() <= height * 0.45 + 0.5, label + " crown starts at " + ys.getMin());
            int wide = Math.max(xs.getMax() - xs.getMin(), zs.getMax() - zs.getMin()) + 1;
            assertTrue(wide >= Math.min(height * 0.6, 7), label + " " + wide + " wide");
        });
    }

    /** Southern beech and podocarp have deep crowns, about as deep as wide or deeper once grown, on one trunk, and no flat cap. */
    @Test void southernTreesHaveDeepCrowns() {
        everyShape(FAR_SOUTH, (species, height, shape, blocks, label) -> {
            var ys = blocks.entrySet().stream().filter(e -> leaf(e.getValue())).mapToInt(e -> e.getKey().getY()).summaryStatistics();
            var xs = blocks.keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
            var zs = blocks.keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
            int deep = ys.getMax() - ys.getMin() + 1, wide = Math.max(xs.getMax() - xs.getMin(), zs.getMax() - zs.getMin()) + 1;
            if (height >= 20) assertTrue(deep >= wide * 0.75, label + " crown " + wide + " wide, " + deep + " deep");
            assertTrue(deep >= height * 0.45, label + " crown " + deep + " deep");
            long top = blocks.keySet().stream().filter(p -> p.getY() == height - 1).count();
            assertEquals(1, top, label + " a rounded head");
            assertEquals(0, bareFromAbove(blocks), label);
        });
    }

    /** Mats creep: one block high but for a few tufts, ragged, with gaps, over a root in the ground. */
    @Test void dwarfPinesAreLowRaggedMatsOverTheirRoot() {
        int[] sum = new int[4];
        everyShape(List.of(Species.DWARF_PINE), (species, height, shape, blocks, label) -> {
            assertTrue(shape.creeping());
            var xs = blocks.keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
            var zs = blocks.keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
            int width = xs.getMax() - xs.getMin() + 1, depth = zs.getMax() - zs.getMin() + 1;
            long low = blocks.keySet().stream().filter(p -> p.getY() == 0).count(), high = blocks.keySet().stream().filter(p -> p.getY() == 1).count();
            assertTrue(low >= 4 && width <= 7 && depth <= 7, label + " " + low + " in " + width + "x" + depth);
            if (low == (long) width * depth) sum[3]++;
            assertTrue(blocks.get(BlockPos.ZERO.below()).is(Blocks.SPRUCE_LOG) && leaf(blocks.get(BlockPos.ZERO)), label);
            for (var e : blocks.entrySet()) if (leaf(e.getValue())) assertTrue(e.getValue().getValue(LeavesBlock.PERSISTENT), label);
            sum[0] += (int) low;
            sum[1] += (int) high;
            sum[2] += width * depth;
        });
        System.out.println("Dwarf pine: " + sum[0] / SEEDS + " columns a mat of " + sum[2] / SEEDS + " in its box, " + 100 * sum[1] / sum[0] + "% two high");
        assertTrue(sum[1] < sum[0] * 0.3, "mostly one block high");
        assertTrue(sum[0] < sum[2] * 0.7, "ragged");
        assertTrue(sum[3] * 50 < SEEDS, sum[3] + " neat boxes");
    }

    /** On any slope a mat still lies on the ground of each column it covers, and never hangs or is buried. */
    @Test void dwarfPineMatsLieOnTheSlope() {
        for (int rise = -2; rise <= 2; rise++) {
            int by = rise;
            for (TreeShape shape : RegionalTrees.shapes(Species.DWARF_PINE)) {
                Map<BlockPos, BlockState> out = new HashMap<>(), cut = new HashMap<>();
                java.util.function.IntBinaryOperator ground = (x, z) -> 63 + Math.floorDiv(x * by, 2);
                shape.place(0, 64, 0, 1, 1L, true, 0, -32, 0, -32, 31, 127, 31, ground, (x, y, z, state, kind) -> out.put(new BlockPos(x, y, z), state));
                for (int cx = 1; cx >= -2; cx--) for (int cy = 7; cy >= 0; cy--) for (int cz = -2; cz < 2; cz++)
                    shape.place(0, 64, 0, 1, 1L, true, 0, cx << 4, cy << 4, cz << 4, (cx << 4) + 15, (cy << 4) + 15, (cz << 4) + 15, ground, (x, y, z, state, kind) -> assertEquals(null, cut.put(new BlockPos(x, y, z), state)));
                assertEquals(out, cut);
                long lying = 0;
                for (var e : out.entrySet()) {
                    BlockPos p = e.getKey();
                    int over = p.getY() - ground.applyAsInt(p.getX(), p.getZ());
                    if (leaf(e.getValue())) assertTrue(over == 1 || over == 2 && leaf(out.get(p.below())), "slope " + by + " needles " + over + " over the ground");
                    if (leaf(e.getValue()) && over == 1) lying++;
                    assertTrue(p.getY() <= 63 + shape.top() + 1, "above what the ceiling allows");
                }
                assertTrue(lying >= 4, "slope " + by + ": " + lying);
            }
        }
    }

    @Test void nothingFloats() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            // A mat's gaps may part it, but the ground holds it.
            if (species == Species.DWARF_PINE) return;
            // A gum's thin limbs and stems climb by the edges of their blocks.
            List<BlockPos> beside = new ArrayList<>();
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                int off = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                if (off == 1 || off == 2 && (species == Species.EUCALYPT || species == Species.SNOW_GUM || species == Species.MALLEE)) beside.add(new BlockPos(dx, dy, dz));
            }
            for (boolean woodOnly : new boolean[] {true, false}) {
                Set<BlockPos> left = new HashSet<>();
                blocks.forEach((p, s) -> { if (!woodOnly || log(s)) left.add(p); });
                var queue = new ArrayDeque<BlockPos>();
                assertTrue(left.remove(root(species)) && log(blocks.get(root(species))), label + " not rooted");
                queue.add(root(species));
                while (!queue.isEmpty()) {
                    BlockPos at = queue.poll();
                    for (BlockPos d : beside) if (left.remove(at.offset(d))) queue.add(at.offset(d));
                }
                assertTrue(left.isEmpty(), label + (woodOnly ? " floating wood " : " floating blocks ") + left);
            }
        });
    }

    @Test void leavesDoNotDecay() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            // Its needles are persistent, which its own test checks.
            if (species == Species.DWARF_PINE) return;
            Map<BlockPos, Integer> distance = new HashMap<>();
            var queue = new ArrayDeque<BlockPos>();
            blocks.forEach((p, s) -> {
                if (!s.is(BlockTags.LOGS) && !log(s)) return;
                distance.put(p, 0);
                queue.add(p);
            });
            while (!queue.isEmpty()) {
                BlockPos at = queue.poll();
                for (Direction d : Direction.values()) {
                    BlockPos next = at.relative(d);
                    if (!blocks.containsKey(next) || !leaf(blocks.get(next)) || distance.containsKey(next)) continue;
                    distance.put(next, distance.get(at) + 1);
                    queue.add(next);
                }
            }
            blocks.forEach((p, s) -> {
                if (!leaf(s)) return;
                assertFalse(s.getValue(LeavesBlock.PERSISTENT), label);
                assertTrue(distance.getOrDefault(p, 7) <= 6, label + " leaf out of reach at " + p);
                assertEquals(distance.get(p), s.getValue(LeavesBlock.DISTANCE), label + " " + p);
            });
        });
    }

    @Test void theyStayWellInsideTheGeneratorsReach() {
        Map<Species, Integer> widest = new HashMap<>();
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            int reach = blocks.keySet().stream().mapToInt(p -> Math.max(Math.abs(p.getX()), Math.abs(p.getZ()))).max().orElseThrow();
            widest.merge(species, reach, Math::max);
            assertTrue(reach <= Trees.REACH, label);
            assertTrue(shape.height() < Trees.TALLEST, label);
        });
        System.out.println("widest reach " + widest);
        assertTrue(widest.get(Species.EUCALYPT) <= 10, widest.toString());
        assertTrue(widest.get(Species.MALLEE) <= 6, widest.toString());
        assertTrue(widest.get(Species.DWARF_PINE) <= 3, widest.toString());
        assertTrue(widest.get(Species.SNOW_GUM) <= 7, widest.toString());
        for (Species s : FAR_SOUTH) assertTrue(widest.get(s) <= 9, widest.toString());
    }

    @Test void farLeavesMatchNearLeaves() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            Block far = Vegetation.leaves(kind(species)).getBlock();
            assertTrue(blocks.values().stream().anyMatch(EucalyptAndDwarfPineTest::leaf), label);
            for (BlockState state : blocks.values()) if (leaf(state)) assertEquals(far, state.getBlock(), label);
        });
    }

    @Test void theSameSeedGrowsTheSameTree() {
        for (Species s : NEW)
            for (int height = lowest(s); height <= highest(s); height++)
                for (int seed = 0; seed < seeds(s); seed++)
                    assertEquals(blocks(RegionalTrees.growTall(seed, s, height)), blocks(RegionalTrees.growTall(seed, s, height)));
    }

    /** A shape cut into cubes, asked for in any order, is the shape placed whole. */
    @Test void cubesInAnyOrderCutNothing() {
        Random random = new Random(1);
        int[] count = {0};
        everyShape(NEW, (s, height, shape, blocks, label) -> {
            int t = count[0]++ & 3, ox = random.nextInt(64) - 32, oy = random.nextInt(64) - 32, oz = random.nextInt(64) - 32;
            Map<BlockPos, BlockState> whole = new HashMap<>(), cut = new HashMap<>();
            shape.place(ox, oy, oz, t, 1L, false, 0, ox - 64, oy - 64, oz - 64, ox + 64, oy + 64, oz + 64, (x, z) -> oy - 1,
                    (x, y, z, state, kind) -> whole.put(new BlockPos(x, y, z), state));
            List<BlockPos> cubes = new ArrayList<>();
            for (int cx = (ox - 16) >> 4; cx <= (ox + 16) >> 4; cx++)
                for (int cy = (oy >> 4) - 1; cy <= (oy + 40) >> 4; cy++)
                    for (int cz = (oz - 16) >> 4; cz <= (oz + 16) >> 4; cz++) cubes.add(new BlockPos(cx, cy, cz));
            Collections.shuffle(cubes, random);
            for (BlockPos c : cubes) {
                int x0 = c.getX() << 4, y0 = c.getY() << 4, z0 = c.getZ() << 4;
                shape.place(ox, oy, oz, t, 1L, false, 0, x0, y0, z0, x0 + 15, y0 + 15, z0 + 15, (x, z) -> oy - 1,
                        (x, y, z, state, kind) -> assertEquals(null, cut.put(new BlockPos(x, y, z), state)));
            }
            assertEquals(shape.blocks(), whole.size());
            assertEquals(whole, cut, label + " turn " + t);
        });
    }

    /** The same through the tree layer of a generator, each cube asked by a tree layer that has seen no other. */
    @Test void plantedForestsAreTheSameWhicheverCubeAsksFirst() {
        var biomes = SurfacePacketFixtures.biomes();
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        for (Species species : NEW) {
            Tree kind = kind(species) == Tree.BIRCH ? Tree.OAK : kind(species);
            var surface = new Surface(biomes.getHolderOrThrow(Biomes.FOREST), grass, Blocks.DIRT.defaultBlockState(),
                    60, 0, 0, 0, 0, false, kind);
            var gen = new SurfaceGenerator(0, biomes, RandomSource.create(0)) {
                @Override protected boolean customTrees() { return true; }
                @Override protected RegionalTrees.Species regionalTree(int x, int z, int y, Surface s, Tree k, long roll) { return species; }
                @Override protected void ground(int x, int z, int[] out) { out[0] = 65; out[1] = DRY; }
                @Override protected Surface surface(int x, int z, int ground, int water, int slope) { return surface; }
                @Override public String id() { return "test_" + species; }
                @Override public int seaLevel() { return 63; }
                @Override protected int shoreLevel() { return 63; }
                @Override protected boolean emeralds(int maxGround) { return false; }
            };
            Map<BlockPos, String> whole = new HashMap<>(), cut = new HashMap<>();
            var trees = new Trees(gen);
            trees.place(-32, 64, -32, 31, 111, 31, false, (x, y, z, state, k) -> whole.put(new BlockPos(x, y, z), state.toString()));
            List<BlockPos> cubes = new ArrayList<>();
            for (int cx = -2; cx < 2; cx++) for (int cy = 4; cy < 7; cy++) for (int cz = -2; cz < 2; cz++) cubes.add(new BlockPos(cx, cy, cz));
            Collections.shuffle(cubes, new Random(2));
            for (BlockPos c : cubes) {
                int x0 = c.getX() << 4, y0 = c.getY() << 4, z0 = c.getZ() << 4;
                new Trees(gen).place(x0, y0, z0, x0 + 15, y0 + 15, z0 + 15, false,
                        (x, y, z, state, k) -> cut.put(new BlockPos(x, y, z), state.toString()));
            }
            assertTrue(whole.size() > 100, species + " planted " + whole.size());
            assertEquals(whole, cut, species.name());
        }
    }

    /** Mats stop at the bank of a pond and the edge of rock, needles and snow alike, also where a cube's border runs through. */
    @Test void dwarfPineCreepsOverDrySoilOnly() {
        var biomes = SurfacePacketFixtures.biomes();
        var snowy = biomes.getHolderOrThrow(Biomes.SNOWY_TAIGA);
        var dirt = Blocks.DIRT.defaultBlockState();
        var turf = new Surface(snowy, Blocks.GRASS_BLOCK.defaultBlockState(), dirt, 170, 10, 0, 0, 0, false);
        var rock = new Surface(snowy, Blocks.STONE.defaultBlockState(), Blocks.STONE.defaultBlockState(), 0, 0, 0, 0, 0, false);
        // A pond a block or two deep, full to its bank, and a strip of rock, each across the cube borders at 0 and 16.
        java.util.function.BiPredicate<Integer, Integer> pond = (x, z) -> x >= -5 && x < 6 && z >= -5 && z < 6, strip = (x, z) -> x >= 14 && x < 18;
        int[] asked = new int[1];
        var gen = new SurfaceGenerator(0, biomes, RandomSource.create(0)) {
            @Override protected boolean customTrees() { return true; }
            @Override protected RegionalTrees.Species regionalTree(int x, int z, int y, Surface s, Tree k, long roll) { return Species.DWARF_PINE; }
            @Override protected void ground(int x, int z, int[] out) { out[0] = pond.test(x, z) ? 64 - (x & 1) : 65; out[1] = pond.test(x, z) ? 65 : DRY; }
            @Override protected Surface surface(int x, int z, int ground, int water, int slope) { asked[0]++; return strip.test(x, z) ? rock : pond.test(x, z) ? new Surface(snowy, dirt, dirt, 0, 0, 0, 0, 0, false) : turf; }
            @Override public String id() { return "test_pond"; }
            @Override public int seaLevel() { return 63; }
            @Override protected int shoreLevel() { return 63; }
            @Override protected boolean emeralds(int maxGround) { return false; }
        };
        Map<BlockPos, String> whole = new HashMap<>(), cut = new HashMap<>();
        new Trees(gen).place(-32, 48, -32, 31, 95, 31, false, (x, y, z, state, k) -> whole.put(new BlockPos(x, y, z), state.toString()));
        for (int cx = 1; cx >= -2; cx--) for (int cy = 3; cy < 6; cy++) for (int cz = 1; cz >= -2; cz--) {
            int x0 = cx << 4, y0 = cy << 4, z0 = cz << 4;
            new Trees(gen).place(x0, y0, z0, x0 + 15, y0 + 15, z0 + 15, false, (x, y, z, state, k) -> cut.put(new BlockPos(x, y, z), state.toString()));
        }
        assertEquals(whole, cut);
        long atBank = whole.keySet().stream().filter(p -> pond.test(p.getX() - 1, p.getZ()) || pond.test(p.getX() + 1, p.getZ()) || strip.test(p.getX() - 1, p.getZ()) || strip.test(p.getX() + 1, p.getZ())).count();
        assertTrue(atBank > 20, "mats reach the edges: " + atBank);
        assertTrue(whole.values().stream().anyMatch(s -> s.contains("minecraft:snow")), "snow lies on them");
        assertEquals(List.of(), whole.keySet().stream().filter(p -> pond.test(p.getX(), p.getZ())).toList(), "in the pond");
        assertEquals(List.of(), whole.keySet().stream().filter(p -> strip.test(p.getX(), p.getZ())).toList(), "on the rock");
        // Voxels of two blocks and more draw no mats, so planting them for those asks nothing of the ground under them.
        var trees = new Trees(gen);
        trees.place(-32, 48, -32, 31, 95, 31, false, false, (x, y, z, state, k) -> { throw new AssertionError("a mat afar"); });
        int planting = asked[0];
        trees.place(-32, 48, -32, 31, 95, 31, false, false, (x, y, z, state, k) -> {});
        assertEquals(planting, asked[0]);
        trees.place(-32, 48, -32, 31, 95, 31, false, (x, y, z, state, k) -> {});
        assertTrue(asked[0] > planting + 100, "the soil is asked for when the mats are drawn: " + (asked[0] - planting));
    }

    /** Far terrain knows a tree by its kind alone, so what a kind may grow has to have that kind's leaves. */
    @Test void aKindOnlyGrowsShapesWithItsOwnLeaves() {
        for (Species species : Species.values()) {
            int kinds = 0;
            for (Tree kind : Tree.values()) {
                TreeShape[] shapes = RegionalTrees.shapes(species, kind);
                assertEquals(shapes.length > 0, RegionalTrees.grows(species, kind));
                if (shapes.length > 0) kinds++;
                for (TreeShape shape : shapes) shape.place(0, 0, 0, 0, 1L, false, 0, -32, -32, -32, 32, 64, 32, (x, z) -> -1, (x, y, z, state, k) -> {
                    if (leaf(state)) assertEquals(Vegetation.leaves(kind).getBlock(), state.getBlock(), species + " as " + kind);
                });
            }
            assertTrue(kinds > 0, species + " grows from no kind");
        }
        for (Tree kind : List.of(Tree.OAK, Tree.DARK_OAK, Tree.JUNGLE, Tree.ACACIA, Tree.SPRUCE, Tree.BIRCH)) {
            assertEquals(kind == Tree.BIRCH, RegionalTrees.grows(Species.EUCALYPT, kind));
            assertEquals(kind == Tree.BIRCH, RegionalTrees.grows(Species.MALLEE, kind));
            for (Species s : NEW) assertEquals(kind == kind(s), RegionalTrees.grows(s, kind), s + " as " + kind);
        }
    }

    /** The tallest shape, with snow on it, is within what the generator looks up for: 34 blocks and two. */
    @Test void theTallestRegionalShapeIsWithinTheLimit() {
        for (Species species : Species.values()) for (TreeShape shape : RegionalTrees.shapes(species))
            assertTrue(shape.height() + 1 < Trees.TALLEST, species + " " + shape.height());
        for (int canopy : new int[]{0, 3, 20, -1}) assertEquals(canopy == 0 ? 17 : 70, Trees.effectiveTrees(70, canopy));
    }

    @Test void earlierSpeciesGrowAsBefore()
 throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Species species : Species.values()) {
            if (NEW.contains(species) || species.name().startsWith("TROPICAL_") || species.name().startsWith("CONIFER")) continue;
            for (TreeShape shape : RegionalTrees.shapes(species)) add(digest, shape);
            for (long seed = 0; seed < SEEDS; seed++) add(digest, RegionalTrees.grow(seed * 0x9E3779B97F4A7C15L, species));
        }
        assertEquals(EARLIER, HexFormat.of().formatHex(digest.digest()));
    }

    private static void add(MessageDigest digest, TreeShape shape) {
        TreeMap<Long, String> blocks = new TreeMap<>();
        shape.place(0, 0, 0, 0, 1L, false, 0, -32, -8, -32, 32, 64, 32, (x, z) -> -1,
                (x, y, z, state, kind) -> blocks.put(BlockPos.asLong(x, y, z), state.toString() + kind));
        digest.update((blocks.toString() + shape.height()).getBytes(StandardCharsets.UTF_8));
    }
}
