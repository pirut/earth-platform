package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

class FarSharpnessTest {
    @Test void sharpnessScalesTheHoleButNeverTheReach() {
        float reach = Far.reach();
        try {
            Far.sharpness(1.0);
            assertEquals(Far.detail(), Far.hole());
            Far.sharpness(0.7);
            assertTrue(Far.hole() < Far.detail());
            Far.sharpness(1.6);
            assertTrue(Far.hole() > Far.detail());
            assertEquals(reach, Far.reach());
            // However sharp the normal choices, the coarsest level keeps a ring of its own.
            Far.sharpness(Far.EXTREME_SCALE);
            assertTrue(Far.hole() < Far.outer());
            // The extreme ones may cover it, and requests stay inside the server's slack.
            Far.sharpness(100);
            assertEquals(Far.MAX_HOLE, Far.hole());
            assertTrue(2 * Far.hole() + 2 <= Far.SLACK);
            assertTrue(2 * (2 * Far.MAX_DETAIL + 1) + 2 <= Far.SLACK);
            Far.sharpness(0);
            assertEquals(4, Far.hole());
        } finally {
            Far.sharpness(1.0);
        }
    }

    @Test void finerLevelsFillTheirParentsMiddle() {
        try {
            for (double scale : new double[] {0.7, 1.0, 1.3, 1.6, 2.0}) {
                Far.sharpness(scale);
                int[] count = new int[Far.MAX_LEVEL + 1];
                Far.around(12_345, -6_789, key -> count[Far.level(key)]++);
                int side = 4 * Far.hole() + 2;
                for (int level = Far.MIN_LEVEL; level < Far.MAX_LEVEL; level++) assertEquals(side * side, count[level]);
                assertEquals((2 * Far.outer() + 1) * (2 * Far.outer() + 1), count[Far.MAX_LEVEL]);
            }
        } finally {
            Far.sharpness(1.0);
        }
    }

    /**
     * Whether a column is kept around a position answers as going over them all does, for every
     * sharpness, finest level and position, near every edge of every level's square.
     */
    @Test void keptAnswersAsAroundGives() {
        java.util.Random random = new java.util.Random(77);
        try {
            for (double scale : new double[] {0.7, 1.0, 1.6, 2.0, 3.0, 4.0}) {
                Far.sharpness(scale);
                int hole = Far.hole();
                for (int round = 0; round < 6; round++) {
                    int bx = random.nextInt(4_000_000) - 2_000_000, bz = random.nextInt(4_000_000) - 2_000_000;
                    int finest = Far.MIN_LEVEL + random.nextInt(Far.MAX_LEVEL - Far.MIN_LEVEL + 1);
                    LongOpenHashSet planned = new LongOpenHashSet();
                    int[] count = new int[1];
                    Far.around(bx, bz, finest, hole, key -> { planned.add(key); count[0]++; });
                    // No column twice, so a count of them is the plan's size.
                    assertEquals(planned.size(), count[0]);
                    for (long key : planned) assertTrue(Far.kept(key, bx, bz, finest, hole));
                    // Every column of each level's square and of a margin two columns wide round it,
                    // and round the player's column for the levels below the finest.
                    for (int level = Far.MIN_LEVEL - 1; level <= Far.MAX_LEVEL; level++) {
                        int minX = Far.column(bx, level), maxX = minX, minZ = Far.column(bz, level), maxZ = minZ;
                        for (long key : planned) {
                            if (Far.level(key) != level) continue;
                            minX = Math.min(minX, Far.x(key)); maxX = Math.max(maxX, Far.x(key));
                            minZ = Math.min(minZ, Far.z(key)); maxZ = Math.max(maxZ, Far.z(key));
                        }
                        for (int z = minZ - 2; z <= maxZ + 2; z++) for (int x = minX - 2; x <= maxX + 2; x++) {
                            long key = Far.key(level, x, z);
                            assertEquals(planned.contains(key), Far.kept(key, bx, bz, finest, hole), "scale " + scale + " level " + level);
                        }
                    }
                }
            }
        } finally {
            Far.sharpness(1.0);
        }
    }

    /**
     * With a coarser level the finest drawn, whether a column is replaced by finer ones asks where
     * the camera is only at the column's own level, and never at or below the finest: anywhere in
     * one column of the level above the finest, every column answers the same. The far walk relies
     * on it to wait for the camera to leave that column (FarRenderer's far.coarseWalks).
     */
    @Test void refinedAboveTheFinestOnlyAsksTheColumnAboveIt() {
        java.util.Random random = new java.util.Random(91);
        try {
            for (double scale : new double[] {0.7, 1.0, 2.0, 4.0}) {
                Far.sharpness(scale);
                for (int round = 0; round < 40; round++) {
                    int finest = Far.MIN_LEVEL + random.nextInt(Far.MAX_LEVEL - Far.MIN_LEVEL);
                    int width = Far.width(finest + 1);
                    int bx = random.nextInt(4_000_000) - 2_000_000, bz = random.nextInt(4_000_000) - 2_000_000;
                    // Elsewhere in the camera's column of the level above the finest, its corners included.
                    int ox = Math.floorDiv(bx, width) * width + (round % 4 == 0 ? 0 : round % 4 == 1 ? width - 1 : random.nextInt(width));
                    int oz = Math.floorDiv(bz, width) * width + (round % 4 == 2 ? 0 : round % 4 == 3 ? width - 1 : random.nextInt(width));
                    for (int level = Far.MIN_LEVEL; level <= Far.MAX_LEVEL; level++) {
                        int reach = Far.hole(level) + 3, cx = Far.column(bx, level), cz = Far.column(bz, level);
                        for (int z = cz - reach; z <= cz + reach; z++) for (int x = cx - reach; x <= cx + reach; x++) {
                            boolean refined = Far.refined(level, x, z, bx, bz, finest);
                            assertEquals(refined, Far.refined(level, x, z, ox, oz, finest), "scale " + scale + " level " + level + " finest " + finest);
                            if (level <= finest) assertTrue(!refined);
                        }
                    }
                }
            }
        } finally {
            Far.sharpness(1.0);
        }
    }

    /**
     * At every choice, extreme ones included, the drawn columns (the ones no finer level replaces)
     * cover the coarsest square exactly once, each replaced column's four children are asked for,
     * and the coarsest level keeps its outer ring.
     */
    @Test void drawnColumnsTileTheCoarsestSquare() {
        int bx = 12_345, bz = -6_789;
        try {
            for (double scale : new double[] {1.0, 1.3, 2.0, 3.0, 4.0}) {
                Far.sharpness(scale);
                LongOpenHashSet planned = new LongOpenHashSet();
                Far.around(bx, bz, planned::add);
                long area = 0;
                for (long key : planned) {
                    int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                    if (Far.refined(level, x, z, bx, bz)) {
                        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++)
                            assertTrue(planned.contains(Far.key(level - 1, 2 * x + dx, 2 * z + dz)), "scale " + scale);
                    } else {
                        area += (long) Far.width(level) * Far.width(level);
                    }
                    // Nothing past the coarsest square.
                    int shift = Far.MAX_LEVEL - level;
                    assertTrue(x >> shift >= Far.column(bx, Far.MAX_LEVEL) - Far.outer() && x >> shift <= Far.column(bx, Far.MAX_LEVEL) + Far.outer());
                    assertTrue(z >> shift >= Far.column(bz, Far.MAX_LEVEL) - Far.outer() && z >> shift <= Far.column(bz, Far.MAX_LEVEL) + Far.outer());
                }
                // The coarsest level keeps its outer ring, so the horizon never waits on finer levels.
                for (int x = -Far.outer(); x <= Far.outer(); x++)
                    assertTrue(!Far.refined(Far.MAX_LEVEL, Far.column(bx, Far.MAX_LEVEL) + x, Far.column(bz, Far.MAX_LEVEL) + Far.outer(), bx, bz), "scale " + scale);
                long side = (2L * Far.outer() + 1) * Far.width(Far.MAX_LEVEL);
                assertEquals(side * side, area, "scale " + scale);
            }
        } finally {
            Far.sharpness(1.0);
        }
    }

    /** The far distance changes while playing: the reach and every level's square follow at once, and go back. */
    @Test void detailChangesTheReachWhilePlaying() {
        int before = Far.detail();
        try {
            for (int detail : new int[] {4, 11, 24, 48}) {
                Far.detail(detail);
                Far.sharpness(1.3);
                assertEquals(detail, Far.detail());
                assertEquals(2 * detail + 1, Far.outer());
                assertEquals((2 * detail + 1) * (float) Far.width(Far.MAX_LEVEL), Far.reach());
                assertEquals(Far.hole(1.3, detail), Far.hole());
                assertTrue(Far.hole() < Far.outer());
                int outer = Far.outer(), hole = Far.hole(), bx = 98_765, bz = -43_210;
                LongOpenHashSet keys = new LongOpenHashSet();
                Far.around(bx, bz, Far.MIN_LEVEL, hole, outer, keys::add);
                int[] count = new int[Far.MAX_LEVEL + 1];
                for (long key : keys) {
                    count[Far.level(key)]++;
                    assertTrue(Far.kept(key, bx, bz, Far.MIN_LEVEL, hole, outer));
                    // What a client asks for at any distance, the server is willing to make.
                    assertTrue(Far.near(key, bx, bz));
                    assertTrue(Far.inReach(key, bx, bz));
                }
                assertEquals((2 * outer + 1) * (2 * outer + 1), count[Far.MAX_LEVEL]);
                // One ring past the square is not kept.
                assertTrue(!Far.kept(Far.key(Far.MAX_LEVEL, Far.column(bx, Far.MAX_LEVEL) + outer + 1, Far.column(bz, Far.MAX_LEVEL)), bx, bz, Far.MIN_LEVEL, hole, outer));
            }
            // The sharpness last set carries over to a new distance.
            Far.detail(11);
            Far.sharpness(1.6);
            Far.detail(20);
            assertEquals(Far.hole(1.6, 20), Far.hole());
            Far.detail(1000);
            assertEquals(Far.MAX_DETAIL, Far.detail());
            Far.detail(0);
            assertEquals(4, Far.detail());
        } finally {
            Far.detail(before);
            Far.sharpness(1.0);
        }
    }

    @Test void level0HoleCapsAtMaxBlockHoleAndTilesCleanly() {
        int bx = 12_345, bz = -6_789;
        try {
            for (double scale : new double[] {0.7, 1.0, 1.6, 2.0, 3.0, 4.0}) {
                Far.sharpness(scale);
                int expectedL1Hole = Math.min(Far.hole(), Far.MAX_BLOCK_HOLE);
                assertEquals(expectedL1Hole, Far.hole(Far.MIN_LEVEL), "scale " + scale);
                assertTrue(Far.hole(Far.MIN_LEVEL) <= Far.MAX_BLOCK_HOLE);
                int hole = Far.hole(), outer = Far.outer();
                LongOpenHashSet planned = new LongOpenHashSet();
                int[] count = new int[Far.MAX_LEVEL + 1];
                Far.around(bx, bz, Far.FINEST_LEVEL, hole, outer, key -> {
                    planned.add(key);
                    count[Far.level(key)]++;
                });
                int expectedL0Side = 4 * expectedL1Hole + 2;
                assertEquals(expectedL0Side * expectedL0Side, count[Far.FINEST_LEVEL], "L0 count at scale " + scale);
                long area = 0;
                for (long key : planned) {
                    assertTrue(Far.kept(key, bx, bz, Far.FINEST_LEVEL, hole, outer));
                    int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                    if (Far.refined(level, x, z, bx, bz, Far.FINEST_LEVEL, hole, outer)) {
                        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
                            assertTrue(planned.contains(Far.key(level - 1, 2 * x + dx, 2 * z + dz)), "scale " + scale);
                        }
                    } else {
                        area += (long) Far.width(level) * Far.width(level);
                    }
                }
                // Margin outside L0 square is not kept.
                int minL0X = Integer.MAX_VALUE, maxL0X = Integer.MIN_VALUE;
                for (long key : planned) if (Far.level(key) == Far.FINEST_LEVEL) {
                    minL0X = Math.min(minL0X, Far.x(key));
                    maxL0X = Math.max(maxL0X, Far.x(key));
                }
                assertTrue(!Far.kept(Far.key(Far.FINEST_LEVEL, minL0X - 1, Far.column(bz, Far.FINEST_LEVEL)), bx, bz, Far.FINEST_LEVEL, hole, outer));
                assertTrue(!Far.kept(Far.key(Far.FINEST_LEVEL, maxL0X + 1, Far.column(bz, Far.FINEST_LEVEL)), bx, bz, Far.FINEST_LEVEL, hole, outer));
                long side = (2L * outer + 1) * Far.width(Far.MAX_LEVEL);
                assertEquals(side * side, area, "full coarsest square tiled with L0 at scale " + scale);
            }
        } finally {
            Far.sharpness(1.0);
        }
    }

    private static final double[] SCALES = {1.0, 1.3, 1.6, 2.0, 3.0, 4.0};

    /** The middle each level keeps is the sharpness's alone past the default distance, and up to it what it always was. */
    @Test void theHoleAtEveryDetailAndSharpness() {
        for (double scale : SCALES) {
            for (int detail = 4; detail <= Far.MAX_DETAIL; detail++) {
                long expected = scale > 2.0 ? Math.clamp(Math.round(11 * scale), 25, Far.MAX_HOLE)
                        : Math.clamp(Math.round(Math.min(detail, 11) * scale), 4, Math.min(2 * detail, Far.NORMAL_DETAIL));
                assertEquals(expected, Far.hole(scale, detail), "scale " + scale + " detail " + detail);
            }
        }
    }

    /**
     * A distance changed while playing leaves no gap and no column over another, and past the default only the coarsest
     * level grows or shrinks: every level inside it keeps the columns it had.
     */
    @Test void aDistanceChangedWhilePlayingMovesOnlyTheEdge() {
        int before = Far.detail(), bx = 12_345, bz = -6_789;
        try {
            for (double scale : new double[] {1.0, 1.3, 1.6, 2.0}) {
                Far.detail(Far.DEFAULT_DETAIL);
                Far.sharpness(scale);
                LongOpenHashSet inside = new LongOpenHashSet();
                Far.around(bx, bz, key -> { if (Far.level(key) < Far.MAX_LEVEL) inside.add(key); });
                for (int detail : new int[] {22, 48, 12, 11, 24}) {
                    Far.detail(detail);
                    LongOpenHashSet planned = new LongOpenHashSet(), now = new LongOpenHashSet();
                    Far.around(bx, bz, planned::add);
                    long area = 0;
                    for (long key : planned) {
                        int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                        if (level < Far.MAX_LEVEL) now.add(key);
                        if (!Far.refined(level, x, z, bx, bz)) area += (long) Far.width(level) * Far.width(level);
                        else for (int side = 0; side < 4; side++)
                            assertTrue(planned.contains(Far.key(level - 1, 2 * x + (side & 1), 2 * z + (side >> 1))));
                    }
                    long side = (2L * Far.outer() + 1) * Far.width(Far.MAX_LEVEL);
                    assertEquals(side * side, area, "scale " + scale + " detail " + detail);
                    assertEquals(inside, now, "inside the coarsest level, scale " + scale + " detail " + detail);
                }
            }
        } finally {
            Far.detail(before);
            Far.sharpness(1.0);
        }
    }

    /** What the server takes for the edge a farther distance added is what the client does, at every sharpness. */
    @Test void serverAndClientAgreeOnTheEdgeAtEverySharpness() {
        for (double scale : new double[] {1.3, 1.6, 2.0, 3.0, 4.0}) {
            int hole = Far.hole(scale, Far.DEFAULT_DETAIL), outer = 2 * 24 + 1;
            for (int[] at : new int[][] {{8, 8}, {-1, 4095}, {100_000, -77_777}}) {
                var added = Far.added(at[0], at[1], Far.MIN_LEVEL, hole, outer);
                new Far.Window(at[0], at[1], Far.MIN_LEVEL, hole, outer).forEach(key -> {
                    if (added.test(key) != FarServer.pastDefaultReach(key, at[0], at[1])) org.junit.jupiter.api.Assertions.fail(
                            "sharpness " + scale + " at " + at[0] + " " + at[1] + ": level " + Far.level(key) + " column " + Far.x(key) + " " + Far.z(key));
                });
            }
        }
    }
}
