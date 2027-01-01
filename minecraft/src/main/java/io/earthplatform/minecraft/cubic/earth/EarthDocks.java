package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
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
 * <p>The way starts at the sea's samples and never crosses dry ground, not even a lock's gates between two points, and from
 * a point to a column it goes by water too, block by block where dry ground lies near. A lake with a level of its own ends
 * it, and near the lake water may stand as high as the lake does. Only through a bridge that was taken away does it lead on
 * into a lake a little over the sea ({@link #opened}): that one had a level of its own for the bridge alone. Water more than
 * {@link EarthGenerator#TIDAL} blocks over the sea is a river: it keeps its level but for its mouth, where it climbs from the
 * sea.
 *
 * <p>Water the sea does not reach has the sea's level too where it lies beside the sea and little over it, and past that its
 * own, behind the same straight steps. In a town it climbs from the one to the other as a river's mouth does. It is never
 * raised, for a polder's canals lie under the sea.
 *
 * <p>Ground that lies lower than a dock's water rises to it at its edge, and from there falls to its own height, a block for
 * two ({@link #beside}).
 *
 * <p>Only towns have docks. A way starts within {@value #NEAR} blocks of the sea in a town, and ground outside one makes it
 * {@value #WILD} times as long as far as it is level, so natural coasts keep their creeks. The answer at a place depends on
 * the maps alone.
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
        /** Whether a block of {@link #cover}'s water was a bridge that is taken away. */
        default boolean opened(int x, int z) { return false; }
        /** Blocks the survey's ground stands over the sea at a column of land. */
        int ground(int x, int z);
        /** Blocks the water stands over the sea that takes the place of a bridge's deck at a column of land, or {@link #NO_DECK}. */
        default int deck(int x, int z) { return NO_DECK; }
        /** Whether the sea lies near a block, water or land between. */
        boolean beside(int x, int z);
        /** Throws, as for any missing data, if the land cover of a rectangle is unknown because its server refused it. */
        void known(int x0, int z0, int x1, int z1);
        /** As {@link io.earthplatform.minecraft.cubic.gen.SurfaceGenerator}'s: a mark on what this thread has lacked, and the test of what it made since. */
        default long lackMark() { return 0; }
        @Nullable default BooleanSupplier lackedSince(long mark) { return null; }
    }

    /** Something made, and where some of its water was placed for want of data, the test of whether it may still be used. */
    private record Made(byte[] all, @Nullable BooleanSupplier good) {
        boolean stands() { return good == null || good.getAsBoolean(); }
    }

    /** What is made once for each key, and anew once data it lacked has come. */
    private final class Store {
        private final HydroCache<Made> made;
        private final ConcurrentHashMap<Long, CompletableFuture<Made>> inFlight = new ConcurrentHashMap<>();

        Store(int size) { made = new HydroCache<>(size); }

        Made get(int x, int z, Supplier<byte[]> maker) {
            long key = HashCommon.mix((long) x << 32 | z & 0xFFFFFFFFL);
            // Asking whether it stands also notes that what this thread is making lacks the data too. What another
            // thread was making as the data came does not stand, and is made again.
            while (true) {
                Made known = made.get(key);
                if (known == null || !known.stands()) known = EarthGenerator.singleFlight(inFlight, key, () -> {
                    Made again = made.get(key);
                    if (again != null && again.stands()) return again;
                    long mark = world.lackMark();
                    byte[] all = maker.get();
                    Made fresh = new Made(all, world.lackedSince(mark));
                    made.putOrReplace(key, fresh);
                    return fresh;
                });
                if (known.stands()) return known;
            }
        }
    }

    static final int NO_DECK = Integer.MIN_VALUE;
    /** Added to the level of a lake that has one of its own. */
    static final int HELD = 1 << 20;

    /** Blocks between points, points across a tile, blocks between the sea's samples, and points between them. */
    static final int STEP = 8, TILE = 128, SAMPLE = 64, EVERY = SAMPLE / STEP;
    /** Blocks by water from the sea within which a town's water is the sea's, and from there on the blocks at the sea's own level. */
    static final int NEAR = 256, LEVEL = 640;
    /** Blocks past those for each of the first {@value #GENTLE} blocks of height, for each up to {@value #STEEP}, and for each past that. */
    private static final int RAMP = 16, GENTLE = 8, RISE = 8, STEEP = 24, FALLS = 3;
    /** Most blocks from the sea's level that {@link #slack} ever speaks of, and farthest a way is followed, in steps. */
    static final int MOST = 56;
    private static final int CLIMB = (GENTLE * RAMP + (STEEP - GENTLE) * RISE + (MOST - STEEP) * FALLS) / STEP, REACH = LEVEL / STEP + CLIMB;
    private static final int WILD = 3;
    /** Highest lake, in blocks over or under the sea, whose level the water beside it is let stand at; it counts a block less each two points on. */
    private static final int LAKE = 12;
    /** Most blocks a step of a climb wanders from its place, away from the sea. */
    private static final int WANDER = 20;
    /** Blocks between the points a town is told on, and how many each way: half of the land built up, with some land at all. */
    private static final int BLOCK = 16, TOWN = 12, TOWN_ACROSS = 2 * TOWN + 1, TOWN_LAND = TOWN_ACROSS * TOWN_ACROSS / 16;

    /** Ways are counted in halves: 2 for a step to a side, of a point or a block, and 3 for a slanting one. */
    private static final int SIDE = 2, SLANT = 3;
    /** Blocks from a point within which water is the point's, and farthest it is followed from one into creeks too narrow
     * for the points, climbing a block for each on its way from the one to the other. */
    private static final int CLOSE = 16, CREEK = 40;
    /** Farthest ground rises to a dock's water, a block less for each two. */
    private static final int BANK = 32;
    /** Most blocks across a puddle, water of the land cover's by itself that belongs to what lies about it. */
    private static final int PUDDLE = 12;
    /** Blocks across a patch, the columns whose way is followed block by block at once. */
    private static final int PATCH = 64;

    /** Points kept round a tile, so a column at its edge finds the points about it. */
    private static final int EDGE = (CREEK + BANK) / STEP + 1, KEPT = TILE + 2 * EDGE;
    /** Points round a tile that its answers can depend on, a whole number of the sea's samples. */
    private static final int MARGIN = Mth.roundToward(EDGE + 2 * LAKE + REACH + NEAR / STEP + 1, EVERY), SPAN = TILE + 2 * MARGIN;
    /** Blocks past those that tell whether a sample is the sea: a cell of samples and the ones round it. */
    private static final int EVIDENCE = 2 * EarthGenerator.WATER_CELL;
    /** Neither the sea nor joined to it; and joined to it outside any town. */
    private static final int FAR = 255, WILDS = 254;
    /** A tile's layers: the way from the sea to each point; the way from water that has the sea's level only for lying beside
     * it; how much less than {@value #LAKE} blocks a lake near lets it stand; whether all the ground about it is open water; and
     * whether it is a lake's the way led into. */
    private static final int BESIDE = KEPT * KEPT, LAKES = 2 * BESIDE, CLEAR = 3 * BESIDE, BASIN = 4 * BESIDE, LAYERS = 5 * BESIDE;
    private static final byte[] NONE = new byte[0];
    /** In a patch, no dock near, and a column the land cover has no water at. */
    private static final byte FREE = 127, LAND = -1;

    private final World world;
    private final Store tiles = new Store(128), waters = new Store(1024), banks = new Store(512), joins = new Store(256), basins = new Store(256);

    EarthDocks(World world) { this.world = world; }

    void shed() { for (Store store : new Store[] {tiles, waters, banks, joins, basins}) store.made.shed(); }

    /**
     * The most blocks a column's water may stand over the sea's level, or under it; {@link Integer#MAX_VALUE} where no dock
     * is near by water.
     */
    int slack(int x, int z, boolean over) {
        byte[] tile = tile(x, z);
        if (tile == NONE) return Integer.MAX_VALUE;
        if (tile[CLEAR + point(x, z)] != 0) return direct(tile, point(x, z), x, z, over);
        byte[] patch = patch(waters, x, z, () -> water(corner(x), corner(z)));
        if (patch == NONE) return Integer.MAX_VALUE;
        byte slack = patch[(over ? PATCH * PATCH : 0) + column(x, z)];
        // Far levels have water where the finest land cover has none.
        return slack == LAND ? direct(tile, point(x, z), x, z, over) : slack == FREE ? Integer.MAX_VALUE : slack;
    }

    /**
     * How far under the sea's level ground may lie: beside a dock no lower than its water, and from there a block lower for
     * each two away, up to where the ground is as high by itself. Ground behind that, as behind a dike, is free, and so
     * is what lies past other water.
     */
    int beside(int x, int z) {
        byte[] tile = tile(x, z);
        if (tile == NONE) return Integer.MAX_VALUE;
        byte[] patch = patch(banks, x, z, () -> bank(corner(x), corner(z)));
        byte slack = patch == NONE ? FREE : patch[column(x, z)];
        return slack == FREE ? Integer.MAX_VALUE : slack;
    }

    /**
     * {@link #slack} over the sea's level for a column of a lake with a level of its own; {@link Integer#MAX_VALUE} unless water
     * leads there from a dock, the shortest way through a bridge that was taken away. However near another dock lies, over land or by water the
     * lake was always open to, it says nothing of the lake.
     */
    int opened(int x, int z) {
        byte[] tile = tile(x, z);
        if (tile == NONE) return Integer.MAX_VALUE;
        int k = point(x, z), basin = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) basin += tile[BASIN + k + j * KEPT + i];
        if (basin == 9 && tile[CLEAR + k] != 0) return direct(tile, k, x, z, false);
        byte[] patch = patch(basins, x, z, () -> basin(corner(x), corner(z)));
        byte slack = patch == NONE ? FREE : patch[column(x, z)];
        // Far levels have water where the finest land cover has none.
        return slack == LAND ? basin > 0 ? direct(tile, k, x, z, false) : Integer.MAX_VALUE : slack == FREE ? Integer.MAX_VALUE : slack;
    }

    /** Whether a lake's {@link World#level} is so little over the sea that a bridge alone may have parted it from a harbour. */
    static boolean basin(int level) { return level > 0 && level <= EarthGenerator.TIDAL; }

    /** Whether water at a column is joined to the sea by water, in a town or near one. */
    boolean joined(int x, int z) {
        byte[] tile = tile(x, z);
        if (tile == NONE) return false;
        if (tile[CLEAR + point(x, z)] != 0) return true;
        byte[] patch = patch(joins, x, z, () -> join(corner(x), corner(z)));
        return patch != NONE && patch[column(x, z)] != 0;
    }

    private static byte[] patch(Store store, int x, int z, Supplier<byte[]> maker) {
        return store.get(Math.floorDiv(x, PATCH), Math.floorDiv(z, PATCH), maker).all;
    }

    private static int corner(int at) { return Math.floorDiv(at, PATCH) * PATCH; }
    private static int column(int x, int z) { return Math.floorMod(z, PATCH) * PATCH + Math.floorMod(x, PATCH); }
    /** A column's own point among those a tile keeps. */
    private static int point(int x, int z) {
        return (Math.floorMod(Math.floorDiv(z, STEP), TILE) + EDGE) * KEPT + Math.floorMod(Math.floorDiv(x, STEP), TILE) + EDGE;
    }

    /** The slack by the nine points round a column, {@code k} its own, whatever lies between. */
    private static int direct(byte[] tile, int k, int x, int z, boolean over) {
        int way = NOWHERE, lake = NOWHERE;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            int at = k + j * KEPT + i, from = way(tile, at, over);
            if (from == NOWHERE) continue;
            int a = Math.abs(i * STEP + STEP / 2 - Math.floorMod(x, STEP)), b = Math.abs(j * STEP + STEP / 2 - Math.floorMod(z, STEP));
            int off = SIDE * Math.max(a, b) + (SLANT - SIDE) * Math.min(a, b);
            way = Math.min(way, from + off);
            if ((tile[LAKES + at] & 0xFF) != FAR) lake = Math.min(lake, (tile[LAKES + at] & 0xFF) * STEP + off);
        }
        return way == NOWHERE ? Integer.MAX_VALUE : slack(way, lake, 0, x, z);
    }

    private static final int NOWHERE = Integer.MAX_VALUE;

    /** The way to a kept point, in halves of a block and at least the level part's, or {@link #NOWHERE}. */
    private static int way(byte[] tile, int k, boolean over) {
        int far = tile[k] & 0xFF, beside = over ? tile[BESIDE + k] & 0xFF : FAR;
        int way = far >= WILDS ? NOWHERE : Math.max(far * STEP, 2 * LEVEL);
        return beside == FAR ? way : Math.min(way, 2 * LEVEL + beside * STEP);
    }

    /** Blocks water may stand from the sea's level so many halves of way from it, so many from a lake, and so many from any point. */
    private static int slack(int way, int lake, int off, int x, int z) {
        int slack = Math.max(height(way / 2.0 - CLOSE - LEVEL - wander(x, z)), off / 2 - CLOSE);
        return lake == NOWHERE ? slack : Math.max(slack, Math.min(LAKE, LAKE - Mth.ceil((lake / 2.0 - CLOSE) / (2 * STEP))));
    }

    /** Up to {@value #WANDER} blocks of way more before a step in the water, so it runs in curves and not along the points. */
    private static double wander(int x, int z) {
        return WANDER / 4.0 * (2 + Math.sin(x / 13.0 + 1.7 * Math.sin(z / 17.0)) + Math.sin(z / 11.0 + 1.9 * Math.sin(x / 19.0)));
    }

    /** Blocks of height a climb has made, so many blocks past its foot. */
    private static int height(double past) {
        if (past <= 0) return 0;
        double gentle = GENTLE * RAMP, steep = gentle + (STEEP - GENTLE) * RISE;
        return Math.min(MOST, Mth.ceil(past <= gentle ? past / RAMP : past <= steep ? GENTLE + (past - gentle) / RISE : STEEP + (past - steep) / FALLS));
    }

    private byte[] tile(int x, int z) {
        int tx = Math.floorDiv(x, TILE * STEP), tz = Math.floorDiv(z, TILE * STEP);
        Last last = this.last.get();
        if (last.tile == null || last.x != tx || last.z != tz || !last.tile.stands()) {
            last.tile = null;
            last.tile = tiles.get(tx, tz, () -> read(tx, tz));
            last.x = tx;
            last.z = tz;
        }
        return last.tile.all;
    }

    /** The tile a thread asked last: far from any dock most columns need no more, and take no lock. */
    private static final class Last {
        @Nullable Made tile;
        int x, z;
    }

    private final ThreadLocal<Last> last = ThreadLocal.withInitial(Last::new);

    /** Makes a tile. Whether its maps are there is asked first: while one is refused, column after column asks for the tile in vain. */
    private byte[] read(int tx, int tz) {
        int x = (tx * TILE - MARGIN) * STEP, z = (tz * TILE - MARGIN) * STEP, beyond = EVIDENCE + TOWN * BLOCK;
        world.known(x - beyond, z - beyond, x + SPAN * STEP + beyond, z + SPAN * STEP + beyond);
        return new Reading(tx, tz).read();
    }

    /** The slack of a patch's columns under the sea's level, and then over it. */
    private byte[] water(int x, int z) {
        Around around = new Around(x, z, CREEK);
        if (!around.docks) return NONE;
        byte[] all = new byte[2 * PATCH * PATCH], under = around.water(false), over = around.beside ? around.water(true) : under;
        for (int k = 0; k < PATCH * PATCH; k++) {
            int at = around.at(k);
            boolean land = !around.wet(at);
            if (!land && under[at] == FREE && over[at] == FREE) around.puddle(at, under, over);
            all[k] = land ? LAND : under[at];
            all[PATCH * PATCH + k] = land ? LAND : over[at];
        }
        return all;
    }

    /** The slack of a patch's columns by ways that enter a lake only through a bridge that was taken away. */
    private byte[] basin(int x, int z) {
        Around around = new Around(x, z, CREEK);
        if (!around.docks) return NONE;
        around.levels = new int[around.across * around.across];
        Arrays.fill(around.levels, NO_DECK);
        byte[] slack = around.water(false), all = new byte[PATCH * PATCH];
        for (int k = 0; k < all.length; k++) all[k] = around.wet(around.at(k)) ? slack[around.at(k)] : LAND;
        return all;
    }

    /** How far under the sea's level the ground of a patch may lie. */
    private byte[] bank(int x, int z) {
        Around around = new Around(x, z, CREEK + BANK);
        if (!around.docks) return NONE;
        byte[] slack = around.water(false), over = null;
        // Puddles that take the harbour's level have banks too: all that a patch's ground may lie beside, found as in the water's own patch.
        for (int j = CREEK; j < around.across - CREEK; j++) for (int i = CREEK; i < around.across - CREEK; i++) {
            int at = j * around.across + i;
            if (slack[at] != FREE || !around.wet(at)) continue;
            if (over == null) over = around.beside ? around.water(true) : slack;
            if (over[at] == FREE) around.puddle(at, slack, over);
        }
        byte[] bank = around.bank(slack), all = new byte[PATCH * PATCH];
        for (int k = 0; k < all.length; k++) all[k] = bank[around.at(k)];
        return all;
    }

    /** 1 at a patch's columns joined to the sea by water. */
    private byte[] join(int x, int z) {
        Around around = new Around(x, z, CREEK);
        int[] off = around.join();
        if (off == null) return NONE;
        byte[] all = new byte[PATCH * PATCH];
        for (int k = 0; k < all.length; k++) {
            int at = around.at(k);
            boolean joined = off[at] != NOWHERE;
            // Far levels have water where the finest land cover has none.
            if (!around.wet(at)) for (int j = -1, p = point(x + k % PATCH, z + k / PATCH); j <= 1; j++) for (int i = -1; i <= 1; i++) joined |= (around.tile[p + j * KEPT + i] & 0xFF) != FAR;
            all[k] = (byte) (joined ? 1 : 0);
        }
        return all;
    }

    /** The columns of a patch and round it, over which ways are followed block by block. */
    private final class Around {
        final byte[] tile;
        final int x0, z0, margin, across;
        /** Whether each column is water: 0 not asked yet, 1 water, 2 land. */
        final byte[] wet;
        /** Whether any point near has a dock's water, or water beside the sea's. */
        final boolean docks, beside;

        Around(int x, int z, int margin) {
            // Asked for by who makes the patch, which then lacks what the tile does.
            tile = tile(x, z);
            this.margin = margin;
            x0 = x - margin;
            z0 = z - margin;
            across = PATCH + 2 * margin;
            wet = new byte[across * across];
            boolean any = false, by = false;
            for (int j = STEP / 2; j < across; j += STEP) for (int i = STEP / 2; i < across; i += STEP) {
                int k = kept(i, j);
                any |= (tile[k] & 0xFF) < WILDS;
                by |= (tile[BESIDE + k] & 0xFF) != FAR;
            }
            docks = any | by;
            beside = by;
        }

        /** The kept point at a column of the window; the patch lies in the tile, and the window in what is kept round it. */
        private int kept(int i, int j) {
            int cx = Math.floorDiv(x0 + margin, STEP), cz = Math.floorDiv(z0 + margin, STEP);
            return (Math.floorMod(cz, TILE) + EDGE + Math.floorDiv(j - margin, STEP)) * KEPT + Math.floorMod(cx, TILE) + EDGE + Math.floorDiv(i - margin, STEP);
        }

        int at(int k) { return (k / PATCH + margin) * across + k % PATCH + margin; }

        boolean wet(int at) {
            if (wet[at] == 0) wet[at] = (byte) (EarthDocks.water(world.cover(x0 + at % across, z0 + at / across)) ? 1 : 2);
            return wet[at] == 1;
        }

        /** The water's {@link World#level} by column, {@link #NO_DECK} where not asked yet; null where lakes end no way. */
        @Nullable private int[] levels;

        private int level(int at) {
            if (levels[at] == NO_DECK) levels[at] = world.level(x0 + at % across, z0 + at / across);
            return levels[at];
        }

        /** As {@link Reading#enters}, for columns side by side: a lake farther on is told of by its own points. */
        private boolean enters(int from, int to) {
            int level = level(to);
            return level <= HELD / 2 || basin(level - HELD) && (level(from) == level || opened(from) || opened(to));
        }

        private boolean opened(int at) { return world.opened(x0 + at % across, z0 + at / across); }

        /** The slack at every column with a dock's water by water within {@value #CREEK} blocks, else {@link #FREE}. */
        byte[] water(boolean over) {
            int[] seeds = new int[across * across], lakes = new int[seeds.length], off = new int[seeds.length];
            Arrays.fill(seeds, NOWHERE);
            Arrays.fill(lakes, NOWHERE);
            boolean climbs = false, held = false;
            for (int j = STEP / 2; j < across; j += STEP) for (int i = STEP / 2; i < across; i += STEP) {
                int k = kept(i, j), at = j * across + i, way = way(tile, k, over), lake = tile[LAKES + k] & 0xFF;
                if (way == NOWHERE) continue;
                seeds[at] = way;
                climbs |= way > 2 * LEVEL;
                if (lake == FAR) continue;
                lakes[at] = lake * STEP;
                held = true;
            }
            int[] ways = follow(seeds, off, 2 * CREEK, false), near = held ? follow(lakes, new int[seeds.length], 2 * CREEK, false) : null;
            byte[] slack = new byte[seeds.length];
            for (int at = 0; at < slack.length; at++) slack[at] = ways[at] == NOWHERE ? FREE
                    : (byte) slack(climbs ? ways[at] : 2 * LEVEL + off[at] + Math.max(0, off[at] - 2 * CLOSE), near == null ? NOWHERE : near[at], off[at], x0 + at % across, z0 + at / across);
            return slack;
        }

        /** By column, 1 where the water ends within {@value #PUDDLE} blocks, 2 where it goes on, 0 where nobody asked, and 3 while it is followed. */
        @Nullable private byte[] puddles;

        /**
         * Gives water no way leads to the least slack of the points about it, if it is a puddle: a few pixels under a bridge
         * or in a yard, with the harbour's water about them.
         */
        void puddle(int from, byte[] under, byte[] over) {
            if (puddles == null) puddles = new byte[wet.length];
            if (puddles[from] != 0) return;
            IntArrayList all = new IntArrayList();
            all.add(from);
            puddles[from] = 3;
            int west = from % across, east = west, north = from / across, south = north;
            boolean ends = true;
            for (int q = 0; q < all.size() && ends; q++) for (int n = 0; n < 4; n++) {
                int i = all.getInt(q) % across + SIDES_X[n], j = all.getInt(q) / across + SIDES_Z[n], to = j * across + i;
                if (puddles[to] == 3 || !wet(to)) continue;
                west = Math.min(west, i);
                east = Math.max(east, i);
                north = Math.min(north, j);
                south = Math.max(south, j);
                if (puddles[to] != 0 || east - west >= PUDDLE || south - north >= PUDDLE) { ends = false; break; }
                puddles[to] = 3;
                all.add(to);
            }
            int down = Integer.MAX_VALUE, up = Integer.MAX_VALUE;
            for (int q = 0; q < all.size(); q++) {
                int at = all.getInt(q), x = x0 + at % across, z = z0 + at / across;
                puddles[at] = (byte) (ends ? 1 : 2);
                if (!ends) continue;
                down = Math.min(down, direct(tile, kept(at % across, at / across), x, z, false));
                up = Math.min(up, direct(tile, kept(at % across, at / across), x, z, true));
            }
            for (int q = 0; q < all.size() && ends; q++) {
                if (down != Integer.MAX_VALUE) under[all.getInt(q)] = (byte) down;
                if (up != Integer.MAX_VALUE) over[all.getInt(q)] = (byte) up;
            }
        }

        /** The banks' slack at every column a dock's water raises, and the water's own at water. */
        byte[] bank(byte[] slack) {
            int[] seeds = new int[slack.length];
            for (int at = 0; at < slack.length; at++) seeds[at] = slack[at] == FREE ? NOWHERE : 2 * SIDE * slack[at];
            int[] low = follow(seeds, new int[seeds.length], 2 * BANK, true);
            byte[] bank = new byte[slack.length];
            for (int at = 0; at < slack.length; at++) bank[at] = low[at] == NOWHERE ? FREE : (byte) (low[at] / (2 * SIDE));
            return bank;
        }

        @Nullable int[] join() {
            int[] seeds = new int[across * across];
            boolean any = false;
            for (int k = 0; k < seeds.length; k++) seeds[k] = NOWHERE;
            for (int j = STEP / 2; j < across; j += STEP) for (int i = STEP / 2; i < across; i += STEP) if ((tile[kept(i, j)] & 0xFF) != FAR) {
                seeds[j * across + i] = 0;
                any = true;
            }
            return any ? follow(seeds, new int[seeds.length], 2 * CREEK, false) : null;
        }

        /**
         * From the seeds, each with a way behind it, the least way to every column at most {@code reach} from its seed, and
         * in {@code off} how far the nearest seed is. Over water; or over land, as far as it lies lower than the bank there.
         * Followed by the distance from the seed, so that what lies past the reach never counts: any window gives the same.
         */
        private int[] follow(int[] seeds, int[] off, int reach, boolean land) {
            int[] best = new int[seeds.length];
            Arrays.fill(best, NOWHERE);
            IntArrayList[] at = lists(reach + 1);
            for (int k = 0; k < seeds.length; k++) if (seeds[k] != NOWHERE) {
                at[0].add(k);
                at[0].add(seeds[k]);
            }
            for (int d = 0; d <= reach; d++) for (int q = 0; q < at[d].size(); q += 2) {
                int k = at[d].getInt(q), way = at[d].getInt(q + 1), i = k % across, j = k / across;
                if (way >= best[k]) continue;
                if (best[k] == NOWHERE) off[k] = d;
                best[k] = way;
                // Ground as high as the bank there ends it.
                if (land && !wet(k) && !low(k, way)) continue;
                int open = 0;
                for (int n = 0; n < 8; n++) {
                    int a = i + SIDES_X[n], b = j + SIDES_Z[n], to = b * across + a, cost = n < 4 ? SIDE : SLANT;
                    if (a < 0 || b < 0 || a >= across || b >= across) continue;
                    // Past a corner of land there is no way: its two sides must be open too.
                    if (n >= 4 && (open >> n - 4 & 1 & open >> (n - 3 & 3)) == 0) continue;
                    if (wet(to) == land) continue;
                    if (n < 4 && (!land || low(to, way + cost))) open |= 1 << n;
                    if (d + cost > reach || levels != null && !enters(k, to)) continue;
                    // What is not close counts twice, so that no seed's part ends with a step at the reach.
                    int then = land ? deck(to) ? 2 * SIDE * Math.max(0, -heights[to]) : way + cost
                            : way + cost + Math.max(0, d + cost - 2 * CLOSE) - Math.max(0, d - 2 * CLOSE);
                    if (then < best[to]) {
                        at[d + cost].add(to);
                        at[d + cost].add(then);
                    }
                }
            }
            return best;
        }

        /** By column of land: the ground's height, or its water's where a bridge's deck gives way to it; and which: 0 not asked yet, 1 ground, 2 deck. */
        @Nullable private int[] heights;
        @Nullable private byte[] decks;

        private boolean deck(int at) {
            if (heights == null) {
                heights = new int[across * across];
                decks = new byte[heights.length];
            }
            if (decks[at] == 0) {
                int x = x0 + at % across, z = z0 + at / across, deck = world.deck(x, z);
                decks[at] = (byte) (deck == NO_DECK ? 1 : 2);
                heights[at] = deck == NO_DECK ? world.ground(x, z) : deck;
            }
            return decks[at] == 2;
        }

        /** Whether ground lies lower than a bank would there. Under a deck there is water. */
        private boolean low(int at, int way) { return deck(at) || heights[at] < -(way / (2 * SIDE)); }
    }

    /** East, south, west and north, and then between each of them and the next. */
    private static final int[] SIDES_X = {1, 0, -1, 0, 1, -1, -1, 1}, SIDES_Z = {0, 1, 0, -1, 1, 1, -1, -1};

    /** One tile being made: points round it that a way of full length can come from. */
    private final class Reading {
        private static final byte UNKNOWN = 0, WET = 1, DRY = 2, SEA = 3;
        private static final int UNREAD = Integer.MIN_VALUE, WIDE = SPAN * STEP / BLOCK + 2 * TOWN;

        final int x0, z0;
        /** Which of the sea's samples in the window, and one more all round, are the sea. */
        final boolean[] sea = new boolean[(SPAN / EVERY + 2) * (SPAN / EVERY + 2)];
        final byte[] wet = new byte[SPAN * SPAN];
        final int[] levels = new int[SPAN * SPAN];
        /** Whether each point is open to the next one east, south, south-east and south-west, two bits each: not asked yet, open or shut. */
        final byte[] ways = new byte[SPAN * SPAN];
        /** Land and built-up land north and west of each of the town's points, to count any box of them at once. */
        final int[] land = new int[(WIDE + 1) * (WIDE + 1)], built = new int[land.length];

        Reading(int tx, int tz) {
            x0 = tx * TILE - MARGIN;
            z0 = tz * TILE - MARGIN;
            Arrays.fill(levels, UNREAD);
        }

        byte[] read() {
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

            byte[] near = near(true), far = new byte[SPAN * SPAN], beside = new byte[SPAN * SPAN], lake = new byte[SPAN * SPAN];
            IntArrayList[] at = lists(SIDE * REACH + 1), climbs = lists(SIDE * CLIMB + 1), held = lists(2 * SIDE * LAKE + 1);
            seed(at, near);
            IntArrayList shores = new IntArrayList();
            follow(at, far, SIDE * (LEVEL / STEP), true, true, shores);
            int from = MARGIN - EDGE - 2 * LAKE - CLIMB;
            for (int j = from; j < SPAN - from; j++) for (int i = from; i < SPAN - from; i++) {
                int k = j * SPAN + i;
                // A climb begins where the level part ends, so it says nothing new of that.
                if ((far[k] & 0xFF) > SIDE * LEVEL / STEP && town(k) && wet(k) && world.beside(x(k), z(k)) && tidal(k) && level(k) >= 0) climbs[0].add(k);
            }
            follow(climbs, beside, 0, false, true, shores);
            for (int q = 0; q < shores.size(); q += 2) {
                int to = shores.getInt(q + 1), stands = Math.abs(levels[to] - HELD);
                // A lake the way leads into elsewhere stands no higher than that lets it.
                if (far[to] != (byte) FAR) stands = Math.min(stands, height((far[to] & 0xFF) * STEP / 2.0 - CLOSE - LEVEL));
                held[2 * SIDE * (LAKE - Math.min(LAKE, stands))].add(shores.getInt(q));
            }
            // From the lakes' shores the leave to stand as high as they do wears off, half a block to a point.
            Arrays.fill(lake, (byte) FAR);
            for (int d = 0; d < held.length; d++) for (int q = 0; q < held[d].size(); q++) {
                int k = held[d].getInt(q);
                if (lake[k] != (byte) FAR) continue;
                lake[k] = (byte) d;
                for (int n = 0; n < 8; n++) {
                    int to = next(k, n), then = d + (n < 4 ? SIDE : SLANT);
                    if (to >= 0 && then < held.length && lake[to] == (byte) FAR && (far[to] != (byte) FAR || beside[to] != (byte) FAR) && open(k, to)) held[then].add(to);
                }
            }
            byte[] kept = new byte[LAYERS];
            any = false;
            for (int j = 0; j < KEPT; j++) for (int i = 0; i < KEPT; i++) {
                int k = (j + MARGIN - EDGE) * SPAN + i + MARGIN - EDGE, to = j * KEPT + i;
                kept[to] = far[k] != (byte) FAR ? far[k] : near[k] != (byte) FAR ? (byte) WILDS : (byte) FAR;
                kept[BESIDE + to] = beside[k];
                kept[LAKES + to] = lake[k];
                kept[CLEAR + to] = (byte) (clear(k, far) ? 1 : 0);
                kept[BASIN + to] = (byte) (far[k] != (byte) FAR && levels[k] != UNREAD && levels[k] > HELD / 2 ? 1 : 0);
                any |= kept[to] != (byte) FAR || beside[k] != (byte) FAR;
            }
            return any ? kept : NONE;
        }

        /**
         * Whether a point and the eight round it are all a dock's, with no dry ground from any to the next. Not where the
         * climb is steepest: the ways by these nine alone are a few blocks off.
         */
        private boolean clear(int k, byte[] far) {
            if ((far[k] & 0xFF) > SIDE * (LEVEL + GENTLE * RAMP + (STEEP - GENTLE) * RISE) / STEP - 2 * SLANT) return false;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (far[k + j * SPAN + i] == (byte) FAR) return false;
            for (int n = 0; n < 4; n++) if (!open(k, next(k, n))) return false;
            for (int e = -1; e <= 1; e += 2) for (int f = -1; f <= 0; f++)
                if (!open(k + e * SPAN + f, k + e * SPAN + f + 1) || !open(k + e + f * SPAN, k + e + (f + 1) * SPAN)) return false;
            return true;
        }

        /**
         * Fills {@code far} with the ways by water from the points at 0, a list for each length. A river's are more than
         * {@code level}, the length up to which water is level. Points beside a lake that ends the way go to {@code shores}, each
         * with the lake's. {@code basins} tells whether ways lead into lakes at all, and {@code bridges} whether they pass where
         * one was taken away.
         */
        private void follow(IntArrayList[] at, byte[] far, int level, boolean basins, boolean bridges, IntArrayList shores) {
            Arrays.fill(far, (byte) FAR);
            for (int d = 0; d < at.length; d++) for (int q = 0; q < at[d].size(); q++) {
                int k = at[d].getInt(q);
                if (far[k] != (byte) FAR) continue;
                far[k] = (byte) d;
                // Only the level part is shorter outside a town: past it the water climbs alike everywhere.
                int times = d >= level || town(k) ? 1 : WILD;
                for (int n = 0; n < 8; n++) {
                    int to = next(k, n), step = n < 4 ? SIDE : SLANT;
                    if (to < 0 || far[to] != (byte) FAR || d + times * step + home(to) >= at.length || !wet(to) || !open(k, to) || !bridges && opened(k, to)) continue;
                    int height = level(to);
                    if (height > HELD / 2 && !(basins && enters(k, d, to))) {
                        shores.add(k);
                        shores.add(to);
                    } else {
                        if (height > HELD / 2) height -= HELD;
                        // A river leaves the sea's level at once.
                        int then = height > EarthGenerator.TIDAL ? Math.max(d + times * step, level + step) : d + times * step;
                        if (then < at.length) at[then].add(to);
                    }
                }
            }
        }

        private void seed(IntArrayList[] at, byte[] near) { for (int k = 0; k < near.length; k++) if (near[k] != (byte) FAR && town(k)) at[0].add(k); }

        /** The ways as they were with all the bridges, made when a lake first asks. */
        @Nullable private byte[] shut;

        /**
         * Whether a way of length {@code d} to a point leads on into the lake at the next: from the same lake, or if a bridge that
         * was taken away lay on the way, so that it was longer before or there was none. Lengths tell the same in every tile
         * that reads the two points, while whether there was any way at all depends on how far a tile looks.
         */
        private boolean enters(int from, int d, int to) {
            int level = level(to);
            if (!basin(level - HELD)) return false;
            if (level(from) == level || opened(from, to)) return true;
            if (shut == null) {
                IntArrayList[] at = lists(SIDE * REACH + 1);
                seed(at, near(false));
                follow(at, shut = new byte[SPAN * SPAN], SIDE * (LEVEL / STEP), false, false, new IntArrayList());
            }
            return (shut[from] & 0xFF) > d;
        }

        /** Whether a bridge was taken away between two points side by side. */
        private boolean opened(int a, int b) {
            if (wet[a] == SEA && wet[b] == SEA) return false;
            int xa = x(a), za = z(a), xb = x(b), zb = z(b), steps = (Math.abs(xb - xa) + Math.abs(zb - za)) / 2;
            for (int s = 0; s <= steps; s++) if (world.opened(xa + (xb - xa) * s / steps, za + (zb - za) * s / steps)) return true;
            return false;
        }

        /** The points joined to one of the sea's samples by at most {@value #NEAR} blocks of water, no river's nor a lake's. {@code bridges} as in {@link #follow}. */
        private byte[] near(boolean bridges) {
            int across = SPAN / EVERY + 2;
            byte[] near = new byte[SPAN * SPAN];
            Arrays.fill(near, (byte) FAR);
            IntArrayList[] at = lists(SIDE * NEAR / STEP + 1);
            for (int j = 1; j < across - 1; j++) for (int i = 1; i < across - 1; i++) if (sea[j * across + i]) {
                int a = (i - 1) * EVERY, b = (j - 1) * EVERY, x = (x0 + a) * STEP + SAMPLE / 2, z = (z0 + b) * STEP + SAMPLE / 2;
                boolean all = levels[b * SPAN + a] == 0 && levels[(b + EVERY - 1) * SPAN + a + EVERY - 1] == 0;
                for (int q = 0; q < EVERY * EVERY; q++) {
                    int di = q % EVERY, dj = q / EVERY, k = (b + dj) * SPAN + a + di;
                    boolean middle = (di == EVERY / 2 || di == EVERY / 2 - 1) && (dj == EVERY / 2 || dj == EVERY / 2 - 1);
                    if (home(k) >= at.length + SIDE * REACH) continue;
                    if (all ? levels[k] == 0 : middle && wet(k) && open(x(k), z(k), x, z) && tidal(k)) at[0].add(k);
                }
            }
            for (int d = 0; d < at.length; d++) for (int q = 0; q < at[d].size(); q++) {
                int k = at[d].getInt(q);
                if (near[k] != (byte) FAR) continue;
                near[k] = (byte) d;
                for (int n = 0; n < 8; n++) {
                    int to = next(k, n), then = d + (n < 4 ? SIDE : SLANT);
                    if (to >= 0 && then < at.length && near[to] == (byte) FAR && then + home(to) < at.length + SIDE * REACH && wet(to) && open(k, to) && tidal(to) && (bridges || !opened(k, to))) at[then].add(to);
                }
            }
            return near;
        }

        /** The least way from a point to those that tell of the tile's: what lies too far for its way to come there is not read. */
        private static int home(int k) {
            int i = k % SPAN, j = k / SPAN, edge = MARGIN - EDGE - 2 * LAKE, end = SPAN - 1 - edge;
            return SIDE * Math.max(0, Math.max(Math.max(edge - i, i - end), Math.max(edge - j, j - end)));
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
            int from = Math.min(a, b), apart = Math.abs(a - b), shift = apart == 1 ? 0 : apart == SPAN ? 2 : apart == SPAN + 1 ? 4 : 6;
            int known = ways[from] >> shift & 3;
            if (known == 0) ways[from] |= (byte) ((known = shift >= 4 && round(a, b) || open(x(a), z(a), x(b), z(b)) ? 1 : 2) << shift);
            return known == 1;
        }

        /** Whether the way between two points at a slant is open round both corners: then nothing can part them, and no ground is read. */
        private boolean round(int a, int b) {
            int c = a / SPAN * SPAN + b % SPAN, d = b / SPAN * SPAN + a % SPAN;
            return wet(c) && wet(d) && open(a, c) && open(c, b) && open(a, d) && open(d, b);
        }

        private boolean open(int xa, int za, int xb, int zb) {
            int steps = (Math.abs(xb - xa) + Math.abs(zb - za)) / 2;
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

    /** The point beside another on one of its eight sides, or -1 outside the window. */
    private static int next(int k, int side) {
        int i = k % SPAN + SIDES_X[side], j = k / SPAN + SIDES_Z[side];
        return i < 0 || j < 0 || i >= SPAN || j >= SPAN ? -1 : j * SPAN + i;
    }

    private static IntArrayList[] lists(int count) {
        IntArrayList[] lists = new IntArrayList[count];
        for (int k = 0; k < count; k++) lists[k] = new IntArrayList();
        return lists;
    }
}
