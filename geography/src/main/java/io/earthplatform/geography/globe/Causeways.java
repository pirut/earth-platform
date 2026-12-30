package io.earthplatform.geography.globe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The strips of fill that carry a road or a railway through water, as the NASA Causeway, for worlds without roads: which of the
 * land cover's pixels they are. {@link BridgeWater} has water there.
 *
 * <p>A strip counts where, across a mapped road, no more than {@link #WIDEST} metres of land lie between open water on both
 * sides, and where that is the same water. The map says so: it names the sea, and gives each lake a number, so a dyke
 * between the sea and a lake or between two lakes is none, nor is a dam with a river below it. Rivers are left out, as a barrage
 * may have the same river on both sides. Then the water must stand as high on both sides ({@link #LEVELS}), and the strip be
 * low ({@link #HIGHEST}): a tall one was built to hold water back, whatever the map says. Land that is mostly trees, mangrove,
 * marsh or sand is a key, a spit or a beach and stays, and so does all that is wider. In doubt the land stays.
 *
 * <p>The answer for a map tile hangs on that tile, the land cover's finest pixels and the elevation, whoever asks and when.
 */
final class Causeways {
    /** Whether they stay. */
    static final boolean KEEP = false;

    /** Metres from water to water: Florida's are 40 to 110 wide, its keys and barrier islands mostly 150 and more. */
    static final double WIDEST = 130;
    /** Metres that a few steps of a strip may be wide where most round them are no wider than {@link #WIDEST}: a car park or a boat ramp. */
    static final double BULGE = 200;
    /** Metres of water past the strip on each side. */
    static final double OPEN = 60;
    /** Metres by which a lake may differ on the two sides; the halves of the Great Salt Lake differ by one. */
    static final double LEVELS = 0.5;
    /** Metres over the water of most of a strip: causeways stand 2 to 3 over it, sea dykes and the Great Salt Lake's railway 6 and more. */
    static final double HIGHEST = 4.5;
    /** Share of the land across a strip and near it along the road that may be natural. */
    static final double NATURAL = 0.5;
    /** Share of a road's steps near by that must be such a strip, and the least number of steps in one. */
    private static final double AGREE = 0.6;
    private static final int FEWEST = 12;
    /** Steps of road between the sea and a lake from which there is a dyke: 200 metres. */
    private static final int DYKE_STEPS = 40;

    private static final int WATER = WorldCoverSource.WATER, NO_DATA = WorldCoverSource.NO_DATA;
    private static final double STEP = 5, METRES = 2 * Math.PI * MercatorGrid.RADIUS / 360;
    /** Metres of the squares the steps are gathered in, and the overview strips are first looked for in. */
    private static final double SQUARE = 100;
    private static final int COARSE = 2;
    private static final int LEVEL_ZOOM = 13;

    /**
     * The pixels of a map tile's strips; most tiles have none.
     *
     * @param dyke whether a road runs along a strip between the sea and a lake in the tile: a bridge there may be a sluice's
     */
    record Fill(BitSet pixels, long left, long top, int width, int height, boolean dyke) {
        static final Fill NONE = new Fill(new BitSet(), 0, 0, 0, 0, false), DYKE = new Fill(new BitSet(), 0, 0, 0, 0, true);

        boolean has(long px, long py) {
            long i = px - left, j = py - top;
            return i >= 0 && j >= 0 && i < width && j < height && pixels.get((int) (j * width + i));
        }
    }

    private static final class Step {
        double latitude, longitude, east, north, left, right;
        /** Whether it is as wide as {@link #BULGE} lets it be; whether the sea is on one side and a lake on the other. */
        boolean bulge, unlike;
        boolean bridge, strip;
        long body;
        int natural, land;
        long square;
    }

    private final BridgeWater.Cover cover;
    private final RoadMap map;
    private final GlobalElevation.Tiles tiles;
    private final LruMap<Long, Fill> memory = new LruMap<>(64);
    private final ConcurrentHashMap<Long, CompletableFuture<Fill>> making = new ConcurrentHashMap<>();
    private static final int KEPT = 256;

    Causeways(BridgeWater.Cover cover, RoadMap map, GlobalElevation.Tiles tiles) {
        this.cover = cover;
        this.map = map;
        this.tiles = tiles;
    }

    /** The strips in a tile of the {@link RoadMap}, and a little way round it. */
    Fill in(int tx, int ty) {
        if (KEEP) return Fill.NONE;
        long key = (long) tx << 32 | ty;
        synchronized (memory) {
            Fill hit = memory.get(key);
            if (hit != null) return hit;
        }
        return RotatingCache.singleFlight(making, key, () -> {
            synchronized (memory) {
                Fill hit = memory.get(key);
                if (hit != null) return hit;
            }
            Fill made = make(tx, ty);
            synchronized (memory) { memory.putAndTrim(key, made, KEPT); }
            return made;
        });
    }

    private Fill make(int tx, int ty) {
        RoadLines map = this.map.at(tx, ty);
        if (map.waters.isEmpty()) return Fill.NONE;
        List<Step> steps = new ArrayList<>();
        double n = 1 << RoadMap.ZOOM;
        for (RoadLines.Line line : map.lines) {
            if (!line.graded()) continue;
            int[] p = line.points();
            for (int i = 2; i < p.length; i += 2) {
                double lat0 = latitude((ty + p[i - 1] / (double) RoadMap.EXTENT) / n), lat1 = latitude((ty + p[i + 1] / (double) RoadMap.EXTENT) / n);
                double lon0 = (tx + p[i - 2] / (double) RoadMap.EXTENT) / n * 360 - 180, lon1 = (tx + p[i] / (double) RoadMap.EXTENT) / n * 360 - 180;
                double shrink = Math.cos(Math.toRadians(lat0)), east = (lon1 - lon0) * METRES * shrink, north = (lat1 - lat0) * METRES, length = Math.hypot(east, north);
                if (length == 0) continue;
                int count = (int) Math.ceil(length / STEP);
                boolean near = false;
                for (int k = 0; k < count; k++) {
                    double t = (k + 0.5) / count;
                    Step s = new Step();
                    s.latitude = lat0 + (lat1 - lat0) * t;
                    s.longitude = lon0 + (lon1 - lon0) * t;
                    s.east = east / length;
                    s.north = north / length;
                    s.bridge = line.bridge();
                    // Most roads are nowhere near water on both sides, which the coarse pixels tell, every 40 m.
                    if (k % 8 == 0) near = coarse(s, 1) && coarse(s, -1);
                    s.strip = near;
                    steps.add(s);
                }
            }
        }
        if (steps.stream().noneMatch(s -> s.strip)) return Fill.NONE;
        Map<Long, int[]> squares = new HashMap<>();
        int unlike = 0;
        for (Step s : steps) {
            if (s.strip) {
                s.strip = across(s, map, tx, ty);
                if (s.unlike && !s.bridge) unlike++;
            }
            s.square = square(s);
            int[] sums = squares.computeIfAbsent(s.square, k -> new int[4]);
            if (!s.bridge) {
                sums[0]++;
                if (s.strip && !s.bulge) sums[1]++;
            }
            if (s.strip) {
                sums[2] += s.land;
                sums[3] += s.natural;
            }
        }
        for (Step s : steps) if (s.strip) {
            int all = 0, strip = 0, land = 0, natural = 0;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                int[] sums = squares.get(beside(s.square, i, j));
                if (sums == null) continue;
                all += sums[0];
                strip += sums[1];
                land += sums[2];
                natural += sums[3];
            }
            // A bridge is a strip only where it leaves one: its own land there is the head of the fill.
            s.strip = strip >= AGREE * all && strip > 0 && natural <= NATURAL * land;
        }
        return low(steps, unlike >= DYKE_STEPS);
    }

    /** Whether the coarse pixels have water to one side of a road no farther off than across a strip. */
    private boolean coarse(Step s, int way) {
        for (double d = 0; d <= BULGE; d += 20) if (wet(s, d * way, COARSE)) return true;
        return false;
    }

    private boolean wet(Step s, double d, int overview) {
        int code = code(s, d, overview);
        return code == WATER || code == NO_DATA;
    }

    /** The land cover some metres to the left of a road. */
    private int code(Step s, double d, int overview) { return cover.code(north(s, d), east(s, d), overview); }
    private static double north(Step s, double d) { return s.latitude + s.east * d / METRES; }
    private static double east(Step s, double d) {
        double longitude = s.longitude - s.north * d / METRES / Math.cos(Math.toRadians(s.latitude));
        return longitude - 360 * Math.floor((longitude + 180) / 360);
    }

    /** Measures a strip across a road: whether there is one, between the same water on both sides. */
    private boolean across(Step s, RoadLines map, int tx, int ty) {
        s.left = shore(s, 1);
        s.right = shore(s, -1);
        if (!(s.left + s.right <= BULGE)) return false;
        s.bulge = s.left + s.right > WIDEST;
        long body = s.body = body(s, s.left + OPEN * 0.75, map, tx, ty), other = body(s, -s.right - OPEN * 0.75, map, tx, ty);
        s.unlike = body != 0 && other != 0 && body != other && (body == RoadLines.SEA || other == RoadLines.SEA);
        if (body == 0 || body != other) return false;
        for (double d = -s.right; d < s.left; d += STEP) {
            int code = code(s, d, 0);
            if (code == WATER || code == NO_DATA) continue;
            s.land++;
            if (code == WorldCoverSource.TREE_COVER || code == WorldCoverSource.BARE || code == WorldCoverSource.WETLAND || code == WorldCoverSource.MANGROVES) s.natural++;
        }
        return true;
    }

    /** Metres from a road to where {@link #OPEN} metres of water begin on one side; NaN where they do not. */
    private double shore(Step s, int way) {
        double from = 0;
        for (double d = 0; d <= BULGE + OPEN; d += STEP) {
            if (!wet(s, d * way, 0)) from = d + STEP;
            else if (d - from >= OPEN) return from;
            if (from > BULGE) break;
        }
        return Double.NaN;
    }

    private static long body(Step s, double d, RoadLines map, int tx, int ty) {
        double n = 1 << RoadMap.ZOOM;
        double x = (s.longitude - s.north * d / METRES / Math.cos(Math.toRadians(s.latitude)) + 180) / 360 * n - tx;
        return map.water(x * RoadMap.EXTENT, (RoadMap.row(north(s, d)) * n - ty) * RoadMap.EXTENT);
    }

    /** The pixels of those strips that are long, low and have water as high on both sides: each judged as a whole, as it climbs towards its bridges. */
    private Fill low(List<Step> steps, boolean dyke) {
        Map<Long, List<Step>> squares = new HashMap<>();
        for (Step s : steps) if (s.strip) squares.computeIfAbsent(s.square, k -> new ArrayList<>()).add(s);
        List<Step> kept = new ArrayList<>();
        List<Long> order = new ArrayList<>(squares.keySet());
        order.sort(null);
        for (long first : order) {
            if (!squares.containsKey(first)) continue;
            List<Step> strip = new ArrayList<>();
            List<Long> open = new ArrayList<>(List.of(first));
            while (!open.isEmpty()) {
                long at = open.removeLast();
                List<Step> here = squares.remove(at);
                if (here == null) continue;
                strip.addAll(here);
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) open.add(beside(at, i, j));
            }
            if (strip.size() < FEWEST) continue;
            // Some forty places along it tell.
            int every = Math.max(1, strip.size() / 40), count = 0;
            double[] over = new double[strip.size() / every + 1], apart = new double[over.length];
            for (int k = every / 2; k < strip.size(); k += every) {
                Step s = strip.get(k);
                if (s.bridge) continue;
                double a = metres(s, s.left + OPEN * 0.75), b = metres(s, -s.right - OPEN * 0.75), top = Double.NEGATIVE_INFINITY;
                for (double d = -s.right; d <= s.left; d += 10) top = Math.max(top, metres(s, d));
                // The surveys have the sea's floor in places, and it is one water anyway.
                over[count] = top - (s.body == RoadLines.SEA ? 0 : Math.min(a, b));
                apart[count++] = s.body == RoadLines.SEA ? 0 : Math.abs(a - b);
            }
            if (count == 0) continue;
            Arrays.sort(over, 0, count);
            Arrays.sort(apart, 0, count);
            if (over[count / 2] <= HIGHEST && apart[count / 2] <= LEVELS) kept.addAll(strip);
        }
        Fill none = dyke ? Fill.DYKE : Fill.NONE;
        if (kept.isEmpty()) return none;
        List<long[]> pixels = new ArrayList<>();
        long left = Long.MAX_VALUE, top = Long.MAX_VALUE, right = Long.MIN_VALUE, bottom = Long.MIN_VALUE;
        for (Step s : kept) for (double d = -s.right; d <= s.left; d += 3) {
            if (wet(s, d, 0)) continue;
            long x = (long) Math.floor((east(s, d) + 180) * WorldCoverSource.PIXELS_PER_DEGREE), y = (long) Math.floor((90 - north(s, d)) * WorldCoverSource.PIXELS_PER_DEGREE);
            pixels.add(new long[] {x, y});
            left = Math.min(left, x);
            right = Math.max(right, x);
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
        }
        // No tile of the map reaches across the 180th meridian.
        if (pixels.isEmpty() || right - left > WorldCoverSource.PIXELS_PER_DEGREE) return none;
        int width = (int) (right - left + 1), height = (int) (bottom - top + 1);
        BitSet set = new BitSet(width * height);
        for (long[] p : pixels) set.set((int) ((p[1] - top) * width + p[0] - left));
        return new Fill(set, left, top, width, height, dyke);
    }

    private double metres(Step s, double d) {
        int size = TerrariumTileSource.TILE_SIZE;
        long side = (long) size << LEVEL_ZOOM;
        long x = Math.clamp((long) Math.floor((east(s, d) + 180) / 360 * side), 0, side - 1), y = Math.clamp((long) Math.floor(RoadMap.row(north(s, d)) * side), 0, side - 1);
        return tiles.tile(LEVEL_ZOOM, (int) (x / size), (int) (y / size))[(int) (y % size) * size + (int) (x % size)];
    }

    /** The square of {@link #SQUARE} metres a step lies in; one of a row's metres to a degree, so that its neighbours are where they seem. */
    private static long square(Step s) {
        long j = (long) Math.floor(s.latitude * METRES / SQUARE);
        return j << 32 | ((long) Math.floor(s.longitude * METRES * Math.cos(Math.toRadians(Math.rint(s.latitude))) / SQUARE) & 0xFFFFFFFFL);
    }
    private static long beside(long square, int i, int j) { return ((square >> 32) + j) << 32 | ((int) square + i) & 0xFFFFFFFFL; }

    private static double latitude(double row) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * row)))); }
}
