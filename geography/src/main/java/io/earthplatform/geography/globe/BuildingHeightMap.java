package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Building heights held in memory for the far skyline. {@link BuildingHeightSource} reads the map; this keeps
 * squares of {@value #SIDE} by {@value #SIDE} of its cells ("sheets", each one tile of DLR's file) and brings in
 * missing ones on threads of its own, so no caller waits long and no lookup reads a file.
 *
 * <p>One thread reads sheets saved on disk, which takes a few milliseconds each. Only what is not saved goes on to the
 * other, which downloads: one transfer at a time, and none but urgent ones during a {@link #hold}. A sheet that could not be had is left
 * alone for a while, however often it is asked for; in a game without a network, for good.
 *
 * <p>A caller asks for the {@link Cells} round some places, gets what memory has, and the rest is asked for. Cells
 * never change once handed out, whatever is dropped from memory afterwards.
 */
public final class BuildingHeightMap implements AutoCloseable {
    private static final int SHIFT = 9;
    static final int SIDE = 1 << SHIFT;
    /** What {@link Cells#decimetres} says where the map holds no height, and where its sheet is not in memory. */
    public static final int NO_DATA = -1, UNREAD = -2;
    /** Most sheets one piece of work may need, which memory always has room for. More is refused ({@link Cells#tooMany}), never cut short. */
    private static final int MOST_SHEETS = 12;
    /** The widest area, in degrees each way, that always fits those: three sheets each way, and one more at the date line. */
    public static final double WIDEST_DEGREES = 0.79;
    /** Longest a {@link #hold} keeps downloads back, should whoever asked for it never let go. */
    private static final long LONGEST_HOLD = TimeUnit.SECONDS.toNanos(60);
    /** Sheets asked for within this time of each other come in the order asked; older ones, as of a place left behind, wait. */
    private static final long RECENT = TimeUnit.SECONDS.toNanos(8);
    private static final short[] EMPTY = new short[0];
    private static final long[] NONE = {};
    /** Longest a single sheet that cannot be read is left alone, and most of them remembered. */
    private static final long LONGEST_WAIT = TimeUnit.MINUTES.toNanos(5);
    private static final int MOST_WAITS = 4096;

    private final BuildingHeightSource source;
    private final int sheetsKept;
    private final LruMap<Long, short[]> sheets = new LruMap<>(16);
    private final Map<Long, Load> loads = new ConcurrentHashMap<>();
    /** Sheets that could not be had, and when to ask again. */
    private final Map<Long, Wait> waits = new ConcurrentHashMap<>();
    /**
     * Sheets known to be in the disk cache, as they were written to it or read from it, which come back in a moment
     * whenever they are dropped from memory. One whose file turns out bad leaves until there is a good one.
     */
    private final Set<Long> saved = ConcurrentHashMap.newKeySet();
    private final AtomicLong order = new AtomicLong();
    private final ThreadPoolExecutor reader = thread("Earth saved building heights"), downloader = thread("Earth building heights");
    private final AtomicBoolean unsaved = new AtomicBoolean();
    private final Object holding = new Object();
    private int holds;
    private long heldUntil;
    private volatile Grid grid;
    private volatile boolean closed;

    /** How the map's cells lie, and the first and last column any longitude falls in, which lie side by side on the globe. */
    record Grid(double west, double north, double cellWidth, double cellHeight, int first, int last) {
        Grid(HeightTiff read) {
            this(read.west(), read.north(), read.cellWidth(), read.cellHeight(),
                    read.west() > -180 ? 0 : (int) BuildingHeightSource.column(read.west(), read.cellWidth(), -180),
                    read.west() > -180 ? (int) Math.floor(Math.nextDown(360.0) / read.cellWidth())
                            : (int) BuildingHeightSource.column(read.west(), read.cellWidth(), Math.nextDown(180.0)));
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

    private record Wait(long until, int failures) {}

    /** One sheet waited for. */
    private static final class Load {
        final long key, turn, began = System.nanoTime();
        /** Done when the sheet is there or is known not to be saved: whoever waits, waits for the disk and not for a download. */
        final CompletableFuture<Void> looked = new CompletableFuture<>();
        /** When it was last asked for, in {@link #RECENT} steps. */
        volatile long asked;
        /** Whether it must be downloaded, and whether that has begun. */
        volatile boolean unsaved, started;
        /** Whether someone who asked does not wait for the end of a {@link #hold}. */
        volatile boolean urgent;
        Load(long key, long turn) {
            this.key = key;
            this.turn = turn;
            ask();
        }
        void ask() { asked = System.nanoTime() / RECENT; }
    }

    /**
     * @param source     read only from this object's own threads, and closed with it
     * @param sheetsKept most sheets in memory, half a megabyte each where anything is built; at least 48, so a quarter
     *                   of them, kept while memory is short, still holds what one piece of work needs
     */
    public BuildingHeightMap(BuildingHeightSource source, int sheetsKept) {
        this.source = Objects.requireNonNull(source);
        if (sheetsKept < 4 * MOST_SHEETS) throw new IllegalArgumentException("Invalid building height budget");
        this.sheetsKept = sheetsKept;
        source.gate(this::awaitTurn);
    }

    private static ThreadPoolExecutor thread(String name) {
        ThreadPoolExecutor one = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                NamedThreads.daemon(name, Thread.NORM_PRIORITY - 1));
        one.allowCoreThreadTimeOut(true);
        return one;
    }

    /** The map's cells round some places, as far as they were in memory when it was made. Any thread. */
    public final class Cells {
        private final Grid grid;
        private final long[] keys;
        private final short[][] held;
        private final long[] missing;
        private final boolean tooMany;
        /** The sheet read last, where the next cell most likely lies as well. Any value is right, so threads may share it. */
        private int last;

        private Cells(Grid grid, long[] keys, short[][] held, long[] missing, boolean tooMany) {
            this.grid = grid;
            this.keys = keys;
            this.held = held;
            this.missing = missing;
            this.tooMany = tooMany;
        }

        /** Whether every sheet these places need is here. */
        public boolean whole() { return missing.length == 0 && !tooMany; }

        /** Whether the places need more sheets than one piece of work may have. Asking again gives the same answer. */
        public boolean tooMany() { return tooMany; }

        /** Asks for the sheets that are not here, without waiting. */
        public void request() { BuildingHeightMap.this.request(missing); }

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

        private short[] sheet(int x, int y) {
            long key = key(x, y);
            int at = last;
            if (at < keys.length && keys[at] == key) return held[at];
            for (at = 0; at < keys.length; at++) if (keys[at] == key) return held[last = at];
            return null;
        }

        /** A cell's height in tenths of a metre, {@link #NO_DATA} or {@link #UNREAD}. */
        public int decimetres(int column, int row) {
            short[] sheet = sheet(column >> SHIFT, row >> SHIFT);
            return sheet == null ? UNREAD : sheet == EMPTY ? NO_DATA : sheet[(row & SIDE - 1) << SHIFT | column & SIDE - 1];
        }

        /** {@link #decimetres} of the square of cells up to {@code reach} from one, row by row. */
        public void around(int column, int row, int reach, int[] out) {
            int x = column & SIDE - 1, y = row & SIDE - 1, at = 0;
            if (x < reach || x >= SIDE - reach || y < reach || y >= SIDE - reach || column < grid.first + reach || column > grid.last - reach) {
                for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++)
                    out[at++] = decimetres(i == 0 ? column : beside(column, i), row + j);
                return;
            }
            short[] sheet = sheet(column >> SHIFT, row >> SHIFT);
            for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++)
                out[at++] = sheet == null ? UNREAD : sheet == EMPTY ? NO_DATA : sheet[(y + j << SHIFT) + x + i];
        }
    }

    /**
     * The cells that cover some places, given as {@code {latitude, longitude}} no further apart than a tenth of a
     * degree or so (or the corners of an area along the map's axes), and a margin of cells round them.
     *
     * @param patienceMillis with 0 this only looks. Otherwise it asks for what is missing, as {@link Cells#request}
     *                       does, and waits for sheets saved on disk, though never past this long after a sheet was
     *                       first asked for. It never waits for a download
     */
    public Cells cells(List<double[]> places, int margin, long patienceMillis) { return cells(places, margin, patienceMillis, false); }

    /** @param urgent whether the sheets are downloaded before others, and during a {@link #hold} too */
    public Cells cells(List<double[]> places, int margin, long patienceMillis, boolean urgent) {
        Cells found = cells(places, margin);
        while (patienceMillis > 0 && !found.whole() && !found.tooMany()) {
            boolean layout = found.grid == null, came = false;
            request(found.missing, urgent);
            for (long key : found.missing) {
                Load load = loads.get(key);
                came |= load == null || await(load, patienceMillis);
            }
            if (came) found = cells(places, margin);
            // How the map lies says which sheets are needed, so those are asked for once that is known. Each only once.
            if (!layout || found.grid == null) break;
        }
        return found;
    }

    /** Whether it is known how the map's sheets lie. Asks for that if not. */
    public boolean laidOut() {
        if (grid == null) request(new long[] {FIRST});
        return grid != null;
    }

    /** The sheets that {@link #cells} would need, once {@link #laidOut}, or null where they are too many. */
    public long[] needs(List<double[]> places, int margin) { return sheets(grid, places, margin); }

    /**
     * Whether {@link #cells} would find these sheets with a moment's patience: in memory or saved on disk. Never waits.
     * Asks for those that are neither. One that is only on disk is left there, as with more waiting work than memory
     * has room for, bringing it in would push out what other work waits for, on and on.
     */
    public boolean ready(long[] keys) {
        long[] missing = new long[keys.length];
        int gone = 0;
        for (long key : keys) if (!kept(key) && (!saved.contains(key) || waiting(key))) missing[gone++] = key;
        // All at once, so that neighbours come in one download.
        if (gone > 0) request(Arrays.copyOf(missing, gone));
        return gone == 0;
    }

    private boolean waiting(long key) {
        Wait wait = waits.get(key);
        return wait != null && System.nanoTime() - wait.until < 0;
    }

    private Cells cells(List<double[]> places, int margin) {
        Grid known = grid;
        if (known == null) return new Cells(null, NONE, new short[0][], places.isEmpty() ? NONE : new long[] {FIRST}, false);
        long[] keys = sheets(known, places, margin);
        if (keys == null) return new Cells(known, NONE, new short[0][], NONE, true);
        short[][] held = new short[keys.length][];
        long[] missing = new long[keys.length];
        int gone = 0;
        synchronized (sheets) {
            for (int i = 0; i < keys.length; i++) if ((held[i] = sheets.get(keys[i])) == null) missing[gone++] = keys[i];
        }
        return new Cells(known, keys, held, gone == 0 ? NONE : Arrays.copyOf(missing, gone), false);
    }

    /** Every sheet between the places and the margin round them, or null where those are more than {@link #MOST_SHEETS}. */
    static long[] sheets(Grid grid, List<double[]> places, int margin) {
        if (places.isEmpty()) return NONE;
        int origin = grid.column(places.getFirst()[1]), left = 0, right = 0, top = Integer.MAX_VALUE, bottom = Integer.MIN_VALUE;
        double from = places.getFirst()[1];
        for (double[] place : places) {
            double east = BuildingHeightSource.wrap(place[1] - from);
            left = Math.min(left, (int) Math.floor(east / grid.cellWidth) - 1);
            right = Math.max(right, (int) Math.ceil(east / grid.cellWidth) + 1);
            top = Math.min(top, grid.row(place[0]));
            bottom = Math.max(bottom, grid.row(place[0]));
        }
        long[] keys = new long[MOST_SHEETS];
        int count = 0;
        for (int row = top - margin; ; row = Math.min(bottom + margin, row + SIDE)) {
            int before = -1;
            for (int at = left - margin; ; at = Math.min(right + margin, at + SIDE)) {
                int column = grid.beside(origin, at);
                if (column < before) {
                    // Past the date line: the map's last sheet may be a few columns wide.
                    count = add(keys, count, grid.last, row);
                    count = add(keys, count, grid.first, row);
                }
                count = add(keys, count, before = column, row);
                if (count > MOST_SHEETS) return null;
                if (at == right + margin) break;
            }
            if (row == bottom + margin) break;
        }
        return Arrays.copyOf(keys, count);
    }

    /** Adds the sheet of a cell unless it is there, and gives how many there are: one more than fit says that it did not. */
    private static int add(long[] keys, int count, int column, int row) {
        long key = key(column >> SHIFT, row >> SHIFT);
        for (int i = 0; i < Math.min(count, keys.length); i++) if (keys[i] == key) return count;
        if (count < keys.length) keys[count] = key;
        return Math.min(count, keys.length) + 1;
    }

    private static long key(int x, int y) { return (long) x << 32 | y & 0xffffffffL; }

    /** Stands for the map's header, which says how the sheets lie. */
    private static final long FIRST = Long.MIN_VALUE;

    /** Asks for sheets. All are looked for on disk before the first is downloaded, so that neighbours come together. */
    private void request(long[] keys) { request(keys, false); }

    private void request(long[] keys, boolean urgent) {
        List<Load> mine = new ArrayList<>();
        for (long key : keys) {
            if (closed || waiting(key)) continue;
            Load load = null, theirs = loads.get(key);
            if (theirs == null) theirs = loads.putIfAbsent(key, load = new Load(key, order.getAndIncrement()));
            if (theirs != null) theirs.ask();
            else mine.add(load);
            if (urgent) (theirs != null ? theirs : load).urgent = true;
        }
        if (urgent) synchronized (holding) { holding.notifyAll(); }
        if (!mine.isEmpty()) run(reader, mine, () -> {
            for (Load load : mine) look(load);
            for (Load load : mine) if (load.unsaved) run(downloader, List.of(load), this::next);
        });
    }

    private void run(ThreadPoolExecutor thread, List<Load> loads, Runnable work) {
        try { thread.execute(work); }
        catch (RejectedExecutionException shut) { for (Load load : loads) finish(load, false); }
    }

    /** Whether the disk was looked at in time, counted from when the sheet was asked for. */
    private static boolean await(Load load, long patienceMillis) {
        long left = TimeUnit.MILLISECONDS.toNanos(patienceMillis) - (System.nanoTime() - load.began);
        try {
            DataWaits.get(load.looked, Math.max(0, left), TimeUnit.NANOSECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while waiting for building heights");
        } catch (ExecutionException | TimeoutException late) {
            return false;
        }
    }

    /**
     * Whether the disk cache has a file for a sheet, which is one tile of the map, and with {@code good} one that was
     * really written or read. Asks by the sheet's first cell on the map, as the middle of a sheet cut off by the map's
     * edge can lie outside.
     */
    private boolean onDisk(long key, boolean good) {
        if (key == FIRST) return source.headerOnDisk();
        Grid known = grid;
        int left = (int) (key >> 32) * SIDE, top = (int) key * SIDE;
        int column = Math.max(left, known.first), row = Math.max(top, known.row(90));
        // Past a pole or the date line there is nothing to read.
        if (column > Math.min(left + SIDE - 1, known.last) || row > Math.min(top + SIDE - 1, known.row(-90))) return true;
        double latitude = known.middle(row), longitude = known.inside(column);
        return good ? source.stored(latitude, longitude) : source.onDisk(latitude, longitude);
    }

    private void finish(Load load, boolean read) {
        // One that was downloaded and could not be saved is not downloaded again and again either.
        if (read && !closed && onDisk(load.key, true)) {
            saved.add(load.key);
            waits.remove(load.key);
        } else if (!closed) {
            Wait before = waits.get(load.key);
            int failures = before == null ? 1 : before.failures + 1;
            long pause = !source.online() && !onDisk(load.key, false) ? Long.MAX_VALUE / 2 : source.unreachable() ? source.retryNanos
                    : Math.max(source.pause(), BuildingHeightSource.pauseAfter(failures, source.retryNanos, 2, LONGEST_WAIT));
            if (waits.size() >= MOST_WAITS) waits.clear();
            waits.put(load.key, new Wait(System.nanoTime() + pause, failures));
        }
        loads.remove(load.key, load);
        load.looked.complete(null);
    }

    private boolean kept(long key) {
        synchronized (sheets) { return sheets.containsKey(key); }
    }

    /** Reads a sheet from disk, or says that it must be downloaded. */
    private void look(Load load) {
        boolean read = false, noRoom = false;
        try { read = load.key == FIRST ? layout(true) : read(load.key, 1, true); }
        catch (RuntimeException unreadable) { /* Not to be had from disk, then. */ }
        catch (OutOfMemoryError full) { noRoom = true; }
        if (!read && !noRoom) saved.remove(load.key);
        if (read || noRoom || closed) finish(load, read);
        else if (source.online()) {
            load.unsaved = true;
            if (load.urgent) synchronized (holding) { holding.notifyAll(); }
            load.looked.complete(null);
        } else {
            if (unsaved.compareAndSet(false, true)) System.getLogger("earthplatform").log(System.Logger.Level.INFO,
                    "Building heights are not saved for every place here and the game is offline; distant cities there keep an estimated skyline");
            finish(load, false);
        }
    }

    private boolean layout(boolean saved) {
        if (grid != null) return true;
        HeightTiff read = source.layout(saved);
        if (read == null) return false;
        grid = new Grid(read);
        return true;
    }

    /** Downloads what is urgent, or else what was asked for most recently. */
    private void next() {
        try { awaitTurn(); }
        catch (InterruptedException interrupted) { return; }
        loads.values().stream().filter(load -> load.unsaved && !load.started)
                .min(Comparator.comparing((Load load) -> !load.urgent).thenComparingLong(load -> -load.asked).thenComparingLong(load -> load.turn)).ifPresent(this::download);
    }

    private void download(Load load) {
        load.started = true;
        // The sheet beside it, if that is waited for as well, comes in the same request.
        Load beside = null;
        if (load.key != FIRST) for (long key : new long[] {load.key + (1L << 32), load.key - (1L << 32)}) {
            Load next = loads.get(key);
            if (beside == null && next != null && next.unsaved && !next.started) beside = next;
        }
        boolean read = false;
        try {
            if (load.key == FIRST) read = layout(false);
            else if (beside == null) read = read(load.key, 1, false);
            else {
                beside.started = true;
                try { read = read(Math.min(load.key, beside.key), 2, false); }
                catch (MissingTerrainException missing) {
                    // A neighbour that cannot be read must not keep this one away.
                    if (Thread.currentThread().isInterrupted() || source.pause() > 0) throw missing;
                    beside.started = false;
                    beside = null;
                    read = read(load.key, 1, false);
                }
            }
        } catch (RuntimeException failed) {
            // The source has said why, once. Whoever still wants the sheet asks for it again.
        } finally {
            finish(load, read);
            if (beside != null) finish(beside, read);
        }
    }

    /** Brings sheets that lie side by side into memory. False if only saved ones will do and one is not. */
    private boolean read(long key, int across, boolean saved) {
        boolean all = true;
        for (int i = 0; i < across; i++) all &= kept(key + ((long) i << 32));
        if (all) return true;
        Grid known = grid;
        int first = (int) (key >> 32) * SIDE, top = (int) key * SIDE;
        int left = Math.max(first, known.first), right = Math.min(first + across * SIDE - 1, known.last);
        short[][] made = new short[across][];
        Arrays.fill(made, EMPTY);
        // Rows past a pole hold nothing and are not asked for.
        int upper = Math.max(top, known.row(90)), lower = Math.min(top + SIDE - 1, known.row(-90));
        if (upper <= lower && left <= right) {
            double south = known.middle(lower), west = known.inside(left), north = known.middle(upper), east = known.inside(right);
            BuildingHeightSource.Heights heights = saved ? source.savedArea(south, west, north, east) : source.area(south, west, north, east);
            if (heights == null) return false;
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
        return true;
    }

    /**
     * Keeps new transfers back while something more urgent uses the connection, until {@link #release}. One already
     * on its way goes on, and so does one that is urgent itself. Saved sheets are read all the same.
     */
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
            for (long left; !closed && holds > 0 && !urgent() && (left = heldUntil - System.nanoTime()) > 0; )
                TimeUnit.NANOSECONDS.timedWait(holding, left);
        }
    }

    private boolean urgent() {
        for (Load load : loads.values()) if (load.urgent && load.unsaved) return true;
        return false;
    }

    /** Sheets in memory, for tests and reports. */
    int size() {
        synchronized (sheets) { return sheets.size(); }
    }

    public BuildingHeightSource.Stats stats() { return source.stats(); }

    @Override public void close() {
        closed = true;
        source.close();
        reader.shutdownNow();
        downloader.shutdownNow();
        synchronized (holding) { holding.notifyAll(); }
        for (Load load : List.copyOf(loads.values())) finish(load, false);
    }
}
