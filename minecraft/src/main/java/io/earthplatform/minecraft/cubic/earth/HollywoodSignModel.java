package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Part;
import net.minecraft.world.level.block.Blocks;

/** One letter of the Hollywood Sign: 13.7 m high, as wide as it is on the map, on posts that reach the slope. */
final class HollywoodSignModel {
    private HollywoodSignModel() {}

    private static final double HIGH = 13.7, POSTS = 3, STROKE = 2, DEEP = 1.5;
    /** From one letter to the next, about. */
    private static final double APART = 3.2;

    static LandmarkModel letter(char letter, double wide) {
        double half = wide/2, deep = DEEP/2;
        Builder b = new Builder(-half-1, half+1, 0, POSTS+HIGH+.3, -3, 2);
        int white = b.matter(Matter.thin(Blocks.SNOW_BLOCK, Blocks.WHITE_WOOL, 40, DEEP)), steel = b.matter(Matter.thin(Blocks.SMOOTH_STONE, Blocks.SMOOTH_STONE, 1, DEEP));
        // Read from the front, whose left is the letter's own right.
        b.add(-half, half, POSTS, POSTS+HIGH+.3, -deep, deep, (x, y, z) -> z > -deep && z < deep && has(letter, half-x, y-POSTS, wide), white);
        // From afar a letter is written with a pen one voxel wide. It gets narrower where it has to, so as to stay apart from the next one.
        b.part(new Part(0, 0, 0, half, STROKE, APART, letter != 'L'));
        for (double x : posts(letter, half)) b.line(x, .1, 0, x, POSTS + (letter == 'Y' ? .5 : .1), 0, steel, 1, 2);
        for (boolean fine : new boolean[] {true, false}) for (double[] s : strokes(letter, wide, fine)) {
            if (fine) b.line(half-s[0], POSTS+s[1], 0, half-s[2], POSTS+s[3], 0, white, letter == 'W' ? BLOCKS*2 : LandmarkModel.Line.PAST_A_METRE, 2);
            else b.line(half-s[0], down(s[1]), 0, half-s[2], down(s[3]), 0, white, 4, 16);
        }
        // In blocks there is room for the slopes of a W.
        if (letter == 'W') for (double[] s : slopes(wide)) b.line(half-s[0], POSTS+s[1], 0, half-s[2], POSTS+s[3], 0, white, LandmarkModel.Line.PAST_A_METRE, BLOCKS);
        return b.build();
    }

    /** The coarsest of a {@link LandmarkModel.Line} that is only drawn where what is as thin as a letter still counts. */
    private static final double BLOCKS = 1.31;
    /** In voxels of 4 m and more a letter goes on down to the slope. There its posts would be a gray edge under it, as wide as its strokes. */
    private static double down(double up) { return up*(POSTS+HIGH)/HIGH; }

    /** The middles of its strokes: from its left and up from its foot, both ends. Round corners are only drawn in fine voxels. */
    private static double[][] strokes(char letter, double wide, boolean fine) {
        double l = 1, r = wide-1, foot = 1, top = HIGH-1, mid = wide/2;
        return switch (letter) {
            case 'H' -> new double[][] {{l, .1, l, HIGH-.1}, {r, .1, r, HIGH-.1}, {l, HIGH/2, r, HIGH/2}};
            // Nothing stands over its bar. Down on the slope the far view would take that for ground.
            case 'L' -> new double[][] {{l, .1, l, HIGH-.1}, {l, fine ? foot : POSTS+.3, r, fine ? foot : POSTS+.3}};
            case 'Y' -> new double[][] {{mid, .1, mid, HIGH*.45}, {mid, HIGH*.45, l, HIGH-.1}, {mid, HIGH*.45, r, HIGH-.1}};
            // Two feet, and the middle one short of the top. Sloping strokes would run into one another in voxels a fifth as wide as all of it.
            // In still larger ones there is no room for the feet.
            case 'W' -> fine ? new double[][] {{l, 3, l, HIGH-.1}, {r, 3, r, HIGH-.1}, {mid, 3, mid, HIGH*.62}, {l, 3, r, 3}, {mid-wide*.22, .1, mid-wide*.22, 3}, {mid+wide*.22, .1, mid+wide*.22, 3}}
                    : new double[][] {{l, .1, l, HIGH-.1}, {r, .1, r, HIGH-.1}, {mid, foot, mid, HIGH*.62}, {l, foot, r, foot}};
            default -> {
                // Across a corner two strokes end less than a voxel apart either way, or a whole voxel could be missing between them.
                double cut = fine ? 2.2 : .1, aside = fine ? 1.3 : .1, left = letter == 'D' ? .1 : cut, start = letter == 'D' ? l : l+aside;
                yield new double[][] {{l, left, l, HIGH-left}, {r, cut, r, HIGH-cut}, {start, foot, r-aside, foot}, {start, top, r-aside, top}};
            }
        };
    }

    private static double[][] slopes(double wide) {
        return new double[][] {{w(0, wide), HIGH-.1, w(1, wide), .1}, {w(1, wide), .1, w(2, wide), wv(2)}, {w(2, wide), wv(2), w(3, wide), .1}, {w(3, wide), .1, w(4, wide), HIGH-.1}};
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
                for (int i = 0; i < 4; i++) if (near(u, v, w(i, wide), wv(i), w(i+1, wide), wv(i+1), 1.6)) yield true;
                yield false;
            }
            // Straight sides with cut corners, as the real ones have.
            case 'O' -> cut(u, v, wide, 0, 2.6) && !cut(u, v, wide, s, 1.6);
            case 'D' -> (u < wide/2 || cut(u, v, wide, 0, 3)) && !(u > s && u < wide-s && v > s && v < HIGH-s && (u < wide/2 || cut(u, v, wide, s, 1.8)));
            default -> throw new IllegalArgumentException("No letter " + letter);
        };
    }
    /** The five ends of the strokes of a W, the middle one lower than the outer two. Those are steeper, which keeps it open between them. */
    private static double w(int i, double wide) { return i == 2 ? wide/2 : i < 2 ? .8 + 1.4*i : wide-.8 - 1.4*(4-i); }
    private static double wv(int i) { return i % 2 == 1 ? 0 : i == 2 ? HIGH*.7 : HIGH+.3; }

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
