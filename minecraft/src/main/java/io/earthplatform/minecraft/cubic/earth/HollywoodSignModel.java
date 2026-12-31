package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/** One letter of the Hollywood Sign: 13.7 m high, as wide as it is on the map, on posts that reach the slope. */
final class HollywoodSignModel {
    private HollywoodSignModel() {}

    private static final double HIGH = 13.7, POSTS = 3, STROKE = 2.3;

    static LandmarkModel letter(char letter, double wide) {
        double half = wide/2, deep = .75;
        Builder b = new Builder(-half-1, half+1, 0, POSTS+HIGH+.3, -3, 2);
        int white = b.matter(Matter.of(Blocks.WHITE_CONCRETE, Blocks.WHITE_CONCRETE, 40)), steel = b.matter(Blocks.LIGHT_GRAY_CONCRETE);
        // Read from the front, whose left is the letter's own right.
        b.add(-half, half, POSTS, POSTS+HIGH+.3, -deep, deep, (x, y, z) -> z > -deep && z < deep && has(letter, half-x, y-POSTS, wide), white);
        for (double x : posts(letter, half)) b.line(x, .1, 0, x, POSTS + (letter == 'Y' ? .5 : .1), 0, steel, 1, 2);
        // Voxels of 8 m and more are the whole letter.
        b.line(0, .1, 0, 0, POSTS+HIGH-.1, 0, white, 8, 16);
        return b.build();
    }

    private static double[] posts(char letter, double half) {
        double in = half-1;
        return switch (letter) {
            case 'Y' -> new double[] {0};
            case 'W' -> new double[] {-half*.5, half*.5};
            case 'O' -> new double[] {-half*.35, half*.35};
            default -> new double[] {-in, in};
        };
    }

    /** Whether a letter has something so far from its left and up from its foot. */
    private static boolean has(char letter, double u, double v, double wide) {
        if (u < 0 || u > wide || v < 0 || v > HIGH+.3) return false;
        double s = STROKE;
        return switch (letter) {
            case 'H' -> u < s || u > wide-s || Math.abs(v-HIGH/2) < s/2;
            case 'L' -> u < s || v < s;
            case 'Y' -> v < HIGH*.48 ? Math.abs(u-wide/2) < s/2 : near(u, v, wide/2, HIGH*.42, u < wide/2 ? s*.45 : wide-s*.45, HIGH+.5);
            case 'W' -> near(u, v, s*.45, HIGH+.5, wide*.27, 0) || near(u, v, wide*.27, 0, wide*.5, HIGH*.78) || near(u, v, wide*.5, HIGH*.78, wide*.73, 0) || near(u, v, wide*.73, 0, wide-s*.45, HIGH+.5);
            // Straight sides with cut corners, as the real ones have.
            case 'O' -> cut(u, v, wide, 0, 2.6) && !cut(u, v, wide, s, 1.6);
            case 'D' -> (u < wide/2 || cut(u, v, wide, 0, 3)) && !(u > s && u < wide-s && v > s && v < HIGH-s && (u < wide/2 || cut(u, v, wide, s, 1.8)));
            default -> throw new IllegalArgumentException("No letter " + letter);
        };
    }
    private static boolean near(double u, double v, double u0, double v0, double u1, double v1) {
        double du = u1-u0, dv = v1-v0;
        // As wide across as the upright strokes are.
        double t = (v-v0)/dv;
        return t >= 0 && t <= 1 && Math.abs(u-u0-t*du) < STROKE*.5;
    }
    private static boolean cut(double u, double v, double wide, double in, double corner) {
        double du = Math.min(u, wide-u) - in, dv = Math.min(v, HIGH+.3-v) - in;
        return du >= 0 && dv >= 0 && du+dv >= corner;
    }
}
