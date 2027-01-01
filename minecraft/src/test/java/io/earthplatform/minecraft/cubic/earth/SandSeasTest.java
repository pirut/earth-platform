package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SandSeasTest {
    private static double share(double latitude, double longitude) { return SandSeas.share(latitude, longitude, (north, wide) -> 0); }

    @Test void everySeaIsAnOutlineOnTheMap() {
        var names = new HashSet<String>();
        for (SandSeas.Sea sea : SandSeas.SEAS) {
            assertTrue(names.add(sea.name()), sea.name());
            assertTrue(sea.at().length >= 8 && sea.at().length % 2 == 0, sea.name());
            assertTrue(sea.south() > -60 && sea.north() < 60 && sea.west() > -179 && sea.east() < 179 && sea.north() - sea.south() < 10 && sea.east() - sea.west() < 11, sea.name());
            // Each has a place that is all sand.
            double most = -1;
            for (int j = 1; j < 40; j++) for (int i = 1; i < 40; i++) {
                double lat = sea.south() + (sea.north() - sea.south()) * j / 40, lon = sea.west() + (sea.east() - sea.west()) * i / 40;
                if (sea.inside(lat, lon) > most) most = share(lat, lon) == 1 ? sea.inside(lat, lon) : most;
            }
            assertTrue(most > 0, sea.name());
            // No sides cross.
            for (int a = 0; a < sea.at().length; a += 2) for (int b = a + 4; b < sea.at().length; b += 2) if (a > 0 || b < sea.at().length - 2) assertFalse(crossed(sea.at(), a, b), sea.name());
        }
    }

    private static boolean crossed(double[] at, int a, int b) { return turn(at, a, a + 2, b) != turn(at, a, a + 2, b + 2) && turn(at, b, b + 2, a) != turn(at, b, b + 2, a + 2); }

    private static boolean turn(double[] at, int a, int b, int c) {
        int n = at.length;
        return (at[b % n] - at[a % n]) * (at[(c + 1) % n] - at[(a + 1) % n]) - (at[(b + 1) % n] - at[(a + 1) % n]) * (at[c % n] - at[a % n]) > 0;
    }

    @Test void everyHillIsRock() {
        for (SandSeas.Hill hill : SandSeas.HILLS) {
            assertEquals(0, share(hill.latitude(), hill.longitude()), hill.name());
            assertEquals(0, share(hill.toLatitude(), hill.toLongitude()), hill.name());
        }
        // The dunes beside Fossil Rock and Jebel Buhais, and on the far side of Umm Sinman.
        for (double[] at : new double[][] {{25.15, 55.78}, {25.03, 55.76}, {28.02, 40.80}}) assertEquals(1, share(at[0], at[1]), at[0] + ", " + at[1]);
    }

    /** From dune to rock the share falls by small steps, along a way out of each sea and over each of a list of places without sand. */
    @Test void theEdgeIsSoft() {
        for (SandSeas.Sea sea : SandSeas.SEAS) for (double lat = (sea.south() + sea.north()) / 2, lon = sea.west() - 0.05, before = share(lat, lon); lon < sea.east() + 0.05; lon += 0.0002) {
            double now = share(lat, lon);
            assertEquals(before, now, 0.12, sea.name() + " at " + lon);
            before = now;
        }
        for (var place : Map.of("Wadi Rum", new double[] {29.57, 35.42}, "Mides", new double[] {34.40, 7.92}, "Siwa", new double[] {29.3, 25.5}, "the kaluts of the Lut", new double[] {30.6, 58.0}, "Dubai", new double[] {25.2, 55.27}).entrySet())
            assertEquals(0, share(place.getValue()[0], place.getValue()[1]), place.getKey());
        assertEquals(0, share(90, 180));
        assertEquals(0, share(-90, -180));
    }
}
