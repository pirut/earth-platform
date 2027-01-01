package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/**
 * Tokyo Tower: 333 m of lattice on four legs, 88 m from one to the next. It is orange up to the top of its main deck, and
 * painted in seven equal bands of orange and white from there. Its taper follows OpenStreetMap's outlines of its sections. The
 * decks are about 120 and 223.55 m over its own ground; the 150 and 250 m its operator gives count from the sea.
 */
final class TokyoTowerModel {
    private TokyoTowerModel() {}

    private static final double HEIGHT = 333, DECK = 119, DECK_TOP = 131, UPPER = 219, UPPER_TOP = 229, BAND = (HEIGHT-DECK_TOP)/7;
    /** Height, then half the distance between the legs. */
    private static final double[][] TAPER = {{0, 44}, {20, 35.5}, {40, 28.8}, {53, 25}, {66, 20.6}, {77, 17}, {88, 15}, {106, 12.4}, {120, 11}, {150, 8.6}, {190, 6}, {220, 4.3}, {253, 3}, {258, 1.5}, {301, 1}, {333, .4}};

    static LandmarkModel whole() {
        Builder b = new Builder(-48, 48, 0, HEIGHT, -48, 48);
        int orange = b.matter(Matter.thin(Blocks.ORANGE_CONCRETE, Blocks.ORANGE_CONCRETE, 12, 1.8)), white = b.matter(Matter.thin(Blocks.WHITE_CONCRETE, Blocks.WHITE_CONCRETE, 8, 1.8));
        // Full walls and floors, which would outweigh the lattice from afar.
        int panel = b.matter(Blocks.WHITE_CONCRETE);
        int wall = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.SMOOTH_STONE, 1)), roof = b.matter(Blocks.SMOOTH_STONE), glass = b.matter(Matter.of(Blocks.GRAY_STAINED_GLASS, Blocks.GRAY_CONCRETE, 1)), pier = b.matter(Blocks.SMOOTH_STONE);
        // The building between the legs, five floors of it.
        b.box(-22, 22, 0, 20, -30, 30, wall).box(-22, 22, 19, 20, -30, 30, roof);
        b.add(-22, 22, 0, 18, -30, 30, (x, y, z) -> y % 4 > 1.5 && (Math.abs(x) > 21 || Math.abs(z) > 29) && Math.floorMod((int) Math.floor(x+z), 6) > 0, glass);
        LandmarkModel.Paint paint = (x, y, z) -> band(y, orange, white);

        // The legs, each a thick corner post, and rings and crosses between them on every side.
        for (int sx = -1; sx <= 1; sx += 2) for (int sz = -1; sz <= 1; sz += 2) {
            b.box(sx*44-3.5, sx*44+3.5, 0, 3, sz*44-3.5, sz*44+3.5, pier);
            for (int i = 0; i+1 < TAPER.length; i++) {
                double y0 = TAPER[i][0], r0 = TAPER[i][1], y1 = TAPER[i+1][0], r1 = TAPER[i+1][1], thick = y0 < 40 ? 2.1 : y0 < 106 ? 1.5 : y0 < 190 ? 1.1 : .8;
                b.limb(sx*r0, y0, sz*r0, thick, sx*r1, y1, sz*r1, thick, paint);
                split(b, sx*r0, y0, sz*r0, sx*r1, y1, sz*r1, orange, white, 1, y0 < 120 ? 16 : 4);
            }
        }
        // Arches between the feet, then ever smaller panels up to the mast.
        for (double y = 40; y < 250; ) {
            double r = half(y), next = Math.min(250, y + Math.max(6, r*.95));
            // Nothing crosses where a deck is.
            sides(b, y, next, orange, white);
            y = next;
        }
        for (int s = -1; s <= 1; s += 2) for (int t = 0; t < 2; t++) {
            double[] last = null;
            for (int k = 0; k <= 12; k++) {
                double a = Math.PI*k/12, along = -Math.cos(a)*half(12), up = 12 + Math.sin(a)*26, out = s*half(up);
                double[] at = t == 0 ? new double[] {along, up, out} : new double[] {out, up, along};
                if (last != null) split(b, last[0], last[1], last[2], at[0], at[1], at[2], orange, white, 1, 2);
                last = at;
            }
        }
        // The shaft of the lifts, up the middle, of gray steel. The deck keeps the daylight off it, so it has lamps, a few to a floor.
        int steel = b.matter(Matter.of(Blocks.LIGHT_GRAY_CONCRETE, Blocks.SMOOTH_STONE, 1)), lamp = b.matter(Matter.of(Blocks.SEA_LANTERN, Blocks.SMOOTH_STONE, 1));
        b.box(-2.5, 2.5, 20, DECK, -2.5, 2.5, wall);
        b.add(-2.5, 2.5, 20, DECK, -2.5, 2.5, (x, y, z) -> Math.abs(x) > 1.5 && Math.abs(z) > 1.5 || y % 8 < 1, steel);
        b.add(-2.5, 2.5, 20, DECK, -2.5, 2.5, (x, y, z) -> Math.min(Math.abs(x), Math.abs(z)) < .75 && y % 8 >= 4 && y % 8 < 5, lamp);
        b.line(0, 20, 0, 0, DECK, 0, wall, 8, 16);
        // So far away that its legs are one with it, all of it is orange.
        b.line(0, .1, 0, 0, HEIGHT*.36, 0, orange, 32, 64);
        split(b, 0, 120, 0, 0, HEIGHT-.2, 0, orange, white, 1, 64);

        deck(b, 14.5, DECK, DECK_TOP, panel, glass, roof);
        deck(b, 6.2, UPPER, UPPER_TOP, panel, glass, roof);
        // The mast.
        b.add(-3, 3, 253, HEIGHT, -3, 3, (x, y, z) -> Math.max(Math.abs(x), Math.abs(z)) < Math.max(.8, half(y)), paint);
        return b.bands(DECK_TOP, HEIGHT, 7, orange, white).build();
    }

    /** Two floors with windows all round, wider than the tower. */
    private static void deck(Builder b, double half, double low, double high, int white, int glass, int roof) {
        b.add(-half, half, low, high, -half, half, (x, y, z) -> Math.max(Math.abs(x), Math.abs(z)) < half && Math.abs(x)+Math.abs(z) < half*1.72, (x, y, z) -> {
            boolean rim = Math.max(Math.abs(x), Math.abs(z)) > half-1.2 || Math.abs(x)+Math.abs(z) > half*1.72-1.6;
            double up = y-low, floor = (high-low)/2;
            return up > high-low-1 ? roof : rim && up % floor > floor*.35 && up % floor < floor*.85 ? glass : white;
        });
    }

    private static void sides(Builder b, double y0, double y1, int orange, int white) {
        double r0 = half(y0), r1 = half(y1);
        int coarsest = y0 < 120 ? 2 : 4;
        for (int s = -1; s <= 1; s += 2) {
            for (int d = -1; d <= 1; d += 2) {
                split(b, -d*r0, y0, s*r0, d*r1, y1, s*r1, orange, white, 1, coarsest);
                split(b, s*r0, y0, -d*r0, s*r1, y1, d*r1, orange, white, 1, coarsest);
            }
            split(b, -r0, y0, s*r0, r0, y0, s*r0, orange, white, 1, coarsest);
            split(b, s*r0, y0, -r0, s*r0, y0, r0, orange, white, 1, coarsest);
        }
    }

    /** A strut in the paint of the bands it goes through. */
    private static void split(Builder b, double x0, double y0, double z0, double x1, double y1, double z1, int orange, int white, int finest, int coarsest) {
        double from = 0;
        while (from < 1) {
            double y = y0 + from*(y1-y0), edge = DECK_TOP + (Math.max(-1, Math.floor((y-DECK_TOP)/BAND + 1e-6)) + 1)*BAND, to = y1 > y0 ? Math.min(1, (edge-y0)/(y1-y0)) : 1;
            b.line(x0 + from*(x1-x0), y, z0 + from*(z1-z0), x0 + to*(x1-x0), y0 + to*(y1-y0), z0 + to*(z1-z0), band(y1 > y0 ? y+.01 : y, orange, white), finest, coarsest);
            from = to;
        }
    }

    private static int band(double y, int orange, int white) { return y < DECK_TOP || ((int) ((y-DECK_TOP)/BAND) & 1) == 0 ? orange : white; }

    private static double half(double y) {
        int i = 0;
        while (i < TAPER.length-2 && y > TAPER[i+1][0]) i++;
        double t = (y-TAPER[i][0])/(TAPER[i+1][0]-TAPER[i][0]);
        return TAPER[i][1] + t*(TAPER[i+1][1]-TAPER[i][1]);
    }
}
