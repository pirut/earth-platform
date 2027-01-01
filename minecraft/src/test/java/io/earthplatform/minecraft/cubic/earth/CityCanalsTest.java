package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

/** Canals of streets-v4: how high their water stands on made-up ground, and what a town made from a tile does with them. */
class CityCanalsTest {
    @TempDir Path save;
    private static final int DRY = EarthGenerator.DRY;

    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    // The level, on ground given by a function --------------------------------------------------------

    /** Water is where {@code mapped} has flags. The ground is {@code land}, or wet up to {@code water}. */
    static CityCanals canals(List<double[]> lines, IntBinaryOperator mapped, IntBinaryOperator land, IntBinaryOperator water, CitySource.Building... houses) {
        return new CityCanals((x, z, width, margin) -> {
            List<double[]> near = new ArrayList<>();
            for (double[] s : lines) if (Math.max(s[0], s[2]) >= x - margin && Math.min(s[0], s[2]) <= x + width + margin
                    && Math.max(s[1], s[3]) >= z - margin && Math.min(s[1], s[3]) <= z + width + margin) near.add(s);
            return near;
        }, (x, z, width) -> {
            int halo = 12, side = width + 2 * halo;
            int[] flags = new int[side * side];
            for (int i = 0; i < flags.length; i++) flags[i] = mapped.applyAsInt(x - halo + i % side, z - halo + i / side);
            return CityWaterfront.raster(x - halo, z - halo, side, flags);
        }, (x, z, width) -> List.of(houses), (level, x, z, out) -> {
            out[0] = land.applyAsInt(x, z);
            out[1] = water.applyAsInt(x, z);
        }, (x, z) -> 1, (x, z) -> .5, null);
    }

    private static final IntBinaryOperator NO_WATER = (x, z) -> DRY;
    /** A canal from west to east, 14 blocks wide, with roofs in the ground beside it. */
    private static final List<double[]> LINE = List.of(new double[] {-3000, 32, -40, 32}, new double[] {-40, 32, 3000, 32});
    private static final IntBinaryOperator BAND = (x, z) -> z >= 25 && z < 39 ? CityWaterfront.LAKE : 0;
    private static final IntBinaryOperator ROOFS = (x, z) -> 64 + (Math.floorMod(x * 31 ^ z * 17, 5) == 0 ? 6 : Math.floorMod(x * 7 ^ z * 3, 8) == 0 ? -1 : Math.floorMod(x + z, 2));

    private static int[] laid(CityCanals canals, int x, int z, IntBinaryOperator land, IntBinaryOperator water) {
        int[] out = {land.applyAsInt(x, z), water.applyAsInt(x, z)};
        canals.lay(1, x, z, out);
        return out;
    }

    @Test void aTownHasOneLevelHoweverRoughItsGround() {
        CityCanals canals = canals(LINE, BAND, ROOFS, NO_WATER);
        for (int x = -600; x < 600; x += 7) for (int z = 25; z < 39; z++) {
            assertTrue(canals.wet(x, z));
            int[] at = laid(canals, x, z, ROOFS, NO_WATER);
            assertEquals(canals.level(-600, 30), at[1], "at " + x);
            assertTrue(at[1] - at[0] >= 2 && at[1] - at[0] <= 3, "depth " + (at[1] - at[0]));
        }
        int level = canals.level(0, 30);
        assertTrue(level >= 61 && level <= 63, "under the streets: " + level);
        for (int x = -600; x < 600; x += 7) for (int z : new int[] {20, 24, 39, 43}) {
            int[] at = laid(canals, x, z, ROOFS, NO_WATER);
            assertTrue(at[1] <= at[0] && at[0] > level && at[0] <= level + 3, "a bank " + (at[0] - level) + " over the water");
        }
        // Beyond its banks the ground is nobody's business.
        int[] far = laid(canals, 5, 32 + 60, ROOFS, NO_WATER);
        assertArrayEquals(new int[] {ROOFS.applyAsInt(5, 92), DRY}, far);
    }

    @Test void oneSquareReadDifferentlyKeepsTheTownsLevel() {
        // Three cells' ground a block higher is one point of the grid a block higher.
        IntBinaryOperator land = (x, z) -> x >= -512 && x < 1024 ? 65 : 64;
        CityCanals canals = canals(LINE, BAND, land, NO_WATER);
        for (int x = -1500; x < 1500; x += 5) assertEquals(63, canals.level(x, 30), "at " + x);
    }

    @Test void onASlopeTheWaterStepsDownByOneStraightAcrossAndIsHeld() {
        // One block in 40, and the line at a slant to the grid.
        List<double[]> line = List.of(new double[] {-1500, -750, 1500, 750});
        IntBinaryOperator slope = (x, z) -> 100 + Math.floorDiv(x, 40), band = (x, z) -> Math.abs(z - x / 2.0) < 9 ? CityWaterfront.LAKE : 0;
        CityCanals canals = canals(line, band, slope, NO_WATER);
        int steps = 0;
        for (int x = -400; x < 400; x++) for (int z = x / 2 - 12; z <= x / 2 + 12; z++) {
            if (!canals.wet(x, z)) continue;
            int level = canals.level(x, z);
            boolean edge = false;
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int a = x + d[0], b = z + d[1];
                int[] beside = laid(canals, a, b, slope, NO_WATER);
                if (canals.wet(a, b)) {
                    assertTrue(Math.abs(level - canals.level(a, b)) <= 1, "a step of one");
                    edge |= canals.level(a, b) < level;
                } else assertTrue(beside[0] >= level, "held at " + a + ", " + b);
            }
            if (!edge) continue;
            steps++;
            // The water goes over a sill of stone, one block under it.
            assertEquals(CityCanals.SILL, canals.kind(x, z));
            assertEquals(level - 1, laid(canals, x, z, slope, NO_WATER)[0]);
            assertSame(STONE_BRICKS, canals.blocks(1, x, z, () -> false)[0]);
        }
        assertTrue(steps > 50, "the canal climbs: " + steps);
        // A step goes straight across broad water too, where along the grid it would be as long as the water is wide.
        CityCanals broad = canals(line, (x, z) -> Math.abs(z - x / 2.0) < 45 ? CityWaterfront.LAKE : 0, slope, NO_WATER);
        int mixed = 0;
        for (int t = -300; t < 300; t++) {
            Set<Integer> levels = new java.util.HashSet<>();
            for (int s = -36; s <= 36; s += 4) levels.add(broad.level((int) Math.floor(t - s * .447), (int) Math.floor(t / 2.0 + s * .894)));
            if (levels.size() > 1) mixed++;
        }
        assertTrue(mixed > 0 && mixed < 90, mixed + " of 600 lines across have a step on them");
        // A street on the quay is two blocks over the water, with a slope or without.
        for (int x = -300; x < 300; x++) for (int off : new int[] {-14, -11, 11, 14}) {
            double street = canals.street(x + .5, x / 2.0 + off, 300), over = street - canals.level(x, (int) Math.floor(x / 2.0 + off));
            assertTrue(over > 1 && over < 3 + Math.max(0, Math.abs(off) * .894 - 9 - 10) / 3, "a street " + over + " over the water at " + x);
        }
        // Along a line from bank to bank there is one level.
        for (int t = -300; t < 300; t += 11) {
            Set<Integer> levels = new java.util.HashSet<>();
            for (int s = -5; s <= 5; s++) levels.add(canals.level((int) Math.floor(t - s * .447 + .01), (int) Math.floor(t / 2.0 + s * .894)));
            assertTrue(levels.size() <= 2, "levels across: " + levels);
        }
    }

    @Test void nobodysQuestionsChangeTheAnswer() {
        IntBinaryOperator land = (x, z) -> ROOFS.applyAsInt(x, z) + Math.floorDiv(x, 50);
        List<Integer> columns = new ArrayList<>(IntStream.range(0, 400 * 90).boxed().toList());
        long[][] answers = new long[3][columns.size()];
        for (int way = 0; way < 3; way++) {
            List<double[]> lines = new ArrayList<>(LINE);
            // Two tiles give a piece twice, in any order.
            if (way > 0) {
                lines.add(LINE.getFirst());
                Collections.reverse(lines);
                Collections.shuffle(columns, new Random(way));
            }
            CityCanals canals = canals(lines, BAND, land, NO_WATER);
            long[] out = answers[way];
            (way == 2 ? columns.parallelStream() : columns.stream()).forEach(i -> {
                int x = i % 400 - 200, z = i / 400 - 10;
                int[] at = laid(canals, x, z, land, NO_WATER);
                out[i] = (long) at[0] << 32 | at[1] & 0xffffffffL;
                if (i % 997 == 0) canals.shed();
            });
        }
        assertArrayEquals(answers[0], answers[1]);
        assertArrayEquals(answers[0], answers[2]);
    }

    @Test void waterThatWasThereKeepsItsLevelAndTheCanalComesToIt() {
        // A lake three blocks lower that the canal runs into, 300 blocks along.
        IntBinaryOperator mapped = (x, z) -> x >= 300 && x < 500 && z >= -100 && z < 200 ? CityWaterfront.LAKE | CityWaterfront.OCEAN : x < 300 ? BAND.applyAsInt(x, z) : 0;
        IntBinaryOperator water = (x, z) -> (mapped.applyAsInt(x, z) & CityWaterfront.OCEAN) != 0 ? 60 : DRY, land = (x, z) -> water.applyAsInt(x, z) == 60 ? 50 : 64;
        CityCanals canals = canals(List.of(new double[] {-3000, 32, 300, 32}), mapped, land, water);
        assertEquals(60, canals.level(299, 30), "level with the lake where they meet");
        assertArrayEquals(new int[] {50, 60}, laid(canals, 310, 30, land, water), "the lake stays");
        assertTrue(canals.level(200, 30) >= 63);
        for (int x = 200; x < 299; x++) assertTrue(canals.level(x, 30) - canals.level(x + 1, 30) <= 1 && canals.level(x, 30) >= canals.level(x + 1, 30));
        for (int x = 230; x < 299 - 8; x++) assertTrue(canals.level(x, 30) - canals.level(x + 7, 30) <= 1, "one block in eight at most");
    }

    // Where a canal meets other water -----------------------------------------------------------------

    private static final int BOTH = CityWaterfront.LAKE;

    /** What a piece of country is made into, and what it was. */
    private static final class Made {
        final int x0, z0, wide, deep;
        final int[] was, water, ground, level;
        final byte[] kind;
        final CityCanals canals;
        Made(CityCanals canals, int x0, int z0, int wide, int deep, IntBinaryOperator land, IntBinaryOperator water, Random order) {
            this.canals = canals;
            this.x0 = x0;
            this.z0 = z0;
            this.wide = wide;
            this.deep = deep;
            was = new int[wide * deep];
            this.water = new int[was.length];
            ground = new int[was.length];
            level = new int[was.length];
            kind = new byte[was.length];
            List<Integer> squares = new ArrayList<>(IntStream.range(0, ((wide >> 6) + 2) * ((deep >> 6) + 2)).boxed().toList());
            if (order != null) Collections.shuffle(squares, order);
            for (int k : squares) canals.kind(x0 + k % ((wide >> 6) + 2) * 64, z0 + k / ((wide >> 6) + 2) * 64);
            for (int i = 0; i < was.length; i++) {
                int x = x0 + i % wide, z = z0 + i / wide;
                int[] at = laid(canals, x, z, land, water);
                was[i] = land.applyAsInt(x, z);
                level[i] = water.applyAsInt(x, z);
                ground[i] = at[0];
                this.water[i] = at[1];
                kind[i] = canals.kind(x, z);
            }
        }
        boolean wet(int i) { return water[i] > ground[i]; }
        boolean wasWet(int i) { return level[i] > was[i]; }
        String place(int i) { return (x0 + i % wide) + ", " + (z0 + i / wide); }

        /**
         * No two columns of water side by side differ by more than one, and none runs out over its bank, but where the water and the bank
         * are both as they were. Gives how many steps there are, and how many of the walls that end a canal.
         */
        int[] holds() {
            int steps = 0, walls = 0;
            for (int i = 0; i < was.length; i++) {
                byte[] mask = kind[i] == CityCanals.WALL ? canals.mask(Math.floorDiv(x0 + i % wide, 64), Math.floorDiv(z0 + i / wide, 64)) : new byte[0];
                if (mask.length > 0 && mask[Math.floorMod(z0 + i / wide, 64) * 64 + Math.floorMod(x0 + i % wide, 64)] == CityCanals.CANAL) walls++;
                if (!wet(i)) continue;
                for (int d : new int[] {1, -1, wide, -wide}) {
                    int j = i + d;
                    if (j < 0 || j >= was.length || Math.abs(j % wide - i % wide) > 1) continue;
                    boolean same = water[i] == level[i] && wasWet(i);
                    if (wet(j)) {
                        if (same && water[j] == level[j] && wasWet(j)) continue;
                        assertTrue(Math.abs(water[i] - water[j]) <= 1, "water at " + water[i] + " beside " + water[j] + " at " + place(i));
                        if (water[i] != water[j]) steps++;
                    } else if (!same || ground[j] < Math.max(was[j], level[j])) assertTrue(ground[j] >= water[i], "water at " + water[i] + " over ground at " + ground[j] + " at " + place(i) + " and " + place(j));
                }
            }
            return new int[] {steps, walls};
        }
    }

    @Test void aLakeBesideACanalStaysWhereverItsEdgeLies() {
        // The edges on and off the lines between squares. Once a square without the canal had no water of its own, and the lake a dam.
        for (int edge : new int[] {300, 320, 321, 383}) {
            IntBinaryOperator mapped = (x, z) -> x >= edge && x < edge + 230 && z >= -100 && z < 200 ? BOTH : x < edge ? BAND.applyAsInt(x, z) : 0;
            IntBinaryOperator water = (x, z) -> x >= edge && mapped.applyAsInt(x, z) != 0 ? 60 : DRY, land = (x, z) -> water.applyAsInt(x, z) == 60 ? 50 : 64;
            // The line ends at the lake, or goes 40 blocks out into it.
            for (int out : new int[] {0, 40}) {
                Made made = new Made(canals(List.of(new double[] {-3000, 32, edge + out, 32}), mapped, land, water), edge - 100, -140, 360, 380, land, water, null);
                made.holds();
                int lake = 0;
                for (int i = 0; i < made.was.length; i++) {
                    if (!made.wasWet(i)) continue;
                    lake++;
                    assertTrue(made.wet(i), "the lake at " + made.place(i) + " with its edge at " + edge);
                    assertEquals(60, made.water[i], "the lake at " + made.place(i) + " with its edge at " + edge);
                }
                assertEquals(230 * 300, lake);
            }
        }
    }

    @Test void onlyTheRimOfACanalBecomesLand() {
        // The land cover has water 40 blocks beyond a canal to the north, and there is none on the map.
        IntBinaryOperator water = (x, z) -> z >= -15 && z < 39 ? 62 : DRY, land = (x, z) -> water.applyAsInt(x, z) == 62 ? 55 : 64;
        // Enough dry canal elsewhere that this isn't a dock.
        IntBinaryOperator some = (x, z) -> Math.floorMod(x, 256) < 128 ? water.applyAsInt(x, z) : DRY, ground = (x, z) -> some.applyAsInt(x, z) == 62 ? 55 : 64;
        Made made = new Made(canals(LINE, BAND, ground, some), -200, -60, 400, 160, ground, some, null);
        made.holds();
        int rim = 0;
        for (int i = 0; i < made.was.length; i++) {
            int z = made.z0 + i / made.wide;
            if (!made.wasWet(i) || z >= 25) continue;
            if (z < 25 - 10) assertTrue(made.wet(i) && made.water[i] == 62, "a pond " + (25 - z) + " blocks away at " + made.place(i));
            else if (!made.wet(i)) rim++;
        }
        assertTrue(rim > 1000, "a rim of " + rim);
    }

    @Test void canalsOnASlopeMeetWithoutAWallOfWater() {
        // A canal every 110 blocks across a slope, all in one piece of water in the middle.
        List<double[]> lines = new ArrayList<>();
        for (int x = -1980; x <= 1980; x += 110) lines.add(new double[] {x, -900, x, 900});
        IntBinaryOperator mapped = (x, z) -> Math.abs(z) < 40 || Math.floorMod(x + 8, 110) < 16 ? BOTH : 0;
        for (IntBinaryOperator land : List.<IntBinaryOperator>of((x, z) -> 300 + Math.floorDiv(x, 28), (x, z) -> 300 + Math.floorDiv(2 * x + z, 60))) {
            Made made = new Made(canals(lines, mapped, land, NO_WATER), -130, -60, 260, 120, land, NO_WATER, null);
            assertTrue(made.holds()[0] > 100, "the water goes down the slope");
        }
        // Two canals that run away from each other uphill have one pond between them.
        List<double[]> apart = List.of(new double[] {-20, 0, -900, 500}, new double[] {20, 0, 900, -500});
        IntBinaryOperator hill = (x, z) -> 100 + Math.abs(x) / 12;
        new Made(canals(apart, (x, z) -> Math.abs(x) < 300 && Math.abs(z + x * .55) < 50 ? BOTH : 0, hill, NO_WATER), -320, -260, 640, 520, hill, NO_WATER, null).holds();
    }

    @Test void howOftenTheBanksWereSeenMovesNoWater() {
        // One look in one cell of the grid, and two cells further a town full of canals 40 blocks higher. In the middle of a cell
        // the next one begins to count, and with 480 times the looks it once counted for half of the height at once.
        List<double[]> lines = new ArrayList<>(List.of(new double[] {250, 250, 262, 250}));
        for (int k = 0; k < 24; k++) lines.add(new double[] {1030, k * 20, 1530, k * 20});
        IntBinaryOperator land = (x, z) -> x < 700 ? 101 : 141, mapped = (x, z) -> {
            if (Math.abs(x - 256) < 50 && Math.abs(z - 250) < 20) return BOTH;
            for (double[] s : lines) if (x >= s[0] && x < s[2] && Math.abs(z - s[1]) < 6) return BOTH;
            return 0;
        };
        Made made = new Made(canals(lines, mapped, land, NO_WATER), 180, 200, 160, 100, land, NO_WATER, null);
        assertTrue(made.canals.wet(255, 250) && made.canals.wet(257, 250));
        assertTrue(made.holds()[0] > 0, "the water rises");
    }

    @Test void aMuchLowerRiverIsLeftAlone() {
        // Beside the canal, in reach of its line, 12 blocks lower.
        IntBinaryOperator beside = (x, z) -> z >= 62 && z < 90 ? 108 : DRY;
        IntBinaryOperator bank = (x, z) -> z >= 62 && z < 90 ? 104 : z >= 58 ? 109 : 121;
        Made made = new Made(canals(LINE, (x, z) -> BAND.applyAsInt(x, z) | (beside.applyAsInt(x, z) == 108 ? BOTH : 0), bank, beside), -150, 0, 300, 130, bank, beside, null);
        made.holds();
        for (int i = 0; i < made.was.length; i++) if (made.wasWet(i)) {
            assertEquals(108, made.water[i], "the river at " + made.place(i));
            assertEquals(104, made.ground[i]);
        }
        assertEquals(120, made.canals.level(0, 30));
        // One that the canal runs into, 24 blocks lower: the canal ends at a closed wall, and comes no further.
        IntBinaryOperator river = (x, z) -> x >= 200 && x < 290 ? 96 : DRY, valley = (x, z) -> x >= 200 && x < 290 ? 90 : x >= 195 && x < 295 ? 97 : 121;
        Made ends = new Made(canals(LINE, (x, z) -> x < 200 ? BAND.applyAsInt(x, z) : x < 290 ? BOTH : 0, valley, river), 100, -60, 240, 200, valley, river, null);
        int[] found = ends.holds();
        assertEquals(14, found[1], "a wall from bank to bank");
        for (int i = 0; i < ends.was.length; i++) if (ends.wasWet(i)) assertEquals(96, ends.water[i], "the river at " + ends.place(i));
        assertEquals(CityCanals.WALL, ends.canals.kind(199, 30));
        assertTrue(ends.canals.wet(198, 30));
    }

    @Test void noStreetJumpsAtTheEdgeOfASquare() {
        // A lake 3 squares to the east, and the canal comes down to it from seven blocks above.
        for (int edge : new int[] {110, 128, 131, 190, 250}) {
            IntBinaryOperator mapped = (x, z) -> x >= edge ? BOTH : BAND.applyAsInt(x, z), water = (x, z) -> x >= edge ? 66 : DRY, land = (x, z) -> x >= edge ? 60 : 74;
            CityCanals canals = canals(List.of(new double[] {-3000, 32, edge, 32}), mapped, land, water);
            new Made(canals, -20, 0, edge + 60, 64, land, water, null).holds();
            for (int x = -60; x < edge - 1; x++) for (int z : new int[] {20, 48, 54}) {
                double here = canals.street(x + .99, z + .5, 74), next = canals.street(x + 1.01, z + .5, 74);
                assertTrue(Math.abs(here - next) < .5, "a street at " + here + " and " + next + " at " + x);
            }
        }
    }

    private static final int DRAWN = 4096;
    /** Draws what is within some blocks of a line. */
    private static void draw(byte[] on, double ax, double az, double bx, double bz, double reach, int what) {
        double dx = bx - ax, dz = bz - az, square = dx * dx + dz * dz;
        for (int z = (int) (Math.min(az, bz) - reach); z <= Math.max(az, bz) + reach; z++) for (int x = (int) (Math.min(ax, bx) - reach); x <= Math.max(ax, bx) + reach; x++) {
            double t = square == 0 ? 0 : Math.clamp(((x - ax) * dx + (z - az) * dz) / square, 0, 1);
            if (Math.hypot(ax + t * dx - x, az + t * dz - z) < reach) on[(z + DRAWN / 2) * DRAWN + x + DRAWN / 2] = (byte) what;
        }
    }

    /** Lines, ground and other water thrown together: the water holds wherever it comes from, and is the same in every order of the squares. */
    @Test void noWaterStandsAsAWallInAnyTown() {
        int steps = 0, walls = 0, towns = 0;
        for (int seed = 0; seed < 40; seed++) {
            Random random = new Random(seed * 7919L + 5);
            List<double[]> lines = new ArrayList<>();
            List<double[]> lakes = new ArrayList<>();
            for (int k = 1 + random.nextInt(4); k > 0; k--) {
                double x = random.nextInt(900) - 300, z = random.nextInt(900) - 300, way = random.nextDouble() * 6.3;
                for (int n = 0; n < 9; n++) {
                    double length = 40 + random.nextInt(160), a = x + length * Math.cos(way), b = z + length * Math.sin(way);
                    lines.add(new double[] {x, z, a, b});
                    x = a;
                    z = b;
                    way += random.nextGaussian() * .6;
                }
            }
            double tilt = random.nextDouble() * (seed % 3 == 0 ? 0 : .09), turn = random.nextDouble() * 6.3;
            int rough = random.nextInt(3), cliff = random.nextInt(4) == 0 ? 12 : 0;
            IntBinaryOperator hills = (x, z) -> (int) Math.floor(200 + tilt * (x * Math.cos(turn) + z * Math.sin(turn)) + 4 * Math.sin(x / 90. + turn)) + (x > 150 ? cliff : 0)
                    + (rough == 0 ? 0 : Math.floorMod(x * 31 ^ z * 17, 2 + rough) == 0 ? 2 * rough : 0);
            // Round water as high as its middle and a little more or much less, on the map or only in the land cover.
            for (int k = random.nextInt(6); k > 0; k--) {
                int x = random.nextInt(340) - 20, z = random.nextInt(340) - 20;
                lakes.add(new double[] {x, z, 12 + random.nextInt(60), hills.applyAsInt(x, z) - 1 + new int[] {0, 0, 1, -2, -4, 3, -9, -20}[random.nextInt(8)], random.nextInt(4)});
            }
            int broad = 4 + random.nextInt(random.nextBoolean() ? 8 : 50);
            // All of it drawn once, for it is asked about very often.
            byte[] drawn = new byte[DRAWN * DRAWN];
            for (double[] l : lines) draw(drawn, l[0], l[1], l[2], l[3], broad, 1);
            for (int k = lakes.size() - 1; k >= 0; k--) draw(drawn, lakes.get(k)[0], lakes.get(k)[1], lakes.get(k)[0], lakes.get(k)[1], lakes.get(k)[2], 2 + k);
            IntBinaryOperator at = (x, z) -> x < -DRAWN / 2 || z < -DRAWN / 2 || x >= DRAWN / 2 || z >= DRAWN / 2 ? 0 : drawn[(z + DRAWN / 2) * DRAWN + x + DRAWN / 2];
            IntBinaryOperator water = (x, z) -> at.applyAsInt(x, z) < 2 ? DRY : (int) lakes.get(at.applyAsInt(x, z) - 2)[3];
            IntBinaryOperator land = (x, z) -> at.applyAsInt(x, z) < 2 ? hills.applyAsInt(x, z) : (int) lakes.get(at.applyAsInt(x, z) - 2)[3] - 4;
            IntBinaryOperator mapped = (x, z) -> {
                int k = at.applyAsInt(x, z);
                return k == 0 || k > 1 && lakes.get(k - 2)[4] == 0 ? 0 : k > 1 && lakes.get(k - 2)[4] == 3 ? CityWaterfront.OCEAN : BOTH;
            };
            Made made = new Made(canals(lines, mapped, land, water), 0, 0, 320, 320, land, water, null);
            try {
                int[] found = made.holds();
                steps += found[0];
                walls += found[1];
                if (found[0] + found[1] > 0) towns++;
            } catch (AssertionError e) { fail("town " + seed, e); }
            // Water on the map that is no canal's is all there.
            for (int i = 0; i < made.was.length; i++) {
                int x = i % 320, z = i / 320;
                if (made.wasWet(i) && mapped.applyAsInt(x, z) != 0 && !made.wet(i)) assertEquals(CityCanals.WALL, made.kind[i], "town " + seed + " lost water at " + x + ", " + z);
            }
            if (seed % 8 != 0) continue;
            Made other = new Made(canals(lines, mapped, land, water), 0, 0, 320, 320, land, water, random);
            assertArrayEquals(made.water, other.water);
            assertArrayEquals(made.ground, other.ground);
        }
        assertTrue(towns > 12 && steps > 2000 && walls > 100, towns + " towns have " + steps + " steps and " + walls + " columns of walls");
    }

    @Test void otherWaterIsNoCanal() {
        // No line, sea, and a canal in the mountains whose banks are a hundred blocks apart.
        assertFalse(canals(List.of(), BAND, ROOFS, NO_WATER).wet(0, 30), "a ditch or a pond");
        assertFalse(canals(LINE, (x, z) -> BAND.applyAsInt(x, z) == 0 ? 0 : CityWaterfront.OCEAN, ROOFS, NO_WATER).wet(0, 30), "the sea");
        IntBinaryOperator mountain = (x, z) -> 100 + Math.abs(Math.floorMod(x, 400) - 200);
        CityCanals high = canals(LINE, BAND, mountain, NO_WATER);
        for (int x = -300; x < 300; x += 13) assertFalse(high.wet(x, 30), "on a mountain");
        // Nor a dock, which was water without it nearly everywhere. Where only every other piece was there, it is a canal like others.
        for (int every : new int[] {1, 2}) {
            IntBinaryOperator water = (x, z) -> BAND.applyAsInt(x, z) != 0 && Math.floorMod(Math.floorDiv(x, 64), every) == 0 ? 62 : DRY;
            CityCanals docks = canals(LINE, BAND, (x, z) -> water.applyAsInt(x, z) == 62 ? 50 : 64, water);
            assertEquals(every == 2, docks.wet(0, 30), "one in " + every);
            if (every == 2) assertEquals(62, docks.level(80, 30), "as high as what was there");
            assertArrayEquals(new int[] {50, 62}, laid(docks, 10, 30, (x, z) -> 50, water), "keeps its bed");
        }
        // Nor is mapped water that lies further from the line than a canal is wide.
        CityCanals wide = canals(LINE, (x, z) -> z >= 25 && z < 300 ? CityWaterfront.LAKE : 0, ROOFS, NO_WATER);
        assertTrue(wide.wet(0, 80));
        assertFalse(wide.wet(0, 120));
    }

    @Test void aHouseInTheWaterStandsOnItsOwnWalls() {
        var house = new CitySource.Building(1, List.of(new double[] {10, 30, 22, 30, 22, 60, 10, 60}), 9, 0, "");
        var arch = new CitySource.Building(2, List.of(new double[] {60, 20, 70, 20, 70, 60, 60, 60}), 9, 4, "");
        CityCanals canals = canals(LINE, BAND, ROOFS, NO_WATER, house, arch);
        assertFalse(canals.wet(12, 33));
        assertEquals(CityCanals.WALL, canals.kind(12, 30));
        assertTrue(laid(canals, 12, 33, ROOFS, NO_WATER)[0] > canals.level(12, 33));
        assertTrue(canals.wet(8, 33));
        assertTrue(canals.wet(65, 33), "a house over the water on an arch");
    }

    @Test void distantVoxelsShowTheSameWater() {
        CityCanals canals = canals(LINE, BAND, ROOFS, NO_WATER);
        int level = canals.level(0, 30);
        for (int step = 2; step <= 8; step *= 2) for (int x = -200 + step / 2; x < 200; x += step) {
            int[] out = {64, DRY};
            canals.lay(step, x, 32 + step / 2 - 8, out);
            assertEquals(level, out[1], "voxels of " + step);
            assertTrue(out[0] <= level - 2);
            int[] bank = {64, DRY};
            canals.lay(step, x, 56 + step / 2, bank);
            assertTrue(bank[1] <= bank[0]);
        }
    }

    // A town from a tile ------------------------------------------------------------------------------

    /** Blocks are about .6 of these units. The canal is 24 units wide, with houses on both sides and one in it, a quay street and three crossings. */
    private static final int[] CANAL = {-64, 200, 4160, 200, 4160, 230, -64, 230};

    private static byte[] line(String kind, String... more) {
        String[] tags = new String[2 + more.length];
        tags[0] = "class";
        tags[1] = kind;
        System.arraycopy(more, 0, tags, 2, more.length);
        return CityFixture.layer("waterway", 2, tags, new int[] {-64, 215, 2000, 215, 4160, 215});
    }

    private static void town(Path save, byte[] waterway) throws Exception {
        List<byte[]> parts = new ArrayList<>();
        for (int x = 10; x < 500; x += 40) for (int z : new int[] {150, 262}) parts.add(CityFixture.building(9, new int[] {x, z, x + 34, z, x + 34, z + 30, x, z + 30}));
        parts.add(CityFixture.building(12, new int[] {380, 190, 420, 190, 420, 216, 380, 216}));
        parts.add(CityFixture.road("", "minor", 127, 20, 127, 420));
        parts.add(CityFixture.road("bridge", "minor", 287, 190, 287, 240));
        parts.add(CityFixture.road("", "minor", 287, 20, 287, 190));
        parts.add(CityFixture.road("", "minor", 287, 240, 287, 420));
        // Its paving is wider than the quay.
        parts.add(CityFixture.road("", "primary", 0, 240, 500, 240));
        parts.add(CityFixture.layer("water", 3, new String[] {"class", "lake"}, CANAL));
        if (waterway != null) parts.add(waterway);
        CityFixture.write(save, 8192, 8192, CityFixture.join(parts.toArray(byte[][]::new)));
        for (int x = 8190; x <= 8194; x++) for (int z = 8190; z <= 8194; z++) if (x != 8192 || z != 8192) CityFixture.write(save, x, z, new byte[0]);
    }

    private static final class World {
        final CityEarthGenerator city;
        private final Map<List<Integer>, LevelChunkSection> cubes = new HashMap<>();
        World(CityEarthGenerator city) { this.city = city; }
        BlockState at(int x, int y, int z) {
            return cubes.computeIfAbsent(List.of(x >> 4, y >> 4, z >> 4), cube -> city.generate(cube.get(0), cube.get(1), cube.get(2),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>())).getBlockState(x & 15, y & 15, z & 15);
        }
        boolean solid(int x, int y, int z) { return !at(x, y, z).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty(); }
        /** Half blocks of the highest place to stand in a column up to some height. The railing at the round end of a deck doesn't count. */
        int stand(int x, int y, int z) {
            while (!solid(x, y, z) || at(x, y, z).is(STONE_BRICK_WALL)) y--;
            BlockState on = at(x, y, z);
            return 2 * y + (on.getBlock() instanceof SlabBlock && on.getValue(SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM ? 1 : 2);
        }
    }

    @Test void aTownLiesRoundItsCanal() throws Exception {
        town(save, line("canal"));
        try (var map = CityStyleFixtureTest.land()) {
            World world = new World(CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4));
            CityCanals canals = world.city.canals();
            int open = 0, decked = 0, housed = 0, piers = 0;
            for (int x = 16; x < 272; x++) for (int z = 112; z < 144; z++) {
                if (canals.kind(x, z) == CityCanals.WALL) {
                    for (int y = canals.level(x, z); y > canals.level(x, z) - 2; y--) assertTrue(world.solid(x, y, z), "a wall down to the bed at " + x + ", " + z);
                    if (canals.mask(x >> 6, z >> 6)[(z & 63) * 64 + (x & 63)] == CityCanals.BUILT) {
                        housed++;
                        assertTrue(world.solid(x, canals.level(x, z) + 3, z) || world.solid(x, canals.level(x, z) + 9, z) || world.solid(x, canals.level(x, z) + 12, z), "the house is whole");
                    }
                }
                if (!canals.wet(x, z)) continue;
                int level = canals.level(x, z), bed = level;
                String place = x + ", " + level + ", " + z;
                if (world.at(x, level, z).is(STONE_BRICKS) && Math.abs(x - 171) < 6) {
                    piers++;
                    continue;
                }
                assertSame(WATER, world.at(x, level, z).getBlock(), "no canal is filled, at " + place);
                while (world.at(x, bed, z).getBlock() == WATER) bed--;
                assertTrue(level - bed >= (canals.kind(x, z) == CityCanals.SILL ? 1 : 2) && level - bed <= 3, "depth " + (level - bed) + " at " + place);
                assertTrue(Set.of(MUD, GRAVEL, CLAY, STONE_BRICKS).contains(world.at(x, bed, z).getBlock()), "bed of " + world.at(x, bed, z));
                if (Math.abs(x - 171) > 16) assertFalse(world.city.cleared(x, z, level + 9), "a house over the water stays, at " + place);
                assertFalse(world.solid(x, level + 1, z), "room over the water at " + place);
                if (world.solid(x, level + 2, z) || world.solid(x, level + 3, z) || world.solid(x, level + 4, z)) decked++; else open++;
                for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
                    assertTrue(world.solid(x + d[0], level, z + d[1]) || world.at(x + d[0], level, z + d[1]).getBlock() == WATER, "held at " + place);
            }
            assertTrue(piers < 30, piers + " columns of the bridge's piers");
            assertTrue(open > 3000 && decked > 100 && housed > 30, open + " open, " + decked + " under decks, " + housed + " under the house");
            // Both streets go over, the one with a bridge on the map and the one without. Nobody has to jump more than a block.
            for (int x : new int[] {(int) (127 * .5972), (int) (287 * .5972)}) {
                int last = Integer.MIN_VALUE, over = 0;
                for (int z = 104; z < 150; z++) {
                    int here = world.stand(x, canals.level(x, 128) + 12, z);
                    if (canals.wet(x, z)) {
                        over++;
                        assertTrue(here >= 2 * canals.level(x, z) + 6, "a deck at " + x + ", " + z);
                    }
                    if (last != Integer.MIN_VALUE) assertTrue(Math.abs(here - last) <= 2, "from " + last + " to " + here + " at " + x + ", " + z);
                    last = here;
                }
                assertTrue(over > 12, "crosses the canal");
            }
        }
    }

    /** At a corner a quay can be steep enough for the mouth of a cave, as in Hamburg, and the water stood open to it. */
    @Test void noCaveOpensIntoACanal() throws Exception {
        town(save, line("canal"));
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            CityCanals canals = city.canals();
            int held = 0, left = 0;
            for (int cx = 2; cx < 6; cx++) for (int cz = 6; cz < 9; cz++) for (int cy = 2; cy < 6; cy++) {
                // All of it a cave.
                LevelChunkSection cube = new LevelChunkSection(EarthShorelineTest.biomes);
                city.closeBanks(cube, cx, cy, cz);
                for (int i = 0; i < 4096; i++) {
                    int x = (cx << 4) + (i & 15), y = (cy << 4) + (i >> 8), z = (cz << 4) + (i >> 4 & 15);
                    boolean beside = false;
                    for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) beside |= canals.wet(x + dx, z + dz);
                    boolean wall = beside && !canals.wet(x, z) && y <= city.surfaceY(x, z) && y >= canals.level(x, z) - 3;
                    boolean solid = !cube.getBlockState(i & 15, i >> 8, i >> 4 & 15).isAir();
                    if (wall) {
                        held++;
                        assertTrue(solid, "open at " + x + ", " + y + ", " + z);
                    } else if (!beside || canals.wet(x, z) || y > city.surfaceY(x, z)) {
                        left++;
                        assertFalse(solid, "filled at " + x + ", " + y + ", " + z);
                    }
                }
            }
            assertTrue(held > 400 && left > 1000, held + " held, " + left + " left alone");
        }
    }

    @Test void aStreetOnAJaggedQuayIsLevel() {
        // The bank goes in and out by three blocks. The street's middle is six to nine blocks from it.
        IntBinaryOperator jagged = (x, z) -> z >= 25 && z < 39 + Math.floorMod(x, 4) ? CityWaterfront.LAKE : 0;
        CityCanals canals = canals(LINE, jagged, ROOFS, NO_WATER);
        int level = canals.level(0, 30);
        for (int x = -200; x < 200; x++) {
            assertEquals(level + 2, canals.street(x + .5, 48.5, level + 9), 1e-6, "neither high ground");
            assertEquals(level + 2, canals.street(x + .5, 48.5, level - 3), 1e-6, "nor low ground moves it");
        }
        assertEquals(level + 9, canals.street(.5, 90, level + 9), "further off it is as it was");
        // Nor does a bridge over it bring it down to the water.
        assertEquals(.5, canals.room(.5, 48.5));
        assertTrue(canals.room(.5, 90) > 100);
    }

    @Test void canalsNeedTheLineOfOne() throws Exception {
        byte[] good = line("canal");
        byte[] broken = good.clone();
        // The geometry's first command becomes one that doesn't exist.
        for (int i = 0; i < broken.length - 1; i++) if (broken[i] == 34 && broken[i + 2] == 9) { broken[i + 2] = 12; break; }
        assertFalse(java.util.Arrays.equals(good, broken));
        Map<String, byte[]> others = new HashMap<>();
        for (String kind : new String[] {"river", "stream", "ditch", "drain"}) others.put(kind, line(kind));
        others.put("in a tunnel", line("canal", "brunnel", "tunnel"));
        others.put("on an aqueduct", line("canal", "brunnel", "bridge"));
        others.put("broken", broken);
        others.put("none", null);
        for (var other : others.entrySet()) {
            Path world = Files.createDirectories(save.resolve(other.getKey()));
            town(world, other.getValue());
            CitySource source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
            assertTrue(source.canals(0, 0, 256, 30).isEmpty(), other.getKey());
            assertEquals(1, source.query(228, 114, 20).buildings().size(), "the rest of the tile is read: " + other.getKey());
        }
        Path world = Files.createDirectories(save.resolve("canal"));
        town(world, good);
        assertEquals(1, new CitySource(world, MercatorGrid.UNIT, false, null, true).canals(0, 0, 256, 30).size());
        assertTrue(new CitySource(world, MercatorGrid.UNIT, false, null, false).canals(0, 0, 256, 30).isEmpty(), "older styles don't read them");
    }

    @Test void olderStylesHaveNoCanalsAndOtherTownsNoChange() throws Exception {
        Path with = Files.createDirectories(save.resolve("with")), without = Files.createDirectories(save.resolve("without"));
        town(with, line("canal"));
        town(without, null);
        try (var map = CityStyleFixtureTest.land()) {
            var old = CityEarthGenerator.Style.HORIZON_V3;
            assertEquals(CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, without, old)), CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, with, old)));
            assertNull(CityStyleFixtureTest.city(map, with, old).canals());
            // Without a line streets-v4 is as it would be if nobody knew of canals.
            var now = CityEarthGenerator.Style.STREETS_V4;
            CityEarthGenerator none = CityStyleFixtureTest.city(map, without, now);
            var field = CityEarthGenerator.class.getDeclaredField("canals");
            field.setAccessible(true);
            field.set(none, null);
            assertEquals(CityStyleFixtureTest.digests(none), CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, without, now)));
            assertNotEquals(CityStyleFixtureTest.digests(none).get("near"), CityStyleFixtureTest.digests(CityStyleFixtureTest.city(map, with, now)).get("near"));
            assertTrue(none.farFingerprint().endsWith(",canals=v1"));
        }
    }

    @Test void onlyLevelsWithHousesReadTheMap() throws Exception {
        // No tile is there, and reading one throws.
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            for (int level = 4; level <= 8; level++) for (int k = 0; k < 9; k++) {
                city.farColumn(level, k % 3 - 1, k / 3 - 1, new FarColumn());
                city.farPreview(level, k % 3 - 1, k / 3 - 1, new FarColumn());
                // Nor does the question whether the sea is near.
                city.nearSea(k * 97, k * 31, 1 << level);
            }
            assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> city.farColumn(3, 0, 0, new FarColumn()));
        }
    }

    @Test void aCanalIsNotTheSea() throws Exception {
        town(save, line("canal"));
        // A metre above the sea, so that the canal is as high as the sea.
        try (var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 1, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            int seen = 0;
            for (int x = 20; x < 260; x += 3) {
                if (!city.canals().wet(x, 128)) continue;
                seen++;
                assertEquals(EarthGenerator.SEA, city.waterY(x, 128));
                for (int voxel = 1; voxel <= 64; voxel *= 2) {
                    assertFalse(city.sea(x, 128, voxel));
                    assertFalse(city.nearSea(x, 128, voxel), "no beach beside it");
                }
            }
            assertTrue(seen > 50);
        }
    }

    /** A town whose ground is below the sea, and one whose canal is a dock the land cover has: while their cover is refused one is all sea, and the other dry. */
    @Test void whatWasMadeWithoutTheLandCoverIsMadeAgain() throws Exception {
        town(save, line("canal"));
        for (boolean dock : new boolean[] {false, true}) {
            IntBinaryOperator cover = (x, z) -> dock && z + 22264 > 108 && z + 22264 < 148 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
            try (var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> dock ? 4 : -3, cover)) {
                CityEarthGenerator clean = late(map, map.cover);
                var right = EarthShoreV2Test.whenThere(() -> columns(clean));
                assertEquals(!dock, EarthShoreV2Test.whenThere(() -> clean.canals().wet(100, 128)));
                EarthShoreV2Test.refused(map, (refused, arrive) -> {
                    CityEarthGenerator city = late(map, refused);
                    var wrong = EarthShoreV2Test.whenThere(() -> columns(city));
                    assertNotEquals(right, wrong);
                    // Streets, plots and cubes too.
                    EarthShoreV2Test.whenThere(() -> stands(city));
                    assertEquals(dock, EarthShoreV2Test.whenThere(() -> city.canals().wet(100, 128)), "without the cover it is the other way round");
                    for (int again = 0; again < 3; again++) {
                        long mark = city.lackMark();
                        city.canals().kind(100 + again, 128);
                        assertNotNull(city.lackedSince(mark), "whoever asks hears that the cover is lacking");
                    }
                    arrive.call();
                    // The first column asked about is right, and so is the rest, near and far.
                    assertEquals(!dock, EarthShoreV2Test.whenThere(() -> city.canals().wet(100, 128)));
                    long mark = city.lackMark();
                    assertEquals(right, EarthShoreV2Test.whenThere(() -> columns(city)));
                    assertNull(city.lackedSince(mark));
                    var is = EarthShoreV2Test.whenThere(() -> stands(city));
                    is.entrySet().removeAll(EarthShoreV2Test.whenThere(() -> stands(clean)).entrySet());
                    // Under a dock the kinds of rock aren't the same any more, which has nothing to do with the town.
                    if (dock) is.keySet().removeIf(cube -> cube.startsWith("cube"));
                    assertEquals(Set.of(), is.keySet(), "made without the cover and kept");
                    for (int z = 84; z < 180; z += 3) for (int x = 24; x < 200; x += 8) {
                        int a = x, b = z;
                        assertEquals(EarthShoreV2Test.whenThere(() -> clean.surfaceY(a, b)), EarthShoreV2Test.whenThere(() -> city.surfaceY(a, b)), x + ", " + z);
                    }
                });
            }
        }
    }

    /** Ground that was read without some data is used while that is lacking, and whoever asks hears of it, however often and about whichever column. */
    @Test void whoAsksHearsWhatWasLacking() throws Exception {
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            var lacking = new java.util.concurrent.atomic.AtomicBoolean(true);
            java.util.function.BooleanSupplier still = lacking::get;
            CityCanals canals = new CityCanals((x, z, width, margin) -> LINE, (x, z, width) -> {
                int side = width + 24;
                int[] flags = new int[side * side];
                for (int i = 0; i < flags.length; i++) flags[i] = BAND.applyAsInt(x - 12 + i % side, z - 12 + i / side);
                return CityWaterfront.raster(x - 12, z - 12, side, flags);
            }, (x, z, width) -> List.of(), (level, x, z, out) -> {
                out[0] = lacking.get() ? 90 : 64;
                out[1] = DRY;
                if (lacking.get()) city.lacks(still);
            }, (x, z) -> 1, (x, z) -> .5, city);
            try (var workers = java.util.concurrent.Executors.newFixedThreadPool(4)) {
                for (int again = 0; again < 200; again++) {
                    int x = again % 9 * 30;
                    assertTrue(workers.submit(() -> {
                        long mark = city.lackMark();
                        return canals.level(x, 30) == 89 && city.lackedSince(mark) != null;
                    }).get(), "at " + x);
                }
                assertTrue(canals.ready(1, 0, 30));
                lacking.set(false);
                assertFalse(canals.ready(1, 0, 30));
                for (int again = 0; again < 200; again++) {
                    int x = again % 9 * 30;
                    assertTrue(workers.submit(() -> {
                        long mark = city.lackMark();
                        return canals.level(x, 30) == 63 && city.lackedSince(mark) == null;
                    }).get(), "at " + x);
                }
            }
        }
    }

    private CityEarthGenerator late(EarthShorelineTest.SyntheticWorld map, WorldCoverSource cover) {
        CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), map.tiles, cover, null, null, null, null,
                save, false, CityEarthGenerator.Style.STREETS_V4);
        EarthShoreV2Test.pin(city, true);
        city.enableHydrologyV4();
        return city;
    }

    /** The ground and the water of columns at every level with houses. */
    private static List<Integer> columns(CityEarthGenerator city) {
        List<Integer> out = new ArrayList<>();
        int[] at = new int[2];
        for (int level = 0; level <= 3; level++) for (int z = 84; z < 180; z += Math.max(3, 1 << level)) for (int x = 24; x < 240; x += 20) {
            city.farGround(level, x, z, at);
            out.add(at[0]);
            out.add(at[1]);
        }
        return out;
    }

    /** What stands along the canal: cubes, and far columns of every level with houses. */
    private static Map<String, String> stands(CityEarthGenerator city) {
        Map<String, String> out = new java.util.TreeMap<>();
        for (int cx = 1; cx <= 12; cx += 3) for (int cz = 6; cz <= 9; cz++) for (int cy = 3; cy <= 6; cy++) {
            LevelChunkSection cube = city.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            out.put("cube " + cx + " " + cy + " " + cz, blocks(List.of(cube)));
        }
        for (int level = 0; level <= 3; level++) for (int cz = 96 >> 4 + level; cz <= 159 >> 4 + level; cz++) for (int cx = 0; cx <= 200 >> 4 + level; cx += 1 + (4 >> level)) {
            FarColumn far = new FarColumn();
            city.farColumn(level, cx, cz, far);
            out.put("far " + level + " " + cx + " " + cz, blocks(far.packet != null && far.sections.isEmpty() ? far.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : far.sections));
        }
        return out;
    }

    private static String blocks(List<LevelChunkSection> sections) {
        StringBuilder out = new StringBuilder();
        for (LevelChunkSection s : sections) for (int i = 0; s != null && i < 4096; i++) out.append((char) net.minecraft.world.level.block.Block.getId(s.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
        return Integer.toHexString(out.toString().hashCode());
    }

    /** The thread of a server never reads the map or makes a square for a canal. It is told to come again, and a worker looks meanwhile. */
    @Test void aTickWaitsForNoCanal() throws Exception {
        town(save, line("canal"));
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator ready = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            var open = ready.surface(100, 84, ready.surfaceY(100, 84), DRY, 0);
            Map<String, java.util.function.Consumer<CityEarthGenerator>> questions = new java.util.TreeMap<>(Map.of(
                    "placementSurface", city -> city.placementSurface(100, 128, 80, DRY, 0),
                    "farSurface", city -> city.farSurface(0, 100, 128, 80, DRY, 0),
                    "underwaterPlants", city -> city.underwaterPlants(open, 100, 128),
                    "farGround", city -> city.farGround(2, 100, 128, new int[2])));
            for (var question : questions.entrySet()) {
                question.getValue().accept(ready);
                CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
                LandmarksTest.tickedHere(city);
                assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> question.getValue().accept(city), question.getKey());
                for (int wait = 0; wait < 1000 && !city.canals().ready(1, 100, 128); wait++) Thread.sleep(10);
                assertTrue(city.canals().ready(1, 100, 128), "a worker looks for " + question.getKey());
            }
            // A voxel at the corner of a square is drawn from four of them.
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            city.canals().kind(128, 128);
            assertTrue(city.canals().ready(1, 128, 128));
            for (int step = 2; step <= 8; step *= 2) {
                assertFalse(city.canals().ready(step, 128, 128));
                assertFalse(city.canals().ready(step, 128, 192 + 1));
            }
            city.canals().prepare(8, 128, 128);
            assertTrue(city.canals().ready(8, 128, 128) && city.canals().ready(2, 128, 128));
        }
    }

    /** A marsh by the sea asks at every level what water is there, and no map is known where there is no town. */
    @Test void naturalWaterNeedsNoMap() throws Exception {
        try (var map = CityStyleFixtureTest.land()) {
            CityEarthGenerator city = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.STREETS_V4);
            assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> city.waterY(40, 128));
            assertEquals(DRY, city.naturalWater(40, 128));
            assertEquals(EarthGenerator.SEA, city.naturalWater(-120, 128));
            CityEarthGenerator old = CityStyleFixtureTest.city(map, save, CityEarthGenerator.Style.HORIZON_V3);
            assertEquals(old.waterY(-120, 128), old.naturalWater(-120, 128));
        }
    }

    /** From streets-v4 on, what is land follows the map's canals too. This gives a world a map that has nothing round a place. */
    static void mapWithout(Path world, EarthGenerator generator, int x, int z) throws IOException {
        GeoPoint at = generator.grid().tryBlockCentre(x, z);
        int tx = (int) ((at.longitude() + 180)*16384/360);
        int ty = (int) ((.5 - Math.log(Math.tan(Math.PI/4 + Math.toRadians(at.latitude())/2))/(2*Math.PI))*16384);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) CityFixture.write(world, tx+i, ty+j, new byte[0]);
    }
}
