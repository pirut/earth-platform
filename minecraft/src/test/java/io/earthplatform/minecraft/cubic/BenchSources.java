package io.earthplatform.minecraft.cubic;

import io.earthplatform.geography.globe.Downloads;
import io.earthplatform.geography.globe.TerrariumTileSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

/**
 * Watches a bench run for data that was missing or failed to download. The generators carry on without it (they log
 * a warning, or a source counts the failure), which in a game is right and in a benchmark makes a wrong result look
 * like a pass. Open before the run; {@link #check} afterwards.
 */
final class BenchSources implements AutoCloseable {
    private final boolean offline;
    private final Set<?> warnedBefore;
    private final java.util.Map<String, long[]> downloadedBefore = Downloads.totals();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final Logger root = (Logger) LogManager.getRootLogger();
    private final AbstractAppender appender = new AbstractAppender("bench sources", null, null, true, Property.EMPTY_ARRAY) {
        @Override public void append(LogEvent event) {
            String message = event.getMessage().getFormattedMessage();
            if (message.startsWith("Could not prefetch") || message.startsWith("Could not fetch")) warnings.add(message);
        }
    };

    BenchSources(boolean offline) throws ReflectiveOperationException {
        this.offline = offline;
        warnedBefore = Set.copyOf(warned());
        appender.start();
        root.addAppender(appender);
    }

    @Override public void close() {
        root.removeAppender(appender);
        appender.stop();
    }

    private static Set<?> warned() throws ReflectiveOperationException {
        var field = TerrariumTileSource.class.getDeclaredField("WARNED");
        field.setAccessible(true);
        return (Set<?>) field.get(null);
    }

    /**
     * Throws unless every source that {@link CubicSettings} holds, and every one of {@code others}, got all it asked
     * for; offline, also if one was allowed on the network or downloaded anything.
     */
    void check(Object... others) throws ReflectiveOperationException {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        List<String> failures = new ArrayList<>();
        for (var field : CubicSettings.class.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            walk(field.get(null), field.getName(), seen, failures);
        }
        for (int i = 0; i < others.length; i++) walk(others[i], "source " + i, seen, failures);
        Set<Object> warned = new java.util.HashSet<>(warned());
        warned.removeAll(warnedBefore);
        if (!warned.isEmpty()) failures.add("elevation warnings: " + warned);
        failures.addAll(warnings.stream().limit(5).toList());
        // The mod's own tally, which also covers sources not reached above, such as city map tiles.
        if (offline) Downloads.totals().forEach((source, now) -> {
            long files = now[0] - downloadedBefore.getOrDefault(source, new long[3])[0];
            if (files != 0) failures.add(source + " downloaded " + files + " files offline");
        });
        if (!failures.isEmpty()) throw new IllegalStateException("Data was missing or failed to download, so this run does not count. "
                + (offline ? "Warm the cache for this case first (scripts/perf/bench.py <case> --warm). " : "Run it again. ")
                + "Failures: " + failures);
    }

    private void walk(Object source, String name, Set<Object> seen, List<String> failures) throws ReflectiveOperationException {
        if (source == null || !seen.add(source)) return;
        if (source instanceof java.util.Map<?, ?> map) {
            for (var entry : map.entrySet()) walk(entry.getValue(), name + "/" + entry.getKey(), seen, failures);
            return;
        }
        // Path is Iterable too; only recurse into actual collections to avoid infinite recursion.
        if (source instanceof java.util.Collection<?> items) {
            int i = 0;
            for (Object item : items) walk(item, name + "/" + i++, seen, failures);
            return;
        }
        if (source instanceof Object[] array) {
            for (int i = 0; i < array.length; i++) walk(array[i], name + "/" + i, seen, failures);
            return;
        }
        for (Class<?> type = source.getClass(); type != null
                && type.getPackageName().equals("io.earthplatform.geography.globe"); type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object value = field.get(source);
                String key = name + "/" + field.getName();
                if (value instanceof java.util.concurrent.atomic.AtomicLong counter) {
                    long count = counter.get();
                    if (count != 0 && (field.getName().equals("failures") || field.getName().equals("neighbourFailures") || offline && field.getName().equals("downloads")))
                        failures.add(String.format(Locale.ROOT, "%s=%d", key, count));
                }
                if (offline && field.getName().equals("allowNetwork") && Boolean.TRUE.equals(value)) failures.add(key + "=true");
                // Do not recurse into memory tiles, futures or JDK internals.
                if (value != null && !(value instanceof java.util.Map<?, ?>) && (field.getName().equals("layers") || value.getClass().getPackageName().equals("io.earthplatform.geography.globe")))
                    walk(value, key, seen, failures);
            }
        }
    }
}
