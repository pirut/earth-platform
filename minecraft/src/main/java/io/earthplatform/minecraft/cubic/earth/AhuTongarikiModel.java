package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/**
 * Ahu Tongariki: fifteen moai of 5.6 to 8.7 m on a platform of about 100 m, whose wall towards the sea is 4 m high. They look
 * inland. The range of heights is published; which of them has which is an estimate, but for the tallest and the one with a
 * topknot, the second from the right as one looks at them.
 */
final class AhuTongarikiModel {
    private AhuTongarikiModel() {}

    private static final double TOP = 4, APART = 5.6;
    /** From the statues' own left to their right. */
    private static final double[] HIGH = {6.2, 6.6, 6.9, 5.6, 7.4, 6.4, 7.8, 7.1, 7.6, 8.7, 7.3, 7.9, 6.8, 7.2, 6.0};

    static LandmarkModel whole() {
        Builder b = new Builder(-86, 86, 0, 15, -8, 20);
        int wall = b.matter(Matter.of(Blocks.POLISHED_BASALT, Blocks.DEEPSLATE, 1)), top = b.matter(Blocks.COBBLESTONE), ramp = b.matter(Blocks.ANDESITE);
        int tuff = b.matter(Matter.of(Blocks.TUFF, Blocks.TUFF, 8)), shade = b.matter(Matter.of(Blocks.DEEPSLATE, Blocks.TUFF, 14)), scoria = b.matter(Matter.of(Blocks.RED_TERRACOTTA, Blocks.RED_TERRACOTTA, 12));
        // The wings, lower, then the platform and its cobbled ramp down towards the land.
        b.add(-86, 86, 0, 2, -4, 20, (x, y, z) -> y < Math.min(2, (17-z)*.22), (x, y, z) -> z < -2.5 ? wall : ramp);
        b.box(-49, 49, 0, TOP, -4.5, 4, top).box(-49, 49, 0, TOP, -4.5, -3, wall);
        b.add(-49, 49, 0, TOP, 4, 20, (x, y, z) -> y < TOP - (z-4)*.27, ramp);
        for (int i = 0; i < HIGH.length; i++) moai(b, (i-7)*APART, HIGH[i], i == 1, tuff, shade, scoria);
        return b.build();
    }

    private static void moai(Builder b, double at, double high, boolean topknot, int tuff, int shade, int scoria) {
        double head = high*.45, neck = TOP + high - head, half = Math.max(1.5, high*.22), front = Math.max(1.1, high*.15);
        // A body with its arms at its sides, then a long head: broad brow, deep eyes, a long nose and a jutting chin.
        b.add(at-3, at+3, TOP, neck, -3, 3, (x, y, z) -> Math.abs(x-at) < half && z > -front && z < front + (y < TOP+1 ? .5 : 0), tuff);
        double wide = Math.max(1.25, half*.8), brow = neck + head*.7, chin = neck + head*.22;
        b.add(at-3, at+3, neck, neck+head, -3, 4, (x, y, z) -> {
            double out = y > brow ? front + .6 : y < chin ? front + .6 : front - .2;
            if (Math.abs(x-at) < .6 && y > chin+.4) out = front + 1.1;
            return Math.abs(x-at) < wide && z > -front && z < out;
        }, (x, y, z) -> y > brow-1.2 && y < brow && Math.abs(x-at) >= .5 && z > front - 1.3 ? shade : tuff);
        if (topknot) b.add(at-2, at+2, TOP+high, TOP+high+2, -2, 2, (x, y, z) -> Math.hypot(x-at, z) < 1.6, scoria);
        double up = TOP + high;
        b.line(at, 0, 0, at, up-.1, 0, tuff, 8);
        if (topknot) b.line(at, up+.1, 0, at, up+1.9, 0, scoria, 4);
    }
}
