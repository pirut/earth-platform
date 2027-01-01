package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/**
 * Streams the elevation's valleys carry, for rivers too narrow for any satellite water map.
 *
 * <p>A river ten or twenty metres wide, as the Cam through Cambridge, leaves no trace in
 * {@link SurfaceWaterSource}'s thirty-metre pixels, but its valley is plain in the elevation. Each
 * {@value #ZOOM}-zoom elevation tile is drained with {@value #SPREAD} tiles round it: the land is
 * flooded from the window's edge, lowest first, so every pixel drains to the one the water
 * reached it from, pits and flats included, and each pixel gathers the ground upstream of it. A
 * pixel is a stream where that ground, counted by how wet its climate is, passes
 * {@value #STREAM_AREA} square kilometres, and only where it lies in a valley: at least
 * {@value #VALLEY} metres below the middle of the ground {@value #RING} pixels round it. Flats
 * such as fens give no valley, so the made-up courses water takes across them are left out;
 * short gaps on a valley's stream are kept and short pieces dropped.
 *
 * <p>{@link #links} gives each stream pixel's step to the next, and {@link #metres} the finer
 * elevation the river map lays them along its valley floors with.
 */
public final class Drainage {
    /** Names how streams are found, pinned in a world's settings so its rivers never change partway. */
    public static final String ID = "elevation-streams-v1";
    /** Zoom the land is drained at, about 150 m pixels at the equator; and tiles of margin each way. */
    public static final int ZOOM = 10, SPREAD = 1;
    /** Zoom of the elevation channels are laid along. */
    public static final int FINE_ZOOM = 13;
    /** Upstream ground, square kilometres counted by wetness, a stream drains; and that of a full-sized river. */
    public static final double STREAM_AREA = 30, RIVER_AREA = 750;
    /** Metres a stream must lie below the middle of the ground {@value #RING} pixels round it. */
    static final double VALLEY = 1.0;
    static final int RING = 10;
    /** Longest gap, in pixels, kept on a valley's stream; and fewest pixels in a piece kept. */
    static final int GAP = 4, PIECE = 4;
    /** Yearly rain, mm, below which ground sends no water on; and from which it sends all its share. */
    static final double DRY = 200, WET = 700;
    private static final int TILE = TerrariumTileSource.TILE_SIZE, SIDE = (2 * SPREAD + 1) * TILE;
    private static final int[] NX = {1, 1, 0, -1, -1, -1, 0, 1}, NY = {0, 1, 1, 1, 0, -1, -1, -1};
    /** Rain sampled every this many pixels, about 20 km at the equator, and blended between. */
    private static final int RAIN_STEP = 128;

    /** Yearly precipitation in millimetres at a latitude and longitude. */
    @FunctionalInterface
    public interface Rain {
        double millimetres(double latitude, double longitude);
    }

    /** Receives one stream step, from a pixel's centre to the next pixel's, with the ground it drains. */
    @FunctionalInterface
    public interface Link {
        void accept(double latitude, double longitude, double toLatitude, double toLongitude, double squareKilometres);
    }

    private final GlobalElevation.Tiles tiles;
    private final Rain rain;
    private final int maxRegions;
    private final Path cacheRoot;
    private final long cacheKeyHash;
    private static final int REGION_CACHE_VERSION = 1;
    private final LruMap<Long, Region> memory = new LruMap<>(16);
    private final Map<Long, InFlight> inFlight = new ConcurrentHashMap<>();
    volatile Runnable onProducerFinished;
    /** One drained tile: per pixel, the direction (0 to 7) a kept stream steps on in, or -1; and the ground it drains. */
    record Region(byte[] step, float[] area, boolean clean) {
        Region(byte[] step, float[] area) { this(step, area, true); }
    }

    /**
     * Single-flight region computation decoupled from any single caller's cancellation: cancelling one
     * waiter detaches it immediately without interrupting a shared producer still needed by other callers,
     * while cancelling the last active waiter interrupts the unshared work cleanly.
     */
    static final class InFlight {
        final CompletableFuture<Region> future = new CompletableFuture<>();
        private FutureTask<Region> task;
        private int waiters;
        private boolean cancelled;
        private boolean finished;

        synchronized boolean attach() {
            if (cancelled) return false;
            waiters++;
            return true;
        }

        synchronized void start(FutureTask<Region> task) {
            this.task = task;
            if (cancelled) {
                task.cancel(true);
            } else {
                ReadAhead.start(task);
            }
        }

        synchronized boolean detach() {
            if (--waiters > 0 || finished) return false;
            cancelled = true;
            if (task != null) task.cancel(true);
            return true;
        }

        synchronized boolean tryPublish(Region made, Runnable publishAction) {
            if (cancelled || finished) return false;
            publishAction.run();
            finished = true;
            future.complete(made);
            return true;
        }

        synchronized void completeFailure(Throwable failure) {
            if (cancelled || finished) return;
            finished = true;
            future.completeExceptionally(failure);
        }

        synchronized int waiterCount() { return waiters; }
    }

    int inFlightWaiters() {
        int total = 0;
        for (InFlight flight : inFlight.values()) total += flight.waiterCount();
        return total;
    }

    int cachedRegions() {
        synchronized (memory) { return memory.size(); }
    }

    /** @param rain yearly precipitation, or null to count all ground as wet */
    public Drainage(GlobalElevation.Tiles tiles, Rain rain, int maxRegions) {
        this(tiles, rain, maxRegions, null, null);
    }

    public Drainage(TerrariumTileSource tiles, Rain rain, int maxRegions) {
        this((GlobalElevation.Tiles) tiles, rain, maxRegions, null, null);
    }

    public Drainage(TerrariumTileSource tiles, Rain rain, int maxRegions, Path cacheRoot, String cacheKey) {
        this((GlobalElevation.Tiles) tiles, rain, maxRegions, cacheRoot, cacheKey);
    }

    /** @param cacheRoot optional processed-region disk cache directory, or null for memory only */
    public Drainage(GlobalElevation.Tiles tiles, Rain rain, int maxRegions, Path cacheRoot, String cacheKey) {
        this.tiles = Objects.requireNonNull(tiles);
        this.rain = rain;
        if (maxRegions < 2) throw new IllegalArgumentException("Drainage needs room for at least two tiles");
        this.maxRegions = maxRegions;
        this.cacheRoot = cacheRoot;
        this.cacheKeyHash = cacheRoot == null ? 0L : ProcessedCache.hash64("drainage|" + REGION_CACHE_VERSION + "|" + (rain != null) + "|" + (cacheKey == null ? "" : cacheKey));
    }

    /** Every stream step starting inside an area. */
    public void links(double south, double west, double north, double east, Link sink) {
        links(south, west, north, east, new GlobalElevation.Inputs(), sink);
    }

    void links(double south, double west, double north, double east, GlobalElevation.Inputs inputs, Link sink) {
        long size = (long) TILE << ZOOM;
        long x0 = (long) Math.floor(pixelX(west, ZOOM)), x1 = (long) Math.floor(pixelX(east, ZOOM));
        long y0 = Math.max(0, (long) Math.floor(pixelY(north, ZOOM))), y1 = Math.min(size - 1, (long) Math.floor(pixelY(south, ZOOM)));
        for (long y = y0; y <= y1; y++) {
            if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while reading drainage links");
            // Look up the region once per contiguous row segment, preserving the unwrapped
            // longitude and the original row-major callback order across the date line.
            for (long x = x0; x <= x1; ) {
                long gx = Math.floorMod(x, size);
                Region region = region((int) (gx / TILE), (int) (y / TILE));
                if (!region.clean) inputs.clean = false;
                int first = (int) (gx % TILE), at = (int) (y % TILE) * TILE + first;
                long end = Math.min(x1, x + TILE - first - 1);
                for (; x <= end; x++, at++) {
                    int step = region.step[at];
                    if (step < 0) continue;
                    sink.accept(latitude(y + 0.5, ZOOM), longitude(x + 0.5, ZOOM),
                            latitude(y + NY[step] + 0.5, ZOOM), longitude(x + NX[step] + 0.5, ZOOM), region.area[at]);
                }
            }
        }
    }

    /** Drains every tile an area's streams come from, several at a time, so later reads never wait. */
    public void prefetch(double south, double west, double north, double east) {
        // Across the date line the east lies west of the west.
        if (east < west) east += 360;
        int across = 1 << ZOOM;
        int x0 = (int) Math.floor(pixelX(west, ZOOM) / TILE), x1 = (int) Math.floor(pixelX(east, ZOOM) / TILE);
        int y0 = Math.max(0, (int) Math.floor(pixelY(north, ZOOM) / TILE)), y1 = Math.min(across - 1, (int) Math.floor(pixelY(south, ZOOM) / TILE));
        List<Runnable> loads = new ArrayList<>();
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
            int tx = Math.floorMod(x, across), ty = y;
            loads.add(() -> region(tx, ty));
        }
        RangeFiles.all(loads);
    }

    /**
     * Elevation, metres, over a grid of latitudes and longitudes, bilinear between
     * {@value #FINE_ZOOM}-zoom pixels: {@code out[j * longitudes.length + i]} at the j-th latitude and
     * i-th longitude, each tile read once.
     */
    public void metres(double[] latitudes, double[] longitudes, float[] out) {
        metres(latitudes, longitudes, out, null);
    }

    /** Samples only requested row-major pixels, leaving the others untouched. Null requests the full grid. */
    void metres(double[] latitudes, double[] longitudes, float[] out, java.util.BitSet wanted) {
        metres(latitudes, longitudes, out, wanted, new GlobalElevation.Inputs());
    }

    void metres(double[] latitudes, double[] longitudes, float[] out, java.util.BitSet wanted, GlobalElevation.Inputs inputs) {
        if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while reading drainage elevation");
        int across = longitudes.length;
        long size = (long) TILE << FINE_ZOOM;
        long[] ix = new long[across];
        double[] tx = new double[across];
        for (int i = 0; i < across; i++) {
            double fx = pixelX(longitudes[i], FINE_ZOOM) - 0.5;
            ix[i] = (long) Math.floor(fx);
            tx[i] = fx - ix[i];
        }
        Map<Long, float[]> read = fineTiles(inputs, fineKeys(latitudes, ix, wanted));
        long[] key = {-1, -1};
        float[][] last = new float[2][];
        for (int j = 0; j < latitudes.length; j++) {
            if (Thread.currentThread().isInterrupted()) throw new MissingTerrainException("Interrupted while reading drainage elevation");
            double fy = pixelY(latitudes[j], FINE_ZOOM) - 0.5;
            long iy = (long) Math.floor(fy);
            double ty = fy - iy;
            long y0 = Math.max(0, Math.min(size - 1, iy)), y1 = Math.max(0, Math.min(size - 1, iy + 1));
            int base = j * across;
            for (int k = wanted == null ? base : wanted.nextSetBit(base); k >= 0 && k < base + across;
                    k = wanted == null ? k + 1 : wanted.nextSetBit(k + 1)) {
                int i = k - base;
                long x0 = Math.floorMod(ix[i], size), x1 = Math.floorMod(ix[i] + 1, size);
                float a = fine(read, key, last, x0, y0), b = fine(read, key, last, x1, y0);
                float c = fine(read, key, last, x0, y1), d = fine(read, key, last, x1, y1);
                out[k] = (float) ((a * (1 - tx[i]) + b * tx[i]) * (1 - ty) + (c * (1 - tx[i]) + d * tx[i]) * ty);
            }
        }
    }

    /** The {@value #FINE_ZOOM}-zoom tiles a grid read's pixels lie on, in the order it comes to them; {@code ix} as in {@link #metres}. */
    private static java.util.Set<Long> fineKeys(double[] latitudes, long[] ix, java.util.BitSet wanted) {
        int across = ix.length;
        long size = (long) TILE << FINE_ZOOM;
        java.util.Set<Long> keys = new java.util.LinkedHashSet<>();
        for (int j = 0; j < latitudes.length; j++) {
            long iy = (long) Math.floor(pixelY(latitudes[j], FINE_ZOOM) - 0.5);
            long top = Math.max(0, Math.min(size - 1, iy)) / TILE, bottom = Math.max(0, Math.min(size - 1, iy + 1)) / TILE;
            long left = -1, right = -1;
            int base = j * across;
            for (int k = wanted == null ? base : wanted.nextSetBit(base); k >= 0 && k < base + across;
                    k = wanted == null ? k + 1 : wanted.nextSetBit(k + 1)) {
                long x0 = Math.floorMod(ix[k - base], size) / TILE, x1 = Math.floorMod(ix[k - base] + 1, size) / TILE;
                if (x0 == left && x1 == right) continue;
                left = x0;
                right = x1;
                keys.add(x0 << 32 | top);
                keys.add(x1 << 32 | top);
                keys.add(x0 << 32 | bottom);
                keys.add(x1 << 32 | bottom);
            }
        }
        return keys;
    }

    /**
     * Those tiles' values, read together: one after another, as the pixels came to them, a place's rivers waited on
     * up to eight downloads in a row, and were the last of a landing's data to come in.
     */
    private Map<Long, float[]> fineTiles(GlobalElevation.Inputs inputs, java.util.Set<Long> keys) {
        Map<Long, float[]> read = new ConcurrentHashMap<>();
        List<Runnable> loads = new ArrayList<>(keys.size());
        java.util.concurrent.atomic.AtomicReference<Error> broke = new java.util.concurrent.atomic.AtomicReference<>();
        for (long key : keys) loads.add(() -> {
            try { read.put(key, inputs.read(tiles, FINE_ZOOM, (int) (key >> 32), (int) key)); }
            catch (Error error) {
                broke.compareAndSet(null, error);
                throw error;
            }
        });
        // A lone tile needs no thread of its own.
        if (loads.size() == 1) loads.get(0).run();
        else if (!loads.isEmpty()) {
            try { RangeFiles.all(loads); }
            catch (RuntimeException failure) {
                // Told there as terrain that is missing, which is asked for again; out of memory, say, is not that.
                if (broke.get() != null) throw broke.get();
                throw failure;
            }
        }
        return read;
    }

    /** A fine pixel through a grid read's own tiles, its last two kept at hand. */
    private static float fine(Map<Long, float[]> read, long[] key, float[][] last, long x, long y) {
        long k = (x / TILE) << 32 | y / TILE;
        float[] pixels;
        if (key[0] == k) pixels = last[0];
        else if (key[1] == k) pixels = last[1];
        else {
            pixels = read.get(k);
            key[1] = key[0]; last[1] = last[0];
            key[0] = k; last[0] = pixels;
        }
        return pixels[(int) ((y % TILE) * TILE + x % TILE)];
    }

    static double pixelX(double longitude, int zoom) { return (longitude + 180) / 360 * ((long) TILE << zoom); }

    static double pixelY(double latitude, int zoom) {
        double clamped = Math.max(-MercatorGrid.MAX_LATITUDE, Math.min(MercatorGrid.MAX_LATITUDE, latitude)), r = Math.toRadians(clamped);
        return Mercator.row(r, (long) TILE << zoom);
    }

    static double longitude(double pixelX, int zoom) { return pixelX / ((long) TILE << zoom) * 360 - 180; }

    static double latitude(double pixelY, int zoom) {
        return Mercator.latitude(pixelY, (long) TILE << zoom);
    }

    private Region region(int tx, int ty) {
        long key = (long) tx << 32 | ty;
        Region region;
        synchronized (memory) { region = memory.get(key); }
        if (region != null) return region;
        TickShare.giveWay();
        if (Thread.currentThread().isInterrupted()) {
            throw new MissingTerrainException("Interrupted while waiting on drainage");
        }
        InFlight flight;
        boolean owner;
        while (true) {
            InFlight existing = inFlight.get(key);
            if (existing != null) {
                if (existing.attach()) {
                    flight = existing;
                    owner = false;
                    break;
                }
                inFlight.remove(key, existing);
                continue;
            }
            InFlight mine = new InFlight();
            mine.attach();
            if (inFlight.putIfAbsent(key, mine) == null) {
                flight = mine;
                owner = true;
                break;
            }
        }
        if (owner) {
            InFlight owned = flight;
            FutureTask<Region> task = new FutureTask<>(() -> {
                try {
                    Region made = drain(tx, ty);
                    boolean published = owned.tryPublish(made, () -> {
                        synchronized (memory) {
                            memory.putAndTrim(key, made, maxRegions);
                        }
                        inFlight.remove(key, owned);
                    });
                    return published ? made : null;
                } catch (Throwable failure) {
                    owned.completeFailure(failure);
                    return null;
                } finally {
                    inFlight.remove(key, owned);
                    Runnable hook = onProducerFinished;
                    if (hook != null) hook.run();
                }
            });
            owned.start(task);
        }
        try {
            return DataWaits.get(flight.future);
        } catch (InterruptedException interrupted) {
            if (flight.detach()) inFlight.remove(key, flight);
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted while waiting on drainage");
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(cause);
        }
    }

    private Region drain(int tx, int ty) {
        Region cached = readRegionCache(tx, ty);
        if (cached != null) return cached;
        int across = 1 << ZOOM;
        var inputs = new GlobalElevation.Inputs();
        float[] height = new float[SIDE * SIDE];
        List<Runnable> loads = new ArrayList<>();
        for (int j = -SPREAD; j <= SPREAD; j++) for (int i = -SPREAD; i <= SPREAD; i++) {
            int ox = (i + SPREAD) * TILE, oy = (j + SPREAD) * TILE, x = Math.floorMod(tx + i, across), y = ty + j;
            loads.add(() -> {
                float[] tile = y < 0 || y >= across ? null : inputs.read(tiles, ZOOM, x, y);
                for (int r = 0; r < TILE; r++) for (int c = 0; c < TILE; c++)
                    height[(oy + r) * SIDE + ox + c] = tile == null ? 0 : tile[r * TILE + c];
            });
        }
        long originX = (long) (tx - SPREAD) * TILE, originY = (long) (ty - SPREAD) * TILE;
        // The rain by rows of its points, which may each wait on a download: read while the land is
        // fetched and flooded, as only the ground's share of water needs it.
        int points = SIDE / RAIN_STEP + 1;
        double[] wet = new double[points * points];
        List<Runnable> rainRows = new ArrayList<>();
        for (int j = 0; j < points; j++) {
            int row = j;
            rainRows.add(() -> wetness(originX, originY, row, wet));
        }
        java.util.concurrent.FutureTask<Void> rained = new java.util.concurrent.FutureTask<>(() -> RangeFiles.all(rainRows), null);
        ReadAhead.start(rained);
        int[] down, order;
        try {
            RangeFiles.all(loads);
            down = new int[SIDE * SIDE];
            order = flood(height, down);
            try {
                DataWaits.get(rained);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MissingTerrainException("Interrupted while reading rain");
            } catch (java.util.concurrent.ExecutionException failed) {
                if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
                if (failed.getCause() instanceof Error error) throw error;
                throw new IllegalStateException(failed.getCause());
            }
        } finally {
            rained.cancel(true);
        }
        float[] area = new float[SIDE * SIDE];
        double[] row = new double[SIDE];
        for (int y = 0; y < SIDE; y++) {
            double metres = 2 * Math.PI * MercatorGrid.RADIUS / ((long) TILE << ZOOM) * Math.cos(Math.toRadians(latitude(originY + y + 0.5, ZOOM)));
            row[y] = metres * metres / 1e6;
        }
        for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++) {
            int i = Math.min(points - 2, x / RAIN_STEP), j = Math.min(points - 2, y / RAIN_STEP);
            double u = (x - i * RAIN_STEP) / (double) RAIN_STEP, v = (y - j * RAIN_STEP) / (double) RAIN_STEP;
            double share = (wet[j * points + i] * (1 - u) + wet[j * points + i + 1] * u) * (1 - v)
                    + (wet[(j + 1) * points + i] * (1 - u) + wet[(j + 1) * points + i + 1] * u) * v;
            area[y * SIDE + x] = (float) (row[y] * share);
        }
        for (int k = order.length - 1; k >= 0; k--) {
            int at = order[k], to = down[at];
            if (to >= 0) area[to] += area[at];
        }
        boolean[] kept = keep(height, down, order, area);
        int start = SPREAD * TILE;
        byte[] step = new byte[TILE * TILE];
        float[] gathered = new float[TILE * TILE];
        for (int r = 0; r < TILE; r++) for (int c = 0; c < TILE; c++) {
            int at = (start + r) * SIDE + start + c, out = r * TILE + c;
            step[out] = -1;
            if (!kept[at] || down[at] < 0) continue;
            int dx = down[at] % SIDE - at % SIDE, dy = down[at] / SIDE - at / SIDE;
            for (int d = 0; d < 8; d++) if (NX[d] == dx && NY[d] == dy) step[out] = (byte) d;
            gathered[out] = area[at];
        }
        Region region = new Region(step, gathered, inputs.clean);
        if (region.clean) writeRegionCache(tx, ty, region);
        return region;
    }

    private Region readRegionCache(int tx, int ty) {
        if (cacheRoot == null) return null;
        Path path = cacheRoot.resolve(tx + "/" + ty + ".drain");
        int pixels = TILE * TILE;
        byte[] payload = ProcessedCache.readVariable(path, ProcessedCache.MAGIC_DRAINAGE, REGION_CACHE_VERSION,
                cacheKeyHash, ZOOM, tx, ty, pixels + pixels * 4);
        if (payload == null || payload.length < pixels) return null;
        byte[] step = new byte[pixels];
        System.arraycopy(payload, 0, step, 0, pixels);
        int streams = 0;
        for (int i = 0; i < pixels; i++) if (step[i] >= 0) streams++;
        if (payload.length != pixels + streams * 4) return null;
        float[] area = new float[pixels];
        ByteBuffer in = ByteBuffer.wrap(payload, pixels, streams * 4).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < pixels; i++) if (step[i] >= 0) area[i] = Float.intBitsToFloat(in.getInt());
        return new Region(step, area);
    }

    private void writeRegionCache(int tx, int ty, Region region) {
        if (cacheRoot == null) return;
        int pixels = TILE * TILE;
        int streams = 0;
        for (int i = 0; i < pixels; i++) if (region.step[i] >= 0) streams++;
        byte[] payload = new byte[pixels + streams * 4];
        System.arraycopy(region.step, 0, payload, 0, pixels);
        ByteBuffer out = ByteBuffer.wrap(payload, pixels, streams * 4).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < pixels; i++) if (region.step[i] >= 0) out.putInt(Float.floatToRawIntBits(region.area[i]));
        byte[] encoded = ProcessedCache.encode(ProcessedCache.MAGIC_DRAINAGE, REGION_CACHE_VERSION,
                cacheKeyHash, ZOOM, tx, ty, payload, payload.length);
        DiskCache.save(cacheRoot.resolve(tx + "/" + ty + ".drain"), encoded, "drain");
    }

    /** Share of its rain the ground sends on, at one row of points {@value #RAIN_STEP} pixels apart over the window. */
    private void wetness(long originX, long originY, int j, double[] wet) {
        int points = SIDE / RAIN_STEP + 1;
        for (int i = 0; i < points; i++) {
            if (rain == null) { wet[j * points + i] = 1; continue; }
            double mm = rain.millimetres(latitude(originY + j * RAIN_STEP, ZOOM), longitude(originX + i * RAIN_STEP, ZOOM));
            wet[j * points + i] = Double.isNaN(mm) ? 0 : Math.max(0, Math.min(1, (mm - DRY) / (WET - DRY)));
        }
    }

    /**
     * Floods the window from its edge, lowest first: each pixel drains to the pixel the water
     * reached it from ({@code down}, -1 on the edge). Returns the pixels in the order reached, so
     * every pixel comes after the one it drains to.
     */
    static int[] flood(float[] height, int[] down) {
        int n = height.length, side = (int) Math.round(Math.sqrt(n));
        boolean[] reached = new boolean[n];
        int[] order = new int[n];
        // Pixels no higher than the water that reached them fill at its level, before anything
        // higher: they skip the heap and wait in a plain queue, which most of a pit or flat does.
        int[] pit = new int[n];
        float[] water = new float[n];
        long[] heap = new long[4 * side];
        int size = 0, head = 0, tail = 0, popped = 0;
        for (int at = 0; at < n; at++) {
            int x = at % side, y = at / side;
            if (x == 0 || y == 0 || x == side - 1 || y == side - 1) {
                reached[at] = true; down[at] = -1;
                if (size == heap.length) heap = java.util.Arrays.copyOf(heap, size * 2);
                size = push(heap, size, key(height[at], at));
            }
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new MissingTerrainException("Interrupted while flooding drainage");
        }
        while (head < tail || size > 0) {
            if ((popped & 4095) == 0 && Thread.currentThread().isInterrupted()) {
                throw new MissingTerrainException("Interrupted while flooding drainage");
            }
            int at;
            float level;
            if (head < tail) {
                at = pit[head++];
                level = water[at];
            } else {
                long top = heap[0];
                size = pop(heap, size);
                at = (int) top;
                level = level(top);
            }
            order[popped++] = at;
            int x = at % side, y = at / side;
            boolean inside = x > 0 && y > 0 && x < side - 1 && y < side - 1;
            for (int d = 0; d < 8; d++) {
                int nx = x + NX[d], ny = y + NY[d];
                if (!inside && (nx < 0 || ny < 0 || nx >= side || ny >= side)) continue;
                int next = ny * side + nx;
                if (reached[next]) continue;
                reached[next] = true;
                down[next] = at;
                if (height[next] <= level) {
                    water[next] = level;
                    pit[tail++] = next;
                } else {
                    if (size == heap.length) heap = java.util.Arrays.copyOf(heap, size * 2);
                    size = push(heap, size, key(height[next], next));
                }
            }
        }
        return order;
    }

    /** Heap key: the water level, ordered as a signed int, over the pixel, which breaks ties. */
    private static long key(float level, int pixel) {
        int bits = Float.floatToIntBits(level);
        return (long) (bits ^ (bits >> 31 & 0x7FFFFFFF)) << 32 | pixel;
    }

    private static float level(long key) {
        int ordered = (int) (key >> 32);
        return Float.intBitsToFloat(ordered ^ (ordered >> 31 & 0x7FFFFFFF));
    }

    private static int push(long[] heap, int size, long value) {
        int at = size++;
        while (at > 0) {
            int parent = (at - 1) >> 1;
            if (heap[parent] <= value) break;
            heap[at] = heap[parent];
            at = parent;
        }
        heap[at] = value;
        return size;
    }

    private static int pop(long[] heap, int size) {
        long last = heap[--size];
        int at = 0;
        while (true) {
            int child = 2 * at + 1;
            if (child >= size) break;
            if (child + 1 < size && heap[child + 1] < heap[child]) child++;
            if (heap[child] >= last) break;
            heap[at] = heap[child];
            at = child;
        }
        if (size > 0) heap[at] = last;
        return size;
    }

    /** Stream pixels in valleys, with short gaps between them filled and short pieces dropped. */
    static boolean[] keep(float[] height, int[] down, int[] order, float[] area) {
        int n = height.length, side = (int) Math.round(Math.sqrt(n));
        boolean[] stream = new boolean[n], valley = new boolean[n];
        float[] ring = new float[16];
        int[] rx = new int[16], ry = new int[16];
        for (int k = 0; k < 16; k++) {
            rx[k] = (int) Math.round(RING * Math.cos(2 * Math.PI * k / 16));
            ry[k] = (int) Math.round(RING * Math.sin(2 * Math.PI * k / 16));
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new MissingTerrainException("Interrupted while filtering drainage");
        }
        for (int at = 0; at < n; at++) {
            if ((at & 4095) == 0 && Thread.currentThread().isInterrupted()) {
                throw new MissingTerrainException("Interrupted while filtering drainage");
            }
            if (area[at] < STREAM_AREA) continue;
            stream[at] = true;
            int x = at % side, y = at / side;
            if (x < RING || y < RING || x >= side - RING || y >= side - RING) continue;
            for (int k = 0; k < 16; k++) ring[k] = height[(y + ry[k]) * side + x + rx[k]];
            java.util.Arrays.sort(ring);
            valley[at] = (ring[7] + ring[8]) / 2 - height[at] >= VALLEY;
        }
        // Pixels since the last valley pixel upstream, and to the next one downstream.
        int far = Integer.MAX_VALUE / 4;
        int[] up = new int[n], ahead = new int[n];
        java.util.Arrays.fill(up, far);
        for (int k = n - 1; k >= 0; k--) {
            int at = order[k];
            if (!stream[at]) continue;
            if (valley[at]) up[at] = 0;
            int to = down[at];
            if (to >= 0 && stream[to]) up[to] = Math.min(up[to], up[at] + 1);
        }
        for (int k = 0; k < n; k++) {
            int at = order[k];
            if (!stream[at]) continue;
            int to = down[at];
            ahead[at] = valley[at] ? 0 : to >= 0 && stream[to] ? ahead[to] + 1 : far;
        }
        boolean[] kept = new boolean[n];
        for (int at = 0; at < n; at++) kept[at] = stream[at] && (valley[at] || up[at] + ahead[at] <= GAP);
        // Pieces: kept pixels in a row upstream (the longest branch) and downstream.
        int[] above = up, below = ahead;
        java.util.Arrays.fill(above, 0);
        for (int k = n - 1; k >= 0; k--) {
            int at = order[k];
            if (!kept[at]) continue;
            int to = down[at];
            if (to >= 0 && kept[to]) above[to] = Math.max(above[to], above[at] + 1);
        }
        for (int k = 0; k < n; k++) {
            int at = order[k];
            if (!kept[at]) continue;
            int to = down[at];
            below[at] = to >= 0 && kept[to] ? below[to] + 1 : 0;
        }
        for (int at = 0; at < n; at++) if (kept[at] && above[at] + below[at] + 1 < PIECE) kept[at] = false;
        return kept;
    }
}
