package io.earthplatform.geography.globe;

import io.earthplatform.geography.RefusedDataException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * The water under mapped bridges, and in place of {@link Causeways}, for worlds without roads. The satellites saw the deck, so
 * the land cover has a bridge as built-up land from bank to bank.
 *
 * <p>Across each step of a mapped bridge the land cover is looked at to both sides, past every deck beside it. Where the first
 * thing past them is water on both, all between the two is water, if a deck lies on it. Over a bank, and over land, nothing
 * changes. Nor does a dam or a barrage whose road the map has as a bridge: its water stands higher on one side ({@link #DAM}). Nor
 * a sluice or a lock, with the sea on one side and a lake on the other or two different lakes, however little their levels differ.
 * But where the map names one water on both sides it is a bridge, however its deck is smeared over the heights beside it. All
 * that is told once for a bridge, for near and far alike; one whose waters lie in a tile that is lacking stays shut. The answer hangs only on the land cover's own pixels, the elevation and
 * the map, so near cubes and far terrain agree. It says where there is water, not how high: rivers and lakes are measured on the
 * land cover as it is, so none of them changes its level for a bridge taken away.
 *
 * <p>Where a server refuses the land cover nothing is opened for now, and who made something so is told ({@code lacks}).
 */
public final class BridgeWater {
    /** Coarsest overview changed: a bridge is lost in wider pixels, and the map would be read over the whole far view. */
    public static final int LAST_OVERVIEW = 2;
    private static final int WATER = WorldCoverSource.WATER, NO_DATA = WorldCoverSource.NO_DATA;
    /** Metres past a deck's edge within which its water begins: the satellites' pixels and the map's lines are a few metres off. */
    private static final double SEEK = 25;
    /** Metres across all of a bridge's decks together. */
    private static final double WIDEST = 160;

    /** Metres by which the water lies higher on one side of most of a dam's length; the surveys have a river's own level to within less. */
    static final double DAM = 3;
    /** Metres to each side within which the map's sea and lakes are looked for, past the canals to a sluice. */
    private static final double WATERS = 400;
    /**
     * Metres past a bridge within which the sea or a large lake counts as lying on the side where the map names none, as a lock's
     * chambers and canals lie between.
     */
    private static final double BEYOND = 250;
    /** Metres past a deck within which the water's level is read. The lowest counts, as a deck throws its height over the pixels beside it. */
    private static final double LEVEL_SEEK = 60;
    private static final int LEVEL_ZOOM = 12;
    /** The overview a dam is told at, whatever is asked for. */
    private static final int DAM_OVERVIEW = 1;
    /** The most steps of a bridge looked at for that. */
    private static final int LOOKS = 200;

    private final Cover raw;
    private final GlobalElevation.Tiles tiles;
    private final RoadMap map;
    private final Causeways causeways;
    private final LruMap<Long, Spans> memory = new LruMap<>(64);
    private static final int KEPT = 96;
    private final ConcurrentHashMap<Long, CompletableFuture<Spans>> making = new ConcurrentHashMap<>();
    private final ThreadLocal<Recent> recent = ThreadLocal.withInitial(Recent::new);

    private static final class Recent { long key = -1; Spans spans; }

    /** How many refused files of the land cover have come since, and who is told, with that number, that it was given an answer made without one. */
    private final IntSupplier arrivals;
    private final IntConsumer lacks;
    /** By map tile, which of its lines are bridges that hold water back. */
    private final LruMap<Long, BitSet> shut = new LruMap<>(64);

    /**
     * The pixels of one map tile's bridges that are water, from the pixel {@code (left, top)} of the globe at the overview; null for none.
     *
     * @param asOf {@link #LASTING}, or the {@link #arrivals} as of which it stands in for an answer that could not be had
     */
    private record Spans(long left, long top, int width, int height, BitSet water, BitSet squares, int asOf) {
        static final int LASTING = -1;
        static final Spans NONE = instead(LASTING);
        static Spans instead(int asOf) { return new Spans(0, 0, 0, 0, null, null, asOf); }
        /** Pixels across a square of {@link #squares}, of which those are set that have water or lie beside one that has. */
        private static final int SQUARE = 8;

        static Spans of(long left, long top, int width, int height, BitSet water) {
            int across = width / SQUARE + 1;
            BitSet squares = new BitSet();
            for (int at = water.nextSetBit(0); at >= 0; at = water.nextSetBit(at + 1)) {
                int i = at % width / SQUARE, j = at / width / SQUARE;
                for (int b = Math.max(0, j - 1); b <= j + 1; b++) for (int a = Math.max(0, i - 1); a <= Math.min(across - 1, i + 1); a++) squares.set(b * across + a);
            }
            return new Spans(left, top, width, height, water, squares, LASTING);
        }

        /** Whether a square with water, or one beside it, lies in a box of pixels, its last ones included. */
        boolean near(long x0, long y0, long x1, long y1) {
            if (water == null || x1 < left || y1 < top || x0 >= left + width || y0 >= top + height) return false;
            int across = width / SQUARE + 1, i0 = (int) Math.max(0, x0 - left) / SQUARE, i1 = (int) Math.min(width - 1, x1 - left) / SQUARE;
            for (int j = (int) Math.max(0, y0 - top) / SQUARE; j <= (int) Math.min(height - 1, y1 - top) / SQUARE; j++) {
                int next = squares.nextSetBit(j * across + i0);
                if (next >= 0 && next <= j * across + i1) return true;
            }
            return false;
        }

        boolean has(long px, long py) {
            long i = px - left, j = py - top;
            return water != null && i >= 0 && j >= 0 && i < width && j < height && water.get((int) (j * width + i));
        }
    }

    /** What the land cover has at a place, at an overview. Throws where that cannot be had. */
    interface Cover { int code(double latitude, double longitude, int overview); }

    /**
     * @param tiles the elevation as it is, which tells a dam with a road over its gates from a bridge
     * @param lacks told each time the calling thread is given an answer made without land cover that a server refused, with the
     *              {@link WorldCoverSource#arrivalCounter} as of which it was made: once that moves on the answer is a new one
     */
    public BridgeWater(WorldCoverSource cover, RoadMap map, GlobalElevation.Tiles tiles, IntConsumer lacks) { this(cover::certainCode, map, tiles, cover.arrivalCounter(), lacks); }

    BridgeWater(Cover raw, RoadMap map, GlobalElevation.Tiles tiles) { this(raw, map, tiles, () -> 0, asOf -> {}); }

    BridgeWater(Cover raw, RoadMap map, GlobalElevation.Tiles tiles, IntSupplier arrivals, IntConsumer lacks) {
        this.raw = raw;
        this.map = map;
        causeways = new Causeways(raw, map, tiles);
        this.tiles = tiles;
        this.arrivals = arrivals;
        this.lacks = lacks;
    }

    private static double perDegree(int overview) { return (double) WorldCoverSource.PIXELS_PER_DEGREE / (1 << overview); }
    /** Columns from 180 degrees west and rows from the north pole, as the files' own pixels lie. */
    private static long column(double longitude, int overview) { return (long) Math.floor((longitude + 180) * perDegree(overview)); }
    private static long row(double latitude, int overview) { return (long) Math.floor((90 - latitude) * perDegree(overview)); }

    /** The most metres from a place that {@link #opens} says is water to the water beside its bridge. */
    public static final double FARTHEST = WIDEST + 2 * SEEK;

    /** Whether the land cover's pixel at a place, of an overview, is a bridge's with water under it, or a causeway's. */
    public boolean opens(double latitude, double longitude, int overview) {
        if (overview > LAST_OVERVIEW || Math.abs(latitude) >= MercatorGrid.MAX_LATITUDE) return false;
        longitude = wrap(longitude);
        // A pixel belongs to the map tile its middle lies in, so that each of its places gets one answer.
        long px = column(longitude, overview), py = row(latitude, overview);
        double n = 1 << RoadMap.ZOOM;
        int tx = (int) Math.floor(((px + 0.5) / perDegree(overview)) / 360 * n), ty = (int) Math.floor(RoadMap.row(90 - (py + 0.5) / perDegree(overview)) * n);
        return spans(tx, ty, overview).has(px, py);
    }

    /** Whether the map has homes at a place. */
    boolean homes(double latitude, double longitude) { return map.homes(latitude, longitude); }
    /** Whether {@link #opens} or {@link #homes} may be wrong at a place for a lacking tile of the map. */
    boolean unsure(double latitude, double longitude) { return map.unsure(latitude, longitude); }
    /** Notes that the ground at a place was made by what may be wrong somewhere else ({@link RoadMap#lacking}). */
    void leans(double latitude, double longitude) { map.leans(latitude, longitude); }

    /** Whether {@link #opens} may say yes for a place some pixels from this one. Quick, and where it says no none does. */
    public boolean mayOpen(double latitude, double longitude, int overview) { return mayOpen(latitude, longitude, latitude, longitude, overview); }

    /** Whether {@link #opens} may say yes for a place in a box, or some pixels from it. */
    public boolean mayOpen(double south, double west, double north, double east, int overview) {
        if (overview > LAST_OVERVIEW) return false;
        double per = perDegree(overview), room = Spans.SQUARE / per, n = 1 << RoadMap.ZOOM;
        north = Math.min(north + room, MercatorGrid.MAX_LATITUDE);
        south = Math.max(south - room, -MercatorGrid.MAX_LATITUDE);
        west -= room;
        east += room;
        for (int y = Math.max(0, (int) Math.floor(RoadMap.row(north) * n)); y <= Math.min(n - 1, Math.floor(RoadMap.row(south) * n)); y++)
            for (int x = (int) Math.floor((west + 180) / 360 * n); x <= (int) Math.floor((east + 180) / 360 * n); x++) {
                int turn = Math.floorDiv(x, (int) n) * 360;
                if (spans(Math.floorMod(x, (int) n), y, overview).near(column(west - turn, overview), row(north, overview), column(east - turn, overview), row(south, overview))) return true;
            }
        return false;
    }

    /** Works out the bridges in a box at the full detail, for an arrival there. */
    public void prefetch(double south, double west, double north, double east) {
        double n = 1 << RoadMap.ZOOM;
        for (int y = (int) Math.max(0, Math.floor(RoadMap.row(north) * n)); y <= Math.min(n - 1, Math.floor(RoadMap.row(south) * n)); y++)
            for (int x = (int) Math.floor((west + 180) / 360 * n); x <= (int) Math.floor((east + 180) / 360 * n); x++) spans(Math.floorMod(x, 1 << RoadMap.ZOOM), y, 0);
    }

    private static double wrap(double longitude) { return longitude - 360 * Math.floor((longitude + 180) / 360); }

    private Spans spans(int tx, int ty, int overview) {
        long key = (long) overview << 58 | (long) tx << 29 | ty;
        Recent last = recent.get();
        Spans spans = last.spans;
        if (last.key != key || stale(spans)) {
            synchronized (memory) { spans = memory.get(key); }
            if (spans == null || stale(spans)) spans = RotatingCache.singleFlight(making, key, () -> {
                synchronized (memory) {
                    Spans hit = memory.get(key);
                    if (hit != null && !stale(hit)) return hit;
                }
                int asOf = arrivals.getAsInt();
                Spans made;
                try { made = make(tx, ty, overview); }
                catch (RefusedDataException refused) {
                    if (Thread.currentThread().isInterrupted()) throw refused;
                    made = Spans.instead(asOf);
                }
                synchronized (memory) { memory.putAndTrim(key, made, KEPT); }
                return made;
            });
            last.key = key;
            last.spans = spans;
        }
        if (spans.asOf != Spans.LASTING) lacks.accept(spans.asOf);
        return spans;
    }

    private boolean stale(Spans spans) { return spans.asOf != Spans.LASTING && spans.asOf != arrivals.getAsInt(); }

    /** The pixels of an overview over a map tile, and where the decks of its bridges lie on them. */
    private static final class Grid {
        final int tx, ty, overview, width, height;
        final double per, metresEast, metresNorth = 2 * Math.PI * MercatorGrid.RADIUS / 360, pixel;
        final long left, top;
        /** The decks of all bridges, and of those alone that hold water back. */
        final BitSet decks, held;

        /** What is done at a step: its place in pixels, and one metre across the bridge. */
        interface Look { void at(double x, double y, double ax, double ay); }

        /** @param shut which of the lines are bridges that hold water back, or null where that is not known yet */
        Grid(List<RoadLines.Line> lines, BitSet shut, int tx, int ty, int overview) {
            this.tx = tx;
            this.ty = ty;
            this.overview = overview;
            double n = 1 << RoadMap.ZOOM, west = tx / n * 360 - 180, east = (tx + 1) / n * 360 - 180, north = latitude(ty / n), south = latitude((ty + 1) / n);
            per = perDegree(overview);
            // Room round the tile, as a deck beside one in it may lie in the next: the map repeats that far.
            metresEast = metresNorth * Math.cos(Math.toRadians((north + south) / 2));
            pixel = metresNorth / per;
            int around = (int) Math.ceil((WIDEST + 2 * SEEK) / metresEast * per) + 2;
            left = column(west, overview) - around;
            top = row(north, overview) - around;
            width = (int) (column(east, overview) + around - left) + 1;
            height = (int) (row(south, overview) + around - top) + 1;
            decks = new BitSet(width * height);
            held = new BitSet();
            for (int k = 0; k < lines.size(); k++) {
                RoadLines.Line line = lines.get(k);
                BitSet to = shut != null && shut.get(k) ? held : decks;
                if (line.bridge()) along(line, (x, y, ax, ay) -> {
                    double edge = line.half() + pixel / 2;
                    for (double d = -edge; d <= edge; d += pixel / 3) set(to, x + ax * d, y + ay * d, width, height);
                });
            }
        }

        /** Every half pixel along a line. */
        void along(RoadLines.Line line, Look look) {
            int[] p = line.points();
            double n = 1 << RoadMap.ZOOM;
            for (int i = 2; i < p.length; i += 2) {
                double x0 = ((tx + p[i - 2] / (double) RoadMap.EXTENT) / n * 360) * per - left, x1 = ((tx + p[i] / (double) RoadMap.EXTENT) / n * 360) * per - left;
                double y0 = (90 - latitude((ty + p[i - 1] / (double) RoadMap.EXTENT) / n)) * per - top, y1 = (90 - latitude((ty + p[i + 1] / (double) RoadMap.EXTENT) / n)) * per - top;
                double metres = Math.hypot((x1 - x0) / per * metresEast, (y1 - y0) / per * metresNorth);
                if (metres == 0) continue;
                // One metre across the road, in pixels.
                double ax = -(y1 - y0) / per * metresNorth / metres / metresEast * per, ay = (x1 - x0) / per * metresEast / metres / metresNorth * per;
                int count = (int) Math.ceil(2 * Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0)));
                for (int k = 0; k <= count; k++) look.at(x0 + (x1 - x0) * k / count, y0 + (y1 - y0) * k / count, ax, ay);
            }
        }

        double latitudeOf(double y) { return 90 - (top + y) / per; }
        double longitudeOf(double x) { return wrap((left + x) / per - 180); }

        boolean deck(double x, double y) { return on(decks, x, y); }
        /** Whether a place lies on a bridge that holds water back. */
        boolean held(double x, double y) { return on(held, x, y); }
        private boolean on(BitSet decks, double x, double y) {
            int i = (int) Math.floor(x), j = (int) Math.floor(y);
            return i >= 0 && j >= 0 && i < width && j < height && decks.get(j * width + i);
        }

        /** Metres from a step to one side to the edge of the last deck reached, each no farther than {@link #SEEK} from the one before. */
        double edge(double x, double y, double ax, double ay, double half) {
            double by = pixel / 3, last = half;
            for (double d = 0; d <= last + SEEK + pixel / 2 && d <= WIDEST; d += by) if (deck(x + ax * d, y + ay * d)) last = Math.max(last, d);
            return last;
        }
    }

    private Spans make(int tx, int ty, int overview) {
        RoadLines roads = map.at(tx, ty);
        Causeways.Fill fill = causeways.in(tx, ty);
        if (fill.leans()) map.leans(tx, ty);
        boolean any = roads.lines.stream().anyMatch(RoadLines.Line::bridge);
        if (fill.pixels().isEmpty() && !any) return Spans.NONE;
        BitSet shut = any ? shut(tx, ty, roads) : new BitSet();
        Grid grid = new Grid(roads.lines, shut, tx, ty, overview);
        BitSet water = new BitSet(grid.width * grid.height);
        if (any) {
            for (int k = 0; k < roads.lines.size(); k++) {
                RoadLines.Line line = roads.lines.get(k);
                if (line.bridge() && !shut.get(k)) grid.along(line, (x, y, ax, ay) -> across(grid, water, x, y, ax, ay, line.half()));
            }
        }
        fill(water, fill, grid.left, grid.top, grid.width, grid.height, overview);
        return water.isEmpty() ? Spans.NONE : Spans.of(grid.left, grid.top, grid.width, grid.height, water);
    }

    /** Adds the pixels of an overview whose land is mostly a causeway's, by the finest pixels in them: so near and far have the same. */
    private void fill(BitSet water, Causeways.Fill fill, long left, long top, int width, int height, int overview) {
        double per = WorldCoverSource.PIXELS_PER_DEGREE;
        for (int j = (int) Math.max(0, (fill.top() >> overview) - top); j < height && (top + j) << overview < fill.top() + fill.height(); j++)
            for (int i = (int) Math.max(0, (fill.left() >> overview) - left); i < width && (left + i) << overview < fill.left() + fill.width(); i++) {
                int gone = 0, land = 0;
                for (int k = 0; k < 1 << 2 * overview; k++) {
                    long x = (left + i << overview) + (k & (1 << overview) - 1), y = (top + j << overview) + (k >> overview);
                    if (fill.has(x, y)) gone++;
                    else if (overview > 0) {
                        int code = raw.code(90 - (y + 0.5) / per, wrap((x + 0.5) / per - 180), 0);
                        if (code != WATER && code != NO_DATA) land++;
                    }
                }
                if (gone > land) water.set(j * width + i);
            }
    }

    private static double latitude(double row) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * row)))); }

    private static void set(BitSet set, double x, double y, int width, int height) {
        int i = (int) Math.floor(x), j = (int) Math.floor(y);
        if (i >= 0 && j >= 0 && i < width && j < height) set.set(j * width + i);
    }

    /**
     * Looks across a step of a bridge, a third of a pixel at a time, and opens all that lies between water and water with a deck
     * on it, but for what the deck of a bridge that holds water back lies on, too.
     */
    private void across(Grid grid, BitSet water, double x, double y, double ax, double ay, double half) {
        double by = grid.pixel / 3, room = SEEK + grid.pixel / 2;
        int first = -(int) ((Math.min(WIDEST, grid.edge(x, y, -ax, -ay, half) + room)) / by), last = (int) (Math.min(WIDEST, grid.edge(x, y, ax, ay, half) + room) / by), wet = Integer.MIN_VALUE;
        boolean deck = false, held = false;
        for (int k = first; k <= last; k++) {
            double px = x + ax * k * by, py = y + ay * k * by;
            int i = (int) Math.floor(px), j = (int) Math.floor(py);
            if (i < 0 || j < 0 || i >= grid.width || j >= grid.height) continue;
            int code = raw.code(grid.latitudeOf(j + 0.5), grid.longitudeOf(i + 0.5), grid.overview);
            if (code != WATER && code != NO_DATA) {
                deck |= grid.deck(px, py);
                held |= grid.held(px, py);
                continue;
            }
            // An island beside a bridge is none of it.
            if (wet != Integer.MIN_VALUE && deck && !held) for (double d = (wet + 1) * by; d < k * by; d += by) set(water, x + ax * d, y + ay * d, grid.width, grid.height);
            wet = k;
            deck = held = false;
        }
    }

    /** Which lines of a map tile are bridges that hold water back: the same for every overview. */
    private BitSet shut(int tx, int ty, RoadLines roads) {
        long key = (long) tx << 32 | ty;
        synchronized (shut) {
            BitSet hit = shut.get(key);
            if (hit != null) return hit;
        }
        BitSet made = new BitSet();
        Grid grid = new Grid(roads.lines, null, tx, ty, DAM_OVERVIEW);
        for (int k = 0; k < roads.lines.size(); k++) {
            if (!roads.lines.get(k).bridge()) continue;
            RoadMap.Leaning reads = map.new Leaning();
            if (holds(grid, roads.lines.get(k), reads) || reads.lacks) made.set(k);
            if (reads.lacks) map.leans(tx, ty);
        }
        synchronized (shut) { shut.putAndTrim(key, made, KEPT); }
        return made;
    }

    /**
     * Whether a bridge holds water back. Along most of it the water stands higher on one side than anything near on the other,
     * where that may be too narrow for the land cover to show; or the sea lies on one side and a lake on the other, as at the
     * sluices of the Afsluitdijk, whose levels hardly differ, or two lakes do. Where the map names the water on one side alone, a
     * lock's canal on the other may end at a lake: then what lies a little beyond counts. Where it names one water on both sides the
     * heights say nothing: over a city's bay the surveys have the deck itself, or what is built beside it.
     */
    private boolean holds(Grid grid, RoadLines.Line line, RoadMap.Leaning reads) {
        List<double[]> steps = new ArrayList<>();
        grid.along(line, (x, y, ax, ay) -> steps.add(new double[] {x, y, ax, ay}));
        int wet = 0, higher = 0, lower = 0, named = 0, parted = 0, every = Math.max(1, steps.size() / LOOKS);
        double[] a = new double[2], b = new double[2];
        for (int k = every / 2; k < steps.size(); k += every) {
            double[] s = steps.get(k);
            double left = grid.edge(s[0], s[1], -s[2], -s[3], line.half()), right = grid.edge(s[0], s[1], s[2], s[3], line.half());
            levels(grid, s, left, -1, a);
            levels(grid, s, right, 1, b);
            if (Double.isNaN(a[0]) && Double.isNaN(b[0])) continue;
            wet++;
            long one = body(grid, s, left, -1, reads), other = body(grid, s, right, 1, reads);
            if (one == 0 || one != other) {
                if (a[0] - b[1] > DAM) higher++;
                else if (b[0] - a[1] > DAM) lower++;
            }
            if (one == 0 && other == 0) continue;
            if (one == 0) one = beyond(grid, s, left, -1, reads);
            else if (other == 0) other = beyond(grid, s, right, 1, reads);
            named++;
            if (one != 0 && other != 0 && one != other) parted++;
        }
        return 2 * Math.max(higher, lower) > wet || 2 * parted > named;
    }

    /** The lowest water past a deck's edge on one side, NaN for none, and the lowest of all there. */
    private void levels(Grid grid, double[] step, double edge, int way, double[] out) {
        double water = Double.POSITIVE_INFINITY, all = Double.POSITIVE_INFINITY;
        for (double d = edge + 5; d <= edge + LEVEL_SEEK; d += 10) {
            double x = step[0] + step[2] * d * way, y = step[1] + step[3] * d * way, metres = metres(grid.latitudeOf(y), grid.longitudeOf(x));
            all = Math.min(all, metres);
            if (wet(grid, x, y)) water = Math.min(water, metres);
        }
        out[0] = water == Double.POSITIVE_INFINITY ? Double.NaN : water;
        out[1] = all;
    }

    private boolean wet(Grid grid, double x, double y) {
        int code = raw.code(grid.latitudeOf(Math.floor(y) + 0.5), grid.longitudeOf(Math.floor(x) + 0.5), grid.overview);
        return code == WATER || code == NO_DATA;
    }

    private double metres(double latitude, double longitude) {
        int size = TerrariumTileSource.TILE_SIZE;
        long side = (long) size << LEVEL_ZOOM;
        long gx = Math.floorMod((long) Math.floor((longitude + 180) / 360 * side), side), gy = Math.clamp((long) Math.floor(RoadMap.row(latitude) * side), 0, side - 1);
        return tiles.tile(LEVEL_ZOOM, (int) (gx / size), (int) (gy / size))[(int) (gy % size) * size + (int) (gx % size)];
    }

    /** The sea or the lake that the water on one side of a step belongs to, over the water as far as {@link #WATERS}; 0 for none. */
    private long body(Grid grid, double[] step, double edge, int way, RoadMap.Leaning reads) {
        boolean out = false;
        for (double d = edge + 5; d <= edge + WATERS; d += 20) {
            double x = step[0] + step[2] * d * way, y = step[1] + step[3] * d * way;
            if (!wet(grid, x, y)) {
                if (out || d > edge + SEEK + grid.pixel) return 0;
                continue;
            }
            out = true;
            long body = map.water(grid.latitudeOf(y), grid.longitudeOf(x), reads);
            if (body != 0) return body;
        }
        return 0;
    }

    /** The sea or the nearest large lake past a bridge on one side, whatever lies between; 0 for none. */
    private long beyond(Grid grid, double[] step, double edge, int way, RoadMap.Leaning reads) {
        for (double d = edge + 5; d <= edge + BEYOND; d += 20) for (int k = 0; k <= 4; k++) {
            // Straight on, then to both sides of that.
            double turn = (k + 1) / 2 * (k % 2 == 0 ? 25 : -25), sin = Math.sin(Math.toRadians(turn)), cos = Math.cos(Math.toRadians(turn));
            // Metres east and south across the bridge, turned.
            double east = step[2] / grid.per * grid.metresEast * way, south = step[3] / grid.per * grid.metresNorth * way;
            double x = step[0] + (east * cos - south * sin) * d / grid.metresEast * grid.per, y = step[1] + (east * sin + south * cos) * d / grid.metresNorth * grid.per;
            long body = map.large(grid.latitudeOf(y), grid.longitudeOf(x), reads);
            if (body != 0) return body;
        }
        return 0;
    }
}
