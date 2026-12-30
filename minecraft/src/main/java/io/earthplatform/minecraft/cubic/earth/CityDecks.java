package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;
import javax.annotation.Nullable;

/**
 * The bridges of streets-v4. The map has a bridge in pieces: it is cut where a tag changes and at the border of a map tile,
 * and neighbouring tiles both hold what lies along their border. So this goes in two steps. First the copies of one straight
 * line are made one again, with its real ends ({@link #line}). Then these lines are put together, bank to bank, and the whole
 * bridge has one height profile and one width ({@link #of}). Both steps look only at what is at a place, never at which piece
 * was asked, so any piece gives the same bridge.
 */
final class CityDecks {
    /** Blocks up to which a bridge is built as a whole. All lines of a longer one follow the ground or water below them. */
    static final int LONGEST = 4096;
    /** How far along such a long bridge a line looks. Nothing past that reaches it. */
    private static final int SIGHT = 1024;
    /** Decks that rest on or cross others are worked out in this many rounds, and one more for each that rests on another, up to that many. */
    private static final int ROUNDS = 5, RESTS = 8;
    /** Usual rise of a deck, and the rise to get over a street, in blocks a block. */
    private static final double RISE = .2, STEEP = 1 / 3.0;
    /**
     * How steeply a deck climbs at its ends to clear what is below: any way it takes over a street that crosses it, one block
     * a block where the two meet at a narrow angle, and not more than usual where only the edges of the two overlap or where
     * the street starts at the same place. What can't be cleared like that, close to an end, stays level with the street.
     */
    private static final double ROOM = 7.5;
    private static final double[] LIMITS = {Double.POSITIVE_INFINITY, 1, STEEP};
    /** Copies of one line from two map tiles are this close, and a line that is in the map twice is this close to itself. */
    private static final double CLOSE = 1, TWICE = .5;
    private static final double SAME = .01;
    /** The map is read in squares of this many blocks, so that what is seen of it depends on the place alone. */
    private static final int CELL = 64;

    private final CityStreets streets;
    private final CityStreets.Query query;
    private final RotatingCache<Long, List<Road>> cells;
    private final RotatingCache<Road, Road> merged, lines;
    private final RotatingCache<Road, Bridge> owners;
    private final RotatingCache<Key, Bridge> bridges;

    CityDecks(CityStreets streets, CityStreets.Query query) { this(streets, query, 4096); }

    CityDecks(CityStreets streets, CityStreets.Query query, int kept) {
        this.streets = streets;
        this.query = query;
        cells = new RotatingCache<>(kept / 4);
        merged = new RotatingCache<>(kept);
        lines = new RotatingCache<>(kept);
        owners = new RotatingCache<>(kept / 2);
        bridges = new RotatingCache<>(kept / 8);
    }

    void shed() {
        cells.shed();
        merged.shed();
        lines.shed();
        owners.shed();
        bridges.shed();
    }

    /** All lines of a bridge in order, with everything the map says about them. */
    private record Key(List<Road> lines, boolean ring) {}

    /** The bridge a map piece belongs to. */
    Bridge of(Road road) { return whole(line(road)); }

    private Bridge whole(Road line) {
        Bridge known = owners.get(line);
        if (known != null) return known;
        Trace trace = new Trace(line, LONGEST, false);
        if (trace.cut) {
            Bridge made = new Bridge(new Trace(line, SIGHT, true), false), raced = owners.putIfAbsent(line, made);
            return raced == null ? made : raced;
        }
        Bridge made = new Bridge(trace, true);
        Bridge raced = bridges.putIfAbsent(new Key(trace.spans.stream().map(Span::line).toList(), trace.ring), made);
        if (raced != null) made = raced;
        for (Span span : trace.spans) owners.put(span.line, made);
        return made;
    }

    // The lines of the map ------------------------------------------------------------------------

    private static double distance(double x, double z, double ax, double az, double bx, double bz) {
        double dx = bx - ax, dz = bz - az, t = Math.clamp(((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz), 0, 1);
        return Math.hypot(x - ax - t * dx, z - az - t * dz);
    }

    private static double distance(double x, double z, Road r) { return distance(x, z, r.x(), r.z(), r.endX(), r.endZ()); }

    private static double length(Road r) { return Math.hypot(r.endX() - r.x(), r.endZ() - r.z()); }

    private static boolean at(double x, double z, double px, double pz) { return Math.hypot(x - px, z - pz) < SAME; }

    private static boolean starts(Road r, double x, double z) { return at(r.x(), r.z(), x, z); }

    private static boolean ends(Road r, double x, double z) { return at(r.endX(), r.endZ(), x, z); }

    private static boolean touches(Road r, double x, double z) { return starts(r, x, z) || ends(r, x, z); }

    private static boolean before(double x, double z, double otherX, double otherZ) { return x < otherX || x == otherX && z < otherZ; }

    /** The roads in and around the square of the map that a point is in. */
    private List<Road> near(double x, double z) { return cell(Math.floorDiv((int) Math.floor(x), CELL), Math.floorDiv((int) Math.floor(z), CELL)); }

    private List<Road> cell(int i, int j) {
        long key = (long) i << 32 | j & 0xffffffffL;
        List<Road> known = cells.get(key);
        if (known == null) cells.put(key, known = query.at(i * CELL, j * CELL, CELL).roads().stream()
                .filter(r -> length(r) >= SAME).sorted(CityPlan.ROAD_ORDER).toList());
        return known;
    }

    /** The squares that a strip along a line touches, and maybe a few beside it. */
    private static List<int[]> along(double x, double z, double endX, double endZ, double side) {
        List<int[]> out = new ArrayList<>();
        double reach = side + CELL * .7072;
        for (int i = Math.floorDiv((int) Math.floor(Math.min(x, endX) - side), CELL); i * CELL <= Math.max(x, endX) + side; i++)
            for (int j = Math.floorDiv((int) Math.floor(Math.min(z, endZ) - side), CELL); j * CELL <= Math.max(z, endZ) + side; j++)
                if (distance((i + .5) * CELL, (j + .5) * CELL, x, z, endX, endZ) <= reach) out.add(new int[] {i, j});
        return out;
    }

    /** What makes two pieces the same one, whichever tile they are from. */
    private record Shape(double x, double z, double endX, double endZ, String kind, boolean oneWay, int layer) {
        Shape(Road r) { this(r.x(), r.z(), r.endX(), r.endZ(), r.kind(), r.oneWay(), r.layer()); }
    }

    private static final Comparator<RoadInfo> RICHER = Comparator.comparingDouble(RoadInfo::width).thenComparingInt(RoadInfo::lanes)
            .thenComparing(RoadInfo::urban).thenComparing(RoadInfo::ramp).thenComparing(RoadInfo::expressway).thenComparingInt(RoadInfo::speedKph)
            .thenComparing(RoadInfo::subclass).thenComparing(RoadInfo::service).thenComparing(RoadInfo::country).thenComparingInt(RoadInfo::direction);

    @Nullable private static RoadInfo richer(@Nullable RoadInfo a, @Nullable RoadInfo b) {
        return a == null ? b : b == null || RICHER.compare(a, b) >= 0 ? a : b;
    }

    /** The pieces of the map that are copies of one line, and all that was seen while looking for them. */
    private final class Copies {
        private final Map<Shape, Road> seen = new HashMap<>();
        private final Map<Long, Boolean> read = new HashMap<>();
        final Set<Shape> all = new HashSet<>();

        Copies(Road first) {
            Shape shape = new Shape(first);
            read(first);
            boolean lone = seen.putIfAbsent(shape, first) == null;
            ArrayDeque<Shape> open = new ArrayDeque<>(List.of(shape));
            all.add(shape);
            while (!open.isEmpty()) {
                Road piece = seen.get(open.poll());
                read(piece);
                for (Road other : List.copyOf(seen.values())) if (!all.contains(new Shape(other)) && (piece(piece, other) || lap(piece, other))) {
                    all.add(new Shape(other));
                    open.add(new Shape(other));
                }
            }
            // A scrap that lies deep in the next tile isn't seen from the line itself.
            if (lone && all.size() > 1) all.remove(shape);
        }

        private void read(Road r) { for (int[] cell : along(r.x(), r.z(), r.endX(), r.endZ(), 0)) read(cell[0], cell[1]); }

        private void read(int i, int j) {
            if (read.putIfAbsent((long) i << 32 | j & 0xffffffffL, true) != null) return;
            for (Road r : cell(i, j)) if (r.bridge()) seen.merge(new Shape(r), r, (a, b) -> new Road(a.x(), a.z(), a.endX(), a.endZ(), a.kind(),
                    a.dirt() && b.dirt(), true, a.oneWay(), a.layer(), Math.min(a.before(), b.before()), Math.min(a.after(), b.after()), richer(a.info(), b.info())));
        }

        /**
         * Whether a tile cut a piece here. The map says so of every end far from the banks, but where the bridge really has a
         * point the next piece starts, and none goes past it.
         */
        boolean cut(Road r, boolean start) {
            if ((start ? r.before() : r.after()) <= 99.9) return false;
            double x = start ? r.x() : r.endX(), z = start ? r.z() : r.endZ(), farX = start ? r.endX() : r.x(), farZ = start ? r.endZ() : r.z();
            read(Math.floorDiv((int) Math.floor(x), CELL), Math.floorDiv((int) Math.floor(z), CELL));
            List<Road> past = new ArrayList<>();
            for (Road other : seen.values()) if (other.layer() == r.layer() && other.oneWay() == r.oneWay() && other.kind().equals(r.kind()) && distance(x, z, other) < CLOSE
                    && Math.min(Math.hypot(x - other.x(), z - other.z()), Math.hypot(x - other.endX(), z - other.endZ())) > 2 * CLOSE) past.add(other);
            for (Road next : seen.values()) {
                boolean starts = starts(next, x, z);
                if (!starts && !ends(next, x, z)) continue;
                double nextX = starts ? next.endX() : next.x(), nextZ = starts ? next.endZ() : next.z();
                if ((farX - x) * (nextX - x) + (farZ - z) * (nextZ - z) >= .9 * length(r) * length(next)) continue;
                // Where a line runs through the corner of four tiles, two of its cut pieces can end at one point. A third one goes past it.
                if (past.stream().noneMatch(p -> distance(nextX, nextZ, p) < CLOSE || distance(p.x(), p.z(), next) < CLOSE || distance(p.endX(), p.endZ(), next) < CLOSE)) return false;
            }
            return true;
        }

        private boolean cut(Road r) { return cut(r, true) || cut(r, false); }

        /** Whether one of two is the part of the other that a tile holds. */
        private boolean piece(Road a, Road b) {
            Road part = length(a) < length(b) || length(a) == length(b) && CityPlan.ROAD_ORDER.compare(a, b) < 0 ? a : b;
            return deviation(part, part == a ? b : a) < CLOSE && new Shape(part == a ? b : a).equals(whole(part));
        }

        /** The piece that a shorter one lies on. Next to a fork there can be two; it belongs to the one with its direction. */
        @Nullable private Shape whole(Road part) {
            read(part);
            Road best = null;
            double least = CLOSE;
            Shape self = new Shape(part);
            for (Road r : seen.values()) {
                if (new Shape(r).equals(self) || length(r) < length(part) || length(r) == length(part) && CityPlan.ROAD_ORDER.compare(r, part) <= 0) continue;
                double off = deviation(part, r);
                if (off < CLOSE && (best == null || off < least || off == least && CityPlan.ROAD_ORDER.compare(r, best) < 0)) {
                    best = r;
                    least = off;
                }
            }
            return best == null ? null : new Shape(best);
        }

        /** How far a piece strays from a longer one that it is a part of, or {@code CLOSE} if it isn't. */
        private double deviation(Road part, Road whole) {
            if (part.layer() != whole.layer() || part.oneWay() != whole.oneWay() || !part.kind().equals(whole.kind())) return CLOSE;
            double off = Math.max(distance(part.x(), part.z(), whole), distance(part.endX(), part.endZ(), whole));
            return off >= CLOSE || overlap(part, whole) < length(part) / 2 || off >= TWICE && !cut(part) ? CLOSE : off;
        }

        /** Whether two tiles hold one line between them, each its own end of it. */
        private boolean lap(Road a, Road b) {
            if (a.layer() != b.layer() || a.oneWay() != b.oneWay() || !a.kind().equals(b.kind()) || overlap(a, b) < 4) return false;
            double cos = ((a.endX() - a.x()) * (b.endX() - b.x()) + (a.endZ() - a.z()) * (b.endZ() - b.z())) / length(a) / length(b);
            return Math.abs(cos) > .998 && on(a, b) && on(b, a);
        }

        /** Whether a cut end of one lies on the other. */
        private boolean on(Road a, Road b) {
            return distance(a.x(), a.z(), b) < CLOSE && cut(a, true) || distance(a.endX(), a.endZ(), b) < CLOSE && cut(a, false);
        }

        /** Blocks for which two lie beside each other. */
        private static double overlap(Road a, Road b) {
            double run = length(b), dx = (b.endX() - b.x()) / run, dz = (b.endZ() - b.z()) / run;
            double s = (a.x() - b.x()) * dx + (a.z() - b.z()) * dz, t = (a.endX() - b.x()) * dx + (a.endZ() - b.z()) * dz;
            return Math.min(run, Math.max(s, t)) - Math.max(0, Math.min(s, t));
        }

        /** The line itself: between those ends that no tile cut, and as long as there is. */
        Road line() {
            Road any = null;
            RoadInfo info = null;
            boolean dirt = true;
            List<double[]> ends = new ArrayList<>();
            for (Shape shape : all) {
                any = seen.get(shape);
                // Told by the squares along the piece alone, not by all that happened to be read.
                boolean told = false;
                for (int[] cell : along(any.x(), any.z(), any.endX(), any.endZ(), 0)) for (Road r : cell(cell[0], cell[1])) if (r.bridge() && new Shape(r).equals(shape)) {
                    info = richer(r.info(), info);
                    dirt &= r.dirt();
                    told = true;
                }
                if (!told) info = richer(any.info(), info);
                ends.add(new double[] {any.x(), any.z(), cut(any, true) ? 0 : 1});
                ends.add(new double[] {any.endX(), any.endZ(), cut(any, false) ? 0 : 1});
            }
            ends.sort(Comparator.comparingDouble((double[] e) -> e[0]).thenComparingDouble(e -> e[1]));
            double[] from = null, to = null;
            double most = 0;
            for (int i = 0; i < ends.size(); i++) for (int j = i + 1; j < ends.size(); j++) {
                double[] a = ends.get(i), b = ends.get(j);
                double apart = Math.hypot(b[0] - a[0], b[1] - a[1]), rank = apart < SAME ? 0 : 1e9 * (1 + a[2] + b[2]) + apart;
                if (rank <= most) continue;
                most = rank;
                from = a;
                to = b;
            }
            return new Road(from[0], from[1], to[0], to[1], any.kind(), dirt, true, any.oneWay(), any.layer(), 0, 0, info);
        }
    }

    private Road merged(Road road) {
        Road known = merged.get(road);
        if (known == null) merged.put(road, known = new Copies(road).line());
        return known;
    }

    /**
     * The line of the map that a piece is of, from its western end to its eastern one. Two of different kinds with the same
     * ends in the same layer are one as well.
     */
    Road line(Road road) {
        Road known = lines.get(road);
        if (known != null) return known;
        Road line = merged(road), best = line;
        for (Road r : near(line.x(), line.z())) {
            if (!r.bridge() || r.layer() != line.layer() || r.kind().equals(line.kind()) && r.oneWay() == line.oneWay() || !touches(r, line.x(), line.z())
                    || distance(r.x(), r.z(), line) >= CLOSE || distance(r.endX(), r.endZ(), line) >= CLOSE) continue;
            Road other = merged(r);
            if (starts(other, line.x(), line.z()) && ends(other, line.endX(), line.endZ()) && FIRST.compare(other, best) < 0) best = other;
        }
        lines.put(road, best);
        return best;
    }

    private static final Comparator<Road> FIRST = Comparator.comparingInt((Road r) -> -CityPlan.rank(r.kind())).thenComparing(CityPlan.ROAD_ORDER);

    // Putting the lines together ------------------------------------------------------------------

    /** What is at the end of a bridge: a street, the deck of another one, a joint where none goes on, or more bridge than is looked at. */
    private enum Stop { BANK, DECK, JOINT, FAR }

    /** A line on the way along a bridge. */
    private record Span(Road line, double x, double z, double endX, double endZ, double length) {
        Span(Road line, boolean forward) {
            this(line, forward ? line.x() : line.endX(), forward ? line.z() : line.endZ(), forward ? line.endX() : line.x(), forward ? line.endZ() : line.z(), CityDecks.length(line));
        }
        Span turned() { return new Span(line, endX, endZ, x, z, length); }
    }

    /** What a line comes to at one of its ends: the line that goes on, or how the bridge ends there, on what, and how high. */
    private record Joint(@Nullable Road next, Stop stop, @Nullable Road rest, double lift) {}

    private Joint joint(Road line, double x, double z) {
        List<Road> arms = new ArrayList<>(List.of(line));
        Road below = null;
        double least = CLOSE;
        boolean street = false, path = false;
        for (Road r : near(x, z)) {
            double off = distance(x, z, r);
            if (off >= CLOSE) continue;
            if (!r.bridge()) {
                if (r.layer() < 0 || !touches(r, x, z)) continue;
                if (CityPlan.rank(r.kind()) > 1) street = true;
                else path = true;
                continue;
            }
            Road arm = line(r);
            if (touches(arm, x, z)) {
                if (!arms.contains(arm)) arms.add(arm);
            } else if (arm.layer() == line.layer()) {
                // The end of a ramp on a deck whose line has no point there.
                off = distance(x, z, arm);
                if (off < least || off == least && below != null && CityPlan.ROAD_ORDER.compare(arm, below) < 0) {
                    least = off;
                    below = arm;
                }
            }
        }
        // A street that ends where bridges start is a bank, whichever way they go from there.
        if (street) return new Joint(null, Stop.BANK, null, 0);
        arms.sort(CityPlan.ROAD_ORDER);
        List<Road[]> pairs = new ArrayList<>();
        for (int i = 0; i < arms.size(); i++) for (int j = i + 1; j < arms.size(); j++)
            if (cos(arms.get(i), arms.get(j), x, z) >= -.5) pairs.add(new Road[] {arms.get(i), arms.get(j)});
        pairs.sort(Comparator.comparingDouble((Road[] p) -> -straight(p[0], p[1], x, z)));
        Set<Road> taken = new HashSet<>();
        for (Road[] pair : pairs) {
            if (taken.contains(pair[0]) || taken.contains(pair[1])) continue;
            Collections.addAll(taken, pair);
            if (pair[0].equals(line)) return new Joint(pair[1], null, null, 0);
            if (pair[1].equals(line)) return new Joint(pair[0], null, null, 0);
        }
        if (!pairs.isEmpty()) below = pairs.getFirst()[0];
        if (below != null) return new Joint(null, Stop.DECK, below, lift(line));
        if (arms.size() < 2 || path && CityPlan.rank(line.kind()) == 1) return new Joint(null, Stop.BANK, null, 0);
        return new Joint(null, Stop.JOINT, null, arms.stream().mapToDouble(CityDecks::lift).max().orElseThrow());
    }

    /** 1 where one line goes straight on into the other, -1 where it turns back. */
    private static double cos(Road a, Road b, double x, double z) {
        boolean first = starts(a, x, z), second = starts(b, x, z);
        double ax = (first ? a.endX() : a.x()) - x, az = (first ? a.endZ() : a.z()) - z, bx = (second ? b.endX() : b.x()) - x, bz = (second ? b.endZ() : b.z()) - z;
        return -(ax * bx + az * bz) / Math.hypot(ax, az) / Math.hypot(bx, bz);
    }

    /** How well one goes on into the other. */
    private static double straight(Road a, Road b, double x, double z) {
        return cos(a, b, x, z) + (a.kind().equals(b.kind()) ? .3 : 0) + (a.layer() == b.layer() ? .2 : 0) + (a.oneWay() == b.oneWay() ? .1 : 0);
    }

    /** The way along a bridge from one of its lines to both ends. */
    private final class Trace {
        final List<Span> spans = new ArrayList<>();
        final Joint[] stops = new Joint[2];
        boolean ring, cut;

        /** Goes on until the bridge is longer than {@code limit}, or with {@code each} for that far each way. */
        Trace(Road line, double limit, boolean each) {
            spans.add(new Span(line, true));
            double sum = spans.getFirst().length;
            for (int way = 1; way >= 0; way--) {
                for (double far = 0; ; ) {
                    if (each ? far > limit : sum > limit) {
                        cut = true;
                        stops[way] = new Joint(null, Stop.FAR, null, 0);
                        break;
                    }
                    Span span = way == 1 ? spans.getLast() : spans.getFirst().turned();
                    Joint joint = joint(span.line, span.endX, span.endZ);
                    stops[way] = joint;
                    if (joint.next == null) break;
                    if (joint.next.equals(line)) {
                        ring = true;
                        rotate();
                        return;
                    }
                    Span next = new Span(joint.next, starts(joint.next, span.endX, span.endZ));
                    sum += next.length;
                    far += next.length;
                    if (way == 1) spans.add(next);
                    else spans.addFirst(next.turned());
                }
                if (cut && !each) return;
            }
            if (backwards()) turn();
        }

        /** Whether the other way along is the one to take: from the western end, or from the end with the western neighbour. */
        private boolean backwards() {
            for (int i = 0, j = spans.size() - 1; j >= 0; i++, j--) {
                Span a = spans.get(i), b = spans.get(j);
                if (a.x != b.endX || a.z != b.endZ) return before(b.endX, b.endZ, a.x, a.z);
            }
            return false;
        }

        private void turn() {
            Collections.reverse(spans);
            spans.replaceAll(Span::turned);
            Collections.reverse(Arrays.asList(stops));
        }

        /** A ring starts at its westernmost joint. */
        private void rotate() {
            int first = 0;
            for (int i = 1; i < spans.size(); i++) if (before(spans.get(i).x, spans.get(i).z, spans.get(first).x, spans.get(first).z)) first = i;
            Collections.rotate(spans, -first);
            if (before(spans.getLast().x, spans.getLast().z, spans.getFirst().endX, spans.getFirst().endZ)) turn();
        }
    }

    // The whole bridge ----------------------------------------------------------------------------

    /** Another bridge below this one: at which block along this one, how far to each side of it, where, and how much it takes. */
    private record Below(Road line, int span, double s, double pad, double x, double z, int limit) {}

    /** For each of {@link #LIMITS} the least height over the streets below, at every block or less along a bridge, and the bridges below. */
    private record Crossed(double[][] clear, List<Below> below) {}

    /** Lowest top of a deck over a street: the deck is two blocks thick, over three to walk under. */
    private static int over(double level) { return ((int) Math.round(2 * level) + 1 >> 1) + 5; }

    private static double lift(Road r) { return 5 * Math.max(1, r.layer()); }

    final class Bridge {
        /** Metres of carriageway, 0 where each line keeps its own. */
        final double width;
        private final Span[] spans;
        private final double[] from;
        private final int[] first;
        private final double length;
        private final boolean whole, ring;
        private final Joint[] stops;
        private final Map<Road, Integer> places = new HashMap<>();
        /** At every block or less along the bridge: how far along, and the ground or water below. */
        private final double[] along, here;
        private volatile Crossed crossed;
        private final AtomicReferenceArray<double[]> rounds = new AtomicReferenceArray<>(ROUNDS + RESTS + 1);
        /** The last round, or 0 where it isn't known yet. */
        private volatile int last;

        private Bridge(Trace trace, boolean whole) {
            this.whole = whole;
            ring = trace.ring;
            stops = trace.stops;
            spans = trace.spans.toArray(Span[]::new);
            from = new double[spans.length + 1];
            first = new int[spans.length + 1];
            for (int i = 0; i < spans.length; i++) {
                places.put(spans[i].line, i);
                from[i + 1] = from[i] + spans[i].length;
                first[i + 1] = first[i] + Math.max(1, (int) Math.ceil(spans[i].length));
            }
            length = from[spans.length];
            along = new double[first[spans.length] + 1];
            here = new double[along.length];
            for (int i = 0; i < spans.length; i++) for (int k = first[i]; k <= first[i + 1]; k++) {
                double t = (k - first[i]) / (double) (first[i + 1] - first[i]);
                along[k] = from[i] + t * spans[i].length;
                here[k] = streets.smooth(spans[i].x + t * (spans[i].endX - spans[i].x), spans[i].z + t * (spans[i].endZ - spans[i].z));
            }
            width = whole ? width() : 0;
        }

        /** One width all along: what the map gives for the bridge, else that of the streets it joins, else what is usual. */
        private double width() {
            double tagged = 0, met = 0, usual = 0;
            for (Span span : spans) {
                if (CityPlan.rank(span.line.kind()) < 3) continue;
                if (CityStreets.sized(span.line)) tagged = Math.max(tagged, streets.metres(span.line));
                usual = Math.max(usual, streets.usual(span.line));
            }
            if (tagged > 0) return tagged;
            if (!ring) for (int e = 0; e < 2; e++) {
                Span span = spans[e == 0 ? 0 : spans.length - 1];
                double x = e == 0 ? span.x : span.endX, z = e == 0 ? span.z : span.endZ;
                for (Road r : near(x, z)) if (!r.bridge() && r.kind().equals(span.line.kind()) && r.oneWay() == span.line.oneWay()
                        && ramp(r) == ramp(span.line) && touches(r, x, z)) met = Math.max(met, streets.metres(r));
            }
            return met > 0 ? met : usual;
        }

        private static boolean ramp(Road r) { return r.info() != null && r.info().ramp(); }

        /** Metres of carriageway where a piece of the map is, 0 where that is only what is usual for its class in the open country. */
        double metres(Road road) { return width > 0 ? width : own(line(road)); }

        private double own(Road line) {
            return CityStreets.sized(line) ? streets.metres(line) : streets.usual(line);
        }

        private double radius(Road line) { return streets.deck(line, width > 0 ? width : own(line)).radius; }

        /** What lies below. Not looked for before a height is asked, since two bridges can each cross the other. */
        private Crossed crossed() {
            Crossed known = crossed;
            if (known != null) return known;
            Crossed made = new Crossed(new double[LIMITS.length][along.length], new ArrayList<>());
            for (double[] clear : made.clear) Arrays.fill(clear, Double.NEGATIVE_INFINITY);
            for (int i = 0; i < spans.length; i++) cross(i, made);
            return crossed = made;
        }

        private void cross(int i, Crossed found) {
            Span span = spans[i];
            double dx = (span.endX - span.x) / span.length, dz = (span.endZ - span.z) / span.length;
            double wide = streets.deck(span.line, width > 0 ? width : own(span.line)).extent;
            // The deck has round ends at its joints, for the bends, and straight ones at the banks.
            double[] deck = strip(0, 0, span.length, 0, wide, ring || i > 0 || stops[0].stop != Stop.BANK, ring || i < spans.length - 1 || stops[1].stop != Stop.BANK);
            Set<Road> seen = new HashSet<>();
            for (int[] cell : CityDecks.along(span.x, span.z, span.endX, span.endZ, wide)) for (Road low : cell(cell[0], cell[1])) {
                if (low.bridge()) {
                    if (low.layer() >= span.line.layer()) continue;
                    low = line(low);
                    if (holds(low, i)) continue;
                }
                if (!seen.add(low)) continue;
                double run = CityDecks.length(low), half = (low.bridge() ? whole(low).radius(low) : streets.radius(low)) + .25;
                double lx = (low.endX() - low.x()) / run, lz = (low.endZ() - low.z()) / run, cos = dx * lx + dz * lz, sin = dx * lz - dz * lx;
                double u = (low.x() - span.x) * dx + (low.z() - span.z) * dz, v = (low.z() - span.z) * dx - (low.x() - span.x) * dz;
                // Both carriageways, where they really lie over each other. One that only runs beside the deck isn't under it.
                double[] both = clip(strip(u, v, u + run * cos, v + run * sin, half, true, true), deck);
                if (both.length < 6) continue;
                double start = Double.MAX_VALUE, end = -Double.MAX_VALUE;
                for (int k = 0; k < both.length; k += 2) {
                    start = Math.min(start, both[k]);
                    end = Math.max(end, both[k]);
                }
                if (end - start < SAME) continue;
                // One that crosses right at an end leaves no room to climb over all of it.
                double cross = from[i] + (Math.abs(sin) >= .5 ? u - v * cos / sin : 0);
                boolean clear = Math.abs(sin) >= .5 && (ring || Math.min(cross, length - cross) >= ROOM);
                int limit = middle(i, u, v, cos, sin, run, wide) ? clear ? 0 : 1 : 2;
                if (!ring) for (int e = 0; e < 2; e++) {
                    Span last = spans[e == 0 ? 0 : spans.length - 1];
                    if (stops[e].stop != Stop.FAR && distance(e == 0 ? last.x : last.endX, e == 0 ? last.z : last.endZ, low) < Math.max(CLOSE, half / 2)) limit = 2;
                }
                int steps = Math.max(1, (int) Math.ceil((end - start) / 2));
                double pad = (end - start) / steps / 2 + .25;
                for (int k = 0; k <= steps; k++) {
                    double at = start + k * (end - start) / steps, s = from[i] + Math.clamp(at, 0, span.length);
                    double[] slice = slice(both, at);
                    double top = Double.NEGATIVE_INFINITY, last = Double.NaN;
                    for (double side : slice) {
                        double t = Math.clamp((at - u) * cos + (side - v) * sin, 0, run), x = low.x() + t * lx, z = low.z() + t * lz;
                        if (Math.abs(t - last) < .5) continue;
                        last = t;
                        if (low.bridge()) found.below.add(new Below(low, i, s, pad, x, z, limit));
                        else top = Math.max(top, over(streets.smooth(x, z)));
                    }
                    if (!low.bridge()) clear(found.clear[limit], s, pad, top);
                }
            }
        }

        /** Whether the middle of a street gets under the deck, and not only to the bank. */
        private boolean middle(int i, double u, double v, double cos, double sin, double run, double wide) {
            double low = ring || i > 0 ? 0 : CLOSE, high = spans[i].length - (ring || i < spans.length - 1 ? 0 : CLOSE), t1 = 0, t2 = run;
            if (Math.abs(sin) < 1e-9) {
                if (Math.abs(v) > wide) return false;
            } else {
                t1 = Math.max(t1, Math.min((-wide - v) / sin, (wide - v) / sin));
                t2 = Math.min(t2, Math.max((-wide - v) / sin, (wide - v) / sin));
            }
            if (Math.abs(cos) < 1e-9) return t1 <= t2 && u >= low && u <= high;
            return Math.max(t1, Math.min((low - u) / cos, (high - u) / cos)) <= Math.min(t2, Math.max((low - u) / cos, (high - u) / cos));
        }

        private void clear(double[] clear, double s, double pad, double top) {
            int k = Arrays.binarySearch(along, s - pad);
            for (k = Math.max(0, k < 0 ? -k - 2 : k); k < along.length; k++) {
                clear[k] = Math.max(clear[k], top);
                if (along[k] >= s + pad) break;
            }
        }

        /**
         * Whether a line is part of this bridge, as seen from one of its spans. Of a bridge that is too long to be built as a
         * whole each line knows only its surroundings, so there it has to be close by, which all of them see alike.
         */
        private boolean holds(@Nullable Road line, int span) {
            Integer place = line == null ? null : places.get(line);
            return place != null && (whole || Math.abs(from[place] - from[span]) < SIGHT / 2.0);
        }

        /** Whether an end of this bridge is on another one, close to a span of that. */
        private boolean restsOn(Bridge other, int span) {
            for (Joint stop : stops) if (stop != null && other.holds(stop.rest, span)) return true;
            return false;
        }

        /** The height of the deck along the bridge. Decks that depend on others take theirs from the round before. */
        private double[] heights(int round) {
            boolean alone = crossed().below.isEmpty() && (ring || stops[0].rest == null && stops[1].rest == null);
            int slot = alone ? 0 : Math.min(round, last());
            double[] known = rounds.get(slot);
            if (known == null) rounds.set(slot, known = solve(slot));
            return known;
        }

        /** A deck that rests on another one is done a round after it, so that it ends just where the other one is in the end. */
        private int last() {
            if (last == 0) last = ROUNDS + rests(RESTS);
            return last;
        }

        private int rests(int most) {
            int rests = 0;
            if (most > 0 && !ring) for (Joint stop : stops) if (stop.rest != null) rests = Math.max(rests, 1 + whole(stop.rest).rests(most - 1));
            return rests;
        }

        private double[] solve(int round) {
            int n = along.length;
            double[] bank = {Double.NaN, Double.NaN}, raised = new double[2];
            if (!ring) for (int e = 0; e < 2; e++) {
                Span span = spans[e == 0 ? 0 : spans.length - 1];
                Joint stop = stops[e];
                if (stop.stop == Stop.FAR) continue;
                raised[e] = stop.lift;
                bank[e] = stop.stop == Stop.DECK && round > 0
                        ? whole(stop.rest).height(stop.rest, e == 0 ? span.x : span.endX, e == 0 ? span.z : span.endZ, round - 1) : here[e == 0 ? 0 : n - 1] + raised[e];
            }
            // From bank to bank in a line, and up from it one block in five to the height of the layer. Where the layer changes
            // on the way, the deck climbs to the higher one before it gets there.
            double[] deck = new double[n];
            for (int i = 0; i < spans.length; i++) for (int k = first[i]; k <= first[i + 1]; k++) deck[k] = Math.max(deck[k], lift(spans[i].line));
            if (whole && !ring) {
                double low = bank[0] - raised[0], high = bank[1] - raised[1], rise = Math.clamp(.5 - Math.abs(high - low) / length, .02, RISE);
                // A ramp gets to the deck it joins, however short it is.
                rise = Math.max(rise, Math.abs(raised[1] - raised[0]) / length);
                deck[0] = Math.max(deck[0], raised[0]);
                deck[n - 1] = Math.max(deck[n - 1], raised[1]);
                spread(deck, rise);
                for (int k = 0; k < n; k++) deck[k] = low + along[k] / length * (high - low)
                        + Math.min(deck[k], Math.min(raised[0] + along[k] * rise, raised[1] + (length - along[k]) * rise));
            } else {
                for (int k = 0; k < n; k++) deck[k] += here[k];
                spread(deck, RISE);
                reach(deck, bank, RISE, RISE);
            }
            // Over the ground in between, as far as that can be reached from the banks. The rest is a cut.
            double[] over = new double[n];
            for (int k = 0; k < n; k++) over[k] = here[k] + 1;
            spread(over, STEEP);
            reach(over, bank, STEEP, STEEP);
            // And clear of the streets below, as steeply as it takes to get there from the bank.
            Crossed crossed = crossed();
            double[][] clear = new double[LIMITS.length][];
            for (int limit = 0; limit < clear.length; limit++) clear[limit] = crossed.clear[limit].clone();
            for (Below b : crossed.below) {
                Bridge other = whole(b.line);
                if (restsOn(other, other.places.get(b.line)) || other.restsOn(this, b.span)) continue;
                clear(clear[b.limit], b.s, b.pad, over(round == 0 ? streets.smooth(b.x, b.z) + lift(b.line) : other.height(b.line, b.x, b.z, round - 1)));
            }
            double[] top = new double[n], steep = {STEEP, STEEP};
            for (int k = 0; k < n; k++) {
                top[k] = Double.NEGATIVE_INFINITY;
                for (int limit = 0; limit < clear.length; limit++) if (clear[limit][k] > top[k] && reachable(clear[limit][k], k, bank, LIMITS[limit])) top[k] = clear[limit][k];
                for (int e = 0; e < 2; e++) {
                    double run = e == 0 ? along[k] : length - along[k];
                    if (run > 0 && run < SIGHT / 4.0 && !Double.isNaN(bank[e])) steep[e] = Math.max(steep[e], (top[k] - bank[e]) / run);
                }
            }
            // A street that touches the very end of a short bridge keeps its room there, and the deck starts with a step.
            double head = top[0], tail = top[n - 1];
            spread(top, STEEP);
            reach(top, bank, steep[0], steep[1]);
            top[0] = Math.max(top[0], head);
            top[n - 1] = Math.max(top[n - 1], tail);
            for (int k = 0; k < n; k++) deck[k] = Math.max(deck[k], Math.max(over[k], top[k]));
            return deck;
        }

        /** Whether the deck gets this high at a place without being steeper than that from either end. */
        private boolean reachable(double top, int k, double[] bank, double limit) {
            for (int e = 0; e < 2; e++) {
                double run = e == 0 ? along[k] : length - along[k];
                if (!Double.isNaN(bank[e]) && top > bank[e] + (run > 0 ? limit * run : limit > 1 && stops[e].stop == Stop.BANK ? limit : 0) + 1e-6) return false;
            }
            return true;
        }

        /** Raises what is beside a height so that none falls off more steeply than {@code slope}. */
        private void spread(double[] heights, double slope) {
            int n = heights.length;
            for (int turn = 0; turn < (ring ? 2 : 1); turn++) {
                if (ring) heights[0] = heights[n - 1] = Math.max(heights[0], heights[n - 1]);
                for (int k = 1; k < n; k++) heights[k] = Math.max(heights[k], heights[k - 1] - slope * (along[k] - along[k - 1]));
                if (ring) heights[0] = heights[n - 1];
                for (int k = n - 2; k >= 0; k--) heights[k] = Math.max(heights[k], heights[k + 1] - slope * (along[k + 1] - along[k]));
            }
        }

        private void reach(double[] heights, double[] bank, double first, double second) {
            for (int k = 0; k < heights.length; k++) {
                if (!Double.isNaN(bank[0])) heights[k] = Math.min(heights[k], bank[0] + first * along[k]);
                if (!Double.isNaN(bank[1])) heights[k] = Math.min(heights[k], bank[1] + second * (length - along[k]));
            }
        }

        /** Whether the deck ends at this end of a piece. */
        boolean ends(Road road, boolean start) {
            if (ring) return false;
            double x = start ? road.x() : road.endX(), z = start ? road.z() : road.endZ();
            Span head = spans[0], tail = spans[spans.length - 1];
            return CityDecks.at(x, z, head.x, head.z) && (stops[0].stop == Stop.BANK || stops[0].stop == Stop.DECK)
                    || CityDecks.at(x, z, tail.endX, tail.endZ) && (stops[1].stop == Stop.BANK || stops[1].stop == Stop.DECK);
        }

        /** The height of the deck at a column that a piece of the bridge covers. */
        double at(Road road, double x, double z) { return height(line(road), x, z, ROUNDS + RESTS); }

        private double height(Road line, double x, double z, int round) {
            double[] heights = heights(round);
            int own = places.get(line);
            // In a bend the spans that meet there share the columns between them, so the deck has no step on the inside.
            double nearest = away(own, x, z), here = Math.clamp(run(own, x, z), 0, spans[own].length);
            int low = own, high = own;
            for (double left = here; left < 24 && own - low < spans.length - 1 && (ring || low > 0); left += spans[Math.floorMod(low, spans.length)].length)
                nearest = Math.min(nearest, away(--low, x, z));
            for (double left = spans[own].length - here; left < 24 && high - own < spans.length - 1 && (ring || high < spans.length - 1); left += spans[Math.floorMod(high, spans.length)].length)
                nearest = Math.min(nearest, away(++high, x, z));
            double sum = 0, weight = 0;
            for (int i = low; i <= high; i++) {
                double w = 1 - (away(i, x, z) - nearest) / 3;
                if (w <= 0) continue;
                sum += w * w * height(heights, Math.floorMod(i, spans.length), run(i, x, z));
                weight += w * w;
            }
            return sum / weight;
        }

        private double away(int i, double x, double z) {
            Span s = spans[Math.floorMod(i, spans.length)];
            return distance(x, z, s.x, s.z, s.endX, s.endZ);
        }

        private double run(int i, double x, double z) {
            Span s = spans[Math.floorMod(i, spans.length)];
            return ((x - s.x) * (s.endX - s.x) + (z - s.z) * (s.endZ - s.z)) / s.length;
        }

        /** The height some way along a span, or past its end along the next one. */
        private double height(double[] heights, int i, double run) {
            double s = from[i] + run;
            s = ring ? s - Math.floor(s / length) * length : Math.clamp(s, 0, length);
            while (i > 0 && s < from[i]) i--;
            while (i < spans.length - 1 && s > from[i + 1]) i++;
            double k = Math.clamp((s - from[i]) / spans[i].length, 0, 1) * (first[i + 1] - first[i]);
            int low = Math.min((int) k, first[i + 1] - first[i] - 1);
            k -= low;
            return (1 - k) * heights[first[i] + low] + k * heights[first[i] + low + 1];
        }
    }

    // Where two carriageways overlap ---------------------------------------------------------------

    /** The outline of a strip of this half width around a line, as x and z in turn, with round or straight ends. */
    private static double[] strip(double x, double z, double endX, double endZ, double half, boolean roundStart, boolean roundEnd) {
        int corners = 6;
        double turn = Math.atan2(endZ - z, endX - x);
        double[] out = new double[4 * corners];
        for (int k = 0; k < 2 * corners; k++) {
            boolean end = k < corners;
            double angle = (end ? roundEnd : roundStart) ? Math.PI * (k % corners) / (corners - 1) : k % corners < corners / 2 ? 0 : Math.PI;
            angle += turn + (end ? -Math.PI / 2 : Math.PI / 2);
            out[2 * k] = (end ? endX : x) + half * Math.cos(angle);
            out[2 * k + 1] = (end ? endZ : z) + half * Math.sin(angle);
        }
        return out;
    }

    /** What two convex outlines have in common. */
    private static double[] clip(double[] shape, double[] by) {
        for (int i = 0; i < by.length && shape.length > 0; i += 2) {
            double ax = by[i], az = by[i + 1], ex = by[(i + 2) % by.length] - ax, ez = by[(i + 3) % by.length] - az;
            if (Math.hypot(ex, ez) < 1e-9) continue;
            double[] kept = new double[shape.length + 4];
            int n = 0;
            for (int k = 0; k < shape.length; k += 2) {
                double x = shape[k], z = shape[k + 1], u = shape[(k + 2) % shape.length], v = shape[(k + 3) % shape.length];
                double here = ex * (z - az) - ez * (x - ax), next = ex * (v - az) - ez * (u - ax);
                if (here >= 0) {
                    kept[n++] = x;
                    kept[n++] = z;
                }
                if (here >= 0 != next >= 0 && n + 2 <= kept.length) {
                    double t = here / (here - next);
                    kept[n++] = x + t * (u - x);
                    kept[n++] = z + t * (v - z);
                }
            }
            shape = Arrays.copyOf(kept, n);
        }
        return shape;
    }

    /** The two sides of a convex outline at this x. */
    private static double[] slice(double[] shape, double x) {
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (int k = 0; k < shape.length; k += 2) {
            double a = shape[k], u = shape[(k + 2) % shape.length], z = shape[k + 1], v = shape[(k + 3) % shape.length];
            if (Math.min(a, u) - 1e-6 > x || Math.max(a, u) + 1e-6 < x) continue;
            double t = Math.abs(u - a) < 1e-9 ? 0 : Math.clamp((x - a) / (u - a), 0, 1);
            low = Math.min(low, z + t * (v - z));
            high = Math.max(high, z + t * (v - z));
        }
        return new double[] {low, high};
    }
}
