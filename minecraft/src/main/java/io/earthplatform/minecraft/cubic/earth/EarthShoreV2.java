package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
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
 *     is too coarse for one, but not along a town's quays ({@link #surface}).
 * </ul>
 * Each answer depends on the world position and the voxel's width alone, on any grid. Quick stand-ins, and voxels wider
 * than {@value #WIDEST_VOXEL} blocks, keep v1's rules.
 */
final class EarthShoreV2 {
    /** Widest voxels that show a beach. */
    static final int WIDEST_VOXEL = 64;

    private final EarthGenerator earth;
    /** Where the tide comes. Without land cover no column is beach or marsh, and none asks. */
    private volatile Tide tide;
    /** @param asOf {@link EarthGenerator#floorArrivals} when it was made */
    private record Tide(int asOf, EarthTide sea) {}

    EarthShoreV2(EarthGenerator earth) {
        this.earth = earth;
        tide = new Tide(0, new EarthTide(earth, earth.landCover()));
    }

    void shed() {
        wetTiles.shed();
        tiles.shed();
        openWater.shed();
        seaward.shed();
        wideWater.shed();
        tide.sea.shed();
    }

    /** What a thread read last, and the arrays it reads into: neighbouring columns mostly ask for the same tiles. */
    private static final class Last {
        long wetRow, wetColumn;
        int wetOverview = -1, wetAsOf;
        Wet wetTile;
        final double[] pixel = new double[2];
        int tileX, tileZ, tileVoxel, tileAsOf;
        EarthGenerator.Shared<short[]> tile;
        int openX, openZ, openAsOf;
        EarthGenerator.Shared<Float>[] open;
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

    /** @param asOf {@link EarthGenerator#floorArrivals} when it was asked for, as in the other keys here: what a refused file left out is never found again once it has come */
    private record WetTile(long row, long column, int overview, int asOf) {}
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
        int asOf = earth.floorArrivals();
        if (last.wetOverview == overview && last.wetRow == row && last.wetColumn == column && last.wetAsOf == asOf) return last.wetTile;
        Wet tile = wetTile(cover, new WetTile(row, column, overview, asOf));
        last.wetAsOf = asOf; last.wetRow = row; last.wetColumn = column; last.wetOverview = overview; last.wetTile = tile;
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
    /** The planes: blocks to the sea; shares of bare ground and of marsh; metres of the survey, blurred a little and widely. */
    static final int D = 0, BARE = 1, MARSH = 2, RISE = 3, TALL = 4, PLANES = 5;
    /** What a plane's shorts are multiples of. */
    private static final double[] UNIT = {1 / 64.0, 1 / 16384.0, 1 / 16384.0, 1 / 64.0, 1 / 64.0};
    /** Metres from the water within which bare ground is beach. */
    static final double WIDEST = 250;
    /** Metres from the water within which bare ground among buildings is beach. */
    private static final double TOWN_BEACH = 130;
    private static final short[] NO_SHORE = new short[0];

    private record Tile(int x, int z, int voxel, int asOf) {}
    /** At most 26 MB: 50 KB a tile by the sea, nothing elsewhere. */
    private final RotatingCache<Tile, EarthGenerator.Shared<short[]>> tiles = new RotatingCache<>(512);
    private final ConcurrentHashMap<Tile, CompletableFuture<EarthGenerator.Shared<short[]>>> tilesInFlight = new ConcurrentHashMap<>();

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
        int asOf = earth.floorArrivals();
        if (last.tileX != kx || last.tileZ != kz || last.tileVoxel != v || last.tileAsOf != asOf || !earth.usable(last.tile)) {
            last.tile = earth.shared(tiles, tilesInFlight, new Tile(kx, kz, v, asOf), () -> compute(kx, kz, v));
            last.tileAsOf = asOf;
            last.tileX = kx; last.tileZ = kz; last.tileVoxel = v;
        }
        short[] tile = last.tile.value();
        if (tile == NO_SHORE) return false;
        int w = TILE + 1, at = Math.floorMod(iz, TILE) * w + Math.floorMod(ix, TILE);
        for (int p = 0; p < PLANES; p++) {
            int k = p * w * w + at;
            out[p] = UNIT[p] * Mth.lerp(tz, Mth.lerp(tx, tile[k], tile[k + 1]), Mth.lerp(tx, tile[k + w], tile[k + w + 1]));
        }
        return true;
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
        boolean any = false;
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int k = j * n + i;
            double px = (ox + i + 0.5) * spacing, pz = (oz + j + 0.5) * spacing;
            if (earth.sea(dem, px, pz, voxel, sample, false)) { any = true; continue; }
            d[k] = 1e12;
            int code = earth.cover(px, pz, voxel);
            if (water(code)) continue;
            land[k] = 1;
            if (code == WorldCoverSource.BARE) bare[k] = 1;
            if (EarthGenerator.marshy(code)) marsh[k] = 1;
            double metres = dem.metres(px, pz);
            if (metres > 0) { rise[k] = (float) metres; dry[k] = 1; }
        }
        if (!any) return NO_SHORE;
        squaredDistances(d, n);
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
        }
        return tile;
    }

    private static void put(short[] tile, int plane, int k, double value) {
        tile[plane * (TILE + 1) * (TILE + 1) + k] = (short) Math.min(Short.MAX_VALUE, Math.round(value / UNIT[plane]));
    }

    /** Metres from the water within which bare ground is beach here: no farther than a tile looks. */
    private static double widest(double metresPerBlock) { return Math.min(WIDEST, LOOK * metresPerBlock); }

    // Wide water and wide sand ----------------------------------------------------------------------

    /** Blocks between the points the share of water round about is counted at. */
    private static final int OPEN_STEP = 256;
    private final RotatingCache<Long, EarthGenerator.Shared<Float>> openWater = new RotatingCache<>(1 << 12);
    private final ConcurrentHashMap<Long, CompletableFuture<EarthGenerator.Shared<Float>>> openWaterInFlight = new ConcurrentHashMap<>();

    private static long cell(int ix, int iz) { return (long) ix << 32 | iz & 0xFFFFFFFFL; }

    /** The share of water round a point, about half on an open straight coast; the same for every voxel. */
    private double open(int x, int z) {
        double gx = (double) x / OPEN_STEP, gz = (double) z / OPEN_STEP;
        int ix = Mth.floor(gx), iz = Mth.floor(gz);
        Last last = this.last.get();
        EarthGenerator.Shared<Float>[] c = last.open;
        int asOf = earth.floorArrivals();
        if (c == null || last.openX != ix || last.openZ != iz || last.openAsOf != asOf || !earth.usable(c[0]) || !earth.usable(c[1]) || !earth.usable(c[2]) || !earth.usable(c[3])) {
            c = openRound(ix, iz);
            last.openAsOf = asOf; last.openX = ix; last.openZ = iz; last.open = c;
        }
        return Mth.lerp2(gx - ix, gz - iz, c[0].value(), c[1].value(), c[2].value(), c[3].value());
    }

    @SuppressWarnings("unchecked")
    private EarthGenerator.Shared<Float>[] openRound(int ix, int iz) { return new EarthGenerator.Shared[] {openAt(ix, iz), openAt(ix + 1, iz), openAt(ix, iz + 1), openAt(ix + 1, iz + 1)}; }

    private EarthGenerator.Shared<Float> openAt(int ix, int iz) {
        return earth.shared(openWater, openWaterInFlight, cell(ix, iz) ^ earth.arrivalMark(), () -> (float) earth.openWater((double) ix * OPEN_STEP, (double) iz * OPEN_STEP));
    }

    /** Blocks across the cells the way out to sea is looked for from, and how far out it is followed. */
    private static final int SEAWARD_CELL = 16, SEAWARD = 2048;
    private final RotatingCache<Long, EarthGenerator.Shared<Integer>> seaward = new RotatingCache<>(1 << 12);
    private final ConcurrentHashMap<Long, CompletableFuture<EarthGenerator.Shared<Integer>>> seawardInFlight = new ConcurrentHashMap<>();
    private final RotatingCache<Long, EarthGenerator.Shared<Boolean>> wideWater = new RotatingCache<>(1 << 12);
    private final ConcurrentHashMap<Long, CompletableFuture<EarthGenerator.Shared<Boolean>>> wideWaterInFlight = new ConcurrentHashMap<>();

    /** How many of sixteen ways from about here lead over water alone far out to sea: what tells a beach from a quay. The same for every voxel. */
    private int seaward(int x, int z) {
        int ix = Math.floorDiv(x, SEAWARD_CELL), iz = Math.floorDiv(z, SEAWARD_CELL);
        return earth.shared(seaward, seawardInFlight, cell(ix, iz) ^ earth.arrivalMark(), () -> earth.seaward((ix + 0.5) * SEAWARD_CELL, (iz + 0.5) * SEAWARD_CELL, SEAWARD)).value();
    }

    /** {@link EarthGenerator#wideWater} about here, the same for every voxel. */
    private boolean wideWater(int x, int z) {
        int ix = Math.floorDiv(x, SEAWARD_CELL), iz = Math.floorDiv(z, SEAWARD_CELL);
        return earth.shared(wideWater, wideWaterInFlight, cell(ix, iz) ^ earth.arrivalMark(), () -> earth.wideWater((ix + 0.5) * SEAWARD_CELL, (iz + 0.5) * SEAWARD_CELL)).value();
    }

    EarthTide tide() {
        int asOf = earth.floorArrivals();
        Tide now = tide;
        if (now.asOf < asOf) tide = now = new Tide(asOf, new EarthTide(earth, earth.landCover()));
        return now.sea;
    }

    /** Whether the tide comes to a column, over low sand, marsh and water alone, 0 to 1 ({@link EarthTide#at}). */
    private double tide(int x, int z) {
        GeoPoint point = earth.grid().tryGeographic(x + 0.5, z + 0.5);
        return point == null ? 0 : tide().at(point.latitude(), point.longitude());
    }

    // The ground ----------------------------------------------------------------------------------

    /**
     * A dry column's metres over the sea. Beach climbs from the water's edge by its distance to it, following the survey
     * blurred over its pixels, so the steps of the survey's sea mask are gone. Marsh does too, lower. Farther from the
     * water both keep the survey, but where the tide comes ({@link EarthTide}) they never lie under it. Ground under the
     * sea's level that it does not reach, behind a dike or round a landlocked lake, keeps the survey too.
     *
     * @param masked how much of the survey here is its mask of the sea, 0 to 1, whose depth says nothing of the ground
     * @param out    {@code out[0]} takes how much of the ground's small relief to leave out, 0 to 1
     */
    double lift(int x, int z, double metres, int voxel, double masked, double[] out) {
        out[0] = 0;
        if (metres >= 14) return metres;
        double[] f = last.get().planes;
        // Sand that lies bare at low water is no deeper than the tide's range, but its survey may be: off Sankt Peter-Ording
        // it has the bank's sand down to 11 metres under the sea.
        double d = WIDEST, lifted = metres, shallow = Mth.clamp((metres + 16) / 4, 0, 1), marshes = 0, tide = -1;
        if (at(x, z, voxel, f)) {
            double mpb = earth.metresPerBlock(x + 0.5, z + 0.5), left = LOOK - f[D];
            d = f[D] * mpb;
            shallow = Math.max(shallow, Math.max(Math.min(1, 2 * masked) * Mth.clamp(left / 40, 0, 1), Mth.clamp((60 - d) / 30, 0, 1)));
            marshes = Mth.clamp(left / 96, 0, 1);
            double low = Mth.clamp((22 - f[TALL]) / 10, 0, 1) * Mth.clamp((14 - metres) / 3, 0, 1);
            double flat = low * share(f[BARE]) * Mth.clamp((widest(mpb) - d) / 50, 0, 1) * Mth.clamp((9 - f[RISE]) / 3, 0, 1);
            double marsh = low * share(f[MARSH]) * Mth.clamp((4 - f[RISE]) / 2, 0, 1) * marshes;
            if (Math.max(flat, marsh) > 0) {
                if (metres < 0) tide = shallow == 0 ? 0 : shallow * tide(x, z);
                double reached = metres < 0 ? Mth.lerp(Math.min(-metres, 1), 1, tide) : 1;
                out[0] = flat * reached;
                lifted = Mth.lerp(Math.max(flat, marsh) * reached, metres, Mth.clamp(f[RISE], Math.min(flat >= marsh ? 1.5 : 1, d / 50), 0.3 + d / 12));
            }
        }
        // Ground a metre over the sea or higher never asks for the tide.
        double least = Math.min(1, d / 50);
        if (lifted >= least || shallow == 0) return lifted;
        int code = earth.cover(x, z, voxel);
        double kept = code == WorldCoverSource.BARE ? 1 : EarthGenerator.marshy(code) ? marshes : 0;
        if (kept == 0) return lifted;
        return Mth.lerp(kept * (tide >= 0 ? tide : shallow * tide(x, z)), lifted, least);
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
        return kind == Kind.NONE || kind == Kind.DUNE && earth.sandless(x, z) || kind == Kind.BEACH && earth.blackShore(x, z, y) ? null : earth.shoreSurface(x, z, y, steep, kind == Kind.STONE, kind == Kind.DUNE);
    }

    private double wander(int x, int z) { return earth.shoreNoise(x / 97.0 + 7.7, z / 97.0 - 41.3); }
    private double fine(int x, int z) { return earth.shoreNoise(x / 11.0 - 3.1, z / 11.0 + 9.2); }

    /** Whether a column is sand of a flat too wide for {@link #at}: low, level, mapped bare, and the tide comes there. */
    private boolean wide(int x, int z, int y, int voxel, double steep) {
        return y <= EarthGenerator.SEA + 5 && earth.cover(x, z, voxel) == WorldCoverSource.BARE
                && (voxel < 12 ? earth.broadSteep(x, z) : steep) < 0.3
                && !earth.inTown(x, z, voxel) && tide(x, z) + 0.3 * wander(x, z) + 0.15 * fine(x, z) + 0.2 * (earth.shoreGrain(x, z) - 0.5) > 0.5;
    }

    /** Whether a column so many metres from the sea is past the coast's own beaches, by an edge that wanders. */
    private static boolean beyond(double d, double wander, double fine, double grain, double metresPerBlock) {
        return d + 25 * wander + 8 * fine + 6 * grain > widest(metresPerBlock) - 37;
    }

    private Kind kind(int x, int z, int y, int voxel, double steep, double[] f) {
        double metres = earth.metresPerBlock(x + 0.5, z + 0.5), d = f[D] * metres;
        double wander = wander(x, z), fine = fine(x, z), grain = earth.shoreGrain(x, z) - 0.5;
        if (beyond(d, wander, fine, grain, metres)) return wide(x, z, y, voxel, steep) ? Kind.DUNE : Kind.NONE;
        boolean mapped = f[BARE] + 0.08 * wander + 0.06 * fine + 0.14 * grain > 0.5;
        if (!mapped && d > 14) return Kind.NONE;
        // The first dunes are mapped as sand too. The beach ends at their foot, and grass takes over up their face,
        // but a town's beach runs on to the promenade, as at Copacabana.
        if (d > 50 && Mth.clamp((f[RISE] - 4.4) / 1.6, 0, 1) * Mth.clamp((d - 50) / 30, 0, 1) > Mth.clamp(0.5 + 0.3 * wander + 0.25 * fine + 0.5 * grain, 0.1, 0.9)
                && !(promenade(x, z, voxel, metres) && seaward(x, z) >= 3)) return Kind.NONE;
        int code = earth.cover(x, z, voxel);
        double broad = voxel < 12 ? earth.broadSteep(x, z) : steep;
        boolean edge = y <= EarthGenerator.SEA + 2 && f[D] < 4;
        if (edge && (steep > 1 || broad > 0.6) && !EarthGenerator.marshy(code)) return Kind.STONE;
        if (EarthGenerator.marshy(code)) return Kind.NONE;
        // Quays, promenades and lots stay what they are, but for a town's own beach, as at Waikiki: bare ground that runs down to the open sea.
        boolean built = code == WorldCoverSource.BUILT_UP;
        if (built ? d > 14 || y > EarthGenerator.SEA + 4 || !townBeach(x, z, voxel, metres) : code == WorldCoverSource.BARE && earth.inTown(x, z, voxel)
                && !(mapped && d < TOWN_BEACH + 8 * wander && seaward(x, z) >= 3 && (d < 8 || runsToTheWater(x, z, voxel, f[D])))) return Kind.NONE;
        // The survey steps at the edge of its sea mask, where the lifted beach does not: either may be level.
        if (mapped && !built) return Math.min(broad, steep) < 0.6 ? d < 6 ? Kind.BEACH : Kind.DUNE : Kind.NONE;
        // A beach narrower than a land cover pixel: wider on open, gentle coasts, none in marsh or by sheltered water.
        double width = 8 * Mth.clamp((open(x, z) - 0.12) / 0.25, 0, 1) * Mth.clamp((0.45 - broad) / 0.35, 0, 1) * Mth.clamp(1 - 2.5 * f[MARSH], 0, 1);
        // Under high ground the low edge is a rock platform or boulders, as below the Cliffs of Moher, unless a beach is mapped.
        double cliffs = Mth.clamp((f[TALL] - 12) / 10, 0, 1);
        if (cliffs > 0.5 && edge && width >= 1) return Kind.STONE;
        width *= 1 - cliffs;
        return y <= EarthGenerator.SEA + 4 && width >= 1 && d < width * (1 + 0.35 * wander) + 1.2 * fine && !quayside(x, z, voxel) ? Kind.BEACH : Kind.NONE;
    }

    /** Blocks from a lake within which bare ground is its beach. */
    private static final int LAKE_BEACH = 140;

    /**
     * Whether bare ground away from the sea is a wide lake's beach: it runs down to the water, lies no more than a beach's rise
     * over it, and the water is about 2000 blocks wide. By its width a river has beaches too, from about there on: the Amazon and
     * the lower Yangtze do have banks of sand. Narrower rivers, ponds and pits have none, and neither has a lot in a town.
     */
    boolean lakeBeach(int x, int z, int y, int voxel) {
        if (earth.cover(x, z, voxel) != WorldCoverSource.BARE || earth.inTown(x, z, voxel)) return false;
        double fine = fine(x, z), grain = earth.shoreGrain(x, z) - 0.5, off = 14 * fine + 8 * grain;
        if (!wideWater(Mth.floor(x + off), Mth.floor(z - off)) || !runsToALake(x, z, y, voxel, LAKE_BEACH + 16 * fine + 8 * grain)) return false;
        // By the sea the coast's own rules have said what is beach, as far as they go. Asked last, as it reads a whole tile of the coast.
        double[] f = last.get().planes;
        if (!at(x, z, voxel, f)) return true;
        double metres = earth.metresPerBlock(x + 0.5, z + 0.5);
        return beyond(f[D] * metres, wander(x, z), fine, grain, metres);
    }

    /** Whether bare ground alone leads from a column to a wide lake's own water near by that it lies no more than a beach's rise over. */
    private boolean runsToALake(int x, int z, int y, int voxel, double most) {
        int step = Math.max(8, voxel), asOf = earth.mapsAsOf();
        double[] sample = new double[3];
        for (int k = 0; k < 16; k++) {
            double dx = Math.cos(Math.PI * k / 8), dz = Math.sin(Math.PI * k / 8);
            for (int r = step; r < most + step; r += step) {
                int px = Mth.floor(x + dx * r), pz = Mth.floor(z + dz * r), code = earth.cover(px, pz, voxel);
                if (code == WorldCoverSource.BARE) continue;
                if (code == WorldCoverSource.NO_DATA) earth.lacksCoverAt(px, pz, voxel, asOf);
                if (code == WorldCoverSource.WATER && y <= EarthGenerator.BEACH_RISE + lakeLevel(x, z, dx, dz, r, voxel, asOf)
                        && !earth.sea(earth.shoreElevation(voxel), px + 0.5, pz + 0.5, voxel, sample, false) && earth.inWideWater(px, pz, voxel, asOf)) return true;
                break;
            }
        }
        return false;
    }

    /**
     * The surface of the water at a place as the world has it, which over a valley that a reservoir drowned is far above the survey's, or of
     * the same water a little farther out if lower: by the shore the survey still has some of the bank in it. Far under everything where it is
     * land. What lies farther out past land is other water, as the river below a dam.
     *
     * @param r blocks from the column at {@code x}, {@code z} to the water, along {@code dx}, {@code dz}
     */
    private int lakeLevel(int x, int z, double dx, double dz, int r, int voxel, int asOf) {
        int level = Integer.numberOfTrailingZeros(voxel), surface = earth.waterLevelAt(level, Mth.floor(x + dx * r), Mth.floor(z + dz * r));
        if (surface == SurfaceGenerator.DRY) return -EarthGenerator.BEACH_RISE - 4096;
        int px = 0, pz = 0;
        for (int step = Math.max(8, voxel), q = step; q <= 64; q += step) {
            int code = earth.cover(px = Mth.floor(x + dx * (r + q)), pz = Mth.floor(z + dz * (r + q)), voxel);
            if (code == WorldCoverSource.NO_DATA) earth.lacksCoverAt(px, pz, voxel, asOf);
            if (code != WorldCoverSource.WATER) return surface;
        }
        int out = earth.waterLevelAt(level, px, pz);
        return out == SurfaceGenerator.DRY ? surface : Math.min(surface, out);
    }

    /** Whether a town stands close behind a beach, where dunes would be. */
    private boolean promenade(int x, int z, int voxel, double metres) {
        int built = 0;
        for (int k = 0; k < 16; k++) {
            double angle = Math.PI * k / 8, reach = ((k & 1) == 0 ? 60 : 110) / metres;
            if (earth.cover(Mth.floor(x + Math.cos(angle) * reach), Mth.floor(z + Math.sin(angle) * reach), voxel) == WorldCoverSource.BUILT_UP && ++built == 4) return true;
        }
        return false;
    }

    /** Whether built-up ground at the water's edge is the narrow end of a town's beach: bare ground close by, and the open sea before it. */
    private boolean townBeach(int x, int z, int voxel, double metres) {
        int bare = 0;
        for (int k = 0; k < 32 && bare < 2; k++) {
            double angle = Math.PI * k / 8, reach = (k < 16 ? 32 : 64) / metres;
            if (earth.cover(Mth.floor(x + Math.cos(angle) * reach), Mth.floor(z + Math.sin(angle) * reach), voxel) == WorldCoverSource.BARE) bare++;
        }
        return bare == 2 && seaward(x, z) >= 5;
    }

    /** Whether nothing but bare ground lies between a column and water about as near as the nearest: a beach, not a lot behind houses. */
    private boolean runsToTheWater(int x, int z, int voxel, double blocks) {
        double reach = 1.15 * blocks + 8;
        next: for (int k = 0; k < 16; k++) {
            double dx = Math.cos(Math.PI * k / 8), dz = Math.sin(Math.PI * k / 8);
            if (!water(earth.cover(Mth.floor(x + dx * reach), Mth.floor(z + dz * reach), voxel))) continue;
            for (int q = 1; q < 4; q++) {
                int code = earth.cover(Mth.floor(x + dx * reach * q / 4), Mth.floor(z + dz * reach * q / 4), voxel);
                if (code != WorldCoverSource.BARE && !water(code)) continue next;
            }
            return true;
        }
        return false;
    }

    /** Whether a town stands by a column, and no bare ground: its shore is a quay or an embankment rather than a beach's narrow end. */
    private boolean quayside(int x, int z, int voxel) {
        int built = 0;
        for (int k = 0; k < 16; k++) {
            double angle = Math.PI * k / 8, reach = (k & 1) == 0 ? 40 : 96;
            int code = earth.cover(Mth.floor(x + Math.cos(angle) * reach), Mth.floor(z + Math.sin(angle) * reach), voxel);
            if (code == WorldCoverSource.BARE) return false;
            if (code == WorldCoverSource.BUILT_UP) built++;
        }
        return built >= 3;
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
