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
 * set of Web Mercator tiles, laid over the Terrarium composite, dataset id {@value #DATASET_ID}.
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
 * <p>What a pixel takes depends only on its place, the survey round it and the composite there, never on its
 * tile, so neighbours agree. Zooms agree but for the source's rounding, a quarter of a metre at zoom 12: over a sea
 * bed of the composite's it moves a reading of about 1 m by part of the depth there, and a place that reads just
 * about {@link #NEAR_SEA} from 0 can be sea at one zoom and ground at another. Zoom 11, in whole metres, is read
 * from zoom 12 in each quarter where its rounding could do the same. Single pixels at the rim of
 * a hole or a pit can differ more, as {@link #reach} falls on whole pixels. Along the edge of the list the
 * source eases in over {@link #EDGE} of a zoom-12 tile, some 400 m in Germany. At the shore it does not ease:
 * the composite's false heights would come back along it.
 *
 * <p>Mapterhorn writes 0 for the sea, for a place without data, and for ground at sea level alike. A reading
 * more than {@link #NEAR_SEA} from 0 is ground and always wins. One nearer is ground too beside a deep pit, or
 * where low ground meets 0 over an old pit of the composite's. Elsewhere the composite's open sea stays
 * exactly 0, as some surveys read the water's own height there; its sea bed stays too, but gives way to what the land
 * cover has as dry, a marsh or a polder, unless the survey has a hole there; its land gives way unless the survey
 * has a hole there and the land is too high to be sea ({@link #hole}).
 *
 * <p>In harbours and river mouths some surveys read the water well above 0, up to 4 m in Barcelona. So where the
 * composite has the sea or its bed and the land cover says water, a reading up to {@link #HIGH_WATER} is that water's
 * and the composite stays: otherwise the basins would be ground, level with the quays. Readings down to
 * {@link #DEEP} over the composite's open sea are told the same way, as some surveys have patches of it some metres down.
 *
 * Along many shores the composite swings a few centimetres round 0, so its water up to {@link #NEAR_SEA} above 0 stays too.
 *
 * <p>Some surveys keep the decks of bridges, which would dam the water below. So the composite's sea also stays under what
 * stands high between water on both sides, falls straight to it, and has something built near or runs on level
 * ({@link Surroundings#deck}). Rocks, dams, piers and most breakwaters are none of these and stay. Where the composite has a sound
 * as low ground, a bridge that is one beyond doubt goes down to the survey's water. Where a survey has already taken a bridge away,
 * the sea bed under it stays ({@link Surroundings#crossing}).
 *
 * <p>A listed tile the server lacks (404) leaves the composite. Any other answer that is not a sound tile
 * fails the places that need it until it is asked for again, and nothing else.
 */
public final class MapterhornElevation implements ElevationLayer, AutoCloseable {
    public static final String DATASET_ID = "mapterhorn-v1";
    public static final String ATTRIBUTION = """
        Ground heights: merged by Mapterhorn (https://mapterhorn.com/attribution), resampled and blended by Earth Platform, from
        Austria: BEV - Bundesamt für Eich- und Vermessungswesen; geoland.at, Land Kärnten - data.gv.at; Land Burgenland; Land Oberösterreich; Land Salzburg (CC BY 4.0);
        Czechia: ČÚZK - Land Survey Office (CC BY 4.0);
        Denmark: Klimadatastyrelsen, Danmarks Højdemodel (CC BY 4.0);
        Finland: National Land Survey of Finland, Elevation model 2 m, 2025 (CC BY 4.0);
        Germany: Baden-Württemberg: Datenquelle: LGL, www.lgl-bw.de, dl-de/by-2-0, https://www.lgl-bw.de/Produkte/3D-Produkte/Digitale-Gelaendemodelle/;
        Bavaria: Bayerische Vermessungsverwaltung - www.geodaten.bayern.de (CC BY 4.0);
        Berlin: Geoportal Berlin, ATKIS DGM (dl-de/zero-2-0);
        Brandenburg: © GeoBasis-DE/LGB, dl-de/by-2-0, https://data.geobasis-bb.de/geobasis/daten/dgm/tif/;
        Bremen: Landesamt GeoInformation Bremen (CC BY 4.0);
        Hamburg: Freie und Hansestadt Hamburg, Landesbetrieb Geoinformation und Vermessung (LGV), dl-de/by-2-0, https://metaver.de/trefferanzeige?docuuid=A39B4E86-15E2-4BF7-BA82-66F9913D5640;
        Hesse: Hessische Verwaltung für Bodenmanagement und Geoinformation (dl-de/zero-2-0);
        Mecklenburg-Vorpommern: © GeoBasis-DE/M-V 2025 (CC BY 4.0);
        Lower Saxony: LGLN 2025 (CC BY 4.0);
        North Rhine-Westphalia: Geobasis NRW (dl-de/zero-2-0);
        Rhineland-Palatinate: © GeoBasis-DE / LVermGeoRP 2025, dl-de/by-2-0, https://lvermgeo.rlp.de/geodaten-geoshop/open-data;
        Saarland: © GeoBasis DE/LVGL-SL 2025, dl-de/by-2-0, https://www.shop.lvgl.saarland.de/cloud/index.php/s/wWELJP3D5aRsrqi?path=%2FOD_DGM1_tiff_LK;
        Saxony: GeoSN, dl-de/by-2-0, https://www.geodaten.sachsen.de/downloadbereich-digitale-hoehenmodelle-4851.html;
        Saxony-Anhalt: © GeoBasis-DE / LVermGeo ST, dl-de/by-2-0, https://www.lvermgeo.sachsen-anhalt.de/de/gdp-dgm-dom-lsa.html;
        Schleswig-Holstein: © GeoBasis-DE/LVermGeo SH/CC BY 4.0;
        Thuringia: © GDI-Th, dl-de/by-2-0, https://tlbg.thueringen.de/geobasisdaten/3d-informationen/digitale-gelaendemodelle;
        Luxembourg: Administration du cadastre et de la topographie (CC0);
        New Zealand: sourced from the LINZ Data Service and licensed for reuse under CC BY 4.0;
        Norway: © Kartverket (CC BY 4.0);
        Spain: MDT02, MDT05, MDT50 and LiDAR 3rd coverage, CC BY 4.0 scne.es;
        sea and lakes: Copernicus DEM GLO-30.
        Licences: CC BY 4.0 https://creativecommons.org/licenses/by/4.0/ ; dl-de/by-2-0 https://www.govdata.de/dl-de/by-2-0 ;
        dl-de/zero-2-0 https://www.govdata.de/dl-de/zero-2-0
        """;
    /** The surveys by name on one line, for where {@link #ATTRIBUTION} is too long to be read, as in chat. */
    public static final String CREDIT = "National lidar surveys merged by Mapterhorn and resampled: BEV, geoland.at, Land Kärnten, Land Burgenland, "
            + "Land Oberösterreich, Land Salzburg (Austria); ČÚZK (Czechia); Klimadatastyrelsen (Denmark); National Land Survey of Finland; LGL www.lgl-bw.de, "
            + "Bayerische Vermessungsverwaltung www.geodaten.bayern.de, Geoportal Berlin, GeoBasis-DE/LGB, Landesamt GeoInformation Bremen, LGV Hamburg, "
            + "HVBG Hessen, GeoBasis-DE/M-V 2025, LGLN 2025, Geobasis NRW, GeoBasis-DE/LVermGeoRP 2025, GeoBasis DE/LVGL-SL 2025, GeoSN, "
            + "GeoBasis-DE/LVermGeo ST, GeoBasis-DE/LVermGeo SH, GDI-Th (Germany); Administration du cadastre et de la topographie (Luxembourg); "
            + "LINZ Data Service (New Zealand); Kartverket (Norway); scne.es (Spain); CC BY 4.0, dl-de/by-2-0, dl-de/zero-2-0 or CC0, each named in the mod's credits";
    public static final URI TILES = URI.create("https://tiles.mapterhorn.com/");
    public static final int MIN_ZOOM = 11;
    private static final int SIZE = TerrariumTileSource.TILE_SIZE, CELL_ZOOM = TileCoverage.CELL_ZOOM;
    /** Pixels along a source tile's side. */
    static final int SOURCE_SIZE = 2 * SIZE;
    /** The part of a listed tile, from an edge with one not listed, over which the source eases in. */
    static final double EDGE = 1.0 / 16;
    /**
     * Metres from 0 within which a reading may be the sea, a hole or ground.
     */
    static final float NEAR_SEA = 1.5f;
    /** A lone 0 is mended where the ground round it is further below the sea than this. */
    private static final float AT_SEA = .5f;
    /** Metres above 0 up to which a reading over the composite's sea is asked of the land cover: water, or ground. */
    static final float HIGH_WATER = 5;
    /** Metres above 0 that some part of a bridge's width must pass: most quays, piers and breakwaters are lower, and so may be a bridge's ends. */
    static final float TALL = 7;
    /** A bridge no higher than this must be one beyond doubt: many a breakwater is as high. */
    private static final float LOW_BRIDGE = 10;
    /** Above this no dam is known: what stands so high need not fall straight to the water, and over the composite's land only this is a bridge. */
    private static final float NO_DAM = 15;
    /** Metres a bridge must stand over the composite's land to be taken away there, where the composite has a sound as low ground. */
    private static final float CLEAR = 10;
    /** The highest the composite has a sound as ground: 14 m in the Little Belt. */
    private static final float LOW_LAND = 20;
    /** Metres above 0 that a deck of more than usual width must pass: by Cadiz the survey has a bridge's pylons and deck as one hill. */
    private static final float VERY_TALL = 20;
    /** A reading below this near by is a pit's or a polder's, dug below any sea bed the composite could have right. */
    private static final float DEEP = -10;
    /** In a hole the composite's land gives way whole up to the first of these heights, and stays whole from the second on. */
    private static final float SEA_LAND = 10, HIGH_LAND = 50;
    /** No ground lies outside these; a value that does is damage. */
    private static final float LOWEST = -500, HIGHEST = 9000;
    /** The most damaged pixels a tile is mended from; one with more is not used. */
    private static final int MOST_DAMAGED = SOURCE_SIZE * SOURCE_SIZE / 100;
    private static final int MAX_BYTES = 4 << 20;
    /** Steps right and down of 16 directions over half a turn. */
    private static final double[] RIGHT = new double[16], DOWN = new double[16];
    static {
        for (int k = 0; k < 16; k++) {
            RIGHT[k] = StrictMath.cos(k * Math.PI / 16);
            DOWN[k] = StrictMath.sin(k * Math.PI / 16);
        }
    }
    private static final String WHAT = "Mapterhorn elevation";
    private static final TileCoverage AREAS = TileCoverage.load("mapterhorn-v1.txt");
    /** How long a place waits before a tile that was refused or unsound is asked for again. */
    private static final long REFUSED_NANOS = Duration.ofSeconds(30).toNanos();

    private final URI base;
    private final Cover cover;
    private final Path cacheRoot;
    private final boolean allowNetwork;
    private final RangeFiles files;
    private final int kept;
    private final LruMap<String, float[]> memory = new LruMap<>(32);
    private final Map<String, CompletableFuture<float[]>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Refusal> refusedUntil = new ConcurrentHashMap<>();

    /** What covers the land. */
    @FunctionalInterface
    public interface Cover {
        /**
         * The class at a place as {@link WorldCoverSource} numbers them, {@link WorldCoverSource#NO_DATA} off the coast where the
         * map ends; pixels some 10 m wide, halved {@code overview} times. It must fail with {@link MissingTerrainException}
         * rather than guess while it cannot be read.
         */
        int at(double latitude, double longitude, int overview);
    }

    /** One of Mapterhorn's tiles. */
    record Piece(int zoom, int x, int y) {
        String file() { return zoom + "/" + x + "/" + y; }
    }

    /**
     * What the layer has for a tile.
     *
     * @param metres its heights, NaN where the source has none; null for none at all
     * @param raw    the same before lone zeros in it were mended, as a neighbour's heights are read
     * @param near   what each height near 0 is: 0 for none of these, {@link #SHORE}, {@link #HOLE}, either with {@link #NO_BED}
     * @param shares how much of them each pixel takes, or null for all
     * @param whole  whether they alone decide every pixel: each is ground clear of the water, and none can be a bridge's
     */
    private record Readings(float[] metres, float[] raw, byte[] near, float[] shares, boolean whole) {
        static final Readings NONE = new Readings(null, null, null, null, false);
    }

    /** Near 0 with ground's uneven heights round it: the composite's sea and sea bed stay, its land gives way. */
    private static final byte SHORE = 1;
    /** Near 0 with nothing round it that tells it from open sea or missing data. */
    private static final byte HOLE = 2;
    /** Added to either where ground clearly below the sea is near by: a composite deeper than {@link #DEEP} there is an old pit. */
    private static final byte NO_BED = 2;

    /**
     * @param base             URI prefix of the tiles, {@link #TILES}
     * @param cover            tells water from ground where the composite has the sea
     * @param cacheRoot        optional disk cache directory, or null for memory only
     * @param allowNetwork     false reads only the disk cache
     * @param maxTilesInMemory decoded source tiles kept (1 MiB each)
     */
    public MapterhornElevation(URI base, Cover cover, Path cacheRoot, boolean allowNetwork, int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("Mapterhorn base URI must end with /");
        if (maxTilesInMemory < 1 || maxConcurrentTransfers < 1 || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Invalid Mapterhorn source budget");
        if (cacheRoot != null) Files.createDirectories(cacheRoot);
        this.base = base;
        this.cover = java.util.Objects.requireNonNull(cover);
        this.cacheRoot = cacheRoot;
        this.allowNetwork = allowNetwork;
        this.kept = maxTilesInMemory;
        this.files = new RangeFiles(WHAT, DATASET_ID, "earth-mapterhorn-io", maxConcurrentTransfers, timeout);
    }

    @Override public String id() { return DATASET_ID; }
    @Override public boolean usesPrefetch() { return false; }
    @Override public boolean covers(int zoom, int x, int y) { return zoom >= MIN_ZOOM && AREAS.covers(zoom, x, y); }

    @Override public Object plan(int zoom, int x, int y) { return read(zoom, x, y); }

    /** Not where a height is so near 0 that {@link #refine} looks at what the tile held. */
    @Override public boolean replaces(Supplier<Object> plan) { return plan.get() instanceof Readings ahead && ahead.whole; }

    /** Inland a tile is all ground, and waits for no download of the layers before this one. */
    @Override public boolean replacesMost() { return true; }

    @Override public void refine(int zoom, int x, int y, float[] values) { refine(zoom, x, y, values, null); }

    @Override public void refine(int zoom, int x, int y, float[] values, Object plan) {
        Readings readings = plan instanceof Readings ahead ? ahead : read(zoom, x, y);
        if (readings.metres == null) return;
        Surroundings round = null;
        for (int at = 0; at < values.length; at++) {
            float metres = readings.metres[at], own = values[at], share = readings.shares == null ? 1 : readings.shares[at];
            if (Float.isNaN(metres) || share <= 0) continue;
            byte near = readings.near[at];
            if (!readings.whole && coverDecides(metres, own, near)) {
                if (round == null) round = new Surroundings(zoom, x, y, readings, values);
                if (metres <= HIGH_WATER && water(round.cover(at))) continue;
                if (mayBeBridge(metres, own)) {
                    float below = round.deck(at, own);
                    if (!Float.isNaN(below)) {
                        if (own <= NEAR_SEA) continue;
                        metres = below;
                    } else if (Math.abs(metres) <= NEAR_SEA && round.crossing(at)) continue;
                }
                // A marsh or a polder: dry, and the survey has a height for it. Exactly 0 is one only over a shallow bed: Husum's fields have many.
                if (own < 0 && (metres != 0 || own >= DEEP)) near = 0;
            }
            if (near != 0 && own <= 0 && !(near > NO_BED && own < DEEP)) {
                // The composite's sea wins, and stays as it was: exactly 0 tells open sea from ground at sea level.
                // Some surveys read the water: at -1 m in the Cook Strait, at 1.5 m by Cadiz. So open sea needs clear ground to give way.
                if (metres > -NEAR_SEA) continue;
            }
            if ((near == HOLE || near == HOLE + NO_BED) && own > 0) metres = hole(metres, own);
            float result = share == 1 ? metres : own + share * (metres - own);
            values[at] = result == 0 ? Float.MIN_VALUE : result;
        }
    }

    /** Whether what lies round a pixel, or the land cover there, can change what it takes: at the composite's sea and its bed, and at a bridge over what it has as low ground. */
    private static boolean coverDecides(float metres, float own, byte near) {
        // Along many shores the composite swings a few centimetres round 0. Its water a little above 0 stays like that a little below, unless the survey has it lower.
        if (own > 0) return metres > HIGH_WATER ? own <= LOW_LAND : own <= NEAR_SEA && metres > own;
        if (metres > NEAR_SEA) return true;
        // Off Barcelona the survey has discs of the sea at -3.25 m. A pond in a polder looks the same, but there the composite is never exactly 0.
        if (metres <= -NEAR_SEA) return own == 0 && metres >= DEEP;
        // Beside a pit the survey has the ground, but for a harbour's water; elsewhere open sea stays, and so does the bed in a hole.
        if (near == 0) return true;
        if (own == 0) return false;
        return metres != 0 || (own < DEEP ? near > NO_BED : near == SHORE || near == SHORE + NO_BED);
    }

    /** Whether a pixel {@link #coverDecides} is true of may be a bridge's too. */
    private static boolean mayBeBridge(float metres, float own) { return own <= 0 || metres > HIGH_WATER; }

    private static boolean water(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    /** The land cover has bridges as the water below or as built-up. */
    private static boolean likeDeck(int code) { return water(code) || code == WorldCoverSource.BUILT_UP; }

    /** What lies round a tile's pixels, read only once a pixel asks. */
    private final class Surroundings {
        final int zoom, x, y, reach, width;
        /** The survey's heights as refine works on them and as they came, and what the composite has. */
        final float[] metres, raw, own;
        final byte[] near;
        /** Heights and land cover codes with {@link #reach} pixels more on every side; a code is {@link #UNREAD} until asked for. */
        float[] wide;
        final byte[] codes;
        /** Counts of heights over {@link #TALL}, from a summed-area table. */
        int[] tall;
        /** The most pixels between a bridge's two waters, how far past a deck's end its slope is looked at, and how much of that may be slope. */
        final int span, foot, steep;
        int row = Integer.MIN_VALUE;
        double latitude;
        static final byte UNREAD = -1;

        /** @param own what the composite has, in the pixels still to be worked on */
        Surroundings(int zoom, int x, int y, Readings readings, float[] own) {
            this.zoom = zoom;
            this.x = x;
            this.y = y;
            this.metres = readings.metres;
            this.raw = readings.raw;
            this.near = readings.near;
            this.own = own;
            int near0 = MapterhornElevation.reach(zoom);
            // A good deal further than for heights near 0: a wide deck's one side from its other, and by Cadiz across a pylon's hill on a slant.
            this.span = 5 * near0 / 2 + 1;
            this.foot = Math.max(2, near0 * 5 / 16);
            this.steep = Math.max(1, near0 / 16);
            this.reach = span + foot;
            this.width = SIZE + 2 * reach;
            this.codes = new byte[width * width];
            Arrays.fill(codes, UNREAD);
        }

        /** The land cover at a pixel's middle, read at pixels about as wide as the tile's. */
        int cover(int at) { return coverAt((at / SIZE + reach) * width + at % SIZE + reach); }

        private int coverAt(int at) {
            if (codes[at] != UNREAD) return codes[at];
            double side = SIZE * (double) (1L << zoom);
            int j = at / width - reach;
            if (j != row) {
                latitude = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * ((double) y * SIZE + j + 0.5) / side))));
                row = j;
            }
            double across = ((double) x * SIZE + at % width - reach + 0.5) / side;
            int code = cover.at(latitude, across * 360 - 180, Math.max(0, 14 - zoom));
            codes[at] = (byte) code;
            return code;
        }

        /**
         * The water below a bridge a pixel is part of, NaN for what is none: along its row or its column there is water on
         * both sides, no further apart than a bridge is wide, between them something {@link #TALL}, and at least as much water and
         * built-up land as ground in the land cover, which has single pixels of a bridge as bare ground.
         *
         * <p>A dam and a breakwater have all that too, but slope into the water where a deck falls straight to it. A rock and
         * an islet do too where the land cover is too coarse for them, but there is nothing built near, nor do they run on level
         * as a deck does. A bridge up to {@link #LOW_BRIDGE} must have all of these, a flat top, and a line beside it that is one too. The heights are looked at first, so that the land cover is asked only where it can matter. Only rows
         * and columns, as on no other line do both waters lie outside a tile of high ground: such a tile is known to have no bridge.
         *
         * @param today what the composite has: over ground of its own only a bridge that is one beyond doubt counts
         */
        float deck(int at, float today) {
            boolean overLand = today > NEAR_SEA;
            // Coarser pixels are too wide to tell a headland with a town on it from a bridge.
            if (overLand && zoom < 13 || !narrow(at)) return Float.NaN;
            if (wide == null) look(at);
            float tallest = overLand ? Math.max(NO_DAM, today + CLEAR) : TALL;
            int i = at % SIZE + reach, j = at / SIZE + reach, most = overLand ? MapterhornElevation.reach(zoom) + 2 : span;
            if (count(tall, width + 1, i - most, j - most, 2 * most + 1) == 0) return Float.NaN;
            for (int step = 1; step <= width; step += width - 1) {
                float below = deck(i, j, step, overLand, tallest, most, false);
                if (!Float.isNaN(below)) return below;
            }
            return Float.NaN;
        }

        /**
         * The same along one line.
         *
         * @param beside whether it is asked for the line next to it, and so need not have another itself
         */
        private float deck(int i, int j, int step, boolean overLand, float tallest, int most, boolean beside) {
            int middle = j * width + i, far = MapterhornElevation.reach(zoom);
            int left = low(middle, -step, most), right = low(middle, step, most);
            if (left + right > most || highest(middle, step, most, most) <= tallest) return Float.NaN;
            left = shore(middle, -step, most, left);
            right = shore(middle, step, most, right);
            if (left + right > most) return Float.NaN;
            float highest = highest(middle, step, left, right);
            if (highest <= (overLand || left + right <= far + 2 ? tallest : VERY_TALL)) return Float.NaN;
            boolean low = highest <= LOW_BRIDGE, falls = !overLand && highest > NO_DAM || falls(middle, step, left, right);
            if (low && !(falls && flat(middle, step, left, right, highest))) return Float.NaN;
            int like = 0, wet = 0, built = 0;
            for (int k = 1 - left; k < right; k++) {
                int code = coverAt(middle + k * step);
                like += likeDeck(code) ? 1 : -1;
                wet += code == WorldCoverSource.WATER ? 1 : -1;
                if (code == WorldCoverSource.BUILT_UP) built++;
            }
            // The survey of Spain has the low bridges of Sevilla as smooth humps. What the land cover has as built-up in mostly water is no dam;
            // with water alone it may be a cliff, as the land cover's shore is often some pixels off.
            int off = right - left;
            boolean river = !overLand && wet > 0 && built > 0;
            if (like < 0 || !falls && !river) return Float.NaN;
            boolean bridge;
            if (overLand) {
                int level = level(i, j, step, off);
                bridge = level >= far / 2 && built > 0 || level >= far && built(i, j);
            } else if (low) {
                bridge = level(i, j, step, off) >= far && built(i, j);
                // A line alone would be a slit in a sea wall.
                if (bridge && !beside) {
                    int right1 = step == 1 ? 0 : 1, down1 = 1 - right1;
                    bridge = !Float.isNaN(deck(i + right1, j + down1, step, false, tallest, most, true)) || !Float.isNaN(deck(i - right1, j - down1, step, false, tallest, most, true));
                }
            } else bridge = builtOrLevel(i, j, step, off);
            return bridge ? Math.min(wide[middle - left * step], wide[middle + right * step]) : Float.NaN;
        }

        /**
         * Whether a pixel near 0 is where the survey took a bridge away and left 0 under it: built-up, with water on both sides
         * as near as a bridge is wide and only such heights between.
         */
        boolean crossing(int at) {
            if (!narrow(at) || cover(at) != WorldCoverSource.BUILT_UP) return false;
            if (wide == null) look(at);
            int most = MapterhornElevation.reach(zoom) + 2, middle = (at / SIZE + reach) * width + at % SIZE + reach;
            for (int step = 1; step <= width; step += width - 1) {
                int left = shore(middle, -step, most, low(middle, -step, most)), right = shore(middle, step, most, low(middle, step, most));
                if (left + right <= most && highest(middle, step, left, right) <= NEAR_SEA) return true;
            }
            return false;
        }

        /** Whether, as far as the tile's own heights tell, a pixel lies between two waters as near as a bridge's: if not, nothing round the tile is read for it. */
        private boolean narrow(int at) {
            int i = at % SIZE, j = at / SIZE;
            return apart(at, 1, i, SIZE - 1 - i) || apart(at, SIZE, j, SIZE - 1 - j);
        }

        /** The same along one line, with so many pixels of the tile before and after this one; past those there may be water. */
        private boolean apart(int at, int step, int before, int after) {
            int left = 1, right = 1;
            while (left <= before && left < span && !low(raw[at - left * step])) left++;
            while (right <= after && left + right <= span && !low(raw[at + right * step])) right++;
            return left + right <= span;
        }

        /** Whether a height may be the water's by itself. One of a neighbour that does not exist, NaN, is not. */
        private boolean low(float m) { return m <= HIGH_WATER && m >= DEEP; }

        /** Steps from a pixel to the next height that may be water, or more than {@code most}. */
        private int low(int from, int step, int most) {
            int k = 1;
            while (k <= most && !low(wide[from + k * step])) k++;
            return k;
        }

        /** Steps from a pixel to the next water, not before {@code first}, or more than {@code most}. */
        private int shore(int from, int step, int most, int first) {
            int k = first;
            while (k <= most && !(low(wide[from + k * step]) && water(coverAt(from + k * step)))) k++;
            return k;
        }

        /** The highest between {@code left} steps one way and {@code right} the other. */
        private float highest(int middle, int step, int left, int right) {
            float highest = Float.NEGATIVE_INFINITY;
            for (int k = 1 - left; k < right; k++) if (wide[middle + k * step] > highest) highest = wide[middle + k * step];
            return highest;
        }

        /** Whether both sides fall straight to the water. */
        private boolean falls(int middle, int step, int left, int right) { return Math.max(slope(middle, -step, left), slope(middle, step, right)) <= steep; }

        /** Whether the top is as flat as a deck's: three in four of what is over half as high as the highest lie within a metre of it. A breakwater of the same height has a crest. */
        private boolean flat(int middle, int step, int left, int right, float highest) {
            int high = 0, top = 0;
            for (int k = 1 - left; k < right; k++) {
                float m = wide[middle + k * step];
                if (m > highest / 2) high++;
                if (m >= highest - 1) top++;
            }
            return 4 * top >= 3 * high;
        }

        /** Pixels past the last one over {@link #HIGH_WATER} before the water that still stand over 1 m above it: a dam's slope, or a deck's edge. */
        private int slope(int middle, int step, int water) {
            int end = middle + (water - 1) * step;
            while (end != middle && !(wide[end] > HIGH_WATER)) end -= step;
            float lowest = Float.POSITIVE_INFINITY;
            for (int k = 1; k <= foot; k++) if (wide[end + k * step] < lowest) lowest = wide[end + k * step];
            int slope = 0;
            while (slope < foot && !(wide[end + (slope + 1) * step] <= lowest + 1)) slope++;
            return slope;
        }

        /** Something built close by, or a level way on along the bridge: half as long if there is something built a little further off. */
        private boolean builtOrLevel(int i, int j, int step, int off) {
            if (built(i, j)) return true;
            int far = MapterhornElevation.reach(zoom), level = level(i, j, step, off);
            return level >= far || level >= far / 2 && built(i, j, far);
        }

        /**
         * How far a bridge runs on level through its middle, which is more even than its edge and lies on one pixel or between two.
         *
         * @param off twice the steps from the pixel to the middle between the two waters
         */
        private int level(int i, int j, int step, int off) {
            int less = Math.floorDiv(off, 2), more = off - less, right = step == 1 ? 1 : 0, down = 1 - right;
            int level = levelFrom(i, j, less * right, less * down);
            return more == less ? level : Math.max(level, levelFrom(i, j, more * right, more * down));
        }

        /** Something built close by. */
        private boolean built(int i, int j) { return built(i, j, Math.max(2, MapterhornElevation.reach(zoom) / 2)); }

        private boolean built(int i, int j, int far) {
            for (int n = 0; n <= 2 * far; n++) {
                int row = j + ((n & 1) == 0 ? n / 2 : -(n + 1) / 2);
                for (int k = i - far; k <= i + far; k++) if (coverAt(row * width + k) == WorldCoverSource.BUILT_UP) return true;
            }
            return false;
        }

        /**
         * The pixels from end to end over which the heights change by no more than a metre in some 7 m at 45 degrees north, in the
         * direction where that is furthest, from the place {@code across} and {@code along} a pixel and within {@link #reach} of the pixel.
         */
        private int levelFrom(int i, int j, int across, int along) {
            int far = 2 * MapterhornElevation.reach(zoom), step = Math.max(1, far / 32), change = Math.max(1, 16 / far), most = 0;
            float middle = top((j + along) * width + i + across);
            for (int direction = 0; direction < 16; direction++) {
                double right = RIGHT[direction], down = DOWN[direction];
                int level = 0;
                for (int way = -1; way <= 1; way += 2) {
                    float last = middle;
                    for (int k = step; k <= far; k += step) {
                        int u = across + (int) Math.rint(way * k * right), v = along + (int) Math.rint(way * k * down);
                        if (Math.max(Math.abs(u), Math.abs(v)) >= reach) break;
                        float m = top((j + v) * width + i + u);
                        if (!(m > HIGH_WATER && Math.abs(m - last) <= change)) break;
                        last = m;
                        level += step;
                    }
                }
                most = Math.max(most, level);
            }
            return most;
        }

        /** A height, or where a pixel is as wide as a narrow deck, and so mostly part deck and part water, the highest of it and those round it. */
        private float top(int at) {
            float top = wide[at];
            if (zoom <= 13) for (int v = -width; v <= width; v += width) for (int u = -1; u <= 1; u++) if (wide[at + v + u] > top) top = wide[at + v + u];
            return top;
        }

        /** Reads what the tile's pixels that may be a bridge need of the tiles round it, from pixel {@code first} on: those before it have their new heights, and needed nothing. */
        private void look(int first) {
            Box[] wanted = new Box[9];
            for (int at = first; at < metres.length; at++) {
                int i = at % SIZE, j = at / SIZE;
                if (i >= reach && i < SIZE - reach && j >= reach && j < SIZE - reach) continue;
                if (!Float.isNaN(metres[at]) && mayBeBridge(metres[at], own[at]) && coverDecides(metres[at], own[at], near[at]) && narrow(at)) wantRound(wanted, i, j, reach);
            }
            wide = around(zoom, x, y, raw, reach, wanted);
            int side = width + 1;
            tall = new int[side * side];
            for (int j = 0; j < width; j++) for (int i = 0; i < width; i++) add(tall, (j + 1) * side + i + 1, side, wide[j * width + i] > TALL);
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

    /** Ground where the survey has a hole: the composite's if high, sea level if low, and between the two without a step. */
    private static float hole(float metres, float own) {
        return metres + smooth((own - SEA_LAND) / (HIGH_LAND - SEA_LAND)) * (own - metres);
    }

    /** From 0 to 1 without a kink at either end. */
    private static float smooth(float t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Pixels round a place that tell what a height near 0 there is: 1/64 of a zoom-12 tile, some 100 m in Germany. */
    private static int reach(int zoom) { return Math.max(2, 1 << Math.max(0, zoom - 10)); }

    private Readings read(int zoom, int x, int y) {
        if (!covers(zoom, x, y)) return Readings.NONE;
        float[] metres = tile(zoom, x, y, Box.ALL);
        if (metres == null) return Readings.NONE;
        byte[] near = new byte[metres.length];
        boolean whole = true, any = false;
        int reach = reach(zoom);
        // The part of each of the nine tiles, by row and column round this one, that lies within reach of a height near 0.
        Box[] wanted = new Box[9];
        for (int at = 0; at < metres.length; at++) {
            float m = metres[at];
            // Neither can be a bridge's water, and no bridge is as wide as a tile: so none has a part in a tile of only these.
            whole &= m > HIGH_WATER || m < DEEP;
            if (!(Math.abs(m) <= NEAR_SEA)) continue;
            any = true;
            wantRound(wanted, at % SIZE, at / SIZE, reach);
        }
        float[] raw = any ? metres.clone() : metres;
        if (any) judge(around(zoom, x, y, metres, reach, wanted), reach, metres, near);
        float[] shares = share(AREAS, zoom, x, y);
        return new Readings(metres, raw, near, shares, whole && shares == null);
    }

    /** Pixels of a tile, the last ones included. */
    private record Box(int left, int top, int right, int bottom) {
        static final Box ALL = new Box(0, 0, SIZE - 1, SIZE - 1);

        boolean meets(Box other) { return left <= other.right && other.left <= right && top <= other.bottom && other.top <= bottom; }
        /** One of a tile's four quarters. */
        static Box quarter(int across, int down) {
            int half = SIZE / 2;
            return new Box(across * half, down * half, across * half + half - 1, down * half + half - 1);
        }
    }

    /** Adds what lies within {@code reach} of a pixel to the parts wanted of the tiles round its own. */
    private static void wantRound(Box[] wanted, int i, int j, int reach) {
        int dx = i < reach ? -1 : i >= SIZE - reach ? 1 : 0, dy = j < reach ? -1 : j >= SIZE - reach ? 1 : 0;
        if (dx != 0) want(wanted, dx, 0, i, j, reach);
        if (dy != 0) want(wanted, 0, dy, i, j, reach);
        if (dx != 0 && dy != 0) want(wanted, dx, dy, i, j, reach);
    }

    /** Adds what lies within {@code reach} of a pixel to the part wanted of the tile {@code dx}, {@code dy} away. */
    private static void want(Box[] wanted, int dx, int dy, int i, int j, int reach) {
        int left = Math.max(0, i - reach - dx * SIZE), right = Math.min(SIZE - 1, i + reach - dx * SIZE);
        int top = Math.max(0, j - reach - dy * SIZE), bottom = Math.min(SIZE - 1, j + reach - dy * SIZE);
        int slot = (dy + 1) * 3 + dx + 1;
        Box had = wanted[slot];
        wanted[slot] = had == null ? new Box(left, top, right, bottom)
                : new Box(Math.min(left, had.left), Math.min(top, had.top), Math.max(right, had.right), Math.max(bottom, had.bottom));
    }

    /** A tile's heights and {@code reach} pixels of those round it, right in the parts wanted of them; NaN where there are none. */
    private float[] around(int zoom, int x, int y, float[] metres, int reach, Box[] parts) {
        int width = SIZE + 2 * reach, across = 1 << zoom;
        float[] out = new float[width * width];
        Arrays.fill(out, Float.NaN);
        List<int[]> wanted = new ArrayList<>();
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++)
            if (parts[(dy + 1) * 3 + dx + 1] != null && covers(zoom, Math.floorMod(x + dx, across), y + dy)) wanted.add(new int[] {dx, dy});
        List<float[]> tiles = new ArrayList<>(Collections.nCopies(wanted.size(), null));
        List<Runnable> reads = new ArrayList<>();
        for (int n = 0; n < wanted.size(); n++) {
            int at = n;
            int[] side = wanted.get(n);
            reads.add(() -> tiles.set(at, tile(zoom, Math.floorMod(x + side[0], across), y + side[1], parts[(side[1] + 1) * 3 + side[0] + 1])));
        }
        if (reads.size() == 1) reads.get(0).run();
        else if (!reads.isEmpty()) RangeFiles.all(reads);
        wanted.add(new int[] {0, 0});
        tiles.add(metres);
        for (int n = 0; n < tiles.size(); n++) {
            float[] tile = tiles.get(n);
            if (tile == null) continue;
            int left = reach + wanted.get(n)[0] * SIZE, top = reach + wanted.get(n)[1] * SIZE, from = Math.max(0, left), to = Math.min(width, left + SIZE);
            for (int row = Math.max(0, top); row < Math.min(width, top + SIZE); row++)
                System.arraycopy(tile, (row - top) * SIZE + from - left, out, row * width + from, to - from);
        }
        return out;
    }

    /**
     * Tells what the heights near 0 are by those within {@code reach}, and mends lone zeros in ground below the sea.
     *
     * @param wide the tile's heights with {@code reach} more on every side
     */
    private static void judge(float[] wide, int reach, float[] metres, byte[] near) {
        int width = SIZE + 2 * reach, side = width + 1, span = 2 * reach + 1;
        // Counts of deep heights, of those near 0 but not it, and of those clearly below it, from summed-area tables.
        int[] deep = new int[side * side], uneven = new int[side * side], low = new int[side * side];
        for (int j = 0; j < width; j++) for (int i = 0; i < width; i++) {
            float m = wide[j * width + i];
            int at = (j + 1) * side + i + 1;
            add(deep, at, side, m < DEEP);
            add(uneven, at, side, m != 0 && Math.abs(m) <= NEAR_SEA);
            add(low, at, side, m < -NEAR_SEA);
        }
        float[] nine = new float[9];
        for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
            int at = j * SIZE + i;
            float m = metres[at];
            if (!(Math.abs(m) <= NEAR_SEA)) continue;
            if (m == 0) {
                int count = 0;
                for (int v = -1; v <= 1; v++) for (int u = -1; u <= 1; u++) {
                    float n = wide[(j + reach + v) * width + i + reach + u];
                    if (!Float.isNaN(n)) nine[count++] = n;
                }
                Arrays.sort(nine, 0, count);
                if (nine[count / 2] < -AT_SEA) {
                    metres[at] = nine[count / 2];
                    if (metres[at] < -NEAR_SEA) continue;
                }
            }
            if (count(deep, side, i, j, span) > 0) continue;
            near[at] = count(uneven, side, i, j, span) > 0 ? SHORE : HOLE;
            if (count(low, side, i, j, span) > 0) near[at] += NO_BED;
        }
    }

    private static void add(int[] sums, int at, int side, boolean one) {
        sums[at] = sums[at - 1] + sums[at - side] - sums[at - side - 1] + (one ? 1 : 0);
    }

    private static int count(int[] sums, int side, int i, int j, int span) {
        return sums[(j + span) * side + i + span] - sums[j * side + i + span] - sums[(j + span) * side + i] + sums[j * side + i];
    }

    /**
     * A tile's own heights, right in {@code part} of it, NaN where the server lacks the source tile; null for none at
     * all. Zoom 11 comes in whole metres: a quarter where that could have moved a height across {@link #NEAR_SEA} is
     * read from its tile of zoom 12 instead. The quarter's own heights alone decide that, so all who ask get the same.
     */
    private float[] tile(int zoom, int x, int y, Box part) {
        List<Piece> pieces = new ArrayList<>(pieces(AREAS, zoom, x, y));
        boolean coarse = zoom == MIN_ZOOM && pieces.get(0).zoom == MIN_ZOOM;
        if (zoom == MIN_ZOOM && !coarse) pieces.removeIf(piece -> !part.meets(Box.quarter(piece.x & 1, piece.y & 1)));
        List<float[]> sources = load(pieces);
        float[] metres = null;
        for (int p = 0; p < pieces.size(); p++) {
            if (sources.get(p) == null) continue;
            if (metres == null) {
                metres = new float[SIZE * SIZE];
                Arrays.fill(metres, Float.NaN);
            }
            lay(metres, zoom, x, y, pieces.get(p), sources.get(p));
        }
        if (!coarse || metres == null) return metres;
        List<Piece> finer = new ArrayList<>();
        for (int down = 0; down <= 1; down++) for (int across = 0; across <= 1; across++) {
            Box quarter = Box.quarter(across, down);
            if (part.meets(quarter) && unsure(metres, quarter)) finer.add(new Piece(CELL_ZOOM, 2 * x + across, 2 * y + down));
        }
        if (finer.isEmpty()) return metres;
        List<float[]> fine = load(finer);
        for (int p = 0; p < finer.size(); p++) {
            Piece piece = finer.get(p);
            if (fine.get(p) != null) lay(metres, zoom, x, y, piece, fine.get(p));
            else for (int j = 0; j < SIZE / 2; j++) {
                int row = ((piece.y & 1) * (SIZE / 2) + j) * SIZE + (piece.x & 1) * (SIZE / 2);
                Arrays.fill(metres, row, row + SIZE / 2, Float.NaN);
            }
        }
        return metres;
    }

    /** Whether half a metre, the rounding of whole metres, may part a height in a quarter from its side of {@link #NEAR_SEA} or {@link #HIGH_WATER}. */
    private static boolean unsure(float[] metres, Box quarter) {
        for (int j = quarter.top; j <= quarter.bottom; j++) for (int i = quarter.left; i <= quarter.right; i++) {
            float m = metres[j * SIZE + i];
            if (Math.abs(Math.abs(m) - NEAR_SEA) <= .5f || Math.abs(m - HIGH_WATER) <= .5f) return true;
        }
        return false;
    }

    /** The part of a tile a source tile holds, each pixel the mean of the source's pixels in it. */
    private static void lay(float[] metres, int zoom, int x, int y, Piece piece, float[] source) {
        // Source pixels along one of the tile's, and the first source pixel or the first of the tile's.
        int each = zoom > piece.zoom ? 1 : 2 << (piece.zoom - zoom), side = Math.min(SIZE, SOURCE_SIZE / each);
        int fromX = zoom > piece.zoom ? (x & 1) * SIZE : 0, fromY = zoom > piece.zoom ? (y & 1) * SIZE : 0;
        int left = zoom < piece.zoom ? (piece.x & 1) * side : 0, top = zoom < piece.zoom ? (piece.y & 1) * side : 0;
        for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
            float sum = 0;
            for (int v = 0; v < each; v++) for (int u = 0; u < each; u++)
                sum += source[(fromY + j * each + v) * SOURCE_SIZE + fromX + i * each + u];
            metres[(top + j) * SIZE + left + i] = sum / (each * each);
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
     * Heights from a lossless WebP: red times 256, green and 1/256 of blue, less 32768.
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
        return metres;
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

    /** The source tiles, read at once; null for one the server lacks. */
    private List<float[]> load(List<Piece> pieces) {
        List<float[]> out = new ArrayList<>(Collections.nCopies(pieces.size(), null));
        if (pieces.size() == 1) {
            out.set(0, source(pieces.get(0)));
            return out;
        }
        List<Runnable> loads = new ArrayList<>();
        for (int p = 0; p < pieces.size(); p++) {
            int at = p;
            loads.add(() -> out.set(at, source(pieces.get(at))));
        }
        RangeFiles.all(loads);
        return out;
    }

    private static final float[] NONE = new float[0];

    private float[] source(Piece piece) {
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
        Refusal lately = refusedUntil.get(key);
        if (lately != null && System.nanoTime() - lately.until < 0) throw new MissingTerrainException(WHAT + " tile " + key + " was refused a moment ago", lately.why);
        URI uri = base.resolve(key + ".webp");
        RangeFiles.FetchResult answer = files.fetchResult(uri, 0, MAX_BYTES);
        if (answer.isNotFound()) {
            RangeFiles.markMissing(none);
            files.without(uri, null);
            return NONE;
        }
        if (!answer.isOk()) throw refused(key, uri, 403, "a refusal");
        float[] decoded;
        try { decoded = decode(answer.bytes()); }
        catch (IOException unsound) { throw refused(key, uri, HostBackoff.WRONG_ANSWER, "no sound tile: " + unsound.getMessage()); }
        files.accepted(uri, 0, MAX_BYTES);
        refusedUntil.remove(key);
        if (cached != null) DiskCache.save(cached, answer.bytes());
        return decoded;
    }

    /** Until when a tile is not asked for again, and why. */
    private record Refusal(long until, HostBackoff.Trouble why) {}

    /** The tile is asked for again, but not before {@link #REFUSED_NANOS}, so a server in trouble is not flooded. */
    private MissingTerrainException refused(String key, URI uri, int status, String answer) {
        if (refusedUntil.size() >= 4096) refusedUntil.clear();
        var refused = HostBackoff.missing(uri, 0, MAX_BYTES, WHAT, status, HostBackoff.clock(), WHAT + " answered " + uri + " with " + answer);
        refusedUntil.put(key, new Refusal(System.nanoTime() + REFUSED_NANOS, refused.trouble()));
        return refused;
    }

    /** For tests: as when {@link #REFUSED_NANOS} have gone by. */
    void forgetRefusals() { refusedUntil.clear(); }

    public record Stats(long downloads, long diskHits, long failures) {}

    public Stats stats() { return new Stats(files.downloads.get(), files.diskHits.get(), files.failures.get()); }

    @Override public void close() { files.close(); }
}
