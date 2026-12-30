package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

import static io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder.sq;

/** Christ the Redeemer, shaped here from published measures: a figure of 30 m on a pedestal of 8 m, 28 m from hand to hand, a head of 3.75 m. */
final class ChristTheRedeemerModel {
    private ChristTheRedeemerModel() {}

    static final int PEDESTAL = 8;

    // Height over the pedestal, then half width and half depth of the robe.
    private static final double[][] ROBE = {
            {0, 3.9, 3.3}, {1, 3.7, 3.1}, {6, 3.3, 2.8}, {13, 3.2, 2.6}, {18, 3.4, 2.6}, {22, 3.7, 2.5}, {24.4, 3.3, 2.1}, {25.6, 1.9, 1.6}, {26.4, 1.3, 1.3}
    };

    static LandmarkModel whole() {
        Builder b = new Builder(-15, 15, 0, 38, -11, 11, true);
        int stone = b.matter(Matter.of(Blocks.SMOOTH_QUARTZ, Blocks.SMOOTH_QUARTZ, 2)), fold = b.matter(Blocks.POLISHED_DIORITE);
        int granite = b.matter(Blocks.POLISHED_DEEPSLATE), paving = b.matter(Blocks.STONE_BRICKS);
        b.add(-11, 11, 0, 1, -11, 11, (x, y, z) -> Math.hypot(x, z) <= 10.5, paving);
        b.box(-5, 5, 0, 2, -5, 5, granite);
        b.box(-4.5, 4.5, 2, 7, -4.5, 4.5, granite);
        b.box(-5, 5, 7, 8, -5, 5, granite);

        double p = PEDESTAL;
        b.add(-5, 5, p, p+26.5, -4, 4, (x, y, z) -> inRobe(x, y-p, z, 0), (x, y, z) -> {
            double wave = folds(x, y-p, z);
            return inRobe(x, y-p, z, .8) ? stone : wave < -.3 ? fold : stone;
        });
        // The mantle over the left shoulder, falling across to the right.
        b.add(-5, 5, p+6, p+25, -4, 4, (x, y, z) -> {
            double edge = p + 12 - x*2.6;
            return y < edge && y > edge - 2.2 && inRobe(x, y-p, z, -.3);
        }, (x, y, z) -> y - (p + 12 - x*2.6) < -1.4 ? fold : stone);
        // Arms held out level, sleeves hanging, hands flat.
        for (int side = -1; side <= 1; side += 2) {
            int s = side;
            b.add(-14, 14, p+15, p+26, -3, 3, (x, y, z) -> {
                double u = x*s;
                if (u < 2 || u > 10.9) return false;
                double t = (u-2)/8.9, high = p + 24.3 - t*.9, low = p + 17.6 + 2.6*Math.sqrt(t) + t*.6, half = 2.2 - t*.85;
                return y <= high && y >= low && sq(z/half) + sq((y - (high+low)/2)/((high-low)/2 + .4)) <= 1.25;
            }, (x, y, z) -> {
                double u = x*s;
                return Math.floorMod((int) Math.floor(u), 3) == 0 && y < p+21.5 ? fold : stone;
            });
            b.box(s > 0 ? 10.5 : -14, s > 0 ? 14 : -10.5, p+21.4, p+23.1, -.9, 1.0, stone);
            b.line(0, p+22.5, 0, s*13.9, p+22.4, 0, stone, 16);
        }
        // The head, bowed a little, with long hair and a beard.
        b.limb(0, p+25, 0, 1.4, 0, p+27, .3, 1.2, (x, y, z) -> stone);
        b.ball(0, p+28.1, .4, 1.75, 1.95, 1.8, (x, y, z) -> z < 0 || Math.abs(x) > 1.2 ? fold : stone);
        b.limb(0, p+27.6, -1.0, 1.5, 0, p+25.4, -1.2, 1.7, (x, y, z) -> fold);
        b.ball(0, p+26.7, 1.5, .9, 1.0, .8, (x, y, z) -> fold);
        b.line(0, 0, 0, 0, p, 0, granite, 64);
        b.line(0, p, 0, 0, p+29.8, 0, stone, 64);
        return b.build();
    }

    private static double folds(double x, double y, double z) { return Math.sin(Math.atan2(x, z)*6 + 1 + Math.sin(y*.2)*.5); }

    private static boolean inRobe(double x, double y, double z, double deeper) {
        int i = 0;
        while (i < ROBE.length-2 && y > ROBE[i+1][0]) i++;
        double[] a = ROBE[i], c = ROBE[i+1];
        double t = Math.clamp((y-a[0])/(c[0]-a[0]), 0, 1), depth = y < 16 ? .25*folds(x, y, z) : 0;
        double rx = a[1] + t*(c[1]-a[1]) + depth - deeper, rz = a[2] + t*(c[2]-a[2]) + depth - deeper;
        return rx > 0 && rz > 0 && sq(x/rx) + sq(z/rz) <= 1;
    }
}
