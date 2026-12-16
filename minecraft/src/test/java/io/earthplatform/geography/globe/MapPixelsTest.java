package io.earthplatform.geography.globe;

import io.earthplatform.geography.GeoPoint;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MapPixelsTest {
    @Test void mercatorPositionsMatchTheGeographicGridAtEveryMapZoom() {
        for (double lat : new double[]{-79.9712,0,26.7153,51.5074,79.9356})
            for (double lon : new double[]{-179.99999,-80.0534,0,179.99999})
                for (int zoom : new int[]{3,14,19}) {
                    GeoPoint p = new GeoPoint(lat,lon);
                    double x = MercatorGrid.UNIT.pixelX(MercatorGrid.UNIT.blockX(p),zoom)/256;
                    double y = MercatorGrid.UNIT.pixelY(MercatorGrid.UNIT.blockZ(p),zoom)/256;
                    assertEquals(x,MapPixels.x(lon,zoom),1e-7);
                    assertEquals(y,MapPixels.y(lat,zoom),1e-7);
                }
    }

    @Test void wrapsLongitudeAndClampsOnlyTheMapPolarCap() {
        for (int zoom : new int[]{3,14,19}) {
            assertEquals(0,MapPixels.x(180,zoom));
            assertEquals(MapPixels.x(-180,zoom),MapPixels.x(540,zoom));
            assertEquals(MapPixels.x(-179.9,zoom),MapPixels.x(180.1,zoom),1e-8);
            assertEquals(MapPixels.y(85,zoom),MapPixels.y(90,zoom));
            assertEquals(MapPixels.y(-85,zoom),MapPixels.y(-90,zoom));
            assertEquals(1<<zoom,MapPixels.y(79,zoom)+MapPixels.y(-79,zoom),1e-7);
        }
    }

    @Test void zoomedChildrenStayAlignedAndRgbDoesNotContainProfileBytes() {
        int[] parent = new int[65536];
        float[] heights = new float[65536];
        for (int y=0;y<256;y++) for (int x=0;x<256;x++) {
            parent[y*256+x]=0xAB000000 | y<<8 | x;
            heights[y*256+x]=y*256+x;
        }
        int[] first = MapPixels.enlarge(parent,12,8,2);
        int[] next = MapPixels.enlarge(parent,13,8,2);
        assertEquals(0,first[0]>>>24);
        assertEquals(0,first[0]&255);
        assertEquals(63,first[255]&255);
        assertEquals(64,next[0]&255);
        assertEquals(64,MapPixels.enlarge(heights,13,8,2)[0]);
        assertEquals(63.375,MapPixels.parentPixel(12,255,2));
        assertEquals(63.625,MapPixels.parentPixel(13,0,2));
    }
}
