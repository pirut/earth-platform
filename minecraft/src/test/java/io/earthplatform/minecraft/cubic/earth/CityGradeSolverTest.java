package io.earthplatform.minecraft.cubic.earth;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static org.junit.jupiter.api.Assertions.*;

class CityGradeSolverTest {
    private static final int NONE = Integer.MIN_VALUE;
    private static final CityPlan.Terrain PLAIN = new CityPlan.Terrain() {
        public int land(int x, int z) { return -100; }
        public int water(int x, int z) { return NONE; }
        public double latitude(int x, int z) { return 0; }
        public double scale(int x, int z) { return 1; }
    };

    private static Input plain() { return new Input(0, 0, CityPlan.EMPTY, PLAIN); }

    private static CityGradeTrim solve(Input input) {
        var grid = new CityGradeTrim();
        grid.solve(input, (dx, dz) -> fail("unreachable chunk " + dx + "," + dz));
        return grid;
    }

    @Test void exactlyEightSynchronousPassesAcrossAHighPlateau() {
        int p = 8 * 16 + 1;
        var line = plain();
        for (int i = 0; i <= 12; i++) {
            line.kind[p+i] = STREET;
            line.height[p+i] = i == 0 ? 60 : 65;
            line.floor[p+i] = 60;
        }
        var grid = solve(line);
        int[] expected = {60,61,61,62,62,63,63,64,64,65,65,65,65};
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], grid.grade(p+i), "offset " + i);

        // Neither a floor nor a surviving water rim may block the desired slope.
        for (int w : new int[]{NONE, 65, 66}) {
            line.floor[p+1] = w == NONE ? 64 : 60;
            line.water[p+1-16] = w;
            grid = solve(line);
            int held = w == NONE ? 64 : 65;
            assertEquals(held, grid.grade(p+1));
            assertEquals(held - 1, grid.grade(p+2));
            assertEquals(held - 2, grid.grade(p+3));
        }
    }

    @Test void signedCeilingAndReceiverRulesDoNotUseAHeightCutoff() {
        int p = 136;
        var line = plain();
        line.kind[p] = STREET;
        line.height[p] = -5;
        line.floor[p] = -12;
        assertEquals(-5, solve(line).grade(p), "dry land cannot lower a street");
        line.kind[p-1] = STREET;
        for (int h : new int[]{-6, -7, -8, -9, -10, -11, -12, -13, -50}) {
            line.height[p-1] = line.floor[p-1] = h;
            assertEquals(Math.max(-12, h + 1), solve(line).grade(p));
        }
        line.kind[p-1] = BOUNDARY;
        line.kind[p] = DRY;
        for (int d : new int[]{1, -16, 16}) line.kind[p+d] = BOUNDARY;
        assertEquals(-5, solve(line).grade(p), "a low structure cannot pull fill down");
        line.kind[p-1] = DRY;
        assertEquals(-12, solve(line).grade(p));
        line.kind[p-1] = STREET;
        for (int d : new int[]{2, -15, 17}) line.kind[p+d] = BOUNDARY;
        line.kind[p+1] = DRY;
        line.height[p+1] = -5;
        line.floor[p+1] = -12;
        line.height[p-1] = line.floor[p-1] = -10;
        assertEquals(-9, solve(line).grade(p));
        assertEquals(-8, solve(line).grade(p+1));
    }

    // Compare the sparse chunk solve to eight full sweeps of an independent 48 by 48 field.
    @Test void randomGridsMatchMonolithicSolutionAndNeverWorsenAnEdge() {
        var random = new Random(846301);
        int width = 48, size = width * width;
        int[] edges = {-1, 1, -width, width};
        for (int trial = 0; trial < 80; trial++) {
            var chunks = new Input[9];
            for (int i = 0; i < chunks.length; i++) chunks[i] = plain();
            var kind = new byte[size];
            int[] h = new int[size], f = new int[size], w = new int[size];
            long[] a = new long[size];
            int base = switch (trial % 4) {
                case 0 -> -70;
                case 1 -> Integer.MIN_VALUE + 10;
                case 2 -> Integer.MAX_VALUE - 20;
                default -> 60;
            };
            for (int i = 0; i < size; i++) {
                int x = i % width, z = i / width;
                var c = chunks[z/16*3 + x/16];
                int j = (z & 15)*16 + (x & 15);
                kind[i] = c.kind[j] = random.nextInt(7) == 0 ? BOUNDARY : random.nextBoolean() ? DRY : STREET;
                h[i] = c.height[j] = base + random.nextInt(12);
                f[i] = c.floor[j] = kind[i] == BOUNDARY ? h[i] : h[i] - random.nextInt(9);
                w[i] = c.water[j] = f[i] == h[i] && random.nextBoolean() ? h[i] - random.nextInt(3) : NONE;
                a[i] = (long) h[i] * 8;
            }
            int[] b = h.clone();
            for (int pass = 0; pass < 8; pass++) {
                long[] desired = a.clone();
                int[] next = b.clone();
                for (int z = 1; z < width-1; z++) for (int x = 1; x < width-1; x++) {
                    int p = z * width + x;
                    if (f[p] == h[p]) continue;
                    long guard = f[p];
                    for (int d : edges) {
                        int q = p + d;
                        if (kind[q] == STREET || kind[q] == DRY && kind[p] == DRY)
                            desired[p] = Math.min(desired[p], a[q] + (kind[p] == STREET ? 1 : 8));
                        guard = Math.max(guard, Math.max((long)b[q] - 1, w[q]));
                    }
                    next[p] = (int)Math.min(b[p], Math.max(guard, -Math.floorDiv(-desired[p], 8)));
                }
                a = desired;
                b = next;
            }
            var grid = new CityGradeTrim();
            boolean[] visited = new boolean[9];
            grid.solve(chunks[4], (dx, dz) -> {
                int chunk = 4 + 3*dz + dx;
                assertNotEquals(4, chunk);
                assertFalse(visited[chunk]);
                visited[chunk] = true;
                return chunks[chunk];
            });
            for (int i = 0; i < 256; i++) {
                int p = (16 + i/16)*width + 16 + i%16;
                int y = grid.grade(i);
                assertEquals(b[p], y, "trial " + trial + " cell " + i);
                assertTrue(f[p] <= y && y <= h[p]);
                for (int d : edges) {
                    assertTrue(y >= Math.min(h[p], w[p+d]));
                    assertTrue(Math.abs(y - b[p+d]) <= Math.max(1, Math.abs(h[p] - h[p+d])));
                }
            }
        }
    }
}
