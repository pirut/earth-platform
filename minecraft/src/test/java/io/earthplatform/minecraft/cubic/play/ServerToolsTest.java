package io.earthplatform.minecraft.cubic.play;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

class ServerToolsTest {
    @Test void countriesAreFoundByPoint() {
        assertTrue(EarthCountries.all().size() > 200);
        assertEquals("France", EarthCountries.at(48.8566, 2.3522).name());
        assertEquals("Japan", EarthCountries.at(35.6762, 139.6503).name());
        assertEquals("Peru", EarthCountries.at(-13.1631, -72.5450).name());
        assertEquals("United States of America", EarthCountries.at(37.7459, -119.5332).name());
        assertNull(EarthCountries.at(30, -40), "the middle of the Atlantic");
    }

    @Test void borderTownsAreInTheirOwnCountry() {
        // #310: Drobeta-Turnu Severin, on the Romanian bank of the Danube, read as Serbia from the 1:50m borders.
        assertEquals("Romania", EarthCountries.at(44.627, 22.653).name());
        assertEquals("Serbia", EarthCountries.at(44.607, 22.613).name(), "Kladovo, across the river");
        assertEquals("Romania", EarthCountries.at(43.893, 25.965).name(), "Giurgiu");
        assertEquals("Bulgaria", EarthCountries.at(43.848, 25.954).name(), "Ruse");
        assertEquals("Germany", EarthCountries.at(52.342, 14.545).name(), "Frankfurt (Oder)");
        assertEquals("Poland", EarthCountries.at(52.350, 14.560).name(), "Słubice");
        assertEquals("Estonia", EarthCountries.at(59.377, 28.190).name(), "Narva");
        assertEquals("United States of America", EarthCountries.at(31.760, -106.487).name(), "El Paso");
        assertEquals("Mexico", EarthCountries.at(31.690, -106.424).name(), "Ciudad Juárez");
        assertEquals("Germany", EarthCountries.at(47.663, 9.175).name(), "Konstanz");
        assertEquals("Slovakia", EarthCountries.at(47.763, 18.122).name(), "Komárno");
        assertEquals("Hungary", EarthCountries.at(47.740, 18.120).name(), "Komárom");
    }

    @Test void aTownOnlyNamesItsCountryBesideABorderWithThatCountry() {
        // Away from any border the borders alone answer, whatever town is said to be near.
        assertEquals("France", EarthCountries.at(48.8566, 2.3522, (lat, lon) -> "Serbia").name());
        // Beside the Danube a town of either country there names it; a town said to be in a third country does not.
        assertEquals("Romania", EarthCountries.at(44.627, 22.653, (lat, lon) -> "Mehedinţi, Romania").name());
        assertEquals("Serbia", EarthCountries.at(44.627, 22.653, (lat, lon) -> "Serbia").name());
        String bordersAlone = EarthCountries.at(44.627, 22.653, (lat, lon) -> null).name();
        assertEquals(bordersAlone, EarthCountries.at(44.627, 22.653, (lat, lon) -> "Bavaria, Germany").name());
    }

    @Test void holesInCountriesStayOut() {
        assertEquals("Lesotho", EarthCountries.at(-29.6, 28.2).name());
        assertEquals("South Africa", EarthCountries.at(-26.2, 28.0).name());
    }

    @Test void countriesAreFoundByName() {
        assertEquals("Switzerland", EarthCountries.find("switzerland").orElseThrow().name());
        assertEquals("New Zealand", EarthCountries.find("New Zeal").orElseThrow().name());
        assertTrue(EarthCountries.find("xyzzy").isEmpty());
    }

    @Test void randomPointsStayInTheirLatitudes() {
        RandomSource random = RandomSource.create(1);
        for (int i = 0; i < 10_000; i++) {
            double[] point = EarthCommands.anywhere(random);
            assertTrue(point[0] >= EarthCommands.RANDOM_SOUTH && point[0] <= EarthCommands.RANDOM_NORTH);
            assertTrue(point[1] >= -180 && point[1] < 180);
        }
    }

    @Test void nearbyPointsStayWithinTheirDistance() {
        RandomSource random = RandomSource.create(2);
        GeoPoint centre = new GeoPoint(46.5, 7.9);
        for (int i = 0; i < 10_000; i++) {
            double[] point = EarthCommands.near(random, centre, 50);
            assertTrue(EarthRules.kilometers(centre.latitude(), centre.longitude(), point[0], point[1]) <= 50.5);
        }
        // Across the date line the longitude wraps.
        double[] wrapped = EarthCommands.near(RandomSource.create(3), new GeoPoint(-17, 179.99), 100);
        assertTrue(wrapped[1] >= -180 && wrapped[1] < 180);
    }

    @Test void bordersHoldTheirBoxAndCountry() {
        EarthSpawns.Border box = new EarthSpawns.Border(40, -10, 50, 10, "");
        assertTrue(box.contains(45, 0));
        assertFalse(box.contains(39, 0));
        EarthCountries.Country swiss = EarthCountries.find("Switzerland").orElseThrow();
        EarthSpawns.Border country = new EarthSpawns.Border(swiss.south(), swiss.west(), swiss.north(), swiss.east(), swiss.name());
        assertTrue(country.contains(46.95, 7.45), "Bern");
        assertFalse(country.contains(47.9, 7.8), "Freiburg, Germany, inside Switzerland's box");
        RandomSource random = RandomSource.create(4);
        for (int i = 0; i < 1000; i++) {
            double[] point = EarthCommands.within(random, box);
            assertTrue(box.contains(point[0], point[1]));
        }
    }

    @Test void distancesAndHeadings() {
        assertEquals(343.5, EarthRules.kilometers(51.5074, -0.1278, 48.8566, 2.3522), 2, "London to Paris");
        assertEquals("southeast", EarthRules.heading(51.5074, -0.1278, 48.8566, 2.3522));
        assertEquals("north", EarthRules.heading(0, 0, 10, 0));
        assertEquals("west", EarthRules.heading(0, 10, 0, 0));
    }

    @Test void guessesScoreByDistance() {
        assertEquals(5000, EarthGuess.points(0));
        assertTrue(EarthGuess.points(1400) > 2400 && EarthGuess.points(1400) < 2600);
        assertTrue(EarthGuess.points(20_000) < 1);
    }

    @Test void webMapAddressIsAnIpAddressOrNothing() {
        assertTrue(EarthAdmin.webMapAddress("0.0.0.0").isAnyLocalAddress());
        assertTrue(EarthAdmin.webMapAddress("").isAnyLocalAddress(), "blank answers on every network");
        assertTrue(EarthAdmin.webMapAddress(" 127.0.0.1 ").isLoopbackAddress());
        assertTrue(EarthAdmin.webMapAddress("localhost").isLoopbackAddress());
        assertTrue(EarthAdmin.webMapAddress("[::1]").isLoopbackAddress());
        assertEquals("192.168.1.20", EarthAdmin.webMapAddress("192.168.1.20").getHostAddress());
        assertNull(EarthAdmin.webMapAddress("not an address!"));
        assertNull(EarthAdmin.webMapAddress("example.com"), "host names are not looked up");
        assertNull(EarthAdmin.webMapAddress("300.1.1.1"));
    }
}
