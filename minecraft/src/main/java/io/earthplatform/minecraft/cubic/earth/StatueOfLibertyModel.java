package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

import static io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder.sq;

/**
 * The Statue of Liberty, shaped here from the measures the U.S. National Park Service gives: 46 m from the foot to the tip
 * of the torch, 34 m to the top of the head, an arm of 12.8 m, 10.7 m through the waist, a tablet of 7.2 by 4.1 m.
 */
final class StatueOfLibertyModel {
    private StatueOfLibertyModel() {}

    /** The top of the pedestal above the ground outside the fort, in metres. */
    private static final int PEDESTAL = 47;

    /** Half the width of the pedestal below and above, and how much further its ledges and the courses of its foot come out. */
    private static final double BASE = 9.2, SHAFT = 7.817, LEDGE = .545, COURSE = 1.383;

    // Height, then half width, half depth and the middle of the robe there, ahead of the axis.
    private static final double[][] ROBE = {
            {0, 5.7, 5.2, 0}, {1.5, 5.5, 5.0, 0}, {5, 5.0, 4.5, 0}, {11, 4.7, 4.2, 0}, {17, 4.7, 4.0, 0},
            {21, 4.5, 3.7, 0}, {24, 4.6, 3.5, 0}, {26.5, 4.5, 3.0, 0}, {27.4, 3.4, 2.4, 0}, {28.1, 1.6, 1.5, .1}, {28.6, 1.15, 1.15, .2}
    };

    /** Fort Wood, a star of eleven points, with the corners where OpenStreetMap's outline has them. */
    private static final double[] FORT = {
            35,-35.5, 18,-34.5, 12.5,-48, 4,-39.5, -1.5,-40, -9.5,-48.5, -16.5,-35, -33,-35, -32.5,-18.5, -45,-13, -35,-1.5, -46.5,9.5,
            -33,16.5, -33,36.5, -18,33, .5,52, 19,33, 35,36, 35.5,17, 49,10, 38,-1, 49.5,-13, 35,-19
    };

    static LandmarkModel whole() {
        Builder b = new Builder(-48, 51, -PEDESTAL, 46, -50, 53);
        int granite = b.matter(Matter.of(Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE, 2)), ledge = b.matter(Matter.of(Blocks.CUT_SANDSTONE, Blocks.SMOOTH_SANDSTONE, 2));
        int wall = b.matter(Blocks.STONE_BRICKS), coping = b.matter(Blocks.POLISHED_ANDESITE), terrace = b.matter(Blocks.SMOOTH_STONE), shade = b.matter(Blocks.GRAY_CONCRETE);
        double p = -PEDESTAL;
        // The fort: plain walls with a parapet round a level terrace.
        b.add(-48, 51, p, p+11, -50, 53, (x, y, z) -> LandmarkModel.within(FORT, x, z) && (y < p+10 || LandmarkModel.edge(FORT, true, x, z) < 1.6),
                (x, y, z) -> LandmarkModel.edge(FORT, true, x, z) < 1.6 ? y > p+10 ? coping : wall : y > p+9 ? terrace : wall);
        // The base, in two steps, each with stairs up both ways before and behind it, and a third of plain courses under the
        // pedestal. The pedestal stands 33 degrees to the blocks, where no face can be one flat plane: each is a row of small
        // steps. Every width below puts them in the same places, one course over the other, so that they do not make ribs.
        b.box(-19.7, 19.7, p+10, p+14, -19.7, 19.7, granite);
        stairs(b, p+10, 13.8, 22.4, granite);
        b.box(-BASE - 4*COURSE, BASE + 4*COURSE, p+14, p+18, -BASE - 4*COURSE, BASE + 4*COURSE, granite);
        stairs(b, p+14, 8.9, 14.8, granite);
        // The pedestal, narrower above, with a door below and an open loggia between columns above on each side.
        b.box(-BASE, BASE, p+18, p+26, -BASE, BASE, granite);
        b.box(-SHAFT, SHAFT, p+26, p+44, -SHAFT, SHAFT, granite);
        for (double y : new double[] {p+25, p+31, p+41}) {
            double half = (y == p+25 ? BASE : SHAFT) + LEDGE;
            b.box(-half, half, y, y+1, -half, half, ledge);
        }
        b.add(-10, 10, p+18, p+40, -10, 10, (x, y, z) -> {
            double out = Math.max(Math.abs(x), Math.abs(z)), along = Math.min(Math.abs(x), Math.abs(z));
            if (y < p+22.5) return y > p+18 && along < 1.2 && out > 7.6;
            return y > p+32 && along < 4.6 && Math.abs(along - 1.8) > .6 && out > SHAFT - 2.4;
        }, (x, y, z) -> Math.max(Math.abs(x), Math.abs(z)) > (y < p+22.5 ? 8.4 : SHAFT - 1.4) ? 0 : shade);
        // The gallery round her feet.
        double cornice = SHAFT + .839;
        b.box(-cornice, cornice, p+44, p+47, -cornice, cornice, ledge);
        b.add(-9, 9, p+46, p+47, -9, 9, (x, y, z) -> Math.max(Math.abs(x), Math.abs(z)) < cornice-1 && Math.max(Math.abs(x), Math.abs(z)) > 6.2, 0);
        b.line(0, p, 0, 0, 0, 0, granite, 64);
        figure(b);
        return b.build();
    }

    /** Two flights that meet in the middle, before and behind a step of the base. */
    private static void stairs(Builder b, double y0, double half, double out, int stone) {
        b.add(-half, half, y0, y0+4, -out, out, (x, y, z) -> Math.abs(x) < half && Math.abs(z) < out && y < y0 + Math.min(4, 1 + Math.floor((half-Math.abs(x))/half*4.4)), stone);
    }

    private static void figure(Builder b) {
        // One green all over, and one from afar: what shows her shape is light and shadow. Green wins over the pedestal in a
        // voxel that has both.
        int copper = b.matter(Matter.of(Blocks.WAXED_OXIDIZED_COPPER, Blocks.WAXED_OXIDIZED_COPPER, 16));
        int cut = b.matter(Matter.of(Blocks.WAXED_OXIDIZED_CUT_COPPER, Blocks.WAXED_OXIDIZED_COPPER, 16));
        int slab = b.matter(Matter.of(Blocks.PRISMARINE_BRICKS, Blocks.WAXED_OXIDIZED_COPPER, 16));
        // Bright enough to be seen on the horizon.
        int flame = b.matter(Matter.of(Blocks.GOLD_BLOCK, Blocks.GOLD_BLOCK, 60));
        int light = b.matter(Matter.of(Blocks.SHROOMLIGHT, Blocks.GOLD_BLOCK, 60));

        // The robe, in deep upright folds that stop at the belt.
        b.add(-7, 7, 0, 30, -7, 7, (x, y, z) -> inRobe(x, y, z, 0), (x, y, z) -> y < 21.5 && folds(x, y, z) < -.35 && !inRobe(x, y, z, .9) ? cut : copper);
        // The mantle: over the left shoulder, across the body to the right hip, and down from the left arm.
        b.add(-7, 6, 8, 28, -7, 7, (x, y, z) -> y > mantle(x) - 3.4 && y < mantle(x) && inRobe(x, y, z, -.7), (x, y, z) -> y < mantle(x) - 2.4 ? cut : copper);
        b.limb(-4.6, 22, 1.2, 1.9, -4.9, 8, .6, 1.6, (x, y, z) -> copper);
        // The left foot under the hem, on the broken chain.
        b.ball(-1.8, .4, 5.2, 1.3, 1.0, 1.4, (x, y, z) -> copper);

        // The left arm, bent, and the tablet it holds. That lies along the blocks, so that it is one flat slab.
        b.limb(-4.0, 26.0, 0, 1.9, -5.9, 21.2, .6, 1.7, (x, y, z) -> copper);
        b.limb(-5.9, 21.2, .6, 1.6, -5.0, 20.6, 4.0, 1.1, (x, y, z) -> copper);
        b.slab(-5.6, 3.9, 2.05, .5, 90+57, 19, 26.2, slab);

        // The right arm, raised and out to the side, clear of the crown, with its wide sleeve, and the torch.
        b.limb(4.0, 26.2, 0, 2.0, 5.8, 31.2, .3, 1.6, (x, y, z) -> copper);
        b.limb(5.8, 31.0, .3, 1.35, TORCH, 39.3, 1.0, .95, (x, y, z) -> copper);
        b.limb(TORCH, 38.3, 1.0, .7, TORCH, 41, 1.0, 1.0, (x, y, z) -> copper);
        b.add(4, 11, 40.7, 41.9, -2, 4, (x, y, z) -> Math.hypot(x-TORCH, z-1.0) <= 1.7 + (y-40.7)*.4, copper);
        b.add(4, 11, 42, 46, -2, 4, (x, y, z) -> Math.hypot(x-TORCH, z-1.0) <= (y < 43.4 ? 1.35 + (y-42)*.15 : 1.6*(46.2-y)/2.8),
                (x, y, z) -> y < 43 && Math.hypot(x-TORCH, z-1.0) < .8 ? light : flame);

        // The head on its neck, too small for a face, and the crown with its seven rays.
        b.limb(0, 27.5, .1, 1.15, 0, 30, .2, 1.15, (x, y, z) -> copper);
        b.ball(0, 31.3, .2, 1.75, 2.6, 1.95, (x, y, z) -> copper);
        b.add(-2.5, 2.5, CROWN-1, CROWN+1, -2.5, 3, (x, y, z) -> Math.hypot(x, z-.2) <= 2.3, copper);
        // Like the tablet they stand along the blocks, or they would run into one another. On her right side that is a little
        // behind the arm.
        for (double[] ray : RAYS) for (int side = -1; side <= 1; side += 2) {
            double from = side*ray[0], to = side*ray[2];
            b.line(from*.839, ray[1], .3 - from*.545, to*.839, ray[3], .3 - to*.545, copper, 2);
        }
        b.line(0, .2, 0, 0, 33.6, 0, copper, 16);
        // One voxel is all of her from here on, and as high as the torch.
        b.line(0, .2, 0, 0, 45.9, 0, copper, 32, 64);
        b.line(5.8, 31.0, .3, TORCH, 41.8, 1.0, copper, 16);
        b.line(4.4, 27.5, .1, 5.8, 31.0, .3, copper, 16);
        b.line(TORCH, 42.1, 1.0, TORCH, 45.8, 1.0, flame, 16);
    }

    /** The torch stands this far to her right. */
    private static final double TORCH = 7.8;
    /** The middle of the band of her crown. */
    private static final double CROWN = 33;
    /** Its seven rays, one side of them: how far from the middle and how high each begins and ends. */
    private static final double[][] RAYS = {{0, 34, 0, 38.4}, {1, 34, 2.1, 37.8}, {2, 33.8, 4.1, 36.4}, {2.3, 33.1, 5.8, 34.2}};

    /** The upper edge of the mantle. */
    private static double mantle(double x) { return 15 + (4.5-x)*1.25; }

    /** Deeper towards the hem, none above the belt. */
    private static double folds(double x, double y, double z) {
        double a = Math.atan2(x, z);
        return y > 21.5 ? 0 : Math.sin(a*9 + Math.sin(y*.16)*.8);
    }

    private static boolean inRobe(double x, double y, double z, double deeper) {
        int i = 0;
        while (i < ROBE.length-2 && y > ROBE[i+1][0]) i++;
        double[] a = ROBE[i], c = ROBE[i+1];
        double t = Math.clamp((y-a[0])/(c[0]-a[0]), 0, 1);
        double depth = y < 21.5 ? .35*folds(x, y, z)*Math.min(1, (21.5-y)/6) : 0;
        double rx = a[1] + t*(c[1]-a[1]) + depth - deeper, rz = a[2] + t*(c[2]-a[2]) + depth - deeper;
        return rx > 0 && rz > 0 && sq(x/rx) + sq((z - a[3] - t*(c[3]-a[3]))/rz) <= 1;
    }
}
