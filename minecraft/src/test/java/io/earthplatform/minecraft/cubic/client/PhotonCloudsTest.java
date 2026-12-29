package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class PhotonCloudsTest {
    @Test void movesEveryDeckWhenThePlayerSavedNothing() {
        assertEquals(Map.of("CLOUDS_SCALE", "1.0", "CLOUDS_CUMULUS_ALTITUDE", "2500.0", "CLOUDS_CUMULUS_THICKNESS", "0.48",
                "CLOUDS_ALTOCUMULUS_ALTITUDE", "5000.0", "CLOUDS_ALTOCUMULUS_THICKNESS", "0.10", "CLOUDS_ALTOCUMULUS_COVERAGE", "0.75"),
                PhotonClouds.options(Map.of(), 2500));
    }

    @Test void keepsTheAltocumulusAboveAHighCumulusBase() {
        for (int height = 400; height <= 12_000; height += 100) {
            var options = PhotonClouds.earth(Map.of(), height);
            float base = Float.parseFloat(options.get("CLOUDS_CUMULUS_ALTITUDE"));
            float high = Float.parseFloat(options.get("CLOUDS_ALTOCUMULUS_ALTITUDE"));
            assertEquals(Math.min(10_000, Math.max(5000, base + 2000)), high, "cloud height " + height);
            // Clear of the cumulus, 1,200 m deep, as far as the pack's highest altitude allows.
            assertTrue(high >= Math.min(10_000, base + 1200), "cloud height " + height);
        }
    }

    @Test void keepsThePlayersAltocumulusAndAppliesTheRest() {
        var options = PhotonClouds.options(Map.of("CLOUDS_ALTOCUMULUS_COVERAGE", "0.50"), 2500);
        assertEquals("0.50", options.get("CLOUDS_ALTOCUMULUS_COVERAGE"));
        assertEquals("1.0", options.get("CLOUDS_SCALE"));
        assertEquals("5000.0", options.get("CLOUDS_ALTOCUMULUS_ALTITUDE"));
        assertEquals("0.48", options.get("CLOUDS_CUMULUS_THICKNESS"));
    }

    @Test void appliesNothingWhenThePlayerSetTheScaleOrBaseOrThereIsNoCloudHeight() {
        for (var player : java.util.List.of(Map.of("CLOUDS_SCALE", "3.0"), Map.of("CLOUDS_CUMULUS_ALTITUDE", "900.0"))) {
            assertSame(player, PhotonClouds.options(player, 2500));
            var properties = properties(player);
            assertEquals(player, PhotonClouds.toSave(properties));
        }
        Map<String, String> other = Map.of("CLOUDS_ALTOCUMULUS_COVERAGE", "0.50");
        assertSame(other, PhotonClouds.options(other, 0));
    }

    @Test void savesThePlayersOwnOptions() {
        for (var player : java.util.List.of(Map.<String, String>of(),
                Map.of("CLOUDS_CUMULUS_THICKNESS", "1.50", "CLOUDS_ALTOCUMULUS_ALTITUDE", "6000.0", "shadowDistance", "64.0"))) {
            var loaded = PhotonClouds.options(player, 2500);
            assertEquals(player, PhotonClouds.toSave(properties(loaded)));
        }
    }

    private static Properties properties(Map<String, String> options) {
        var properties = new Properties();
        properties.putAll(options);
        return properties;
    }
}
