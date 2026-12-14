package io.earthplatform.minecraft.cubic.earth;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.TerrariumTileSource;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Real generator only. All inputs must be prepared and sealed by terrain/run.py. */
@EnabledIfEnvironmentVariable(named = "EARTH_TERRAIN_OPT_IN", matches = "1")
class EarthTerrainRegressionProbeTest {
    private static final int[] LEVELS = {3, 4, 5, 6, 8};

    @Test
    void sampleFrozenWorldwidePins() throws Exception {
        // This is a generation test, never run concurrently with other CubicSettings tests.
        String offlineBefore = System.getProperty("earthplatform.earth.offline");
        Field override = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        override.setAccessible(true);
        Object cacheBefore = override.get(null);
        var reset = CubicSettings.class.getDeclaredMethod("resetForTests");
        reset.setAccessible(true);
        reset.invoke(null);
        System.setProperty("earthplatform.earth.offline", "true");
        override.set(null, path("EARTH_TERRAIN_CACHE"));
        try {
            EarthShorelineTest.bootRegistries();
            JsonArray catalog = JsonParser.parseString(Files.readString(path("EARTH_TERRAIN_CATALOG"))).getAsJsonArray();
            boolean smoke = "smoke".equals(System.getenv("EARTH_TERRAIN_MODE"));
            if (smoke ? catalog.size() != 1 : catalog.size() < 50 || catalog.size() > 100)
                throw new IllegalArgumentException(smoke ? "Exactly one smoke site required" : "50–100 sites required");
            for (int level : LEVELS) if (level < Far.MIN_LEVEL || level > Far.MAX_LEVEL)
                throw new IllegalStateException("Unsupported far level: " + level);
            JsonObject output = new JsonObject();
            output.addProperty("schema", 1);
            output.addProperty("mode", smoke ? "smoke" : "gate");
            output.addProperty("producer", "EarthTerrainRegressionProbeTest");
            output.addProperty("seed", 1234);
            output.addProperty("offline", true);
            output.addProperty("java", System.getProperty("java.runtime.version"));
            Set<String> providers = new java.util.TreeSet<>();
            var services = getClass().getClassLoader().getResources("META-INF/services/io.earthplatform.minecraft.platform.Loader");
            while (services.hasMoreElements()) try (var in = services.nextElement().openStream()) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    String provider = line.split("#", 2)[0].trim();
                    if (!provider.isEmpty()) providers.add(provider);
                }
            }
            if (providers.size() != 1) throw new IllegalStateException("Exactly one loader provider required: " + providers);
            String provider = providers.iterator().next();
            String loader = switch (provider) {
                case "io.earthplatform.minecraft.neoforge.NeoForgeLoader" -> "neoforge";
                case "io.earthplatform.minecraft.fabric.FabricModLoader" -> "fabric";
                default -> throw new IllegalStateException("Unknown loader provider: " + provider);
            };
            output.addProperty("loader", loader);
            JsonObject classes = new JsonObject();
            for (Class<?> type : List.of(EarthTerrainRegressionProbeTest.class, EarthGenerator.class, CubicSettings.class)) {
                try (var in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
                    if (in == null) throw new IllegalStateException("Missing class bytes: " + type);
                    classes.addProperty(type.getSimpleName(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes())));
                }
            }
            output.add("class_sha256", classes);
            JsonArray levels = new JsonArray();
            for (int level : LEVELS) levels.add(level);
            output.add("levels", levels);
            JsonArray rows = new JsonArray();
            Set<String> ids = new java.util.HashSet<>();
            for (var element : catalog) {
                JsonObject site = element.getAsJsonObject();
                String id = site.get("id").getAsString();
                if (!id.matches("[a-z0-9][a-z0-9-]*") || !ids.add(id)) throw new IllegalArgumentException("site ID");
                Path pin = path("EARTH_TERRAIN_PINS").resolve(id + ".properties");
                Properties props = new Properties();
                try (var in = Files.newBufferedReader(pin)) { props.load(in); }
                for (String axis : List.of("latitude", "longitude")) {
                    String key = axis.equals("latitude") ? "lat" : "lon";
                    if (Double.compare(Double.parseDouble(props.getProperty("earth." + axis)), site.get(key).getAsDouble()) != 0)
                        throw new IllegalArgumentException("pin location mismatch: " + id);
                }
                if (!EarthGenerator.ID.equals(props.getProperty("generator"))) throw new IllegalArgumentException("not Earth");
                reset.invoke(null); // Disk cold: source memory empty, disk cache populated, no transfers allowed.
                Path world = Files.createTempDirectory(path("EARTH_TERRAIN_WORK"), id + "-");
                Files.copy(pin, world.resolve("generator.properties"));
                EarthGenerator g = (EarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
                try {
                    JsonObject row = new JsonObject();
                    row.addProperty("id", id);
                    row.addProperty("pin_sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(pin))));
                    JsonArray passes = new JsonArray();
                    passes.add(sample(g));
                    passes.add(sample(g));
                    row.add("passes", passes);
                    rows.add(row);
                } finally { g.detach(); }
            }
            output.add("sites", rows);
            output.addProperty("complete", true);
            Files.writeString(path("EARTH_TERRAIN_OUTPUT"), new GsonBuilder().setPrettyPrinting().create().toJson(output) + "\n",
                    StandardOpenOption.CREATE_NEW);
        } finally {
            reset.invoke(null);
            override.set(null, cacheBefore);
            if (offlineBefore == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", offlineBefore);
        }
    }

    private static JsonObject sample(EarthGenerator g) throws Exception {
        long start = System.nanoTime();
        int[] home = g.block(g.settings().latitude(), g.settings().longitude());
        JsonObject pass = new JsonObject();
        JsonArray offsets = new JsonArray(), near = new JsonArray(), timings = new JsonArray();
        JsonObject far = new JsonObject();
        for (int level : LEVELS) far.add(Integer.toString(level), new JsonArray());
        for (int dz = -16; dz <= 16; dz += 8) for (int dx = -16; dx <= 16; dx += 8) {
            long t = System.nanoTime();
            JsonArray offset = new JsonArray();
            offset.add(dx); offset.add(dz); offsets.add(offset);
            near.add(cell(g, 0, home[0] + dx, home[1] + dz));
            for (int level : LEVELS) far.getAsJsonArray(Integer.toString(level)).add(cell(g, level, home[0] + dx, home[1] + dz));
            timings.add((System.nanoTime() - t) / 1e6);
        }
        pass.add("offsets", offsets); pass.add("near", near); pass.add("far", far);
        pass.add("sample_ms", timings);
        pass.addProperty("elapsed_ms", (System.nanoTime() - start) / 1e6);
        pass.addProperty("heap_used_bytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        pass.add("sources", sourceCounters());
        return pass;
    }

    private static JsonArray cell(EarthGenerator g, int level, int x, int z) {
        int[] at = new int[2], a = new int[2], b = new int[2];
        g.farGround(level, x, z, at);
        int step = 1 << level;
        g.farGround(level, x - step, z, a); g.farGround(level, x + step, z, b);
        int slope = Math.abs(a[0] - b[0]);
        g.farGround(level, x, z - step, a); g.farGround(level, x, z + step, b);
        slope = (slope + Math.abs(a[0] - b[0])) / step;
        // Named block states avoid runtime registry-number differences between loaders.
        JsonArray result = new JsonArray();
        result.add(at[0]); result.add(at[1]);
        result.add(g.farSurface(level, x, z, at[0], at[1], slope).top().toString());
        return result;
    }

    private static JsonObject sourceCounters() throws Exception {
        JsonObject out = new JsonObject();
        Field warned = TerrariumTileSource.class.getDeclaredField("WARNED");
        warned.setAccessible(true);
        if (!((Set<?>) warned.get(null)).isEmpty())
            throw new IllegalStateException("Elevation source emitted a degradation warning: " + warned.get(null));
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Field f : CubicSettings.class.getDeclaredFields()) if (Modifier.isStatic(f.getModifiers())) {
            f.setAccessible(true);
            walk(f.get(null), f.getName(), seen, out);
        }
        if (out.size() == 0) throw new IllegalStateException("No observed source counters");
        return out;
    }

    static void walk(Object obj, String name, Set<Object> seen, JsonObject out) throws Exception {
        if (obj == null || !seen.add(obj)) return;
        if (obj instanceof Map<?, ?> map) {
            // Only stable source keys, never memory tile maps (those are not visited below).
            var entries = new ArrayList<>(map.entrySet());
            entries.sort(Comparator.comparing(e -> String.valueOf(e.getKey())));
            for (var e : entries) walk(e.getValue(), name + "/" + e.getKey(), seen, out);
            return;
        }
        if (obj instanceof Object[] array) {
            for (int i = 0; i < array.length; i++) walk(array[i], name + "/" + i, seen, out);
            return;
        }
        if (!obj.getClass().getPackageName().equals("io.earthplatform.geography.globe")) return;
        JsonObject counters = new JsonObject();
        // Globe enums and records inherit JDK classes whose private fields are not open.
        for (Class<?> c = obj.getClass(); c != null
                && c.getPackageName().equals("io.earthplatform.geography.globe"); c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object value = f.get(obj);
                if (f.getName().toLowerCase(java.util.Locale.ROOT).endsWith("inflight") && value instanceof Map<?, ?> pending && !pending.isEmpty())
                    throw new IllegalStateException("Pending source work: " + name);
                if (value instanceof Map<?, ?> memory) {
                    synchronized (memory) {
                        for (Object entry : memory.values()) {
                            if (entry instanceof GlobalElevation.Reading reading && !reading.clean())
                                throw new IllegalStateException("Degraded elevation tile: " + name);
                        }
                    }
                }
                if (value instanceof AtomicLong count) counters.addProperty(f.getName(), count.get());
                if (f.getName().equals("allowNetwork") && Boolean.TRUE.equals(value))
                    throw new IllegalStateException("Online source: " + name);
                // Visit source composition, not pixel storage, futures, memory hooks or HTTP internals.
                if (value != null && !(value instanceof Map<?, ?>) && value.getClass().getPackageName().equals("io.earthplatform.geography.globe"))
                    walk(value, name + "/" + f.getName(), seen, out);
            }
        }
        if (counters.has("failures") && counters.has("downloads")) {
            if (counters.get("failures").getAsLong() != 0 || counters.get("downloads").getAsLong() != 0)
                throw new IllegalStateException("Failed or online source: " + name);
            out.add(name, counters);
        }
    }

    private static Path path(String variable) {
        String value = System.getenv(variable);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + variable);
        return Path.of(value).toAbsolutePath();
    }
}
