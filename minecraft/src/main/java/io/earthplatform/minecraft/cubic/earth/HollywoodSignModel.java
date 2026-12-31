package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import net.minecraft.world.level.block.Blocks;

/** One letter of the Hollywood Sign: 13.7 m high, as wide as it is on the map, on posts that reach the slope. */
final class HollywoodSignModel {
    private HollywoodSignModel() {}

    private static final double HIGH = 13.7, POSTS = 3, STROKE = 2;

    static LandmarkModel letter(char letter, double wide) {
        double half = wide/2, deep = .75;
        Builder b = new Builder(-half-1, half+1, 0, POSTS+HIGH+.3, -3, 2);
        int white = b.matter(Matter.of(Blocks.WHITE_CONCRETE, Blocks.WHITE_CONCRETE, 40)), steel = b.matter(Blocks.LIGHT_GRAY_CONCRETE);
        // Read from the front, whose left is the letter's own right.
        b.add(-half, half, POSTS, POSTS+HIGH+.3, -deep, deep, (x, y, z) -> z > -deep && z < deep && has(letter, half-x, y-POSTS, wide), white);
        for (double x : posts(letter, half)) b.line(x, .1, 0, x, POSTS + (letter == 'Y' ? .5 : .1), 0, steel, 1, 2);
        // Every stroke once more as a line down its middle, so that none is lost in coarser voxels.
        double[][] strokes = strokes(letter, wide);
        for (double[] s : strokes) b.line(half-s[0], POSTS+s[1], 0, half-s[2], POSTS+s[3], 0, white, 8);
        // A voxel of 16 m is a whole letter.
        b.line(0, .1, 0, 0, POSTS+HIGH-.1, 0, white, 16, 16);
        return b.build();
    }

    /** The middles of its strokes: from its left and up from its foot, both ends. */
    private static double[][] strokes(char letter, double wide) {
        double l = 1, r = wide-1, foot = 1, top = HIGH-1, mid = wide/2;
        return switch (letter) {
            case 'H' -> new double[][] {{l, .1, l, HIGH-.1}, {r, .1, r, HIGH-.1}, {l, HIGH/2, r, HIGH/2}};
            case 'L' -> new double[][] {{l, .1, l, HIGH-.1}, {l, foot, r, foot}};
            case 'Y' -> new double[][] {{mid, .1, mid, HIGH*.45}, {mid, HIGH*.45, l, HIGH-.1}, {mid, HIGH*.45, r, HIGH-.1}};
            case 'W' -> new double[][] {{w(0, wide), HIGH-.1, w(1, wide), .1}, {w(1, wide), .1, w(2, wide), wv(2)}, {w(2, wide), wv(2), w(3, wide), .1}, {w(3, wide), .1, w(4, wide), HIGH-.1}};
            default -> new double[][] {{l, 3, l, HIGH-3}, {r, 3, r, HIGH-3}, {3, foot, wide-3, foot}, {3, top, wide-3, top}};
        };
    }

    private static double[] posts(char letter, double half) {
        double in = half-1;
        return switch (letter) {
            case 'Y' -> new double[] {0};
            case 'W' -> new double[] {half-w(1, half*2), half-w(3, half*2)};
            case 'O' -> new double[] {-half*.35, half*.35};
            // Its right side is cut at the foot.
            case 'D' -> new double[] {-half+3.4, in};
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
            case 'Y' -> v < HIGH*.48 ? Math.abs(u-wide/2) < s/2 : near(u, v, wide/2, HIGH*.42, u < wide/2 ? s*.45 : wide-s*.45, HIGH+.5, s);
            case 'W' -> {
                for (int i = 0; i < 4; i++) if (near(u, v, w(i, wide), wv(i), w(i+1, wide), wv(i+1), 1.4)) yield true;
                yield false;
            }
            // Straight sides with cut corners, as the real ones have.
            case 'O' -> cut(u, v, wide, 0, 2.6) && !cut(u, v, wide, s, 1.6);
            case 'D' -> (u < wide/2 || cut(u, v, wide, 0, 3)) && !(u > s && u < wide-s && v > s && v < HIGH-s && (u < wide/2 || cut(u, v, wide, s, 1.8)));
            default -> throw new IllegalArgumentException("No letter " + letter);
        };
    }
    /** The five ends of the strokes of a W, the middle one lower than the outer two. */
    private static double w(int i, double wide) { return .8 + (wide-1.6)*i/4; }
    private static double wv(int i) { return i % 2 == 1 ? 0 : i == 2 ? HIGH*.66 : HIGH+.3; }

    private static boolean near(double u, double v, double u0, double v0, double u1, double v1, double stroke) {
        double du = u1-u0, dv = v1-v0;
        // Measured across, as the upright strokes are.
        double t = (v-v0)/dv;
        return t >= 0 && t <= 1 && Math.abs(u-u0-t*du) < stroke*.5;
    }
    private static boolean cut(double u, double v, double wide, double in, double corner) {
        double du = Math.min(u, wide-u) - in, dv = Math.min(v, HIGH+.3-v) - in;
        return du >= 0 && dv >= 0 && du+dv >= corner;
    }
}
