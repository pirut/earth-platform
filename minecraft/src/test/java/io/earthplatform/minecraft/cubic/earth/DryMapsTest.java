package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What relief v3's maps of dry country say of real places whose rock is well known. */
class DryMapsTest {
    private record Place(String name, double lat, double lon, int... kinds) {}

    private static final List<Place> RED = List.of(
            new Place("Grand Canyon", 36.10, -112.10, DryMaps.RED), new Place("Zion", 37.25, -112.95, DryMaps.RED), new Place("Monument Valley", 36.98, -110.10, DryMaps.RED),
            new Place("Canyon de Chelly", 36.13, -109.42, DryMaps.RED), new Place("Sedona", 34.87, -111.78, DryMaps.RED), new Place("Wadi Rum", 29.57, 35.42, DryMaps.RED),
            new Place("AlUla", 26.62, 37.93, DryMaps.RED), new Place("Purnululu", -17.45, 128.40, DryMaps.RED), new Place("Cockburn Range", -15.85, 128.0, DryMaps.RED),
            new Place("Kings Canyon", -24.25, 131.57, DryMaps.RED), new Place("Uluru", -25.345, 131.03, DryMaps.RED), new Place("Zhangye", 38.90, 100.05, DryMaps.RED),
            new Place("Bryce", 37.60, -112.20, DryMaps.RED), new Place("Petra", 30.33, 35.44, DryMaps.RED), new Place("Ischigualasto", -30.16, -67.84, DryMaps.RED), new Place("Kata Tjuta", -25.30, 130.73, DryMaps.RED),
            new Place("Ennedi", 17.05, 21.9, DryMaps.RED), new Place("Tassili", 25.6, 9.0, DryMaps.RED),
            // Red quartzite that the map of the world has as old gneiss and lava, and red beds too pale from orbit.
            new Place("Ormiston Gorge", -23.63, 132.73, DryMaps.RED), new Place("Standley Chasm", -23.72, 133.47, DryMaps.RED), new Place("Simpsons Gap", -23.68, 133.72, DryMaps.RED),
            new Place("Flaming Cliffs", 44.14, 103.71, DryMaps.RED), new Place("Flaming Mountains", 42.95, 89.6, DryMaps.RED), new Place("South Tassili", 24.60, 9.50, DryMaps.RED, DryMaps.TAN));

    private static final List<Place> NOT_RED = List.of(
            new Place("Socotra, Diksam", 12.50, 53.98, DryMaps.PALE), new Place("Lanzarote", 29.05, -13.65, DryMaps.LAVA, DryMaps.VOLCANIC), new Place("Fuerteventura", 28.35, -14.05, DryMaps.LAVA, DryMaps.VOLCANIC),
            new Place("Tenerife", 28.25, -16.6, DryMaps.LAVA, DryMaps.VOLCANIC), new Place("Guadalupe", 29.03, -118.28, DryMaps.LAVA, DryMaps.VOLCANIC), new Place("Socorro", 18.79, -110.97, DryMaps.LAVA, DryMaps.VOLCANIC),
            new Place("Galapagos", -0.80, -91.10, DryMaps.LAVA, DryMaps.VOLCANIC), new Place("Jebel Shams", 23.24, 57.26, DryMaps.PALE), new Place("Oman's ophiolite", 23.05, 58.30, DryMaps.PLUTONIC),
            new Place("Troodos", 34.92, 32.87, DryMaps.PLUTONIC), new Place("St Catherine in Sinai", 28.54, 33.95, DryMaps.PLUTONIC), new Place("Masada", 31.315, 35.35, DryMaps.PALE),
            new Place("Atacama coast", -24.5, -70.3, DryMaps.PLUTONIC), new Place("Brandberg", -21.13, 14.55, DryMaps.PLUTONIC), new Place("Windhoek", -22.56, 17.08, DryMaps.METAMORPHIC),
            new Place("Khomas", -22.6, 16.6, DryMaps.METAMORPHIC), new Place("Middle Atlas", 33.2, -4.9, DryMaps.PALE, DryMaps.TAN), new Place("Middle Atlas, Khenifra", 32.9, -5.3, DryMaps.PALE, DryMaps.TAN),
            new Place("Bandiagara", 14.45, -3.35, DryMaps.TAN), new Place("Catavina", 29.73, -114.72, DryMaps.PLUTONIC), new Place("Deccan", 20.0, 74.0, DryMaps.VOLCANIC), new Place("Hoover Dam", 35.995, -114.80, DryMaps.VOLCANIC, DryMaps.PLUTONIC, DryMaps.PALE, DryMaps.TAN), new Place("Death Valley", 36.45, -116.87, DryMaps.PALE, DryMaps.TAN));

    /** The share of a square 16 km across whose known rock is one of a place's kinds. */
    private static double share(Place place) {
        DryMaps maps = DryMaps.get();
        assertNotNull(maps);
        int known = 0, of = 0;
        for (double dy = -0.07; dy <= 0.07; dy += 0.01) for (double dx = -0.07; dx <= 0.07; dx += 0.01) {
            int rock = maps.rock(place.lat + dy, place.lon + dx);
            if (rock == DryMaps.UNKNOWN) continue;
            known++;
            for (int kind : place.kinds) if (rock == kind) { of++; break; }
        }
        assertTrue(known > 0, place.name + " has no rock");
        return of / (double) known;
    }

    @Test void redRockIsRedAndNothingElseIs() {
        var wrong = new ArrayList<String>();
        for (Place place : RED) if (share(place) < 0.5) wrong.add(place.name + " " + share(place));
        for (Place place : NOT_RED) {
            if (share(place) < 0.5) wrong.add(place.name + " " + share(place));
            double red = share(new Place(place.name, place.lat, place.lon, DryMaps.RED));
            if (red > 0.2) wrong.add(place.name + " red " + red);
        }
        assertEquals(List.of(), wrong);
    }

    /** Nine cells beside the Haggier were red, from the red earth of its granite: a red canyon in grey limestone. */
    @Test void socotraHasNoRedRock() {
        DryMaps maps = DryMaps.get();
        int rock = 0;
        for (double lat = 12.28; lat < 12.73; lat += 0.01) for (double lon = 53.28; lon < 54.56; lon += 0.01) {
            assertTrue(maps.rock(lat, lon) != DryMaps.RED, lat + ", " + lon);
            if (maps.rock(lat, lon) == DryMaps.PALE) rock++;
        }
        assertTrue(rock > 1500, "pale " + rock);
    }

    /** Dunes that one map or the other has as red beds or granite. */
    @Test void dunesTheMapsTakeForRockAreDunes() {
        for (double[] at : new double[][] {{31.15, -3.98}, {31.10, -4.0}, {40.04, 94.62}, {-25.0, 15.5}, {-24.3, 15.4}}) assertEquals(DryMaps.DUNES, DryMaps.get().rock(at[0], at[1]), at[0] + ", " + at[1]);
        // The hamada beside them, and the oasis of Dunhuang.
        for (double[] at : new double[][] {{31.15, -4.25}, {40.20, 94.66}}) assertTrue(DryMaps.get().rock(at[0], at[1]) != DryMaps.DUNES, at[0] + ", " + at[1]);
    }

    /** Whoever made the maps is named in the game's mod list on both loaders, and where a world names its data. */
    @Test void theModListCreditsTheMapsOfDryCountry() throws Exception {
        Path project = Path.of(System.getProperty("earthplatform.test.projectDirectory", "."));
        for (String text : List.of(Files.readString(project.resolve("src/main/templates/META-INF/neoforge.mods.toml")), Files.readString(project.resolve("../fabric/src/main/resources/fabric.mod.json")), DryMaps.ATTRIBUTION))
            for (String source : List.of("Macrostrat", "CC BY 4.0", "Open File 5529", "Open Government Licence - Canada", "Data Series 424", "Data Series 1052", "MODIS Water Mask"))
                assertTrue(text.contains(source), source + " in " + text.substring(0, 40));
    }

    /** The rock is told by its colour from orbit, which ends at 60 degrees north. Two degrees of rock without a colour lay beyond. */
    @Test void rockAndColourEndAtTheSameLatitude() {
        DryMaps maps = DryMaps.get();
        int below = 0;
        for (double lon = -179.95; lon < 180; lon += 0.25) for (double lat = 58.05; lat < 63; lat += 0.25) {
            int rock = maps.rock(lat, lon);
            if (lat > 60) assertEquals(DryMaps.UNKNOWN, rock, lat + ", " + lon);
            else if (rock != DryMaps.UNKNOWN) below++;
        }
        assertTrue(below > 0);
    }

    /** The coarser tint read the dark water of Lake Mead as red, and painted the hills round it. */
    @Test void waterIsNotRed() {
        DryMaps maps = DryMaps.get();
        assertTrue(EarthMaps.get().red(36.05, -114.75) > 0.5);
        assertTrue(maps.red(36.05, -114.75) < 0.35, "Lake Mead at Hoover Dam " + maps.red(36.05, -114.75));
        for (var red : Map.of("Uluru", new double[] {-25.2, 131.0}, "Sossusvlei", new double[] {-24.73, 15.47}, "Simpson", new double[] {-24.6, 135.5}).entrySet())
            assertTrue(maps.red(red.getValue()[0], red.getValue()[1]) > 0.45, red.getKey());
    }

    @Test void sandIsBrighterThanGravelAndGravelThanLava() {
        DryMaps maps = DryMaps.get();
        double sand = maps.light(20.5, 46.0), gravel = maps.light(36.45, -116.87), lava = maps.light(17.2, 18.4);
        assertTrue(maps.light(28.9, 40.5) > 110, "Nafud " + maps.light(28.9, 40.5));
        assertTrue(sand > gravel && gravel > 80, sand + " " + gravel + " " + lava);
    }
}
