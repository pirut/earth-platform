package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.minecraft.cubic.earth.CityGradeTrim.Input;
import io.earthplatform.minecraft.cubic.earth.CityGradeTrim.Inputs;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityPodiumTest.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityPodiumGradeTest {
    private static final int W = 48, MID = 8 * 16 + 8;
    private static final Direction[] DOWN = {Direction.NORTH, Direction.WEST, Direction.SOUTH, Direction.EAST};
    private static CityPlan layout;

    @BeforeAll static void setup() {
        bootstrap();
        layout = CityPlan.layout(0,0,1,FLAT,new Features(List.of(P), List.of()),
                b -> new CityBuilding(b,42,FLAT),-1,null);
    }

    /** A full three-by-three chunk grid, independent of the solver's halo and queue. */
    private static final class Grid {
        final Input[] chunks = new Input[9];
        final long[] owner = new long[W*W];
        final boolean[] shaft = new boolean[W*W];
        final int[] raw = new int[W*W], cap = new int[W*W];

        Grid() {
            for (int i = 0; i < chunks.length; i++) chunks[i] = new Input(0,0,layout,FLAT);
            for (int i = 0; i < raw.length; i++) put(i, 60, 60, 3, false);
        }

        void put(int p, int y, int target, long source, boolean support) {
            raw[p] = y;
            cap[p] = target;
            owner[p] = source;
            shaft[p] = support;
            int x = p % W, z = p / W;
            Input chunk = chunks[x / 16 + z / 16 * 3];
            int i = (x % 16) + (z % 16) * 16;
            chunk.height[i] = y;
            chunk.sites.add(i, source, target, support);
        }

        CityPodiumGrade solve() {
            int[] reads = new int[9];
            return new CityPodiumGrade(new Inputs(chunks[4], (dx,dz) -> {
                assertTrue(Math.abs(dx) <= 1 && Math.abs(dz) <= 1);
                int slot = dx + dz * 3 + 4;
                assertNotEquals(4, slot);
                assertEquals(1, ++reads[slot]);
                return chunks[slot];
            }));
        }

        // Try every allowed half-height on the entire grid. A neighbour must support
        // that height from at most half a block below on the previous pass.
        int[] reference() {
            double[] prev = new double[raw.length];
            for (int p = 0; p < raw.length; p++) prev[p] = raw[p];
            for (int pass = 0; pass < 6; pass++) {
                double[] next = prev.clone();
                for (int z = 1; z < W-1; z++) for (int x = 1; x < W-1; x++) {
                    int p = z * W + x;
                    if (owner[p] == 0) continue;
                    for (double y = cap[p]; y > prev[p]; y -= .5) {
                        boolean allowed = true;
                        for (Direction d : DOWN) {
                            int q = p + d.getStepX() + W*d.getStepZ();
                            if (owner[q] != owner[p] || prev[q] < y - .5) allowed = false;
                        }
                        if (allowed) {
                            next[p] = y;
                            break;
                        }
                    }
                }
                prev = next;
            }
            int[] result = new int[prev.length];
            for (int p = 0; p < prev.length; p++) result[p] = (int)Math.ceil(prev[p]);
            return result;
        }

        Direction facing(int p, int[] y) {
            if (shaft[p]) return null;
            Direction winner = null;
            int bestSides = -1, bestLanding = Integer.MIN_VALUE;
            for (Direction down : DOWN) {
                int low = p + down.getStepX() + W*down.getStepZ();
                if (owner[p] != owner[low] || shaft[low]) return null;
                int high = p + (p - low);
                int across = down.getStepZ() - W*down.getStepX();
                if ((long)y[low] + 1 != y[p] || y[high] < y[p] || (long)y[high] - y[p] > 1) continue;
                int sides = 0;
                for (int side : new int[]{p + across, p - across}) {
                    if (y[side] == y[p]) sides++;
                    else if ((long)y[side] + 1 != y[p]) sides = -10;
                }
                if (sides > bestSides || sides == bestSides && y[high] > bestLanding) {
                    winner = down.getOpposite();
                    bestSides = sides;
                    bestLanding = y[high];
                }
            }
            return winner;
        }

        void compare() {
            var actual = solve();
            int[] expected = reference();
            for (int i = 0; i < 256; i++) {
                int p = (16 + i / 16) * W + 16 + i % 16;
                if (owner[p] == 0) continue;
                assertEquals(expected[p], actual.level(i), "level " + i);
                assertEquals(facing(p, expected), actual.facing(i), "facing " + i);
                assertTrue(actual.level(i) >= raw[p] && actual.level(i) <= cap[p]);
                for (int q : new int[]{p-1,p+1,p-W,p+W}) if (owner[q] == owner[p])
                    assertTrue((long)expected[p] - expected[q] <= Math.max(1, (long)raw[p] - raw[q]));
            }
        }
    }

    @Test void signedReferenceAcrossCornersOmissionsAndFrozenCenters() {
        Random random = new Random(0x61637);
        for (int trial = 0; trial < 32; trial++) {
            Grid grid = new Grid();
            int base = switch (trial % 4) {
                case 0 -> -83;
                case 1 -> Integer.MIN_VALUE + 20;
                case 2 -> Integer.MAX_VALUE - 100;
                default -> 62;
            };
            for (int p = 0; p < W*W; p++) {
                int y = base + random.nextInt(5);
                boolean center = p%W/16 == 1 && p/W/16 == 1;
                int cap = center && trial < 8 ? y : y + random.nextInt(4);
                long id = switch (random.nextInt(32)) {
                    case 0 -> 0;
                    case 1 -> 3L + (1L << 32);
                    default -> 3;
                };
                grid.put(p, y, cap, id, random.nextInt(24) == 0);
            }
            grid.compare();
        }
    }

    @Test void seventhRingControlsFirstNeighborOfAnEntirelyFixedCenter() {
        // The west neighbour needs six passes. A low point seven blocks from
        // the centre holds it one below the landing, just enough for a stair.
        for (int distance : new int[]{7,8}) {
            Grid grid = new Grid();
            for (int z = 0; z < W; z++) for (int x = 0; x < W; x++) {
                int ground = x >= 16 ? -5 : (x == 10 && z == 24 || x == 16 - distance) ? -9 : -8;
                grid.put(z*W+x,ground, x == 16 - distance ? ground : -5, 3,false);
            }
            grid.compare();
            assertEquals(distance == 7 ? Direction.EAST : null, grid.solve().facing(128));
        }
    }

    @Test void stairTieBreaksAndShaftExclusions() {
        int p = 24 * W + 24;
        Grid g = new Grid();
        g.put(p-W,59,59,3,false);
        g.put(p-1,59,59,3,false);
        assertEquals(Direction.SOUTH, g.solve().facing(MID));
        for (int q : new int[]{p,p-W,p+W,p-1,p+1}) {
            g.put(q,g.raw[q],g.cap[q],3,true);
            assertNull(g.solve().facing(MID));
            g.put(q,g.raw[q],g.cap[q],3,false);
            g.put(q,g.raw[q],g.cap[q],-5,false);
            assertNull(g.solve().facing(MID));
            g.put(q,g.raw[q],g.cap[q],3,false);
        }
    }

    /** Sample a 0.6 by 1.8 player at quarter-block intervals. Count uphill
     * discontinuities above normal step height separately on each traversal. */
    private static int walk(List<AABB> boxes, double dx, double dz, int from, int to) {
        int jumps = 0;
        double previous = Double.NaN;
        for (int t = from; ; t += Integer.signum(to - from)) {
            double x = .5 + t * dx / 4, z = .5 + t * dz / 4;
            double feet = Double.NEGATIVE_INFINITY;
            for (AABB box : boxes) if (box.maxY <= 64 && box.maxX > x-.3 && box.minX < x+.3
                    && box.maxZ > z-.3 && box.minZ < z+.3) feet = Math.max(feet, box.maxY);
            assertTrue(Double.isFinite(feet));
            var body = new AABB(x-.3,feet,z-.3,x+.3,feet+1.8,z+.3);
            for (AABB box : boxes) assertFalse(box.intersects(body), "head or side contact");
            if (feet - previous > .6) jumps++;
            previous = feet;
            if (t == to) return jumps;
        }
    }

    private static List<AABB> collisions(CityPodiumGrade grade) {
        List<AABB> boxes = new ArrayList<>();
        var slice = new CityBuilding(P,42,FLAT).sample(4.5,3.5,1);
        for (int z = -3; z <= 3; z++) for (int x = -3; x <= 3; x++) {
            int i = MID + x + z * 16;
            var bay = CityPodium.prepare(List.of(slice), grade.level(i), Integer.MIN_VALUE);
            bay.pave(grade, i);
            for (int y = grade.level(i); y <= 67; y++) {
                var state = bay.state(y);
                if (y == grade.level(i) && grade.facing(i) != null) {
                    assertTrue(state.is(STONE_STAIRS));
                    assertEquals(grade.facing(i), state.getValue(StairBlock.FACING));
                    assertEquals(Half.BOTTOM, state.getValue(StairBlock.HALF));
                    assertEquals(StairsShape.STRAIGHT, state.getValue(StairBlock.SHAPE));
                    assertFalse(state.getValue(StairBlock.WATERLOGGED));
                }
                var shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                for (var box : shape.toAabbs()) boxes.add(box.move(x,y,z));
            }
        }
        return boxes;
    }

    @Test void actualStairCollisionInBothDirectionsCountsSideAndLandingLedgesSeparately() {
        int p = 24 * W + 24;
        for (Direction up : DOWN) {
            int dx = up.getStepX(), dz = up.getStepZ(), rise = dx + W*dz, side = dz - W*dx;
            for (int extra : new int[]{0,1}) {
                var g = new Grid();
                g.put(p-rise,59,59,3,false);
                g.put(p+rise,60+extra,60+extra,3,false);
                if (extra == 1) g.put(p+side,59,59,3,false);
                // A shaft beyond the landing forces that landing to stay a full block.
                g.put(p+2*rise,60,60,3,true);
                var grade = g.solve();
                assertEquals(up, grade.facing(MID));
                assertNull(grade.facing(MID + dx + 16*dz));
                var boxes = collisions(grade);
                assertEquals(extra, walk(boxes,dx,dz,-4,4), "landing jumps");
                assertEquals(0, walk(boxes,dx,dz,4,-4), "reverse jumps");
                assertEquals(extra, walk(boxes,dz,-dx,4,0), "side ledges");
                assertEquals(0, walk(boxes,dz,-dx,0,4), "reverse side jumps");
            }
        }
    }

    @Test void threeStairRunsWithLevelLandings() {
        Grid g = new Grid();
        for (int z = 0; z < W; z++) for (int x = 0; x < W; x++) {
            int y = 60 + Math.floorDiv(x - 24, 2);
            g.put(z*W+x,y,y,3,false);
        }
        g.compare();
        var grade = g.solve();
        for (int x : new int[]{-2,0,2}) assertEquals(Direction.EAST,grade.facing(MID+x));
        var boxes = collisions(grade);
        assertEquals(0, walk(boxes,1,0,-12,12));
        assertEquals(0, walk(boxes,1,0,12,-12));
    }
}
