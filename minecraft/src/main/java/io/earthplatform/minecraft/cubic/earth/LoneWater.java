package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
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
 * <p>Where more than {@value #SPECK} pixels that touch are water on both maps, they are a lake, whatever shade lies against it, and stay
 * with the pixels next to them. What the land cover has in the midst of shade goes only from ground as steep as where it lies alone,
 * and not where a drained stream of the river map touches it or it goes on into the open sea.
 * A patch that only the land cover has where its data ends at the open sea is a cove, and stays.
 *
 * <p>Patches of more than {@value #MOST} pixels stay, as does everything else, and all beyond the latitudes the record was made for,
 * where nothing but the land cover could have water. The whole patch is followed from any pixel of it, so the answer is the same
 * whichever column or level of detail asks, or first, and from both sides of the date line.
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
    /** The record's first row with data, at 78 N, and the first after its last: its satellites never looked straight down farther north. */
    static final int FIRST = 2 * SurfaceWaterSource.PIXELS_PER_DEGREE, LAST = SurfaceWaterSource.DOWN;
    /** Metres over the sea up to which water by the open sea, where the land cover's data ends, is the sea's. */
    private static final double COVE = 10;
    private static final byte RIVER = 1, COVERED = 2, SEEN = 4;
    /** Metres from the middle of a part to that of the next to its south. */
    private static final double PART = Math.PI / 180 * 6_371_008.8 / SurfaceWaterSource.PIXELS_PER_DEGREE / 3;
    /** Most pixels of a patch whose ground is read. */
    private static final int READ = 128;
    private static final long[] NONE = new long[CELL * CELL / 64];

    private final Site site;
    private final HydroCache<long[]> cells = new HydroCache<>(1 << 12), cliffs = new HydroCache<>(1 << 12);
    private final ConcurrentHashMap<Long, CompletableFuture<long[]>> inFlight = new ConcurrentHashMap<>(), cliffsInFlight = new ConcurrentHashMap<>();

    LoneWater(Site site) { this.site = site; }

    void shed() {
        cells.shed();
        cliffs.shed();
    }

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

    /**
     * What the land cover's water at a place is: the land that there is most of round it, or water. A far level reads the land cover by
     * coarser pixels, whose water may lie beside the place: there all of the water next to it must be land.
     */
    int cover(double latitude, double longitude) {
        int column = (int) Math.floor(column(longitude)), row = (int) Math.floor(row(latitude));
        if (row < FIRST - 1 || row > LAST) return WorldCoverSource.WATER;
        if (!(covered(column, row) ? coverLand(column, row) : landBeside(column, row))) return WorldCoverSource.WATER;
        int[] votes = new int[256];
        int best = WorldCoverSource.BARE;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (int part = 0; part < PARTS; part++) {
            int code = site.cover(column + i, row + j, part);
            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA && ++votes[code] > votes[best]) best = code;
        }
        return best;
    }

    private boolean landBeside(int column, int row) {
        boolean any = false;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            if (!covered(column + i, row + j)) continue;
            if (!coverLand(column + i, row + j)) return false;
            any = true;
        }
        return any;
    }

    /** Whether the land cover's water at a pixel is land. Its ground is asked first: the river map is traced from many files, and most water lies level. */
    private boolean coverLand(int column, int row) { return bit(cliffs, cliffsInFlight, column, row, this::cliffs) && land(column, row); }

    private static double column(double longitude) { return (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE; }
    private static double row(double latitude) { return (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE; }

    private boolean river(int column, int row) { return site.strength(column, row) >= RiverMap.EDGE; }

    private boolean covered(int column, int row) {
        for (int part = 0; part < PARTS; part++) if (site.cover(column, row, part) == WorldCoverSource.WATER) return true;
        return false;
    }

    private boolean land(int column, int row) { return bit(cells, inFlight, column, row, this::judge); }

    private interface Judge { long[] of(int cx, int cy); }

    private static boolean bit(HydroCache<long[]> cells, ConcurrentHashMap<Long, CompletableFuture<long[]>> inFlight, int column, int row, Judge judge) {
        if (row < FIRST || row >= LAST) return false;
        int cx = Math.floorMod(column, SurfaceWaterSource.ACROSS) / CELL, cy = Math.floorDiv(row, CELL);
        long key = (long) cx << 32 | cy & 0xFFFFFFFFL;
        long[] cell = cells.get(key);
        if (cell == null) cell = RotatingCache.singleDownload(inFlight, key, () -> {
            long[] made = cells.get(key);
            if (made == null) cells.put(key, made = judge.of(cx, cy));
            return made;
        });
        int bit = bit(Math.floorMod(column, CELL), row - cy * CELL);
        return (cell[bit >> 6] >>> (bit & 63) & 1) != 0;
    }

    private static int bit(int x, int y) { return y * CELL + x; }

    /** The cell's pixels whose water is land. */
    private long[] judge(int cx, int cy) {
        Water water = new Water();
        return bits(cx, cy, (x, y) -> water.at(x, y) != 0 && water.land(x, y));
    }

    /** The cell's pixels where the land cover's own water lies on a cliff. */
    private long[] cliffs(int cx, int cy) {
        Patches cliffs = new Water().cliffs;
        return bits(cx, cy, cliffs::holds);
    }

    private interface Pixels { boolean at(int column, int row); }

    private static long[] bits(int cx, int cy, Pixels pixels) {
        long[] out = null;
        for (int y = 0; y < CELL; y++) for (int x = 0; x < CELL; x++) {
            if (!pixels.at(cx * CELL + x, cy * CELL + y)) continue;
            if (out == null) out = new long[NONE.length];
            out[bit(x, y) >> 6] |= 1L << (bit(x, y) & 63);
        }
        return out == null ? NONE : out;
    }

    /** A pixel's key: the same from both sides of the date line, so that a patch over it is one. */
    private static long pixel(int column, int row) { return (long) row << 32 | Math.floorMod(column, SurfaceWaterSource.ACROSS); }
    private static int column(long pixel) { return (int) pixel; }
    private static int row(long pixel) { return (int) (pixel >> 32); }

    /** The water met while a cell is judged. */
    private final class Water {
        private final Long2ByteOpenHashMap known = new Long2ByteOpenHashMap(), covers = new Long2ByteOpenHashMap();
        private final Patches whole = new Patches(this, 0), seen = new Patches(this, 1), lakes = new Patches(this, 2), cliffs = new Patches(this, 3), pools = new Patches(this, 4);

        Water() {
            known.defaultReturnValue((byte) -1);
            covers.defaultReturnValue((byte) -1);
        }

        /** Whether the land cover has water at a pixel: told without the river map. */
        boolean covers(int column, int row) {
            long pixel = pixel(column, row);
            byte has = covers.get(pixel);
            if (has < 0) covers.put(pixel, has = (byte) (covered(column(pixel), row) ? 1 : 0));
            return has == 1;
        }

        /** Which maps have water at a pixel: {@link #RIVER}, {@link #COVERED}, and where either, {@link #SEEN}. */
        byte at(int column, int row) {
            long pixel = pixel(column, row);
            byte at = known.get(pixel);
            if (at >= 0) return at;
            column = column(pixel);
            at = (byte) ((river(column, row) ? RIVER : 0) | (covers(column, row) ? COVERED : 0));
            if (at != 0 && site.seen(column, row) > 0) at |= SEEN;
            known.put(pixel, at);
            return at;
        }

        /** Whether the water of a pixel is land. */
        boolean land(int column, int row) {
            if ((at(column, row) & COVERED) != 0 && (!cliffs.holds(column, row) || pools.holds(column, row))) return false;
            if (!whole.holds(column, row) && !seen.holds(column, row) && !laid(column, row)) return false;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (lakes.holds(column + i, row + j)) return false;
            return true;
        }

        /** Whether the river map laid water there to join shade that is land. */
        private boolean laid(int column, int row) {
            if (at(column, row) != RIVER || site.drained(column, row)) return false;
            for (int j = -LAID; j <= LAID; j++) for (int i = -LAID; i <= LAID; i++) if (seen.holds(column + i, row + j)) return true;
            return false;
        }
    }

    /** Patches of water, and whether they are shade, whole (0) or what was seen of them (1); or whether they are a lake on both maps (2), or the land cover's own water on a cliff (3), or by a stream that drains to it (4). */
    private final class Patches {
        private final Water water;
        private final int kind;
        private final LongOpenHashSet not = new LongOpenHashSet(), are = new LongOpenHashSet();

        Patches(Water water, int kind) {
            this.water = water;
            this.kind = kind;
        }

        private boolean wet(int column, int row) {
            if (kind >= 3) return water.covers(column, row);
            byte at = water.at(column, row);
            return switch (kind) {
                case 0 -> at != 0;
                case 1 -> (at & COVERED) != 0 || (at & SEEN) != 0;
                default -> (at & (COVERED | SEEN)) == (COVERED | SEEN);
            };
        }

        boolean holds(int column, int row) {
            long start = pixel(column, row);
            if (are.contains(start)) return true;
            if (not.contains(start) || !wet(column, row)) return false;
            LongArrayList patch = new LongArrayList();
            LongOpenHashSet in = new LongOpenHashSet();
            patch.add(start);
            in.add(start);
            int most = kind == 2 ? SPECK : MOST;
            for (int head = 0; head < patch.size() && patch.size() <= most; head++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                int x = column(patch.getLong(head)) + i, y = row(patch.getLong(head)) + j;
                long pixel = pixel(x, y);
                if (in.contains(pixel) || !wet(x, y)) continue;
                in.add(pixel);
                patch.add(pixel);
            }
            boolean are = switch (kind) {
                case 2 -> patch.size() > SPECK;
                case 3 -> patch.size() <= MOST && onCliff(patch);
                case 4 -> byStream(patch);
                default -> patch.size() <= MOST && lone(patch, in);
            };
            (are ? this.are : not).addAll(in);
            return are;
        }

        private boolean onCliff(LongArrayList patch) {
            for (long at : patch) if (row(at) < FIRST || row(at) >= LAST) return false;
            long[] sorted = sorted(patch);
            return steep(some(sorted), CLIFF) && !cove(sorted);
        }

        /** Whether a stream drained from the elevation, where the river map has its water, runs in a patch or touches it. */
        private boolean byStream(LongArrayList patch) {
            for (long at : patch) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                int x = column(pixel(column(at) + i, 0)), y = row(at) + j;
                if ((water.at(x, y) & RIVER) != 0 && site.drained(x, y)) return true;
            }
            return false;
        }

        /** What takes the fewest reads is asked first. The order of a patch's pixels hangs on where it was met, so they are sorted. */
        private boolean lone(LongArrayList patch, LongOpenHashSet in) {
            int covered = 0, recorded = 0, drained = 0;
            for (long at : patch) {
                int x = column(at), y = row(at);
                if (y < FIRST || y >= LAST) return false;
                byte maps = water.at(x, y);
                if ((maps & COVERED) != 0) covered++;
                if ((maps & (RIVER | SEEN)) != 0) recorded++;
                if ((maps & RIVER) != 0 && site.drained(x, y)) drained++;
            }
            boolean cover = covered > recorded;
            if (BOTH * Math.min(covered, recorded) > patch.size()) return false;
            // What only the land cover has is judged whole: seen alone it would be cut off from the stream that runs to it.
            if (kind == 1 ? cover || !wide(patch, in) : DRAINED * drained >= patch.size()) return false;
            long[] sorted = sorted(patch), some = some(sorted);
            return steep(some, cover ? CLIFF : STEEP) && !((kind == 1 || cover && patch.size() > SPECK) && inValley(some)) && !(cover && cove(sorted));
        }
    }

    private static long[] sorted(LongArrayList patch) {
        long[] sorted = patch.toLongArray();
        Arrays.sort(sorted);
        return sorted;
    }

    /** The pixels of a patch whose ground is read. */
    private static long[] some(long[] sorted) {
        int every = (sorted.length + READ - 1) / READ;
        long[] some = new long[(sorted.length + every - 1) / every];
        for (int k = 0; k < some.length; k++) some[k] = sorted[k * every];
        return some;
    }

    /** Whether the land cover's water there goes on into the open sea, which it has no data of. */
    private boolean cove(long[] patch) {
        for (long at : patch) {
            int x = column(at), y = row(at);
            for (int k = 0; k < 25; k++) {
                int px = 3 * x + k % 5 - 1, py = 3 * y + k / 5 - 1;
                if (cover(px, py) != WorldCoverSource.NO_DATA) continue;
                boolean touches = false;
                for (int q = 0; q < 9 && !touches; q++) touches = cover(px + q % 3 - 1, py + q / 3 - 1) == WorldCoverSource.WATER;
                if (touches && site.metres(x, y, MIDDLE) <= COVE) return true;
            }
        }
        return false;
    }

    /** The land cover by its own pixels, three to one of the record's. */
    private int cover(int x, int y) { return site.cover(Math.floorMod(Math.floorDiv(x, 3), SurfaceWaterSource.ACROSS), Math.floorDiv(y, 3), Math.floorMod(y, 3) * 3 + Math.floorMod(x, 3)); }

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
        int steep = 0;
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        double[] m = new double[PARTS];
        for (long at : pixels) {
            int x = column(at), y = row(at);
            for (int part = 0; part < PARTS; part++) {
                m[part] = site.metres(x, y, part);
                low = Math.min(low, m[part]);
                high = Math.max(high, m[part]);
            }
            double east = (m[2] + m[5] + m[8] - m[0] - m[3] - m[6]) / (6 * site.partEast(y)), south = (m[6] + m[7] + m[8] - m[0] - m[1] - m[2]) / (6 * PART);
            if (100 * Math.hypot(east, south) >= percent) steep++;
        }
        return 2 * steep >= pixels.length && high - low >= RISE && !amongFields(pixels);
    }

    /** Whether most of the land in a patch is fields, or where it is water throughout, of the land beside it. */
    private boolean amongFields(long[] pixels) {
        int land = 0, fields = 0;
        for (int beside = 0; beside <= 1 && land == 0; beside++) for (long at : pixels) for (int k = 0; k < 9; k++) {
            if (beside == 0 && k != MIDDLE) continue;
            int code = site.cover(column(pixel(column(at) + k % 3 - 1, row(at))), row(at) + k / 3 - 1, MIDDLE);
            if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA) continue;
            land++;
            if (code == WorldCoverSource.CROPLAND) fields++;
        }
        return land > 0 && 2 * fields >= land;
    }

    private boolean inValley(long[] pixels) {
        int deep = 0;
        double[] ring = new double[16];
        for (long at : pixels) {
            for (int k = 0; k < ring.length; k++)
                ring[k] = site.metres(column(pixel(column(at) + (int) Math.round(RING * Math.cos(k * Math.PI / 8)), 0)), row(at) + (int) Math.round(RING * Math.sin(k * Math.PI / 8)), MIDDLE);
            Arrays.sort(ring);
            if (ring[ring.length / 2] - site.metres(column(at), row(at), MIDDLE) >= VALLEY) deep++;
        }
        return 2 * deep >= pixels.length;
    }
}
