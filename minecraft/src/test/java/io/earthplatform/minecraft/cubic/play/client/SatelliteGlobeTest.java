package io.earthplatform.minecraft.cubic.play.client;

import io.earthplatform.geography.globe.MapPixels;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SatelliteGlobeTest {
    @Test void defaultUrbanPaletteIsStoneAndTanRatherThanGrass() {
        int urban = GlobeImagery.coverColour(WorldCoverSource.BUILT_UP);
        int grass = GlobeImagery.coverColour(WorldCoverSource.GRASSLAND);
        assertNotEquals(grass,urban);
        assertTrue(((urban>>16)&255) >= ((urban>>8)&255));
    }

    @Test void satelliteRgbLeavesTheElevationResidualAvailableAtBuildingZoom() {
        int[] satellite = new int[65536]; Arrays.fill(satellite,0xFF917E62);
        float[] heights = new float[65536]; Arrays.fill(heights,42);
        var tile = TerrainProfile.Tile.encode(satellite,heights);
        assertEquals(42,tile.height(40,80));
        assertEquals(0x917E62,MapPixels.sample(tile.colour(),40,80));
        TerrainProfile.Source cache = key -> key==GlobeImagery.key(19,262144,262144) ? tile : null;
        assertEquals(42,TerrainProfile.sample(0,0,cache));
        assertEquals(42,TerrainProfile.sample(0,360,cache));
    }

    @Test void buildingZoomDemandWrapsAtTheDateLineWithoutRequestingAcrossThePlanet() {
        var keys = OrbitCoverage.visible(1600,900,25_000_000,26.7153,180,19);
        assertTrue(keys.stream().anyMatch(k -> (k>>>29 & 0x1FFFFFFF)<2));
        assertTrue(keys.stream().anyMatch(k -> (k>>>29 & 0x1FFFFFFF)>=(1<<19)-2));
        assertTrue(keys.size()<96);
        for (long key : keys) assertTrue((key & 0x1FFFFFFF)<(1<<19));
    }
}
