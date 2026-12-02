package io.earthplatform.minecraft.diagnostics;

import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import net.minecraft.util.RandomSource;

/** Supplies repeatable inputs to otherwise unseeded constructors on the probe's server thread. */
public final class CorpusRandom {
    private static final ThreadLocal<CorpusRandom> ACTIVE = new ThreadLocal<>();
    private final long seed;
    private final SplittableRandom entitySeeds;
    private final SplittableRandom treeSeeds;
    private long entities;
    private long trees;

    private CorpusRandom(long seed) {
        this.seed = seed;
        var streams = new SplittableRandom(seed);
        entitySeeds = streams.split();
        treeSeeds = streams.split();
    }

    static void begin(long worldSeed, String pin, boolean restart) {
        if ("1".equals(System.getenv("EARTH_BASELINE_SEED_CONSTRUCTORS"))) {
            long seed = (worldSeed << 32) ^ Integer.toUnsignedLong(pin.hashCode());
            ACTIVE.set(new CorpusRandom(restart ? ~seed : seed));
        }
    }

    public static RandomSource entityRandom() {
        var scope = ACTIVE.get();
        if (scope == null) return RandomSource.create();
        scope.entities++;
        return RandomSource.create(scope.entitySeeds.nextLong());
    }

    public static Random treeRandom() {
        var scope = ACTIVE.get();
        if (scope == null) return new Random();
        scope.trees++;
        return new Random(scope.treeSeeds.nextLong());
    }

    static Map<String, Object> receipt() {
        var scope = ACTIVE.get();
        if (scope == null) return Map.of();
        return Map.of("profile", "constructor-seeds-v1", "seed", scope.seed,
                "entityConstructors", scope.entities, "treeConstructors", scope.trees);
    }

    static void end() { ACTIVE.remove(); }
}
