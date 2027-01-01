package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.WallSide;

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
        for (int i = 0; i < HIGH.length; i++) moai(b, i, tuff, shade, still);
        double red = (TOPKNOT-7)*APART, crown = TOP + Math.round(HIGH[TOPKNOT]);
        // As wide as the head, laid out as that is.
        // In blocks of a metre it is a part of the statue: see Moai.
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
     * a chin, and long ears. This is what voxels and worlds of another scale have; where a block is about a metre it is a {@link Moai}.
     */
    private static void moai(Builder b, int which, int tuff, int shade, int still) {
        double at = (which-7)*APART;
        int all = (int) Math.round(HIGH[which]), body = all < 9 ? Math.max(2, all-5) : 3, head = all-body;
        // Under its features, a plain block for voxels in which these would only be notches.
        b.add(at-2.8, at+2.8, TOP, TOP+all, -2.8, 2.8, (x, y, z) -> Math.abs(z+x-at) < 1.5*Math.sqrt(2) && Math.abs(z-x+at) < 1.5*Math.sqrt(2), still);
        b.add(at-2.8, at+2.8, TOP, TOP+all, -2.8, 2.8, (x, y, z) -> moai(x-at, y-TOP, z, body, head) > 0, (x, y, z) -> moai(x-at, y-TOP, z, body, head) == 2 ? shade : tuff);
        b.figure(at, 0, 2.8, TOP, 3, new Moai(which, body, head));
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

    /**
     * One of them in blocks of a metre: a body wider than its head, with thin arms at its sides and its hands before it; a long face under
     * a heavy brow whose shadow falls into deep eyes, a long nose, a dark line for lips, and a chin that stands out over the chest.
     * Each differs from the next in how much of its brow, nose and ears is left, and in where lichen has taken hold.
     */
    private record Moai(int which, int body, int head) implements LandmarkModel.Carving {
        private static final Matter STONE = Matter.carved(Blocks.TUFF.defaultBlockState(), Blocks.TUFF), EAR = Matter.carved(Blocks.POLISHED_TUFF.defaultBlockState(), Blocks.POLISHED_TUFF),
                LICHEN = Matter.carved(Blocks.ANDESITE.defaultBlockState(), Blocks.ANDESITE), WORN = Matter.carved(Blocks.COBBLESTONE.defaultBlockState(), Blocks.COBBLESTONE),
                SCORIA = Matter.carved(Blocks.RED_TERRACOTTA.defaultBlockState(), Blocks.RED_TERRACOTTA);
        /** What stands out from the face, high side to the face: with its foot cut back, or its top. */
        private static final Matter JUTS = Matter.carved(stair(Blocks.TUFF_STAIRS, Half.TOP), Blocks.TUFF), SLOPES = Matter.carved(stair(Blocks.TUFF_STAIRS, Half.BOTTOM), Blocks.TUFF);
        private static final Matter EYE = Matter.carved(stair(Blocks.COBBLED_DEEPSLATE_STAIRS, Half.TOP), Blocks.DEEPSLATE);
        private static final Matter BROW = Matter.carved(slab(Blocks.TUFF_SLAB, SlabType.TOP), Blocks.TUFF), HANDS = Matter.carved(slab(Blocks.TUFF_SLAB, SlabType.BOTTOM), Blocks.TUFF),
                LIPS = Matter.carved(slab(Blocks.COBBLED_DEEPSLATE_SLAB, SlabType.BOTTOM), Blocks.DEEPSLATE);
        private static final Matter[] ARMS = {arm(WallBlock.WEST_WALL), arm(WallBlock.EAST_WALL)};

        private static BlockState stair(Block block, Half half) { return block.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH).setValue(StairBlock.HALF, half); }
        private static BlockState slab(Block block, SlabType type) { return block.defaultBlockState().setValue(SlabBlock.TYPE, type); }
        /** Hangs from the shoulder, held to the body all the way down. */
        private static Matter arm(EnumProperty<WallSide> body) { return Matter.carved(Blocks.TUFF_WALL.defaultBlockState().setValue(WallBlock.UP, true).setValue(body, WallSide.TALL), Blocks.TUFF); }

        @Override public int reach() { return 2; }
        @Override public int high() { return body + head + (which == TOPKNOT ? 2 : 0); }

        @Override @Nullable public Matter at(int side, int up, int ahead) {
            int across = Math.abs(side);
            if (up < body) {
                if (across == 2) return ahead == 0 ? ARMS[side > 0 ? 0 : 1] : null;
                if (ahead == 1) return up == 0 ? HANDS : null;
                return ahead == -2 || ahead == 2 ? null : skin(side, up, ahead);
            }
            if (across == 2 || ahead == 2 || ahead == -2) return null;
            // Down from the crown, and up from the chin.
            int row = body + head - 1 - up, over = up - body;
            if (row < 0) return row == -1 || across == 0 && ahead < 1 ? SCORIA : null;
            if (ahead < 1) {
                if (row == 1 && ahead == 0 && across == 1) return EYE;
                // Long ears, from beside the eyes down to the jaw. Some have lost one.
                if (ahead == -1 && across == 1 && row > 0 && over > 0 && !(which % 5 == 3 && side > 0)) return EAR;
                return skin(side, up, ahead);
            }
            if (over == 0) return JUTS;
            if (row == 1) return across == 0 ? which % 4 == 2 ? SLOPES : STONE : BROW;
            // Four rows have no room for lips: there the nose goes down to the chin.
            if (over == 1 && head > 4) return LIPS;
            return row > 1 && across == 0 ? over == 1 || over == 2 && which % 3 == 1 ? JUTS : STONE : null;
        }

        private Matter skin(int side, int up, int ahead) {
            int spot = Math.floorMod(which*31 + side*17 + up*23 + ahead*41 + side*up*7, 19);
            return spot == 0 ? LICHEN : spot == 7 ? WORN : STONE;
        }
    }
}
