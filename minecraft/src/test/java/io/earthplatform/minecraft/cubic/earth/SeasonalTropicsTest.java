package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** #369: rainforest climates on little rain, or on middling rain in dry ecoregions, are seasonal tropics in new worlds. */
class SeasonalTropicsTest {
    @Test void dryCaribbeanIsSeasonalAndWetForestStaysRainforest() {
        // Antigua and Kingston: monsoon climate by CHELSA on 1000 to 1500 mm.
        assertEquals(ClimateZone.TROPICAL_DRY, EarthGenerator.seasonalZone(ClimateZone.RAINFOREST, 1300, false));
        // Barbados: Caribbean shrublands on 1500 to 1800 mm.
        assertEquals(ClimateZone.TROPICAL_DRY, EarthGenerator.seasonalZone(ClimateZone.RAINFOREST, 1700, true));
        // The Congo's forests on 1500 to 1800 mm, in a moist forest ecoregion.
        assertEquals(ClimateZone.RAINFOREST, EarthGenerator.seasonalZone(ClimateZone.RAINFOREST, 1700, false));
        // St Lucia's mountains in a dry forest ecoregion's pixel, on over 2000 mm.
        assertEquals(ClimateZone.RAINFOREST, EarthGenerator.seasonalZone(ClimateZone.RAINFOREST, 2300, true));
        // Other zones are untouched.
        for (ClimateZone zone : ClimateZone.values()) if (zone != ClimateZone.RAINFOREST)
            assertEquals(zone, EarthGenerator.seasonalZone(zone, 500, true));
    }
}
