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
    /** Washington, Jefferson, Roosevelt and Lincoln: middle, how far out, the way they look from square, and how much lower. */
    private static final double[][] HEADS = {{11, 28, 6, 0}, {-4, 23, 12, .5}, {-18, 19, 2, 1.5}, {-33, 22.5, -16, 1}};
    private static final int WASHINGTON = 0, JEFFERSON = 1, ROOSEVELT = 2, LINCOLN = 3;

    static LandmarkModel whole() {
        Builder b = new Builder(-58, 36, -62, 8, -14, 62);
        int rock = b.matter(Blocks.STONE), rough = b.matter(Matter.of(Blocks.ANDESITE, Blocks.STONE, 1)), stained = b.matter(Matter.of(Blocks.TUFF, Blocks.STONE, 1));
        int rubble = b.matter(Matter.of(Blocks.COBBLESTONE, Blocks.ANDESITE, 1));
        // Freshly cut granite is far paler than what has weathered.
        int face = b.matter(Matter.of(Blocks.POLISHED_DIORITE, Blocks.POLISHED_DIORITE, 6)), soft = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.SMOOTH_STONE, 7)), shade = b.matter(Matter.of(Blocks.POLISHED_ANDESITE, Blocks.POLISHED_ANDESITE, 8));
        LandmarkModel.Paint weathered = (x, y, z) -> {
            // Dark water stains run down it.
            double streak = Math.sin(x*.9 + Math.sin(y*.21)*1.6) + .5*Math.sin(x*2.3 + 1);
            return streak > .95 ? stained : streak < -.5 ? rough : rock;
        };
        // The rubble, at the slope that blasted rock comes to rest at.
        b.add(-58, 36, -62, -16, 8, 62, (x, y, z) -> y < rubble(x, z), (x, y, z) -> Math.sin(x*1.7 + z*.6)*Math.sin(z*1.3 - x*.4) > .25 ? rough : Math.sin(x*.8 - z*1.9) > .7 ? rock : rubble);
        b.add(-58, 36, -48, 8, -14, 40, (x, y, z) -> y < top(x, z) && z < wall(x) + Math.max(0, CHIN-y)*.2 + Math.sin(x*.55 + y*.3)*.7, weathered);
        chest(b, face, soft, shade);
        for (int i = 0; i < HEADS.length; i++) head(b, i, face, soft, shade);
        return b.yard(MountRushmoreModel::yard).build();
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
        // Under the brow it is darkest, and lighter on the ball of the eye below.
        if (who == ROOSEVELT) {
            // His glasses: only the bridge and the rims were cut, and the eyes do the rest.
            if (v >= 11 && v < 12.2 && a < 4.8) return 2;
            if (v > 8.8 && v < 11 && a > 1.4 && a < 5 && (v < 9.8 || a > 4)) return 1;
            if (v > 4.6 && v < 6.8 && a < 4.2 - Math.abs(v-5.2)*.5) return 2;
        } else if (v > 10 && v < 12.2 && a > 1.6 && a < 4.8) return v > 11 ? 2 : a > 2.4 && a < 3.9 ? 0 : 1;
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
        double a = Math.abs(u), wide = switch (who) { case WASHINGTON -> 6.9; case JEFFERSON -> 6.5; case ROOSEVELT -> 6.7; default -> 6.2; };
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
        if (who == ROOSEVELT && v > 8.8 && v < 12.2 && a > .9 && a < 5 && (v < 9.8 || a > 4)) out += v < 9.8 ? .7 : 1.9;
        if (v > 3 && v < 9 && a > 2.8) out -= who == LINCOLN ? 1.2 : who == ROOSEVELT ? 0 : .5;
        // The nose, from between the brows down to its tip.
        double tip = who == WASHINGTON ? 6 : 6.4;
        if (v > tip && v < 13 && a < .9 + (13-v)*.12) out += .8 + (13-v)/(13-tip)*2.5;
        // Lips and chin, a mustache, a beard.
        if (v > 3 && v <= 4 && a < 2.4) out += .5;
        if (v >= 5 && v < 6.2 && a < 2.4) out += .4;
        if (v > .3 && v < 3 && a < 2.6) out += 1;
        if (who == ROOSEVELT && v > 4.6 && v < 6.8 && a < 4.2 - Math.abs(v-5.2)*.5) out += 1.3;
        if (who == LINCOLN && (v < 3.2 || a > 4.3 && v < 9.5 || a > 3.4 && v < 5)) out += 1;
        return out;
    }
}
