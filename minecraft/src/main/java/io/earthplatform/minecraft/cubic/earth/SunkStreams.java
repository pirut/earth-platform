package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;

/**
 * Finds streams drained from the elevation that no water runs in, in worlds with {@code earth.hydrology=v4}: young lava lets the
 * rain sink in, so its hollows gather ground on the map as valleys do, but carry nothing.
 *
 * <p>Streams are judged by cells of {@value #CELL} pixels of the surface water record, about half a kilometre, each with the cells
 * round it. Where the record saw water at more than a third of the stream's pixels, {@value #SEEN} percent of the time or oftener,
 * it stays. Otherwise it is ground
 * <ul>
 * <li>in Iceland, whose rivers and brooks are all mapped, at each pixel with no mapped one within {@value #MAPPED} metres;
 * <li>elsewhere on basalt, where the land within about a kilometre is at least half bare, a year's mean is {@value #COLD} degrees or
 *     more, and less than half the stream lies in a valley: {@value #VALLEY} metres below the middle of the ground {@value #RING}
 *     pixels round it. Running water cuts one, as on the wet sides of Mauna Kea and La Réunion, and hollows between lava flows are
 *     a few metres deep. In colder country snow melts over frozen ground and till, and brooks run in the open without a valley.
 * </ul>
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
    static final double MAPPED = 250, COLD = 5, VALLEY = 10;
    private static final int[] RING_X = new int[16], RING_Y = new int[16];
    static {
        for (int k = 0; k < 16; k++) {
            RING_X[k] = (int) Math.round(RING * Math.cos(k * Math.PI / 8));
            RING_Y[k] = (int) Math.round(RING * Math.sin(k * Math.PI / 8));
        }
    }
    /** A cell's pixels that are ground: none. */
    private static final long[] NONE = new long[CELL * CELL / 64];

    /** A cell's pixels of stream, and how many of them were seen wet. */
    private record Stream(int pixels, int seen) {}

    private final Site site;
    private final HydroCache<long[]> sunk = new HydroCache<>(1 << 12);
    private final HydroCache<Stream> streams = new HydroCache<>(1 << 12);
    private final HydroCache<Integer> valleys = new HydroCache<>(1 << 12), bare = new HydroCache<>(1 << 13);

    SunkStreams(Site site) { this.site = site; }

    void shed() {
        sunk.shed();
        streams.shed();
        valleys.shed();
        bare.shed();
    }

    /**
     * Whether the stream at a latitude and longitude is ground. Of the pixels its strength there comes from, those that belong to a
     * stream answer, and any that stays keeps it.
     */
    boolean ground(double latitude, double longitude) {
        double x = (longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE, y = (SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE;
        if (!judged((int) Math.floor(x), (int) Math.floor(y))) return false;
        int column = (int) Math.floor(x - 0.5), row = (int) Math.floor(y - 0.5);
        boolean any = false;
        for (int j = -1; j <= 2; j++) for (int i = -1; i <= 2; i++) {
            if (!belongs(column + i, row + j)) continue;
            if (!sunk(column + i, row + j)) return false;
            any = true;
        }
        return any;
    }

    /** Whether the ground there is such that streams may sink into it. */
    private boolean judged(int column, int row) { return site.surveyed(column, row) || site.basalt(column, row); }

    private boolean stream(int column, int row) { return site.strength(column, row) >= RiverMap.EDGE && site.drained(column, row); }

    /**
     * Whether a pixel is a stream's, or water that the river map laid between streams or beside them and that nobody saw either:
     * where the streams sink it goes with them.
     */
    private boolean belongs(int column, int row) { return site.strength(column, row) >= RiverMap.EDGE && (site.drained(column, row) || site.seen(column, row) < SEEN); }

    private boolean sunk(int column, int row) {
        column = Math.floorMod(column, SurfaceWaterSource.ACROSS);
        int cx = Math.floorDiv(column, CELL), cy = Math.floorDiv(row, CELL);
        long key = key(cx, cy);
        long[] known = sunk.get(key);
        if (known == null) sunk.put(key, known = judge(cx, cy));
        int bit = (row - cy * CELL) * CELL + column - cx * CELL;
        return (known[bit >> 6] >>> (bit & 63) & 1) != 0;
    }

    private static long key(int cx, int cy) { return (long) Math.floorMod(cx, SurfaceWaterSource.ACROSS / CELL) << 32 | cy & 0xFFFFFFFFL; }

    /** The cell's pixels that are ground. What takes the fewest reads is asked first. */
    private long[] judge(int cx, int cy) {
        int left = cx * CELL, top = cy * CELL, midX = left + CELL / 2, midY = top + CELL / 2;
        boolean surveyed = site.surveyed(midX, midY);
        if (!judged(midX, midY)) return NONE;
        int pixels = 0, seen = 0;
        for (int j = -ALONG; j <= ALONG; j++) for (int i = -ALONG; i <= ALONG; i++) {
            Stream stream = streamOf(cx + i, cy + j);
            pixels += stream.pixels;
            seen += stream.seen;
        }
        if (pixels == 0 || 3 * seen > pixels) return NONE;
        if (!surveyed && !(mostlyBare(cx, cy) && shallow(cx, cy, pixels) && site.warmth(midX, midY) >= COLD)) return NONE;
        long[] out = new long[NONE.length];
        for (int y = 0; y < CELL; y++) for (int x = 0; x < CELL; x++) {
            if (!belongs(left + x, top + y) || surveyed && site.mapped(left + x, top + y, MAPPED)) continue;
            out[y * CELL + x >> 6] |= 1L << (y * CELL + x & 63);
        }
        return out;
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
