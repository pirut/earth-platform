package io.earthplatform.geography.globe;

import java.util.Arrays;

/**
 * Which height source each mapped lake takes, for {@link CopernicusFill#LAKE_ID}. The fill's weight is worked out
 * pixel by pixel and knows no lakes, so where the tiles and Copernicus disagree over one it crossed the lake: Bow
 * Lake, flat at 1958 m in the tiles and at 1936 m in Copernicus, came out as a slope between the two (#382), and
 * Finnish lakes that the tiles had right were bent by a shift meant for the land round them (#396).
 *
 * <p>Lakes are found on one lattice for the whole globe, {@value #GRID} nodes to a degree each way (about 120 m), and
 * everything here depends on its nodes alone. So every part of the check that a lake reaches into, whichever is asked
 * first, finds the same answer for it. A lake is the water nodes joined side to side:
 *
 * <ul>
 *   <li>The two sources are at odds over it when, at more than a tenth of its nodes, the tiles stand more than
 *       {@value #ODDS} m above Copernicus, or carry a regional shift, which is the land's and not the lake's, or, beyond
 *       SRTM, stand as far under Copernicus. Other lakes stay as the fill has them.</li>
 *   <li>A lake at odds takes Copernicus, which holds most lakes flat, where its lower half lies within
 *       {@value #COPERNICUS_LEVEL} m of level there. Else it keeps the tiles where they hold it level and its shore no
 *       lower. Else, as with a river running down its valley, it stays as the fill has it.</li>
 *   <li>A lake of more than {@value #CAP} nodes from end to end is never read whole. Each of its nodes takes
 *       Copernicus by how far the tiles stand from it round about, wholly from {@value #LARGE_TO} m, so what is left
 *       of the tiles is never far from Copernicus and no step shows. Within SRTM only broad water does, not rivers.</li>
 * </ul>
 *
 * The choice covers the lake and its shore, then fades out over the land.
 */
final class LakeSurfaces {
    /** Lattice nodes per degree of latitude and of longitude; each is the middle of its cell. */
    static final int GRID = 900;
    /** Most nodes from end to end, north to south or west to east, of a lake that is looked at whole. */
    static final int CAP = 200;
    /**
     * Fewest nodes of a lake, about a tenth of a square kilometre. Fewer are a pond only under a regional shift, which
     * would sink it, and on gentle ground, where Copernicus round it ranges no more than {@value #GENTLE} m: the land
     * cover also maps the shadows of steep mountains as water.
     */
    private static final int SMALLEST = 12;
    private static final double GENTLE = 40;
    /** Metres between the sources up to which a lake is left alone. Lakes they agree on differ by up to four. */
    static final double ODDS = 5;
    /** Metres of regional shift from which a lake is not left to it: the shift is the land's. */
    static final double SHIFTED = 1;
    /**
     * Metres from the lowest tenth of a lake to its middle up to which Copernicus, and the tiles, hold it level. The
     * upper half says nothing: at this grid a narrow lake's nodes are mostly half shore, which only ever stands higher.
     */
    static final double COPERNICUS_LEVEL = 6, TILES_LEVEL = 2;
    /** Metres between the sources from which a node of a large lake begins to take Copernicus, and wholly does. */
    private static final double LARGE_FROM = 2, LARGE_TO = 4, SHIFTED_TO = 3;
    /** Nodes either side over which a large lake's difference is averaged, and Copernicus must be level. */
    private static final int LARGE_REACH = 2;
    /** Nodes either side of which broad water covers at least {@value #BROAD_SHARE}: at a lake's straight shore it covers half. */
    private static final int BROAD = 5;
    private static final double BROAD_SHARE = 0.45;
    /** Copernicus this near the sea's level or under is the sea's, or a tidal flat's, not a lake's. */
    private static final double SEA = 1;
    /** Metres from a lake's nodes that its choice holds wholly: past its edge, which lies up to a cell from them. */
    private static final double SHORE = 150;
    /** Metres over which it then fades: at least, for each metre the tiles stand above Copernicus, and at most. */
    private static final double FADE = 170, FADE_PER_METRE = 15, FADE_MOST = 900;
    static final double METRES_PER_DEGREE = 111_195;

    /** Heights in metres at a latitude and longitude. */
    interface Heights { double at(double latitude, double longitude); }

    /** Metres of regional shift the tiles carry at a point. */
    interface Shift { double at(double latitude, double longitude); }

    /** Shares, over a part's check pixels, taken wholly from Copernicus and kept wholly from the tiles; either may be null. */
    record Choice(float[] copernicus, float[] tiles) {}

    private static final int UNKNOWN = 0, DRY = -1, WET = -2, LARGE = -3, SEAWATER = -4;

    private final CopernicusFill.Water water;
    private final Heights copernicus, tiles;
    private final Shift shift;
    /** The window's first lattice row, from the south, and column, and its size. */
    private final int gy0, gx0, down, across;
    private final int[] label;
    private int[] queue = new int[256];
    private final double[] nearCopernicus = new double[(2 * LARGE_REACH + 1) * (2 * LARGE_REACH + 1)], nearAbove = new double[nearCopernicus.length];
    /** Copernicus at the nodes of large lakes, and the tiles less the shift above it, NaN where not read yet. */
    private float[] readCopernicus, readAbove;
    /** 1 where broad water lies round a node, -1 where not, 0 where not asked yet. */
    private byte[] broad;

    // The part whose check pixels are written, and what has been written.
    private final double north, west;
    private final int height, width, row0, column0, rows, columns;
    private float[] toCopernicus, toTiles;

    /**
     * @param south,west,height,width     the degree square of the part, and its check pixels down and across
     * @param row0,column0,rows,columns   the part's own check pixels
     */
    private LakeSurfaces(CopernicusFill.Water water, Heights copernicus, Heights tiles, Shift shift,
                         int south, int west, int height, int width, int row0, int column0, int rows, int columns) {
        this.water = water;
        this.copernicus = copernicus;
        this.tiles = tiles;
        this.shift = shift;
        this.north = south + 1.0;
        this.west = west;
        this.height = height;
        this.width = width;
        this.row0 = row0;
        this.column0 = column0;
        this.rows = rows;
        this.columns = columns;
        double low = north - (double) (row0 + rows) / height, high = north - (double) row0 / height;
        double left = west + (double) column0 / width, right = west + (double) (column0 + columns) / width;
        // Nodes near enough to reach the part, then as far again as a lake through one of them may run.
        double reach = (SHORE + FADE_MOST) / METRES_PER_DEGREE;
        double reachEast = reach / Math.max(0.05, Math.cos(Math.toRadians(Math.min(89, Math.max(Math.abs(low), Math.abs(high)) + reach))));
        coreSouth = (int) Math.floor((low - reach) * GRID);
        coreNorth = (int) Math.floor((high + reach) * GRID);
        coreWest = (int) Math.floor((left - reachEast) * GRID);
        coreEast = (int) Math.floor((right + reachEast) * GRID);
        gy0 = coreSouth - CAP - 1;
        gx0 = coreWest - CAP - 1;
        down = coreNorth - coreSouth + 1 + 2 * (CAP + 1);
        across = coreEast - coreWest + 1 + 2 * (CAP + 1);
        label = new int[down * across];
    }
    private final int coreSouth, coreNorth, coreWest, coreEast;

    /** What the lakes in and round a part of a degree square choose for its check pixels, or null where none does. */
    static Choice choose(CopernicusFill.Water water, Heights copernicus, Heights tiles, Shift shift,
                         int south, int west, int height, int width, int row0, int column0, int rows, int columns) {
        LakeSurfaces lakes = new LakeSurfaces(water, copernicus, tiles, shift, south, west, height, width, row0, column0, rows, columns);
        lakes.run();
        return lakes.toCopernicus == null && lakes.toTiles == null ? null : new Choice(lakes.toCopernicus, lakes.toTiles);
    }

    private double latitude(int node) { return (gy0 + node / across + 0.5) / GRID; }
    private double longitude(int node) { return CopernicusSource.wrap((gx0 + node % across + 0.5) / GRID); }

    private void run() {
        for (int gy = coreSouth; gy <= coreNorth; gy++)
            for (int gx = coreWest; gx <= coreEast; gx++) {
                int node = (gy - gy0) * across + gx - gx0;
                if (!wet(node)) continue;
                if (label[node] == WET) {
                    int count = flood(node);
                    if (count > 0) whole(count);
                }
                if (label[node] == LARGE) large(node);
            }
    }

    /** Whether a node is inland water, looked up once. */
    private boolean wet(int node) {
        if (label[node] == UNKNOWN) {
            double latitude = latitude(node), longitude = longitude(node);
            if (Math.abs(latitude) >= 85 || !water.at(latitude, longitude)) label[node] = DRY;
            // NaN is a square of open ocean.
            else label[node] = Math.abs(copernicus.at(latitude, longitude)) > SEA ? WET : SEAWATER;
        }
        return label[node] != DRY && label[node] != SEAWATER;
    }

    /**
     * Labels the lake through a node, and returns how many nodes it has, which then lead the queue; 0 for a large
     * one, and for the edge of a fjord or the mouth of a river, where the sea's own rules hold.
     * A large lake is only followed until it is known to be one: any walk that meets its nodes is in it too.
     */
    private int flood(int start) {
        int head = 0, tail = 0, top = start / across, bottom = top, left = start % across, right = left;
        boolean large = false, sea = false;
        queue[tail++] = start;
        label[start] = 1;
        while (head < tail && !large) {
            int node = queue[head++], y = node / across, x = node % across;
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
            left = Math.min(left, x);
            right = Math.max(right, x);
            for (int j = -across; j <= across && !sea; j += across) for (int k = -1; k <= 1; k++) if (!wet(node + j + k)) sea |= label[node + j + k] == SEAWATER;
            // The window holds a cap's width round every start, so no lake within the cap meets its edge.
            if (bottom - top >= CAP || right - left >= CAP) { large = true; break; }
            for (int n = 0; n < 4; n++) {
                int next = n == 0 ? node - 1 : n == 1 ? node + 1 : n == 2 ? node - across : node + across;
                if (!wet(next)) continue;
                if (label[next] == LARGE) { large = true; break; }
                if (label[next] != WET) continue;
                label[next] = 1;
                if (tail == queue.length) queue = Arrays.copyOf(queue, 2 * tail);
                queue[tail++] = next;
            }
        }
        if (large) for (int i = 0; i < tail; i++) label[queue[i]] = LARGE;
        return large || sea ? 0 : tail;
    }

    /** Decides for a lake of {@code count} nodes, first in the queue. */
    private void whole(int count) {
        if (count < SMALLEST && !pond(count)) return;
        double[] cop = new double[count], tile = new double[count], above = new double[count];
        int odd = 0;
        for (int i = 0; i < count; i++) {
            double latitude = latitude(queue[i]), longitude = longitude(queue[i]);
            cop[i] = copernicus.at(latitude, longitude);
            double shifted = shift.at(latitude, longitude);
            tile[i] = tiles.at(latitude, longitude) - shifted;
            above[i] = tile[i] - cop[i];
            if (above[i] > ODDS || Math.abs(shifted) > SHIFTED || above[i] < -ODDS && beyondSrtm(latitude)) odd++;
        }
        if (odd * 10 <= count) return;
        int[] nodes = Arrays.copyOf(queue, count);
        Arrays.sort(cop);
        Arrays.sort(above);
        if (spread(cop) <= COPERNICUS_LEVEL) {
            for (int node : nodes) toCopernicus = spreadOut(toCopernicus, node, 1, above[count / 2]);
            return;
        }
        Arrays.sort(tile);
        if (spread(tile) > TILES_LEVEL) return;
        // The shore, a node out from the lake, must not lie under it in the tiles.
        int shore = 0, under = 0;
        for (int node : nodes)
            for (int next : new int[] {node - 1, node + 1, node - across, node + across}) {
                if (wet(next)) continue;
                double latitude = latitude(next), longitude = longitude(next);
                shore++;
                if (tiles.at(latitude, longitude) - shift.at(latitude, longitude) < tile[count / 2] - TILES_LEVEL) under++;
            }
        if (under * 4 > shore) return;
        for (int node : nodes) toTiles = spreadOut(toTiles, node, 1, above[count - 1]);
    }

    /** Whether a few nodes of water are a pond the regional shift would sink: see {@link #SMALLEST}. */
    private boolean pond(int count) {
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            if (Math.abs(shift.at(latitude(queue[i]), longitude(queue[i]))) <= SHIFTED) return false;
            for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++) {
                int near = queue[i] + j * across + k;
                double cop = copernicus.at(latitude(near), longitude(near));
                low = Math.min(low, cop);
                high = Math.max(high, cop);
            }
        }
        return high - low <= GENTLE;
    }

    private static double spread(double[] sorted) { return sorted[sorted.length / 2] - sorted[sorted.length / 10]; }

    /** Decides for one node of a large lake from the nodes near it. */
    private void large(int node) {
        boolean beyond = beyondSrtm(latitude(node));
        int count = 0;
        double shifted = shift.at(latitude(node), longitude(node));
        for (int j = -LARGE_REACH; j <= LARGE_REACH; j++) for (int k = -LARGE_REACH; k <= LARGE_REACH; k++) {
            int near = node + j * across + k;
            if (!wet(near)) {
                if (label[near] == SEAWATER) return;
                continue;
            }
            read(near);
            nearCopernicus[count] = readCopernicus[near];
            nearAbove[count++] = readAbove[near];
        }
        double[] cop = Arrays.copyOf(nearCopernicus, count), difference = Arrays.copyOf(nearAbove, count);
        Arrays.sort(difference);
        double above = difference[count / 2];
        double share = Math.max(CopernicusFill.ramp(beyond ? Math.abs(above) : above, LARGE_FROM, LARGE_TO), CopernicusFill.ramp(Math.abs(shifted), SHIFTED, SHIFTED_TO));
        if (share <= 0) return;
        Arrays.sort(cop);
        if (spread(cop) > COPERNICUS_LEVEL) return;
        if (!beyond && !byBroadWater(node)) return;
        toCopernicus = spreadOut(toCopernicus, node, share, above);
    }

    /** Reads both sources at a node of a large lake once: each of the nodes round it asks. */
    private void read(int node) {
        if (readAbove == null) {
            readAbove = new float[label.length];
            readCopernicus = new float[label.length];
            Arrays.fill(readAbove, Float.NaN);
        }
        if (readAbove[node] == readAbove[node]) return;
        double latitude = latitude(node), longitude = longitude(node), cop = copernicus.at(latitude, longitude);
        readCopernicus[node] = (float) cop;
        readAbove[node] = (float) (tiles.at(latitude, longitude) - shift.at(latitude, longitude) - cop);
    }

    /** Whether broad water lies within {@value #BROAD} nodes of a node: it is a lake's, up to its corners, and no river's. */
    private boolean byBroadWater(int node) {
        if (broad == null) broad = new byte[label.length];
        for (int j = -BROAD; j <= BROAD; j++) for (int k = -BROAD; k <= BROAD; k++) {
            int at = node + j * across + k;
            if (broad[at] == 0) {
                int count = 0;
                if (wet(at)) for (int y = -BROAD; y <= BROAD; y++) for (int x = -BROAD; x <= BROAD; x++) if (wet(at + y * across + x)) count++;
                broad[at] = (byte) (count >= BROAD_SHARE * (2 * BROAD + 1) * (2 * BROAD + 1) ? 1 : -1);
            }
            if (broad[at] > 0) return true;
        }
        return false;
    }

    /** Lays a node's share over the part's check pixels round it, wholly near it and fading past its shore. */
    private float[] spreadOut(float[] shares, int node, double share, double above) {
        double fade = Math.max(FADE, Math.min(FADE_MOST, FADE_PER_METRE * above)), reach = (SHORE + fade) / METRES_PER_DEGREE;
        double latitude = latitude(node), longitude = (gx0 + node % across + 0.5) / GRID, cos = Math.cos(Math.toRadians(latitude));
        int top = Math.max(row0, (int) Math.floor((north - latitude - reach) * height)), bottom = Math.min(row0 + rows - 1, (int) Math.ceil((north - latitude + reach) * height));
        int left = Math.max(column0, (int) Math.floor((longitude - west - reach / cos) * width)), right = Math.min(column0 + columns - 1, (int) Math.ceil((longitude - west + reach / cos) * width));
        for (int r = top; r <= bottom; r++) {
            double dy = (north - (r + 0.5) / height - latitude) * METRES_PER_DEGREE;
            for (int c = left; c <= right; c++) {
                double dx = (west + (c + 0.5) / width - longitude) * cos * METRES_PER_DEGREE;
                double value = share * (1 - CopernicusFill.ramp(Math.sqrt(dx * dx + dy * dy), SHORE, SHORE + fade));
                if (value <= 0) continue;
                if (shares == null) shares = new float[rows * columns];
                int at = (r - row0) * columns + c - column0;
                if (value > shares[at]) shares[at] = (float) value;
            }
        }
        return shares;
    }

    private static boolean beyondSrtm(double latitude) { return CopernicusFill.beyondSrtm(latitude) > 0; }
}
