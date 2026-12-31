package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;

/**
 * How far a town's water lies from the sea, by water, in worlds pinned to {@code earth.shore=v2}.
 *
 * <p>The sea is told on samples 64 blocks apart, and docks and canals narrower than that were the sea's only near one of
 * them. Past that they took the height the elevation tiles read there, between ships and sheds, and stood up to four
 * blocks over the harbour they open on, behind steps as straight as the samples' cells. Here the way from the sea is
 * followed over points {@value #STEP} blocks apart, and {@link #slack} says how far from the sea's level water may stand
 * there: not at all for {@value #LEVEL} blocks, then ever more, so a canal that runs on inland climbs to its own level.
 *
 * <p>The way starts at the sea's samples and never crosses dry ground, not even a lock's gates between two points. A lake
 * with a level of its own ends it, and near the lake water may stand as high as the lake does. Water more than
 * {@link EarthGenerator#TIDAL} blocks over the sea is a river: it keeps its level but for its mouth, where it climbs from the
 * sea a block for each {@value #RAMP} blocks at first, and then for each {@value #STEP}.
 *
 * <p>Water the sea does not reach has the sea's level too where it lies beside the sea and little over it, and past that its
 * own, behind the same straight steps. In a town it climbs from the one to the other as a river's mouth does. It is never
 * raised, for a polder's canals lie under the sea.
 *
 * <p>Only towns have docks. A way starts within {@value #NEAR} blocks of the sea in a town, and ground outside one makes it
 * {@value #WILD} times as long, so natural coasts keep their creeks. The answer at a place depends on the maps alone.
 */
final class EarthDocks {
    /** What is needed of the world. */
    interface World {
        /** The cover's code at a block, rivers being water. */
        int cover(int x, int z);
        /** Whether one of the sea's samples is the sea. */
        boolean sea(int sx, int sz);
        /** Blocks a water column stands over the sea by the older rules, plus {@link #HELD} in a lake with one level. */
        int level(int x, int z);
        /** Whether the sea lies near a block, water or land between. */
        boolean beside(int x, int z);
        /** Throws, as for any missing data, if the land cover of a rectangle is unknown because its server refused it. */
        void known(int x0, int z0, int x1, int z1);
        /** As {@link io.earthplatform.minecraft.cubic.gen.SurfaceGenerator}'s: a mark on what this thread has lacked, and the test of what it made since. */
        default long lackMark() { return 0; }
        @Nullable default BooleanSupplier lackedSince(long mark) { return null; }
    }

    /** A tile's points, and where some of its water was placed for want of data, the test of whether it may still be used. */
    private record Tile(byte[] steps, @Nullable BooleanSupplier good) {
        boolean stands() { return good == null || good.getAsBoolean(); }
    }

    /** Added to the level of a lake that has one of its own. */
    static final int HELD = 1 << 20;

    /** Blocks between points, points across a tile, blocks between the sea's samples, and points between them. */
    static final int STEP = 8, TILE = 128, SAMPLE = 64, EVERY = SAMPLE / STEP;
    /** Blocks by water from the sea within which a town's water is the sea's, and from there on the blocks at the sea's own level. */
    static final int NEAR = 256, LEVEL = 640;
    /** Blocks past those for each of the first {@value #GENTLE} blocks of height. */
    static final int RAMP = 16, GENTLE = 8;
    /** Most blocks from the sea's level that {@link #slack} ever speaks of, and farthest a way is followed, in steps. */
    static final int MOST = 24;
    private static final int CLIMB = GENTLE * RAMP / STEP + MOST - GENTLE, REACH = LEVEL / STEP + CLIMB;
    private static final int WILD = 3;
    /** Highest lake, in blocks over or under the sea, whose level the water beside it is let stand at; it counts a block less each two points on. */
    private static final int LAKE = 12;
    /** Most blocks a step of a climb wanders from its place, away from the sea. */
    private static final int WANDER = 20;
    /** Blocks between the points a town is told on, and how many each way: half of the land built up, with some land at all. */
    private static final int BLOCK = 16, TOWN = 12, TOWN_ACROSS = 2 * TOWN + 1, TOWN_LAND = TOWN_ACROSS * TOWN_ACROSS / 16;
    /** Points kept round a tile, so a column at its edge finds the points beside it. */
    private static final int EDGE = 2, KEPT = TILE + 2 * EDGE;
    /** Points round a tile that its answers can depend on, a whole number of the sea's samples. */
    private static final int MARGIN = Mth.roundToward(EDGE + 2 * LAKE + REACH + NEAR / STEP + 1, EVERY), SPAN = TILE + 2 * MARGIN;
    /** Blocks past those that tell whether a sample is the sea: a cell of samples and the ones round it. */
    private static final int EVIDENCE = 2 * EarthGenerator.WATER_CELL;
    /** Neither the sea nor joined to it; and joined to it outside any town. */
    private static final byte FAR = -1, WILDS = -2;
    private static final byte[] NONE = new byte[0];

    private final World world;
    /** By tile, the steps from the sea at each point, {@link #FAR} on land and beyond reach; then how high a lake near lets it
     * stand; then the steps from water that has the sea's level only for lying beside it. */
    private final HydroCache<Tile> tiles = new HydroCache<>(256);
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> inFlight = new ConcurrentHashMap<>();

    EarthDocks(World world) { this.world = world; }

    void shed() { tiles.shed(); }

    /**
     * The most blocks a column's water may stand over the sea's level, or under it; {@link Integer#MAX_VALUE} where no dock
     * is near.
     */
    int slack(int x, int z, boolean over) { return slack(x, z, 1, Double.POSITIVE_INFINITY, over); }

    /** As {@link #slack} under the sea's level, for the water just beside a land column. */
    int beside(int x, int z) { return slack(x, z, EDGE, 2.25 * STEP, false); }

    private int slack(int x, int z, int round, double within, boolean over) {
        int px = Math.floorDiv(x, STEP), pz = Math.floorDiv(z, STEP), tx = Math.floorDiv(px, TILE), tz = Math.floorDiv(pz, TILE);
        byte[] steps = tile(tx, tz);
        if (steps == NONE) return Integer.MAX_VALUE;
        double nearest = Double.POSITIVE_INFINITY;
        int lake = 0;
        for (int j = -round; j <= round; j++) for (int i = -round; i <= round; i++) {
            int k = (pz + j - tz * TILE + EDGE) * KEPT + px + i - tx * TILE + EDGE;
            int far = steps[k], beside = over ? steps[2 * KEPT * KEPT + k] : FAR;
            if (far < 0 && beside < 0) continue;
            double off = Math.hypot((px + i + 0.5) * STEP - x - 0.5, (pz + j + 0.5) * STEP - z - 0.5);
            if (off > within) continue;
            if (far >= 0) nearest = Math.min(nearest, far * STEP + off);
            if (beside >= 0) nearest = Math.min(nearest, LEVEL + beside * STEP + off);
            lake = Math.max(lake, steps[KEPT * KEPT + k]);
        }
        return nearest == Double.POSITIVE_INFINITY ? Integer.MAX_VALUE : Math.max(lake, height(nearest, x, z));
    }

    /** Whether water at a column is joined to the sea by water, in a town or near one. */
    boolean joined(int x, int z) {
        int px = Math.floorDiv(x, STEP), pz = Math.floorDiv(z, STEP), tx = Math.floorDiv(px, TILE), tz = Math.floorDiv(pz, TILE);
        byte[] steps = tile(tx, tz);
        if (steps == NONE) return false;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++)
            if (steps[(pz + j - tz * TILE + EDGE) * KEPT + px + i - tx * TILE + EDGE] != FAR) return true;
        return false;
    }

    /** Up to {@value #WANDER} blocks of way more before a step in the water, so it runs in curves and not along the points. */
    private static double wander(int x, int z) {
        return WANDER / 4.0 * (2 + Math.sin(x / 13.0 + 1.7 * Math.sin(z / 17.0)) + Math.sin(z / 11.0 + 1.9 * Math.sin(x / 19.0)));
    }

    /** Blocks water may stand from the sea's level, so many blocks of way from it. */
    private static int height(double way, int x, int z) {
        double over = way - LEVEL - wander(x, z);
        return over <= 0 ? 0 : Mth.ceil(over <= GENTLE * RAMP ? over / RAMP : GENTLE + (over - GENTLE * RAMP) / STEP);
    }

    private byte[] tile(int tx, int tz) {
        long key = HashCommon.mix((long) tx << 32 | tz & 0xFFFFFFFFL);
        Tile known = tiles.get(key);
        if (known != null && known.stands()) return known.steps;
        Tile made = EarthGenerator.singleFlight(inFlight, key, () -> {
            Tile again = tiles.get(key);
            if (again != null && again.stands()) return again;
            long mark = world.lackMark();
            byte[] steps = new Reading(tx, tz).read();
            Tile fresh = new Tile(steps, world.lackedSince(mark));
            tiles.put(key, fresh);
            return fresh;
        });
        // Asked for its own sake: it notes that what this thread is making lacks the data too.
        if (made.good != null) made.good.getAsBoolean();
        return made.steps;
    }

    /** One tile being made: points round it that a way of full length can come from. */
    private final class Reading {
        private static final byte UNKNOWN = 0, WET = 1, DRY = 2, SEA = 3;
        private static final int UNREAD = Integer.MIN_VALUE, WIDE = SPAN * STEP / BLOCK + 2 * TOWN;

        final int x0, z0;
        /** Which of the sea's samples in the window, and one more all round, are the sea. */
        final boolean[] sea = new boolean[(SPAN / EVERY + 2) * (SPAN / EVERY + 2)];
        final byte[] wet = new byte[SPAN * SPAN];
        final int[] levels = new int[SPAN * SPAN];
        /** Whether each point is open to the next one east, in two bits, and south, in two more: not asked yet, open or shut. */
        final byte[] ways = new byte[SPAN * SPAN];
        /** Land and built-up land north and west of each of the town's points, to count any box of them at once. */
        final int[] land = new int[(WIDE + 1) * (WIDE + 1)], built = new int[land.length];

        Reading(int tx, int tz) {
            x0 = tx * TILE - MARGIN;
            z0 = tz * TILE - MARGIN;
            Arrays.fill(levels, UNREAD);
        }

        byte[] read() {
            int beyond = EVIDENCE + TOWN * BLOCK;
            world.known(x0 * STEP - beyond, z0 * STEP - beyond, (x0 + SPAN) * STEP + beyond, (z0 + SPAN) * STEP + beyond);
            int across = SPAN / EVERY + 2;
            boolean any = false;
            for (int k = 0; k < sea.length; k++) any |= sea[k] = world.sea(x0 / EVERY - 1 + k % across, z0 / EVERY - 1 + k / across);
            if (!any) return NONE;
            // Where a sample and all those round it are the sea, the points between are too, and are not read one by one.
            for (int j = 1; j < across - 1; j++) for (int i = 1; i < across - 1; i++) {
                boolean open = true;
                for (int b = -1; b <= 1 && open; b++) for (int a = -1; a <= 1; a++) if (!sea[(j + b) * across + i + a]) { open = false; break; }
                if (!open) continue;
                for (int b = 0; b < EVERY; b++) for (int a = 0; a < EVERY; a++) {
                    int k = ((j - 1) * EVERY + b) * SPAN + (i - 1) * EVERY + a;
                    wet[k] = SEA;
                    levels[k] = 0;
                }
            }
            if (!towns()) return NONE;

            byte[] near = near(across), far = new byte[SPAN * SPAN], beside = new byte[SPAN * SPAN], lake = new byte[SPAN * SPAN];
            IntArrayList[] at = lists(REACH), climbs = lists(CLIMB), held = lists(LAKE + 1);
            for (int k = 0; k < near.length; k++) if (near[k] != FAR && town(k)) at[0].add(k);
            follow(at, far, LEVEL / STEP + 1, held);
            int from = MARGIN - EDGE - 2 * LAKE - CLIMB;
            for (int j = from; j < SPAN - from; j++) for (int i = from; i < SPAN - from; i++) {
                int k = j * SPAN + i;
                if (town(k) && wet(k) && tidal(k) && level(k) >= 0 && world.beside(x(k), z(k))) climbs[0].add(k);
            }
            follow(climbs, beside, 1, held);
            // From the lakes' shores the leave to stand as high as they do wears off, half a block to a point.
            for (int height = LAKE; height > 0; height--) {
                IntArrayList now = held[height];
                for (int half = 0; half < 2; half++) {
                    IntArrayList then = half == 0 ? new IntArrayList() : held[height - 1];
                    for (int q = 0; q < now.size(); q++) {
                        int k = now.getInt(q);
                        if (lake[k] >= height && half == 0) continue;
                        lake[k] = (byte) Math.max(lake[k], height);
                        for (int n = 0; n < 4; n++) {
                            int to = next(k, n);
                            if (to >= 0 && (far[to] != FAR || beside[to] != FAR) && lake[to] < height) then.add(to);
                        }
                    }
                    now = then;
                }
            }
            byte[] kept = new byte[3 * KEPT * KEPT];
            any = false;
            for (int j = 0; j < KEPT; j++) for (int i = 0; i < KEPT; i++) {
                int k = (j + MARGIN - EDGE) * SPAN + i + MARGIN - EDGE, to = j * KEPT + i;
                kept[to] = far[k] != FAR ? far[k] : near[k] != FAR ? WILDS : FAR;
                kept[KEPT * KEPT + to] = lake[k];
                kept[2 * KEPT * KEPT + to] = beside[k];
                any |= kept[to] != FAR || beside[k] != FAR;
            }
            return any ? kept : NONE;
        }

        /**
         * Fills {@code far} with the steps by water from the points at 0, a list for each number of steps. A river's are at
         * least {@code river}. Points beside a lake go to {@code held} by its height.
         */
        private void follow(IntArrayList[] at, byte[] far, int river, IntArrayList[] held) {
            Arrays.fill(far, FAR);
            for (int d = 0; d < at.length; d++) for (int q = 0; q < at[d].size(); q++) {
                int k = at[d].getInt(q);
                if (far[k] != FAR) continue;
                far[k] = (byte) d;
                int on = d + (town(k) ? 1 : WILD);
                for (int n = 0; n < 4; n++) {
                    int to = next(k, n);
                    if (to < 0 || !wet(to) || far[to] != FAR || !open(k, to)) continue;
                    int level = level(to);
                    if (level > HELD / 2) held[Math.min(LAKE, Math.abs(level - HELD))].add(k);
                    else {
                        // A river leaves the sea's level at once.
                        int then = level > EarthGenerator.TIDAL ? Math.max(on, river) : on;
                        if (then < at.length) at[then].add(to);
                    }
                }
            }
        }

        /** The points joined to one of the sea's samples by at most {@value #NEAR} blocks of water, no river's nor a lake's. */
        private byte[] near(int across) {
            byte[] near = new byte[SPAN * SPAN];
            Arrays.fill(near, FAR);
            IntArrayList now = new IntArrayList();
            for (int j = 1; j < across - 1; j++) for (int i = 1; i < across - 1; i++) if (sea[j * across + i]) {
                int a = (i - 1) * EVERY, b = (j - 1) * EVERY, x = (x0 + a) * STEP + SAMPLE / 2, z = (z0 + b) * STEP + SAMPLE / 2;
                boolean all = levels[b * SPAN + a] == 0 && levels[(b + EVERY - 1) * SPAN + a + EVERY - 1] == 0;
                for (int q = 0; q < EVERY * EVERY; q++) {
                    int di = q % EVERY, dj = q / EVERY, k = (b + dj) * SPAN + a + di;
                    boolean middle = (di == EVERY / 2 || di == EVERY / 2 - 1) && (dj == EVERY / 2 || dj == EVERY / 2 - 1);
                    if (!(all ? levels[k] == 0 : middle && wet(k) && open(x(k), z(k), x, z) && tidal(k))) continue;
                    near[k] = 0;
                    now.add(k);
                }
            }
            for (int d = 1; d <= NEAR / STEP; d++) {
                IntArrayList then = new IntArrayList();
                for (int q = 0; q < now.size(); q++) for (int k = now.getInt(q), n = 0; n < 4; n++) {
                    int to = next(k, n);
                    if (to < 0 || near[to] != FAR || !wet(to) || !open(k, to) || !tidal(to)) continue;
                    near[to] = (byte) d;
                    then.add(to);
                }
                now = then;
            }
            return near;
        }

        private boolean tidal(int k) { return level(k) <= EarthGenerator.TIDAL; }

        private int x(int k) { return (x0 + k % SPAN) * STEP + STEP / 2; }
        private int z(int k) { return (z0 + k / SPAN) * STEP + STEP / 2; }

        private boolean wet(int k) {
            if (wet[k] == UNKNOWN) wet[k] = water(world.cover(x(k), z(k))) ? WET : DRY;
            return wet[k] != DRY;
        }

        private int level(int k) { return levels[k] != UNREAD ? levels[k] : (levels[k] = world.level(x(k), z(k))); }

        /** Whether no dry ground lies between two points side by side, as a lock's gates or a thin dam. */
        private boolean open(int a, int b) {
            if (wet[a] == SEA && wet[b] == SEA) return true;
            int from = Math.min(a, b), shift = Math.abs(a - b) == 1 ? 0 : 2, known = ways[from] >> shift & 3;
            if (known == 0) ways[from] |= (byte) ((known = open(x(a), z(a), x(b), z(b)) ? 1 : 2) << shift);
            return known == 1;
        }

        private boolean open(int xa, int za, int xb, int zb) {
            int steps = Math.max(Math.abs(xb - xa), Math.abs(zb - za)) / 2;
            for (int s = 1; s < steps; s++) if (!water(world.cover(xa + (xb - xa) * s / steps, za + (zb - za) * s / steps))) return false;
            return true;
        }

        /** Counts the land for {@link #town}; false where there is no town in the window. */
        private boolean towns() {
            int across = SPAN / EVERY + 2, points = SAMPLE / BLOCK, any = 0;
            for (int j = 0; j < WIDE; j++) for (int i = 0; i < WIDE; i++) {
                int a = i - TOWN, b = j - TOWN, k = (j + 1) * (WIDE + 1) + i + 1, code = WorldCoverSource.WATER;
                boolean inside = a >= 0 && b >= 0 && a < SPAN * STEP / BLOCK && b < SPAN * STEP / BLOCK;
                int point = inside ? b * (BLOCK / STEP) * SPAN + a * (BLOCK / STEP) : -1;
                if (point < 0 || levels[point] == UNREAD) code = world.cover(x0 * STEP + a * BLOCK + BLOCK / 2, z0 * STEP + b * BLOCK + BLOCK / 2);
                boolean town = code == WorldCoverSource.BUILT_UP;
                land[k] = land[k - 1] + land[k - WIDE - 1] - land[k - WIDE - 2] + (water(code) ? 0 : 1);
                built[k] = built[k - 1] + built[k - WIDE - 1] - built[k - WIDE - 2] + (town ? 1 : 0);
                if (town) any++;
            }
            return any >= TOWN_LAND / 2;
        }

        private boolean town(int k) {
            int i = k % SPAN * STEP / BLOCK, j = k / SPAN * STEP / BLOCK, ground = box(land, i, j);
            return ground >= TOWN_LAND && 2 * box(built, i, j) >= ground;
        }

        private static int box(int[] sums, int i, int j) {
            int row = WIDE + 1, top = j * row, bottom = (j + TOWN_ACROSS) * row;
            return sums[bottom + i + TOWN_ACROSS] - sums[bottom + i] - sums[top + i + TOWN_ACROSS] + sums[top + i];
        }
    }

    private static boolean water(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    /** The point beside another on one of four sides, or -1 outside the window. */
    private static int next(int k, int side) {
        int i = k % SPAN, j = k / SPAN;
        return switch (side) {
            case 0 -> i + 1 < SPAN ? k + 1 : -1;
            case 1 -> i > 0 ? k - 1 : -1;
            case 2 -> j + 1 < SPAN ? k + SPAN : -1;
            default -> j > 0 ? k - SPAN : -1;
        };
    }

    private static IntArrayList[] lists(int count) {
        IntArrayList[] lists = new IntArrayList[count];
        for (int k = 0; k < count; k++) lists[k] = new IntArrayList();
        return lists;
    }
}
