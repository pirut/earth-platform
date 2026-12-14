package io.earthplatform.minecraft.cubic.play.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrbitCoverageTest {
    @Test void requestBothSidesOfDateLineButNoIllegalCells() {
        var keys = OrbitCoverage.visible(1600, 900, 1400, 0, 180, 5);
        assertTrue(keys.contains(GlobeImagery.key(5, 0, 16)));
        assertTrue(keys.contains(GlobeImagery.key(5, 31, 16)));
        for (long key : keys) {
            assertEquals(5, key >>> 58);
            assertTrue((key >>> 29 & 0x1FFFFFFF) < 32 && (key & 0x1FFFFFFF) < 32);
        }
    }

    @Test void polarCapAndTinyWindowsAreSafe() {
        assertTrue(OrbitCoverage.visible(1, 1, 512, 90, 0, 8).isEmpty());
        assertTrue(OrbitCoverage.visible(1, 1, 512, 0, 0, 13).contains(GlobeImagery.key(13,4096,4096)));
    }

    @Test void oppositePinsStayFixedAndFollowEqualAngularSteps() {
        for (double lat : new double[]{0, 10, 80, 90, -90}) {
            assertArrayEquals(new double[]{-lat,-160}, FlightPath.along(lat,20,-lat,-160,1));
            for (int i = 1; i < 100; i++) {
                var at = FlightPath.along(lat,20,-lat,-160,i/100.0);
                assertEquals(Math.PI*i/100, FlightPath.angle(lat,20,at[0],at[1]), 1e-10);
            }
        }
    }
}
