package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class VolcanoesTest {
    private static boolean near(double lat, double lon, double metres) { return Volcanoes.get().near(lat, lon, metres, i -> true); }

    @Test void theListIsWholeSortedAndOnEarth() {
        Volcanoes list = Volcanoes.get();
        assertTrue(list.size() > 3000 && list.size() < 6000, "volcanoes: " + list.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            assertTrue(Math.abs(list.latitude(i)) <= 90 && Math.abs(list.longitude(i)) <= 180);
            assertTrue(i == 0 || list.latitude(i) >= list.latitude(i - 1), "out of order at " + i);
            assertTrue(seen.add(list.latitude(i) + " " + list.longitude(i)), "twice at " + i);
        }
    }

    @Test void volcanoesAreListedAndOtherLoneSummitsAreNot() {
        double[][] volcanoes = {{37.751, 14.993}, {43.353, 42.439}, {19.030, -97.268}, {-1.507, 29.450}, {-39.637, -71.502}, {-39.420, -71.940}, {-39.296, 174.064}, {13.257, 123.685}, {35.361, 138.728}};
        for (double[] at : volcanoes) assertTrue(near(at[0], at[1], 2000), at[0] + " " + at[1]);
        // Makian, at its summit and not where Wikidata has it.
        assertTrue(near(0.317, 127.393, 200) && !near(0.333, 127.367, 1000));
        // Dillon Cone is greywacke.
        assertFalse(near(-42.272, 173.224, 11_000));
        // Dachstein, Athos, Hermon, Psiloritis, Kinabalu, San Jacinto, Canigou, Olympus, Triglav, Matterhorn and Mont Blanc.
        double[][] others = {{47.475, 13.606}, {40.157, 24.327}, {33.416, 35.857}, {35.226, 24.771}, {6.075, 116.558}, {33.815, -116.679}, {42.519, 2.457}, {40.086, 22.359}, {46.378, 13.837}, {45.976, 7.658}, {45.833, 6.865}};
        for (double[] at : others) assertFalse(near(at[0], at[1], 11_000), at[0] + " " + at[1]);
    }

    @Test void distancesAreGroundMetresAndCrossTheAntimeridian() {
        double metre = 1 / Volcanoes.DEGREE;
        Volcanoes list = new Volcanoes(new double[] {-16.817, 0, 60, 60}, new double[] {-179.967, 0, 100, 100.05});
        assertTrue(list.near(-16.817, 179.995, 5000, i -> i == 0));
        assertTrue(list.near(-16.817, 180.033, 1, i -> i == 0));
        assertFalse(list.near(-16.817, 179.95, 5000, i -> true));
        for (double far : new double[] {4900, 5100}) for (int side = -1; side <= 1; side += 2) {
            assertEquals(far < 5000, list.near(side * far * metre, 0, 5000, i -> true));
            assertEquals(far < 5000, list.near(0, side * far * metre, 5000, i -> true));
            assertEquals(far < 5000, list.near(60, 100 - far * metre / Math.cos(Math.toRadians(60)), 5000, i -> true));
        }
        // The test may turn one down and take the next.
        assertTrue(list.near(60, 100.02, 5000, i -> i == 3));
        assertFalse(list.near(60, 100.02, 5000, i -> i < 2));
    }
}
