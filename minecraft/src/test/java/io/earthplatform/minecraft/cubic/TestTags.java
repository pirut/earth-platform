package io.earthplatform.minecraft.cubic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.tags.TagKey;

/**
 * Keeps a registry's tags for a test that binds its own. {@code Registry.getTags} is not what to keep: binding leaves a
 * tag that it does not name there with its old members, though no holder has it, and binding those back gives them to
 * the holders for every later test.
 */
public final class TestTags {
    private TestTags() {}

    /** The tags the registry's holders have now. */
    public static <T> Map<TagKey<T>, List<Holder<T>>> held(Registry<T> registry) {
        Map<TagKey<T>, List<Holder<T>>> held = new HashMap<>();
        registry.holders().forEach(holder -> holder.tags().forEach(tag -> held.computeIfAbsent(tag, key -> new ArrayList<>()).add(holder)));
        return held;
    }

    /** Vanilla's biomes, with its own block and biome tags bound as a world has them. For a bench, as nothing puts them back. */
    public static net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome> vanilla() throws java.io.IOException { return BenchSupport.game(true).biomes(); }

    /** Binds what was {@link #held}, and empties every tag bound since. */
    public static <T> void restore(Registry<T> registry, Map<TagKey<T>, List<Holder<T>>> held) {
        Map<TagKey<T>, List<Holder<T>>> back = new HashMap<>(held);
        registry.getTags().forEach(pair -> back.putIfAbsent(pair.getFirst(), List.of()));
        registry.bindTags(back);
    }
}
