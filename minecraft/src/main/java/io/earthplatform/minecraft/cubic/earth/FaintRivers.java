package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.HydroCache;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Finds the river map's water that the record never saw and nothing else speaks for, in worlds with {@code earth.hydrology=v4}.
 *
 * <p>{@link RiverMap} closes the gaps between pixels the surface water record saw wet a few times in a hundred, so as not to lose a
 * stream under trees or a wadi. Among buildings the gaps it closes are lawns, roofs and yards: on Liberty Island it laid 25 m of
 * water from the harbour's edge to the foot of Fort Wood. So a body of its water, all pixels of it within {@value #LINK} of each
 * other, is held against the land cover. One at least half on built-up land is ground if water was not seen {@value #SEEN}
 * percent of the time anywhere in it, no stream drained from the elevation runs in it, the land cover has no water in it, and
 * <ul>
 * <li>it meets no water of the land cover either; or
 * <li>it meets one shore with a third of it at most, and leads nowhere: the water it touches hangs together, pixel by pixel. A
 *     link between two waters touches each, however short it is and though one end of it may touch both.
 * </ul>
 * Beside a body, what the record saw {@value #SEEN} percent of the time is water too, whatever the land cover calls it: a flat that
 * falls dry, at the end of a channel.
 *
 * <p>Everything else stays: a canal that meets another or a harbour, all that was seen, be it a tower's shadow, since a town's
 * canals in Bangkok are seen no oftener, and all that lies on fields, grass, sand, marsh or under trees.
 *
 * <p>A body is judged whole, on the record's own pixels, so its answer is the same whichever column or level of detail asks. One
 * of more than {@value #MOST} pixels stays unjudged.
 */
final class FaintRivers {
    /** What is known of the record's pixels, by column and row. A read that a server refused throws, so that no answer is kept without it. */
    interface Site {
        /** The river map's strength, 0 to 1. */
        double strength(int column, int row);

        /** Percent of the time water was seen. */
        int seen(int column, int row);

        /** Whether a stream drained from the elevation runs there. */
        boolean drained(int column, int row);

        /** The land cover at one of the {@value #PARTS} parts of a pixel. */
        int cover(int column, int row, int part);
    }

    /** Land cover pixels in one of the record's. */
    static final int PARTS = 9;
    /** Percent of the time from which the river map takes a pixel for seen: under it is the record's own noise. */
    static final int SEEN = 4;
    /** Pixels between which the river map's smooth outline may still run on. */
    static final int LINK = 2;
    /** Most pixels of a body that is judged, about 15 ha. */
    static final int MOST = 256;

    private final Site site;
    private final HydroCache<Boolean> known = new HydroCache<>(1 << 14);

    FaintRivers(Site site) { this.site = site; }

    void shed() { known.shed(); }

    /** Pixels whose answers are held, for tests. */
    int held() { return known.size(); }

    /**
     * Whether the river map's water at a latitude and longitude is ground. Of the pixels its strength there comes from, those that
     * make a river answer, and if they are of several bodies any that stays keeps it.
     */
    boolean ground(double latitude, double longitude) {
        int column = (int) Math.floor((longitude + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5), row = (int) Math.floor((SurfaceWaterSource.NORTH - latitude) * SurfaceWaterSource.PIXELS_PER_DEGREE - 0.5);
        boolean any = false;
        for (int j = -1; j <= 2; j++) for (int i = -1; i <= 2; i++) {
            if (!river(column + i, row + j)) continue;
            if (!falseWater(column + i, row + j)) return false;
            any = true;
        }
        return any;
    }

    private boolean river(int column, int row) { return site.strength(column, row) >= RiverMap.EDGE; }

    private static long key(int column, int row) { return (long) Math.floorMod(column, SurfaceWaterSource.ACROSS) << 32 | row & 0xFFFFFFFFL; }
    private static int column(long key) { return (int) (key >> 32); }
    private static int row(long key) { return (int) key; }

    private boolean falseWater(int column, int row) {
        long start = key(column, row);
        Boolean answer = known.get(start);
        if (answer != null) return answer;
        LongArrayList body = new LongArrayList();
        LongOpenHashSet in = new LongOpenHashSet();
        body.add(start);
        in.add(start);
        boolean judged = follow(body, in) && nothingSpeaksFor(body, in);
        for (long at : body) known.put(at, judged);
        return judged;
    }

    /** Follows a body to its end; false as soon as something in it speaks for it, a part of it is known to stay, or it is too large to be judged. */
    private boolean follow(LongArrayList body, LongOpenHashSet in) {
        for (int head = 0; head < body.size(); head++) {
            int column = column(body.getLong(head)), row = row(body.getLong(head));
            if (site.seen(column, row) >= SEEN || site.drained(column, row)) return false;
            for (int j = -LINK; j <= LINK; j++) for (int i = -LINK; i <= LINK; i++) {
                long next = key(column + i, row + j);
                if (in.contains(next) || !river(column + i, row + j)) continue;
                // All of a body stays or none: one of more than MOST pixels is so walked once, not from each of them.
                if (Boolean.FALSE.equals(known.get(next))) return false;
                if (body.size() == MOST) return false;
                in.add(next);
                body.add(next);
            }
        }
        return true;
    }

    private boolean nothingSpeaksFor(LongArrayList body, LongOpenHashSet in) {
        int built = 0;
        LongOpenHashSet shore = new LongOpenHashSet(), beside = new LongOpenHashSet();
        for (long at : body) {
            int column = column(at), row = row(at);
            for (int part = 0; part < PARTS; part++) {
                int code = site.cover(column, row, part);
                if (water(code)) return false;
                if (code == WorldCoverSource.BUILT_UP) built++;
            }
            if (besideWater(column, row, in, beside)) shore.add(at);
        }
        if (2 * built < PARTS * body.size()) return false;
        return shore.isEmpty() || 3 * shore.size() <= body.size() && hangTogether(shore) && hangTogether(beside);
    }

    /** Water, or the open sea, for which the land cover has no data. */
    private static boolean water(int code) { return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA; }

    /** Whether a pixel of a body touches water outside it, whose pixels go to {@code beside}. */
    private boolean besideWater(int column, int row, LongOpenHashSet in, LongOpenHashSet beside) {
        boolean any = false;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            long next = key(column + i, row + j);
            if (in.contains(next) || !beside.contains(next) && !wet(column + i, row + j)) continue;
            beside.add(next);
            any = true;
        }
        return any;
    }

    private boolean wet(int column, int row) {
        for (int part = 0; part < PARTS; part++) if (water(site.cover(column, row, part))) return true;
        return site.seen(column, row) >= SEEN;
    }

    /** Whether pixels hang together, as those along one shore do. */
    private static boolean hangTogether(LongOpenHashSet pixels) {
        LongArrayList reached = new LongArrayList();
        LongOpenHashSet left = new LongOpenHashSet(pixels);
        long first = left.iterator().nextLong();
        left.remove(first);
        reached.add(first);
        for (int head = 0; head < reached.size(); head++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            long next = key(column(reached.getLong(head)) + i, row(reached.getLong(head)) + j);
            if (left.remove(next)) reached.add(next);
        }
        return left.isEmpty();
    }
}
