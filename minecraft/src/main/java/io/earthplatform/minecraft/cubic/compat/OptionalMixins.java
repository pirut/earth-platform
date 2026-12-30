package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.platform.Loader;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/**
 * Leaves out the mixins into other mods when those mods are not installed. Mixin skips them anyway,
 * but only after logging an "Error loading class" warning for every missing target, dozens on
 * every start, which read like a fault in players' logs. Targets in Minecraft, Mojang's libraries
 * and the mod loader are always there and are not looked up. Must not touch Minecraft classes: it
 * is loaded before them.
 *
 * <p>It also checks each mixin into another mod against the class that mod really ships
 * ({@link MixinTargetCheck}) and leaves it out, with one line in the log saying what moved, when it
 * no longer fits. A config that is not required makes Mixin drop such a mixin too, with a stack
 * trace; this says it plainly first, and works for a config that is required.
 */
public final class OptionalMixins implements IMixinConfigPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/Compat");
    private static final String COMPAT = ".mixin.compat.";
    private static final List<String> ALWAYS_THERE = List.of("net.minecraft.", "com.mojang.", "net.neoforged.", "net.fabricmc.");
    /** {@code injectors.defaultRequire}: 1 in earthplatform.cubic.mixins.json, 0 in earthplatform.compat.mixins.json. */
    private static int defaultRequire(String mixinClassName) {
        return mixinClassName.contains(COMPAT) ? 0 : 1;
    }
    private final Map<String, Boolean> present = new ConcurrentHashMap<>();
    private final Map<String, String> fits = new ConcurrentHashMap<>();

    /**
     * On Fabric, mixins into other mods stay out. They name their targets as text in NeoForge's
     * (Mojang's) names, which Fabric's build cannot translate for mods it was not compiled against,
     * and those mods' NeoForge and Fabric builds differ inside. Each comes back as it is tested there.
     */
    private static final boolean FABRIC = "fabric".equals(Loader.INSTANCE.name());

    /**
     * Mixins into other mods tested on Fabric too. Their targets are that mod's own code, named the
     * same in its NeoForge and Fabric builds, and the Minecraft methods they look for are remapped
     * like the rest of ours: a mixin that is {@code remap = false} for the other mod's names marks
     * each Minecraft {@code @At} target {@code remap = true}, or Fabric's build leaves it in Mojang's
     * names and it silently matches nothing there (ModCompatMixinsTest checks this).
     */
    static final Set<String> ON_FABRIC = Set.of("ComputerCraftTurtleMoveMixin", "PhysicsModWaterSnowMixin", "ComputerCraftModemRangeMixin", "SodiumSectionDirtyMixin",
            "XaeroMinimapWriterMixin", "XaeroWorldMapWriterMixin", "XaeroWorldMapDimensionMixin", "XaeroWorldMapSlopeMixin",
            "FlashbackSnapshotMixin", "GrassierGrassSectionMixin", "GrassierGrassRegionMixin");

    /** Compat mixins targeting vanilla classes that should only apply when their companion mod is loaded. */
    private static final Map<String, List<String>> REQUIRES_MOD_CLASS = Map.of(
            "PMWeatherServerLevelMixin", List.of("dev.protomanly.pmweather.PMWeather"),
            "DeepSeasCoreShaderMixin", List.of(DeepSeasOcclusion.PATCH, DeepSeasOcclusion.SODIUM),
            "DeepSeasPackTerrainMixin", List.of(DeepSeasOcclusion.PATCH, DeepSeasOcclusion.SODIUM),
            "DeepSeasVeilShaderMixin", List.of(DeepSeasOcclusion.PATCH, DeepSeasOcclusion.SODIUM, DeepSeasOcclusion.VEIL));

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        if (FABRIC && !appliesOnFabric(mixinClassName)) return false;
        for (String required : REQUIRES_MOD_CLASS.getOrDefault(simple, List.of()))
            if (!present.computeIfAbsent(required, Loader.INSTANCE::hasClass)) return false;
        if (alwaysThere(targetClassName)) return true;
        if (!present.computeIfAbsent(targetClassName, Loader.INSTANCE::hasClass)) return false;
        // Fabric names Minecraft's members through a reference map this check does not read.
        if (FABRIC) return true;
        String problem = fits.computeIfAbsent(mixinClassName + ">" + targetClassName, key -> problem(targetClassName, mixinClassName));
        if (problem.isEmpty()) return true;
        LOG.warn("Leaving out {} for {}: {}. That mod's installed version differs from the one this fix was written for; "
                + "the game runs without the fix. Please report it to Earth Platform with both mods' versions.", simple, targetClassName, problem);
        return false;
    }

    private static boolean alwaysThere(String className) {
        for (String prefix : ALWAYS_THERE) if (className.startsWith(prefix)) return true;
        return false;
    }

    /** Why the mixin cannot go into the other mod's class as installed, or "" when it can or the class files cannot be read here. */
    private static String problem(String targetClassName, String mixinClassName) {
        try {
            var classes = MixinService.getService().getBytecodeProvider();
            String found = MixinTargetCheck.problem(classes.getClassNode(mixinClassName, false), classes.getClassNode(targetClassName, false), defaultRequire(mixinClassName));
            return found == null ? "" : found;
        } catch (Throwable unreadable) {
            return "";
        }
    }

    /** Whether a mixin of ours may apply on Fabric: all but the compat mixins not yet tested there. */
    static boolean appliesOnFabric(String mixinClassName) {
        return !mixinClassName.contains(".mixin.compat.") || ON_FABRIC.contains(mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1));
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
