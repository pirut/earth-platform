package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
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
        return RotatingCache.singleFlight(tilesInFlight, key, () -> {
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
        // A square all of water is water on the coarse map too: without any that may join the sea, the fine one is not read.
        boolean[] sea = new boolean[across * across];
        boolean any = false;
        for (int j = 0; j < across; j++) for (int i = 0; i < across; i++)
            any |= sea[j * across + i] = mayJoin(row / SQUARE + j, Math.floorDiv(column, SQUARE) + i);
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
        for (int k = 0; k < sea.length; k++) if (sea[k] && joins(row / SQUARE + k / across, Math.floorMod(Math.floorDiv(column, SQUARE) + k % across, 360 * PER / SQUARE)))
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

    /** Marks in a chart: a square found to join the unmapped sea or not to, and one the search at hand has met. */
    private static final byte JOINS = 4, BARRED = 8, MET = 16, FAR = 3;

    /**
     * Whether a square of open water joins the unmapped sea, by the chart it lies in: there is a way, or all the water the
     * square joins in the chart was looked at. So it hangs on the square's place alone, not on who asks or what was asked
     * before, and one search answers for all the water it crossed.
     */
    private boolean joins(int row, int column) {
        int chartRow = row / CHART, chartColumn = column / CHART;
        byte[] chart = chart(chartRow, chartColumn);
        synchronized (chart) {
            int start = (row - chartRow * CHART + AROUND) * WIDE + column - chartColumn * CHART + AROUND;
            if (chart[start] < 0) return false;
            if ((chart[start] & (JOINS | BARRED)) == 0) search(chart, chartRow * CHART - AROUND, chartColumn * CHART - AROUND, start);
            return (chart[start] & JOINS) != 0;
        }
    }

    /** Follows the coarse map's shortest way to the unmapped sea first, over squares the finest pixels show to be all water. */
    private void search(byte[] chart, int top, int left, int start) {
        // First the nearest square to the unmapped sea, then the fewest steps from the start, so no search runs along the edge of it.
        LongHeapPriorityQueue queue = new LongHeapPriorityQueue();
        LongOpenHashSet blocks = new LongOpenHashSet();
        IntArrayList met = new IntArrayList(), water = new IntArrayList();
        boolean joins = false;
        try {
            chart[start] |= MET;
            met.add(start);
            // Counted from the start, whose own way may be any length: what matters is which square is nearer.
            queue.enqueue(1L << 20 + 2 * BITS | start);
            while (!joins && !queue.isEmpty()) {
                long first = queue.dequeueLong();
                int k = (int) first & (1 << BITS) - 1, i = k % WIDE, j = k / WIDE;
                int row = top + j, column = Math.floorMod(left + i, 360 * PER / SQUARE);
                if (patches.get(patch(row, column)) == null && !blocks.contains(block(row, column))) ahead(blocks, chart, top, left, k, water.size() > FLOOD);
                byte kind = square(row, column);
                if (kind == LAND) continue;
                water.add(k);
                joins = kind == UNMAPPED;
                for (int side = 0; side < 4 && !joins; side++) {
                    int a = i + (side == 0 ? 1 : side == 1 ? -1 : 0), b = j + (side == 2 ? 1 : side == 3 ? -1 : 0), next = b * WIDE + a;
                    if (a < 0 || b < 0 || a >= WIDE || b >= WIDE || chart[next] < 0 || (chart[next] & MET) != 0) continue;
                    joins = (chart[next] & JOINS) != 0;
                    chart[next] |= MET;
                    met.add(next);
                    // Side by side ways differ by one square at most, so three remainders tell which is shorter.
                    long nearer = Math.floorMod((chart[next] & FAR) - (chart[k] & FAR) + 1, 3) - 1;
                    queue.enqueue(((first >>> 2 * BITS) + nearer << BITS | (first >>> BITS & (1 << BITS) - 1) + 1) << BITS | next);
                }
            }
            for (int m = 0; m < water.size(); m++) chart[water.getInt(m)] |= joins ? JOINS : BARRED;
        } finally {
            // A missing tile ends the search without an answer.
            for (int m = 0; m < met.size(); m++) chart[met.getInt(m)] &= ~MET;
        }
        if (!joins) chart[start] |= BARRED;
    }

    /** Squares across a block and a file of the land cover, the blocks a search fetches together, and the squares after which it fetches on all sides. */
    private static final int BLOCK = 1024 / SQUARE, FILE = WorldCoverSource.SQUARE * PER / SQUARE, AHEAD = 32, FLOOD = 1 << 12;

    /** Fetches the land cover a search is about to read: along the coarse map's shortest way on, or all the water next to a square. */
    private void ahead(LongOpenHashSet blocks, byte[] chart, int top, int left, int from, boolean round) {
        List<double[]> places = new ArrayList<>();
        IntArrayFIFOQueue queue = new IntArrayFIFOQueue();
        BitSet seen = new BitSet(chart.length);
        queue.enqueue(from);
        seen.set(from);
        while (!queue.isEmpty() && places.size() < AHEAD) {
            int k = queue.dequeueInt(), i = k % WIDE, j = k / WIDE, row = top + j, column = Math.floorMod(left + i, 360 * PER / SQUARE);
            if (blocks.add(block(row, column))) places.add(new double[] {latitude((long) row * SQUARE), longitude((long) column * SQUARE)});
            for (int side = 0; side < 4; side++) {
                int a = i + (side == 0 ? 1 : side == 1 ? -1 : 0), b = j + (side == 2 ? 1 : side == 3 ? -1 : 0), next = b * WIDE + a;
                if (a < 0 || b < 0 || a >= WIDE || b >= WIDE || chart[next] < 0 || seen.get(next)) continue;
                if (!round && Math.floorMod((chart[k] & FAR) - (chart[next] & FAR), 3) != 1) continue;
                seen.set(next);
                queue.enqueue(next);
                if (!round) break;
            }
        }
        if (places.size() < 2) return;
        // The search may never come to them all: whoever reads a block reports what is wrong with it.
        try { cover.prefetch(places, 0); }
        catch (MissingTerrainException missing) { }
    }

    private static long block(int row, int column) { return key(row / FILE * FILE + row % FILE / BLOCK, column / FILE * FILE + column % FILE / BLOCK); }

    /** The overview with one pixel to a square; squares across a chart, as far as it looks round itself, and in all; bits that count them. */
    private static final int OVERVIEW = 5, CHART = 128, AROUND = 512, WIDE = CHART + 2 * AROUND, BITS = 21;
    /** The charts used last, 1.3 MB each; one serves some 38 km of coast. A {@link RotatingCache} would keep at least 32. */
    private final LinkedHashMap<Long, byte[]> charts = new LinkedHashMap<>(16, 0.75F, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) { return size() > 8; }
    };
    private final ConcurrentHashMap<Long, CompletableFuture<byte[]>> chartsInFlight = new ConcurrentHashMap<>();

    private int coarse(int row, int column) {
        if (row < 0 || row >= 180 * PER / SQUARE) return WorldCoverSource.SNOW_AND_ICE;
        return cover.code(90 - (row + 0.5) * SQUARE / PER, (column + 0.5) * SQUARE / PER - 180, OVERVIEW);
    }

    /** Whether the coarse map lets a square join the unmapped sea; the finest pixels may still bar its way. */
    private boolean mayJoin(int row, int column) {
        if (!water(coarse(row, column))) return false;
        column = Math.floorMod(column, 360 * PER / SQUARE);
        int chartRow = row / CHART, chartColumn = column / CHART;
        return chart(chartRow, chartColumn)[(row - chartRow * CHART + AROUND) * WIDE + column - chartColumn * CHART + AROUND] >= 0;
    }

    private byte[] chart(int row, int column) {
        byte[] known;
        synchronized (charts) { known = charts.get(key(row, column)); }
        return known != null ? known : RotatingCache.singleFlight(chartsInFlight, key(row, column), () -> {
            byte[] chart;
            synchronized (charts) { chart = charts.get(key(row, column)); }
            if (chart != null) return chart;
            chart = computeChart(row, column);
            synchronized (charts) { charts.put(key(row, column), chart); }
            return chart;
        });
    }

    /** How many squares each square is from the unmapped sea by the coarse map, modulo 3, or -1 where it does not join it in the chart. */
    private byte[] computeChart(int row, int column) {
        double north = 90 - (row * CHART - AROUND) * (double) SQUARE / PER, west = (column * CHART - AROUND) * (double) SQUARE / PER - 180, size = WIDE * (double) SQUARE / PER;
        try { cover.prefetch(north - size, west, north, west + size, OVERVIEW); }
        catch (MissingTerrainException missing) { }
        byte[] chart = new byte[WIDE * WIDE];
        IntArrayFIFOQueue queue = new IntArrayFIFOQueue(4 * WIDE);
        for (int j = 0; j < WIDE; j++) for (int i = 0; i < WIDE; i++) {
            int code = coarse(row * CHART - AROUND + j, column * CHART - AROUND + i), k = j * WIDE + i;
            // -2 is water no way has been found for yet.
            chart[k] = (byte) (code == WorldCoverSource.NO_DATA ? 0 : code == WorldCoverSource.WATER ? -2 : -1);
            if (chart[k] == 0) queue.enqueue(k);
        }
        while (!queue.isEmpty()) {
            int k = queue.dequeueInt(), i = k % WIDE;
            for (int side = 0; side < 4; side++) {
                if (side == 0 && i == WIDE - 1 || side == 1 && i == 0) continue;
                int next = k + (side == 0 ? 1 : side == 1 ? -1 : side == 2 ? WIDE : -WIDE);
                if (next < 0 || next >= chart.length || chart[next] != -2) continue;
                chart[next] = (byte) ((chart[k] + 1) % 3);
                queue.enqueue(next);
            }
        }
        for (int k = 0; k < chart.length; k++) if (chart[k] == -2) chart[k] = -1;
        return chart;
    }
}
