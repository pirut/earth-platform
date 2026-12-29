package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * National lidar ground models as <a href="https://mapterhorn.com">Mapterhorn</a> merges them into one
 * set of Web Mercator tiles, laid over the Terrarium composite, dataset id {@value #DATASET_ID}. Not
 * read by any world yet.
 *
 * <p>Mapterhorn adds no licence of its own: each survey keeps the one it came with. So the layer reads
 * only the zoom-12 tiles listed in {@code mapterhorn-v1.txt}, where every survey is one we may use and
 * together they reach all of the land. {@code geography/tools/mapterhorn-areas.py} makes the list, and
 * checks it against later releases. Nothing that lies even partly outside the list is asked for.
 *
 * <p>Its tiles have 512 pixels, so one of zoom 14 holds just the pixels of four of the composite's zoom
 * 15, its finest: a tile takes a quarter of the source tile one zoom coarser, pixel for pixel. Tiles of
 * zoom 12 and 11 take means of the source's pixels, as its own coarser tiles do. Zoom {@value #MIN_ZOOM}
 * is the coarsest {@link BareEarth} changes: it finds rooftops in zoom 12, where this layer has none left,
 * so a zoom 11 without the layer would keep them. Mapterhorn's finer zooms hold more than this grid can show.
 *
 * <p>What a pixel takes depends only on where it lies, never on its tile, so neighbours and zooms agree.
 * Along the edge of the list the source eases in over {@link #EDGE} of a zoom-12 tile, some 400 m in
 * Germany. At the shore it does not ease: the composite's false heights would come back along it.
 *
 * <p>A listed tile the server lacks (404) leaves the composite. Any other answer that is not a sound tile
 * fails the places that need it until it is asked for again, and nothing else.
 */
public final class MapterhornElevation implements ElevationLayer, AutoCloseable {
    public static final String DATASET_ID = "mapterhorn-v1";
    public static final String ATTRIBUTION = """
        Ground heights: merged by Mapterhorn (https://mapterhorn.com/attribution), resampled and blended by Earth Platform, from
        Austria: BEV - Bundesamt für Eich- und Vermessungswesen; geoland.at; Land Burgenland; Land Oberösterreich; Land Salzburg (CC BY 4.0);
        Czechia: ČÚZK - Land Survey Office (CC BY 4.0);
        Denmark: Klimadatastyrelsen, Danmarks Højdemodel (CC BY 4.0);
        Finland: National Land Survey of Finland, Elevation model 2 m, 2025 (CC BY 4.0);
        Germany: Datenquelle: LGL, www.lgl-bw.de, dl-de/by-2-0; Bayerische Vermessungsverwaltung - www.geodaten.bayern.de (CC BY 4.0);
        Geoportal Berlin (dl-de/zero-2-0); © GeoBasis-DE/LGB, dl-de/by-2-0; Landesamt GeoInformation Bremen (CC BY 4.0);
        Freie und Hansestadt Hamburg, Landesbetrieb Geoinformation und Vermessung, dl-de/by-2-0; Hessische Verwaltung für Bodenmanagement
        und Geoinformation (dl-de/zero-2-0); © GeoBasis-DE/M-V 2025 (CC BY 4.0); LGLN 2025 (CC BY 4.0); Geobasis NRW (dl-de/zero-2-0);
        © GeoBasis-DE / LVermGeoRP 2025, dl-de/by-2-0; © GeoBasis DE/LVGL-SL 2025, dl-de/by-2-0; GeoSN, dl-de/by-2-0;
        © GeoBasis-DE / LVermGeo ST, dl-de/by-2-0; © GeoBasis-DE/LVermGeo SH/CC BY 4.0; © GDI-Th, dl-de/by-2-0;
        Luxembourg: Administration du cadastre et de la topographie (CC0);
        New Zealand: sourced from the LINZ Data Service and licensed for reuse under CC BY 4.0;
        Norway: © Kartverket (CC BY 4.0);
        Spain: MDT02, MDT05 and LiDAR 3rd coverage, CC BY 4.0 scne.es;
        sea and lakes: Copernicus DEM GLO-30.
        """;
    public static final URI TILES = URI.create("https://tiles.mapterhorn.com/");
    public static final int MIN_ZOOM = 11;
    private static final int SIZE = TerrariumTileSource.TILE_SIZE, CELL_ZOOM = TileCoverage.CELL_ZOOM;
    /** Pixels along a source tile's side. */
    static final int SOURCE_SIZE = 2 * SIZE;
    /** The part of a listed tile, from an edge with one not listed, over which the source eases in. */
    static final double EDGE = 1.0 / 16;
    /** Metres the source must read where the composite has exactly 0 for that 0 to be a void, not sea. */
    private static final double VOID_ABOVE_SEA = UsgsElevation.VOID_ABOVE_SEA;
    /** No ground lies outside these; a value that does is damage. */
    private static final float LOWEST = -500, HIGHEST = 9000;
    /** The most damaged pixels a tile is mended from; one with more is not used. */
    private static final int MOST_DAMAGED = SOURCE_SIZE * SOURCE_SIZE / 100;
    private static final int MAX_BYTES = 4 << 20;
    private static final String WHAT = "Mapterhorn elevation";
    private static final TileCoverage AREAS = TileCoverage.load("mapterhorn-v1.txt");
    /** How long a place waits before a tile that was refused or unsound is asked for again. */
    private static final long REFUSED_NANOS = Duration.ofSeconds(30).toNanos();

    private final URI base;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final RangeFiles files;
    private final int kept;
    private final LruMap<String, float[]> memory = new LruMap<>(32);
    private final Map<String, CompletableFuture<float[]>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Long> refusedUntil = new ConcurrentHashMap<>();

    /** One of Mapterhorn's tiles. */
    record Piece(int zoom, int x, int y) {
        String file() { return zoom + "/" + x + "/" + y; }
    }

    /**
     * What the layer has for a tile.
     *
     * @param metres its heights, NaN where the source has none; null for none at all
     * @param shares how much of them each pixel takes, or null for all
     * @param whole  whether they alone decide every pixel
     */
    private record Readings(float[] metres, float[] shares, boolean whole) {
        static final Readings NONE = new Readings(null, null, false);
    }

    /**
     * @param base             URI prefix of the tiles, {@link #TILES}
     * @param cacheRoot        optional disk cache directory, or null for memory only
     * @param allowNetwork     false reads only the disk cache
     * @param maxTilesInMemory decoded source tiles kept (1 MiB each)
     */
    public MapterhornElevation(URI base, Path cacheRoot, boolean allowNetwork, int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("Mapterhorn base URI must end with /");
        if (maxTilesInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid Mapterhorn source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.base = base;
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.kept = maxTilesInMemory;
        this.files = new RangeFiles(WHAT, DATASET_ID, "earth-mapterhorn-io", maxConcurrentTransfers, timeout);
    }

    @Override public String id() { return DATASET_ID; }
    @Override public boolean usesPrefetch() { return false; }
    @Override public boolean covers(int zoom, int x, int y) { return zoom >= MIN_ZOOM && AREAS.covers(zoom, x, y); }

    @Override public Object plan(int zoom, int x, int y) { return read(zoom, x, y); }

    /** Low ground is left out: there the composite's sea and sea bed may stay, as {@link #refine} finds them. */
    @Override public boolean replaces(Supplier<Object> plan) { return plan.get() instanceof Readings ahead && ahead.whole; }

    @Override public void refine(int zoom, int x, int y, float[] values) { refine(zoom, x, y, values, null); }

    @Override public void refine(int zoom, int x, int y, float[] values, Object plan) {
        Readings readings = plan instanceof Readings ahead ? ahead : read(zoom, x, y);
        if (readings.metres == null) return;
        for (int at = 0; at < values.length; at++) {
            float metres = readings.metres[at], own = values[at], share = readings.shares == null ? 1 : readings.shares[at];
            if (Float.isNaN(metres) || share <= 0) continue;
            // The source has no bathymetry, and exactly 0 is open sea to the generator: both stay, but for a void of 0 high inland.
            if (own < 0 && metres <= 0 || own == 0 && metres < VOID_ABOVE_SEA) continue;
            float result = share == 1 ? metres : own + share * (metres - own);
            values[at] = result == 0 ? Float.MIN_VALUE : result;
        }
    }

    /** The source tiles a tile reads: one, or for zoom 11 at the edge of the list one for each listed quarter. */
    static List<Piece> pieces(TileCoverage areas, int zoom, int x, int y) {
        if (zoom > CELL_ZOOM) return List.of(new Piece(zoom - 1, x >> 1, y >> 1));
        if (zoom == CELL_ZOOM) return List.of(new Piece(zoom, x, y));
        List<Piece> pieces = new ArrayList<>();
        for (int dy = 0; dy <= 1; dy++) for (int dx = 0; dx <= 1; dx++)
            if (areas.covers(CELL_ZOOM, 2 * x + dx, 2 * y + dy)) pieces.add(new Piece(CELL_ZOOM, 2 * x + dx, 2 * y + dy));
        return pieces.size() == 4 ? List.of(new Piece(zoom, x, y)) : pieces;
    }

    private Readings read(int zoom, int x, int y) {
        if (!covers(zoom, x, y)) return Readings.NONE;
        List<Piece> pieces = pieces(AREAS, zoom, x, y);
        List<float[]> sources = load(pieces);
        float[] metres = new float[SIZE * SIZE];
        Arrays.fill(metres, Float.NaN);
        for (int p = 0; p < pieces.size(); p++)
            if (sources.get(p) != null) lay(metres, zoom, x, y, pieces.get(p), sources.get(p));
        boolean any = false, whole = true;
        for (float v : metres) {
            any |= !Float.isNaN(v);
            whole &= v >= VOID_ABOVE_SEA;
        }
        if (!any) return Readings.NONE;
        float[] shares = share(AREAS, zoom, x, y);
        return new Readings(metres, shares, whole && shares == null);
    }

    /** The part of a tile a source tile holds, each pixel the mean of the source's pixels in it. */
    private static void lay(float[] metres, int zoom, int x, int y, Piece piece, float[] source) {
        // Source pixels along one of the tile's, and the first source pixel or the first of the tile's.
        int each = zoom > piece.zoom ? 1 : 2 << (piece.zoom - zoom), side = Math.min(SIZE, SOURCE_SIZE / each);
        int fromX = zoom > piece.zoom ? (x & 1) * SIZE : 0, fromY = zoom > piece.zoom ? (y & 1) * SIZE : 0;
        int left = zoom < piece.zoom ? (piece.x & 1) * side : 0, top = zoom < piece.zoom ? (piece.y & 1) * side : 0;
        for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
            float sum = 0;
            int count = 0;
            for (int v = 0; v < each; v++) for (int u = 0; u < each; u++) {
                float m = source[(fromY + j * each + v) * SOURCE_SIZE + fromX + i * each + u];
                if (!Float.isNaN(m)) { sum += m; count++; }
            }
            if (2 * count > each * each) metres[(top + j) * SIZE + left + i] = sum / count;
        }
    }

    /** Each pixel's share of the source by its distance from the nearest zoom-12 tile not listed; null when none is near. */
    static float[] share(TileCoverage areas, int zoom, int x, int y) {
        // The tile's place and side in zoom-12 tiles.
        double side = Math.scalb(1.0, CELL_ZOOM - zoom), left = x * side, top = y * side;
        int across = 1 << CELL_ZOOM;
        float[] shares = null;
        for (int cellY = (int) Math.floor(top - EDGE); cellY < top + side + EDGE; cellY++)
            for (int cellX = (int) Math.floor(left - EDGE); cellX < left + side + EDGE; cellX++) {
                if (areas.covers(CELL_ZOOM, Math.floorMod(cellX, across), cellY)) continue;
                if (shares == null) {
                    shares = new float[SIZE * SIZE];
                    Arrays.fill(shares, 1);
                }
                for (int j = 0; j < SIZE; j++) {
                    double v = top + (j + 0.5) / SIZE * side, down = Math.max(0, Math.max(cellY - v, v - cellY - 1));
                    if (down >= EDGE) continue;
                    for (int i = 0; i < SIZE; i++) {
                        double u = left + (i + 0.5) / SIZE * side, along = Math.max(0, Math.max(cellX - u, u - cellX - 1));
                        double s = Math.min(1, Math.hypot(along, down) / EDGE);
                        shares[j * SIZE + i] = Math.min(shares[j * SIZE + i], (float) (s * s * (3 - 2 * s)));
                    }
                }
            }
        return shares;
    }

    /**
     * Heights from a lossless WebP: red times 256, green and 1/256 of blue, less 32768; NaN for the sea.
     * A few heights no ground has are mended from those beside them; a tile with many is refused.
     */
    static float[] decode(byte[] webp) throws IOException {
        int[] pixels = LosslessWebp.decode(webp, SOURCE_SIZE, SOURCE_SIZE);
        float[] metres = new float[pixels.length];
        int damaged = 0;
        for (int i = 0; i < pixels.length; i++) {
            float m = (pixels[i] & 0xFFFFFF) / 256f - 32768;
            if (m < LOWEST || m > HIGHEST) { m = Float.NaN; damaged++; }
            metres[i] = m;
        }
        if (damaged > MOST_DAMAGED) throw new IOException(damaged + " heights that no ground has");
        if (damaged > 0) mend(metres);
        float[] out = metres.clone();
        for (int j = 0, at = 0; j < SOURCE_SIZE; j++)
            for (int i = 0; i < SOURCE_SIZE; i++, at++)
                if (metres[at] == 0 && zeros(metres, i, j)) clear(out, i, j);
        return out;
    }

    /** Fills pixels without a height with the mean of the nearest that have one. */
    private static void mend(float[] metres) {
        float[] read = metres.clone();
        for (int at = 0; at < read.length; at++) {
            if (!Float.isNaN(read[at])) continue;
            int i = at % SOURCE_SIZE, j = at / SOURCE_SIZE, count = 0;
            double sum = 0;
            for (int reach = 1; count == 0; reach++)
                for (int y = Math.max(0, j - reach); y <= Math.min(SOURCE_SIZE - 1, j + reach); y++)
                    for (int x = Math.max(0, i - reach); x <= Math.min(SOURCE_SIZE - 1, i + reach); x++)
                        if (!Float.isNaN(read[y * SOURCE_SIZE + x])) { sum += read[y * SOURCE_SIZE + x]; count++; }
            metres[at] = (float) (sum / count);
        }
    }

    /**
     * Whether a pixel and all around it read exactly 0. Mapterhorn writes 0 for the sea and where it has no data
     * alike, and both are the composite's; a lone 0 is ground that happens to lie there.
     */
    private static boolean zeros(float[] metres, int i, int j) {
        for (int y = Math.max(0, j - 1); y <= Math.min(SOURCE_SIZE - 1, j + 1); y++)
            for (int x = Math.max(0, i - 1); x <= Math.min(SOURCE_SIZE - 1, i + 1); x++)
                if (metres[y * SOURCE_SIZE + x] != 0) return false;
        return true;
    }

    private static void clear(float[] out, int i, int j) {
        for (int y = Math.max(0, j - 1); y <= Math.min(SOURCE_SIZE - 1, j + 1); y++)
            for (int x = Math.max(0, i - 1); x <= Math.min(SOURCE_SIZE - 1, i + 1); x++)
                out[y * SOURCE_SIZE + x] = Float.NaN;
    }

    /** The source tiles, read at once; null for one the server lacks. */
    private List<float[]> load(List<Piece> pieces) {
        List<float[]> out = new ArrayList<>(Collections.nCopies(pieces.size(), null));
        if (pieces.size() == 1) {
            out.set(0, tile(pieces.get(0)));
            return out;
        }
        List<Runnable> loads = new ArrayList<>();
        for (int p = 0; p < pieces.size(); p++) {
            int at = p;
            loads.add(() -> out.set(at, tile(pieces.get(at))));
        }
        RangeFiles.all(loads);
        return out;
    }

    private static final float[] NONE = new float[0];

    private float[] tile(Piece piece) {
        String key = piece.file();
        synchronized (memory) {
            float[] hit = memory.get(key);
            if (hit != null) return hit == NONE ? null : hit;
        }
        float[] read = files.singleFlight(inFlight, key, () -> {
            float[] decoded = fetch(piece);
            synchronized (memory) { memory.putAndTrim(key, decoded, kept); }
            return decoded;
        }, WHAT + " tile " + key);
        return read == NONE ? null : read;
    }

    /** A source tile from the disk cache or else the server, {@link #NONE} where it has none. Only a sound tile is kept. */
    private float[] fetch(Piece piece) throws IOException, InterruptedException {
        String key = piece.file();
        Path cached = cacheRoot == null ? null : cacheRoot.resolve(key + ".webp"), none = cacheRoot == null ? null : cacheRoot.resolve(key + ".none");
        if (RangeFiles.settledMissing(none, allowNetwork)) {
            DiskCache.used(none);
            files.diskHits.incrementAndGet();
            return NONE;
        }
        if (cached != null && Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS)) {
            try {
                float[] decoded = decode(DiskCache.read(cached));
                files.diskHits.incrementAndGet();
                return decoded;
            } catch (IOException | RuntimeException corrupt) {
                Files.deleteIfExists(cached);
            }
        }
        if (!allowNetwork) throw new MissingTerrainException(WHAT + " tile " + key + " not cached and network access is disabled");
        Long until = refusedUntil.get(key);
        if (until != null && System.nanoTime() - until < 0) throw new MissingTerrainException(WHAT + " tile " + key + " was refused a moment ago");
        URI uri = base.resolve(key + ".webp");
        RangeFiles.FetchResult answer = files.fetchResult(uri, 0, MAX_BYTES);
        if (answer.isNotFound()) {
            RangeFiles.markMissing(none);
            return NONE;
        }
        if (!answer.isOk()) throw refused(key, uri, "a refusal");
        float[] decoded;
        try { decoded = decode(answer.bytes()); }
        catch (IOException unsound) { throw refused(key, uri, "no sound tile: " + unsound.getMessage()); }
        refusedUntil.remove(key);
        if (cached != null) DiskCache.save(cached, answer.bytes());
        return decoded;
    }

    /** The tile is asked for again, but not before {@link #REFUSED_NANOS}, so a server in trouble is not flooded. */
    private MissingTerrainException refused(String key, URI uri, String answer) {
        if (refusedUntil.size() >= 4096) refusedUntil.clear();
        refusedUntil.put(key, System.nanoTime() + REFUSED_NANOS);
        return new MissingTerrainException(WHAT + " answered " + uri + " with " + answer);
    }

    /** For tests: as when {@link #REFUSED_NANOS} have gone by. */
    void forgetRefusals() { refusedUntil.clear(); }

    public record Stats(long downloads, long diskHits, long failures) {}

    public Stats stats() { return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get()); }

    @Override public void close() { files.close(); }
}
