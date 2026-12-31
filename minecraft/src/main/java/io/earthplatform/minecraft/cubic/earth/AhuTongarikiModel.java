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
        int tuff = b.matter(Matter.of(Blocks.TUFF, Blocks.TUFF, 8)), shade = b.matter(Matter.of(Blocks.DEEPSLATE, Blocks.TUFF, 8)), scoria = b.matter(Matter.of(Blocks.RED_TERRACOTTA, Blocks.RED_TERRACOTTA, 12));
        // The wings, lower, then the platform and its cobbled ramp down towards the land.
        b.add(-86, 86, 0, 2, -4, 20, (x, y, z) -> y < Math.min(2, (17-z)*.22), (x, y, z) -> z < -2.5 ? wall : ramp);
        b.box(-49, 49, 0, TOP, -4.5, 4, top).box(-49, 49, 0, TOP, -4.5, -3, wall);
        b.add(-49, 49, 0, TOP, 4, 20, (x, y, z) -> y < TOP - (z-4)*.27, ramp);
        for (int i = 0; i < HIGH.length; i++) moai(b, (i-7)*APART, HIGH[i], i == 1, tuff, shade, scoria);
        return b.build();
    }

    private static void moai(Builder b, double at, double high, boolean topknot, int tuff, int shade, int scoria) {
        double head = high*.4, neck = TOP + high - head, half = high*.2;
        // A body with its arms at its sides, then a long head: broad brow, deep eyes, a long nose and a jutting chin.
        b.add(at-3, at+3, TOP, neck, -3, 3, (x, y, z) -> {
            double t = (y-TOP)/(neck-TOP), w = half*(t < .8 ? 1 + t*.12 : 1.1 - (t-.8)*1.6);
            return Math.abs(x-at) < w && z > -high*.13 && z < high*.13 + (t < .45 ? .35 : 0);
        }, tuff);
        double wide = half*.78;
        b.add(at-3, at+3, neck, neck+head, -3, 3.5, (x, y, z) -> {
            double t = (y-neck)/head, w = wide*(t < .2 ? .9 : 1), front = high*.13 + (t > .74 ? .75 : t < .2 ? .7 : .1);
            boolean nose = Math.abs(x-at) < .5 && t > .3 && t < .8;
            return Math.abs(x-at) < w && z > -high*.11 && z < (nose ? high*.13 + 1.1 : front);
        }, (x, y, z) -> {
            double t = (y-neck)/head;
            return t > .58 && t < .74 && Math.abs(x-at) >= .5 && z > 0 ? shade : tuff;
        });
        if (topknot) b.add(at-2, at+2, TOP+high, TOP+high+1.9, -2, 2, (x, y, z) -> Math.hypot(x-at, z) < 1.4, scoria);
        double up = TOP + high + (topknot ? 1.9 : 0);
        b.line(at, 0, 0, at, TOP+high-.1, 0, tuff, 8);
        if (topknot) b.line(at, TOP+high+.1, 0, at, up-.1, 0, scoria, 4);
    }
}
