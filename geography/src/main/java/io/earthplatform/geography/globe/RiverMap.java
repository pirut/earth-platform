package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static io.earthplatform.geography.globe.Morphology.NX;
import static io.earthplatform.geography.globe.Morphology.NY;
import static io.earthplatform.geography.globe.Morphology.at;
import static io.earthplatform.geography.globe.Morphology.grow;
import static io.earthplatform.geography.globe.Morphology.label;
import static io.earthplatform.geography.globe.Morphology.open;
import static io.earthplatform.geography.globe.Morphology.prune;
import static io.earthplatform.geography.globe.Morphology.thin;

/**
 * Narrow rivers and streams, traced from {@link SurfaceWaterSource}'s occurrence pixels, as a
 * smooth strength from 0 to 1 that callers cut at {@link #EDGE} for a river's outline.
 *
 * <p>Land cover maps drop rivers narrower than a few of its pixels, and forest canopy hides
 * stretches of them from every satellite, so a river reads as a broken line of faint pixels,
 * often a fifth of the time or less under water. Each 256-pixel square is traced with a margin
 * round it, so neighbours agree along their seam:
 * <ol>
 * <li>occurrence rises to full strength by {@value #FULL} percent, ignoring flooded forest's few;
 * <li>gaps of up to {@value #CLOSE} pixels between strong pixels on a line are closed;
 * <li>the line's ends, found on its skeleton, join the nearest end facing them across a gap of
 * up to {@value #JOIN} pixels along a smooth curve, or else the water they point at, as a stream
 * meets its river;
 * <li>water wider than {@value #WIDE} pixels is left out: it is a lake, a wide river or the sea,
 * which land cover already holds, or seasonal floodplain the land cover rightly calls land.
 * </ol>
 * Strength between pixel centres follows a cubic B-spline, so outlines curve as rivers do.
 *
 * <p>Rivers narrower than the occurrence pixels, which no satellite water map holds, come from
 * {@link Drainage}'s streams where it is given: each step of a stream is laid along the valley
 * floor of the finer elevation between the lowest points by its two ends, as a line one pixel
 * wide and stronger for the more ground it drains. Next to a narrow river the occurrence already
 * shows, the stream gives way to it and joins it as its gaps do.
 */
public final class RiverMap {
    /** Strength at a river's edge. */
    public static final double EDGE = 0.3;
    /** Occurrence (percent) below which a pixel is no river, and from which it is wholly one. */
    static final int NONE = 3, FULL = 15;
    /** Longest gap, in pixels, closed between strong pixels on a line; and between a line's facing ends. */
    static final int CLOSE = 3, JOIN = 36;
    /** Pixels walked back from a line's end to find which way it heads. */
    private static final int WALK = 10;
    /** Pixels in a line long enough to be the river rather than a glimpse of it, and glimpses crossed in one go. */
    static final int LONG = 6, HOPS = 8;
    /** Most water pixels round a line's end, in five by five, for a narrow river; and pixels per meander bend on a join. */
    static final int NARROW = 12, MEANDER = 9;
    /** Radius, in pixels, of the widest water left out as a lake or wide river (it fits a disc this wide). */
    static final int WIDE = 3;
    private static final int TILE = 256, MARGIN = 56, SPAN = TILE + 2 * MARGIN, CELL = 16;
    /**
     * V2 halo margin and window span ({@code 180 > 96 + 40 + 10 + 16 = 162}, leaving room for
     * {@link #MAX_CHAIN_REACH}, {@link #LOCAL_CONNECT_RADIUS}, {@link #WALK}, {@link #V2_EDGE},
     * and morphology/spline slack for chains heading toward the tile; assumes chains reaching the
     * tile do not detour far past their seed away from the tile).
     */
    static final int V2_MARGIN = 180, V2_SPAN = TILE + 2 * V2_MARGIN;
    /** Maximum Euclidean distance from a seed end a v2 hop chain may travel, guaranteeing both sides of a seam see the seed. */
    static final int MAX_CHAIN_REACH = 96;
    /** Half-width of the Chebyshev box around a candidate join's midpoint for strictly local connectivity checks in v2. */
    static final int LOCAL_CONNECT_RADIUS = 40;
    /** Border strip kept seed-free in v2 so artificial window-clipped river ends never initiate hop chains. */
    private static final int V2_EDGE = 16;
    private static final float SOLID = 0.5f;
    /** Pixels round a stream step's ends searched for the valley floor; extra pixels round a step its course may take. */
    static final int SNAP = 3, ROOM = 4;
    /** Cost, per metre above the lowest ground within {@value #FLOOR} pixels, of a stream's course leaving the valley floor. */
    static final double CLIMB = 30;
    static final int FLOOR = 3;
    /** Longest spur, in pixels, pruned off stream courses; and pixels round a narrow river's water a stream gives way within. */
    static final int SPUR = 3, BESIDE = 12;
    /** How far from wide water, in pixels, narrow water is that water's own rim rather than a river. */
    static final int RIM = WIDE;
    /** Strength of the smallest stream's line, enough that it stays unbroken where it runs aslant. */
    private static final float STREAM = 0.7f;
    /** Global-coordinate, order-invariant river gap joining; shares the {@link SurfaceWaterSource#DATASET_ID} disk cache. */
    public static final String V2_ID = SurfaceWaterSource.DATASET_ID + "+global-join-v2";
    /** Retain the original sampler for matched performance comparisons. */
    private static final boolean FAST_SAMPLE = !"false".equals(System.getProperty("earthplatform.rivers.fastSample"));

    private final SurfaceWaterSource source;
    private final Drainage drainage;
    private final int maxTiles;
    private final boolean globalJoin;
    private final Path cacheRoot;
    private final long cacheKeyHash;
    private static final int RIVER_CACHE_VERSION = 1;
    private static final double SQRT2 = Math.sqrt(2);
    private final LruMap<Long, Traced> memory = new LruMap<>(64);
    private final Map<Long, CompletableFuture<Traced>> inFlight = new ConcurrentHashMap<>();
    private final ThreadLocal<Last> recent = ThreadLocal.withInitial(Last::new);

    private static final class Last {
        private static final int SLOTS = 8;
        final Traced[] tiles = new Traced[SLOTS];
        int cursor;
    }

    /** One traced square: strength per pixel (0 to 255), cell maxima, optional drainage-backing bitset, whether occurrence was refused, and if it is asked for again, from when. */
    private record Traced(long key, byte[] strength, byte[] cells, long[] drained, boolean refused, boolean again, long until) {
        Traced(long key, byte[] strength, byte[] cells, long[] drained) {
            this(key, strength, cells, drained, false, false, 0);
        }

        /** Whether it was made without occurrence the server refused, and is to be made again. */
        boolean stale(SurfaceWaterSource source) { return again && source.now() - until >= 0; }

        Traced(long key, byte[] strength, byte[] cells) {
            this(key, strength, cells, null);
        }
    }

    public RiverMap(SurfaceWaterSource source, int maxTiles) {
        this(source, null, maxTiles, false, null, null);
    }

    /** @param drainage streams too narrow for the occurrence pixels, or null for the occurrence alone */
    public RiverMap(SurfaceWaterSource source, Drainage drainage, int maxTiles) {
        this(source, drainage, maxTiles, false, null, null);
    }

    /**
     * @param drainage   streams too narrow for the occurrence pixels, or null for the occurrence alone
     * @param globalJoin true for {@value #V2_ID} global-coordinate, order-invariant gap joining
     */
    public RiverMap(SurfaceWaterSource source, Drainage drainage, int maxTiles, boolean globalJoin) {
        this(source, drainage, maxTiles, globalJoin, null, null);
    }

    /**
     * @param cacheRoot optional processed-tile disk cache directory, or null for memory only
     * @param cacheKey  stable pipeline identity (e.g. join mode + drainage elevation pin)
     */
    public RiverMap(SurfaceWaterSource source, Drainage drainage, int maxTiles, boolean globalJoin, Path cacheRoot, String cacheKey) {
        this.source = Objects.requireNonNull(source);
        this.drainage = drainage;
        if (maxTiles < 4) throw new IllegalArgumentException("River map needs room for at least four squares");
        this.maxTiles = maxTiles;
        this.globalJoin = globalJoin;
        this.cacheRoot = cacheRoot;
        this.cacheKeyHash = cacheRoot == null ? 0L : ProcessedCache.hash64("river|" + RIVER_CACHE_VERSION
                + "|v2=" + globalJoin + "|drain=" + (drainage != null) + "|" + (cacheKey == null ? "" : cacheKey));
    }

    /** Whether this river map uses {@value #V2_ID} global-coordinate, order-invariant gap joining. */
    public boolean isGlobalJoin() {
        return globalJoin;
    }

    /** Whether a latitude and longitude lies within {@value #SNAP} pixels of a {@link Drainage} stream. */
    public boolean drained(double latitude, double longitude) {
        if (drainage == null) return false;
        double fx = (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE;
        double fy = (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE;
        if (!Double.isFinite(fx) || !Double.isFinite(fy)) return false;
        int row = (int) Math.floor(fy);
        if (row < 0 || row >= SurfaceWaterSource.DOWN) return false;
        int column = Math.floorMod((int) Math.floor(fx), SurfaceWaterSource.ACROSS);
        long[] bits = traced(column, row).drained;
        if (bits == null) return false;
        int k = (row % TILE) * TILE + column % TILE;
        return (bits[k >>> 6] >>> (k & 63) & 1L) != 0;
    }

    /** River strength, 0 to 1, at a latitude and longitude. */
    public double strength(double latitude, double longitude) {
        if (!FAST_SAMPLE) return strengthReference(latitude, longitude);
        double fx = (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5;
        double fy = (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5;
        // Only use scalar weights where floor-to-int leaves ordinary fractions. For
        // NaN, infinity, or saturated coordinates, retain the original evaluation path:
        // non-finite arithmetic can propagate NaN signs/payloads differently by CPU.
        if (!Double.isFinite(fx) || !Double.isFinite(fy)
                || fx < Integer.MIN_VALUE || fx > Integer.MAX_VALUE
                || fy < Integer.MIN_VALUE || fy > Integer.MAX_VALUE)
            return strengthReference(latitude, longitude);
        int ix = (int) Math.floor(fx), iy = (int) Math.floor(fy);
        double tx = fx - ix, ty = fy - iy, sx = 1 - tx, sy = 1 - ty;
        // Keep spline()'s arithmetic and the left-to-right row sums exactly: worlds must
        // not change merely because sampling no longer allocates two weight arrays.
        double wx0 = sx * sx * sx / 6, wx1 = (4 - 6 * tx * tx + 3 * tx * tx * tx) / 6;
        double wx2 = (4 - 6 * sx * sx + 3 * sx * sx * sx) / 6, wx3 = tx * tx * tx / 6;
        double wy0 = sy * sy * sy / 6, wy1 = (4 - 6 * ty * ty + 3 * ty * ty * ty) / 6;
        double wy2 = (4 - 6 * sy * sy + 3 * sy * sy * sy) / 6, wy3 = ty * ty * ty / 6;

        int x = ix - 1, y = iy - 1;
        // Most kernels lie within one traced tile: one lookup replaces sixteen. Do
        // not carry a kernel across a tile, longitude wrap, data edge, or int wrap.
        if (ix > Integer.MIN_VALUE && ix <= Integer.MAX_VALUE - 2 && y >= 0 && y <= SurfaceWaterSource.DOWN - 4) {
            int column = Math.floorMod(x, SurfaceWaterSource.ACROSS), lx = column % TILE, ly = y % TILE;
            if (lx <= TILE - 4 && ly <= TILE - 4) {
                byte[] values = traced(column, y).strength;
                int at = ly * TILE + lx;
                double sum = 0;
                for (int j = 0; j < 4; j++, at += TILE) {
                    double row = 0;
                    row += wx0 * (values[at] & 0xFF);
                    row += wx1 * (values[at + 1] & 0xFF);
                    row += wx2 * (values[at + 2] & 0xFF);
                    row += wx3 * (values[at + 3] & 0xFF);
                    sum += weight(j, wy0, wy1, wy2, wy3) * row;
                }
                return sum / 255.0;
            }
        }
        double sum = 0;
        for (int j = 0; j < 4; j++) {
            double row = 0;
            row += wx0 * pixel(ix - 1, iy - 1 + j);
            row += wx1 * pixel(ix, iy - 1 + j);
            row += wx2 * pixel(ix + 1, iy - 1 + j);
            row += wx3 * pixel(ix + 2, iy - 1 + j);
            sum += weight(j, wy0, wy1, wy2, wy3) * row;
        }
        return sum / 255.0;
    }

    /**
     * Whether {@link #strength} is under a level everywhere in a box of latitude and longitude: every pixel any
     * read in the box takes in (two each way round it) is under it, and a strength is a weighted mean of those.
     * False where it cannot tell cheaply.
     */
    public boolean weakerThan(double south, double north, double west, double east, double level) {
        double x0 = (west + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5, x1 = (east + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5;
        double y0 = (SurfaceWaterSource.NORTH - north) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5, y1 = (SurfaceWaterSource.NORTH - south) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5;
        if (!(x0 <= x1) || !(y0 <= y1) || x1 - x0 > 4096 || y1 - y0 > 4096 || Math.abs(x0) > 1e9 || Math.abs(y0) > 1e9) return false;
        // A whole byte under the level, with one to spare for rounding in the sums.
        int most = (int) Math.floor(level * 255) - 1;
        if (most < 0) return false;
        int rowStart = Math.max(0, (int) Math.floor(y0) - 1);
        int rowEnd = Math.min(SurfaceWaterSource.DOWN - 1, (int) Math.floor(y1) + 2);
        if (rowStart > rowEnd) return true;
        int colStart = (int) Math.floor(x0) - 1, colEnd = (int) Math.floor(x1) + 2;
        int cellsPerRow = TILE / CELL;
        for (int row = rowStart; row <= rowEnd; ) {
            int ly0 = row % TILE;
            int ly1 = Math.min(TILE - 1, ly0 + (rowEnd - row));
            int cy0 = ly0 / CELL, cy1 = ly1 / CELL;
            for (int col = colStart; col <= colEnd; ) {
                int wrapped = Math.floorMod(col, SurfaceWaterSource.ACROSS);
                int lx0 = wrapped % TILE;
                int run = Math.min(colEnd - col + 1, TILE - lx0);
                int lx1 = lx0 + run - 1;
                Traced traced = traced(wrapped, row);
                byte[] cells = traced.cells;
                byte[] strength = traced.strength;
                int cx0 = lx0 / CELL, cx1 = lx1 / CELL;
                for (int cy = cy0; cy <= cy1; cy++) {
                    int cellRow = cy * cellsPerRow;
                    int py0 = Math.max(ly0, cy * CELL), py1 = Math.min(ly1, cy * CELL + CELL - 1);
                    for (int cx = cx0; cx <= cx1; cx++) {
                        // Fast skip: if the 16x16 cell maximum is <= most, all 256 pixels inside it are <= most.
                        if ((cells[cellRow + cx] & 0xFF) <= most) continue;
                        int px0 = Math.max(lx0, cx * CELL), px1 = Math.min(lx1, cx * CELL + CELL - 1);
                        for (int py = py0; py <= py1; py++) {
                            int base = py * TILE;
                            for (int px = px0; px <= px1; px++) {
                                if ((strength[base + px] & 0xFF) > most) return false;
                            }
                        }
                    }
                }
                col += run;
            }
            row += (ly1 - ly0 + 1);
        }
        return true;
    }

    /** Original per-pixel sampler, also an exact-output oracle for the optimized path. */
    double strengthReference(double latitude, double longitude) {
        double fx = (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5;
        double fy = (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5;
        int ix = (int) Math.floor(fx), iy = (int) Math.floor(fy);
        double tx = fx - ix, ty = fy - iy;
        double[] wx = spline(tx), wy = spline(ty);
        double sum = 0;
        for (int j = 0; j < 4; j++) {
            double row = 0;
            for (int i = 0; i < 4; i++) row += wx[i] * pixel(ix - 1 + i, iy - 1 + j);
            sum += wy[j] * row;
        }
        return sum / 255.0;
    }

    private static double weight(int index, double w0, double w1, double w2, double w3) {
        return switch (index) { case 0 -> w0; case 1 -> w1; case 2 -> w2; default -> w3; };
    }

    /** How often, 0 to 100 percent, the surface water record saw water at a latitude and longitude. */
    public int occurrence(double latitude, double longitude) {
        return source.occurrence(latitude, longitude);
    }

    /** As {@link #occurrence}, but missing where the record was refused ({@link SurfaceWaterSource#certainOccurrence}). */
    public int certainOccurrence(double latitude, double longitude) {
        return source.certainOccurrence(latitude, longitude);
    }

    /** Tells how many files of the record the server refused have since been answered for. */
    public java.util.function.IntSupplier arrivalCounter() { return source.arrivalCounter(); }

    /** Asks again, in the background, for every refused file of the record whose wait is over. */
    public void askRefused() { source.askRefused(); }

    /**
     * The greatest strength, 0 to 1, of any pixel within about {@value #CELL} pixels (half a
     * kilometre) of a latitude and longitude: zero means no river near.
     */
    public double near(double latitude, double longitude) {
        if (!FAST_SAMPLE) return nearReference(latitude, longitude);
        double fx = (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE;
        double fy = (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE;
        if (!Double.isFinite(fx) || !Double.isFinite(fy)
                || fx < Integer.MIN_VALUE || fx > Integer.MAX_VALUE
                || fy < Integer.MIN_VALUE || fy > Integer.MAX_VALUE)
            return nearReference(latitude, longitude);
        int column = (int) Math.floor(fx), row = (int) Math.floor(fy);
        // Keep the original wrapping int arithmetic at extreme coordinates, and the
        // original edge behavior when any of the nine cells lies outside this tile.
        if (column < Integer.MIN_VALUE + CELL || column > Integer.MAX_VALUE - CELL
                || row < CELL || row >= SurfaceWaterSource.DOWN - CELL)
            return nearReference(latitude, longitude);
        int x = (Math.floorDiv(column, CELL) - 1) * CELL, y = (Math.floorDiv(row, CELL) - 1) * CELL;
        int wrapped = Math.floorMod(x, SurfaceWaterSource.ACROSS), lx = wrapped % TILE, ly = y % TILE;
        if (lx > TILE - 3 * CELL || ly > TILE - 3 * CELL)
            return nearReference(latitude, longitude);
        byte[] cells = traced(wrapped, y).cells;
        int at = (ly / CELL) * (TILE / CELL) + lx / CELL, most = 0;
        for (int j = 0; j < 3; j++, at += TILE / CELL)
            for (int i = 0; i < 3; i++) most = Math.max(most, cells[at + i] & 0xFF);
        return most / 255.0;
    }

    /** Original nine-lookup cell maximum, retained for seams, edge cases and comparisons. */
    double nearReference(double latitude, double longitude) {
        int column = (int) Math.floor((longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE);
        int row = (int) Math.floor((SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE);
        int cx = Math.floorDiv(column, CELL), cy = Math.floorDiv(row, CELL), most = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            int x = (cx + i) * CELL, y = (cy + j) * CELL;
            if (y < 0 || y >= SurfaceWaterSource.DOWN) continue;
            Traced traced = traced(x, y);
            int lx = Math.floorMod(x, SurfaceWaterSource.ACROSS) % TILE, ly = y % TILE;
            most = Math.max(most, traced.cells[(ly / CELL) * (TILE / CELL) + lx / CELL] & 0xFF);
        }
        return most / 255.0;
    }

    /** Traces every square an area needs, several at a time, so later reads never wait. */
    public void prefetch(double south, double west, double north, double east) {
        int r0 = (int) Math.floor((SurfaceWaterSource.NORTH - Math.min(SurfaceWaterSource.NORTH, north)) * SurfaceWaterSource.PIXELS_PER_DEGREE) / TILE;
        int r1 = (int) Math.floor((SurfaceWaterSource.NORTH - Math.max(SurfaceWaterSource.SOUTH, south)) * SurfaceWaterSource.PIXELS_PER_DEGREE) / TILE;
        int c0 = (int) Math.floor((west + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE) / TILE, c1 = (int) Math.floor((east + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE) / TILE;
        List<Runnable> loads = new ArrayList<>();
        // Start parallel drainage reads only on a traced-tile miss. A saved tile already
        // includes stream backing and must be usable offline without its source DEM.
        for (int r = Math.max(0, r0); r <= r1 && r * TILE < SurfaceWaterSource.DOWN; r++)
            for (int c = c0; c <= c1; c++) { int row = r * TILE, column = c * TILE; loads.add(() -> traced(column, row, true)); }
        RangeFiles.all(loads);
    }

    private static double[] spline(double t) {
        double s = 1 - t;
        return new double[]{s * s * s / 6, (4 - 6 * t * t + 3 * t * t * t) / 6, (4 - 6 * s * s + 3 * s * s * s) / 6, t * t * t / 6};
    }

    private int pixel(int column, int row) {
        if (row < 0 || row >= SurfaceWaterSource.DOWN) return 0;
        Traced traced = traced(column, row);
        return traced.strength[(row % TILE) * TILE + Math.floorMod(column, SurfaceWaterSource.ACROSS) % TILE] & 0xFF;
    }

    private Traced traced(int column, int row) {
        return traced(column, row, false);
    }

    private Traced traced(int column, int row, boolean prefetch) {
        column = Math.floorMod(column, SurfaceWaterSource.ACROSS);
        long key = (long) (row / TILE) << 32 | column / TILE;
        Last cached = recent.get();
        int c = cached.cursor;
        Traced hit = cached.tiles[c];
        if (hit != null && hit.key == key && !hit.stale(source)) return hit;
        for (int i = 0; i < Last.SLOTS; i++) {
            Traced t = cached.tiles[i];
            if (t != null && t.key == key && !t.stale(source)) {
                cached.cursor = i;
                return t;
            }
        }
        Traced traced;
        synchronized (memory) { traced = memory.get(key); }
        if (traced == null || traced.stale(source)) {
            CompletableFuture<Traced> mine = new CompletableFuture<>(), shared = inFlight.putIfAbsent(key, mine);
            if (shared == null) {
                try {
                    int tx = column / TILE, ty = row / TILE;
                    Traced made = readTracedCache(key, tx, ty);
                    if (made == null) {
                        var inputs = new GlobalElevation.Inputs();
                        made = trace(key, tx * TILE, ty * TILE, prefetch, inputs);
                        if (inputs.clean && !made.refused) writeTracedCache(tx, ty, made);
                    }
                    synchronized (memory) {
                        memory.putAndTrim(key, made, maxTiles);
                    }
                    mine.complete(made);
                } catch (Throwable failure) {
                    mine.completeExceptionally(failure);
                    throw failure;
                } finally {
                    inFlight.remove(key, mine);
                }
                shared = mine;
            }
            traced = DataWaits.join(shared);
        }
        int next = (c + 1) & (Last.SLOTS - 1);
        cached.tiles[next] = traced;
        cached.cursor = next;
        return traced;
    }

    private Traced readTracedCache(long key, int tx, int ty) {
        if (cacheRoot == null) return null;
        int pixels = TILE * TILE, drainedWords = pixels / 64;
        Path path = cacheRoot.resolve(ty + "/" + tx + ".river");
        byte[] payload = ProcessedCache.readVariable(path, ProcessedCache.MAGIC_RIVER, RIVER_CACHE_VERSION,
                cacheKeyHash, globalJoin ? 2 : 1, tx, ty, 1 + pixels + drainedWords * 8);
        if (payload == null || payload.length < 1 + pixels) return null;
        boolean hasDrained = payload[0] != 0;
        int expected = 1 + pixels + (hasDrained ? drainedWords * 8 : 0);
        if (payload.length != expected) return null;
        if (!hasDrained && Arrays.equals(payload, 1, payload.length, DRY_PIXELS, 0, pixels))
            return new Traced(key, DRY_PIXELS, DRY_CELLS);
        byte[] strength = new byte[pixels];
        System.arraycopy(payload, 1, strength, 0, pixels);
        byte[] cells = new byte[(TILE / CELL) * (TILE / CELL)];
        int cellsPerRow = TILE / CELL;
        for (int j = 0; j < TILE; j++) {
            int rowBase = j * TILE, cellRow = (j / CELL) * cellsPerRow;
            for (int i = 0; i < TILE; i++) {
                int v = strength[rowBase + i] & 0xFF;
                int cell = cellRow + i / CELL;
                if (v > (cells[cell] & 0xFF)) cells[cell] = (byte) v;
            }
        }
        long[] drainedBits = null;
        if (hasDrained) {
            drainedBits = new long[drainedWords];
            ByteBuffer in = ByteBuffer.wrap(payload, 1 + pixels, drainedWords * 8).order(ByteOrder.BIG_ENDIAN);
            for (int i = 0; i < drainedWords; i++) drainedBits[i] = in.getLong();
        }
        return new Traced(key, strength, cells, drainedBits);
    }

    private static final class DryCache {
        static final ProcessedCache.ZeroTemplate TEMPLATE =
                new ProcessedCache.ZeroTemplate(ProcessedCache.MAGIC_RIVER, RIVER_CACHE_VERSION, 1 + TILE * TILE);
    }

    private void writeTracedCache(int tx, int ty, Traced traced) {
        if (cacheRoot == null) return;
        int pixels = TILE * TILE, drainedWords = pixels / 64;
        boolean hasDrained = traced.drained != null;
        Path path = cacheRoot.resolve(ty + "/" + tx + ".river");
        if (!hasDrained && traced.strength == DRY_PIXELS) {
            DiskCache.save(path, DryCache.TEMPLATE.entry(cacheKeyHash, globalJoin ? 2 : 1, tx, ty), "river");
            return;
        }
        byte[] payload = new byte[1 + pixels + (hasDrained ? drainedWords * 8 : 0)];
        payload[0] = (byte) (hasDrained ? 1 : 0);
        System.arraycopy(traced.strength, 0, payload, 1, pixels);
        if (hasDrained) {
            ByteBuffer out = ByteBuffer.wrap(payload, 1 + pixels, drainedWords * 8).order(ByteOrder.BIG_ENDIAN);
            for (long w : traced.drained) out.putLong(w);
        }
        byte[] encoded = ProcessedCache.encode(ProcessedCache.MAGIC_RIVER, RIVER_CACHE_VERSION,
                cacheKeyHash, globalJoin ? 2 : 1, tx, ty, payload, payload.length);
        DiskCache.save(path, encoded, "river");
    }

    // Tracing -------------------------------------------------------------------------------------

    /** Steps along eight directions, for closing gaps on lines. */
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {1, 1}, {1, -1}, {2, 1}, {1, 2}, {2, -1}, {1, -2}};
    /** Steps along each of {@link #DIRECTIONS} that span a gap of {@value #CLOSE} pixels. */
    private static final int[] CLOSE_STEPS = java.util.Arrays.stream(DIRECTIONS).mapToInt(d -> Math.max(1, (int) Math.round(CLOSE / Math.hypot(d[0], d[1])))).toArray();

    // Traced arrays are read-only once published.
    private static final byte[] DRY_PIXELS = new byte[TILE * TILE], DRY_CELLS = new byte[(TILE / CELL) * (TILE / CELL)];

    private int margin() { return globalJoin ? V2_MARGIN : MARGIN; }
    private int span() { return TILE + 2 * margin(); }

    private Traced trace(long key, int x0, int y0, boolean prefetch, GlobalElevation.Inputs inputs) {
        int margin = margin(), span = span();
        int originX = x0 - margin, originY = y0 - margin;
        // The streams are worked out while the occurrence pixels are read, which may wait on downloads.
        java.util.concurrent.FutureTask<float[]> streams = drainage == null ? null : new java.util.concurrent.FutureTask<>(() -> streams(originX, originY, span, prefetch, inputs));
        if (streams != null) Thread.ofVirtual().start(MemoryPressure.wrapChild(streams));
        int[] occurrence;
        float[] streamValues;
        SurfaceWaterSource.Refused refused = new SurfaceWaterSource.Refused();
        try {
            occurrence = source.riverWindow(originX, originY, span, NONE, refused);
            streamValues = streams == null ? null : finished(streams);
        } finally {
            if (streams != null) streams.cancel(true);
        }
        if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while tracing rivers");
        // Both sources must agree. A narrow stream may be invisible in the satellite data.
        // As long as the refusal itself is believed, so that squares side by side are made again together.
        boolean again = refused.any && source.asksAgain();
        if (occurrence == null && streamValues == null) return new Traced(key, DRY_PIXELS, DRY_CELLS, null, refused.any, again, refused.until);
        float[] strength = trace(occurrence, streamValues, span, originX, originY, globalJoin);
        byte[] out = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
        for (int j = 0; j < TILE; j++) for (int i = 0; i < TILE; i++) {
            int value = Math.round(Math.min(1, strength[(j + margin) * span + i + margin]) * 255);
            out[j * TILE + i] = (byte) value;
            int cell = (j / CELL) * (TILE / CELL) + i / CELL;
            if (value > (cells[cell] & 0xFF)) cells[cell] = (byte) value;
        }
        long[] drainedBits = packDrained(streamValues, span, margin);
        if (drainedBits == null && Arrays.equals(cells, DRY_CELLS)) return new Traced(key, DRY_PIXELS, DRY_CELLS, null, refused.any, again, refused.until);
        return new Traced(key, out, cells, drainedBits, refused.any, again, refused.until);
    }

    /** Packs drainage stream presence (dilated by {@value #SNAP} pixels) into the interior tile bitset, or null when dry. */
    private static long[] packDrained(float[] streamValues, int span, int margin) {
        if (streamValues == null) return null;
        boolean any = false;
        boolean[] raw = new boolean[span * span];
        for (int k = 0; k < raw.length; k++) {
            if (streamValues[k] > 0) { raw[k] = true; any = true; }
        }
        if (!any) return null;
        boolean[] backed = grow(raw, span, SNAP);
        long[] bits = null;
        for (int j = 0; j < TILE; j++) for (int i = 0; i < TILE; i++) {
            if (!backed[(j + margin) * span + i + margin]) continue;
            if (bits == null) bits = new long[TILE * TILE / 64];
            int k = j * TILE + i;
            bits[k >>> 6] |= 1L << (k & 63);
        }
        return bits;
    }

    private static float[] finished(java.util.concurrent.FutureTask<float[]> task) {
        try {
            return DataWaits.get(task);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while tracing streams");
        } catch (java.util.concurrent.ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failed.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(failed.getCause());
        }
    }

    /** Strength, 0 to 1, per pixel of a square {@code span} pixels across from its occurrence pixels (legacy v1). */
    static float[] trace(int[] occurrence, int span) {
        return trace(occurrence, null, span, 0, 0, false);
    }

    /** As {@link #trace(int[], int)}, with streams' strength per pixel laid in where no narrow river shows beside them (legacy v1). */
    static float[] trace(int[] occurrence, float[] streams, int span) {
        return trace(occurrence, streams, span, 0, 0, false);
    }

    /** Strength per pixel using either legacy window-local joining or global-coordinate order-invariant joining. */
    static float[] trace(int[] occurrence, float[] streams, int span, int originX, int originY, boolean globalJoin) {
        int n = span * span;
        // With no satellite signal there is nothing to close and no nearby rivers to mask streams.
        if (occurrence == null) {
            float[] f = streams == null ? new float[n] : streams.clone();
            boolean[] solid = new boolean[n];
            for (int k = 0; k < n; k++) solid[k] = f[k] >= SOLID;
            return finishTrace(f, solid, span, originX, originY, globalJoin);
        }
        float[] v = new float[n];
        for (int k = 0; k < n; k++) v[k] = Math.max(0, Math.min(1, (occurrence[k] - NONE) / (float) (FULL - NONE)));
        float[] f = close(v, span);
        boolean[] solid = new boolean[n];
        for (int k = 0; k < n; k++) solid[k] = f[k] >= SOLID;
        if (streams != null) {
            boolean[] wide = open(solid, span, WIDE), narrow = new boolean[n];
            for (int k = 0; k < n; k++) narrow[k] = solid[k] && !wide[k];
            // The ragged rim of wide water, left over round the discs that fit in it, is no narrow river that
            // shows a stream's course: beside a fjord or a lake it kept every stream from its last stretch to the
            // shore, and the stream stopped short of the water it runs into.
            if (globalJoin) {
                boolean[] shore = grow(wide, span, RIM);
                for (int k = 0; k < n; k++) narrow[k] &= !shore[k];
            }
            boolean[] beside = grow(narrow, span, BESIDE);
            for (int k = 0; k < n; k++) if (streams[k] > 0 && !beside[k]) {
                f[k] = Math.max(f[k], streams[k]);
                solid[k] |= streams[k] >= SOLID;
            }
        }
        return finishTrace(f, solid, span, originX, originY, globalJoin);
    }

    private static float[] finishTrace(float[] f, boolean[] solid, int span, int originX, int originY, boolean globalJoin) {
        join(f, solid, span, originX, originY, globalJoin);
        // Leave out wide water: pixels inside a disc of the given radius that fits wholly in water, and the disc.
        boolean[] wide = open(solid, span, WIDE);
        for (int k = 0; k < f.length; k++) if (wide[k]) f[k] = 0;
        return f;
    }

    /**
     * Drainage's streams over a square of pixels from a corner: each step from the lowest point
     * near one end to the lowest near the other along the cheapest course, where leaving the
     * valley floor costs {@value #CLIMB} a metre, with spurs off the courses pruned. Strength per
     * pixel, rising from {@link #STREAM} for the smallest stream to full for a river.
     */
    private float[] streams(int column, int row, int span, boolean prefetch, GlobalElevation.Inputs inputs) {
        if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while tracing streams");
        int n = span * span;
        record Link(int ax, int ay, int bx, int by, float strength) {}
        List<Link> links = new ArrayList<>();
        double north = SurfaceWaterSource.NORTH - (double) row / SurfaceWaterSource.PIXELS_PER_DEGREE;
        double south = SurfaceWaterSource.NORTH - (double) (row + span) / SurfaceWaterSource.PIXELS_PER_DEGREE;
        double west = (double) column / SurfaceWaterSource.PIXELS_PER_DEGREE - 180, east = (double) (column + span) / SurfaceWaterSource.PIXELS_PER_DEGREE - 180;
        if (prefetch) drainage.prefetch(south, west, north, east);
        drainage.links(south, west, north, east, inputs, (latitude, longitude, toLatitude, toLongitude, area) -> {
            if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while tracing streams");
            int ax = (int) Math.floor((longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE) - column;
            int ay = (int) Math.floor((SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE) - row;
            int bx = (int) Math.floor((toLongitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE) - column;
            int by = (int) Math.floor((SurfaceWaterSource.NORTH - toLatitude) * SurfaceWaterSource.PIXELS_PER_DEGREE) - row;
            if (ax < 0 || ay < 0 || bx < 0 || by < 0 || ax >= span || ay >= span || bx >= span || by >= span) return;
            double share = Math.log(Math.max(1, area / Drainage.STREAM_AREA)) / Math.log(Drainage.RIVER_AREA / Drainage.STREAM_AREA);
            float strength = (float) (STREAM + (1 - STREAM) * Math.min(1, share));
            links.add(new Link(ax, ay, bx, by, strength));
        });
        if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while tracing streams");
        if (links.isEmpty()) return null;

        // Snap moves endpoints by SNAP, the path can venture ROOM beyond those, and each
        // step inspects FLOOR more pixels. Nothing outside this union can affect a route.
        BitSet wanted = new BitSet(n);
        int pad = SNAP + ROOM + FLOOR;
        for (Link link : links) {
            int left = Math.max(0, Math.min(link.ax, link.bx) - pad);
            int right = Math.min(span, Math.max(link.ax, link.bx) + pad + 1);
            int bottom = Math.min(span, Math.max(link.ay, link.by) + pad + 1);
            for (int y = Math.max(0, Math.min(link.ay, link.by) - pad); y < bottom; y++) {
                wanted.set(y * span + left, y * span + right);
            }
        }
        double[] latitudes = new double[span], longitudes = new double[span];
        for (int j = 0; j < span; j++) latitudes[j] = SurfaceWaterSource.NORTH - (row + j + 0.5) / SurfaceWaterSource.PIXELS_PER_DEGREE;
        for (int i = 0; i < span; i++) longitudes[i] = (column + i + 0.5) / SurfaceWaterSource.PIXELS_PER_DEGREE - 180;
        float[] height = new float[n], streams = new float[n];
        drainage.metres(latitudes, longitudes, height, wanted, inputs);
        CourseWork work = new CourseWork(n);
        for (Link link : links) {
            course(height, work, streams, span,
                    snap(height, span, link.ax, link.ay), snap(height, span, link.bx, link.by), link.strength);
        }
        boolean[] on = new boolean[n];
        for (int k = 0; k < n; k++) on[k] = streams[k] > 0;
        prune(on, span, SPUR);
        boolean any = false;
        for (int k = 0; k < n; k++) {
            if (!on[k]) streams[k] = 0;
            else any = true;
        }
        return any ? streams : null;
    }

    /** The lowest pixel within {@value #SNAP} pixels of one, as its index. */
    private static int snap(float[] height, int span, int x, int y) {
        int best = -1;
        for (int j = Math.max(0, y - SNAP); j <= Math.min(span - 1, y + SNAP); j++)
            for (int i = Math.max(0, x - SNAP); i <= Math.min(span - 1, x + SNAP); i++)
                if (best < 0 || height[j * span + i] < height[best]) best = j * span + i;
        return best;
    }

    /** One trace owns its workspace. The floor is queried only at pixels reached during search. */
    private static final class CourseWork {
        final float[] floor;
        final BitSet known;
        double[] cost, heapDist;
        int[] previous, heapIdx;

        CourseWork(int n) {
            floor = new float[n];
            known = new BitSet(n);
        }

        void reset(int n) {
            if (cost == null || cost.length < n) {
                int size = Math.max(256, n + n / 2);
                cost = new double[size];
                previous = new int[size];
                heapDist = new double[size];
                heapIdx = new int[size];
            }
            Arrays.fill(cost, 0, n, Double.MAX_VALUE);
        }

        float lowest(float[] height, int k, int span) {
            if (!known.get(k)) {
                int x = k % span, y = k / span;
                int left = Math.max(0, x - FLOOR), right = Math.min(span - 1, x + FLOOR);
                float low = Float.MAX_VALUE;
                for (int j = Math.max(0, y - FLOOR); j <= Math.min(span - 1, y + FLOOR); j++)
                    for (int i = left; i <= right; i++) low = Math.min(low, height[j * span + i]);
                floor[k] = low;
                known.set(k);
            }
            return floor[k];
        }
    }

    /** Lays the cheapest course from one pixel to another, within {@value #ROOM} pixels of the box round them, at a strength. */
    private static void course(float[] height, CourseWork work, float[] out, int span, int from, int to, float strength) {
        int fx = from % span, fy = from / span, tx = to % span, ty = to / span;
        int x0 = Math.max(0, Math.min(fx, tx) - ROOM), y0 = Math.max(0, Math.min(fy, ty) - ROOM);
        int x1 = Math.min(span - 1, Math.max(fx, tx) + ROOM), y1 = Math.min(span - 1, Math.max(fy, ty) + ROOM);
        int w = x1 - x0 + 1, h = y1 - y0 + 1, n = w * h;
        work.reset(n);
        double[] cost = work.cost, heapDist = work.heapDist;
        int[] previous = work.previous, heapIdx = work.heapIdx;
        int start = (fy - y0) * w + fx - x0, goal = (ty - y0) * w + tx - x0;
        cost[start] = 0;
        previous[start] = -1;
        heapDist[0] = 0;
        heapIdx[0] = start;
        int heapSize = 1;
        int visited = 0;
        while (heapSize > 0) {
            if ((visited++ & 1023) == 0 && Thread.currentThread().isInterrupted()) {
                throw new MissingTerrainException("Interrupted while tracing stream course");
            }
            double topDist = heapDist[0];
            int at = heapIdx[0];
            // Pop min
            int lastPos = --heapSize;
            if (lastPos > 0) {
                double ld = heapDist[lastPos];
                int li = heapIdx[lastPos];
                int pos = 0;
                while (true) {
                    int child = (pos << 1) + 1;
                    if (child >= heapSize) break;
                    int right = child + 1;
                    if (right < heapSize && heapLess(heapDist[right], heapIdx[right], heapDist[child], heapIdx[child])) child = right;
                    if (!heapLess(heapDist[child], heapIdx[child], ld, li)) break;
                    heapDist[pos] = heapDist[child];
                    heapIdx[pos] = heapIdx[child];
                    pos = child;
                }
                heapDist[pos] = ld;
                heapIdx[pos] = li;
            }
            if (topDist > cost[at]) continue;
            if (at == goal) break;
            int x = at % w, y = at / w;
            for (int d = 0; d < 8; d++) {
                int nx = x + NX[d], ny = y + NY[d];
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int next = ny * w + nx, k = (ny + y0) * span + nx + x0;
                double step = (1 + CLIMB * (height[k] - work.lowest(height, k, span))) * ((d & 1) == 1 ? SQRT2 : 1);
                double nextCost = cost[at] + step;
                if (nextCost < cost[next]) {
                    cost[next] = nextCost;
                    previous[next] = at;
                    if (heapSize == heapDist.length) {
                        int grown = heapDist.length << 1;
                        heapDist = work.heapDist = Arrays.copyOf(heapDist, grown);
                        heapIdx = work.heapIdx = Arrays.copyOf(heapIdx, grown);
                    }
                    int pos = heapSize++;
                    while (pos > 0) {
                        int parent = (pos - 1) >>> 1;
                        if (!heapLess(nextCost, next, heapDist[parent], heapIdx[parent])) break;
                        heapDist[pos] = heapDist[parent];
                        heapIdx[pos] = heapIdx[parent];
                        pos = parent;
                    }
                    heapDist[pos] = nextCost;
                    heapIdx[pos] = next;
                }
            }
        }
        if (cost[goal] == Double.MAX_VALUE) throw new MissingTerrainException("No finite stream course");
        for (int at = goal; at >= 0; at = at == start ? -1 : previous[at]) {
            int k = (at / w + y0) * span + at % w + x0;
            out[k] = Math.max(out[k], strength);
        }
    }

    private static boolean heapLess(double d1, int i1, double d2, int i2) {
        return d1 != d2 ? Double.compare(d1, d2) < 0 : i1 < i2;
    }

    /** Pixels raised to most of the weaker of the strongest pixels within a gap on either side of them along a line. */
    static float[] close(float[] v, int span) {
        float[] f = v.clone();
        int wet = 0;
        for (float value : v) if (value > 0) wet++;
        if (wet == 0) return f;
        // In open water most centres are already saturated. Work outwards from the
        // few weak centres instead of enumerating every pair in the lake.
        if (wet > v.length / 4) {
            for (int k = 0; k < v.length; k++) {
                if (v[k] >= 0.8f) continue;
                int x = k % span, y = k / span;
                float best = 0;
                for (int i = 0; i < DIRECTIONS.length && best < 1; i++) {
                    int dx = DIRECTIONS[i][0], dy = DIRECTIONS[i][1];
                    float ahead = 0, behind = 0;
                    for (int step = 1; step <= CLOSE_STEPS[i]; step++) {
                        ahead = Math.max(ahead, at(v, span, x + dx * step, y + dy * step));
                        behind = Math.max(behind, at(v, span, x - dx * step, y - dy * step));
                    }
                    best = Math.max(best, Math.min(ahead, behind));
                }
                f[k] = Math.max(v[k], best * 0.8f);
            }
            return f;
        }
        // Enumerate wet endpoint pairs instead of growing and scanning an entire mask.
        // max over pairs of min(a,b) = min(max on one side, max on the other).
        // Read only v: a freshly raised pixel never becomes an endpoint in this pass.
        for (int k = 0; k < v.length; k++) {
            if (v[k] <= 0) continue;
            int x = k % span, y = k / span;
            for (int i = 0; i < DIRECTIONS.length; i++) {
                int dx = DIRECTIONS[i][0], dy = DIRECTIONS[i][1], stride = dy * span + dx;
                int steps = CLOSE_STEPS[i];
                for (int d = 2; d <= 2 * steps; d++) {
                    if (x + dx * d >= span || y + dy * d < 0 || y + dy * d >= span) break;
                    float other = v[k + d * stride];
                    if (other <= 0) continue;
                    float raised = Math.min(v[k], other) * 0.8f;
                    for (int m = Math.max(1, d - steps); m <= Math.min(steps, d - 1); m++) {
                        int at = k + m * stride;
                        f[at] = Math.max(f[at], raised);
                    }
                }
            }
        }
        return f;
    }

    /** A line's loose end: where it is, which way it heads, how wide the line is there, and its line. */
    private record End(int x, int y, double dx, double dy, double width, int line) {}

    /**
     * Carries each line on across the gaps in it. From each end of a line at least
     * {@value #LONG} pixels long, the river heads on to the nearest piece of another line ahead of
     * it, within {@value #JOIN} pixels and a cone that narrows with distance, along a smooth curve.
     * A piece that small is only a glimpse of the river under the trees, so it goes on from that
     * piece's far side, up to {@value #HOPS} times, until it meets a longer line, as the rest of
     * the river or the river a stream runs into. Lines already joined are not joined again.
     */
    static void join(float[] f, boolean[] solid, int span) {
        join(f, solid, span, 0, 0, false);
    }

    static void join(float[] f, boolean[] solid, int span, int originX, int originY, boolean globalJoin) {
        join(f, solid, span, originX, originY, globalJoin, false);
    }

    /** Test helper verifying v2 global join is invariant to reversed end and candidate enumeration order. */
    static float[] traceGlobalReversed(int[] occurrence, int span, int originX, int originY) {
        int n = span * span;
        float[] v = new float[n];
        for (int k = 0; k < n; k++) v[k] = Math.max(0, Math.min(1, (occurrence[k] - NONE) / (float) (FULL - NONE)));
        float[] f = close(v, span);
        boolean[] solid = new boolean[n];
        for (int k = 0; k < n; k++) solid[k] = f[k] >= SOLID;
        join(f, solid, span, originX, originY, true, true);
        boolean[] wide = open(solid, span, WIDE);
        for (int k = 0; k < n; k++) if (wide[k]) f[k] = 0;
        return f;
    }

    private static void join(float[] f, boolean[] solid, int span, int originX, int originY, boolean globalJoin, boolean reverseOrder) {
        boolean[] skeleton = thin(solid, span);
        if (globalJoin) {
            joinGlobal(f, solid, skeleton, span, originX, originY, reverseOrder);
            return;
        }
        int[] line = label(skeleton, span);
        int lines = 0;
        for (int l : line) lines = Math.max(lines, l);
        int[] size = new int[lines + 1], root = new int[lines + 1];
        for (int l : line) size[l]++;
        for (int l = 0; l <= lines; l++) root[l] = l;
        List<End> ends = new ArrayList<>();
        BitSet seenBits = new BitSet(span * span);
        int[] seenList = new int[WALK * 8 + 1];
        int[] cx = new int[8], cy = new int[8];
        for (int y = 4; y < span - 4; y++) for (int x = 4; x < span - 4; x++) {
            if (!skeleton[y * span + x] || size[line[y * span + x]] < LONG || !end(skeleton, span, x, y)) continue;
            // Walk back along the line, over the corners of its stair steps; a short spur off a junction is no end.
            int px = x, py = y, steps = 0, seenCount = 0;
            int startIdx = y * span + x;
            seenBits.set(startIdx);
            seenList[seenCount++] = startIdx;
            while (steps < WALK) {
                int bx = -1, by = -1, count = 0;
                for (int d = 0; d < 8; d++) {
                    int qx = px + NX[d], qy = py + NY[d];
                    if (!at(skeleton, span, qx, qy) || seenBits.get(qy * span + qx)) continue;
                    cx[count] = qx; cy[count++] = qy;
                }
                boolean together = count > 0;
                for (int i = 0; i < count; i++) for (int j = i + 1; j < count; j++)
                    together &= Math.abs(cx[i] - cx[j]) <= 1 && Math.abs(cy[i] - cy[j]) <= 1;
                if (!together) break;
                double far = -1;
                for (int i = 0; i < count; i++) {
                    int idx = cy[i] * span + cx[i];
                    if (!seenBits.get(idx)) { seenBits.set(idx); seenList[seenCount++] = idx; }
                    double d = Math.hypot(cx[i] - x, cy[i] - y);
                    if (d > far) { far = d; bx = cx[i]; by = cy[i]; }
                }
                px = bx; py = by; steps++;
            }
            for (int i = 0; i < seenCount; i++) seenBits.clear(seenList[i]);
            if (steps < 3) continue;
            double dx = x - px, dy = y - py, length = Math.hypot(dx, dy);
            if (length == 0) continue;
            // Only a narrow river goes on: a pond or lake's outline is no river heading anywhere.
            int wet = wet(solid, span, x, y);
            if (wet > NARROW) continue;
            ends.add(new End(x, y, dx / length, dy / length, Math.max(1, wet / 5.0), line[y * span + x]));
        }
        // Each row's line pixels, by column, for the search ahead of each end.
        int[] rowStart = new int[span + 1], columns;
        for (int k = 0; k < line.length; k++) if (line[k] != 0) rowStart[k / span + 1]++;
        for (int y = 0; y < span; y++) rowStart[y + 1] += rowStart[y];
        columns = new int[rowStart[span]];
        for (int k = 0, at = 0; k < line.length; k++) if (line[k] != 0) columns[at++] = k % span;
        for (End start : ends) {
            End at = start;
            for (int hop = 0; hop < HOPS; hop++) {
                int own = find(root, at.line);
                // The nearest piece of another line ahead; the longer the gap, the straighter ahead it must lie.
                int tx = -1, ty = -1;
                double best = Double.MAX_VALUE;
                for (int y = Math.max(0, at.y - JOIN); y <= Math.min(span - 1, at.y + JOIN); y++)
                    for (int c = first(columns, rowStart[y], rowStart[y + 1], at.x - JOIN); c < rowStart[y + 1] && columns[c] <= at.x + JOIN; c++) {
                        int x = columns[c], l = line[y * span + x];
                        double gx = x - at.x, gy = y - at.y, squared = gx * gx + gy * gy;
                        if (squared > JOIN * JOIN || squared < 1 || find(root, l) == own) continue;
                        double d = Math.hypot(gx, gy), ahead = (at.dx * gx + at.dy * gy) / d;
                        if (ahead < 0.5 + 0.4 * d / JOIN) continue;
                        double score = d * (2 - ahead);
                        if (score < best && wet(solid, span, x, y) <= NARROW) { best = score; tx = x; ty = y; }
                    }
                if (tx < 0) break;
                int target = line[ty * span + tx];
                double gx = tx - at.x, gy = ty - at.y, d = Math.hypot(gx, gy);
                double hx = at.dx + gx / d, hy = at.dy + gy / d, h = Math.hypot(hx, hy);
                hx /= h; hy /= h;
                paint(f, span, at.x, at.y, at.dx * d, at.dy * d, tx, ty, hx * d, hy * d, start.width, (at.x * 31 + at.y * 17) % 7);
                root[find(root, target)] = own;
                if (size[target] >= LONG) break;
                // Go on from the glimpse's far side.
                int fx = tx, fy = ty;
                double furthest = Double.NEGATIVE_INFINITY;
                for (int y = Math.max(0, ty - LONG); y <= Math.min(span - 1, ty + LONG); y++)
                    for (int x = Math.max(0, tx - LONG); x <= Math.min(span - 1, tx + LONG); x++) {
                        if (line[y * span + x] != target) continue;
                        double along = (x - tx) * hx + (y - ty) * hy;
                        if (along > furthest) { furthest = along; fx = x; fy = y; }
                    }
                at = new End(fx, fy, hx, hy, start.width, target);
            }
        }
    }

    private record HopEnd(int x, int y, double dx, double dy, double width, int hop, int seedX, int seedY) {}

    private record Candidate(HopEnd at, int tx, int ty, double score,
                             int firstX, int firstY, int secondX, int secondY,
                             int atGlobalX, int atGlobalY, int targetGlobalX, int targetGlobalY,
                             int seedGlobalX, int seedGlobalY) {}

    private static int compareGlobalPoint(int ax, int ay, int bx, int by) {
        int cmp = Integer.compare(ax, bx);
        return cmp != 0 ? cmp : Integer.compare(ay, by);
    }

    private static int compareCandidateKeys(double scoreA, int firstXA, int firstYA, int secondXA, int secondYA,
                                            int hopA, int atGXA, int atGYA, int targetGXA, int targetGYA, int seedGXA, int seedGYA,
                                            double scoreB, int firstXB, int firstYB, int secondXB, int secondYB,
                                            int hopB, int atGXB, int atGYB, int targetGXB, int targetGYB, int seedGXB, int seedGYB) {
        int cmp = Double.compare(scoreA, scoreB);
        if (cmp != 0) return cmp;
        cmp = compareGlobalPoint(firstXA, firstYA, firstXB, firstYB);
        if (cmp != 0) return cmp;
        cmp = compareGlobalPoint(secondXA, secondYA, secondXB, secondYB);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(hopA, hopB);
        if (cmp != 0) return cmp;
        cmp = compareGlobalPoint(atGXA, atGYA, atGXB, atGYB);
        if (cmp != 0) return cmp;
        cmp = compareGlobalPoint(targetGXA, targetGYA, targetGXB, targetGYB);
        if (cmp != 0) return cmp;
        return compareGlobalPoint(seedGXA, seedGYA, seedGXB, seedGYB);
    }

    private static int globalX(int originX, int localX) {
        return Math.floorMod(originX + localX, SurfaceWaterSource.ACROSS);
    }

    /**
     * Collects up to {@code limit} pixels of the 8-connected skeleton component containing {@code (sx, sy)}.
     * Strictly local (visits at most {@code limit} pixels within Chebyshev distance {@code < limit}).
     */
    private static int collectComponentUpTo(boolean[] skeleton, int span, int sx, int sy, int limit, int[] out) {
        int start = sy * span + sx;
        if (!skeleton[start]) return 0;
        out[0] = start;
        int head = 0, count = 1;
        while (head < count && count < limit) {
            int k = out[head++], x = k % span, y = k / span;
            for (int d = 0; d < 8 && count < limit; d++) {
                int qx = x + NX[d], qy = y + NY[d];
                if (!at(skeleton, span, qx, qy)) continue;
                int q = qy * span + qx;
                boolean seen = false;
                for (int i = 0; i < count; i++) {
                    if (out[i] == q) { seen = true; break; }
                }
                if (!seen) out[count++] = q;
            }
        }
        return count;
    }

    private static boolean containsPixel(int[] pixels, int count, int pixel) {
        for (int i = 0; i < count; i++) {
            if (pixels[i] == pixel) return true;
        }
        return false;
    }

    /**
     * Whether {@code (ax, ay)} and {@code (bx, by)} are 8-connected on the immutable {@code skeleton}
     * within a strictly local Chebyshev box of radius {@value #LOCAL_CONNECT_RADIUS} centred on their midpoint.
     */
    private static boolean locallyConnected(byte[] edges, boolean[] skeleton, int span, int ax, int ay, int bx, int by,
                                            int[] stampGrid, int[] queue, int[] stampRef) {
        if (ax == bx && ay == by) return true;
        int mx = (ax + bx) >> 1, my = (ay + by) >> 1;
        int boxX0 = mx - LOCAL_CONNECT_RADIUS, boxY0 = my - LOCAL_CONNECT_RADIUS;
        int minX = Math.max(0, boxX0), maxX = Math.min(span - 1, mx + LOCAL_CONNECT_RADIUS);
        int minY = Math.max(0, boxY0), maxY = Math.min(span - 1, my + LOCAL_CONNECT_RADIUS);
        if (ax < minX || ax > maxX || ay < minY || ay > maxY || bx < minX || bx > maxX || by < minY || by > maxY) {
            return false;
        }
        int stamp = ++stampRef[0];
        if (stamp == Integer.MAX_VALUE) {
            java.util.Arrays.fill(stampGrid, 0);
            stamp = stampRef[0] = 1;
        }
        int side = 2 * LOCAL_CONNECT_RADIUS + 1;
        int startLocal = (ay - boxY0) * side + (ax - boxX0);
        int goalLocal = (by - boxY0) * side + (bx - boxX0);
        stampGrid[startLocal] = stamp;
        int head = 0, tail = 0;
        queue[tail++] = startLocal;
        while (head < tail) {
            int cur = queue[head++];
            int lx = cur % side, ly = cur / side;
            int x = boxX0 + lx, y = boxY0 + ly;
            for (int bits = directions(edges, skeleton, span, x, y); bits != 0; bits &= bits - 1) {
                int d = Integer.numberOfTrailingZeros(bits);
                int nx = x + NX[d], ny = y + NY[d];
                if (nx < minX || nx > maxX || ny < minY || ny > maxY) continue;
                int nextLocal = (ny - boxY0) * side + (nx - boxX0);
                if (nextLocal == goalLocal) return true;
                if (stampGrid[nextLocal] == stamp) continue;
                stampGrid[nextLocal] = stamp;
                queue[tail++] = nextLocal;
            }
        }
        return false;
    }

    /** Only a few of the eight neighbours are wet on a thinned line.
     * Cache the immutable neighbour mask for all searches in this window. */
    private static int directions(byte[] edges, boolean[] skeleton, int span, int x, int y) {
        int k = y * span + x;
        int bits = edges[k] & 255;
        if (bits == 0) {
            for (int d = 0; d < 8; d++)
                if (at(skeleton, span, x + NX[d], y + NY[d])) bits |= 1 << d;
            edges[k] = (byte) bits;
        }
        return bits;
    }

    /**
     * Many candidates share a source. Every permitted midpoint box lies inside the source
     * box of radius R + ceil(R/2). A miss in that larger box is conclusive. A hit is
     * conclusive only if the whole discovered path fits the actual midpoint box.
     * Otherwise repeat the exact bounded search. Never join on a distant detour.
     */
    static final class Connections {
        private static final int R = LOCAL_CONNECT_RADIUS;
        private static final int OUTER = R + (R + 1) / 2;
        private static final int SIDE = 2 * OUTER + 1;
        private final int[] seen = new int[SIDE * SIDE];
        private final byte[] extent = new byte[SIDE * SIDE];
        private int source = -1, stamp;
        private final byte[] edges;

        Connections(byte[] edges) { this.edges = edges; }

        boolean connected(boolean[] skeleton, int span, int ax, int ay, int bx, int by,
                          int[] grid, int[] queue, int[] stampRef) {
            if (Math.abs(bx - ax) > R || Math.abs(by - ay) > R)
                return locallyConnected(edges, skeleton, span, ax, ay, bx, by, grid, queue, stampRef);
            int key = ay * span + ax;
            if (source != key) {
                source = key;
                if (++stamp == Integer.MAX_VALUE) {
                    Arrays.fill(seen, 0);
                    stamp = 1;
                }
                int start = OUTER * SIDE + OUTER;
                seen[start] = stamp;
                queue[0] = start;
                int head = 0, tail = 1;
                while (head < tail) {
                    int cur = queue[head++];
                    int x = cur % SIDE - OUTER, y = cur / SIDE - OUTER;
                    for (int bits = directions(edges, skeleton, span, ax + x, ay + y); bits != 0; bits &= bits - 1) {
                        int d = Integer.numberOfTrailingZeros(bits);
                        int dx = x + NX[d], dy = y + NY[d];
                        int reach = Math.max(Math.abs(dx), Math.abs(dy));
                        if (reach > OUTER) continue;
                        int next = cur + NY[d] * SIDE + NX[d];
                        if (seen[next] == stamp) continue;
                        extent[next] = (byte) Math.max(extent[cur], reach);
                        seen[next] = stamp;
                        queue[tail++] = next;
                    }
                }
            }
            int goal = (by - ay + OUTER) * SIDE + bx - ax + OUTER;
            if (seen[goal] != stamp) return false;
            int shift = Math.max(Math.abs((bx - ax) >> 1), Math.abs((by - ay) >> 1));
            return extent[goal] + shift <= R
                    || locallyConnected(edges, skeleton, span, ax, ay, bx, by, grid, queue, stampRef);
        }
    }

    private static final double[][] DISTANCES = distances();

    private static double[][] distances() {
        double[][] distances = new double[JOIN + 1][JOIN + 1];
        for (int y = 0; y <= JOIN; y++) for (int x = 0; x <= JOIN; x++) distances[y][x] = Math.hypot(x, y);
        return distances;
    }

    private static Candidate bestCandidate(HopEnd at, Connections current, Connections seed, boolean[] solid, boolean[] skeleton,
                                           int[] visitedGlimpses, int visitedCount,
                                           int[] stampGrid, int[] bfsQueue, int[] stampRef,
                                           int[] rowStart, int[] columns, int span, int originX, int originY, boolean reverseOrder) {
        int gax = globalX(originX, at.x), gay = originY + at.y;
        int seedGX = globalX(originX, at.seedX), seedGY = originY + at.seedY;
        long reachSquared = (long) MAX_CHAIN_REACH * MAX_CHAIN_REACH;
        Candidate best = null;
        double bestScore = Double.MAX_VALUE;
        int yMin = Math.max(0, at.y - JOIN), yMax = Math.min(span - 1, at.y + JOIN);
        int yStart = reverseOrder ? yMax : yMin, yEnd = reverseOrder ? yMin - 1 : yMax + 1, yStep = reverseOrder ? -1 : 1;
        for (int y = yStart; y != yEnd; y += yStep) {
            int cMin = first(columns, rowStart[y], rowStart[y + 1], at.x - JOIN);
            int cMax = cMin;
            while (cMax < rowStart[y + 1] && columns[cMax] <= at.x + JOIN) cMax++;
            int cStart = reverseOrder ? cMax - 1 : cMin, cEnd = reverseOrder ? cMin - 1 : cMax, cStep = reverseOrder ? -1 : 1;
            for (int c = cStart; c != cEnd; c += cStep) {
                int x = columns[c];
                double gx = x - at.x, gy = y - at.y, squared = gx * gx + gy * gy;
                if (squared > JOIN * JOIN || squared < 1) continue;
                long sdx = x - at.seedX, sdy = y - at.seedY;
                if (sdx * sdx + sdy * sdy > reachSquared) continue;
                double d = DISTANCES[Math.abs(y - at.y)][Math.abs(x - at.x)], ahead = (at.dx * gx + at.dy * gy) / d;
                if (ahead < 0.5 + 0.4 * d / JOIN) continue;
                double score = d * (2 - ahead);
                if (score > bestScore) continue;
                if (wet(solid, span, x, y) > NARROW) continue;
                if (containsPixel(visitedGlimpses, visitedCount, y * span + x)) continue;
                if (current.connected(skeleton, span, at.x, at.y, x, y, stampGrid, bfsQueue, stampRef)) continue;
                if (at.hop > 0 && Math.abs(x - at.seedX) <= LOCAL_CONNECT_RADIUS && Math.abs(y - at.seedY) <= LOCAL_CONNECT_RADIUS
                        && seed.connected(skeleton, span, at.seedX, at.seedY, x, y, stampGrid, bfsQueue, stampRef)) {
                    continue;
                }
                int gbx = globalX(originX, x), gby = originY + y;
                boolean aFirst = compareGlobalPoint(gax, gay, gbx, gby) <= 0;
                int fx = aFirst ? gax : gbx, fy = aFirst ? gay : gby;
                int sx = aFirst ? gbx : gax, sy = aFirst ? gby : gay;
                if (best == null || compareCandidateKeys(
                        score, fx, fy, sx, sy, at.hop, gax, gay, gbx, gby, seedGX, seedGY,
                        best.score, best.firstX, best.firstY, best.secondX, best.secondY,
                        best.at.hop, best.atGlobalX, best.atGlobalY, best.targetGlobalX, best.targetGlobalY,
                        best.seedGlobalX, best.seedGlobalY) < 0) {
                    bestScore = score;
                    best = new Candidate(at, x, y, score, fx, fy, sx, sy, gax, gay, gbx, gby, seedGX, seedGY);
                }
            }
        }
        return best;
    }

    /**
     * Strictly local, global-coordinate, order-invariant gap joining ({@value #V2_ID}):
     * avoids window-wide component labelling and window-wide union-find completely. Segment length
     * ({@value #LONG}) and already-connected checks ({@value #LOCAL_CONNECT_RADIUS}) are bounded local
     * BFS queries over the immutable skeleton, each seed traces its own bounded ({@value #MAX_CHAIN_REACH}-px)
     * hop chain without mutating cross-seed connectivity state, and curves are painted in canonical
     * global orientation with endpoint-symmetric tangents, width and meander phase.
     */
    private static void joinGlobal(float[] f, boolean[] solid, boolean[] skeleton, int span, int originX, int originY, boolean reverseOrder) {
        int[] compScratch = new int[LONG];
        List<End> ends = new ArrayList<>();
        BitSet seenBits = new BitSet(span * span);
        int[] seenList = new int[WALK * 8 + 1];
        int[] cx = new int[8], cy = new int[8];
        int edge = Math.min(V2_EDGE, span / 8);
        for (int y = edge; y < span - edge; y++) for (int x = edge; x < span - edge; x++) {
            if (!skeleton[y * span + x] || !end(skeleton, span, x, y)) continue;
            if (collectComponentUpTo(skeleton, span, x, y, LONG, compScratch) < LONG) continue;
            int px = x, py = y, steps = 0, seenCount = 0;
            int startIdx = y * span + x;
            seenBits.set(startIdx);
            seenList[seenCount++] = startIdx;
            while (steps < WALK) {
                int bx = -1, by = -1, count = 0;
                for (int d = 0; d < 8; d++) {
                    int qx = px + NX[d], qy = py + NY[d];
                    if (!at(skeleton, span, qx, qy) || seenBits.get(qy * span + qx)) continue;
                    cx[count] = qx; cy[count++] = qy;
                }
                boolean together = count > 0;
                for (int i = 0; i < count; i++) for (int j = i + 1; j < count; j++)
                    together &= Math.abs(cx[i] - cx[j]) <= 1 && Math.abs(cy[i] - cy[j]) <= 1;
                if (!together) break;
                double far = -1;
                for (int i = 0; i < count; i++) {
                    int idx = cy[i] * span + cx[i];
                    if (!seenBits.get(idx)) { seenBits.set(idx); seenList[seenCount++] = idx; }
                    double d = Math.hypot(cx[i] - x, cy[i] - y);
                    if (d > far) { far = d; bx = cx[i]; by = cy[i]; }
                }
                px = bx; py = by; steps++;
            }
            for (int i = 0; i < seenCount; i++) seenBits.clear(seenList[i]);
            if (steps < 3) continue;
            double dx = x - px, dy = y - py, length = Math.hypot(dx, dy);
            if (length == 0) continue;
            int wet = wet(solid, span, x, y);
            if (wet > NARROW) continue;
            ends.add(new End(x, y, dx / length, dy / length, Math.max(1, wet / 5.0), 0));
        }
        if (ends.isEmpty()) return;
        int[] rowStart = new int[span + 1];
        for (int k = 0; k < skeleton.length; k++) if (skeleton[k]) rowStart[k / span + 1]++;
        for (int y = 0; y < span; y++) rowStart[y + 1] += rowStart[y];
        int[] columns = new int[rowStart[span]];
        for (int k = 0, at = 0; k < skeleton.length; k++) if (skeleton[k]) columns[at++] = k % span;

        Map<Integer, End> endByPixel = new HashMap<>(ends.size() * 2 + 1);
        for (End e : ends) endByPixel.put(e.y * span + e.x, e);
        if (reverseOrder) Collections.reverse(ends);

        int bfsSide = 2 * LOCAL_CONNECT_RADIUS + 1;
        int[] stampGrid = new int[bfsSide * bfsSide];
        int[] bfsQueue = new int[Connections.SIDE * Connections.SIDE];
        byte[] edges = new byte[skeleton.length];
        Connections current = new Connections(edges), seed = new Connections(edges);
        int[] stampRef = {0};
        int[] visitedGlimpses = new int[HOPS * LONG];
        int processed = 0;
        for (End start : ends) {
            if ((processed++ & 255) == 0 && Thread.currentThread().isInterrupted()) {
                throw new MissingTerrainException("Interrupted while joining rivers");
            }
            HopEnd at = new HopEnd(start.x, start.y, start.dx, start.dy, start.width, 0, start.x, start.y);
            int visitedCount = 0;
            for (int hop = 0; hop < HOPS; hop++) {
                Candidate cand = bestCandidate(at, current, seed, solid, skeleton, visitedGlimpses, visitedCount,
                        stampGrid, bfsQueue, stampRef, rowStart, columns, span, originX, originY, reverseOrder);
                if (cand == null) break;
                int tx = cand.tx, ty = cand.ty;
                double gx = tx - at.x, gy = ty - at.y, d = Math.hypot(gx, gy);
                double hx = at.dx + gx / d, hy = at.dy + gy / d, h = Math.hypot(hx, hy);
                hx /= h; hy /= h;
                End targetEnd = endByPixel.get(ty * span + tx);
                boolean symmetric = targetEnd != null && (targetEnd.dx * (-gx) + targetEnd.dy * (-gy)) > 0;
                double tax = at.dx * d, tay = at.dy * d;
                double tbx = symmetric ? -targetEnd.dx * d : hx * d;
                double tby = symmetric ? -targetEnd.dy * d : hy * d;
                double width = symmetric ? 0.5 * (at.width + targetEnd.width) : at.width;
                int phase = (int) Math.floorMod(cand.firstX * 31L + cand.firstY * 17L, 7L);
                boolean aFirst = cand.atGlobalX == cand.firstX && cand.atGlobalY == cand.firstY;
                if (aFirst) {
                    paintGlobal(f, span, at.x, at.y, tax, tay, tx, ty, tbx, tby, width, phase);
                } else {
                    paintGlobal(f, span, tx, ty, -tbx, -tby, at.x, at.y, -tax, -tay, width, phase);
                }
                int compCount = collectComponentUpTo(skeleton, span, tx, ty, LONG, compScratch);
                if (compCount >= LONG || hop + 1 >= HOPS) break;
                for (int i = 0; i < compCount; i++) visitedGlimpses[visitedCount++] = compScratch[i];
                // Go on from the glimpse's far side, breaking exact projection ties by global coordinates.
                int fx = tx, fy = ty;
                int gxFar = globalX(originX, fx), gyFar = originY + fy;
                double furthest = Double.NEGATIVE_INFINITY;
                int iStart = reverseOrder ? compCount - 1 : 0, iEnd = reverseOrder ? -1 : compCount, iStep = reverseOrder ? -1 : 1;
                for (int i = iStart; i != iEnd; i += iStep) {
                    int pixel = compScratch[i], x = pixel % span, y = pixel / span;
                    double along = (x - tx) * hx + (y - ty) * hy;
                    int cgx = globalX(originX, x), cgy = originY + y;
                    if (along > furthest || (along == furthest && compareGlobalPoint(cgx, cgy, gxFar, gyFar) < 0)) {
                        furthest = along; fx = x; fy = y; gxFar = cgx; gyFar = cgy;
                    }
                }
                at = new HopEnd(fx, fy, hx, hy, at.width, hop + 1, start.x, start.y);
            }
        }
    }

    /** Translation-invariant Hermite meander paint from canonical integer endpoints {@code (ax, ay) -> (bx, by)}. */
    private static void paintGlobal(float[] f, int span, int ax, int ay, double tax, double tay,
                                    int bx, int by, double tbx, double tby, double width, int phase) {
        double rx = bx - ax, ry = by - ay;
        double length = Math.hypot(rx, ry);
        int steps = (int) Math.ceil(length * 4) + 1;
        double radius = Math.max(0.5, width / 2 - 0.25);
        double bends = Math.max(1, Math.round(length / MEANDER)), swing = Math.min(3, length * 0.07);
        int r = (int) Math.ceil(radius);
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps, t2 = t * t, t3 = t2 * t;
            double h10 = t3 - 2 * t2 + t, h01 = -2 * t3 + 3 * t2, h11 = t3 - t2;
            double ox = h01 * rx + h10 * tax + h11 * tbx;
            double oy = h01 * ry + h10 * tay + h11 * tby;
            double dx = (-6 * t2 + 6 * t) * rx + (3 * t2 - 4 * t + 1) * tax + (3 * t2 - 2 * t) * tbx;
            double dy = (-6 * t2 + 6 * t) * ry + (3 * t2 - 4 * t + 1) * tay + (3 * t2 - 2 * t) * tby;
            double norm = Math.hypot(dx, dy);
            if (norm > 0) {
                double side = swing * Math.sin(Math.PI * bends * t + phase) * Math.sin(Math.PI * t);
                ox += -dy / norm * side;
                oy += dx / norm * side;
            }
            int cx = (int) Math.round(ox), cy = (int) Math.round(oy);
            for (int j = -r; j <= r; j++) for (int i = -r; i <= r; i++) {
                int qx = ax + cx + i, qy = ay + cy + j;
                if (qx < 0 || qy < 0 || qx >= span || qy >= span) continue;
                int k = qy * span + qx;
                if (f[k] >= 1) continue;
                double ex = (cx + i) - ox, ey = (cy + j) - oy;
                if (Math.abs(ex) <= radius && Math.abs(ey) <= radius && Math.hypot(ex, ey) <= radius) f[k] = 1;
            }
        }
    }

    /** The first index from {@code from} to {@code to} whose column is at least {@code x}. */
    private static int first(int[] columns, int from, int to, int x) {
        while (from < to) {
            int middle = (from + to) >>> 1;
            if (columns[middle] < x) from = middle + 1; else to = middle;
        }
        return from;
    }

    /** Water pixels in the five by five around a pixel: five for a line one pixel wide, more for wider water. */
    private static int wet(boolean[] solid, int span, int x, int y) {
        int wet = 0;
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) if (at(solid, span, x + i, y + j)) wet++;
        return wet;
    }

    private static int find(int[] root, int l) {
        while (root[l] != l) { root[l] = root[root[l]]; l = root[l]; }
        return l;
    }

    /**
     * Paints a river of a width along a cubic Hermite curve between two points with the given
     * tangents, swinging from side to side as rivers meander, by more on longer joins: a river
     * under trees is no straight canal.
     */
    private static void paint(float[] f, int span, double ax, double ay, double tax, double tay, double bx, double by, double tbx, double tby,
                              double width, int phase) {
        double length = Math.hypot(bx - ax, by - ay);
        int steps = (int) Math.ceil(length * 4) + 1;
        double radius = Math.max(0.5, width / 2 - 0.25);
        double bends = Math.max(1, Math.round(length / MEANDER)), swing = Math.min(3, length * 0.07);
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps, t2 = t * t, t3 = t2 * t;
            double h00 = 2 * t3 - 3 * t2 + 1, h10 = t3 - 2 * t2 + t, h01 = -2 * t3 + 3 * t2, h11 = t3 - t2;
            double x = h00 * ax + h10 * tax + h01 * bx + h11 * tbx, y = h00 * ay + h10 * tay + h01 * by + h11 * tby;
            // Sideways off the curve, to nothing at either end.
            double dx = 6 * t2 - 6 * t, dy = dx;
            dx = dx * ax + (3 * t2 - 4 * t + 1) * tax + (-6 * t2 + 6 * t) * bx + (3 * t2 - 2 * t) * tbx;
            dy = dy * ay + (3 * t2 - 4 * t + 1) * tay + (-6 * t2 + 6 * t) * by + (3 * t2 - 2 * t) * tby;
            double norm = Math.hypot(dx, dy);
            if (norm > 0) {
                double side = swing * Math.sin(Math.PI * bends * t + phase) * Math.sin(Math.PI * t);
                x += -dy / norm * side;
                y += dx / norm * side;
            }
            int r = (int) Math.ceil(radius);
            for (int j = -r; j <= r; j++) for (int i = -r; i <= r; i++) {
                int qx = (int) Math.round(x) + i, qy = (int) Math.round(y) + j;
                if (qx < 0 || qy < 0 || qx >= span || qy >= span) continue;
                if (Math.hypot(qx - x, qy - y) <= radius) f[qy * span + qx] = Math.max(f[qy * span + qx], 1);
            }
        }
    }

    /** Whether a skeleton pixel ends its line: its neighbours, one or two, touch each other. */
    private static boolean end(boolean[] a, int span, int x, int y) {
        int count = 0, turns = 0;
        for (int d = 0; d < 8; d++) {
            boolean here = at(a, span, x + NX[d], y + NY[d]), next = at(a, span, x + NX[(d + 1) % 8], y + NY[(d + 1) % 8]);
            if (here) count++;
            if (!here && next) turns++;
        }
        return count >= 1 && count <= 2 && turns == 1;
    }
}
