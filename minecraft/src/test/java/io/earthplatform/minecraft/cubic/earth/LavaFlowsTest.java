package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The lava flows of relief v3 by themselves, over made ground. */
class LavaFlowsTest {
    private static final DoubleBinaryOperator CONE = (dx, dz) -> 300 + Math.max(0, 3000 - 0.3 * Math.hypot(dx, dz));

    private static LavaFlows flows(long seed) {
        return new LavaFlows(seed, new LavaFlows.Keep() {
            @Override public <V> V get(RotatingCache<Long, EarthGenerator.Shared<V>> kept, ConcurrentHashMap<Long, CompletableFuture<EarthGenerator.Shared<V>>> inFlight, long key, Supplier<V> make) {
                EarthGenerator.Shared<V> known = kept.get(key);
                if (known == null) kept.put(key, known = new EarthGenerator.Shared<>(make.get(), null));
                return known.value();
            }
        });
    }

    /** Every source lay on one diagonal of its cell, all arms turned right and young flows were always short, since all a flow's numbers were a fixed step apart. */
    @Test void nothingDrawnForAFlowSaysAnythingOfTheRest() {
        LavaFlows flows = flows(1234L);
        String[] names = {"x", "z", "length", "width", "age", "where it forks", "whether", "turn", "side", "arm", "bend", "the arm's bend", "i", "j"};
        int n = 200, all = n * n;
        double[][] drawn = new double[names.length][all];
        Set<Long> ids = new HashSet<>();
        int[] squares = new int[100];
        for (int k = 0; k < all; k++) {
            int i = k % n - 100, j = k / n - 100;
            LavaFlows.Source s = flows.source(i, j);
            double x = s.x() / LavaFlows.CELL - i, z = s.z() / LavaFlows.CELL - j;
            double[] of = {x, z, s.length(), s.wide(), s.age(), s.fork(), s.forks() ? 1 : 0, Math.abs(s.turn()), Math.signum(s.turn()), s.arm(), s.bend(), s.armBend(), i, j};
            for (int a = 0; a < of.length; a++) drawn[a][k] = of[a];
            squares[(int) (x * 10) * 10 + (int) (z * 10)]++;
            ids.add(s.flow());
            assertTrue(s.length() <= LavaFlows.LONGEST, "" + s);
        }
        assertEquals(all, ids.size());
        for (int count : squares) assertTrue(count > 300 && count < 500, "sources in a hundredth of their cells: " + count + " of " + all);
        for (int a = 0; a < names.length; a++) for (int b = a + 1; b < names.length; b++) {
            double r = correlation(drawn[a], drawn[b]);
            assertTrue(Math.abs(r) < 0.03, names[a] + " and " + names[b] + ": " + r);
        }
    }

    private static double correlation(double[] a, double[] b) {
        double ma = java.util.Arrays.stream(a).average().orElseThrow(), mb = java.util.Arrays.stream(b).average().orElseThrow(), ab = 0, aa = 0, bb = 0;
        for (int k = 0; k < a.length; k++) {
            ab += (a[k] - ma) * (b[k] - mb);
            aa += (a[k] - ma) * (a[k] - ma);
            bb += (b[k] - mb) * (b[k] - mb);
        }
        return ab / Math.sqrt(aa * bb);
    }

    /** The squares flows are gathered for are searched only so far: an arm that reached farther was cut off in a straight line. */
    @Test void noFlowIsCutOffBetweenSquares() {
        LavaFlows.Heights[] grounds = {(x, z) -> -0.2 * x, (x, z) -> 0.3 * z - 0.1 * x};
        int across = 0;
        for (LavaFlows.Heights ground : grounds) for (long seed : new long[] {3, 4}) {
            LavaFlows flows = flows(seed);
            for (int edge = -40; edge < 40; edge++) for (int along = -10000; along < 10000; along += 8) for (boolean east : new boolean[] {true, false}) {
                int at = edge * LavaFlows.TILE;
                LavaFlows.Over a = flows.over(ground, (p, q) -> 1, (p, q) -> 0, east ? at - 1 : along, east ? along : at - 1, 1);
                LavaFlows.Over b = flows.over(ground, (p, q) -> 1, (p, q) -> 0, east ? at : along, east ? along : at, 1);
                // A column well inside a flow has that flow or a younger one beside it.
                if (a != null && a.inside() > 3) { across++; assertTrue(b != null && b.age() <= a.age(), at + ", " + along + ": " + a + " then " + b); }
                if (b != null && b.inside() > 3) { across++; assertTrue(a != null && a.age() <= b.age(), at + ", " + along + ": " + b + " then " + a); }
            }
        }
        assertTrue(across > 100000, "" + across);
    }

    /** From 128-block voxels on no flow can show, and to find that out no height is read. */
    @Test void voxelsTooCoarseForAnyFlowReadNothing() {
        LavaFlows flows = flows(8L);
        LavaFlows.Heights none = (x, z) -> { throw new AssertionError("read a height"); };
        for (int voxel : new int[] {128, 256, 512}) for (int k = 0; k < 400; k++) assertNull(flows.over(none, none, (a, b) -> 0, k * 131, k * 77, voxel));
    }

    /** Flows found while a tile lacked its neighbour are for the meantime: all who read them lack it too, and once it is there they are found anew. */
    @Test void flowsOfUnfinishedHeightsAreFoundAnew() throws Exception {
        EarthShorelineTest.bootRegistries();
        try (var world = new EarthShorelineTest.SyntheticWorld((dx, dz) -> 100, (dx, dz) -> WorldCoverSource.BARE)) {
            EarthGenerator earth = world.generator;
            boolean[] come = {false};
            BooleanSupplier good = () -> !come[0];
            LavaFlows late = new LavaFlows(5L, new LavaFlows.Keep() {
                @Override public <V> V get(RotatingCache<Long, EarthGenerator.Shared<V>> kept, ConcurrentHashMap<Long, CompletableFuture<EarthGenerator.Shared<V>>> inFlight, long key, Supplier<V> make) {
                    return earth.shared(kept, inFlight, key, make).value();
                }
            });
            LavaFlows.Heights heights = (x, z) -> {
                if (!come[0]) earth.lacks(good);
                return come[0] ? -0.2 * x : 0.2 * z;
            };
            LavaFlows.Over[] first = new LavaFlows.Over[400];
            for (int pass = 0; pass < 2; pass++) for (int k = 0; k < 400; k++) {
                long mark = earth.lackMark();
                LavaFlows.Over over = late.over(heights, (x, z) -> 1, (x, z) -> 0, k % 20 * 90, k / 20 * 90, 1);
                assertNotEquals(mark, earth.lackMark(), "every reader lacks it, pass " + pass);
                if (pass == 0) first[k] = over; else assertEquals(first[k], over);
            }
            come[0] = true;
            LavaFlows whole = flows(5L);
            int other = 0;
            for (int k = 0; k < 400; k++) {
                LavaFlows.Over want = whole.over((x, z) -> -0.2 * x, (x, z) -> 1, (x, z) -> 0, k % 20 * 90, k / 20 * 90, 1);
                late.over(heights, (x, z) -> 1, (x, z) -> 0, k % 20 * 90, k / 20 * 90, 1);
                long mark = earth.lackMark();
                assertEquals(want, late.over(heights, (x, z) -> 1, (x, z) -> 0, k % 20 * 90, k / 20 * 90, 1));
                assertEquals(mark, earth.lackMark(), "nothing is lacking now");
                if (!java.util.Objects.equals(want, first[k])) other++;
            }
            assertTrue(other > 100, "" + other);
        }
    }

    /** Flows are lobes: they run downhill for a good way, are wider lower down than at the top, and most ground has one or none, not a row of stripes. */
    @Test void lavaRunsInLongLobesThatWidenDownhill() {
        LavaFlows flows = flows(1234L);
        LavaFlows.Heights cone = CONE::applyAsDouble;
        Map<Long, double[]> ends = new HashMap<>();
        Map<Long, Integer> columns = new HashMap<>();
        int covered = 0, all = 0;
        for (int x = -7000; x < 7000; x += 16) for (int z = -7000; z < 7000; z += 16) {
            double r = Math.hypot(x, z);
            if (r > 7000) continue;
            all++;
            LavaFlows.Over over = flows.over(cone, (a, b) -> 1, (a, b) -> 0, x, z, 1);
            if (over == null) continue;
            covered++;
            columns.merge(over.flow(), 1, Integer::sum);
            double[] e = ends.computeIfAbsent(over.flow(), k -> new double[] {1e9, 0, 0, 0});
            e[0] = Math.min(e[0], r);
            e[1] = Math.max(e[1], r);
        }
        assertTrue(covered > 0.25 * all && covered < 0.8 * all, covered + " of " + all);
        long longOnes = ends.values().stream().filter(e -> e[1] - e[0] > 1200).count();
        assertTrue(ends.size() > 60 && longOnes > 20, ends.size() + " flows, long " + longOnes);
        // Widths and lengths differ, or they would be painted stripes again.
        var sizes = columns.values().stream().sorted().toList();
        assertTrue(sizes.get(9 * sizes.size() / 10) > 4 * sizes.get(sizes.size() / 4), sizes.toString());
        // One flow by itself, on a plane: narrow at first, broad near its front, and round at its end.
        LavaFlows one = flows(77L);
        LavaFlows.Heights plane = (x, z) -> -0.2 * x;
        int wider = 0, narrower = 0, round = 0, blunt = 0;
        Map<Long, Map<Integer, Set<Integer>>> across = new HashMap<>();
        for (int x = 0; x < 6000; x += 16) for (int z = 0; z < 6000; z += 8) {
            LavaFlows.Over over = one.over(plane, (a, b) -> 1, (a, b) -> 0, x, z, 1);
            if (over != null) across.computeIfAbsent(over.flow(), k -> new java.util.TreeMap<>()).computeIfAbsent(x, k -> new HashSet<>()).add(z);
        }
        for (var flow : across.values()) {
            var rows = List.copyOf(flow.values());
            if (rows.size() < 40) continue;
            int top = rows.subList(2, 10).stream().mapToInt(Set::size).sum(), low = rows.subList(rows.size() - 14, rows.size() - 6).stream().mapToInt(Set::size).sum();
            if (low > top) wider++; else narrower++;
            // Not of those the square cuts off. A younger flow may lie over a front.
            if (((java.util.TreeMap<Integer, Set<Integer>>) flow).lastKey() > 5900) continue;
            if (rows.getLast().size() < 0.9 * rows.subList(rows.size() - 14, rows.size() - 6).stream().mapToInt(Set::size).max().orElseThrow() + 1) round++; else blunt++;
        }
        assertTrue(round > 5 * blunt && round > 5, "round fronts " + round + ", blunt " + blunt);
        assertTrue(wider > 3 * narrower && wider > 5, "wider below " + wider + ", narrower " + narrower);
    }

    /** One flow over a column whoever asks first, from whichever side, at every voxel that shows it. */
    @Test void aColumnHasOneFlowInAnyOrder() {
        LavaFlows.Heights cone = CONE::applyAsDouble, metres = (x, z) -> 1 + z * 1e-5;
        LavaFlows first = flows(5L), second = flows(5L);
        int n = 60;
        LavaFlows.Over[] a = new LavaFlows.Over[n * n], b = new LavaFlows.Over[n * n];
        for (int k = 0; k < n * n; k++) a[k] = first.over(cone, metres, (x, z) -> 0, k % n * 90 - 2700, k / n * 90 - 2700, 1);
        IntStream.range(0, n * n).parallel().map(k -> n * n - 1 - k).forEach(k -> b[k] = second.over(cone, metres, (x, z) -> 0, k % n * 90 - 2700, k / n * 90 - 2700, 1));
        int lava = 0;
        for (int k = 0; k < n * n; k++) {
            assertEquals(a[k], b[k]);
            LavaFlows.Over far = first.over(cone, metres, (x, z) -> 0, k % n * 90 - 2700, k / n * 90 - 2700, 8);
            if (a[k] == null) { assertSame(null, far); continue; }
            lava++;
        }
        assertTrue(lava > 500, "" + lava);
        // Level ground has no flows.
        for (int x = 0; x < 4000; x += 50) assertSame(null, flows(5L).over((p, q) -> 0.02 * p, metres, (p, q) -> 0, x, 300, 1));
    }

    /** How bright the game draws blackstone, smooth basalt, tuff and moss. */
    private static final Map<net.minecraft.world.level.block.Block, Integer> ROCKS = Map.of(net.minecraft.world.level.block.Blocks.BLACKSTONE, 0,
            net.minecraft.world.level.block.Blocks.SMOOTH_BASALT, 1, net.minecraft.world.level.block.Blocks.TUFF, 2, net.minecraft.world.level.block.Blocks.MOSS_BLOCK, 3);
    private static final double[] BRIGHT = {36, 72, 109, 109};

    /** Flows drop out as voxels grow. Hawaii's black lava turned to plain grey rock on the way out, and Etna darker. */
    @Test void farLavaIsOfTheSameRockAsNearLava() throws Exception {
        EarthShorelineTest.bootRegistries();
        LavaFlows.Heights mountain = (x, z) -> Math.max(0, 3300 - 0.3 * Math.hypot(x, z));
        for (boolean old : new boolean[] {false, true}) for (boolean quick : new boolean[] {false, true}) {
            double[] near = null;
            for (int level = 0; level <= 8; level++) {
                int voxel = 1 << level;
                // A quick stand-in follows no flow, and up close draws streaks instead.
                if (quick && level > 0 && LavaFlows.gone(voxel) == 0) continue;
                double[] seen = new double[4];
                int all = 0;
                for (int s = 0; s < 8; s++) {
                    LavaFlows flows = flows(40 + s);
                    MountainGround.Noise noise = new net.minecraft.world.level.levelgen.synth.SimplexNoise(new net.minecraft.world.level.levelgen.LegacyRandomSource(s))::getValue;
                    for (int x = -5600; x < 5600; x += 128) for (int z = -5600; z < 5600; z += 128) {
                        boolean far = quick && level > 0;
                        LavaFlows.Over over = far ? null : flows.over(mountain, (a, b) -> 1, noise, x, z, voxel);
                        seen[ROCKS.get(MountainGround.slope(noise, x, z, over, 0.3, far ? 1 : LavaFlows.gone(voxel), old, 0.3, voxel).getBlock())]++;
                        all++;
                    }
                }
                double bright = 0;
                for (int k = 0; k < 4; k++) bright += BRIGHT[k] * (seen[k] /= all);
                String said = (old ? "old" : "young") + (quick ? " quick" : "") + " lava at voxel " + voxel + ": brightness " + bright + ", " + java.util.Arrays.toString(seen);
                System.out.println(said);
                if (near == null) { near = new double[] {seen[0], seen[1], seen[2], seen[3], bright}; continue; }
                for (int k = 0; k < 4; k++) assertEquals(near[k], seen[k], 0.06, said);
                assertEquals(near[4], bright, 0.03 * near[4], said);
            }
        }
    }

    /** Patches cover as much ground as they are meant to only if smooth noise is ranked rightly. */
    @Test void smoothNoiseIsRankedEvenly() throws Exception {
        int[] tenths = new int[10];
        for (int s = 0; s < 8; s++) {
            var noise = new net.minecraft.world.level.levelgen.synth.SimplexNoise(new net.minecraft.world.level.levelgen.LegacyRandomSource(s));
            for (int k = 0; k < 40000; k++) tenths[Math.min(9, (int) (10 * MountainGround.rank(noise.getValue(k % 200 * 1.37, k / 200 * 1.73))))]++;
        }
        for (int n : tenths) assertEquals(32000, n, 1600, java.util.Arrays.toString(tenths));
        for (double v = -1; v < 1; v += 0.01) assertTrue(MountainGround.rank(v) <= MountainGround.rank(v + 0.01) && MountainGround.rank(v) >= 0 && MountainGround.rank(v + 0.01) <= 1, "" + v);
    }
}
