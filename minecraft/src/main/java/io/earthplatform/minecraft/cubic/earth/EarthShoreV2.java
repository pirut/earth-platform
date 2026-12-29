package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

/**
 * The coast of worlds pinned to {@code earth.shore=v2}; everything it leaves alone is v1's.
 *
 * <p>The elevation tiles hold a coarse mask of the sea, in steps of right angles up to a few hundred metres long. V1
 * took mapped beach and marsh under it for the sea, so the steps showed as square bites and moats in the coast. Here
 * <ul>
 * <li>the waterline is the half-way contour of the land cover's blurred water ({@link #contour}),
 * <li>mapped beach and marsh behind it are land and climb from the water by their distance to it
 *     ({@link #lift}),
 * <li>the beach is the mapped sand from the water to the foot of the dunes, or a strip a few metres wide where the map
 *     is too coarse for one ({@link #surface}).
 * </ul>
 * Each answer depends on the world position and the voxel's width alone, on any grid. Quick stand-ins, and voxels wider
 * than {@value #WIDEST_VOXEL} blocks, keep v1's rules.
 */
final class EarthShoreV2 {
    /** Widest voxels that show a beach. */
    static final int WIDEST_VOXEL = 64;

    private final EarthGenerator earth;

    EarthShoreV2(EarthGenerator earth) { this.earth = earth; }

    void shed() {
        wetTiles.shed();
        tiles.shed();
        openWater.shed();
        tidalWater.shed();
        banks.shed();
    }

    /** What a thread read last, and the arrays it reads into: neighbouring columns mostly ask for the same tiles. */
    private static final class Last {
        long wetRow, wetColumn;
        int wetOverview = -1;
        Wet wetTile;
        final double[] pixel = new double[2];
        int tileX, tileZ, tileVoxel;
        short[] tile;
        int openX, openZ;
        double[] open;
        int bankX, bankZ;
        float[] bank;
        final double[] planes = new double[PLANES];
    }
    private final ThreadLocal<Last> last = ThreadLocal.withInitial(Last::new);

    static boolean covers(int voxel) { return voxel <= WIDEST_VOXEL; }

    // The waterline -------------------------------------------------------------------------------

    /** Land cover pixels across a tile of the blurred water, and the blur in full pixels. */
    private static final int WET_TILE = 64, WET_ACROSS = WET_TILE + 2;
    private static final double WET_BLUR = 1.2;
    /** Pixels round a square that its answers turn on: 3 its pixels may wander, 1 for the spline and 3 for the blur. */
    private static final int EVEN = 7;
    /** Coarsest overview whose pixels are smoothed; past it a pixel is far wider than a beach. */
    private static final int WET_OVERVIEW = 2;
    /** How far from half the water share lies along the waterline. */
    private static final double WANDER = 0.12;
    /**
     * A tile's water shares, and which of its squares of 8 by 8 pixels, a bit each by rows, have nothing but water, or
     * nothing but land, as far round them as any answer there looks.
     */
    private record Wet(float[] shares, long even) {}
    /** Tiles all water and all land. */
    private static final Wet ALL_WET = new Wet(new float[0], -1), ALL_DRY = new Wet(new float[0], -1);

    private record WetTile(long row, long column, int overview) {}
    private final RotatingCache<WetTile, Wet> wetTiles = new RotatingCache<>(1024);
    private final ConcurrentHashMap<WetTile, CompletableFuture<Wet>> wetInFlight = new ConcurrentHashMap<>();

    /**
     * Which land cover pixel a column reads: the wandering one v1 reads where that is on the right side of the coast,
     * else the middle of the nearest pixel that is, or null for v1's. The coast is where the pixels' water, blurred and
     * read through a quadratic B-spline, falls to about half, so it runs in curves rather than along pixels. About:
     * by a block or two to and fro, or a coast along a row of pixels would still run dead straight.
     *
     * @param warped the code of the pixel v1 reads there
     * @return the pixel's latitude and longitude, in an array the thread's next call writes over
     */
    @Nullable double[] contour(WorldCoverSource cover, double x, double z, double lat, double lon, int overview, int warped) {
        if (overview > WET_OVERVIEW || !(Math.abs(lat) < 89.9)) return null;
        double per = (double) WorldCoverSource.PIXELS_PER_DEGREE / (1 << overview);
        double u = (lon + 180) * per, v = (90 - lat) * per;
        long cu = (long) Math.floor(u), cv = (long) Math.floor(v);
        Last last = this.last.get();
        Wet tile = wetTile(last, cover, cv >> 6, cu >> 6, overview);
        boolean sea;
        double tu = u - cu - 0.5, tv = v - cv - 0.5;
        // Far from the equator v1's pixel wanders several pixels along a row, and so out of a tile all on one side.
        if (tile == ALL_WET || tile == ALL_DRY) sea = tile == ALL_WET;
        else {
            double wet = 0;
            int at = (int) (cv & 63) * WET_ACROSS + (int) (cu & 63);
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) wet += spline(i, tu) * spline(j, tv) * tile.shares[at + (j + 1) * WET_ACROSS + i + 1];
            if (wet < 0.5 - WANDER) sea = false;
            else if (wet >= 0.5 + WANDER) sea = true;
            else sea = wet >= 0.5 + WANDER * Mth.clamp(0.8 * earth.shoreNoise(x / 37.0 + 5.3, z / 37.0 - 11.9) + 0.4 * earth.shoreNoise(x / 11.0 - 27.1, z / 11.0 + 3.7), -1, 1);
        }
        if (water(warped) == sea) return null;
        double best = Double.POSITIVE_INFINITY;
        for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++) {
            double far = (i - tu) * (i - tu) + (j - tv) * (j - tv);
            if (far >= best) continue;
            double la = 90 - (cv + j + 0.5) / per, lo = (cu + i + 0.5) / per - 180;
            if (water(cover.code(la, lo, overview)) == sea) { best = far; last.pixel[0] = la; last.pixel[1] = lo; }
        }
        return best < Double.POSITIVE_INFINITY ? last.pixel : null;
    }

    /** Whether {@link #contour} surely answers null, told from the pixel v1 reads alone: all is water, or land, well round it. */
    boolean oneSided(WorldCoverSource cover, double lat, double lon, int overview) {
        if (overview > WET_OVERVIEW) return true;
        // Farther from the equator the pixel wanders more than EVEN allows for.
        if (!(Math.abs(lat) < 60)) return false;
        double per = (double) WorldCoverSource.PIXELS_PER_DEGREE / (1 << overview);
        long cu = (long) Math.floor((lon + 180) * per), cv = (long) Math.floor((90 - lat) * per);
        return (wetTile(last.get(), cover, cv >> 6, cu >> 6, overview).even >>> ((cv & 63) >> 3 << 3 | (cu & 63) >> 3) & 1) != 0;
    }

    private static double spline(int i, double t) { return i == 0 ? 0.75 - t * t : 0.5 * (0.5 + i * t) * (0.5 + i * t); }

    private static boolean water(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    private Wet wetTile(Last last, WorldCoverSource cover, long row, long column, int overview) {
        if (last.wetOverview == overview && last.wetRow == row && last.wetColumn == column) return last.wetTile;
        Wet tile = wetTile(cover, new WetTile(row, column, overview));
        last.wetRow = row; last.wetColumn = column; last.wetOverview = overview; last.wetTile = tile;
        return tile;
    }

    private Wet wetTile(WorldCoverSource cover, WetTile key) {
        Wet known = wetTiles.get(key);
        if (known != null) return known;
        return RotatingCache.singleFlight(wetInFlight, key, () -> {
            Wet tile = wetTiles.get(key);
            if (tile == null) wetTiles.putIfAbsent(key, tile = computeWetTile(cover, key));
            return tile;
        });
    }

    /**
     * The blurred water share of a tile's pixels and one more all round. Islets, moles and channels too narrow to hold
     * a block of 3 by 3 pixels keep their own side, or the blur would wash them away; a lone pixel is noise, and goes.
     */
    private static Wet computeWetTile(WorldCoverSource cover, WetTile key) {
        final int r = EVEN - 1, n = WET_ACROSS + 2 * r;
        double per = (double) WorldCoverSource.PIXELS_PER_DEGREE / (1 << key.overview);
        double[] la = new double[n], lo = new double[n];
        for (int i = 0; i < n; i++) {
            la[i] = Mth.clamp(90 - (key.row * WET_TILE + i - r - 1 + 0.5) / per, -90, 90);
            lo[i] = (key.column * WET_TILE + i - r - 1 + 0.5) / per - 180;
        }
        byte[] codes = new byte[n * n];
        if (key.overview == 0) cover.codes(la, lo, codes);
        else for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) codes[j * n + i] = (byte) cover.code(la[j], lo[i], key.overview);
        float[] raw = new float[n * n];
        int wet = 0;
        for (int k = 0; k < raw.length; k++) if (water(codes[k] & 0xFF)) { raw[k] = 1; wet++; }
        return blurredWater(raw, n, r, wet, WET_BLUR / (1 << key.overview), key.overview > 0);
    }

    private static Wet blurredWater(float[] raw, int n, int r, int wet, double sigma, boolean keepLone) {
        if (wet == 0 || wet == raw.length) return wet == 0 ? ALL_DRY : ALL_WET;
        float[] soft = raw.clone();
        blur(soft, n, sigma);
        int[] sum = new int[n * n];
        for (int j = 1; j < n - 1; j++) for (int i = 1; i < n - 1; i++) {
            int t = 0;
            for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) t += (int) raw[(j + b) * n + i + a];
            sum[j * n + i] = t;
        }
        float[] out = new float[WET_ACROSS * WET_ACROSS];
        for (int j = 0; j < WET_ACROSS; j++) for (int i = 0; i < WET_ACROSS; i++) {
            int at = (j + r) * n + i + r, whole = raw[at] == 1 ? 9 : 0;
            boolean soften = !keepLone && sum[at] == (raw[at] == 1 ? 1 : 8);
            for (int b = -1; b <= 1 && !soften; b++) for (int a = -1; a <= 1; a++) if (sum[at + b * n + a] == whole) { soften = true; break; }
            // Rounded, so tiles that blur the same pixel from different sums agree.
            out[j * WET_ACROSS + i] = soften ? Math.round(soft[at] * 4096) / 4096F : raw[at];
        }
        long even = 0;
        for (int bit = 0; bit < 64; bit++) {
            int of = (bit >> 3) * 8 * n + (bit & 7) * 8, sum8 = 0, across = 8 + 2 * EVEN;
            for (int b = 0; b < across; b++) for (int a = 0; a < across; a++) sum8 += (int) raw[of + b * n + a];
            if (sum8 == 0 || sum8 == across * across) even |= 1L << bit;
        }
        return new Wet(out, even);
    }

    // The field round the coast -------------------------------------------------------------------

    /** Points across a tile, and blocks it looks round itself: as far as a beach is told from other bare ground. */
    static final int TILE = 64, LOOK = 352;
    /**
     * The planes: blocks to the sea; shares of bare ground and of marsh; metres of the survey, blurred a little and
     * widely; and blocks the tide runs from the sea, over low sand, marsh and water alone, so not across a dike.
     */
    static final int D = 0, BARE = 1, MARSH = 2, RISE = 3, TALL = 4, TIDE = 5, PLANES = 6;
    /** What a plane's shorts are multiples of. */
    private static final double[] UNIT = {1 / 64.0, 1 / 16384.0, 1 / 16384.0, 1 / 64.0, 1 / 64.0, 1 / 64.0};
    /** Metres from the water within which bare ground is beach. */
    static final double WIDEST = 250;
    /** Metres over the sea from which sand and marsh keep the tide out, as a dike or a dune does. */
    static final double DIKE = 3;
    private static final short[] NO_SHORE = new short[0];

    private record Tile(int x, int z, int voxel) {}
    /** At most 26 MB: 50 KB a tile by the sea, nothing elsewhere. */
    private final RotatingCache<Tile, short[]> tiles = new RotatingCache<>(512);
    private final ConcurrentHashMap<Tile, CompletableFuture<short[]>> tilesInFlight = new ConcurrentHashMap<>();

    /** Blocks between a voxel's points: fine enough for a beach up close, and few enough to stay cheap far off. */
    private static int spacing(int voxel) { return voxel <= 2 ? 4 : voxel <= 8 ? 2 * voxel : voxel; }

    /** The planes at a column; false away from the sea. Distances are to the water's edge, 0 to {@value #LOOK} blocks. */
    boolean at(int x, int z, int voxel, double[] out) {
        // Level 1 reads what cubes read, so they share tiles.
        int v = voxel <= 2 ? 1 : voxel, spacing = spacing(v);
        double gx = (x + 0.5) / spacing - 0.5, gz = (z + 0.5) / spacing - 0.5;
        int ix = Mth.floor(gx), iz = Mth.floor(gz), kx = Math.floorDiv(ix, TILE), kz = Math.floorDiv(iz, TILE);
        double tx = gx - ix, tz = gz - iz;
        Last last = this.last.get();
        short[] tile = last.tile;
        if (tile == null || last.tileX != kx || last.tileZ != kz || last.tileVoxel != v) {
            tile = tile(new Tile(kx, kz, v));
            last.tileX = kx; last.tileZ = kz; last.tileVoxel = v; last.tile = tile;
        }
        if (tile == NO_SHORE) return false;
        int w = TILE + 1, at = Math.floorMod(iz, TILE) * w + Math.floorMod(ix, TILE);
        for (int p = 0; p < PLANES; p++) {
            int k = p * w * w + at;
            out[p] = UNIT[p] * Mth.lerp(tz, Mth.lerp(tx, tile[k], tile[k + 1]), Mth.lerp(tx, tile[k + w], tile[k + w + 1]));
        }
        return true;
    }

    private short[] tile(Tile key) {
        short[] known = tiles.get(key);
        if (known != null) return known;
        return RotatingCache.singleFlight(tilesInFlight, key, () -> {
            short[] made = tiles.get(key);
            if (made == null) tiles.putIfAbsent(key, made = compute(key.x, key.z, key.voxel));
            return made;
        });
    }

    /**
     * A tile's planes, one after the other, {@value #TILE} points and one more each way. Tiles share their edge points,
     * and compute them alike: whatever a point turns on lies within the margin of every tile that holds it, and the
     * blur's width follows the point's own place, not the tile's.
     */
    short[] compute(int kx, int kz, int voxel) {
        int spacing = spacing(voxel), margin = (LOOK + spacing - 1) / spacing + 1, n = TILE + 1 + 2 * margin;
        int ox = kx * TILE - margin, oz = kz * TILE - margin;
        if (earth.mapsNoWater((double) ox * spacing, (double) oz * spacing, (double) (ox + n) * spacing, (double) (oz + n) * spacing, voxel)) return NO_SHORE;
        GlobalElevation dem = earth.shoreElevation(voxel);
        double[] sample = new double[3], d = new double[n * n];
        float[] land = new float[n * n], bare = new float[n * n], marsh = new float[n * n], rise = new float[n * n], dry = new float[n * n];
        byte[] tidal = new byte[n * n];
        boolean any = false;
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int k = j * n + i;
            double px = (ox + i + 0.5) * spacing, pz = (oz + j + 0.5) * spacing;
            if (earth.sea(dem, px, pz, voxel, sample, false)) { any = true; tidal[k] = OPEN_SEA; continue; }
            d[k] = 1e12;
            int code = earth.cover(px, pz, voxel);
            if (water(code)) { tidal[k] = WATERY; continue; }
            land[k] = 1;
            if (code == WorldCoverSource.BARE) bare[k] = 1;
            boolean marshy = EarthGenerator.marshy(code);
            if (marshy) marsh[k] = 1;
            double metres = dem.metres(px, pz);
            if (metres > 0) { rise[k] = (float) metres; dry[k] = 1; }
            if ((marshy || code == WorldCoverSource.BARE) && metres <= DIKE) tidal[k] = LOW;
        }
        if (!any) return NO_SHORE;
        squaredDistances(d, n);
        int[] tide = tide(tidal, n, spacing, (LOOK + spacing) * 5 / spacing, (i, j) -> {
            double px = (ox + i / 2.0 + 0.5) * spacing, pz = (oz + j / 2.0 + 0.5) * spacing;
            int code = earth.cover(px, pz, voxel);
            return water(code) || (code == WorldCoverSource.BARE || EarthGenerator.marshy(code)) && dem.metres(px, pz) <= DIKE;
        });
        Blur blur = new Blur(n, margin, (i, j) -> 11 / earth.metresPerBlock((Math.floorDiv(ox + i, TILE) + 0.5) * TILE * spacing, (oz + j + 0.5) * spacing) / spacing);
        float[] tall = blur.of(rise, 5), solid = blur.of(dry, 5);
        rise = blur.of(rise, 2); dry = blur.of(dry, 2);
        land = blur.of(land, 1); bare = blur.of(bare, 1); marsh = blur.of(marsh, 1);
        int w = TILE + 1, plane = w * w;
        short[] tile = new short[PLANES * plane];
        for (int j = 0; j < w; j++) for (int i = 0; i < w; i++) {
            int at = (j + margin) * n + i + margin, k = j * w + i;
            // From the water's edge, about half way between its last point and the land's first.
            put(tile, D, k, Mth.clamp((Math.sqrt(d[at]) - 0.5) * spacing, 0, LOOK));
            put(tile, BARE, k, bare[k] / Math.max(0.02F, land[k]));
            put(tile, MARSH, k, marsh[k] / Math.max(0.02F, land[k]));
            put(tile, RISE, k, dry[k] < 0.01F ? 0 : rise[k] / dry[k]);
            put(tile, TALL, k, solid[k] < 0.01F ? 0 : tall[k] / solid[k]);
            put(tile, TIDE, k, Mth.clamp((tide[at] / 5.0 - 0.5) * spacing, 0, LOOK));
        }
        return tile;
    }

    private static void put(short[] tile, int plane, int k, double value) {
        tile[plane * (TILE + 1) * (TILE + 1) + k] = (short) Math.min(Short.MAX_VALUE, Math.round(value / UNIT[plane]));
    }

    /** Kinds of point the tide starts from or crosses: the sea, other water, and low sand or marsh. */
    static final byte OPEN_SEA = 1, WATERY = 2, LOW = 3;

    interface Between { boolean low(int i, int j); }

    /**
     * Fifths of a step the tide runs to each point of a square grid, or {@code most} where it runs farther or never comes.
     * Points it does not cross take it from their neighbours, but pass it on no farther.
     *
     * @param between whether the tide crosses a point half way between two, by twice their numbers: asked between
     *                points far apart, where a dike could stand
     */
    static int[] tide(byte[] tidal, int n, int spacing, int most, Between between) {
        int[] far = new int[n * n];
        java.util.Arrays.fill(far, most);
        it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue queue = new it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue(n * 4);
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int k = j * n + i;
            if (tidal[k] != OPEN_SEA) continue;
            far[k] = 0;
            if (i > 0 && tidal[k - 1] != OPEN_SEA || i + 1 < n && tidal[k + 1] != OPEN_SEA || j > 0 && tidal[k - n] != OPEN_SEA || j + 1 < n && tidal[k + n] != OPEN_SEA) queue.enqueue(k);
        }
        // Whether the way to the next point east, and south, is barred: 0 not asked, 1 no, 2 yes.
        byte[][] barred = {new byte[n * n], new byte[n * n]};
        while (!queue.isEmpty()) {
            int k = queue.dequeueInt(), i = k % n, j = k / n;
            for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                int a = i + di, b = j + dj, to = b * n + a, reach = far[k] + (di != 0 && dj != 0 ? 7 : 5);
                if (a < 0 || b < 0 || a >= n || b >= n || reach >= far[to]) continue;
                if (di != 0 && dj != 0) {
                    // Past a corner only where both ways round it are open, or the tide would slip through a slanting dike.
                    if (tidal[to] == 0 || tidal[j * n + a] == 0 || tidal[b * n + i] == 0) continue;
                    if (spacing >= 16 && (barred(barred, tidal, n, between, i, j, a, j) || barred(barred, tidal, n, between, i, j, i, b)
                            || barred(barred, tidal, n, between, a, j, a, b) || barred(barred, tidal, n, between, i, b, a, b))) continue;
                } else if (spacing >= 16 && tidal[to] != 0 && barred(barred, tidal, n, between, i, j, a, b)) continue;
                far[to] = reach;
                if (tidal[to] != 0) queue.enqueue(to);
            }
        }
        return far;
    }

    private static boolean barred(byte[][] known, byte[] tidal, int n, Between between, int i, int j, int a, int b) {
        int k = Math.min(j, b) * n + Math.min(i, a);
        byte[] way = known[i == a ? 1 : 0];
        if (way[k] == 0) way[k] = (byte) (tidal[j * n + i] != LOW && tidal[b * n + a] != LOW || between.low(i + a, j + b) ? 1 : 2);
        return way[k] == 2;
    }

    /** Metres from the water within which bare ground is beach here: no farther than a tile looks. */
    private static double widest(double metresPerBlock) { return Math.min(WIDEST, LOOK * metresPerBlock); }

    // Wide water and wide sand ----------------------------------------------------------------------

    /** Blocks between the points the share of sea round about is counted at. */
    private static final int OPEN_STEP = 256;
    private final RotatingCache<Long, Float> openWater = new RotatingCache<>(1 << 12), tidalWater = new RotatingCache<>(1 << 12);

    private static long cell(int ix, int iz) { return (long) ix << 32 | iz & 0xFFFFFFFFL; }

    /** The share of sea round a point, about half on an open straight coast; the same for every voxel. */
    private double open(int x, int z) {
        double gx = (double) x / OPEN_STEP, gz = (double) z / OPEN_STEP;
        int ix = Mth.floor(gx), iz = Mth.floor(gz);
        Last last = this.last.get();
        double[] c = last.open;
        if (c == null || last.openX != ix || last.openZ != iz) {
            c = new double[] {openAt(ix, iz), openAt(ix + 1, iz), openAt(ix, iz + 1), openAt(ix + 1, iz + 1)};
            last.openX = ix; last.openZ = iz; last.open = c;
        }
        return Mth.lerp2(gx - ix, gz - iz, c[0], c[1], c[2], c[3]);
    }

    private float openAt(int ix, int iz) {
        Float known = openWater.get(cell(ix, iz));
        if (known == null) openWater.putIfAbsent(cell(ix, iz), known = (float) earth.openWater((double) ix * OPEN_STEP, (double) iz * OPEN_STEP, false));
        return known;
    }

    /** {@link #openAt} counting only sea the tide comes from, straight over low sand, marsh and water; -1 on ground it does not cross. */
    private float tidalAt(int ix, int iz) {
        Float known = tidalWater.get(cell(ix, iz));
        if (known == null) tidalWater.putIfAbsent(cell(ix, iz), known = (float) earth.openWater((double) ix * OPEN_STEP, (double) iz * OPEN_STEP, true));
        return known;
    }

    /** Blocks between the points of a bank's tile, and points across one. */
    private static final int BANK_STEP = 16, BANK = OPEN_STEP / BANK_STEP + 1;
    private final RotatingCache<Long, float[]> banks = new RotatingCache<>(1 << 11);

    /** The share of sea the tide comes from round a point far from the water: high amid a wide sandbank, none behind a dike. */
    private double bank(int x, int z) {
        int cx = Math.floorDiv(x, OPEN_STEP), cz = Math.floorDiv(z, OPEN_STEP);
        Last last = this.last.get();
        float[] tile = last.bank;
        if (tile == null || last.bankX != cx || last.bankZ != cz) {
            tile = banks.get(cell(cx, cz));
            if (tile == null) banks.putIfAbsent(cell(cx, cz), tile = computeBank(cx, cz));
            last.bankX = cx; last.bankZ = cz; last.bank = tile;
        }
        double gx = (double) Math.floorMod(x, OPEN_STEP) / BANK_STEP, gz = (double) Math.floorMod(z, OPEN_STEP) / BANK_STEP;
        int i = (int) gx, j = (int) gz, k = j * BANK + i;
        return Mth.lerp2(gx - i, gz - j, tile[k], tile[k + 1], tile[k + BANK], tile[k + BANK + 1]);
    }

    /** Each point blends the corners the tide could come from straight, by nearness; points on an edge turn on the edge alone. */
    private float[] computeBank(int cx, int cz) {
        float[] tile = new float[BANK * BANK], corners = {tidalAt(cx, cz), tidalAt(cx + 1, cz), tidalAt(cx, cz + 1), tidalAt(cx + 1, cz + 1)};
        if (Math.max(Math.max(corners[0], corners[1]), Math.max(corners[2], corners[3])) <= 0) return tile;
        boolean[] low = new boolean[BANK * BANK];
        for (int j = 0; j < BANK; j++) for (int i = 0; i < BANK; i++)
            low[j * BANK + i] = earth.tidal((double) cx * OPEN_STEP + i * BANK_STEP, (double) cz * OPEN_STEP + j * BANK_STEP);
        int most = BANK - 1;
        for (int j = 0; j < BANK; j++) for (int i = 0; i < BANK; i++) {
            double sum = 0, weight = 0;
            for (int c = 0; c < 4; c++) {
                int a = (c & 1) * most, b = (c >> 1) * most;
                double near = (double) (most - Math.abs(i - a)) * (most - Math.abs(j - b));
                if (near == 0 || corners[c] < 0 || !straight(low, i, j, a, b)) continue;
                sum += near * corners[c];
                weight += near;
            }
            tile[j * BANK + i] = weight == 0 ? 0 : (float) (sum / weight);
        }
        return tile;
    }

    private static boolean straight(boolean[] low, int i, int j, int a, int b) {
        int steps = Math.max(Math.abs(a - i), Math.abs(b - j));
        for (int s = 1; s < steps; s++)
            if (!low[(j + Math.round((float) (b - j) * s / steps)) * BANK + i + Math.round((float) (a - i) * s / steps)]) return false;
        return true;
    }

    // The ground ----------------------------------------------------------------------------------

    /**
     * A dry column's metres over the sea. Beach climbs from the water's edge by its distance to it, following the survey
     * blurred over its pixels, so the steps of the survey's sea mask are gone. Marsh does too, lower. Farther from the
     * water both keep the survey, but where the tide comes they never lie under it. Ground under the sea's level that
     * it does not reach, behind a dike or round a landlocked lake, keeps the survey too.
     *
     * @param masked how much of the survey here is its mask of the sea, 0 to 1, whose depth says nothing of the ground
     * @param out    {@code out[0]} takes how much of the ground's small relief to leave out, 0 to 1
     */
    double lift(int x, int z, double metres, int voxel, double masked, double[] out) {
        out[0] = 0;
        if (metres >= 14) return metres;
        double[] f = last.get().planes;
        boolean near = at(x, z, voxel, f);
        double d = WIDEST, lifted = metres, tide = 0;
        // Sand that lies bare at low water is no deeper than the tide's range, but its survey may be: off Sankt Peter-Ording
        // it has the bank's sand down to 11 metres under the sea. What the tide cannot reach is left out below, by the way to it.
        double shallow = Mth.clamp((metres + 16) / 4, 0, 1);
        if (near) {
            double mpb = earth.metresPerBlock(x + 0.5, z + 0.5);
            d = f[D] * mpb;
            tide = Mth.clamp((LOOK - f[TIDE]) / 40, 0, 1) * Math.max(Math.max(shallow, Math.min(1, 2 * masked)), Mth.clamp((60 - d) / 30, 0, 1));
            double low = Mth.clamp((22 - f[TALL]) / 10, 0, 1) * Mth.clamp((14 - metres) / 3, 0, 1);
            double flat = low * share(f[BARE]) * Mth.clamp((widest(mpb) - d) / 50, 0, 1) * Mth.clamp((9 - f[RISE]) / 3, 0, 1);
            double marsh = low * share(f[MARSH]) * Mth.clamp((4 - f[RISE]) / 2, 0, 1) * Mth.clamp((LOOK - f[D]) / 96, 0, 1);
            double reached = Mth.lerp(Mth.clamp(-metres, 0, 1), 1, tide);
            out[0] = flat * reached;
            lifted = Mth.lerp(Math.max(flat, marsh) * reached, metres, Mth.clamp(f[RISE], Math.min(flat >= marsh ? 1.5 : 1, d / 50), 0.3 + d / 12));
        }
        double least = Math.min(1, d / 50);
        if (lifted >= least) return lifted;
        int code = earth.cover(x, z, voxel);
        if (code != WorldCoverSource.BARE && !EarthGenerator.marshy(code)) return lifted;
        // The middle of a wide sandbank is no pit, though too far from water to be joined to it.
        if (tide < 1 && shallow > 0 && code == WorldCoverSource.BARE) tide = Math.max(tide, shallow * Mth.clamp((bank(x, z) - 0.01) / 0.03, 0, 1));
        return Mth.lerp(tide, lifted, least);
    }

    private static double share(double covered) { return Mth.clamp((covered - 0.3) / 0.3, 0, 1); }

    // The surface ---------------------------------------------------------------------------------

    private enum Kind { NONE, BEACH, DUNE, STONE }

    /** The surface of a dry column by the sea, or null where v1's rules for ground away from it apply. */
    @Nullable Surface surface(int x, int z, int y, int slope, int voxel) {
        // Ground still under the sea's level is out of its reach.
        if (y > EarthGenerator.SEA + EarthGenerator.BEACH_RISE || y < EarthGenerator.SEA) return null;
        double[] f = last.get().planes;
        double steep = slope / 2.4;
        Kind kind = at(x, z, voxel, f) ? kind(x, z, y, voxel, steep, f) : wide(x, z, y, voxel, steep) ? Kind.DUNE : Kind.NONE;
        return kind == Kind.NONE || kind == Kind.DUNE && earth.sandless(x, z) ? null : earth.shoreSurface(x, z, y, steep, kind == Kind.STONE, kind == Kind.DUNE);
    }

    private double wander(int x, int z) { return earth.shoreNoise(x / 97.0 + 7.7, z / 97.0 - 41.3); }
    private double fine(int x, int z) { return earth.shoreNoise(x / 11.0 - 3.1, z / 11.0 + 9.2); }

    /** Whether a column is sand of a flat too wide for {@link #at}: low, level, mapped bare, with much water round about. */
    private boolean wide(int x, int z, int y, int voxel, double steep) {
        return y <= EarthGenerator.SEA + 5 && earth.cover(x, z, voxel) == WorldCoverSource.BARE
                && (voxel < 12 ? earth.broadSteep(x, z) : steep) < 0.3
                && bank(x, z) + 0.01 * wander(x, z) + 0.005 * fine(x, z) + 0.005 * earth.shoreGrain(x, z) > 0.03 && !earth.inTown(x, z, voxel);
    }

    private Kind kind(int x, int z, int y, int voxel, double steep, double[] f) {
        double metres = earth.metresPerBlock(x + 0.5, z + 0.5), d = f[D] * metres;
        double wander = wander(x, z), fine = fine(x, z), grain = earth.shoreGrain(x, z) - 0.5;
        if (d + 25 * wander + 8 * fine + 6 * grain > widest(metres) - 35) return wide(x, z, y, voxel, steep) ? Kind.DUNE : Kind.NONE;
        boolean mapped = f[BARE] + 0.08 * wander + 0.06 * fine + 0.14 * grain > 0.5;
        if (!mapped && d > 14) return Kind.NONE;
        // The first dunes are mapped as sand too. The beach ends at their foot, and grass takes over up their face.
        if (d > 50 && Mth.clamp((f[RISE] - 4.4) / 1.6, 0, 1) * Mth.clamp((d - 50) / 30, 0, 1) > Mth.clamp(0.5 + 0.3 * wander + 0.25 * fine + 0.5 * grain, 0.1, 0.9)) return Kind.NONE;
        int code = earth.cover(x, z, voxel);
        double broad = voxel < 12 ? earth.broadSteep(x, z) : steep;
        boolean edge = y <= EarthGenerator.SEA + 2 && f[D] < 4;
        if (edge && (steep > 1 || broad > 0.6) && !EarthGenerator.marshy(code)) return Kind.STONE;
        // Quays, promenades and lots beside a beach stay what they are, and so does marsh.
        if (code == WorldCoverSource.BUILT_UP || EarthGenerator.marshy(code) || code == WorldCoverSource.BARE && earth.inTown(x, z, voxel)) return Kind.NONE;
        // The survey steps at the edge of its sea mask, where the lifted beach does not: either may be level.
        if (mapped) return Math.min(broad, steep) < 0.6 ? d < 6 ? Kind.BEACH : Kind.DUNE : Kind.NONE;
        // A beach narrower than a land cover pixel: wider on open, gentle coasts, none in marsh or by sheltered water.
        double width = 8 * Mth.clamp((open(x, z) - 0.12) / 0.25, 0, 1) * Mth.clamp((0.45 - broad) / 0.35, 0, 1) * Mth.clamp(1 - 2.5 * f[MARSH], 0, 1);
        // Under high ground the low edge is a rock platform or boulders, as below the Cliffs of Moher, unless a beach is mapped.
        double cliffs = Mth.clamp((f[TALL] - 12) / 10, 0, 1);
        if (cliffs > 0.5 && edge && width >= 1) return Kind.STONE;
        width *= 1 - cliffs;
        return y <= EarthGenerator.SEA + 4 && width >= 1 && d < width * (1 + 0.35 * wander) + 1.2 * fine ? Kind.BEACH : Kind.NONE;
    }

    /** The cover that stands in for a column's own: bare ground just behind the beach is the dunes' grass, not rock. */
    int behind(int code, int x, int z, int y, int voxel, double rain, double temperature) {
        if (code != WorldCoverSource.BARE || y > EarthGenerator.SEA + EarthGenerator.BEACH_RISE || rain < 300 || temperature < 0) return code;
        double[] f = last.get().planes;
        if (!at(x, z, voxel, f) || !(f[BARE] > 0) || !(f[RISE] > 3) || earth.sandless(x, z)) return code;
        // The grass thins out before the farthest a tile looks, or it would end on the tile's edge.
        double metres = earth.metresPerBlock(x + 0.5, z + 0.5), most = widest(metres);
        double left = (most - 20 - f[D] * metres) / Math.min(80, 0.4 * most);
        return left > Mth.clamp(0.5 + 0.3 * wander(x, z) + 0.25 * fine(x, z) + 0.5 * (earth.shoreGrain(x, z) - 0.5), 0.02, 0.98) ? WorldCoverSource.GRASSLAND : code;
    }

    // Grids ---------------------------------------------------------------------------------------

    /** Exact squared distances to the zeros of a square grid, by rows then columns (lower envelope of parabolas). */
    static void squaredDistances(double[] grid, int n) {
        double[] f = new double[n], z = new double[n + 1];
        int[] v = new int[n];
        for (int pass = 0; pass < 2; pass++) for (int line = 0; line < n; line++) {
            int from = pass == 0 ? line * n : line, step = pass == 0 ? 1 : n, k = 0;
            for (int q = 0; q < n; q++) f[q] = grid[from + q * step];
            v[0] = 0; z[0] = Double.NEGATIVE_INFINITY; z[1] = Double.POSITIVE_INFINITY;
            for (int q = 1; q < n; q++) {
                double s = crossing(f, q, v[k]);
                while (s <= z[k]) s = crossing(f, q, v[--k]);
                v[++k] = q; z[k] = s; z[k + 1] = Double.POSITIVE_INFINITY;
            }
            k = 0;
            for (int q = 0; q < n; q++) {
                while (z[k + 1] < q) k++;
                grid[from + q * step] = (double) (q - v[k]) * (q - v[k]) + f[v[k]];
            }
        }
    }

    private static double crossing(double[] f, int q, int p) { return ((f[q] + (double) q * q) - (f[p] + (double) p * p)) / (2.0 * q - 2.0 * p); }

    /** Gaussian blur of a square grid, whose outside counts as 0; none where it would spread less than a third of a point. */
    static void blur(float[] grid, int n, double sigma) {
        if (sigma < 0.34) return;
        int r = Math.min(n - 1, (int) Math.ceil(2.5 * sigma));
        float[] w = new float[r + 1], line = new float[n];
        float sum = 0;
        for (int i = 0; i <= r; i++) { w[i] = (float) Math.exp(-i * i / (2 * sigma * sigma)); sum += i == 0 ? w[i] : 2 * w[i]; }
        for (int pass = 0; pass < 2; pass++) for (int l = 0; l < n; l++) {
            int from = pass == 0 ? l * n : l, step = pass == 0 ? 1 : n;
            for (int q = 0; q < n; q++) line[q] = grid[from + q * step];
            for (int q = 0; q < n; q++) {
                float t = w[0] * line[q];
                for (int i = 1; i <= r; i++) t += w[i] * ((q >= i ? line[q - i] : 0) + (q + i < n ? line[q + i] : 0));
                grid[from + q * step] = t / sum;
            }
        }
    }

    interface Spread { double at(int i, int j); }

    /**
     * Gaussian blur of the middle of a square grid, whose width follows each point's place. It reaches as far as the
     * margin round the middle and no farther, so squares that share points blur them alike.
     */
    private static final class Blur {
        private final int n, margin, w;
        /** The spread at each row's points in the middle, one after the other. */
        private final double[] spread;

        Blur(int n, int margin, Spread at) {
            this.n = n; this.margin = margin; w = n - 2 * margin;
            spread = new double[n * w];
            // It turns on the row and the tile a point's column lies in, so only the last column can differ.
            for (int j = 0; j < n; j++) {
                java.util.Arrays.fill(spread, j * w, (j + 1) * w, at.at(margin, j));
                spread[j * w + w - 1] = at.at(margin + w - 1, j);
            }
        }

        float[] of(float[] grid, double times) {
            float[] half = new float[n * w], out = new float[w * w], weights = new float[margin + 1];
            double had = -1;
            int r = 0;
            for (int j = 0; j < n; j++) for (int i = 0; i < w; i++) {
                double sigma = times * spread[j * w + i];
                if (sigma != had) { r = weigh(weights, sigma); had = sigma; }
                int at = j * n + i + margin;
                float t = weights[0] * grid[at];
                for (int q = 1; q <= r; q++) t += weights[q] * (grid[at - q] + grid[at + q]);
                half[j * w + i] = t;
            }
            for (int j = 0; j < w; j++) for (int i = 0; i < w; i++) {
                int at = (j + margin) * w + i;
                double sigma = times * spread[at];
                if (sigma != had) { r = weigh(weights, sigma); had = sigma; }
                float t = weights[0] * half[at];
                for (int q = 1; q <= r; q++) t += weights[q] * (half[at - q * w] + half[at + q * w]);
                out[j * w + i] = t;
            }
            return out;
        }

        /** Weights that add up to one over both sides; none but the middle where it would spread less than a third of a point. */
        private int weigh(float[] weights, double sigma) {
            int r = sigma < 0.34 ? 0 : Math.min(margin, (int) Math.ceil(2.5 * sigma));
            double sum = 0;
            for (int q = 0; q <= r; q++) sum += (q == 0 ? 1 : 2) * Math.exp(-q * q / (2 * sigma * sigma));
            for (int q = 0; q <= r; q++) weights[q] = (float) (Math.exp(-q * q / (2 * sigma * sigma)) / sum);
            return r;
        }
    }
}
