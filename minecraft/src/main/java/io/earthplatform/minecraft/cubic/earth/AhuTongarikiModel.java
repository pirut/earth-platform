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
    private static final double[] HIGH = {5.8, 6.6, 7.2, 5.6, 7.8, 6.2, 8.1, 7.0, 7.6, 8.7, 6.6, 8.2, 6.9, 7.5, 6.0};
    private static final int TOPKNOT = 1;
    /** They are 3 m wide, but only 2.6 m apart: in voxels of a little more than 2 m two of them can already fill what is between them, and are strokes. */
    private static final double THICK = 1.66;

    static LandmarkModel whole() {
        Builder b = new Builder(-86, 86, 0, 15, -8, 20);
        int wall = b.matter(Matter.of(Blocks.POLISHED_BASALT, Blocks.POLISHED_DEEPSLATE, 1)), top = b.matter(Blocks.COBBLESTONE), ramp = b.matter(Matter.of(Blocks.ANDESITE, Blocks.POLISHED_ANDESITE, 1));
        int tuff = b.matter(Matter.thin(Blocks.TUFF, Blocks.POLISHED_TUFF, 8, THICK)), shade = b.matter(Matter.thin(Blocks.DEEPSLATE, Blocks.POLISHED_TUFF, 14, THICK)), still = b.matter(Matter.thin(Blocks.TUFF, Blocks.POLISHED_TUFF, 1, THICK).from(1.5)), scoria = b.matter(Matter.thin(Blocks.RED_TERRACOTTA, Blocks.BRICKS, 40, THICK));
        // The wings, lower, then the platform and its cobbled ramp down towards the land.
        b.add(-86, 86, 0, 2, -4, 20, (x, y, z) -> y < Math.min(2, (17-z)*.22), (x, y, z) -> z < -2.5 ? wall : ramp);
        b.box(-49, 49, 0, TOP, -4.5, 4, top).box(-49, 49, 0, TOP, -4.5, -3, wall);
        b.add(-49, 49, 0, TOP, 4, 20, (x, y, z) -> y < TOP - (z-4)*.27, ramp);
        for (int i = 0; i < HIGH.length; i++) moai(b, (i-7)*APART, HIGH[i], tuff, shade, still);
        double red = (TOPKNOT-7)*APART, crown = TOP + Math.round(HIGH[TOPKNOT]);
        // As wide as the head, laid out as that is.
        b.add(red-2.3, red+2.3, crown, crown+2, -2.3, 2.3, (x, y, z) -> Math.abs(z+x-red) < 1.5*Math.sqrt(2) && Math.abs(z-x+red) < 1.5*Math.sqrt(2), scoria);
        // From afar each is one stroke. Where all fifteen would run into one another every second one is left out, but never this one.
        for (int from = 0; from < 2; from++) for (int i = TOPKNOT-from; i < HIGH.length; i += 2) if (i >= 0) {
            double at = (i-7)*APART;
            b.part(1).line(at, .1, 0, at, TOP + HIGH[i] - .3, 0, tuff, 2, 8);
            // A voxel of 8 m would be a whole red house.
            if (i == TOPKNOT) b.line(at, crown+.1, 0, at, crown+1.7, 0, scoria, 2, 4).line(at, crown+.1, 0, at, crown+1.7, 0, tuff, 8, 8);
        }
        return b.build();
    }

    /**
     * A body with its arms at its sides, and on it a head at least as long: a heavy brow, a long nose, lips that draw back under it,
     * a chin, and long ears. It is laid out in blocks of a metre that it stands across, with its nose along their corners.
     */
    private static void moai(Builder b, double at, double high, int tuff, int shade, int still) {
        int all = (int) Math.round(high), body = all < 9 ? Math.max(2, all-5) : 3, head = all-body;
        // Under its features, a plain block for voxels in which these would only be notches.
        b.add(at-2.8, at+2.8, TOP, TOP+all, -2.8, 2.8, (x, y, z) -> Math.abs(z+x-at) < 1.5*Math.sqrt(2) && Math.abs(z-x+at) < 1.5*Math.sqrt(2), still);
        b.add(at-2.8, at+2.8, TOP, TOP+all, -2.8, 2.8, (x, y, z) -> moai(x-at, y-TOP, z, body, head) > 0, (x, y, z) -> moai(x-at, y-TOP, z, body, head) == 2 ? shade : tuff);
        b.figure(at, 0, 2.8, TOP, 3);
    }
    /** 0 for nothing, 1 for stone and 2 for its shadows. */
    private static int moai(double x, double y, double z, int body, int head) {
        int i = (int) Math.rint((z+x)*Math.sqrt(.5)), j = (int) Math.rint((z-x)*Math.sqrt(.5)), a = Math.max(i, j), c = Math.min(i, j);
        boolean core = a <= 1 && c >= -1 && a-c < 2, ears = a == 1 && c == -1, nose = a == 1 && c == 1;
        if (y < body) return core || ears ? 1 : 0;
        // Down from the crown.
        int row = body + head - 1 - (int) y;
        if (row == 0) return core || ears && head < 6 ? 1 : 0;
        if (row == head-1) return core ? 1 : 0;
        if (row == head-2 && head > 4) return core && !nose || ears ? 1 : 0;
        return row == 1 && a == 1 && c == 0 ? 2 : core || ears ? 1 : 0;
    }
}
