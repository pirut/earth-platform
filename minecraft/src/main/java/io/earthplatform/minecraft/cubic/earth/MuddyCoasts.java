package io.earthplatform.minecraft.cubic.earth;

import net.minecraft.util.Mth;

/**
 * Where great rivers lay down their mud: off their deltas, and along the coasts the sea carries it to. The sea is as shallow and as wide open
 * there as off a beach of sand or over a bank of seagrass, and no map the floor is made of tells them apart. So these are listed, by where
 * they are, for {@link ReefWaters}: general geography, each a middle and how far round it the floor is all mud.
 */
final class MuddyCoasts {
    /** Latitude, longitude and kilometres. Half as far again from the middle there is none left. */
    private static final double[][] COASTS = {
            // The Gulf of Mexico: the Mississippi and the Atchafalaya, Mobile Bay, Galveston Bay with the Trinity. Then the Colorado's.
            {29.3, -89.6, 70}, {29.3, -91.3, 80}, {30.5, -88.0, 24}, {29.55, -94.87, 20}, {31.75, -114.75, 45},
            // The Magdalena, the Orinoco, and the mud of the Amazon, from its mouth along the Guianas.
            {11.0, -74.8, 25}, {9.0, -61.2, 110}, {0.3, -49.9, 200}, {3.3, -51.0, 110}, {5.0, -52.7, 80}, {5.8, -54.5, 90}, {6.3, -56.8, 90}, {7.4, -58.6, 90},
            // Africa: the Nile, the Niger, the Zambezi, the Rufiji.
            {31.35, 30.4, 50}, {31.4, 31.9, 65}, {4.6, 6.3, 110}, {-18.8, 36.3, 70}, {-7.8, 39.4, 40},
            // Asia, westwards from the Yellow River: the Yangtze and the coast north of it, the Pearl, the Red River, the Mekong, the Chao Phraya,
            // the Irrawaddy, the Ganges, the Mahanadi, the Godavari and the Krishna, the gulfs of Khambhat and Kutch, the Indus, the Shatt al-Arab.
            {37.8, 119.2, 60}, {31.6, 121.9, 70}, {33.3, 120.9, 90}, {22.35, 113.7, 45}, {20.25, 106.55, 50}, {9.9, 106.6, 80}, {8.8, 105.2, 60},
            {13.4, 100.6, 35}, {15.9, 95.4, 110}, {21.8, 89.7, 130}, {20.3, 86.8, 45}, {16.3, 82.0, 50}, {15.9, 80.9, 40}, {21.6, 72.5, 75}, {22.8, 69.8, 60},
            {24.0, 67.6, 85}, {30.0, 48.8, 65},
            // The Fly.
            {-8.4, 143.2, 80},
            // Europe: the Danube and the Po.
            {44.9, 29.6, 30}, {44.95, 12.45, 18},
    };
    private static final double KM = 111.2;

    private MuddyCoasts() {}

    /** How much of the floor is a river's mud, 0 to 1. */
    static double at(double latitude, double longitude) {
        double mud = 0;
        for (double[] coast : COASTS) {
            double north = (latitude - coast[0]) * KM;
            if (Math.abs(north) >= 1.5 * coast[2]) continue;
            double east = Mth.positiveModulo(longitude - coast[1] + 180, 360) - 180;
            east *= KM * Math.cos(Math.toRadians(latitude));
            mud = Math.max(mud, 1 - SeaFloor.ramp(Math.hypot(north, east), coast[2], 1.5 * coast[2]));
        }
        return mud;
    }
}
