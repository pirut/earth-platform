package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finds streams drained from the elevation that no water runs in, in worlds with {@code earth.hydrology=v4}: young lava lets the
 * rain sink in, so its hollows gather ground on the map as valleys do, but carry nothing.
 *
 * <p>Streams are judged by cells of {@value #CELL} pixels of the surface water record, about half a kilometre, each with the cells
 * round it. Where the record saw water at more than a third of the stream's pixels, {@value #SEEN} percent of the time or oftener,
 * it stays. Otherwise it is ground
 * <ul>
 * <li>in Iceland, whose rivers and brooks are all mapped, at each pixel with no mapped one within {@value #MAPPED} metres: the
 *     course drained from the elevation strays that far from the mapped one, which is not drawn itself;
 * <li>elsewhere on basalt, where the land within about a kilometre is at least half bare, a year's mean is {@value #COLD} degrees or
 *     more, less than half the stream lies in a valley, and the land cover has water by less than one in {@value #WATERED} of its
 *     pixels for some four kilometres on. A valley is {@value #VALLEY} metres below the middle of the ground {@value #RING}
 *     pixels round it. Running water cuts one, as on the wet sides of Mauna Kea and La Réunion, and hollows between lava flows are
 *     a few metres deep. In colder country snow melts over frozen ground and till, and brooks run in the open without a valley.
 * </ul>
 *
 * <p>What is left beside the streams that sink is judged by the piece, all its pixels that touch. Water that the river map laid
 * between streams, and that nobody saw, goes with them. So does a piece of stream of {@value #PIECE} pixels at most between two
 * ends that sink: no water comes to it or leaves it. A piece that the record saw water in, or the land cover or a map of rivers
 * has, or that runs on over rock that is not judged, stays.
 *
 * <p>More than {@value #RUN} pixels seen wet that touch each other are a river, and stay whatever becomes of the stream they lie in:
 * the map marks a stream three pixels to each side, and so a part of every river it crosses. Fewer may be a shadow on dark lava.
 *
 * <p>Everything else stays: what grows by a stream drinks from it, so none under trees or in grass is judged but in Iceland.
 *
 * <p>Each cell is judged on the record's own pixels, so its answer is the same whichever column or level of detail asks, or first.
 */
final class SunkStreams {
    /** What is known of the record's pixels, by column and row. A read that a server refused throws, so that no answer is kept without it. */
    interface Site extends FaintRivers.Site {
        /** Whether the rock is basalt. */
        boolean basalt(int column, int row);

        /** The year's mean temperature, degrees Celsius; not a number where unknown. */
        double warmth(int column, int row);

        /** The ground's height in metres. */
        double metres(int column, int row);

        /** Whether a map of all rivers covers a pixel. */
        boolean surveyed(int column, int row);

        /** Whether that map has a river within so many metres. */
        boolean mapped(int column, int row, double metres);
    }

    /** Pixels across a cell; cells round a cell whose streams, and whose land, are looked at with it. */
    static final int CELL = 16, ALONG = 1, ROUND = 2;
    static final int SEEN = FaintRivers.SEEN, RING = 8;
    static final double MAPPED = 500, COLD = 5, VALLEY = 10;
    /** Cells along a stream that are searched for the land cover's water, pixels beside it that count, and the share of them that keeps it. */
    static final int REACH = 8, BESIDE = 4, WATERED = 10;
    /** Height in metres under which the land cover's water may be the sea. */
    static final double SEA = 2;
    /** Most pixels of a piece of stream between two that sink, and of water laid between them. */
    static final int PIECE = 30, MOST = 1024;
    /** Most pixels seen wet, each touching the next, that may be shadows. */
    static final int RUN = 10;
    private static final int[] RING_X = new int[16], RING_Y = new int[16];
    static {
        for (int k = 0; k < 16; k++) {
            RING_X[k] = (int) Math.round(RING * Math.cos(k * Math.PI / 8));
            RING_Y[k] = (int) Math.round(RING * Math.sin(k * Math.PI / 8));
        }
    }
    /** No pixel of a cell. */
    private static final long[] NONE = new long[CELL * CELL / 64];

    /** A cell's pixels of stream, and how many of them were seen wet. */
    private record Stream(int pixels, int seen) {}

    private final Site site;
    /** By cell, the pixels of stream that sink; all pixels that are ground; and those by the land cover's water. */
    private final HydroCache<long[]> sinking = new HydroCache<>(1 << 12), sunk = new HydroCache<>(1 << 12), water = new HydroCache<>(1 << 12);
    /** Cells that are being judged: a judgment takes up to some seconds, and the workers side by side all want the same. */
    private final ConcurrentHashMap<Long, CompletableFuture<long[]>> sinkingInFlight = new ConcurrentHashMap<>(), sunkInFlight = new ConcurrentHashMap<>();
    private final HydroCache<Stream> streams = new HydroCache<>(1 << 12);
    private final HydroCache<Integer> valleys = new HydroCache<>(1 << 12), watered = new HydroCache<>(1 << 12), bare = new HydroCache<>(1 << 13);

    SunkStreams(Site site) { this.site = site; }

    void shed() {
        sinking.shed();
        sunk.shed();
        water.shed();
        watered.shed();
        streams.shed();
        valleys.shed();
        bare.shed();
    }

    /**
     * Whether the river at a latitude and longitude is ground. Of the pixels its strength there comes from, those that make a
     * river answer, and any that stays keeps it: also a river that was seen, beside or across a stream that sinks.
     */
    boolean ground(double latitude, double longitude) {
        double x = (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE, y = (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE;
        if (!judged((int) Math.floor(x), (int) Math.floor(y))) return false;
        int column = (int) Math.floor(x - 0.5), row = (int) Math.floor(y - 0.5);
        boolean any = false;
        for (int j = -1; j <= 2; j++) for (int i = -1; i <= 2; i++) {
            if (!river(column + i, row + j)) continue;
            if (!sunk(column + i, row + j)) return false;
            any = true;
        }
        return any;
    }

    /** Whether the ground there is such that streams may sink into it. */
    private boolean judged(int column, int row) { return site.surveyed(column, row) || site.basalt(column, row); }

    private boolean river(int column, int row) { return site.strength(column, row) >= RiverMap.EDGE; }
    private boolean stream(int column, int row) { return river(column, row) && site.drained(column, row); }

    private boolean sunk(int column, int row) {
        int cx = Math.floorDiv(column, CELL), cy = Math.floorDiv(row, CELL);
        return has(shared(sunk, sunkInFlight, cx, cy, this::judge), cx, cy, column, row);
    }

    private boolean sinks(int column, int row) {
        int cx = Math.floorDiv(column, CELL), cy = Math.floorDiv(row, CELL);
        return has(shared(sinking, sinkingInFlight, cx, cy, this::judgeStream), cx, cy, column, row);
    }

    private interface Judge { long[] of(int cx, int cy); }

    /** A cell's answer, made by one worker for all that ask for it meanwhile. Pieces ask for the streams of other cells, and those for no cell's answer. */
    private static long[] shared(HydroCache<long[]> kept, ConcurrentHashMap<Long, CompletableFuture<long[]>> inFlight, int cx, int cy, Judge judge) {
        long key = key(cx, cy);
        long[] known = kept.get(key);
        return known != null ? known : RotatingCache.singleDownload(inFlight, key, () -> {
            long[] made = kept.get(key);
            if (made == null) kept.put(key, made = judge.of(cx, cy));
            return made;
        });
    }

    private static boolean has(long[] cell, int cx, int cy, int column, int row) {
        int bit = bit(column - cx * CELL, row - cy * CELL);
        return (cell[bit >> 6] >>> (bit & 63) & 1) != 0;
    }
    private static void mark(long[] cell, int x, int y) { cell[bit(x, y) >> 6] |= 1L << (bit(x, y) & 63); }
    private static int bit(int x, int y) { return y * CELL + x; }

    private static long key(int cx, int cy) { return (long) Math.floorMod(cx, SurfaceWaterSource.ACROSS / CELL) << 32 | cy & 0xFFFFFFFFL; }

    /** The cell's pixels that are ground. */
    private long[] judge(int cx, int cy) {
        int left = cx * CELL, top = cy * CELL;
        long[] out = null;
        LongOpenHashSet done = new LongOpenHashSet();
        for (int y = 0; y < CELL; y++) for (int x = 0; x < CELL; x++) {
            if (!river(left + x, top + y)) continue;
            if (out == null) out = new long[NONE.length];
            if (sinks(left + x, top + y)) mark(out, x, y);
            else if (!done.contains(pixel(left + x, top + y))) {
                LongArrayList piece = new LongArrayList();
                if (!goes(left + x, top + y, piece)) piece.forEach(done::add);
                else for (long at : piece) {
                    done.add(at);
                    int px = column(at) - left, py = row(at) - top;
                    if (px >= 0 && py >= 0 && px < CELL && py < CELL) mark(out, px, py);
                }
            }
        }
        return out == null ? NONE : out;
    }

    private static long pixel(int column, int row) { return (long) column << 32 | row & 0xFFFFFFFFL; }
    private static int column(long pixel) { return (int) (pixel >> 32); }
    private static int row(long pixel) { return (int) pixel; }

    /** Whether the piece of river round a pixel that does not sink itself goes with the streams beside it. It is followed to its end, or until something keeps it. */
    private boolean goes(int column, int row, LongArrayList piece) {
        LongOpenHashSet in = new LongOpenHashSet(), ends = new LongOpenHashSet();
        piece.add(pixel(column, row));
        in.add(pixel(column, row));
        boolean streams = false;
        for (int head = 0; head < piece.size(); head++) {
            int x = column(piece.getLong(head)), y = row(piece.getLong(head));
            streams |= site.drained(x, y);
            if (piece.size() > (streams ? PIECE : MOST) || site.seen(x, y) >= SEEN || !judged(x, y)) return false;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                long next = pixel(x + i, y + j);
                if (in.contains(next) || !river(x + i, y + j)) continue;
                if (sinks(x + i, y + j)) { ends.add(next); continue; }
                in.add(next);
                piece.add(next);
            }
        }
        if (streams) {
            if (!apart(ends)) return false;
            for (long at : piece) if (site.surveyed(column(at), row(at)) ? site.mapped(column(at), row(at), MAPPED) : wateredAt(column(at), row(at))) return false;
            return true;
        }
        if (!ends.isEmpty()) return true;
        for (long at : piece) for (int j = -RiverMap.CLOSE; j <= RiverMap.CLOSE; j++) for (int i = -RiverMap.CLOSE; i <= RiverMap.CLOSE; i++)
            if (river(column(at) + i, row(at) + j) && sinks(column(at) + i, row(at) + j)) return true;
        return false;
    }

    /** Whether these pixels are not all in one place, where they touch each other. */
    private static boolean apart(LongOpenHashSet pixels) {
        if (pixels.isEmpty()) return false;
        LongArrayList reached = new LongArrayList();
        LongOpenHashSet left = new LongOpenHashSet(pixels);
        long first = pixels.iterator().nextLong();
        reached.add(first);
        left.remove(first);
        for (int head = 0; head < reached.size(); head++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            long next = pixel(column(reached.getLong(head)) + i, row(reached.getLong(head)) + j);
            if (left.remove(next)) reached.add(next);
        }
        return !left.isEmpty();
    }

    /** The cell's pixels of stream that sink. What takes the fewest reads is asked first. */
    private long[] judgeStream(int cx, int cy) {
        int left = cx * CELL, top = cy * CELL, midX = left + CELL / 2, midY = top + CELL / 2;
        if (!judged(midX, midY) || streamOf(cx, cy).pixels == 0) return NONE;
        boolean surveyed = site.surveyed(midX, midY);
        int pixels = 0, seen = 0;
        for (int j = -ALONG; j <= ALONG; j++) for (int i = -ALONG; i <= ALONG; i++) {
            Stream stream = streamOf(cx + i, cy + j);
            pixels += stream.pixels;
            seen += stream.seen;
        }
        if (3 * seen > pixels) return NONE;
        if (!surveyed && !(mostlyBare(cx, cy) && shallow(cx, cy, pixels) && site.warmth(midX, midY) >= COLD && !watered(cx, cy))) return NONE;
        long[] out = new long[NONE.length];
        for (int y = 0; y < CELL; y++) for (int x = 0; x < CELL; x++)
            if (stream(left + x, top + y) && !(surveyed && site.mapped(left + x, top + y, MAPPED)) && !seenRiver(left + x, top + y)) mark(out, x, y);
        return out;
    }

    /** Whether a pixel is one of more than {@value #RUN} of a river that were seen wet and touch. Asked of any of them the answer is the same. */
    private boolean seenRiver(int column, int row) {
        if (site.seen(column, row) < SEEN) return false;
        LongArrayList run = new LongArrayList();
        LongOpenHashSet in = new LongOpenHashSet();
        run.add(pixel(column, row));
        in.add(pixel(column, row));
        for (int head = 0; head < run.size(); head++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            int x = column(run.getLong(head)) + i, y = row(run.getLong(head)) + j;
            if (in.contains(pixel(x, y)) || !river(x, y) || site.seen(x, y) < SEEN) continue;
            if (run.size() == RUN) return true;
            in.add(pixel(x, y));
            run.add(pixel(x, y));
        }
        return false;
    }

    /** Whether the land cover has water by the stream, here and there for some way up and down it: far enough that no cell between two that have it is cut out. */
    private boolean watered(int cx, int cy) {
        int pixels = 0, wet = 0;
        for (int j = -REACH; j <= REACH; j++) for (int i = -REACH; i <= REACH; i++) {
            pixels += streamOf(cx + i, cy + j).pixels;
            wet += wateredOf(cx + i, cy + j);
        }
        return WATERED * wet >= pixels;
    }

    /** How many of a cell's pixels of stream have the land cover's water close by. */
    private int wateredOf(int cx, int cy) {
        if (streamOf(cx, cy).pixels == 0) return 0;
        long key = key(cx, cy);
        Integer known = watered.get(key);
        if (known != null) return known;
        int wet = 0;
        for (int y = cy * CELL; y < (cy + 1) * CELL; y++) for (int x = cx * CELL; x < (cx + 1) * CELL; x++) if (stream(x, y) && wateredAt(x, y)) wet++;
        watered.put(key, known = wet);
        return known;
    }

    private boolean wateredAt(int column, int row) {
        for (int j = -BESIDE; j <= BESIDE; j++) for (int i = -BESIDE; i <= BESIDE; i++) {
            int x = column + i, y = row + j, cx = Math.floorDiv(x, CELL), cy = Math.floorDiv(y, CELL);
            if (i * i + j * j <= BESIDE * BESIDE && has(waterOf(cx, cy), cx, cy, x, y)) return true;
        }
        return false;
    }

    /** The cell's pixels that the land cover has water in, but for the sea's. */
    private long[] waterOf(int cx, int cy) {
        long key = key(cx, cy);
        long[] known = water.get(key);
        if (known != null) return known;
        long[] out = null;
        for (int y = 0; y < CELL; y++) for (int x = 0; x < CELL; x++) for (int part = 0; part < FaintRivers.PARTS; part++) {
            if (site.cover(cx * CELL + x, cy * CELL + y, part) != WorldCoverSource.WATER) continue;
            if (site.metres(cx * CELL + x, cy * CELL + y) < SEA) break;
            if (out == null) out = new long[NONE.length];
            mark(out, x, y);
            break;
        }
        water.put(key, known = out == null ? NONE : out);
        return known;
    }

    private Stream streamOf(int cx, int cy) {
        long key = key(cx, cy);
        Stream known = streams.get(key);
        if (known != null) return known;
        int pixels = 0, seen = 0;
        for (int y = cy * CELL; y < (cy + 1) * CELL; y++) for (int x = cx * CELL; x < (cx + 1) * CELL; x++) {
            if (!stream(x, y)) continue;
            pixels++;
            if (site.seen(x, y) >= SEEN) seen++;
        }
        streams.put(key, known = new Stream(pixels, seen));
        return known;
    }

    private boolean shallow(int cx, int cy, int pixels) {
        int deep = 0;
        for (int j = -ALONG; j <= ALONG; j++) for (int i = -ALONG; i <= ALONG; i++) deep += valley(cx + i, cy + j);
        return 2 * deep < pixels;
    }

    /** How many of a cell's pixels of stream lie in a valley. */
    private int valley(int cx, int cy) {
        long key = key(cx, cy);
        Integer known = valleys.get(key);
        if (known != null) return known;
        int deep = 0;
        double[] ring = new double[RING_X.length];
        for (int y = cy * CELL; y < (cy + 1) * CELL; y++) for (int x = cx * CELL; x < (cx + 1) * CELL; x++) {
            if (!stream(x, y)) continue;
            for (int k = 0; k < ring.length; k++) ring[k] = site.metres(x + RING_X[k], y + RING_Y[k]);
            java.util.Arrays.sort(ring);
            if (ring[ring.length / 2] - site.metres(x, y) >= VALLEY) deep++;
        }
        valleys.put(key, deep);
        return deep;
    }

    private boolean mostlyBare(int cx, int cy) {
        int land = 0, open = 0;
        for (int j = -ROUND; j <= ROUND; j++) for (int i = -ROUND; i <= ROUND; i++) {
            int cell = bareOf(cx + i, cy + j);
            land += cell >> 16;
            open += cell & 0xFFFF;
        }
        return land > 0 && 2 * open >= land;
    }

    /** A cell's parts that are land, and in the lower half those of them that are bare. */
    private int bareOf(int cx, int cy) {
        long key = key(cx, cy);
        Integer known = bare.get(key);
        if (known != null) return known;
        int land = 0, open = 0;
        for (int y = cy * CELL; y < (cy + 1) * CELL; y++) for (int x = cx * CELL; x < (cx + 1) * CELL; x++) {
            // A pixel in four, its middle: the land is looked at as a whole.
            if (((x | y) & 1) != 0) continue;
            int code = site.cover(x, y, FaintRivers.PARTS / 2);
            if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA) continue;
            land++;
            if (code == WorldCoverSource.BARE) open++;
        }
        bare.put(key, known = land << 16 | open);
        return known;
    }
}
