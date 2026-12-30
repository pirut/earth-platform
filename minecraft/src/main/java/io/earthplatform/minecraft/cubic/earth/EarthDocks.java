package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.util.Mth;

/**
 * How far a town's water lies from the sea, by water, in worlds pinned to {@code earth.shore=v2}.
 *
 * <p>The sea is told on samples 64 blocks apart, and docks and canals narrower than that were the sea's only near one of
 * them. Past that they took the height the elevation tiles read there, between ships and sheds, and stood up to four
 * blocks over the harbour they open on, behind steps as straight as the samples' cells. Here the way from the sea is followed over points {@value #STEP}
 * blocks apart, in the land cover's water and the river map's, and {@link #slack} says how far from the sea's level water may stand there:
 * not at all for {@value #LEVEL} blocks, then a block more for each {@value #RAMP}, so a canal that runs on inland
 * climbs to its own level a block at a time.
 *
 * <p>Only towns have docks. A way starts from the sea in a town, and ground outside one makes it {@value #WILD} times as
 * long, so natural coasts keep their creeks. The answer at a place depends on the maps alone.
 */
final class EarthDocks {
    /** What is needed of the world: the cover's code at a block, rivers being water, whether one of the sea's
     * samples is the sea, and whether water at a block is the sea's for lying near one. */
    interface World {
        int cover(int x, int z);
        boolean sea(int sx, int sz);
        boolean beside(int x, int z);
    }

    static World of(EarthGenerator earth) {
        return new World() {
            @Override public int cover(int x, int z) { return earth.cover(x, z, 1); }
            @Override public boolean sea(int sx, int sz) { return earth.seaSample(sx, sz); }
            @Override public boolean beside(int x, int z) { return earth.besideSea(x, z); }
        };
    }

    /** Blocks between points, points across a tile, and blocks between the sea's samples. */
    static final int STEP = 8, TILE = 128, SAMPLE = 64;
    /** Blocks by water at the sea's own level, and the blocks past them for each block of height. */
    static final int LEVEL = 640, RAMP = 32;
    /** Farthest a way is followed, in steps: as far as a tile's neighbours reach. */
    private static final int REACH = TILE;
    /** Most blocks from the sea's level that {@link #slack} ever speaks of. */
    static final int MOST = (REACH * STEP - LEVEL) / RAMP;
    private static final int WILD = 3;
    /** Points each way in which a town is looked for: half of the land built up, with some land at all. */
    private static final int TOWN = 24, TOWN_ACROSS = 2 * TOWN + 1, TOWN_LAND = TOWN_ACROSS * TOWN_ACROSS / 16;
    /** Points kept round a tile, so a column at its edge finds the points beside it. */
    private static final int EDGE = 2, KEPT = TILE + 2 * EDGE;
    private static final byte FAR = Byte.MIN_VALUE;
    private static final byte[] NONE = new byte[0];

    private final World world;
    /** By tile, the steps from the sea at each point, {@link #FAR} on land and beyond reach. */
    private final HydroCache<byte[]> tiles = new HydroCache<>(256);
    private final ConcurrentHashMap<Long, CompletableFuture<byte[]>> inFlight = new ConcurrentHashMap<>();

    EarthDocks(World world) { this.world = world; }

    void shed() { tiles.shed(); }

    /** The most blocks a column's water may stand from the sea's level; {@link Integer#MAX_VALUE} where no dock is near. */
    int slack(int x, int z) {
        int px = Math.floorDiv(x, STEP), pz = Math.floorDiv(z, STEP), tx = Math.floorDiv(px, TILE), tz = Math.floorDiv(pz, TILE);
        byte[] steps = tile(tx, tz);
        if (steps == NONE) return Integer.MAX_VALUE;
        double nearest = Double.POSITIVE_INFINITY;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            byte far = steps[(pz + j - tz * TILE + EDGE) * KEPT + px + i - tx * TILE + EDGE];
            if (far != FAR) nearest = Math.min(nearest, far * STEP + Math.hypot((px + i + 0.5) * STEP - x - 0.5, (pz + j + 0.5) * STEP - z - 0.5));
        }
        return nearest == Double.POSITIVE_INFINITY ? Integer.MAX_VALUE : Math.max(0, Mth.ceil((nearest - LEVEL) / RAMP));
    }

    private byte[] tile(int tx, int tz) {
        long key = HashCommon.mix((long) tx << 32 | tz & 0xFFFFFFFFL);
        byte[] known = tiles.get(key);
        return known != null ? known : EarthGenerator.singleFlight(inFlight, key, () -> {
            byte[] again = tiles.get(key);
            if (again != null) return again;
            byte[] made = read(tx, tz);
            tiles.put(key, made);
            return made;
        });
    }

    private byte[] read(int tx, int tz) {
        // Points round the tile that a way of full length can come from.
        int margin = REACH + EDGE, span = TILE + 2 * margin, x0 = tx * TILE - margin, z0 = tz * TILE - margin, every = SAMPLE / STEP;
        boolean any = false;
        int out = EarthGenerator.TIDAL_REACH / STEP + every;
        for (int sz = Math.floorDiv(z0 - out, every); sz * every < z0 + span + out && !any; sz++)
            for (int sx = Math.floorDiv(x0 - out, every); sx * every < x0 + span + out && !any; sx++) any = world.sea(sx, sz);
        if (!any) return NONE;
        int wide = span + 2 * TOWN;
        // Land and built-up land north and west of each point, to count any box of them at once.
        int[] land = new int[(wide + 1) * (wide + 1)], built = new int[land.length];
        boolean[] water = new boolean[span * span];
        for (int j = 0; j < wide; j++) for (int i = 0; i < wide; i++) {
            int code = world.cover((x0 - TOWN + i) * STEP + STEP / 2, (z0 - TOWN + j) * STEP + STEP / 2), k = (j + 1) * (wide + 1) + i + 1;
            boolean wet = code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA;
            land[k] = land[k - 1] + land[k - wide - 1] - land[k - wide - 2] + (wet ? 0 : 1);
            built[k] = built[k - 1] + built[k - wide - 1] - built[k - wide - 2] + (code == WorldCoverSource.BUILT_UP ? 1 : 0);
            int a = i - TOWN, b = j - TOWN;
            if (wet && a >= 0 && b >= 0 && a < span && b < span) water[b * span + a] = true;
        }
        byte[] far = new byte[span * span];
        Arrays.fill(far, FAR);
        IntArrayList[] at = new IntArrayList[REACH];
        for (int d = 0; d < REACH; d++) at[d] = new IntArrayList();
        for (int k = 0; k < water.length; k++) if (water[k]) {
            int i = k % span, j = k / span;
            if (town(land, built, wide, i, j) && world.beside((x0 + i) * STEP + STEP / 2, (z0 + j) * STEP + STEP / 2)) at[0].add(k);
        }
        if (at[0].isEmpty()) return NONE;
        for (int d = 0; d < REACH; d++) for (int q = 0; q < at[d].size(); q++) {
            int k = at[d].getInt(q);
            if (far[k] != FAR) continue;
            far[k] = (byte) d;
            int i = k % span, j = k / span, on = d + (town(land, built, wide, i, j) ? 1 : WILD);
            if (on >= REACH) continue;
            for (int n = 0; n < 4; n++) {
                int a = i + (n == 0 ? 1 : n == 1 ? -1 : 0), b = j + (n == 2 ? 1 : n == 3 ? -1 : 0);
                if (a >= 0 && b >= 0 && a < span && b < span && water[b * span + a] && far[b * span + a] == FAR) at[on].add(b * span + a);
            }
        }
        byte[] kept = new byte[KEPT * KEPT];
        any = false;
        for (int j = 0; j < KEPT; j++) for (int i = 0; i < KEPT; i++)
            any |= (kept[j * KEPT + i] = far[(j + margin - EDGE) * span + i + margin - EDGE]) != FAR;
        return any ? kept : NONE;
    }

    private static boolean town(int[] land, int[] built, int wide, int i, int j) {
        int ground = box(land, wide, i, j);
        return ground >= TOWN_LAND && 2 * box(built, wide, i, j) >= ground;
    }

    private static int box(int[] sums, int wide, int i, int j) {
        int row = wide + 1, top = j * row, bottom = (j + TOWN_ACROSS) * row;
        return sums[bottom + i + TOWN_ACROSS] - sums[bottom + i] - sums[top + i + TOWN_ACROSS] + sums[top + i];
    }
}
