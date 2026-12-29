package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Building heights held in memory for the far skyline. {@link BuildingHeightSource} reads the map; this keeps
 * squares of {@value #SIDE} by {@value #SIDE} of its cells ("sheets", each one tile of DLR's file) and brings in
 * missing ones on a thread of its own, one download at a time, so no caller waits long and no lookup reads a file.
 *
 * <p>A caller asks for the {@link Cells} round some places, gets what memory has, and the rest is asked for. Cells
 * never change once handed out, whatever is dropped from memory afterwards.
 */
public final class BuildingHeightMap implements AutoCloseable {
    static final int SIDE = 512;
    /** What {@link Cells#decimetres} says where the map holds no height, and where its sheet is not in memory. */
    public static final int NO_DATA = -1, UNREAD = -2;
    /** Most sheets one piece of work may need, which memory always has room for. A world with tens of metres to a block may want more; it gets these. */
    private static final int MOST_SHEETS = 12;
    /** Longest a {@link #hold} keeps downloads back, should whoever asked for it never let go. */
    private static final long LONGEST_HOLD = TimeUnit.SECONDS.toNanos(60);
    /** Sheets asked for within this time of each other come in the order asked; older ones, as of a place left behind, wait. */
    private static final long RECENT = TimeUnit.SECONDS.toNanos(8);
    private static final short[] EMPTY = new short[0];

    private final BuildingHeightSource source;
    private final int sheetsKept;
    private final LruMap<Long, short[]> sheets = new LruMap<>(16);
    private final Map<Long, Load> loads = new ConcurrentHashMap<>();
    private final AtomicLong order = new AtomicLong();
    private final ThreadPoolExecutor loader = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), NamedThreads.daemon("Earth building heights", Thread.NORM_PRIORITY - 1));
    private final Object holding = new Object();
    private int holds;
    private long heldUntil;
    private volatile Grid grid;
    private volatile boolean closed;

    /** How the map's cells lie, and the first and last column any longitude falls in, which lie side by side on the globe. */
    private record Grid(double west, double north, double cellWidth, double cellHeight, int first, int last) {
        Grid(BuildingHeightSource.Heights read) {
            this(read.mapWest(), read.mapNorth(), read.cellWidth(), read.cellHeight(),
                    read.mapWest() > -180 ? 0 : (int) BuildingHeightSource.column(read.mapWest(), read.cellWidth(), -180),
                    read.mapWest() > -180 ? (int) Math.floor(Math.nextDown(360.0) / read.cellWidth())
                            : (int) BuildingHeightSource.column(read.mapWest(), read.cellWidth(), Math.nextDown(180.0)));
        }
        int column(double longitude) { return (int) BuildingHeightSource.column(west, cellWidth, longitude); }
        int row(double latitude) { return (int) BuildingHeightSource.row(north, cellHeight, latitude); }
        int beside(int column, int by) {
            int moved = column + by;
            return moved > last ? first + moved - last - 1 : moved < first ? last - (first - moved) + 1 : moved;
        }
        /** A longitude inside a column, which reads back as that column. */
        double inside(int column) {
            double east = Math.min((column + 0.5) * cellWidth, Math.nextDown(360.0));
            return west > -180 ? BuildingHeightSource.wrap(west + east) : Math.clamp(west + east, -180, Math.nextDown(180.0));
        }
        double middle(int row) { return Math.clamp(north - (row + 0.5) * cellHeight, -90, 90); }
    }

    /** One sheet waited for. */
    private static final class Load {
        final long key, turn, began = System.nanoTime();
        final double latitude, longitude;
        final CompletableFuture<Void> done = new CompletableFuture<>();
        /** When it was last asked for, in {@link #RECENT} steps, and whether the loader has taken it up. */
        volatile long asked;
        volatile boolean started;
        Load(long key, long turn, double latitude, double longitude) {
            this.key = key;
            this.turn = turn;
            this.latitude = latitude;
            this.longitude = longitude;
            ask();
        }
        void ask() { asked = System.nanoTime() / RECENT; }
    }

    /**
     * @param source     read only from this object's own thread, and closed with it
     * @param sheetsKept most sheets in memory, half a megabyte each where anything is built; at least 48, so a quarter
     *                   of them, kept while memory is short, still holds what one piece of work needs
     */
    public BuildingHeightMap(BuildingHeightSource source, int sheetsKept) {
        this.source = Objects.requireNonNull(source);
        if (sheetsKept < 4 * MOST_SHEETS) throw new IllegalArgumentException("Invalid building height budget");
        this.sheetsKept = sheetsKept;
        loader.allowCoreThreadTimeOut(true);
    }

    /** The map's cells round some places, as far as they were in memory when it was made. Any thread. */
    public final class Cells {
        private final Grid grid;
        private final Map<Long, short[]> held;
        private final Collection<double[]> missing;

        private Cells(Grid grid, Map<Long, short[]> held, Collection<double[]> missing) {
            this.grid = grid;
            this.held = held;
            this.missing = missing;
        }

        /** Whether every sheet these places need is here. */
        public boolean whole() { return missing.isEmpty(); }

        /** Asks for the sheets that are not here, without waiting. */
        public void request() { for (double[] place : missing) BuildingHeightMap.this.request(place[0], place[1]); }

        /** Cells in degrees. */
        public double cellWidth() { return grid.cellWidth; }
        public double cellHeight() { return grid.cellHeight; }
        public int column(double longitude) { return grid.column(longitude); }
        public int row(double latitude) { return grid.row(latitude); }
        /** The latitude of a row's middle. */
        public double latitude(int row) { return grid.middle(row); }
        /** The column {@code by} cells east of one, round the date line too. */
        public int beside(int column, int by) { return grid.beside(column, by); }
        /** How far a longitude lies east of a column's west edge, in degrees. */
        public double east(int column, double longitude) {
            double east = BuildingHeightSource.wrap(longitude) - grid.west;
            if (east < 0) east += 360;
            return east - column * grid.cellWidth;
        }
        /** How far a latitude lies south of a row's north edge, in degrees. */
        public double south(int row, double latitude) { return grid.north - latitude - row * grid.cellHeight; }

        /** A cell's height in tenths of a metre, {@link #NO_DATA} or {@link #UNREAD}. */
        public int decimetres(int column, int row) {
            short[] sheet = held.get(key(Math.floorDiv(column, SIDE), Math.floorDiv(row, SIDE)));
            return sheet == null ? UNREAD : sheet == EMPTY ? NO_DATA
                    : sheet[Math.floorMod(row, SIDE) * SIDE + Math.floorMod(column, SIDE)];
        }
    }

    /**
     * The cells that cover some places, given as {@code {latitude, longitude}} no further apart than a tenth of a
     * degree or so, and a margin of cells round them. Waits for sheets on their way, but never past {@code patience}
     * after a sheet was first asked for: enough for one on disk, not for a download.
     */
    public Cells cells(List<double[]> places, int margin, long patienceMillis) {
        Cells found = cells(places, margin);
        if (found.whole() || patienceMillis <= 0) return found;
        // The first sheet of all also brings how the map lies, which says what else is needed.
        for (int round = 0; round < 2 && !found.whole(); round++) {
            found.request();
            boolean waited = false;
            for (Load load : loadsOf(found.missing)) waited |= await(load, patienceMillis);
            if (!waited) break;
            found = cells(places, margin);
        }
        return found;
    }

    private Cells cells(List<double[]> places, int margin) {
        Grid known = grid;
        if (known == null) return new Cells(null, Map.of(), places.isEmpty() ? List.of() : List.of(places.getFirst()));
        Map<Long, short[]> held = new HashMap<>();
        List<double[]> missing = new ArrayList<>();
        for (long key : sheets(known, places, margin)) {
            short[] sheet;
            synchronized (sheets) { sheet = sheets.get(key); }
            if (sheet != null) held.put(key, sheet);
            else missing.add(middle(known, key));
        }
        return new Cells(known, held, missing);
    }

    /** Every sheet between the places, or only those under them where they lie too far apart to fill in. */
    private static Set<Long> sheets(Grid grid, List<double[]> places, int margin) {
        Set<Long> keys = new LinkedHashSet<>();
        if (places.isEmpty()) return keys;
        int origin = grid.column(places.getFirst()[1]), left = 0, right = 0, top = Integer.MAX_VALUE, bottom = Integer.MIN_VALUE;
        double from = places.getFirst()[1];
        for (double[] place : places) {
            double east = BuildingHeightSource.wrap(place[1] - from);
            left = Math.min(left, (int) Math.floor(east / grid.cellWidth) - 1);
            right = Math.max(right, (int) Math.ceil(east / grid.cellWidth) + 1);
            top = Math.min(top, grid.row(place[0]));
            bottom = Math.max(bottom, grid.row(place[0]));
        }
        long wide = (right - left + 2L * margin) / SIDE + 2, high = (bottom - top + 2L * margin) / SIDE + 2;
        if (wide * high <= MOST_SHEETS) {
            for (int row = top - margin; ; row = Math.min(bottom + margin, row + SIDE)) {
                int before = -1;
                for (int at = left - margin; ; at = Math.min(right + margin, at + SIDE)) {
                    int column = grid.beside(origin, at);
                    if (column < before) {
                        // Past the date line: the map's last sheet may be a few columns wide.
                        add(keys, grid.last, row);
                        add(keys, grid.first, row);
                    }
                    add(keys, before = column, row);
                    if (at == right + margin) break;
                }
                if (row == bottom + margin) break;
            }
        } else {
            for (double[] place : places) {
                add(keys, grid.column(place[1]), grid.row(place[0]));
                if (keys.size() >= MOST_SHEETS) break;
            }
        }
        return keys;
    }

    private static void add(Set<Long> keys, int column, int row) { keys.add(key(Math.floorDiv(column, SIDE), Math.floorDiv(row, SIDE))); }

    private static long key(int x, int y) { return (long) x << 32 | y & 0xffffffffL; }

    private static double[] middle(Grid grid, long key) {
        int column = Math.clamp((key >> 32) * SIDE + SIDE / 2, grid.first, grid.last);
        return new double[] {grid.middle((int) key * SIDE + SIDE / 2), grid.inside(column)};
    }

    /** Until the map's layout is known its first sheet has no number of its own. */
    private static final long FIRST = Long.MIN_VALUE;

    private long keyOf(double latitude, double longitude) {
        Grid known = grid;
        return known == null ? FIRST : key(Math.floorDiv(known.column(longitude), SIDE), Math.floorDiv(known.row(latitude), SIDE));
    }

    private void request(double latitude, double longitude) {
        if (closed) return;
        long key = keyOf(latitude, longitude);
        Load mine = new Load(key, order.getAndIncrement(), latitude, longitude), theirs = loads.putIfAbsent(key, mine);
        if (theirs != null) theirs.ask();
        else {
            try { loader.execute(this::next); }
            catch (RejectedExecutionException shut) { finish(mine, shut); }
        }
    }

    private List<Load> loadsOf(Collection<double[]> places) {
        List<Load> found = new ArrayList<>();
        for (double[] place : places) {
            Load load = loads.get(keyOf(place[0], place[1]));
            if (load != null) found.add(load);
        }
        return found;
    }

    /** Whether a load finished in time, counted from when it was asked for. */
    private static boolean await(Load load, long patienceMillis) {
        long left = TimeUnit.MILLISECONDS.toNanos(patienceMillis) - (System.nanoTime() - load.began);
        try {
            DataWaits.get(load.done, Math.max(0, left), TimeUnit.NANOSECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while waiting for building heights");
        } catch (ExecutionException | TimeoutException late) {
            return false;
        }
    }

    private void finish(Load load, Throwable failure) {
        loads.remove(load.key, load);
        if (failure == null) load.done.complete(null);
        else load.done.completeExceptionally(failure);
    }

    private boolean kept(long key) {
        synchronized (sheets) { return sheets.containsKey(key); }
    }

    private void next() {
        try { awaitTurn(); }
        catch (InterruptedException interrupted) { return; }
        loads.values().stream().filter(load -> !load.started)
                .min(Comparator.comparingLong((Load load) -> -load.asked).thenComparingLong(load -> load.turn)).ifPresent(this::load);
    }

    private void load(Load load) {
        load.started = true;
        List<Load> together = new ArrayList<>(List.of(load));
        Throwable failure = null;
        try {
            if (load.key == FIRST) {
                // One cell brings the header and leaves its whole tile with the source, which the next load then reads.
                if (grid == null) grid = new Grid(source.area(load.latitude, load.longitude, load.latitude, load.longitude));
                read(keyOf(load.latitude, load.longitude), 1);
                return;
            }
            // The sheet beside it, if that is waited for as well, comes in the same request.
            Load east = loads.get(load.key + (1L << 32)), west = east == null ? loads.get(load.key - (1L << 32)) : null;
            Load beside = east != null ? east : west;
            if (beside != null) {
                beside.started = true;
                together.add(beside);
            }
            long from = west != null ? west.key : load.key;
            try { read(from, together.size()); }
            catch (MissingTerrainException missing) {
                // A neighbour that cannot be read must not keep this one away.
                if (beside == null || Thread.currentThread().isInterrupted()) throw missing;
                together.remove(beside);
                beside.started = false;
                read(load.key, 1);
            }
        } catch (Throwable failed) {
            failure = failed;
        } finally {
            for (Load each : together) finish(each, failure);
        }
    }

    private void read(long key, int across) {
        boolean all = true;
        for (int i = 0; i < across; i++) all &= kept(key + ((long) i << 32));
        if (all) return;
        Grid known = grid;
        int first = (int) (key >> 32) * SIDE, top = (int) key * SIDE;
        int left = Math.max(first, known.first), right = Math.min(first + across * SIDE - 1, known.last);
        short[][] made = new short[across][];
        Arrays.fill(made, EMPTY);
        // Rows past a pole hold nothing and are not asked for.
        int upper = Math.max(top, known.row(90)), lower = Math.min(top + SIDE - 1, known.row(-90));
        if (upper <= lower && left <= right) {
            BuildingHeightSource.Heights heights = source.area(known.middle(lower), known.inside(left), known.middle(upper), known.inside(right));
            for (int y = 0; y < heights.height(); y++) for (int x = 0; x < heights.width(); x++) {
                float metres = heights.cell(x, y);
                if (Float.isNaN(metres)) continue;
                int column = (int) heights.firstColumn() + x - first, row = (int) heights.firstRow() + y - top;
                if (column < 0 || column >= across * SIDE || row < 0 || row >= SIDE) continue;
                int sheet = column / SIDE;
                if (made[sheet] == EMPTY) {
                    made[sheet] = new short[SIDE * SIDE];
                    Arrays.fill(made[sheet], (short) NO_DATA);
                }
                made[sheet][row * SIDE + column % SIDE] = (short) Math.clamp(Math.round(metres * 10), 0, Short.MAX_VALUE);
            }
        }
        synchronized (sheets) {
            for (int i = 0; i < across; i++) sheets.putAndTrim(key + ((long) i << 32), made[i], sheetsKept);
        }
    }

    /** Keeps new downloads back while something more urgent uses the connection, until {@link #release}. Saved sheets wait as well. */
    public void hold() {
        synchronized (holding) {
            holds++;
            heldUntil = System.nanoTime() + LONGEST_HOLD;
        }
    }

    /** Ends one {@link #hold}. */
    public void release() {
        synchronized (holding) {
            if (holds > 0 && --holds == 0) holding.notifyAll();
        }
    }

    private void awaitTurn() throws InterruptedException {
        synchronized (holding) {
            for (long left; !closed && holds > 0 && (left = heldUntil - System.nanoTime()) > 0; )
                TimeUnit.NANOSECONDS.timedWait(holding, left);
        }
    }

    /** Sheets in memory, for tests and reports. */
    int size() {
        synchronized (sheets) { return sheets.size(); }
    }

    public BuildingHeightSource.Stats stats() { return source.stats(); }

    @Override public void close() {
        closed = true;
        source.close();
        loader.shutdownNow();
        synchronized (holding) { holding.notifyAll(); }
        for (Load load : List.copyOf(loads.values())) finish(load, new MissingTerrainException("Building heights are closed"));
    }
}
