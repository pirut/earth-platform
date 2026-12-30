package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells mountainsides in shadow, which the maps read as water, from water that is there, in worlds with
 * {@code earth.hydrology=v4}. Asked only about water {@link LakeLevels} has no level for.
 *
 * <p>The country is laid out in {@link LakeLevels}' cells, fixed in world coordinates. A body is every cell of water
 * joined side by side to the one asked about, ice water too, however far it reaches. It is judged whole, over its cells in
 * one fixed order, or left as it is where it is too large or joins the sea, which is the same from whichever of its
 * cells it is asked: nothing about the asker, a cube's border, the far view or a thread can reach the answer.
 *
 * <p>A body is a mountainside if all of this holds:
 * <ul>
 * <li>hardly any of its ground is level, and it climbs more than {@value #CLIMB} metres, its lowest and highest tenth aside;
 * <li>most of it lies in the shadow of higher ground as the satellites pass, half the year at least ({@link Site#shaded}). A new
 *   lake where a glacier lay is as steep in an older survey, but lies under open sky;
 * <li>hardly any of it was seen under water most of the time, and no stream drained from the elevation follows it, as one
 *   does every steep river large enough to be mapped;
 * <li>it holds no level pool, as a tarn joined to the shadow over it is.
 * </ul>
 * A body of a few cells beside a mountainside is a tip of it that the cells cut off, and goes with it.
 *
 * <p>Safe from any thread. What it reads through must give the same answer every time and must not call back into it.
 */
final class SlopeWater {
    /** What the map and the land have at a block. */
    interface Site {
        /** Whether there is water of the kind judged, by the very rule the world's columns are made by. */
        boolean wet(int x, int z);

        /** Whether that water is the sea or joins it, so that nothing joined to it is judged. */
        default boolean sea(int x, int z) { return false; }

        /** The surveyed height in metres, or NaN where there is none. */
        double metres(int x, int z);

        /** Whether higher ground keeps the sun off as the satellites pass, half the year at least. */
        boolean shaded(int x, int z);

        /** Whether water was seen there most of the time. */
        boolean seenWet(int x, int z);

        /** Whether a stream drained from the elevation runs there. */
        boolean stream(int x, int z);
    }

    static final int CELL = LakeLevels.CELL;
    /** Cells across a tile. */
    private static final int SIDE = 16, WORDS = SIDE * SIDE / 64;
    /** Most cells of a body that is judged, 1.3 square kilometres, and the farthest it may reach either way, in cells. */
    static final int MOST = 20000, REACH = 1024;
    /** Most cells of a tip beside a mountainside, and how many cells off that may lie. */
    static final int TIP = 8, TIP_REACH = 2;
    /** Least climb in metres between a body's lowest and highest tenth. */
    static final double CLIMB = 24;
    /** Slope under which ground may lie under a river or lake the survey blurred, and under which it was measured level. */
    static final double GENTLE = 0.05, LEVEL = 0.02;
    /** Cells of measured level ground joined that make a pool, some 2,000 square metres; fewer are a bench in the scree. */
    static final int POOL = 32;
    /** The share of a body's cells, one in so many, that may be seen wet or follow a stream. */
    private static final int FEW = 10;
    /** Blocks either way over which a cell's slope is read. */
    private static final int RUN = 12;
    /** Most cells of a body asked whether they lie in shadow, spread evenly over it. */
    private static final int SKY = 200;
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};
    private static final long[] DRY = new long[2 * WORDS];

    private final Site site;
    private final double gentleShare, wideShare;
    /** A tile's cells of water, and after them which of those are sea. */
    private final HydroCache<long[]> tiles = new HydroCache<>(1 << 13);
    /** A tile's cells whose answer is known, and after them which of those lie on a mountainside. */
    private final HydroCache<long[]> known = new HydroCache<>(1 << 13);
    /** Bodies being judged, by their first cell. */
    private final ConcurrentHashMap<Long, CompletableFuture<Boolean>> judging = new ConcurrentHashMap<>();

    /**
     * @param gentleShare the share of a body's ground that is less than {@link #GENTLE} from which it is no mountainside
     * @param wideShare   the least share of a body's cells with water on every side for two cells, so that narrow water,
     *                    which may be a stream too small to have been drained, stays
     */
    SlopeWater(Site site, double gentleShare, double wideShare) {
        this.site = site;
        this.gentleShare = gentleShare;
        this.wideShare = wideShare;
    }

    void shed() {
        tiles.shed();
        known.shed();
    }

    /**
     * Whether the water at a column, or in a voxel {@code size} blocks across with this column in its middle, is a
     * mountainside. The nearest cell of water answers, of two as near the first in reading order.
     */
    boolean mountainside(int x, int z, int size) {
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        if (wet(cx, cz)) return cell(cx, cz);
        int reach = Math.max(2, size / 2 / CELL + 1), best = Integer.MAX_VALUE, bx = 0, bz = 0;
        for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
            int dx = middle(cx + i) - x, dz = middle(cz + j) - z, far = dx * dx + dz * dz;
            if (far >= best || !wet(cx + i, cz + j)) continue;
            best = far;
            bx = cx + i;
            bz = cz + j;
        }
        return best != Integer.MAX_VALUE && cell(bx, bz);
    }

    private static int middle(int cell) { return cell * CELL + CELL / 2; }
    private static long key(int cx, int cz) { return (long) cx << 32 | cz & 0xFFFFFFFFL; }
    private static int x(long key) { return (int) (key >> 32); }
    private static int z(long key) { return (int) key; }
    private static long tileOf(int cx, int cz) { return key(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)); }
    private static int bit(int cx, int cz) { return Math.floorMod(cz, SIDE) * SIDE + Math.floorMod(cx, SIDE); }
    private static boolean has(long[] bits, int from, int k) { return (bits[from + (k >> 6)] >>> (k & 63) & 1) != 0; }

    private boolean wet(int cx, int cz) { return has(tile(cx, cz), 0, bit(cx, cz)); }

    private long[] tile(int cx, int cz) {
        long at = tileOf(cx, cz);
        long[] tile = tiles.get(at);
        if (tile != null) return tile;
        tile = new long[2 * WORDS];
        boolean any = false;
        for (int k = 0; k < SIDE * SIDE; k++) {
            int bx = middle(x(at) * SIDE + k % SIDE), bz = middle(z(at) * SIDE + k / SIDE);
            if (!site.wet(bx, bz)) continue;
            any = true;
            tile[k >> 6] |= 1L << (k & 63);
            if (site.sea(bx, bz)) tile[WORDS + (k >> 6)] |= 1L << (k & 63);
        }
        tiles.put(at, any ? tile : DRY);
        return any ? tile : DRY;
    }

    /** The answer for a cell of water. */
    private boolean cell(int cx, int cz) {
        long[] answers = known.get(tileOf(cx, cz));
        int k = bit(cx, cz);
        if (answers != null && has(answers, 0, k)) return has(answers, WORDS, k);
        LongArrayList body = new LongArrayList();
        LongOpenHashSet in = new LongOpenHashSet();
        boolean whole = follow(cx, cz, MOST, body, in), slope = false;
        if (whole) {
            // What is found must not hang on the cell it began at.
            long[] cells = body.toLongArray();
            Arrays.sort(cells);
            slope = cells.length > TIP ? judged(cells, in) : tip(cells, in);
        }
        keep(body, slope);
        return slope;
    }

    /** Follows a body from one of its cells. False if it is larger than {@code most}, reaches too far or joins the sea; what was followed then has that answer too. */
    private boolean follow(int cx, int cz, int most, LongArrayList body, LongOpenHashSet in) {
        int west = cx, east = cx, north = cz, south = cz;
        body.add(key(cx, cz));
        in.add(key(cx, cz));
        for (int head = 0; head < body.size(); head++) {
            int ax = x(body.getLong(head)), az = z(body.getLong(head));
            if (has(tile(ax, az), WORDS, bit(ax, az))) return false;
            west = Math.min(west, ax);
            east = Math.max(east, ax);
            north = Math.min(north, az);
            south = Math.max(south, az);
            if (Math.max(east - west, south - north) >= REACH) return false;
            for (int d = 0; d < 4; d++) {
                int nx = ax + DX[d], nz = az + DZ[d];
                if (wet(nx, nz) && in.add(key(nx, nz))) body.add(key(nx, nz));
            }
            if (body.size() > most) return false;
        }
        return true;
    }

    /** Threads that come in by different cells of a body share the reading of its ground. */
    private boolean judged(long[] cells, LongOpenHashSet in) {
        return RotatingCache.singleFlight(judging, cells[0], () -> slopes(cells, in));
    }

    private synchronized void keep(LongArrayList body, boolean slope) {
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<long[]> changed = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        for (int c = 0; c < body.size(); c++) {
            int cx = x(body.getLong(c)), cz = z(body.getLong(c)), k = bit(cx, cz);
            long at = tileOf(cx, cz);
            long[] answers = changed.get(at);
            if (answers == null) {
                long[] before = known.get(at);
                changed.put(at, answers = before == null ? new long[2 * WORDS] : before.clone());
            }
            answers[k >> 6] |= 1L << (k & 63);
            if (slope) answers[WORDS + (k >> 6)] |= 1L << (k & 63);
        }
        changed.forEach(known::putOrReplace);
    }

    /** Whether a few cells lie beside a larger body that is a mountainside. That one is never a tip itself, so this goes one step and no further. */
    private boolean tip(long[] cells, LongOpenHashSet in) {
        LongOpenHashSet asked = new LongOpenHashSet();
        for (long at : cells) for (int j = -TIP_REACH; j <= TIP_REACH; j++) for (int i = -TIP_REACH; i <= TIP_REACH; i++) {
            int cx = x(at) + i, cz = z(at) + j;
            if (in.contains(key(cx, cz)) || !wet(cx, cz) || !asked.add(key(cx, cz))) continue;
            LongArrayList other = new LongArrayList();
            follow(cx, cz, TIP, other, new LongOpenHashSet());
            if (other.size() > TIP && cell(cx, cz)) return true;
        }
        return false;
    }

    private boolean slopes(long[] cells, LongOpenHashSet in) {
        int n = cells.length, read = 0, gentle = 0;
        double[] metres = new double[n];
        boolean[] level = new boolean[n];
        for (int c = 0; c < n; c++) {
            int bx = middle(x(cells[c])), bz = middle(z(cells[c]));
            double here = site.metres(bx, bz);
            double slope = Math.hypot(site.metres(bx + RUN, bz) - site.metres(bx - RUN, bz), site.metres(bx, bz + RUN) - site.metres(bx, bz - RUN)) / (2 * RUN);
            if (Double.isNaN(here) || Double.isNaN(slope)) continue;
            metres[read++] = here;
            if (slope < GENTLE) gentle++;
            // Too much of it lies level already, whatever the rest is like.
            if (gentle >= gentleShare * n) return false;
            level[c] = slope < LEVEL;
        }
        if (read * 2 < n || gentle >= gentleShare * read) return false;
        Arrays.sort(metres, 0, read);
        if (!(metres[read * 9 / 10] - metres[read / 10] > CLIMB)) return false;
        int wide = 0, seen = 0, streams = 0;
        for (long at : cells) {
            int bx = middle(x(at)), bz = middle(z(at));
            if (site.seenWet(bx, bz) && ++seen * FEW >= n || site.stream(bx, bz) && ++streams * FEW >= n) return false;
            if (wideShare > 0 && wide(at, in)) wide++;
        }
        if (wide < wideShare * n) return false;
        int asked = 0, shaded = 0, step = Math.max(1, n / SKY);
        for (int c = step / 2; c < n; c += step, asked++) if (site.shaded(middle(x(cells[c])), middle(z(cells[c])))) shaded++;
        return shaded * 2 > asked && !pool(cells, level, in);
    }

    private static boolean wide(long at, LongOpenHashSet in) {
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) if (!in.contains(key(x(at) + i, z(at) + j))) return false;
        return true;
    }

    /** Whether level cells lie joined as a pool; of the record's water, which misses none in the open, only what was seen wet. */
    private boolean pool(long[] cells, boolean[] level, LongOpenHashSet in) {
        LongOpenHashSet flat = new LongOpenHashSet();
        for (int c = 0; c < cells.length; c++) if (level[c] && (wideShare == 0 || site.seenWet(middle(x(cells[c])), middle(z(cells[c]))))) flat.add(cells[c]);
        LongArrayList pool = new LongArrayList();
        for (int c = 0; c < cells.length; c++) {
            if (!flat.remove(cells[c])) continue;
            pool.clear();
            pool.add(cells[c]);
            for (int head = 0; head < pool.size(); head++) for (int d = 0; d < 4; d++) {
                long next = key(x(pool.getLong(head)) + DX[d], z(pool.getLong(head)) + DZ[d]);
                if (flat.remove(next)) pool.add(next);
            }
            if (pool.size() >= POOL) return true;
        }
        return false;
    }
}
