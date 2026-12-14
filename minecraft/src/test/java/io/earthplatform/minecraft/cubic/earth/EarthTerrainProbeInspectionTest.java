package io.earthplatform.minecraft.cubic.earth;

import com.google.gson.JsonObject;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.UsgsElevation;
import java.lang.reflect.Field;
import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Runs without terrain fixtures or opt-in; main also permits a direct Java 21 run. */
class EarthTerrainProbeInspectionTest {
    public static void main(String[] args) throws Exception {
        var test = new EarthTerrainProbeInspectionTest();
        test.inspectsGlobeEnumsAndRecordsWithoutOpeningJdkFields();
        test.visitsMapsWithoutRequiringComparableKeys();
        test.retainsSourceRejectionChecks();
        System.out.println("Probe inspection regression checks passed");
    }

    @Test
    void inspectsGlobeEnumsAndRecordsWithoutOpeningJdkFields() throws Exception {
        inspect(UsgsElevation.Reading.FULL);
        inspect(new GlobalElevation.Reading(new float[0], true));
    }

    @Test
    void visitsMapsWithoutRequiringComparableKeys() throws Exception {
        Map<Object, Object> sources = new LinkedHashMap<>();
        Object[] values = {UsgsElevation.Reading.FULL, new GlobalElevation.Reading(new float[0], true)};
        sources.put(new Object(), values[0]);
        sources.put(1, values[1]);
        sources.put("array", values);
        sources.put("cycle", sources);
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        EarthTerrainRegressionProbeTest.walk(sources, "sources", seen, new JsonObject());
        assertTrue(seen.contains(values[0]));
        assertTrue(seen.contains(values[1]));
        assertTrue(seen.contains(values));
    }

    @Test
    void retainsSourceRejectionChecks() throws Exception {
        try (var source = source(false)) {
            assertEquals(0, inspect(source).getAsJsonObject("source").get("downloads").getAsLong());
            for (String counter : new String[]{"failures", "downloads"}) {
                AtomicLong count = (AtomicLong) field(source, counter);
                count.set(1);
                assertRejected(source, "Failed or online source:");
                count.set(0);
            }
            Map<Object, Object> pending = map(source, "inFlight");
            pending.put(1L, new CompletableFuture<>());
            assertRejected(source, "Pending source work:");
            pending.clear();
            Map<Object, Object> memory = map(source, "memory");
            memory.put(1L, new GlobalElevation.Reading(new float[0], false));
            assertRejected(source, "Degraded elevation tile:");
            memory.clear();
        }
        try (var source = source(true)) {
            assertRejected(source, "Online source:");
        }
    }

    private static TerrariumTileSource source(boolean online) throws Exception {
        // Construction only: no tile requests and no network transfers.
        return new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), null, online, 1, 1, Duration.ofSeconds(1));
    }

    private static JsonObject inspect(Object value) throws Exception {
        JsonObject out = new JsonObject();
        EarthTerrainRegressionProbeTest.walk(value, "source",
                Collections.newSetFromMap(new IdentityHashMap<>()), out);
        return out;
    }

    private static void assertRejected(Object source, String message) {
        assertTrue(assertThrows(IllegalStateException.class, () -> inspect(source)).getMessage().startsWith(message));
    }

    private static Object field(Object source, String name) throws Exception {
        Field field = source.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(source);
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> map(Object source, String name) throws Exception {
        return (Map<Object, Object>) field(source, name);
    }
}
