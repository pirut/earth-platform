package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells water that only one of two maps has, on steep ground that no stream drains to, which is a cliff's shadow or dark rock.
 *
 * <p>The land cover and the record of surface water were made from other satellites, in other years. Each takes some shadows for
 * water, but seldom the same ones: the record sees the shade at the foot of Uluru wet for up to three passes in four, and the land
 * cover has specks of water all over the walls of the Grand Canyon. Water lies level, and a pool on a slope has a stream.
 *
 * <p>A patch is all the water of either map that touches, by the record's pixels. It is land where
 * <ul>
 * <li>one of the maps has water at no more than one in {@value #BOTH} of its pixels. A waterhole in the Sahara's rocks is on both;
 * <li>half of it lies on ground steeper than {@value #STEEP} percent, and that rises {@value #RISE} metres from end to end. Where
 *     only the land cover has it, {@value #CLIFF} percent: that map's pixels are finer, and it has tarns the record misses, which
 *     the elevation blurs into the slopes round them;
 * <li>the river map has no stream drained from the elevation in more than one in {@value #DRAINED} of its pixels. One that runs by is
 *     drawn beside it, and is not its water;
 * <li>it does not lie among fields, where it may be rice on terraces;
 * <li>and where only the land cover has it, and it is of more than {@value #SPECK} pixels, most of it lies in no valley: a river in a gorge
 *     may be too narrow for the record, and its stream drained beside it.
 * </ul>
 *
 * <p>A stream's mark is some two hundred metres wide, and where one runs along the foot of a rock it lies over the rock's shade too.
 * So what was seen wet of a larger patch is looked at by itself, and is land, drained or not, if it is {@value #WIDE} pixels across,
 * wider than any river the land cover would miss, and most of it lies in no valley. Water runs in the lowest ground, and the
 * middle of the ground {@value #RING} pixels round a river in the hills lies well above it. Water that the river map laid to join
 * such shade to others goes with it, as far as {@value #LAID} pixels off: nobody saw it, and no stream drains there.
 *
 * <p>Patches of more than {@value #MOST} pixels stay, as does everything else. The whole patch is followed from any pixel of it, so
 * the answer is the same whichever column or level of detail asks, or first.
 */
final class LoneWater {
    /** What is known of the record's pixels, by column and row, and by their nine parts. A read that a server refused throws, so that no answer is kept without it. */
    interface Site {
        /** How strong the river map's river is there. */
        double strength(int column, int row);

        /** In how many percent of its passes the record saw water. */
        int seen(int column, int row);

        /** Whether a stream drained from the elevation runs there. */
        boolean drained(int column, int row);

        /** The land cover of a part. */
        int cover(int column, int row, int part);

        /** The height of the middle of a part in metres. */
        double metres(int column, int row, int part);

        /** Metres from the middle of a part to that of the next to its east. */
        double partEast(int row);
    }

    static final int CELL = 16, PARTS = 9, MIDDLE = 4, MOST = 1024, BOTH = 4, DRAINED = 10, WIDE = 4, RING = 8, LAID = 3, SPECK = 8;
    static final int STEEP = 15, CLIFF = 40;
    static final double RISE = 5, VALLEY = 10;
    /** Metres from the middle of a part to that of the next to its south. */
    private static final double PART = Math.PI / 180 * 6_371_008.8 / SurfaceWaterSource.PIXELS_PER_DEGREE / 3;
    /** Most pixels of a patch whose ground is read. */
    private static final int READ = 128;
    private static final long[] NONE = new long[CELL * CELL / 64];

    private final Site site;
    private final HydroCache<long[]> cells = new HydroCache<>(1 << 12);
    private final ConcurrentHashMap<Long, CompletableFuture<long[]>> inFlight = new ConcurrentHashMap<>();

    LoneWater(Site site) { this.site = site; }

    void shed() { cells.shed(); }

    /** Whether the river at a place is land: as its pixel is, or beside the river's pixels, where its smooth outline is, as all that are near. */
    boolean river(double latitude, double longitude) {
        int column = (int) Math.floor(column(longitude)), row = (int) Math.floor(row(latitude));
        if (river(column, row)) return land(column, row);
        column = (int) Math.floor(column(longitude) - 0.5);
        row = (int) Math.floor(row(latitude) - 0.5);
        boolean any = false;
        for (int j = -1; j <= 2; j++) for (int i = -1; i <= 2; i++) {
            if (!river(column + i, row + j)) continue;
            if (!land(column + i, row + j)) return false;
            any = true;
        }
        return any;
    }

    /** What the land cover's water at a place is: the land that there is most of round it, or water. */
    int cover(double latitude, double longitude) {
        int column = (int) Math.floor(column(longitude)), row = (int) Math.floor(row(latitude));
        if (!land(column, row)) return WorldCoverSource.WATER;
        int[] votes = new int[256];
        int best = WorldCoverSource.BARE;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (int part = 0; part < PARTS; part++) {
            int code = site.cover(column + i, row + j, part);
            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA && ++votes[code] > votes[best]) best = code;
        }
        return best;
    }

    private static double column(double longitude) { return (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE; }
    private static double row(double latitude) { return (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE; }

    private boolean river(int column, int row) { return site.strength(column, row) >= RiverMap.EDGE; }

    private boolean covered(int column, int row) {
        for (int part = 0; part < PARTS; part++) if (site.cover(column, row, part) == WorldCoverSource.WATER) return true;
        return false;
    }

    private boolean land(int column, int row) {
        int cx = Math.floorDiv(column, CELL), cy = Math.floorDiv(row, CELL);
        long key = (long) Math.floorMod(cx, SurfaceWaterSource.ACROSS / CELL) << 32 | cy & 0xFFFFFFFFL;
        long[] cell = cells.get(key);
        if (cell == null) cell = RotatingCache.singleDownload(inFlight, key, () -> {
            long[] made = cells.get(key);
            if (made == null) cells.put(key, made = judge(cx, cy));
            return made;
        });
        int bit = bit(column - cx * CELL, row - cy * CELL);
        return (cell[bit >> 6] >>> (bit & 63) & 1) != 0;
    }

    private static int bit(int x, int y) { return y * CELL + x; }

    /** The cell's pixels whose water is land. */
    private long[] judge(int cx, int cy) {
        int left = cx * CELL, top = cy * CELL;
        long[] out = null;
        Patches whole = new Patches(false), seen = new Patches(true);
        for (int y = 0; y < CELL; y++) for (int x = 0; x < CELL; x++) {
            if (!whole.land(left + x, top + y) && !seen.land(left + x, top + y) && !laid(seen, left + x, top + y)) continue;
            if (out == null) out = new long[NONE.length];
            out[bit(x, y) >> 6] |= 1L << (bit(x, y) & 63);
        }
        return out == null ? NONE : out;
    }

    /** Whether the river map laid water there to join shade that is land. */
    private boolean laid(Patches seen, int column, int row) {
        if (!river(column, row) || site.seen(column, row) > 0 || site.drained(column, row) || covered(column, row)) return false;
        for (int j = -LAID; j <= LAID; j++) for (int i = -LAID; i <= LAID; i++) if (seen.land(column + i, row + j)) return true;
        return false;
    }

    private static long pixel(int column, int row) { return (long) row << 32 | column & 0xFFFFFFFFL; }
    private static int column(long pixel) { return (int) pixel; }
    private static int row(long pixel) { return (int) (pixel >> 32); }

    /** The patches met while a cell is judged: whole ones, or what was seen of them. */
    private final class Patches {
        private final boolean seenOnly;
        private final LongOpenHashSet stays = new LongOpenHashSet(), goes = new LongOpenHashSet();

        Patches(boolean seenOnly) { this.seenOnly = seenOnly; }

        private boolean wet(int column, int row) {
            return river(column, row) && (!seenOnly || site.seen(column, row) > 0) || covered(column, row);
        }

        boolean land(int column, int row) {
            long start = pixel(column, row);
            if (goes.contains(start)) return true;
            if (stays.contains(start) || !wet(column, row)) return false;
            LongArrayList patch = new LongArrayList();
            LongOpenHashSet in = new LongOpenHashSet();
            patch.add(start);
            in.add(start);
            for (int head = 0; head < patch.size() && patch.size() <= MOST; head++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                int x = column(patch.getLong(head)) + i, y = row(patch.getLong(head)) + j;
                if (in.contains(pixel(x, y)) || !wet(x, y)) continue;
                in.add(pixel(x, y));
                patch.add(pixel(x, y));
            }
            boolean land = patch.size() <= MOST && lone(patch, in);
            (land ? goes : stays).addAll(in);
            return land;
        }

        /** What takes the fewest reads is asked first. The order of a patch's pixels hangs on where it was met, so they are sorted. */
        private boolean lone(LongArrayList patch, LongOpenHashSet in) {
            int covered = 0, recorded = 0, drained = 0;
            for (long at : patch) {
                int x = column(at), y = row(at);
                if (covered(x, y)) covered++;
                if (river(x, y) || site.seen(x, y) > 0) recorded++;
                if (river(x, y) && site.drained(x, y)) drained++;
            }
            if (BOTH * Math.min(covered, recorded) > patch.size()) return false;
            if (seenOnly ? !wide(patch, in) : DRAINED * drained >= patch.size()) return false;
            long[] sorted = patch.toLongArray();
            Arrays.sort(sorted);
            int every = (sorted.length + READ - 1) / READ, count = (sorted.length + every - 1) / every;
            long[] some = new long[count];
            for (int k = 0; k < count; k++) some[k] = sorted[k * every];
            boolean cover = covered > recorded;
            return steep(some, cover ? CLIFF : STEEP) && !((seenOnly || cover && patch.size() > SPECK) && inValley(some));
        }
    }

    /** Whether a square of {@value #WIDE} pixels lies in a patch. */
    private static boolean wide(LongArrayList patch, LongOpenHashSet in) {
        for (long at : patch) {
            boolean all = true;
            for (int k = 0; k < WIDE * WIDE && all; k++) all = in.contains(pixel(column(at) + k % WIDE, row(at) + k / WIDE));
            if (all) return true;
        }
        return false;
    }

    private boolean steep(long[] pixels, int percent) {
        int steep = 0, land = 0, fields = 0;
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        double[] m = new double[PARTS];
        for (long at : pixels) {
            int x = column(at), y = row(at), code = site.cover(x, y, MIDDLE);
            if (code != WorldCoverSource.WATER) land++;
            if (code == WorldCoverSource.CROPLAND) fields++;
            for (int part = 0; part < PARTS; part++) {
                m[part] = site.metres(x, y, part);
                low = Math.min(low, m[part]);
                high = Math.max(high, m[part]);
            }
            double east = (m[2] + m[5] + m[8] - m[0] - m[3] - m[6]) / (6 * site.partEast(y)), south = (m[6] + m[7] + m[8] - m[0] - m[1] - m[2]) / (6 * PART);
            if (100 * Math.hypot(east, south) >= percent) steep++;
        }
        return 2 * steep >= pixels.length && high - low >= RISE && (land == 0 || 2 * fields < land);
    }

    private boolean inValley(long[] pixels) {
        int deep = 0;
        double[] ring = new double[16];
        for (long at : pixels) {
            for (int k = 0; k < ring.length; k++)
                ring[k] = site.metres(column(at) + (int) Math.round(RING * Math.cos(k * Math.PI / 8)), row(at) + (int) Math.round(RING * Math.sin(k * Math.PI / 8)), MIDDLE);
            Arrays.sort(ring);
            if (ring[ring.length / 2] - site.metres(column(at), row(at), MIDDLE) >= VALLEY) deep++;
        }
        return 2 * deep >= pixels.length;
    }
}
