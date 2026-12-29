package io.earthplatform.geography.globe;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * National lidar ground models as <a href="https://mapterhorn.com">Mapterhorn</a> merges them into one
 * set of Web Mercator tiles, laid over the Terrarium composite, dataset id {@value #DATASET_ID}. Not
 * read by any world yet.
 *
 * <p>Mapterhorn adds no licence of its own: each survey keeps the one it came with. So the layer reads
 * only the zoom-12 tiles listed in {@code mapterhorn-v1.txt}, where every survey is one we may use and
 * together they reach all of the land. {@code geography/tools/mapterhorn-areas.py} makes the list, and
 * checks it against later releases.
 *
 * <p>Its tiles have 512 pixels, so one of zoom 14 holds just the pixels of four of the composite's zoom
 * 15, its finest: a tile takes a quarter of the source tile one zoom coarser, pixel for pixel, and
 * neighbours meet without a seam. Mapterhorn's finer zooms, to 17 in places, hold more than this grid
 * can show. Coarse tiles keep the composite, so far terrain downloads nothing more.
 *
 * <p>Along the edge of the list the source eases in over {@link #EDGE} of a zoom-12 tile, some 400 m in
 * Germany, by where on the ground a pixel lies, so tiles of every zoom agree.
 */
public final class MapterhornElevation extends MercatorTileLayer {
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
    public static final int MIN_ZOOM = 12;
    /** Pixels along a source tile's side. */
    static final int SOURCE_SIZE = 2 * SIZE;
    /** The part of a listed tile, from an edge with one not listed, over which the source eases in. */
    static final double EDGE = 1.0 / 16;
    /** Metres past which a height is no ground on Earth but a fault in the tile. */
    private static final float LOWEST = -500, HIGHEST = 9000;
    private static final TileCoverage AREAS = TileCoverage.load("mapterhorn-v1.txt");

    private final URI base;

    /**
     * @param base             URI prefix of the tiles, {@link #TILES}
     * @param cacheRoot        optional disk cache directory, or null for memory only
     * @param allowNetwork     false reads only the disk cache
     * @param maxTilesInMemory decoded source tiles kept (1 MiB each)
     */
    public MapterhornElevation(URI base, Path cacheRoot, boolean allowNetwork, int maxTilesInMemory, int maxConcurrentTransfers, Duration timeout) throws IOException {
        super(DATASET_ID, "Mapterhorn elevation", "earth-mapterhorn-io", AREAS, MIN_ZOOM, cacheRoot, allowNetwork, maxTilesInMemory, maxConcurrentTransfers, timeout);
        if (!base.toString().endsWith("/")) throw new IllegalArgumentException("Mapterhorn base URI must end with /");
        this.base = base;
    }

    @Override int sourceSize() { return SOURCE_SIZE; }

    /** Every listed tile exists, so a refusal comes from a filter on the way, or an outage. */
    @Override boolean refusalIsFailure() { return true; }

    @Override List<Piece> pieces(int zoom, int x, int y) {
        int z = zoom - 1, column = x >> 1, row = y >> 1;
        return List.of(new Piece("terrain", z, column, row, base.resolve(z + "/" + column + "/" + row + ".webp")));
    }

    @Override float[] decode(Piece piece, byte[] bytes) throws IOException { return decode(bytes); }

    /** Terrarium heights from a lossless WebP: red times 256, green and 1/256 of blue, less 32768. */
    static float[] decode(byte[] webp) throws IOException {
        int[] pixels = LosslessWebp.decode(webp, SOURCE_SIZE, SOURCE_SIZE);
        float[] metres = new float[pixels.length];
        for (int i = 0; i < pixels.length; i++) metres[i] = (pixels[i] & 0xFFFFFF) / 256f - 32768;
        float[] out = metres.clone();
        for (int j = 0, at = 0; j < SOURCE_SIZE; j++)
            for (int i = 0; i < SOURCE_SIZE; i++, at++) {
                float m = metres[at];
                if (m < LOWEST || m > HIGHEST) out[at] = Float.NaN;
                else if (m == 0 && zeros(metres, i, j)) clear(out, i, j);
            }
        return out;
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

    @Override float[] share(int zoom, int x, int y) { return share(AREAS, zoom, x, y); }

    /** Each pixel's share of the source by its distance from the nearest zoom-12 tile not listed; null when none is near. */
    static float[] share(TileCoverage areas, int zoom, int x, int y) {
        int shift = zoom - TileCoverage.CELL_ZOOM, cellX = x >> shift, cellY = y >> shift, across = 1 << TileCoverage.CELL_ZOOM;
        double side = 1.0 / (1 << shift), left = (x - (cellX << shift)) * side, top = (y - (cellY << shift)) * side;
        float[] shares = null;
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dy == 0 || areas.covers(TileCoverage.CELL_ZOOM, Math.floorMod(cellX + dx, across), cellY + dy)) continue;
            if (dx < 0 && left >= EDGE || dx > 0 && left + side <= 1 - EDGE || dy < 0 && top >= EDGE || dy > 0 && top + side <= 1 - EDGE) continue;
            if (shares == null) {
                shares = new float[SIZE * SIZE];
                java.util.Arrays.fill(shares, 1);
            }
            for (int j = 0; j < SIZE; j++) {
                double v = top + (j + 0.5) / SIZE * side, down = dy < 0 ? v : dy > 0 ? 1 - v : 0;
                for (int i = 0; i < SIZE; i++) {
                    double u = left + (i + 0.5) / SIZE * side, along = dx < 0 ? u : dx > 0 ? 1 - u : 0;
                    double s = Math.min(1, Math.hypot(along, down) / EDGE);
                    shares[j * SIZE + i] = Math.min(shares[j * SIZE + i], (float) (s * s * (3 - 2 * s)));
                }
            }
        }
        return shares;
    }
}
