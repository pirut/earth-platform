package io.earthplatform.geography.globe;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class DetailedElevationTest {
    @Test void detailed3depReadsFinerNearThePlayerOnly() {
        assertSame(UsgsElevation.Reading.DETAILED, UsgsElevation.Reading.of(UsgsElevation.DETAILED_ID));
        // Overview n is 10 m halved n times: zoom 15 to 11.
        assertEquals("0 0 1 3 3", finest(UsgsElevation.Reading.DETAILED));
        assertEquals("0 1 2 3 3", finest(UsgsElevation.Reading.GRADED));
        assertEquals("0 0 0 2 2", finest(UsgsElevation.Reading.COARSE));
        assertEquals("0 0 0 0 0", finest(UsgsElevation.Reading.FULL));
    }

    @Test void detailedLidarPinsItsOwnIdAndOldWorldsKeepTheirs() throws IOException {
        Duration timeout = Duration.ofSeconds(1);
        try (var old = new HrdemElevation(HrdemElevation.AWS_HRDEM, null, false, 1, 1, timeout);
             var plain = new HrdemElevation(HrdemElevation.AWS_HRDEM, null, false, 1, 1, timeout, false);
             var detailed = new HrdemElevation(HrdemElevation.AWS_HRDEM, null, false, 1, 1, timeout, true)) {
            assertEquals(HrdemElevation.DATASET_ID, old.id());
            assertEquals(HrdemElevation.DATASET_ID, plain.id());
            assertEquals(HrdemElevation.DETAILED_ID, detailed.id());
        }
    }

    private static String finest(UsgsElevation.Reading reading) {
        return reading.finest(15) + " " + reading.finest(14) + " " + reading.finest(13) + " " + reading.finest(12) + " " + reading.finest(11);
    }
}
