package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.CubicLevel;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Deep and cold sea in the cubic world is the dark navy it is from above, not vanilla's bright
 * blue: open ocean, fjords and shelf seas read close to black navy from orbit. Warm shallows and
 * reefs, frozen seas, lakes and rivers keep vanilla's colours (glacial lakes are milky turquoise), and so does every other world. Near cubes and
 * far terrain both take water's tint from here.
 */
@Mixin(BiomeColors.class)
abstract class CubicWaterTintMixin {
    private static final Map<ResourceKey<Biome>, Integer> DARK = Map.of(
            // Halfway from the first tints toward the near-black navy satellites measure (#182B4C open sea, #1A2D37 fjord):
            // darker still reads as ink from a player's eye height.
            Biomes.OCEAN, 0x25467F, Biomes.DEEP_OCEAN, 0x213D72, Biomes.COLD_OCEAN, 0x24435F,
            Biomes.DEEP_COLD_OCEAN, 0x1F3A55, Biomes.DEEP_LUKEWARM_OCEAN, 0x234478,
            // Lakes fed by glaciers are milky turquoise with rock flour, as Lake Louise and Moraine Lake are.
            ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")), 0x52B8BE);

    /** Immutable per-RegistryAccess lookup table {RegistryAccess, IdentityHashMap<Biome, Integer>} published atomically (lock-free for chunk meshers). */
    @Unique
    private static volatile Object[] earthplatform$tintCache;

    @SuppressWarnings("unchecked")
    @Unique
    private static IdentityHashMap<Biome, Integer> earthplatform$tints(net.minecraft.core.RegistryAccess access) {
        Object[] cached = earthplatform$tintCache;
        if (cached != null && cached[0] == access) {
            return (IdentityHashMap<Biome, Integer>) cached[1];
        }
        Registry<Biome> registry = access.registryOrThrow(Registries.BIOME);
        IdentityHashMap<Biome, Integer> built = new IdentityHashMap<>(DARK.size() * 2);
        for (Map.Entry<ResourceKey<Biome>, Integer> entry : DARK.entrySet()) {
            Biome b = registry.get(entry.getKey());
            if (b != null) built.put(b, entry.getValue());
        }
        earthplatform$tintCache = new Object[] {access, built};
        return built;
    }

    // The water colour resolver lambda: NeoForge keeps its source name, Fabric's named jar its intermediary one.
    @WrapOperation(method = {"lambda$static$1(Lnet/minecraft/world/level/biome/Biome;DD)I", "method_23790(Lnet/minecraft/world/level/biome/Biome;DD)I"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/Biome;getWaterColor()I"))
    private static int earthplatform$darkSea(Biome biome, Operation<Integer> original) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || CubicLevel.of(level) == null) return original.call(biome);
        Integer dark = earthplatform$tints(level.registryAccess()).get(biome);
        return dark != null ? dark : original.call(biome);
    }
}
