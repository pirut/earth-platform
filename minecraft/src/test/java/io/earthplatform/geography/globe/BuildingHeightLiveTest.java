package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reads DLR's real map. Run with {@code EARTH_WSF3D_LIVE=1}; prints what it cost. A tower covers
 * more than one cell and its tallest value can sit beside its centre, so each point here is the
 * middle of the cell holding that value.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_WSF3D_LIVE", matches = "1")
class BuildingHeightLiveTest {
    @Test void knownTowersAndTheCostOfACity(@TempDir Path cache) throws Exception {
        // A first visit to Manhattan: one area of it, then its two towers.
        float[] manhattan = visit("first visit to Manhattan", cache, true);
        float[] again = visit("second visit, offline", cache, false);
        assertEquals(manhattan[0], again[0]);
        assertEquals(manhattan[1], again[1]);
        assertEquals(346.9, manhattan[0], 0.05, "Empire State Building");
        assertEquals(379.6, manhattan[1], 0.05, "One World Trade Center");
        long requests = requests();
        try (BuildingHeightSource source = BuildingHeightSource.wsf3d(cache, true)) {
            double burj = source.metres(25.1978, 55.2743).orElseThrow();
            System.out.println("Burj Khalifa " + burj + " m, " + (requests() - requests) + " more requests");
            System.out.println("Central Park, Sheep Meadow: " + source.metres(40.7715, -73.9754));
            System.out.println("Open Atlantic: " + source.metres(35.0, -45.0));
            assertEquals(667.2, burj, 0.05, "Burj Khalifa");
        }
    }

    private static float[] visit(String what, Path cache, boolean network) throws Exception {
        long requests = requests(), bytes = bytes(), start = System.nanoTime();
        try (BuildingHeightSource source = BuildingHeightSource.wsf3d(cache, network)) {
            BuildingHeightSource.Heights area = source.area(40.70, -74.02, 40.76, -73.97);
            float empire = (float) source.metres(40.7479, -73.9861).orElseThrow();
            float trade = (float) source.metres(40.7130, -74.0132).orElseThrow();
            float highest = 0;
            int none = 0, flat = 0;
            for (float metres : area.metres()) {
                if (Float.isNaN(metres)) none++;
                else if (metres == 0) flat++;
                else highest = Math.max(highest, metres);
            }
            System.out.printf("%s: %d requests, %d bytes, %d ms; %d x %d cells, highest %.1f m, %d zero, %d no data; "
                            + "Empire State %.1f m, One WTC %.1f m; %s%n", what, requests() - requests, bytes() - bytes,
                    (System.nanoTime() - start) / 1_000_000, area.width(), area.height(), highest, flat, none,
                    empire, trade, source.stats());
            return new float[] {empire, trade};
        }
    }

    private static long requests() { return total(0); }

    private static long bytes() { return total(1); }

    private static long total(int i) {
        long[] tally = Downloads.totals().get("Building height");
        return tally == null ? 0 : tally[i];
    }
}
