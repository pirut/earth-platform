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
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The eucalypt, mallee and dwarf pine shapes. */
class EucalyptAndDwarfPineTest {
    private static final int SEEDS = 500;
    private static final List<Species> NEW = List.of(Species.EUCALYPT, Species.MALLEE, Species.DWARF_PINE);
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
        tagsBefore = registry.getTags().collect(Collectors.toMap(p -> p.getFirst(), p -> p.getSecond().stream().toList()));
        var tags = new HashMap<>(tagsBefore);
        tags.put(BlockTags.DIRT, List.of(registry.wrapAsHolder(Blocks.DIRT), registry.wrapAsHolder(Blocks.GRASS_BLOCK)));
        registry.bindTags(tags);
    }

    @AfterAll static void restoreTags() {
        if (tagsBefore != null) BuiltInRegistries.BLOCK.bindTags(tagsBefore);
    }

    private static int lowest(Species species) { return species == Species.EUCALYPT ? 14 : species == Species.MALLEE ? 5 : 2; }
    private static int highest(Species species) { return species == Species.EUCALYPT ? 30 : species == Species.MALLEE ? 8 : 2; }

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
                for (int seed = 0; seed < SEEDS; seed++) {
                    TreeShape shape = RegionalTrees.growTall(seed * 0x9E3779B97F4A7C15L, s, height);
                    check.check(s, height, shape, blocks(shape), s + " seed " + seed + " height " + height);
                }
    }

    private static boolean leaf(BlockState state) { return state.getBlock() instanceof LeavesBlock; }
    private static boolean log(BlockState state) { return state.getBlock() instanceof RotatedPillarBlock; }

    @Test void eachShapeIsAsTallAsAsked() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            assertEquals(height, shape.height(), label);
            assertEquals(0, blocks.keySet().stream().mapToInt(BlockPos::getY).min().orElseThrow(), label);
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
            Set<Block> allowed = species == Species.DWARF_PINE ? Set.of(Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES) : gum;
            for (BlockState state : blocks.values()) assertTrue(allowed.contains(state.getBlock()), label + " " + state);
        });
    }

    @Test void eucalyptsAndMalleesHaveGreyFeetAndPaleStems() {
        everyShape(List.of(Species.EUCALYPT, Species.MALLEE), (species, height, shape, blocks, label) -> {
            int grey = 0;
            while (blocks.containsKey(new BlockPos(0, grey, 0)) && blocks.get(new BlockPos(0, grey, 0)).is(Blocks.ACACIA_LOG)) grey++;
            assertTrue(species == Species.EUCALYPT ? grey >= 1 && grey <= 2 : grey == 1, label + " grey foot " + grey);
            assertTrue(blocks.get(new BlockPos(0, grey, 0)).is(Blocks.STRIPPED_BIRCH_LOG), label);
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
        for (Species gum : List.of(Species.EUCALYPT, Species.MALLEE)) {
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
        }
    }

    /** A limb is single blocks in steps, never a wall of them: few blocks of its wood touch two others by a face. */
    @Test void gumLimbsAreThin() {
        everyShape(List.of(Species.EUCALYPT, Species.MALLEE), (species, height, shape, blocks, label) -> {
            long wood = blocks.values().stream().filter(EucalyptAndDwarfPineTest::log).count();
            assertTrue(wood <= (species == Species.EUCALYPT ? height * 2.8 : height * 5), label + " wood " + wood);
        });
    }

    @Test void dwarfPinesAreLowRaggedAndHideTheirLog() {
        Set<Integer> widths = new HashSet<>();
        everyShape(List.of(Species.DWARF_PINE), (species, height, shape, blocks, label) -> {
            var xs = blocks.keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
            var zs = blocks.keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
            int width = xs.getMax() - xs.getMin() + 1, depth = zs.getMax() - zs.getMin() + 1;
            assertTrue(width >= 3 && width <= 4 && depth >= 3 && depth <= 4, label + " " + width + "x" + depth);
            widths.add(width);
            widths.add(depth);
            long foot = blocks.keySet().stream().filter(p -> p.getY() == 0).count();
            assertTrue(foot < (long) width * depth, label + " square foot");
            for (var e : blocks.entrySet()) {
                assertTrue(e.getKey().getY() <= 1, label);
                if (!log(e.getValue())) continue;
                for (Direction d : Direction.values())
                    if (d != Direction.DOWN) assertTrue(blocks.containsKey(e.getKey().relative(d)), label + " bare log " + d);
            }
        });
        assertEquals(Set.of(3, 4), widths);
    }

    @Test void nothingFloats() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            // A gum's thin limbs climb by the edges of their blocks.
            List<BlockPos> beside = new ArrayList<>();
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                int off = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                if (off == 1 || off == 2 && species != Species.DWARF_PINE) beside.add(new BlockPos(dx, dy, dz));
            }
            for (boolean woodOnly : new boolean[] {true, false}) {
                Set<BlockPos> left = new HashSet<>();
                blocks.forEach((p, s) -> { if (!woodOnly || log(s)) left.add(p); });
                var queue = new ArrayDeque<BlockPos>();
                assertTrue(left.remove(BlockPos.ZERO) && log(blocks.get(BlockPos.ZERO)), label + " not rooted");
                queue.add(BlockPos.ZERO);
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
    }

    @Test void farLeavesMatchNearLeaves() {
        everyShape(NEW, (species, height, shape, blocks, label) -> {
            Block far = Vegetation.leaves(species == Species.DWARF_PINE ? Tree.SPRUCE : Tree.BIRCH).getBlock();
            assertTrue(blocks.values().stream().anyMatch(EucalyptAndDwarfPineTest::leaf), label);
            for (BlockState state : blocks.values()) if (leaf(state)) assertEquals(far, state.getBlock(), label);
        });
    }

    @Test void theSameSeedGrowsTheSameTree() {
        for (Species s : NEW)
            for (int height = lowest(s); height <= highest(s); height++)
                for (int seed = 0; seed < SEEDS; seed++)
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
            Tree kind = species == Species.DWARF_PINE ? Tree.SPRUCE : Tree.OAK;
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

    /** On ground rising one block a block the needles uphill lie in it; the rest must still reach the log, or they decay. */
    @Test void dwarfPineLeavesReachTheirLogOnASlope() {
        everyShape(List.of(Species.DWARF_PINE), (species, height, shape, blocks, label) -> {
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                Set<BlockPos> left = new HashSet<>();
                for (BlockPos p : blocks.keySet()) {
                    // The ground's top under a column, level with the block below the log at the log.
                    double ground = -1 + (p.getX() * dx + p.getZ() * dz) / Math.max(1, Math.sqrt(dx * dx + dz * dz));
                    if (p.equals(BlockPos.ZERO) || p.getY() > Math.round(ground)) left.add(p);
                }
                assertTrue(left.size() >= 3, label);
                var queue = new ArrayDeque<BlockPos>();
                Map<BlockPos, Integer> distance = new HashMap<>(Map.of(BlockPos.ZERO, 0));
                left.remove(BlockPos.ZERO);
                queue.add(BlockPos.ZERO);
                while (!queue.isEmpty()) {
                    BlockPos at = queue.poll();
                    for (Direction d : Direction.values()) if (left.remove(at.relative(d))) {
                        distance.put(at.relative(d), distance.get(at) + 1);
                        queue.add(at.relative(d));
                    }
                }
                assertTrue(left.isEmpty(), label + " rising " + dx + ", " + dz + " cuts off " + left);
                assertTrue(Collections.max(distance.values()) <= 6, label);
            }
        });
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
            assertEquals(kind == Tree.SPRUCE, RegionalTrees.grows(Species.DWARF_PINE, kind));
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
            if (NEW.contains(species)) continue;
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
