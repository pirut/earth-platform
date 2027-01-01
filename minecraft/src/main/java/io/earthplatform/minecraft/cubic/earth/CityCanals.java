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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;

/**
 * The canals of streets-v4: mapped water with the middle line of a canal running through it, which the land cover and the river
 * map are too coarse for. They are part of the ground every level is made from, so streets, houses, trees and distant voxels all
 * meet the same water.
 *
 * <p>The height of the water is a function of the place on the map alone, so squares can be made in any order. It is worked out in
 * steps that each have a greatest slope, and together they stay under a block for each block: two columns of water side by side
 * never differ by more than one. Where they do by one, there is a sill. Each step is as wide as it can reach, and so exact:
 * <ol><li>{@link #height}, between the points of a fixed grid that differ by {@value #CLIMB} at most.
 * <li>{@link #field}: each column takes that of its place on the nearest middle line, so that a step goes straight across. Where the
 * nearest line changes, this can jump, and the lowest that rises by {@value #JOIN} for each block is taken instead.
 * <li>{@link #make}: water that isn't the canal's keeps its level, and the canal comes to it by a block in {@value #RUN}, for
 * {@value #MEET} blocks at most. Where it can't, it ends at a closed wall.</ol>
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
    /** Blocks along which a canal changes by one to come to other water, and by how many blocks it does so at most. */
    private static final int RUN = 8, MEET = 7;
    /** Blocks that two points of the grid side by side may differ by. Beyond that no level is right for a canal between them. */
    private static final int CLIMB = 46;
    /**
     * Blocks the water changes by for each block at most where the nearest middle line changes. Two places on lines are up to twice
     * {@value #REACH} blocks further apart than the columns they are nearest to, and the grid's slope is under .137 (49 blocks, as
     * {@link #town} moves points, by the root of 2, in {@value #CELL}). So nothing more than {@value #SIDE} blocks away matters.
     */
    private static final double JOIN = .4;
    /**
     * Blocks under its level up to which water that was there can be a canal's, where the same water doesn't go on beside it: small pieces
     * that the elevation has too low. What is lower is a river or a lake. Above its level any such piece is, for the elevation has roofs and
     * bridges in it and lifts pieces of a canal between them.
     */
    private static final int OWN = 3;
    /** Metres that the land cover draws water wider than it is: one of its cells. */
    private static final double RIM = 10;
    /** Blocks between the low and the high banks of a square mile from which a canal is left alone. */
    private static final int STEEP = 48;
    /** Blocks between the heights of a cell and of those round it up to which they are taken for the same. */
    private static final double ALIKE = 1.5;
    /** Blocks beside a canal in which the ground is fitted to it. */
    private static final int BANK = 32;
    /** Share of the ground that is built on from which a canal has walls. */
    private static final double TOWN = .15;
    /** The squares {@link #field} and {@link #make} look at, with {@value #SIDE} blocks round their own and with {@value #ROUND}. */
    private static final int JOINED = 3 * SIDE, ROUND = 96, WIDE = SIDE + 2 * ROUND;

    interface Lines { List<double[]> at(int x, int z, int width, int margin); }
    interface Mapped { CityWaterfront at(int x, int z, int width); }
    interface Houses { List<CitySource.Building> at(int x, int z, int width); }
    /** The ground without canals. */
    interface Ground { void at(int level, int x, int z, int[] out); }
    interface Scale { double at(int x, int z); }

    /**
     * The columns of a square: what they are, the square of how many blocks a canal is away, how high the nearest stands, and the smooth
     * height at the column itself, in eighths. {@code rim} is how far from a canal the land cover's water is only its own, drawn too wide.
     */
    private record Square(byte[] kind, short[] away, short[] level, short[] height, double rim) {}
    private static final Square NOTHING = new Square(null, null, null, null, 0);
    /** Further than any bank. */
    private static final short FAR = Short.MAX_VALUE;
    static final byte GROUND = 0, WATER = 1, DEEP = 2, SILL = 3, WALL = 4, STAYS = 5;
    /** Mapped water of a square, 1 is a canal's, 2 is any other, 3 is under a building, and how high it stands in canals, in eighths. Null without a canal. */
    private record Mask(byte[] water, @Nullable short[] height) {}
    static final byte CANAL = 1, OTHER = 2, BUILT = 3;
    /**
     * The same with its heights made smooth over the whole square, null where no canal is near. What was there already and is no canal's is
     * {@link #OTHER} here, and {@code stands} is how high such water stands beside a canal, or {@link #NONE}; null where there is none.
     */
    private record Field(byte[] water, @Nullable short[] height, @Nullable short[] stands) {}
    private static final short NONE = Short.MIN_VALUE;
    /** Banks of a cell, sorted, and the levels of the water that was in its canals already, sorted, out of so many looks. */
    private record Banks(int[] ground, int[] water, int looks) {}

    /** What is kept under a key. What was made while data was lacking is kept and read as {@link EarthGenerator#shared} has it. */
    private final class Kept<V> {
        final RotatingCache<Long, EarthGenerator.Shared<V>> all;
        final ConcurrentHashMap<Long, CompletableFuture<EarthGenerator.Shared<V>>> making = new ConcurrentHashMap<>();
        Kept(int most) { all = new RotatingCache<>(most); }
        EarthGenerator.Shared<V> at(long key, Supplier<V> make) {
            if (keeper != null) return keeper.shared(all, making, key, make);
            EarthGenerator.Shared<V> known = all.get(key);
            return known != null ? known : RotatingCache.singleFlight(making, key, () -> {
                var made = new EarthGenerator.Shared<>(make.get(), null);
                all.put(key, made);
                return made;
            });
        }
    }

    /** All that was made of one state of the land cover. Who began with an old one finishes with it, and nobody reads that again. */
    private final class Caches {
        final Kept<Mask> masks = new Kept<>(1024);
        final Kept<Field> fields = new Kept<>(1024);
        final Kept<Square> squares = new Kept<>(1024);
        final Kept<Banks> banks = new Kept<>(1024);
        final Kept<double[]> nodes = new Kept<>(1024), towns = new Kept<>(1024);
        /** The square that was asked for last, by any thread. Whoever reads it finds it whole, as nothing in it changes. */
        volatile Last last;
    }
    private record Last(int cx, int cz, EarthGenerator.Shared<Square> square) {}

    private final Lines lines;
    private final Mapped map;
    private final Houses houses;
    private final Ground ground;
    private final Scale scale;
    private final DoubleBinaryOperator built;
    /** Whose water this is, which knows what data was lacking; null in tests on made-up ground. */
    @Nullable private final EarthGenerator keeper;
    private volatile Caches caches;

    /** @param built the share of the ground that is built on in a town at a place */
    CityCanals(Lines lines, Mapped map, Houses houses, Ground ground, Scale scale, DoubleBinaryOperator built, @Nullable EarthGenerator keeper) {
        this.lines = lines;
        this.map = map;
        this.houses = houses;
        this.ground = ground;
        this.scale = scale;
        this.built = built;
        this.keeper = keeper;
        caches = new Caches();
    }

    void shed() {
        Caches now = caches;
        for (Kept<?> kept : List.of(now.masks, now.fields, now.squares, now.banks, now.nodes, now.towns)) kept.all.shed();
        now.last = null;
    }

    /** Begins anew, as the generator does with its own water once a file of the land cover has come that was refused. */
    void forget() { caches = new Caches(); }

    /** The ground says nothing of land cover that it lacked. Asked here, whoever reads a canal hears of it, and keeps nothing made of it. */
    private void hear(int x, int z) { if (keeper != null) keeper.coverKnown(x, z); }

    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    /** Whether nothing has to be read to tell what a column is, or a distant voxel of so many blocks round a place. */
    boolean ready(int step, int x, int z) {
        int half = step >> 1;
        for (int cz = Math.floorDiv(z - half, SIDE); cz <= Math.floorDiv(z + half, SIDE); cz++) for (int cx = Math.floorDiv(x - half, SIDE); cx <= Math.floorDiv(x + half, SIDE); cx++) {
            var known = caches.squares.all.get(key(cx, cz));
            if (known == null || keeper != null && !keeper.usable(known)) return false;
        }
        return true;
    }

    /** Reads all that {@link #ready} asks about. */
    void prepare(int step, int x, int z) {
        int half = step >> 1;
        for (int cz = Math.floorDiv(z - half, SIDE); cz <= Math.floorDiv(z + half, SIDE); cz++)
            for (int cx = Math.floorDiv(x - half, SIDE); cx <= Math.floorDiv(x + half, SIDE); cx++) square(cx * SIDE, cz * SIDE);
    }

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

    /** What the map has in each column of a square. */
    byte[] mask(int cx, int cz) { return field(caches, cx, cz).water; }

    private static short eighths(double height) { return (short) Math.round(Math.clamp(height, -4000, 4000) * 8); }

    private Mask mapped(Caches by, int cx, int cz) {
        return by.masks.at(key(cx, cz), () -> {
            int x0 = cx * SIDE, z0 = cz * SIDE;
            double reach = REACH / scale.at(x0 + SIDE / 2, z0 + SIDE / 2);
            List<double[]> near = lines.at(x0, z0, SIDE, (int) Math.ceil(reach));
            CityWaterfront water = map.at(x0, z0, SIDE);
            byte[] out = new byte[SIDE * SIDE];
            short[] height = null;
            for (int i = 0; i < out.length; i++) {
                int x = x0 + i % SIDE, z = z0 + i / SIDE;
                int flags = water.flags(x, z);
                if ((flags & (CityWaterfront.LAKE | CityWaterfront.OCEAN)) == 0) continue;
                out[i] = OTHER;
                double[] middle = near.isEmpty() || (flags & CityWaterfront.OCEAN) != 0 ? null : middle(near, x + .5, z + .5, reach);
                // One height from bank to bank, so that a step in the water always goes across it. Where nothing tells the height it stays dry.
                double high = middle == null ? Double.NaN : height(by, middle[0], middle[1]);
                if (Double.isNaN(high)) continue;
                if (height == null) height = new short[out.length];
                height[i] = eighths(high);
                out[i] = CANAL;
            }
            if (height != null) {
                // A house that the map has in the water stands in it, down to the bed.
                long[] rows = new long[SIDE];
                for (var b : houses.at(x0, z0, SIDE)) if (b.base() == 0) CityStreets.fill(rows, b.rings(), x0, z0);
                for (int i = 0; i < out.length; i++) if (out[i] == CANAL && (rows[i / SIDE] >>> i % SIDE & 1) != 0) out[i] = BUILT;
            }
            return new Mask(out, height);
        }).value();
    }

    /** The water of a square with one smooth height, whichever line a column is nearest to, and with the other water that lies in it or beside it. */
    private Field field(Caches by, int cx, int cz) {
        return by.fields.at(key(cx, cz), () -> {
            Mask own = mapped(by, cx, cz);
            Mask[] near = new Mask[9];
            boolean any = false, flat = true;
            short first = NONE;
            byte[] map = new byte[JOINED * JOINED];
            float[] height = new float[map.length];
            Arrays.fill(height, 1e6f);
            for (int k = 0; k < 9; k++) {
                Mask mask = near[k] = k == 4 ? own : mapped(by, cx - 1 + k % 3, cz - 1 + k / 3);
                for (int i = 0; i < mask.water.length; i++) {
                    int to = (k / 3 * SIDE + i / SIDE) * JOINED + k % 3 * SIDE + i % SIDE;
                    map[to] = mask.water[i];
                    if (map[to] != CANAL && map[to] != BUILT) continue;
                    short high = mask.height[i];
                    if (!any) first = high;
                    any = true;
                    flat &= high == first;
                    height[to] = high / 8f;
                }
            }
            if (!any) return new Field(own.water, null, null);
            if (flat) Arrays.fill(height, first / 8f);
            else {
                // On land it would rise with the distance from the water too. Halfway between that and the highest that falls as fast it is
                // as high as the canal beside it, and goes evenly from one to another.
                float[] below = new float[map.length];
                spread(height, JOINED, (float) JOIN);
                for (int i = 0; i < map.length; i++) below[i] = map[i] == CANAL || map[i] == BUILT ? -height[i] : 1e6f;
                spread(below, JOINED, (float) JOIN);
                for (int i = 0; i < map.length; i++) height[i] = (height[i] - below[i]) / 2;
            }
            short[] smooth = new short[SIDE * SIDE];
            for (int i = 0; i < smooth.length; i++) smooth[i] = eighths(height[(SIDE + i / SIDE) * JOINED + SIDE + i % SIDE]);

            // A look at every fourth column each way tells where water of another level is in it, and then all round that are looked at.
            byte[] water = own.water;
            boolean[] look = new boolean[smooth.length];
            short[] stands = null;
            int[] at = new int[2];
            int x0 = cx * SIDE, z0 = cz * SIDE;
            for (int i = 0; i < smooth.length; i++) {
                if ((i % SIDE & 3) != 2 || (i / SIDE & 3) != 2 || own.water[i] != CANAL) continue;
                ground.at(0, x0 + i % SIDE, z0 + i / SIDE, at);
                if (at[1] <= at[0] || Math.abs(at[1] - smooth[i] / 8.) <= .5) continue;
                if (water == own.water) water = water.clone();
                for (int z = Math.max(0, i / SIDE - 4); z <= Math.min(SIDE - 1, i / SIDE + 4); z++) Arrays.fill(look, z * SIDE + Math.max(0, i % SIDE - 4), z * SIDE + Math.min(SIDE, i % SIDE + 5), true);
            }
            Map<Integer, float[]> further = new HashMap<>();
            for (int i = 0; i < smooth.length; i++) {
                int k = (SIDE + i / SIDE) * JOINED + SIDE + i % SIDE;
                boolean beside = water[i] == OTHER && (map[k - 1] == CANAL || map[k + 1] == CANAL || map[k - JOINED] == CANAL || map[k + JOINED] == CANAL);
                if (!beside && (!look[i] || water[i] != CANAL)) continue;
                ground.at(0, x0 + i % SIDE, z0 + i / SIDE, at);
                if (at[1] <= at[0]) continue;
                double over = at[1] - smooth[i] / 8.;
                if (!beside && over >= -OWN && (Math.abs(over) <= .5 || further.computeIfAbsent(at[1], level -> goesOn(map, x0 - SIDE, z0 - SIDE, level))[k] > SIDE)) continue;
                if (stands == null) Arrays.fill(stands = new short[smooth.length], NONE);
                stands[i] = (short) at[1];
                water[i] = OTHER;
            }
            return new Field(water, smooth, stands);
        }).value();
    }

    /** How many blocks from each column water of a level is that was there already and that the map has as no canal's. */
    private float[] goesOn(byte[] map, int x0, int z0, int level) {
        float[] away = new float[map.length];
        int[] at = new int[2];
        for (int i = 0; i < map.length; i++) {
            away[i] = 1e6f;
            if (map[i] != OTHER || (i % JOINED & 3) != 2 || (i / JOINED & 3) != 2) continue;
            ground.at(0, x0 + i % JOINED, z0 + i / JOINED, at);
            if (at[1] == level && at[1] > at[0]) away[i] = 0;
        }
        spread(away, JOINED, 1);
        return away;
    }

    // Level ---------------------------------------------------------------------------------------

    /** Looks at both banks of the canals in a cell, wherever their middle lines cross a grid. */
    private Banks banks(Caches by, int cx, int cz) { return by.banks.at(key(cx, cz), () -> banks(cx, cz)).value(); }

    private Banks banks(int cx, int cz) {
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
                hear(mx, mz);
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
        return new Banks(land, wet, looks.size());
    }

    /** Whether a node has a height: it has, there is no canal, or its banks are too steep. */
    private static final int KNOWN = 1, EMPTY = 0, STEEPLY = -1;

    double[] node(int cx, int cz) { return node(caches, cx, cz); }

    /**
     * The height of the water in the middle of a cell, going by its own banks and those of the eight cells round it, how many looks that is,
     * the share of them that was water already, and whether it is {@link #KNOWN}.
     */
    private double[] node(Caches by, int cx, int cz) { return by.nodes.at(key(cx, cz), () -> looked(by, cx, cz)).value(); }

    private double[] looked(Caches by, int cx, int cz) {
        int[] land = {}, wet = {};
        int looks = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            Banks b = banks(by, cx + i, cz + j);
            looks += b.looks;
            land = joined(land, b.ground);
            wet = joined(wet, b.water);
        }
        Arrays.sort(land);
        Arrays.sort(wet);
        double height = 0;
        int known = EMPTY;
        if (looks > 0) {
            known = KNOWN;
            // Where much of the water was there before, the rest is as high as that.
            double share = Math.clamp((wet.length / (double) looks - .1) / .2, 0, 1);
            if (land.length == 0) share = 1;
            // A block under the low banks. They are whole blocks, so this is as far from being rounded the other way as it can be.
            if (share < 1) height += (1 - share) * (land[(land.length - 1) / 4] - 1);
            if (share > 0 && wet.length > 0) height += share * wet[wet.length / 2];
            // Nor can one height be right for a canal in the mountains.
            if (share > 0 && wet.length == 0 || land.length > 0 && land[land.length * 9 / 10] - land[land.length / 10] > STEEP) known = STEEPLY;
        }
        return new double[] {height, looks, looks == 0 ? 0 : wet.length / (double) looks, known};
    }

    /**
     * A node as a town has it: where its height is within {@value #ALIKE} of that in the middle of its neighbours', it is that one,
     * so that a flat town has one level although its ground is read a little differently from cell to cell. One without banks of its own
     * goes by its neighbours'. One that differs from a neighbour by more than {@value #CLIMB} has none.
     */
    private double[] town(Caches by, int cx, int cz) { return by.towns.at(key(cx, cz), () -> settled(by, cx, cz)).value(); }

    private double[] settled(Caches by, int cx, int cz) {
        double[] own = node(by, cx, cz);
        if (own[3] == STEEPLY) return own;
        double[][] near = new double[9][];
        double whole = 0, below = 0, sum = 0, low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (int k = 0; k < 9; k++) {
            double[] n = near[k] = node(by, cx - 1 + k % 3, cz - 1 + k / 3);
            if (n[3] != KNOWN) continue;
            whole += n[1];
            sum += n[1] * n[0];
            low = Math.min(low, n[0]);
            high = Math.max(high, n[0]);
        }
        if (whole == 0) return own;
        double height = own[3] == KNOWN ? own[0] : sum / whole;
        if (own[3] == KNOWN ? Math.max(high - height, height - low) > CLIMB : high - low > CLIMB) return new double[] {0, 0, 0, STEEPLY};
        Arrays.sort(near, Comparator.comparingDouble(n -> n[0]));
        for (double[] n : near) if (n[3] == KNOWN && 2 * (below += n[1]) >= whole) {
            if (Math.abs(n[0] - height) <= ALIKE) height = Math.round(n[0]);
            break;
        }
        return new double[] {height, own[1], own[2], KNOWN};
    }

    private static int[] joined(int[] a, int[] b) {
        int[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /**
     * The smooth height of the water at a place, before it meets any other; NaN where nothing tells it, and in the docks of a harbour. Every
     * point of the grid counts by where it lies and not by how much is known of it, or the height could jump between two of them.
     */
    private double height(Caches by, double x, double z) {
        double u = x / CELL - .5, v = z / CELL - .5;
        int i = (int) Math.floor(u), j = (int) Math.floor(v);
        u -= i;
        v -= j;
        double sum = 0, whole = 0, before = 0;
        for (int b = 0; b < 2; b++) for (int a = 0; a < 2; a++) {
            double share = (a == 0 ? 1 - u : u) * (b == 0 ? 1 - v : v);
            if (share == 0) continue;
            double[] node = town(by, i + a, j + b);
            if (node[3] != KNOWN) return Double.NaN;
            sum += share * node[0];
            whole += share * node[1];
            before += share * node[1] * node[2];
        }
        return before <= HARBOUR * whole ? sum : Double.NaN;
    }

    // Columns -------------------------------------------------------------------------------------

    private Square square(int x, int z) {
        int cx = Math.floorDiv(x, SIDE), cz = Math.floorDiv(z, SIDE);
        while (true) {
            Caches by = caches;
            // Columns are asked about one after the other.
            Last last = by.last;
            if (last != null && last.cx == cx && last.cz == cz && (keeper == null || keeper.usable(last.square))) return last.square.value();
            var known = by.squares.at(key(cx, cz), () -> make(by, cx, cz));
            by.last = new Last(cx, cz, known);
            // All was begun anew meanwhile, and this may be of the old.
            if (by == caches) return known.value();
        }
    }

    private Square make(Caches by, int cx, int cz) {
        int x0 = cx * SIDE - ROUND, z0 = cz * SIDE - ROUND;
        double metres = scale.at(cx * SIDE + SIDE / 2, cz * SIDE + SIDE / 2);
        if (lines.at(cx * SIDE, cz * SIDE, SIDE, (int) Math.ceil(REACH / metres) + BANK + 2).isEmpty()) return NOTHING;
        hear(cx * SIDE + SIDE / 2, cz * SIDE + SIDE / 2);
        byte[] map = new byte[WIDE * WIDE];
        float[] height = new float[map.length];
        short[] stands = null;
        Arrays.fill(height, 1e6f);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            Field field = field(by, cx + i, cz + j);
            int ox = i * SIDE + ROUND, oz = j * SIDE + ROUND;
            for (int z = Math.max(0, -oz); z < Math.min(SIDE, WIDE - oz); z++) for (int x = Math.max(0, -ox); x < Math.min(SIDE, WIDE - ox); x++) {
                int from = z * SIDE + x, to = (oz + z) * WIDE + ox + x;
                map[to] = field.water[from];
                if (field.height != null) height[to] = field.height[from] / 8f;
                if (field.stands == null || field.stands[from] == NONE) continue;
                if (stands == null) Arrays.fill(stands = new short[map.length], NONE);
                stands[to] = field.stands[from];
            }
        }
        int[] nearest = nearest(map);
        if (nearest == null) return NOTHING;
        if (stands != null) meet(map, height, stands);

        short[] level = new short[map.length];
        for (int i = 0; i < map.length; i++) if (map[i] == CANAL) level[i] = (short) Math.round(height[i]);
        // Where the other water stands too high or too low all the same, a wall is between them, one column of the canal as high as the higher of the two.
        boolean[] gate = new boolean[map.length];
        if (stands != null) for (int z = 1; z < WIDE - 1; z++) for (int x = 1; x < WIDE - 1; x++) {
            int i = z * WIDE + x, high = level[i];
            if (map[i] != CANAL) continue;
            for (int d : BESIDES) if (stands[i + d] != NONE && Math.abs(stands[i + d] - level[i]) > 1) {
                gate[i] = true;
                high = Math.max(high, stands[i + d]);
            }
            if (gate[i]) level[i] = (short) high;
        }
        byte[] kind = new byte[SIDE * SIDE], towns = new byte[16];
        short[] away = new short[SIDE * SIDE], smooth = new short[SIDE * SIDE], levels = new short[SIDE * SIDE];
        for (int i = 0; i < kind.length; i++) {
            int x = ROUND + i % SIDE, z = ROUND + i / SIDE, k = z * WIDE + x, n = nearest[i];
            if (map[k] == OTHER) kind[i] = STAYS;
            away[i] = FAR;
            if (n < 0) continue;
            int dx = k % WIDE - n % WIDE, dz = k / WIDE - n / WIDE;
            away[i] = (short) (dx * dx + dz * dz);
            smooth[i] = eighths(height[k]);
            levels[i] = level[n];
            if (gate[k]) kind[i] = WALL;
            else if (map[k] == CANAL) {
                kind[i] = sill(map, level, gate, stands, k) ? SILL
                        : map[k - 2] == CANAL && map[k + 2] == CANAL && map[k - 2 * WIDE] == CANAL && map[k + 2 * WIDE] == CANAL ? DEEP : WATER;
            } else if (map[k] != OTHER && away[i] <= 2 && (map[k] == BUILT || town(towns, cx * SIDE + i % SIDE, cz * SIDE + i / SIDE))) kind[i] = WALL;
        }
        return new Square(kind, away, levels, smooth, Math.clamp(RIM / metres, 4, 16));
    }

    private static final int[] BESIDES = {1, -1, WIDE, -WIDE};

    /** Whether canals have walls in the 16-block square round a column, which is worked out once. */
    private boolean town(byte[] known, int x, int z) {
        int i = (z >> 4 & 3) * 4 + (x >> 4 & 3);
        if (known[i] == 0) known[i] = (byte) (built.applyAsDouble((x & ~15) + 8, (z & ~15) + 8) >= TOWN ? 1 : 2);
        return known[i] == 1;
    }

    /** Whether the water beside is lower, so that it falls over the edge there: the low sill of a lock. */
    private static boolean sill(byte[] map, short[] level, boolean[] gate, @Nullable short[] stands, int k) {
        for (int d : BESIDES) if (map[k + d] == CANAL ? !gate[k + d] && level[k + d] < level[k] : stands != null && stands[k + d] != NONE && stands[k + d] < level[k]) return true;
        return false;
    }

    /**
     * Brings the height of a canal to that of other water beside it. What is between the two fades out by a block in {@value #RUN}, so it is
     * gone within {@value #ROUND} blocks whatever it was.
     */
    private static void meet(byte[] map, float[] height, short[] stands) {
        float[] up = null, down = null;
        for (int z = 1; z < WIDE - 1; z++) for (int x = 1; x < WIDE - 1; x++) {
            int i = z * WIDE + x;
            if (stands[i] == NONE || map[i - 1] != CANAL && map[i + 1] != CANAL && map[i - WIDE] != CANAL && map[i + WIDE] != CANAL) continue;
            float by = stands[i] - height[i];
            if (by == 0 || Math.abs(by) > MEET + .5) continue;
            if (up == null) {
                up = new float[map.length];
                down = new float[map.length];
            }
            if (by > 0) up[i] = -by; else down[i] = by;
        }
        if (up == null) return;
        spread(up, WIDE, 1f / RUN);
        spread(down, WIDE, 1f / RUN);
        for (int i = 0; i < map.length; i++) height[i] += down[i] - up[i];
    }

    /** The lowest that the heights round a column allow, if they rise by so much for each block. */
    private static void spread(float[] of, int wide, float a) {
        float b = a * 1.4142f;
        for (int pass = 0; pass < 2; pass++) for (int n = 0; n < of.length; n++) {
            int i = pass == 0 ? n : of.length - 1 - n, x = i % wide, z = i / wide, back = pass == 0 ? -1 : 1;
            float best = of[i];
            if (pass == 0 ? x > 0 : x < wide - 1) best = Math.min(best, of[i + back] + a);
            if (pass == 0 ? z > 0 : z < wide - 1) {
                best = Math.min(best, of[i + back * wide] + a);
                if (x > 0) best = Math.min(best, of[i + back * wide - 1] + b);
                if (x < wide - 1) best = Math.min(best, of[i + back * wide + 1] + b);
            }
            of[i] = best;
        }
    }

    /** The nearest canal column of each in the middle square, as its place in the window, or -1 where none is within {@value #BANK} blocks. */
    private static int[] nearest(byte[] map) {
        int width = SIDE + 2 * BANK, from = ROUND - BANK, top = ROUND, end = ROUND + SIDE;
        // First the nearest in each line of columns from north to south, then the nearest of those to the west and east.
        int[] line = new int[SIDE * width];
        boolean any = false;
        for (int a = 0; a < width; a++) for (int last = -WIDE, z = from; z < end + BANK; z++) {
            if (map[z * WIDE + from + a] == CANAL) {
                any = true;
                for (int up = Math.max(top, z - (z - last - 1) / 2); up < Math.min(z, end); up++) line[(up - top) * width + a] = z;
                last = z;
            }
            if (z >= top && z < end) line[(z - top) * width + a] = last;
        }
        if (!any) return null;
        int[] out = new int[SIDE * SIDE];
        for (int i = 0; i < out.length; i++) {
            int x = i % SIDE + BANK, row = i / SIDE * width, z = i / SIDE + top, least = BANK * BANK + 1, best = -1;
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

    /** Whether a dry column holds the water of a canal beside it, or the water on one side of a gate. */
    boolean holds(int x, int z) {
        Square s = square(x, z);
        return s != NOTHING && s.away[index(x, z)] <= 2 && !wet(x, z);
    }

    /** How much of a distant voxel a canal takes from which all of it is drawn as water. */
    private static final double DRAWN = .3;

    /** Whether a canal is drawn as water in a column, or in a distant voxel of so many blocks round a place. */
    boolean wet(int step, int x, int z) {
        if (step == 1) return wet(x, z);
        Square s = square(x, z);
        return s != NOTHING && s.away[index(x, z)] <= step * step && drawn(step, x, z);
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
        if (s.away[i] > BANK * BANK || s.kind[i] == STAYS && out[1] > out[0]) return;
        double away = Math.sqrt(s.away[i]);
        int level = s.level[i];
        byte kind = s.kind[i];
        boolean water = wet(step, x, z);
        if (water) {
            int bed = step > 1 ? level - Math.max(2, step) : level - (kind == DEEP ? 3 : kind == SILL ? 1 : 2);
            // Water that was there already is as deep as it was.
            out[0] = out[1] == level && kind != SILL ? Math.min(out[0], bed) : bed;
            out[1] = level;
        } else {
            // What the land cover calls water right beside a canal is none on the map, only the rim of the canal in its coarse cells.
            boolean rim = out[1] > out[0];
            if (rim && away > s.rim) return;
            int land = rim ? out[1] : out[0], high = s.kind[i] == STAYS ? level + 2 : (int) Math.round(level + most(away));
            int held = (int) Math.round(Math.max(land, level + least(away)));
            // Water that stays beside it must not run out over ground that is dug away, nor over the rim.
            if (rim ? step == 1 && away > s.rim - 2 : held > high && s.kind[i] != STAYS)
                held = rim ? Math.max(held, beside(x, z)) : step == 1 ? Math.max(high, Math.min(held, beside(x, z))) : high;
            out[0] = held;
            out[1] = DRY;
        }
    }

    /** How high the highest water stands that a column beside keeps. */
    private int beside(int x, int z) {
        int high = DRY;
        int[] at = new int[2];
        for (int k = 0; k < 4; k++) {
            int a = x + (k == 0 ? 1 : k == 1 ? -1 : 0), b = z + (k == 2 ? 1 : k == 3 ? -1 : 0);
            Square s = square(a, b);
            if (s != NOTHING && s.kind[index(a, b)] != STAYS && s.away[index(a, b)] <= s.rim * s.rim) continue;
            ground.at(0, a, b, at);
            if (at[1] > at[0]) high = Math.max(high, at[1]);
        }
        return high;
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
        return s == NOTHING || s.away[index(x, z)] >= 9 ? height : Math.max(height, s.level[index(x, z)] + 2);
    }

    /** How far a street can go down at a point of its middle line to pass under a bridge without letting a canal beside it run out. */
    double room(double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Square s = square(bx, bz);
        double away = s == NOTHING ? FAR : Math.sqrt(s.away[index(bx, bz)]);
        // Its near side can be ten blocks closer, where it is two blocks over the water.
        return away > BANK ? Double.MAX_VALUE : .5 + Math.max(0, away - 20) / 2;
    }

    /** The height of a street that has this one without canals: high enough beside and over the water, and not too high. */
    double street(double x, double z, double height) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Square s = square(bx, bz);
        if (s == NOTHING) return height;
        int i = index(bx, bz);
        if (s.away[i] > BANK * BANK) return height;
        double away = Math.sqrt(s.away[i]), water = s.height[i] / 8.;
        // With the pavement and a railing's foot on it this stays within three blocks of the water, however that was rounded.
        // The same for the whole width of a street on the quay, or it would have a bump for every corner of the bank.
        double slack = Math.max(0, away - 10) / 3;
        return Math.clamp(height, water + 2 - slack, water + 2 + slack);
    }
}
