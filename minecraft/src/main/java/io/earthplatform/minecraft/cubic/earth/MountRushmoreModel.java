package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

import static io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder.sq;

/**
 * The four heads of Mount Rushmore, shaped here from the measures the U.S. National Park Service gives: 18 m from chin to
 * crown, noses of 6 m and Washington's a little more, mouths 5.5 m and eyes 3.4 m wide. Heights count from the ridge behind
 * them, which is where the model is held. The elevation data has a slope there and not a wall, so the model brings the cliff
 * the heads are cut from, and the rubble that was blasted off it, both as far as they stand out from that slope.
 */
final class MountRushmoreModel {
    private MountRushmoreModel() {}

    private static final double CHIN = -24, HEAD = 18;
    /** Washington, Jefferson, Roosevelt and Lincoln: middle, how far out, the way they look from square, and how much lower, in whole blocks, so that a mouth is one row of them. */
    private static final double[][] HEADS = {{11, 28, 6, 0}, {-4, 23, 5, 1}, {-18, 19, 2, 2}, {-33, 22.5, -16, 1}};
    private static final int WASHINGTON = 0, JEFFERSON = 1, ROOSEVELT = 2, LINCOLN = 3;

    static LandmarkModel whole() {
        Builder b = new Builder(-58, 36, -62, 8, -14, 62);
        // Weathered granite is a light gray, paler where flakes have come off it, and dark only in its cracks and where water runs down.
        int rock = b.matter(Matter.of(Blocks.ANDESITE, Blocks.ANDESITE, 2)), pale = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.ANDESITE, 2)), fresh = b.matter(Matter.of(Blocks.DIORITE, Blocks.SMOOTH_STONE, 1));
        int crack = b.matter(Matter.of(Blocks.TUFF, Blocks.ANDESITE, 1)), stained = b.matter(Matter.of(Blocks.STONE, Blocks.ANDESITE, 1));
        int rubble = b.matter(Matter.of(Blocks.COBBLESTONE, Blocks.ANDESITE, 1));
        // Freshly cut granite is far paler than what has weathered.
        int face = b.matter(Matter.of(Blocks.POLISHED_DIORITE, Blocks.POLISHED_DIORITE, 6)), soft = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.SMOOTH_STONE, 7)), shade = b.matter(Matter.of(Blocks.POLISHED_ANDESITE, Blocks.SMOOTH_STONE, 8));
        LandmarkModel.Paint weathered = (x, y, z) -> {
            if (cracked(x, y, z)) return crack;
            double streak = Math.sin(x*.9 + Math.sin(y*.21)*1.6) + .5*Math.sin(x*2.3 + 1), flake = flake(x, y);
            return streak > 1.25 ? stained : flake > .75 ? fresh : flake > -.15 ? pale : rock;
        };
        // The rubble, at the slope that blasted rock comes to rest at: blocks of the same granite, some of them as large as a hut.
        b.add(-58, 36, -62, -13, 8, 62, (x, y, z) -> y < rubble(x, z) + boulder(x, z), (x, y, z) -> {
            if (y > rubble(x, z) - .5 && boulder(x, z) > 0) return flake(x*3, z*3) > 0 ? fresh : pale;
            return Math.sin(x*1.7 + z*.6)*Math.sin(z*1.3 - x*.4) > .25 ? rock : Math.sin(x*.8 - z*1.9) > .55 ? pale : Math.sin(x*1.1 + z*2.3) > .8 ? stained : rubble;
        });
        b.add(-58, 36, -48, 8, -14, 40, (x, y, z) -> y < top(x, z) && z < wall(x) + Math.max(0, CHIN-y)*.2 + Math.sin(x*.55 + y*.3)*.7 - (cracked(x, y, z) ? 1 : 0), weathered);
        chest(b, face, soft, shade);
        for (int i = 0; i < HEADS.length; i++) head(b, i, face, soft, shade);
        afar(b);
        return b.yard(MountRushmoreModel::yard).build();
    }

    /**
     * What tells four heads from one pale rock in voxels of 2 to 8 m, where a feature is hardly larger than a voxel and the paler matter
     * would win: the rock between two heads, which is no darker than the cliff round them, and in voxels of 2 m the shadow under each brow. In
     * larger ones that would be half a face. Neither changes where the stone is.
     */
    private static void afar(Builder b) {
        int gap = b.matter(Matter.thin(Blocks.STONE, Blocks.COBBLESTONE, 1, 1)), eye = b.matter(Matter.thin(Blocks.POLISHED_ANDESITE, Blocks.POLISHED_ANDESITE, 1, 1));
        for (int i = 1; i < HEADS.length; i++) {
            double x = (HEADS[i-1][0] + HEADS[i][0])/2, z = wall(x), front = Math.max(HEADS[i-1][1], HEADS[i][1]) + 4, low = CHIN - 1, high = CHIN + HEAD - 3.5;
            // As far out as the cheek of the one that stands further forward, or that would hide it.
            for (double out = z-3; out <= Math.max(z+4, front); out++) {
                b.line(x, low, out, x, high, out, gap, 2, 8);
                // Jefferson's cheek is turned over this one.
                if (i == ROOSEVELT) b.line(x+1.2, low, out, x+1.2, high, out, gap, 4, 4);
            }
        }
        for (int i = 0; i < HEADS.length; i++) {
            double[] h = HEADS[i];
            double turn = Math.toRadians(h[2]), sin = Math.sin(turn), cos = Math.cos(turn), y = CHIN - h[3] + 11;
            for (int s = -1; s <= 1; s += 2) {
                double u = s*3.3, out = surface(i, u, 11) - .3, in = out - 3.5;
                b.line(h[0] + u*cos + out*sin, y, h[1] - u*sin + out*cos, h[0] + u*cos + in*sin, y, h[1] - u*sin + in*cos, eye, 2, 2);
            }
        }
    }

    /** Granite splits along steep joints a few metres apart and along fewer level ones, none of them quite straight. */
    private static boolean cracked(double x, double y, double z) {
        double steep = x + Math.sin(y*.23 + x*.1)*1.4 + Math.sin(y*.07)*2 + (z-20)*.15, level = y + Math.sin(x*.19)*1.8 + Math.sin(x*.47 + 2)*.8;
        int plate = (int) Math.floor(steep/5.5), storey = (int) Math.floor(level/7.5 + (plate*7 % 5)*.21);
        boolean upright = steep - plate*5.5 < 1.15 && Math.sin(plate*2.7 + y*.16) > -.55;
        return upright || level/7.5 + (plate*7 % 5)*.21 - storey < .14 && Math.sin(plate*1.9 + storey*2.3) > -.2;
    }
    /** How freshly a place on the cliff has flaked, from about -1.5 to 1.5. */
    private static double flake(double x, double y) { return Math.sin(x*.42 + Math.sin(y*.33)*1.3) * Math.cos(y*.37 + x*.13) + .5*Math.sin(x*1.3 + y*.9); }
    /** How high a single block lies over the rest of the rubble, or nothing. */
    private static double boulder(double x, double z) {
        double best = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            int cx = (int) Math.floor(x/7) + i, cz = (int) Math.floor(z/7) + j, pick = Math.floorMod(cx*73 + cz*151 + cx*cz*31, 11);
            if (pick > 4) continue;
            double mx = (cx + .3 + pick*.1)*7, mz = (cz + .7 - pick*.09)*7, size = 1.1 + pick*.38;
            if (Math.max(Math.abs(x-mx + (z-mz)*.35), Math.abs(z-mz - (x-mx)*.35)) < size*.75) best = Math.max(best, size*.95);
        }
        return z > wall(x) + 4 ? best : 0;
    }

    /** How far out the wall between and behind the heads is. To both sides it goes back into the mountain. */
    private static double wall(double x) {
        double out = HEADS[3][1];
        if (x >= HEADS[0][0]) out = HEADS[0][1];
        else for (int i = 1; i < 4; i++) if (x >= HEADS[i][0]) {
            double t = (x-HEADS[i][0])/(HEADS[i-1][0]-HEADS[i][0]);
            out = HEADS[i][1] + t*(HEADS[i-1][1]-HEADS[i][1]);
            break;
        }
        return out + 1 - Math.max(0, x-17)*1.3 - Math.max(0, -40-x)*1.3 + Math.sin(x*.41)*.8;
    }
    /** The top of the cliff: over the hair of the heads it goes on up and back to the ridge. */
    private static double top(double x, double z) {
        double back = wall(x) - z;
        return -5.5 + Math.min(back, 16)*.45 + Math.sin(x*.37 + z*.21)*1.2 + Math.sin(x*.9)*.5 - Math.max(0, 2-z)*.8 - Math.max(0, x-17)*.5 - Math.max(0, -40-x)*.7;
    }
    /** Its slope is that of the ground there, a few metres higher, and less so before Washington's chest and towards its ragged edges. */
    private static double rubble(double x, double z) {
        double out = z - 23 - Math.clamp(x+12, 0, 24)*.3, side = Math.max(0, x-18) + Math.max(0, -40-x);
        return CHIN + 2.5 - out*.98 - Math.max(0, 13-Math.abs(x-HEADS[0][0]))*.2 - side*.7 - Math.max(0, z-40)*.22
                + Math.sin(x*.8 + z*.5)*.7 + Math.sin(x*.31 - z*.9)*.6 + Math.sin(x*.23 + z*.17 + 1)*1.1;
    }

    /** The rubble runs out into the slope below and to both sides, or it would end in a wall there. What is carved stands in it. */
    private static double yard(double x, double z) {
        double edge = Math.min((61-z)/24, Math.min((x+57)/14, (35-x)/11)) + Math.sin(x*.27 + z*.1)*.06;
        return edge >= 1 || z < wall(x) + 9 || chest(x, rubble(x, z) + .3, z) ? Double.NaN : Math.clamp(edge, 0, 1);
    }

    /**
     * Washington's chest with the lapels of his coat, which is as far as they got. It leans back into the slope and ends in rough
     * rock. Jefferson has no more than a collar.
     */
    private static void chest(Builder b, int face, int soft, int shade) {
        double middle = HEADS[0][0];
        b.add(middle-16, middle+14, CHIN-20, CHIN+1, 14, 60, MountRushmoreModel::chest, (x, y, z) -> {
            double u = Math.abs(x-middle), down = CHIN+1-y;
            // Neckcloth, then the two lapels that part downwards, and the folds beside them.
            if (down < 3) return u < 4 ? shade : soft;
            if (down < 8 && u < 2.6 - (down-3)*.3) return face;
            double lapel = u - (down-3)*.42;
            return lapel < .6 ? soft : lapel < 4.4 ? face : lapel < 5.4 ? shade : down > 15 + Math.sin(x)*1.5 ? soft : face;
        });
        double x1 = HEADS[1][0];
        b.add(x1-7, x1+7, CHIN-7, CHIN+1, 12, 36, (x, y, z) -> Math.abs(x-x1) < 6 && z < HEADS[1][1] + 3.5 + Math.max(0, CHIN-y)*.7 - sq((x-x1)/6)*3, soft);
    }

    private static boolean chest(double x, double y, double z) {
        double u = Math.abs(x-HEADS[0][0]), down = CHIN+1-y, half = down < 4 ? 5 + down*.6 : Math.min(13, 7.4 + (down-4)*1.5) - Math.max(0, down-13 + Math.sin(x*.7)*2)*1.2;
        return down > 0 && down < 21 && u < half && z < HEADS[0][1] + 5 + Math.max(0, down-1)*.98 - sq(u/half)*3.5 - Math.max(0, down-15 + Math.sin(x*.9)*2)*1.6;
    }

    private static void head(Builder b, int who, int face, int soft, int shade) {
        double[] h = HEADS[who];
        double turn = Math.toRadians(h[2]), sin = Math.sin(turn), cos = Math.cos(turn), chin = CHIN - h[3];
        b.add(h[0]-13, h[0]+13, chin-5, chin+HEAD+.5, h[1]-14, h[1]+14, (x, y, z) -> {
            double u = (x-h[0])*cos - (z-h[1])*sin, w = (x-h[0])*sin + (z-h[1])*cos;
            return w < surface(who, u, y-chin) && w > -12;
        }, (x, y, z) -> {
            double a = Math.abs((x-h[0])*cos - (z-h[1])*sin), v = y-chin;
            return switch (part(who, a, v)) { case 0 -> face; case 1 -> soft; default -> shade; };
        });
    }

    /** What a place on a face is of: 0 is skin, 1 is hair or a soft shadow, 2 a deeper one. */
    private static int part(int who, double a, double v) {
        if (v < 0) return a < 3 ? 2 : 1;
        if (who == ROOSEVELT) {
            // Of his glasses only the lower rims and a piece at each temple were cut. The mustache hangs over his mouth, whose line shows under it.
            if (v > 9 && v < 10 && a > 1.4 && a < 5 || v >= 10 && v < 12.2 && a >= 4.8 && a < 5.8) return 1;
            if (mustache(a, v)) return 1;
            if (v > 4 && v < 5 && a < 2.6) return 2;
        }
        // Under the brow it is darkest, and lighter on the ball of the eye below.
        if (v > 10 && v < 12.2 && a > 1.6 && a < 4.8) return v > 11 ? 2 : a > 2.4 && a < 3.9 ? 0 : 1;
        if (who != ROOSEVELT && v > 4 && v < 5 && a < 2.8) return 2;
        if (who == LINCOLN && (v < 3.2 || a > 4.3 && v < 9.5 || a > 3.4 && v < 5)) return 2;
        // Beside the nose, and under it.
        double side = 1 + (13-v)*.13;
        if (v > 6 && v < 9 && a > side && a < side+1) return 1;
        if (v > hairline(who, a)) return 1;
        return switch (who) {
            // The rolls of a wig, the waves over his ears, and short hair.
            case WASHINGTON -> a > 5.4 && v > 2.5 ? v < 3.5 || v > 7 && v < 8 ? 2 : 1 : 0;
            case JEFFERSON -> a > 5.2 && v > 5.5 ? 1 : 0;
            default -> a > 5.6 && v > 9 ? 1 : 0;
        };
    }

    private static boolean mustache(double a, double v) { return v > 5 && v < 7 && a < (v < 6 ? 4.4 : 3.2); }

    private static double hairline(int who, double a) {
        return switch (who) {
            case WASHINGTON -> 15.4 - a*.2;
            case JEFFERSON -> 15 - a*.45;
            case ROOSEVELT -> 15.8 - a*.3;
            default -> 14.8 - a*.15;
        };
    }

    /** How far the stone of a head comes out, across it and up from its chin. */
    private static double surface(int who, double u, double v) {
        double a = Math.abs(u), wide = switch (who) { case WASHINGTON -> 6.9; case JEFFERSON -> 6.7; case ROOSEVELT -> 7; default -> 6.2; };
        // Narrower at the jaw, and round at the crown.
        double half = v < 0 ? 4.6 : v < 7 ? wide*(.7 + .3*Math.sin(Math.min(1, v/7)*Math.PI/2)) : v > 13 ? wide*Math.sqrt(Math.max(.02, 1 - sq((v-13)/5.6))) : wide;
        if (who == WASHINGTON && v > 2 && v < 12) half = 7.2;
        if (a >= half) return -99;
        double out = 5.6*Math.pow(1 - Math.pow(a/half, 3), .5);
        if (v > 14) out -= sq((v-14)/4)*2.6;
        if (v < 0) return out - 3.4;
        // Jefferson looks up a little.
        if (who == JEFFERSON) out += (8-v)*.13;
        if (v >= 12 && v < 13.6 && a < 5) out += .9;
        if (v > 9.8 && v < 12 && a > 1.4 && a < 4.8) out -= who == LINCOLN ? 1.7 : 1.2;
        if (who == ROOSEVELT && v > 9 && v < 12.2 && a > 1.4 && a < 5.8 && (v < 10 || a > 4.8)) out += .7;
        if (v > 3 && v < 9 && a > 2.8) out -= who == LINCOLN ? 1.2 : who == ROOSEVELT ? 0 : .5;
        // The nose, from between the brows down to its tip.
        double tip = who == WASHINGTON ? 6 : 6.4;
        if (v > tip && v < 13 && a < .9 + (13-v)*.12) out += .8 + (13-v)/(13-tip)*2.5;
        // Lips and chin, a mustache, a beard.
        if (v > 3 && v <= 4 && a < 2.4) out += .5;
        if (v >= 5 && v < 6.2 && a < 2.4) out += .4;
        if (v > .3 && v < 3 && a < 2.6) out += 1;
        if (who == ROOSEVELT && mustache(a, v)) out += 1.2;
        if (who == LINCOLN && (v < 3.2 || a > 4.3 && v < 9.5 || a > 3.4 && v < 5)) out += 1;
        return out;
    }
}
