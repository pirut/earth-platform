package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Part;
import net.minecraft.world.level.block.Block;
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
        int sarsen = standing(b, Blocks.STONE), worn = standing(b, Blocks.ANDESITE), lintel = standing(b, Blocks.STONE);
        int blue = b.matter(Blocks.COBBLESTONE), fallen = b.matter(Matter.thin(Blocks.ANDESITE, Blocks.POLISHED_ANDESITE, 3, 2));
        for (double[] f : FALLEN) b.slab(f[0], f[1], f[2], f[3], f[4], 0, Math.max(1, f[5]), fallen);
        for (double[] s : BLUE) b.line(s[0], .1, s[1], s[0], s[2]-.1, s[1], blue, 1);
        // From afar the stones are drawn as strokes, and not so close that they would close up. Those named first go first: the horseshoe,
        // then every second one of the ring, then what there is room for between those.
        // The horseshoe, open to the northeast: pairs 51-52, 53-54 and 57-58 are whole, 56 and 60 stand alone.
        pair(b, 7.3,-2.6, 45, 6.1, sarsen, lintel);
        pair(b, 1.6,-7.4, 62, 6.1, sarsen, lintel);
        pair(b, -6.6,2.6, 35, 6.1, sarsen, lintel);
        upright(b.part(STONES), -6.3,-4.8, 1.2, .7, 140, 6.7, sarsen);
        upright(b.part(STONES), -.9,9.2, 1.2, .7, 40, 5.1, worn);
        for (int odd = 1; odd >= 0; odd--) for (int n : RING) if (n%2 == odd) {
            double at = at(n), high = n == 11 ? 2.4 : 4.1;
            upright(b.part(STONES), RADIUS*sin(at), RADIUS*cos(at), n == 11 ? .6 : .8, .62, at+90, high, n%3 == 0 ? worn : sarsen);
        }
        b.whole();
        for (int n : LINTELS) beam(b, RADIUS, at(n), at(n)+12, 4.1, 5.1, lintel);
        // The Heel Stone, by itself out on the axis, leaning in. Never dressed: wider above the grass than in it, then ever narrower to a blunt top.
        double hx = 77.4*sin(51), hz = 77.4*cos(51);
        int pale = standing(b, Blocks.STONE), pitted = standing(b, Blocks.COBBLESTONE);
        b.add(hx-4, hx+3, 0, 4.7, hz-4, hz+3, (x, y, z) -> {
            double lean = y*.3, e = x-hx + lean*sin(51), n = z-hz + lean*cos(51), along = e*sin(51) + n*cos(51), broad = e*cos(51) - n*sin(51);
            double half = (y < 1.5 ? 1.25 + y*.1 : 1.4 - (y-1.5)*.27) + Math.sin(y*2.3 + broad*1.7)*.14;
            return half > 0 && Math.pow(Math.abs(broad)/half, 2.4) + Math.pow(Math.abs(along)/(half*.85), 2.4) < 1;
        }, (x, y, z) -> Math.sin(x*2.9 + y*1.7) + Math.sin(z*2.3 - y*2.1) > .9 ? pitted : y > 2.4 ? worn : pale);
        b.part(STONES).line(hx-.3, .1, hz-.2, hx-.3, 3.8, hz-.2, worn, FINEST, 4);
        return b.build();
    }

    private static final int STONES = 1;
    private static final double FINEST = LandmarkModel.Line.PAST_A_METRE;
    /** The upright ones are 1.2 m thick or a little more. Far away they are of blocks that are not taken for a part of the ground. */
    private static int standing(Builder b, Block near) {
        return b.matter(Matter.thin(near, near == Blocks.STONE ? Blocks.STONE_BRICKS : Blocks.POLISHED_ANDESITE, 3, 1.24));
    }

    private static double at(int stone) { return AXIS + 6 + 12*(stone-1); }

    /** A stone on its narrow end, its broad side along a bearing. The top is a little narrower. */
    private static void upright(Builder b, double x, double z, double half, double thick, double bearing, double high, int stone) {
        b.slab(x, z, half, thick, bearing, 0, high-1, stone).slab(x, z, half*.9, thick, bearing, high-1, high, stone);
        b.line(x, .1, z, x, high-.3, z, stone, FINEST, 8);
    }
    private static void beam(Builder b, double r, double from, double to, double low, double high, int stone) {
        double x0 = r*sin(from), z0 = r*cos(from), x1 = r*sin(to), z1 = r*cos(to), mid = (from+to)/2;
        b.slab((x0+x1)/2, (z0+z1)/2, Math.hypot(x1-x0, z1-z0)/2 + .1, .6, mid+90, low, high, stone);
        b.line(x0, low+.5, z0, x1, low+.5, z1, stone, FINEST, 2);
    }
    private static void pair(Builder b, double x, double z, double bearing, double high, int stone, int lintel) {
        double dx = sin(bearing)*1.8, dz = cos(bearing)*1.8;
        b.slab(x-dx, z-dz, .85, .65, bearing, 0, high-1, stone).slab(x+dx, z+dz, .85, .65, bearing, 0, high-1, stone);
        b.slab(x, z, 2.65, .65, bearing, high-1, high, lintel);
        // Two uprights one can see through between, and from further away one thing as wide as both.
        for (int size = 2; size <= 8; size += 6) {
            b.part(size == 2 ? new Part(STONES, 0, 0, 0, 0, 0, false) : new Part(STONES, x, z, 2.65, 1.3, 3, false));
            for (int s = -1; s <= 1; s += 2) b.line(x+s*dx, .1, z+s*dz, x+s*dx, high-1.1, z+s*dz, stone, size == 2 ? FINEST : 4, size);
            b.line(x-dx*1.4, high-.5, z-dz*1.4, x+dx*1.4, high-.5, z+dz*1.4, lintel, size == 2 ? FINEST : 4, size);
        }
    }
    private static double sin(double degrees) { return Math.sin(Math.toRadians(degrees)); }
    private static double cos(double degrees) { return Math.cos(Math.toRadians(degrees)); }
}
