package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/**
 * The three great pyramids of Giza as they are today: x east, z north. Khufu's is 230.3 m wide, was 146.6 m high and has lost
 * all but 138.5 m; Khafre's is 215.3 m wide and 136.4 of 143.5 m high, with its casing left on the top quarter; Menkaure's is
 * 102.2 by 104.6 m, 61 of 65 m, with granite round its foot and a breach in its north side.
 * The queens' pyramids beside them are as wide as OpenStreetMap has them. How much is left of their height is an estimate.
 */
final class GizaModel {
    private GizaModel() {}

    /** Two metres of height to a step, about two courses of stone. */
    private static final double COURSE = 2;

    static LandmarkModel khufu() {
        double half = 115.15, full = 146.6, high = 138.5;
        Builder b = new Builder(-116, 116, 0, high, -116, 116);
        int stone = b.matter(Blocks.SANDSTONE), worn = b.matter(Matter.of(Blocks.CUT_SANDSTONE, Blocks.SANDSTONE, 1)), smooth = b.matter(Matter.of(Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE, 2));
        b.add(-116, 116, 0, high, -116, 116, (x, y, z) -> stepped(x, y, z, half, half, full), (x, y, z) -> worn(x, y, z, half, half, full) ? worn : stone);
        // The old way in, 17 m up the north side and 7.3 m east of its middle. The stones before it are gone, so it lies at the back of
        // a niche, under two pairs of great blocks that lean on each other to take the weight off it.
        double at = 7, back = 97.5;
        b.add(1, 14, 15, 25, back, 116, (x, y, z) -> z > back && Math.abs(x-at) < 4.8 + Math.sin(y*1.7 + x)*.5 - Math.max(0, y-21)*.4, 0);
        for (int pair = 0; pair < 2; pair++) {
            double foot = 17 + pair*2, out = pair == 0 ? 2 : 3;
            b.add(2, 13, 15, 25, back, back+3, (x, y, z) -> {
                double a = Math.rint(Math.abs(x-at)), up = foot + 3 - a;
                return z < back+out && a < 4 && y > up && y < up + 1;
            }, smooth);
        }
        // The passage itself is only about a metre wide. It is walled up a few blocks further in.
        b.add(6, 8, 15, 18, back-4, back+1, (x, y, z) -> Math.abs(x-at) < .5 && y < 17, 0);
        // The one people use, that was broken in 7 m up and in the middle.
        b.add(-3, 3, 6, 10, 103, 116, (x, y, z) -> Math.abs(x) < (z > 107 ? 1.6 : .7) + Math.sin(y*2 + z)*.3 && y < (z > 107 ? 9 : 8.4), 0);
        return b.build();
    }

    static LandmarkModel khafre() {
        double half = 107.65, full = 143.5, high = 136.4, casing = 100;
        // It goes on a little under its own foot: the plateau is lower on its east side.
        Builder b = new Builder(-109, 109, -6, high, -163, 109);
        int stone = b.matter(Blocks.SANDSTONE), worn = b.matter(Matter.of(Blocks.CUT_SANDSTONE, Blocks.SANDSTONE, 1)), smooth = b.matter(Matter.of(Blocks.SMOOTH_QUARTZ, Blocks.SMOOTH_QUARTZ, 2)), granite = b.matter(Matter.of(Blocks.POLISHED_GRANITE, Blocks.SANDSTONE, 1));
        // The ground before the south side, where the elevation data has a part of the pyramid, and the ruin of a small one on it.
        int sand = b.matter(Blocks.SAND);
        b.add(-100, 72, -6, 9, -163, -100, (x, y, z) -> y < court(x, z), sand).yard(GizaModel::yard);
        for (int i = 0; i < 3; i++) b.box(-9+i*2, 12-i*2, -3, 2+i*1.5, -159+i*2, -133-i*2, stone);
        b.add(-109, 109, -6, high, -109, 109, (x, y, z) -> {
            double out = Math.max(Math.abs(x), Math.abs(z));
            if (y < 0) return out < half;
            // The casing stands out over the rough stone it has fallen from.
            return cased(x, y, z, casing) ? out < half*(1-y/full) : stepped(x, y, z, half-1.6, half-1.6, full*(half-1.6)/half) || y < 1.5 && out < half;
        }, (x, y, z) -> cased(x, y, z, casing) ? smooth : y < 1.5 ? granite : worn(x, y, z, half, half, full) ? worn : stone);
        return b.build();
    }

    /** Falls to the east as the plateau does, and more so further out. Its last 15 m there go up again to the ground beside it. */
    private static double court(double x, double z) {
        double level = Math.clamp(-x*.04, -3.5, 4)*Math.clamp(.5 + (-108-z)/100, .5, 1), beside = 8 + (z+100)*.19;
        return level + Math.max(0, beside-level)*Math.clamp((x-57)/15, 0, 1);
    }

    /** Out to where the court fades into the plateau, along an uneven line. The pyramid itself and the ruin stand on it. */
    private static double yard(double x, double z) {
        if (z > -108 || x < -100 || x > 72 || z < -163 || x > -9.5 && x < 12.5 && z > -159.5 && z < -132.5) return Double.NaN;
        double edge = Math.min(Math.min(x+100, 72-x), z+163) - 5 - Math.sin(x*.11 + z*.05)*3 - Math.sin(z*.17 - x*.06 + 1)*2;
        double t = Math.clamp(edge/24, 0, 1);
        return t*t*(3-2*t);
    }

    /** The lower edge of the casing is ragged. */
    private static boolean cased(double x, double y, double z, double edge) {
        double along = Math.abs(x) > Math.abs(z) ? z + 60 : x;
        if (y < edge-5 || y > edge+5) return y > edge;
        return y > edge + Math.sin(along*.45)*1.6 + Math.sin(along*.17 + 2)*2.4;
    }

    static LandmarkModel menkaure() {
        double halfX = 51.1, halfZ = 52.3, full = 65, high = 61;
        Builder b = new Builder(-53, 53, 0, high, -53, 53);
        int stone = b.matter(Blocks.SANDSTONE), worn = b.matter(Matter.of(Blocks.CUT_SANDSTONE, Blocks.SANDSTONE, 1)), granite = b.matter(Matter.of(Blocks.POLISHED_GRANITE, Blocks.POLISHED_GRANITE, 1));
        b.add(-53, 53, 0, high, -53, 53, (x, y, z) -> {
            if (z > 0 && Math.abs(x) < 4 - Math.abs(y-20)*.12 && y > 8 && y < 44 && z > halfZ*(1-y/full) - 6) return false;
            return stepped(x, y, z, halfX, halfZ, full);
        }, (x, y, z) -> {
            double out = Math.max(Math.abs(x)/halfX, Math.abs(z)/halfZ);
            // Seven of its sixteen courses of granite are still there, more of them by the way in.
            return y < 7 + (z > Math.abs(x) ? 5 : 0) && out > 1 - (y+2)/full - .05 ? granite : worn(x, y, z, halfX, halfZ, full) ? worn : stone;
        });
        return b.build();
    }

    /** One of the queens' pyramids, that was {@code full} metres high and has crumbled down to {@code high}. */
    static LandmarkModel queen(double half, double full, double high) {
        Builder b = new Builder(-24, 24, 0, high, -24, 24);
        int stone = b.matter(Blocks.SANDSTONE), worn = b.matter(Matter.of(Blocks.CUT_SANDSTONE, Blocks.SANDSTONE, 1));
        // Rubble has rounded its top off, more so towards the corners.
        b.add(-24, 24, 0, high, -24, 24, (x, y, z) -> stepped(x, y, z, half, half, full)
                && y < high - Math.max(0, Math.hypot(x, z) - 3)*.12 + Math.sin(x*.8 + z*.5)*.6, (x, y, z) -> worn(x, y, z, half, half, full) ? worn : stone);
        return b.build();
    }

    private static int course(double y) { return (int) (y/COURSE); }
    /** Every fifth step is of a slightly other stone, where it can be seen. */
    private static boolean worn(double x, double y, double z, double halfX, double halfZ, double full) {
        return course(y) % 5 == 3 && Math.max(Math.abs(x)/halfX, Math.abs(z)/halfZ) > 1 - (y+6)/full;
    }
    private static boolean stepped(double x, double y, double z, double halfX, double halfZ, double full) {
        double left = 1 - course(y)*COURSE/full;
        return Math.abs(x) < halfX*left && Math.abs(z) < halfZ*left;
    }
}
