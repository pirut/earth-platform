package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.CityGradeTrim.Input;
import io.earthplatform.minecraft.cubic.earth.CityGradeTrim.Inputs;
import net.minecraft.core.Direction;

/** Raise pavement in half-block passes. The street solver always sees the original ground. */
final class CityPodiumGrade {
    private static final int PASSES = 6, REACH = PASSES + 1, WIDTH = 16 + 2 * REACH, SIZE = WIDTH * WIDTH;
    // Descend north, west, south, east. A stair faces uphill.
    private static final int[] EDGES = {-WIDTH, -1, WIDTH, 1};
    private static final Direction[] HIGH = {Direction.SOUTH, Direction.EAST, Direction.NORTH, Direction.WEST};

    /** Optional companion to Input.height. Source zero means no floor. */
    static final class Sites {
        private final long[] source = new long[256];
        private final int[] target = new int[256];
        private final boolean[] shaft = new boolean[256];

        void add(int i, long owner, int y, boolean support) {
            source[i] = owner;
            target[i] = y;
            shaft[i] = support;
        }
    }

    private final long[] source = new long[SIZE];
    private final int[] target = new int[SIZE];
    private final boolean[] shaft = new boolean[SIZE];
    private long[] half = new long[SIZE];
    private final Direction[] stairs = new Direction[256];

    CityPodiumGrade(Inputs inputs) {
        int[] active = new int[SIZE], limit = new int[REACH];
        int count = 0;
        Input center = inputs.at(0, 0);
        // Even a fixed centre needs its neighbours' final heights for the stair choice.
        for (int i = 0; i < 256; i++) if (center.sites.source[i] != 0) {
            int p = index(i);
            load(p, center, i);
            active[count++] = p;
        }
        int start = 0;
        for (int d = 0; d < REACH; d++) {
            int end = limit[d] = count;
            for (; start < end; start++) {
                int p = active[start];
                for (int edge : EDGES) {
                    int q = p + edge;
                    if (source[q] != 0) continue;
                    int x = q % WIDTH - REACH, z = q / WIDTH - REACH;
                    Input chunk = inputs.at(x >> 4, z >> 4);
                    int i = (z & 15) * 16 + (x & 15);
                    if (chunk.sites == null || chunk.sites.source[i] != source[p]) continue;
                    load(q, chunk, i);
                    if (target[q] > chunk.height[i]) active[count++] = q;
                }
            }
        }
        long[] next = half.clone();
        // Depth seven supplies initial values only. Depth one still gets all six passes.
        for (int pass = 1; pass <= PASSES; pass++) {
            for (int k = 0; k < limit[REACH - pass]; k++) {
                int p = active[k];
                long proposal = 2L * target[p];
                for (int edge : EDGES) {
                    int q = p + edge;
                    if (source[q] != source[p]) {
                        proposal = half[p];
                        break;
                    }
                    proposal = Math.min(proposal, half[q] + 1);
                }
                next[p] = Math.max(half[p], proposal);
            }
            long[] previous = half;
            half = next;
            next = previous;
        }
        for (int i = 0; i < 256; i++) if (center.sites.source[i] != 0) stairs[i] = stair(index(i));
    }

    private void load(int p, Input input, int i) {
        source[p] = input.sites.source[i];
        target[p] = input.sites.target[i];
        shaft[p] = input.sites.shaft[i];
        half[p] = 2L * input.height[i];
    }

    private static int index(int i) { return ((i >> 4) + REACH) * WIDTH + (i & 15) + REACH; }
    private long height(int p) { return Math.ceilDiv(half[p], 2); }
    int level(int i) { return (int)height(index(i)); }
    Direction facing(int i) { return stairs[i]; }

    private Direction stair(int p) {
        if (shaft[p]) return null;
        for (int edge : EDGES) if (source[p + edge] != source[p] || shaft[p + edge]) return null;
        long y = height(p);
        Direction facing = null;
        int best = -1;
        for (int d = 0; d < EDGES.length; d++) {
            int edge = EDGES[d], side = EDGES[(d + 1) & 3];
            if (height(p + edge) != y - 1) continue;
            long high = height(p - edge), a = height(p + side), b = height(p - side);
            if (high < y || high > y + 1 || a < y - 1 || a > y || b < y - 1 || b > y) continue;
            int score = (a == y ? 2 : 0) + (b == y ? 2 : 0) + (high > y ? 1 : 0);
            if (score > best) {
                best = score;
                facing = HIGH[d];
            }
        }
        return facing;
    }
}
