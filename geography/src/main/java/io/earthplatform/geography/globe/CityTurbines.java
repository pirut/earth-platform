package io.earthplatform.geography.globe;

import java.util.ArrayList;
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
    /** In metres: heights and widths of one, and how many times as tall as wide. */
    private static final int LOWEST = 45, HIGHEST = 260;
    private static final double THINNEST = 2, THICKEST = 14, STOUTEST = 12, SLIMMEST = 55;
    /** Open land: no more than this many other buildings within so many metres. A transformer or a barn can stand near. */
    private static final int COMPANY = 5, YARD = 150;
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
    static double metres(int ty) {
        return 40075017 / Math.cosh(Math.PI * (1 - 2 * (ty + .5) / SIDE)) / SIDE / EXTENT;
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

    /** Whether one is a turbine, the same from whichever side it is asked. Reads the tiles about it. */
    static boolean turbine(Pole pole, LongFunction<CityTile> tiles, LongFunction<List<Pole>> poles) {
        Boolean known = pole.turbine;
        if (known != null) return known;
        boolean farm = false;
        if (alone(pole, tiles)) {
            double metre = metres(pole.ty);
            search: for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                if (pole.ty+j < 0 || pole.ty+j >= SIDE) continue;
                for (Pole other : poles.apply(key(pole.tx+i, pole.ty+j))) {
                    double off = Math.hypot(other.x + i*EXTENT - pole.x, other.y + j*EXTENT - pole.y)*metre;
                    if (off < YARD || off > FARM || Math.abs(other.height-pole.height) > ALIKE*Math.min(other.height, pole.height)
                            || !alone(other, tiles)) continue;
                    farm = true;
                    break search;
                }
            }
        }
        pole.turbine = farm;
        return farm;
    }

    private static boolean alone(Pole pole, LongFunction<CityTile> tiles) {
        Boolean known = pole.alone;
        if (known != null) return known;
        double reach = YARD/metres(pole.ty);
        // Itself is one of them.
        int near = -1;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            if (pole.ty+j < 0 || pole.ty+j >= SIDE) continue;
            if (pole.x+reach < i*EXTENT || pole.x-reach >= (i+1)*EXTENT || pole.y+reach < j*EXTENT || pole.y-reach >= (j+1)*EXTENT) continue;
            for (CityTile.Building b : tiles.apply(key(pole.tx+i, pole.ty+j)).buildings) {
                double[] box = box(b.rings().getFirst());
                double x = (box[0]+box[2])/2, y = (box[1]+box[3])/2;
                // Tiles overlap. Each building counts where its middle is.
                if (owned(x, y) && Math.hypot(x + i*EXTENT - pole.x, y + j*EXTENT - pole.y) <= reach) near++;
            }
        }
        return pole.alone = near <= COMPANY;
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
