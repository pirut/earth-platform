package io.earthplatform.minecraft.cubic.earth;

import java.util.List;
import java.util.function.Supplier;

/**
 * One famous thing the map has no shape for, and where it stands. To add one: write its {@link LandmarkModel} from public
 * facts, and give it a line in {@link #ALL}. A line that is in a release may not change under the same
 * {@link Landmarks#ID}, or saved worlds would no longer match their own ground.
 *
 * @param bearing  where it faces, in degrees clockwise from true north: its model's z axis
 * @param reach    how far the model and the mapped buildings it takes the place of go from its middle, in metres. Nothing of
 *                 it may lie further out: it is not asked for there
 * @param open     how far from its middle no tree takes root, in metres, near and far. That can be further than the reach, and the edge
 *                 of the clearing wanders up to {@link Landmarks#WANDER} of it further out.
 *                 Trees of a map of forests would hide a statue that is no taller than they are
 * @param kept     how far from its middle its grounds are looked after, in metres: the grass is mown, and where they end at water that
 *                 is a wall of gray stone. Trees on them stay
 * @param seen     how far from its middle that goes which one knows it by, in metres
 * @param finer    by how many levels that is drawn finer from afar than the ground round it, see {@link io.earthplatform.minecraft.cubic.far.Far.Sight}.
 *                 So its strokes are still about a voxel wide where people look at it from. Each level more is four times the columns
 * @param model    the whole of it, from its foot on the ground up
 * @param claim    which mapped buildings it takes the place of
 */
record Landmark(String id, double latitude, double longitude, double bearing, Footing footing, double reach, double open, double kept, double seen, int finer,
                Supplier<LandmarkModel> model, Claim claim) {
    /** What the foot of a model stands on. */
    enum Footing {
        /** Sea level: the model has its own ground. */
        SEA(true),
        /** The highest ground near its coordinates. The peaks of elevation data can lie some way off from the real ones. */
        SUMMIT(false),
        /** The ground at its coordinates. Where that falls away round it, its walls go down to it. */
        GROUND(false),
        /** The same, but it is the model's height 0 that is level with that ground, and the model goes on below it, down a cliff. */
        LEDGE(false),
        /** As GROUND, in the middle of a block, and what hangs out from it leaves alone all that is below: it is far up, and thin. */
        MAST(false),
        /** The same, for what stands in a hollow of its own: a floor level with that ground, with what is higher round it cut away. */
        FLOOR(true),
        /**
         * The middle height of the ground in a ring {@link Landmark#RING} round it: for what the elevation data has a part of,
         * so that the ground at its own coordinates is no guide.
         */
        LEVEL(true);

        /** Whether ground that lies higher than a landmark is cut away for it. Elsewhere it stays, and covers that part. */
        final boolean cuts;
        Footing(boolean cuts) { this.cuts = cuts; }
    }

    /** Whether a mapped building makes way, from the middle of its outline in the model's metres. */
    @FunctionalInterface interface Claim { boolean takes(double x, double z); }

    /** How far out a {@link Footing#LEVEL} asks for the ground, in metres. */
    static final int RING = 165;
    /** How far from its coordinates a {@link Footing#SUMMIT} is looked for, in metres. */
    static final int SUMMIT_REACH = 160;
    /**
     * The most metres of ground to a block a landmark is drawn at. Heights stay real while the ground shrinks, so past this
     * a statue would be a pole and its arms would be lost.
     */
    static final double COARSEST_GROUND = 2.5;

    static final List<Landmark> ALL = List.of(
            // Faces southeast, square to its pedestal, whose sides OpenStreetMap has at 57 and 147 degrees.
            new Landmark("statue-of-liberty", 40.68925, -74.04453, 147, Footing.GROUND, 75, 56, 330, 30, 1,
                    // All of its island is a park, whose farthest corner lies 294 m off. The next shore is twice as far.
                    // The map has the fort, the steps and the pedestal in 22 parts round one middle, and nothing else within 45 m of it.
                    once(StatueOfLibertyModel::whole), (x, z) -> Math.hypot(x, z) < 12),
            // Faces the bay, a little north of east, as the chapel in its pedestal and the terrace before it do.
            new Landmark("christ-the-redeemer", -22.95192, -43.21046, 81, Footing.SUMMIT, 36, 72, 0, 20, 1,
                    // The woods below it are as tall as it stands high over them, and on one side the ground falls slowly.
                    once(ChristTheRedeemerModel::whole), (x, z) -> Math.hypot(x, z) < 14),
            // Its two halls differ in direction, so the model is laid out by the compass.
            new Landmark("sydney-opera-house", -33.8568, 151.2153, 0, Footing.SEA, 200, 0, 0, 100, 1,
                    once(SydneyOperaHouseModel::whole), SydneyOperaHouseModel::belongs),
            // Every stone is laid out by the compass.
            new Landmark("stonehenge", 51.17886, -1.8262, 0, Footing.GROUND, 82, 75, 50, 20, 1,
                    // Mown as far as its bank, and a meadow past that.
                    once(StonehengeModel::whole), (x, z) -> Math.hypot(x, z) < 20),
            // Inland, with their backs to the sea, on open grass as far as one can see. The middle and the direction are those of the platform in OpenStreetMap.
            new Landmark("ahu-tongariki", -27.12598, -109.27707, 304, Footing.GROUND, 90, 400, 0, 50, 1,
                    once(AhuTongarikiModel::whole), (x, z) -> false),
            // The place is on the ridge behind the heads, where the elevation data has it.
            new Landmark("mount-rushmore", 43.878902, -103.459249, 118, Footing.LEDGE, 88, 80, 0, 50, 1,
                    once(MountRushmoreModel::whole), (x, z) -> false),
            // Nine that stand side by side, each on its own piece of the slope.
            letter(1, 'H', 34.134029, -118.322164, 179, 9.7),
            letter(2, 'O', 34.134000, -118.322025, 184, 7.6),
            letter(3, 'L', 34.134022, -118.321890, 172, 9.2),
            letter(4, 'L', 34.134036, -118.321789, 171, 7.4),
            letter(5, 'Y', 34.134048, -118.321688, 171, 9.2),
            letter(6, 'W', 34.134091, -118.321556, 171, 11.0),
            letter(7, 'O', 34.134105, -118.321419, 178, 9.6),
            letter(8, 'O', 34.134124, -118.321282, 174, 8.8),
            letter(9, 'D', 34.134084, -118.321122, 182, 8.5),
            // Its legs are at the corners of a square whose sides OpenStreetMap has at 33.5 and 123.5 degrees.
            new Landmark("tokyo-tower", 35.658592, 139.745452, 123.5, Footing.GROUND, 70, 64, 0, 50, 1,
                    // Its own parts: those up the middle, and those that follow a leg. Others stand just outside.
                    once(TokyoTowerModel::whole), (x, z) -> Math.hypot(x, z) < 30 || Math.abs(Math.abs(x)-Math.abs(z)) < 14 && Math.hypot(x, z) < 66),
            new Landmark("pyramid-of-khufu", 29.979173, 31.134216, 0, Footing.GROUND, 166, 0, 0, 0, 0,
                    // With the two pits of its boats on the east side, which the map has as buildings.
                    once(GizaModel::khufu), (x, z) -> Math.hypot(x, z) < 15 || Math.abs(x-141) < 6 && Math.abs(Math.abs(z)-61) < 12),
            // The elevation data still has a part of this one, up to 19 m high along its south side.
            new Landmark("pyramid-of-khafre", 29.975989, 31.130733, 0, Footing.LEVEL, 192, 0, 0, 0, 0,
                    // With the small ruin before that side, which the map has too.
                    once(GizaModel::khafre), (x, z) -> Math.hypot(x, z) < 15 || Math.hypot(x-1.5, z+146) < 8),
            new Landmark("pyramid-of-menkaure", 29.972509, 31.128261, 0, Footing.GROUND, 76, 0, 0, 0, 0,
                    once(GizaModel::menkaure), (x, z) -> Math.hypot(x, z) < 15),
            // Its place is the floor before the paws; the statue goes back from there to the west, and its two temples lie to the east.
            new Landmark("great-sphinx", 29.975278, 31.138016, 0, Footing.FLOOR, 98, 0, 0, 76, 1, once(SphinxModel::whole), SphinxModel::belongs),
            // Three beside Khufu's and three beside Menkaure's.
            queen("g1a", 29.978868, 31.136212, 22.5, 30, 11), queen("g1b", 29.978342, 31.136214, 23, 30, 14), queen("g1c", 29.977878, 31.136204, 23, 29.6, 17),
            queen("g3a", 29.971622, 31.128303, 18, 23, 19), queen("g3b", 29.971631, 31.127809, 16, 21.2, 15), queen("g3c", 29.971616, 31.127340, 15, 21.2, 15)
    );

    private static Landmark letter(int place, char letter, double latitude, double longitude, double bearing, double wide) {
        return new Landmark("hollywood-sign-" + place, latitude, longitude, bearing, Footing.GROUND, 14, 14, 0, 6, 2,
                once(() -> HollywoodSignModel.letter(letter, wide)), (x, z) -> Math.hypot(x, z) < 5);
    }

    private static Landmark queen(String place, double latitude, double longitude, double half, double full, double high) {
        return new Landmark("pyramid-" + place, latitude, longitude, 0, Footing.GROUND, 36, 0, 0, 0, 0,
                once(() -> GizaModel.queen(half, full, high)), (x, z) -> Math.hypot(x, z) < 6);
    }

    /** Models are the same for every world, and only made once somebody comes near. */
    private static Supplier<LandmarkModel> once(Supplier<LandmarkModel> maker) {
        return new Supplier<>() {
            private volatile LandmarkModel made;
            @Override public LandmarkModel get() {
                LandmarkModel ready = made;
                if (ready != null) return ready;
                synchronized (this) {
                    if (made == null) made = maker.get();
                    return made;
                }
            }
        };
    }
}
