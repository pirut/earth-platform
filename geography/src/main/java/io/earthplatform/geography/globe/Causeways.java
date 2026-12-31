package io.earthplatform.geography.globe;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The strips of fill that carry a road or a railway through water, as the NASA Causeway, for worlds without roads: which of the
 * land cover's pixels they are. {@link BridgeWater} has water there.
 *
 * <p>First the candidates: where, across a mapped road, no more than {@link #WIDEST} metres of land lie between open water on
 * both sides, and that is the same water. The map says so: it names the sea, and gives each lake a number, so a dyke
 * between the sea and a lake or between two lakes is none, nor is a dam with a river below it. Rivers are left out, as a barrage
 * may have the same river on both sides. Barrier islands, spits and tombolos with a road along them look just the same.
 *
 * <p>So land goes only on evidence that it is fill, all of it, for a strip as a whole and in doubt it stays:
 * <ul>
 * <li>it runs on in line into a mapped bridge over the same water ({@link #MEETS}), as fill is laid from bridge to bridge;
 * <li>the road takes up much of it: at least {@link #BUILT} of its land is built-up in the land cover, where roads are, and
 *     hardly any is wild ({@link #WILD});
 * <li>the map has no homes, works or graves on it, and no beach or marsh of its own ({@link #MAPPED}), nor a park or a reserve
 *     unless the road takes up most of that ({@link #PARK_BUILT}), and hardly a building ({@link #HOUSES});
 * <li>the water stands as high on both sides ({@link #LEVELS}), and the strip is low ({@link #HIGHEST}): a tall one was built to
 *     hold water back, whatever the map says;
 * <li>it is not endless ({@link #LONGEST}).
 * </ul>
 * How steady its width is, and how far the road keeps to its middle, tells nothing: measured over some 200 strips, fill and
 * barrier islands vary alike.
 *
 * <p>A strip is followed over the edges of the map's tiles, so the answer is the same from either side of one. It hangs on
 * nothing but the map, the land cover's finest pixels and the elevation, whoever asks and when.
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
    /** Metres of water across which land is still the strip's own: a pixel or so. What lies past more is an island beside it. */
    private static final double JOINED = 12;
    /** Metres by which a lake may differ on the two sides; the halves of the Great Salt Lake differ by one. */
    static final double LEVELS = 0.5;
    /** Metres over the water of most of a strip: causeways stand 2 to 3 over it, sea dykes and the Great Salt Lake's railway 6 and more. */
    static final double HIGHEST = 4.5;
    /** Metres from a strip to the end of its bridge. */
    static final double MEETS = 60;
    /** Least share of its land that is built-up: fill has 0.33 and more, natural strips with a bridge at their end 0.27 and less. */
    static final double BUILT = 0.3;
    /** The same where it is a park or a reserve of its own: the NASA Causeway, in a refuge, has 0.55, the drawbridge road of Oak Bluffs 0.45. */
    static final double PARK_BUILT = 0.5;
    /** Share of its land that may be trees, mangrove, marsh or bare sand. */
    static final double WILD = 0.35;
    /** Share of its road that may run through mapped land of a kind that speaks against fill. */
    static final double MAPPED = 0.2;
    /** Buildings to a kilometre of strip, over one: a fishing pier's kiosk, a toll house. */
    static final double HOUSES = 2;
    /** Metres that a strip is wide at the least: of a narrower one the land cover shows too little to judge. */
    static final double NARROWEST = 20;
    /** Squares of {@link #SQUARE} metres in the longest one: some ten kilometres. */
    static final int LONGEST = 150;
    /** Share of a road's steps near by that must be such a strip, and the least number of steps in one. */
    private static final double AGREE = 0.6;
    private static final int FEWEST = 12;

    private static final int WATER = WorldCoverSource.WATER, NO_DATA = WorldCoverSource.NO_DATA;
    private static final double STEP = 5, METRES = 2 * Math.PI * MercatorGrid.RADIUS / 360;
    /** Metres of the squares the steps are gathered in, and the overview strips are first looked for in. */
    private static final double SQUARE = 100;
    private static final int COARSE = 2;
    private static final int LEVEL_ZOOM = 13;
    private static final double TILES = 1 << RoadMap.ZOOM;

    /** The pixels of the strips in a map tile and just past its edges; most tiles have none. */
    record Fill(BitSet pixels, long left, long top, int width, int height, boolean leans) {
        static final Fill NONE = new Fill(new BitSet(), 0, 0, 0, 0, false), LEANS = new Fill(new BitSet(), 0, 0, 0, 0, true);

        boolean has(long px, long py) {
            long i = px - left, j = py - top;
            return i >= 0 && j >= 0 && i < width && j < height && pixels.get((int) (j * width + i));
        }
    }

    private static final class Step {
        double latitude, longitude, east, north;
        /** Metres to the water on each side, and to where the land joined to the road ends. */
        double left, right, joinedLeft, joinedRight;
        /** Whether it is as wide as {@link #BULGE} lets it be. */
        boolean bulge;
        boolean bridge;
        long body;
        int wild, built, land;
        long square;
    }

    /** A mapped bridge's end: where, which way the road goes on from there, and the bridge itself. */
    private record End(double latitude, double longitude, double east, double north, double[] bridge) {}

    /**
     * What one map tile has: its steps of road with water on both sides, by square; how many steps each square has off bridges,
     * and how many of them are such strips; and its bridges' ends.
     *
     * @param past the tiles beside it with a road near water that may have a strip reach into this one, as x and y by turns
     */
    private record Scan(Map<Long, List<Step>> strips, Map<Long, int[]> sums, List<End> ends, Set<Long> past, boolean leans) {}
    private static final Scan DRY = new Scan(Map.of(), Map.of(), List.of(), Set.of(), false);

    private final BridgeWater.Cover cover;
    private final RoadMap map;
    private final GlobalElevation.Tiles tiles;
    private final LruMap<Long, Fill> memory = new LruMap<>(64);
    private final LruMap<Long, Scan> scans = new LruMap<>(64);
    private final ConcurrentHashMap<Long, CompletableFuture<Fill>> making = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, CompletableFuture<Scan>> scanning = new ConcurrentHashMap<>();
    private static final int KEPT = 256;

    /** @param cover throws where the land cover cannot be had for now: nothing is kept that was judged without it */
    Causeways(BridgeWater.Cover cover, RoadMap map, GlobalElevation.Tiles tiles) {
        this.cover = cover;
        this.map = map;
        this.tiles = tiles;
    }

    /** The strips in a tile of the {@link RoadMap}, and a little way round it. */
    Fill in(int tx, int ty) { return KEEP ? Fill.NONE : kept(memory, making, tx, ty, () -> make(tx, ty)); }

    private Scan scan(int tx, int ty) {
        if (ty < 0 || ty >= TILES) return DRY;
        int x = Math.floorMod(tx, (int) TILES);
        return kept(scans, scanning, x, ty, () -> look(x, ty));
    }

    private static <T> T kept(LruMap<Long, T> memory, ConcurrentHashMap<Long, CompletableFuture<T>> making, int tx, int ty, java.util.function.Supplier<T> make) {
        long key = (long) tx << 32 | ty;
        synchronized (memory) {
            T hit = memory.get(key);
            if (hit != null) return hit;
        }
        return RotatingCache.singleFlight(making, key, () -> {
            synchronized (memory) {
                T hit = memory.get(key);
                if (hit != null) return hit;
            }
            T made = make.get();
            synchronized (memory) { memory.putAndTrim(key, made, KEPT); }
            return made;
        });
    }

    /** Looks along the roads of a tile, those parts that lie in it. */
    private Scan look(int tx, int ty) {
        RoadMap.Leaning map = this.map.new Leaning();
        RoadLines roads = map.at(tx, ty);
        if (roads.waters.isEmpty() || roads.lines.stream().noneMatch(RoadLines.Line::graded)) return map.lacks ? new Scan(Map.of(), Map.of(), List.of(), Set.of(), true) : DRY;
        List<Step> steps = new ArrayList<>(), all = new ArrayList<>();
        List<End> ends = new ArrayList<>();
        Set<Long> past = new HashSet<>();
        for (RoadLines.Line line : roads.lines) {
            if (!line.graded()) continue;
            int[] p = line.points();
            if (line.bridge()) for (int k = 0; k < 2; k++) {
                int a = k == 0 ? 0 : p.length - 2, b = k == 0 ? 2 : p.length - 4;
                if (p[a] < 0 || p[a + 1] < 0 || p[a] >= RoadMap.EXTENT || p[a + 1] >= RoadMap.EXTENT || p[a] == p[b] && p[a + 1] == p[b + 1]) continue;
                double[] way = new double[p.length];
                for (int i = 0; i < p.length; i += 2) {
                    way[i] = latitude((ty + p[i + 1] / (double) RoadMap.EXTENT) / TILES);
                    way[i + 1] = (tx + p[i] / (double) RoadMap.EXTENT) / TILES * 360 - 180;
                }
                double shrink = Math.cos(Math.toRadians(way[a])), east = (way[a + 1] - way[b + 1]) * shrink, north = way[a] - way[b], length = Math.hypot(east, north);
                ends.add(new End(way[a], way[a + 1], east / length, north / length, way));
            }
            for (int i = 2; i < p.length; i += 2) {
                double lat0 = latitude((ty + p[i - 1] / (double) RoadMap.EXTENT) / TILES), lat1 = latitude((ty + p[i + 1] / (double) RoadMap.EXTENT) / TILES);
                double lon0 = (tx + p[i - 2] / (double) RoadMap.EXTENT) / TILES * 360 - 180, lon1 = (tx + p[i] / (double) RoadMap.EXTENT) / TILES * 360 - 180;
                double shrink = Math.cos(Math.toRadians(lat0)), east = (lon1 - lon0) * METRES * shrink, north = (lat1 - lat0) * METRES, length = Math.hypot(east, north);
                if (length == 0) continue;
                int count = (int) Math.ceil(length / STEP);
                boolean near = false;
                for (int k = 0; k < count; k++) {
                    double t = (k + 0.5) / count, x = p[i - 2] + (p[i] - p[i - 2]) * t, y = p[i - 1] + (p[i + 1] - p[i - 1]) * t;
                    Step s = new Step();
                    s.latitude = lat0 + (lat1 - lat0) * t;
                    s.longitude = lon0 + (lon1 - lon0) * t;
                    s.east = east / length;
                    s.north = north / length;
                    s.bridge = line.bridge();
                    // Most roads are nowhere near water on both sides, which the coarse pixels tell, every 40 m.
                    if (k % 8 == 0) near = coarse(s, 1) && coarse(s, -1);
                    if (x < 0 || y < 0 || x >= RoadMap.EXTENT || y >= RoadMap.EXTENT) {
                        // The next tile's own step: its strip may reach in here.
                        if (near) past.add(key(tx + (x < 0 ? -1 : x >= RoadMap.EXTENT ? 1 : 0), ty + (y < 0 ? -1 : y >= RoadMap.EXTENT ? 1 : 0)));
                        continue;
                    }
                    s.square = square(s.latitude, s.longitude);
                    all.add(s);
                    if (near && across(s, map)) steps.add(s);
                }
            }
        }
        if (steps.isEmpty() && past.isEmpty() && !map.lacks) return DRY;
        Map<Long, int[]> sums = new HashMap<>();
        Map<Long, List<Step>> strips = new HashMap<>();
        for (Step s : all) if (!s.bridge) sums.computeIfAbsent(s.square, k -> new int[2])[0]++;
        for (Step s : steps) {
            strips.computeIfAbsent(s.square, k -> new ArrayList<>()).add(s);
            if (!s.bridge && !s.bulge) sums.get(s.square)[1]++;
        }
        return new Scan(strips, sums, ends, past, map.lacks);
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
    private boolean across(Step s, RoadMap.Leaning map) {
        s.left = shore(s, 1);
        s.right = shore(s, -1);
        if (!(s.left + s.right <= BULGE)) return false;
        s.bulge = s.left + s.right > WIDEST;
        s.body = body(s, s.left + OPEN * 0.75, map);
        if (s.body == 0 || s.body != body(s, -s.right - OPEN * 0.75, map)) return false;
        for (double d = -s.joinedRight; d < s.joinedLeft; d += STEP) {
            int code = code(s, d, 0);
            if (code == WATER || code == NO_DATA) continue;
            s.land++;
            if (code == WorldCoverSource.BUILT_UP) s.built++;
            if (code == WorldCoverSource.TREE_COVER || code == WorldCoverSource.BARE || code == WorldCoverSource.WETLAND || code == WorldCoverSource.MANGROVES) s.wild++;
        }
        return true;
    }

    /** Metres from a road to where {@link #OPEN} metres of water begin on one side; NaN where they do not. Notes where the land joined to the road ends. */
    private double shore(Step s, int way) {
        double from = 0, joined = 0;
        boolean apart = false;
        for (double d = 0; d <= BULGE + OPEN; d += STEP) {
            if (!wet(s, d * way, 0)) {
                apart |= d - from > JOINED;
                from = d + STEP;
                if (!apart) joined = from;
            } else if (d - from >= OPEN) {
                if (way > 0) s.joinedLeft = joined; else s.joinedRight = joined;
                return from;
            }
            if (from > BULGE) break;
        }
        return Double.NaN;
    }

    private long body(Step s, double d, RoadMap.Leaning map) { return this.map.water(north(s, d), east(s, d), map); }

    /** A strip as a whole. */
    private static final class Strip {
        final List<Step> steps = new ArrayList<>();
        final Set<Long> squares = new HashSet<>();
        boolean leans, endless;
    }

    private Fill make(int tx, int ty) {
        Scan own = scan(tx, ty);
        if (own.strips.isEmpty() && own.past.isEmpty()) return own.leans ? Fill.LEANS : Fill.NONE;
        List<Long> first = new ArrayList<>(own.strips.keySet());
        // Of the strips beside the tile those that lie no farther from it than one is wide.
        double reach = BULGE / METRES, n = latitude(ty / TILES) + reach, s = latitude((ty + 1) / TILES) - reach;
        double wide = reach / Math.cos(Math.toRadians(Math.max(Math.abs(n), Math.abs(s)))), w = tx / TILES * 360 - 180 - wide, e = (tx + 1) / TILES * 360 - 180 + wide;
        boolean leans = own.leans;
        for (long beside : own.past) {
            Scan next = scan((int) (beside >> 32), (int) beside);
            leans |= next.leans;
            next.strips.forEach((square, steps) -> { if (steps.stream().anyMatch(step -> step.latitude < n && step.latitude > s && step.longitude > w && step.longitude < e)) first.add(square); });
        }
        first.sort(null);
        Set<Long> seen = new HashSet<>();
        List<Step> kept = new ArrayList<>();
        for (long square : first) {
            if (seen.contains(square)) continue;
            Strip strip = follow(square);
            seen.add(square);
            seen.addAll(strip.squares);
            if (!strip.endless && fill(strip)) kept.addAll(strip.steps);
            leans |= strip.leans;
        }
        // Only what lies in the tile, or in a coarse pixel across its edge.
        double pixel = 8.0 / WorldCoverSource.PIXELS_PER_DEGREE;
        double north = latitude(ty / TILES) + pixel, south = latitude((ty + 1) / TILES) - pixel, west = tx / TILES * 360 - 180 - pixel, east = (tx + 1) / TILES * 360 - 180 + pixel;
        List<long[]> pixels = new ArrayList<>();
        long left = Long.MAX_VALUE, top = Long.MAX_VALUE, right = Long.MIN_VALUE, bottom = Long.MIN_VALUE;
        for (Step step : kept) for (double d = -step.joinedRight; d <= step.joinedLeft; d += 3) {
            double latitude = north(step, d), longitude = east(step, d);
            if (latitude > north || latitude < south || longitude < west || longitude > east || wet(step, d, 0)) continue;
            long x = (long) Math.floor((longitude + 180) * WorldCoverSource.PIXELS_PER_DEGREE), y = (long) Math.floor((90 - latitude) * WorldCoverSource.PIXELS_PER_DEGREE);
            pixels.add(new long[] {x, y});
            left = Math.min(left, x);
            right = Math.max(right, x);
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
        }
        if (pixels.isEmpty()) return leans ? Fill.LEANS : Fill.NONE;
        int width = (int) (right - left + 1), height = (int) (bottom - top + 1);
        BitSet set = new BitSet(width * height);
        for (long[] p : pixels) set.set((int) ((p[1] - top) * width + p[0] - left));
        return new Fill(set, left, top, width, height, leans);
    }

    /** All of a strip from one square of it, over the edges of the map's tiles. Whoever begins it, and where, it is the same. */
    private Strip follow(long first) {
        Strip strip = new Strip();
        ArrayDeque<Long> open = new ArrayDeque<>(List.of(first));
        Set<Long> seen = new HashSet<>(open);
        while (!open.isEmpty()) {
            long at = open.poll();
            int all = 0, some = 0;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (Scan scan : around(beside(at, i, j), strip)) {
                int[] sums = scan.sums.get(beside(at, i, j));
                if (sums == null) continue;
                all += sums[0];
                some += sums[1];
            }
            // A bridge is a strip only where it leaves one: its own land there is the head of the fill.
            if (some == 0 || some < AGREE * all) continue;
            boolean any = false;
            for (Scan scan : around(at, strip)) {
                List<Step> steps = scan.strips.get(at);
                if (steps == null) continue;
                strip.steps.addAll(steps);
                any = true;
            }
            if (!any) continue;
            strip.squares.add(at);
            if (strip.squares.size() > LONGEST) {
                strip.endless = true;
                return strip;
            }
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (seen.add(beside(at, i, j))) open.add(beside(at, i, j));
        }
        return strip;
    }

    /** The looks at the map tiles that a square lies in. */
    private List<Scan> around(long square, Strip strip) {
        double south = (square >> 32) * SQUARE / METRES, north = south + SQUARE / METRES, per = METRES * Math.cos(Math.toRadians(Math.rint((south + north) / 2)));
        double west = (int) square * SQUARE / per, east = west + SQUARE / per;
        List<Scan> out = new ArrayList<>(1);
        for (int y = (int) Math.floor(RoadMap.row(north) * TILES); y <= (int) Math.floor(RoadMap.row(south) * TILES); y++)
            for (int x = (int) Math.floor((west + 180) / 360 * TILES); x <= (int) Math.floor((east + 180) / 360 * TILES); x++) {
                Scan scan = scan(x, y);
                strip.leans |= scan.leans;
                out.add(scan);
            }
        return out;
    }

    /** Whether there is every evidence that a strip is fill. */
    private boolean fill(Strip strip) {
        // In one order wherever it was begun, as some of it is judged by samples.
        strip.steps.sort(java.util.Comparator.comparingDouble((Step s) -> s.latitude).thenComparingDouble(s -> s.longitude).thenComparingDouble(s -> s.east).thenComparing(s -> s.bridge));
        List<Step> road = strip.steps.stream().filter(s -> !s.bridge).toList();
        if (strip.steps.size() < FEWEST || road.isEmpty()) return false;
        int land = 0, built = 0, wild = 0;
        double[] wide = new double[road.size()];
        for (Step s : strip.steps) {
            land += s.land;
            built += s.built;
            wild += s.wild;
        }
        for (int k = 0; k < wide.length; k++) wide[k] = road.get(k).left + road.get(k).right;
        Arrays.sort(wide);
        if (built < BUILT * land || wild > WILD * land || wide[wide.length / 2] < NARROWEST) return false;
        RoadMap.Leaning map = this.map.new Leaning();
        boolean fill = meets(strip, road, map) && low(road) && bare(road, built >= PARK_BUILT * land, map) && empty(strip, road, map);
        strip.leans |= map.lacks;
        return fill && !map.lacks;
    }

    /** Whether a strip runs on in line into a bridge over the water beside it. */
    private boolean meets(Strip strip, List<Step> road, RoadMap.Leaning map) {
        Set<Scan> scans = new HashSet<>();
        for (long square : strip.squares) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) scans.addAll(around(beside(square, i, j), strip));
        for (Scan scan : scans) for (End end : scan.ends) {
            long body = 0;
            for (Step s : road) {
                double north = (end.latitude - s.latitude) * METRES, east = (end.longitude - s.longitude) * METRES * Math.cos(Math.toRadians(s.latitude));
                if (Math.abs(north) > MEETS || Math.abs(east) > MEETS || Math.hypot(north, east) > MEETS || Math.abs(s.east * end.east + s.north * end.north) < 0.9
                        || Math.abs(east * s.north - north * s.east) > MEETS / 3) continue;
                body = s.body;
                break;
            }
            if (body == 0) continue;
            double[] way = end.bridge;
            for (int i = 2; i < way.length; i += 2) for (int k = 0; k <= 10; k++)
                if (this.map.water(way[i - 2] + (way[i] - way[i - 2]) * k / 10, way[i - 1] + (way[i + 1] - way[i - 1]) * k / 10, map) == body) return true;
        }
        return false;
    }

    /** Whether a strip is low, with water as high on both sides: judged as a whole, as it climbs towards its bridges. */
    private boolean low(List<Step> road) {
        // Some forty places along it tell.
        int every = Math.max(1, road.size() / 40), count = 0;
        double[] over = new double[road.size() / every + 1], apart = new double[over.length];
        for (int k = every / 2; k < road.size(); k += every) {
            Step s = road.get(k);
            double a = metres(s, s.left + OPEN * 0.75), b = metres(s, -s.right - OPEN * 0.75), top = Double.NEGATIVE_INFINITY;
            for (double d = -s.right; d <= s.left; d += 10) top = Math.max(top, metres(s, d));
            // The surveys have the sea's floor in places, and it is one water anyway.
            over[count] = top - (s.body == RoadLines.SEA ? 0 : Math.min(a, b));
            apart[count++] = s.body == RoadLines.SEA ? 0 : Math.abs(a - b);
        }
        if (count == 0) return false;
        Arrays.sort(over, 0, count);
        Arrays.sort(apart, 0, count);
        return over[count / 2] <= HIGHEST && apart[count / 2] <= LEVELS;
    }

    /** Whether the map has nothing on a strip that speaks against fill. What it draws over the water on both sides too, as a refuge for birds, does not. */
    private boolean bare(List<Step> road, boolean parks, RoadMap.Leaning map) {
        int seen = 0, settled = 0, wild = 0;
        for (int k = 2; k < road.size(); k += 4) {
            Step s = road.get(k);
            seen++;
            Set<RoadLines.Area> here = areas(s, 0, map);
            if (here.isEmpty()) continue;
            if (here.stream().anyMatch(a -> a.kind() == RoadLines.SETTLED)) settled++;
            Set<RoadLines.Area> left = areas(s, s.left + OPEN * 0.75, map), right = areas(s, -s.right - OPEN * 0.75, map);
            if (here.stream().anyMatch(a -> (a.kind() == RoadLines.SHORE || a.kind() == RoadLines.PARK && !parks) && !left.contains(a) && !right.contains(a))) wild++;
        }
        return settled <= MAPPED * seen && wild <= MAPPED * seen;
    }

    private static Set<RoadLines.Area> areas(Step s, double d, RoadMap.Leaning map) {
        double x = (east(s, d) + 180) / 360 * TILES, y = RoadMap.row(north(s, d)) * TILES;
        int tx = (int) Math.floor(x), ty = (int) Math.floor(y);
        Set<RoadLines.Area> in = new HashSet<>();
        for (RoadLines.Area area : map.at(tx, ty).areas) if (area.has((x - tx) * RoadMap.EXTENT, (y - ty) * RoadMap.EXTENT)) in.add(area);
        return in;
    }

    /** Whether hardly a building stands on a strip. */
    private boolean empty(Strip strip, List<Step> road, RoadMap.Leaning map) {
        double fine = 1 << RoadMap.HOUSES;
        Set<Long> tiles = new HashSet<>();
        Map<Long, List<Step>> squares = new HashMap<>();
        for (Step s : road) {
            squares.computeIfAbsent(s.square, k -> new ArrayList<>()).add(s);
            tiles.add(key((int) Math.floor((s.longitude + 180) / 360 * fine), (int) Math.floor(RoadMap.row(s.latitude) * fine)));
        }
        int houses = 0;
        for (long tile : tiles) for (int[] house : map.houses((int) (tile >> 32), (int) tile).houses) {
            if (house[0] < 0 || house[1] < 0 || house[0] >= RoadMap.EXTENT || house[1] >= RoadMap.EXTENT) continue;
            double latitude = latitude(((int) tile + house[1] / (double) RoadMap.EXTENT) / fine), longitude = ((tile >> 32) + house[0] / (double) RoadMap.EXTENT) / fine * 360 - 180;
            if (on(squares, latitude, longitude)) houses++;
        }
        return houses <= 1 + HOUSES * strip.squares.size() * SQUARE / 1000;
    }

    private static boolean on(Map<Long, List<Step>> squares, double latitude, double longitude) {
        long square = square(latitude, longitude);
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (Step s : squares.getOrDefault(beside(square, i, j), List.of())) {
            double north = (latitude - s.latitude) * METRES, east = (longitude - s.longitude) * METRES * Math.cos(Math.toRadians(s.latitude));
            double along = east * s.east + north * s.north, out = north * s.east - east * s.north;
            if (Math.abs(along) <= STEP && out <= s.left && out >= -s.right) return true;
        }
        return false;
    }

    private double metres(Step s, double d) {
        int size = TerrariumTileSource.TILE_SIZE;
        long side = (long) size << LEVEL_ZOOM;
        long x = Math.clamp((long) Math.floor((east(s, d) + 180) / 360 * side), 0, side - 1), y = Math.clamp((long) Math.floor(RoadMap.row(north(s, d)) * side), 0, side - 1);
        return tiles.tile(LEVEL_ZOOM, (int) (x / size), (int) (y / size))[(int) (y % size) * size + (int) (x % size)];
    }

    private static long key(int x, int y) { return (long) x << 32 | y & 0xFFFFFFFFL; }

    /** The square of {@link #SQUARE} metres a place lies in; one of a row's metres to a degree, so that its neighbours are where they seem. */
    private static long square(double latitude, double longitude) {
        long j = (long) Math.floor(latitude * METRES / SQUARE);
        return j << 32 | ((long) Math.floor(longitude * METRES * Math.cos(Math.toRadians(Math.rint((j + 0.5) * SQUARE / METRES))) / SQUARE) & 0xFFFFFFFFL);
    }
    private static long beside(long square, int i, int j) { return ((square >> 32) + j) << 32 | ((int) square + i) & 0xFFFFFFFFL; }

    private static double latitude(double row) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * row)))); }
}
