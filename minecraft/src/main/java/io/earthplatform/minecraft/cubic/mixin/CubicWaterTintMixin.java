package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.CubicLevel;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import org.spongepowered.asm.mixin.Mixin;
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
            ResourceKey.create(Registries.BIOME, new ResourceLocation("earthplatform", "glacial_lake")), 0x52B8BE);

    // The water colour resolver lambda (Biome, double, double), named in each environment because the annotation
    // processor cannot see synthetic methods to map them: its source name in Forge's dev jar, its SRG name in Forge and
    // NeoForge 1.20.1 at runtime, and its intermediary name in Fabric's dev and runtime jars. Names only: unmapped
    // descriptors would keep Mojang class names, which Fabric's runtime does not use.
    @SuppressWarnings("target") // the processor cannot see synthetic lambdas; the names above are checked by hand
    @WrapOperation(remap = false, method = {"lambda$static$1", "m_108800_", "method_23790"},
            at = @At(value = "INVOKE", remap = true, target = "Lnet/minecraft/world/level/biome/Biome;getWaterColor()I"))
    private static int earthplatform$darkSea(Biome biome, Operation<Integer> original) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || CubicLevel.of(level) == null) return original.call(biome);
        Integer dark = level.registryAccess().registryOrThrow(Registries.BIOME).getResourceKey(biome).map(DARK::get).orElse(null);
        return dark != null ? dark : original.call(biome);
    }
}
