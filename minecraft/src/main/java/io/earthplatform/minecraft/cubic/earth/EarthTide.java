package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;

/**
 * Where the tide comes, for shore v2: which low sand and marsh it may raise to the sea's level, and which lies behind a
 * dike or round a landlocked lake and keeps its survey.
 *
 * <p>The tide starts from the open sea and runs {@value #REACH} land cover pixels, from pixel to pixel side by side,
 * over water and over sand and marsh no higher than a dike. The pixels are always the finest, about 9 metres across, so
 * nothing else a pixel wide or wider lets it through, whichever way it runs. A square of {@value #SQUARE} by
 * {@value #SQUARE} pixels is open sea if all of it is water and it joins the unmapped sea through such squares alone,
 * side by side: a dike would show in them, and no canal is as wide. Where no way is found the ground keeps its survey.
 * How far the way is looked for depends on the {@linkplain #CHART chart} a square lies in. Where one chart finds the way
 * and the next does not, the tide runs on over the water and slackens there as it does over sand.
 *
 * <p>Each answer is a pure function of the maps and a pixel's place, the same for every voxel, thread and order.
 */
final class EarthTide {
    /** Pixels across a tile, how many the tide runs, those across a square of sea, and those it slackens over at the end. */
    static final int TILE = 128, REACH = 256, SQUARE = 32, SLACK = 64;
    /** Metres over the sea from which sand and marsh keep the tide out, as a dune does. */
    static final double DIKE = 3;
    private static final int PER = WorldCoverSource.PIXELS_PER_DEGREE;

    private final EarthGenerator earth;
    private final WorldCoverSource cover;

    EarthTide(EarthGenerator earth, WorldCoverSource cover) { this.earth = earth; this.cover = cover; }

    void shed() {
        tiles.shed();
        patches.shed();
        synchronized (charts) { charts.clear(); }
    }

    private static long key(int row, int column) { return (long) row << 32 | column & 0xFFFFFFFFL; }

    private static double latitude(long row) { return Mth.clamp(90 - (row + 0.5) / PER, -90, 90); }
    private static double longitude(long column) { return (column + 0.5) / PER - 180; }

    private static boolean water(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    // The tide's way over the ground --------------------------------------------------------------

    /** Tiles the tide leaves alone, and covers all over. */
    private static final byte[] DRY = new byte[0], WHOLE = new byte[0];
    /** At most 8 MB. */
    private final RotatingCache<Long, byte[]> tiles = new RotatingCache<>(512);
    private final ConcurrentHashMap<Long, CompletableFuture<byte[]>> tilesInFlight = new ConcurrentHashMap<>();
    /** How many tiles were worked out. */
    final java.util.concurrent.atomic.AtomicInteger made = new java.util.concurrent.atomic.AtomicInteger();

    private static final class Last { long key = Long.MIN_VALUE; byte[] tile; }
    private final ThreadLocal<Last> last = ThreadLocal.withInitial(Last::new);

    /** Whether the tide comes to the land cover pixel at a place: 1, less near the end of its reach, or 0. */
    double at(double latitude, double longitude) {
        int row = Mth.clamp((int) Math.floor((90 - latitude) * PER), 0, 180 * PER - 1);
        int column = Math.floorMod((int) Math.floor((longitude + 180) * PER), 360 * PER);
        long key = key(row / TILE, column / TILE);
        Last last = this.last.get();
        if (last.key != key) { last.tile = tile(key); last.key = key; }
        return last.tile == DRY ? 0 : last.tile == WHOLE ? 1 : last.tile[row % TILE * TILE + column % TILE] / (double) SLACK;
    }

    private byte[] tile(long key) {
        byte[] known = tiles.get(key);
        if (known != null) return known;
        return RotatingCache.singleDownload(tilesInFlight, key, () -> {
            byte[] tile = tiles.get(key);
            if (tile == null) tiles.putIfAbsent(key, tile = compute((int) (key >> 32), (int) key));
            return tile;
        });
    }

    /** A tile, from its own pixels and all as far round it as the tide runs, so tiles agree along their edges. */
    private byte[] compute(int tileRow, int tileColumn) {
        made.incrementAndGet();
        final int n = TILE + 2 * REACH, across = n / SQUARE;
        int row = tileRow * TILE - REACH, column = tileColumn * TILE - REACH;
        // The charts it touches, kept here to the end: when memory is short fewer are kept than one tile may need.
        Chart[] held = new Chart[4];
        // A square all of water is water on the coarse map too: without any that may join the sea, the fine one is not read.
        boolean[] sea = new boolean[across * across];
        boolean any = false;
        for (int j = 0; j < across; j++) for (int i = 0; i < across; i++)
            any |= sea[j * across + i] = mayJoin(held, row / SQUARE + j, Math.floorDiv(column, SQUARE) + i);
        if (!any) return DRY;
        double[] latitudes = new double[n], longitudes = new double[n];
        for (int i = 0; i < n; i++) { latitudes[i] = latitude(row + i); longitudes[i] = longitude(column + i); }
        byte[] codes = new byte[n * n];
        cover.codes(latitudes, longitudes, codes);
        IntArrayFIFOQueue queue = new IntArrayFIFOQueue(4 * n);
        short[] far = new short[n * n];
        Arrays.fill(far, Short.MAX_VALUE);
        for (int k = 0; k < sea.length; k++) sea[k] = sea[k] && allWater(codes, n, k / across * SQUARE * n + k % across * SQUARE) != LAND;
        // Each square asks for itself: a square side by side with it may lie in another chart, which sees less or more.
        for (int k = 0; k < sea.length; k++) if (sea[k] && joins(held, row / SQUARE + k / across, Math.floorMod(Math.floorDiv(column, SQUARE) + k % across, 360 * PER / SQUARE)))
            for (int b = 0; b < SQUARE; b++) {
                int from = (k / across * SQUARE + b) * n + k % across * SQUARE;
                Arrays.fill(far, from, from + SQUARE, (short) 0);
            }
        // 0 not asked, 1 lets the tide through, 2 does not.
        byte[] open = new byte[n * n];
        for (int k = 0; k < far.length; k++) if (far[k] == 0) queue.enqueue(k);
        if (queue.isEmpty()) return DRY;
        while (!queue.isEmpty()) {
            int k = queue.dequeueInt(), i = k % n;
            if (far[k] >= REACH) continue;
            for (int side = 0; side < 4; side++) {
                if (side == 0 && i == n - 1 || side == 1 && i == 0) continue;
                int next = k + (side == 0 ? 1 : side == 1 ? -1 : side == 2 ? n : -n);
                if (next < 0 || next >= far.length || far[next] != Short.MAX_VALUE || !open(open, codes, next, n, row, column)) continue;
                far[next] = (short) (far[k] + 1);
                queue.enqueue(next);
            }
        }
        byte[] tile = new byte[TILE * TILE];
        int least = SLACK, most = 0;
        for (int j = 0; j < TILE; j++) for (int i = 0; i < TILE; i++) {
            int k = (j + REACH) * n + i + REACH, run = far[k];
            if (run == Short.MAX_VALUE && !open(open, codes, k, n, row, column)) {
                // Grass at the edge of low sand: reached if all the open ground that touches it is, so never beside a polder.
                run = -1;
                for (int b = -n; b <= n; b += n) for (int a = -1; a <= 1; a++)
                    if (far[k + b + a] != Short.MAX_VALUE || open(open, codes, k + b + a, n, row, column)) run = Math.max(run, far[k + b + a]);
                if (run < 0) run = Short.MAX_VALUE;
            }
            byte value = tile[j * TILE + i] = (byte) Mth.clamp(REACH - run, 0, SLACK);
            least = Math.min(least, value);
            most = Math.max(most, value);
        }
        return most == 0 ? DRY : least == SLACK ? WHOLE : tile;
    }

    private boolean open(byte[] known, byte[] codes, int k, int n, int row, int column) {
        if (known[k] == 0) {
            int code = codes[k] & 0xFF;
            known[k] = (byte) (water(code) || (code == WorldCoverSource.BARE || EarthGenerator.marshy(code))
                    && earth.tideMetres(latitude(row + k / n), longitude(column + k % n)) <= DIKE ? 1 : 2);
        }
        return known[k] == 1;
    }

    // The open sea --------------------------------------------------------------------------------

    private static final byte LAND = 1, SEA = 2, UNMAPPED = 3;
    /** Squares across a patch of them, which are read together. */
    private static final int PATCH = 8;
    /** What the squares of a patch are, a byte each: at most 5 MB. */
    private final RotatingCache<Long, byte[]> patches = new RotatingCache<>(1 << 14);

    /** What a square's pixels are: {@link #UNMAPPED} all, {@link #SEA} all water or unmapped, or {@link #LAND} some other. */
    private static byte allWater(byte[] codes, int width, int from) {
        byte kind = UNMAPPED;
        for (int j = 0; j < SQUARE; j++) for (int i = 0; i < SQUARE; i++) {
            int code = codes[from + j * width + i] & 0xFF;
            if (!water(code)) return LAND;
            if (code != WorldCoverSource.NO_DATA) kind = SEA;
        }
        return kind;
    }

    private static long patch(int row, int column) { return key(row / PATCH, column / PATCH); }

    private byte square(int row, int column) {
        long key = patch(row, column);
        byte[] patch = patches.get(key);
        if (patch == null) {
            final int n = PATCH * SQUARE;
            double[] latitudes = new double[n], longitudes = new double[n];
            for (int i = 0; i < n; i++) { latitudes[i] = latitude((long) row / PATCH * n + i); longitudes[i] = longitude((long) column / PATCH * n + i); }
            byte[] codes = new byte[n * n];
            cover.codes(latitudes, longitudes, codes);
            patch = new byte[PATCH * PATCH];
            for (int k = 0; k < patch.length; k++) patch[k] = allWater(codes, n, k / PATCH * SQUARE * n + k % PATCH * SQUARE);
            patches.putIfAbsent(key, patch);
        }
        return patch[row % PATCH * PATCH + column % PATCH];
    }

    /** A chart's distances, and its marks: a square found to join the unmapped sea, or not to. */
    private static final byte FAR = 3, JOINS = 4, BARRED = 8;

    /**
     * A part of the sea, {@value #CHART} squares across, with as much round it as its ways are looked for in. A square's byte
     * is how many squares it is from the unmapped sea by a coarse map, modulo 3, with its mark; or -1 where that map has
     * no way for it. One search at a time writes to it. Whoever reads a mark too early only asks for a search.
     */
    private static final class Chart {
        final long key;
        final int top, left;
        volatile byte[] squares;
        /** Whether {@link #FINER} has drawn it. */
        volatile boolean refined;

        Chart(int row, int column) {
            key = key(row, column);
            top = row * CHART - AROUND;
            left = column * CHART - AROUND;
        }

        int index(int row, int column) { return (row - top) * WIDE + column - left; }
        int row(int k) { return top + k / WIDE; }
        int column(int k) { return Math.floorMod(left + k % WIDE, 360 * PER / SQUARE); }
    }

    /** The square beside one in a chart, or -1 past the chart's edge: the lowest number first, as a search takes them. */
    private static int beside(int k, int side) {
        return switch (side) {
            case 0 -> k - WIDE < 0 ? -1 : k - WIDE;
            case 1 -> k % WIDE == 0 ? -1 : k - 1;
            case 2 -> k % WIDE == WIDE - 1 ? -1 : k + 1;
            default -> k + WIDE >= WIDE * WIDE ? -1 : k + WIDE;
        };
    }

    private static boolean nearer(byte square, byte than) { return Math.floorMod((than & FAR) - (square & FAR), 3) == 1; }

    private final ConcurrentHashMap<Long, CompletableFuture<Boolean>> searches = new ConcurrentHashMap<>();

    /**
     * Whether a square of open water joins the unmapped sea, by the chart it lies in: there is a way, or all the water the
     * square joins in the chart was looked at. So it hangs on the square's place alone, not on who asks or what was asked
     * before, and one search answers for all the water it crossed. No lock is held while anything is read: the landing search
     * asks on virtual threads, which would keep their carriers from the very downloads they wait for.
     */
    private boolean joins(Chart[] held, int row, int column) {
        Chart chart = chart(held, row / CHART, column / CHART);
        int k = chart.index(row, column);
        while (true) {
            byte square = chart.squares[k];
            if (square < 0 || (square & BARRED) != 0) return false;
            if ((square & JOINS) != 0) return true;
            // Another's search may have crossed other water, or drawn on a chart since dropped: then ask again.
            boolean[] own = new boolean[1];
            try {
                RotatingCache.singleDownload(searches, chart.key, () -> {
                    own[0] = true;
                    if ((chart.squares[k] & (JOINS | BARRED)) == 0) find(chart, k);
                    return true;
                });
            } catch (MissingTerrainException missing) {
                // What another's search lacks may lie in other water. Whoever searches throws, so while it lacks each asks once.
                if (own[0]) throw missing;
            }
        }
    }

    /** Squares on the way to the unmapped sea, and squares read, up to which a search makes do with the coarsest map. */
    private static final int NEAR = 128, FEW = 1 << 10;

    /** Marks a square, whatever that takes. A finer chart changes how much is read, never the answer. */
    private void find(Chart chart, int start) {
        if (!chart.refined) {
            if (near(chart.squares, start) && search(chart, start, FEW)) return;
            chart.squares = draw(chart, chart.squares);
            chart.refined = true;
            if ((chart.squares[start] & (JOINS | BARRED)) != 0) return;
        }
        search(chart, start, Integer.MAX_VALUE);
    }

    private static boolean near(byte[] squares, int k) {
        for (int steps = 0; steps < NEAR; steps++) {
            if ((squares[k] & JOINS) != 0) return true;
            int nearer = -1;
            for (int side = 0; side < 4 && nearer < 0; side++) {
                int next = beside(k, side);
                if (next >= 0 && squares[next] >= 0 && nearer(squares[next], squares[k])) nearer = next;
            }
            if (nearer < 0) return true;
            k = nearer;
        }
        return false;
    }

    /** Follows the chart's shortest way to the unmapped sea first, over squares the finest pixels show to be all water; false if it gives up after so many. */
    private boolean search(Chart chart, int start, int most) {
        byte[] squares = chart.squares;
        // First the nearest square to the unmapped sea, then the fewest steps from the start, so no search runs along the edge of it.
        LongHeapPriorityQueue queue = new LongHeapPriorityQueue();
        LongOpenHashSet blocks = new LongOpenHashSet();
        IntOpenHashSet met = new IntOpenHashSet();
        IntArrayList water = new IntArrayList();
        boolean joins = false;
        met.add(start);
        // Counted from the start, whose own way may be any length: what matters is which square is nearer.
        queue.enqueue(1L << 20 + 2 * BITS | start);
        for (int read = 0; !joins && !queue.isEmpty(); read++) {
            if (read >= most) return false;
            long first = queue.dequeueLong();
            int k = (int) first & (1 << BITS) - 1, row = chart.row(k), column = chart.column(k);
            if (patches.get(patch(row, column)) == null && !blocks.contains(block(row, column))) ahead(blocks, chart, k, water.size() > FLOOD);
            byte kind = square(row, column);
            if (kind == LAND) continue;
            water.add(k);
            joins = kind == UNMAPPED;
            for (int side = 0; side < 4 && !joins; side++) {
                int next = beside(k, side);
                if (next < 0 || squares[next] < 0 || (squares[next] & BARRED) != 0 || !met.add(next)) continue;
                joins = (squares[next] & JOINS) != 0;
                // Side by side ways differ by one square at most, so three remainders tell which is shorter.
                long nearer = Math.floorMod((squares[next] & FAR) - (squares[k] & FAR) + 1, 3) - 1;
                queue.enqueue(((first >>> 2 * BITS) + nearer << BITS | (first >>> BITS & (1 << BITS) - 1) + 1) << BITS | next);
            }
        }
        for (int m = 0; m < water.size(); m++) squares[water.getInt(m)] |= joins ? JOINS : BARRED;
        if (!joins) squares[start] |= BARRED;
        return true;
    }

    /** Squares across a block and a file of the land cover, the blocks a search fetches together, and the squares after which it fetches on all sides. */
    private static final int BLOCK = 1024 / SQUARE, FILE = WorldCoverSource.SQUARE * PER / SQUARE, AHEAD = 12, FLOOD = 1 << 12;

    /** Fetches the land cover a search is about to read: along the chart's shortest way on, or all the water next to a square. It stops at known land. */
    private void ahead(LongOpenHashSet blocks, Chart chart, int from, boolean round) {
        byte[] squares = chart.squares;
        List<double[]> places = new ArrayList<>();
        IntArrayFIFOQueue queue = new IntArrayFIFOQueue();
        IntOpenHashSet seen = new IntOpenHashSet();
        queue.enqueue(from);
        seen.add(from);
        while (!queue.isEmpty() && places.size() < AHEAD) {
            int k = queue.dequeueInt(), row = chart.row(k), column = chart.column(k);
            byte[] patch = patches.get(patch(row, column));
            if (patch != null && patch[row % PATCH * PATCH + column % PATCH] == LAND) continue;
            if (blocks.add(block(row, column)) && patch == null) places.add(new double[] {latitude((long) row * SQUARE), longitude((long) column * SQUARE)});
            for (int side = 0; side < 4; side++) {
                int next = beside(k, side);
                if (next < 0 || squares[next] < 0 || (squares[next] & BARRED) != 0 || !round && !nearer(squares[next], squares[k]) || !seen.add(next)) continue;
                queue.enqueue(next);
                if (!round) break;
            }
        }
        if (places.size() > 1) fetch(places, 0);
    }

    /** Fetches ahead. What is fetched may never be read: whoever reads it reports what is wrong with it. */
    private void fetch(List<double[]> places, int overview) {
        try { cover.prefetch(places, overview); }
        catch (MissingTerrainException missing) { }
    }

    private static long block(int row, int column) { return key(row / FILE * FILE + row % FILE / BLOCK, column / FILE * FILE + column % FILE / BLOCK); }

    /** The overview with one pixel to a square, and the finer one; squares across a chart, as far as it looks round itself, and in all; bits that count them. */
    private static final int OVERVIEW = 5, FINER = 3, CHART = 128, AROUND = 512, WIDE = CHART + 2 * AROUND, BITS = 21;
    /** The charts used last, 1.3 MB each; one serves some 38 km of coast. A {@link RotatingCache} would keep at least 32. */
    private final LinkedHashMap<Long, Chart> charts = new LinkedHashMap<>(16, 0.75F, true);
    private final ConcurrentHashMap<Long, CompletableFuture<Chart>> chartsInFlight = new ConcurrentHashMap<>();
    /** How many charts were drawn. */
    final java.util.concurrent.atomic.AtomicInteger drawn = new java.util.concurrent.atomic.AtomicInteger();

    private int coarse(int row, int column) {
        if (row < 0 || row >= 180 * PER / SQUARE) return WorldCoverSource.SNOW_AND_ICE;
        return cover.code(90 - (row + 0.5) * SQUARE / PER, (column + 0.5) * SQUARE / PER - 180, OVERVIEW);
    }

    /** Whether the finer map has water all over a square, as it does wherever the finest has. */
    private boolean finer(int row, int column) {
        final int pixel = 1 << FINER, across = SQUARE / pixel;
        for (int j = 0; j < across; j++) for (int i = 0; i < across; i++)
            if (!water(cover.code(90 - ((double) row * SQUARE + (j + 0.5) * pixel) / PER, ((double) column * SQUARE + (i + 0.5) * pixel) / PER - 180, FINER))) return false;
        return true;
    }

    /** Whether the coarse map lets a square join the unmapped sea; the finest pixels may still bar its way. */
    private boolean mayJoin(Chart[] held, int row, int column) {
        if (!water(coarse(row, column))) return false;
        column = Math.floorMod(column, 360 * PER / SQUARE);
        Chart chart = chart(held, row / CHART, column / CHART);
        byte square = chart.squares[chart.index(row, column)];
        return square >= 0 && (square & BARRED) == 0;
    }

    /** A tile's chart, looked up once and then held: with what lies round it, a tile touches four at most. */
    private Chart chart(Chart[] held, int row, int column) {
        long key = key(row, column);
        int i = 0;
        for (; i < held.length && held[i] != null; i++) if (held[i].key == key) return held[i];
        Chart chart = chart(row, column);
        if (i < held.length) held[i] = chart;
        return chart;
    }

    private Chart chart(int row, int column) {
        long key = key(row, column);
        Chart known;
        synchronized (charts) { known = charts.get(key); }
        return known != null ? known : RotatingCache.singleDownload(chartsInFlight, key, () -> {
            Chart chart;
            synchronized (charts) { chart = charts.get(key); }
            if (chart != null) return chart;
            chart = new Chart(row, column);
            drawn.incrementAndGet();
            chart.squares = draw(chart, null);
            synchronized (charts) {
                charts.put(key, chart);
                for (var oldest = charts.values().iterator(); charts.size() > MemoryPressure.scaled(8); ) { oldest.next(); oldest.remove(); }
            }
            return chart;
        });
    }

    /**
     * Draws a chart: from the coarsest map, or again from the finer one over what the coarsest gave. Both have water wherever
     * the finest pixels are all water, so they miss no way, and what the finer one has no way for is barred.
     */
    private byte[] draw(Chart chart, @Nullable byte[] coarse) {
        if (coarse == null) {
            double north = 90 - chart.top * (double) SQUARE / PER, west = chart.left * (double) SQUARE / PER - 180, size = WIDE * (double) SQUARE / PER;
            try { cover.prefetch(north - size, west, north, west + size, OVERVIEW); }
            catch (MissingTerrainException missing) { }
        }
        byte[] squares = new byte[WIDE * WIDE];
        IntArrayFIFOQueue queue = new IntArrayFIFOQueue(4 * WIDE);
        LongOpenHashSet blocks = new LongOpenHashSet();
        List<double[]> places = new ArrayList<>();
        for (int k = 0; k < squares.length; k++) {
            int row = chart.top + k / WIDE, column = chart.left + k % WIDE;
            boolean out = coarse != null && (coarse[k] < 0 || (coarse[k] & BARRED) != 0);
            int code = out ? WorldCoverSource.SNOW_AND_ICE : coarse(row, column);
            // -2 is water no way has been found for yet.
            squares[k] = (byte) (code == WorldCoverSource.NO_DATA ? 0 : code == WorldCoverSource.WATER ? -2 : -1);
            if (squares[k] == 0) queue.enqueue(k);
            else if (coarse != null && squares[k] == -2 && blocks.add(key(row / FILE * FILE + (row % FILE * SQUARE >> FINER + 10), chart.column(k) / FILE * FILE + (chart.column(k) % FILE * SQUARE >> FINER + 10))))
                places.add(new double[] {latitude((long) row * SQUARE), longitude((long) chart.column(k) * SQUARE)});
        }
        if (places.size() > 1) fetch(places, FINER);
        while (!queue.isEmpty()) {
            int k = queue.dequeueInt();
            for (int side = 0; side < 4; side++) {
                int next = beside(k, side);
                if (next < 0 || squares[next] != -2) continue;
                if (coarse != null && !finer(chart.row(next), chart.column(next))) { squares[next] = -1; continue; }
                squares[next] = (byte) ((squares[k] + 1) % 3);
                queue.enqueue(next);
            }
        }
        for (int k = 0; k < squares.length; k++) {
            if (squares[k] == -2) squares[k] = -1;
            if (coarse == null || coarse[k] < 0) continue;
            if (squares[k] < 0) squares[k] = BARRED;
            else squares[k] |= coarse[k] & (JOINS | BARRED);
        }
        return squares;
    }
}
