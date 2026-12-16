package io.earthplatform.minecraft.cubic.play.client;

import java.util.Arrays;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainProfileTest {
    private static TerrainProfile.Tile flat(int height) {
        float[] tile = new float[65536];
        Arrays.fill(tile,height);
        return TerrainProfile.Tile.encode(new int[65536],tile);
    }

    @Test void packedElevationsKeepFullResolutionAndRgbEvenAtGaps() {
        float[] heights = new float[65536];
        heights[0] = -400;
        heights[256] = -200;
        heights[2] = Float.NaN;
        heights[65535] = 3600;
        int[] colour = new int[65536];
        Arrays.fill(colour, 0xFFE4F356);
        var tile = TerrainProfile.Tile.encode(colour, heights);
        assertEquals(-400,tile.height(0,0));
        assertEquals(-200,tile.height(0,1));
        assertEquals(TerrainProfile.UNKNOWN,tile.height(2,0));
        assertEquals(3600,tile.height(255,255));
        for (int pixel : colour) assertEquals(0xE4F356,pixel & 0xFFFFFF);
    }

    @Test void errorsStayWithinHalfTheLocalStepEvenOnExtremeSlopes() {
        var random = new java.util.Random(732);
        float[] heights = new float[65536];
        for(int i=0; i<heights.length; i++) heights[i] = random.nextFloat()*21000-11900;
        var tile = TerrainProfile.Tile.encode(new int[65536], heights);
        for(int y=0; y<256; y++) for(int x=0; x<256; x++) {
            int step = tile.step()[(y>>3)*32+(x>>3)];
            assertEquals(heights[y*256+x],tile.height(x,y),step*.5+.5);
        }
    }

    @Test void profileUsesShortArcAndShowsMissingHeightsAsGaps() {
        var west = flat(800);
        var east = flat(-100);
        var section = TerrainProfile.trace(0,179,0,-179,key -> key == GlobeImagery.key(3,7,4) ? west
                : key == GlobeImagery.key(3,0,4) ? east : null);
        assertEquals(222.39,section.kilometres(),0.01);
        assertEquals(800,section.elevation()[0]);
        assertEquals(-100,section.elevation()[120]);
        assertEquals(800,section.high());
        assertEquals(-100,section.low());
        var empty = TerrainProfile.trace(10,30,11,31,key -> null);
        assertTrue(empty.high() < empty.low());
        assertTrue(Arrays.stream(empty.elevation()).allMatch(h -> h == TerrainProfile.UNKNOWN));
    }

    @Test void useSharpestAvailableGridAndRespectPole() {
        var fine = flat(123);
        var coarse = flat(456);
        TerrainProfile.Source data = key -> key == GlobeImagery.key(13,4096,4096) ? fine
                : key == GlobeImagery.key(3,4,4) ? coarse : null;
        assertEquals(123,TerrainProfile.sample(0,0,data));
        fine.colour()[0] = 0xFF000000;
        assertEquals(456,TerrainProfile.sample(0,0,data));
        assertEquals(TerrainProfile.UNKNOWN,TerrainProfile.sample(90,0,data));
    }

    @Test void flightPriorityLeavesSpaceForVisibleTilesAndDeduplicates() {
        var a = LongStream.range(0,120).boxed().toList();
        var b = LongStream.range(120,240).boxed().toList();
        var keys = EarthGlobeScreen.flightRequests(a,b);
        assertEquals(96,keys.size());
        assertEquals(120L,keys.getFirst());
        assertEquals(0L,keys.get(1));
        assertEquals(96,EarthGlobeScreen.flightRequests(a,a).stream().distinct().count());
    }
}
