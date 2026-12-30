package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.RotatingCache;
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
 * The bridges of streets-v4. The map has a bridge in pieces: it is cut where a tag changes and at the border of a map tile.
 * Here the pieces are put together again, bank to bank, and the whole bridge has one height profile and one width. Which
 * piece asks makes no difference, since at every joint the pieces that go on into each other are picked for the joint, not
 * for the one that asks.
 */
final class CityDecks {
    /** Blocks up to which a bridge is built as a whole. All pieces of a longer one follow the ground or water below them. */
    static final int LONGEST = 4096;
    /** How far along such a long bridge a piece looks. Nothing past that reaches it. */
    private static final int SIGHT = 1024;
    /** Decks that rest on or cross others are worked out in this many rounds. */
    private static final int ROUNDS = 5;
    /** Usual rise of a deck, and the rise to get over a street, in blocks a block. */
    private static final double RISE = .2, STEEP = 1 / 3.0;
    /** Pieces of one line from two map tiles are this close. */
    private static final double CLOSE = 1;
    private static final double SAME = .01;

    private final CityStreets streets;
    private final CityStreets.Query query;
    private final RotatingCache<Road, Bridge> pieces = new RotatingCache<>(2048);
    private final RotatingCache<Key, Bridge> bridges = new RotatingCache<>(512);

    CityDecks(CityStreets streets, CityStreets.Query query) {
        this.streets = streets;
        this.query = query;
    }

    void shed() {
        pieces.shed();
        bridges.shed();
    }

    private record Key(long x, long z, long endX, long endZ, int spans, String kind, int layer) {}

    /** The bridge a map piece belongs to. */
    Bridge of(Road road) {
        Bridge known = pieces.get(road);
        if (known != null) return known;
        Trace trace = new Trace(road, LONGEST, false);
        boolean whole = !trace.cut;
        if (!whole) trace = new Trace(road, SIGHT, true);
        Bridge made = new Bridge(trace, whole);
        if (!whole) {
            pieces.put(road, made);
            return made;
        }
        Bridge raced = bridges.putIfAbsent(made.key, made);
        if (raced != null) made = raced;
        for (Road piece : trace.members) pieces.put(piece, made);
        return made;
    }

    // Putting the pieces together -----------------------------------------------------------------

    private static double distance(double x, double z, double ax, double az, double bx, double bz) {
        double dx = bx - ax, dz = bz - az, t = Math.clamp(((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz), 0, 1);
        return Math.hypot(x - ax - t * dx, z - az - t * dz);
    }

    private static double distance(double x, double z, Road r) { return distance(x, z, r.x(), r.z(), r.endX(), r.endZ()); }

    private static double length(Road r) { return Math.hypot(r.endX() - r.x(), r.endZ() - r.z()); }

    private static boolean at(double x, double z, double px, double pz) { return Math.hypot(x - px, z - pz) < SAME; }

    /** Whether a piece is only a part of another, as the map's tiles have where they overlap. */
    private static boolean covered(Road part, Road whole) {
        return length(part) < length(whole) && distance(part.x(), part.z(), whole) < CLOSE && distance(part.endX(), part.endZ(), whole) < CLOSE;
    }

    /** Whether the map says that the line goes on past this end, which is so where a tile cuts it. */
    private static boolean cut(Road r, boolean start) { return (start ? r.before() : r.after()) > 99.9; }

    /** A bridge that touches a joint, seen from the joint. */
    private record Arm(Road road, double farX, double farZ) {
        double cos(Arm other, double x, double z) {
            double ax = farX - x, az = farZ - z, bx = other.farX - x, bz = other.farZ - z;
            return -(ax * bx + az * bz) / Math.hypot(ax, az) / Math.hypot(bx, bz);
        }
    }

    /** A straight stretch between two joints. */
    private record Span(Road road, double x, double z, double endX, double endZ, double length) {
        Span(Road road, double x, double z, double endX, double endZ) { this(road, x, z, endX, endZ, Math.hypot(endX - x, endZ - z)); }
        Span turned() { return new Span(road, endX, endZ, x, z, length); }
    }

    /** What is at the end of a bridge: a street, the deck of another one, a joint where none goes on, or more bridge than is looked at. */
    private enum Stop { BANK, DECK, JOINT, FAR }

    /** The way along a bridge from one of its pieces to both ends. */
    private final class Trace {
        private final Map<List<Double>, List<Road>> near = new HashMap<>();
        final Set<Road> members = new HashSet<>();
        final List<Span> spans = new ArrayList<>();
        final Stop[] stops = {Stop.BANK, Stop.BANK};
        final Road[] rests = new Road[2];
        boolean ring, cut;

        /** Goes on until the bridge is longer than {@code limit}, or with {@code each} for that far each way. */
        Trace(Road road, double limit, boolean each) {
            members.add(road);
            spans.add(new Span(road, road.x(), road.z(), road.endX(), road.endZ()));
            double[] far = {0, 0};
            for (int way = 1; way >= 0 && !ring && !cut; way--) {
                while (true) {
                    if (each ? far[way] > limit : spans.stream().mapToDouble(Span::length).sum() > limit) {
                        if (each) stops[way] = Stop.FAR;
                        else cut = true;
                        break;
                    }
                    int last = way == 1 ? spans.size() - 1 : 0;
                    Span span = way == 1 ? spans.get(last) : spans.get(last).turned();
                    Span next = next(span, way);
                    if (next == null) break;
                    boolean longer = next.x == span.x && next.z == span.z;
                    if (!longer && (members.contains(next.road) || covered(road, next.road))) {
                        ring = true;
                        break;
                    }
                    members.add(next.road);
                    far[way] += longer ? next.length - span.length : next.length;
                    Span turned = way == 1 ? next : next.turned();
                    if (longer) spans.set(last, turned);
                    else spans.add(way == 1 ? spans.size() : 0, turned);
                }
            }
            if (ring) rotate();
            else if (before(spans.getLast().endX, spans.getLast().endZ, spans.getFirst().x, spans.getFirst().z)) turn();
        }

        private static boolean before(double x, double z, double otherX, double otherZ) { return x < otherX || x == otherX && z < otherZ; }

        private void turn() {
            Collections.reverse(spans);
            spans.replaceAll(Span::turned);
            Collections.reverse(Arrays.asList(stops));
            Collections.reverse(Arrays.asList(rests));
        }

        /** A ring starts at its westernmost joint. */
        private void rotate() {
            int first = 0;
            for (int i = 1; i < spans.size(); i++) if (before(spans.get(i).x, spans.get(i).z, spans.get(first).x, spans.get(first).z)) first = i;
            Collections.rotate(spans, -first);
            if (!before(spans.getLast().x, spans.getLast().z, spans.getFirst().endX, spans.getFirst().endZ)) return;
            turn();
        }

        private List<Road> near(double x, double z) {
            return near.computeIfAbsent(List.of(x, z), p -> query.at((int) Math.floor(x), (int) Math.floor(z), 1).roads().stream()
                    .filter(r -> r.bridge() && length(r) >= SAME).sorted(CityPlan.ROAD_ORDER).toList());
        }

        /**
         * What follows the end of a span: the same span, longer, where only a map tile ended; the next one; or null at the
         * end of the bridge.
         */
        @Nullable private Span next(Span span, int way) {
            double x = span.endX, z = span.endZ;
            // The bridges that meet here, each once: the piece that goes on over the border of a tile stands for the one that is cut there.
            List<Arm> arms = new ArrayList<>(), all = new ArrayList<>();
            for (Road r : near(x, z)) {
                if (at(r.x(), r.z(), x, z)) all.add(new Arm(r, r.endX(), r.endZ()));
                else if (at(r.endX(), r.endZ(), x, z)) all.add(new Arm(r, r.x(), r.z()));
            }
            Map<Road, Arm> stands = new HashMap<>();
            all.sort(Comparator.comparingDouble((Arm a) -> -length(a.road)));
            for (Arm arm : all) {
                Arm whole = null;
                for (Arm other : arms) if (whole == null && (at(arm.farX, arm.farZ, other.farX, other.farZ)
                        || cut(arm.road, !at(arm.road.x(), arm.road.z(), x, z)) && covered(arm.road, other.road))) whole = other;
                if (whole == null) arms.add(whole = arm);
                stands.put(arm.road, whole);
            }
            Arm self = stands.get(span.road);
            if (arms.size() > 1 && self != null) {
                Arm partner = null, through = null;
                List<Arm[]> pairs = new ArrayList<>();
                for (int i = 0; i < arms.size(); i++) for (int j = i + 1; j < arms.size(); j++) pairs.add(new Arm[] {arms.get(i), arms.get(j)});
                pairs.sort(Comparator.comparingDouble((Arm[] p) -> -straight(p[0], p[1], x, z)));
                Set<Arm> taken = new HashSet<>();
                for (Arm[] pair : pairs) {
                    if (pair[0].cos(pair[1], x, z) < -.5 || taken.contains(pair[0]) || taken.contains(pair[1])) continue;
                    Collections.addAll(taken, pair);
                    if (through == null) through = pair[0];
                    if (pair[0] == self) partner = pair[1];
                    if (pair[1] == self) partner = pair[0];
                }
                if (partner == null) {
                    stops[way] = through == null ? Stop.JOINT : Stop.DECK;
                    rests[way] = through == null ? null : through.road;
                    return null;
                }
                Arm goes = partner;
                stands.forEach((road, arm) -> { if ((arm == goes || arm == self) && road != goes.road) members.add(road); });
                return new Span(goes.road, x, z, goes.farX, goes.farZ);
            }
            Road end = span.road;
            boolean start = Math.hypot(x - end.x(), z - end.z()) < Math.hypot(x - end.endX(), z - end.endZ());
            Span longer = null;
            for (Road r : near(x, z)) {
                if (r == end || r.equals(end) || distance(x, z, r) >= CLOSE || r.layer() != end.layer()) continue;
                if (!cut(end, start)) {
                    // The end of a ramp on a deck whose line has no point there.
                    if (!at(x, z, r.x(), r.z()) && !at(x, z, r.endX(), r.endZ()) && rests[way] == null) {
                        stops[way] = Stop.DECK;
                        rests[way] = r;
                    }
                    continue;
                }
                double cos = ((r.endX() - r.x()) * (end.endX() - end.x()) + (r.endZ() - r.z()) * (end.endZ() - end.z())) / length(r) / length(end);
                if (!r.kind().equals(end.kind()) || r.oneWay() != end.oneWay() || Math.abs(cos) < .998 && !covered(end, r)) continue;
                boolean far = Math.hypot(r.endX() - span.x, r.endZ() - span.z) > Math.hypot(r.x() - span.x, r.z() - span.z);
                Span more = new Span(r, span.x, span.z, far ? r.endX() : r.x(), far ? r.endZ() : r.z());
                if (more.length > (longer == null ? span.length : longer.length) + SAME) longer = more;
            }
            return longer;
        }

        /** How well one goes on into the other. */
        private static double straight(Arm a, Arm b, double x, double z) {
            return a.cos(b, x, z) + (a.road.kind().equals(b.road.kind()) ? .3 : 0) + (a.road.oneWay() == b.road.oneWay() ? .1 : 0);
        }
    }

    // The whole bridge ----------------------------------------------------------------------------

    /** Another bridge below this one: at which block along this one, how far to each side of it, and where. */
    private record Below(Road road, double s, double pad, double x, double z) {}

    /** The least height over the streets below, at every block or less along a bridge, and the bridges below. */
    private record Crossed(double[] clear, List<Below> below) {}

    /** Lowest top of a deck over a street: the deck is two blocks thick, over three to walk under. */
    private static int over(double level) { return ((int) Math.round(2 * level) + 1 >> 1) + 5; }

    private static double lift(Road r) { return 5 * Math.max(1, r.layer()); }

    final class Bridge {
        final Key key;
        /** Metres of carriageway, 0 where each piece keeps its own. */
        final double width;
        private final Span[] spans;
        private final double[] from;
        private final int[] first;
        private final double length;
        private final boolean whole, ring;
        private final Stop[] stops;
        private final Road[] rests;
        private final Set<Road> members;
        /** At every block or less along the bridge: how far along, and the ground or water below. */
        private final double[] along, here;
        private volatile Crossed crossed;
        private final AtomicReferenceArray<double[]> rounds = new AtomicReferenceArray<>(ROUNDS + 1);

        private Bridge(Trace trace, boolean whole) {
            this.whole = whole;
            ring = trace.ring;
            stops = trace.stops;
            rests = trace.rests;
            members = trace.members;
            spans = trace.spans.toArray(Span[]::new);
            from = new double[spans.length + 1];
            first = new int[spans.length + 1];
            for (int i = 0; i < spans.length; i++) {
                from[i + 1] = from[i] + spans[i].length;
                first[i + 1] = first[i] + Math.max(1, (int) Math.ceil(spans[i].length));
            }
            length = from[spans.length];
            Span start = spans[0], end = spans[spans.length - 1];
            key = new Key(Math.round(16 * start.x), Math.round(16 * start.z), Math.round(16 * end.endX), Math.round(16 * end.endZ), spans.length,
                    start.road.kind(), start.road.layer());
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
                if (CityPlan.rank(span.road.kind()) < 3) continue;
                if (CityStreets.sized(span.road)) tagged = Math.max(tagged, streets.metres(span.road));
                usual = Math.max(usual, streets.usual(span.road));
            }
            if (tagged > 0) return tagged;
            if (!ring) for (int e = 0; e < 2; e++) {
                Span span = spans[e == 0 ? 0 : spans.length - 1];
                double x = e == 0 ? span.x : span.endX, z = e == 0 ? span.z : span.endZ;
                for (Road r : streets.at(x, z)) if (!r.bridge() && r.kind().equals(span.road.kind()) && r.oneWay() == span.road.oneWay()
                        && (CityDecks.at(r.x(), r.z(), x, z) || CityDecks.at(r.endX(), r.endZ(), x, z))) met = Math.max(met, streets.metres(r));
            }
            return met > 0 ? met : usual;
        }

        /** What lies below. Not looked for before a height is asked, since two bridges can each cross the other. */
        private Crossed crossed() {
            Crossed known = crossed;
            if (known != null) return known;
            Crossed made = new Crossed(new double[along.length], new ArrayList<>());
            Arrays.fill(made.clear, Double.NEGATIVE_INFINITY);
            for (int i = 0; i < spans.length; i++) cross(i, made);
            return crossed = made;
        }

        private void cross(int i, Crossed found) {
            Span span = spans[i];
            double dx = (span.endX - span.x) / span.length, dz = (span.endZ - span.z) / span.length;
            double wide = streets.deck(span.road, width).extent;
            Set<Road> seen = new HashSet<>();
            int boxes = (int) Math.ceil(span.length / 128);
            for (int box = 0; box < boxes; box++) {
                double a = box * span.length / boxes, b = (box + 1) * span.length / boxes;
                double x1 = span.x + Math.min(a * dx, b * dx), z1 = span.z + Math.min(a * dz, b * dz);
                int size = (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dz)) * (b - a)) + 2;
                for (Road low : query.at((int) Math.floor(x1), (int) Math.floor(z1), size).roads()) {
                    double run = length(low);
                    if (low.bridge() && low.layer() >= span.road.layer() || run < SAME || members.contains(low) || !seen.add(low)) continue;
                    double half = streets.radius(low) + 1;
                    // A bridge that starts in the middle of a street, or at its end, doesn't cross it.
                    if (!ring && !low.bridge() && Math.min(distance(spans[0].x, spans[0].z, low),
                            distance(spans[spans.length - 1].endX, spans[spans.length - 1].endZ, low)) < Math.max(CLOSE, half / 2)) continue;
                    double lx = (low.endX() - low.x()) / run, lz = (low.endZ() - low.z()) / run;
                    double cos = dx * lx + dz * lz, sin = dx * lz - dz * lx;
                    double u = (low.x() - span.x) * dx + (low.z() - span.z) * dz, v = (low.z() - span.z) * dx - (low.x() - span.x) * dz;
                    double pad = half * Math.abs(sin);
                    // One that runs along a bridge is only under it where its middle is.
                    double side = wide + Math.max(1, half * Math.abs(cos) * Math.clamp(5 * Math.abs(sin) - .5, 0, 1)), t1 = 0, t2 = run;
                    if (Math.abs(sin) < 1e-9) {
                        if (Math.abs(v) > side) continue;
                    } else {
                        t1 = Math.max(t1, Math.min((-side - v) / sin, (side - v) / sin));
                        t2 = Math.min(t2, Math.max((-side - v) / sin, (side - v) / sin));
                    }
                    if (Math.abs(cos) < 1e-9) {
                        if (u < -pad || u > span.length + pad) continue;
                    } else {
                        t1 = Math.max(t1, Math.min((-pad - u) / cos, (span.length + pad - u) / cos));
                        t2 = Math.min(t2, Math.max((-pad - u) / cos, (span.length + pad - u) / cos));
                    }
                    if (t1 > t2) continue;
                    int steps = (int) Math.ceil((t2 - t1) / 2);
                    for (int k = 0; k <= steps; k++) {
                        double t = steps == 0 ? t1 : t1 + k * (t2 - t1) / steps, x = low.x() + t * lx, z = low.z() + t * lz;
                        double s = from[i] + u + t * cos, reach = pad + Math.abs(cos);
                        // Nor is the middle of a street under the deck where it only gets to the bank.
                        if (!ring && (s < CLOSE || s > length - CLOSE)) continue;
                        if (low.bridge()) found.below.add(new Below(low, s, reach, x, z));
                        else clear(found.clear, s, reach, over(streets.smooth(x, z)));
                    }
                }
            }
        }

        private void clear(double[] clear, double s, double pad, double top) {
            int k = Arrays.binarySearch(along, s - pad);
            for (k = Math.max(0, k < 0 ? -k - 2 : k); k < along.length; k++) {
                clear[k] = Math.max(clear[k], top);
                if (along[k] >= s + pad) break;
            }
        }

        private boolean restsOn(Bridge other) {
            for (Road rest : rests) if (rest != null && of(rest).key.equals(other.key)) return true;
            return false;
        }

        /** The height of the deck along the bridge. Decks that depend on others take theirs from the round before. */
        private double[] heights(int round) {
            boolean alone = crossed().below.isEmpty() && rests[0] == null && rests[1] == null;
            int slot = alone ? 0 : round;
            double[] known = rounds.get(slot);
            if (known == null) rounds.set(slot, known = solve(round));
            return known;
        }

        private double[] solve(int round) {
            int n = along.length;
            double[] bank = {Double.NaN, Double.NaN}, raised = new double[2];
            if (!ring) for (int e = 0; e < 2; e++) {
                Span span = spans[e == 0 ? 0 : spans.length - 1];
                if (stops[e] == Stop.FAR) continue;
                bank[e] = here[e == 0 ? 0 : n - 1];
                if (stops[e] == Stop.BANK) continue;
                raised[e] = lift(span.road);
                bank[e] = stops[e] == Stop.DECK && round > 0
                        ? of(rests[e]).at(rests[e], e == 0 ? span.x : span.endX, e == 0 ? span.z : span.endZ, round - 1) : bank[e] + raised[e];
            }
            // From bank to bank in a line, and up from it one block in five to the height of the layer. Where the layer changes
            // on the way, the deck climbs to the higher one before it gets there.
            double[] deck = new double[n];
            for (int i = 0; i < spans.length; i++) for (int k = first[i]; k <= first[i + 1]; k++) deck[k] = Math.max(deck[k], lift(spans[i].road));
            if (whole && !ring) {
                double low = bank[0] - raised[0], high = bank[1] - raised[1], rise = Math.clamp(.5 - Math.abs(high - low) / length, .02, RISE);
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
            double[] top = crossed.clear.clone();
            for (Below b : crossed.below) {
                Bridge other = of(b.road);
                if (other.key.equals(key) || restsOn(other) || other.restsOn(this)) continue;
                clear(top, b.s, b.pad, over(round == 0 ? streets.smooth(b.x, b.z) + lift(b.road) : other.at(b.road, b.x, b.z, round - 1)));
            }
            double[] steep = {STEEP, STEEP};
            for (int k = 0; k < n; k++) for (int e = 0; e < 2; e++) {
                double run = e == 0 ? along[k] : length - along[k];
                if (run > 0 && run < SIGHT / 4.0 && !Double.isNaN(bank[e])) steep[e] = Math.max(steep[e], (top[k] - bank[e]) / run);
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
            return CityDecks.at(x, z, head.x, head.z) && (stops[0] == Stop.BANK || stops[0] == Stop.DECK)
                    || CityDecks.at(x, z, tail.endX, tail.endZ) && (stops[1] == Stop.BANK || stops[1] == Stop.DECK);
        }

        /** The height of the deck at a column that a piece of the bridge covers. */
        double at(Road road, double x, double z) { return at(road, x, z, ROUNDS); }

        private double at(Road road, double x, double z, int round) {
            double[] heights = heights(round);
            int own = 0;
            double middleX = (road.x() + road.endX()) / 2, middleZ = (road.z() + road.endZ()) / 2, best = Double.MAX_VALUE;
            for (int i = 0; i < spans.length && spans.length > 1; i++) {
                double d = distance(middleX, middleZ, spans[i].x, spans[i].z, spans[i].endX, spans[i].endZ);
                if (d < best) {
                    best = d;
                    own = i;
                }
            }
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
}
