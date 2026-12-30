package io.earthplatform.minecraft.cubic.earth;

import java.util.List;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * One famous thing the map has no shape for, and where it stands. To add one: write its {@link LandmarkModel} from public
 * facts, and give it a line in {@link #ALL}. A line that is in a release may not change under the same
 * {@link Landmarks#ID}, or saved worlds would no longer match their own ground.
 *
 * @param bearing  where it faces, in degrees clockwise from true north: its model's z axis
 * @param reach    how far the model and the mapped buildings it takes the place of go from its middle, in metres
 * @param whole    the model on its own ground
 * @param figure   the model on top of the mapped building under it, for {@link Footing#MAPPED_TOP}
 * @param claim    which mapped buildings it takes the place of
 */
record Landmark(String id, double latitude, double longitude, double bearing, Footing footing, double reach,
                Supplier<LandmarkModel> whole, @Nullable Supplier<LandmarkModel> figure, Claim claim) {
    /** What the foot of a model stands on. */
    enum Footing {
        /** Sea level: the model has its own ground. */
        SEA,
        /** The highest ground near its coordinates. The peaks of elevation data can lie some way off from the real ones. */
        SUMMIT,
        /** The roof of the mapped building at its coordinates, or a base of its own where that is not drawn. */
        MAPPED_TOP
    }

    /** Whether a mapped building makes way, from the middle of its outline in the model's metres, and its height. */
    @FunctionalInterface interface Claim { boolean takes(double x, double z, int height); }

    /** How far from its coordinates a {@link Footing#SUMMIT} is looked for, in metres. */
    static final int SUMMIT_REACH = 160;

    static final List<Landmark> ALL = List.of(
            // Faces southeast, square to its pedestal, whose sides OpenStreetMap has at 57 and 147 degrees.
            new Landmark("statue-of-liberty", 40.68925, -74.04453, 147, Footing.MAPPED_TOP, 75,
                    once(StatueOfLibertyModel::whole), once(StatueOfLibertyModel::figure),
                    // The fort and the pedestal are the map's own. Only something in the place of the figure goes.
                    (x, z, height) -> Math.hypot(x, z) < 12 && height > StatueOfLibertyModel.PEDESTAL + 3),
            // Faces the bay, a little north of east, as the chapel in its pedestal and the terrace before it do.
            new Landmark("christ-the-redeemer", -22.95192, -43.21046, 81, Footing.SUMMIT, 24,
                    once(ChristTheRedeemerModel::whole), null, (x, z, height) -> Math.hypot(x, z) < 14),
            // Its two halls differ in direction, so the model is laid out by the compass.
            new Landmark("sydney-opera-house", -33.8568, 151.2153, 0, Footing.SEA, 170,
                    once(SydneyOperaHouseModel::whole), null, (x, z, height) -> SydneyOperaHouseModel.belongs(x, z))
    );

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
