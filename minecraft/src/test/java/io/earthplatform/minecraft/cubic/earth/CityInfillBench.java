package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.CubicSettings;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Draws a town from a kilometre off, as the houses of {@code CityInfill} are seen first. Takes the settings and the places of {@link RoofBench}, which
 * draws them from close by and counts them; {@code EARTH_ROOF_ONLY} has to name some.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_ROOF_ONLY", matches = ".+")
class CityInfillBench {
    @Test void town() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        Path cache = Path.of(System.getenv("EARTH_LANDMARK_CACHE"));
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, cache);
        List<String> only = List.of(System.getenv().getOrDefault("EARTH_ROOF_ONLY", "").split(","));
        System.setProperty("earthplatform.earth.cityStyle", "streets-v4");
        try {
            for (RoofBench.Place place : RoofBench.PLACES) if (only.contains(place.id())) {
                Path world = Files.createTempDirectory(cache, "infill-world");
                CubicSettings.pinEarth(world, EarthSettings.at(place.latitude(), place.longitude()), "", true);
                CityEarthGenerator city = (CityEarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
                double[] at = city.grid().toBlock(place.latitude(), place.longitude());
                int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
                int y = RoofBench.patiently(() -> city.surfaceY(x, z));
                List<BufferedImage> shots = new ArrayList<>();
                for (int level = 2; level <= 3; level++) {
                    int wide = 1024 << level - 2;
                    shots.add(LandmarkBench.shot(RoofBench.far(city, level, x - wide/2, z - wide/2, wide, y - 40, y + 120), x, y + 10, z, 205, 24, 960/(wide*.9), 960, (1 << level) + " m voxels, " + wide + " m across"));
                }
                LandmarkBench.sheet(place.id(), "wide", shots, 2);
            }
        } finally { System.clearProperty("earthplatform.earth.cityStyle"); }
    }
}
