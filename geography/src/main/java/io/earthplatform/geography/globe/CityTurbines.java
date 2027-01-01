package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.LongFunction;

import static io.earthplatform.geography.globe.CityTile.EXTENT;
import static io.earthplatform.geography.globe.CityTiles.SIDE;

/**
 * Which mapped buildings are wind turbines. The map does not say: it has no turbine, only a round outline a few metres
 * wide with a height. A mast alone in a field looks just the same, so one by itself stays as it is. What no chimney, mast or
 * lighthouse has is another of its own height and slimness some hundred metres off, both in open land: that is a wind farm.
 */
final class CityTurbines {
    /**
     * In metres: heights and widths of one, and how many times as tall as wide. The thickest in the map's tiles are 7.5 m wide at
     * the foot; concrete radio masts and power station chimneys that stand in threes, as at Hario and Magnitogorsk, 11.6 and 12.6.
     */
    private static final int LOWEST = 45, HIGHEST = 260;
    private static final double THINNEST = 2, THICKEST = 10, STOUTEST = 12, SLIMMEST = 55;
    /**
     * Open land: no more than this many other buildings within so many metres. A transformer or a barn can stand near. With five,
     * three chimneys at Magnitogorsk, with four, five and five about them, would be a farm.
     */
    private static final int COMPANY = 4, YARD = 150;
    /** How far off another of the farm may be, in metres, and by how much of its height it may differ. */
    private static final int FARM = 1500;
    private static final double ALIKE = .03;

    /** One that has the shape, by the tile its middle is in. Whether it is a turbine is found out when somebody comes near. */
    static final class Pole {
        final int tx, ty, height;
        /** Its middle, in the tile's own grid. */
        final double x, y;
        private volatile Boolean alone, turbine;

        private Pole(int tx, int ty, double x, double y, int height) {
            this.tx = tx; this.ty = ty; this.x = x; this.y = y; this.height = height;
        }
        long id() { return ((long) (tx * (double) EXTENT + x) << 32) ^ (long) (ty * (double) EXTENT + y); }
    }

    private CityTurbines() {}

    /** Metres to a unit of a tile's grid. */
    static double metres(int ty) { return metres(ty, EXTENT/2.0); }
    /** The same at some height in the tile, or as far above or below it. */
    private static double metres(int ty, double y) {
        return 40075017 / Math.cosh(Math.PI * (1 - 2 * (ty + y/EXTENT) / SIDE)) / SIDE / EXTENT;
    }

    /** All in a tile that are tall, thin and round, and stand on the ground by themselves. */
    static List<Pole> poles(int tx, int ty, CityTile tile) {
        List<Pole> found = new ArrayList<>(0);
        double metre = metres(ty);
        for (CityTile.Building b : tile.buildings) {
            if (b.base() != 0 || b.height() < LOWEST || b.height() > HIGHEST || b.rings().size() != 1 || !plain(b.colour())) continue;
            int[] ring = b.rings().getFirst();
            double[] box = box(ring);
            double x = (box[0]+box[2])/2, y = (box[1]+box[3])/2, wide = Math.sqrt((box[2]-box[0])*(box[3]-box[1]))*metre;
            if (!owned(x, y) || wide < THINNEST || wide > THICKEST || b.height() < STOUTEST*wide || b.height() > SLIMMEST*wide) continue;
            double near = Double.MAX_VALUE, far = 0;
            int corners = 0;
            for (int i = 0; i < ring.length; i += 2) {
                if (ring[i] == ring[(i+2) % ring.length] && ring[i+1] == ring[(i+3) % ring.length]) continue;
                corners++;
                double r = Math.hypot(ring[i]-x, ring[i+1]-y);
                near = Math.min(near, r);
                far = Math.max(far, r);
            }
            // The grid is a third of a metre or so, which is a good part of such a circle.
            if (corners < 6 || far > 1.3*near + 1.5) continue;
            found.add(new Pole(tx, ty, x, y, b.height()));
        }
        return found;
    }

    /**
     * Whether one is a turbine, the same from whichever side it is asked. Reads the tiles about it, its own first and then the
     * nearest. One that is missing matters only if the others don't settle it.
     */
    static boolean turbine(Pole pole, LongFunction<CityTile> tiles, LongFunction<List<Pole>> poles) {
        Boolean known = pole.turbine;
        if (known != null) return known;
        boolean farm = false;
        if (alone(pole, tiles)) {
            MissingTerrainException missing = null;
            search: for (int[] at : about(pole, FARM)) {
                List<Pole> there;
                try {
                    there = poles.apply(key(pole.tx+at[0], pole.ty+at[1]));
                } catch (MissingTerrainException e) {
                    if (missing == null) missing = e;
                    continue;
                }
                for (Pole other : there) {
                    double off = away(pole, other.x + at[0]*EXTENT, other.y + at[1]*EXTENT);
                    if (off < YARD || off > FARM || Math.abs(other.height-pole.height) > ALIKE*Math.min(other.height, pole.height)) continue;
                    try {
                        if (!alone(other, tiles)) continue;
                    } catch (MissingTerrainException e) {
                        if (missing == null) missing = e;
                        continue;
                    }
                    farm = true;
                    break search;
                }
            }
            if (!farm && missing != null) throw missing;
        }
        pole.turbine = farm;
        return farm;
    }

    private static boolean alone(Pole pole, LongFunction<CityTile> tiles) {
        Boolean known = pole.alone;
        if (known != null) return known;
        MissingTerrainException missing = null;
        // Itself is one of them.
        int near = -1;
        for (int[] at : about(pole, YARD)) {
            CityTile tile;
            try {
                tile = tiles.apply(key(pole.tx+at[0], pole.ty+at[1]));
            } catch (MissingTerrainException e) {
                if (missing == null) missing = e;
                continue;
            }
            for (CityTile.Building b : tile.buildings) {
                double[] box = box(b.rings().getFirst());
                double x = (box[0]+box[2])/2, y = (box[1]+box[3])/2;
                // Tiles overlap. Each building counts where its middle is.
                if (owned(x, y) && away(pole, x + at[0]*EXTENT, y + at[1]*EXTENT) <= YARD) near++;
            }
            if (near > COMPANY) return pole.alone = false;
        }
        if (missing != null) throw missing;
        return pole.alone = true;
    }

    /** How far some place is from a pole, in metres, by its tile's grid. As far as the pole is from there: what counts is the latitude between them. */
    private static double away(Pole pole, double x, double y) {
        return Math.hypot(x-pole.x, y-pole.y)*metres(pole.ty, (pole.y+y)/2);
    }

    /** The tiles that come within so many metres of a pole, counted from its own, the nearest first. Far north those are many. */
    private static List<int[]> about(Pole pole, double reach) {
        record Near(int i, int j, double off) {}
        List<Near> found = new ArrayList<>(9);
        for (int side = -1; side <= 1; side += 2) for (int j = side < 0 ? 0 : 1; pole.ty+j >= 0 && pole.ty+j < SIDE; j += side) {
            // No place in a row is nearer than this: a metre is the most units at the end that is further from the equator.
            double top = j*EXTENT, unit = Math.min(metres(pole.ty, (pole.y+top)/2), metres(pole.ty, (pole.y+top+EXTENT)/2));
            double down = Math.max(0, Math.max(top-pole.y, pole.y-top-EXTENT));
            if (down*unit > reach) break;
            for (int turn = -1; turn <= 1; turn += 2) for (int i = turn < 0 ? 0 : 1; Math.abs(i) < SIDE/2; i += turn) {
                double off = nearest(pole, Math.max(0, Math.max(i*EXTENT-pole.x, pole.x-(i+1)*EXTENT)), top);
                if (off > reach) break;
                found.add(new Near(i, j, off));
            }
        }
        found.sort(Comparator.comparingDouble(Near::off).thenComparingInt(n -> Math.abs(n.i) + Math.abs(n.j)).thenComparingInt(Near::j).thenComparingInt(Near::i));
        return found.stream().map(n -> new int[] {n.i, n.j}).toList();
    }

    /** How far a tile is that lies so many units to the side and begins at some row. Its nearest place is a little further from the equator than straight across. */
    private static double nearest(Pole pole, double across, double top) {
        double low = top, high = top+EXTENT;
        for (int i = 0; i < 60; i++) {
            double third = (high-low)/3;
            if (away(pole, pole.x+across, low+third) <= away(pole, pole.x+across, high-third)) high -= third; else low += third;
        }
        return away(pole, pole.x+across, (low+high)/2) - 1e-6;
    }

    static long key(int tx, int ty) { return ((long) Math.floorMod(tx, SIDE) << 32) | ty; }

    private static boolean owned(double x, double y) { return x >= 0 && y >= 0 && x < EXTENT && y < EXTENT; }

    /** Turbines are white or have no colour in the map. Many a chimney is mapped as brick. */
    private static boolean plain(String colour) {
        return colour == null || colour.isEmpty() || colour.equalsIgnoreCase("white") || colour.equalsIgnoreCase("#ffffff") || colour.equalsIgnoreCase("#fff");
    }

    private static double[] box(int[] ring) {
        double[] box = {ring[0], ring[1], ring[0], ring[1]};
        for (int i = 2; i < ring.length; i += 2) {
            box[0] = Math.min(box[0], ring[i]); box[1] = Math.min(box[1], ring[i+1]);
            box[2] = Math.max(box[2], ring[i]); box[3] = Math.max(box[3], ring[i+1]);
        }
        return box;
    }
}
