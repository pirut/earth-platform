package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/**
 * Christ the Redeemer, shaped here from published measures: a figure of 30 m on a pedestal of 8 m, 28 m from hand to hand, a
 * head of 3.75 m. The terraces round it are an estimate, made to fit a summit that is steep in front. Height 0 is the paving
 * round the pedestal.
 */
final class ChristTheRedeemerModel {
    private ChristTheRedeemerModel() {}

    static final int PEDESTAL = 8;
    /** How far the rock under the terraces is drawn. Where the ground lies lower still, more of the same goes down to it. */
    static final int FLOOR = -14;

    // Height over the pedestal, then half width and half depth of the robe.
    private static final double[][] ROBE = {
            {0, 4.7, 3.9}, {1.5, 4.5, 3.6}, {5, 3.9, 3.0}, {10, 3.5, 2.6}, {15, 3.4, 2.5}, {20, 3.6, 2.5}, {23, 3.6, 2.2}, {24.2, 3.0, 1.9}, {25.1, 1.6, 1.5}
    };

    /** The terraces: half width, back, front and height of the paving. */
    private static final double[][] TERRACES = {{8, -7.5, 8, 0}, {6, 7, 14, -4}};

    static LandmarkModel whole() {
        Builder b = new Builder(-16, 16, FLOOR, 38, -20, 22);
        // Shades hardly darker than the stone, and from afar he is of one colour.
        int stone = b.matter(Matter.of(Blocks.SMOOTH_QUARTZ, Blocks.SMOOTH_QUARTZ, 2)), fold = b.matter(Matter.of(Blocks.CALCITE, Blocks.SMOOTH_QUARTZ, 2));
        summit(b);
        int granite = b.matter(Blocks.POLISHED_DEEPSLATE);
        b.box(-5, 5, 0, 2, -5, 5, granite);
        b.box(-4.5, 4.5, 2, 7, -4.5, 4.5, granite);
        b.box(-5, 5, 7, 8, -5, 5, granite);

        double p = PEDESTAL;
        // The robe falls in upright folds, deeper towards the hem.
        b.add(-6, 6, p, p+25.1, -5, 5, (x, y, z) -> inRobe(x, y-p, z, 0), (x, y, z) -> y < p+17 && folds(x, z) < -.4 && !inRobe(x, y-p, z, 1) ? fold : stone);
        // The mantle lies over it, from the left shoulder down to the right hip.
        b.add(-5, 5, p+7, p+23, 0, 5, (x, y, z) -> y > hem(x) + p && inRobe(x, y-p, z, -.9) && Math.abs(x) < 3.7,
                (x, y, z) -> y < hem(x) + p + 1 ? fold : stone);
        for (int side = -1; side <= 1; side += 2) {
            int s = side;
            // The arms are held out level. The sleeves hang from them, widest at the body, and once more at the wrist.
            b.add(-11, 11, p+14, p+25, -3, 3, (x, y, z) -> {
                double u = x*s;
                if (u < 2 || u > 10.6) return false;
                double high = p + 24.1 - (u-2)*.13, low = p + (u < 8 ? 15.5 + 5.2*Math.sqrt((u-2)/6) : 20.7 - (u-8)*.65), half = 2.1 - (u-2)*.09;
                return y <= high && y >= low && Math.abs(z) <= half*(y < high-1 ? 1 : .75);
            }, (x, y, z) -> x*s > 9.6 && y < p+20.4 ? fold : stone);
            b.box(s > 0 ? 10 : -12.6, s > 0 ? 12.6 : -10, p+21, p+23, -.7, .7, stone);
            b.box(s > 0 ? 12 : -14, s > 0 ? 14 : -12, p+22, p+23, -.7, .7, stone);
            b.line(0, p+22.5, 0, s*13.9, p+22.5, 0, stone, 16);
        }
        // The head, bowed a little on a slim neck, with hair down to it behind and a beard.
        b.box(-.6, .6, p+24.5, p+26.6, -.6, .9, stone);
        b.box(-1.5, 1.5, p+26, p+29, -1.5, 1.5, stone);
        b.box(-1.0, 1.0, p+29, p+30, -1.0, 1.2, stone);
        b.box(-1.5, 1.5, p+26, p+29, -1.6, -.5, fold);
        b.box(-.6, .6, p+25, p+26, -1.6, -.5, fold);
        b.box(-.6, .6, p+26, p+28, 1.4, 2.4, stone);
        b.line(0, 0, 0, 0, p, 0, granite, 64);
        b.line(0, p, 0, 0, p+29.8, 0, stone, 64);
        return b.build();
    }

    /** Two small terraces with railings on the rock, with stairs between them and down behind. */
    private static void summit(Builder b) {
        int rock = b.matter(Blocks.STONE), seam = b.matter(Matter.of(Blocks.ANDESITE, Blocks.STONE, 1));
        int wall = b.matter(Blocks.STONE_BRICKS), paving = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.STONE_BRICKS, 1)), railing = b.matter(Matter.of(Blocks.STONE_BRICK_WALL, Blocks.STONE_BRICKS, 1));
        // Rough, and wider the farther down, as the summit is.
        b.add(-16, 16, FLOOR, 0, -20, 22, (x, y, z) -> {
            double rough = Math.sin(x*.9 + z*.35)*.7 + Math.sin(z*.8 - x*.45 + 2)*.7 + Math.sin(y*.9 + x*.5)*.4;
            for (double[] t : TERRACES) {
                double out = Math.hypot(Math.max(0, Math.abs(x) - t[0]), Math.max(0, Math.max(t[1]-z, z-t[2])));
                if (y < t[3] - 1.5 - Math.max(0, out - .4)*2.2 + (out > .4 ? rough : 0)) return true;
            }
            return false;
        }, (x, y, z) -> Math.sin(x*.7 + y*1.3) + Math.sin(z*.8 - y*.9 + 1) > .75 ? seam : rock);
        for (double[] t : TERRACES) {
            b.box(-t[0], t[0], t[3]-3, t[3], t[1], t[2], wall);
            b.box(-t[0]+1, t[0]-1, t[3]-1, t[3], t[1]+1, t[2]-1, paving);
            b.add(-t[0], t[0], t[3], t[3]+1, t[1], t[2], (x, y, z) -> Math.abs(x) > t[0]-1 || z < t[1]+1 || z > t[2]-1, railing);
        }
        // Down to the lower one, between its railing and the higher terrace's.
        b.box(-6, 6, -4, 1, 8, 9, 0);
        b.box(-6, -5, -4, -3, 8, 9, railing);
        b.box(5, 6, -4, -3, 8, 9, railing);
        flight(b, 7, 1, 4, 1.5, wall);
        flight(b, -6.5, -1, 11, 2, wall);
    }

    /** Steps down from the railing of the highest terrace, which is open there. */
    private static void flight(Builder b, double from, int way, int steps, double half, int stone) {
        b.box(-half, half, 0, 1, Math.min(from, from+way), Math.max(from, from+way), 0);
        for (int k = 1; k <= steps; k++) {
            double z = from + way*k;
            b.box(-half, half, -k, 0, Math.min(z, z+way), Math.max(z, z+way), 0);
            b.box(-half, half, FLOOR, -k, Math.min(z, z+way), Math.max(z, z+way), stone);
        }
    }

    /** The lower edge of the mantle in front. */
    private static double hem(double x) { return 13.5 - x*1.5; }

    private static double folds(double x, double z) { return Math.cos(Math.atan2(x, z)*8); }

    private static boolean inRobe(double x, double y, double z, double deeper) {
        int i = 0;
        while (i < ROBE.length-2 && y > ROBE[i+1][0]) i++;
        double[] a = ROBE[i], c = ROBE[i+1];
        double t = Math.clamp((y-a[0])/(c[0]-a[0]), 0, 1), depth = y < 17 ? .5*folds(x, z)*Math.min(1, (17-y)/8) : 0;
        double rx = a[1] + t*(c[1]-a[1]) + depth - deeper, rz = a[2] + t*(c[2]-a[2]) + depth - deeper;
        // Squarer than round, as a robe is that falls from level arms.
        return rx > 0 && rz > 0 && Math.pow(Math.abs(x)/rx, 2.6) + Math.pow(Math.abs(z)/rz, 2.6) <= 1;
    }
}
