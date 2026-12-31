package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

import static io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder.sq;

/**
 * The four heads of Mount Rushmore, shaped here from the measures the U.S. National Park Service gives: 18 m from chin to
 * crown, noses of 6 m and Washington's a little more, mouths 5.5 m and eyes 3.4 m wide. Heights count from the ridge behind
 * them, which is where the model is held; the rock they are cut from goes down the face as far as the cliff does.
 */
final class MountRushmoreModel {
    private MountRushmoreModel() {}

    private static final double CHIN = -24, HEAD = 18;
    /** Washington, Jefferson, Roosevelt and Lincoln: middle, how far out, the way they look from square, and how much lower. */
    private static final double[][] HEADS = {{10.5, 21.5, 6, 0}, {-3.5, 15.5, 12, 1}, {-17.5, 10, 0, 1.5}, {-33, 14.5, -16, 1}};
    private static final int WASHINGTON = 0, JEFFERSON = 1, ROOSEVELT = 2, LINCOLN = 3;

    static LandmarkModel whole() {
        Builder b = new Builder(-46, 26, -60, -4, -6, 36);
        int rock = b.matter(Blocks.STONE), rough = b.matter(Matter.of(Blocks.ANDESITE, Blocks.STONE, 1));
        int face = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.SMOOTH_STONE, 6)), shade = b.matter(Matter.of(Blocks.COBBLED_DEEPSLATE, Blocks.COBBLED_DEEPSLATE, 7)), hair = b.matter(Matter.of(Blocks.POLISHED_ANDESITE, Blocks.POLISHED_ANDESITE, 6));
        // The cliff they come out of: back to the ridge, and further out the lower it gets.
        b.add(-46, 26, -60, -7, -6, 36, (x, y, z) -> {
            double out = out(x), top = -9 - Math.max(0, z-out+9)*.8 + Math.sin(x*.7)*1.2;
            return y < top && z < out - 3 + Math.max(0, CHIN+1-y)*.34 + Math.sin(x*.55 + y*.3)*1.1;
        }, (x, y, z) -> Math.sin(x*.9 + Math.sin(y*.4)*2) > .55 ? rough : rock);
        // The lapels of Washington's coat, which is as far as they got. Out as far as the real cliff is there, or it would be inside it.
        b.add(-1, 22, CHIN-19, CHIN-2, 8, 32, (x, y, z) -> {
            double u = x-10.5, down = CHIN-2-y;
            return Math.abs(u) < 7 + Math.min(12, down)*.3 && z < 25 + Math.min(4.5, down*.45) - sq(u/9)*3;
        }, (x, y, z) -> {
            double down = CHIN-2-y, lapel = Math.abs(x-10.5) - (6.5 - down*.45);
            return down < 13.5 && Math.abs(lapel) < 1.1 ? face : Math.abs(lapel+1.6) < .5 && down < 11 ? hair : rock;
        });
        for (int i = 0; i < HEADS.length; i++) head(b, i, face, shade, hair);
        return b.build();
    }

    /** How far out the row of heads is at a place along it. */
    private static double out(double x) {
        if (x >= HEADS[0][0]) return HEADS[0][1] - (x-HEADS[0][0])*.6;
        for (int i = 1; i < 4; i++) if (x >= HEADS[i][0]) {
            double t = (x-HEADS[i][0])/(HEADS[i-1][0]-HEADS[i][0]);
            return HEADS[i][1] + t*(HEADS[i-1][1]-HEADS[i][1]);
        }
        return HEADS[3][1] - (HEADS[3][0]-x)*.6;
    }

    private static void head(Builder b, int who, int face, int shade, int hair) {
        double[] h = HEADS[who];
        double turn = Math.toRadians(h[2]), sin = Math.sin(turn), cos = Math.cos(turn), chin = CHIN - h[3];
        b.add(h[0]-11, h[0]+11, chin-3, chin+HEAD, h[1]-12, h[1]+12, (x, y, z) -> {
            double u = (x-h[0])*cos - (z-h[1])*sin, w = (x-h[0])*sin + (z-h[1])*cos;
            return w < surface(who, u, y-chin) && w > -11;
        }, (x, y, z) -> {
            double u = Math.abs((x-h[0])*cos - (z-h[1])*sin), v = y-chin;
            if (v > 10.3 && v < 12.1 && u > 1.7 && u < 4.3) return shade;
            if (v > 4.2 && v < 5.1 && u < 2.7) return shade;
            // The shadows beside a nose and under it.
            double side = 1 + (13-v)*.13;
            if (v > 6.4 && v < 10.3 && u > side && u < side+.9 || v > 5.6 && v < 6.4 && u < 1.9) return hair;
            // Glasses are only hinted at in the stone too: the bridge and the rims.
            if (who == ROOSEVELT && v > 5.1 && v < 7 && u < 3.4) return hair;
            if (who == LINCOLN && (v < 3.4 || u > 4.7 && v < 9)) return hair;
            return v > hairline(who, u) || u > 5.6 && v > 8.5 ? hair : face;
        });
    }

    private static double hairline(int who, double u) {
        return switch (who) {
            case WASHINGTON -> 15.8 - u*.35;
            case JEFFERSON -> 15.2 - u*.75;
            case ROOSEVELT -> 16 - u*.3;
            default -> 15.2 - u*.2;
        };
    }

    /** How far the stone of a head comes out, across it and up from its chin. */
    private static double surface(int who, double u, double v) {
        double a = Math.abs(u), wide = who == LINCOLN ? 6 : who == JEFFERSON ? 6.7 : 6.4;
        // The skull and the jaw.
        double round = v > 9 ? Math.sqrt(Math.max(0, 1 - sq((v-9)/9.6))) : 1 - sq((9-v)/9)*.28;
        if (v < 0) round = .72 + v*.13;
        double across = 1 - sq(a/(wide*Math.max(.05, Math.min(1, round*1.06))));
        if (across <= 0) return -99;
        double out = 6*Math.pow(across, .42)*Math.pow(round, .5);
        // Brow, eyes, cheeks.
        if (v > 12.2 && v < 14 && a < 5) out += .9;
        if (v > 10 && v <= 12.2 && a > 1.4 && a < 4.8) out -= 1.5;
        if (v > 5 && v < 10 && a > 3) out -= who == LINCOLN ? 1.5 : .4;
        // The nose, from between the brows down to its tip.
        double tip = 6.4;
        if (v > tip && v < 13 && a < 1 + (13-v)*.13) out += .7 + (13-v)/(13-tip)*2.5;
        // Mouth and chin.
        if (v > 3.4 && v <= 4.2 && a < 2.4) out += .5;
        if (v > 5.1 && v < 6.2 && a < 2.4) out += who == ROOSEVELT ? 1.3 : .4;
        if (v > .3 && v < 3 && a < 2.4) out += who == LINCOLN ? 1.4 : 1;
        return out;
    }
}
