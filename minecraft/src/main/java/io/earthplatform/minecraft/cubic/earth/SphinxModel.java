package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder;
import io.earthplatform.minecraft.cubic.earth.LandmarkModel.Matter;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;

import static io.earthplatform.minecraft.cubic.earth.LandmarkModel.Builder.sq;

/**
 * The Great Sphinx of Giza, 73 m long, 19 m wide and 20 m high, looking due east out of the hollow it was cut from, with what is left
 * of the two temples before it and of a later one beside it: x east, z north. Height 0 is the floor before its paws. Outlines of its parts, of the hollow and of
 * the temples follow OpenStreetMap; the shape in between is made up here from the published measures.
 */
final class SphinxModel {
    private SphinxModel() {}

    /** From the middle of the statue, which the outlines below count from, to the place of the model. */
    private static final double EAST = 42.07, NORTH = 2.2;
    /** The line it is symmetrical to, on the way north. */
    private static final double MIDDLE = 2.2;
    private static final double HIGH = 20;
    /** The middle of its head, on the middle of a block as the whole of it is. */
    private static final double HEAD = -29;

    private static final double[] HOLLOW = {46,-31.7, -41.3,-11.9, -39.6,-9.2, -38.2,-5.4, -38.6,-.9, -42.3,18.5, -42.2,19.7, -41.6,20.8, -40.5,21.8, -39.3,22.1, 38.8,19.4, 46,19.2};
    private static final double[] TEMPLE = {45.3,-28.2, 46.2,16.5, 50.9,16.8, 55.1,20.7, 89.5,21.1, 89.7,-31};
    /** The temple Amenhotep II built northeast of it, from the place of the model: the ground it takes up, and its walls. */
    private static final double[] LATER = {26,36.5, 8.3,18.6, -7.9,34.5, 9.8,52.4};
    private static final double[] LATER_WALLS = {26,36.5, 8.3,18.6, 1.1,25.7, 3.1,27.8, 8.6,22.5, 13.1,27, 11.4,28.7, 8.5,25.8, 5.9,28.4, 12.6,35.1, 15.1,32.6, 12.2,29.6, 13.9,27.9, 22.6,36.7, 17.7,41.5, 15.9,39.7,
            20.3,35.4, 17.5,32.6, 13.7,36.3, 7.8,42.1, 9.1,43.4, 7.9,44.5, 9.4,46, 15.1,40.4, 16.7,42.1, 10.1,48.6, 2.8,41.2, 4.8,39.3, 6.7,41.2, 8.7,39.2, .9,31.4, -1.2,33.4, 3.2,37.8, 1.6,39.3, -3.3,34.4, -2.4,33.2, 2.1,28.8,
            .1,26.7, -7.9,34.5, 9.8,52.4};
    private static final double[] VALLEY = {48,-34.7, 90.8,-35.7, 89.7,-81.3, 46.9,-80.3};

    static LandmarkModel whole() {
        Builder b = new Builder(-43-EAST, 92-EAST, -3, HIGH+.5, -82-NORTH, 53);
        int ground = b.matter(Matter.of(Blocks.SANDSTONE, Blocks.SANDSTONE, 1)), sand = b.matter(Blocks.SAND);
        // Hard and soft layers of the same rock, and the small stones it has been patched up with since antiquity.
        int hard = b.matter(Matter.of(Blocks.SANDSTONE, Blocks.CUT_SANDSTONE, 3)), worn = b.matter(Matter.of(Blocks.BIRCH_PLANKS, Blocks.BIRCH_PLANKS, 4)), patched = b.matter(Matter.of(Blocks.CUT_SANDSTONE, Blocks.CUT_SANDSTONE, 3));
        int face = b.matter(Matter.of(Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE, 5)), shade = b.matter(Matter.of(Blocks.OAK_PLANKS, Blocks.BIRCH_PLANKS, 4));
        int granite = b.matter(Matter.of(Blocks.POLISHED_GRANITE, Blocks.POLISHED_GRANITE, 1)), wall = b.matter(Matter.of(Blocks.SANDSTONE, Blocks.CUT_SANDSTONE, 2));
        temples(b, ground, wall, worn, granite);
        // Mud brick that has the color of the sand by now, about a metre of it over ground that rises to the north. It lies outside the hollow, so it goes down to lower ground and is covered by higher.
        b.lies((x, z) -> z > 18 && (LandmarkModel.within(LATER, x, z) || LandmarkModel.edge(LATER, true, x, z) < 3));
        b.add(-8, 27, -3, 8, 18, 53, (x, y, z) -> LandmarkModel.within(LATER_WALLS, x, z) && y < 1.9 + (z-18.6)*.077 + Math.sin(x*.5 + z*.3)*.6 + Math.sin(z*.9 - x*.4)*.4, b.matter(Blocks.CUT_SANDSTONE));
        add(b, -43, 46, -3, 0, -32, 23, (x, y, z) -> LandmarkModel.within(HOLLOW, x, z), (x, y, z) -> Math.sin(x*.5 + Math.sin(z*.4)*2) + Math.sin(z*.7 - x*.2) > .9 ? sand : ground);
        LandmarkModel.Paint rock = (x, y, z) -> soft(x, y) ? worn : y < 3.5 + Math.sin(x*.3)*1.2 ? patched : hard;
        add(b, -37, 21, 0, 14, -10, 14, (x, y, z) -> body(x, y, Math.abs(z-MIDDLE)), rock);
        // Its hind legs drawn up, their paws forward, and its tail round the southern one.
        for (int s = -1; s <= 1; s += 2) {
            double side = MIDDLE + s*7.4;
            add(b, -35, -8, 0, 9, side-4, side+4, (x, y, z) -> sq((x+21)/13) + sq(y/8.4) + sq((z-side)/2.6) < 1, rock);
            add(b, -14, -2, 0, 2.6, side-2, side+2.2, (x, y, z) -> Math.abs(z-side) < 1.6 && (x < -3 || y < 1.6), patched);
            // The forelegs lie straight out before it.
            double leg = s > 0 ? 7.4 : -3.15, half = s > 0 ? 2.5 : 2.7;
            add(b, 9, 39.2, 0, 4.5, leg-half, leg+half, (x, y, z) -> {
                double across = Math.abs(z-leg)/half, high = x > 36 ? 3.2 : 4;
                if (x > 37 && y > 2.2) return false;
                // Toes.
                if (x > 36 && Math.floorMod((int) Math.floor((z-leg+half)*2), 4) == 3 && y > 1) return false;
                return y < high - sq(across)*(x > 34 ? .6 : 1.2);
            }, patched);
        }
        add(b, -34, -16, .5, 2, MIDDLE-11, MIDDLE-9, (x, y, z) -> true, patched);
        head(b, face, worn, hard, shade);
        b.figure(HEAD, 0, 7, 14, 0, new Head());
        // The stele of Thutmose IV between its paws, brown with age. On whole blocks, or one side of it would be lost.
        add(b, EAST-18.5, EAST-17.5, 0, 4, MIDDLE-1.5, MIDDLE+1.5, (x, y, z) -> true, b.matter(Blocks.DRIPSTONE_BLOCK));
        // What must not get lost between voxels.
        stroke(b, -32, .1, 12, .1, hard, 8, 16);
        stroke(b, -28, 7, 14, 9, hard, 8, 16);
        b.line(12.5-EAST, 9, MIDDLE-NORTH, 12.5-EAST, HIGH-.3, MIDDLE-NORTH, face, 8, 16);
        return b.build();
    }

    private static void stroke(Builder b, double x0, double y0, double x1, double y1, int matter, double finest, double coarsest) {
        b.line(x0-EAST, y0, MIDDLE-NORTH, x1-EAST, y1, MIDDLE-NORTH, matter, finest, coarsest);
    }

    /** A part whose places count from the middle of the statue. */
    private static void add(Builder b, double x0, double x1, double y0, double y1, double z0, double z1, LandmarkModel.Solid solid, LandmarkModel.Paint paint) {
        b.add(x0-EAST, x1-EAST, y0, y1, z0-NORTH, z1-NORTH, (x, y, z) -> x+EAST >= x0 && x+EAST < x1 && y >= y0 && y < y1 && z+NORTH >= z0 && z+NORTH < z1 && solid.has(x+EAST, y, z+NORTH),
                (x, y, z) -> paint.at(x+EAST, y, z+NORTH));
    }
    private static void add(Builder b, double x0, double x1, double y0, double y1, double z0, double z1, LandmarkModel.Solid solid, int matter) {
        add(b, x0, x1, y0, y1, z0, z1, solid, (x, y, z) -> matter);
    }

    /** Whether a height is in a layer that wind and salt have eaten into. */
    private static boolean soft(double x, double y) {
        double at = y + Math.sin(x*.12)*.5;
        return at > 4 && at < 5 || at > 6.2 && at < 7.8 || at > 9 && at < 10 || at > 11.5 && at < 12.4;
    }

    /** The trunk, by how far a place is from the middle line. */
    private static boolean body(double x, double y, double across) {
        double high = x < -30 ? 11*Math.sqrt(Math.max(0, 1 - sq((-30-x)/6.6))) : x < 6 ? 11 : x < 12 ? 11 + (x-6)*.4 : 13.4 - Math.max(0, x-15)*.6;
        if (y > high || x > 20.6 - y*.3) return false;
        double wide = x < -9 ? 8.2 : x < 9 ? 6.6 : x < 13 ? 6.6 + (x-9)*.55 : 8.8;
        // Round over the back, and drawn in where the rock is soft.
        double left = Math.sqrt(Math.max(0, 1 - sq(Math.max(0, y-high*.3)/(high*.75))));
        return across < wide*(.25 + .75*left) - (soft(x, y) ? .8 : 0);
    }

    /** The head in its cloth. Its nose has been gone for centuries. */
    private static void head(Builder b, int face, int worn, int hard, int shade) {
        // The neck is thin for so big a head.
        add(b, 8, 17, 11, 14.5, MIDDLE-5, MIDDLE+5, (x, y, z) -> Math.abs(z-MIDDLE) < 3.6 && x > 9 && x < 16, worn);
        add(b, 7, 17, 12, HIGH+.3, MIDDLE-7, MIDDLE+7, (x, y, z) -> {
            double a = Math.abs(z-MIDDLE), half = y > 17.5 ? 4.1*Math.sqrt(Math.max(0, 1 - sq((y-17.5)/3))) + .4 : 4.5 + (17.5-y)*.4, back = 8.2 + Math.max(0, y-17)*.5;
            return a < half && x > back && x < 15.6 - Math.max(0, a-3)*.5 - Math.max(0, y-18.6)*.8;
        }, (x, y, z) -> Math.abs(z-MIDDLE) > 2.8 && y < 18.5 && y % 2 < 1 ? worn : hard);
        add(b, 14, 19, 12.8, 19.2, MIDDLE-3.4, MIDDLE+3.4, (x, y, z) -> {
            double a = Math.abs(z-MIDDLE), out = 17.4 - sq(a/2.8)*.9;
            if (y > 17.4 && y < 18.4) out += .5;
            if (y > 16 && y <= 17 && a > .5 && a < 1.5) out -= .9;
            if (y > 14 && y < 15.6 && a < 1.5) out += .5;
            if (y < 14) out -= .3;
            return a < (y < 14 ? 2.1 : 2.8) && x < out;
        }, (x, y, z) -> {
            double a = Math.abs(z-MIDDLE);
            return y > 16 && y < 17 && a > .5 && a < 1.5 ? shade : y > 14 && y < 15 && a < 1.5 || y > 18.2 ? worn : face;
        });
        for (int s = -1; s <= 1; s += 2) add(b, 14.4, 16.2, 15.6, 17.4, MIDDLE + (s > 0 ? 2.8 : -3.8), MIDDLE + (s > 0 ? 3.8 : -2.8), (x, y, z) -> true, face);
    }

    /** The Sphinx Temple with its court of piers, and south of it Khafre's valley temple, whose thick walls stand higher. */
    private static void temples(Builder b, int ground, int wall, int worn, int granite) {
        add(b, 45, 92, -3, -1, -82, 22, (x, y, z) -> LandmarkModel.within(TEMPLE, x, z) || LandmarkModel.within(VALLEY, x, z), ground);
        LandmarkModel.Paint old = (x, y, z) -> Math.sin(y*2.1 + x*.15 + z*.1) > .75 ? worn : wall;
        add(b, 45, 90, -3, 5, -32, 22, (x, y, z) -> {
            if (!LandmarkModel.within(TEMPLE, x, z)) return false;
            // Two ways in from the east.
            boolean door = x > 80 && (Math.abs(z+22) < 1.6 || Math.abs(z-13) < 1.6);
            double high = 3.4 + Math.sin(x*.35 + z*.2)*1.1 + Math.sin(z*.6)*.6;
            if (LandmarkModel.edge(TEMPLE, true, x, z) < 3) return !door && y < high;
            // The piers round its court, and the thick walls these stood before.
            boolean pier = Math.floorMod((int) Math.floor(z+14), 6) < 2.5 && z > -15 && z < 17 && (x > 57 && x < 60 || x > 76 && x < 79);
            boolean inner = (x > 53 && x < 55 || x > 81 && x < 83) && Math.floorMod((int) Math.floor(z+11), 12) > 2 && z > -24 && z < 14;
            return !door && (pier || inner) && y < high - .8;
        }, old);
        add(b, 45, 92, -3, 9, -82, -34, (x, y, z) -> {
            if (!LandmarkModel.within(VALLEY, x, z)) return false;
            boolean door = x > 78 && (Math.abs(z+47) < 1.6 || Math.abs(z+69) < 1.6);
            double edge = LandmarkModel.edge(VALLEY, true, x, z), high = 7 + Math.sin(x*.21 + z*.13)*1.3 - Math.max(0, 1.5-edge);
            if (edge > (y+3)*.08 && edge < 7 && y < high) return !door;
            // A hall across, and one that leads west from it.
            return !hall(x, z) && !door && edge >= 7 && y < high - 1;
        }, old);
        add(b, 45, 92, -1, 4, -82, -34, (x, y, z) -> LandmarkModel.within(VALLEY, x, z) && hall(x, z)
                && (Math.floorMod((int) Math.floor(z+82), 5) < 2 && x > 72 && x < 74 || Math.floorMod((int) Math.floor(x-52), 5) < 2 && (Math.abs(z+55) < 1 || Math.abs(z+61) < 1) && x < 70), granite);
    }
    private static boolean hall(double x, double z) { return x > 69 && x < 78 && z > -76 && z < -41 || x > 53 && x <= 70 && z > -65 && z < -51; }

    /** What the map has of the statue and the temples, in parts. */
    static boolean belongs(double x, double z) {
        double e = x+EAST, n = z+NORTH;
        return LandmarkModel.within(HOLLOW, e, n) || LandmarkModel.within(TEMPLE, e, n) || LandmarkModel.within(VALLEY, e, n) || LandmarkModel.within(LATER, x, z);
    }

    /**
     * Its head from the chin up in blocks of a metre. The face is as wide as it is high, with narrow eyes under a brow that only just
     * stands out, a mouth that is one thin line, and a flat scar for a nose. The cloth round it lies in stripes and gets wider down to
     * the shoulders, with a band across the forehead.
     */
    private static final class Head implements LandmarkModel.Carving {
        private static final Matter SKIN = Matter.carved(Blocks.SMOOTH_SANDSTONE.defaultBlockState(), Blocks.SMOOTH_SANDSTONE), SCAR = Matter.carved(Blocks.SANDSTONE.defaultBlockState(), Blocks.SANDSTONE);
        /** Behind the slits of its eyes and mouth. */
        private static final Matter DARK = Matter.carved(Blocks.OAK_PLANKS.defaultBlockState(), Blocks.BIRCH_PLANKS), DIM = Matter.carved(Blocks.BIRCH_PLANKS.defaultBlockState(), Blocks.BIRCH_PLANKS);
        /** The lower half of a block, under the slit of an eye or of the mouth. */
        private static final Matter SLIT = Matter.carved(Blocks.SMOOTH_SANDSTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM), Blocks.SMOOTH_SANDSTONE);
        /** A band of the cloth, and the way its edge slopes off to either side and to the front. */
        private static final Matter[] CLOTH = {Matter.carved(Blocks.SANDSTONE.defaultBlockState(), Blocks.CUT_SANDSTONE), Matter.carved(Blocks.BIRCH_PLANKS.defaultBlockState(), Blocks.BIRCH_PLANKS)};
        private static final Matter[][] SLOPE = {slopes(Blocks.SANDSTONE_STAIRS, Blocks.CUT_SANDSTONE), slopes(Blocks.BIRCH_STAIRS, Blocks.BIRCH_PLANKS)};
        /** The jaw, cut back below on either side, and the hollow under what is left of the nose. */
        private static final Matter[] JAW = {cut(Direction.WEST), cut(Direction.EAST)};
        private static final Matter NOSE = Matter.carved(Blocks.SANDSTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH).setValue(StairBlock.HALF, Half.TOP), Blocks.SANDSTONE);
        /** How far the cloth goes to either side, row by row from the chin up. */
        private static final int[] WIDE = {6, 5, 5, 4, 4, 3, 2};

        private static Matter[] slopes(Block stairs, Block far) {
            Matter[] out = new Matter[3];
            Direction[] high = {Direction.WEST, Direction.EAST, Direction.NORTH};
            for (int i = 0; i < 3; i++) out[i] = Matter.carved(stairs.defaultBlockState().setValue(StairBlock.FACING, high[i]).setValue(StairBlock.HALF, Half.BOTTOM), far);
            return out;
        }
        private static Matter cut(Direction high) {
            return Matter.carved(Blocks.SMOOTH_SANDSTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, high).setValue(StairBlock.HALF, Half.TOP), Blocks.SMOOTH_SANDSTONE);
        }

        @Override public int turn() { return 1; }
        @Override public int reach() { return 6; }
        @Override public int high() { return WIDE.length; }

        @Override @Nullable public Matter at(int side, int up, int ahead) {
            int across = Math.abs(side), wide = WIDE[up];
            if (ahead > 3 || ahead == 3 && across < 3) return up > 4 ? ahead == 4 && up == 5 && across < 3 ? CLOTH[1] : cloth(side, up, ahead) : face(side, up, ahead);
            // Its ears stand before the cloth.
            if (ahead == 3 && across == 3 && (up == 2 || up == 3)) return SKIN;
            return across > wide ? null : cloth(side, up, ahead);
        }

        @Nullable private static Matter face(int side, int up, int ahead) {
            int across = Math.abs(side), right = side > 0 ? 0 : 1;
            if (ahead > 4 || across > 2) return null;
            boolean eye = up == 3 && across > 0, mouth = up == 1 && across < 2;
            if (ahead == 3) return eye ? DARK : mouth ? DIM : SKIN;
            if (eye || mouth) return SLIT;
            if (up == 0 && across == 2) return JAW[right];
            return side == 0 && up == 2 ? NOSE : side == 0 && up == 3 ? SCAR : SKIN;
        }

        @Nullable private static Matter cloth(int side, int up, int ahead) {
            int across = Math.abs(side), wide = WIDE[up], next = up+1 < WIDE.length ? WIDE[up+1] : wide-1, front = up == 6 ? 2 : across == wide ? 1 : up == 5 ? 3 : 2, back = up == 6 ? -3 : -4;
            if (across > wide || ahead > front || ahead < back) return null;
            if (across == wide && next < wide) return SLOPE[up & 1][side > 0 ? 0 : 1];
            if (up == 6 && ahead == front) return SLOPE[0][2];
            return CLOTH[up & 1];
        }
    }
}
