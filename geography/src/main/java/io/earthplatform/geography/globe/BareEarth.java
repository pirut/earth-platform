package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

import static io.earthplatform.geography.globe.GridFilters.blur;
import static io.earthplatform.geography.globe.GridFilters.dilate;
import static io.earthplatform.geography.globe.GridFilters.fill;
import static io.earthplatform.geography.globe.GridFilters.sample;
import static io.earthplatform.geography.globe.GridFilters.select;
import static io.earthplatform.geography.globe.GridFilters.weighted;

/**
 * Elevation tiles with the ground under towns brought down to the land it stands on, and the
 * straight edges of forest clearings eased.
 *
 * <p>The composite's radar and stereo surveys outside the United States are surface models: they
 * read the tops of buildings and the trees among them, not the ground. In a city that raised the
 * land tens of metres over kilometres (Tokyo's Marunouchi, 3 m above the sea, reads 25 to 37 m),
 * left building-sized lumps and street-sized grooves, set rivers in deep trenches between banks of
 * rooftops, and building shadows the survey read low left pits. As the world keeps no towns, that
 * ground becomes a smooth guess at the land under them.
 *
 * <p>The guess is made once per zoom {@value #ZOOM} tile, with a margin round it, and every zoom
 * from {@value #FROM_ZOOM} up reads the same guess, so cubes and far terrain agree. It takes the
 * land's broad shape (a weighted blur of the land around, water left out), then the low tenth of
 * what stands above or below that shape within {@value #LOW_METRES} m (streets, yards, squares
 * and rail yards, the lowest of the rooftops), and smooths it. Hills and terraces are broader
 * than that reach and keep their shape; buildings and blocks are narrower and go. A town's weight
 * comes from the share of built-up land around, reaching out past its parks and riverside fields,
 * and fades out over a few hundred metres at its edges, where the ground eases back to the
 * tiles'. Wide water keeps its own lower level, so rivers stay; ponds and the shadows mapped as
 * water lie at the ground's level.
 *
 * <p>The same surveys read forest canopy as ground too. Inside a forest that is a smooth lift a
 * canopy high, nothing to see; but where forest was cleared in blocks it leaves the land in
 * straight-edged plateaus, so the same field also carries {@link ClearingEdges}' correction for
 * them. Away from towns and clearings tiles come back unchanged.
 */
public final class BareEarth implements GlobalElevation.Tiles {
    /** What a world pins to read its ground through this. */
    public static final String ID = "bare-earth-v1";
    /** Zoom the ground is worked out at: about 30 m pixels, as fine as most surface surveys. */
    static final int ZOOM = 12;
    /** Coarsest zoom changed; coarser ones are only read for bathymetry and the open sea. */
    static final int FROM_ZOOM = 11;

    /** Reach of the land's broad shape. */
    static final double TREND_METRES = 300;
    /** Reach within which the low share of the ground is found, wider than a city block. */
    static final double LOW_METRES = 250;
    /** Share of the land within that reach at or under the ground. */
    static final double LOW_SHARE = 0.10;
    /**
     * Share of that low ground within the same reach the ground then takes. The low share alone cuts
     * into land broader than the reach where it bends, as a hill's foot or a valley's shoulder; this
     * gives most of it back while leaving buildings, which only the highest of it would.
     */
    static final double OPEN_SHARE = 0.7;
    /** Reach of the smoothing over the ground found. */
    static final double SMOOTH_METRES = 120;
    /** Reach over which the share of built-up land is taken. */
    static final double BUILT_METRES = 200;
    /** How far a town reaches past its built-up land, over its parks and riverside fields. */
    static final double TOWN_METRES = 600;
    /** Reach of the fade at a town's edge. */
    static final double EDGE_METRES = 250;
    /** Built-up share where the ground starts to change, and where it is wholly the guess. */
    static final double BUILT_FROM = 0.25, BUILT_FULL = 0.60;
    /** Reach over which the land's roughness is taken. */
    static final double ROUGH_METRES = 500;
    /** Metres a pixel stands above or below its smoothing a pixel or two across to count as rough. */
    static final float ROUGH_STEP = 0.5f;
    /**
     * Shares of rough land in a town where the tiles start to read rooftops, and where they wholly
     * do: in Tokyo, Sao Paulo and Rio nine tenths of their built-up land has 0.55 to 0.9; in London
     * and New York, surveys of the bare ground, nine tenths has under 0.25 to 0.45, more only along
     * ridges and cliffs such as the Palisades; Paris 0.1 to 0.4.
     */
    static final double ROUGH_FROM = 0.45, ROUGH_FULL = 0.55;
    /**
     * How much of the land's roughness lies at its finest scale, a pixel across, against the next one
     * up, a few pixels across, where the tiles start to read rooftops and where they wholly do. Hills
     * and valleys are rough too, but mostly broadly; rooftops are rough mostly finely. Built-up land
     * has 0.6 to 0.95 of it in Tokyo, 0.45 to 0.85 in Sao Paulo, Rio and Manaus; 0.2 to 0.4 in
     * London, Paris and the towns of the Black Forest, on surveys of the bare ground; Pennsylvania's
     * valley towns 0.4 to 0.55.
     */
    static final double FINE_FROM = 0.38, FINE_FULL = 0.50;
    /**
     * Slopes of the land's broad shape from which towns' ground keeps the tiles' own, wholly so at the
     * second: on steep ground, as Rio's and Hong Kong's hills, the buildings are a small part of the
     * height and the low share of the ground would cut into the hillside.
     */
    static final double STEEP_FROM = 0.10, STEEP_TO = 0.22;
    /** Height over the sea that the ground is never brought below, unless the tiles' own land is lower. */
    static final double FLOOR_METRES = 1.0;
    /** Reach over which the share of water is taken, and the shares where water starts to keep its own level and wholly does. */
    static final double WATER_METRES = 100, WATER_FROM = 0.4, WATER_FULL = 0.7;

    private static final int SIZE = TerrariumTileSource.TILE_SIZE;
    /** Pixels read round a tile; the filters' reach in pixels is held under it. */
    private static final int MARGIN = 128, SPAN = SIZE + 2 * MARGIN;
    /** A field covers its tile and one pixel round it, for interpolation across tile edges. */
    private static final int CORE = SIZE + 2;
    /**
     * Samples across a field, every other pixel of its cover: the ground is smoothed over several
     * pixels, so this loses nothing and keeps a field to a quarter of the memory.
     */
    static final int GRID = CORE / 2 + 1;
    /** Sampling step, in pixels, of the first look for any built-up land, forest and open land. */
    private static final int SCOUT = 8;
    /** Least share of the first look's samples that must be forest, and open land, for clearings' edges to be looked for. */
    private static final double MIXED = 0.01;
    private static final double EARTH_RADIUS = 6_378_137;

    /** Land cover class at a point, as {@link WorldCoverSource#code} at full detail. */
    @FunctionalInterface
    public interface Cover {
        int code(double latitude, double longitude);

        /** The classes over a grid of latitudes and longitudes, row by row. */
        default void codes(double[] latitudes, double[] longitudes, byte[] out) {
            for (int j = 0; j < latitudes.length; j++)
                for (int i = 0; i < longitudes.length; i++) out[j * longitudes.length + i] = (byte) code(latitudes[j], longitudes[i]);
        }

        /** Starts loading all of the cover over a box together, which {@link #code} would otherwise fetch a piece at a time as it met them. */
        default void prefetch(double south, double west, double north, double east) {}
    }

    /**
     * The guessed ground over one zoom {@value #ZOOM} tile and a pixel round it, with how much
     * the tiles give way to it (0 to 255) and how much water there keeps its own lower level; and
     * the correction taking out clearings' edges ({@link ClearingEdges}): metres to add, and near
     * the edges how much (0 to 255) the land is the smoothed level instead. Either part is null
     * where the tile has none.
     */
    record Field(float[] ground, byte[] weight, byte[] water, float[] delta, float[] smooth, byte[] band) {}
    /** A tile with no town or clearing near it. */
    static final Field NONE = new Field(null, null, null, null, null, null);

    private final GlobalElevation.Tiles tiles;
    private final Cover cover;
    /** Where worked-out fields are kept on disk, or null to keep them in memory only. */
    private final Path cacheRoot;
    /** Non-zero hash of {@code (elevationId, coverVersion)} enabling fast-key disk cache hits before loading inputs. */
    private final long sourceKeyHash;
    private final Dgm5Elevation detailedGround;
    private final int maxFields, maxTiles;
    private final LruMap<Long, Field> fields = new LruMap<>(64);
    private final Map<Long, CompletableFuture<Field>> fieldsInFlight = new ConcurrentHashMap<>();
    /** Recently read tiles at the zooms changed; those left as they were are the source's own arrays. */
    private final LruMap<Long, float[]> changed = new LruMap<>(64);

    /** @param cacheRoot optional disk cache directory for the worked-out fields, or null for memory only */
    public BareEarth(TerrariumTileSource tiles, WorldCoverSource cover, Path cacheRoot) {
        this(tiles, cover, cacheRoot, null, null);
    }

    public BareEarth(TerrariumTileSource tiles, WorldCoverSource cover, Path cacheRoot, Dgm5Elevation detailedGround) {
        this(tiles, cover, cacheRoot, detailedGround, null);
    }

    /**
     * @param sourceKey stable identity of the elevation pin and land-cover version (e.g.
     *                  {@code elevationId + "|" + WorldCoverSource.DATASET_ID}) enabling fast-key
     *                  {@code .field} cache hits before loading tiles or land cover, or null to
     *                  always verify by full input digest
     */
    public BareEarth(TerrariumTileSource tiles, WorldCoverSource cover, Path cacheRoot, Dgm5Elevation detailedGround, String sourceKey) {
        this(tiles, new Cover() {
            @Override public int code(double latitude, double longitude) { return cover.code(latitude, longitude, 0); }
            @Override public void codes(double[] latitudes, double[] longitudes, byte[] out) { cover.codes(latitudes, longitudes, out); }
            @Override public void prefetch(double south, double west, double north, double east) { cover.prefetch(south, west, north, east, 0); }
        }, 160, 256, cacheRoot, detailedGround, sourceKey);
    }

    BareEarth(GlobalElevation.Tiles tiles, Cover cover, int maxFields, int maxTiles) { this(tiles, cover, maxFields, maxTiles, null); }

    BareEarth(GlobalElevation.Tiles tiles, Cover cover, int maxFields, int maxTiles, Path cacheRoot) {
        this(tiles, cover, maxFields, maxTiles, cacheRoot, null, null);
    }

    BareEarth(GlobalElevation.Tiles tiles, Cover cover, int maxFields, int maxTiles, Path cacheRoot, Dgm5Elevation detailedGround) {
        this(tiles, cover, maxFields, maxTiles, cacheRoot, detailedGround, null);
    }

    BareEarth(GlobalElevation.Tiles tiles, Cover cover, int maxFields, int maxTiles, Path cacheRoot, Dgm5Elevation detailedGround, String sourceKey) {
        this.tiles = tiles;
        this.cover = cover;
        this.cacheRoot = cacheRoot;
        this.sourceKeyHash = ProcessedCache.hash64(sourceKey);
        this.detailedGround = detailedGround;
        this.maxFields = maxFields;
        this.maxTiles = maxTiles;
    }

    @Override public float[] tile(int zoom, int x, int y) {
        if (zoom < FROM_ZOOM) return tiles.tile(zoom, x, y);
        long key = (long) zoom << 58 | (long) x << 29 | y;
        synchronized (changed) {
            float[] hit = changed.get(key);
            if (hit != null) return hit;
        }
        early(zoom, x, y);
        float[] source = tiles.tile(zoom, x, y);
        float[] out;
        try {
            out = apply(source, zoom, x, y);
        } catch (MissingTerrainException missing) {
            throw missing;
        } catch (RuntimeException broken) {
            // A bug here must not leave a hole in the world: the tile goes on with its roofs.
            TerrariumTileSource.warnOnce(ID, "Bare earth failed on tile " + zoom + "/" + x + "/" + y + "; using the tile as it is", broken);
            out = source;
        }
        // DGM5 measures the ground directly. Apply it after correcting survey tiles that include roofs.
        if (detailedGround != null && detailedGround.covers(zoom, x, y)) {
            if (out == source) out = source.clone();
            detailedGround.refine(zoom, x, y, out);
        }
        // Kept whether or not it changed, so a tile beside a town is looked over only once.
        synchronized (changed) {
            changed.putAndTrim(key, out, maxTiles);
        }
        return out;
    }

    /**
     * Starts working out the fields a tile will be laid under, beside the tile's own read rather than after it: a
     * field reads the land cover and nine tiles round it, and on a first visit a tile that had waited seconds on its
     * own downloads then waited as long again on its field's.
     */
    private void early(int zoom, int x, int y) {
        int across = 1 << ZOOM;
        double scale = Math.scalb(1.0, ZOOM - zoom);
        int span = Math.max(1, (int) Math.ceil(SIZE * scale / SIZE));
        int fx0 = (int) Math.floor(x * SIZE * scale / SIZE), fy0 = (int) Math.floor(y * SIZE * scale / SIZE);
        for (int j = 0; j < span; j++) for (int i = 0; i < span; i++) {
            int fx = Math.floorMod(fx0 + i, across), fy = Math.min(across - 1, fy0 + j);
            long key = (long) fx << 32 | fy;
            synchronized (fields) { if (fields.get(key) != null) continue; }
            if (fieldsInFlight.containsKey(key)) continue;
            // A failure here is apply()'s to meet: it asks for the field again.
            Thread.ofVirtual().start(MemoryPressure.wrapChild(() -> { try { field(fx, fy); } catch (RuntimeException later) { } }));
        }
    }

    /** The tile with the ground under towns in place of its own, or the tile itself where none lies. */
    private float[] apply(float[] source, int zoom, int x, int y) {
        int across = 1 << ZOOM;
        double scale = Math.scalb(1.0, ZOOM - zoom);
        // The zoom-12 tiles this one spans: one, or for zoom 11 a square of four.
        int span = Math.max(1, (int) Math.ceil(SIZE * scale / SIZE));
        int fx0 = (int) Math.floor(x * SIZE * scale / SIZE), fy0 = (int) Math.floor(y * SIZE * scale / SIZE);
        Field[] near = new Field[span * span];
        boolean any = false;
        for (int j = 0; j < span; j++) for (int i = 0; i < span; i++) {
            Field field = field(Math.floorMod(fx0 + i, across), Math.min(across - 1, fy0 + j));
            near[j * span + i] = field;
            any |= field != NONE;
        }
        if (!any) return source;
        float[] out = source.clone();
        boolean touched = false;
        for (int py = 0; py < SIZE; py++) {
            // Pixel centres in zoom-12 pixels, from the corner of the first field's tile.
            double v = ((double) y * SIZE + py + 0.5) * scale - 0.5 - (double) fy0 * SIZE;
            int fj = Math.min(span - 1, Math.max(0, (int) Math.floor(v / SIZE)));
            double fv = v - fj * SIZE + 1;
            for (int px = 0; px < SIZE; px++) {
                int i = py * SIZE + px;
                float metres = source[i];
                // Open sea is left for the bathymetry.
                if (metres == 0f) continue;
                double u = ((double) x * SIZE + px + 0.5) * scale - 0.5 - (double) fx0 * SIZE;
                int fi = Math.min(span - 1, Math.max(0, (int) Math.floor(u / SIZE)));
                Field field = near[fj * span + fi];
                if (field == NONE) continue;
                double fu = (u - fi * SIZE + 1) / 2, gv = fv / 2;
                int a = Math.min(GRID - 2, Math.max(0, (int) Math.floor(fu))), b = Math.min(GRID - 2, Math.max(0, (int) Math.floor(gv)));
                double tx = Math.min(1, Math.max(0, fu - a)), ty = Math.min(1, Math.max(0, gv - b));
                int at = b * GRID + a;
                double land = metres;
                if (field.delta != null) {
                    double band = lerp(field.band, at, tx, ty) / 255.0;
                    land = (metres + lerp(field.delta, at, tx, ty)) * (1 - band) + lerp(field.smooth, at, tx, ty) * band;
                }
                if (field.ground != null) {
                    double w = lerp(field.weight, at, tx, ty) / 255.0;
                    if (w > 0) {
                        double ground = lerp(field.ground, at, tx, ty), keep = lerp(field.water, at, tx, ty) / 255.0;
                        double target = keep * Math.min(land, ground) + (1 - keep) * ground;
                        land += (target - land) * w;
                    }
                }
                // Never lower than the tiles' own land or a little over the sea, whichever is lower: low coasts and
                // islands stay above the water beside them.
                land = Math.max(land, Math.min(metres, FLOOR_METRES));
                float value = (float) land;
                if (value == metres) continue;
                out[i] = value == 0f ? Math.ulp(0f) : value;
                touched = true;
            }
        }
        return touched ? out : source;
    }

    private static double lerp(float[] values, int at, double tx, double ty) {
        return (values[at] * (1 - tx) + values[at + 1] * tx) * (1 - ty) + (values[at + GRID] * (1 - tx) + values[at + GRID + 1] * tx) * ty;
    }

    private static double lerp(byte[] values, int at, double tx, double ty) {
        return ((values[at] & 0xFF) * (1 - tx) + (values[at + 1] & 0xFF) * tx) * (1 - ty)
                + ((values[at + GRID] & 0xFF) * (1 - tx) + (values[at + GRID + 1] & 0xFF) * tx) * ty;
    }

    /** The field of a zoom-12 tile, worked out once and shared by threads asking at the same time. */
    Field field(int x, int y) {
        long key = (long) x << 32 | y;
        synchronized (fields) {
            Field hit = fields.get(key);
            if (hit != null) return hit;
        }
        TickShare.giveWay();
        CompletableFuture<Field> mine = new CompletableFuture<>();
        CompletableFuture<Field> shared = fieldsInFlight.putIfAbsent(key, mine);
        if (shared == null) {
            try {
                Field field = compute(x, y);
                synchronized (fields) {
                    fields.putAndTrim(key, field, maxFields);
                }
                mine.complete(field);
            } catch (Throwable failure) {
                mine.completeExceptionally(failure);
            } finally {
                fieldsInFlight.remove(key, mine);
            }
            shared = mine;
        }
        try {
            return DataWaits.get(shared);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted working out the ground of tile " + ZOOM + "/" + x + "/" + y);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new MissingTerrainException("Ground of tile " + ZOOM + "/" + x + "/" + y + " failed: " + failed.getCause());
        }
    }

    /** The latitude of each row and the longitude of each column of the window whose corner is at {@code gx0, gy0}. */
    private static void centres(long size, long gx0, long gy0, double[] latitude, double[] longitude) {
        for (int k = 0; k < SPAN; k++) {
            double row = Math.max(0, Math.min(size - 1, gy0 + k)) + 0.5;
            latitude[k] = Mercator.latitude(row, size);
            double column = Math.floorMod(gx0 + k, size) + 0.5;
            longitude[k] = column / size * 360 - 180;
        }
    }

    /** A sparse look at the window's land cover: how many samples are built up, forest and open land, and how many were taken. */
    private int[] scout(double[] latitude, double[] longitude) {
        int built = 0, forest = 0, open = 0, samples = 0;
        for (int j = SCOUT / 2; j < SPAN; j += SCOUT)
            for (int i = SCOUT / 2; i < SPAN; i += SCOUT) {
                int c = cover.code(latitude[j], longitude[i]);
                samples++;
                if (c == WorldCoverSource.BUILT_UP) built++;
                else if (c == WorldCoverSource.TREE_COVER) forest++;
                else if (c == WorldCoverSource.GRASSLAND || c == WorldCoverSource.CROPLAND || c == WorldCoverSource.SHRUBLAND
                        || c == WorldCoverSource.BARE) open++;
            }
        return new int[] {built, forest, open, samples};
    }

    /** A read of each tile the window lies over, in the order its rows meet them. */
    private java.util.List<Runnable> windowTiles(long size, long gx0, long gy0) {
        java.util.Set<Long> wanted = new java.util.LinkedHashSet<>();
        for (int j = 0; j < SPAN; ) {
            long gy = Math.max(0, Math.min(size - 1, gy0 + j));
            for (int i = 0; i < SPAN; ) {
                long gx = Math.floorMod(gx0 + i, size);
                wanted.add((gx >> 8) << 32 | gy >> 8);
                i += (int) Math.min(SPAN - i, SIZE - (gx & 255));
            }
            j += (int) Math.min(SPAN - j, SIZE - (gy & 255));
        }
        java.util.List<Runnable> reads = new java.util.ArrayList<>(wanted.size());
        for (long tile : wanted) reads.add(() -> tiles.tile(ZOOM, (int) (tile >> 32), (int) tile));
        return reads;
    }

    /** Copies the window out of its tiles, each row in runs: it spans at most four tiles each way. */
    private boolean copy(long size, long gx0, long gy0, float[] dem) {
        var inputs = new GlobalElevation.Inputs();
        for (int j = 0; j < SPAN; j++) {
            long gy = Math.max(0, Math.min(size - 1, gy0 + j));
            for (int i = 0; i < SPAN; ) {
                long gx = Math.floorMod(gx0 + i, size);
                int run = (int) Math.min(SPAN - i, SIZE - (gx & 255));
                float[] tile = inputs.read(tiles, ZOOM, (int) (gx >> 8), (int) (gy >> 8));
                System.arraycopy(tile, (int) ((gy & 255) * SIZE + (gx & 255)), dem, j * SPAN + i, run);
                i += run;
            }
        }
        return inputs.clean;
    }

    /** Works out a tile's field from the tiles and land cover round it. */
    private Field compute(int tileX, int tileY) {
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(ZOOM + "/" + tileX + "/" + tileY + ".field");
        // Fast-key disk cache lookup by (elevationId, coverVersion, tx, ty) BEFORE loading all 9 z12 tiles,
        // 262k WorldCover pixels, and hashing 524k inputs.
        if (cached != null && sourceKeyHash != 0L) {
            Field fast = BareEarthCache.readBySourceKey(cached, sourceKeyHash, tileX, tileY);
            if (fast != null) return fast;
        }
        long size = (long) SIZE << ZOOM;
        long gx0 = (long) tileX * SIZE - MARGIN, gy0 = (long) tileY * SIZE - MARGIN;
        // This method waits on downloads between its steps, and each step's loop is in a method of its own that
        // does not (see UsgsElevation's read for why a loop and a wait keep apart).
        double[] latitude = new double[SPAN], longitude = new double[SPAN];
        centres(size, gx0, gy0, latitude, longitude);
        // The cover's pieces under the window all at once: the first look below meets every one of them, and one
        // after another they were most of what a new place's first tiles waited on. Not across the date line,
        // where the window's west lies east of its east; there they come as they are met.
        if (longitude[0] < longitude[SPAN - 1]) {
            try { cover.prefetch(latitude[SPAN - 1], longitude[0], latitude[0], longitude[SPAN - 1]); }
            catch (RuntimeException later) { /* the look below meets it */ }
        }
        // A first, sparse look: most of the world has no town within reach, and much no forest beside open land.
        int[] seen = scout(latitude, longitude);
        int built = seen[0], forest = seen[1], open = seen[2], samples = seen[3];
        boolean towns = built >= 2, clearings = forest >= MIXED * samples && open >= MIXED * samples;
        if (!towns && !clearings) {
            if (cached != null && sourceKeyHash != 0L) {
                DiskCache.save(cached, BareEarthCache.write(NONE, 0L, sourceKeyHash, tileX, tileY), "field");
            }
            return NONE;
        }

        int n = SPAN * SPAN;
        float[] dem = new float[n];
        byte[] code = new byte[n];
        cover.codes(latitude, longitude, code);
        // The window's tiles, nine as a rule, read together rather than each as the rows below come to it.
        java.util.List<Runnable> reads = windowTiles(size, gx0, gy0);
        if (reads.size() > 1) RangeFiles.all(reads);
        boolean complete = copy(size, gx0, gy0, dem);
        double metres = 2 * Math.PI * EARTH_RADIUS * Math.cos(Math.toRadians(latitude[SPAN / 2])) / size;
        if (cached == null || !complete) return compute(dem, code, metres, towns, clearings);
        // Kept with a digest of what it was worked out from, so a field is never read back over changed tiles or cover.
        long digest = BareEarthCache.digest(dem, code);
        Field field = BareEarthCache.read(cached, digest, sourceKeyHash, tileX, tileY);
        if (field != null) {
            // Upgrade legacy v2 files in place to v3 fast-key format when a source key is active.
            if (sourceKeyHash != 0L) DiskCache.save(cached, BareEarthCache.write(field, digest, sourceKeyHash, tileX, tileY), "field");
            return field;
        }
        field = compute(dem, code, metres, towns, clearings);
        DiskCache.save(cached, BareEarthCache.write(field, digest, sourceKeyHash, tileX, tileY), "field");
        return field;
    }

    /** Pixels across the half-detail grid the smooth fields are worked out on. */
    private static final int HALF = SPAN / 2;
    /** Most half pixels the clearing steps are worked out round a field, so their square stays inside the window. */
    static final int MAX_PAD = Math.min((MARGIN - 1) / 2, HALF - (MARGIN - 1) / 2 - (GRID + 2));

    /**
     * A field from a window's metres and land cover classes, {@code metres} a pixel across. The
     * land's broad shape and the town and water shares are smooth, so they are worked out at half
     * detail; only the low share of the ground needs every pixel.
     */
    static Field compute(float[] dem, byte[] code, double metres, boolean towns, boolean clearings) {
        boolean[] dry = new boolean[SPAN * SPAN];
        for (int at = 0; at < dry.length; at++) {
            int c = code[at] & 0xFF;
            dry[at] = !(c == WorldCoverSource.WATER || c == WorldCoverSource.NO_DATA || dem[at] == 0f);
        }
        float[] delta = null, smooth = null;
        byte[] band = null;
        if (clearings) {
            // At half detail, as the town's shares are: a half pixel is the mean of its dry pixels.
            float[] half = new float[HALF * HALF];
            boolean[] land = new boolean[HALF * HALF], wet = new boolean[HALF * HALF];
            int[] count = new int[HALF * HALF];
            for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) {
                int at = j * SPAN + i, cell = (j >> 1) * HALF + (i >> 1), c = code[at] & 0xFF;
                if (c == WorldCoverSource.WATER || c == WorldCoverSource.WETLAND) wet[cell] = true;
                if (dry[at]) { half[cell] += dem[at]; count[cell]++; }
            }
            for (int cell = 0; cell < half.length; cell++) {
                land[cell] = count[cell] >= 2;
                half[cell] = count[cell] > 0 ? half[cell] / count[cell] : 0;
            }
            // Field point i lies at half pixel 63.25 + i; the steps are worked out that far round the field and their fade's reach.
            double coarse = 2 * metres;
            // The square may reach no further than the half-detail window on either side: from 53 degrees
            // north or south, where pixels are small enough for the fade to want more, it is cut there.
            int pad = Math.min(MAX_PAD, (int) Math.round(5 * ClearingEdges.DECAY_METRES / coarse));
            int from = (MARGIN - 1) / 2 - pad, side = GRID + 2 + 2 * pad;
            ClearingEdges.Steps steps = ClearingEdges.find(half, land, wet, HALF, coarse, from, side);
            if (steps != null) {
                delta = new float[GRID * GRID];
                smooth = new float[GRID * GRID];
                band = new byte[GRID * GRID];
                for (int j = 0; j < GRID; j++) for (int i = 0; i < GRID; i++) {
                    int cell = j * GRID + i;
                    double x = (MARGIN - 1 + 2 * i + 0.5) / 2 - 0.5 - from, y = (MARGIN - 1 + 2 * j + 0.5) / 2 - 0.5 - from;
                    delta[cell] = sample(steps.delta(), side, x, y);
                    smooth[cell] = sample(steps.smooth(), side, x, y);
                    band[cell] = (byte) Math.round(255 * sample(steps.band(), side, x, y));
                }
            }
        }
        Field town = towns ? town(dem, code, dry, metres) : null;
        if (town == null && delta == null) return NONE;
        return town == null ? new Field(null, null, null, delta, smooth, band)
                : new Field(town.ground, town.weight, town.water, delta, smooth, band);
    }

    /** The ground under towns, or null where there's none. */
    private static Field town(float[] dem, byte[] code, boolean[] dry, double metres) {
        int n = HALF * HALF;
        float[] land = new float[n], built = new float[n], water = new float[n], height = new float[n];
        for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) {
            int at = j * SPAN + i, half = (j >> 1) * HALF + (i >> 1), c = code[at] & 0xFF;
            if (!dry[at]) { water[half] += 0.25f; continue; }
            land[half] += 0.25f;
            height[half] += 0.25f * dem[at];
            if (c == WorldCoverSource.BUILT_UP) built[half] += 0.25f;
        }
        // How rough the land is a pixel or two across: rooftops, streets and treetops in a surface model, next to
        // nothing in a survey of the bare ground, as most of the United States', England's and the Netherlands' are.
        // A share of rough pixels rather than a mean, so the few along a ridge or an embankment don't count for much.
        float[] smoothed = dem.clone(), broader = dem.clone();
        blur(smoothed, SPAN, SPAN, 1);
        blur(broader, SPAN, SPAN, 3);
        float[] rough = new float[n], fine = new float[n], broad = new float[n];
        for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) {
            int at = j * SPAN + i, half = (j >> 1) * HALF + (i >> 1);
            if (!dry[at]) continue;
            float finest = Math.abs(dem[at] - smoothed[at]);
            if (finest > ROUGH_STEP) rough[half] += 0.25f;
            fine[half] += 0.25f * finest;
            broad[half] += 0.25f * Math.abs(smoothed[at] - broader[at]);
        }
        double coarse = 2 * metres;
        int town = Math.min(24, (int) Math.round(TOWN_METRES / coarse)), edge = reach(EDGE_METRES, coarse);
        // The town's weight: the share of built-up land, out past parks and riverside fields, faded at the edge.
        float[] share = weighted(built, land, HALF, reach(BUILT_METRES, coarse), 0f);
        share = spread(share, land, HALF, town);
        blur(share, HALF, HALF, edge);
        for (int i = 0; i < n; i++) if (land[i] > 0) { rough[i] /= land[i]; fine[i] /= land[i]; broad[i] /= land[i]; }
        rough = weighted(rough, land, HALF, reach(ROUGH_METRES, coarse), 0f);
        fine = weighted(fine, land, HALF, reach(ROUGH_METRES, coarse), 0f);
        broad = weighted(broad, land, HALF, reach(ROUGH_METRES, coarse), 0f);
        // A fraction of a metre added below, so near-flat land doesn't read as finely rough from its noise.
        for (int i = 0; i < n; i++) fine[i] /= broad[i] + 0.3f;
        blur(water, HALF, HALF, reach(WATER_METRES, coarse));
        // The land's broad shape, from land alone ({@code height} holds land-weighted sums, as the blur wants).
        for (int i = 0; i < n; i++) if (land[i] > 0) height[i] /= land[i];
        float[] trend = weighted(height, land, HALF, reach(TREND_METRES, coarse), Float.NaN);

        // The low share of the land round each pixel over that shape, where the field and its smoothing reach.
        int low = Math.max(1, Math.min(24, (int) Math.round(LOW_METRES / metres))), smooth = reach(SMOOTH_METRES, metres);
        int from = MARGIN - 1 - 3 * smooth - 2, to = MARGIN - 1 + CORE + 3 * smooth + 2, side = to - from;
        float[] base = new float[side * side];
        for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
            float t = sample(trend, HALF, (from + i + 0.5) / 2 - 0.5, (from + j + 0.5) / 2 - 0.5);
            base[j * side + i] = Float.isNaN(t) ? dem[(from + j) * SPAN + from + i] : t;
        }
        // The town's weight first: where it has none, the ground isn't needed, and most tiles with a few
        // built-up pixels have none.
        byte[] w = new byte[GRID * GRID], keep = new byte[GRID * GRID];
        boolean[] need = new boolean[side * side];
        boolean any = false;
        int offset = MARGIN - 1 - from;
        for (int j = 0; j < GRID; j++) for (int i = 0; i < GRID; i++) {
            int cell = j * GRID + i;
            double hx = (MARGIN - 1 + 2 * i + 0.5) / 2 - 0.5, hy = (MARGIN - 1 + 2 * j + 0.5) / 2 - 0.5;
            double weight = step((sample(share, HALF, hx, hy) - BUILT_FROM) / (BUILT_FULL - BUILT_FROM))
                    * step((sample(rough, HALF, hx, hy) - ROUGH_FROM) / (ROUGH_FULL - ROUGH_FROM))
                    * step((sample(fine, HALF, hx, hy) - FINE_FROM) / (FINE_FULL - FINE_FROM))
                    * step((STEEP_TO - slope(trend, hx, hy, coarse)) / (STEEP_TO - STEEP_FROM));
            w[cell] = (byte) Math.round(255 * weight);
            keep[cell] = (byte) Math.round(255 * step((sample(water, HALF, hx, hy) - WATER_FROM) / (WATER_FULL - WATER_FROM)));
            if (w[cell] != 0) { any = true; need[(2 * j + offset) * side + 2 * i + offset] = true; }
        }
        if (!any) return null;
        // The ground where the weighted points and their smoothing reach, with a pixel or two over for the fill between.
        need = dilate(need, side, 3 * smooth + 4);
        float[] ground = lowShare(dem, dry, base, from, side, low, need);
        blur(ground, side, side, smooth);
        float[] g = new float[GRID * GRID];
        for (int j = 0; j < GRID; j++) for (int i = 0; i < GRID; i++) g[j * GRID + i] = ground[(2 * j + offset) * side + 2 * i + offset];
        return new Field(g, w, keep, null, null, null);
    }

    /** Slope, rise over run, of the land's broad shape at a half-detail position {@code metres} a pixel across; 0 where it is unknown. */
    private static double slope(float[] trend, double x, double y, double metres) {
        double dx = sample(trend, HALF, x + 1, y) - sample(trend, HALF, x - 1, y), dy = sample(trend, HALF, x, y + 1) - sample(trend, HALF, x, y - 1);
        double slope = Math.hypot(dx, dy) / (2 * metres);
        return Double.isNaN(slope) ? 0 : slope;
    }

    /** Box radius for a three-pass blur reaching about {@code reach} metres. */
    private static int reach(double reach, double metres) { return Math.max(1, Math.min(20, (int) Math.round(reach / metres / 1.7))); }

    private static double step(double t) {
        t = Math.min(1, Math.max(0, t));
        return t * t * (3 - 2 * t);
    }

    /**
     * The ground over a {@code side}-pixel square of the window from {@code from}: {@code base}, the
     * land's shape there, plus the {@link #LOW_SHARE} quantile of the dry land's height over it within
     * {@code radius}. A pixel with too little land round it keeps the shape. Worked out every other
     * pixel and filled between, as the blur after it smooths finer steps anyway. Only pixels marked in
     * {@code need} are worked out; the rest keep the shape.
     */
    private static float[] lowShare(float[] dem, boolean[] dry, float[] base, int from, int side, int radius, boolean[] need) {
        int stride = radius >= 6 ? 2 : 1;
        // The opening reads the low share within its reach round each pixel it works out.
        boolean[] reached = dilate(need, side, radius + 2);
        float[] scratch = new float[(2 * radius + 1) * (2 * radius + 1)];
        float[] offsets = new float[side * side];
        int least = Math.max(8, scratch.length / 8);
        for (int j = 0; j < side; j += stride) for (int i = 0; i < side; i += stride) {
            if (!reached[j * side + i]) continue;
            int count = 0;
            for (int q = Math.max(0, j - radius); q <= Math.min(side - 1, j + radius); q++) {
                int row = (from + q) * SPAN + from, own = q * side;
                for (int p = Math.max(0, i - radius); p <= Math.min(side - 1, i + radius); p++)
                    if (dry[row + p]) scratch[count++] = dem[row + p] - base[own + p];
            }
            offsets[j * side + i] = count < least ? 0 : select(scratch, count, (int) (LOW_SHARE * (count - 1)));
        }
        fill(offsets, side, stride);
        if (OPEN_SHARE > 0) {
            // Then the high share of that within the same reach, which gives back the shape of land broader than
            // the reach, as a hill's foot or a valley's shoulder, that the low share alone cut into.
            float[] opened = new float[side * side];
            for (int j = 0; j < side; j += stride) for (int i = 0; i < side; i += stride) {
                if (!need[j * side + i]) continue;
                int count = 0;
                for (int q = Math.max(0, j - radius); q <= Math.min(side - 1, j + radius); q++)
                    for (int p = Math.max(0, i - radius); p <= Math.min(side - 1, i + radius); p++)
                        scratch[count++] = offsets[q * side + p] + base[q * side + p] - base[j * side + i];
                opened[j * side + i] = select(scratch, count, (int) (OPEN_SHARE * (count - 1)));
            }
            fill(opened, side, stride);
            // It gives back, never adds: no higher than the tiles' own land, or the low share where that is lower
            // still (a shadow pit), so it doesn't fill a valley narrower than the reach.
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                int at = j * side + i;
                float own = dem[(from + j) * SPAN + from + i] - base[at];
                opened[at] = Math.min(opened[at], Math.max(offsets[at], own));
            }
            offsets = opened;
        }
        for (int i = 0; i < offsets.length; i++) offsets[i] += base[i];
        return offsets;
    }

    /**
     * The most of a share within {@code radius} steps over land: a town reaches out over its own
     * parks and fields, but not across a bay or lagoon to an island or the far shore, which have
     * towns of their own if they're built up.
     */
    private static float[] spread(float[] a, float[] land, int width, int radius) {
        float[] out = a.clone(), next = new float[a.length];
        for (int step = 0; step < radius; step++) {
            for (int j = 0; j < width; j++) for (int i = 0; i < width; i++) {
                int at = j * width + i;
                float most = out[at];
                if (land[at] >= 0.5f)
                    for (int dj = Math.max(0, j - 1); dj <= Math.min(width - 1, j + 1); dj++)
                        for (int di = Math.max(0, i - 1); di <= Math.min(width - 1, i + 1); di++)
                            if (land[dj * width + di] >= 0.5f) most = Math.max(most, out[dj * width + di]);
                next[at] = most;
            }
            float[] t = out; out = next; next = t;
        }
        return out;
    }
}
