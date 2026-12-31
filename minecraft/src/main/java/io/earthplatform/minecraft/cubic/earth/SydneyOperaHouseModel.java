package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/**
 * The Sydney Opera House, shaped here from published measures: 183 by 120 m, 67 m above the sea, and every shell a piece of
 * one sphere of 75.2 m radius. x is east, z north, y up from the sea. Where each shell stands was measured on
 * OpenStreetMap's outline; the heights of all but the highest are estimates.
 */
final class SydneyOperaHouseModel {
    private SydneyOperaHouseModel() {}

    static final double SPHERE = 75.2;
    /** The highest shell and the top of the podium over the sea. */
    private static final double HEIGHT = 67, DECK = 13;

    /** The edge of the podium, with the raised walk round its north end. */
    private static final double[] PODIUM = {
            -81,-106, -56,-3, -60,13, -59,52, -38,57, -6,55, 3,49, 4,36, 20,34, 44,27, 55,19, 48,-10, 38,-23, 18,-105, 3,-126
    };
    /** The broadwalk round it and the forecourt before its steps, to the edge of the point. That edge is an estimate. */
    private static final double[] QUAY = {
            -114,-150, -109,-122, -67,60, -62,70, -48,76, -14,78, 14,77, 40,70, 58,56, 70,40, 69,18, 61,-12, 50,-30, 29,-106, 21,-150
    };
    private static final double PAVING = 4;
    /** Back of the ridge, tip, left foot and right foot: each x, y, z. */
    private static final double[][] SHELLS = {
            // The restaurant.
            {-54,21,-72, -52,26,-59, -64,DECK,-68, -45,DECK,-73}, {-55,21,-74, -61,27,-101, -72,DECK,-82, -44,DECK,-87},
            // The theatre on the east side, from the south.
            {10,27,-38, -1,35,-61, -7,DECK,-46, 15,DECK,-53}, {11,27,-36, 25,54,-2, 2,DECK,-7, 37,DECK,-22},
            {23,26,-8, 32,45,12, 7,DECK,9, 47,DECK,-7}, {30,19,5, 40,35,28, 16,DECK,22, 50,DECK,7},
            // The concert hall.
            {-31,30,-36, -32,45,-73, -47,DECK,-57, -16,DECK,-58}, {-30,30,-34, -28,HEIGHT,10, -54,DECK,-8, -5,DECK,-10},
            {-29,28,2, -28,56,28, -56,DECK,12, -1,DECK,10}, {-29,21,24, -28,43,52, -52,DECK,32, -4,DECK,33}
    };

    /** The middle of a hall from south to north, x and z of both ends, half its width and its height. */
    private static final double[][] SPINES = {{-31,-54, -29,30, 17, 29}, {5,-46, 32,10, 13, 25}, {-55,-86, -54,-68, 9, 20}};

    static LandmarkModel whole() {
        Builder b = new Builder(-115, 71, 0, HEIGHT, -151, 79);
        int granite = b.matter(Matter.of(Blocks.WHITE_TERRACOTTA, Blocks.WHITE_TERRACOTTA, 2)), window = b.matter(Blocks.BROWN_TERRACOTTA);
        int tile = b.matter(Matter.of(Blocks.SMOOTH_QUARTZ, Blocks.SMOOTH_QUARTZ, 12)), rib = b.matter(Matter.of(Blocks.WHITE_CONCRETE, Blocks.SMOOTH_QUARTZ, 12));
        // Bronze-coloured panes with the light of the hall behind them. From afar the two are one warm brown.
        int glass = b.matter(Matter.of(Blocks.BROWN_STAINED_GLASS, Blocks.WAXED_EXPOSED_COPPER, 1)), hall = b.matter(Matter.of(Blocks.SMOOTH_SANDSTONE, Blocks.WAXED_EXPOSED_COPPER, 1));
        int mullion = b.matter(Matter.of(Blocks.BROWN_TERRACOTTA, Blocks.WAXED_EXPOSED_COPPER, 1));
        int paving = b.matter(Blocks.SMOOTH_STONE), wall = b.matter(Blocks.STONE_BRICKS);
        // A sea wall one block over the paving on every side but the land's.
        b.add(-115, 71, 0, PAVING+1, -151, 79, (x, y, z) -> LandmarkModel.within(QUAY, x, z)
                && (y < PAVING || LandmarkModel.edge(QUAY, false, x, z) < 1.1), (x, y, z) -> LandmarkModel.edge(QUAY, false, x, z) < 1.1 ? wall : paving);
        b.add(-84, 58, 0, DECK, -128, 58, (x, y, z) -> inside(x, z) && y < deck(x, z), (x, y, z) -> {
            double edge = edge(x, z);
            return edge < 1.5 && deck(x, z) > DECK-1 && y > 7 && y < 9 ? window : granite;
        });
        // What closes the gaps between the backs of the shells, low and tiled as they are.
        for (double[] s : SPINES) b.add(-60, 50, DECK, 32, -90, 40, (x, y, z) -> {
            double t = Math.clamp((z-s[1])/(s[3]-s[1]), 0, 1), across = Math.abs(x - s[0] - t*(s[2]-s[0]))/s[4];
            return z >= s[1] && z < s[3] && y < DECK + (s[5]-DECK)*(1 - across*across);
        }, tile);
        for (double[] s : SHELLS) {
            double[] back = {s[0], s[1], s[2]}, tip = {s[3], s[4], s[5]};
            half(b, back, tip, new double[] {s[6], s[7], s[8]}, tile, rib, glass, mullion, hall);
            half(b, back, tip, new double[] {s[9], s[10], s[11]}, tile, rib, glass, mullion, hall);
        }
        // The very tips are thinner than a block of a small world. Far away the highest one is all that counts.
        for (double[] s : SHELLS) {
            double back = Math.signum(s[5]-s[2]);
            b.line(s[3], s[4]-1.5, s[5]-back*.8, s[3], s[4]-.1, s[5]-back*.3, tile, s[4] == HEIGHT ? 8 : 2);
        }
        b.line(-28, DECK, 6, -28, HEIGHT-.1, 6, tile, 16, 64);
        b.line(18, DECK, -18, 18, 42, -18, tile, 16, 64);
        return b.build();
    }

    /** One side of a shell: a three-cornered piece of the sphere between foot, tip and the back of the ridge, and what is under it. */
    private static void half(Builder b, double[] back, double[] tip, double[] foot, int tile, int rib, int glass, int mullion, int hall) {
        double[] centre = centre(back, tip, foot);
        double[] mouth = plane(centre, foot, tip, back), rear = plane(centre, foot, back, tip);
        // The upright plane through the ridge, on the foot's side.
        double[] ridge = plane(back, tip, new double[] {back[0], back[1]-10, back[2]}, foot);
        // Level along the glass.
        double[] sill = unit(new double[] {-mouth[2], 0, mouth[0]});
        double[] a = unit(minus(tip, foot)), across = unit(minus(minus(back, foot), scale(a, dot(minus(back, foot), a))));
        double minX = Math.min(foot[0], Math.min(back[0], tip[0]))-6, maxX = Math.max(foot[0], Math.max(back[0], tip[0]))+6;
        double minZ = Math.min(foot[2], Math.min(back[2], tip[2]))-6, maxZ = Math.max(foot[2], Math.max(back[2], tip[2]))+6;
        b.add(minX, maxX, DECK, tip[1]+1, minZ, maxZ, (x, y, z) -> {
            double[] p = {x, y, z};
            if (over(ridge, p) < -.26 || over(mouth, p) < 0 || over(rear, p) < 0) return false;
            double deep = SPHERE - length(minus(p, centre));
            // Set back in the mouth, so that the edge of the shell stands out over the glass.
            return deep >= 0 && (deep <= 2 || over(mouth, p) > 2.5);
        }, (x, y, z) -> {
            double[] p = {x, y, z};
            double deep = SPHERE - length(minus(p, centre));
            // Glass in the mouth, and closed behind and below, where the roof comes down to the podium.
            if (deep > 2) return over(mouth, p) < 3.6 ? Math.floorMod((int) Math.floor(dot(p, sill)), 4) == 0 || Math.floorMod((int) Math.floor(y - DECK), 8) == 7 ? mullion : glass : over(rear, p) < 3 ? tile : hall;
            double[] from = minus(p, foot);
            double angle = Math.toDegrees(Math.atan2(dot(from, across), dot(from, a)));
            return length(from) > 9 && Math.floorMod((int) Math.floor(angle/3.2), 3) == 0 ? rib : tile;
        });
    }

    /** The middle of the sphere through three points, on the far side of the ridge and below. */
    static double[] centre(double[] p, double[] q, double[] r) {
        double[] u = minus(q, p), v = minus(r, p), n = cross(u, v);
        double nn = dot(n, n);
        double[] c = scale(add(scale(cross(n, u), dot(v, v)), scale(cross(v, n), dot(u, u))), 1/(2*nn));
        double h = SPHERE*SPHERE - dot(c, c);
        if (h < 0) throw new IllegalStateException("A shell wider than its sphere: " + Math.sqrt(dot(c, c)));
        n = scale(n, Math.sqrt(h/nn));
        double[] one = add(p, add(c, n)), two = add(p, minus(c, n));
        return one[1] < two[1] ? one : two;
    }

    private static double deck(double x, double z) {
        // Broad steps up from the south, over most of that side.
        double u = x+81, v = z+106, along = (u*84 - v*20)/86.4, from = (u*20 + v*84)/86.4;
        double steps = Math.floor(PAVING + Math.max(0, from-2)*.33);
        return along > 4 && along < 84 ? Math.min(DECK, steps) : DECK;
    }

    /** Whether something mapped here is a piece of the building or stands on its quay. */
    static boolean belongs(double x, double z) { return LandmarkModel.within(QUAY, x, z); }

    private static boolean inside(double x, double z) { return LandmarkModel.within(PODIUM, x, z); }
    private static double edge(double x, double z) { return LandmarkModel.edge(PODIUM, true, x, z); }

    /** A plane through three points as a unit normal and distance, positive on the side of a fourth. */
    private static double[] plane(double[] a, double[] b, double[] c, double[] inside) {
        double[] n = unit(cross(minus(b, a), minus(c, a)));
        double d = -dot(n, a), sign = dot(n, inside) + d < 0 ? -1 : 1;
        return new double[] {n[0]*sign, n[1]*sign, n[2]*sign, d*sign};
    }
    private static double over(double[] plane, double[] p) { return plane[0]*p[0] + plane[1]*p[1] + plane[2]*p[2] + plane[3]; }
    private static double[] minus(double[] a, double[] b) { return new double[] {a[0]-b[0], a[1]-b[1], a[2]-b[2]}; }
    private static double[] add(double[] a, double[] b) { return new double[] {a[0]+b[0], a[1]+b[1], a[2]+b[2]}; }
    private static double[] scale(double[] a, double s) { return new double[] {a[0]*s, a[1]*s, a[2]*s}; }
    private static double dot(double[] a, double[] b) { return a[0]*b[0] + a[1]*b[1] + a[2]*b[2]; }
    private static double length(double[] a) { return Math.sqrt(dot(a, a)); }
    private static double[] unit(double[] a) { return scale(a, 1/length(a)); }
    private static double[] cross(double[] a, double[] b) {
        return new double[] {a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]};
    }
}
