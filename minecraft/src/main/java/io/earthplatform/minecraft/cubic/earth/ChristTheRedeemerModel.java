package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;

/**
 * Christ the Redeemer, shaped here from published measures: a figure of 30 m on a pedestal of 8 m, 28 m from hand to hand, a
 * head of 3.75 m. The terraces round it are an estimate, made to fit a summit that is steep in front. Height 0 is the paving
 * round the pedestal.
 */
final class ChristTheRedeemerModel {
    private ChristTheRedeemerModel() {}

    static final int PEDESTAL = 8;
    /** How far the rock under the terraces is drawn. Where the ground lies lower still, more of the same goes down to it. */
    static final int FLOOR = -14;

    // Height over the pedestal, then half width and half depth of the robe.
    private static final double[][] ROBE = {
            {0, 4.7, 3.9}, {1.5, 4.5, 3.6}, {5, 3.9, 3.0}, {10, 3.5, 2.6}, {15, 3.4, 2.5}, {20, 3.6, 2.5}, {23, 3.6, 2.2}, {24.2, 3.0, 1.9}, {25.1, 1.6, 1.5}
    };

    /** The terraces: half width, back, front and height of the paving. */
    private static final double[][] TERRACES = {{8, -7.5, 8, 0}, {6, 7, 14, -4}};

    static LandmarkModel whole() {
        Builder b = new Builder(-16, 16, FLOOR, 38, -20, 22);
        // One stone all over: his folds are cut into it, and light and shadow show them. Only the hair is of another, hardly darker.
        int stone = b.matter(Matter.of(Blocks.SMOOTH_QUARTZ, Blocks.SMOOTH_QUARTZ, 12)), hair = b.matter(Matter.of(Blocks.CALCITE, Blocks.SMOOTH_QUARTZ, 12));
        summit(b);
        int granite = b.matter(Blocks.POLISHED_DEEPSLATE);
        b.box(-5, 5, 0, 2, -5, 5, granite);
        b.box(-4.5, 4.5, 2, 7, -4.5, 4.5, granite);
        b.box(-5, 5, 7, 8, -5, 5, granite);

        double p = PEDESTAL;
        // The robe falls in upright folds, deeper towards the hem.
        b.add(-6, 6, p, p+25.1, -5, 5, (x, y, z) -> y < p+25 && inRobe(x, y-p, z, 0), stone);
        // The mantle lies over it, from the left shoulder down to the right hip.
        b.add(-5, 5, p+7, p+23, 0, 5, (x, y, z) -> y > hem(x) + p && inRobe(x, y-p, z, -.9) && Math.abs(x) < 3.7, stone);
        for (int side = -1; side <= 1; side += 2) {
            int s = side;
            // The arms are held out level. The sleeves hang from them, widest at the body, and once more at the wrist.
            b.add(-11, 11, p+14, p+25, -3, 3, (x, y, z) -> {
                double u = x*s;
                if (u < 2 || u > 10.6) return false;
                double high = p + 24.1 - (u-2)*.13, low = p + (u < 8 ? 15.5 + 5.2*Math.sqrt((u-2)/6) : 19.9), half = 2.1 - (u-2)*.09;
                return y <= high && y >= low && Math.abs(z) <= half*(y < high-1 ? 1 : .75);
            }, stone);
            // An open hand as high as the wrist, or from afar the arm would end in a point.
            b.box(s > 0 ? 10 : -14, s > 0 ? 14 : -10, p+21, p+23, -.9, .9, stone);
            b.line(0, p+22.5, 0, s*13.9, p+22.5, 0, stone, 16);
        }
        // The head, bowed a little on a slim neck, with hair down to it behind and a beard. In blocks of a metre it is a Head.
        b.box(-.6, .6, p+24.5, p+26.6, -.6, .9, stone);
        b.box(-1.5, 1.5, p+26, p+29, -1.5, 1.5, stone);
        b.box(-1.0, 1.0, p+29, p+30, -1.0, 1.2, stone);
        b.box(-1.5, 1.5, p+26, p+29, -1.6, -.5, hair);
        b.box(-.6, .6, p+25, p+26, -1.6, -.5, hair);
        b.box(-.6, .6, p+26, p+27, 1.4, 2.4, stone);
        b.figure(0, 0, 2.5, NECK, 0, new Head());
        b.line(0, 0, 0, 0, p, 0, granite, 64);
        // In blocks the crown over his neck is hair, and a voxel of 2 m would take the head for too thin.
        b.line(0, p, 0, 0, NECK, 0, stone, 64);
        b.line(0, NECK, 0, 0, p+29.8, 0, stone, 2, 64);
        return b.build();
    }

    /** Where the robe ends and his neck begins. */
    private static final int NECK = PEDESTAL + 25;

    /**
     * His head in blocks of a metre: round, with long hair parted over a smooth forehead, a brow that shades the eyes, a beard that comes to a
     * point, and all of it bowed, so that the crown lies over the brow and falls off behind.
     */
    private static final class Head implements LandmarkModel.Carving {
        private static final Matter SKIN = whole(Blocks.SMOOTH_QUARTZ), HAIR = whole(Blocks.POLISHED_DIORITE);
        /** Undercut in front, as a brow or a beard. */
        private static final Matter BROW = stair(Blocks.SMOOTH_QUARTZ_STAIRS, Direction.NORTH, Half.TOP), BEARD = stair(Blocks.POLISHED_DIORITE_STAIRS, Direction.NORTH, Half.TOP);
        /** Rounded off: the crown in front, behind and to its left and right, and the hair where it ends. */
        private static final Matter FRONT = stair(Blocks.POLISHED_DIORITE_STAIRS, Direction.NORTH, Half.BOTTOM), BACK = stair(Blocks.POLISHED_DIORITE_STAIRS, Direction.SOUTH, Half.BOTTOM),
                ENDS = stair(Blocks.POLISHED_DIORITE_STAIRS, Direction.SOUTH, Half.TOP);
        private static final Matter[] SIDES = {stair(Blocks.POLISHED_DIORITE_STAIRS, Direction.WEST, Half.BOTTOM), stair(Blocks.POLISHED_DIORITE_STAIRS, Direction.EAST, Half.BOTTOM)};

        private static Matter whole(Block block) { return Matter.carved(block.defaultBlockState(), Blocks.SMOOTH_QUARTZ); }
        private static Matter stair(Block block, Direction high, Half half) {
            BlockState state = block.defaultBlockState().setValue(StairBlock.FACING, high).setValue(StairBlock.HALF, half);
            return Matter.carved(state, Blocks.SMOOTH_QUARTZ);
        }

        @Override public int reach() { return 2; }
        @Override public int high() { return 5; }

        @Override @Nullable public Matter at(int side, int up, int ahead) {
            int across = Math.abs(side);
            if (across > 1 || ahead > 1 || ahead < -2) return null;
            return switch (up) {
                // The neck, with the hair on it behind.
                case 0 -> ahead == 1 || ahead == -2 ? null : ahead == -1 ? HAIR : across == 0 ? SKIN : null;
                case 1 -> ahead == 1 ? BEARD : ahead == -2 ? across == 0 ? ENDS : null : ahead == 0 && across == 0 ? SKIN : HAIR;
                case 2 -> ahead == 1 ? SKIN : ahead == -2 && across == 1 ? null : HAIR;
                case 3 -> ahead == 1 ? across == 0 ? SKIN : BROW : ahead == -2 ? across == 0 ? BACK : null : HAIR;
                default -> ahead == -2 ? null : across == 0 ? ahead == -1 ? BACK : ahead == 1 ? FRONT : HAIR : ahead == 1 ? null : SIDES[side > 0 ? 0 : 1];
            };
        }
    }

    /** Two small terraces with low walls on the rock, with stairs between them and down behind. */
    private static void summit(Builder b) {
        int rock = b.matter(Blocks.STONE), seam = b.matter(Matter.of(Blocks.ANDESITE, Blocks.STONE, 1));
        // From afar all of it is of a block that is not taken for ground, or the grass beside it would grow over it.
        int wall = b.matter(Matter.of(Blocks.ANDESITE, Blocks.STONE_BRICKS, 1)), paving = b.matter(Matter.of(Blocks.POLISHED_ANDESITE, Blocks.STONE_BRICKS, 1)), railing = b.matter(Matter.of(Blocks.SMOOTH_STONE, Blocks.STONE_BRICKS, 1));
        // Rough, and wider the farther down, as the summit is.
        b.add(-16, 16, FLOOR, 0, -20, 22, (x, y, z) -> {
            double rough = Math.sin(x*.9 + z*.35)*.7 + Math.sin(z*.8 - x*.45 + 2)*.7 + Math.sin(y*.9 + x*.5)*.4;
            for (double[] t : TERRACES) {
                double out = Math.hypot(Math.max(0, Math.abs(x) - t[0]), Math.max(0, Math.max(t[1]-z, z-t[2])));
                if (y < t[3] - 1.5 - Math.max(0, out - .4)*2.2 + (out > .4 ? rough : 0)) return true;
            }
            return false;
        }, (x, y, z) -> Math.sin(x*.7 + y*1.3) + Math.sin(z*.8 - y*.9 + 1) > .75 ? seam : rock);
        for (double[] t : TERRACES) {
            b.box(-t[0], t[0], t[3]-3, t[3], t[1], t[2], wall);
            b.box(-t[0]+1, t[0]-1, t[3]-1, t[3], t[1]+1, t[2]-1, paving);
            b.add(-t[0], t[0], t[3], t[3]+1, t[1], t[2], (x, y, z) -> Math.abs(x) > t[0]-1 || z < t[1]+1 || z > t[2]-1, railing);
        }
        // Down to the lower one, between its railing and the higher terrace's.
        b.box(-6, 6, -4, 1, 8, 9, 0);
        b.box(-6, -5, -4, -3, 8, 9, railing);
        b.box(5, 6, -4, -3, 8, 9, railing);
        flight(b, 7, 1, 4, 1.5, wall);
        flight(b, -6.5, -1, 11, 2, wall);
    }

    /** Steps down from the railing of the highest terrace, which is open there. */
    private static void flight(Builder b, double from, int way, int steps, double half, int stone) {
        b.box(-half, half, 0, 1, Math.min(from, from+way), Math.max(from, from+way), 0);
        for (int k = 1; k <= steps; k++) {
            double z = from + way*k;
            b.box(-half, half, -k, 0, Math.min(z, z+way), Math.max(z, z+way), 0);
            b.box(-half, half, FLOOR, -k, Math.min(z, z+way), Math.max(z, z+way), stone);
        }
    }

    /** The lower edge of the mantle in front. */
    private static double hem(double x) { return 13.5 - x*1.5; }

    private static double folds(double x, double z) { return Math.cos(Math.atan2(x, z)*8); }

    private static boolean inRobe(double x, double y, double z, double deeper) {
        int i = 0;
        while (i < ROBE.length-2 && y > ROBE[i+1][0]) i++;
        double[] a = ROBE[i], c = ROBE[i+1];
        double t = Math.clamp((y-a[0])/(c[0]-a[0]), 0, 1), depth = y < 17 ? .5*folds(x, z)*Math.min(1, (17-y)/8) : 0;
        double rx = a[1] + t*(c[1]-a[1]) + depth - deeper, rz = a[2] + t*(c[2]-a[2]) + depth - deeper;
        // Squarer than round, as a robe is that falls from level arms.
        return rx > 0 && rz > 0 && Math.pow(Math.abs(x)/rx, 2.6) + Math.pow(Math.abs(z)/rz, 2.6) <= 1;
    }
}
