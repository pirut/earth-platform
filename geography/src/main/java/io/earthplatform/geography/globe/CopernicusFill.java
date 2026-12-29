package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/**
 * Takes the Copernicus DEM where the Terrarium tiles are wrong over a wide area. Two kinds of
 * fault are common there, and neither shows inside the tiles alone:
 *
 * <ul>
 *   <li>Water filled in as land. ArcticDEM and some survey patches carry no water surface, so
 *       fjords and sounds read as a smooth sheet far above the sea: 86 m over the fjord at
 *       Ísafjörður, 230 to 250 m in Milford Sound. The generator cuts the water down to the sea
 *       and leaves walls hundreds of blocks high round it.</li>
 *   <li>Heights above the ellipsoid instead of the sea. North of SRTM the composite takes
 *       ArcticDEM, whose heights stand 60 to 70 m too high in Iceland and the Faroes, 60 m in
 *       eastern Greenland, 30 m on Svalbard and 20 to 25 m in Lapland and Kola, so every coast
 *       there ends in a cliff.</li>
 *   <li>Glaciers sunk under their ice, in worlds pinned to {@value #ICE_ID}. Radar lost much of
 *       the ice in 2000, and the composite filled the gaps from the ground round them in smooth
 *       dips with straight edges, tens of metres under the ice the land cover maps: by Perito
 *       Moreno's front a trench twenty blocks deep zigzagged across the tongue.</li>
 * </ul>
 *
 * <p>Each degree square is checked once, a sixteenth at a time: Terrarium at zoom {@value #CHECK_ZOOM}, as it was, against
 * Copernicus at overview {@value #CHECK_OVERVIEW} (about 120 m), at Copernicus's pixels. Two
 * averages of how far Terrarium stands above Copernicus give a weight from 0, where the tiles
 * stand, to 1, where Copernicus does:
 *
 * <ul>
 *   <li>over {@code 2 * WIDE + 1} pixels square (about 5 km), from {@value #OFFSET_AGREE} m to
 *       {@value #OFFSET_DISAGREE} m: an offset of the whole ground;</li>
 *   <li>over {@code 2 * SMOOTH + 1} pixels square (about 600 m), from {@value #AGREE} m to
 *       {@value #DISAGREE} m plus a quarter of Copernicus's relief there: a fill. The relief keeps
 *       steep ground, where the two datasets' pixels differ most, as it is.</li>
 * </ul>
 *
 * <p>Only Terrarium standing above counts. Where it lies below, it is mostly bare-earth lidar
 * under forest, which Copernicus, a surface model, tops with the canopy; pits are {@code
 * repair}'s. On snow and ice no canopy stands, and given where the ice is, the fill also takes
 * Copernicus wherever Terrarium lies under it there, from {@value #AGREE} m to wholly by
 * {@value #DISAGREE} m, check pixel by check pixel: such dips are a few hundred metres across,
 * and the windows' averages missed them. Open sea in Terrarium counts as agreeing where Copernicus has sea too, and is never
 * weighed against Copernicus land, so no land is made out of sea. A tile then moves each pixel
 * that far toward Copernicus, read at the overview nearest its own pixel size. The weights are one
 * smooth field whatever the zoom, so near and far terrain agree, and where they are 0, nearly
 * everywhere, the tiles are left exactly as they were. Copernicus's sea, exactly 0 m, becomes the
 * tiles' open sea where the weight is whole.
 *
 * <p>In worlds pinned to {@value #GEOID_ID} the tiles' own detail stands wherever no weight does, and with it
 * their blunders: a patch of ArcticDEM a hundred metres across, matched at the wrong height, stood 330 m out
 * of the sea off Breiðamerkursandur as a mesa with straight walls. So ground the tiles put more than
 * {@value #BLUNDER_HEIGHT} m above a sea that Copernicus keeps clear of land for a check pixel all round, and as
 * far above the highest land Copernicus has within {@value #BLUNDER_CLEAR} check pixels, is taken for such a
 * blunder, and becomes what Copernicus has, with the ground joined to it that stands clear above Copernicus
 * too. Sea stacks and the feet of sea cliffs stand under higher land Copernicus has beside them, and low
 * skerries it lacks are under that height: they stay as they were.
 *
 * <p>Worlds pinned to {@value #LAKE_ID} do all that {@value #GEOID_ID} does, but take the regional shift from dry land
 * alone, and give a mapped lake to Copernicus whole where the two are at odds over it: see {@link LakeSurfaces}.
 */
public final class CopernicusFill implements ElevationLayer {
    /** Pinned in a world's {@code earth.elevation}; reads {@link CopernicusSource#DATASET_ID}. */
    public static final String DATASET_ID = "glo30-fill-v1";
    /** The fill that also lifts Terrarium sunk under snow and ice; reads {@link CopernicusSource#DATASET_ID} too. */
    public static final String ICE_ID = "glo30-fill-v2";
    /**
     * Fill with smooth land-only regional datum subtraction, bringing ellipsoid-referenced ArcticDEM onto the
     * orthometric sea-level datum so high-resolution cliffs and canyons stay intact instead of being replaced by GLO-30.
     */
    public static final String GEOID_ID = "glo30-fill-v3";
    /** {@value #GEOID_ID} that treats each mapped lake as one thing: see {@link LakeSurfaces}. */
    public static final String LAKE_ID = "glo30-fill-v4";
    /** Coarsest zoom filled. Coarser zooms carry the bathymetry and stay as they are. */
    static final int MIN_ZOOM = 11;
    /**
     * Terrarium zoom the check reads, as it was before filling. Zoom 10 and coarser come from
     * other sources, which hold heights above the sea even where the finer zooms do not.
     */
    static final int CHECK_ZOOM = 11;
    static final int CHECK_OVERVIEW = 2;
    /**
     * A tile's weights keep the last degree square's check size and the last part at hand, rather than asking the
     * shared caches for them at each of its 65,536 pixels; {@code false} asks every time, for comparisons. The
     * weights are the same either way.
     */
    private static final boolean FAST_WEIGHT = !"false".equals(System.getProperty("earthplatform.copernicus.fastWeight"));

    /** The last square's check size and the last part one tile's weights read. */
    private static final class Memo {
        boolean sized;
        int south, west;
        int[] dims;
        long partKey = Long.MIN_VALUE;
        Part part;
        // The last check row and column asked about, with the side length it was over, and their parts.
        int rowAt = -1, rowOf, partRow, columnAt = -1, columnOf, partColumn;
        final double[] wd = new double[4];
    }
    private static final int CH_WEIGHT = 0, CH_OFFSHORE_VOID = 1, CH_LAND_VOID = 2;
    /**
     * Height in metres from which ground of the tiles is a blunder, where Copernicus has open sea with no land for
     * a check pixel all round: this far above the sea and above the highest land Copernicus has within
     * {@value #BLUNDER_CLEAR} check pixels. The tallest rocks Copernicus is too coarse to hold are stacks some tens
     * of metres high, and the foot of a sea cliff that the tiles draw a little further out than Copernicus lies
     * under the cliff's own top.
     */
    static final double BLUNDER_HEIGHT = 100;
    /** Check pixels either side whose highest land in Copernicus a blunder stands above: about half a kilometre. */
    static final int BLUNDER_CLEAR = 4;
    /**
     * Metres by which ground of the tiles, less the datum and less how far they stand above Copernicus round it,
     * stands above the highest Copernicus has close by, from which it is a blunder on land; it wholly is
     * {@value #LAND_BLUNDER_SPAN} m over that. On flat ground Copernicus holds every hill and knoll that the tiles
     * do; among crags, a quarter of its relief over three check pixels more, up to {@value #LAND_BLUNDER_RELIEF} m,
     * as its 30 m pixels and the tiles' disagree most there. The blunders stand a hundred metres and more over it.
     */
    static final double LAND_BLUNDER = 20, LAND_BLUNDER_RELIEF = 30, LAND_BLUNDER_SPAN = 25;
    /** Check pixels either side of the ring whose difference from Copernicus is the ground round a blunder's. */
    private static final int LAND_BLUNDER_RING = 4;
    /**
     * Metres under a blunder's height from which the check's tiles, read at {@value #LAND_BLUNDER_POINTS}² points
     * across a check pixel against Copernicus at the check's pixels, have the pixel read again in the finer tiles of
     * zoom {@value #LAND_BLUNDER_ZOOM}, at {@value #LAND_BLUNDER_FINE_POINTS}² points: the check's round a blunder
     * a couple of hundred metres across down to half its height; but never under {@value #LAND_BLUNDER_SEEN} m,
     * within which the two agree over most flat ground.
     */
    static final double LAND_BLUNDER_CANDIDATE = 22, LAND_BLUNDER_SEEN = 8;
    private static final int LAND_BLUNDER_POINTS = 3, LAND_BLUNDER_ZOOM = 13, LAND_BLUNDER_FINE_POINTS = 8;
    /** Copernicus overview a blunder on land is measured against: its full pixels, about 30 m. */
    private static final int LAND_BLUNDER_OVERVIEW = 0;
    /** Metres to a step of the highest land round a check pixel of open sea, as a part keeps it. */
    private static final double CEILING_STEP = 40;
    /** What {@link #work} found in the parts under a tile: something to move its pixels by, and open sea. */
    private static final int WORK_FILL = 1, WORK_SEA = 2;

    /** The last square and part one tile's blunder pass read. */
    private static final class SeaMemo {
        boolean sized;
        int south, west;
        int[] dims;
        long partKey = Long.MIN_VALUE;
        Part part;
    }
    /** Check pixels either side whose difference is averaged for a fill. */
    static final int SMOOTH = 2;
    /** Average height in metres above Copernicus, beside its relief, up to which the tiles stand, and from which Copernicus does. */
    static final double AGREE = 10, DISAGREE = 25;
    /** Share of Copernicus's relief in the narrow window added to both. */
    static final double RELIEF_SHARE = 0.25;
    /** Check pixels either side whose difference is averaged for an offset of the whole ground. */
    static final int WIDE = 20;
    /** Wide average height in metres above Copernicus up to which the tiles stand, and from which Copernicus does. */
    static final double OFFSET_AGREE = 8, OFFSET_DISAGREE = 16;
    /** Share of the wide window under trees from which the tiles lying under Copernicus beyond SRTM are kept, and wholly by. */
    static final double COARSE_TREES_FROM = 0.05, COARSE_TREES_TO = 0.2;
    /** Stronger threshold for negative regional datum shifts so tall boreal forest canopy under bare-earth lidar never triggers a false negative datum. */
    private static final double NEGATIVE_OFFSET_AGREE = 22, NEGATIVE_OFFSET_DISAGREE = 30;
    /** Polar latitude taper bounds (degrees) reaching 1.0 right at SRTM's orthometric 56°S..60°N boundaries. */
    private static final double DATUM_NORTH_FROM = 59.0, DATUM_NORTH_TO = 60.0;
    private static final double DATUM_SOUTH_FROM = 55.0, DATUM_SOUTH_TO = 56.0;
    /**
     * Global geographic lattice for regional datum estimation in {@value #GEOID_ID}: {@value #DATUM_GRID} nodes per
     * degree (30 arcseconds, ~926 m in latitude) so every 1° square border and 0.25° part border lies on exact lattice
     * nodes regardless of latitude-band column width changes. Each node evaluates a canonical
     * {@code (2 * DATUM_SAMPLE_RADIUS + 1)} square of samples at {@value #DATUM_SAMPLE_GRID} samples per degree
     * (±1 arcminute, ~1.85 km radius) depending solely on geographic coordinates.
     */
    static final int DATUM_GRID = 120;
    private static final int DATUM_SAMPLE_SUB = 2;
    private static final int DATUM_SAMPLE_GRID = DATUM_GRID * DATUM_SAMPLE_SUB;
    private static final int DATUM_SAMPLE_RADIUS = 4;
    /** Maximum plausible ellipsoid-to-geoid offset (metres); larger differences are local spikes or voids, not datum. */
    private static final double MAX_DATUM_OFFSET = 120.0;
    /** Minimum reliable land-to-land check pixels needed in a window before estimating a regional datum shift. */
    private static final int MIN_LAND_SAMPLES = 16;
    /** Coherence bounds on land-to-land MAD (metres / share of offset) for accepting a regional datum shift. */
    private static final double DATUM_MAD_MIN = 6.0, DATUM_MAD_SHARE = 0.25;
    private static final double DATUM_MAD_MAX = 12.0, DATUM_MAD_REJECT_SHARE = 0.45;
    /** Datum-adjusted filled-fjord thresholds over Copernicus sea ({@code cop <= SEA_CRUMB}). */
    private static final double FJORD_PIXEL_MIN = 5.0, FJORD_POS_SHARE = 0.75;
    private static final int FJORD_MIN_SEA_PIXELS = 3;
    private static final double FJORD_AGREE = 8.0, FJORD_DISAGREE = 18.0;
    /** Minimum positive elevation kept when datum subtraction would push Copernicus-confirmed land below sea level. */
    private static final double LAND_FLOOR = 0.01;
    /** Full-resolution Copernicus pixel height in metres. */
    private static final double COPERNICUS_METRES = 40_007_863.0 / 360 / CopernicusSource.ROWS_PER_DEGREE;
    /** Copernicus metres this close to 0 are sea. */
    private static final double SEA_CRUMB = 0.01;
    /** Negative Terrarium depth beside a coastal land void above which the offshore void ramp takes Copernicus sea. */
    private static final double VOID_SHALLOW = -40;
    /** Implausibly deep negative Terrarium directly beside Copernicus land (coastal -32768 void ramp). */
    private static final double COASTAL_ABYSS = -500, COASTAL_ABYSS_FULL = -800;
    private static final double EARTH_CIRCUMFERENCE = 40_075_016.7;

    /** The composite's tiles as they were before any layer, such as {@link TerrariumTileSource#cleaned}. */
    public interface Tiles {
        float[] tile(int zoom, int x, int y);

        /** The tile, and whether it is what it will always be: not one mended without a neighbour that could not be had. */
        default GlobalElevation.Reading reading(int zoom, int x, int y) { return new GlobalElevation.Reading(tile(zoom, x, y), true); }

        /** The tiles of a source, which is asked for only once they are read. */
        static Tiles of(java.util.function.Supplier<TerrariumTileSource> source) {
            return new Tiles() {
                @Override public float[] tile(int zoom, int x, int y) { return source.get().cleaned(zoom, x, y); }
                @Override public GlobalElevation.Reading reading(int zoom, int x, int y) { return source.get().check(zoom, x, y); }
            };
        }
    }

    /** Whether the land cover maps snow or ice at a latitude and longitude, read at about the check's pixels. */
    public interface Ice { boolean at(double latitude, double longitude); }

    /** Whether the land cover maps trees at a latitude and longitude, read at about the check's pixels. */
    public interface Wooded { boolean at(double latitude, double longitude); }

    /** Whether the land cover maps water at a latitude and longitude, read at about the check's pixels. */
    public interface Water { boolean at(double latitude, double longitude); }

    /** Parts a degree square is checked in, along each side, so a place's first tiles wait on a sixteenth of it. */
    static final int PARTS = 4;
    /** Bands of a part's rows read together on a check: about as many as the tiles and blocks a part's margin crosses. */
    static final int CHECK_BANDS = 8;

    /**
     * Smooth signed regional datum offset on the shared global geographic lattice ({@value #DATUM_GRID} nodes/degree),
     * covering integer lattice indices {@code gy0 .. gy0 + rows - 1} in latitude and {@code gx0 .. gx0 + cols - 1}
     * in longitude. Adjacent parts and degree squares evaluate shared nodes identically and taper to 0 at missing
     * Copernicus coverage boundaries.
     */
    record DatumGrid(int gy0, int gx0, int rows, int cols, float[] values) {
        double at(double latitude, double longitude) {
            double fy = Math.max(0, Math.min(rows - 1.0, latitude * DATUM_GRID - gy0));
            int r0 = Math.min(rows - 2, (int) Math.floor(fy));
            double ty = fy - r0;
            double fx = Math.max(0, Math.min(cols - 1.0, longitude * DATUM_GRID - gx0));
            int c0 = Math.min(cols - 2, (int) Math.floor(fx));
            double tx = fx - c0;
            double d00 = values[r0 * cols + c0], d01 = values[r0 * cols + c0 + 1];
            double d10 = values[(r0 + 1) * cols + c0], d11 = values[(r0 + 1) * cols + c0 + 1];
            return (d00 * (1 - tx) + d01 * tx) * (1 - ty) + (d10 * (1 - tx) + d11 * tx) * ty;
        }
    }

    /**
     * One part of a degree square's weights (and optional offshore-void weights, land-void weights, and regional datum
     * lattice in {@value #GEOID_ID}) at the check overview: rows {@code row0} on and columns {@code column0} on of a
     * square {@code width} x {@code height} check pixels, row-major from the north; null where all are 0.
     * {@code sea} is 0 but at the check pixels of open sea, all sea in Copernicus as the eight round them are; there
     * it is 1 and the steps of {@value #CEILING_STEP} m, rounded up, that reach Copernicus's highest land within
     * {@value #BLUNDER_CLEAR} check pixels. In {@value #GEOID_ID} alone; null where none is open sea.
     */
    record Part(int width, int height, int row0, int column0, int rows, int columns,
                byte[] weights, byte[] offshoreVoid, byte[] landVoid, DatumGrid datum, byte[] sea) {
        static final Part NONE = new Part(0, 0, 0, 0, 0, 0, null, null, null, null, null);
    }

    private final CopernicusSource dem;
    private final Tiles tiles;
    private final Ice ice;
    /** Null for no {@link #coarseUnder} rule. */
    private final Wooded wooded;
    /** Null before {@value #LAKE_ID}. */
    private final Water water;
    private final boolean geoid;
    private final int maxParts;
    private final LruMap<Long, Part> parts = new LruMap<>(64);
    private final Map<Long, CompletableFuture<Part>> inFlight = new ConcurrentHashMap<>();

    public CopernicusFill(CopernicusSource dem, Tiles tiles, int maxParts) { this(dem, tiles, null, false, maxParts); }

    /** @param ice where the land cover has snow and ice, for {@value #ICE_ID}; null for {@value #DATASET_ID} */
    public CopernicusFill(CopernicusSource dem, Tiles tiles, Ice ice, int maxParts) { this(dem, tiles, ice, false, maxParts); }

    /** @param geoid true for {@value #GEOID_ID} regional land-only datum subtraction */
    public CopernicusFill(CopernicusSource dem, Tiles tiles, Ice ice, boolean geoid, int maxParts) {
        this(dem, tiles, ice, null, geoid, maxParts);
    }

    /**
     * @param wooded where the land cover has trees, for {@value #GEOID_ID}: beyond SRTM, open land where the tiles lie
     *               under Copernicus takes Copernicus (see {@link #coarseUnder}); null leaves such land as the tiles have it
     */
    public CopernicusFill(CopernicusSource dem, Tiles tiles, Ice ice, Wooded wooded, boolean geoid, int maxParts) {
        this(dem, tiles, ice, wooded, null, geoid, maxParts);
    }

    /** @param water where the land cover has water: {@value #LAKE_ID}, which is {@value #GEOID_ID} with level lakes */
    public CopernicusFill(CopernicusSource dem, Tiles tiles, Ice ice, Wooded wooded, Water water, int maxParts) {
        this(dem, tiles, ice, wooded, java.util.Objects.requireNonNull(water), true, maxParts);
    }

    private CopernicusFill(CopernicusSource dem, Tiles tiles, Ice ice, Wooded wooded, Water water, boolean geoid, int maxParts) {
        this.dem = dem;
        this.tiles = tiles;
        this.ice = ice;
        this.wooded = geoid ? wooded : null;
        this.water = water;
        this.geoid = geoid;
        this.maxParts = maxParts;
    }

    @Override public String id() {
        if (geoid) return water == null ? GEOID_ID : LAKE_ID;
        return ice == null ? DATASET_ID : ICE_ID;
    }

    @Override public boolean covers(int zoom, int x, int y) { return zoom >= MIN_ZOOM; }

    @Override public boolean usesPlan() { return false; }

    @Override public boolean checksComposite() { return true; }

    @Override public void refine(int zoom, int x, int y, float[] values) { apply(values, zoom, x, y); }

    /** The checks {@link #apply} asks first, and the Copernicus blocks under the tile's corners and middle where they weigh anything. */
    @Override public void prefetch(int zoom, int tileX, int tileY) {
        if (zoom < MIN_ZOOM) return;
        long size = (long) TerrariumTileSource.TILE_SIZE << zoom;
        double north = latitude(tileY * 256L, size), south = latitude((tileY + 1) * 256L, size);
        double west = tileX * 360.0 / (1 << zoom) - 180, east = (tileX + 1) * 360.0 / (1 << zoom) - 180;
        double margin = 0.02;
        // The checks under the tile all at once: any() asks them one at a time until one stands, each a round of
        // downloads of its own on a first visit, and the tile's pixels then asked for the rest.
        checks(Math.max(-89.9999, south - margin), Math.min(89.9999, north + margin), west - margin, east + margin);
        if (!any(Math.max(-89.9999, south - margin), Math.min(89.9999, north + margin), west - margin, east + margin, geoid)) return;
        double pixel = EARTH_CIRCUMFERENCE * Math.cos(Math.toRadians((north + south) / 2)) / size;
        int overview = (int) Math.max(0, Math.min(CopernicusSource.MAX_OVERVIEW, Math.floor(Math.log(pixel / COPERNICUS_METRES) / Math.log(2))));
        List<Runnable> reads = new ArrayList<>();
        for (double latitude : new double[] {north, (north + south) / 2, south})
            for (double longitude : new double[] {west, (west + east) / 2, east})
                reads.add(() -> {
                    double at = Math.max(-89.9999, Math.min(89.9999, latitude));
                    // Only blocks apply reads: where a weight, offshore void, land void, or regional datum stands.
                    double[] wd = new double[4];
                    sample(at, longitude, null, wd);
                    if (wd[0] > 0 || wd[2] > 0 || wd[3] > 0 || (geoid && wd[1] != 0)) dem.metres(at, longitude, overview);
                });
        RangeFiles.all(reads);
    }

    /** Moves a tile's pixels toward Copernicus by the weight where they stand. */
    void apply(float[] values, int zoom, int tileX, int tileY) {
        if (zoom < MIN_ZOOM) return;
        long size = (long) TerrariumTileSource.TILE_SIZE << zoom;
        double north = latitude(tileY * 256L, size), south = latitude((tileY + 1) * 256L, size);
        double west = tileX * 360.0 / (1 << zoom) - 180, east = (tileX + 1) * 360.0 / (1 << zoom) - 180;
        // Parts the tile and its weights' reach touch: a weight near a part's edge reads the next part.
        double margin = 0.02;
        int work = work(Math.max(-89.9999, south - margin), Math.min(89.9999, north + margin), west - margin, east + margin, geoid);
        double mid = Math.toRadians((north + south) / 2);
        double pixel = EARTH_CIRCUMFERENCE * Math.cos(mid) / size;
        int overview = (int) Math.max(0, Math.min(CopernicusSource.MAX_OVERVIEW, Math.floor(Math.log(pixel / COPERNICUS_METRES) / Math.log(2))));
        double[] longitude = null;
        // Pixels a blunder's flood has already set to Copernicus's land, which the fill below leaves alone.
        byte[] settled = null;
        if ((work & WORK_SEA) != 0 && tallerThan(values, BLUNDER_HEIGHT)) {
            longitude = longitudes(tileX, size);
            settled = clearBlunders(values, tileY, size, longitude, overview);
        }
        if ((work & WORK_FILL) == 0 && !hasImpossibleDepth(values)) return;
        if (longitude == null) longitude = longitudes(tileX, size);
        Memo memo = FAST_WEIGHT ? new Memo() : null;
        if (!geoid) {
            for (int py = 0; py < TerrariumTileSource.TILE_SIZE; py++) {
                double latitude = latitude(tileY * 256L + py + 0.5, size);
                for (int px = 0; px < TerrariumTileSource.TILE_SIZE; px++) {
                    int i = py * TerrariumTileSource.TILE_SIZE + px;
                    float t = values[i];
                    if (t == 0f) continue;
                    double weight = t < TileRepair.IMPOSSIBLE_DEPTH ? 1 : weight(latitude, longitude[px], memo);
                    if (weight <= 0) continue;
                    double c = dem.metres(latitude, longitude[px], overview);
                    if (Double.isNaN(c)) continue;
                    // Overviews average the sea's zeros into crumbs of a picometre.
                    if (Math.abs(c) < SEA_CRUMB) c = 0;
                    float v = (float) (t + weight * (c - t));
                    if (v == 0f && !(c == 0 && weight >= 1)) v = Math.ulp(0f);
                    values[i] = v;
                }
            }
            return;
        }
        double[] wd = new double[4];
        for (int py = 0; py < TerrariumTileSource.TILE_SIZE; py++) {
            double latitude = latitude(tileY * 256L + py + 0.5, size);
            for (int px = 0; px < TerrariumTileSource.TILE_SIZE; px++) {
                int i = py * TerrariumTileSource.TILE_SIZE + px;
                float t = values[i];
                if (t == 0f || (settled != null && settled[i] == SETTLED)) continue;
                if (t < TileRepair.IMPOSSIBLE_DEPTH) {
                    double c = dem.metres(latitude, longitude[px], overview);
                    if (Double.isNaN(c)) continue;
                    // Overviews average the sea's zeros into crumbs of a picometre.
                    if (Math.abs(c) < SEA_CRUMB) c = 0;
                    values[i] = (float) c;
                    continue;
                }
                sample(latitude, longitude[px], memo, wd);
                double weight = wd[0], datum = wd[1], voidWeight = wd[2], landVoidWeight = wd[3];
                if (t < 0f) {
                    if (weight <= 0 && voidWeight <= 0 && landVoidWeight <= 0) continue;
                    double c = dem.metres(latitude, longitude[px], overview);
                    boolean sea = Double.isNaN(c) || Math.abs(c) < SEA_CRUMB;
                    if (sea) c = 0;
                    // Over confirmed sea (or missing open-ocean square), only confirmed -32768 void ramps blend to 0;
                    // over positive fine Copernicus land (c > SEA_CRUMB), use landVoidWeight (which already carries
                    // per-corner max(weight, landVoid)); over negative fine Copernicus depressions (c <= -SEA_CRUMB),
                    // never apply landVoidWeight.
                    double w = sea ? voidWeight
                            : (c > SEA_CRUMB ? Math.max(voidWeight, landVoidWeight) : Math.max(weight, voidWeight));
                    if (w <= 0) continue;
                    float v = (float) (t + w * (c - t));
                    if (v == 0f && !(c == 0 && w >= 1)) v = Math.ulp(0f);
                    values[i] = v;
                    continue;
                }
                if (weight <= 0 && datum == 0) continue;
                double base = t - datum;
                boolean seaCandidate = Math.abs(datum) >= 1.0 && (base <= FJORD_PIXEL_MIN || (datum < 0 && t <= FJORD_PIXEL_MIN));
                if (weight <= 0 && !seaCandidate && base > 0) {
                    float v = (float) base;
                    values[i] = v == 0f ? Math.ulp(0f) : v;
                    continue;
                }
                double c = dem.metres(latitude, longitude[px], overview);
                if (!Double.isNaN(c) && Math.abs(c) < SEA_CRUMB) c = 0;
                if (Double.isNaN(c) || c == 0) {
                    // Over confirmed sea (or open-ocean missing square), emit exact 0f rather than carving negative
                    // trenches or leaving 0..5 m ArcticDEM sea shelves.
                    if (seaCandidate || base <= 0) {
                        values[i] = 0f;
                        continue;
                    }
                    double clampedBase = Math.max(0.0, base);
                    if (Double.isNaN(c)) {
                        float v = (float) clampedBase;
                        values[i] = v == 0f ? Math.ulp(0f) : v;
                        continue;
                    }
                    float v = weight > 0 ? (float) (clampedBase * (1.0 - weight)) : (float) clampedBase;
                    if (v == 0f && weight < 1) v = Math.ulp(0f);
                    values[i] = v;
                    continue;
                }
                if (c > SEA_CRUMB) {
                    // Never turn or flatten Copernicus-confirmed coastal land when datum over-subtracts below sea level.
                    if (base <= 0) base = Math.max(LAND_FLOOR, c);
                } else {
                    // Genuine below-sea-level land depression (e.g. Death Valley, Netherlands): never dig below Copernicus.
                    base = Math.max(c, base);
                }
                float v = weight > 0 ? (float) (base + weight * (c - base)) : (float) base;
                if (v == 0f) v = Math.ulp(0f);
                values[i] = v;
            }
        }
    }

    private static boolean hasImpossibleDepth(float[] values) {
        for (float v : values) if (v < TileRepair.IMPOSSIBLE_DEPTH) return true;
        return false;
    }

    private static boolean tallerThan(float[] values, double metres) {
        for (float v : values) if (v > metres) return true;
        return false;
    }

    private static double[] longitudes(int tileX, long size) {
        double[] longitude = new double[TerrariumTileSource.TILE_SIZE];
        for (int px = 0; px < longitude.length; px++) longitude[px] = (tileX * 256L + px + 0.5) * 360.0 / size - 180;
        return longitude;
    }

    /** A pixel {@link #clearBlunders} set to Copernicus's land. */
    private static final byte SETTLED = 2;

    /**
     * Clears a tile's blunders: ground more than {@value #BLUNDER_HEIGHT} m above the sea, and above the highest
     * land Copernicus has near, where Copernicus has open sea, with the ground joined to it that stands more than
     * {@value #AGREE} m above everything Copernicus has within {@value #BLUNDER_REACH} of its pixels: the rest of
     * the blunder, to its foot on the beach. All of it becomes what Copernicus has there. See the class notes.
     *
     * @return the pixels marked {@link #SETTLED} where any were set to Copernicus's land, else null
     */
    private byte[] clearBlunders(float[] values, int tileY, long size, double[] longitude, int overview) {
        final int side = TerrariumTileSource.TILE_SIZE;
        SeaMemo seaMemo = new SeaMemo();
        Memo memo = new Memo();
        double[] wd = new double[4];
        double[] latitudes = null;
        byte[] seen = null;
        int[] stack = null;
        boolean anySettled = false;
        for (int py = 0; py < side; py++) {
            double latitude = latitudes != null ? latitudes[py] : latitude(tileY * 256L + py + 0.5, size);
            for (int px = 0; px < side; px++) {
                int i = py * side + px;
                if (!(values[i] > BLUNDER_HEIGHT)) continue;
                int open = sea(latitude, longitude[px], seaMemo);
                if (open == 0) continue;
                double above = BLUNDER_HEIGHT + (open - 1) * CEILING_STEP;
                if (!(values[i] > above)) continue;
                sample(latitude, longitude[px], memo, wd);
                if (!(values[i] - wd[1] > above)) continue;
                if (seen == null) {
                    seen = new byte[side * side];
                    stack = new int[side * side];
                    latitudes = new double[side];
                    for (int y = 0; y < side; y++) latitudes[y] = latitude(tileY * 256L + y + 0.5, size);
                }
                if (seen[i] != 0) continue;
                int top = 0;
                stack[top++] = i;
                seen[i] = 1;
                while (top > 0) {
                    int at = stack[--top], x = at % side, y = at / side;
                    if (seen[at] != SETTLED) values[at] = 0f;
                    for (int n = 0; n < 4; n++) {
                        int nx = x + (n == 0 ? -1 : n == 1 ? 1 : 0), ny = y + (n == 2 ? -1 : n == 3 ? 1 : 0);
                        if (nx < 0 || ny < 0 || nx >= side || ny >= side) continue;
                        int next = ny * side + nx;
                        if (seen[next] != 0 || !(values[next] > 0f)) continue;
                        seen[next] = 1;
                        sample(latitudes[ny], longitude[nx], memo, wd);
                        double base = values[next] - wd[1];
                        // Only what stands clear above all that Copernicus has close by: a sand bar or a shore that
                        // the tiles draw further out than Copernicus is no part of the blunder that touches it.
                        if (sea(latitudes[ny], longitude[nx], seaMemo) != 0) {
                            if (base > AGREE) stack[top++] = next;
                            continue;
                        }
                        double c = dem.metres(latitudes[ny], longitude[nx], overview);
                        if (Double.isNaN(c) || !(base - c > AGREE) || !(base - highest(latitudes[ny], longitude[nx], overview) > AGREE)) continue;
                        if (Math.abs(c) >= SEA_CRUMB) {
                            values[next] = (float) c;
                            seen[next] = SETTLED;
                            anySettled = true;
                        }
                        stack[top++] = next;
                    }
                }
            }
        }
        return anySettled ? seen : null;
    }

    /** Copernicus's pixels either side that a blunder's edge must stand above. */
    private static final int BLUNDER_REACH = 2;

    /** The highest Copernicus has within {@value #BLUNDER_REACH} of its pixels of a point at an overview; 0 at sea. */
    private double highest(double latitude, double longitude, int overview) {
        int[] dims = dem.size(latitude, longitude, overview);
        if (dims == null) return 0;
        double high = 0;
        for (int j = -BLUNDER_REACH; j <= BLUNDER_REACH; j++) {
            double lat = latitude + (double) j / dims[1];
            if (Math.abs(lat) >= 90) continue;
            for (int k = -BLUNDER_REACH; k <= BLUNDER_REACH; k++) {
                double c = dem.metres(lat, longitude + (double) k / dims[0], overview);
                if (c > high) high = c;
            }
        }
        return high;
    }

    /** A part's {@code sea} at a point: 0 but where Copernicus has open sea. */
    private int sea(double latitude, double longitude, SeaMemo memo) {
        longitude = CopernicusSource.wrap(longitude);
        int south = Math.min(89, (int) Math.floor(latitude)), west = (int) Math.floor(longitude);
        if (!memo.sized || memo.south != south || memo.west != west) {
            memo.dims = dem.size(south + 0.5, west + 0.5, CHECK_OVERVIEW);
            memo.sized = true;
            memo.south = south;
            memo.west = west;
            memo.partKey = Long.MIN_VALUE;
        }
        if (memo.dims == null) return 0;
        int width = memo.dims[0], height = memo.dims[1];
        int row = row(latitude, south, height), column = column(longitude, west, width);
        long key = partKey(south, west, part(row, height), part(column, width));
        if (memo.partKey != key) {
            memo.part = part(south, west, width, height, part(row, height), part(column, width));
            memo.partKey = key;
        }
        Part here = memo.part;
        return here.sea == null ? 0 : here.sea[(row - here.row0) * here.columns + column - here.column0] & 0xFF;
    }

    /** Works out together the parts {@link #any} would ask of a box one by one; a failure is left for it to meet. */
    private void checks(double south, double north, double west, double east) {
        List<Runnable> squares = new ArrayList<>();
        for (int s = (int) Math.floor(south); s <= (int) Math.floor(north); s++)
            for (int w = (int) Math.floor(west); w <= (int) Math.floor(east); w++) {
                int at = s, from = w;
                squares.add(() -> {
                    int square = wrapWest(from);
                    int[] dims = dem.size(at + 0.5, square + 0.5, CHECK_OVERVIEW);
                    if (dims == null) return;
                    int width = dims[0], height = dims[1];
                    int top = row(Math.min(at + 1, north), at, height), bottom = row(Math.max(at, south), at, height);
                    int left = column(Math.max(from, west), from, width), right = column(Math.min(from + 1, east), from, width);
                    List<Runnable> checks = new ArrayList<>();
                    for (int pr = part(top, height); pr <= part(bottom, height); pr++)
                        for (int pc = part(left, width); pc <= part(right, width); pc++) {
                            int partRow = pr, partColumn = pc;
                            boolean known;
                            synchronized (this.parts) { known = this.parts.get(partKey(at, square, partRow, partColumn)) != null; }
                            if (!known) checks.add(() -> part(at, square, width, height, partRow, partColumn));
                        }
                    if (checks.size() == 1) checks.get(0).run();
                    else if (!checks.isEmpty()) RangeFiles.all(checks);
                });
            }
        try {
            if (squares.size() == 1) squares.get(0).run();
            else if (!squares.isEmpty()) RangeFiles.all(squares);
        } catch (RuntimeException later) {
            // any() and the tile's weights meet it, and report it.
        }
    }

    /** Whether any part in a box of latitudes and longitudes has non-zero weights (or datum shifts when {@code includeDatum}). */
    private boolean any(double south, double north, double west, double east, boolean includeDatum) {
        return (work(south, north, west, east, includeDatum) & WORK_FILL) != 0;
    }

    /**
     * {@link #WORK_FILL} where any part in a box of latitudes and longitudes has non-zero weights (or datum shifts
     * when {@code includeDatum}), and {@link #WORK_SEA} where any has open sea.
     */
    private int work(double south, double north, double west, double east, boolean includeDatum) {
        int found = 0;
        for (int s = (int) Math.floor(south); s <= (int) Math.floor(north); s++)
            for (int w = (int) Math.floor(west); w <= (int) Math.floor(east); w++) {
                int square = wrapWest(w);
                int[] dims = dem.size(s + 0.5, square + 0.5, CHECK_OVERVIEW);
                if (dims == null) continue;
                int width = dims[0], height = dims[1];
                // Check rows and columns of this square the box covers.
                int top = row(Math.min(s + 1, north), s, height), bottom = row(Math.max(s, south), s, height);
                int left = column(Math.max(w, west), w, width), right = column(Math.min(w + 1, east), w, width);
                for (int pr = part(top, height); pr <= part(bottom, height); pr++)
                    for (int pc = part(left, width); pc <= part(right, width); pc++) {
                        Part p = part(s, square, width, height, pr, pc);
                        if (p.weights != null || p.offshoreVoid != null || p.landVoid != null || (includeDatum && p.datum != null)) found |= WORK_FILL;
                        if (p.sea != null) found |= WORK_SEA;
                        // Only worlds with the datum look for open sea.
                        if (found == (WORK_FILL | WORK_SEA) || (!geoid && found != 0)) return found;
                    }
            }
        return found;
    }

    private static int row(double latitude, int south, int height) { return (int) Math.max(0, Math.min(height - 1, Math.floor((south + 1 - latitude) * height))); }
    private static int column(double longitude, int west, int width) { return (int) Math.max(0, Math.min(width - 1, Math.floor((longitude - west) * width))); }

    /** The part along a side of {@code n} check pixels holding pixel {@code i}: part p holds {@code p*n/PARTS} up to {@code (p+1)*n/PARTS}. */
    private static int part(int i, int n) {
        int p = Math.min(PARTS - 1, i * PARTS / n);
        while (p > 0 && p * n / PARTS > i) p--;
        while (p < PARTS - 1 && (p + 1) * n / PARTS <= i) p++;
        return p;
    }

    /** The weight at a point, bilinear between check pixels, reaching into the squares around at the edges. */
    double weight(double latitude, double longitude) { return weight(latitude, longitude, null); }

    /** The smooth regional datum offset (metres) at a point for {@value #GEOID_ID}, or 0 for earlier pins. */
    double datum(double latitude, double longitude) {
        if (!geoid) return 0;
        double[] out = new double[4];
        sample(latitude, longitude, null, out);
        return out[1];
    }

    private double weight(double latitude, double longitude, Memo memo) {
        double[] out = memo != null ? memo.wd : new double[4];
        sample(latitude, longitude, memo, out);
        return out[0];
    }

    /**
     * Samples bilinear weight ({@code out[0]}), smooth signed regional datum offset ({@code out[1]}),
     * offshore coastal void-ramp weight ({@code out[2]}), and bilinear per-corner max of weight and coastal land-void
     * ramp weight ({@code out[3]}) at a point.
     */
    private void sample(double latitude, double longitude, Memo memo, double[] out) {
        longitude = CopernicusSource.wrap(longitude);
        int south = Math.min(89, (int) Math.floor(latitude)), west = (int) Math.floor(longitude);
        int[] dims;
        // The size names the square by the longitude wrapped once more, which moves it by far less than this margin.
        if (memo != null && longitude - west >= 1e-9 && west + 1 - longitude >= 1e-9) {
            if (!memo.sized || memo.south != south || memo.west != west) {
                memo.dims = dem.size(latitude, longitude, CHECK_OVERVIEW);
                memo.sized = true;
                memo.south = south;
                memo.west = west;
            }
            dims = memo.dims;
        } else {
            dims = dem.size(latitude, longitude, CHECK_OVERVIEW);
        }
        if (dims == null) { out[0] = 0; out[1] = 0; out[2] = 0; out[3] = 0; return; }
        int width = dims[0], height = dims[1];
        double fy = (south + 1 - latitude) * height - 0.5, fx = (longitude - west) * width - 0.5;
        int y0 = (int) Math.floor(fy), x0 = (int) Math.floor(fx);
        double ty = fy - y0, tx = fx - x0;
        int partRow, partColumn;
        if (memo != null) {
            int r = Math.max(0, y0), c = Math.max(0, x0);
            if (memo.rowAt != r || memo.rowOf != height) { memo.rowAt = r; memo.rowOf = height; memo.partRow = part(r, height); }
            if (memo.columnAt != c || memo.columnOf != width) { memo.columnAt = c; memo.columnOf = width; memo.partColumn = part(c, width); }
            partRow = memo.partRow;
            partColumn = memo.partColumn;
        } else {
            partRow = part(Math.max(0, y0), height);
            partColumn = part(Math.max(0, x0), width);
        }
        Part here;
        if (memo != null) {
            long key = partKey(south, west, partRow, partColumn);
            if (memo.partKey != key) {
                memo.part = part(south, west, width, height, partRow, partColumn);
                memo.partKey = key;
            }
            here = memo.part;
        } else {
            here = part(south, west, width, height, partRow, partColumn);
        }
        double w00 = atByte(here, south, west, y0, x0, CH_WEIGHT), w01 = atByte(here, south, west, y0, x0 + 1, CH_WEIGHT);
        double w10 = atByte(here, south, west, y0 + 1, x0, CH_WEIGHT), w11 = atByte(here, south, west, y0 + 1, x0 + 1, CH_WEIGHT);
        out[0] = ((w00 * (1 - tx) + w01 * tx) * (1 - ty) + (w10 * (1 - tx) + w11 * tx) * ty) / 255;
        if (!geoid) {
            out[1] = 0;
            out[2] = 0;
            out[3] = 0;
            return;
        }
        out[1] = here.datum == null ? 0 : here.datum.at(latitude, longitude);
        boolean insidePart = y0 >= here.row0 && y0 + 1 < here.row0 + here.rows
                && x0 >= here.column0 && x0 + 1 < here.column0 + here.columns;
        if (here.offshoreVoid == null && insidePart) {
            out[2] = 0;
        } else {
            double v00 = atByte(here, south, west, y0, x0, CH_OFFSHORE_VOID), v01 = atByte(here, south, west, y0, x0 + 1, CH_OFFSHORE_VOID);
            double v10 = atByte(here, south, west, y0 + 1, x0, CH_OFFSHORE_VOID), v11 = atByte(here, south, west, y0 + 1, x0 + 1, CH_OFFSHORE_VOID);
            out[2] = ((v00 * (1 - tx) + v01 * tx) * (1 - ty) + (v10 * (1 - tx) + v11 * tx) * ty) / 255;
        }
        if (here.landVoid == null && insidePart) {
            out[3] = out[0];
        } else {
            double l00 = Math.max(w00, atByte(here, south, west, y0, x0, CH_LAND_VOID));
            double l01 = Math.max(w01, atByte(here, south, west, y0, x0 + 1, CH_LAND_VOID));
            double l10 = Math.max(w10, atByte(here, south, west, y0 + 1, x0, CH_LAND_VOID));
            double l11 = Math.max(w11, atByte(here, south, west, y0 + 1, x0 + 1, CH_LAND_VOID));
            out[3] = ((l00 * (1 - tx) + l01 * tx) * (1 - ty) + (l10 * (1 - tx) + l11 * tx) * ty) / 255;
        }
    }

    /**
     * A check pixel's weight channel ({@link #CH_WEIGHT}, {@link #CH_OFFSHORE_VOID}, or {@link #CH_LAND_VOID}) of a
     * square by row and column, from the part given when it holds it, else the part that does; either may lie past the
     * square's edge: then the nearest pixel there, or 0 in an open-ocean square with no Copernicus file.
     */
    private double atByte(Part here, int south, int west, int row, int column, int channel) {
        int width = here.width, height = here.height;
        boolean moved = false;
        if (row < 0 || column < 0 || row >= height || column >= width) {
            double latitude = south + 1 - (row + 0.5) / height, longitude = CopernicusSource.wrap(west + (column + 0.5) / width);
            if (latitude >= 90 || latitude <= -90) {
                row = Math.max(0, Math.min(height - 1, row));
                column = Math.max(0, Math.min(width - 1, column));
            } else {
                south = Math.min(89, (int) Math.floor(latitude));
                west = (int) Math.floor(longitude);
                int[] dims = dem.size(latitude, longitude, CHECK_OVERVIEW);
                if (dims == null) return 0;
                width = dims[0];
                height = dims[1];
                row = row(latitude, south, height);
                column = column(longitude, west, width);
                moved = true;
            }
        }
        if (moved || row < here.row0 || column < here.column0 || row >= here.row0 + here.rows || column >= here.column0 + here.columns)
            here = part(south, west, width, height, part(row, height), part(column, width));
        byte[] table = switch (channel) {
            case CH_OFFSHORE_VOID -> here.offshoreVoid;
            case CH_LAND_VOID -> here.landVoid;
            default -> here.weights;
        };
        return table == null ? 0 : table[(row - here.row0) * here.columns + column - here.column0] & 0xFF;
    }

    private static long partKey(int south, int west, int partRow, int partColumn) {
        return ((long) (south + 90) * 1000 + west + 180) * PARTS * PARTS + partRow * PARTS + partColumn;
    }

    Part part(int south, int west, int width, int height, int partRow, int partColumn) {
        long key = partKey(south, west, partRow, partColumn);
        synchronized (parts) {
            Part hit = parts.get(key);
            if (hit != null) return hit;
        }
        CompletableFuture<Part> mine = new CompletableFuture<>(), shared = inFlight.putIfAbsent(key, mine);
        if (shared == null) {
            try {
                Part computed = check(south, west, width, height, partRow, partColumn);
                synchronized (parts) {
                    parts.putAndTrim(key, computed, maxParts);
                }
                mine.complete(computed);
            } catch (Throwable failure) {
                mine.completeExceptionally(failure);
            } finally {
                inFlight.remove(key, mine);
            }
            shared = mine;
        }
        try {
            return DataWaits.get(shared);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted waiting for the elevation check of " + CopernicusSource.name(south, west));
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof MissingTerrainException missing) throw missing;
            throw new MissingTerrainException("Elevation check of " + CopernicusSource.name(south, west) + " failed: " + failed.getCause());
        }
    }

    /** Checks one part of a degree square, {@code width} x {@code height} check pixels: see the class notes. */
    private Part check(int south, int west, int width, int height, int partRow, int partColumn) {
        int row0 = partRow * height / PARTS, column0 = partColumn * width / PARTS;
        int rows = (partRow + 1) * height / PARTS - row0, columns = (partColumn + 1) * width / PARTS - column0;
        int m = WIDE, across = columns + 2 * m, down = rows + 2 * m;
        // The difference, Copernicus and Terrarium over the part and a margin round it, NaN where unknown.
        float[] difference = new float[across * down], copernicus = new float[across * down], raw = new float[across * down];
        // How far Terrarium lies under Copernicus on snow and ice, check pixel by check pixel; 0 elsewhere.
        float[] sunk = new float[across * down];
        // Canonical geographic datum sampling grid covering the full WIDE-padded box (geoid mode outside SRTM only).
        int gyMin = 0, gyMax = 0, gxMin = 0, gxMax = 0;
        int syMin = 0, syMax = 0, sxMin = 0, sxMax = 0, sRows = 0, sCols = 0;
        float[] canonDiff = null;
        boolean sampleDatum = false;
        if (geoid) {
            double padNorth = south + 1.0 - (row0 - m + 0.5) / height;
            double padSouth = south + 1.0 - (row0 + down - 1 - m + 0.5) / height;
            double padWest = west + (column0 - m + 0.5) / width;
            double padEast = west + (column0 + across - 1 - m + 0.5) / width;
            gyMin = (int) Math.floor(padSouth * DATUM_GRID);
            gyMax = (int) Math.floor(padNorth * DATUM_GRID) + 1;
            gxMin = (int) Math.floor(padWest * DATUM_GRID);
            gxMax = (int) Math.floor(padEast * DATUM_GRID) + 1;
            // Fast path: skip canonical datum sampling completely when every lattice node lies within the zero-taper SRTM interior [-55.0°, +59.0°].
            sampleDatum = gyMax > DATUM_NORTH_FROM * DATUM_GRID || gyMin < -DATUM_SOUTH_FROM * DATUM_GRID;
            if (sampleDatum) {
                syMin = gyMin * DATUM_SAMPLE_SUB - DATUM_SAMPLE_RADIUS;
                syMax = gyMax * DATUM_SAMPLE_SUB + DATUM_SAMPLE_RADIUS;
                sxMin = gxMin * DATUM_SAMPLE_SUB - DATUM_SAMPLE_RADIUS;
                sxMax = gxMax * DATUM_SAMPLE_SUB + DATUM_SAMPLE_RADIUS;
                sRows = syMax - syMin + 1;
                sCols = sxMax - sxMin + 1;
                canonDiff = new float[sRows * sCols];
            }
        }
        // Bands of rows read at once: on a first visit each reads its own tiles and blocks from the network, which
        // one after another kept a place's first tiles waiting seconds on this check.
        int bands = Math.min(CHECK_BANDS, down);
        List<Runnable> reads = new ArrayList<>(bands + (sampleDatum ? CHECK_BANDS : 0));
        // The tiles under the part load beside Copernicus's block rather than after it; a failure is left for the bands to meet.
        long size = (long) TerrariumTileSource.TILE_SIZE << CHECK_ZOOM;
        double topLat = south + 1 - (row0 - m - 1.0) / height;
        double bottomLat = south + 1 - (row0 + down - m + 1.0) / height;
        double leftLon = west + (column0 - m - 1.0) / width;
        double rightLon = west + (column0 + across - m + 1.0) / width;
        if (sampleDatum) {
            topLat = Math.max(topLat, (double) syMax / DATUM_SAMPLE_GRID);
            bottomLat = Math.min(bottomLat, (double) syMin / DATUM_SAMPLE_GRID);
            leftLon = Math.min(leftLon, (double) sxMin / DATUM_SAMPLE_GRID);
            rightLon = Math.max(rightLon, (double) sxMax / DATUM_SAMPLE_GRID);
        }
        double top = Math.min(85.0511, topLat), bottom = Math.max(-85.0511, bottomLat);
        int tileTop = (int) (mercatorY(top, size) / TerrariumTileSource.TILE_SIZE), tileBottom = (int) (mercatorY(bottom, size) / TerrariumTileSource.TILE_SIZE);
        int tileLeft = (int) Math.floor((leftLon + 180) / 360 * (1 << CHECK_ZOOM)), tileRight = (int) Math.floor((rightLon + 180) / 360 * (1 << CHECK_ZOOM));
        for (int ty = Math.max(0, tileTop); ty <= Math.min((1 << CHECK_ZOOM) - 1, tileBottom); ty++)
            for (int tx = tileLeft; tx <= tileRight; tx++) {
                int x = Math.floorMod(tx, 1 << CHECK_ZOOM), y = ty;
                reads.add(() -> { try { tiles.tile(CHECK_ZOOM, x, y); } catch (RuntimeException missing) { /* the bands meet it */ } });
            }
        // And Copernicus under the window's corners and middle, so a margin that reaches into the next degree square
        // has that square's header and block on their way from the start, not from the row that first meets them.
        for (double lat : new double[] {topLat, 0.5 * (topLat + bottomLat), bottomLat})
            for (double lon : new double[] {leftLon, 0.5 * (leftLon + rightLon), rightLon}) {
                if (Math.abs(lat) >= 90) continue;
                reads.add(() -> { try { dem.metres(lat, lon, CHECK_OVERVIEW); } catch (RuntimeException missing) { /* the bands meet it */ } });
            }
        for (int b = 0; b < bands; b++) {
            int from = b * down / bands, to = (b + 1) * down / bands;
            reads.add(() -> {
                Terrarium terrarium = new Terrarium();
                for (int r = from; r < to; r++) {
                    double latitude = south + 1 - (row0 + r - m + 0.5) / height;
                    for (int c = 0; c < across; c++) {
                        int i = r * across + c;
                        difference[i] = copernicus[i] = raw[i] = Float.NaN;
                        if (Math.abs(latitude) >= 90) continue;
                        double longitude = west + (column0 + c - m + 0.5) / width;
                        double cop = dem.metres(latitude, longitude, CHECK_OVERVIEW);
                        if (Double.isNaN(cop)) continue;
                        copernicus[i] = (float) cop;
                        double t = terrarium.metres(latitude, longitude);
                        raw[i] = (float) t;
                        if (!geoid) {
                            if (t > 0) difference[i] = (float) (t - cop);
                            else if (cop < SEA_CRUMB) difference[i] = 0;
                        }
                        // Only query WorldCover where Terrarium already sits significantly under Copernicus (same as v2).
                        if (t != 0 && (t > 0 || cop > SEA_CRUMB) && cop - t > AGREE && ice != null && ice.at(latitude, longitude))
                            sunk[i] = (float) (cop - t);
                    }
                }
            });
        }
        if (sampleDatum) {
            final float[] canon = canonDiff;
            final int fSyMin = syMin, fSxMin = sxMin, fSRows = sRows, fSCols = sCols;
            int sBands = Math.min(CHECK_BANDS, fSRows);
            for (int b = 0; b < sBands; b++) {
                int from = b * fSRows / sBands, to = (b + 1) * fSRows / sBands;
                reads.add(() -> {
                    Terrarium terrarium = new Terrarium();
                    for (int sr = from; sr < to; sr++) {
                        double lat = (fSyMin + sr) / (double) DATUM_SAMPLE_GRID;
                        int rowOff = sr * fSCols;
                        if (Math.abs(lat) >= 90) {
                            Arrays.fill(canon, rowOff, rowOff + fSCols, Float.NaN);
                            continue;
                        }
                        for (int sc = 0; sc < fSCols; sc++) {
                            double lon = CopernicusSource.wrap((fSxMin + sc) / (double) DATUM_SAMPLE_GRID);
                            canon[rowOff + sc] = landDifference(terrarium, lat, lon);
                        }
                    }
                });
            }
        }
        RangeFiles.all(reads);
        DatumGrid fullDatum = null, datumOut = null;
        Window window, landWindow = null, seaWindow = null, seaPosWindow = null;
        if (geoid) {
            if (sampleDatum) fullDatum = estimateDatum(canonDiff, syMin, sxMin, sCols, gyMin, gyMax, gxMin, gxMax);
            if (fullDatum != null) {
                double partNorth = south + 1.0 - (double) row0 / height;
                double partSouth = south + 1.0 - (double) (row0 + rows) / height;
                double partWest = west + (double) column0 / width;
                double partEast = west + (double) (column0 + columns) / width;
                int pGyMin = Math.max(gyMin, (int) Math.floor((partSouth - 1.0 / height) * DATUM_GRID));
                int pGyMax = Math.min(gyMax, (int) Math.floor((partNorth + 1.0 / height) * DATUM_GRID) + 1);
                int pGxMin = Math.max(gxMin, (int) Math.floor((partWest - 1.0 / width) * DATUM_GRID));
                int pGxMax = Math.min(gxMax, (int) Math.floor((partEast + 1.0 / width) * DATUM_GRID) + 1);
                int pRows = pGyMax - pGyMin + 1, pCols = pGxMax - pGxMin + 1;
                float[] sub = new float[pRows * pCols];
                boolean anyPartDatum = false;
                for (int gr = 0; gr < pRows; gr++) {
                    int srcOff = (pGyMin + gr - fullDatum.gy0) * fullDatum.cols + (pGxMin - fullDatum.gx0);
                    int dstOff = gr * pCols;
                    for (int gc = 0; gc < pCols; gc++) {
                        float v = fullDatum.values[srcOff + gc];
                        sub[dstOff + gc] = v;
                        if (v != 0f) anyPartDatum = true;
                    }
                }
                if (anyPartDatum) datumOut = new DatumGrid(pGyMin, pGxMin, pRows, pCols, sub);
            }
            float[] adjLandDiff = new float[across * down];
            float[] seaDiff = new float[across * down];
            float[] seaPos = new float[across * down];
            for (int r = 0; r < down; r++) {
                double lat = south + 1.0 - (row0 + r - m + 0.5) / height;
                int rowOff = r * across;
                for (int c = 0; c < across; c++) {
                    int i = rowOff + c;
                    float cop = copernicus[i];
                    if (cop != cop) {
                        adjLandDiff[i] = seaDiff[i] = seaPos[i] = Float.NaN;
                        continue;
                    }
                    float t = raw[i];
                    double lon = west + (column0 + c - m + 0.5) / width;
                    double d = fullDatum != null ? fullDatum.at(lat, lon) : 0;
                    double tAdj = t > 0f ? t - d : t;
                    if (t > 0f) difference[i] = (float) (tAdj - cop);
                    else if (Math.abs(cop) <= SEA_CRUMB) difference[i] = 0f;
                    adjLandDiff[i] = t > 0f && cop > SEA_CRUMB && !(water != null && beyondSrtm(lat) > 0 && Math.abs(lat) < 90 && water.at(lat, lon)) ? (float) (tAdj - cop) : Float.NaN;
                    if (Math.abs(cop) <= SEA_CRUMB) {
                        if (t == 0f) {
                            seaDiff[i] = 0f;
                            seaPos[i] = 0f;
                        } else if (t > 0f) {
                            float excess = (float) Math.max(0.0, tAdj);
                            seaDiff[i] = excess;
                            seaPos[i] = excess > FJORD_PIXEL_MIN ? 1f : 0f;
                        } else {
                            seaDiff[i] = Float.NaN;
                            seaPos[i] = Float.NaN;
                        }
                    } else {
                        seaDiff[i] = Float.NaN;
                        seaPos[i] = Float.NaN;
                    }
                    if (fullDatum != null) {
                        if (t != 0f && (t > 0f || cop > SEA_CRUMB) && cop - tAdj > AGREE && ice != null) {
                            if (sunk[i] > 0f) {
                                // Loop 1 already confirmed WorldCover snow/ice.
                                sunk[i] = (float) (cop - tAdj);
                            } else if (cop - t <= AGREE && Math.abs(lat) < 90 && ice.at(lat, lon)) {
                                // Only query WorldCover where positive datum subtraction uncovered a sunk glacier pit.
                                sunk[i] = (float) (cop - tAdj);
                            }
                        } else {
                            sunk[i] = 0f;
                        }
                    }
                }
            }
            window = new Window(difference, across, down);
            landWindow = new Window(adjLandDiff, across, down);
            seaWindow = new Window(seaDiff, across, down);
            seaPosWindow = new Window(seaPos, across, down);
        } else {
            window = new Window(difference, across, down);
        }
        // Coastal void ramps: negative Terrarium pixels where Copernicus has land, used to also clear
        // the offshore side of the same resampled -32768 ramp without touching genuine ocean bathymetry.
        boolean[] landVoid = null;
        for (int j = m - SMOOTH; j < m + rows + SMOOTH; j++) for (int k = m - SMOOTH; k < m + columns + SMOOTH; k++) {
            int idx = j * across + k;
            float t = raw[idx], cop = copernicus[idx];
            if (!(t < 0 && cop > SEA_CRUMB) || cop - t <= AGREE) continue;
            float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
            for (int rj = j - SMOOTH; rj <= j + SMOOTH; rj++) for (int rk = k - SMOOTH; rk <= k + SMOOTH; rk++) {
                float v = copernicus[rj * across + rk];
                if (v == v) { low = Math.min(low, v); high = Math.max(high, v); }
            }
            double allow = high >= low ? RELIEF_SHARE * (high - low) : 0;
            if (cop - t > DISAGREE + allow) {
                if (landVoid == null) landVoid = new boolean[across * down];
                landVoid[idx] = true;
            }
        }
        // Trees round each check pixel, for the coarse filler's rule, only where the tiles lie under Copernicus at all.
        Window coarse = wooded != null && beyondSrtm(south + 1.0 - (double) row0 / height, south + 1.0 - (double) (row0 + rows) / height)
                ? trees(landWindow, south, west, width, height, row0, column0, across, down, m) : null;
        float[] landBlunder = geoid && fullDatum != null ? landBlunders(south, west, width, height, row0, column0, rows, columns, m, copernicus, fullDatum, landWindow) : null;
        float[] lakes = water == null ? null : LakeSurfaces.choose(new LakeSources(sampleDatum ? fullDatum : null, sampleDatum, gyMin, gyMax, gxMin, gxMax),
                south, west, height, width, row0, column0, rows, columns);
        byte[] weights = new byte[rows * columns];
        byte[] offshoreVoid = null, landVoidWeights = null;
        boolean any = false, anyOffshoreVoid = false, anyLandVoid = false;
        for (int r = 0; r < rows; r++) {
            double lat = south + 1.0 - (row0 + r + 0.5) / height;
            for (int c = 0; c < columns; c++) {
                int pr = r + m, pc = c + m;
                float rawT = raw[pr * across + pc], rawCop = copernicus[pr * across + pc];
                boolean negOverSea = geoid && rawT < 0f && (rawCop != rawCop || Math.abs(rawCop) <= SEA_CRUMB);
                double weight = 0;
                if (!negOverSea) {
                    double offset = (geoid ? landWindow : window).mean(pr - WIDE, pc - WIDE, pr + WIDE, pc + WIDE);
                    weight = ramp(offset, OFFSET_AGREE, OFFSET_DISAGREE);
                    double localDatum = 0;
                    if (geoid && fullDatum != null) {
                        double lon = west + (column0 + c + 0.5) / width;
                        localDatum = fullDatum.at(lat, lon);
                        if (localDatum != 0 && weight < 1) {
                            weight = Math.max(weight, ramp(-offset, OFFSET_AGREE, OFFSET_DISAGREE));
                        }
                    }
                    if (weight < 1) {
                        double fill = window.mean(pr - SMOOTH, pc - SMOOTH, pr + SMOOTH, pc + SMOOTH);
                        double negLand = 0;
                        if (geoid && localDatum != 0) {
                            negLand = -landWindow.mean(pr - SMOOTH, pc - SMOOTH, pr + SMOOTH, pc + SMOOTH);
                            if (localDatum > 0 && rawT > 0f && rawCop > SEA_CRUMB) {
                                double overSub = Math.min(localDatum, rawCop - (rawT - localDatum));
                                negLand = Math.max(negLand, overSub);
                            }
                        }
                        if (fill > AGREE || negLand > AGREE) {
                            float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                            for (int j = pr - SMOOTH; j <= pr + SMOOTH; j++) for (int k = pc - SMOOTH; k <= pc + SMOOTH; k++) {
                                float v = copernicus[j * across + k];
                                if (v == v) { low = Math.min(low, v); high = Math.max(high, v); }
                            }
                            double allow = high >= low ? RELIEF_SHARE * (high - low) : 0;
                            if (fill > AGREE) weight = Math.max(weight, ramp(fill, AGREE + allow, DISAGREE + allow));
                            if (negLand > AGREE) weight = Math.max(weight, ramp(negLand, AGREE + allow, DISAGREE + allow));
                        }
                        if (geoid && weight < 1
                                && seaWindow.count(pr - SMOOTH, pc - SMOOTH, pr + SMOOTH, pc + SMOOTH) >= FJORD_MIN_SEA_PIXELS
                                && seaPosWindow.mean(pr - SMOOTH, pc - SMOOTH, pr + SMOOTH, pc + SMOOTH) >= FJORD_POS_SHARE) {
                            double seaFill = seaWindow.mean(pr - SMOOTH, pc - SMOOTH, pr + SMOOTH, pc + SMOOTH);
                            weight = Math.max(weight, ramp(seaFill, FJORD_AGREE, FJORD_DISAGREE));
                        }
                        weight = Math.max(weight, ramp(sunk[pr * across + pc], AGREE, DISAGREE));
                    }
                    // Beyond SRTM, open land that the tiles have from a coarse filler lying under Copernicus (#372).
                    if (coarse != null && localDatum == 0 && weight < 1)
                        weight = Math.max(weight, coarseUnder(lat, offset, landWindow, copernicus, coarse, across, pr, pc));
                }
                double voidWeight = 0, landVoidWeight = 0;
                if (!geoid) {
                    if (weight < 1) {
                        float t = rawT, cop = rawCop;
                        if (t < TileRepair.IMPOSSIBLE_DEPTH) {
                            weight = 1;
                        } else if (t < 0) {
                            float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                            boolean nearImpossible = false, nearLandVoid = false, nearLand = false;
                            for (int j = pr - SMOOTH; j <= pr + SMOOTH; j++) for (int k = pc - SMOOTH; k <= pc + SMOOTH; k++) {
                                int n = j * across + k;
                                float cv = copernicus[n];
                                if (cv == cv) {
                                    low = Math.min(low, cv);
                                    high = Math.max(high, cv);
                                    if (cv > SEA_CRUMB) nearLand = true;
                                }
                                if (raw[n] < TileRepair.IMPOSSIBLE_DEPTH) nearImpossible = true;
                                if (landVoid != null && landVoid[n]) nearLandVoid = true;
                            }
                            if (nearImpossible) {
                                weight = 1;
                            } else if (cop > SEA_CRUMB) {
                                double allow = high >= low ? RELIEF_SHARE * (high - low) : 0;
                                weight = Math.max(weight, ramp(cop - t, AGREE + allow, DISAGREE + allow));
                            } else if (nearLandVoid && t < VOID_SHALLOW) {
                                weight = Math.max(weight, ramp(-t, -VOID_SHALLOW, -2 * VOID_SHALLOW));
                            } else if (nearLand && t < COASTAL_ABYSS) {
                                weight = Math.max(weight, ramp(-t, -COASTAL_ABYSS, -COASTAL_ABYSS_FULL));
                            }
                        }
                    }
                } else if (rawT < 0f) {
                    float t = rawT, cop = rawCop;
                    if (t < TileRepair.IMPOSSIBLE_DEPTH) {
                        voidWeight = 1;
                        if (!negOverSea) weight = 1;
                    } else {
                        float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                        boolean nearImpossible = false, nearLandVoid = false;
                        for (int j = pr - SMOOTH; j <= pr + SMOOTH; j++) for (int k = pc - SMOOTH; k <= pc + SMOOTH; k++) {
                            int n = j * across + k;
                            float cv = copernicus[n];
                            if (cv == cv) {
                                low = Math.min(low, cv);
                                high = Math.max(high, cv);
                            }
                            if (raw[n] < TileRepair.IMPOSSIBLE_DEPTH) nearImpossible = true;
                            if (landVoid != null && landVoid[n]) nearLandVoid = true;
                        }
                        if (nearImpossible) {
                            // Only independent void-sentinel evidence may clear fine-resolution sea pixels.
                            voidWeight = 1;
                            if (!negOverSea) weight = 1;
                        } else if (nearLandVoid && t < VOID_SHALLOW) {
                            // Track land-void ramp separately so negOverSea cells never leak into weight and flatten
                            // adjacent positive coastal pixels over fine sea; consumed only on t < 0 fine land.
                            landVoidWeight = ramp(-t, -VOID_SHALLOW, -2 * VOID_SHALLOW);
                        }
                        if (cop > SEA_CRUMB && weight < 1) {
                            double allow = high >= low ? RELIEF_SHARE * (high - low) : 0;
                            weight = Math.max(weight, ramp(cop - t, AGREE + allow, DISAGREE + allow));
                        }
                    }
                }
                // A blunder on land, and the check pixels round it, which hold its flanks, become Copernicus's.
                if (landBlunder != null && weight < 1 && !negOverSea)
                    for (int j = pr - 1; j <= pr + 1; j++) for (int k = pc - 1; k <= pc + 1; k++)
                        weight = Math.max(weight, landBlunder[j * across + k]);
                // A lake at odds is Copernicus's whole. The sea is not its, and what Copernicus has near the sea's level fades to it.
                if (lakes != null && rawCop == rawCop)
                    weight = Math.max(weight, lakes[r * columns + c] * ramp(Math.abs(rawCop), SEA_CRUMB, LakeSurfaces.SEA));
                int quantised = (int) Math.round(weight * 255);
                weights[r * columns + c] = (byte) quantised;
                any |= quantised > 0;
                if (voidWeight > 0) {
                    int qv = (int) Math.round(voidWeight * 255);
                    if (qv > 0) {
                        if (offshoreVoid == null) offshoreVoid = new byte[rows * columns];
                        offshoreVoid[r * columns + c] = (byte) qv;
                        anyOffshoreVoid = true;
                    }
                }
                if (landVoidWeight > 0) {
                    int ql = (int) Math.round(landVoidWeight * 255);
                    if (ql > 0) {
                        if (landVoidWeights == null) landVoidWeights = new byte[rows * columns];
                        landVoidWeights[r * columns + c] = (byte) ql;
                        anyLandVoid = true;
                    }
                }
            }
        }
        // Where Copernicus has open sea: no land in the check pixel or the eight round it. Past its squares is ocean.
        byte[] sea = null;
        if (geoid) {
            for (int r = 0; r < rows; r++) for (int c = 0; c < columns; c++) {
                int at = (r + m) * across + c + m;
                if (!(Math.abs(copernicus[at]) <= SEA_CRUMB)) continue;
                boolean open = true;
                for (int j = -1; j <= 1 && open; j++) for (int k = -1; k <= 1; k++) {
                    float v = copernicus[at + j * across + k];
                    if (v == v && Math.abs(v) > SEA_CRUMB) { open = false; break; }
                }
                if (!open) continue;
                float high = 0;
                for (int j = -BLUNDER_CLEAR; j <= BLUNDER_CLEAR; j++) for (int k = -BLUNDER_CLEAR; k <= BLUNDER_CLEAR; k++) {
                    float v = copernicus[at + j * across + k];
                    if (v > high) high = v;
                }
                if (sea == null) sea = new byte[rows * columns];
                sea[r * columns + c] = (byte) Math.min(255, 1 + (int) Math.ceil(high / CEILING_STEP));
            }
        }
        return new Part(width, height, row0, column0, rows, columns,
                any ? weights : null,
                anyOffshoreVoid ? offshoreVoid : null,
                anyLandVoid ? landVoidWeights : null,
                datumOut, sea);
    }

    /** Whether any latitude between these lies outside SRTM's 56°S to 60°N, where the composite has no SRTM. */
    private static boolean beyondSrtm(double north, double south) { return north > DATUM_NORTH_FROM || south < -DATUM_SOUTH_FROM; }

    /** How far outside SRTM a latitude lies: 0 inside it, 1 a degree past its edge's taper. */
    static double beyondSrtm(double latitude) {
        return Math.max(ramp(latitude, DATUM_NORTH_FROM, DATUM_NORTH_TO), ramp(-latitude, DATUM_SOUTH_FROM, DATUM_SOUTH_TO));
    }

    /**
     * The share of trees in the land cover round each check pixel of a part's window, as a window of 1 where the
     * cover has trees and 0 where it has not; null where the tiles nowhere in the part lie under Copernicus
     * by as much as {@link #coarseUnder} asks, so the cover is never read for nothing.
     */
    private Window trees(Window land, int south, int west, int width, int height, int row0, int column0, int across, int down, int m) {
        boolean under = false;
        for (int r = m; r < down - m && !under; r++) for (int c = m; c < across - m; c++) {
            double near = land.mean(r - SMOOTH, c - SMOOTH, r + SMOOTH, c + SMOOTH), wide = land.mean(r - WIDE, c - WIDE, r + WIDE, c + WIDE);
            if (-near > AGREE || -wide > OFFSET_AGREE) { under = true; break; }
        }
        if (!under) return null;
        float[] wooded = new float[across * down];
        for (int r = 0; r < down; r++) {
            double latitude = south + 1.0 - (row0 + r - m + 0.5) / height;
            for (int c = 0; c < across; c++) {
                if (Math.abs(latitude) >= 90) { wooded[r * across + c] = Float.NaN; continue; }
                double longitude = CopernicusSource.wrap(west + (column0 + c - m + 0.5) / width);
                wooded[r * across + c] = this.wooded.at(latitude, longitude) ? 1f : 0f;
            }
        }
        return new Window(wooded, across, down);
    }

    /**
     * Weight toward Copernicus of a check pixel on open land beyond SRTM where the tiles lie under it (#372). North of
     * 60°N the composite takes ArcticDEM, on the ellipsoid and so standing over Copernicus, which the datum brings down;
     * where ArcticDEM has gaps, as on Vestmannaeyjar and Grímsey and in strips a few kilometres wide across Iceland, it
     * filled them from a far coarser survey on the sea's datum, which lies 10 to 50 m under the real ground, rounds its
     * hills off and stands in blocks a hundred metres and more across with straight edges, out into the sea. Copernicus
     * holds the ground there to within a few metres of the surveyed tops. Its surface stands over bare ground only by
     * the trees and buildings on it, so where the land round about has hardly any trees, the tiles lying well under it
     * are the tiles' fault: from {@value #OFFSET_AGREE} m to {@value #OFFSET_DISAGREE} m under it over the wide window, as
     * an offset of the whole ground, or from {@value #AGREE} m to {@value #DISAGREE} m plus a quarter of its relief over
     * the narrow one. Woods, where Copernicus stands on the canopy over the tiles' bare earth, keep the tiles, from
     * {@value #COARSE_TREES_FROM} of the wide window under trees to wholly at {@value #COARSE_TREES_TO}.
     */
    private static double coarseUnder(double latitude, double offset, Window land, float[] copernicus, Window trees, int across, int pr, int pc) {
        double band = beyondSrtm(latitude);
        if (band <= 0) return 0;
        double weight = ramp(-offset, OFFSET_AGREE, OFFSET_DISAGREE);
        double near = -land.mean(pr - SMOOTH, pc - SMOOTH, pr + SMOOTH, pc + SMOOTH);
        if (weight < 1 && near > AGREE) {
            float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
            for (int j = pr - SMOOTH; j <= pr + SMOOTH; j++) for (int k = pc - SMOOTH; k <= pc + SMOOTH; k++) {
                float v = copernicus[j * across + k];
                if (v == v) { low = Math.min(low, v); high = Math.max(high, v); }
            }
            double allow = high >= low ? RELIEF_SHARE * (high - low) : 0;
            weight = Math.max(weight, ramp(near, AGREE + allow, DISAGREE + allow));
        }
        if (weight <= 0) return 0;
        double wooded = trees.mean(pr - WIDE, pc - WIDE, pr + WIDE, pc + WIDE);
        if (wooded != wooded) return 0;
        return weight * band * (1 - ramp(wooded, COARSE_TREES_FROM, COARSE_TREES_TO));
    }

    /**
     * How much each check pixel of a part, and of the one-pixel ring round it, is a blunder on land, from 0 to 1,
     * over the check's window ({@code across} = columns + 2m); null where none is. Only where the tiles carry the
     * ellipsoid's datum, which is where they come from ArcticDEM: its stereo heights matched clouds and shadows
     * at the wrong height in patches a few hundred metres across, which stood as round hills and mesas, a
     * hundred metres and more high, on Iceland's plains and slopes (#366). The tiles are read at
     * {@value #LAND_BLUNDER_POINTS}² points across a check pixel, so a blunder smaller than one is still seen, and
     * set against the highest Copernicus has within a check pixel of it at its full pixels, which reach a hill's or
     * a crag's top as the tiles do. Blunders over Copernicus's sea are {@link #clearBlunders}'.
     */
    private float[] landBlunders(int south, int west, int width, int height, int row0, int column0, int rows, int columns,
                                 int m, float[] copernicus, DatumGrid datum, Window land) {
        int across = columns + 2 * m;
        // Check pixels whose check tiles stand well above Copernicus somewhere across them, with the datum there.
        Terrarium coarse = new Terrarium();
        int[] candidates = new int[16];
        // Each candidate's offset, and the height above Copernicus from which it is a blunder.
        double[] offsets = new double[32];
        int count = 0;
        for (int r = m - 1; r <= m + rows; r++) {
            double latitude = south + 1.0 - (row0 + r - m + 0.5) / height;
            if (Math.abs(latitude) >= 89) continue;
            for (int c = m - 1; c <= m + columns; c++) {
                double longitude = west + (column0 + c - m + 0.5) / width;
                double offset = datum.at(latitude, longitude);
                if (offset == 0) continue;
                // And by as much again as the tiles stand above Copernicus over the land round it: where the datum falls
                // short of that, as it tapers toward a coast, and where the two differ over a kilometre or more, as over
                // lava or ice laid down or worn away between their surveys. A blunder stands above the ground round it.
                double misfit = Math.max(land.mean(Math.max(0, r - WIDE), Math.max(0, c - WIDE), Math.min(rows + 2 * m - 1, r + WIDE), Math.min(across - 1, c + WIDE)),
                        ring(land, r, c, LAND_BLUNDER_RING));
                if (misfit > 0) offset += misfit;
                float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                for (int j = r - 1; j <= r + 1; j++) for (int k = c - 1; k <= c + 1; k++) {
                    float v = copernicus[j * across + k];
                    if (v == v) { low = Math.min(low, v); high = Math.max(high, v); }
                }
                if (!(high > SEA_CRUMB)) continue;
                double from = LAND_BLUNDER + Math.min(LAND_BLUNDER_RELIEF, RELIEF_SHARE * (high - low));
                if (!(above(coarse, latitude, longitude, height, width, LAND_BLUNDER_POINTS, offset, CHECK_OVERVIEW, 0) > Math.max(LAND_BLUNDER_SEEN, from - LAND_BLUNDER_CANDIDATE))) continue;
                if (count == candidates.length) {
                    candidates = Arrays.copyOf(candidates, 2 * count);
                    offsets = Arrays.copyOf(offsets, 4 * count);
                }
                candidates[count] = r * across + c;
                offsets[2 * count] = offset;
                offsets[2 * count++ + 1] = from;
            }
        }
        if (count == 0) return null;
        // The check's tiles round a small blunder off by half and more: read the finer ones, all at once, against the
        // highest Copernicus has within a pixel and a half of each point at its full pixels, which a crag's top
        // reaches as well as the tiles do.
        Terrarium fine = new Terrarium(LAND_BLUNDER_ZOOM);
        List<Runnable> reads = new ArrayList<>();
        java.util.Set<Long> asked = new java.util.HashSet<>(), blocks = new java.util.HashSet<>();
        for (int n = 0; n < count; n++) {
            int r = candidates[n] / across, c = candidates[n] % across;
            double latitude = south + 1.0 - (row0 + r - m + 0.5) / height, longitude = west + (column0 + c - m + 0.5) / width;
            for (double lat : new double[] {latitude + 0.5 / height, latitude - 0.5 / height})
                for (double lon : new double[] {longitude - 0.5 / width, longitude + 0.5 / width}) {
                    long key = fine.key(lat, lon);
                    if (asked.add(key)) reads.add(() -> fine.load(key));
                }
            // Copernicus's full pixels, a block of them about every twentieth of a degree.
            if (blocks.add((long) Math.floor(latitude * 20) << 32 ^ (long) Math.floor(longitude * 20) & 0xFFFFFFFFL))
                reads.add(() -> dem.metres(latitude, longitude, LAND_BLUNDER_OVERVIEW));
        }
        RangeFiles.all(reads);
        float[] found = null;
        for (int n = 0; n < count; n++) {
            int r = candidates[n] / across, c = candidates[n] % across;
            double latitude = south + 1.0 - (row0 + r - m + 0.5) / height, longitude = west + (column0 + c - m + 0.5) / width;
            double excess = above(fine, latitude, longitude, height, width, LAND_BLUNDER_FINE_POINTS, offsets[2 * n], LAND_BLUNDER_OVERVIEW, 1);
            double from = offsets[2 * n + 1], blunder = ramp(excess, from, from + LAND_BLUNDER_SPAN);
            if (blunder <= 0) continue;
            if (found == null) found = new float[across * (rows + 2 * m)];
            found[candidates[n]] = (float) blunder;
        }
        return found;
    }

    /** The mean over the check pixels from 2 to {@code reach} either side of one, NaN-free; 0 where none is known. */
    private static double ring(Window window, int r, int c, int reach) {
        int outer = window.count(r - reach, c - reach, r + reach, c + reach), inner = window.count(r - 1, c - 1, r + 1, c + 1);
        if (outer - inner <= 0) return 0;
        return (window.mean(r - reach, c - reach, r + reach, c + reach) * outer - window.mean(r - 1, c - 1, r + 1, c + 1) * inner) / (outer - inner);
    }

    /**
     * How far the tiles, less {@code offset}, stand at most above Copernicus at {@code points}² points spread across
     * a check pixel: above the highest Copernicus has at an overview within {@code reach} of its pixels of each point.
     * Where Copernicus has the sea or no file at a point, the point is not weighed.
     */
    private double above(Terrarium tiles, double latitude, double longitude, int height, int width, int points, double offset, int overview, int reach) {
        int[] dims = dem.size(latitude, longitude, overview);
        if (dims == null) return 0;
        double most = 0;
        for (int j = 0; j < points; j++) {
            double lat = latitude + (0.5 - (j + 0.5) / points) / height;
            for (int k = 0; k < points; k++) {
                double lon = longitude + ((k + 0.5) / points - 0.5) / width;
                double t = tiles.metres(lat, lon) - offset;
                if (!(t - most > SEA_CRUMB)) continue;
                double c = -Double.MAX_VALUE;
                for (int dj = -reach; dj <= reach && t - c > most; dj++)
                    for (int dk = -reach; dk <= reach; dk++) {
                        double v = dem.metres(lat + (double) dj / dims[1], lon + (double) dk / dims[0], overview);
                        if (v == v && v > c) c = v;
                    }
                if (!(c > SEA_CRUMB)) continue;
                most = Math.max(most, t - c);
            }
        }
        return most;
    }

    /**
     * Estimates a smooth, signed coherent regional datum offset on the shared global geographic lattice
     * ({@value #DATUM_GRID} nodes/degree) from canonical land-to-land samples ({@code canonDiff}). Because every
     * node's coordinates and sampling window depend solely on global lattice indices, adjacent 0.25° parts and
     * 1° degree squares (even across latitude-band column width changes) agree identically at shared nodes, and
     * nodes touching a missing open-ocean Copernicus square evaluate to 0 so datum tapers smoothly to 0 at
     * coverage boundaries.
     */
    private DatumGrid estimateDatum(float[] canonDiff, int syMin, int sxMin, int sCols,
                                    int gyMin, int gyMax, int gxMin, int gxMax) {
        // Conservative early exit: a node with n >= MIN_LAND_SAMPLES and positive median > OFFSET_AGREE
        // (or negative median < -NEGATIVE_OFFSET_AGREE) requires at least (MIN_LAND_SAMPLES + 1) / 2 such samples.
        int minTrigger = (MIN_LAND_SAMPLES + 1) / 2;
        int shifted = 0;
        for (float d : canonDiff) {
            if ((d > OFFSET_AGREE || d < -NEGATIVE_OFFSET_AGREE) && ++shifted >= minTrigger) break;
        }
        if (shifted < minTrigger) return null;
        int minS = Math.max(-90, Math.floorDiv(gyMin - 1, DATUM_GRID));
        int maxS = Math.min(89, Math.floorDiv(gyMax, DATUM_GRID));
        int minW = Math.floorDiv(gxMin - 1, DATUM_GRID);
        int maxW = Math.floorDiv(gxMax, DATUM_GRID);
        int covRows = Math.max(0, maxS - minS + 1), covCols = Math.max(0, maxW - minW + 1);
        byte[] coverState = null;
        int cRows = gyMax - gyMin + 1;
        int cCols = gxMax - gxMin + 1;
        float[] coarse = new float[cRows * cCols];
        int maxWindow = (2 * DATUM_SAMPLE_RADIUS + 1) * (2 * DATUM_SAMPLE_RADIUS + 1);
        float[] sample = new float[maxWindow], dev = new float[maxWindow];
        boolean anyDatum = false;
        for (int cr = 0; cr < cRows; cr++) {
            int gy = gyMin + cr;
            double nodeLat = gy / (double) DATUM_GRID;
            double latBand = Math.max(ramp(nodeLat, DATUM_NORTH_FROM, DATUM_NORTH_TO), ramp(-nodeLat, DATUM_SOUTH_FROM, DATUM_SOUTH_TO));
            if (latBand == 0) continue;
            int scy = gy * DATUM_SAMPLE_SUB - syMin;
            for (int cc = 0; cc < cCols; cc++) {
                int gx = gxMin + cc;
                int scx = gx * DATUM_SAMPLE_SUB - sxMin;
                int n = 0;
                for (int j = scy - DATUM_SAMPLE_RADIUS; j <= scy + DATUM_SAMPLE_RADIUS; j++) {
                    int off = j * sCols;
                    for (int k = scx - DATUM_SAMPLE_RADIUS; k <= scx + DATUM_SAMPLE_RADIUS; k++) {
                        float d = canonDiff[off + k];
                        if (d == d) sample[n++] = d;
                    }
                }
                float nodeDatum = (float) (regional(sample, dev, n) * latBand);
                if (nodeDatum != 0f) {
                    if (coverState == null) coverState = new byte[covRows * covCols];
                    if (!nodeCovered(gy, gx, minS, maxS, minW, covCols, coverState)) continue;
                    coarse[cr * cCols + cc] = nodeDatum;
                    anyDatum = true;
                }
            }
        }
        return anyDatum ? new DatumGrid(gyMin, gxMin, cRows, cCols, coarse) : null;
    }

    /** The regional shift, before its latitude's share, that {@code n} land samples agree on; 0 where they do not. Sorts them. */
    private static double regional(float[] sample, float[] dev, int n) {
        if (n < MIN_LAND_SAMPLES) return 0;
        Arrays.sort(sample, 0, n);
        double median = (n & 1) == 1 ? sample[n / 2] : 0.5 * (sample[n / 2 - 1] + sample[n / 2]);
        double absMedian = Math.abs(median);
        double minAgree = median > 0 ? OFFSET_AGREE : NEGATIVE_OFFSET_AGREE;
        double maxDisagree = median > 0 ? OFFSET_DISAGREE : NEGATIVE_OFFSET_DISAGREE;
        if (absMedian <= minAgree) return 0;
        int q1 = n / 4, q3 = n - q1;
        // Reject windows mixing strong opposing signs across the interquartile range.
        if (median > 0 ? sample[q1] < -OFFSET_AGREE : sample[q3 - 1] > OFFSET_AGREE) return 0;
        double sum = 0;
        for (int k = q1; k < q3; k++) sum += sample[k];
        double trimmed = sum / (q3 - q1);
        if (Math.signum(trimmed) != Math.signum(median)) return 0;
        double absTrimmed = Math.abs(trimmed);
        if (absTrimmed <= minAgree) return 0;
        for (int k = 0; k < n; k++) dev[k] = (float) Math.abs(sample[k] - median);
        Arrays.sort(dev, 0, n);
        double mad = (n & 1) == 1 ? dev[n / 2] : 0.5 * (dev[n / 2 - 1] + dev[n / 2]);
        // Semi-IQR catches bimodal step boundaries (>50% shifted, ~40% aligned) where MAD alone collapses to 0.
        double spread = Math.max(mad, 0.5 * (sample[q3 - 1] - sample[q1]));
        double offsetWeight = ramp(absTrimmed, minAgree, maxDisagree);
        double madAllow = Math.max(DATUM_MAD_MIN, DATUM_MAD_SHARE * absTrimmed);
        double madReject = Math.max(DATUM_MAD_MAX, DATUM_MAD_REJECT_SHARE * absTrimmed);
        double coherence = 1.0 - ramp(spread, madAllow, madReject);
        return trimmed * offsetWeight * coherence;
    }

    /** Whether every Copernicus 1° square touching global lattice node {@code (gy, gx)} has coverage, queried lazily. */
    private boolean nodeCovered(int gy, int gx, int minS, int maxS, int minW, int covCols, byte[] coverState) {
        int s0 = Math.floorDiv(gy, DATUM_GRID);
        int sFrom = Math.floorDiv(gy - 1, DATUM_GRID);
        int w0 = Math.floorDiv(gx, DATUM_GRID);
        int wFrom = Math.floorDiv(gx - 1, DATUM_GRID);
        for (int s = sFrom; s <= s0; s++) {
            if (s < -90 || s > 89) continue;
            if (s < minS || s > maxS) return false;
            for (int w = wFrom; w <= w0; w++) {
                int idx = (s - minS) * covCols + (w - minW);
                byte state = coverState[idx];
                if (state == 0) {
                    state = (byte) (dem.covers(s + 0.5, wrapWest(w) + 0.5) ? 1 : -1);
                    coverState[idx] = state;
                }
                if (state < 0) return false;
            }
        }
        return true;
    }

    /**
     * Regional shifts at nodes of the {@value #DATUM_GRID} lattice that lakes asked for, by {@link LakeSources#key}, shared by the
     * parts. Only those whose every read was whole: one that met a refused square of Copernicus, or a tile mended
     * without a neighbour, is good for the check that asked, and the next works it out again.
     */
    private final LruMap<Long, Float> shifts = new LruMap<>(64);
    private static final int MAX_SHIFTS = 1 << 15;

    /**
     * What lakes are weighed by. The regional shift is what {@link #estimateDatum} has in every part, worked out node by
     * node where it is asked: a lake is weighed whole, and may run far past the part being checked. For one thread.
     */
    private final class LakeSources implements LakeSurfaces.Sources {
        private final Map<Long, Float> samples = new java.util.HashMap<>(), nodes = new java.util.HashMap<>();
        /** Samples of nodes that a read not whole went into, and whether the node being worked out has one. */
        private final java.util.Set<Long> unsettled = new java.util.HashSet<>();
        private boolean settled;
        private final Terrarium terrarium = new Terrarium();
        private final float[] sample = new float[(2 * DATUM_SAMPLE_RADIUS + 1) * (2 * DATUM_SAMPLE_RADIUS + 1)], dev = new float[sample.length];
        /** The part's own lattice, null for all 0, and the nodes it answers for where it was worked out at all. */
        private final DatumGrid part;
        private final boolean worked;
        private final int gyMin, gyMax, gxMin, gxMax;
        /** The lattice cell asked last, and its corners. */
        private int cellY = Integer.MIN_VALUE, cellX;
        private double d00, d01, d10, d11;

        LakeSources(DatumGrid part, boolean worked, int gyMin, int gyMax, int gxMin, int gxMax) {
            this.part = part;
            this.worked = worked;
            this.gyMin = gyMin;
            this.gyMax = gyMax;
            this.gxMin = gxMin;
            this.gxMax = gxMax;
        }

        @Override public boolean water(double latitude, double longitude) { return water.at(latitude, longitude); }
        @Override public double copernicus(double latitude, double longitude) { return dem.metres(latitude, longitude, CHECK_OVERVIEW); }
        @Override public double tiles(double latitude, double longitude) { return terrarium.metres(latitude, longitude); }

        /** Not one after another: a lake that runs past the part reads tiles the check did not. */
        @Override public void ahead(double[] latitudes, double[] longitudes, int count) {
            java.util.Set<Long> keys = new java.util.HashSet<>(), cells = new java.util.HashSet<>(), squares = new java.util.HashSet<>();
            List<Runnable> reads = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                keys.add(terrarium.key(latitudes[i], longitudes[i]));
                if (beyondSrtm(latitudes[i]) == 0) continue;
                int gy = (int) Math.floor(latitudes[i] * DATUM_GRID), gx = (int) Math.floor(longitudes[i] * DATUM_GRID);
                if (!cells.add(key(gy, gx)) || known(gy, gx) && known(gy, gx + 1) && known(gy + 1, gx) && known(gy + 1, gx + 1)) continue;
                double around = DATUM_SAMPLE_RADIUS / (double) DATUM_SAMPLE_GRID, cell = 1.0 / DATUM_GRID;
                for (double latitude : new double[] {gy * cell - around, (gy + 1) * cell + around})
                    for (double longitude : new double[] {gx * cell - around, (gx + 1) * cell + around}) {
                        if (Math.abs(latitude) >= 90) continue;
                        double at = CopernicusSource.wrap(longitude);
                        keys.add(terrarium.key(latitude, at));
                        // Half a degree is within one block of either source.
                        if (squares.add(key((int) Math.floor(2 * latitude), (int) Math.floor(2 * at))))
                            reads.add(() -> { try { dem.metres(latitude, at, CHECK_OVERVIEW); water.at(latitude, at); } catch (RuntimeException missing) { /* met again where it is read */ } });
                    }
            }
            for (long key : keys) reads.add(() -> { try { terrarium.load(key); } catch (RuntimeException missing) { /* met again where it is read */ } });
            if (reads.size() > 1) RangeFiles.all(reads);
        }

        @Override public double shift(double latitude, double longitude) {
            if (beyondSrtm(latitude) == 0 && beyondSrtm(latitude + 1.0 / DATUM_GRID) == 0 && beyondSrtm(latitude - 1.0 / DATUM_GRID) == 0) return 0;
            double fy = latitude * DATUM_GRID, fx = CopernicusSource.wrap(longitude) * DATUM_GRID;
            int gy = (int) Math.floor(fy), gx = (int) Math.floor(fx);
            if (gy != cellY || gx != cellX) {
                d00 = node(gy, gx);
                d01 = node(gy, gx + 1);
                d10 = node(gy + 1, gx);
                d11 = node(gy + 1, gx + 1);
                cellY = gy;
                cellX = gx;
            }
            double ty = fy - gy, tx = fx - gx;
            return (d00 * (1 - tx) + d01 * tx) * (1 - ty) + (d10 * (1 - tx) + d11 * tx) * ty;
        }

        private static long key(int gy, int gx) { return (long) gy << 32 | gx & 0xFFFFFFFFL; }

        private boolean inPart(int gy, int gx) { return worked && gy >= gyMin && gy <= gyMax && gx >= gxMin && gx <= gxMax; }

        private boolean known(int gy, int gx) {
            if (inPart(gy, gx) || beyondSrtm(gy / (double) DATUM_GRID) == 0) return true;
            synchronized (shifts) { return shifts.containsKey(key(gy, gx)); }
        }

        private float node(int gy, int gx) {
            double band = beyondSrtm(gy / (double) DATUM_GRID);
            if (band == 0) return 0;
            if (inPart(gy, gx)) return part == null ? 0 : part.values[(gy - gyMin) * part.cols + gx - gxMin];
            long key = key(gy, gx);
            Float known = nodes.get(key);
            if (known != null) return known;
            synchronized (shifts) { known = shifts.get(key); }
            float value = known != null ? known : estimate(gy, gx, band);
            nodes.put(key, value);
            if (known == null && settled) synchronized (shifts) { shifts.putAndTrim(key, value, MAX_SHIFTS); }
            return value;
        }

        private float estimate(int gy, int gx, double band) {
            settled = true;
            terrarium.whole = true;
            long refused = dem.refused();
            int n = 0;
            for (int j = -DATUM_SAMPLE_RADIUS; j <= DATUM_SAMPLE_RADIUS; j++)
                for (int k = -DATUM_SAMPLE_RADIUS; k <= DATUM_SAMPLE_RADIUS; k++) {
                    float d = sample(gy * DATUM_SAMPLE_SUB + j, gx * DATUM_SAMPLE_SUB + k);
                    if (d == d) sample[n++] = d;
                }
            float value = (float) (regional(sample, dev, n) * band);
            if (!terrarium.whole || dem.refused() != refused) {
                settled = false;
                for (int j = -DATUM_SAMPLE_RADIUS; j <= DATUM_SAMPLE_RADIUS; j++)
                    for (int k = -DATUM_SAMPLE_RADIUS; k <= DATUM_SAMPLE_RADIUS; k++) unsettled.add(key(gy * DATUM_SAMPLE_SUB + j, gx * DATUM_SAMPLE_SUB + k));
            }
            refused = dem.refused();
            if (value != 0f && !covered(gy, gx)) value = 0f;
            settled &= dem.refused() == refused;
            return value;
        }

        private float sample(int sy, int sx) {
            long key = key(sy, sx);
            Float known = samples.get(key);
            if (known != null) {
                settled &= !unsettled.contains(key);
                return known;
            }
            float value = landDifference(terrarium, sy / (double) DATUM_SAMPLE_GRID, CopernicusSource.wrap(sx / (double) DATUM_SAMPLE_GRID));
            samples.put(key, value);
            return value;
        }

        private boolean covered(int gy, int gx) {
            for (int s = Math.max(-90, Math.floorDiv(gy - 1, DATUM_GRID)); s <= Math.min(89, Math.floorDiv(gy, DATUM_GRID)); s++)
                for (int w = Math.floorDiv(gx - 1, DATUM_GRID); w <= Math.floorDiv(gx, DATUM_GRID); w++)
                    if (!dem.covers(s + 0.5, wrapWest(w) + 0.5)) return false;
            return true;
        }
    }

    /** How far the tiles stand above Copernicus at a point on land, a sample of the regional shift; NaN where it says nothing. */
    private float landDifference(Terrarium terrarium, double lat, double lon) {
        if (Math.abs(lat) >= 90) return Float.NaN;
        double cop = dem.metres(lat, lon, CHECK_OVERVIEW);
        if (Double.isNaN(cop) || !(cop > SEA_CRUMB)) return Float.NaN;
        // A lake the tiles have right, among land they have too high, says nothing of the land's shift.
        if (water != null && water.at(lat, lon)) return Float.NaN;
        double t = terrarium.metres(lat, lon);
        if (!(t > 0)) return Float.NaN;
        double d = t - cop;
        return Math.abs(d) > MAX_DATUM_OFFSET ? Float.NaN : (float) d;
    }

    /** 0 up to {@code from}, 1 from {@code to}, smooth between. */
    static double ramp(double value, double from, double to) {
        double t = Math.max(0, Math.min(1, (value - from) / (to - from)));
        return t * t * (3 - 2 * t);
    }

    /** Means of the known values over rectangles of a grid, from summed-area tables. */
    private static final class Window {
        private final int across;
        private final double[] sum;
        private final int[] count;

        Window(float[] values, int across, int down) {
            this.across = across + 1;
            sum = new double[(across + 1) * (down + 1)];
            count = new int[(across + 1) * (down + 1)];
            for (int r = 0; r < down; r++) {
                double rowSum = 0;
                int rowCount = 0;
                for (int c = 0; c < across; c++) {
                    float v = values[r * across + c];
                    if (v == v) { rowSum += v; rowCount++; }
                    int at = (r + 1) * this.across + c + 1;
                    sum[at] = sum[at - this.across] + rowSum;
                    count[at] = count[at - this.across] + rowCount;
                }
            }
        }

        /** Count of known values over rows {@code r0..r1} and columns {@code c0..c1} inclusive. */
        int count(int r0, int c0, int r1, int c1) {
            int a = r0 * across + c0, b = r0 * across + c1 + 1, d = (r1 + 1) * across + c0, e = (r1 + 1) * across + c1 + 1;
            return count[e] - count[b] - count[d] + count[a];
        }

        /** Mean over rows {@code r0..r1} and columns {@code c0..c1} inclusive; 0 where none is known. */
        double mean(int r0, int c0, int r1, int c1) {
            int a = r0 * across + c0, b = r0 * across + c1 + 1, d = (r1 + 1) * across + c0, e = (r1 + 1) * across + c1 + 1;
            int n = count[e] - count[b] - count[d] + count[a];
            return n == 0 ? 0 : (sum[e] - sum[b] - sum[d] + sum[a]) / n;
        }
    }

    /** Bilinear Terrarium metres at the check zoom, or another, remembering the tiles read. */
    private final class Terrarium {
        private final int zoom;
        private final Map<Long, float[]> read = new ConcurrentHashMap<>();
        /** Tiles read that were mended without a neighbour. */
        private final java.util.Set<Long> unmended = ConcurrentHashMap.newKeySet();
        private long key = -1;
        private float[] tile;
        /** Cleared by a pixel read from such a tile; set again by whoever asks. */
        private boolean whole = true, tileWhole;

        Terrarium() { this(CHECK_ZOOM); }

        Terrarium(int zoom) { this.zoom = zoom; }

        /** The key of the tile holding a point. */
        long key(double latitude, double longitude) {
            long size = (long) TerrariumTileSource.TILE_SIZE << zoom;
            long gx = Math.floorMod((long) Math.floor((CopernicusSource.wrap(longitude) + 180) / 360 * size), size);
            long gy = Math.max(0, Math.min(size - 1, (long) Math.floor(Mercator.row(Math.toRadians(Math.max(-85.0511, Math.min(85.0511, latitude))), size))));
            return (gx >> 8) << 32 | gy >> 8;
        }

        /** Reads the tile of a key ahead of {@link #metres}. */
        void load(long key) { tileOf(key); }

        /**
         * A key's tile, read outside the map: a read inside {@code computeIfAbsent} waited on its download while
         * holding the map's lock, which pins a virtual thread to its carrier. A new place had more such waits than
         * carriers, so the downloads' own threads could not run to read their bodies until a timeout ended them.
         * The tile source shares one download among all who ask.
         */
        private float[] tileOf(long k) {
            float[] known = read.get(k);
            if (known != null) return known;
            GlobalElevation.Reading fetched = tiles.reading(zoom, (int) (k >>> 32), (int) (k & 0xFFFFFFFFL));
            // Marked first, so that whoever finds the tile finds the mark.
            if (!fetched.clean()) unmended.add(k);
            float[] raced = read.putIfAbsent(k, fetched.values());
            return raced != null ? raced : fetched.values();
        }

        double metres(double latitude, double longitude) {
            long size = (long) TerrariumTileSource.TILE_SIZE << zoom;
            double phi = Math.toRadians(Math.max(-85.0511, Math.min(85.0511, latitude)));
            double px = (CopernicusSource.wrap(longitude) + 180) / 360 * size - 0.5;
            double py = Mercator.row(phi, size) - 0.5;
            long x0 = (long) Math.floor(px), y0 = (long) Math.floor(py);
            double tx = px - x0, ty = py - y0;
            return (pixel(x0, y0, size) * (1 - tx) + pixel(x0 + 1, y0, size) * tx) * (1 - ty)
                    + (pixel(x0, y0 + 1, size) * (1 - tx) + pixel(x0 + 1, y0 + 1, size) * tx) * ty;
        }

        private float pixel(long gx, long gy, long size) {
            gx = Math.floorMod(gx, size);
            gy = Math.max(0, Math.min(size - 1, gy));
            long k = (gx >> 8) << 32 | gy >> 8;
            if (k != key) {
                tile = tileOf(k);
                key = k;
                tileWhole = !unmended.contains(k);
            }
            if (!tileWhole) whole = false;
            return tile[(int) ((gy & 255) * 256 + (gx & 255))];
        }
    }

    /** Global pixel row of a latitude at a map size. */
    private static double mercatorY(double latitude, long size) {
        return Mercator.row(Math.toRadians(latitude), size);
    }

    /** Latitude in degrees of a global pixel row position at a map size. */
    private static double latitude(double row, long size) {
        return Mercator.latitude(Math.max(0, Math.min(size, row)), size);
    }

    private static int wrapWest(int west) { return Math.floorMod(west + 180, 360) - 180; }
}
