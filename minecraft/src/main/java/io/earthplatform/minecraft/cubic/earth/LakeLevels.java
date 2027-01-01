package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * One level for each piece of standing water, whoever asks for it, in worlds with {@code earth.hydrology=v4}.
 *
 * <p>The country is laid out in cells of {@value #CELL} blocks, fixed in world coordinates, each
 * water or not as its middle is, and the cells in tiles of {@value #SIDE} by {@value #SIDE}. Two
 * cells side by side are joined where the map is wet all the way between their middles. The water
 * joined within a tile is a part, and a body is every part joined to the one asked about, across
 * as many tiles as it takes. A body is only ever judged whole and in one fixed order, so nothing
 * about the asker, a cube's border or a thread can reach the answer.
 *
 * <p>A body may hold a lake, the rivers in and out of it and another lake beyond, so it is told
 * apart first ({@link Judge}), by its shape alone: the water round its widest point, as far as it
 * stays at least half as wide, is a pool, then what is left is parted the same way. An island does
 * not make a lake narrow. Only then is the ground asked about each pool. One that falls steadily
 * along its length is a river, and has no level; any other has one level however roughly the
 * survey reads under it, for inside broad water a slope is the survey's mistake. A narrow arm takes
 * the level of the lake it joins as far as its ground reads within {@value #NEAR} metres of the
 * lake's, and a lake over a wide neck keeps its own.
 *
 * <p>A pool's level is the lowest quarter of the ground under it and along its shore, without
 * readings more than {@value #STRAY} metres off the middle of the water's own; but never above the
 * bank ({@link Answer#bank}): the height that all but a twentieth of its shore stands at or above.
 * The rest of the shore, an outlet or a gap in the survey, does not drain the lake; the caller
 * raises its ground to the surface. A lake under {@value #TIDE} metres that joins the open sea at its widest point
 * lies at the sea's level, all of it. So does one read under the sea whose shore stands over it, with the sea near, for the
 * map may miss the way between. Where the readings agree on nothing and lie round the sea's level, as under a lagoon in a
 * town among mountains, water near the sea is a lagoon at its level, and so are the coves that open on it; its ground tells
 * nothing of its bed ({@link Answer#unmeasured}). Where most of the readings under the water agree to half a
 * metre, the survey measured the surface itself, and the lowest quarter of those that agree is the
 * level whatever the others and the shore read.
 *
 * <p>A scrap of a few cells beside greater water may be a tip of it that the cells cut off. It has that water's level
 * where the two touch, unless the middle of its own ground lies more than {@value #NEAR} metres under that
 * level and does not fall on away from it, or all of it more than {@value #DROP} over the level and the ground of the water it touches; and where the two do not touch,
 * if the middle of its ground lies no more than {@value #CUT_FALL} metres under or {@value #SCRAP_OVER} over the level,
 * or over the ground of water that has none.
 * Any other keeps its own, for a stream under a dam is no part of the lake behind it. Beside a river from another
 * map it has none.
 *
 * <p>Without a level the caller keeps its own rule: for the sea and what joins it, glacier water,
 * rivers, drowned valleys, slopes mapped as water, and water reaching farther than {@value #SPAN}
 * blocks. {@link Why} says which. Where the last applies as well as the sea or a glacier, any of
 * them may be told, but never a level.
 *
 * <p>Safe from any thread. What it reads through must give the same answer every time and must not
 * call back into it.
 */
final class LakeLevels {
    /** What the map has at a block. Rivers from another map than the lakes' belong under {@link #NONE}: they part lakes; {@link WaterMap#river} tells of them. */
    enum Water { NONE, LAKE, SEA, GLACIER,
        /** What a refused file would tell, counted as water. The water that runs on into it has no answer before the file has come. */
        REFUSED }

    /** The mapped water at a block, by the very rule the world's columns are made by. */
    @FunctionalInterface interface WaterMap {
        Water at(int x, int z);

        /** Whether water at a block runs on to the open sea. Asked once for each lake that lies about the sea's level. */
        default boolean joinsSea(int x, int z) { return false; }

        /** Whether the open sea lies near a block, water or land between. Asked only about pools whose ground tells nothing, or that it is under the sea. */
        default boolean nearSea(int x, int z) { return false; }

        /** A number that moves when data that was refused has come. What throws {@link RefusedDataException} is not asked again before. */
        default int arrivals() { return 0; }

        /** Whether there is water of any kind at a block, where that is quicker told than which. */
        default boolean wet(int x, int z) { return at(x, z) != Water.NONE; }

        /** Whether a block that is {@link Water#NONE} here is a river's from another map. */
        default boolean river(int x, int z) { return false; }

        /** Metres on the ground a block is across. */
        default double metresPerBlock(int x, int z) { return 1; }
    }

    /** The surveyed height at a block in metres, or NaN where there is none. */
    @FunctionalInterface interface Ground { double metres(int x, int z); }

    /**
     * Why there is a level or none, for tests and reports. Nobody may branch on the reason where there is
     * no level: water that joins both the sea and a glacier, or either and is too big as well, gives
     * whichever was met first, for only following all of it could tell.
     */
    enum Why {
        /** The water has a level. */
        LEVEL,
        /** No water here, or only water too thin for the cells. */
        NOT_WATER,
        /** The sea, or water joined to it. */
        SEA,
        /** Glacier water, or water joined to it. */
        GLACIER,
        /** Long for its width and falling along its length: a river. */
        SLOPES,
        /** Reaches farther than the finder follows. */
        TOO_BIG,
        /** No one level fits its ground: a mountainside in shadow, say. */
        ROUGH,
        /** Its ground lies far under its whole shore: a valley surveyed before its dam. */
        DROWNED,
        /** Most of its ground has no height. */
        UNREAD,
        /** A few cells of water beside a river from another map. */
        SCRAP
    }

    /**
     * What the finder knows of the water at a column, in metres. It is the same for every column
     * of the same pool, but one body of joined water may hold several.
     *
     * @param metres the water's surface, NaN without a level
     * @param bank   the height all but a twentieth of the shore stands at or above, NaN without a level
     * @param lowest ground under this is a pit in the survey, not a lake bed
     * @param inlet  the lake this water may be a bay of, whatever else this says, or null
     */
    record Answer(Why why, double metres, double bank, double lowest, @Nullable Inlet inlet) {
        private Answer(Why why) { this(why, Double.NaN, Double.NaN, Double.NaN); }
        private Answer(Why why, double metres, double bank, double lowest) { this(why, metres, bank, lowest, null); }

        /** Whether the water lies level here; if not, keep today's rule. */
        boolean level() { return why == Why.LEVEL; }

        /** Whether it is a lagoon at the sea's level whose ground, beside it too, told nothing: no reading there is a bed. */
        boolean unmeasured() { return level() && metres == 0 && lowest == 0; }

        /** The surface at every column with this answer. It holds whatever the column's own ground reads. */
        double surface() {
            if (!level()) throw new IllegalStateException("No level: " + why);
            return metres;
        }

        /**
         * The bed under the surface at a column, which takes up all the difference between its
         * ground and the level: a hump is cut down to {@code depth} under the surface, a hollow
         * stays as deep as it is, and a pit no lake has is filled to {@code depth}.
         */
        double bed(double ground, double depth) {
            double shallow = surface() - depth;
            return ground < shallow && ground >= lowest ? ground : shallow;
        }
    }

    /**
     * Broad water that goes back from one lake no farther than its mouth is wide and leads on to no other water, and whose ground
     * climbs steeply from its mouth: the hillside behind a bay, which the survey blurs over it. No river so broad falls
     * like that. Shape and ground cannot tell it from a slope mapped as water, but whoever knows how often water was seen there
     * can: a bay is water most of the time.
     */
    static final class Inlet {
        /** The answer of the lake. */
        final Answer lake;
        /** The columns at the middles of its cells, {@value #SPREAD} at most, spread evenly over it. */
        final long[] columns;
        private volatile Boolean bay;
        private static final int SPREAD = 200;

        /** One cell in so many of a piece this large is asked about. */
        private static int step(int cells) { return (cells + SPREAD - 1) / SPREAD; }

        private Inlet(Answer lake, long[] columns) {
            this.lake = lake;
            this.columns = columns;
        }

        @FunctionalInterface interface Seen { boolean test(int x, int z); }

        @Override public boolean equals(Object other) { return other instanceof Inlet inlet && lake.equals(inlet.lake) && Arrays.equals(columns, inlet.columns); }
        @Override public int hashCode() { return 31 * lake.hashCode() + Arrays.hashCode(columns); }

        /** Whether water was seen at half of its columns at least. Asked once; where {@code seen} throws, again. */
        boolean bay(Seen seen) {
            Boolean known = bay;
            if (known != null) return known;
            int wet = 0;
            for (long at : columns) if (seen.test((int) (at >> 32), (int) at)) wet++;
            return bay = wet * 2 >= columns.length;
        }
    }

    /**
     * Blocks across a cell. That is wider than a map pixel over most of the world (9.3 blocks at
     * the equator at a block to the metre, 4.6 at 60 degrees), so a cell's middle alone cannot
     * tell that no land lies before the next: {@link #joined} looks between them.
     */
    static final int CELL = 8;
    /** Blocks between the points looked at from one cell's middle to the next: under half of any pixel. */
    private static final int LOOK = 2;
    /** Under this level, in metres, a lake joined to the open sea is the sea's. */
    private static final double TIDE = 2.5;
    /** Blocks from one of water to the next that count as touching. */
    private static final int ROUGH_EDGE = 5;
    /** How far over a level, in metres, the ground of water beside it that does not touch it may lie for it to be the same. */
    private static final double SCRAP_OVER = 5;
    /** Most cells of a scrap, and how many cells off the greater water or river beside it may lie. */
    private static final int SCRAP_CELLS = 8, SCRAP_REACH = 2;
    /** Cells across a tile. */
    static final int SIDE = 16;
    private static final int TILE = CELL * SIDE;
    /** The farthest a body may reach either way, in blocks, and the most parts it may have. */
    static final int SPAN = 16384;
    static final int PARTS = 4096;
    /** How far from the middle of the water's ground a reading counts, in metres. */
    static final double STRAY = 20;
    /** The share of a pool's readings under its level, and of its shore under its bank. */
    private static final double LOW_QUARTER = 0.25, GAP_SHARE = 0.05;
    /** The least share of a pool's readings within {@link #STRAY} of their middle. */
    private static final double KEPT = 0.85;
    /** How far a level may lie under the middle of the pool's ground, and a drowned valley's bed under its bank, in metres. */
    private static final double DROP = 8;
    /** How far the ground of a strip along a lake may read off the lake's level, in metres. */
    private static final int STRIP_OFF = 30;
    /** Metres of dry land, a pixel of the surface water record, across which water may still lead on, under a bridge or trees; and how far off a river of the other map gets that does. One that never does is a rim of such pixels on the bank. */
    private static final double NEARBY = 30, LEADS = 100;
    /** Metres a bay's mouth is wide at least, and metres its ground climbs in each as it goes back. */
    private static final double MOUTH = 60, STEEP = 0.1;
    /** Most cells of rivers followed from a stretch to learn whether they lead on. */
    private static final int MOST_LED = 1024;
    /** The most cells of a speck at a lake's edge, which may lie low where the land goes on falling. */
    private static final int SPECK = 4;
    /** How far off a pool the ground under narrower water may read and the water still be the pool's, in metres. */
    static final double NEAR = 4;
    /** How far a river falls from its first eighth to its last, and a stretch of one beside other water, in metres. */
    private static final double FALL = 4, CUT_FALL = 1.5;
    /** Water whose readings mostly lie this near their middle was measured at its surface, in metres. */
    private static final double FLAT = 0.5;
    /** The fewest readings that can show it was. */
    private static final int FLAT_READINGS = 16;
    /** Tiles kept, about 270 square kilometres of them at most, and parts whose answers are known. */
    private static final int TILES = 1 << 13, KNOWN = 1 << 14;
    /** Parts a thread follows before it waits its turn at the water's own lock, and the locks. */
    private static final int LARGE = 16, LOCKS = 64;
    /** Cells between the points {@link #scout} goes by, two to a tile each way, the most of them, and how many are kept. */
    private static final int STRIDE = SIDE / 2, SCOUTED = 1 << 12, VAST = 1 << 14;
    /** East, south, west, north: {@code (d + 2) % 4} is the way back. */
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};

    /**
     * One tile's water: {@code part} numbers each cell's part from 1, with 0 for dry land, and
     * {@code joins} tells whether each cell is joined to the next one east (1) and south (2),
     * over the tile's border too.
     */
    private record Tile(short[] part, byte[] joins) {
        int at(int i, int j) { return part[j * SIDE + i]; }
    }
    private static final Tile DRY = new Tile(new short[SIDE * SIDE], new byte[SIDE * SIDE]);
    private static final int SEA = -1, ICE = -2, REFUSED = -3;

    /** Greater water a scrap lies beside: the cell its water leads to, or else the nearest; the middle and the lowest of the scrap's ground, that cell's ground, whether the two touch, and whether the land {@link #fallsOn} beyond the scrap. */
    private record Beside(int cx, int cz, float middle, float lowest, float ground, boolean touches, boolean falls) {}

    /** The answers over one part: one for all its cells or {@code cells} for each cell of its tile, and, for a scrap, what lies beside it. */
    private record Found(Answer all, Answer[] cells, Beside beside) {
        Found(Answer all, Answer[] cells) { this(all, cells, null); }

        Answer at(int cell) { return cells == null ? all : cells[cell]; }
    }

    /** Nothing is known of the water for now. */
    static final Answer UNKNOWN = new Answer(Why.UNREAD);
    private static final Answer NOT_WATER = new Answer(Why.NOT_WATER), SLOPES = new Answer(Why.SLOPES), ROUGH = new Answer(Why.ROUGH),
            DROWNED = new Answer(Why.DROWNED), UNREAD = new Answer(Why.UNREAD);
    private static final Found SCRAP = new Found(new Answer(Why.SCRAP), null);
    private static final Found JOINS_SEA = new Found(new Answer(Why.SEA), null), JOINS_ICE = new Found(new Answer(Why.GLACIER), null),
            TOO_BIG = new Found(new Answer(Why.TOO_BIG), null);

    private final WaterMap map;
    private final Ground ground;
    private final HydroCache<Tile> tiles;
    private final HydroCache<Found> known;
    /** Parts of water a refused file left unjudged, by {@link WaterMap#arrivals} then: to follow and judge all of it for each column would take as long each time. */
    private final HydroCache<Refusal> refused = new HydroCache<>(1 << 12);
    private record Refusal(int asOf, RefusedDataException what) {}
    /** The points {@link #scout} went by in water it found too big. */
    private final HydroCache<Boolean> vast = new HydroCache<>(VAST);
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> tilesInFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, CompletableFuture<Long2ObjectOpenHashMap<Found>>> bodiesInFlight = new ConcurrentHashMap<>();
    private final ReentrantLock[] turns = new ReentrantLock[LOCKS];
    /** What those who held each lock found, while others wait for it. */
    @SuppressWarnings("unchecked")
    private final Long2ObjectOpenHashMap<Found>[] handed = new Long2ObjectOpenHashMap[LOCKS];
    private final AtomicInteger largeFollowed = new AtomicInteger();

    LakeLevels(WaterMap map, Ground ground) { this(map, ground, TILES, KNOWN); }

    /** Each cache holds at most twice its number of entries, and a quarter of that while memory is short. */
    LakeLevels(WaterMap map, Ground ground, int tiles, int known) {
        this.map = map;
        this.ground = ground;
        this.tiles = new HydroCache<>(tiles);
        this.known = new HydroCache<>(known);
        for (int k = 0; k < LOCKS; k++) turns[k] = new ReentrantLock();
    }

    /** Drops what the caches hold over their share of the memory now. */
    void shed() {
        tiles.shed();
        known.shed();
        vast.shed();
        refused.shed();
    }

    /** Entries held in memory. */
    int cached() { return tiles.size() + known() + held() + vast.size() + refused.size(); }

    /** Parts whose answers are known. */
    int known() { return known.size(); }

    /** Answers kept for threads that wait for them. For tests and reports only: read without the locks, so the count may be stale. */
    int held() {
        int held = 0;
        for (Long2ObjectOpenHashMap<Found> found : handed) if (found != null) held += found.size();
        return held;
    }

    /** Times water of more than {@value #LARGE} parts was followed to its end. */
    int largeFollowed() { return largeFollowed.get(); }

    /**
     * The answer for the water at a column: that of the nearest cell whose middle it reaches in a
     * straight line over water alone, its own first. A dry column has none.
     */
    Answer at(int x, int z) {
        switch (map.at(x, z)) {
            case NONE: return NOT_WATER;
            case SEA: return JOINS_SEA.all;
            case GLACIER: return JOINS_ICE.all;
            case REFUSED: throw refusal();
            case LAKE:
        }
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        int own = partAt(cx, cz);
        if (own != 0 && waterBetween(x, z, middle(cx), middle(cz))) return answer(cx, cz, own);
        // Of two as near, the first in reading order, so the column decides and nothing else.
        long tried = 1L << 12;
        while (true) {
            int best = -1, bestDistance = Integer.MAX_VALUE;
            for (int k = 0; k < 25; k++) {
                if ((tried >>> k & 1) != 0) continue;
                int dx = middle(cx + k % 5 - 2) - x, dz = middle(cz + k / 5 - 2) - z;
                if (dx * dx + dz * dz < bestDistance) { bestDistance = dx * dx + dz * dz; best = k; }
            }
            if (best < 0) return NOT_WATER;
            tried |= 1L << best;
            int nx = cx + best % 5 - 2, nz = cz + best / 5 - 2;
            int part = partAt(nx, nz);
            if (part != 0 && waterBetween(x, z, middle(nx), middle(nz))) return answer(nx, nz, part);
        }
    }

    /**
     * The answer for a voxel of water, {@code size} blocks across with this column in its middle: the column's own; or
     * that of the water it touches round a bend ({@link #reach}), unless its ground lies more than {@value #NEAR} metres
     * under that water's level or more than {@value #DROP} over both the level and the ground there, which a lagoon's ground does not tell; or that of the
     * nearest water cell whose middle lies in the voxel, of two as near the first in reading order, if the column's
     * ground lies at its level ({@link #fits}), or for a dry one at the bed there. A voxel no wider than a cell looks no farther than the cell it is in.
     */
    Answer at(int x, int z, int size) {
        Answer own = at(x, z);
        if (own.why() != Why.NOT_WATER) return own;
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL), half = size / 2;
        // The middle of a wide voxel of water may itself be dry: then it touches nothing.
        if (map.wet(x, z) && waterRound(cx, cz)) {
            long cell = reach(LongArrayList.of(tileKey(x, z)), cx - 2, cz - 2, cx + 2, cz + 2, (nx, nz) -> partAt(nx, nz) != 0);
            if (cell != NOWHERE) {
                int tx = tileX(cell), tz = tileZ(cell);
                Answer touched = answer(tx, tz, partAt(tx, tz));
                if (!touched.level() || touched.unmeasured()) return touched;
                double metres = ground.metres(x, z);
                if (metres >= touched.metres - NEAR && metres <= highest(touched.metres, ground.metres(middle(tx), middle(tz)))) return touched;
            }
        }
        if (size > CELL) {
            int best = Integer.MAX_VALUE;
            for (int j = Math.floorDiv(z - half, CELL); middle(j) < z + half; j++) for (int i = Math.floorDiv(x - half, CELL); middle(i) < x + half; i++) {
                int dx = middle(i) - x, dz = middle(j) - z;
                if (dx < -half || dz < -half || dx * dx + dz * dz >= best || partAt(i, j) == 0) continue;
                best = dx * dx + dz * dz;
                cx = i;
                cz = j;
            }
            if (best == Integer.MAX_VALUE) return own;
        } else if (partAt(cx, cz) == 0) return own;
        Answer found = answer(cx, cz, partAt(cx, cz));
        if (!found.level()) return size > CELL ? found : own;
        if (found.unmeasured() && (size > CELL || map.wet(x, z))) return found;
        double metres = ground.metres(x, z), over = found.metres;
        // A wide voxel with a dry middle lies on the shore, and where the survey tilts a lake the shore climbs with its bed.
        if (size > CELL && !map.wet(x, z)) over = highest(over, ground.metres(middle(cx), middle(cz))) - DROP;
        return metres >= found.metres - CUT_FALL && metres <= over + SCRAP_OVER ? found : own;
    }

    /** Whether ground lies near enough a level for its water to be the same, though no water shows it: less may lack than stand over it. */
    private static boolean fits(double ground, double level) { return ground >= level - CUT_FALL && ground <= level + SCRAP_OVER; }

    /** The highest ground that water at a level is taken to touch, where its own bed there may be unread. */
    private static double highest(double level, double bed) { return (bed > level ? bed : level) + DROP; }

    private boolean waterRound(int cx, int cz) {
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) if (partAt(cx + i, cz + j) != 0) return true;
        return false;
    }

    @FunctionalInterface private interface Cells { boolean test(int cx, int cz); }

    private static final long NOWHERE = Long.MIN_VALUE;

    /**
     * The first cell looked for whose middle water leads to from some blocks, going no farther than a square of cells,
     * or {@link #NOWHERE}. Fewer than {@value #ROUGH_EDGE} dry blocks do not part
     * water: the map's edges are roughened by as much, which leaves flecks of water off a shore.
     */
    private long reach(LongArrayList from, int west, int north, int east, int south, Cells wanted) {
        int side = (east - west + 1) * CELL, x0 = west * CELL, z0 = north * CELL;
        java.util.BitSet seen = new java.util.BitSet(side * (south - north + 1) * CELL);
        for (long at : from) seen.set((tileZ(at) - z0) * side + tileX(at) - x0);
        for (int head = 0; head < from.size(); head++) {
            int x = tileX(from.getLong(head)), z = tileZ(from.getLong(head));
            for (int j = -ROUGH_EDGE; j <= ROUGH_EDGE; j++) for (int i = -ROUGH_EDGE; i <= ROUGH_EDGE; i++) {
                int nx = x + i, nz = z + j, cx = Math.floorDiv(nx, CELL), cz = Math.floorDiv(nz, CELL), k = (nz - z0) * side + nx - x0;
                if (cx < west || cx > east || cz < north || cz > south || seen.get(k)) continue;
                seen.set(k);
                if (!map.wet(nx, nz)) continue;
                if (nx == middle(cx) && nz == middle(cz) && wanted.test(cx, cz)) return tileKey(cx, cz);
                from.add(tileKey(nx, nz));
            }
        }
        return NOWHERE;
    }

    private static int middle(int cell) { return cell * CELL + CELL / 2; }

    /** Whether every block of the straight line between two is water, the ends aside. */
    private boolean waterBetween(int x0, int z0, int x1, int z1) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0));
        for (int k = 1; k < steps; k++) {
            if (!map.wet(x0 + Math.round((x1 - x0) * k / (float) steps), z0 + Math.round((z1 - z0) * k / (float) steps))) return false;
        }
        return true;
    }

    private int partAt(int cx, int cz) {
        return tile(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)).at(Math.floorMod(cx, SIDE), Math.floorMod(cz, SIDE));
    }

    private Answer answer(int cx, int cz, int part) {
        if (part == SEA) return JOINS_SEA.all;
        if (part == ICE) return JOINS_ICE.all;
        if (part == REFUSED) throw refusal();
        long key = partKey(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE), part);
        Found found = known.get(key);
        if (found == null) found = find(key);
        Beside by = found.beside;
        if (by != null) {
            // The water beside a scrap is never a scrap itself, so this goes one step and no further.
            Answer beside = answer(by.cx, by.cz, partAt(by.cx, by.cz));
            // Only what the map shows right there counts as sea: water that joins both sea and ice is one or the other by where a walk began.
            double level = beside.level() ? beside.metres : partAt(by.cx, by.cz) == SEA ? 0 : by.ground;
            boolean low = by.middle < level - NEAR && !(by.falls && by.middle >= level - STRIP_OFF);
            if (by.touches ? beside.unmeasured() || !(low || by.lowest > highest(level, by.ground)) : fits(by.middle, level)) return beside;
        }
        return found.at(Math.floorMod(cz, SIDE) * SIDE + Math.floorMod(cx, SIDE));
    }

    /** How many cells off water may lie with {@value #NEARBY} metres of dry land between, at a cell. */
    private int nearby(double span) { return span > 0 ? (int) Math.min(Math.ceil(NEARBY / span) + 1, 16) : 16; }

    private double span(int cx, int cz) { return CELL * map.metresPerBlock(middle(cx), middle(cz)); }

    /** Whether a cell has a river's water from another map, where the lakes' has none. */
    private boolean river(int cx, int cz) {
        for (int j = CELL / 4; j < CELL; j += CELL / 2) for (int i = CELL / 4; i < CELL; i += CELL / 2) if (map.river(cx * CELL + i, cz * CELL + j)) return true;
        return false;
    }

    // Tiles --------------------------------------------------------------------------------------

    /** 28 bits of a tile's X, 27 of its Z and 9 of a part in it. */
    private static long partKey(int tx, int tz, int part) { return (long) tx << 36 | (tz & 0x7FFFFFFL) << 9 | part; }
    private static long tileKey(int tx, int tz) { return partKey(tx, tz, 0); }
    private static int tileX(long key) { return (int) (key >> 36); }
    private static int tileZ(long key) { return (int) (key << 28 >> 37); }
    private static int part(long key) { return (int) (key & 0x1FF); }

    private Tile tile(int tx, int tz) {
        long key = tileKey(tx, tz);
        Tile found = tiles.get(key);
        return found != null ? found : once(tilesInFlight, key, () -> {
            Tile again = tiles.get(key);
            if (again != null) return again;
            Tile read = readTile(tx, tz);
            tiles.put(key, read);
            return read;
        });
    }

    private Tile readTile(int tx, int tz) {
        short[] part = new short[SIDE * SIDE];
        final short water = Short.MIN_VALUE;
        boolean dry = true;
        for (int k = 0; k < part.length; k++) {
            part[k] = switch (map.at(middle(tx * SIDE + k % SIDE), middle(tz * SIDE + k / SIDE))) {
                case NONE -> 0;
                case LAKE -> water;
                case SEA -> SEA;
                case GLACIER -> ICE;
                case REFUSED -> REFUSED;
            };
            dry &= part[k] == 0;
        }
        if (dry) return DRY;
        byte[] joins = new byte[SIDE * SIDE];
        for (int k = 0; k < part.length; k++) {
            if (part[k] == 0) continue;
            int i = k % SIDE, j = k / SIDE;
            for (int d = 0; d < 2; d++) {
                boolean inside = i + DX[d] < SIDE && j + DZ[d] < SIDE;
                int other = inside ? part[k + DX[d] + DZ[d] * SIDE] : water;
                // Sea is sea and ice is ice, joined or not.
                if (other == 0 || other == part[k] && other != water) continue;
                if (joined(middle(tx * SIDE + i), middle(tz * SIDE + j), d, inside)) joins[k] |= (byte) (1 << d);
            }
        }
        int[] queue = new int[part.length];
        short parts = 0;
        for (int start = 0; start < part.length; start++) {
            if (part[start] != water) continue;
            int head = 0, tail = 0;
            part[start] = ++parts;
            queue[tail++] = start;
            while (head < tail) {
                int at = queue[head++], i = at % SIDE, j = at / SIDE;
                for (int d = 0; d < 4; d++) {
                    int ni = i + DX[d], nj = j + DZ[d], n = nj * SIDE + ni;
                    if (ni < 0 || nj < 0 || ni >= SIDE || nj >= SIDE || part[n] != water) continue;
                    if ((joins[d < 2 ? at : n] >> d % 2 & 1) == 0) continue;
                    part[n] = parts;
                    queue[tail++] = n;
                }
            }
        }
        return new Tile(part, joins);
    }

    /**
     * Whether a cell is joined to the next one: the map is wet at every {@value #LOOK}nd block from
     * middle to middle, or, where a spit lies in that line, there is a way round it from block to
     * block within the two cells.
     */
    private boolean joined(int x, int z, int d, boolean endKnown) {
        if (!endKnown && !map.wet(x + DX[d] * CELL, z + DZ[d] * CELL)) return false;
        for (int step = LOOK; step < CELL; step += LOOK)
            if (!map.wet(x + DX[d] * step, z + DZ[d] * step)) return wayRound(x - CELL / 2, z - CELL / 2, d);
        return true;
    }

    /** Whether water leads side by side from a cell's middle to the next one's, in the two cells whose first block is given. */
    private boolean wayRound(int x0, int z0, int d) {
        int wide = CELL + DX[d] * CELL, high = CELL + DZ[d] * CELL, tail = 0;
        int start = CELL / 2 * wide + CELL / 2, end = start + CELL * (DX[d] + DZ[d] * wide);
        boolean[] seen = new boolean[wide * high];
        int[] queue = new int[wide * high];
        seen[start] = true;
        queue[tail++] = start;
        for (int head = 0; head < tail; head++) {
            int at = queue[head], i = at % wide, j = at / wide;
            if (at == end) return true;
            for (int side = 0; side < 4; side++) {
                int ni = i + DX[side], nj = j + DZ[side], n = nj * wide + ni;
                if (ni < 0 || nj < 0 || ni >= wide || nj >= high || seen[n]) continue;
                seen[n] = true;
                if (map.wet(x0 + ni, z0 + nj)) queue[tail++] = n;
            }
        }
        return false;
    }

    // Bodies -------------------------------------------------------------------------------------

    /** The body being followed: its parts, and the tiles they and their neighbours lie in. */
    private final class Body {
        final Long2ObjectOpenHashMap<Tile> near = new Long2ObjectOpenHashMap<>();
        final LongOpenHashSet parts = new LongOpenHashSet();

        Tile tile(int tx, int tz) {
            long key = tileKey(tx, tz);
            Tile tile = near.get(key);
            if (tile == null) near.put(key, tile = LakeLevels.this.tile(tx, tz));
            return tile;
        }

        int cell(int cx, int cz) {
            return tile(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)).at(Math.floorMod(cx, SIDE), Math.floorMod(cz, SIDE));
        }

        /** Whether a cell is joined to the one beside it. */
        boolean joins(int cx, int cz, int d) {
            int ox = d < 2 ? cx : cx + DX[d], oz = d < 2 ? cz : cz + DZ[d];
            return (tile(Math.floorDiv(ox, SIDE), Math.floorDiv(oz, SIDE)).joins[Math.floorMod(oz, SIDE) * SIDE + Math.floorMod(ox, SIDE)] >> d % 2 & 1) != 0;
        }

        /** Adds the parts joined to one from other tiles to {@code out}, or returns the sea or ice it joins, else 0. */
        int beside(long key, LongArrayList out) {
            int tx = tileX(key), tz = tileZ(key), part = part(key);
            Tile tile = tile(tx, tz);
            out.clear();
            for (int k = 0; k < SIDE * SIDE; k++) {
                if (tile.part[k] != part) continue;
                int cx = tx * SIDE + k % SIDE, cz = tz * SIDE + k / SIDE;
                for (int d = 0; d < 4; d++) {
                    if (!joins(cx, cz, d)) continue;
                    int other = cell(cx + DX[d], cz + DZ[d]);
                    if (other < 0) return other;
                    int ox = Math.floorDiv(cx + DX[d], SIDE), oz = Math.floorDiv(cz + DZ[d], SIDE);
                    if (ox == tx && oz == tz) continue;
                    long next = partKey(ox, oz, other);
                    if (!out.contains(next)) out.add(next);
                }
            }
            return 0;
        }

        // Following it, reading no ground.

        /**
         * Those not yet looked round, the farthest east, south, west and north in front. They are taken
         * from each in turn, for water past the limits shows it soonest at its ends.
         */
        private final List<PriorityQueue<long[]>> ends = new ArrayList<>();
        private final LongOpenHashSet looked = new LongOpenHashSet();
        private int waiting, turn;
        final LongArrayList beside = new LongArrayList();
        int west, east, north, south;
        long name;

        Body(long start) {
            name = start;
            west = east = tileX(start);
            north = south = tileZ(start);
            parts.add(start);
            for (int d = 0; d < 4; d++) ends.add(new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(b[0], a[0]) : Long.compare(a[1], b[1])));
            add(start);
        }

        private void add(long part) {
            for (int d = 0; d < 4; d++) ends.get(d).add(new long[] {tileX(part) * DX[d] + tileZ(part) * DZ[d], part});
            waiting++;
        }

        private long poll() {
            while (true) {
                long[] next = ends.get(turn++ & 3).poll();
                if (next == null || !looked.add(next[1])) continue;
                waiting--;
                return next[1];
            }
        }

        boolean ended() { return waiting == 0; }

        /**
         * Follows the body until it ends or holds {@code most} parts. The answer, if it has one as
         * a whole. A neighbour known to join the sea or ice, or to be too big, is of this same body.
         */
        Found follow(int most) {
            while (!ended() && parts.size() <= most) {
                int joins = beside(poll(), beside);
                if (joins == REFUSED) throw refusal();
                if (joins != 0) return joins == SEA ? JOINS_SEA : JOINS_ICE;
                for (int k = 0; k < beside.size(); k++) {
                    long next = beside.getLong(k);
                    if (!parts.add(next)) continue;
                    add(next);
                    name = Math.min(name, next);
                    west = Math.min(west, tileX(next));
                    east = Math.max(east, tileX(next));
                    north = Math.min(north, tileZ(next));
                    south = Math.max(south, tileZ(next));
                    if (Math.max(east - west, south - north) >= SPAN / TILE || parts.size() > PARTS) return TOO_BIG;
                    Found found = known.get(next);
                    if (found == TOO_BIG || found == JOINS_SEA || found == JOINS_ICE) return found;
                    if (vast(next)) return TOO_BIG;
                }
            }
            return null;
        }

        /** Whether a scout went by a part in water too big. */
        boolean vast(long key) {
            int tx = tileX(key), tz = tileZ(key);
            for (int k = 0; k < 4; k++) {
                int cx = tx * SIDE + STRIDE / 2 + (k & 1) * STRIDE, cz = tz * SIDE + STRIDE / 2 + (k >> 1) * STRIDE;
                if (LakeLevels.this.vast.get(tileKey(cx, cz)) != null && cell(cx, cz) == part(key)) return true;
            }
            return false;
        }

        /**
         * Whether water that has not ended by now is too big, or joins the sea or ice, told from straight lines alone:
         * it goes from every eighth cell to the next where the map is wet at each point {@link #joined} looks at between
         * them, so the cells there are joined, and what these lines reach is of this body. That reads an eighth of what
         * following it does. Null where the lines do not show it: the body must be followed.
         */
        Found scout() {
            LongOpenHashSet seen = new LongOpenHashSet();
            List<PriorityQueue<long[]>> far = new ArrayList<>();
            for (int d = 0; d < 4; d++) far.add(new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(b[0], a[0]) : Long.compare(a[1], b[1])));
            for (long key : parts) for (int k = 0; k < 4; k++) {
                int cx = tileX(key) * SIDE + STRIDE / 2 + (k & 1) * STRIDE, cz = tileZ(key) * SIDE + STRIDE / 2 + (k >> 1) * STRIDE;
                if (cell(cx, cz) == part(key)) scoutOn(cx, cz, seen, far);
            }
            LongOpenHashSet left = new LongOpenHashSet();
            int least = west, most = east, top = north, bottom = south;
            for (int d = 0; seen.size() < SCOUTED; d = d + 1 & 3) {
                long[] next = far.get(d).poll();
                if (next == null) return null;
                if (!left.add(next[1])) continue;
                int cx = tileX(next[1]), cz = tileZ(next[1]);
                for (int e = 0; e < 4; e++) {
                    int nx = cx + DX[e] * STRIDE, nz = cz + DZ[e] * STRIDE;
                    if (seen.contains(tileKey(nx, nz))) continue;
                    Water line = line(cx, cz, e);
                    if (line == Water.NONE) continue;
                    if (line == Water.REFUSED) throw refusal();
                    if (line != Water.LAKE) return line == Water.SEA ? JOINS_SEA : JOINS_ICE;
                    scoutOn(nx, nz, seen, far);
                    least = Math.min(least, Math.floorDiv(nx, SIDE));
                    most = Math.max(most, Math.floorDiv(nx, SIDE));
                    top = Math.min(top, Math.floorDiv(nz, SIDE));
                    bottom = Math.max(bottom, Math.floorDiv(nz, SIDE));
                }
                if (Math.max(most - least, bottom - top) < SPAN / TILE) continue;
                for (long at : seen) LakeLevels.this.vast.putOrReplace(at, Boolean.TRUE);
                return TOO_BIG;
            }
            return null;
        }

        private void scoutOn(int cx, int cz, LongOpenHashSet seen, List<PriorityQueue<long[]>> far) {
            long at = tileKey(cx, cz);
            if (seen.add(at)) for (int d = 0; d < 4; d++) far.get(d).add(new long[] {(long) cx * DX[d] + (long) cz * DZ[d], at});
        }

        /** The water all along a straight line of cells, or the sea or ice first met on it. */
        private Water line(int cx, int cz, int d) {
            int x = middle(cx), z = middle(cz);
            for (int step = LOOK; step <= STRIDE * CELL; step += LOOK) {
                int px = x + DX[d] * step, pz = z + DZ[d] * step;
                if (!map.wet(px, pz)) return Water.NONE;
                Water here = step % CELL == 0 ? map.at(px, pz) : Water.LAKE;
                if (here != Water.LAKE) return here;
            }
            return Water.LAKE;
        }
    }

    /** Finds and judges the whole body a part belongs to, and answers for all its parts at once; or throws while a refused file could change the answer, which is not kept. */
    private Found find(long start) {
        Refusal before = refused.get(start);
        int asOf = map.arrivals();
        if (before != null && before.asOf == asOf) throw new RefusedDataException(before.what.getMessage(), before.what.trouble());
        Body body = new Body(start);
        try { return find(start, body); }
        catch (RefusedDataException what) {
            if (!Thread.currentThread().isInterrupted()) for (long part : body.parts) refused.putOrReplace(part, new Refusal(asOf, what));
            throw what;
        }
    }

    private static RefusedDataException refusal() { return new RefusedDataException("Land cover to tell a lake from the sea by was refused"); }

    private Found find(long start, Body body) {
        Found whole = body.follow(LARGE);
        if (whole != null || body.ended()) return settle(start, body, whole).get(start);
        // Large water is worth waiting for: one thread at a time follows any in this stretch of country, and the
        // rest find it known, or are handed it, as a small cache may have dropped it. Small water never waits, and
        // whoever holds a lock takes no other, so none can wait in a ring.
        int stretch = Math.floorMod(tileX(start) * TILE / SPAN * 31 + tileZ(start) * TILE / SPAN, LOCKS);
        ReentrantLock turn = turns[stretch];
        try { turn.lockInterruptibly(); }
        catch (InterruptedException interrupted) {
            // It may have been the last that what was found is kept for.
            if (turn.tryLock()) release(stretch);
            throw interrupted();
        }
        try {
            Found again = known.get(start);
            if (again == null && handed[stretch] != null) again = handed[stretch].get(start);
            if (again == null) {
                largeFollowed.incrementAndGet();
                Long2ObjectOpenHashMap<Found> found = settle(start, body, large(body));
                again = found.get(start);
                // A copy, for threads under other locks may have been given the very same map.
                if (handed[stretch] == null) handed[stretch] = new Long2ObjectOpenHashMap<>(found); else handed[stretch].putAll(found);
            }
            return again;
        } finally { release(stretch); }
    }

    /** Follows a body past {@link #LARGE} parts to its end, or until it is known to have none in reach. */
    private Found large(Body body) {
        // Another thread may have found out meanwhile.
        for (long part : body.parts) if (body.vast(part)) return TOO_BIG;
        Found scouted = body.scout();
        return scouted != null ? scouted : body.follow(Integer.MAX_VALUE);
    }

    /** Gives a lock back, and forgets what was found under it once nobody waits. */
    private void release(int stretch) {
        ReentrantLock turn = turns[stretch];
        boolean kept;
        do {
            if (!turn.hasQueuedThreads()) handed[stretch] = null;
            kept = handed[stretch] != null;
            turn.unlock();
            // The last to wait may have been interrupted meanwhile, and found the lock still held.
        } while (kept && !turn.hasQueuedThreads() && turn.tryLock());
    }

    /** Judges a body followed to its end, unless it has one answer as a whole, and keeps and returns what is found, of the part asked for at least. Other threads may get the same map: nobody may change it. */
    private Long2ObjectOpenHashMap<Found> settle(long start, Body body, Found whole) {
        if (whole != null) {
            Long2ObjectOpenHashMap<Found> found = new Long2ObjectOpenHashMap<>();
            for (long part : body.parts) {
                known.put(part, whole);
                found.put(part, whole);
            }
            return found;
        }
        // Its lowest part stands for the body, so threads that came in by different parts share the reading of its ground.
        // One that finds the body known by then has its own part alone to hand on, and the others ask again.
        while (true) {
            Long2ObjectOpenHashMap<Found> found = once(bodiesInFlight, body.name, () -> {
                Found again = known.get(start);
                Found scrap = again == null ? scrap(body) : null;
                Long2ObjectOpenHashMap<Found> answers = again == null && scrap != SCRAP ? new Judge(body).judge() : new Long2ObjectOpenHashMap<>();
                if (scrap == SCRAP) for (long part : body.parts) answers.put(part, scrap);
                else if (scrap != null) answers.replaceAll((part, own) -> new Found(own.all, own.cells, scrap.beside));
                if (again != null) answers.put(start, again);
                else for (long part : body.parts) known.put(part, answers.get(part));
                return answers;
            });
            if (found.containsKey(start)) return found;
        }
    }

    /** What a body of at most {@link #SCRAP_CELLS} cells has from the greater water or the river beside it, or null where it lies alone or is greater itself. */
    private Found scrap(Body body) {
        if (body.parts.size() > SCRAP_CELLS) return null;
        long[] parts = body.parts.toLongArray();
        java.util.Arrays.sort(parts);
        LongArrayList cells = new LongArrayList();
        for (long key : parts) {
            Tile tile = body.tile(tileX(key), tileZ(key));
            for (int k = 0; k < SIDE * SIDE; k++) {
                if (tile.part[k] != part(key)) continue;
                if (cells.size() == SCRAP_CELLS) return null;
                cells.add(tileKey(tileX(key) * SIDE + k % SIDE, tileZ(key) * SIDE + k / SIDE));
            }
        }
        // The nearest, of two as near the first in reading order.
        int bestX = 0, bestZ = 0, best = Integer.MAX_VALUE;
        LongOpenHashSet round = new LongOpenHashSet();
        for (int c = 0; c < cells.size(); c++) {
            int cx = tileX(cells.getLong(c)), cz = tileZ(cells.getLong(c));
            for (int j = -SCRAP_REACH; j <= SCRAP_REACH; j++) for (int i = -SCRAP_REACH; i <= SCRAP_REACH; i++) {
                int nx = cx + i, nz = cz + j, distance = i * i + j * j;
                round.add(tileKey(nx, nz));
                if (distance > best || distance == best && (nz > bestZ || nz == bestZ && nx >= bestX)) continue;
                if (!greater(body, nx, nz)) continue;
                best = distance;
                bestX = nx;
                bestZ = nz;
            }
        }
        if (best != Integer.MAX_VALUE) {
            FloatArrayList under = new FloatArrayList();
            for (long cell : cells) {
                float read = (float) ground.metres(middle(tileX(cell)), middle(tileZ(cell)));
                if (!Float.isNaN(read)) under.add(read);
            }
            float middle = under.isEmpty() ? Float.NaN : quantile(under, 0.5), lowest = under.isEmpty() ? Float.NaN : quantile(under, 0);
            // The water it touches need not be the nearest: another may lie closer behind dry land.
            long touched = touched(body, cells);
            if (touched != NOWHERE) {
                bestX = tileX(touched);
                bestZ = tileZ(touched);
            }
            FloatArrayList beyond = new FloatArrayList();
            if (touched != NOWHERE && cells.size() <= SPECK) for (long cell : cells) beyond(body, tileX(cell), tileZ(cell), beyond);
            return new Found(null, null, new Beside(bestX, bestZ, middle, lowest, (float) ground.metres(middle(bestX), middle(bestZ)), touched != NOWHERE, fallsOn(beyond, middle)));
        }
        for (long cell : round) if (river(tileX(cell), tileZ(cell))) return SCRAP;
        return null;
    }

    /** Adds the ground two cells past the dry shore of a cell of water, on each side where that is land too. */
    private void beyond(Body body, int cx, int cz, FloatArrayList beyond) {
        for (int d = 0; d < 4; d++) {
            int far = 3;
            if (body.cell(cx + DX[d], cz + DZ[d]) != 0 || body.cell(cx + far * DX[d], cz + far * DZ[d]) != 0) continue;
            float read = (float) ground.metres(middle(cx + far * DX[d]), middle(cz + far * DZ[d]));
            if (!Float.isNaN(read)) beyond.add(read);
        }
    }

    /** Whether the land beyond low water's shore goes on falling, as past the edge of a dam that the survey blurs. The water let out under a dam lies at the bottom of its valley. */
    private static boolean fallsOn(FloatArrayList beyond, float middle) { return !beyond.isEmpty() && quantile(beyond, LOW_QUARTER) < middle - NEAR; }

    /** The cell of greater water that water leads to from a scrap, no farther off than {@link #SCRAP_REACH} cells, or {@link #NOWHERE}. */
    private long touched(Body body, LongArrayList cells) {
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE, north = Integer.MAX_VALUE, south = Integer.MIN_VALUE;
        LongArrayList from = new LongArrayList();
        for (long cell : cells) {
            west = Math.min(west, tileX(cell) - SCRAP_REACH);
            east = Math.max(east, tileX(cell) + SCRAP_REACH);
            north = Math.min(north, tileZ(cell) - SCRAP_REACH);
            south = Math.max(south, tileZ(cell) + SCRAP_REACH);
            from.add(tileKey(middle(tileX(cell)), middle(tileZ(cell))));
        }
        return reach(from, west, north, east, south, (cx, cz) -> greater(body, cx, cz));
    }

    /** Whether a cell is water other than a body's, the sea or ice or a body that is no scrap. */
    private boolean greater(Body body, int cx, int cz) {
        int tx = Math.floorDiv(cx, SIDE), tz = Math.floorDiv(cz, SIDE), part = body.cell(cx, cz);
        if (part < 0) return true;
        if (part == 0 || body.parts.contains(partKey(tx, tz, part))) return false;
        LongArrayList joined = LongArrayList.of(tileKey(cx, cz));
        for (int head = 0; head < joined.size(); head++) for (int d = 0; d < 4; d++) {
            int ox = tileX(joined.getLong(head)), oz = tileZ(joined.getLong(head));
            long next = tileKey(ox + DX[d], oz + DZ[d]);
            if (!body.joins(ox, oz, d) || joined.contains(next)) continue;
            joined.add(next);
            if (joined.size() > SCRAP_CELLS) return true;
        }
        return false;
    }

    /**
     * Tells one whole body's water apart and gives each piece its answer. Everything runs over the
     * body's cells in the order of their numbers, which the map alone fixes.
     *
     * <p>Shape comes first: the widest water left is a {@link #pool}, taken by the map alone. Only
     * then is the ground asked whether that pool falls, and what its level is.
     */
    private final class Judge {
        /** Weights of a step to a side and across a corner; five stand for a cell. */
        private static final int SIDEWAYS = 5, ACROSS = 7;
        /** Cells of a body all of whose ground is read; and the distance from shore within which any body's is, in cells. */
        private static final int READ_ALL = 1 << 16, READ_SHORE = 4;
        /** Steps along the water within which the ground under a cell is taken. */
        private static final int WINDOW = 4;
        /** How far a leftover may reach past a pool and still be its ragged shore, in cells. */
        private static final int FRINGE = 4;
        /** Sections of one size a pool is cut into along its length. */
        private static final int SECTIONS = 8;
        /** The least square of a river's length to its area, and that of a piece of one beside wider water; and the share of its ups and downs that go one way. */
        private static final double LONG = 4, CUT_LONG = 2, STEADY = 0.6;
        /** The deepest a strip along a lake may be on average, in cells, and how far one may read over the lake it is given to through another, in metres. */
        private static final int STRIP_DEEP = 10, CHAIN = 60;
        /** Places of a pool asked whether the sea is near. */
        private static final int ASKED = 32;
        /** Most cells of an inlet. */
        private static final int INLET = 1 << 12;
        /** An island is large if a pool is less than this many times its size. */
        private static final int BRAID = 8;
        /** The least share of a pool's greatest width that its water keeps, and that asked where so wide a pool turns out to hold two waters. */
        private static final double BROAD = 0.5, BROADER = 0.75;

        private final Body body;
        private final long[] parts;
        private final Long2IntOpenHashMap firstOf = new Long2IntOpenHashMap();
        private final int[][] indexes;
        /** The water's cells, numbered first, and with the islands' after them. */
        private final int n, all;
        /** Each cell's place, the four cells it is joined to or -1, and its distance to the edge of the water, islands aside. */
        private final int[] xs, zs, next, depth;
        /** The readings, NaN where there is none, those not asked for, and which cells were read on the even lattice. */
        private final float[] metres;
        private final boolean[] unasked, lattice;
        private final int stride;
        private final Long2FloatOpenHashMap shore = new Long2FloatOpenHashMap();
        /** The piece each cell is in while pieces are told apart, its distance in the last {@link #spread}, the pool it went to, and its answer. */
        private final int[] piece, distance;
        private final Pool[] settled;
        private final IntArrayList touched = new IntArrayList();
        private final IntArrayList[] rings = new IntArrayList[ACROSS + 1];
        private int pieces;

        /** What was found of a pool: its answer, the middle of its ground, its turn, and its greatest distance to the shore. */
        private record Pool(Answer answer, float middle, int turn, int wide) {}

        Judge(Body body) {
            this.body = body;
            parts = body.parts.toLongArray();
            Arrays.sort(parts);
            // Every cell of the body gets a number, tile by tile.
            firstOf.defaultReturnValue(-1);
            List<int[]> tiles = new ArrayList<>();
            IntArrayList x = new IntArrayList(), z = new IntArrayList();
            for (long part : parts) {
                int tx = tileX(part), tz = tileZ(part);
                long key = tileKey(tx, tz);
                int slot = firstOf.get(key);
                if (slot < 0) {
                    firstOf.put(key, slot = tiles.size());
                    int[] none = new int[SIDE * SIDE];
                    Arrays.fill(none, -1);
                    tiles.add(none);
                }
                Tile tile = body.tile(tx, tz);
                for (int k = 0; k < SIDE * SIDE; k++) if (tile.part[k] == part(part)) {
                    tiles.get(slot)[k] = x.size();
                    x.add(tx * SIDE + k % SIDE);
                    z.add(tz * SIDE + k / SIDE);
                }
            }
            indexes = tiles.toArray(int[][]::new);
            n = x.size();
            Long2IntOpenHashMap islands = islands(x, z);
            xs = x.toIntArray();
            zs = z.toIntArray();
            all = xs.length;
            stride = n <= READ_ALL ? 1 : n <= 4 * READ_ALL ? 2 : 4;
            next = new int[4 * all];
            for (int k = 0; k < all; k++) for (int d = 0; d < 4; d++) {
                int cx = xs[k] + DX[d], cz = zs[k] + DZ[d], island = islands.get(place(cx, cz)), water = index(cx, cz);
                next[4 * k + d] = island >= 0 ? island : water >= 0 && (k >= n || body.joins(xs[k], zs[k], d)) ? water : -1;
            }
            metres = new float[all];
            unasked = new boolean[all];
            lattice = new boolean[all];
            piece = new int[all];
            distance = new int[all];
            Arrays.fill(distance, FAR);
            settled = new Pool[all];
            for (int k = 0; k < rings.length; k++) rings[k] = new IntArrayList();
            depth = new int[all];
            IntArrayList edge = new IntArrayList();
            for (int k = 0; k < all; k++) for (int d = 0; d < 4; d++) if (next[4 * k + d] < 0) { edge.add(k); break; }
            spread(edge, null, 0, FAR - 1);
            System.arraycopy(distance, 0, depth, 0, all);
        }

        private static final int FAR = Integer.MAX_VALUE;

        private static long place(int cx, int cz) { return (long) cx << 32 | cz & 0xFFFFFFFFL; }

        private int index(int cx, int cz) {
            int slot = firstOf.get(tileKey(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)));
            return slot < 0 ? -1 : indexes[slot][Math.floorMod(cz, SIDE) * SIDE + Math.floorMod(cx, SIDE)];
        }

        /**
         * Numbers the cells of the islands, which do not count against the width of the water round
         * them: a lake is no narrower for one. An island is land closed in by this water and no larger
         * than all of it.
         */
        private Long2IntOpenHashMap islands(IntArrayList x, IntArrayList z) {
            Long2IntOpenHashMap islands = new Long2IntOpenHashMap(), seen = new Long2IntOpenHashMap();
            islands.defaultReturnValue(-1);
            LongArrayList land = new LongArrayList();
            int flood = 0;
            for (int k = 0; k < n; k++) for (int d = 0; d < 4; d++) {
                int sx = x.getInt(k) + DX[d], sz = z.getInt(k) + DZ[d];
                if (index(sx, sz) >= 0 || seen.containsKey(place(sx, sz))) continue;
                // Open country runs on past any island's size, or into country already found to.
                flood++;
                land.clear();
                land.add(place(sx, sz));
                seen.put(place(sx, sz), flood);
                boolean open = false;
                for (int head = 0; head < land.size() && !open; head++) {
                    int cx = (int) (land.getLong(head) >> 32), cz = (int) land.getLong(head);
                    open = land.size() > n;
                    for (int e = 0; e < 4 && !open; e++) {
                        int ox = cx + DX[e], oz = cz + DZ[e];
                        if (index(ox, oz) >= 0) continue;
                        int before = seen.putIfAbsent(place(ox, oz), flood);
                        if (before == 0) land.add(place(ox, oz)); else open = before != flood;
                    }
                }
                if (open) continue;
                for (long at : land) {
                    islands.put(at, x.size());
                    x.add((int) (at >> 32));
                    z.add((int) at);
                }
            }
            return islands;
        }

        Long2ObjectOpenHashMap<Found> judge() {
            read();
            int[] whole = new int[all];
            for (int k = 0; k < all; k++) whole[k] = k;
            // The piece with the widest water goes first, and of two as wide the one with the lowest cell there. Each turn
            // settles at least its pool. Water that keeps falling to bits is a river's: past a share of work, the rest is one.
            PriorityQueue<int[]> waiting = new PriorityQueue<>((a, b) -> depth[a[0]] != depth[b[0]] ? depth[b[0]] - depth[a[0]] : a[0] - b[0]);
            queue(whole, waiting);
            long work = 32L * all + (1 << 22);
            int turn = 0;
            while (!waiting.isEmpty()) {
                int[] cells = waiting.poll();
                if ((work -= cells.length) < 0) for (int k : cells) settled[k] = new Pool(SLOPES, Float.NaN, turn, 0);
                else settle(cells, turn++, waiting);
            }
            // Again, for a speck between a lake and a strip of it, which are one then. Each time that anything changes there are fewer pieces.
            while (strips()) { }
            coves();
            seaLevels();
            inlets();
            Long2ObjectOpenHashMap<Found> found = new Long2ObjectOpenHashMap<>();
            int k = 0;
            for (long part : parts) {
                Answer first = settled[k].answer;
                Answer[] each = null;
                int tx = tileX(part), tz = tileZ(part), start = k;
                while (k < n && Math.floorDiv(xs[k], SIDE) == tx && Math.floorDiv(zs[k], SIDE) == tz
                        && body.cell(xs[k], zs[k]) == part(part)) {
                    Answer here = settled[k].answer;
                    if (each == null && here != first) {
                        each = new Answer[SIDE * SIDE];
                        for (int b = start; b < k; b++) each[cellOf(b)] = first;
                    }
                    if (each != null) each[cellOf(k)] = here;
                    k++;
                }
                found.put(part, new Found(first, each));
            }
            return found;
        }

        /**
         * Gives the strips along a lake's shore back to it. Between steep walls the survey blurs the rock into the water at
         * its foot, and read alone each such strip is a pool of its own, many metres off. A piece goes with the larger one
         * it lies along where its front there is wide for its size, it is shallow, and it does not lead on to other water, as
         * a tailrace or a reach of a river does; unless the survey measured it flat at another height, or it lies lower
         * and its own shore does too, as under a dam. Which lies along which is told before any changes. Where the
         * larger one is itself given to another, the piece is judged again, against the level it would really get.
         *
         * @return whether any was given
         */
        private boolean strips() {
            int[] of = new int[n], order = new int[n];
            Arrays.fill(of, -1);
            IntArrayList starts = new IntArrayList();
            int tail = 0;
            for (int k = 0; k < n; k++) {
                if (of[k] >= 0) continue;
                int number = starts.size();
                starts.add(tail);
                of[k] = number;
                order[tail++] = k;
                for (int head = starts.getInt(number); head < tail; head++) for (int d = 0; d < 4; d++) {
                    int other = next[4 * order[head] + d];
                    if (other < 0 || other >= n || of[other] >= 0 || settled[other] != settled[k]) continue;
                    of[other] = number;
                    order[tail++] = other;
                }
            }
            int count = starts.size();
            if (count == 1) return false;
            starts.add(n);
            int[] onto = new int[count];
            for (int p = 0; p < count; p++) onto[p] = lake(p, of, order, starts);
            // What a piece goes with is larger, so by size that one is settled first.
            long[] bySize = new long[count];
            for (int p = 0; p < count; p++) bySize[p] = (long) (starts.getInt(p) - starts.getInt(p + 1)) << 32 | p;
            Arrays.sort(bySize);
            Pool[] pools = new Pool[count];
            boolean given = false;
            for (long next : bySize) {
                int p = (int) next;
                pools[p] = settled[order[starts.getInt(p)]];
                if (onto[p] < 0) continue;
                Pool to = pools[onto[p]];
                if (to == settled[order[starts.getInt(onto[p])]] || belongs(p, to.answer.metres, CHAIN, order, starts)) {
                    given |= pools[p] != to;
                    pools[p] = to;
                }
            }
            for (int k = 0; k < n; k++) settled[k] = pools[of[k]];
            return given;
        }

        /**
         * Gives a lagoon the water that opens on it alone and goes back no farther than its mouth is wide: nothing parts the two, and
         * where the survey tells nothing of the one it tells nothing of the other. A river goes back farther.
         */
        private void coves() {
            java.util.BitSet own = new java.util.BitSet(n), seen = new java.util.BitSet(n);
            for (int k = 0; k < n; k++) if (settled[k].answer.unmeasured()) own.set(k);
            if (own.isEmpty()) return;
            IntArrayList cells = new IntArrayList(), front = new IntArrayList();
            for (int start = own.nextClearBit(0); start < n; start = own.nextClearBit(start + 1)) {
                if (seen.get(start)) continue;
                cells.clear();
                front.clear();
                cells.add(start);
                seen.set(start);
                Pool lagoon = null;
                for (int head = 0; head < cells.size(); head++) {
                    int k = cells.getInt(head);
                    boolean mouth = false;
                    for (int d = 0; d < 4; d++) {
                        int other = next[4 * k + d];
                        if (other < 0 || other >= n) continue;
                        if (own.get(other)) {
                            // Of two, the one settled first.
                            if (lagoon == null || settled[other].turn < lagoon.turn) lagoon = settled[other];
                            mouth = true;
                        } else if (!seen.get(other)) {
                            seen.set(other);
                            cells.add(other);
                        }
                    }
                    if (mouth) front.add(k);
                }
                if (lagoon != null && back(front, cells.size(), k -> !own.get(k)) != 0) for (int k : cells) settled[k] = lagoon;
            }
        }

        /** Tells of each stretch of water without a level which lake it may be an {@link Inlet} of. */
        private void inlets() {
            boolean[] seen = new boolean[n];
            IntArrayList cells = new IntArrayList(), front = new IntArrayList();
            for (int start = 0; start < n; start++) {
                if (seen[start] || !unlevel(start)) continue;
                cells.clear();
                front.clear();
                cells.add(start);
                seen[start] = true;
                Pool lake = null;
                boolean one = true;
                for (int head = 0; head < cells.size(); head++) {
                    int k = cells.getInt(head);
                    boolean mouth = false;
                    for (int d = 0; d < 4; d++) {
                        int other = next[4 * k + d];
                        if (other < 0 || other >= n) continue;
                        if (!unlevel(other)) {
                            one &= lake == null || lake == settled[other];
                            lake = settled[other];
                            mouth = true;
                        } else if (!seen[other]) {
                            seen[other] = true;
                            cells.add(other);
                        }
                    }
                    if (mouth) front.add(k);
                }
                int size = cells.size();
                if (!one || lake == null || !lake.answer.level() || size > INLET) continue;
                double span = span(xs[start], zs[start]);
                float middle = middleUnder(cells.toIntArray());
                if (!(front.size() * span >= MOUTH && middle >= lake.answer.metres && middle <= lake.answer.metres + STRIP_OFF)) continue;
                int back = back(front, size, this::unlevel);
                if (back == 0 || !(middle - middleUnder(front.toIntArray()) >= STEEP * span * back / 2) || leadsOn(cells, lake, span)) continue;
                int step = Inlet.step(size);
                long[] columns = new long[(size + step - 1) / step];
                for (int c = 0; c < columns.length; c++) columns[c] = place(middle(xs[cells.getInt(c * step)]), middle(zs[cells.getInt(c * step)]));
                Inlet inlet = new Inlet(lake.answer, columns);
                // One answer for all of a kind, so that parts of one still have one.
                java.util.Map<Why, Pool> own = new java.util.EnumMap<>(Why.class);
                for (int k : cells) settled[k] = own.computeIfAbsent(settled[k].answer.why, why -> new Pool(new Answer(why, Double.NaN, Double.NaN, Double.NaN, inlet), Float.NaN, 0, 0));
            }
        }

        /** How many cells water goes back from its mouth, or 0 where that is more than the mouth is wide, as in a river. */
        private int back(IntArrayList front, int size, java.util.function.IntPredicate within) {
            it.unimi.dsi.fastutil.ints.IntOpenHashSet reached = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(front);
            IntArrayList cells = new IntArrayList(front);
            int from = 0, back = 1;
            for (; back < front.size() && cells.size() < size; back++) for (int to = cells.size(); from < to; from++) for (int d = 0; d < 4; d++) {
                int other = next[4 * cells.getInt(from) + d];
                if (other >= 0 && other < n && within.test(other) && reached.add(other)) cells.add(other);
            }
            return cells.size() == size ? back : 0;
        }

        /**
         * Whether water goes on from a stretch, over {@value #NEARBY} metres of dry land at most: any of the lakes' map that is neither
         * its own nor its lake's nor only a scrap, or a river of the other map that gets {@value #LEADS} metres clear of both, or to such other water, before it comes to the lake.
         * One followed over {@value #MOST_LED} cells is taken to lead on.
         */
        private boolean leadsOn(IntArrayList cells, Pool lake, double span) {
            int reach = nearby(span), far = (int) Math.min(LEADS / span, 64);
            it.unimi.dsi.fastutil.ints.IntOpenHashSet own = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(cells);
            LongOpenHashSet asked = new LongOpenHashSet();
            LongArrayList rivers = new LongArrayList();
            for (int k : cells) for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                int cx = xs[k] + i, cz = zs[k] + j, other = index(cx, cz);
                if (other >= 0) {
                    if (settled[other] != lake && !own.contains(other)) return true;
                } else if (asked.add(place(cx, cz))) {
                    if (greater(body, cx, cz)) return true;
                    if (river(cx, cz)) rivers.add(place(cx, cz));
                }
            }
            int met = rivers.size();
            for (int head = 0; head < rivers.size(); head++) {
                int rx = (int) (rivers.getLong(head) >> 32), rz = (int) rivers.getLong(head);
                if (head >= MOST_LED) return true;
                boolean clear = true, back = false;
                for (int j = -far; j <= far && !back; j++) for (int i = -far; i <= far && !back; i++) {
                    int other = index(rx + i, rz + j);
                    if (other < 0) continue;
                    clear &= settled[other] != lake && !own.contains(other);
                    back = settled[other] == lake && Math.abs(i) <= reach && Math.abs(j) <= reach;
                }
                if (clear) return true;
                // One that comes to the lake is followed no farther, for along the shore any other river begins; but where it meets this water too it may go its own way.
                if (back && head >= met) continue;
                for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                    int cx = rx + i, cz = rz + j, other = index(cx, cz);
                    if (other >= 0) {
                        if (settled[other] != lake && !own.contains(other)) return true;
                    } else if (asked.add(place(cx, cz))) {
                        if (greater(body, cx, cz)) return true;
                        // A scrap on a river may hide it from the other map, and it runs on past it.
                        if (body.cell(cx, cz) != 0 || river(cx, cz)) rivers.add(place(cx, cz));
                    }
                }
            }
            return false;
        }

        private boolean unlevel(int k) { return settled[k].answer.why == Why.SLOPES || settled[k].answer.why == Why.ROUGH; }

        /** The larger piece a piece is a strip of, or -1. A piece's cells stand together in {@code order}, from its place in {@code starts}. */
        private int lake(int p, int[] of, int[] order, IntArrayList starts) {
            int from = starts.getInt(p), to = starts.getInt(p + 1), size = to - from, fronted = 0;
            if (settled[order[from]].answer == UNREAD) return -1;
            Int2IntOpenHashMap fronts = new Int2IntOpenHashMap();
            for (int c = from; c < to; c++) {
                int k = order[c], first = -1, second = -1, third = -1;
                for (int d = 0; d < 4; d++) {
                    int other = next[4 * k + d], piece = other < 0 || other >= n ? p : of[other];
                    // Each piece once a cell.
                    if (piece == p || piece == first || piece == second || piece == third) continue;
                    third = second;
                    second = first;
                    first = piece;
                    fronts.addTo(piece, 1);
                    fronted++;
                }
            }
            int lake = -1, front = 0;
            for (var beside : fronts.int2IntEntrySet()) {
                int other = beside.getIntKey(), wide = beside.getIntValue();
                if (starts.getInt(other + 1) - starts.getInt(other) <= size || !settled[order[starts.getInt(other)]].answer.level()) continue;
                if (wide < front || wide == front && other > lake) continue;
                lake = other;
                front = wide;
            }
            // A speck that touches the lake with every cell has no room for a wide front.
            if (lake < 0 || (long) front * front < 2L * size && !(size <= SPECK && fronted == front) || size > STRIP_DEEP * front || front < 2 * (fronted - front)) return -1;
            return belongs(p, settled[order[starts.getInt(lake)]].answer.metres, STRIP_OFF, order, starts) ? lake : -1;
        }

        /** Whether the ground of a piece, and its shore if that ground is lower, may be that of water at a level. It may read no more than {@code over} metres higher. */
        private boolean belongs(int p, double level, int over, int[] order, IntArrayList starts) {
            int from = starts.getInt(p), to = starts.getInt(p + 1);
            FloatArrayList under = new FloatArrayList();
            for (int c = from; c < to; c++) if (!Float.isNaN(metres[order[c]])) under.add(metres[order[c]]);
            if (under.isEmpty()) return false;
            float middle = quantile(under, 0.5);
            if (middle > level + over || middle < level - STRIP_OFF) return false;
            int flat = 0;
            for (float read : under) if (Math.abs(read - middle) <= FLAT) flat++;
            if (under.size() >= FLAT_READINGS && 2 * flat >= under.size() && Math.abs(middle - level) > CUT_FALL) return false;
            if (middle >= level) return true;
            FloatArrayList banks = new FloatArrayList(), beyond = new FloatArrayList();
            LongOpenHashSet seen = new LongOpenHashSet();
            for (int c = from; c < to; c++) banks(order[c], seen, banks);
            if (banks.isEmpty() || quantile(banks, 0.5) >= level - NEAR) return true;
            // A larger one that lies so low is falling water, however the land goes on.
            if (to - from > SPECK) return false;
            for (int c = from; c < to; c++) beyond(body, xs[order[c]], zs[order[c]], beyond);
            return fallsOn(beyond, middle);
        }

        /** Adds the ground of the dry shore of a cell of water, an island's too, but for what was seen before. */
        private void banks(int k, LongOpenHashSet seen, FloatArrayList banks) {
            for (int d = 0; d < 4; d++) {
                int other = next[4 * k + d], sx = xs[k] + DX[d], sz = zs[k] + DZ[d];
                if (other >= 0 && other < n || body.cell(sx, sz) != 0 || !seen.add(place(sx, sz))) continue;
                float read = shoreAt(sx, sz);
                if (!Float.isNaN(read)) banks.add(read);
            }
        }

        /** Gives each pool about the sea's level that joins the sea its level, but none whose dry shore lies under it, behind a dike: asked once, at the pool's widest cell, the lowest of those as wide. */
        private void seaLevels() {
            java.util.Map<Pool, Integer> widest = new java.util.IdentityHashMap<>();
            for (int k = 0; k < n; k++) if (settled[k].answer.level() && settled[k].answer.metres < TIDE)
                widest.merge(settled[k], k, (a, b) -> depth[b] > depth[a] ? b : a);
            // A harbour has low spots on its quays, so where the bank lies low the middle of all the shore must too.
            java.util.Map<Pool, FloatArrayList> shores = new java.util.IdentityHashMap<>();
            for (Pool pool : widest.keySet()) if (!(pool.answer.bank > -TIDE) || pool.answer.metres < 0) shores.put(pool, new FloatArrayList());
            // Each has seen its own: a quay between two is a shore of both.
            java.util.Map<Pool, LongOpenHashSet> seen = new java.util.IdentityHashMap<>();
            if (!shores.isEmpty()) for (int k = 0; k < n; k++) if (shores.containsKey(settled[k])) banks(k, seen.computeIfAbsent(settled[k], pool -> new LongOpenHashSet()), shores.get(settled[k]));
            // Read a tide's height under the sea at most though its shore stands over it, water by the sea has the sea's level too, even if the map shows no way between.
            java.util.Map<Pool, IntArrayList> under = new java.util.IdentityHashMap<>();
            shores.forEach((pool, banks) -> {
                if (!(pool.answer.bank > -TIDE) && (banks.isEmpty() || quantile(banks, 0.5) <= -TIDE)) widest.remove(pool);
                else if (pool.answer.metres < 0 && pool.answer.metres >= -TIDE && !banks.isEmpty() && quantile(banks, 0.5) > 0) under.put(pool, new IntArrayList());
            });
            if (!under.isEmpty()) for (int k = 0; k < n; k++) if (under.containsKey(settled[k])) under.get(settled[k]).add(k);
            java.util.Map<Pool, Pool> joined = new java.util.IdentityHashMap<>();
            widest.forEach((pool, k) -> {
                if (map.joinsSea(middle(xs[k]), middle(zs[k])) || under.containsKey(pool) && nearSea(under.get(pool))) joined.put(pool, atSea(pool));
            });
            // An arm of such water, or of a lagoon whose ground tells nothing, that lies about the sea's level is one with it, and so is the arm beyond.
            under.keySet().retainAll(joined.keySet());
            for (Pool pool : widest.keySet()) if (pool.answer.unmeasured()) under.put(pool, null);
            for (boolean more = !under.isEmpty(); more; ) {
                more = false;
                for (int k = 0; k < n; k++) if (under.containsKey(settled[k])) for (int d = 0; d < 4; d++) {
                    int other = next[4 * k + d];
                    if (other < 0 || other >= n || !widest.containsKey(settled[other]) || joined.containsKey(settled[other]) || settled[other].answer.unmeasured() || settled[other].answer.metres < -TIDE) continue;
                    joined.put(settled[other], atSea(settled[other]));
                    under.put(settled[other], null);
                    more = true;
                }
            }
            if (!joined.isEmpty()) for (int k = 0; k < n; k++) settled[k] = joined.getOrDefault(settled[k], settled[k]);
        }

        private static Pool atSea(Pool pool) {
            Answer own = pool.answer;
            return new Pool(new Answer(Why.LEVEL, 0, Math.max(0, own.bank), own.lowest), pool.middle, pool.turn, pool.wide);
        }

        private int cellOf(int k) { return Math.floorMod(zs[k], SIDE) * SIDE + Math.floorMod(xs[k], SIDE); }

        /** Puts a piece in the queue with its widest cell, the lowest of those as wide, in front. A piece of island alone needs no answer. */
        private void queue(int[] cells, java.util.Collection<int[]> waiting) {
            boolean water = false;
            int widest = 0;
            for (int k = 0; k < cells.length; k++) {
                water |= cells[k] < n;
                if (depth[cells[k]] > depth[cells[widest]] || depth[cells[k]] == depth[cells[widest]] && cells[k] < cells[widest]) widest = k;
            }
            int first = cells[0];
            cells[0] = cells[widest];
            cells[widest] = first;
            if (water) waiting.add(cells);
        }

        /**
         * Reads the ground under the water, at every cell of a small body and of any water near a
         * shore, so nothing narrow goes unread; farther out in large water every other or fourth
         * cell will do.
         */
        private void read() {
            for (int k = 0; k < all; k++) {
                lattice[k] = Math.floorMod(xs[k], stride) == 0 && Math.floorMod(zs[k], stride) == 0;
                unasked[k] = k >= n || !lattice[k] && depth[k] > READ_SHORE * SIDEWAYS;
                metres[k] = unasked[k] ? Float.NaN : (float) ground.metres(middle(xs[k]), middle(zs[k]));
            }
        }

        private float shoreAt(int cx, int cz) {
            long key = place(cx, cz);
            if (shore.containsKey(key)) return shore.get(key);
            float read = (float) ground.metres(middle(cx), middle(cz));
            shore.put(key, read);
            return read;
        }

        /** Settles the widest pool of a piece of joined water, or as much of it as goes with wider water settled before, leaving the rest waiting. */
        private void settle(int[] cells, int turn, java.util.Collection<int[]> waiting) {
            int mark = ++pieces;
            for (int k : cells) piece[k] = mark;
            IntArrayList broad = pool(cells[0], mark, BROAD), mine = mouths(broad, cells[0], mark);
            IntArrayList middle = pool(cells[0], mark, BROADER);
            mine = atOneHeight(cells, middle, mine);
            // What was cut off the pool has no say in its level.
            middle = within(middle, mine, mark);
            Pool found = judge(mine, middle, turn);
            if (found.answer == SLOPES && middle.size() < mine.size()) {
                // Lakes over necks half as wide go down like a river; the middle of a river still does.
                middle = atOneHeight(cells, middle, middle);
                Pool own = judge(middle, middle, turn);
                if (own.answer.level()) { found = own; mine = middle; }
            }
            if (!found.answer.level() && found.answer != SLOPES) mine = withoutMouths(mine, broad, mark);
            if (beside(mine, mark, found)) {
                for (int k : cells) if (settled[k] != null) piece[k] = 0;
                for (int[] left : apart(cells, mark)) queue(left, waiting);
                return;
            }
            for (int k : mine) settled[k] = found;
            // The last few cells of a ragged shore go with it too, unless they lead on to other water or read far off: a pond of its own.
            spread(mine, null, mark, FRINGE * SIDEWAYS);
            for (int k : mine) piece[k] = 0;
            for (int[] left : apart(cells, mark)) {
                boolean fringe = true;
                for (int k : left) {
                    fringe &= distance[k] != FAR;
                    for (int d = 0; d < 4; d++) fringe &= next[4 * k + d] < 0 || settled[next[4 * k + d]] == null || settled[next[4 * k + d]] == found;
                }
                if (fringe && !(found.answer.level() && Math.abs(middleUnder(left) - found.middle) > DROP)) for (int k : left) settled[k] = found;
                else queue(left, waiting);
            }
        }

        /** The largest joined piece of a pool's middle that is left in the pool, or the whole pool where none is. */
        private IntArrayList within(IntArrayList middle, IntArrayList pool, int mark) {
            int kept = ++pieces, own = ++pieces;
            for (int k : pool) piece[k] = kept;
            for (int k : middle) if (piece[k] == kept) piece[k] = own;
            int[] most = {};
            for (int[] part : apart(middle.toIntArray(), own)) if (part.length > most.length) most = part;
            for (int k : pool) piece[k] = mark;
            if (most.length == 0) return pool;
            Arrays.sort(most);
            return IntArrayList.wrap(most);
        }

        /** A pool less the mouths past its broad water that lead on to other wide water: a lake without a level does not take the edge of a good one. */
        private IntArrayList withoutMouths(IntArrayList pool, IntArrayList broad, int mark) {
            int mouth = ++pieces, own = ++pieces;
            for (int k : pool) piece[k] = mouth;
            for (int k : broad) if (piece[k] == mouth) piece[k] = own;
            IntArrayList kept = new IntArrayList();
            for (int k : pool) if (piece[k] == own) kept.add(k);
            for (int[] side : apart(pool.toIntArray(), mouth)) {
                boolean on = false;
                for (int k : side) for (int d = 0; d < 4 && !on; d++) {
                    int other = next[4 * k + d];
                    on = other >= 0 && piece[other] == mark && depth[other] > FRINGE * SIDEWAYS;
                }
                if (!on) kept.addAll(IntArrayList.wrap(side));
            }
            for (int k : pool) piece[k] = mark;
            kept.sort(null);
            return kept.isEmpty() ? pool : kept;
        }

        /**
         * A pool without the water at its sides that lies at another height than the middle of it:
         * off by more than {@link #NEAR} metres, and by more than twice what the middle's own ground
         * differs, which on a slope under one lake is as much from end to end of each. What
         * reaches farther than half its mouth is wide, a pond or a lake, goes whole; an island beside it is no mouth. Where more water follows, as over the edge
         * of a wide neck, the pool ends where the ground first reads near the middle's.
         */
        private IntArrayList atOneHeight(int[] cells, IntArrayList middle, IntArrayList pool) {
            int own = ++pieces, others = ++pieces, mark = piece[cells[0]];
            FloatArrayList inside = new FloatArrayList();
            for (int k : middle) if (!Float.isNaN(metres[k])) inside.add(metres[k]);
            if (inside.isEmpty()) return pool;
            float height = quantile(inside, 0.5), off = Math.max((float) NEAR, 2 * (quantile(inside, 0.8) - quantile(inside, 0.2)));
            spread(middle, null, mark, FAR - 1);
            for (int k : pool) piece[k] = others;
            for (int k : middle) piece[k] = own;
            // The ground is asked of every cell before any changes its piece, for its neighbours answer with it.
            IntArrayList elsewhere = new IntArrayList();
            for (int k : pool) if (k < n && !near(k, height - off, height + off)) elsewhere.add(k);
            int far = ++pieces;
            for (int k : elsewhere) piece[k] = far;
            for (int[] side : apart(elsewhere.toIntArray(), far)) {
                int reach = 0, mouth = 0;
                boolean within = false, ashore = false, on = false;
                for (int k : side) {
                    reach = Math.max(reach, distance[k]);
                    within |= distance[k] == 0;
                    for (int d = 0; d < 4; d++) ashore |= next[4 * k + d] < 0 || next[4 * k + d] >= n;
                    for (int d = 0; d < 4; d++) {
                        int other = next[4 * k + d];
                        on |= other >= 0 && other < n && piece[other] != own && piece[other] != others && piece[other] != piece[k];
                    }
                    for (int d = 0; d < 4; d++) if (next[4 * k + d] >= 0 && next[4 * k + d] < n && piece[next[4 * k + d]] == own) { mouth++; break; }
                }
                // A canal round the back of an island lies within the middle, by its shape. A pit in the lake does too, but
                // is open all round, and bad readings amid open water are no water of their own, however few.
                // Outside the middle too: what leaves lies at a shore or an island, or leads on to water past the pool.
                boolean leaves = within ? ashore && side.length * 2.5 >= (double) mouth * mouth : (ashore || on) && reach * 2 >= mouth * SIDEWAYS;
                for (int k : side) piece[k] = leaves ? mark : within ? own : others;
            }
            IntArrayList kept = new IntArrayList();
            for (int k : pool) if (piece[k] != mark) { kept.add(k); piece[k] = own; }
            // From the edges where more than a ragged shore follows.
            for (int k : kept) piece[k] = mark;
            spread(kept, null, mark, FRINGE * SIDEWAYS);
            for (int k : kept) piece[k] = own;
            IntArrayList edge = new IntArrayList();
            for (int[] left : apart(cells, mark)) {
                boolean on = false;
                for (int k : left) {
                    on |= distance[k] == FAR;
                    for (int d = 0; d < 4; d++) on |= next[4 * k + d] >= 0 && settled[next[4 * k + d]] != null;
                }
                if (on) for (int k : left) for (int d = 0; d < 4; d++) if (next[4 * k + d] >= 0 && piece[next[4 * k + d]] == own) edge.add(next[4 * k + d]);
            }
            for (int k : kept) for (int d = 0; d < 4; d++) if (next[4 * k + d] >= 0 && settled[next[4 * k + d]] != null) { edge.add(k); break; }
            // Those cut still answer for the ground round their neighbours.
            IntOpenHashSet cut = new IntOpenHashSet();
            for (int head = 0; head < edge.size(); head++) {
                int k = edge.getInt(head);
                if (cut.contains(k) || near(k, height - off, height + off)) continue;
                cut.add(k);
                for (int d = 0; d < 4; d++) if (next[4 * k + d] >= 0 && piece[next[4 * k + d]] == own) edge.add(next[4 * k + d]);
            }
            // What is left may lie in several pieces: the one with the widest water is the pool, or else the largest.
            int[] rest = {};
            for (int k : kept) if (cut.contains(k)) piece[k] = mark;
            boolean found = false;
            for (int[] left : apart(kept.toIntArray(), own)) {
                if (found || left.length <= rest.length && piece[left[0]] != piece[cells[0]]) continue;
                rest = left;
                found = piece[left[0]] == piece[cells[0]];
            }
            for (int k : cells) piece[k] = mark;
            if (rest.length == 0) return pool;
            Arrays.sort(rest);
            return IntArrayList.wrap(rest);
        }

        /**
         * The water of one piece round its widest cell, by its shape alone: all that lies within a
         * circle that fits in the water and is at least {@code share} as wide as the widest, joined
         * to it through the middles of such.
         */
        private IntArrayList pool(int widest, int mark, double share) {
            int least = least(widest, share), core = ++pieces;
            IntArrayList middles = new IntArrayList();
            middles.add(widest);
            piece[widest] = core;
            for (int head = 0; head < middles.size(); head++) for (int d = 0; d < 4; d++) {
                int other = next[4 * middles.getInt(head) + d];
                if (other < 0 || piece[other] != mark || depth[other] < least) continue;
                piece[other] = core;
                middles.add(other);
            }
            for (int k : middles) piece[k] = mark;
            return circles(middles, mark);
        }

        /** The least distance to the shore of water a share as wide as the widest. Widths go by whole cells, so one less will do. */
        private int least(int widest, double share) { return (int) (Math.max(0, depth[widest] - SIDEWAYS) * share); }

        /**
         * A pool and the narrower circles that reach half into it: a bay with a wide mouth belongs
         * to its lake, and a river only for its own width.
         */
        private IntArrayList mouths(IntArrayList broad, int widest, int mark) {
            int least = least(widest, BROAD);
            spread(broad, null, mark, least / 2);
            IntArrayList beside = new IntArrayList();
            for (int k : touched) if (depth[k] < least && distance[k] <= depth[k] / 2) beside.add(k);
            beside.addAll(broad);
            return circles(beside, mark);
        }

        /** The cells within the circles about some, each as wide as the water there. */
        private IntArrayList circles(IntArrayList middles, int mark) {
            int most = 0;
            for (int k : middles) most = Math.max(most, depth[k]);
            int[] start = new int[middles.size()];
            for (int k = 0; k < start.length; k++) start[k] = most - depth[middles.getInt(k)];
            spread(middles, start, mark, most + SIDEWAYS);
            int[] within = touched.toIntArray();
            Arrays.sort(within);
            return IntArrayList.wrap(within);
        }

        /**
         * What a pool is: water that falls, or a level, or neither. The level is that of its broad
         * middle, for the shore of a wide outlet goes down with it.
         */
        private Pool judge(IntArrayList pool, IntArrayList middle, int turn) {
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            boolean alone = true;
            int land = 0;
            for (int k : pool) {
                if (k >= n) land++;
                for (int d = 0; d < 4; d++) {
                    Pool other = next[4 * k + d] < 0 ? null : settled[next[4 * k + d]];
                    if (other == null) continue;
                    alone = false;
                    if (!other.answer.level()) continue;
                    low = Math.min(low, (float) other.answer.metres);
                    high = Math.max(high, (float) other.answer.metres);
                }
            }
            // Only a river's length shows that broad water falls, for a short lake on tilted ground does too, whatever
            // streams it has. A stretch between other waters shows by less, and so does one about a large island, as
            // in a braided river; and one between two lakes by them alone.
            boolean whole = turn == 0 && pool.size() * 2 >= all || alone && land * BRAID < pool.size();
            boolean falls = high - low > NEAR || (whole ? falls(pool, LONG, FALL) : falls(pool, CUT_LONG, CUT_FALL) || falls(pool, 0, FALL));
            return falls ? new Pool(SLOPES, Float.NaN, turn, widest(pool)) : level(middle, turn);
        }

        /**
         * Gives the cells of a pool that lie beside wider water settled before the level of that
         * water, if it has one, as far along as the ground reads within {@link #NEAR} metres of its own; or of a
         * pool that falls, only as far as it still lies at the level. A pool half as wide as that
         * water is a lake beside it, not an arm, and goes whole or not at all. Whether any did.
         */
        private boolean beside(IntArrayList pool, int mark, Pool own) {
            // Water nobody measured may be anything, whatever it joins.
            if (own.answer == UNREAD) return false;
            boolean joined = false, falls = own.answer == SLOPES;
            int inside = ++pieces;
            for (int k : pool) piece[k] = inside;
            List<Pool> wider = new ArrayList<>();
            for (int k : pool) for (int d = 0; d < 4; d++) {
                int other = next[4 * k + d];
                if (other >= 0 && settled[other] != null && settled[other].answer.level() && !wider.contains(settled[other])) wider.add(settled[other]);
            }
            wider.sort((a, b) -> a.turn - b.turn);
            for (Pool from : wider) {
                if (!falls && own.wide * 2 > from.wide) {
                    if (!own.answer.level() || Math.abs(own.middle - from.middle) > CUT_FALL) continue;
                    for (int k : pool) settled[k] = from;
                    joined = true;
                    break;
                }
                float level = (float) from.answer.metres;
                float low = Math.min(level, from.middle) - (float) NEAR, high = from.middle + (float) NEAR;
                if (falls) { low = level - (float) CUT_FALL; high = level + (float) CUT_FALL; }
                IntArrayList queue = new IntArrayList();
                for (int k : pool) for (int d = 0; d < 4 && settled[k] == null; d++) {
                    int other = next[4 * k + d];
                    if (other >= 0 && settled[other] == from && near(k, low, high)) { settled[k] = from; queue.add(k); }
                }
                for (int head = 0; head < queue.size(); head++) for (int d = 0; d < 4; d++) {
                    int other = next[4 * queue.getInt(head) + d];
                    if (other >= 0 && piece[other] == inside && settled[other] == null && near(other, low, high)) { settled[other] = from; queue.add(other); }
                }
                joined |= !queue.isEmpty();
            }
            for (int k : pool) piece[k] = mark;
            return joined;
        }

        /** Whether the ground round a cell reads between two heights, or has none. */
        private boolean near(int k, float low, float high) {
            float here = around(k);
            return !(here < low || here > high);
        }

        /** The joined pieces of what is left of some cells, those still marked. */
        private List<int[]> apart(int[] cells, int mark) {
            List<int[]> found = new ArrayList<>();
            for (int start : cells) {
                if (piece[start] != mark) continue;
                int own = ++pieces;
                IntArrayList queue = new IntArrayList();
                queue.add(start);
                piece[start] = own;
                for (int head = 0; head < queue.size(); head++) for (int d = 0; d < 4; d++) {
                    int other = next[4 * queue.getInt(head) + d];
                    if (other < 0 || piece[other] != mark) continue;
                    piece[other] = own;
                    queue.add(other);
                }
                found.add(queue.toIntArray());
            }
            return found;
        }

        /** The middle of the ground under some cells, NaN where none was read. */
        private float middleUnder(int[] cells) {
            FloatArrayList under = new FloatArrayList();
            for (int k : cells) if (!Float.isNaN(metres[k])) under.add(metres[k]);
            return under.isEmpty() ? Float.NaN : quantile(under, 0.5);
        }

        /** The middle of the ground round a cell, within a few steps along the water of its own piece and not over its islands. */
        private float around(int k) {
            FloatArrayList near = new FloatArrayList();
            int[] queue = new int[2 * WINDOW * (WINDOW + 1) + 1];
            int tail = 0, end = 1;
            queue[tail++] = k;
            for (int step = 0, head = 0; step <= WINDOW; step++, end = tail) for (; head < end; head++) {
                int at = queue[head];
                if (!Float.isNaN(metres[at])) near.add(metres[at]);
                if (step == WINDOW) continue;
                for (int d = 0; d < 4; d++) {
                    int other = next[4 * at + d];
                    if (other < 0 || piece[other] != piece[k] || other >= n && k < n) continue;
                    boolean seen = false;
                    for (int b = 0; b < tail && !seen; b++) seen = queue[b] == other;
                    if (!seen) queue[tail++] = other;
                }
            }
            return near.isEmpty() ? Float.NaN : quantile(near, 0.5);
        }

        private int widest(IntArrayList pool) {
            int wide = 0;
            for (int k : pool) wide = Math.max(wide, depth[k]);
            return wide;
        }

        /** The answer for a pool from the ground under it and along its shore. */
        private Pool level(IntArrayList pool, int turn) {
            // On the lattice alone where that is plenty, so the closer readings by the shore do not outweigh open water.
            int even = 0, asked = 0, got = 0, wide = widest(pool);
            for (int k : pool) if (!unasked[k]) {
                asked++;
                if (Float.isNaN(metres[k])) continue;
                got++;
                if (lattice[k]) even++;
            }
            if (got == 0 || got * 2L < asked) return new Pool(UNREAD, Float.NaN, turn, wide);
            FloatArrayList water = new FloatArrayList();
            for (int k : pool) if ((even < 1024 || lattice[k]) && !Float.isNaN(metres[k])) water.add(metres[k]);
            float middle = quantile(water, 0.5), lowest = middle - (float) STRAY, highest = middle + (float) STRAY;
            FloatArrayList kept = new FloatArrayList(), banks = new FloatArrayList(), flat = new FloatArrayList();
            for (float read : water) {
                if (read >= lowest && read <= highest) kept.add(read);
                if (Math.abs(read - middle) <= FLAT) flat.add(read);
            }
            LongOpenHashSet seen = new LongOpenHashSet();
            for (int k : pool) for (int d = 0; d < 4 && k < n; d++) {
                int other = next[4 * k + d], sx = xs[k] + DX[d], sz = zs[k] + DZ[d];
                if (other >= 0 && other < n || Math.floorMod(sx + sz, stride) != 0 || body.cell(sx, sz) != 0 || !seen.add(place(sx, sz))) continue;
                float read = shoreAt(sx, sz);
                if (!Float.isNaN(read)) banks.add(read);
            }
            // A cliff is a bank if not a reading of the water, and so is ground far below: a twentieth allows for pits.
            float bank = banks.isEmpty() ? middle : quantile(banks, GAP_SHARE);
            if (water.size() >= FLAT_READINGS && flat.size() * 2 >= water.size())
                return new Pool(new Answer(Why.LEVEL, quantile(flat, LOW_QUARTER), bank, lowest), middle, turn, wide);
            if (kept.size() < KEPT * water.size()) return rough(pool, water, banks, bank, turn);
            if (bank - middle > DROP) return new Pool(DROWNED, middle, turn, wide);
            for (float read : banks) if (read >= lowest && read <= highest) kept.add(read);
            float level = Math.min(quantile(kept, LOW_QUARTER), bank);
            return middle - level > DROP ? rough(pool, water, banks, bank, turn) : new Pool(new Answer(Why.LEVEL, level, bank, lowest), middle, turn, wide);
        }

        /** A pool whose readings agree on no level: the sea's, all of it over a bed nobody measured, if it is a {@link #lagoon}. */
        private Pool rough(IntArrayList pool, FloatArrayList water, FloatArrayList banks, float bank, int turn) {
            return new Pool(lagoon(pool, water, banks) ? new Answer(Why.LEVEL, 0, Math.max(0, bank), 0) : ROUGH, quantile(water, 0.5), turn, widest(pool));
        }

        /**
         * Whether a pool whose readings agree on no level is a lagoon at the sea's: a quarter of them at least lie at or under it
         * and their middle about it, no more than {@value #DROP} metres over and {@value #TIDE} under; its shore is no polder's, and somewhere
         * as low as its water, which that of a reservoir is not; and the open sea is near. A mountainside in shadow lies over the sea, all but its foot.
         */
        private boolean lagoon(IntArrayList pool, FloatArrayList water, FloatArrayList banks) {
            float middle = quantile(water, 0.5);
            if (quantile(water, LOW_QUARTER) > 0 || middle > DROP || middle < -TIDE || banks.isEmpty() || quantile(banks, 0.5) <= -TIDE || quantile(banks, LOW_QUARTER) > DROP) return false;
            return nearSea(pool);
        }

        /** Whether the open sea lies near some cells, asked at places spread evenly over them, for the middle of broad water may lie far from every coast. */
        private boolean nearSea(IntArrayList cells) {
            int step = Math.max(1, cells.size() / ASKED);
            RefusedDataException refused = null;
            for (int at = 0; at < cells.size(); at += step) {
                try { if (map.nearSea(middle(xs[cells.getInt(at)]), middle(zs[cells.getInt(at)]))) return true; }
                catch (RefusedDataException unknown) { refused = unknown; }
            }
            if (refused != null) throw refused;
            return false;
        }

        /**
         * Whether a pool falls along its length: it is at least so long for its width, measured
         * along the water however it bends, and from its lowest end or its highest the ground goes
         * {@link #steady} one way by more than {@code fall} metres. It is cut into eighths of its
         * area, not of its length.
         */
        private boolean falls(IntArrayList pool, double least, double fall) {
            int mark = piece[pool.getInt(0)], own = ++pieces;
            for (int k : pool) piece[k] = own;
            try {
                // Four ends, each the farthest from those before, so a river of two arms has its mouth among them.
                IntArrayList ends = new IntArrayList();
                ends.add(farthest(pool, IntArrayList.of(pool.getInt(0)), own));
                double length = 0;
                while (ends.size() < 4) {
                    int end = farthest(pool, ends, own);
                    if (ends.size() == 1) length = distance[end] / (double) SIDEWAYS + 1;
                    ends.add(end);
                }
                if (length * length < least * pool.size()) return false;
                // A river of two mouths falls all the way from its spring, and one of two springs climbs all the way from its mouth.
                int lowest = ends.getInt(0), highest = lowest;
                float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
                for (int end : ends) {
                    float here = around(end);
                    if (here < low) { low = here; lowest = end; }
                    if (here > high) { high = here; highest = end; }
                }
                return steady(pool, lowest, own, fall) || highest != lowest && steady(pool, highest, own, fall);
            } finally { for (int k : pool) piece[k] = mark; }
        }

        /** Whether the ground goes steadily one way from an end of a pool, by more than {@code fall} metres over its eighths. */
        private boolean steady(IntArrayList pool, int end, int own, double fall) {
            int top = distance[farthest(pool, IntArrayList.of(end), own)];
            // By distance, counted out rather than sorted.
            int[] upTo = new int[top + 2];
            int reached = 0;
            for (int k : pool) if (distance[k] != FAR) { upTo[distance[k] + 1]++; reached++; }
            for (int k = 1; k < upTo.length; k++) upTo[k] += upTo[k - 1];
            FloatArrayList[] sections = new FloatArrayList[SECTIONS];
            for (int s = 0; s < SECTIONS; s++) sections[s] = new FloatArrayList();
            for (int k : pool) {
                if (distance[k] == FAR) continue;
                int at = upTo[distance[k]]++;
                if (!Float.isNaN(metres[k])) sections[(int) ((long) at * SECTIONS / reached)].add(metres[k]);
            }
            FloatArrayList heights = new FloatArrayList();
            for (FloatArrayList section : sections) if (!section.isEmpty()) heights.add(quantile(section, 0.5));
            if (heights.size() < 2) return false;
            double fell = Math.abs(heights.getFloat(heights.size() - 1) - heights.getFloat(0)), travelled = 0;
            for (int s = 1; s < heights.size(); s++) travelled += Math.abs(heights.getFloat(s) - heights.getFloat(s - 1));
            return fell > fall && fell >= STEADY * travelled;
        }

        private int farthest(IntArrayList cells, IntArrayList from, int mark) {
            spread(from, null, mark, FAR - 1);
            int best = from.getInt(0);
            for (int k : cells) if (distance[k] != FAR && distance[k] > distance[best]) best = k;
            return best;
        }

        /**
         * Sets each cell's {@link #distance} along the water from the nearest source, over cells of
         * the sources' mark, or {@link #FAR} past {@code most}; {@link #touched} holds those
         * reached. A source may {@code start} from a distance of its own. A corner is crossed where
         * the water goes round it.
         */
        private void spread(IntArrayList sources, int[] start, int mark, int most) {
            for (int k : touched) distance[k] = FAR;
            touched.clear();
            int waiting = 0, following = 0;
            long[] order = new long[start == null ? 0 : start.length];
            if (start == null) for (int k : sources) { if (reach(k, 0, most)) waiting++; }
            for (int k = 0; k < order.length; k++) order[k] = (long) start[k] << 32 | sources.getInt(k);
            Arrays.sort(order);
            for (int now = 0; waiting > 0 || following < order.length; now++) {
                if (waiting == 0) now = Math.max(now, (int) (order[following] >> 32));
                for (; following < order.length && order[following] >> 32 == now; following++) if (reach((int) order[following], now, most)) waiting++;
                IntArrayList ring = rings[now % rings.length];
                for (int head = 0; head < ring.size(); head++) {
                    int k = ring.getInt(head);
                    waiting--;
                    if (distance[k] != now) continue;
                    for (int d = 0; d < 4; d++) {
                        int side = next[4 * k + d];
                        if (side < 0 || piece[side] != mark) continue;
                        if (reach(side, now + SIDEWAYS, most)) waiting++;
                        int left = next[4 * side + (d + 1) % 4], right = next[4 * side + (d + 3) % 4];
                        if (left >= 0 && piece[left] == mark && reach(left, now + ACROSS, most)) waiting++;
                        if (right >= 0 && piece[right] == mark && reach(right, now + ACROSS, most)) waiting++;
                    }
                }
                ring.clear();
            }
        }

        private boolean reach(int k, int at, int most) {
            if (at > most || at >= distance[k]) return false;
            if (distance[k] == FAR) touched.add(k);
            distance[k] = at;
            rings[at % rings.length].add(k);
            return true;
        }
    }

    /** The reading a share of the way up the list, which it sorts. */
    private static float quantile(FloatArrayList readings, double share) {
        readings.sort(null);
        return readings.getFloat(Math.min(readings.size() - 1, (int) (readings.size() * share)));
    }

    /** Computes a value once for all the threads that want it now. A failure reaches them all and is not kept. */
    private static <V> V once(ConcurrentHashMap<Long, CompletableFuture<V>> flights, long key, Supplier<V> compute) {
        while (true) {
            CompletableFuture<V> mine = new CompletableFuture<>(), shared = flights.putIfAbsent(key, mine);
            if (shared == null) {
                try {
                    V value = compute.get();
                    mine.complete(value);
                    return value;
                } catch (Throwable failure) {
                    mine.completeExceptionally(failure);
                    throw failure;
                } finally {
                    flights.remove(key, mine);
                }
            }
            try {
                return shared.get();
            } catch (InterruptedException interrupted) {
                throw interrupted();
            } catch (ExecutionException failed) {
                // Another thread's interruption is not this one's.
                if (!(failed.getCause() instanceof Interrupted)) throw rethrown(failed);
            }
        }
    }

    static RuntimeException rethrown(ExecutionException failed) {
        if (failed.getCause() instanceof Error error) throw error;
        return failed.getCause() instanceof RuntimeException runtime ? runtime : new IllegalStateException(failed.getCause());
    }

    static Interrupted interrupted() {
        Thread.currentThread().interrupt();
        return new Interrupted();
    }

    /**
     * The thread was interrupted while it waited for another. Nothing is wrong with the water, and
     * whoever asks again may be told; a tile that is missing throws what the map or ground throws.
     */
    static final class Interrupted extends RuntimeException {
        private Interrupted() { super("Interrupted while waiting for a lake's level"); }
    }
}
