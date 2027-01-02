package io.earthplatform.minecraft.cubic.earth;

import net.minecraft.util.Mth;

/**
 * Where great rivers lay down their mud: off their deltas, and along the coasts the sea carries it to. The sea is as shallow and as wide open
 * there as off a beach of sand or over a bank of seagrass, and no map the floor is made of tells them apart. So these are listed, by where
 * they are, for {@link ReefWaters}: general geography, each a middle and how far round it the floor is all mud. The beaches people go to from
 * the towns beside them, as Alexandria's and Vung Tau's, lie outside.
 */
final class MuddyCoasts {
    /** Latitude, longitude and kilometres. Half as far again from the middle there is none left. */
    private static final double[][] COASTS = {
            // The Gulf of Mexico: the Mississippi and the Atchafalaya, Mobile Bay, Galveston Bay with the Trinity. Then the Colorado's.
            {29.3, -89.6, 70}, {29.3, -91.3, 80}, {30.55, -87.98, 22}, {29.6, -94.87, 18}, {31.75, -114.75, 45},
            // The Magdalena, the Orinoco, and the mud of the Amazon, from its mouth along the Guianas.
            {11.0, -74.8, 25}, {8.9, -61.1, 95}, {0.3, -49.9, 200}, {3.3, -51.0, 110}, {5.0, -52.7, 80}, {5.8, -54.5, 90}, {6.3, -56.8, 90}, {7.4, -58.6, 90},
            // Africa: the Nile, the Niger, the Zambezi, the Rufiji.
            {31.5, 30.65, 44}, {31.25, 31.95, 22}, {4.6, 6.3, 110}, {-18.8, 36.3, 70}, {-7.85, 39.3, 28},
            // Asia, westwards from the Yellow River: the Yangtze and the coast north of it, the Pearl, the Red River, the Mekong, the Chao Phraya,
            // the Irrawaddy, the Ganges, the Mahanadi, the Godavari and the Krishna, the gulfs of Khambhat and Kutch, the Indus, the Shatt al-Arab.
            {37.8, 119.2, 60}, {31.6, 121.9, 70}, {33.3, 120.9, 90}, {22.5, 113.7, 28}, {20.2, 106.5, 42}, {9.75, 106.5, 60}, {8.8, 105.2, 60},
            {13.45, 100.5, 28}, {15.9, 95.5, 95}, {21.8, 89.1, 65}, {22.4, 90.9, 55}, {20.3, 86.8, 45}, {16.3, 82.0, 50}, {15.85, 81.0, 32}, {21.6, 72.5, 75}, {22.75, 70.1, 45},
            {24.0, 67.6, 80}, {30.0, 48.8, 65},
            // The Fly.
            {-8.4, 143.2, 80},
            // Europe: the Danube and the Po.
            {44.9, 29.6, 30}, {44.93, 12.5, 14},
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
