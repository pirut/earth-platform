package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One level for each piece of standing water, whoever asks for it. No world uses this yet.
 *
 * <p>The country is laid out in cells of {@value #CELL} blocks, fixed in world coordinates, each
 * water or not as its middle is, and the cells in tiles of {@value #SIDE} by {@value #SIDE}. Two
 * cells side by side are joined where the map is wet all the way between their middles. The water
 * joined within a tile is a part, and a body is every part joined to the one asked about, across
 * as many tiles as it takes. A body is only ever judged whole and in one fixed order, so nothing
 * about the asker, a cube's border or a thread can reach the answer.
 *
 * <p>A body may hold a lake, the rivers in and out of it and another lake beyond, so it is told
 * apart first ({@link Judge}). The water round its widest point, as far as it stays at least half
 * as wide, is a pool, and has one level however roughly the survey reads under it: inside broad
 * water, a slope is the survey's mistake. What joins the pool by narrower water keeps its level
 * only while the ground there reads within {@value #NEAR} metres of the pool's, and is cut off for
 * good where it first does not. What is cut off is judged in turn as a body of its own. Water long
 * for its width that falls along its length is a river, and has no level.
 *
 * <p>A pool's level is the lowest quarter of the ground under it and along its shore, without
 * readings more than {@value #STRAY} metres off the middle of the water's own; but never above the
 * bank ({@link Answer#bank}): the height that all but a twentieth of its shore stands at or above.
 * The rest of the shore, an outlet or a gap in the survey, does not drain the lake; the caller
 * raises its ground to the surface. Where most of the readings under the water agree to half a
 * metre, the survey measured the surface itself, and the lowest quarter of the water's own readings
 * is the level whatever its shore reads.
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
    /** What the map has at a block. Rivers from another map than the lakes' belong under {@link #NONE}: they part lakes. */
    enum Water { NONE, LAKE, SEA, GLACIER }

    /** The mapped water at a block, by the very rule the world's columns are made by. */
    @FunctionalInterface interface WaterMap { Water at(int x, int z); }

    /** The surveyed height at a block in metres, or NaN where there is none. */
    @FunctionalInterface interface Ground { double metres(int x, int z); }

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
        /** No one level fits its ground: a mountainside in shadow, or broad water at two heights. */
        ROUGH,
        /** Its ground lies far under its whole shore: a valley surveyed before its dam. */
        DROWNED,
        /** Most of its ground has no height. */
        UNREAD
    }

    /**
     * What the finder knows of the water at a column, in metres. It is the same for every column
     * of the same pool, but one body of joined water may hold several.
     *
     * @param metres the water's surface, NaN without a level
     * @param bank   the height all but a twentieth of the shore stands at or above, NaN without a level
     * @param lowest ground under this is a pit in the survey, not a lake bed
     */
    record Answer(Why why, double metres, double bank, double lowest) {
        private Answer(Why why) { this(why, Double.NaN, Double.NaN, Double.NaN); }

        /** Whether the water lies level here; if not, keep today's rule. */
        boolean level() { return why == Why.LEVEL; }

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
     * Blocks across a cell. That is wider than a map pixel over most of the world (9.3 blocks at
     * the equator at a block to the metre, 4.6 at 60 degrees), so a cell's middle alone cannot
     * tell that no land lies before the next: {@link #joined} looks between them.
     */
    static final int CELL = 8;
    /** Blocks between the points looked at from one cell's middle to the next: under half of any pixel. */
    private static final int LOOK = 2;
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
    /** How far off a pool the ground under narrower water may read and the water still be the pool's, in metres. */
    static final double NEAR = 4;
    /** How far a river falls from its first eighth to its last, and one already cut off a pool for its height, in metres. */
    private static final double FALL = 4, CUT_FALL = 1.5;
    /** Water whose readings mostly lie this near their middle was measured at its surface, in metres. */
    private static final double FLAT = 0.5;
    /** The fewest readings that can show it was. */
    private static final int FLAT_READINGS = 16;
    /** Tiles kept, about 270 square kilometres of them at most, and parts whose answers are known. */
    private static final int TILES = 1 << 13, KNOWN = 1 << 14;
    /** Parts a thread follows before it waits its turn at the water's own lock, and the locks. */
    private static final int LARGE = 64, LOCKS = 64;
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
    private static final int SEA = -1, ICE = -2;

    /** The answers over one part: one for all its cells, or {@code cells} for each cell of its tile. */
    private record Found(Answer all, Answer[] cells) {
        Answer at(int cell) { return cells == null ? all : cells[cell]; }
    }

    private static final Answer NOT_WATER = new Answer(Why.NOT_WATER), SLOPES = new Answer(Why.SLOPES), ROUGH = new Answer(Why.ROUGH),
            DROWNED = new Answer(Why.DROWNED), UNREAD = new Answer(Why.UNREAD);
    private static final Found JOINS_SEA = new Found(new Answer(Why.SEA), null), JOINS_ICE = new Found(new Answer(Why.GLACIER), null),
            TOO_BIG = new Found(new Answer(Why.TOO_BIG), null);

    private final WaterMap map;
    private final Ground ground;
    private final HydroCache<Tile> tiles;
    private final HydroCache<Found> known;
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> tilesInFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, CompletableFuture<Boolean>> bodiesInFlight = new ConcurrentHashMap<>();
    private final ReentrantLock[] turns = new ReentrantLock[LOCKS];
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
    }

    /** Entries held in memory. */
    int cached() { return tiles.size() + known.size(); }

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
            case LAKE:
        }
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        if (partAt(cx, cz) != 0 && waterBetween(x, z, middle(cx), middle(cz))) return answer(cx, cz);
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
            if (partAt(nx, nz) != 0 && waterBetween(x, z, middle(nx), middle(nz))) return answer(nx, nz);
        }
    }

    private static int middle(int cell) { return cell * CELL + CELL / 2; }

    /** Whether every block of the straight line between two is water, the ends aside. */
    private boolean waterBetween(int x0, int z0, int x1, int z1) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0));
        for (int k = 1; k < steps; k++) {
            if (map.at(x0 + Math.round((x1 - x0) * k / (float) steps), z0 + Math.round((z1 - z0) * k / (float) steps)) == Water.NONE) return false;
        }
        return true;
    }

    private int partAt(int cx, int cz) {
        return tile(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)).at(Math.floorMod(cx, SIDE), Math.floorMod(cz, SIDE));
    }

    private Answer answer(int cx, int cz) {
        int part = partAt(cx, cz);
        if (part == SEA) return JOINS_SEA.all;
        if (part == ICE) return JOINS_ICE.all;
        long key = partKey(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE), part);
        Found found = known.get(key);
        return (found != null ? found : find(key)).at(Math.floorMod(cz, SIDE) * SIDE + Math.floorMod(cx, SIDE));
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
                if (inside && part[k + DX[d] + DZ[d] * SIDE] == 0) continue;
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
        if (!endKnown && map.at(x + DX[d] * CELL, z + DZ[d] * CELL) == Water.NONE) return false;
        for (int step = LOOK; step < CELL; step += LOOK)
            if (map.at(x + DX[d] * step, z + DZ[d] * step) == Water.NONE) return wayRound(x - CELL / 2, z - CELL / 2, d);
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
                if (map.at(x0 + ni, z0 + nj) != Water.NONE) queue[tail++] = n;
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

        final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        final LongArrayList beside = new LongArrayList();
        int west, east, north, south;
        long name;

        Body(long start) {
            name = start;
            west = east = tileX(start);
            north = south = tileZ(start);
            parts.add(start);
            queue.enqueue(start);
        }

        /**
         * Follows the body until it ends or holds {@code most} parts. The answer, if it has one as
         * a whole. A neighbour known to join the sea or ice, or to be too big, is of this same body.
         */
        Found follow(int most) {
            while (!queue.isEmpty() && parts.size() <= most) {
                int joins = beside(queue.dequeueLong(), beside);
                if (joins != 0) return joins == SEA ? JOINS_SEA : JOINS_ICE;
                for (int k = 0; k < beside.size(); k++) {
                    long next = beside.getLong(k);
                    if (!parts.add(next)) continue;
                    queue.enqueue(next);
                    name = Math.min(name, next);
                    west = Math.min(west, tileX(next));
                    east = Math.max(east, tileX(next));
                    north = Math.min(north, tileZ(next));
                    south = Math.max(south, tileZ(next));
                    if (Math.max(east - west, south - north) >= SPAN / TILE || parts.size() > PARTS) return TOO_BIG;
                    Found found = known.get(next);
                    if (found == TOO_BIG || found == JOINS_SEA || found == JOINS_ICE) return found;
                }
            }
            return null;
        }
    }

    /** Finds and judges the whole body a part belongs to, and answers for all its parts at once. */
    private Found find(long start) {
        Body body = new Body(start);
        Found whole = body.follow(LARGE);
        if (whole != null || body.queue.isEmpty()) return settle(start, body, whole);
        // Large water is worth waiting for: one thread at a time follows any in this stretch of country, and the
        // rest find it known. Small water never waits, and whoever holds a lock takes no other, so none can wait in a ring.
        int stretch = tileX(start) * TILE / SPAN * 31 + tileZ(start) * TILE / SPAN;
        ReentrantLock turn = turns[Math.floorMod(stretch, LOCKS)];
        try { turn.lockInterruptibly(); }
        catch (InterruptedException interrupted) { throw interrupted(); }
        try {
            Found again = known.get(start);
            if (again != null) return again;
            largeFollowed.incrementAndGet();
            return settle(start, body, body.follow(Integer.MAX_VALUE));
        } finally { turn.unlock(); }
    }

    private Found settle(long start, Body body, Found whole) {
        if (whole != null) {
            for (long part : body.parts) known.put(part, whole);
            return whole;
        }
        // Its lowest part stands for the body, so threads that came in by different parts share the reading of its ground.
        // The part asked for is taken from the judging itself where this thread did it, for a small cache may drop it at once.
        Found[] mine = {null};
        while (true) {
            once(bodiesInFlight, body.name, () -> {
                if (known.get(start) != null) return true;
                Long2ObjectOpenHashMap<Found> found = new Judge(body).judge();
                for (long part : body.parts) known.put(part, found.get(part));
                mine[0] = found.get(start);
                return true;
            });
            Found found = mine[0] != null ? mine[0] : known.get(start);
            if (found != null) return found;
        }
    }

    /**
     * Tells one whole body's water apart and gives each piece its answer. Everything runs over the
     * body's cells in the order of their numbers, which the map alone fixes.
     */
    private final class Judge {
        /** Weights of a step to a side and across a corner; five stand for a cell. */
        private static final int SIDEWAYS = 5, ACROSS = 7, FAR = Integer.MAX_VALUE;
        /** Cells of a body all of whose ground is read; and the distance from shore within which any body's is, in cells. */
        private static final int READ_ALL = 1 << 16, READ_SHORE = 4;
        /** Cells either way over which the ground under narrow water is taken. */
        private static final int WINDOW = 3;
        /** How far a leftover may reach past a pool and still be its ragged shore, in cells. */
        private static final int FRINGE = 4;
        /** Sections of one size a long piece of water is cut into along its length. */
        private static final int SECTIONS = 8;
        /** The least square of a river's length to its area; and the share of its ups and downs that go one way. */
        private static final double LONG = 4, STEADY = 0.75;
        /** The most times its mean width that a river's widest water measures, taken alone and with a pool in it. */
        private static final double RIVER_WIDTH = 2, POOL_WIDTH = 5;

        private final Body body;
        private final long[] parts;
        private final Long2IntOpenHashMap firstOf = new Long2IntOpenHashMap();
        private final int[][] indexes;
        private final int n;
        /** Each cell's place, the four cells it is joined to or -1, and its distance to the edge of the water. */
        private final int[] xs, zs, next, depth;
        /** The readings, NaN where not taken; and which cells were read on the even lattice. */
        private final float[] metres;
        private final boolean[] lattice;
        private final int stride;
        private final Long2FloatOpenHashMap shore = new Long2FloatOpenHashMap();
        /** The piece each cell is in while pieces are told apart, its distance in the last {@link #spread}, and its answer. */
        private final int[] piece, distance;
        private final Answer[] answers;
        private final IntArrayList[] rings = new IntArrayList[ACROSS + 1];
        private int pieces;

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
            xs = x.toIntArray();
            zs = z.toIntArray();
            n = xs.length;
            stride = n <= READ_ALL ? 1 : n <= 4 * READ_ALL ? 2 : 4;
            next = new int[4 * n];
            for (int k = 0; k < n; k++) for (int d = 0; d < 4; d++) next[4 * k + d] = body.joins(xs[k], zs[k], d) ? index(xs[k] + DX[d], zs[k] + DZ[d]) : -1;
            metres = new float[n];
            lattice = new boolean[n];
            piece = new int[n];
            distance = new int[n];
            answers = new Answer[n];
            for (int k = 0; k < rings.length; k++) rings[k] = new IntArrayList();
            int[] all = new int[n];
            IntArrayList edge = new IntArrayList();
            for (int k = 0; k < n; k++) {
                all[k] = k;
                for (int d = 0; d < 4; d++) if (next[4 * k + d] < 0) { edge.add(k); break; }
            }
            spread(all, edge, 0, FAR);
            depth = distance.clone();
        }

        private int index(int cx, int cz) {
            int slot = firstOf.get(tileKey(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)));
            return slot < 0 ? -1 : indexes[slot][Math.floorMod(cz, SIDE) * SIDE + Math.floorMod(cx, SIDE)];
        }

        Long2ObjectOpenHashMap<Found> judge() {
            int[] all = new int[n];
            for (int k = 0; k < n; k++) all[k] = k;
            if (!read()) Arrays.fill(answers, UNREAD);
            else {
                // Pieces wait by size, the largest first and of two as large the one with the lowest cell. Each turn settles
                // at least its pool, and water that keeps falling to bits is a river: past its share of work, the rest is one.
                java.util.PriorityQueue<int[]> waiting = new java.util.PriorityQueue<>((a, b) -> a.length != b.length ? b.length - a.length : a[0] - b[0]);
                waiting.add(all);
                long work = 32L * n;
                while (!waiting.isEmpty()) {
                    int[] cells = waiting.poll();
                    if ((work -= cells.length) < 0) for (int k : cells) answers[k] = SLOPES;
                    else settle(cells, waiting);
                }
            }
            Long2ObjectOpenHashMap<Found> found = new Long2ObjectOpenHashMap<>();
            int k = 0;
            for (long part : parts) {
                Answer first = answers[k];
                Answer[] each = null;
                int tx = tileX(part), tz = tileZ(part), start = k;
                while (k < n && Math.floorDiv(xs[k], SIDE) == tx && Math.floorDiv(zs[k], SIDE) == tz
                        && body.cell(xs[k], zs[k]) == part(part)) {
                    if (each == null && answers[k] != first) {
                        each = new Answer[SIDE * SIDE];
                        for (int b = start; b < k; b++) each[cellOf(b)] = first;
                    }
                    if (each != null) each[cellOf(k)] = answers[k];
                    k++;
                }
                found.put(part, new Found(first, each));
            }
            return found;
        }

        private int cellOf(int k) { return Math.floorMod(zs[k], SIDE) * SIDE + Math.floorMod(xs[k], SIDE); }

        /**
         * Reads the ground under the water, at every cell of a small body and of any water near a
         * shore, so nothing narrow goes unread; farther out in large water every other or fourth
         * cell will do. False when most of it has no height.
         */
        private boolean read() {
            int asked = 0, got = 0;
            for (int k = 0; k < n; k++) {
                lattice[k] = Math.floorMod(xs[k], stride) == 0 && Math.floorMod(zs[k], stride) == 0;
                metres[k] = Float.NaN;
                if (!lattice[k] && depth[k] > READ_SHORE * SIDEWAYS) continue;
                metres[k] = (float) ground.metres(middle(xs[k]), middle(zs[k]));
                asked++;
                if (!Float.isNaN(metres[k])) got++;
            }
            return got > 0 && got * 2L >= asked;
        }

        private float shoreAt(int cx, int cz) {
            long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
            if (shore.containsKey(key)) return shore.get(key);
            float read = (float) ground.metres(middle(cx), middle(cz));
            shore.put(key, read);
            return read;
        }

        /** Settles one piece of joined water: all of it, or its widest pool and what goes with it, leaving the rest waiting. */
        private void settle(int[] cells, java.util.Collection<int[]> waiting) {
            boolean cut = cells.length < n;
            int mark = ++pieces;
            for (int k : cells) piece[k] = mark;
            if (river(cells, mark, cut ? CUT_FALL : FALL, RIVER_WIDTH)) {
                for (int k : cells) answers[k] = SLOPES;
                return;
            }
            int widest = cells[0];
            for (int k : cells) if (depth[k] > depth[widest]) widest = k;

            // The pool: what lies within half the widest point's depth of water at least that deep, joined to it.
            int half = depth[widest] / 2, pool = ++pieces;
            IntArrayList core = new IntArrayList();
            core.add(widest);
            piece[widest] = pool;
            for (int head = 0; head < core.size(); head++) for (int d = 0; d < 4; d++) {
                int other = next[4 * core.getInt(head) + d];
                if (other < 0 || piece[other] != mark || depth[other] < half) continue;
                piece[other] = pool;
                core.add(other);
            }
            for (int k : core) piece[k] = mark;
            spread(cells, core, mark, half + SIDEWAYS);
            IntArrayList mine = new IntArrayList();
            for (int k : cells) if (distance[k] != FAR) mine.add(k);
            Answer answer = level(mine.toIntArray());
            if (!answer.level()) {
                // Its narrow water would make a poor guess at what the broad water could not tell.
                for (int k : cells) answers[k] = answer;
                return;
            }

            // Narrower water beside it, as far as the ground still reads as the pool's.
            float middle = middleOf;
            double low = Math.min(answer.metres, middle) - NEAR, high = middle + NEAR;
            for (int k : mine) piece[k] = pool;
            for (int head = 0; head < mine.size(); head++) for (int d = 0; d < 4; d++) {
                int other = next[4 * mine.getInt(head) + d];
                if (other < 0 || piece[other] != mark) continue;
                float here = around(other);
                if (here < low || here > high) continue;
                piece[other] = pool;
                mine.add(other);
            }
            // The last few cells of a ragged shore go with it too, for they lead nowhere, unless they read far off: a pond of its own.
            for (int k : mine) piece[k] = mark;
            spread(cells, mine, mark, FAR);
            for (int k : mine) piece[k] = pool;
            for (int[] rest : apart(cells, mark)) {
                int farthest = 0;
                for (int k : rest) farthest = Math.max(farthest, distance[k]);
                if (farthest > FRINGE * SIDEWAYS || Math.abs(middleUnder(rest) - middle) > DROP) waiting.add(rest);
                else for (int k : rest) { piece[k] = pool; mine.add(k); }
            }
            int[] settled = mine.toIntArray();
            Arrays.sort(settled);
            // A river's wide bend is a pool of sorts, and all the river near its height goes with it: that still falls.
            if (river(settled, pool, cut ? CUT_FALL : FALL, POOL_WIDTH)) answer = SLOPES;
            for (int k : settled) answers[k] = answer;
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
                int[] rest = queue.toIntArray();
                Arrays.sort(rest);
                found.add(rest);
            }
            return found;
        }

        /** The middle of the ground under some cells, NaN where none was read. */
        private float middleUnder(int[] cells) {
            FloatArrayList under = new FloatArrayList();
            for (int k : cells) if (!Float.isNaN(metres[k])) under.add(metres[k]);
            return under.isEmpty() ? Float.NaN : quantile(under, 0.5);
        }

        /** The middle of the ground round a cell of narrow water, under its own piece and the pool it runs into. */
        private float around(int k) {
            FloatArrayList near = new FloatArrayList();
            for (int dz = -WINDOW; dz <= WINDOW; dz++) for (int dx = -WINDOW; dx <= WINDOW; dx++) {
                int other = index(xs[k] + dx, zs[k] + dz);
                if (other >= 0 && !Float.isNaN(metres[other])) near.add(metres[other]);
            }
            return near.isEmpty() ? Float.NaN : quantile(near, 0.5);
        }

        /** The middle of the last pool's readings {@link #level} took. */
        private float middleOf;

        /** The answer for a pool from the ground under it and along its shore. */
        private Answer level(int[] pool) {
            // On the lattice alone where that is plenty, so the closer readings by the shore do not outweigh open water.
            int even = 0;
            for (int k : pool) if (lattice[k] && !Float.isNaN(metres[k])) even++;
            FloatArrayList water = new FloatArrayList();
            for (int k : pool) if ((even < 1024 || lattice[k]) && !Float.isNaN(metres[k])) water.add(metres[k]);
            if (water.isEmpty()) return UNREAD;
            float middle = middleOf = quantile(water, 0.5), lowest = middle - (float) STRAY, highest = middle + (float) STRAY;
            FloatArrayList kept = new FloatArrayList(), banks = new FloatArrayList();
            int flat = 0;
            for (float read : water) {
                if (read >= lowest && read <= highest) kept.add(read);
                if (Math.abs(read - middle) <= FLAT) flat++;
            }
            if (kept.size() < KEPT * water.size() || twoHeights(pool)) return ROUGH;
            LongOpenHashSet seen = new LongOpenHashSet();
            for (int k : pool) for (int d = 0; d < 4; d++) {
                int sx = xs[k] + DX[d], sz = zs[k] + DZ[d];
                if (next[4 * k + d] >= 0 || Math.floorMod(sx + sz, stride) != 0 || body.cell(sx, sz) != 0 || !seen.add((long) sx << 32 | sz & 0xFFFFFFFFL)) continue;
                float read = shoreAt(sx, sz);
                if (!Float.isNaN(read)) banks.add(read);
            }
            boolean measured = water.size() >= FLAT_READINGS && flat * 2 >= water.size();
            // A cliff is a bank if not a reading of the water, and so is ground far below: a twentieth allows for pits.
            for (float read : banks) if (read >= lowest && read <= highest) kept.add(read);
            float level = quantile(kept, LOW_QUARTER), bank = banks.isEmpty() ? level : quantile(banks, GAP_SHARE);
            if (measured) return new Answer(Why.LEVEL, quantile(water, LOW_QUARTER), bank, lowest);
            if (bank - middle > DROP) return DROWNED;
            level = Math.min(level, bank);
            return middle - level > DROP ? ROUGH : new Answer(Why.LEVEL, level, bank, lowest);
        }

        /**
         * Whether a pool holds two waters broadly joined: a tenth of it or more level at one height
         * and a tenth at another, each along a shore, with next to nothing between. Ground that
         * slopes under one lake has readings at every height; a hollow far from any shore is the
         * bed, or the survey's.
         */
        private boolean twoHeights(int[] pool) {
            int every = Math.max(1, pool.length / 2048);
            FloatArrayList heights = new FloatArrayList(), edge = new FloatArrayList();
            for (int k = 0; k < pool.length; k += every) {
                float here = around(pool[k]);
                if (Float.isNaN(here)) continue;
                heights.add(here);
                if (depth[pool[k]] == 0) edge.add(here);
            }
            int count = heights.size();
            if (count < 32) return false;
            heights.sort(null);
            edge.sort(null);
            // Each height's readings lie within three metres of each other, and some gap of NEAR between the two is all but bare.
            boolean[] above = new boolean[count + 1];
            for (int k = count - 1; k >= 0; k--) above[k] = above[k + 1] || gathered(heights, edge, heights.getFloat(k), heights.getFloat(k) + 3);
            boolean below = false;
            for (int a = 0, b = 0; a < count; a++) {
                while (b < count && heights.getFloat(b) - heights.getFloat(a) < NEAR) b++;
                below |= gathered(heights, edge, heights.getFloat(a) - 3, heights.getFloat(a));
                if (below && above[b] && (b - a - 1) * 20 <= count) return true;
            }
            return false;
        }

        /** Whether a tenth of a pool's heights and a twentieth of those along its shore lie between two. */
        private static boolean gathered(FloatArrayList heights, FloatArrayList edge, float low, float high) {
            return within(heights, low, high) * 10 >= heights.size() && within(edge, low, high) * 20 >= edge.size();
        }

        private static int within(FloatArrayList sorted, float low, float high) {
            return first(sorted, Math.nextUp(high)) - first(sorted, low);
        }

        private static int first(FloatArrayList sorted, float least) {
            int low = 0, high = sorted.size();
            while (low < high) { int half = (low + high) >>> 1; if (sorted.getFloat(half) < least) low = half + 1; else high = half; }
            return low;
        }

        /**
         * Whether a piece of water is a river: long for its width, measured along the water however
         * it bends, no wider anywhere than {@code width} times its mean, and lower at one end than
         * the other by more than {@code fall} metres with nearly all its ups and downs one way. It
         * is cut into eighths of its area, not of its length, so a lake with a river at its end is
         * judged by the lake. A weir between two level reaches counts, having no one level either.
         */
        private boolean river(int[] cells, int mark, double fall, double width) {
            int end = farthest(cells, mark, cells[0]);
            end = farthest(cells, mark, end);
            double length = distance[end] / (double) SIDEWAYS + 1, mean = cells.length / length;
            if (length < LONG * mean) return false;
            int deepest = 0;
            for (int k : cells) deepest = Math.max(deepest, depth[k]);
            if (2.0 * deepest / SIDEWAYS + 1 > width * mean) return false;
            // By distance, counted out rather than sorted.
            int[] upTo = new int[distance[end] + 2];
            for (int k : cells) upTo[distance[k] + 1]++;
            for (int k = 1; k < upTo.length; k++) upTo[k] += upTo[k - 1];
            FloatArrayList[] sections = new FloatArrayList[SECTIONS];
            for (int s = 0; s < SECTIONS; s++) sections[s] = new FloatArrayList();
            for (int k : cells) {
                int at = upTo[distance[k]]++;
                if (!Float.isNaN(metres[k])) sections[(int) ((long) at * SECTIONS / cells.length)].add(metres[k]);
            }
            double first = Double.NaN, last = Double.NaN, travelled = 0;
            for (FloatArrayList section : sections) {
                if (section.isEmpty()) continue;
                double here = quantile(section, 0.5);
                if (Double.isNaN(first)) first = here; else travelled += Math.abs(here - last);
                last = here;
            }
            double fell = Math.abs(last - first);
            return fell > fall && fell >= STEADY * travelled;
        }

        private int farthest(int[] cells, int mark, int from) {
            spread(cells, IntArrayList.wrap(new int[] {from}), mark, FAR);
            int best = from;
            for (int k : cells) if (distance[k] != FAR && distance[k] > distance[best]) best = k;
            return best;
        }

        /**
         * Sets every given cell's {@link #distance} along the water from the nearest source, over
         * cells of one mark, or {@link #FAR} past {@code most}. A corner is crossed where the water
         * goes round it.
         */
        private void spread(int[] cells, IntArrayList sources, int mark, int most) {
            for (int k : cells) distance[k] = FAR;
            for (int k : sources) { distance[k] = 0; rings[0].add(k); }
            int waiting = sources.size();
            for (int now = 0; waiting > 0; now++) {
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
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failed.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(failed.getCause());
        }
    }

    private static MissingTerrainException interrupted() {
        Thread.currentThread().interrupt();
        return new MissingTerrainException("Interrupted while waiting for a lake's level");
    }
}
