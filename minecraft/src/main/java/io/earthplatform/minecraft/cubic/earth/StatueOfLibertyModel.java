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
    static final int PEDESTAL = 47;

    // Height, then half width, half depth and the middle of the robe there, ahead of the axis.
    private static final double[][] ROBE = {
            {0, 5.7, 5.2, 0}, {1.5, 5.5, 5.0, 0}, {5, 5.0, 4.5, 0}, {11, 4.7, 4.2, 0}, {17, 4.7, 4.0, 0},
            {21, 4.5, 3.7, 0}, {24, 4.6, 3.5, 0}, {26.5, 4.5, 3.0, 0}, {27.8, 3.6, 2.4, 0}, {28.8, 2.0, 1.8, .1}, {29.6, 1.45, 1.45, .2}
    };

    static LandmarkModel figure() {
        Builder b = new Builder(-10, 10, 0, 46, -8, 9, false);
        figure(b);
        return b.build();
    }

    /** With a fort and a pedestal of its own, for where the map's are not drawn. */
    static LandmarkModel whole() {
        Builder b = new Builder(-52, 52, -PEDESTAL, 46, -52, 52, true);
        int granite = b.matter(Blocks.SMOOTH_SANDSTONE), dark = b.matter(Blocks.STONE_BRICKS), shade = b.matter(Blocks.GRAY_CONCRETE);
        double p = -PEDESTAL;
        // Fort Wood: a star of eleven points, of which eight or so are left at this size.
        b.add(-50, 50, p, p+10, -50, 50, (x, y, z) -> Math.hypot(x, z) <= 40 + 9*Math.abs(star(Math.atan2(x, z))), dark);
        b.box(-20, 20, p+10, p+14, -20, 20, granite);
        b.box(-14, 14, p+14, p+18, -14, 14, granite);
        b.add(-10, 10, p+18, p+44, -10, 10, (x, y, z) -> Math.max(Math.abs(x), Math.abs(z)) <= 9.4 - (y-p-18)*.055, (x, y, z) -> {
            // The loggia: a dark row of openings on each side.
            double side = Math.min(Math.abs(x), Math.abs(z));
            return y > p+30 && y < p+38 && side < 5 && Math.floorMod((int) Math.floor(side + 1), 3) != 2 ? shade : granite;
        });
        b.box(-8.7, 8.7, p+43.5, p+47, -8.7, 8.7, granite);
        b.line(0, p, 0, 0, 0, 0, granite, 64);
        figure(b);
        return b.build();
    }

    private static double star(double angle) {
        double t = (angle/(2*Math.PI) + 1)*11 % 1;
        return Math.max(0, 1 - Math.abs(t-.5)*2);
    }

    private static void figure(Builder b) {
        // Green wins over the pedestal in a voxel that has both.
        int copper = b.matter(Matter.of(Blocks.WAXED_OXIDIZED_COPPER, Blocks.WAXED_OXIDIZED_COPPER, 16));
        int cut = b.matter(Matter.of(Blocks.WAXED_OXIDIZED_CUT_COPPER, Blocks.WAXED_OXIDIZED_COPPER, 16));
        int fold = b.matter(Matter.of(Blocks.PRISMARINE_BRICKS, Blocks.PRISMARINE_BRICKS, 16)), shade = b.matter(Matter.of(Blocks.DARK_PRISMARINE, Blocks.DARK_PRISMARINE, 16));
        // Bright enough to be seen on the horizon.
        int flame = b.matter(Matter.of(Blocks.GOLD_BLOCK, Blocks.GOLD_BLOCK, 60));
        int light = b.matter(Matter.of(Blocks.SHROOMLIGHT, Blocks.GOLD_BLOCK, 60));

        // The robe, in deep upright folds that stop at the belt.
        b.add(-7, 7, 0, 30, -7, 7, (x, y, z) -> inRobe(x, y, z, 0), (x, y, z) -> {
            double wave = folds(x, y, z);
            return inRobe(x, y, z, .9) ? copper : wave < -.35 && y < 21.5 ? shade : wave > .7 ? fold : copper;
        });
        // The mantle: over the left shoulder, across the body to the right hip, and down from the left arm.
        b.add(-7, 6, 8, 28.5, -7, 7, (x, y, z) -> y > 15 + (4.5-x)*1.25 - 3.4 && y < 15 + (4.5-x)*1.25 && inRobe(x, y, z, -.7),
                (x, y, z) -> Math.floorMod((int) Math.floor((y - (4.5-x)*1.25)*1.0), 3) == 0 ? fold : copper);
        b.limb(-4.6, 22, 1.2, 1.9, -4.9, 8, .6, 1.6, (x, y, z) -> Math.floorMod((int) Math.floor(z), 3) == 0 ? fold : copper);
        // The left foot under the hem, on the broken chain.
        b.ball(-1.8, .4, 5.2, 1.3, 1.0, 1.4, (x, y, z) -> copper);

        // The left arm, bent, and the tablet it holds.
        b.limb(-4.0, 26.0, 0, 1.9, -5.9, 21.2, .6, 1.7, (x, y, z) -> copper);
        b.limb(-5.9, 21.2, .6, 1.6, -5.0, 20.6, 4.6, 1.1, (x, y, z) -> copper);
        double slant = Math.toRadians(35), sin = Math.sin(slant), cos = Math.cos(slant);
        b.add(-9.5, -1, 18.5, 28, -1, 8, (x, y, z) -> {
            double u = (x+5.6)*cos + (z-3.9)*sin, w = -(x+5.6)*sin + (z-3.9)*cos + (y-22.6)*.12;
            return Math.abs(u) <= 2.07 && Math.abs(w) <= .75 && Math.abs(y-22.6) <= 3.6;
        }, (x, y, z) -> {
            double u = (x+5.6)*cos + (z-3.9)*sin, w = -(x+5.6)*sin + (z-3.9)*cos + (y-22.6)*.12;
            // Four lines of writing, on a tablet lighter than the robe.
            return w > .1 && Math.abs(u) < 1.4 && Math.abs(y-22.6) < 2.6 && Math.floorMod((int) Math.floor(y), 2) == 0 ? shade : fold;
        });

        // The right arm, raised, with its wide sleeve, and the torch.
        b.limb(3.6, 26.2, 0, 2.2, 5.0, 31.5, .3, 1.9, (x, y, z) -> Math.floorMod((int) Math.floor(y), 3) == 0 ? fold : copper);
        b.limb(5.0, 31.0, .3, 1.55, 6.0, 39.3, 1.0, 1.0, (x, y, z) -> copper);
        b.limb(6.1, 38.3, 1.0, .7, 6.2, 41, 1.0, 1.0, (x, y, z) -> cut);
        b.add(3, 9, 40.7, 41.9, -2, 4, (x, y, z) -> Math.hypot(x-6.2, z-1.0) <= 1.7 + (y-40.7)*.4, copper);
        b.add(3, 9, 42, 46, -2, 4, (x, y, z) -> Math.hypot(x-6.2, z-1.0) <= (y < 43.4 ? 1.35 + (y-42)*.15 : 1.6*(46.2-y)/2.8),
                (x, y, z) -> y < 43 && Math.hypot(x-6.2, z-1.0) < .8 ? light : flame);

        // The head: hair to the sides and behind, eyes in shade, and the crown with its seven rays.
        b.limb(0, 28, 0, 1.6, 0, 30.5, .3, 1.4, (x, y, z) -> copper);
        b.ball(0, 31.6, .1, 2.2, 2.9, 2.3, (x, y, z) -> z < -.2 || Math.abs(x) > 1.6 ? cut : copper);
        b.ball(0, 30.6, -2.0, 1.3, 1.3, 1.2, (x, y, z) -> cut);
        b.box(-.5, .5, 30.4, 32, 1.9, 2.9, copper);
        b.box(-1.5, -.5, 31, 32, 1.0, 2.6, shade);
        b.box(.5, 1.5, 31, 32, 1.0, 2.6, shade);
        b.add(-3.4, 3.4, 32.5, 34.5, -3, 3.6, (x, y, z) -> Math.hypot(x, z-.2) <= 2.5 + (y-32.5)*.3, (x, y, z) -> fold);
        for (int i = -3; i <= 3; i++) {
            double a = Math.toRadians(i*27.0), sx = Math.sin(a), sy = Math.cos(a);
            b.line(sx*2.2, 33.6 + sy*.6, .9, sx*6.4, 33.6 + sy*4.6, 1.4 + sy*.6, copper, 2);
        }
        b.line(0, .2, 0, 0, 33.6, 0, copper, 16);
        // One voxel is all of her from here on, and as high as the torch.
        b.line(0, .2, 0, 0, 45.9, 0, copper, 32, 64);
        b.line(5.0, 31.0, .3, 6.2, 41.8, 1.0, copper, 16);
        b.line(4.4, 27.5, .1, 5.0, 31.0, .3, copper, 16);
        b.line(6.2, 42.1, 1.0, 6.2, 45.8, 1.0, flame, 16);
    }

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
