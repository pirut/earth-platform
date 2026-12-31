package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/**
 * Stonehenge as it stands today: x east, z north of the middle of its ring. The ring is 30 m across, its uprights stand about
 * 4.1 m out of the ground and its lintels are .8 m thick; the trilithons rise to 6 m and a stone of the great one to 6.7. The gaps between
 * uprights are drawn a little wider than they are, or they would close up in blocks of a metre. Each stone is where
 * OpenStreetMap's outlines have it, by the numbers the stones have had since Petrie.
 */
final class StonehengeModel {
    private StonehengeModel() {}

    /** The uprights that still stand in the ring. There were 30, 12 degrees apart, number 1 next east of the axis. */
    private static final int[] RING = {1, 2, 3, 4, 5, 6, 7, 10, 11, 16, 21, 22, 23, 27, 28, 29, 30};
    /** The first upright of each lintel that is still up, or back up. */
    private static final int[] LINTELS = {29, 30, 1, 4, 6, 21};
    private static final double RADIUS = 15.2, AXIS = 50;
    /** Middle, half length, half width, bearing of the long side, height. */
    private static final double[][] FALLEN = {
            // Of the ring: 8 and 9 in pieces, 12, 19 and 25.
            {9.4,-16.2, .9,.7, 135, .7}, {8.3,-14.1, 1.3,.6, 50, .8}, {12.0,-13.5, 1.1,.9, 115, .7}, {-1.9,-16.4, 2.6,1.1, 165, .9}, {-18.5,1.0, 1.8,1.1, 30, .8}, {-6.3,15.5, 2.1,.9, 85, 1},
            // The great trilithon's other upright in two, its lintel, and the three pieces of number 59.
            {-2.7,-2.9, 1.9,1.1, 40, 1}, {-3.6,-.3, 2.4,.7, 25, 1.1}, {-1.0,7.0, 1.2,1, 135, 1}, {-2.9,5.0, 1.2,1.1, 135, 1},
            // The Altar Stone, under them, and the Slaughter Stone by the old way in.
            {-1.4,-1.8, 1.6,.5, 145, .6}, {35.2,27.7, 3,1.1, 50, .6}, {40.5,-20.2, 1.4,.8, 120, .7}
    };
    /** Bluestones that still stand: place and height. */
    private static final double[][] BLUE = {
            {4.4,11.3, 1.4}, {6.0,10.8, 1.5}, {6.9,9.1, 1.6}, {8.4,8.6, 1.7}, {10.1,6.5, 1.3}, {11.4,1.6, 1.6}, {5.7,-10.5, 1.2}, {-12.5,-2.3, 1.2}, {-3.4,11.8, 1.8}, {-2.5,-10.7, 1.2},
            {0,3.9, .8}, {3.9,1.9, 2.0}, {2.7,4.2, 1.9}, {4.3,-1.2, 2.3}, {3.4,-3.4, 2.5}, {-4.6,1.6, 2.2}, {-38,19.2, 1.2}
    };

    static LandmarkModel whole() {
        Builder b = new Builder(-41, 64, 0, 8, -23, 52);
        int sarsen = b.matter(Matter.of(Blocks.STONE, Blocks.STONE, 3)), worn = b.matter(Matter.of(Blocks.ANDESITE, Blocks.STONE, 3)), lintel = b.matter(Matter.of(Blocks.STONE, Blocks.STONE, 3));
        int blue = b.matter(Blocks.COBBLESTONE);
        for (double[] f : FALLEN) b.slab(f[0], f[1], f[2], f[3], f[4], 0, Math.max(1, f[5]), worn);
        for (double[] s : BLUE) b.line(s[0], .1, s[1], s[0], s[2]-.1, s[1], blue, 1);
        for (int n : RING) {
            double at = at(n), high = n == 11 ? 2.4 : 4.1;
            upright(b, RADIUS*sin(at), RADIUS*cos(at), n == 11 ? .6 : .8, .62, at+90, high, n%3 == 0 ? worn : sarsen);
        }
        for (int n : LINTELS) beam(b, RADIUS, at(n), at(n)+12, 4.1, 5.1, lintel);
        // The horseshoe, open to the northeast: pairs 51-52, 53-54 and 57-58 are whole, 56 and 60 stand alone.
        pair(b, 7.3,-2.6, 45, 6.1, sarsen, lintel);
        pair(b, 1.6,-7.4, 62, 6.1, sarsen, lintel);
        pair(b, -6.6,2.6, 35, 6.1, sarsen, lintel);
        upright(b, -6.3,-4.8, 1.2, .7, 140, 6.7, sarsen);
        upright(b, -.9,9.2, 1.2, .7, 40, 5.1, worn);
        // The Heel Stone, by itself out on the axis, leaning in.
        double hx = 77.4*sin(51), hz = 77.4*cos(51);
        b.limb(hx, 0, hz, 1.4, hx-.8, 4.2, hz-.6, .9, (x, y, z) -> worn).line(hx, .1, hz, hx-.5, 4, hz-.4, worn, 4);
        return b.build();
    }

    private static double at(int stone) { return AXIS + 6 + 12*(stone-1); }

    /** A stone on its narrow end, its broad side along a bearing. The top is a little narrower. */
    private static void upright(Builder b, double x, double z, double half, double thick, double bearing, double high, int stone) {
        b.slab(x, z, half, thick, bearing, 0, high-1, stone).slab(x, z, half*.9, thick, bearing, high-1, high, stone);
        b.line(x, .1, z, x, high-.1, z, stone, 8);
    }
    private static void beam(Builder b, double r, double from, double to, double low, double high, int stone) {
        double x0 = r*sin(from), z0 = r*cos(from), x1 = r*sin(to), z1 = r*cos(to), mid = (from+to)/2;
        b.slab((x0+x1)/2, (z0+z1)/2, Math.hypot(x1-x0, z1-z0)/2 + .1, .6, mid+90, low, high, stone);
        b.line(x0, low+.5, z0, x1, low+.5, z1, stone, 8);
    }
    private static void pair(Builder b, double x, double z, double bearing, double high, int stone, int lintel) {
        double dx = sin(bearing)*1.8, dz = cos(bearing)*1.8;
        upright(b, x-dx, z-dz, .85, .65, bearing, high-1, stone);
        upright(b, x+dx, z+dz, .85, .65, bearing, high-1, stone);
        b.slab(x, z, 2.65, .65, bearing, high-1, high, lintel);
        b.line(x-dx*1.4, high-.5, z-dz*1.4, x+dx*1.4, high-.5, z+dz*1.4, lintel, 8);
    }
    private static double sin(double degrees) { return Math.sin(Math.toRadians(degrees)); }
    private static double cos(double degrees) { return Math.cos(Math.toRadians(degrees)); }
}
