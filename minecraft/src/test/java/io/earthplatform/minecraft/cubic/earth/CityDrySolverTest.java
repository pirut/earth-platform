package io.earthplatform.minecraft.cubic.earth;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static org.junit.jupiter.api.Assertions.*;

class CityDrySolverTest {
    private static final int NONE = Integer.MIN_VALUE;
    private static final int P = 136;
    private static final CityPlan.Terrain PLAIN = new CityPlan.Terrain() {
        public int land(int x, int z) { return -100; }
        public int water(int x, int z) { return NONE; }
        public double latitude(int x, int z) { return 0; }
        public double scale(int x, int z) { return 1; }
    };

    private static Input plain() { return new Input(0, 0, CityPlan.EMPTY, PLAIN); }

    private static void street(Input c, int i, int y, byte role, int moves) {
        c.kind[i] = STREET;
        c.role[i] = role;
        c.height[i] = y;
        c.moves[i] = (byte)moves;
        c.floor[i] = y - ((moves & LOWER) == 0 ? 0 : role == DRIVER ? 1 : 4);
    }

    private static CityGradeTrim solve(Input c) {
        var grid = new CityGradeTrim();
        grid.solve(c, (x, z) -> fail("unexpected halo"));
        return grid;
    }

    @Test void sourcesFloorsAndHeldSlopes() {
        Input c = plain();
        street(c, P, 79, DRIVER, LOWER);
        street(c, P-1, 70, PATH, 0);
        assertEquals(79, solve(c).grade(P));
        c.floor[P] = 69;
        c.moves[P] = 0; // Reclaimed ground still accepts a path.
        assertEquals(71, solve(c).grade(P));
        street(c, P, 79, DRIVER, LOWER);
        street(c, P-1, 78, DRIVER, 0);
        assertEquals(79, solve(c).grade(P));
        street(c, P-1, 70, DRIVER, 0);
        assertEquals(78, solve(c).grade(P));
        street(c, P, 79, VERGE, LOWER);
        street(c, P+1, 79, DRIVER, 0);
        assertEquals(79, solve(c).grade(P));
        street(c, P, 79, PATH, LOWER);
        assertEquals(78, solve(c).grade(P));
        street(c, P+1, 74, PATH, LOWER);
        assertEquals(75, solve(c).grade(P));
        street(c, P+1, 79, PATH, LOWER);
        c.water[P-16] = 79;
        assertEquals(79, solve(c).grade(P));
        assertEquals(78, solve(c).grade(P+1), "desired propagates through held pavement");
        c.water[P-16] = NONE;
        c.addDeck(P-16, 79); // no street under the deck
        assertEquals(78, solve(c).grade(P));
        c.role[P] = VERGE;
        assertEquals(79, solve(c).grade(P));
        c.role[P] = PATH;
        c.addDeck(P-16, 70);
        assertEquals(79, solve(c).grade(P));
    }

    @Test void flushJointShoulderAndDeckBandLimits() {
        for (byte role : new byte[]{DRIVER, VERGE, PATH}) for (int d = -2; d <= 2; d++) {
            Input c = plain();
            street(c, P, 81, role, LOWER);
            street(c, P-1, 73, DRIVER, 0);
            c.addDeck(P+1, 81+d);
            int base = role == DRIVER ? 80 : 77;
            int wall = d == 2 ? base : Math.min(81, 81+d-(role == PATH ? 1 : 0));
            assertEquals(Math.max(base, wall), solve(c).grade(P));
            c.addDeck(P+1, 91);
            assertEquals(d == 2 ? base : 81, solve(c).grade(P));
        }
    }

    @Test void threeDriversAcrossBothAxesUseTheHighEndFromTwoRoundsBack() {
        for (int step : new int[]{1,-1,16,-16}) for (int middle : new int[]{78,79}) {
            int side = Math.abs(step) == 1 ? 16 : 1;
            for (boolean movingQ : new boolean[]{false,true}) for (boolean movingR : new boolean[]{false,true}) {
                Input c = plain();
                for (int i = 0; i < 3; i++) {
                    int y = i == 0 ? 78 : i == 1 ? middle : 79;
                    int p = P + i*step;
                    street(c, p, y, DRIVER, i == 0 || (i == 1 ? movingQ : movingR) ? LOWER : 0);
                    street(c, p+side, y-2, DRIVER, 0);
                }
                var grid = solve(c);
                assertEquals(movingQ && movingR ? 77 : 78, grid.grade(P));
                assertEquals(movingR ? 78 : 79, grid.grade(P+step*2));
            }
        }
    }

    @Test void staticLookThroughTheSeamDoesNotActivateARepairOrTheFarEnd() {
        for (int step : new int[]{1,-1,16,-16}) for (boolean repair : new boolean[]{false,true}) {
            int p = P + (step > 0 ? 7 : 8)*step, q = p - 15*step;
            Input c = plain(), other = plain();
            street(c, p, 78, DRIVER, LOWER);
            street(c, p-step, 76, DRIVER, 0);
            street(other, q, 78, DRIVER, 0);
            if (repair) other.floor[q] = 74;
            street(other, q+step, 79, DRIVER, LOWER);
            var grid = new CityGradeTrim();
            grid.solve(c, (x,z) -> {
                assertEquals(step, x + z*16);
                return other;
            });
            assertEquals(78, grid.grade(p));
        }
    }

    @Test void seventhPassSurvivesRotationAndTheLiftCanReadRingEight() {
        for (int distance : new int[]{6,7,8,9}) {
            Input c = plain(), east = plain();
            int p = P+7;
            street(c, p, 80, PATH, LOWER);
            for (int i = 1; i <= distance; i++)
                street(east, p-16+i, i == distance ? 65 : 80, PATH, i == distance ? 0 : LOWER);
            var grid = new CityGradeTrim();
            grid.solve(c, (x,z) -> east);
            assertEquals(distance <= 7 ? 78 : 80, grid.grade(p));

            street(c, p, 78, PATH, LIFT);
            east.role[p-15] = DRIVER; // Ignore the low path itself as a source.
            east.floor[p-15] = 79;
            for (int i = 2; i <= distance; i++) east.role[p-16+i] = DRIVER;
            for (int d : new int[]{-1,16,-16}) c.height[p+d] = c.floor[p+d] = 78;
            grid = new CityGradeTrim();
            grid.solve(c, (x,z) -> east);
            assertEquals(distance <= 8 ? 78 : 79, grid.grade(p));
        }
    }

    @Test void liftIsSynchronousAndEachAdjacentVetoIsIndependent() {
        for (int d : new int[]{1,-1,16,-16}) {
            Input c = plain();
            Arrays.fill(c.height, 70);
            Arrays.fill(c.floor, 70);
            street(c, P, 70, PATH, LIFT);
            street(c, P-d, 72, DRIVER, 0);
            assertEquals(71, solve(c).grade(P));
            c.water[P+d] = 50;
            assertEquals(70, solve(c).grade(P));
            c.water[P+d] = NONE;
            c.floor[P+d] = 69;
            assertEquals(70, solve(c).grade(P));
            c.height[P+d] = 69;
            assertEquals(70, solve(c).grade(P));
            c.height[P+d] = c.floor[P+d] = 70;
            c.addDeck(P+d, 73);
            assertEquals(71, solve(c).grade(P));
            c.addDeck(P+d, 72);
            assertEquals(70, solve(c).grade(P));
        }
    }

    private static final int W = 48;
    private static final int[] SIDES = {-1, 1, -W, W};

    record Point(int h, int floor, int water, byte kind, byte role, boolean dry, boolean lift,
                 int deck, int count) {
        boolean repair() { return !dry && floor < h; }
        boolean driver() { return role == DRIVER; }
    }

    // Full 48x48 sweeps. Keep every generation and evaluate each group independently
    // against a frozen copy of the other. No chunk queue, rotating buffers or precheck.
    private static int[] reference(Point[] points, boolean dry) {
        return sweeps(points, dry).actual()[8];
    }

    record Sweeps(int[][] actual, long[][] desired) {}

    static Sweeps sweeps(Point[] points, boolean dry) {
        int n = points.length;
        int[][] b = new int[9][n];
        long[][] a = new long[9][n];
        for (int i = 0; i < n; i++) {
            b[0][i] = points[i].h;
            a[0][i] = 8L * points[i].h;
        }
        for (int t = 1; t <= 8; t++) {
            b[t] = b[t-1].clone();
            a[t] = a[t-1].clone();
            for (int i = 2*W; i < n-2*W; i++) {
                if (i%W < 2 || i%W >= W-2) continue;
                Point p = points[i];
                if (dry && t == 8) {
                    if (!p.lift || b[7][i] != p.h) continue;
                    boolean allowed = true, high = false;
                    for (int d : SIDES) {
                        Point q = points[i+d];
                        if (q.repair() || q.water != NONE || b[7][i+d] < p.h
                                || q.count > 0 && q.deck <= p.h+2L) allowed = false;
                        if (q.kind == STREET && b[7][i+d] >= p.h+2L) high = true;
                    }
                    if (allowed && high) b[t][i]++;
                    continue;
                }
                if (!(dry ? p.dry : p.repair())) continue;
                long min = p.floor;
                for (int d : SIDES) {
                    int j = i+d;
                    Point q = points[j], r = points[j+d];
                    long y = b[t-1][j], want = a[t-1][j];
                    min = Math.max(min, Math.max(q.water, y-1));
                    if (!dry) {
                        if (q.kind == STREET || q.kind == DRY && p.kind == DRY)
                            a[t][i] = Math.min(a[t][i], want + (p.kind == STREET ? 1 : 8));
                        continue;
                    }
                    if ((p.driver() ? q.driver() : q.kind == STREET)
                            && ((long)p.h-q.h >= 2 || want < q.h*8L)) a[t][i] = Math.min(a[t][i], want+5);
                    if (p.role == VERGE && q.driver()) min = Math.max(min, y);
                    if (q.count > 0 && (long)q.deck-p.h <= 1)
                        min = Math.max(min, q.count == 1 ? q.deck-(p.role == PATH ? 1L : 0L) : p.h);
                    if (p.driver() && q.driver() && r.driver() && t > 1 && (long)r.h-p.h == 1
                            && (q.h == p.h || q.h == r.h))
                        min = Math.max(min, (q.dry && r.dry ? b[t-2][j+d] : r.h) - 1L);
                }
                if (!dry || !p.driver() || t > 1)
                    b[t][i] = (int)Math.min(b[t-1][i], Math.max(min, -Math.floorDiv(-a[t][i], 8)));
            }
        }
        return new Sweeps(b, a);
    }

    @Test void mixedSeamsMatchIndependentDryAndReclaimedGroundSweeps() {
        Random random = new Random(105);
        for (int trial = 0; trial < 60; trial++) {
            Input[] chunks = new Input[9];
            Arrays.setAll(chunks, i -> plain());
            Point[] points = new Point[W*W];
            int base = switch (trial%3) {
                case 0 -> Integer.MIN_VALUE+8;
                case 1 -> Integer.MAX_VALUE-7;
                default -> -6;
            };
            for (int p = 0; p < W*W; p++) {
                int x = p%W, z = p/W, i = (z%16)*16+x%16;
                Input c = chunks[z/16*3+x/16];
                int h = base + random.nextInt(8);
                byte role = switch (random.nextInt(10)) {
                    case 0,1 -> 0;
                    case 2,3 -> PATH;
                    case 4 -> VERGE;
                    default -> DRIVER;
                };
                boolean dry = role != 0 && random.nextBoolean();
                boolean lift = role == PATH && random.nextBoolean();
                street(c, i, h, role, (dry ? LOWER : 0) | (lift ? LIFT : 0));
                if (role == 0) c.kind[i] = random.nextBoolean() ? DRY : BOUNDARY;
                if (!dry && !lift && c.kind[i] != BOUNDARY && random.nextBoolean()) c.floor[i] = h-4;
                if (random.nextInt(8) == 0) c.water[i] = h;
                int deck = base + random.nextInt(8), count = random.nextInt(6) == 0 ? random.nextInt(2)+1 : 0;
                if (count == 2) c.addDeck(i, Integer.MAX_VALUE);
                if (count > 0) c.addDeck(i, deck);
                points[p] = new Point(h, c.floor[i], c.water[i], c.kind[i], role, dry, lift, deck, count);
            }
            int[] dry = reference(points, true), repair = reference(points, false);
            var grid = new CityGradeTrim();
            boolean[] seen = new boolean[9];
            grid.solve(chunks[4], (x,z) -> {
                int slot = 4+x+3*z;
                assertNotEquals(4, slot);
                assertFalse(seen[slot]);
                seen[slot] = true;
                return chunks[slot];
            });
            for (int i = 0; i < 256; i++) {
                int p = (16+i/16)*W+16+i%16;
                assertEquals(points[p].repair() ? repair[p] : dry[p], grid.grade(i), "trial "+trial+" at "+i);
            }
        }
    }
}
