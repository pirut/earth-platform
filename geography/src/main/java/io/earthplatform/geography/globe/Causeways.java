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
import java.util.TreeSet;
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
 *     little is wild ({@link #WILD}); or a little less is built-up ({@link #MOWN_BUILT}), and hardly any is wild
 *     ({@link #MOWN_WILD}), as the rest of it is mown grass;
 * <li>the map has no homes, works or graves on it, and no beach or marsh of its own ({@link #MAPPED}), nor a park or a reserve
 *     unless the road takes up most of that ({@link #PARK_BUILT}), and hardly a building ({@link #HOUSES});
 * <li>the water stands as high on both sides ({@link #LEVELS}), and the strip is low ({@link #HIGHEST}): a tall one was built to
 *     hold water back, whatever the map says;
 * <li>it is not endless ({@link #LONGEST}), nor so short that a natural point at a bridge's foot looks the same ({@link #SHORTEST}).
 * </ul>
 * How steady its width is, and how far the road keeps to its middle, tells nothing: measured over some 200 strips, fill and
 * barrier islands vary alike.
 *
 * <p>A strip is what one road runs on: its pieces belong together where their roads meet, or where dry land joins them. An
 * island across the water with a road of its own is judged by itself, however near it lies.
 *
 * <p>A strip is followed over the edges of the map's tiles, so the answer is the same from either side of one. It hangs on
 * nothing but the map, the land cover's finest pixels and the elevation, whoever asks and when. One that runs into a tile that
 * is lacking stays, whatever the rest of it looks like, and the ground is known to lack something.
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
    /** Least share of its land that is built-up: most fill has 0.33 and more. */
    static final double BUILT = 0.3;
    /**
     * The same where no more than {@link #MOWN_WILD} of it is wild: Clearwater's Memorial Causeway has 0.29997 built-up and 0.09
     * wild. Of the natural strips that run into a bridge and have nothing else against them, the most built-up of those with less
     * than {@link #BUILT} has 0.16 and is 0.49 wild; without a bridge Notsuke, a spit in Japan, has 0.23 and 0.12.
     */
    static final double MOWN_BUILT = 0.27;
    /** The same where it is a park or a reserve of its own: the NASA Causeway, in a refuge, has 0.55, the drawbridge road of Oak Bluffs 0.45. */
    static final double PARK_BUILT = 0.5;
    /** Share of its land that may be trees, mangrove, marsh or bare sand. */
    static final double WILD = 0.35;
    /** The same where less than {@link #BUILT} of it is built-up. */
    static final double MOWN_WILD = 0.2;
    /** Share of its road that may run through mapped land of a kind that speaks against fill. */
    static final double MAPPED = 0.2;
    /** Buildings to a kilometre of strip, over one: a fishing pier's kiosk, a toll house. */
    static final double HOUSES = 2;
    /** Metres that a strip is wide at the least: of a narrower one the land cover shows too little to judge. */
    static final double NARROWEST = 20;
    /** Metres from end to end of the shortest one. */
    static final double SHORTEST = 200;
    /** Metres of the longest one, as {@link Strip#length} measures it. */
    static final double LONGEST = 15_000;
    /** Metres along a road over which a gap does not part a strip, and round a place within which {@link #AGREE} is asked. */
    static final double AROUND = 150;
    /** Metres between two roads that meet: the map's own rounding and a step of each. */
    private static final double MEET = 10;
    /** Share of a road's steps near by that must be such a strip, and the least number of steps in one. */
    private static final double AGREE = 0.6;
    private static final int FEWEST = 12;

    private static final int WATER = WorldCoverSource.WATER, NO_DATA = WorldCoverSource.NO_DATA;
    /** Metres between the middles that two tiles have for one house. */
    private static final double SAME_HOUSE = 5;
    private static final double STEP = 5, METRES = 2 * Math.PI * MercatorGrid.RADIUS / 360;
    /** The overview strips are first looked for in. */
    private static final int COARSE = 2;
    /**
     * The steps are gathered in the squares of Web Mercator at a zoom, some 150 metres on the equator and 75 at 60 degrees: one
     * grid for the whole world, whose squares fill the map's tiles exactly. How far apart two places are is measured between them.
     */
    private static final int SQUARES = 18;
    private static final int IN_TILE = 1 << SQUARES - RoadMap.ZOOM, UNITS = RoadMap.EXTENT / IN_TILE;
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
        /** Where it is in {@link #SQUARES}. */
        double x, y;
        /** Metres to the water on each side, and to where the land joined to the road ends. */
        double left, right, joinedLeft, joinedRight;
        /** Whether it is as wide as {@link #BULGE} lets it be. */
        boolean bulge;
        boolean bridge;
        long body;
        int wild, built, land;
    }

    /** The steps of one line of a map tile that follow each other in one square and have water on both sides: they go or stay together. */
    private static final class Run {
        final long square, tile;
        final int line;
        final List<Step> steps = new ArrayList<>();

        Run(long square, long tile, int line) {
            this.square = square;
            this.tile = tile;
            this.line = line;
        }
    }

    /** A mapped bridge's end: where, which way the road goes on from there, and the bridge itself. */
    private record End(double latitude, double longitude, double east, double north, double[] bridge) {}

    /**
     * What one map tile has: its steps of road with water on both sides, by square; the other steps of its roads off bridges, as
     * their places in the tile's units, by square; and its bridges' ends.
     *
     * @param past    the tiles beside it with a road near water that may have a strip reach into this one, as x and y by turns
     * @param unsure  the squares where a tile that is lacking would have told whether there is a strip
     * @param lacking whether it is lacking itself
     */
    private record Scan(Map<Long, List<Run>> runs, Map<Long, int[]> plain, List<End> ends, Set<Long> past, Set<Long> unsure, boolean lacking) {
        boolean leans() { return lacking || !unsure.isEmpty(); }
    }
    private static final Scan DRY = new Scan(Map.of(), Map.of(), List.of(), Set.of(), Set.of(), false), LACKING = new Scan(Map.of(), Map.of(), List.of(), Set.of(), Set.of(), true);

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
        if (map.lacks) return LACKING;
        if (roads.waters.isEmpty() || roads.lines.stream().noneMatch(RoadLines.Line::graded)) return DRY;
        Map<Long, List<Run>> runs = new HashMap<>();
        Map<Long, List<Integer>> plain = new HashMap<>();
        List<End> ends = new ArrayList<>();
        Set<Long> past = new HashSet<>(), unsure = new HashSet<>();
        for (int number = 0; number < roads.lines.size(); number++) {
            RoadLines.Line line = roads.lines.get(number);
            if (!line.graded()) continue;
            Run run = null;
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
                        run = null;
                        // The next tile's own step: its strip may reach in here.
                        if (near) past.add(key(tx + (x < 0 ? -1 : x >= RoadMap.EXTENT ? 1 : 0), ty + (y < 0 ? -1 : y >= RoadMap.EXTENT ? 1 : 0)));
                        continue;
                    }
                    s.x = tx * (double) IN_TILE + x / UNITS;
                    s.y = ty * (double) IN_TILE + y / UNITS;
                    long square = key((int) s.x, (int) s.y);
                    map.lacks = false;
                    if (near && across(s, map)) {
                        if (run == null || run.square != square) runs.computeIfAbsent(square, q -> new ArrayList<>()).add(run = new Run(square, key(tx, ty), number));
                        run.steps.add(s);
                        continue;
                    }
                    run = null;
                    if (map.lacks) unsure.add(square);
                    if (!s.bridge) plain.computeIfAbsent(square, q -> new ArrayList<>()).add((int) x << 16 | (int) y);
                }
            }
        }
        if (runs.isEmpty() && past.isEmpty() && unsure.isEmpty()) return DRY;
        Map<Long, int[]> packed = new HashMap<>();
        plain.forEach((square, places) -> packed.put(square, places.stream().mapToInt(Integer::intValue).toArray()));
        return new Scan(runs, packed, ends, past, unsure, false);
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
        return turn(s.longitude - s.north * d / METRES / Math.cos(Math.toRadians(s.latitude)));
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
        final Set<Run> runs = new HashSet<>();
        final Set<Long> squares = new TreeSet<>();
        /** Metres, by the squares it lies in. */
        double length;
        boolean leans, endless;
    }

    /** The map's tiles as they are read for one answer, and what was found out about their runs on the way. */
    private final class Reading {
        private final Map<Long, Scan> scans = new HashMap<>();
        private final Map<Run, Near> near = new HashMap<>();

        /** The runs that belong together with one, and whether something lacking may have told of others. */
        private record Near(List<Run> runs, boolean leans) {}

        Scan at(long tile) { return scans.computeIfAbsent(tile, k -> scan((int) (tile >> 32), (int) tile)); }
        Scan of(long square) { return at(key((int) (square >> 32) / IN_TILE, (int) square / IN_TILE)); }

        Near near(Run run) {
            Near known = near.get(run);
            if (known != null) return known;
            List<Run> together = new ArrayList<>();
            boolean leans = false;
            for (long square : round(run.square, AROUND)) {
                Scan scan = of(square);
                leans |= scan.lacking || scan.unsure.contains(square);
                for (Run other : scan.runs.getOrDefault(square, List.of())) if (together(run, other)) together.add(other);
            }
            near.put(run, known = new Near(together, leans));
            return known;
        }

        /** Whether two runs belong to one strip: parts of one line, or lines that meet, or with nothing but land from the one to the other. */
        private boolean together(Run a, Run b) {
            if (a == b) return true;
            double least = AROUND;
            Step from = null, to = null;
            for (Step s : a.steps) for (Step t : b.steps) {
                double d = apart(s.x - t.x, s.y - t.y, s.latitude);
                if (d >= least) continue;
                least = d;
                from = s;
                to = t;
            }
            if (from == null) return false;
            if (least <= MEET || a.tile == b.tile && a.line == b.line) return true;
            double over = turn(to.longitude - from.longitude);
            int count = (int) Math.ceil(least / STEP);
            for (int k = 0; k <= count; k++) {
                int code = cover.code(from.latitude + (to.latitude - from.latitude) * k / count, turn(from.longitude + over * k / count), 0);
                if (code == WATER || code == NO_DATA) return false;
            }
            return true;
        }

        /** Whether most of the road round a run lies on such a strip as it does. Neighbours across the water have no say. */
        boolean agrees(Run run) {
            Step middle = run.steps.get(run.steps.size() / 2);
            int all = 0, some = 0;
            for (Run other : near(run).runs) for (Step s : other.steps) {
                if (s.bridge || apart(s.x - middle.x, s.y - middle.y, middle.latitude) > AROUND) continue;
                all++;
                if (!s.bulge) some++;
            }
            // A bridge is a strip only where it leaves one: its own land there is the head of the fill.
            if (some == 0) return false;
            for (long square : round(run.square, AROUND)) {
                Scan scan = of(square);
                int[] plain = scan.plain.get(square);
                if (plain == null) continue;
                double left = (int) (square >> 32) / IN_TILE * (double) IN_TILE, top = (int) square / IN_TILE * (double) IN_TILE;
                for (int at : plain) if (apart(left + (at >> 16) / (double) UNITS - middle.x, top + (at & 0xFFFF) / (double) UNITS - middle.y, middle.latitude) <= AROUND) all++;
            }
            return some >= AGREE * all;
        }

        /** All of a strip from one run of it, over the edges of the map's tiles. Whoever begins it, and where, it is the same. */
        Strip follow(Run first) {
            Strip strip = new Strip();
            ArrayDeque<Run> open = new ArrayDeque<>(List.of(first));
            Set<Run> seen = new HashSet<>(open);
            while (!open.isEmpty()) {
                Run run = open.poll();
                if (!agrees(run)) {
                    // Another tile might have had it agree.
                    strip.leans |= near(run).leans;
                    continue;
                }
                strip.runs.add(run);
                strip.steps.addAll(run.steps);
                strip.leans |= near(run).leans;
                if (strip.squares.add(run.square)) strip.length += across(run.steps.get(0).latitude);
                if (strip.length > LONGEST) {
                    // It stays, whatever else there is.
                    strip.endless = true;
                    strip.leans = false;
                    return strip;
                }
                for (Run other : near(run).runs) if (seen.add(other)) open.add(other);
            }
            return strip;
        }
    }

    private Fill make(int tx, int ty) {
        Scan own = scan(tx, ty);
        if (own.runs.isEmpty() && own.past.isEmpty()) return own.leans() ? Fill.LEANS : Fill.NONE;
        Reading reading = new Reading();
        List<Run> first = new ArrayList<>();
        own.runs.values().forEach(first::addAll);
        // Of the strips beside the tile those that lie no farther from it than one is wide.
        boolean leans = own.leans();
        for (long beside : new TreeSet<>(own.past)) {
            Scan next = reading.at(beside);
            leans |= next.leans();
            for (List<Run> runs : next.runs.values()) for (Run run : runs) if (run.steps.stream().anyMatch(step -> {
                double x = around(step.x - (tx + 0.5) * IN_TILE), y = step.y - (ty + 0.5) * IN_TILE, room = IN_TILE / 2.0 + BULGE / across(step.latitude);
                return Math.abs(x) < room && Math.abs(y) < room;
            })) first.add(run);
        }
        Set<Run> seen = new HashSet<>();
        List<Step> kept = new ArrayList<>();
        for (Run run : first) {
            if (seen.contains(run)) continue;
            Strip strip = reading.follow(run);
            seen.add(run);
            seen.addAll(strip.runs);
            if (fill(strip, reading)) kept.addAll(strip.steps);
            leans |= strip.leans;
        }
        // Only what lies in the tile, or in a coarse pixel across its edge.
        double pixel = 8.0 / WorldCoverSource.PIXELS_PER_DEGREE, middle = (tx + 0.5) / TILES * 360 - 180;
        double north = latitude(ty / TILES) + pixel, south = latitude((ty + 1) / TILES) - pixel, half = 180 / TILES + pixel;
        List<long[]> pixels = new ArrayList<>();
        long left = Long.MAX_VALUE, top = Long.MAX_VALUE, right = Long.MIN_VALUE, bottom = Long.MIN_VALUE;
        for (Step step : kept) for (double d = -step.joinedRight; d <= step.joinedLeft; d += 3) {
            // East of the tile's middle, so that one at the end of the world runs on over it.
            double latitude = north(step, d), east = turn(east(step, d) - middle);
            if (latitude > north || latitude < south || Math.abs(east) > half || wet(step, d, 0)) continue;
            long x = (long) Math.floor((middle + east + 180) * WorldCoverSource.PIXELS_PER_DEGREE), y = (long) Math.floor((90 - latitude) * WorldCoverSource.PIXELS_PER_DEGREE);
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

    /** Whether there is every evidence that a strip is fill. */
    private boolean fill(Strip strip, Reading reading) {
        if (strip.endless || strip.leans) return false;
        // In one order wherever it was begun, as some of it is judged by samples.
        strip.steps.sort(java.util.Comparator.comparingDouble((Step s) -> s.latitude).thenComparingDouble(s -> s.longitude).thenComparingDouble(s -> s.east).thenComparing(s -> s.bridge));
        List<Step> road = strip.steps.stream().filter(s -> !s.bridge).toList();
        if (strip.steps.size() < FEWEST || road.isEmpty() || span(road) < SHORTEST) return false;
        int land = 0, built = 0, wild = 0;
        double[] wide = new double[road.size()];
        for (Step s : strip.steps) {
            land += s.land;
            built += s.built;
            wild += s.wild;
        }
        for (int k = 0; k < wide.length; k++) wide[k] = road.get(k).left + road.get(k).right;
        Arrays.sort(wide);
        boolean mown = built < BUILT * land;
        if (built < (mown ? MOWN_BUILT : BUILT) * land || wild > (mown ? MOWN_WILD : WILD) * land || wide[wide.length / 2] < NARROWEST) return false;
        RoadMap.Leaning map = this.map.new Leaning();
        boolean fill = meets(strip, road, reading, map) && low(road) && bare(road, built >= PARK_BUILT * land, map) && empty(strip, road, map);
        strip.leans |= map.lacks;
        return fill && !map.lacks;
    }

    /** Metres from end to end of the land under a road: where it runs over open water, as by a bridge nobody mapped, it is on no strip. */
    private static double span(List<Step> road) {
        road = road.stream().filter(s -> s.land > 0).toList();
        if (road.isEmpty()) return 0;
        Step first = road.get(0);
        double west = 0, east = 0, north = 0, south = 0;
        for (Step s : road) {
            double x = around(s.x - first.x), y = s.y - first.y;
            west = Math.min(west, x);
            east = Math.max(east, x);
            north = Math.min(north, y);
            south = Math.max(south, y);
        }
        return Math.hypot(east - west, south - north) * across(first.latitude);
    }

    /**
     * Whether a strip runs on in line into a bridge over the water beside it. Every bridge that it meets is looked at, so that what
     * is lacking under one does not hang on which came first.
     */
    private boolean meets(Strip strip, List<Step> road, Reading reading, RoadMap.Leaning map) {
        Set<Long> tiles = new TreeSet<>();
        for (long square : strip.squares) for (long near : round(square, MEETS)) tiles.add(key((int) (near >> 32) / IN_TILE, (int) near / IN_TILE));
        boolean meets = false;
        for (long tile : tiles) for (End end : reading.at(tile).ends) {
            long body = 0;
            for (Step s : road) {
                double north = (end.latitude - s.latitude) * METRES, east = turn(end.longitude - s.longitude) * METRES * Math.cos(Math.toRadians(s.latitude));
                if (Math.abs(north) > MEETS || Math.abs(east) > MEETS || Math.hypot(north, east) > MEETS || Math.abs(s.east * end.east + s.north * end.north) < 0.9
                        || Math.abs(east * s.north - north * s.east) > MEETS / 3) continue;
                body = s.body;
                break;
            }
            if (body == 0) continue;
            double[] way = end.bridge;
            boolean over = false;
            for (int i = 2; i < way.length && !over; i += 2) for (int k = 0; k <= 10 && !over; k++)
                over = this.map.water(way[i - 2] + (way[i] - way[i - 2]) * k / 10, way[i - 1] + (way[i + 1] - way[i - 1]) * k / 10, map) == body;
            meets |= over;
        }
        return meets;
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
            if (here.stream().anyMatch(a -> a.kind() == RoadLines.SETTLED || a.kind() == RoadLines.HOMES)) settled++;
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

    /** Whether hardly a building stands on a strip: on all of its width, whichever of the fine tiles that lies in. */
    private boolean empty(Strip strip, List<Step> road, RoadMap.Leaning map) {
        double fine = 1 << RoadMap.HOUSES;
        Set<Long> tiles = new TreeSet<>();
        Map<Long, List<Step>> squares = new HashMap<>();
        for (Step s : road) {
            squares.computeIfAbsent(key((int) s.x, (int) s.y), k -> new ArrayList<>()).add(s);
            double x = s.x / (1 << SQUARES) * fine, y = s.y / (1 << SQUARES) * fine, x0 = x, x1 = x, y0 = y, y1 = y;
            for (int k = 0; k < 4; k++) {
                double d = k < 2 ? s.left : -s.right, along = k % 2 == 0 ? STEP : -STEP, per = across(s.latitude) * (1 << SQUARES) / fine;
                double px = x + (s.east * along - s.north * d) / per, py = y - (s.north * along + s.east * d) / per;
                x0 = Math.min(x0, px);
                x1 = Math.max(x1, px);
                y0 = Math.min(y0, py);
                y1 = Math.max(y1, py);
            }
            for (int j = (int) Math.floor(y0); j <= (int) Math.floor(y1); j++) for (int i = (int) Math.floor(x0); i <= (int) Math.floor(x1); i++) tiles.add(key(Math.floorMod(i, (int) fine), j));
        }
        // A tile repeats what lies just past its edges, and has of a large building there only a part, whose middle is another.
        List<double[]> houses = new ArrayList<>();
        for (long tile : tiles) for (int[] house : map.houses((int) (tile >> 32), (int) tile).houses) {
            double x = ((tile >> 32) + house[0] / (double) RoadMap.EXTENT) / fine, y = ((int) tile + house[1] / (double) RoadMap.EXTENT) / fine;
            double latitude = latitude(y), longitude = turn(x * 360 - 180), per = across(latitude);
            if (!on(squares, latitude, longitude, x * (1 << SQUARES), y * (1 << SQUARES))) continue;
            boolean known = false;
            for (double[] other : houses) known |= other[2] != tile && Math.hypot(around(other[0] - x * (1 << SQUARES)), other[1] - y * (1 << SQUARES)) * per < SAME_HOUSE;
            if (!known) houses.add(new double[] {x * (1 << SQUARES), y * (1 << SQUARES), tile});
        }
        return houses.size() <= 1 + HOUSES * strip.length / 1000;
    }

    private static boolean on(Map<Long, List<Step>> squares, double latitude, double longitude, double x, double y) {
        for (long square : round(key(Math.floorMod((int) Math.floor(x), 1 << SQUARES), (int) Math.floor(y)), BULGE + STEP)) for (Step s : squares.getOrDefault(square, List.of())) {
            double north = (latitude - s.latitude) * METRES, east = turn(longitude - s.longitude) * METRES * Math.cos(Math.toRadians(s.latitude));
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

    /** Metres across a square at a latitude. */
    private static double across(double latitude) { return 2 * Math.PI * MercatorGrid.RADIUS / (1 << SQUARES) * Math.cos(Math.toRadians(latitude)); }

    /** Columns from one place to another the short way round the world. */
    private static double around(double columns) { return columns - (1 << SQUARES) * Math.rint(columns / (1 << SQUARES)); }

    /** A longitude, or how far one lies from another, the short way round the world. */
    private static double turn(double degrees) { return degrees - 360 * Math.floor((degrees + 180) / 360); }

    /** Metres between two places some columns and rows apart. */
    private static double apart(double columns, double rows, double latitude) { return Math.hypot(around(columns), rows) * across(latitude); }

    /** A square and those round it that have places some metres from one in it. */
    private static List<Long> round(long square, double metres) {
        int x = (int) (square >> 32), y = (int) square, side = 1 << SQUARES;
        // The squares are smallest at the end nearer the pole.
        int room = (int) Math.ceil(metres / Math.min(across(latitude(y / (double) side)), across(latitude((y + 1.0) / side))) * 1.01);
        List<Long> out = new ArrayList<>((2 * room + 1) * (2 * room + 1));
        for (int j = Math.max(0, y - room); j <= Math.min(side - 1, y + room); j++) for (int i = -room; i <= room; i++) out.add(key(Math.floorMod(x + i, side), j));
        return out;
    }

    private static double latitude(double row) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * row)))); }
}
