package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.CityDrySolverTest.Point;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityCurb.*;
import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static org.junit.jupiter.api.Assertions.*;

/** Retain *every* pass of the independent 48x48 reference and decide cuts afterwards.
 * No queue, distance limits, chunk lookups, rotated scratch or solver landing helpers. */
class CityCurbReferenceTest {
    private static final int W = 48, NONE = Integer.MIN_VALUE;
    private static final int[] DIR = {-W, 1, W, -1};
    private static final byte[] FACE = {4, 2, 8, 1};
    private final Point[] points = new Point[W*W];
    private final int[] flags = new int[W*W];
    private final boolean[] cut = new boolean[W*W];
    private int[][] y;
    private long[][] desire;

    private void put(int p, int h, int f, byte role, int mark, int moves, int water) {
        points[p] = new Point(h, f, water, role == 0 ? DRY : STREET, role,
                (moves & LOWER) != 0, (moves & LIFT) != 0, 0, 0);
        flags[p] = mark;
    }

    private boolean is(int p, int flag) { return (flags[p] & flag) != 0; }
    private boolean walk(int p, int f) {
        return is(p,SIDE) && is(p,ELIGIBLE) && points[p].repair() && points[p].floor() == f;
    }

    private long bound(int p, int a, int b, int pass) {
        int d = p + a + b;
        if (points[d].repair() && (points[p+a].repair() || points[p+b].repair())) return y[pass][d];
        return points[d].h() + (points[d].lift() ? 1L : 0L);
    }

    private boolean tag(int p) {
        int f = points[p].floor();
        if (!points[p].driver() || !points[p].repair() || !is(p,ELIGIBLE) || desire[5][p] != f*8L+1 || y[5][p] != f+1L) return false;
        int support = 0;
        for (int d : DIR) {
            int q = p+d;
            if (is(q,BLOCK_ARM) || points[q].water() != NONE || y[4][q] > f+1L) return false;
            if (points[q].driver()) {
                if (y[4][q] != f) return false;
                support++;
            }
            if (y[4][q] <= f) continue;
            if (!walk(q,f)) return false;
            for (int e : DIR) if (e != -d) {
                int r = q+e;
                if (!is(r,SAFE) || y[3][r] < f || y[3][r] > f + (points[r].driver() ? 0L : 1L)) return false;
            }
        }
        if (support < 2) return false;
        for (int a : new int[]{-1,1}) for (int b : new int[]{-W,W}) {
            int d = p+a+b;
            if (is(d,BLOCK_DIAGONAL) || points[d].water() != NONE) return false;
            if (bound(p,a,b,4) <= f) continue;
            for (int q : new int[]{p+a,p+b,d}) if (!walk(q,f) || y[4][q] != f+1L) return false;
            int bare = 0, high = 0;
            for (int r : new int[]{d+a,d+b}) {
                if (y[3][r] < f || y[3][r] > f+2L) return false;
                if (is(r,BARE)) bare++;
                else if (!is(r,SAFE) || points[r].driver() && y[3][r] != f) return false;
                else if (y[3][r] > f+1L && (!is(r,SIDE) || !points[r].repair()
                        || points[r].floor() != f || ++high > 1)) return false;
            }
            if (bare > 1) return false;
        }
        return true;
    }

    private byte step(int p) {
        int f = points[p].floor(), v = y[8][p];
        if (!walk(p,f) || v != y[7][p] || v <= f) return 0;
        if (v == f+1L) for (int k = 0; k < 4; k++) {
            int next = (k+1)%4, a = DIR[k], b = DIR[next], driver = p-a-b;
            if (!cut[driver] || points[driver].floor() != f || !walk(p-a,f) || !walk(p-b,f)) continue;
            int h = y[7][p+a], j = y[7][p+b];
            if (h > v && is(p+a,BARE)) return FACE[k];
            if (j > v) return FACE[next];
            if (h > v) return FACE[k];
            if (bound(p,a,b,6) <= v) return SLAB;
            return h > j || h == j && Math.abs(a) == 1 ? FACE[k] : FACE[next];
        }
        int required = -1, low = 0;
        boolean[] below = new boolean[4];
        for (int k = 0; k < 4; k++) {
            int q = p+DIR[k], h = cut[q] ? points[q].floor() : y[7][q];
            if (!is(q,SAFE) || h > v || h < v-1L || points[q].driver() && h == v) return 0;
            if (h < v) { below[k] = true; low++; }
            if (cut[q] && h == f && v == f+1L) required = (k+2)%4;
        }
        if (low == 0) return 0;
        boolean[] valid = {true,true,true,true};
        int high = 0;
        for (int k = 0; k < 4; k++) {
            int next = (k+1)%4;
            if (bound(p,DIR[k],DIR[next],6) <= v) continue;
            if (required == k || required == next) return FACE[required];
            for (int i = 0; i < 4; i++) if (i != k && i != next) valid[i] = false;
            high++;
        }
        if (required >= 0 || high == 0) return SLAB;
        byte result = 0;
        int best = 0;
        for (int k = 0; k < 4; k++) if (valid[k] && !below[k] && below[(k+2)%4]) {
            int score = points[p-DIR[k]].driver() ? 2 : 1;
            if (score == best) result = 0;
            if (score > best) { best = score; result = FACE[k]; }
        }
        return result;
    }

    @Test void mixedGradesMatchFullGridIncludingSignedSeamsAndHeldCorners() {
        Random random = new Random(734099);
        int cuts = 0, slabs = 0, stairs = 0;
        for (int trial = 0; trial < 96; trial++) {
            int f = switch (trial%4) {
                case 0 -> -72;
                case 1 -> Integer.MIN_VALUE+12;
                case 2 -> Integer.MAX_VALUE-64;
                default -> 70;
            };
            for (int p = 0; p < W*W; p++) {
                int h = f+1+random.nextInt(5);
                switch (random.nextInt(32)) {
                    case 0 -> put(p,h,h,(byte)0,BLOCK_ARM | BLOCK_DIAGONAL,0,h);
                    case 1 -> put(p,h,h,PATH,0,LIFT,NONE);
                    case 2 -> put(p,h,h-1,DRIVER,0,LOWER,NONE);
                    case 3 -> put(p,h,f-1,(byte)0,BARE,0,NONE);
                    case 4 -> put(p,h,h,VERGE,BLOCK_DIAGONAL,0,NONE);
                    case 5,6,7,8,9 -> put(p,h,f,DRIVER,SAFE | ELIGIBLE,0,NONE);
                    case 10,11,12,13,14,15,16 -> put(p,h,f,VERGE,SAFE | SIDE | ELIGIBLE,0,NONE);
                    case 17,18,19 -> put(p,f+1,f+1,VERGE,SAFE | SIDE | ELIGIBLE | FIXED,0,NONE);
                    default -> put(p,f,f,DRIVER,SAFE | FIXED,0,NONE);
                }
            }
            // Plant a high corner across both seams in a noisy field. Flip axes and
            // swap which chunk owns the tag, so the essential tag can be two rings out.
            int a = random.nextBoolean() ? 1 : -1, b = random.nextBoolean() ? W : -W;
            int d = (a > 0 ? 16 : 31) + (b > 0 ? 16 : 31)*W, p = d-a-b;
            for (int x = -2; x <= 3; x++) for (int z = -2; z <= 3; z++)
                put(p+x*a+z*b,f,f,DRIVER,SAFE | FIXED,0,NONE);
            put(p,f+2,f,DRIVER,SAFE | ELIGIBLE,0,NONE);
            for (int q : new int[]{p+a,p+b,d}) put(q,f+1+random.nextInt(2),f,VERGE,SAFE | SIDE | ELIGIBLE,0,NONE);
            put(d+a,f+1,f+1,VERGE,SAFE | FIXED,0,NONE);
            put(d+b,f+1,f+1,VERGE,SAFE | FIXED,0,NONE);
            if (trial%3 != 0) put(d+a+b,f+2,f+2,(byte)0,0,0,NONE);

            var chunks = new Input[9];
            Arrays.setAll(chunks, i -> new Input(0,0,CityPlan.EMPTY,CityPodiumTest.FLAT));
            for (int j = 0; j < points.length; j++) {
                int x = j%W, z = j/W, i = x%16 + z%16*16;
                Input c = chunks[x/16 + z/16*3];
                Point source = points[j];
                c.height[i] = source.h();
                c.floor[i] = source.floor();
                c.kind[i] = source.kind();
                c.role[i] = source.role();
                c.water[i] = source.water();
                c.moves[i] = source.lift() ? LIFT : source.dry() ? LOWER : 0;
                c.curb[i] = (byte)flags[j];
            }
            var ordinary = CityDrySolverTest.sweeps(points,false);
            var dry = CityDrySolverTest.sweeps(points,true).actual()[8];
            y = ordinary.actual();
            desire = ordinary.desired();
            for (int j = 12*W; j < 36*W; j++) if (j%W >= 12 && j%W < 36) cut[j] = tag(j);
            boolean[] seen = new boolean[9];
            Inputs inputs = new Inputs(chunks[4], (dx,dz) -> {
                assertTrue(Math.abs(dx) <= 1 && Math.abs(dz) <= 1);
                int slot = 4 + dx + dz*3;
                assertFalse(seen[slot]);
                seen[slot] = true;
                return chunks[slot];
            });
            var grid = CityGradeTrim.solve(inputs);
            for (int i = 0; i < 256; i++) {
                int j = (i/16+16)*W + i%16+16;
                String where = "trial " + trial + " cell " + i;
                int h = points[j].repair() ? y[8][j] : dry[j];
                if (cut[j]) {
                    assertTrue(h >= points[j].floor() && h <= points[j].floor()+1L);
                    h = points[j].floor();
                    cuts++;
                }
                assertEquals(h,grid.grade(i),where);
                byte expected = step(j);
                assertEquals(expected,grid.halfStep(i,inputs),where);
                if (expected == SLAB) slabs++;
                else if (expected != 0) stairs++;
                assertEquals(points[j].h(),chunks[4].height[i]);
                assertEquals(points[j].floor(),chunks[4].floor[i]);
            }
        }
        assertTrue(cuts > 5 && slabs >= 32 && stairs >= 64);
    }
}
