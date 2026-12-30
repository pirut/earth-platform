package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Where one world's roads, railways and bridges run, for taking them out of its ground: the map cities are built from
 * (OpenFreeMap © OpenMapTiles, © OpenStreetMap contributors, ODbL), at zoom {@value #ZOOM}. That is the coarsest with every
 * main road's bridges as pieces of their own: zoom 11 joins many of them to the road, and zoom 14 is sixteen times the tiles.
 * Tiles are kept in the save, so a world's ground is made from one map for good.
 *
 * <p>A tile that cannot be had holds the ground up only {@link #WAIT}, and the next ones {@link #SHORT_WAIT} for a while after.
 * It is then lacking until the world is opened again, even if it arrives a moment later: lakes, shores and rivers are worked
 * out from the ground over kilometres and kept, and would else be part of one answer and part of the other. Its place is made
 * with its roads left in, and {@link #lacking} says so; no file is written for it, so the next time it is asked for anew.
 */
public final class RoadMap {
    public static final int ZOOM = 12;
    static final int EXTENT = CityTile.EXTENT;
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    /** Milliseconds a tile is waited for, and one asked for within {@link #TROUBLED} of another that did not come. */
    static final long WAIT = 6000, SHORT_WAIT = 500, TROUBLED = 60_000;

    /**
     * A line in the pixels of an elevation tile, x and y by turns from its north-west corner.
     *
     * @param half metres to the edge of what it carries
     */
    record Trace(double[] points, double half, boolean graded, boolean bridge) {}

    private static final int KEPT = 96;

    private final CityTiles tiles;
    private final long wait;
    /** The latest tiles asked for. */
    private final LruMap<Long, CompletableFuture<RoadLines>> asked = new LruMap<>(64);
    /** Tiles that did not come, and those some ground has been made from: a tile is in one of the two for good, guarded by {@link #decided}. */
    private final Set<Long> lacked = ConcurrentHashMap.newKeySet(), decided = ConcurrentHashMap.newKeySet();
    private volatile boolean anyLacked;
    private volatile long troubledUntil = System.nanoTime();

    /** @param world the world's folder */
    public RoadMap(Path world, boolean online) {
        this(CityTiles.roads(world.resolve("roads").resolve(CitySource.ID), CitySource.PLANET, online, ZOOM, TIMEOUT), WAIT);
    }

    RoadMap(Path folder, URI planet, Duration timeout, long wait) { this(CityTiles.roads(folder, planet, true, ZOOM, timeout), wait); }

    private RoadMap(CityTiles tiles, long wait) {
        this.tiles = tiles;
        this.wait = wait;
    }

    private static long key(int x, int y) { return (long) x << 32 | y; }

    /** Starts a tile's download, if it is not read or on its way already. */
    private CompletableFuture<RoadLines> ask(int x, int y) {
        long key = key(x, y);
        CompletableFuture<RoadLines> mine;
        synchronized (asked) {
            CompletableFuture<RoadLines> known = asked.get(key);
            if (known != null && !known.isCompletedExceptionally()) return known;
            asked.putAndTrim(key, mine = new CompletableFuture<>(), KEPT);
        }
        Thread.ofVirtual().name("earth-roads").start(() -> {
            try { mine.complete(tiles.at(x, y).lines()); }
            catch (Throwable failure) { mine.completeExceptionally(failure); }
        });
        return mine;
    }

    /** The lines of a map tile, or none where it is {@link #lacking}. */
    RoadLines at(int x, int y) {
        int across = 1 << ZOOM;
        if (y < 0 || y >= across) return RoadLines.NONE;
        x = Math.floorMod(x, across);
        long key = key(x, y);
        // Once a tile is lacking every thread must hear so, whatever has come since.
        if (anyLacked && lacked.contains(key)) return RoadLines.NONE;
        CompletableFuture<RoadLines> coming = ask(x, y);
        boolean known = decided.contains(key);
        long most = known ? 2 * TIMEOUT.toMillis() : System.nanoTime() - troubledUntil < 0 ? Math.min(wait, SHORT_WAIT) : wait;
        try {
            RoadLines lines = DataWaits.get(coming, most, TimeUnit.MILLISECONDS);
            if (known) return lines;
            synchronized (decided) {
                if (lacked.contains(key)) return RoadLines.NONE;
                decided.add(key);
            }
            return lines;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted waiting for road tile " + x + "/" + y);
        } catch (TimeoutException | ExecutionException missing) {
            synchronized (decided) {
                // Ground has been made from it, and its file cannot be read any more: nothing else may be made here meanwhile.
                if (decided.contains(key)) throw missing.getCause() instanceof MissingTerrainException why ? why : new MissingTerrainException("Road tile " + x + "/" + y + " cannot be read again: " + missing);
                lacked.add(key);
                anyLacked = true;
                troubledUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TROUBLED);
            }
            TerrariumTileSource.warnOnce("roads", "Road map tile " + ZOOM + "/" + x + "/" + y
                    + " cannot be had; roads stay in the ground there until the world is opened again", missing);
            return RoadLines.NONE;
        }
    }

    /** Whether the map lacks a tile that the ground at a place may hang on. */
    public boolean lacking(double latitude, double longitude) {
        if (!anyLacked) return false;
        double n = 1 << ZOOM, x = (longitude + 180) / 360 * n, y = row(latitude) * n;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++)
            if (lacked.contains(key(Math.floorMod((int) Math.floor(x + i * EDGE), 1 << ZOOM), (int) Math.floor(y + j * EDGE)))) return true;
        return false;
    }

    /** Whether any tile is lacking: cheap, and nearly always false. */
    public boolean lacksAny() { return anyLacked; }

    /** The part of a map tile across which its roads can change the ground of the next one. */
    private static final double EDGE = 0.08;

    /** How far down the world a latitude is in Web Mercator, 0 to 1. */
    static double row(double latitude) {
        double phi = Math.toRadians(Math.clamp(latitude, -MercatorGrid.MAX_LATITUDE, MercatorGrid.MAX_LATITUDE));
        return 0.5 - Math.log(Math.tan(Math.PI / 4 + phi / 2)) / (2 * Math.PI);
    }

    private void early(int x, int y) { if (!anyLacked || !lacked.contains(key(x, y))) ask(x, y); }

    /** Starts the downloads for an elevation tile and all that {@link #near} reads for it. */
    void early(int zoom, int x, int y) {
        double scale = Math.scalb(1.0, ZOOM - zoom);
        for (int j = (int) Math.floor((y - 0.5) * scale); j <= (int) Math.floor((y + 1.5) * scale - 1e-9); j++) {
            if (j < 0 || j >= 1 << ZOOM) continue;
            for (int i = (int) Math.floor((x - 0.5) * scale); i <= (int) Math.floor((x + 1.5) * scale - 1e-9); i++)
                early(Math.floorMod(i, 1 << ZOOM), j);
        }
    }

    /** Starts the downloads round a place, for an arrival there. */
    public void prefetch(double south, double west, double north, double east) {
        double n = 1 << ZOOM;
        for (int y = Math.max(0, (int) Math.floor(row(north) * n)); y <= Math.min((1 << ZOOM) - 1, (int) Math.floor(row(south) * n)); y++)
            for (int x = (int) Math.floor((west + 180) / 360 * n); x <= (int) Math.floor((east + 180) / 360 * n); x++) early(Math.floorMod(x, 1 << ZOOM), y);
    }

    /**
     * The roads within a margin of an elevation tile, {@link #ZOOM} or finer. Each map tile gives only what lies in it, not
     * what it repeats of its neighbours, so no road comes twice.
     *
     * @param margin pixels, at most half a tile
     */
    List<Trace> near(int zoom, int x, int y, int margin) {
        int size = TerrariumTileSource.TILE_SIZE;
        double scale = Math.scalb(1.0, ZOOM - zoom), pixels = size / (scale * EXTENT), reach = margin / (double) size;
        List<Trace> out = new ArrayList<>();
        for (int j = (int) Math.floor((y - reach) * scale); j <= (int) Math.floor((y + 1 + reach) * scale - 1e-9); j++)
            for (int i = (int) Math.floor((x - reach) * scale); i <= (int) Math.floor((x + 1 + reach) * scale - 1e-9); i++) {
                // From the map tile's corner to the elevation tile's, in pixels.
                double left = (i / scale - x) * size, top = (j / scale - y) * size;
                for (RoadLines.Line line : at(i, j).lines) collect(line, left, top, pixels, margin, out);
            }
        return out;
    }

    private static void collect(RoadLines.Line line, double left, double top, double pixels, int margin, List<Trace> out) {
        int[] p = line.points();
        double lo = -margin, hi = TerrariumTileSource.TILE_SIZE + margin;
        double[] run = new double[p.length];
        int n = 0;
        for (int i = 2; i < p.length; i += 2) {
            // The part of the segment inside its own map tile.
            double ax = p[i - 2], ay = p[i - 1], dx = p[i] - ax, dy = p[i + 1] - ay, from = 0, to = 1;
            for (int side = 0; side < 4 && from < to; side++) {
                double d = side < 2 ? dx : dy, a = side < 2 ? ax : ay, limit = side % 2 == 0 ? 0 : EXTENT;
                if (d == 0) {
                    if (a < 0 || a >= EXTENT) to = from;
                } else if (side % 2 == 0 == d > 0) from = Math.max(from, (limit - a) / d);
                else to = Math.min(to, (limit - a) / d);
            }
            double x0 = left + (ax + from * dx) * pixels, y0 = top + (ay + from * dy) * pixels, x1 = left + (ax + to * dx) * pixels, y1 = top + (ay + to * dy) * pixels;
            boolean seen = from < to && Math.max(x0, x1) >= lo && Math.min(x0, x1) <= hi && Math.max(y0, y1) >= lo && Math.min(y0, y1) <= hi;
            if (n > 0 && (!seen || from > 0)) {
                out.add(new Trace(java.util.Arrays.copyOf(run, n), line.half(), line.graded(), line.bridge()));
                n = 0;
            }
            if (!seen) continue;
            if (n + 4 > run.length) run = java.util.Arrays.copyOf(run, n + 4 + p.length);
            if (n == 0) { run[n++] = x0; run[n++] = y0; }
            run[n++] = x1;
            run[n++] = y1;
        }
        if (n > 0) out.add(new Trace(java.util.Arrays.copyOf(run, n), line.half(), line.graded(), line.bridge()));
    }
}
