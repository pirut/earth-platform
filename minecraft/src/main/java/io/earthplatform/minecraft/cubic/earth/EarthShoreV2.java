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
    }

    static boolean covers(int voxel) { return voxel <= WIDEST_VOXEL; }

    // The waterline -------------------------------------------------------------------------------

    /** Land cover pixels across a tile of the blurred water, and the blur in full pixels. */
    private static final int WET_TILE = 64, WET_ACROSS = WET_TILE + 2;
    private static final double WET_BLUR = 1.2;
    /** Coarsest overview whose pixels are smoothed; past it a pixel is far wider than a beach. */
    private static final int WET_OVERVIEW = 2;
    /** How far from half the water share lies along the waterline. */
    private static final double WANDER = 0.12;
    /** A tile all water or all land. */
    private static final float[] ONE_SIDE = new float[0];

    private record WetTile(long row, long column, int overview) {}
    private final RotatingCache<WetTile, float[]> wetTiles = new RotatingCache<>(1024);
    private final ConcurrentHashMap<WetTile, CompletableFuture<float[]>> wetInFlight = new ConcurrentHashMap<>();

    /**
     * Which land cover pixel a column reads: the wandering one v1 reads where that is on the right side of the coast,
     * else the middle of the nearest pixel that is, or null for v1's. The coast is where the pixels' water, blurred and
     * read through a quadratic B-spline, falls to about half, so it runs in curves rather than along pixels. About:
     * by a block or two to and fro, or a coast along a row of pixels would still run dead straight.
     *
     * @param warped the pixel v1 reads there
     */
    @Nullable double[] contour(WorldCoverSource cover, double x, double z, double lat, double lon, int overview, int warped) {
        if (overview > WET_OVERVIEW || !(Math.abs(lat) < 89.9)) return null;
        double per = (double) WorldCoverSource.PIXELS_PER_DEGREE / (1 << overview);
        double u = (lon + 180) * per, v = (90 - lat) * per;
        long cu = (long) Math.floor(u), cv = (long) Math.floor(v);
        float[] tile = wetTile(cover, new WetTile(cv >> 6, cu >> 6, overview));
        if (tile == ONE_SIDE) return null;
        double tu = u - cu - 0.5, tv = v - cv - 0.5, wet = 0;
        int at = (int) (cv & 63) * WET_ACROSS + (int) (cu & 63);
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) wet += spline(i, tu) * spline(j, tv) * tile[at + (j + 1) * WET_ACROSS + i + 1];
        if (wet < 0.5 - WANDER || wet >= 0.5 + WANDER ? water(warped) == wet >= 0.5 : false) return null;
        boolean sea = wet >= 0.5 + WANDER * Mth.clamp(0.8 * earth.shoreNoise(x / 37.0 + 5.3, z / 37.0 - 11.9) + 0.4 * earth.shoreNoise(x / 11.0 - 27.1, z / 11.0 + 3.7), -1, 1);
        if (water(warped) == sea) return null;
        double best = Double.POSITIVE_INFINITY;
        double[] found = null;
        for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++) {
            double far = (i - tu) * (i - tu) + (j - tv) * (j - tv);
            if (far >= best) continue;
            double la = 90 - (cv + j + 0.5) / per, lo = (cu + i + 0.5) / per - 180;
            if (water(cover.code(la, lo, overview)) == sea) { best = far; found = new double[] {la, lo}; }
        }
        return found;
    }

    private static double spline(int i, double t) { return i == 0 ? 0.75 - t * t : 0.5 * (0.5 + i * t) * (0.5 + i * t); }

    private static boolean water(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    private float[] wetTile(WorldCoverSource cover, WetTile key) {
        float[] known = wetTiles.get(key);
        if (known != null) return known;
        return RotatingCache.singleFlight(wetInFlight, key, () -> {
            float[] tile = wetTiles.get(key);
            if (tile == null) wetTiles.putIfAbsent(key, tile = computeWetTile(cover, key));
            return tile;
        });
    }

    /**
     * The blurred water share of a tile's pixels and one more all round. Islets, moles and channels too narrow to hold
     * a block of 3 by 3 pixels keep their own side, or the blur would wash them away; a lone pixel is noise, and goes.
     */
    private static float[] computeWetTile(WorldCoverSource cover, WetTile key) {
        final int r = 3, n = WET_ACROSS + 2 * r;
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

    private static float[] blurredWater(float[] raw, int n, int r, int wet, double sigma, boolean keepLone) {
        if (wet == 0 || wet == raw.length) return ONE_SIDE;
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
        return out;
    }

    // The field round the coast -------------------------------------------------------------------

    /** Points across a tile, and blocks it looks round itself: as far as a beach is told from other bare ground. */
    private static final int TILE = 64, LOOK = 352;
    /** The planes: blocks to the sea; shares of bare ground and of marsh; metres of the survey, blurred a little and widely. */
    static final int D = 0, BARE = 1, MARSH = 2, RISE = 3, TALL = 4, PLANES = 5;
    /** Metres from the water within which bare ground is beach. */
    static final double WIDEST = 250;
    private static final float[] NO_SHORE = new float[0];

    private record Tile(int x, int z, int voxel) {}
    private final RotatingCache<Tile, float[]> tiles = new RotatingCache<>(1024);
    private final ConcurrentHashMap<Tile, CompletableFuture<float[]>> tilesInFlight = new ConcurrentHashMap<>();

    /** Blocks between a voxel's points: fine enough for a beach up close, and few enough to stay cheap far off. */
    private static int spacing(int voxel) { return voxel <= 2 ? 4 : voxel <= 8 ? 2 * voxel : voxel; }

    /** The planes at a column; false away from the sea. Distances are to the water's edge, 0 to {@value #LOOK} blocks. */
    boolean at(int x, int z, int voxel, double[] out) {
        // Level 1 reads what cubes read, so they share tiles.
        int v = voxel <= 2 ? 1 : voxel, spacing = spacing(v);
        double gx = (x + 0.5) / spacing - 0.5, gz = (z + 0.5) / spacing - 0.5;
        int ix = Mth.floor(gx), iz = Mth.floor(gz);
        double tx = gx - ix, tz = gz - iz;
        Tile key = new Tile(Math.floorDiv(ix, TILE), Math.floorDiv(iz, TILE), v);
        float[] tile = tiles.get(key);
        if (tile == null) tile = RotatingCache.singleFlight(tilesInFlight, key, () -> {
            float[] made = tiles.get(key);
            if (made == null) tiles.putIfAbsent(key, made = compute(key));
            return made;
        });
        if (tile == NO_SHORE) return false;
        int w = TILE + 1;
        for (int p = 0; p < PLANES; p++) {
            int k = p * w * w + Math.floorMod(iz, TILE) * w + Math.floorMod(ix, TILE);
            out[p] = Mth.lerp(tz, Mth.lerp(tx, tile[k], tile[k + 1]), Mth.lerp(tx, tile[k + w], tile[k + w + 1]));
        }
        return true;
    }

    private float[] compute(Tile key) {
        int voxel = key.voxel, spacing = spacing(voxel), margin = (LOOK + spacing - 1) / spacing, n = TILE + 1 + 2 * margin;
        int ox = key.x * TILE - margin, oz = key.z * TILE - margin;
        if (earth.mapsNoWater((double) ox * spacing, (double) oz * spacing, (double) (ox + n) * spacing, (double) (oz + n) * spacing)) return NO_SHORE;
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
        double metres = earth.metresPerBlock((key.x + 0.5) * TILE * spacing, (key.z + 0.5) * TILE * spacing);
        double sigma = 11 / metres / spacing;
        float[] tall = rise.clone(), solid = dry.clone();
        blur(tall, n, 5 * sigma); blur(solid, n, 5 * sigma);
        blur(rise, n, 2 * sigma); blur(dry, n, 2 * sigma);
        blur(land, n, sigma); blur(bare, n, sigma); blur(marsh, n, sigma);
        int w = TILE + 1, plane = w * w;
        float[] tile = new float[PLANES * plane];
        for (int j = 0; j < w; j++) for (int i = 0; i < w; i++) {
            int at = (j + margin) * n + i + margin, k = j * w + i;
            // From the water's edge, about half way between its last point and the land's first.
            tile[D * plane + k] = (float) Mth.clamp((Math.sqrt(d[at]) - 0.5) * spacing, 0, LOOK);
            tile[BARE * plane + k] = bare[at] / Math.max(0.02F, land[at]);
            tile[MARSH * plane + k] = marsh[at] / Math.max(0.02F, land[at]);
            tile[RISE * plane + k] = dry[at] < 0.01F ? 0 : rise[at] / dry[at];
            tile[TALL * plane + k] = solid[at] < 0.01F ? 0 : tall[at] / solid[at];
        }
        return tile;
    }

    /** Metres from the water within which bare ground is beach here: no farther than a tile looks. */
    private static double widest(double metresPerBlock) { return Math.min(WIDEST, LOOK * metresPerBlock); }

    /** Blocks between the points the share of water round about is counted at, and the shares counted. */
    private static final int OPEN_STEP = 256;
    private final RotatingCache<Long, Float> openWater = new RotatingCache<>(1 << 12);

    /** The share of water round a point, about half on an open straight coast; the same for every voxel. */
    private double open(int x, int z) {
        double gx = (double) x / OPEN_STEP, gz = (double) z / OPEN_STEP;
        int ix = Mth.floor(gx), iz = Mth.floor(gz);
        return Mth.lerp2(gx - ix, gz - iz, openAt(ix, iz), openAt(ix + 1, iz), openAt(ix, iz + 1), openAt(ix + 1, iz + 1));
    }

    private float openAt(int ix, int iz) {
        long key = (long) ix << 32 | iz & 0xFFFFFFFFL;
        Float known = openWater.get(key);
        if (known == null) openWater.putIfAbsent(key, known = (float) earth.openWater((double) ix * OPEN_STEP, (double) iz * OPEN_STEP));
        return known;
    }

    // The ground ----------------------------------------------------------------------------------

    /**
     * A dry column's metres over the sea. Beach climbs from the water's edge by its distance to it, following the survey
     * blurred over its pixels, so the steps of the survey's sea mask are gone. Marsh does too, lower. Farther from the
     * water both keep the survey, but by the sea they never lie under it.
     *
     * @param out {@code out[0]} takes how much of the ground's small relief to leave out, 0 to 1
     */
    double lift(int x, int z, double metres, int voxel, double[] out) {
        out[0] = 0;
        if (metres >= 14) return metres;
        double[] f = new double[PLANES];
        boolean near = covers(voxel) && at(x, z, voxel, f);
        double mpb = earth.metresPerBlock(x + 0.5, z + 0.5), d = near ? f[D] * mpb : WIDEST, lifted = metres;
        if (near) {
            double low = Mth.clamp((22 - f[TALL]) / 10, 0, 1) * Mth.clamp((14 - metres) / 3, 0, 1);
            double flat = low * share(f[BARE]) * Mth.clamp((widest(mpb) - d) / 50, 0, 1) * Mth.clamp((9 - f[RISE]) / 3, 0, 1);
            double marsh = low * share(f[MARSH]) * Mth.clamp((4 - f[RISE]) / 2, 0, 1) * Mth.clamp((LOOK - f[D]) / 96, 0, 1);
            out[0] = flat;
            lifted = Mth.lerp(Math.max(flat, marsh), metres, Mth.clamp(f[RISE], Math.min(flat >= marsh ? 1.5 : 1, d / 50), 0.3 + d / 12));
        }
        double least = Math.min(1, d / 50);
        if (lifted >= least) return lifted;
        int code = earth.cover(x, z, voxel);
        if (code != WorldCoverSource.BARE && !EarthGenerator.marshy(code)) return lifted;
        // The middle of a wide sandbank is no pit, though too far from water to be joined to it; the shores of the
        // Caspian and of Death Valley's lakes, far under the sea, are.
        double bank = near ? Mth.clamp((LOOK - f[D]) / 96, 0, 1) : 0;
        if (bank < 1 && code == WorldCoverSource.BARE) bank = Math.max(bank, Mth.clamp((open(x, z) - 0.1) / 0.05, 0, 1));
        bank *= Mth.clamp((metres + 16) / 4, 0, 1);
        if (bank < 1 && metres < 0 && earth.joinsOpenSea(x, z)) bank = 1;
        return Mth.lerp(bank, lifted, least);
    }

    private static double share(double covered) { return Mth.clamp((covered - 0.3) / 0.3, 0, 1); }

    // The surface ---------------------------------------------------------------------------------

    private enum Kind { NONE, BEACH, DUNE, STONE }

    /** The surface of a dry column by the sea, or null where v1's rules for ground away from it apply. */
    @Nullable Surface surface(int x, int z, int y, int slope, int voxel) {
        if (y > EarthGenerator.SEA + EarthGenerator.BEACH_RISE) return null;
        double[] f = new double[PLANES];
        double steep = slope / 2.4;
        Kind kind = at(x, z, voxel, f) ? kind(x, z, y, voxel, steep, f) : wide(x, z, y, voxel, steep) ? Kind.DUNE : Kind.NONE;
        return kind == Kind.NONE || kind == Kind.DUNE && earth.sandless(x, z) ? null : earth.shoreSurface(x, z, y, steep, kind == Kind.STONE, kind == Kind.DUNE);
    }

    private double wander(int x, int z) { return earth.shoreNoise(x / 97.0 + 7.7, z / 97.0 - 41.3); }
    private double fine(int x, int z) { return earth.shoreNoise(x / 11.0 - 3.1, z / 11.0 + 9.2); }

    /** Whether a column is sand of a flat too wide for {@link #at}: low, level, mapped bare, with much water round about. */
    private boolean wide(int x, int z, int y, int voxel, double steep) {
        return y >= EarthGenerator.SEA && y <= EarthGenerator.SEA + 5 && earth.cover(x, z, voxel) == WorldCoverSource.BARE
                && (voxel < 12 ? earth.broadSteep(x, z) : steep) < 0.3
                && open(x, z) + 0.05 * wander(x, z) + 0.02 * fine(x, z) + 0.02 * earth.shoreGrain(x, z) > 0.12;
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
        // The survey steps at the edge of its sea mask, where the lifted beach does not: either may be level.
        if (mapped) return Math.min(broad, steep) < 0.6 ? d < 6 ? Kind.BEACH : Kind.DUNE : Kind.NONE;
        // A beach narrower than a land cover pixel: wider on open, gentle coasts, none in marsh, on quays or by sheltered water.
        if (code == WorldCoverSource.BUILT_UP || EarthGenerator.marshy(code)) return Kind.NONE;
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
        double[] f = new double[PLANES];
        return at(x, z, voxel, f) && f[BARE] > 0 && f[RISE] > 3 && f[D] * earth.metresPerBlock(x + 0.5, z + 0.5) < WIDEST ? WorldCoverSource.GRASSLAND : code;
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
}
