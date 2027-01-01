package io.earthplatform.minecraft.cubic.gen;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;

/**
 * What was worked out from ground that lacks data, each with its test ({@link SurfaceGenerator#lackedSince}): used until that
 * says the data has come, and then worked out again. It stands beside a cache of complete values, whose entries need no test.
 */
final class Lacking<V> {
    private record Made<V>(V value, BooleanSupplier passing) {}

    private final ConcurrentHashMap<Long, Made<V>> kept = new ConcurrentHashMap<>();
    private final int most;

    Lacking(int most) { this.most = most; }

    /** The value kept under a key, or null where there is none that may still be used. */
    @Nullable V get(long key) {
        if (kept.isEmpty()) return null;
        Made<V> made = kept.get(key);
        if (made == null) return null;
        if (made.passing.getAsBoolean()) return made.value;
        kept.remove(key, made);
        return null;
    }

    void put(long key, V value, BooleanSupplier passing) {
        if (kept.size() >= most) kept.clear();
        kept.put(key, new Made<>(value, passing));
    }

    void clear() { kept.clear(); }
}
