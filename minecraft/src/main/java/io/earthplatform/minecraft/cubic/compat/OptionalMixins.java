package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.platform.Loader;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Leaves out the mixins into other mods when those mods are not installed. Mixin skips them anyway,
 * but only after logging an "Error loading class" warning for every missing target, dozens on
 * every start, which read like a fault in players' logs. Targets in Minecraft, Mojang's libraries
 * and the mod loader are always there and are not looked up. Must not touch Minecraft classes: it
 * is loaded before them.
 */
public final class OptionalMixins implements IMixinConfigPlugin {
    private static final List<String> ALWAYS_THERE = List.of("net.minecraft.", "com.mojang.", "net.minecraftforge.", "net.fabricmc.");
    private final Map<String, Boolean> present = new ConcurrentHashMap<>();

    /**
     * On Fabric, only mixins whose targets and Minecraft call sites are verified for Fabric 1.20.1
     * Intermediary are enabled. Forge-only mods stay out so Fabric never attempts to load or apply them.
     */
    private static final boolean FABRIC = "fabric".equals(Loader.INSTANCE.name());

    /**
     * Compat mixins verified for Fabric 1.20.1 Intermediary. Each is still skipped cleanly via
     * {@link Loader#hasClass(String)} when its target mod is not installed.
     */
    private static final Set<String> ON_FABRIC = Set.of(
            "AeCompassMixin",
            "ChunkyWorldMixin",
            "CobblemonBoundsMixin",
            "CobblemonSpawnerMixin",
            "CobblemonSpawningMixin",
            "ComputerCraftModemRangeMixin",
            "ComputerCraftTurtleMoveMixin",
            "CreateBuildHeightMixin",
            "CreateContraptionMixin",
            "HomeostaticHeightMixin",
            "HomeostaticSectionMixin",
            "JourneyMapChunkMixin",
            "JourneyMapDataCacheMixin",
            "JourneyMapSnapshotMixin",
            "NaturesCompassMixin",
            "QuarkBuildHeightMixin",
            "SodiumSectionDirtyMixin",
            "SpatialColumnMixin",
            "SpatialPlaneMixin",
            "ToughAsNailsTemperatureMixin",
            "WakesCubicHeightMixin",
            "WaystonesPlacementMixin",
            "WaystonesTargetMixin",
            "WorldEditAccessMixin",
            "WorldEditConfigMixin",
            "WorldEditRegenMixin",
            "WorldEditWorldMixin",
            "XaeroMinimapWriterMixin",
            "XaeroWorldMapDimensionMixin",
            "XaeroWorldMapSlopeMixin",
            "XaeroWorldMapWriterMixin");

    /**
     * Compat mixins kept for Fabric alone. On Forge, {@code CreateHeightMixins} rewrites every Create
     * height call these two wrap (and more), so they would only stand between the rewrite and its calls.
     */
    private static final Set<String> FABRIC_ONLY = Set.of("CreateBuildHeightMixin", "CreateContraptionMixin");

    /** Compat mixins targeting vanilla classes that should only apply when their companion mod is loaded. */
    private static final Map<String, String> REQUIRES_MOD_CLASS = Map.of(
            "CreateSchematicHeightMixin", "net.createmod.catnip.levelWrappers.WrappedLevel");

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        if (FABRIC && mixinClassName.contains(".mixin.compat.") && !ON_FABRIC.contains(simple)) return false;
        if (!FABRIC && FABRIC_ONLY.contains(simple)) return false;
        String required = REQUIRES_MOD_CLASS.get(simple);
        if (required != null) return present.computeIfAbsent(required, Loader.INSTANCE::hasClass);
        for (String prefix : ALWAYS_THERE) if (targetClassName.startsWith(prefix)) return true;
        return present.computeIfAbsent(targetClassName, Loader.INSTANCE::hasClass);
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
