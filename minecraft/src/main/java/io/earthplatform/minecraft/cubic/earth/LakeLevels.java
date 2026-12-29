package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * One level for each body of standing water, whoever asks for it. No world uses this yet.
 *
 * <p>The country is laid out in cells of {@value #CELL} blocks, fixed in world coordinates, each
 * water or not as its middle is, and the cells in tiles of {@value #SIDE} by {@value #SIDE}. The
 * water joined side to side within a tile is a part. A body is every part joined to the one asked
 * about, across as many tiles as it takes. Tiles and parts are the same whichever column asks, so
 * the body is too, and everything worked out from it: its level never changes at a border of the
 * cells, of a cube, or of a window round the asker.
 *
 * <p>The level is the lowest quarter of the ground under the water and along its shore, without
 * readings more than {@value #STRAY} metres off the middle of the water's own, which are pits and
 * spikes in the height tiles; but never above the bank ({@link Answer#bank}): the height that all
 * but a twentieth of the shore stands at or above. The rest of the shore, an outlet, a dam's lip
 * or a gap in the survey, does not drain the lake; the caller raises its ground to the surface.
 * Where most of the readings under the water agree to half a metre, the survey measured the surface
 * itself and that is the level, up to {@value #RAISED} metres over the bank: a shore that reads
 * lower there is the survey's blur, and the world raises ground that far beside water already.
 *
 * <p>There is no level, and the caller keeps its own rule, for the sea and what joins it, glacier
 * water, rivers (long, thin, and falling steadily), drowned valleys, slopes mapped as water, and
 * water reaching farther than {@value #SPAN} blocks. {@link Why} says which. A body to which more than
 * one of these applies may be told any of them, but never a level.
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
        /** The body has a level. */
        LEVEL,
        /** No water here, or only water too thin for the cells. */
        NOT_WATER,
        /** The sea, or water joined to it. */
        SEA,
        /** Glacier water, or water joined to it. */
        GLACIER,
        /** Long, thin and falling one way: a river. */
        SLOPES,
        /** Reaches farther than the finder follows. */
        TOO_BIG,
        /** Its ground ranges too widely for one level: a mountainside in shadow, or a lake joined to far lower water. */
        ROUGH,
        /** Its ground lies far under its whole shore: a valley surveyed before its dam. */
        DROWNED,
        /** Most of its ground has no height. */
        UNREAD
    }

    /**
     * What the finder knows of a body, in metres.
     *
     * @param metres the water's surface, NaN without a level
     * @param bank   the height all but a twentieth of the shore stands at or above, NaN without a level
     * @param lowest ground under this is a pit in the survey, not a lake bed
     */
    record Answer(Why why, double metres, double bank, double lowest) {
        private Answer(Why why) { this(why, Double.NaN, Double.NaN, Double.NaN); }

        /** Whether the body lies level; if not, keep today's rule. */
        boolean level() { return why == Why.LEVEL; }

        /** The surface of every column of the body. It holds whatever the column's own ground reads. */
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

    /** Blocks across a cell: under a map pixel, so no strip of land a pixel wide is stepped over. */
    static final int CELL = 8;
    /** Cells across a tile. */
    static final int SIDE = 16;
    private static final int TILE = CELL * SIDE;
    /** The farthest a body may reach either way, in blocks, and the most parts it may have. */
    static final int SPAN = 16384;
    static final int PARTS = 4096;
    /** How far from the middle of the water's ground a reading counts, in metres. */
    static final double STRAY = 20;
    /** The share of a body's readings under its level, and of its shore under its bank. */
    private static final double LOW_QUARTER = 0.25, GAP_SHARE = 0.05;
    /** The least share of the water's readings within {@link #STRAY} of their middle. */
    private static final double KEPT = 0.7;
    /** How far a river's ends differ, and a drowned valley's bed lies under its bank, in metres. */
    private static final double DROP = 8;
    /** Water whose readings mostly lie this near their middle was measured at its surface, in metres. */
    private static final double FLAT = 0.5;
    /** How far under the water the world already raises the ground beside it, in blocks ({@code EarthGenerator#shore}). */
    private static final float RAISED = 4;
    /** A body is long and thin when its area is under this share of the square of its length. */
    private static final double THIN = 0.2;
    /** Pieces a long body is cut into along its length, and the share of its ups and downs that must go one way. */
    private static final int SECTIONS = 8;
    private static final double STEADY = 0.75;
    /** Tiles kept, about 270 square kilometres of them at most, and parts whose body is known. */
    private static final int TILES = 1 << 13, KNOWN = 1 << 14;
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};

    /**
     * One tile's water: {@code part} numbers each cell's part from 1, with 0 for dry land, -1 for
     * the sea and -2 for glacier water.
     */
    private record Tile(byte[] part) {
        int at(int i, int j) { return part[j * SIDE + i]; }
    }
    private static final Tile DRY = new Tile(new byte[SIDE * SIDE]);
    private static final int SEA = -1, ICE = -2;

    private static final Answer NOT_WATER = new Answer(Why.NOT_WATER), JOINS_SEA = new Answer(Why.SEA), JOINS_ICE = new Answer(Why.GLACIER),
            SLOPES = new Answer(Why.SLOPES), TOO_BIG = new Answer(Why.TOO_BIG), ROUGH = new Answer(Why.ROUGH),
            DROWNED = new Answer(Why.DROWNED), UNREAD = new Answer(Why.UNREAD);

    private final WaterMap map;
    private final Ground ground;
    private final HydroCache<Tile> tiles;
    private final HydroCache<Answer> known;
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> tilesInFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, CompletableFuture<Answer>> bodiesInFlight = new ConcurrentHashMap<>();

    LakeLevels(WaterMap map, Ground ground) { this(map, ground, TILES, KNOWN); }

    /** Each cache holds at most twice its number of entries, and a quarter of that while memory is short. */
    LakeLevels(WaterMap map, Ground ground, int tiles, int known) {
        this.map = map;
        this.ground = ground;
        this.tiles = new HydroCache<>(tiles);
        this.known = new HydroCache<>(known);
    }

    /** Drops what the caches hold over their share of the memory now. */
    void shed() {
        tiles.shed();
        known.shed();
    }

    /** Entries held in memory. */
    int cached() { return tiles.size() + known.size(); }

    /**
     * The answer for the water at a column. A water column whose cell reads dry, as the last few
     * at a shore do, takes the nearest water it reaches in a straight line without crossing land.
     */
    Answer at(int x, int z) {
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        int part = partAt(cx, cz);
        if (part != 0) return answer(cx, cz, part);
        Water here = map.at(x, z);
        if (here == Water.SEA) return JOINS_SEA;
        if (here == Water.GLACIER) return JOINS_ICE;
        if (here == Water.NONE) return NOT_WATER;
        // Nearest cell first; of two as near, the first in reading order, so the column decides and nothing else.
        long tried = 0;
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
            part = partAt(nx, nz);
            if (part != 0 && waterBetween(x, z, middle(nx), middle(nz))) return answer(nx, nz, part);
        }
    }

    private static int middle(int cell) { return cell * CELL + CELL / 2; }

    private boolean waterBetween(int x0, int z0, int x1, int z1) {
        int steps = Math.max(1, Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)) / 2);
        for (int k = 1; k < steps; k++) {
            if (map.at(x0 + Math.round((x1 - x0) * k / (float) steps), z0 + Math.round((z1 - z0) * k / (float) steps)) == Water.NONE) return false;
        }
        return true;
    }

    private int partAt(int cx, int cz) {
        return tile(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE)).at(Math.floorMod(cx, SIDE), Math.floorMod(cz, SIDE));
    }

    private Answer answer(int cx, int cz, int part) {
        if (part == SEA) return JOINS_SEA;
        if (part == ICE) return JOINS_ICE;
        long key = partKey(Math.floorDiv(cx, SIDE), Math.floorDiv(cz, SIDE), part);
        Answer found = known.get(key);
        return found != null ? found : follow(key);
    }

    // Tiles --------------------------------------------------------------------------------------

    private static long tileKey(int tx, int tz) { return partKey(tx, tz, 0); }
    private static long partKey(int tx, int tz, int part) { return (long) tx << 36 | (tz & 0xFFFFFFFL) << 8 | part; }
    private static int tileX(long key) { return (int) (key >> 36); }
    private static int tileZ(long key) { return (int) (key << 28 >> 36); }
    private static int part(long key) { return (int) (key & 0xFF); }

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
        byte[] part = new byte[SIDE * SIDE];
        final byte water = Byte.MIN_VALUE;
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
        // At most every other cell starts a part of its own, so their numbers fit a byte.
        int[] queue = new int[part.length];
        int parts = 0;
        for (int start = 0; start < part.length; start++) {
            if (part[start] != water) continue;
            int head = 0, tail = 0;
            byte number = (byte) partByte(++parts);
            part[start] = number;
            queue[tail++] = start;
            while (head < tail) {
                int at = queue[head++], i = at % SIDE, j = at / SIDE;
                for (int d = 0; d < 4; d++) {
                    int ni = i + DX[d], nj = j + DZ[d], n = nj * SIDE + ni;
                    if (ni < 0 || nj < 0 || ni >= SIDE || nj >= SIDE || part[n] != water) continue;
                    part[n] = number;
                    queue[tail++] = n;
                }
            }
        }
        return new Tile(part);
    }

    /** A tile of alternating cells has 128 parts, one more than a byte's highest: the last joins the one before it, both single cells. */
    private static int partByte(int number) { return Math.min(number, Byte.MAX_VALUE); }

    // Bodies -------------------------------------------------------------------------------------

    /** The body being followed: its parts, and the tiles they and their neighbours lie in. */
    private final class Body {
        final Long2ObjectOpenHashMap<Tile> near = new Long2ObjectOpenHashMap<>();
        final LongOpenHashSet parts = new LongOpenHashSet();

        int cell(int cx, int cz) {
            int tx = Math.floorDiv(cx, SIDE), tz = Math.floorDiv(cz, SIDE);
            long key = tileKey(tx, tz);
            Tile tile = near.get(key);
            if (tile == null) near.put(key, tile = tile(tx, tz));
            return tile.at(Math.floorMod(cx, SIDE), Math.floorMod(cz, SIDE));
        }

        /** Adds the parts beside one to {@code out}, in an order fixed by the map, or returns the sea or ice it touches, else 0. */
        int beside(long key, LongArrayList out) {
            int tx = tileX(key), tz = tileZ(key), part = part(key);
            out.clear();
            for (int k = 0; k < SIDE * SIDE; k++) {
                int cx = tx * SIDE + k % SIDE, cz = tz * SIDE + k / SIDE;
                if (cell(cx, cz) != part) continue;
                for (int d = 0; d < 4; d++) {
                    int other = cell(cx + DX[d], cz + DZ[d]);
                    if (other < 0) return other;
                    int ox = Math.floorDiv(cx + DX[d], SIDE), oz = Math.floorDiv(cz + DZ[d], SIDE);
                    if (other == 0 || ox == tx && oz == tz) continue;
                    long next = partKey(ox, oz, other);
                    if (!out.contains(next)) out.add(next);
                }
            }
            return 0;
        }
    }

    /**
     * Finds the whole body a part belongs to, reading no ground, and answers for all its parts at
     * once. A part whose answer is known already is of the same body, so its answer is this one's.
     */
    private Answer follow(long start) {
        Body body = new Body();
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        LongArrayList beside = new LongArrayList();
        body.parts.add(start);
        queue.enqueue(start);
        int west = tileX(start), east = west, north = tileZ(start), south = north;
        Answer answer = null;
        long first = start;
        while (answer == null && !queue.isEmpty()) {
            long at = queue.dequeueLong();
            int joins = body.beside(at, beside);
            if (joins != 0) answer = joins == SEA ? JOINS_SEA : JOINS_ICE;
            for (int k = 0; k < beside.size() && answer == null; k++) {
                long next = beside.getLong(k);
                if (!body.parts.add(next)) continue;
                queue.enqueue(next);
                first = Math.min(first, next);
                west = Math.min(west, tileX(next));
                east = Math.max(east, tileX(next));
                north = Math.min(north, tileZ(next));
                south = Math.max(south, tileZ(next));
                answer = Math.max(east - west, south - north) >= SPAN / TILE || body.parts.size() > PARTS ? TOO_BIG : known.get(next);
            }
        }
        if (answer != null) {
            remember(body, answer);
            return answer;
        }
        // Its lowest part stands for the body, so threads that came in by different parts share the reading of its ground.
        long name = first;
        return once(bodiesInFlight, name, () -> {
            Answer again = known.get(name);
            if (again == null) again = judge(body);
            remember(body, again);
            return again;
        });
    }

    private void remember(Body body, Answer answer) {
        for (long part : body.parts) known.put(part, answer);
    }

    /** Reads a whole body's ground and shore, always in the same order. */
    private Answer judge(Body body) {
        long[] parts = body.parts.toLongArray();
        Arrays.sort(parts);
        // A pond is read at every cell; a great lake every other or fourth way across, as its size has it.
        int stride = parts.length <= 256 ? 1 : parts.length <= 1024 ? 2 : 4;
        FloatArrayList water = new FloatArrayList(), shore = new FloatArrayList();
        FloatArrayList[] under = new FloatArrayList[parts.length];
        LongOpenHashSet shores = new LongOpenHashSet();
        long area = 0, asked = 0;
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE, north = Integer.MAX_VALUE, south = Integer.MIN_VALUE;
        for (int p = 0; p < parts.length; p++) {
            int tx = tileX(parts[p]), tz = tileZ(parts[p]), part = part(parts[p]);
            under[p] = new FloatArrayList();
            for (int k = 0; k < SIDE * SIDE; k++) {
                int cx = tx * SIDE + k % SIDE, cz = tz * SIDE + k / SIDE;
                if (body.cell(cx, cz) != part) continue;
                area++;
                west = Math.min(west, cx);
                east = Math.max(east, cx);
                north = Math.min(north, cz);
                south = Math.max(south, cz);
                if (Math.floorMod(cx, stride) == 0 && Math.floorMod(cz, stride) == 0) {
                    asked++;
                    float metres = (float) ground.metres(middle(cx), middle(cz));
                    if (!Float.isNaN(metres)) { water.add(metres); under[p].add(metres); }
                }
                for (int d = 0; d < 4; d++) {
                    int sx = cx + DX[d], sz = cz + DZ[d];
                    if (Math.floorMod(sx + sz, stride) != 0 || body.cell(sx, sz) != 0 || !shores.add((long) sx << 32 | sz & 0xFFFFFFFFL)) continue;
                    float metres = (float) ground.metres(middle(sx), middle(sz));
                    if (!Float.isNaN(metres)) shore.add(metres);
                }
            }
        }
        if (water.isEmpty() || water.size() * 2L < asked) return UNREAD;
        double length2 = Math.pow(east - west + 1, 2) + Math.pow(south - north + 1, 2);
        if (area < THIN * length2 && falls(body, parts, under)) return SLOPES;

        float middle = quantile(water, 0.5), lowest = middle - (float) STRAY, highest = middle + (float) STRAY;
        FloatArrayList kept = new FloatArrayList(), banks = new FloatArrayList();
        for (float metres : water) if (metres >= lowest && metres <= highest) kept.add(metres);
        if (kept.size() < KEPT * water.size()) return ROUGH;
        // A cliff is a bank, if not a reading of the water; only a pit in the shore is neither.
        for (float metres : shore) if (metres >= lowest) {
            banks.add(metres);
            if (metres <= highest) kept.add(metres);
        }
        float level = quantile(kept, LOW_QUARTER), bank = banks.isEmpty() ? level : quantile(banks, GAP_SHARE);
        if (bank - middle > DROP) return DROWNED;
        int flat = 0;
        for (float metres : water) if (Math.abs(metres - middle) <= FLAT) flat++;
        level = flat * 2 >= water.size() ? Math.min(middle, bank + RAISED) : Math.min(level, bank);
        return middle - level > DROP ? ROUGH : new Answer(Why.LEVEL, level, bank, lowest);
    }

    /** The reading a share of the way up the list, which it sorts. */
    private static float quantile(FloatArrayList readings, double share) {
        readings.sort(null);
        return readings.getFloat(Math.min(readings.size() - 1, (int) (readings.size() * share)));
    }

    /**
     * Whether a body's ground falls from one end to the other: along the way through its parts,
     * however it bends, its ends lie more than {@value #DROP} metres apart, and nearly all its ups
     * and downs go the one way. A weir between two level reaches counts, having no one level either.
     */
    private boolean falls(Body body, long[] parts, FloatArrayList[] under) {
        Long2IntOpenHashMap steps = distances(body, parts[0]);
        long end = parts[0];
        for (long part : parts) if (steps.get(part) > steps.get(end)) end = part;
        steps = distances(body, end);
        int farthest = 0;
        for (long part : parts) farthest = Math.max(farthest, steps.get(part));
        int sections = Math.min(SECTIONS, farthest + 1);
        FloatArrayList[] readings = new FloatArrayList[sections];
        for (int s = 0; s < sections; s++) readings[s] = new FloatArrayList();
        for (int p = 0; p < parts.length; p++) readings[steps.get(parts[p]) * sections / (farthest + 1)].addAll(under[p]);
        double first = Double.NaN, last = Double.NaN, travelled = 0;
        for (FloatArrayList section : readings) {
            if (section.isEmpty()) continue;
            double metres = quantile(section, 0.5);
            if (Double.isNaN(first)) first = metres; else travelled += Math.abs(metres - last);
            last = metres;
        }
        double fall = Math.abs(last - first);
        return fall > DROP && fall >= STEADY * travelled;
    }

    /** Steps from one of a body's parts to each of them. */
    private static Long2IntOpenHashMap distances(Body body, long from) {
        Long2IntOpenHashMap steps = new Long2IntOpenHashMap();
        steps.defaultReturnValue(-1);
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        LongArrayList beside = new LongArrayList();
        steps.put(from, 0);
        queue.enqueue(from);
        while (!queue.isEmpty()) {
            long at = queue.dequeueLong();
            body.beside(at, beside);
            for (int k = 0; k < beside.size(); k++) {
                long next = beside.getLong(k);
                if (steps.get(next) >= 0) continue;
                steps.put(next, steps.get(at) + 1);
                queue.enqueue(next);
            }
        }
        return steps;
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
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while waiting for a lake's level");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failed.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(failed.getCause());
        }
    }
}
