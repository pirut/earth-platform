package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import javax.annotation.Nullable;

/**
 * Tells mountainsides in shadow, which the land cover reads as water, from water that is there, in worlds with
 * {@code earth.hydrology=v4}. Asked only about water {@link LakeLevels} has no level for.
 *
 * <p>The country is laid out in {@link LakeLevels}' cells, fixed in world coordinates. A body is every cell of water
 * joined side by side to the one asked about, however far it reaches. It is judged whole, over its cells in
 * one fixed order, or left as it is where it is too large or joins the sea, which is the same from whichever of its
 * cells it is asked: nothing about the asker, a cube's border, the far view or a thread can reach the answer. All
 * lengths are metres on the ground, by the scale at the body's first cell, for a block is not the same length
 * everywhere.
 *
 * <p>A body is a mountainside if all of this holds, and stays water in any doubt:
 * <ul>
 * <li>hardly any of its ground is level, and it climbs more than {@value #CLIMB} metres, its lowest and highest tenth aside;
 * <li>it is a broad sheet. A long narrow one may be a gorge in shadow, with a stream or a fall in it;
 * <li>all but a scrap of it lies in the shadow of higher ground as the satellites pass, half the year at least
 *   ({@link Site#shaded}). A new lake where a glacier lay is as steep in an older survey, but lies under open sky, and a valley
 *   with a stream in it is in shadow only in part;
 * <li>hardly any of it was seen under water most of the time, and no stream drained from the elevation follows it, as one
 *   does every steep river large enough to be mapped;
 * <li>it holds no level pool, as a tarn joined to the shadow over it is, and no reservoir newer than the survey.
 * </ul>
 * A body of a few cells beside a mountainside is a tip of it that the cells cut off, and goes with it if it lies in
 * shadow and was never seen wet.
 *
 * <p>One shadow is often on both maps, in the land cover in one place and in the surface water record in the next, and
 * either may show it as strips and scraps that prove nothing alone. So a second one of these ({@link #SlopeWater(Site, SlopeWater)})
 * is asked about the water of both that lies in shadow, unseen, undrained and without a level, and that the first has not
 * judged a mountainside. It follows that over gaps of {@value #PIXEL} metres, and what it finds goes with a mountainside if
 * it lies along one, is not in good part a level pool, hardly touches other water, and touches no stream and no water seen
 * most of the time. A fall or a gorge in shadow with no such mountainside along it stays.
 *
 * <p>A third ({@link #rims}) tells the rims of lakes: a pixel of the record is {@value #PIXEL} metres across, and those on a
 * lake's shore reach up the bank behind it. The river map takes them for a river, which then stands as high as the bank.
 *
 * <p>Safe from any thread. What it reads through must give the same answer every time and must not call back into it. Where
 * that throws, for data that is missing or refused, so does this, and nothing of the body is kept: it is judged when
 * the data is there. A refusal is thrown at once until {@link #RETRY} has gone by or a file has come, so the body is not
 * followed again for every column. A thread interrupted while it waits for another gets {@link LakeLevels.Interrupted}.
 */
final class SlopeWater {
    /** What the map and the land have at a block. */
    interface Site {
        /** Whether the land cover has water there, or nothing at all as over the open sea. */
        boolean wet(int x, int z);

        /** Whether that water is the sea or joins it, so that nothing joined to it is judged. */
        default boolean sea(int x, int z) { return false; }

        /** The surveyed height in metres, or NaN where there is none. */
        double metres(int x, int z);

        /** Metres on the ground a block is across. */
        default double metresPerBlock(int x, int z) { return 1; }

        /** Whether higher ground keeps the sun off as the satellites pass, half the year at least. */
        boolean shaded(int x, int z);

        /** Whether water was seen there most of the time. */
        boolean seenWet(int x, int z);

        /** Whether a stream drained from the elevation runs there. */
        boolean stream(int x, int z);

        /** Whether the water there is a reservoir newer than the survey, which reads the valley under it. */
        default boolean reservoir(int x, int z) { return false; }

        /** Whether there is water of any kind there, where {@link #wet} is only some of it. */
        default boolean water(int x, int z) { return wet(x, z); }

        /** The level in metres of the lake there, or NaN where there is none. */
        default double level(int x, int z) { return Double.NaN; }

        /** A number that moves when data that was refused has come, so that it is asked for at once. */
        default int arrivals() { return 0; }
    }

    static final int CELL = LakeLevels.CELL;
    /** Cells across a tile. */
    private static final int SIDE = 16, WORDS = SIDE * SIDE / 64;
    /** Most ground, in square metres, of a body that is judged, and the farthest it may reach either way, in metres. */
    static final double MOST = 1_280_000, REACH = 8192;
    /** Most cells followed whatever the scale. */
    private static final int MOST_CELLS = 60_000;
    /** Most ground, in square metres, of a tip beside a mountainside, and how many metres off that may lie. */
    static final double TIP = 512, TIP_REACH = 16;
    /** Least climb in metres between a body's lowest and highest tenth. */
    static final double CLIMB = 24;
    /** Slope under which ground may lie under a river or lake the survey blurred, and under which it was measured level. */
    static final double GENTLE = 0.05, LEVEL = 0.02;
    /** The share of a body's ground that is less than {@link #GENTLE} from which it is no mountainside. */
    static final double GENTLE_SHARE = 0.1;
    /** Metres of water a broad place has every way, and the least share of a body that is such: shadows of walls have two fifths and more, gorges a fifth at most. */
    static final double BROAD = 20, BROAD_SHARE = 0.3;
    /** Measured level ground joined, in square metres, that makes a pool; less is a bench in the scree. */
    static final double POOL = 2048;
    /** The share of a body's cells, one in so many, that may be seen wet or follow a stream. */
    private static final int FEW = 10;
    /** Metres either way over which a cell's slope is read, on the body's own cells: past them may stand a gorge's walls. */
    private static final double RUN = 12;
    /** The least share of a body that lies in shadow: walls have 0.96 and more, the most a real new lake was found with is 0.9. */
    static final double SHADED_SHARE = 0.95;
    /** Most cells of a body asked whether they lie in shadow, spread evenly over it. */
    private static final int SKY = 200;
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};
    /**
     * The share of a body's cells, one in so many, that must lie by a mountainside for the body to go with it. The sheet under
     * Civetta has a tenth, and the one with Bridalveil Fall in it, down the wall from a mountainside, a twentieth.
     */
    private static final int ALONG = 15;
    /** Most ground, in square metres, of a lake's rim, and how many metres over the lake it lies at least. */
    static final double RIM = 8192, RIM_OVER = 2;
    /** Metres across a pixel of the surface water record. A gap no wider parts no water, nor water from a mountainside; and the most cells that may be. */
    static final double PIXEL = 30;
    private static final int GAP = 6;
    private static final long[] DRY = new long[2 * WORDS];

    private final Site site;
    /** What tells the mountainsides that this one's water may go with, or null where it judges water by itself. */
    @Nullable private final SlopeWater first;
    /** Whether this one tells rims of lakes. */
    private final boolean rims;
    /** A tile's cells of water, and after them which of those are sea. */
    private final HydroCache<long[]> tiles = new HydroCache<>(1 << 13);
    /** A tile's cells whose answer is known, and after them which of those lie on a mountainside. */
    private final HydroCache<long[]> known = new HydroCache<>(1 << 13);
    /** The walks going on now, by the cells they have come to. */
    private final ConcurrentHashMap<Long, Walk> walks = new ConcurrentHashMap<>();
    /** How long, in nanoseconds, a refused answer is given without a look at the data. */
    static final long RETRY = TimeUnit.SECONDS.toNanos(10);
    /** Until when a refusal is believed, and {@link Site#arrivals} at that time. */
    private record Pause(long until, int arrivals) {}
    /** The tiles that could not be read, and the cells of bodies that could not be judged. No answers: only a wait. */
    private final ConcurrentHashMap<Long, Pause> lackingTiles = new ConcurrentHashMap<>(), lackingCells = new ConcurrentHashMap<>();
    private static final int MOST_LACKING = 1 << 17;
    /** For tests. */
    LongSupplier clock = System::nanoTime;
    private final AtomicLong walkIds = new AtomicLong();
    /** Cells followed so far, for tests. */
    final AtomicLong followed = new AtomicLong();

    /** One thread's way over a body. Of two that meet, the later waits for the earlier, or for one that has seen it all, so that no two ever wait for each other. */
    private static final class Walk {
        final long id;
        final CompletableFuture<Boolean> answer = new CompletableFuture<>();
        final LongArrayList cells = new LongArrayList();
        final LongOpenHashSet in = new LongOpenHashSet();
        volatile boolean over;
        /** The wait this walk came upon. */
        Pause pause;

        Walk(long id) { this.id = id; }
    }

    SlopeWater(Site site) { this(site, null); }

    /** One for the water that is left once {@code first} has judged. That one must never ask this. */
    SlopeWater(Site site, @Nullable SlopeWater first) { this(site, first, false); }

    private SlopeWater(Site site, @Nullable SlopeWater first, boolean rims) {
        this.site = site;
        this.first = first;
        this.rims = rims;
    }

    /** One that tells only the rims of lakes among a map's rivers. */
    static SlopeWater rims(Site site) { return new SlopeWater(site, null, true); }

    void shed() {
        tiles.shed();
        known.shed();
    }

    /** Tiles of water and of answers held, for tests. */
    int held() { return tiles.size() + known.size(); }

    /** Tiles of answers held, for tests. */
    int judged() { return known.size(); }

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

    /** Metres across a cell, or NaN where the world has none. */
    private double span(long at) {
        double metres = CELL * site.metresPerBlock(middle(x(at)), middle(z(at)));
        return metres > 0 && Double.isFinite(metres) ? metres : Double.NaN;
    }

    private long[] tile(int cx, int cz) {
        long at = tileOf(cx, cz);
        long[] tile = tiles.get(at);
        if (tile != null) return tile;
        checkLacking(lackingTiles, at);
        int asOf = site.arrivals();
        tile = new long[2 * WORDS];
        boolean any = false;
        try {
            for (int k = 0; k < SIDE * SIDE; k++) {
                int bx = middle(x(at) * SIDE + k % SIDE), bz = middle(z(at) * SIDE + k / SIDE);
                if (!site.wet(bx, bz)) continue;
                any = true;
                tile[k >> 6] |= 1L << (k & 63);
                if (site.sea(bx, bz)) tile[WORDS + (k >> 6)] |= 1L << (k & 63);
            }
        } catch (RefusedDataException refused) {
            lack(lackingTiles, at, pauseFrom(asOf));
            throw refused;
        }
        tiles.put(at, any ? tile : DRY);
        return any ? tile : DRY;
    }

    /** The wait that goes on at a tile or cell, or null. */
    private Pause pause(ConcurrentHashMap<Long, Pause> lacking, long at) {
        Pause pause = lacking.isEmpty() ? null : lacking.get(at);
        if (pause == null || clock.getAsLong() - pause.until < 0 && pause.arrivals == site.arrivals()) return pause;
        lacking.remove(at, pause);
        return null;
    }

    private void checkLacking(ConcurrentHashMap<Long, Pause> lacking, long at) {
        if (pause(lacking, at) != null) throw waiting();
    }

    private static RefusedDataException waiting() { return new RefusedDataException("Data to judge water by was refused a moment ago"); }

    private Pause pauseFrom(int asOf) { return new Pause(clock.getAsLong() + RETRY, asOf); }

    /** Notes a refusal, unless this thread was only interrupted. */
    private static void lack(ConcurrentHashMap<Long, Pause> lacking, long at, Pause pause) {
        if (Thread.currentThread().isInterrupted()) return;
        if (lacking.size() >= MOST_LACKING) lacking.clear();
        lacking.put(at, pause);
    }

    /** What is known of a cell of water: null for nothing yet. */
    private Boolean knownAt(int cx, int cz) {
        long[] answers = known.get(tileOf(cx, cz));
        int k = bit(cx, cz);
        return answers != null && has(answers, 0, k) ? (Boolean) has(answers, WORDS, k) : null;
    }

    /** The answer for a cell of water. Threads that come in by different cells of a body share the walk over it. */
    private boolean cell(int cx, int cz) {
        while (true) {
            Boolean found = knownAt(cx, cz);
            if (found != null) return found;
            checkLacking(lackingCells, key(cx, cz));
            int asOf = site.arrivals();
            Walk mine = new Walk(walkIds.incrementAndGet());
            Walk other;
            try {
                Object end = follow(cx, cz, mine);
                if (end instanceof Boolean answer) {
                    keep(mine.cells, answer);
                    mine.answer.complete(answer);
                    return answer;
                }
                if (end instanceof Pause pause) {
                    // The same wait for the whole body, not one begun anew.
                    mine.pause = pause;
                    throw waiting();
                }
                other = (Walk) end;
                if (other == null) {
                    boolean slope = whole(mine);
                    keep(mine.cells, slope);
                    mine.answer.complete(slope);
                    return slope;
                }
                // Those who wait for this one go on with it.
                boolean answer = await(other);
                keep(mine.cells, answer);
                mine.answer.complete(answer);
                return answer;
            } catch (LakeLevels.Interrupted interrupted) {
                mine.answer.completeExceptionally(interrupted);
                // Another thread's interruption is not this one's.
                if (Thread.currentThread().isInterrupted()) throw interrupted;
            } catch (Throwable failure) {
                // The body's own cells: another body in the same tile may well be judged.
                if (failure instanceof RefusedDataException) {
                    Pause pause = mine.pause != null ? mine.pause : pauseFrom(asOf);
                    for (int c = 0; c < mine.cells.size(); c++) lack(lackingCells, mine.cells.getLong(c), pause);
                }
                // Nor is what this one could not have for being interrupted missing for those who wait for it.
                mine.answer.completeExceptionally(Thread.currentThread().isInterrupted() ? LakeLevels.interrupted() : failure);
                throw failure;
            } finally {
                for (int c = 0; c < mine.cells.size(); c++) walks.remove(mine.cells.getLong(c), mine);
            }
        }
    }

    private static boolean await(Walk other) {
        try {
            return other.answer.get();
        } catch (InterruptedException interrupted) {
            throw LakeLevels.interrupted();
        } catch (ExecutionException failed) {
            throw LakeLevels.rethrown(failed);
        }
    }

    /**
     * Follows a body from one of its cells. What it comes back with is a Boolean where the answer is plain on the
     * way, as every cell of a body has the same one: false at the sea, at a level pool or past any size that is judged, or
     * what a cell is known to have. It is a {@link Pause} where a cell or tile of the body waits for refused data, another thread's
     * walk over the same body where that is the one to wait for, and null where the body was followed to its end.
     */
    private Object follow(int cx, int cz, Walk walk) {
        double span = span(key(cx, cz));
        if (Double.isNaN(span)) { walk.cells.add(key(cx, cz)); return false; }
        // The scale hardly changes over a body, but it does: with half as much again to spare it is too large by any cell's.
        double most = Math.min(MOST_CELLS, 1.5 * (rims ? RIM : MOST) / (span * span) + 1), reach = 1.5 * REACH / span + 1;
        int west = cx, east = cx, north = cz, south = cz;
        walk.cells.add(key(cx, cz));
        walk.in.add(key(cx, cz));
        for (int head = 0; head < walk.cells.size(); head++) {
            long at = walk.cells.getLong(head);
            int ax = x(at), az = z(at);
            followed.incrementAndGet();
            if (has(tile(ax, az), WORDS, bit(ax, az))) return false;
            Boolean found = knownAt(ax, az);
            if (found != null) return found;
            Pause pause = pause(lackingCells, at);
            if (pause != null) return pause;
            Walk other = walks.putIfAbsent(at, walk);
            if (other != null && other != walk) {
                if (other.id < walk.id || other.over) return other;
                walks.put(at, walk);
            }
            west = Math.min(west, ax);
            east = Math.max(east, ax);
            north = Math.min(north, az);
            south = Math.max(south, az);
            if (Math.max(east - west, south - north) >= reach) return false;
            if (first == null && poolAt(ax, az)) return false;
            int gap = first == null ? 1 : GAP;
            for (int j = -gap; j <= gap; j++) for (int i = -gap; i <= gap; i++) {
                int nx = ax + i, nz = az + j;
                if (first == null ? Math.abs(i) + Math.abs(j) != 1 : !near(at, key(nx, nz), Math.max(Math.abs(i), Math.abs(j)))) continue;
                Pause unread = pause(lackingTiles, tileOf(nx, nz));
                if (unread != null) return unread;
                if (wet(nx, nz) && walk.in.add(key(nx, nz))) walk.cells.add(key(nx, nz));
            }
            if (walk.cells.size() > most) return false;
        }
        walk.over = true;
        return null;
    }

    /** Whether two cells so many apart are followed as one body: those side by side, and any over {@link #PIXEL} metres. The same from either. */
    private boolean near(long a, long b, int apart) { return apart == 1 || apart > 1 && apart * (span(a) + span(b)) / 2 <= PIXEL; }

    /**
     * Whether a level pool, large enough for its body to stay, fills the square that begins at a cell. The squares are fixed
     * in world coordinates, so a body has the same ones whichever of its cells is asked. They spare following a large
     * lake to its end; pools that fill none are found when the body is judged ({@link #pool}).
     */
    private boolean poolAt(int cx, int cz) {
        double span = span(key(cx, cz)), across = Math.sqrt(POOL);
        if (Double.isNaN(span)) return false;
        int side = (int) Math.max(1, Math.ceil(across / span));
        if (Math.floorMod(cx, side) != 0 || Math.floorMod(cz, side) != 0) return false;
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
            if (!wet(cx + i, cz + j)) return false;
            double here = site.metres(middle(cx + i), middle(cz + j));
            low = Math.min(low, here);
            high = Math.max(high, here);
            if (!(high - low < LEVEL * across)) return false;
        }
        return true;
    }

    private synchronized void keep(LongArrayList body, boolean slope) {
        Long2ObjectOpenHashMap<long[]> changed = new Long2ObjectOpenHashMap<>();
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

    /** The answer for a body followed to its end. What is found must not hang on the cell it began at. */
    private boolean whole(Walk walk) {
        long[] cells = walk.cells.toLongArray();
        Arrays.sort(cells);
        double span = span(cells[0]);
        if (Double.isNaN(span)) return false;
        if (rims) return rim(cells, span);
        if (first != null) return along(cells, walk.in, span);
        return cells.length * span * span <= TIP ? tip(cells, walk.in, span) : slopes(cells, walk.in, span);
    }

    /**
     * Whether a small body lies along a lake, at least as long as it is deep, on ground over its level, and no other water
     * within {@value #PIXEL} metres: water between two is a fall or a stream. One half of which was seen under water most of the time is real; less are pixels over the shoreline itself. That a stream is
     * drained there says nothing: the mark reaches some 80 metres from it, and it may be the one the lake lies on.
     */
    private boolean rim(long[] cells, double span) {
        int n = cells.length, front = 0, seen = 0;
        if (n * span * span > RIM) return false;
        double[] metres = new double[n];
        double level = Double.NaN;
        int reach = (int) Math.max(1, Math.min(GAP, PIXEL / span));
        for (int c = 0; c < n; c++) {
            metres[c] = site.metres(middle(x(cells[c])), middle(z(cells[c])));
            if (Double.isNaN(metres[c]) || site.seenWet(middle(x(cells[c])), middle(z(cells[c]))) && ++seen * 2 >= n) return false;
            boolean beside = false;
            for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                int bx = middle(x(cells[c]) + i), bz = middle(z(cells[c]) + j);
                if (!site.water(bx, bz)) continue;
                double here = site.level(bx, bz);
                if (Double.isNaN(here) || here != level && !Double.isNaN(level)) return false;
                level = here;
                beside |= Math.abs(i) + Math.abs(j) == 1;
            }
            if (beside) front++;
        }
        Arrays.sort(metres);
        return (long) front * front >= n && metres[n / 2] > level + RIM_OVER;
    }

    /** Whether water in shadow, unseen and undrained, goes with a mountainside it lies along. In any doubt it stays. */
    private boolean along(long[] cells, LongOpenHashSet in, double span) {
        int n = cells.length;
        if (n * span * span > MOST || n > MOST_CELLS) return false;
        int reach = (int) Math.max(1, Math.min(GAP, PIXEL / span)), beside = 0, other = 0;
        Long2DoubleOpenHashMap heights = new Long2DoubleOpenHashMap(n);
        heights.defaultReturnValue(Double.NaN);
        for (long at : cells) {
            if (first.slopeWithin(x(at), z(at), reach)) beside++;
            boolean touches = false;
            for (int d = 0; d < 4; d++) {
                int nx = x(at) + DX[d], nz = z(at) + DZ[d];
                if (in.contains(key(nx, nz)) || !site.water(middle(nx), middle(nz)) || first.slopeWithin(nx, nz, 0)) continue;
                // A stream that runs into it or out of it runs through it.
                if (site.stream(middle(nx), middle(nz)) || site.seenWet(middle(nx), middle(nz))) return false;
                touches = true;
            }
            if (touches) other++;
            heights.put(at, site.metres(middle(x(at)), middle(z(at))));
        }
        if (beside == 0 || beside * ALONG < n || other * FEW >= n && other > 0) return false;
        LongOpenHashSet flat = new LongOpenHashSet();
        int run = cellsOf(RUN, span);
        for (long at : cells) {
            int bx = middle(x(at)), bz = middle(z(at));
            if (site.reservoir(bx, bz)) return false;
            if (!Double.isNaN(heights.get(at)) && Math.hypot(rise(heights, at, 1, 0, run), rise(heights, at, 0, 1, run)) / span < LEVEL) flat.add(at);
        }
        // Lakes with a level are none of it, so a pool here is a flat spot that only the record has water on: a bench in a wide sheet.
        return !pool(cells, flat, (int) Math.max(Math.max(1, Math.round(POOL / (span * span))), Math.ceil(n / (double) FEW)));
    }

    /** Whether a cell that is a mountainside lies so many cells off, or nearer. */
    private boolean slopeWithin(int cx, int cz, int reach) {
        for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) if (wet(cx + i, cz + j) && cell(cx + i, cz + j)) return true;
        return false;
    }

    /** Whether a few cells in shadow lie beside a larger body that is a mountainside. That one is never a tip itself, so this goes one step and no further. */
    private boolean tip(long[] cells, LongOpenHashSet in, double span) {
        int shaded = 0;
        for (long at : cells) {
            int bx = middle(x(at)), bz = middle(z(at));
            if (site.seenWet(bx, bz) || site.stream(bx, bz)) return false;
            if (site.shaded(bx, bz)) shaded++;
        }
        if (shaded * 2 <= cells.length) return false;
        int reach = cellsOf(TIP_REACH, span);
        LongOpenHashSet asked = new LongOpenHashSet();
        for (long at : cells) for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
            int cx = x(at) + i, cz = z(at) + j;
            if (in.contains(key(cx, cz)) || !wet(cx, cz) || !asked.add(key(cx, cz))) continue;
            if (!small(cx, cz, 2 * cells.length + (int) (2 * TIP / (span * span)) + 2) && cell(cx, cz)) return true;
        }
        return false;
    }

    /** Whether a cell's body is a tip by its own measure; one of more than {@code most} cells is none. */
    private boolean small(int cx, int cz, int most) {
        LongArrayList body = new LongArrayList();
        LongOpenHashSet in = new LongOpenHashSet();
        body.add(key(cx, cz));
        in.add(key(cx, cz));
        long first = key(cx, cz);
        for (int head = 0; head < body.size(); head++) {
            if (body.size() > most) return false;
            long at = body.getLong(head);
            first = Math.min(first, at);
            for (int d = 0; d < 4; d++) {
                int nx = x(at) + DX[d], nz = z(at) + DZ[d];
                if (wet(nx, nz) && in.add(key(nx, nz))) body.add(key(nx, nz));
            }
        }
        double span = span(first);
        return !(body.size() * span * span > TIP);
    }

    /** So many metres in whole cells, one at least. */
    private static int cellsOf(double metres, double span) { return (int) Math.max(1, Math.round(metres / span)); }

    private boolean slopes(long[] cells, LongOpenHashSet in, double span) {
        int n = cells.length;
        if (n * span * span > MOST || n > MOST_CELLS) return false;
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE, north = Integer.MAX_VALUE, south = Integer.MIN_VALUE;
        for (long at : cells) {
            west = Math.min(west, x(at));
            east = Math.max(east, x(at));
            north = Math.min(north, z(at));
            south = Math.max(south, z(at));
        }
        if (Math.max(east - west, south - north) * span >= REACH) return false;
        if (broadShare(cells, in, span) < BROAD_SHARE) return false;
        Long2DoubleOpenHashMap heights = new Long2DoubleOpenHashMap(n);
        heights.defaultReturnValue(Double.NaN);
        double[] metres = new double[n];
        int read = 0;
        for (long at : cells) {
            double here = site.metres(middle(x(at)), middle(z(at)));
            if (Double.isNaN(here)) continue;
            heights.put(at, here);
            metres[read++] = here;
        }
        if (read * 2 < n) return false;
        Arrays.sort(metres, 0, read);
        if (!(metres[read * 9 / 10] - metres[read / 10] > CLIMB)) return false;
        int run = cellsOf(RUN, span), gentle = 0;
        LongOpenHashSet level = new LongOpenHashSet();
        for (long at : cells) {
            if (Double.isNaN(heights.get(at))) continue;
            double slope = Math.hypot(rise(heights, at, 1, 0, run), rise(heights, at, 0, 1, run)) / span;
            if (slope < GENTLE) gentle++;
            if (slope < LEVEL) level.add(at);
        }
        if (gentle >= GENTLE_SHARE * read) return false;
        int seen = 0, streams = 0;
        for (long at : cells) {
            int bx = middle(x(at)), bz = middle(z(at));
            if (site.seenWet(bx, bz) && ++seen * FEW >= n || site.stream(bx, bz) && ++streams * FEW >= n) return false;
        }
        int asked = 0, shaded = 0, step = Math.max(1, n / SKY);
        for (int c = step / 2; c < n; c += step, asked++) if (site.shaded(middle(x(cells[c])), middle(z(cells[c])))) shaded++;
        if (shaded < SHADED_SHARE * asked || pool(cells, level, (int) Math.max(1, Math.round(POOL / (span * span))))) return false;
        for (long at : cells) if (site.reservoir(middle(x(at)), middle(z(at)))) return false;
        return true;
    }

    /** Metres the body's own ground climbs a cell along one axis, from as far as {@code run} cells either way; 0 where it is one cell wide. */
    private static double rise(Long2DoubleOpenHashMap heights, long at, int dx, int dz, int run) {
        double here = heights.get(at), up = here, down = here;
        int cells = 0;
        for (int side = -1; side <= 1; side += 2) for (int r = run; r > 0; r--) {
            double there = heights.get(key(x(at) + side * r * dx, z(at) + side * r * dz));
            if (Double.isNaN(there)) continue;
            if (side < 0) down = there; else up = there;
            cells += r;
            break;
        }
        return cells == 0 ? 0 : (up - down) / cells;
    }

    /** The share of a body's cells with {@link #BROAD} metres of it every way, between those of the two whole numbers of cells round that, so that it is about the same at any scale. */
    private static double broadShare(long[] cells, LongOpenHashSet in, double span) {
        double reach = Math.max(1, BROAD / span - 0.5);
        int less = (int) reach, near = 0, far = 0;
        for (long at : cells) if (broad(at, in, less)) {
            near++;
            if (reach > less && broad(at, in, less + 1)) far++;
        }
        return (near + (reach - less) * (far - near)) / cells.length;
    }

    private static boolean broad(long at, LongOpenHashSet in, int reach) {
        for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) if (!in.contains(key(x(at) + i, z(at) + j))) return false;
        return true;
    }

    /** Whether so many level cells lie joined as a pool. */
    private static boolean pool(long[] cells, LongOpenHashSet level, int least) {
        LongArrayList pool = new LongArrayList();
        for (long start : cells) {
            if (!level.remove(start)) continue;
            pool.clear();
            pool.add(start);
            for (int head = 0; head < pool.size(); head++) for (int d = 0; d < 4; d++) {
                long next = key(x(pool.getLong(head)) + DX[d], z(pool.getLong(head)) + DZ[d]);
                if (level.remove(next)) pool.add(next);
            }
            if (pool.size() >= least) return true;
        }
        return false;
    }
}
