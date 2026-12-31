package io.earthplatform.geography.globe;

import io.earthplatform.geography.RefusedDataException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * Elevation tiles with roads and railways taken out of the ground, for worlds without them.
 *
 * <p>The surveys have what was built for a road as ground: embankments, cuttings, the shelf cut into a hillside, and the decks
 * of bridges, which dam a valley. {@link RoadMap} says where the roads run, and their ground is then drawn anew from the
 * untouched ground on both sides, as the smoothest surface that meets it (Laplace's equation): a valley goes through under a
 * bridge, and a hillside's slope runs on through a shelf.
 *
 * <p>Only where a road left a mark. At steps along each road its own height is held against that surface, and the ground is
 * changed only where most of the steps within {@link #ALONG} agree that the road stands on a bank, lies in a cutting, or runs on
 * a shelf. Everything else comes back as it was, to the bit, and a tile without such a place is the source's own array.
 *
 * <p>What a road merely follows stays. Land that goes on falling away on both sides past the road's own banks is a ridge, land
 * that goes on rising is a valley ({@link #natural}). A bank with water near it on one side holds it back, as a dyke does, or is
 * the shore; one with water on both sides is a causeway or a dam, and its ground stays too: where it is a causeway
 * {@link BridgeWater} has water in its place. Nor does a dam go whose road the map has as a bridge. What is taken out beside
 * such a crest ends half-way to it.
 *
 * <p>A tile is worked out from itself, the pixels up to {@link #REACH} round it and the map, so it is the same whoever asks and
 * when. Each zoom is worked out from its own pixels, with the same measures in metres.
 */
public final class RoadlessGround implements GlobalElevation.Tiles {
    /** What a world pins to have its roads taken out of the ground. */
    public static final String ID = "roadless-v1";
    /** Coarsest zoom changed: a road's banks are no wider than one of its pixels. */
    public static final int FROM_ZOOM = 12;
    /** Metres past a road's edge within which its banks end. */
    static final double BANKS = 24;
    /** Metres past the pixels asked for within which anything can matter to them. */
    static final double REACH = 170;
    /** Metres along a road to each side over which its steps must agree, and the share of them that must. */
    static final double ALONG = 60, AGREE = 0.6;
    /** Metres a road must stand over, or lie under, the ground there would be without it. */
    static final double MARK = 0.8;
    /** Metres a road's banks may still be off the ground without it where they end. */
    static final double TOE = 0.2;
    /** Half the metres between two roads taken out within which the ground between them goes with them. */
    static final double BETWEEN = 25;
    /** Least share of a mark's height by which the land lies off the road on its lesser side: less is the edge of a bluff, or its foot. */
    static final double BOTH = 0.25;
    /** Slope from which a shelf can be told, and the share of it that a road's own cross-slope is at most. */
    static final double HILLSIDE = 0.08, LEVEL = 0.4;
    /** Share of a mark's height by which the land may go on falling, or rising, past the banks on both sides. */
    static final double GOES_ON = 0.35;
    /** Metres to each side within which water makes a bank a shore, a dyke or a causeway. */
    static final double WATER_NEAR = 300;
    /** Metres to a side within which water that stands higher than the ground on the other makes a bridge a dam. */
    static final double DAM_NEAR = 75;
    /** Overview the land cover is read at for that: pixels some 20 m wide, as a dyked creek may be hardly wider. */
    static final int WATER_OVERVIEW = 1;

    private static final int SIZE = TerrariumTileSource.TILE_SIZE;

    /** What was found along the roads of a tile, in steps of about a pixel. */
    static final class Found {
        int steps, banks, cuts, shelves, bridges, shores, causeways, dams, natural;
    }

    /** Stands for a tile that is the source's own, and for one that could not be judged for now. */
    private static final float[] SAME = new float[0], REFUSED = new float[0];

    /**
     * What one or more grounds of a world have worked out, under one limit: the changed tiles, a quarter of a megabyte each,
     * and which ones are the source's own, a few bytes each.
     */
    private static final class Shared {
        final LruMap<Long, float[]> changed = new LruMap<>(64);
        final LruMap<Long, Boolean> same = new LruMap<>(64);
        final int most;
        int grounds;
        Shared(int most) { this.most = most; }

        // Each map under its own lock, which is the one it is trimmed under when memory is short.
        float[] get(long key) {
            synchronized (changed) {
                float[] hit = changed.get(key);
                if (hit != null) return hit;
            }
            synchronized (same) { return same.get(key) != null ? SAME : null; }
        }

        void put(long key, float[] tile) {
            if (tile == SAME) synchronized (same) { same.putAndTrim(key, true, 8192); }
            else synchronized (changed) { changed.putAndTrim(key, tile, most); }
        }

        int kept() { synchronized (changed) { return changed.size(); } }
    }

    private final GlobalElevation.Tiles tiles;
    private final RoadMap map;
    private final BareEarth.Cover cover;
    private final Shared memory;
    private final int number;
    private final ConcurrentHashMap<Long, CompletableFuture<float[]>> making = new ConcurrentHashMap<>();
    /** How many refused files of the land cover have come since, and who is told, with that number, that it was given a tile made without one. */
    private final IntSupplier arrivals;
    private final IntConsumer lacks;
    /** Tiles whose land cover was refused, by the {@link #arrivals} then: until that moves on they keep their roads. */
    private final ConcurrentHashMap<Long, Integer> refused = new ConcurrentHashMap<>();
    private final ThreadLocal<boolean[]> lasting = ThreadLocal.withInitial(() -> new boolean[] {true});

    /**
     * @param cover the land cover as it is, with the bridges in it
     * @param lacks as for {@link BridgeWater}
     */
    public RoadlessGround(GlobalElevation.Tiles tiles, RoadMap map, WorldCoverSource cover, IntConsumer lacks) {
        this(tiles, map, (latitude, longitude) -> cover.certainCode(latitude, longitude, WATER_OVERVIEW),
                new Shared((int) Math.clamp(Runtime.getRuntime().maxMemory() / 256 / (256 << 10), 24, 128)), cover.arrivalCounter(), lacks);
    }

    /** @param cover the land cover at {@link #WATER_OVERVIEW} */
    RoadlessGround(GlobalElevation.Tiles tiles, RoadMap map, BareEarth.Cover cover, int kept) { this(tiles, map, cover, new Shared(kept), () -> 0, asOf -> {}); }

    RoadlessGround(GlobalElevation.Tiles tiles, RoadMap map, BareEarth.Cover cover, IntSupplier arrivals, IntConsumer lacks) { this(tiles, map, cover, new Shared(64), arrivals, lacks); }

    private RoadlessGround(GlobalElevation.Tiles tiles, RoadMap map, BareEarth.Cover cover, Shared memory, IntSupplier arrivals, IntConsumer lacks) {
        this.tiles = tiles;
        this.map = map;
        this.cover = cover;
        this.memory = memory;
        this.number = memory.grounds++;
        this.arrivals = arrivals;
        this.lacks = lacks;
    }

    /** The same for other tiles, within one memory. */
    public RoadlessGround of(GlobalElevation.Tiles others) { return new RoadlessGround(others, map, cover, memory, arrivals, lacks); }

    @Override public float[] tile(int zoom, int x, int y) {
        boolean[] lasting = this.lasting.get();
        lasting[0] = true;
        if (zoom < FROM_ZOOM) return tiles.tile(zoom, x, y);
        long key = (long) number << 62 | (long) zoom << 58 | (long) x << 29 | y;
        float[] known = memory.get(key);
        while (known == null) {
            Integer asOf = refused.isEmpty() ? null : refused.get(key);
            if (asOf == null || asOf != arrivals.getAsInt()) {
                known = RotatingCache.singleFlight(making, key, () -> make(key, zoom, x, y));
                if (known != REFUSED) break;
                asOf = refused.get(key);
                known = null;
                // Another thread has made it meanwhile, with what came in.
                if (asOf == null) continue;
            }
            lasting[0] = false;
            lacks.accept(asOf);
            known = SAME;
        }
        return known == SAME ? tiles.tile(zoom, x, y) : known;
    }

    /** How many changed tiles are in the memory of this ground and all that share it. */
    int kept() { return memory.kept(); }

    @Override public boolean lasting() { return lasting.get()[0]; }

    private float[] make(long key, int zoom, int x, int y) {
        float[] hit = memory.get(key);
        if (hit != null) return hit;
        // The map comes in beside the heights, not after them.
        map.early(zoom, x, y);
        float[] own = tiles.tile(zoom, x, y);
        int asOf = arrivals.getAsInt();
        float[] made;
        try { made = make(zoom, x, y, own, null); }
        catch (RefusedDataException missing) {
            if (Thread.currentThread().isInterrupted()) throw missing;
            refused.put(key, asOf);
            return REFUSED;
        }
        if (made == own) made = SAME;
        memory.put(key, made);
        refused.remove(key);
        return made;
    }

    /** Metres across a pixel in the middle of a tile. */
    static double pixelMetres(int zoom, int y) {
        double n = Math.PI * (1 - 2 * (y + 0.5) / (1 << zoom));
        return 2 * Math.PI * MercatorGrid.RADIUS / ((double) SIZE * (1 << zoom)) / Math.cosh(n);
    }

    /** One step along a road, in the tile's pixels from its north-west corner, and which way the road runs there. */
    private record Step(int road, double x, double y, double dx, double dy, double half, boolean graded, boolean bridge) {}

    /** A tile without its roads, or {@code own} itself where they left no mark. */
    float[] make(int zoom, int tx, int ty, float[] own, Found found) {
        double metre = 1 / pixelMetres(zoom, ty);
        int margin = Math.min(SIZE / 2, (int) Math.ceil(REACH * metre));
        List<RoadMap.Trace> paths = map.near(zoom, tx, ty, margin);
        if (paths.isEmpty()) return own;
        List<Step> steps = new ArrayList<>();
        double inside = Math.min(margin, (8 + BANKS + ALONG) * metre + 2);
        boolean touches = false;
        double most = (8 + BANKS) * metre + 2;
        int road = 0;
        for (RoadMap.Trace path : paths) {
            road++;
            double[] p = path.points();
            for (int i = 2; i < p.length; i += 2) {
                double x = p[i - 2], y = p[i - 1], ex = p[i] - x, ey = p[i + 1] - y, length = Math.hypot(ex, ey);
                if (length == 0) continue;
                int n = (int) Math.ceil(length);
                for (int k = 0; k < n; k++) {
                    double sx = x + ex * (k + 0.5) / n, sy = y + ey * (k + 0.5) / n;
                    if (sx < -inside || sy < -inside || sx > SIZE + inside || sy > SIZE + inside) continue;
                    steps.add(new Step(road, sx, sy, ex / length, ey / length, path.half(), path.graded(), path.bridge()));
                    touches |= sx > -most && sy > -most && sx < SIZE + most && sy < SIZE + most;
                }
            }
        }
        if (!touches) return own;
        return new Sheet(zoom, tx, ty, own, margin, metre, steps).made(found);
    }

    /** The tile with a margin, while it is worked on. */
    private final class Sheet {
        final int zoom, tx, ty, margin, side;
        final double metre;
        final float[] own, land;
        final List<Step> steps;

        Sheet(int zoom, int tx, int ty, float[] own, int margin, double metre, List<Step> steps) {
            this.zoom = zoom;
            this.tx = tx;
            this.ty = ty;
            this.own = own;
            this.margin = margin;
            this.metre = metre;
            this.steps = steps;
            this.side = SIZE + 2 * margin;
            this.land = new float[side * side];
            fill();
        }

        private void fill() {
            int across = 1 << zoom;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int x0 = Math.max(-margin, dx * SIZE), x1 = Math.min(SIZE + margin, (dx + 1) * SIZE);
                int y0 = Math.max(-margin, dy * SIZE), y1 = Math.min(SIZE + margin, (dy + 1) * SIZE);
                int ny = ty + dy;
                float[] from = dx == 0 && dy == 0 ? own : ny < 0 || ny >= across || !wanted(x0, y0, x1, y1) ? null
                        : tiles.tile(zoom, Math.floorMod(tx + dx, across), ny);
                for (int y = y0; y < y1; y++) {
                    int to = (y + margin) * side + x0 + margin;
                    if (from == null) Arrays.fill(land, to, to + x1 - x0, Float.NaN);
                    else System.arraycopy(from, (y - dy * SIZE) * SIZE + x0 - dx * SIZE, land, to, x1 - x0);
                }
            }
        }

        /** Whether a step looks at any of the pixels in a box. */
        private boolean wanted(int x0, int y0, int x1, int y1) {
            double far = 2 * (8 + BANKS) * metre + 2;
            for (Step s : steps) if (s.x > x0 - far && s.x < x1 + far && s.y > y0 - far && s.y < y1 + far) return true;
            return false;
        }

        float[] made(Found found) {
            boolean[] near = new boolean[side * side];
            for (Step s : steps) disk(near, s, s.half * metre + Math.max(1.5, BANKS * metre));
            float[] without = smooth(near);
            int n = steps.size();
            byte[] kind = new byte[n];
            // The steps within ALONG of each, by the square of the grid they fall in, and how many of them each kind of mark has.
            int[] all = new int[(side + 1) * (side + 1)], marked = new int[(side + 1) * (side + 1)];
            for (int i = 0; i < n; i++) {
                Step s = steps.get(i);
                kind[i] = mark(s, near, without);
                int at = cell(s);
                all[at]++;
                if (kind[i] > 0) marked[at]++;
            }
            sum(all);
            sum(marked);
            // A dyke does not end where the land cover misses the creek behind it for a few steps: the sides with water are taken together.
            byte[] wet = new byte[n];
            int[][] shore = new int[3][(side + 1) * (side + 1)];
            boolean[] holds = new boolean[n];
            List<Integer> bridges = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Step s = steps.get(i);
                if (kind[i] == BANK) {
                    int sides = water(s);
                    wet[i] = (byte) sides;
                    if (sides != 0) tally(shore[sides == 3 ? 1 : 0], s);
                } else if (kind[i] == BRIDGE) {
                    bridges.add(i);
                    if (holds[i] = holds(s, near, without)) tally(shore[2], s);
                }
            }
            for (int[] table : shore) if (table[0] > 0) sum(table);
            boolean[] cut = new boolean[side * side];
            List<Step> stay = new ArrayList<>(), banks = new ArrayList<>(), go = new ArrayList<>();
            int reach = Math.max(2, (int) Math.round(ALONG * metre));
            for (int i = 0; i < n; i++) {
                Step s = steps.get(i);
                boolean here = s.x >= 0 && s.y >= 0 && s.x < SIZE && s.y < SIZE;
                if (found != null && here) found.steps++;
                if (kind[i] == NONE) continue;
                if (kind[i] == NATURAL) {
                    if (found != null && here) found.natural++;
                    continue;
                }
                if (kind[i] != BRIDGE && (double) count(marked, s, reach) / count(all, s, reach) < AGREE && !agree(kind, i)) continue;
                if (kind[i] == BANK) {
                    int water = wet[i] != 0 ? wet[i] : count(shore[0], s, reach) > 0 ? 1 : count(shore[1], s, reach) > 0 ? 3 : 0;
                    if (water != 0) {
                        if (found != null && here) { if (water == 3) found.causeways++; else found.shores++; }
                        banks.add(s);
                        continue;
                    }
                }
                if (kind[i] == BRIDGE && count(shore[2], s, reach) > 0 && dam(s, bridges, holds, reach)) {
                    if (found != null && here) found.dams++;
                    stay.add(s);
                    continue;
                }
                if (found != null && here) switch (kind[i]) {
                    case BANK -> found.banks++;
                    case CUT -> found.cuts++;
                    case SHELF -> found.shelves++;
                    default -> found.bridges++;
                }
                disk(cut, s, reach(s, without));
                go.add(s);
            }
            if (go.isEmpty()) return own;
            join(cut, (int) Math.round(BETWEEN * metre));
            // A dam's road need not be mapped as a bridge; a causeway, with one water round it, is no dam.
            for (Step s : banks) if (holds(s, near, without)) stay.add(s);
            if (!stay.isEmpty()) spare(cut, stay, go);
            float[] anew = smooth(cut);
            float[] out = own.clone();
            boolean changed = false;
            for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
                int at = (y + margin) * side + x + margin;
                float was = own[y * SIZE + x];
                // Open sea stays exactly 0 and is left to the bathymetry.
                if (!cut[at] || was == 0) continue;
                float now = anew[at];
                if (now == was || Float.isNaN(now)) continue;
                out[y * SIZE + x] = now;
                changed = true;
            }
            return changed ? out : own;
        }

        /** Whether most of a bridge's own steps near one hold water back, whatever another bridge beside it does. */
        private boolean dam(Step s, List<Integer> bridges, boolean[] holds, int reach) {
            int all = 0, held = 0;
            for (int k : bridges) {
                Step t = steps.get(k);
                double x = t.x - s.x, y = t.y - s.y;
                if (Math.abs(x) > reach || Math.abs(y) > reach) continue;
                // The map has a bridge in pieces, which lie in line; no two decks lie closer than half a deck.
                if (t.road != s.road && (Math.abs(x * s.dy - y * s.dx) > Math.max(1, Math.max(s.half, t.half) * metre) || Math.abs(s.dx * t.dx + s.dy * t.dy) < 0.9)) continue;
                all++;
                if (holds[k]) held++;
            }
            return 2 * held > all;
        }

        /** Takes out of a mask the crests that stay, and of the ground between them and the roads that go what is nearer to them. */
        private void spare(boolean[] cut, List<Step> stay, List<Step> go) {
            boolean[] crest = new boolean[cut.length];
            float[] kept = new float[cut.length], gone = new float[cut.length];
            Arrays.fill(kept, Float.POSITIVE_INFINITY);
            Arrays.fill(gone, Float.POSITIVE_INFINITY);
            for (Step s : stay) {
                disk(crest, s, s.half * metre + 1);
                nearest(kept, s);
            }
            for (Step s : go) nearest(gone, s);
            for (int k = 0; k < cut.length; k++) if (crest[k] || kept[k] < gone[k]) cut[k] = false;
        }

        /** Lowers the squares of the distances to a road's line to that of one of its steps, as far as its banks reach. */
        private void nearest(float[] far, Step s) {
            double u = s.x - 0.5 + margin, v = s.y - 0.5 + margin, radius = s.half * metre + Math.max(1.5, BANKS * metre);
            for (int j = Math.max(0, (int) Math.ceil(v - radius)); j <= Math.min(side - 1, (int) Math.floor(v + radius)); j++)
                for (int i = Math.max(0, (int) Math.ceil(u - radius)); i <= Math.min(side - 1, (int) Math.floor(u + radius)); i++) {
                    double d = (i - u) * (i - u) + (j - v) * (j - v);
                    if (d <= radius * radius && d < far[j * side + i]) far[j * side + i] = (float) d;
                }
        }

        private static final byte NONE = 0, BANK = 1, CUT = 2, SHELF = 3, BRIDGE = 4, NATURAL = -1;

        /** What a road's ground is at one step, against the ground there would be without it. */
        private byte mark(Step s, boolean[] near, float[] without) {
            double own = at(land, s.x, s.y), ground = at(without, s.x, s.y);
            if (Double.isNaN(own) || Double.isNaN(ground)) return NONE;
            double over = own - ground;
            // Over the sea, which is 0 and no other height, what is left of a deck is low, and nothing natural is mapped as a bridge.
            if (s.bridge && ground == 0) return over > TOE ? BRIDGE : NONE;
            if (!s.graded && !s.bridge) return NONE;
            double nx = -s.dy, ny = s.dx, out = s.half * metre + Math.max(1.5, BANKS * metre) + 1;
            double a = side(s, nx, ny, out, near, without), b = side(s, -nx, -ny, out, near, without);
            double a2 = side(s, nx, ny, 2 * out, near, without), b2 = side(s, -nx, -ny, 2 * out, near, without);
            if (Double.isNaN(a + b + a2 + b2)) return NONE;
            double edge = Math.max(1, s.half * metre);
            double slope = (a - b) / (2 * out / metre), level = (at(land, s.x + nx * edge, s.y + ny * edge) - at(land, s.x - nx * edge, s.y - ny * edge)) / (2 * edge / metre);
            double least = Math.max(MARK / 2, BOTH * Math.abs(over));
            if (over >= MARK && own > Math.max(a, b) + least) return natural(over, a - a2, b - b2) ? NATURAL : s.bridge ? BRIDGE : BANK;
            if (s.bridge) return NONE;
            if (over <= -MARK && own < Math.min(a, b) - least) return natural(-over, a2 - a, b2 - b) ? NATURAL : CUT;
            // On a hillside a road is cut in on the one side and stands out on the other, so its middle may lie as the hill did.
            // The hill goes on up and down past it: a road along the edge or the foot of a bluff has level land on one side.
            double up = Math.max(a2, b2) - own, down = own - Math.min(a2, b2);
            if (Math.min(up, down) >= BOTH * Math.max(up, down) && Math.abs(slope) >= HILLSIDE && Math.abs(level) <= LEVEL * Math.abs(slope)
                    && (Math.abs(slope) - Math.abs(level)) * Math.max(s.half, edge / metre) + Math.abs(over) >= MARK) return SHELF;
            return NONE;
        }

        private static boolean natural(double high, double a, double b) { return Math.min(a, b) > GOES_ON * high; }

        /** The height beside a road, without any other road there. */
        private double side(Step s, double nx, double ny, double out, boolean[] near, float[] without) {
            double x = s.x + nx * out, y = s.y + ny * out;
            int i = (int) Math.floor(x) + margin, j = (int) Math.floor(y) + margin;
            if (i < 0 || j < 0 || i >= side || j >= side) return Double.NaN;
            return at(near[j * side + i] ? without : land, x, y);
        }

        /** Whether most of a road's own steps within {@link #ALONG} bear a mark, whatever lies beside it. */
        private boolean agree(byte[] kind, int i) {
            int road = steps.get(i).road, most = Math.max(2, (int) Math.round(ALONG * metre)), seen = 0, marks = 0;
            for (int k = Math.max(0, i - most); k <= Math.min(kind.length - 1, i + most); k++) {
                if (steps.get(k).road != road) continue;
                seen++;
                if (kind[k] > 0) marks++;
            }
            return seen >= most && marks >= AGREE * seen;
        }

        /**
         * Pixels from a road's line to where its banks run out into the ground there would be without it: the smooth surface,
         * or a straight line from side to side, which follows the bottom of a narrow valley better.
         */
        private double reach(Step s, float[] without) {
            double least = s.half * metre + 1.5, most = s.half * metre + Math.max(1.5, BANKS * metre);
            double a = at(land, s.x - s.dy * most, s.y + s.dx * most), b = at(land, s.x + s.dy * most, s.y - s.dx * most);
            double surface = least, line = least;
            for (int k = -1; k <= 1; k += 2) for (double d = most; d > least; d -= 0.5) {
                double x = s.x - s.dy * d * k, y = s.y + s.dx * d * k, own = at(land, x, y);
                if (surface < d && !(Math.abs(own - at(without, x, y)) < TOE)) surface = d;
                if (line < d && !(Math.abs(own - ((a + b) / 2 + (a - b) / 2 * d * k / most)) < TOE)) line = d;
            }
            double out = Math.min(surface, line);
            return out == least ? least : Math.min(most, out + 1);
        }

        /** On which sides of a road there is water near: 0 for none, 1 or 2 for one, 3 for both. */
        private int water(Step s) {
            int sides = 0;
            double world = SIZE * (double) (1L << zoom);
            for (int k = 0; k < 2; k++) for (double d = 15; d <= WATER_NEAR; d += 15) {
                double turn = k == 0 ? d * metre : -d * metre;
                double x = ((double) tx * SIZE + s.x - s.dy * turn) / world, y = ((double) ty * SIZE + s.y + s.dx * turn) / world;
                int code = cover.code(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y)))), x * 360 - 180);
                if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) continue;
                sides |= 1 << k;
                break;
            }
            return sides;
        }

        /**
         * Whether the ground a bridge stands on has water close by on one side that would run out over the other: a dam with its road
         * on piers, or on its crest. As {@link BridgeWater} has it: the sea on one side and a lake on the other, or two lakes, are held
         * apart however high they stand; one water on both sides is not; and where a tile that is lacking would tell, the ground stays.
         */
        private boolean holds(Step s, boolean[] near, float[] without) {
            RoadMap.Leaning reads = map.new Leaning();
            long one = body(s, -1, reads), other = body(s, 1, reads);
            if (reads.lacks || one != 0 && other != 0) return reads.lacks || one != other;
            if (at(without, s.x, s.y) == 0) return false;
            double world = SIZE * (double) (1L << zoom), out = 2 * (s.half + BANKS) * metre;
            for (int k = -1; k <= 1; k += 2) {
                // The lowest of it, as a high deck throws its height some way over the water beside it.
                double level = Double.POSITIVE_INFINITY;
                for (double d = s.half + BANKS + 3; d <= DAM_NEAR; d += 15) {
                    double x = s.x - s.dy * d * metre * k, y = s.y + s.dx * d * metre * k;
                    if (cover.code(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * ((double) ty * SIZE + y) / world)))), ((double) tx * SIZE + x) / world * 360 - 180) == WorldCoverSource.WATER)
                        level = Math.min(level, side(s, -s.dy * k, s.dx * k, d * metre, near, without));
                }
                if (level < Double.POSITIVE_INFINITY && level - side(s, s.dy * k, -s.dx * k, out, near, without) > BridgeWater.DAM) return true;
            }
            return false;
        }

        /** The first sea or lake that the map names to one side of a bridge, as near as water is looked for there; 0 for none. */
        private long body(Step s, int way, RoadMap.Leaning reads) {
            double world = SIZE * (double) (1L << zoom);
            for (double d = s.half + 5; d <= DAM_NEAR; d += 15) {
                double x = s.x - s.dy * d * metre * way, y = s.y + s.dx * d * metre * way;
                long body = map.water(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * ((double) ty * SIZE + y) / world)))), ((double) tx * SIZE + x) / world * 360 - 180, reads);
                if (body != 0) return body;
            }
            return 0;
        }

        private double at(float[] grid, double x, double y) {
            double u = x - 0.5 + margin, v = y - 0.5 + margin;
            int i = (int) Math.floor(u), j = (int) Math.floor(v);
            if (i < 0 || j < 0 || i >= side - 1 || j >= side - 1) return Double.NaN;
            double fx = u - i, fy = v - j;
            int k = j * side + i;
            return (grid[k] * (1 - fx) + grid[k + 1] * fx) * (1 - fy) + (grid[k + side] * (1 - fx) + grid[k + side + 1] * fx) * fy;
        }

        private void disk(boolean[] mask, Step s, double radius) {
            double u = s.x - 0.5 + margin, v = s.y - 0.5 + margin;
            for (int j = Math.max(0, (int) Math.ceil(v - radius)); j <= Math.min(side - 1, (int) Math.floor(v + radius)); j++) {
                double half = Math.sqrt(Math.max(0, radius * radius - (j - v) * (j - v)));
                int i0 = Math.max(0, (int) Math.ceil(u - half)), i1 = Math.min(side - 1, (int) Math.floor(u + half));
                if (i1 >= i0) Arrays.fill(mask, j * side + i0, j * side + i1 + 1, true);
            }
        }

        /** Closes the gaps between parts of a mask up to twice a number of pixels wide: the ground between a junction's roads. */
        private void join(boolean[] mask, int radius) {
            if (radius < 1) return;
            float[] far = away(mask, true);
            boolean[] wide = new boolean[mask.length];
            for (int k = 0; k < wide.length; k++) wide[k] = far[k] <= radius;
            far = away(wide, false);
            for (int k = 0; k < wide.length; k++) if (far[k] > radius) mask[k] = true;
        }

        /** Pixels to the nearest one of a mask that is set, or that is not, near enough: steps of 1 across and 1.4 aslant. */
        private float[] away(boolean[] mask, boolean set) {
            float[] far = new float[mask.length];
            for (int k = 0; k < far.length; k++) far[k] = mask[k] == set ? 0 : 1e6f;
            for (int j = 1; j < side - 1; j++) for (int i = 1; i < side - 1; i++) {
                int k = j * side + i;
                far[k] = Math.min(far[k], Math.min(Math.min(far[k - 1], far[k - side]) + 1, Math.min(far[k - side - 1], far[k - side + 1]) + 1.4f));
            }
            for (int j = side - 2; j > 0; j--) for (int i = side - 2; i > 0; i--) {
                int k = j * side + i;
                far[k] = Math.min(far[k], Math.min(Math.min(far[k + 1], far[k + side]) + 1, Math.min(far[k + side + 1], far[k + side - 1]) + 1.4f));
            }
            return far;
        }

        private int cell(Step s) {
            int i = Math.clamp((int) Math.floor(s.x) + margin, 0, side - 1), j = Math.clamp((int) Math.floor(s.y) + margin, 0, side - 1);
            return (j + 1) * (side + 1) + i + 1;
        }

        /** Counts a step in a table; the table's own first cell, which no step has, tells that there is one. */
        private void tally(int[] table, Step s) {
            table[cell(s)]++;
            table[0] = 1;
        }

        private void sum(int[] table) {
            int w = side + 1;
            table[0] = 0;
            for (int j = 1; j < w; j++) for (int i = 1; i < w; i++) table[j * w + i] += table[j * w + i - 1] + table[(j - 1) * w + i] - table[(j - 1) * w + i - 1];
        }

        private int count(int[] table, Step s, int reach) {
            int w = side + 1, i = (int) Math.floor(s.x) + margin, j = (int) Math.floor(s.y) + margin;
            int i0 = Math.clamp(i - reach, 0, side), i1 = Math.clamp(i + reach + 1, 0, side), j0 = Math.clamp(j - reach, 0, side), j1 = Math.clamp(j + reach + 1, 0, side);
            return table[j1 * w + i1] - table[j0 * w + i1] - table[j1 * w + i0] + table[j0 * w + i0];
        }

        /** The land with the pixels of a mask drawn anew as the smoothest surface that meets the rest of it. */
        private float[] smooth(boolean[] mask) {
            float[] out = land.clone();
            int[] pixels = new int[mask.length];
            int n = 0;
            // The outermost pixels are never drawn: each has its four neighbours.
            for (int j = 1; j < side - 1; j++) for (int i = 1; i < side - 1; i++) {
                int at = j * side + i;
                if (mask[at] && !Float.isNaN(land[at]) && !Float.isNaN(land[at - 1]) && !Float.isNaN(land[at + 1])
                        && !Float.isNaN(land[at - side]) && !Float.isNaN(land[at + side])) pixels[n++] = at;
            }
            // A start close to the answer: from the edge inwards, each ring the mean of what is known round it.
            boolean[] open = new boolean[mask.length];
            for (int k = 0; k < n; k++) open[pixels[k]] = true;
            int[] ring = Arrays.copyOf(pixels, n), next = new int[n];
            float[] value = new float[n];
            int left = n, rings = 0;
            while (left > 0) {
                rings++;
                int later = 0, now = 0;
                for (int k = 0; k < left; k++) {
                    int at = ring[k], known = 0;
                    float total = 0;
                    if (!open[at - 1]) { total += out[at - 1]; known++; }
                    if (!open[at + 1]) { total += out[at + 1]; known++; }
                    if (!open[at - side]) { total += out[at - side]; known++; }
                    if (!open[at + side]) { total += out[at + side]; known++; }
                    if (known == 0) ring[later++] = at;
                    else { next[now] = at; value[now++] = total / known; }
                }
                if (now == 0) break;
                for (int k = 0; k < now; k++) { out[next[k]] = value[k]; open[next[k]] = false; }
                left = later;
            }
            // The best step for a strip that many pixels wide: narrow ones settle in a few rounds.
            float over = (float) Math.min(OVER, 2 / (1 + Math.sin(Math.PI / (2 * rings + 1))));
            for (int round = 0; round < ROUNDS; round++) {
                float most = 0;
                for (int k = 0; k < n; k++) {
                    int at = pixels[k];
                    float change = over * (0.25f * (out[at - 1] + out[at + 1] + out[at - side] + out[at + side]) - out[at]);
                    out[at] += change;
                    most = Math.max(most, Math.abs(change));
                }
                if (most < SETTLED) break;
            }
            return out;
        }

        private static final int ROUNDS = 300;
        private static final float OVER = 1.8f, SETTLED = 0.002f;
    }
}
