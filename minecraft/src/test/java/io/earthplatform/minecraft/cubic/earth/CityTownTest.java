package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CityInfill;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.play.EarthCountries;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Houses for streets without any, in a world: only in streets-v4, clear of landmarks, and a town to everyone who asks. */
class CityTownTest {
    @TempDir Path save;
    @BeforeAll static void bootstrap() throws Exception { if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries(); }

    private CityEarthGenerator city(EarthShorelineTest.SyntheticWorld world, GeoPoint home, CityEarthGenerator.Style style) {
        return new CityEarthGenerator(1234, EarthShorelineTest.biomes, EarthSettings.at(home.latitude(), home.longitude()), world.tiles, world.cover, null, null, null, null, save, false, style, null, true);
    }
    private static StructureSitesTest.Drawn streets(CityEarthGenerator city, GeoPoint home) {
        var drawn = new StructureSitesTest.Drawn(city.grid(), home, 900);
        for (int i = -400; i <= 400; i += 50) drawn.street("minor", -400, i, 400, i);
        return drawn;
    }

    @Test void onlyStreetsV4BuildsThemAndItsVillagesKeepClear() throws Exception {
        GeoPoint home = new GeoPoint(30.0087, 31.1715);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator now = city(world, home, CityEarthGenerator.Style.STREETS_V4), before = city(world, home, CityEarthGenerator.Style.HORIZON_V3);
            var drawn = streets(now, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z;
            assertEquals(List.of(), before.nearby(x - 128, z - 128, 256).buildings());
            assertFalse(Files.exists(save.resolve("cities").resolve("infill-" + CityInfill.ID)), "older styles leave nothing in the save either");
            List<CitySource.Building> houses = now.nearby(x - 128, z - 128, 256).buildings();
            assertTrue(houses.size() > 60, houses.size() + "");
            assertTrue(houses.stream().allMatch(b -> b.height() >= 4 && b.base() == 0));
            assertTrue(now.farFingerprint().endsWith(",infill=" + CityInfill.ID), now.farFingerprint());
            assertFalse(before.farFingerprint().contains("infill"));
            // They stand in the chunks, and the far levels draw the same ones.
            var b = houses.stream().max(java.util.Comparator.comparingInt(CitySource.Building::height)).orElseThrow();
            double[] ring = b.rings().getFirst();
            int mx = (int) ((ring[0] + ring[4]) / 2), mz = (int) ((ring[1] + ring[5]) / 2);
            assertTrue(now.skyTopY(mx, mz) >= now.surfaceY(mx, mz) + b.height() - 2, "no house at " + mx + ", " + mz);
            assertEquals(before.surfaceY(mx, mz), before.skyTopY(mx, mz));
            // No village in the middle of a town, though the map has no house of it.
            var ground = List.of(new net.minecraft.world.level.levelgen.structure.BoundingBox(x - 20, 70, z + 10, x - 10, 80, z + 20));
            for (CityEarthGenerator city : List.of(now, before)) {
                city.enableClearStructures();
                assertEquals(city == before, city.structureSites().test(ground));
            }
        }
    }

    @Test void theGroundOfALandmarkStaysOpen() throws Exception {
        Landmark tower = Landmark.ALL.stream().filter(m -> m.id().equals("tokyo-tower")).findFirst().orElseThrow();
        GeoPoint home = new GeoPoint(tower.latitude(), tower.longitude());
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(world, home, CityEarthGenerator.Style.STREETS_V4);
            var drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            Landmarks marks = new Landmarks(city.grid(), EarthGenerator.SEA, List.of(tower));
            List<CitySource.Building> houses = city.nearby((int) drawn.x - 250, (int) drawn.z - 250, 500).buildings();
            assertTrue(houses.size() > 60, houses.size() + "");
            for (var b : houses) {
                var box = new java.awt.geom.Rectangle2D.Double(b.rings().getFirst()[0], b.rings().getFirst()[1], 0, 0);
                for (int i = 2; i < 8; i += 2) box.add(b.rings().getFirst()[i], b.rings().getFirst()[i + 1]);
                assertTrue(marks.distance(box) > 0, "a house on the tower's ground");
            }
        }
    }

    @Test void theBordersKnowEveryCountryNamed() {
        Set<String> known = EarthCountries.all().stream().map(EarthCountries.Country::name).collect(Collectors.toSet()), named = new HashSet<>(CityInfill.countries());
        named.removeAll(known);
        assertEquals(Set.of(), named);
        assertTrue(new ArrayList<>(CityInfill.countries()).size() > 80);
    }
}
