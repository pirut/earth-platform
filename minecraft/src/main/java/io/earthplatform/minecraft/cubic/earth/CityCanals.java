package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;

/**
 * The canals of streets-v4: mapped water with the middle line of a canal running through it, which the land cover and the river
 * map are too coarse for. They are part of the ground every level is made from, so streets, houses, trees and distant voxels all
 * meet the same water.
 *
 * <p>The height of the water is one smooth field over the whole map, rounded to blocks. It is read off a fixed grid and never off
 * the place that asks, and never changes by more than a block in {@value #RUN}. Where it does, there is a sill across the canal.
 */
final class CityCanals {
    static final int SIDE = 64;
    /** Blocks between the points of the grid the water's height is worked out on. */
    static final int CELL = 512;
    /** Metres from its middle line that a canal reaches at most. */
    private static final double REACH = 60;
    /** Share of the canals of a square mile that were water already from which they are the docks of a harbour, with rules of their own. */
    private static final double HARBOUR = .85;
    /** Blocks of canal to one look at its banks, and from the water's edge to where the ground is read. */
    private static final int EVERY = 16, BESIDE = 6;
    /** Blocks along which the water changes by one at most. */
    private static final int RUN = 8;
    /** Blocks between the low and the high banks of a square mile from which a canal is left alone. */
    private static final int STEEP = 48;
    /** Blocks between the heights of a cell and of those round it up to which they are taken for the same. */
    private static final double ALIKE = 1.5;
    /** Blocks beside a canal in which the ground is fitted to it. */
    private static final int BANK = 32;
    /** Share of the ground that is built on from which a canal has walls. */
    private static final double TOWN = .15;
    private static final int WIDE = 3 * SIDE;

    interface Lines { List<double[]> at(int x, int z, int width, int margin); }
    interface Mapped { CityWaterfront at(int x, int z, int width); }
    interface Houses { List<CitySource.Building> at(int x, int z, int width); }
    /** The ground without canals. */
    interface Ground { void at(int level, int x, int z, int[] out); }
    interface Scale { double at(int x, int z); }

    /**
     * The columns of a square: what they are, how many blocks a canal is away, how high its water stands and the smooth height that
     * was rounded for it.
     */
    private record Square(byte[] kind, float[] away, short[] level, float[] height) {}
    private record Last(int cx, int cz, Square square) {}
    /** The square that was asked for last, by any thread. */
    private Last last;
    private static final Square NOTHING = new Square(null, null, null, null);
    static final byte GROUND = 0, WATER = 1, DEEP = 2, SILL = 3, WALL = 4, STAYS = 5;
    /** Mapped water of a square, 1 is a canal's, 2 is any other, 3 is under a building, and how high it stands in canals. */
    private record Mask(byte[] water, float[] height) {}
    private static final Mask NO_CANAL = new Mask(new byte[0], new float[0]);
    static final byte CANAL = 1, OTHER = 2, BUILT = 3;
    /** Banks of a cell, sorted, and the levels of the water that was in its canals already, sorted, out of so many looks. */
    private record Banks(int[] ground, int[] water, int looks) {}

    private final Lines lines;
    private final Mapped map;
    private final Houses houses;
    private final Ground ground;
    private final Scale scale;
    private final DoubleBinaryOperator built;
    private final RotatingCache<Long, Mask> masks = new RotatingCache<>(4096);
    private final RotatingCache<Long, Square> squares = new RotatingCache<>(2048);
    private final RotatingCache<Long, Banks> banks = new RotatingCache<>(1024);
    private final RotatingCache<Long, double[]> nodes = new RotatingCache<>(1024);
    private final RotatingCache<Long, double[]> towns = new RotatingCache<>(1024);

    /** @param built the share of the ground that is built on in a town at a place */
    CityCanals(Lines lines, Mapped map, Houses houses, Ground ground, Scale scale, DoubleBinaryOperator built) {
        this.lines = lines;
        this.map = map;
        this.houses = houses;
        this.ground = ground;
        this.scale = scale;
        this.built = built;
    }

    void shed() {
        masks.shed();
        squares.shed();
        banks.shed();
        nodes.shed();
        towns.shed();
        last = null;
    }

    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    /** Whether nothing has to be read to tell what a column is. */
    boolean ready(int x, int z) { return squares.get(key(Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE))) != null; }

    // Water ---------------------------------------------------------------------------------------

    /** The place nearest to a point on the middle lines of canals, or null if none is in reach. Never depends on the order of the lines. */
    @Nullable private static double[] middle(List<double[]> lines, double x, double z, double reach) {
        double[] best = null;
        double least = reach * reach;
        for (double[] s : lines) {
            double dx = s[2] - s[0], dz = s[3] - s[1], square = dx * dx + dz * dz;
            double t = square < 1e-9 ? 0 : Math.clamp(((x - s[0]) * dx + (z - s[1]) * dz) / square, 0, 1);
            double px = s[0] + t * dx, pz = s[1] + t * dz, away = (px - x) * (px - x) + (pz - z) * (pz - z);
            if (away > least || best != null && away == least && (px > best[0] || px == best[0] && pz >= best[1])) continue;
            if (best == null) best = new double[2];
            best[0] = px;
            best[1] = pz;
            least = away;
        }
        return best;
    }

    /** What the map has in each column of a square with a canal in it, or nothing. */
    byte[] mask(int cx, int cz) { return mapped(cx, cz).water; }

    private Mask mapped(int cx, int cz) {
        Mask known = masks.get(key(cx, cz));
        if (known != null) return known;
        int x0 = cx * SIDE, z0 = cz * SIDE;
        double reach = REACH / scale.at(x0 + SIDE / 2, z0 + SIDE / 2);
        Mask made = NO_CANAL;
        List<double[]> near = lines.at(x0, z0, SIDE, (int) Math.ceil(reach));
        if (!near.isEmpty()) {
            CityWaterfront water = map.at(x0, z0, SIDE);
            byte[] out = new byte[SIDE * SIDE];
            float[] height = new float[out.length];
            boolean any = false;
            for (int i = 0; i < out.length; i++) {
                int x = x0 + i % SIDE, z = z0 + i / SIDE;
                int flags = water.flags(x, z);
                if ((flags & (CityWaterfront.LAKE | CityWaterfront.OCEAN)) == 0) continue;
                double[] middle = (flags & CityWaterfront.OCEAN) != 0 ? null : middle(near, x + .5, z + .5, reach);
                // One height from bank to bank, so that a step in the water always goes across it. Where nothing tells the height it stays dry.
                if (middle != null) height[i] = (float) height(middle[0], middle[1]);
                boolean canal = middle != null && !Float.isNaN(height[i]);
                out[i] = canal ? CANAL : OTHER;
                any |= canal;
            }
            if (any) {
                // A house that the map has in the water stands in it, down to the bed.
                long[] rows = new long[SIDE];
                for (var b : houses.at(x0, z0, SIDE)) if (b.base() == 0) CityStreets.fill(rows, b.rings(), x0, z0);
                for (int i = 0; i < out.length; i++) if (out[i] == CANAL && (rows[i / SIDE] >>> i % SIDE & 1) != 0) out[i] = BUILT;
                made = new Mask(out, height);
            }
        }
        Mask raced = masks.putIfAbsent(key(cx, cz), made);
        return raced == null ? made : raced;
    }

    // Level ---------------------------------------------------------------------------------------

    /** Looks at both banks of the canals in a cell, wherever their middle lines cross a grid. */
    private Banks banks(int cx, int cz) {
        Banks known = banks.get(key(cx, cz));
        if (known != null) return known;
        int x0 = cx * CELL, z0 = cz * CELL, reach = (int) Math.ceil(REACH / scale.at(x0 + CELL / 2, z0 + CELL / 2));
        int[] land = new int[64], wet = new int[64], at = new int[2];
        int dry = 0, soaked = 0;
        // A piece on the border of two tiles comes twice.
        Set<Long> looks = new HashSet<>();
        Map<Long, CityWaterfront> parts = new HashMap<>();
        BiPredicate<Double, Double> mapped = (x, z) -> {
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z), qx = Math.floorDiv(bx, CELL), qz = Math.floorDiv(bz, CELL);
            CityWaterfront part = parts.get(key(qx, qz));
            if (part == null) parts.put(key(qx, qz), part = map.at(qx * CELL, qz * CELL, CELL));
            return part.has(bx, bz, CityWaterfront.LAKE | CityWaterfront.OCEAN);
        };
        for (double[] s : lines.at(x0, z0, CELL, 0)) {
            double dx = s[2] - s[0], dz = s[3] - s[1], length = Math.hypot(dx, dz);
            if (length < .01) continue;
            boolean across = Math.abs(dx) >= Math.abs(dz);
            double from = across ? s[0] : s[1], to = across ? s[2] : s[3], low = Math.min(from, to), high = Math.max(from, to);
            for (int line = (int) Math.ceil(low / EVERY) * EVERY; line < high; line += EVERY) {
                double t = (line - from) / (to - from), x = s[0] + t * dx, z = s[1] + t * dz;
                int mx = (int) Math.floor(x), mz = (int) Math.floor(z);
                if (mx < x0 || mz < z0 || mx >= x0 + CELL || mz >= z0 + CELL || !mapped.test(x, z) || !looks.add(key(mx, mz))) continue;
                ground.at(0, mx, mz, at);
                if (at[1] > at[0]) {
                    if (soaked == wet.length) wet = Arrays.copyOf(wet, 2 * soaked);
                    wet[soaked++] = at[1];
                }
                for (int side = -1; side <= 1; side += 2) {
                    double ox = -side * dz / length, oz = side * dx / length;
                    int d = 2;
                    while (d <= reach && mapped.test(x + d * ox, z + d * oz)) d += 2;
                    if (d > reach || mapped.test(x + (d + BESIDE) * ox, z + (d + BESIDE) * oz)) continue;
                    d += BESIDE;
                    ground.at(0, (int) Math.floor(x + d * ox), (int) Math.floor(z + d * oz), at);
                    if (at[1] > at[0]) continue;
                    if (dry == land.length) land = Arrays.copyOf(land, 2 * dry);
                    land[dry++] = at[0];
                }
            }
        }
        land = Arrays.copyOf(land, dry);
        wet = Arrays.copyOf(wet, soaked);
        Banks made = new Banks(land, wet, looks.size()), raced = banks.putIfAbsent(key(cx, cz), made);
        return raced == null ? made : raced;
    }

    /** The height of the water in the middle of a cell, going by its own banks and those of the eight cells round it, how many looks that is, and the share of them that was water already. */
    double[] node(int cx, int cz) {
        double[] known = nodes.get(key(cx, cz));
        if (known != null) return known;
        int[] land = {}, wet = {};
        int looks = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            Banks b = banks(cx + i, cz + j);
            looks += b.looks;
            land = joined(land, b.ground);
            wet = joined(wet, b.water);
        }
        Arrays.sort(land);
        Arrays.sort(wet);
        double height = 0;
        if (looks > 0) {
            // Where much of the water was there before, the rest is as high as that.
            double share = Math.clamp((wet.length / (double) looks - .1) / .2, 0, 1);
            if (land.length == 0) share = 1;
            // A block under the low banks. They are whole blocks, so this is as far from being rounded the other way as it can be.
            if (share < 1) height += (1 - share) * (land[(land.length - 1) / 4] - 1);
            if (share > 0 && wet.length > 0) height += share * wet[wet.length / 2];
            // Nor can one height be right for a canal in the mountains.
            if (share > 0 && wet.length == 0 || land.length > 0 && land[land.length * 9 / 10] - land[land.length / 10] > STEEP) looks = 0;
        }
        double[] made = {height, looks, looks == 0 ? 0 : wet.length / (double) looks}, raced = nodes.putIfAbsent(key(cx, cz), made);
        return raced == null ? made : raced;
    }

    /**
     * A node as a town has it: where its height is within {@value #ALIKE} of that in the middle of its neighbours', it is that one,
     * so that a flat town has one level although its ground is read a little differently from cell to cell.
     */
    private double[] town(int cx, int cz) {
        double[] known = towns.get(key(cx, cz));
        if (known != null) return known;
        double[] made = node(cx, cz);
        if (made[1] > 0) {
            double[][] near = new double[9][];
            double whole = 0, below = 0;
            for (int k = 0; k < 9; k++) whole += (near[k] = node(cx - 1 + k % 3, cz - 1 + k / 3))[1];
            Arrays.sort(near, Comparator.comparingDouble(n -> n[0]));
            for (double[] n : near) if (n[1] > 0 && 2 * (below += n[1]) >= whole) {
                if (Math.abs(n[0] - made[0]) <= ALIKE) made = new double[] {Math.round(n[0]), made[1], made[2]};
                break;
            }
        }
        double[] raced = towns.putIfAbsent(key(cx, cz), made);
        return raced == null ? made : raced;
    }

    private static int[] joined(int[] a, int[] b) {
        int[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** The smooth height of the water at a place, before it meets any other; NaN where nothing tells it, and in the docks of a harbour. */
    double height(double x, double z) {
        double u = x / CELL - .5, v = z / CELL - .5;
        int i = (int) Math.floor(u), j = (int) Math.floor(v);
        u -= i;
        v -= j;
        double sum = 0, whole = 0, before = 0;
        for (int b = 0; b < 2; b++) for (int a = 0; a < 2; a++) {
            double[] node = town(i + a, j + b);
            double w = (a == 0 ? 1 - u : u) * (b == 0 ? 1 - v : v) * node[1];
            sum += w * node[0];
            whole += w;
            before += w * node[2];
        }
        return whole > 0 && before <= HARBOUR * whole ? sum / whole : Double.NaN;
    }

    // Columns -------------------------------------------------------------------------------------

    private Square square(int x, int z) {
        int cx = Math.floorDiv(x, SIDE), cz = Math.floorDiv(z, SIDE);
        // Columns are asked about one after the other.
        Last last = this.last;
        if (last != null && last.cx == cx && last.cz == cz) return last.square;
        Square known = squares.get(key(cx, cz));
        if (known == null) {
            Square made = make(cx, cz);
            known = squares.putIfAbsent(key(cx, cz), made);
            if (known == null) known = made;
        }
        this.last = new Last(cx, cz, known);
        return known;
    }

    private Square make(int cx, int cz) {
        Mask[] masks = new Mask[9];
        boolean any = false;
        for (int k = 0; k < 9; k++) any |= (masks[k] = mapped(cx - 1 + k % 3, cz - 1 + k / 3)) != NO_CANAL;
        if (!any) return NOTHING;
        int x0 = (cx - 1) * SIDE, z0 = (cz - 1) * SIDE;
        byte[] map = new byte[WIDE * WIDE];
        float[] height = new float[map.length];
        for (int k = 0; k < 9; k++) if (masks[k] != NO_CANAL) for (int row = 0; row < SIDE; row++) {
            int to = (k / 3 * SIDE + row) * WIDE + k % 3 * SIDE;
            System.arraycopy(masks[k].water, row * SIDE, map, to, SIDE);
            System.arraycopy(masks[k].height, row * SIDE, height, to, SIDE);
        }
        int[] nearest = nearest(map);
        if (nearest == null) return NOTHING;
        meet(map, height, x0, z0);

        short[] level = new short[map.length];
        for (int i = 0; i < map.length; i++) if (map[i] == CANAL) level[i] = (short) Math.round(height[i]);
        byte[] kind = new byte[SIDE * SIDE], towns = new byte[16];
        float[] away = new float[SIDE * SIDE], smooth = new float[SIDE * SIDE];
        short[] levels = new short[SIDE * SIDE];
        for (int i = 0; i < kind.length; i++) {
            int x = SIDE + i % SIDE, z = SIDE + i / SIDE, k = z * WIDE + x, n = nearest[i];
            away[i] = n < 0 ? Float.MAX_VALUE : (float) Math.hypot(k % WIDE - n % WIDE, k / WIDE - n / WIDE);
            if (n < 0) continue;
            smooth[i] = height[n];
            levels[i] = level[n];
            if (map[k] == CANAL) {
                kind[i] = sill(map, level, k) ? SILL
                        : map[k - 2] == CANAL && map[k + 2] == CANAL && map[k - 2 * WIDE] == CANAL && map[k + 2 * WIDE] == CANAL ? DEEP : WATER;
            } else if (map[k] == OTHER) kind[i] = STAYS;
            else if (away[i] < 1.5 && (map[k] == BUILT || town(towns, x0, z0, x, z))) kind[i] = WALL;
        }
        return new Square(kind, away, levels, smooth);
    }

    /** Whether canals have walls in the 16-block square round a column, which is worked out once. */
    private boolean town(byte[] known, int x0, int z0, int x, int z) {
        int i = (z >> 4 & 3) * 4 + (x >> 4 & 3);
        if (known[i] == 0) known[i] = (byte) (built.applyAsDouble(x0 + (x & ~15) + 8, z0 + (z & ~15) + 8) >= TOWN ? 1 : 2);
        return known[i] == 1;
    }

    /** Whether the water beside is lower, so that it falls over the edge there: the low sill of a lock. */
    private static boolean sill(byte[] map, short[] level, int k) {
        for (int d : new int[] {1, -1, WIDE, -WIDE}) if (map[k + d] == CANAL && level[k + d] < level[k]) return true;
        return false;
    }

    /** Brings the height of a canal to that of the water it runs into, by a block in {@value #RUN} at most. */
    private void meet(byte[] map, float[] height, int x0, int z0) {
        float[] most = null, least = null;
        int[] at = new int[2];
        for (int z = 1; z < WIDE - 1; z++) for (int x = 1; x < WIDE - 1; x++) {
            int i = z * WIDE + x;
            if (map[i] != OTHER) continue;
            int by = map[i - 1] == CANAL ? i - 1 : map[i + 1] == CANAL ? i + 1 : map[i - WIDE] == CANAL ? i - WIDE : map[i + WIDE] == CANAL ? i + WIDE : -1;
            if (by < 0) continue;
            ground.at(0, x0 + x, z0 + z, at);
            if (at[1] <= at[0] || Math.abs(at[1] - height[by]) > SIDE / RUN - 1) continue;
            if (most == null) {
                Arrays.fill(most = new float[map.length], 1e6f);
                Arrays.fill(least = new float[map.length], -1e6f);
            }
            most[i] = least[i] = at[1];
        }
        if (most == null) return;
        spread(most, 1);
        spread(least, -1);
        for (int i = 0; i < map.length; i++) if (map[i] == CANAL) height[i] = Math.max(least[i], Math.min(most[i], height[i]));
    }

    /** The lowest any known height allows, or with -1 the highest, if it changes by a block in {@value #RUN} at most. */
    private static void spread(float[] of, int sign) {
        float a = sign / (float) RUN, b = a * 1.4142f;
        for (int pass = 0; pass < 2; pass++) for (int n = 0; n < of.length; n++) {
            int i = pass == 0 ? n : of.length - 1 - n, x = i % WIDE, z = i / WIDE, back = pass == 0 ? -1 : 1;
            boolean row = pass == 0 ? z > 0 : z < WIDE - 1;
            float best = of[i];
            if (pass == 0 ? x > 0 : x < WIDE - 1) best = nearer(best, of[i + back] + a, sign);
            if (row) {
                best = nearer(best, of[i + back * WIDE] + a, sign);
                if (x > 0) best = nearer(best, of[i + back * WIDE - 1] + b, sign);
                if (x < WIDE - 1) best = nearer(best, of[i + back * WIDE + 1] + b, sign);
            }
            of[i] = best;
        }
    }

    private static float nearer(float a, float b, int sign) { return sign > 0 ? Math.min(a, b) : Math.max(a, b); }

    /** The nearest canal column of each in the middle square, as its place in the window, or -1 where none is within {@value #BANK} blocks. */
    private static int[] nearest(byte[] map) {
        int width = SIDE + 2 * BANK, from = SIDE - BANK;
        // First the nearest in each line of columns from north to south, then the nearest of those to the west and east.
        int[] line = new int[SIDE * width];
        boolean any = false;
        for (int a = 0; a < width; a++) for (int last = -WIDE, z = from; z < 2 * SIDE + BANK; z++) {
            if (map[z * WIDE + from + a] == CANAL) {
                any = true;
                for (int up = Math.max(SIDE, z - (z - last - 1) / 2); up < Math.min(z, 2 * SIDE); up++) line[(up - SIDE) * width + a] = z;
                last = z;
            }
            if (z >= SIDE && z < 2 * SIDE) line[(z - SIDE) * width + a] = last;
        }
        if (!any) return null;
        int[] out = new int[SIDE * SIDE];
        for (int i = 0; i < out.length; i++) {
            int x = i % SIDE + BANK, row = i / SIDE * width, z = i / SIDE + SIDE, least = BANK * BANK + 1, best = -1;
            for (int d = 0; d * d < least; d++) for (int side = d == 0 ? 1 : -1; side <= 1; side += 2) {
                int down = line[row + x + side * d] - z, away = d * d + down * down;
                if (away >= least) continue;
                least = away;
                best = (down + z) * WIDE + from + x + side * d;
            }
            out[i] = best;
        }
        return out;
    }

    // Answers -------------------------------------------------------------------------------------

    private static int index(int x, int z) { return Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE); }

    /** What a column is made into. */
    byte kind(int x, int z) {
        Square s = square(x, z);
        return s == NOTHING ? GROUND : s.kind[index(x, z)];
    }

    /** Whether the water of a canal is in a column. */
    boolean wet(int x, int z) {
        byte kind = kind(x, z);
        return kind == WATER || kind == DEEP || kind == SILL;
    }

    /** The top of the water in the nearest canal, for a column that isn't further than {@value #BANK} blocks from it. */
    int level(int x, int z) { return square(x, z).level[index(x, z)]; }

    /** How much of a distant voxel a canal takes from which all of it is drawn as water. */
    private static final double DRAWN = .3;

    /** Whether a canal is drawn as water in a column, or in a distant voxel of so many blocks round a place. */
    boolean wet(int step, int x, int z) {
        if (step == 1) return wet(x, z);
        Square s = square(x, z);
        return s != NOTHING && s.away[index(x, z)] <= step && drawn(step, x, z);
    }

    /** Whether a canal is in a column that was dry ground without it. */
    boolean dug(int step, int x, int z) {
        if (!wet(step, x, z)) return false;
        int[] at = new int[2];
        ground.at(0, x, z, at);
        return at[1] <= at[0];
    }

    /** Whether a street's middle crosses the water about a place on it, rather than only running along the bank. */
    boolean crossed(int step, double x, double z, double dx, double dz) {
        for (int d = -4; d <= 4; d += 4) if (wet(step, (int) Math.floor(x + d * dx), (int) Math.floor(z + d * dz))) return true;
        return false;
    }

    /** What the ground is made of in a column, or null where it keeps its own. The top block, then those under it. */
    @Nullable Block[] blocks(int step, int x, int z, BooleanSupplier country) {
        byte kind = kind(x, z);
        if (wet(step, x, z) && (step > 1 || kind != SILL)) {
            long n = ((x >> 2) * 0x632BE59BD9B4E019L ^ (z >> 2) * 0x9E3779B97F4A7C15L) * 0x94D049BB133111EBL >>> 60;
            return new Block[] {n < 9 ? Blocks.MUD : n < 13 ? Blocks.GRAVEL : Blocks.CLAY, Blocks.DIRT};
        }
        if (step > 2 || kind != WALL && kind != SILL) return null;
        boolean bricks = country.getAsBoolean();
        return new Block[] {bricks && kind == WALL ? Blocks.SMOOTH_STONE : Blocks.STONE_BRICKS, bricks ? Blocks.BRICKS : Blocks.STONE_BRICKS};
    }

    /** Whether a voxel round a place is drawn as a canal. */
    private boolean drawn(int step, int x, int z) {
        int wet = 0, all = 0, stride = Math.max(1, step / 4), half = step >> 1;
        for (int b = -half; b < step - half; b += stride) for (int a = -half; a < step - half; a += stride) {
            all++;
            byte kind = kind(x + a, z + b);
            if (kind == WATER || kind == DEEP || kind == SILL) wet++;
        }
        return wet >= DRAWN * all;
    }

    /** Lays the canals into the natural ground and water of a column, or of a distant voxel of so many blocks. */
    void lay(int step, int x, int z, int[] out) {
        Square s = square(x, z);
        if (s == NOTHING) return;
        int i = index(x, z);
        double away = s.away[i];
        if (away > BANK || s.kind[i] == STAYS && out[1] > out[0]) return;
        int level = s.level[i];
        byte kind = s.kind[i];
        boolean water = wet(step, x, z);
        if (water) {
            int bed = step > 1 ? level - Math.max(2, step) : level - (kind == DEEP ? 3 : kind == SILL ? 1 : 2);
            // Water that was there already is as deep as it was.
            out[0] = out[1] == level && kind != SILL ? Math.min(out[0], bed) : bed;
            out[1] = level;
        } else {
            // What the land cover calls water here is none on the map, only the rim of the canal in its coarse cells.
            int land = out[1] > out[0] ? out[1] : out[0];
            out[0] = (int) Math.round(Math.clamp(land, level + least(away), s.kind[i] == STAYS ? Math.max(land, level + 2) : level + most(away)));
            out[1] = DRY;
        }
    }

    /**
     * Blocks over the water that the ground beside it has at least, and at most. Right at the edge that is one, or the slope from
     * there to the bed would be steep enough for the mouth of a cave. A street is laid on top of it.
     */
    private static double least(double away) { return 1 - Math.max(0, away - 4) / 3; }
    private static double most(double away) { return away < 3 ? 1 : 2 + Math.max(0, Math.min(away, 16) - 4) / 3 + Math.max(0, away - 16) * .75; }

    /** What a bridge stands on at a place with this ground or water: over a canal and right beside it always two blocks over the water. */
    int footing(int x, int z, int height) {
        Square s = square(x, z);
        return s == NOTHING || s.away[index(x, z)] >= 3 ? height : Math.max(height, s.level[index(x, z)] + 2);
    }

    /** How far a street can go down at a point of its middle line to pass under a bridge without letting a canal beside it run out. */
    double room(double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Square s = square(bx, bz);
        double away = s == NOTHING ? Float.MAX_VALUE : s.away[index(bx, bz)];
        // Its near side can be ten blocks closer, where it is two blocks over the water.
        return away > BANK ? Double.MAX_VALUE : .5 + Math.max(0, away - 20) / 2;
    }

    /** The height of a street that has this one without canals: high enough beside and over the water, and not too high. */
    double street(double x, double z, double height) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Square s = square(bx, bz);
        if (s == NOTHING) return height;
        int i = index(bx, bz);
        double away = s.away[i], water = s.height[i];
        if (away > BANK) return height;
        // With the pavement and a railing's foot on it this stays within three blocks of the water, however that was rounded.
        // The same for the whole width of a street on the quay, or it would have a bump for every corner of the bank.
        double slack = Math.max(0, away - 10) / 3;
        return Math.clamp(height, water + 2 - slack, water + 2 + slack);
    }
}
