package io.earthplatform.geography.globe;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The water under mapped bridges, and in place of {@link Causeways}, for worlds without roads. The satellites saw the deck, so
 * the land cover has a bridge as built-up land from bank to bank.
 *
 * <p>Across each step of a mapped bridge the land cover is looked at to both sides, past every deck beside it. Where the first
 * thing past them is water on both, all between the two is water. Over a bank, and over land, nothing changes. Nor does a dam or
 * a barrage whose road the map has as a bridge: its water stands higher on one side ({@link #DAM}). The answer hangs only on the
 * land cover's own pixels, the elevation and the map, so near cubes and far terrain agree. It says where there is water, not how
 * high: rivers and lakes are measured on the land cover as it is, so none of them changes its level for a bridge taken away.
 */
public final class BridgeWater {
    /** Coarsest overview changed: a bridge is lost in wider pixels, and the map would be read over the whole far view. */
    static final int LAST_OVERVIEW = 2;
    private static final int WATER = WorldCoverSource.WATER, NO_DATA = WorldCoverSource.NO_DATA;
    /** Metres past a deck's edge within which its water begins: the satellites' pixels and the map's lines are a few metres off. */
    private static final double SEEK = 25;
    /** Metres across all of a bridge's decks together. */
    private static final double WIDEST = 160;

    /** Metres by which the water lies higher on one side of most of a dam's length; the surveys have a river's own level to within less. */
    static final double DAM = 3;
    /** Metres to each side within which the map's sea and lakes are looked for, past the canals to a sluice. */
    private static final double WATERS = 400;
    /** Metres past the water's edge that its level is read, clear of a deck and its shadow in the pixels of {@link #LEVEL_ZOOM}. */
    private static final double CLEAR = 45;
    private static final int LEVEL_ZOOM = 12;

    private final Cover raw;
    private final GlobalElevation.Tiles tiles;
    private final RoadMap map;
    private final Causeways causeways;
    private final LruMap<Long, Spans> memory = new LruMap<>(64);
    private static final int KEPT = 96;
    private final ConcurrentHashMap<Long, CompletableFuture<Spans>> making = new ConcurrentHashMap<>();
    private final ThreadLocal<Recent> recent = ThreadLocal.withInitial(Recent::new);

    private static final class Recent { long key = -1; Spans spans; }

    /** The pixels of one map tile's bridges that are water, from the pixel {@code (left, top)} of the globe at the overview; null for none. */
    private record Spans(long left, long top, int width, int height, BitSet water, BitSet squares) {
        static final Spans NONE = new Spans(0, 0, 0, 0, null, null);
        /** Pixels across a square of {@link #squares}, of which those are set that have water or lie beside one that has. */
        private static final int SQUARE = 8;

        static Spans of(long left, long top, int width, int height, BitSet water) {
            int across = width / SQUARE + 1;
            BitSet squares = new BitSet();
            for (int at = water.nextSetBit(0); at >= 0; at = water.nextSetBit(at + 1)) {
                int i = at % width / SQUARE, j = at / width / SQUARE;
                for (int b = Math.max(0, j - 1); b <= j + 1; b++) for (int a = Math.max(0, i - 1); a <= Math.min(across - 1, i + 1); a++) squares.set(b * across + a);
            }
            return new Spans(left, top, width, height, water, squares);
        }

        boolean near(long px, long py) {
            long i = px - left, j = py - top;
            return water != null && i >= 0 && j >= 0 && i < width && j < height && squares.get((int) (j / SQUARE * (width / SQUARE + 1) + i / SQUARE));
        }

        boolean has(long px, long py) {
            long i = px - left, j = py - top;
            return water != null && i >= 0 && j >= 0 && i < width && j < height && water.get((int) (j * width + i));
        }
    }

    /** What the land cover has at a place, at an overview. */
    interface Cover { int code(double latitude, double longitude, int overview); }

    /** @param tiles the elevation as it is, which tells a dam with a road over its gates from a bridge */
    public BridgeWater(WorldCoverSource cover, RoadMap map, GlobalElevation.Tiles tiles) { this(cover::code, map, tiles); }

    BridgeWater(Cover raw, RoadMap map, GlobalElevation.Tiles tiles) {
        this.raw = raw;
        this.map = map;
        causeways = new Causeways(raw, map, tiles);
        this.tiles = tiles;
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

    /** Whether {@link #opens} may say yes for a place some pixels from this one. Quick, and where it says no none does. */
    public boolean mayOpen(double latitude, double longitude, int overview) {
        if (overview > LAST_OVERVIEW || Math.abs(latitude) >= MercatorGrid.MAX_LATITUDE) return false;
        longitude = wrap(longitude);
        double n = 1 << RoadMap.ZOOM, x = (longitude + 180) / 360 * n, y = RoadMap.row(latitude) * n;
        int tx = (int) Math.floor(x), ty = (int) Math.floor(y);
        // By the edge of a tile the place may be the next one's.
        return Math.abs(x - tx - 0.5) > 0.5 - EDGE || Math.abs(y - ty - 0.5) > 0.5 - EDGE
                || spans(tx, ty, overview).near(column(longitude, overview), row(latitude, overview));
    }
    /** The part of a map tile along its edges: over 40 metres up to 77 degrees north, and more farther south. */
    private static final double EDGE = 0.02;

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
        if (last.key == key) return last.spans;
        Spans spans;
        synchronized (memory) { spans = memory.get(key); }
        if (spans == null) spans = RotatingCache.singleFlight(making, key, () -> {
            synchronized (memory) {
                Spans hit = memory.get(key);
                if (hit != null) return hit;
            }
            Spans made = make(tx, ty, overview);
            synchronized (memory) { memory.putAndTrim(key, made, KEPT); }
            return made;
        });
        last.key = key;
        last.spans = spans;
        return spans;
    }

    private Spans make(int tx, int ty, int overview) {
        RoadLines roads = map.at(tx, ty);
        List<RoadLines.Line> lines = roads.lines;
        Causeways.Fill fill = causeways.in(tx, ty);
        if (fill == Causeways.Fill.NONE && lines.stream().noneMatch(RoadLines.Line::bridge)) return Spans.NONE;
        double n = 1 << RoadMap.ZOOM, per = perDegree(overview);
        double west = tx / n * 360 - 180, east = (tx + 1) / n * 360 - 180, north = latitude(ty / n), south = latitude((ty + 1) / n);
        // Room round the tile, as a deck beside one in it may lie in the next: the map repeats that far.
        double metresNorth = 2 * Math.PI * MercatorGrid.RADIUS / 360, metresEast = metresNorth * Math.cos(Math.toRadians((north + south) / 2));
        double pixel = metresNorth / per;
        int around = (int) Math.ceil((WIDEST + 2 * SEEK) / metresEast * per) + 2;
        long left = column(west, overview) - around, top = row(north, overview) - around;
        int width = (int) (column(east, overview) + around - left) + 1, height = (int) (row(south, overview) + around - top) + 1;
        BitSet decks = new BitSet(width * height), water = new BitSet(width * height);
        List<double[]> steps = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) for (RoadLines.Line line : lines) {
            if (!line.bridge()) continue;
            if (pass == 1) steps.clear();
            int[] p = line.points();
            for (int i = 2; i < p.length; i += 2) {
                double x0 = ((tx + p[i - 2] / (double) RoadMap.EXTENT) / n * 360) * per - left, x1 = ((tx + p[i] / (double) RoadMap.EXTENT) / n * 360) * per - left;
                double y0 = (90 - latitude((ty + p[i - 1] / (double) RoadMap.EXTENT) / n)) * per - top, y1 = (90 - latitude((ty + p[i + 1] / (double) RoadMap.EXTENT) / n)) * per - top;
                double metres = Math.hypot((x1 - x0) / per * metresEast, (y1 - y0) / per * metresNorth);
                if (metres == 0) continue;
                // One metre across the road, in pixels.
                double ax = -(y1 - y0) / per * metresNorth / metres / metresEast * per, ay = (x1 - x0) / per * metresEast / metres / metresNorth * per;
                int n1 = (int) Math.ceil(2 * Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0)));
                for (int k = 0; k <= n1; k++) {
                    double x = x0 + (x1 - x0) * k / n1, y = y0 + (y1 - y0) * k / n1;
                    double edge = line.half() + pixel / 2;
                    if (pass == 0) {
                        for (double d = -edge; d <= edge; d += pixel / 3) set(decks, x + ax * d, y + ay * d, width, height);
                        continue;
                    }
                    across(decks, steps, x, y, ax, ay, line.half(), pixel, left, top, width, height, overview);
                }
            }
            if (steps.isEmpty() || sluice(steps, fill, roads, tx, ty, left, top, per) || dam(steps, left, top, per, overview)) continue;
            for (double[] s : steps) for (double d = s[4]; d < s[5]; d += pixel / 3) set(water, s[0] + s[2] * d, s[1] + s[3] * d, width, height);
        }
        fill(water, fill, left, top, width, height, overview);
        return water.isEmpty() ? Spans.NONE : Spans.of(left, top, width, height, water);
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

    /** Looks across a step of a bridge, a third of a pixel at a time, for all that lies between water and water: the step, a metre across it, and from where to where. */
    private void across(BitSet decks, List<double[]> steps, double x, double y, double ax, double ay, double half, double pixel, long left, long top, int width, int height, int overview) {
        double by = pixel / 3;
        int first = -end(decks, x, y, -ax, -ay, half, pixel, width, height), last = end(decks, x, y, ax, ay, half, pixel, width, height), wet = Integer.MIN_VALUE;
        double per = perDegree(overview);
        for (int k = first; k <= last; k++) {
            int i = (int) Math.floor(x + ax * k * by), j = (int) Math.floor(y + ay * k * by);
            if (i < 0 || j < 0 || i >= width || j >= height) continue;
            int code = raw.code(90 - (top + j + 0.5) / per, (left + i + 0.5) / per - 180, overview);
            if (code != WATER && code != NO_DATA) continue;
            if (wet != Integer.MIN_VALUE && k > wet + 1) steps.add(new double[] {x, y, ax, ay, (wet + 1) * by, k * by});
            wet = k;
        }
    }

    /**
     * Whether a bridge near a dyke that parts the sea from a lake has the sea on one side alone: the sluices and locks of the
     * Afsluitdijk, whose levels hardly differ.
     */
    private static boolean sluice(List<double[]> steps, Causeways.Fill fill, RoadLines roads, int tx, int ty, long left, long top, double per) {
        if (!fill.dyke()) return false;
        int seen = 0, parted = 0, every = Math.max(1, steps.size() / 20);
        for (int k = every / 2; k < steps.size(); k += every) {
            double[] s = steps.get(k);
            long one = 0, other = 0;
            for (double d = CLEAR; d <= WATERS && one == 0; d += CLEAR) one = body(s, s[4] - d, roads, tx, ty, left, top, per);
            for (double d = CLEAR; d <= WATERS && other == 0; d += CLEAR) other = body(s, s[5] + d, roads, tx, ty, left, top, per);
            if (one == 0 && other == 0) continue;
            seen++;
            if (one != other && (one == RoadLines.SEA || other == RoadLines.SEA)) parted++;
        }
        return 2 * parted > seen;
    }

    /** Whether most of a bridge's steps with water to read on both sides have it higher on one. */
    private boolean dam(List<double[]> steps, long left, long top, double per, int overview) {
        int seen = 0, higher = 0, lower = 0, every = Math.max(1, steps.size() / 40);
        for (int k = every / 2; k < steps.size(); k += every) {
            double[] s = steps.get(k);
            double a = level(s, s[4], -1, left, top, per, overview), b = level(s, s[5], 1, left, top, per, overview);
            if (Double.isNaN(a) || Double.isNaN(b)) continue;
            seen++;
            if (a - b > DAM) higher++;
            else if (b - a > DAM) lower++;
        }
        return 2 * Math.max(higher, lower) > seen;
    }

    /** The sea or the lake that the map has some metres across a step, or 0. */
    private static long body(double[] step, double d, RoadLines roads, int tx, int ty, long left, long top, double per) {
        double n = 1 << RoadMap.ZOOM, longitude = (left + step[0] + step[2] * d) / per - 180, latitude = 90 - (top + step[1] + step[3] * d) / per;
        return roads.water(((longitude + 180) / 360 * n - tx) * RoadMap.EXTENT, (RoadMap.row(latitude) * n - ty) * RoadMap.EXTENT);
    }

    /** The water's level to one side of a step, past the place {@code d} where it begins; NaN where there is hardly any and the bank would be read. */
    private double level(double[] step, double d, int way, long left, long top, double per, int overview) {
        for (double clear = CLEAR; clear > CLEAR / 2; clear -= 10) {
            double x = left + step[0] + step[2] * (d + way * clear), y = top + step[1] + step[3] * (d + way * clear);
            int code = raw.code(90 - (Math.floor(y) + 0.5) / per, wrap((Math.floor(x) + 0.5) / per - 180), overview);
            if (code != WATER && code != NO_DATA) continue;
            double longitude = wrap(x / per - 180), latitude = 90 - y / per;
            int size = TerrariumTileSource.TILE_SIZE;
            long side = (long) size << LEVEL_ZOOM;
            long gx = Math.floorMod((long) Math.floor((longitude + 180) / 360 * side), side), gy = Math.clamp((long) Math.floor(RoadMap.row(latitude) * side), 0, side - 1);
            return tiles.tile(LEVEL_ZOOM, (int) (gx / size), (int) (gy / size))[(int) (gy % size) * size + (int) (gx % size)];
        }
        return Double.NaN;
    }

    /** Thirds of a pixel to one side of a bridge that are looked at: {@link #SEEK} past its edge and that of every deck reached so. */
    private static int end(BitSet decks, double x, double y, double ax, double ay, double half, double pixel, int width, int height) {
        double by = pixel / 3, seek = half + SEEK + pixel / 2;
        int k = 0;
        for (; k * by <= seek && k * by <= WIDEST; k++) {
            int i = (int) Math.floor(x + ax * k * by), j = (int) Math.floor(y + ay * k * by);
            if (i >= 0 && j >= 0 && i < width && j < height && decks.get(j * width + i)) seek = Math.max(seek, k * by + SEEK + pixel / 2);
        }
        return k - 1;
    }
}
