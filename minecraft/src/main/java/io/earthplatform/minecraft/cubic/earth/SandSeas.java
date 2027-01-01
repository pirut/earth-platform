package io.earthplatform.minecraft.cubic.earth;

import java.util.Arrays;
import java.util.List;
import net.minecraft.util.Mth;

/**
 * Where the world's sand seas are. No measure tells sand from rock: Liwa and the Fossil Rock beside it are equally bright from orbit, the
 * maps of rock call Wadi Rum's sandstone loose sand and Erg Iguidi bedrock, and a cliff of 60 m is lost in a coarse survey. So the seas are a
 * list of rough outlines, drawn for this mod by hand from general knowledge, with no dataset or atlas traced. Inside one the ground is sand
 * whatever the maps say, but for the hills listed below; a sea in no outline keeps the rock that the maps give it.
 */
final class SandSeas {
    private SandSeas() {}

    /** Kilometres in a degree of latitude, and how far beyond its outline a sea can reach, in degrees. */
    private static final double KM = 111.2, MARGIN = 0.1;

    /**
     * One outline.
     *
     * @param at its corners, latitude and longitude in turn
     * @param edge kilometres over which the sea runs out, most of them beyond the outline: a sixteenth of its width
     */
    record Sea(String name, double[] at, double south, double west, double north, double east, double edge) {
        static Sea of(String name, double... at) {
            double south = 90, west = 180, north = -90, east = -180, twice = 0;
            for (int i = 0, j = at.length - 2; i < at.length; j = i, i += 2) {
                south = Math.min(south, at[i]);
                north = Math.max(north, at[i]);
                west = Math.min(west, at[i + 1]);
                east = Math.max(east, at[i + 1]);
                twice += at[j] * at[i + 1] - at[i] * at[j + 1];
            }
            double wide = Math.sqrt(Math.abs(twice) / 2 * Math.cos(Math.toRadians((south + north) / 2))) * KM;
            return new Sea(name, at, south, west, north, east, Mth.clamp(0.06 * wide, 0.25, 4));
        }

        /** Kilometres to the outline, positive inside. */
        double inside(double latitude, double longitude) {
            double wide = Math.cos(Math.toRadians(latitude)) * KM, nearest = Double.MAX_VALUE;
            boolean in = false;
            for (int i = 0, j = at.length - 2; i < at.length; j = i, i += 2) {
                double ax = (at[j + 1] - longitude) * wide, ay = (at[j] - latitude) * KM, bx = (at[i + 1] - longitude) * wide, by = (at[i] - latitude) * KM;
                if (ay > 0 != by > 0 && ax + (bx - ax) * ay / (ay - by) > 0) in = !in;
                nearest = Math.min(nearest, fromOrigin(ax, ay, bx, by));
            }
            return in ? nearest : -nearest;
        }
    }

    /** A hill of rock in a sea or beside one: the ground less than a number of kilometres from a line, or from a place where both its ends are one. */
    record Hill(String name, double latitude, double longitude, double toLatitude, double toLongitude, double around) {
        Hill(String name, double latitude, double longitude, double around) { this(name, latitude, longitude, latitude, longitude, around); }

        double outside(double latitude, double longitude) {
            double wide = Math.cos(Math.toRadians(latitude)) * KM;
            return fromOrigin((this.longitude - longitude) * wide, (this.latitude - latitude) * KM, (toLongitude - longitude) * wide, (toLatitude - latitude) * KM) - around;
        }
    }

    private static double fromOrigin(double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, long2 = dx * dx + dy * dy, along = long2 == 0 ? 0 : Mth.clamp(-(ax * dx + ay * dy) / long2, 0, 1);
        return Math.hypot(ax + along * dx, ay + along * dy);
    }

    static final List<Sea> SEAS = List.of(
            // Arabia
            Sea.of("Rub al Khali", 20.3, 46.0, 21.6, 47.6, 22.6, 49.3, 23.0, 51.2, 23.5, 52.6, 23.55, 54.0, 24.5, 54.7, 25.0, 55.25, 25.4, 55.6, 25.6, 55.85, 25.5, 55.95, 25.2, 55.88, 24.9, 55.84, 24.6, 55.8, 24.3, 55.65, 23.9, 55.5,
                    23.0, 55.55, 22.3, 55.3, 21.3, 55.5, 20.3, 55.1, 19.2, 53.4, 18.4, 51.6, 17.8, 49.5, 17.4, 47.6, 17.7, 46.2, 18.8, 45.8),
            Sea.of("Ramlat as-Sabatayn", 15.25, 45.45, 15.55, 45.6, 15.7, 46.2, 15.75, 47.15, 15.5, 46.9, 15.1, 46.1, 15.1, 45.7),
            Sea.of("Dahna", 28.0, 44.3, 27.0, 45.5, 26.0, 46.7, 25.0, 47.6, 24.0, 48.1, 23.0, 48.4, 23.0, 48.8, 24.0, 48.6, 25.0, 48.1, 26.1, 47.2, 27.1, 46.0, 28.2, 44.8),
            Sea.of("Nafud", 28.9, 38.8, 29.15, 39.4, 29.35, 40.1, 29.2, 41.0, 28.6, 42.3, 28.0, 42.8, 27.8, 42.0, 27.8, 41.0, 27.85, 40.0, 27.6, 39.7, 27.75, 39.1, 28.3, 39.0),
            Sea.of("Jafurah", 25.9, 49.75, 25.5, 49.95, 24.6, 50.5, 23.8, 50.8, 23.5, 50.0, 24.4, 49.7, 25.2, 49.8),
            Sea.of("Wahiba", 22.52, 58.65, 22.42, 59.0, 21.9, 59.2, 21.3, 58.95, 21.05, 58.65, 21.4, 58.45, 22.1, 58.45),
            // the east of the Sahara
            Sea.of("Great Sand Sea", 28.9, 25.3, 28.9, 26.2, 28.2, 26.8, 27.3, 26.8, 26.5, 27.1, 25.8, 27.0, 25.2, 26.5, 24.5, 25.9, 25.4, 25.3, 27.0, 24.9),
            Sea.of("Calanshio", 28.9, 22.0, 29.2, 23.5, 28.9, 24.7, 27.4, 24.5, 26.2, 23.7, 26.0, 22.6, 27.3, 21.9),
            Sea.of("Rebiana", 25.2, 20.2, 25.1, 21.8, 24.3, 22.5, 23.6, 21.6, 23.8, 20.2),
            Sea.of("Selima", 23.0, 28.2, 22.9, 29.8, 21.8, 30.3, 20.9, 29.4, 21.1, 27.7, 22.2, 27.2),
            Sea.of("Ubari", 28.2, 11.3, 28.2, 12.45, 27.7, 12.6, 27.5, 13.2, 27.35, 14.4, 27.0, 14.6, 26.85, 13.6, 26.6, 12.6, 26.3, 11.6, 26.4, 10.9, 27.3, 10.5, 27.8, 10.8),
            Sea.of("Murzuq", 25.9, 12.7, 25.8, 13.7, 25.2, 14.4, 24.3, 14.2, 24.0, 13.2, 24.3, 11.9, 25.3, 11.9),
            Sea.of("Bilma", 18.2, 13.5, 17.9, 15.0, 16.5, 15.4, 15.6, 14.0, 15.7, 12.3, 17.0, 12.2, 17.8, 12.9),
            Sea.of("Tenere", 20.2, 10.3, 20.0, 12.0, 18.8, 12.6, 17.3, 12.0, 16.8, 10.5, 17.6, 9.8, 19.0, 9.9),
            // and the west
            Sea.of("Issaouane", 28.2, 7.0, 28.15, 8.0, 27.9, 8.4, 27.4, 8.3, 26.75, 8.3, 26.8, 7.65, 27.25, 7.1, 27.4, 6.9, 27.7, 6.7, 28.0, 6.6),
            Sea.of("Tifernine", 27.4, 6.45, 27.4, 6.75, 27.0, 6.78, 26.65, 6.8, 26.65, 6.4, 27.1, 6.38),
            Sea.of("Admer", 24.6, 9.0, 24.4, 9.35, 24.0, 9.45, 23.5, 9.5, 23.4, 9.2, 24.0, 9.1, 24.3, 8.98),
            Sea.of("Grand Erg Oriental", 33.3, 7.6, 33.0, 8.7, 32.0, 9.4, 30.7, 9.2, 30.2, 8.7, 29.6, 7.8, 29.3, 6.4, 30.0, 5.6, 31.0, 6.5, 31.8, 6.7, 32.7, 7.0),
            Sea.of("Grand Erg Occidental", 31.9, -0.6, 32.0, 0.8, 31.5, 1.9, 30.8, 2.4, 30.1, 1.9, 29.7, 0.8, 29.8, -0.6, 30.4, -1.5, 31.2, -1.4),
            Sea.of("Er Raoui", 29.3, -2.5, 29.25, -1.9, 29.15, -1.4, 28.85, -1.0, 28.6, -1.3, 28.75, -1.8, 29.0, -2.25),
            Sea.of("Erg Chech", 27.2, -2.7, 27.3, -1.4, 26.3, -1.3, 25.3, -1.4, 24.5, -2.2, 24.2, -3.2, 23.7, -4.5, 23.9, -5.4, 24.6, -5.2, 25.0, -4.0, 25.7, -3.0, 26.4, -2.9),
            Sea.of("Erg Iguidi", 28.35, -4.6, 28.2, -3.7, 27.6, -3.8, 27.0, -4.9, 26.5, -5.8, 25.8, -6.4, 25.7, -6.9, 26.2, -6.9, 26.9, -6.2, 27.5, -5.4),
            Sea.of("Erg Chebbi", 31.22, -4.01, 31.21, -3.95, 31.11, -3.94, 31.055, -3.965, 31.05, -4.00, 31.12, -4.00, 31.17, -4.02),
            Sea.of("Erg Chigaga", 29.92, -6.1, 29.84, -5.98, 29.75, -6.2, 29.79, -6.42, 29.89, -6.38),
            Sea.of("Azefal and Akchar", 21.7, -14.2, 21.2, -13.6, 19.7, -15.2, 19.6, -15.9, 20.4, -15.8),
            Sea.of("Ouarane and Majabat", 21.3, -10.4, 21.5, -8.0, 21.0, -5.6, 19.6, -5.4, 18.7, -7.0, 19.4, -9.1, 20.3, -10.3),
            // southern Africa
            Sea.of("Namib", -23.05, 14.52, -23.55, 15.05, -24.2, 15.55, -24.6, 15.75, -25.05, 15.8, -25.15, 15.6, -25.5, 15.45, -25.8, 15.65, -26.05, 15.85, -26.25, 15.7, -26.2, 15.4, -26.6, 15.2, -26.0, 14.98, -25.0, 14.87, -24.0, 14.52, -23.2, 14.47),
            Sea.of("Skeleton Coast", -18.3, 12.05, -18.4, 12.2, -20.0, 13.15, -20.6, 13.38, -20.6, 13.22, -19.8, 12.85),
            Sea.of("Kalahari", -24.5, 19.5, -25.0, 20.0, -26.5, 20.6, -26.9, 21.2, -27.4, 21.1, -27.3, 20.5, -26.6, 20.1, -25.4, 19.4),
            // from Iran to India
            Sea.of("Rig-e Yalan", 30.95, 59.35, 30.9, 59.65, 30.75, 59.88, 30.5, 59.88, 30.2, 59.8, 29.65, 59.6, 29.6, 59.25, 29.85, 59.1, 30.4, 59.12, 30.7, 59.25),
            Sea.of("Rig-e Jenn", 34.35, 53.3, 34.5, 53.8, 34.3, 53.95, 33.95, 53.95, 33.85, 54.1, 33.65, 54.2, 33.7, 53.85, 33.85, 53.6, 34.0, 53.35),
            Sea.of("Rig-e Boland", 34.27, 51.55, 34.25, 51.70, 34.10, 51.74, 33.95, 51.85, 33.97, 51.72, 34.08, 51.58),
            Sea.of("Registan", 31.45, 64.5, 31.45, 65.2, 31.25, 65.6, 30.5, 66.0, 29.9, 65.8, 29.95, 65.2, 29.95, 64.6, 30.05, 63.9, 30.6, 64.15, 31.0, 64.35),
            Sea.of("Kharan", 28.25, 63.4, 28.3, 64.2, 28.25, 64.9, 27.9, 65.1, 27.75, 64.3, 27.9, 63.5),
            Sea.of("Thar", 28.5, 71.7, 28.3, 72.8, 27.5, 72.5, 27.3, 71.4, 26.9, 70.5, 26.2, 70.4, 25.3, 70.5, 25.0, 69.95, 26.0, 69.5, 27.2, 69.7, 28.0, 70.7),
            // Turan
            Sea.of("Karakum", 40.4, 56.6, 41.0, 58.4, 40.7, 60.4, 39.9, 62.4, 38.8, 63.7, 38.0, 64.0, 37.7, 62.5, 38.5, 60.5, 39.0, 58.5, 39.5, 56.7),
            Sea.of("Kyzylkum", 44.2, 63.0, 44.0, 65.1, 43.3, 66.6, 42.4, 67.1, 42.1, 66.0, 42.9, 64.9, 43.2, 63.3, 43.5, 62.2),
            Sea.of("Kyzylkum's south-west", 42.3, 61.7, 42.1, 62.7, 41.0, 63.3, 40.5, 62.9, 41.3, 61.7),
            Sea.of("Moyynqum", 44.9, 68.6, 44.5, 71.0, 43.9, 72.4, 43.7, 71.5, 44.2, 69.1),
            Sea.of("Saryesik-Atyrau", 46.2, 75.1, 45.9, 77.2, 45.2, 77.8, 45.0, 76.4, 45.6, 74.9),
            // China and Mongolia
            Sea.of("Gurbantunggut", 45.9, 86.5, 45.7, 87.4, 45.45, 88.0, 45.3, 88.6, 44.7, 89.3, 44.6, 87.5, 44.8, 86.0, 45.3, 85.7),
            Sea.of("Taklamakan", 40.6, 81.0, 40.8, 84.0, 40.6, 86.4, 39.9, 87.8, 39.0, 87.5, 38.2, 85.3, 37.5, 83.5, 37.3, 81.5, 37.5, 79.9, 38.0, 78.8, 38.9, 78.4, 39.4, 79.5),
            Sea.of("Kumtag", 40.35, 91.7, 40.35, 92.6, 40.05, 93.2, 39.9, 93.0, 39.62, 92.5, 39.55, 92.0, 39.4, 91.3, 39.9, 91.1, 40.1, 91.3),
            Sea.of("Dunhuang's Mingsha", 40.095, 94.66, 40.06, 94.81, 39.975, 94.80, 39.955, 94.42, 39.97, 94.37, 40.03, 94.50),
            Sea.of("Shanshan Kumtag", 42.86, 90.33, 42.87, 90.48, 42.72, 90.60, 42.54, 90.50, 42.52, 90.20, 42.58, 89.92, 42.77, 90.00, 42.77, 90.15),
            Sea.of("Badain Jaran", 41.35, 101.5, 41.5, 102.2, 41.1, 103.1, 40.5, 102.7, 40.25, 103.0, 39.9, 102.95, 39.5, 102.6, 39.5, 102.2, 39.6, 101.5, 39.85, 100.5, 40.0, 100.1, 40.4, 100.1, 40.5, 101.4),
            Sea.of("Tengger", 39.7, 104.15, 39.6, 104.6, 39.1, 105.1, 38.3, 105.2, 37.9, 105.1, 37.55, 104.9, 37.7, 104.1, 38.4, 103.5, 38.9, 103.7, 39.1, 104.1),
            Sea.of("Ulan Buh", 40.45, 106.45, 40.45, 106.7, 39.85, 106.65, 39.6, 106.5, 39.6, 106.0, 39.85, 106.0),
            Sea.of("Kubuqi", 40.5, 107.6, 40.45, 109.4, 40.25, 110.5, 40.18, 110.5, 40.2, 109.2, 40.05, 107.7),
            Sea.of("Khongoryn Els", 43.91, 101.70, 43.89, 101.95, 43.87, 102.1, 43.77, 102.3, 43.745, 102.5, 43.715, 102.5, 43.735, 102.25, 43.80, 102.0, 43.86, 101.68),
            // Australia
            Sea.of("Simpson", -23.7, 136.8, -24.0, 138.2, -25.3, 138.6, -26.5, 138.6, -27.1, 137.5, -26.5, 136.4, -25.5, 136.1, -24.4, 136.2),
            Sea.of("Strzelecki", -28.0, 140.3, -28.2, 141.2, -29.2, 141.2, -29.5, 140.4, -28.8, 139.9),
            Sea.of("Great Victoria", -27.7, 126.2, -27.6, 129.5, -28.3, 132.3, -29.3, 131.9, -29.2, 128.0, -28.7, 125.4),
            Sea.of("Great Sandy", -19.0, 122.7, -19.3, 125.0, -20.3, 127.4, -21.9, 127.3, -22.7, 125.0, -21.5, 122.8, -20.2, 121.8),
            // America
            Sea.of("Algodones", 33.12, -115.36, 32.95, -115.18, 32.75, -114.97, 32.69, -114.86, 32.70, -114.78, 32.85, -114.92, 33.00, -115.09, 33.14, -115.29),
            Sea.of("Gran Desierto", 32.43, -114.70, 32.30, -114.35, 32.10, -113.97, 31.80, -113.87, 31.57, -113.97, 31.75, -114.45, 32.10, -114.78),
            Sea.of("White Sands", 32.98, -106.33, 32.95, -106.21, 32.82, -106.18, 32.69, -106.27, 32.69, -106.38, 32.82, -106.40),
            Sea.of("Great Sand Dunes", 37.815, -105.60, 37.80, -105.53, 37.765, -105.505, 37.745, -105.515, 37.725, -105.56, 37.73, -105.61, 37.77, -105.64),
            Sea.of("Kelso", 34.96, -115.76, 34.955, -115.69, 34.90, -115.685, 34.875, -115.75, 34.885, -115.81, 34.92, -115.81),
            Sea.of("Eureka", 37.112, -117.690, 37.110, -117.658, 37.095, -117.657, 37.078, -117.672, 37.070, -117.688),
            Sea.of("Mesquite Flat", 36.66, -117.16, 36.66, -117.07, 36.61, -117.05, 36.605, -117.14),
            Sea.of("Dumont", 35.700, -116.235, 35.697, -116.19, 35.682, -116.19, 35.672, -116.232, 35.680, -116.243),
            Sea.of("Samalayuca", 31.35, -106.46, 31.33, -106.40, 31.24, -106.34, 31.17, -106.36, 31.18, -106.47, 31.27, -106.49),
            Sea.of("Huacachina", -14.04, -75.80, -14.06, -75.745, -14.16, -75.74, -14.25, -75.755, -14.31, -75.78, -14.31, -75.90, -14.20, -75.88, -14.10, -75.87),
            Sea.of("Cerro Blanco", -14.862, -74.86, -14.855, -74.82, -14.868, -74.797, -14.885, -74.81, -14.888, -74.855));

    static final List<Hill> HILLS = List.of(
            new Hill("Fossil Rock", 25.165, 55.84, 25.14, 55.836, 1.2),
            new Hill("Jebel Faya", 25.125, 55.845, 25.05, 55.812, 1.5),
            new Hill("Jebel Buhais", 25.03, 55.80, 25.01, 55.79, 1.3),
            new Hill("Qarn Nazwa", 25.02, 55.73, 0.7),
            new Hill("Umm Sinman", 28.015, 40.908, 27.985, 40.925, 1.9),
            new Hill("Umm Sinman's north", 28.03, 40.91, 28.07, 40.93, 1.2),
            new Hill("Jebel Ghawta", 27.965, 40.815, 27.87, 40.77, 1.5),
            new Hill("Mazartagh", 38.74, 79.85, 38.55, 80.72, 3),
            new Hill("Mazartagh's west", 38.86, 79.1, 38.72, 79.7, 2.5),
            new Hill("Adrar Madet", 18.75, 10.4, 18.6, 10.45, 5),
            new Hill("Tenere's middle", 18.72, 11.05, 18.55, 11.15, 4),
            new Hill("Tenere's south", 18.05, 10.53, 4),
            new Hill("Fachi", 18.3, 11.58, 18.05, 11.65, 4),
            new Hill("Agadem", 16.85, 13.3, 8),
            new Hill("Dibella", 17.6, 13.08, 17.45, 13.13, 5),
            new Hill("Hauchab", -25.33, 15.13, -25.4, 15.28, 6),
            new Hill("Sierra del Rosario", 32.17, -114.25, 32.07, -114.16, 3.5));

    /** The seas that can reach into each square of a degree. */
    private static final Sea[][] NEAR = new Sea[180 * 360][];
    static {
        for (Sea sea : SEAS) for (int i = Mth.floor(sea.south - MARGIN); i <= Mth.floor(sea.north + MARGIN); i++) for (int j = Mth.floor(sea.west - MARGIN); j <= Mth.floor(sea.east + MARGIN); j++) {
            Sea[] near = NEAR[(i + 90) * 360 + j + 180];
            near = near == null ? new Sea[1] : Arrays.copyOf(near, near.length + 1);
            near[near.length - 1] = sea;
            NEAR[(i + 90) * 360 + j + 180] = near;
        }
    }

    /** How a border wanders, each way about -1 to 1, in marks so many kilometres wide. */
    interface Wander { double at(boolean north, double wide); }

    /** How sure a place is to lie in a sea of sand, 0 to 1. A sea's border wanders by about half of its {@link Sea#edge}, a hill's by little. */
    static double share(double latitude, double longitude, Wander wander) {
        int row = Mth.floor(latitude) + 90, column = Math.floorMod(Mth.floor(longitude) + 180, 360);
        Sea[] near = row < 0 || row >= 180 ? null : NEAR[row * 360 + column];
        if (near == null) return 0;
        double share = 0, wide = Math.max(1, KM * Math.cos(Math.toRadians(latitude)));
        for (Sea sea : near) {
            double by = 0.7 * sea.edge, to = latitude + by * wander.at(true, 3 * sea.edge) / KM, over = longitude + by * wander.at(false, 3 * sea.edge) / wide;
            if (to < sea.south - MARGIN || to > sea.north + MARGIN || over < sea.west - MARGIN || over > sea.east + MARGIN) continue;
            share = Math.max(share, Mth.clamp(0.8 + sea.inside(to, over) / sea.edge, 0, 1));
        }
        if (share > 0) for (Hill hill : HILLS) if (Math.abs(latitude - hill.latitude) < 1 && Math.abs(longitude - hill.longitude) < 1.5)
            share = Math.min(share, Mth.clamp(0.5 + (hill.outside(latitude, longitude) + 0.15 * wander.at(true, 0.8)) / 0.4, 0, 1));
        return share;
    }
}
