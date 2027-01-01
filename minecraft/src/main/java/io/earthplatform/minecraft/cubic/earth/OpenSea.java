package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which mapped water runs on to the open sea, over samples 64 blocks apart. The answer at a sample depends on the map
 * alone, never on what was asked before.
 *
 * <p>The map is cut into fixed squares, and the water of each into parts that hang together inside it. Water is
 * followed from part to part, over the same samples everywhere, so a channel one sample wide is as good far off as
 * nearby. Only the part asked about is followed, always from itself, for {@value #PARTS} parts at most: some 69,000
 * square kilometres of open water. A walk cut short there, or one that finds the sea, answers for no part but its own;
 * one that sees all its water and no sea answers for all of it, as each of those parts would have found the same.
 *
 * <p>Where a server refused the map, nobody knows what is there. It is no way for water to run through, and water that
 * touches it and finds no sea elsewhere may run to one or not: that is never kept.
 */
final class OpenSea {
    /** The water of a cell of {@value #CELL} by {@value #CELL} samples: a bit for each sample of water, then one for each of open sea; and a word more where some of the latter is a refused file's. */
    @FunctionalInterface interface Cells { long[] at(int cx, int cz); }

    private static final int CELL = 16, WORDS = CELL * CELL / 64;
    /** Samples across a square, and the most parts a walk goes through. */
    static final int SIDE = 128, PARTS = 1 << 10;

    /**
     * The water of one square, its parts numbered in reading order from 1.
     *
     * @param edges the part at each sample along the east, south, west and north side, 0 for land
     * @param open  whether each part holds open sea
     * @param doubt for each part, 0, {@link #BESIDE} what a server refused, or {@link #REFUSED} itself
     */
    private record Square(short[] edges, boolean[] open, byte[] doubt) {}
    private static final byte BESIDE = 1, REFUSED = 2;
    private static final Square NO_WATER = new Square(new short[4 * SIDE], new boolean[1], new byte[1]);

    /** Whether water joins the sea, as far as anyone can tell. */
    private enum Way { SEA, NONE, UNKNOWN }

    private final Cells map;
    /** More than one walk goes through, also while memory is short and caches keep a quarter. */
    private final HydroCache<Square> squares = new HydroCache<>(8 * PARTS);
    private final ConcurrentHashMap<Long, CompletableFuture<Square>> squaresInFlight = new ConcurrentHashMap<>();
    /** The part of each sample, for the squares asked about last. */
    private final HydroCache<short[]> numbers = new HydroCache<>(1 << 8);
    private final ConcurrentHashMap<Long, CompletableFuture<short[]>> numbersInFlight = new ConcurrentHashMap<>();
    /** By part, whether its water joins the sea. */
    private final HydroCache<Way> answers = new HydroCache<>(1 << 14);
    private final ConcurrentHashMap<Long, CompletableFuture<Way>> answersInFlight = new ConcurrentHashMap<>();

    OpenSea(Cells map) { this.map = map; }

    void shed() {
        squares.shed();
        numbers.shed();
        answers.shed();
    }

    /** Whether a sample is water, the open sea's or other. */
    boolean water(int sx, int sz) {
        long[] mask = map.at(Math.floorDiv(sx, CELL), Math.floorDiv(sz, CELL));
        int k = Math.floorMod(sz, CELL) * CELL + Math.floorMod(sx, CELL);
        return ((mask[k >> 6] | mask[WORDS + (k >> 6)]) >>> (k & 63) & 1) != 0;
    }

    /** Whether the water at a sample joins the open sea, as which a refused map counts. */
    boolean joins(int sx, int sz) { return way(sx, sz) != Way.NONE; }

    /** As {@link #joins}, but refused where only a refused file could tell. For what is kept once it is made. */
    boolean certainlyJoins(int sx, int sz) {
        Way way = way(sx, sz);
        if (way == Way.UNKNOWN) throw new RefusedDataException("Land cover to follow water to the sea by was refused");
        return way == Way.SEA;
    }

    private Way way(int sx, int sz) {
        int qx = Math.floorDiv(sx, SIDE), qz = Math.floorDiv(sz, SIDE);
        int own = numbers(qx, qz)[Math.floorMod(sz, SIDE) * SIDE + Math.floorMod(sx, SIDE)];
        if (own == 0) return Way.NONE;
        Square square = square(qx, qz);
        if (square.open[own]) return Way.SEA;
        if (square.doubt[own] == REFUSED) return Way.UNKNOWN;
        long part = part(qx, qz, own), key = HashCommon.mix(part);
        Way known = answers.get(key);
        return known != null ? known : EarthGenerator.singleFlight(answersInFlight, key, () -> {
            Way again = answers.get(key);
            return again != null ? again : follow(part);
        });
    }

    private static long part(int qx, int qz, int part) { return (long) qx << 40 | (qz & 0xFFFFFL) << 20 | part; }

    /** Follows a part, nearest first, and keeps what that tells. What is unknown stays so for as long as this lives: once a refused file has come, the sea is followed anew. */
    private Way follow(long start) {
        LongOpenHashSet seen = new LongOpenHashSet();
        LongArrayList order = new LongArrayList();
        order.add(start);
        seen.add(start);
        boolean unknown = square((int) (start >> 40), (int) (start << 24 >> 44)).doubt[(int) (start & 0xFFFFF)] != 0;
        for (int head = 0; head < order.size(); head++) {
            long at = order.getLong(head);
            int x = (int) (at >> 40), z = (int) (at << 24 >> 44), own = (int) (at & 0xFFFFF);
            Square here = square(x, z);
            for (int d = 0; d < 4; d++) {
                Square next = null;
                int nx = x + (d == 0 ? 1 : d == 2 ? -1 : 0), nz = z + (d == 1 ? 1 : d == 3 ? -1 : 0), last = 0;
                for (int k = 0; k < SIDE; k++) {
                    if (here.edges[d * SIDE + k] != own) continue;
                    if (next == null) next = square(nx, nz);
                    int other = next.edges[(d + 2 & 3) * SIDE + k];
                    if (other == 0 || other == last) continue;
                    last = other;
                    if (next.open[other]) return keep(start, Way.SEA);
                    unknown |= next.doubt[other] != 0;
                    if (next.doubt[other] == REFUSED) continue;
                    if (!seen.add(part(nx, nz, other))) continue;
                    if (order.size() == PARTS) return keep(start, unknown ? Way.UNKNOWN : Way.NONE);
                    order.add(part(nx, nz, other));
                }
            }
        }
        if (unknown) return keep(start, Way.UNKNOWN);
        for (long part : order) keep(part, Way.NONE);
        return Way.NONE;
    }

    private Way keep(long part, Way way) {
        answers.put(HashCommon.mix(part), way);
        return way;
    }

    private Square square(int qx, int qz) {
        long key = HashCommon.mix(part(qx, qz, 0));
        Square known = squares.get(key);
        return known != null ? known : EarthGenerator.singleFlight(squaresInFlight, key, () -> {
            Square again = squares.get(key);
            if (again != null) return again;
            byte[] sea = new byte[SIDE * SIDE];
            return keep(key, parts(qx, qz, sea), sea);
        });
    }

    /** The part of each sample of a square. Read together with the {@link Square} itself, which the walk from here starts in. */
    private short[] numbers(int qx, int qz) {
        long key = HashCommon.mix(part(qx, qz, 0));
        short[] known = numbers.get(key);
        return known != null ? known : EarthGenerator.singleFlight(numbersInFlight, key, () -> {
            short[] again = numbers.get(key);
            if (again != null) return again;
            byte[] sea = new byte[SIDE * SIDE];
            short[] read = parts(qx, qz, sea);
            keep(key, read, sea);
            numbers.put(key, read);
            return read;
        });
    }

    private Square keep(long key, short[] parts, byte[] sea) {
        int count = 0;
        for (short p : parts) count = Math.max(count, p);
        Square read = NO_WATER;
        if (count > 0) {
            read = new Square(new short[4 * SIDE], new boolean[count + 1], new byte[count + 1]);
            for (int k = 0; k < sea.length; k++) {
                if (sea[k] == OPEN) read.open[parts[k]] = true;
                if (sea[k] != REFUSED) continue;
                read.doubt[parts[k]] = REFUSED;
                int i = k % SIDE, j = k / SIDE;
                for (int d = 0; d < 4; d++) {
                    int ni = i + (d == 0 ? 1 : d == 2 ? -1 : 0), nj = j + (d == 1 ? 1 : d == 3 ? -1 : 0), n = nj * SIDE + ni;
                    if (ni >= 0 && nj >= 0 && ni < SIDE && nj < SIDE && parts[n] != 0 && sea[n] != REFUSED) read.doubt[parts[n]] = BESIDE;
                }
            }
            for (int k = 0; k < SIDE; k++) {
                read.edges[k] = parts[k * SIDE + SIDE - 1];
                read.edges[SIDE + k] = parts[(SIDE - 1) * SIDE + k];
                read.edges[2 * SIDE + k] = parts[k * SIDE];
                read.edges[3 * SIDE + k] = parts[k];
            }
        }
        squares.put(key, read);
        return read;
    }

    /** In {@link #parts}, a sample of open sea. One of a refused file is {@link #REFUSED}. */
    private static final byte OPEN = 1;

    /** The number of the part at each sample of a square, 0 for land, and in {@code sea} the samples of open sea and of refused files. Neither kind of water joins what was refused. */
    private short[] parts(int qx, int qz, byte[] sea) {
        short[] part = new short[SIDE * SIDE];
        int across = SIDE / CELL;
        boolean any = false;
        for (int j = 0; j < across; j++) for (int i = 0; i < across; i++) {
            long[] mask = map.at(qx * across + i, qz * across + j);
            for (int k = 0; k < CELL * CELL; k++) {
                int at = (j * CELL + k / CELL) * SIDE + i * CELL + k % CELL;
                if ((mask[WORDS + (k >> 6)] >>> (k & 63) & 1) != 0) sea[at] = mask.length > 2 * WORDS ? REFUSED : OPEN;
                if (sea[at] == 0 && (mask[k >> 6] >>> (k & 63) & 1) == 0) continue;
                part[at] = -1;
                any = true;
            }
        }
        if (!any) return part;
        int[] queue = new int[part.length];
        short count = 0;
        for (int start = 0; start < part.length; start++) {
            if (part[start] != -1) continue;
            int tail = 0;
            boolean refused = sea[start] == REFUSED;
            part[start] = ++count;
            queue[tail++] = start;
            for (int head = 0; head < tail; head++) {
                int at = queue[head], i = at % SIDE, j = at / SIDE;
                if (i > 0 && part[at - 1] == -1 && sea[at - 1] == REFUSED == refused) part[queue[tail++] = at - 1] = count;
                if (i < SIDE - 1 && part[at + 1] == -1 && sea[at + 1] == REFUSED == refused) part[queue[tail++] = at + 1] = count;
                if (j > 0 && part[at - SIDE] == -1 && sea[at - SIDE] == REFUSED == refused) part[queue[tail++] = at - SIDE] = count;
                if (j < SIDE - 1 && part[at + SIDE] == -1 && sea[at + SIDE] == REFUSED == refused) part[queue[tail++] = at + SIDE] = count;
            }
        }
        return part;
    }
}
