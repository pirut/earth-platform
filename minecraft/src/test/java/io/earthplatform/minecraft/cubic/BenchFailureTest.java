package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.TerrariumTileSource;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A bench run with data missing fails and says so. Both tests run offline, so neither needs the network. */
class BenchFailureTest {
    @TempDir Path cache;

    @Test
    void aVisitWithMissingDataFailsWithAClearMessage() {
        var failure = assertThrows(IllegalStateException.class, () -> new FirstVisitBench().run(Map.of(
                "EARTH_VISIT", cache.toString(), "EARTH_VISIT_OFFLINE", "1", "EARTH_VISIT_SECONDS", "60")));
        assertTrue(failure.getMessage().startsWith("Data was missing or failed to download"), failure.getMessage());
        assertTrue(failure.getMessage().contains("--warm"), failure.getMessage());
        assertTrue(failure.getMessage().contains("not cached"), failure.getMessage());
    }

    /** The generators often carry on without a tile; the run must fail all the same. */
    @Test
    void aMissingTileTheCallerSwallowedStillFailsTheRun() throws Exception {
        try (BenchSources sources = new BenchSources(true);
             TerrariumTileSource tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), cache, false, 4, 1, Duration.ofSeconds(1))) {
            assertThrows(RuntimeException.class, () -> tiles.tile(8, 40, 90));
            var failure = assertThrows(IllegalStateException.class, () -> sources.check(tiles));
            assertTrue(failure.getMessage().contains("failures=1"), failure.getMessage());
        }
    }
}
