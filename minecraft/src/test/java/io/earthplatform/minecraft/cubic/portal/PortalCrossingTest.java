package io.earthplatform.minecraft.cubic.portal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.ArrivalWait;
import org.junit.jupiter.api.Test;

/** A Nether portal crossing into the cubic world that waits for its exit's cubes, rather than making them on the server thread. */
class PortalCrossingTest {
    @Test void anEntityShiftingInThePortalKeepsItsCrossing() {
        // The Nether is at eight times scale: a step inside the portal moves the target several blocks.
        assertTrue(CubicPortals.sameCrossing(1000, -2000, 1008, -1992));
        assertTrue(CubicPortals.sameCrossing(1000, -2000, 968, -2032));
    }

    @Test void anotherPortalIsAnotherCrossing() {
        assertFalse(CubicPortals.sameCrossing(1000, -2000, 1033, -2000));
        assertFalse(CubicPortals.sameCrossing(1000, -2000, 1000, -1900));
    }

    @Test void aCrossingWaitsAsLongAsAnArrivalAndNoLonger() {
        assertFalse(CubicPortals.overdue(100, 100 + ArrivalWait.GIVE_UP));
        assertTrue(CubicPortals.overdue(100, 101 + ArrivalWait.GIVE_UP));
    }
}
