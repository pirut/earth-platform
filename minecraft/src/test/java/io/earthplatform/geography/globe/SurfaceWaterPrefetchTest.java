package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SurfaceWaterPrefetchTest {
    /** Over the corner of four of the record's squares, whose blocks start anew there. */
    @Test
    void afterwardsTheAreaReadsWithoutAnotherRequestAndWithoutANetwork(@TempDir Path folder) throws Exception {
        try (SurfaceWaterServer server = new SurfaceWaterServer()) {
            double step = 1.0 / SurfaceWaterSource.PIXELS_PER_DEGREE, half = 300 * step;
            server.status = 206;
            int asked;
            try (SurfaceWaterSource record = server.source(folder, false)) {
                record.prefetch(40 - half, 10 - half, 40 + half, 10 + half);
                asked = server.asked.get();
                assertTrue(asked > 0);
                read(record, half, step);
                assertEquals(asked, server.asked.get());
            }
            try (SurfaceWaterSource disk = new SurfaceWaterSource(server.base(), folder, false, 64, 1, Duration.ofSeconds(1))) {
                assertTrue(disk.offline());
                read(disk, half, step);
                assertThrows(MissingTerrainException.class, () -> disk.occurrence(45, 15));
            }
            assertEquals(asked, server.asked.get());
        }
    }

    /** As a map gives a box that crosses it: its west lies east of its east. */
    @Test
    void anAreaAcrossTheDateLineIsLoadedOnBothSides(@TempDir Path folder) throws Exception {
        try (SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, false)) {
            double step = 1.0 / SurfaceWaterSource.PIXELS_PER_DEGREE, half = 300 * step;
            server.status = 206;
            record.prefetch(40 - half, 180 - half, 40 + half, -180 + half);
            int asked = server.asked.get();
            assertTrue(asked > 0);
            for (double d = -half + step / 2; d < half; d += 16 * step) for (double e = step / 2; e < half; e += 16 * step) {
                record.occurrence(40 + d, 180 - e);
                record.occurrence(40 + d, -180 + e);
            }
            assertEquals(asked, server.asked.get());
        }
    }

    private static void read(SurfaceWaterSource record, double half, double step) {
        for (double d = -half + step / 2; d < half; d += 16 * step) for (double e = -half + step / 2; e < half; e += 16 * step) record.occurrence(40 + d, 10 + e);
    }
}
