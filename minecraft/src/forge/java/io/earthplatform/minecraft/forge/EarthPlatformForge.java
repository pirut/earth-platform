package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import io.earthplatform.minecraft.cubic.play.EarthWorlds;
import io.earthplatform.minecraft.cubic.play.EngineToggles;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.loading.FMLPaths;

/**
 * The Forge entry point, also for NeoForge 47.1. It registers the settings and the network
 * channels, which Forge wants before setup; everything else is wired to Forge's events in
 * {@link ForgeEvents} and {@link ForgeClientEvents}, and the mixins are listed in the jar manifest.
 */
@Mod(EarthPlatformMod.MOD_ID)
public final class EarthPlatformForge {
    public EarthPlatformForge() {
        // Forge loads the settings files only after the mods are built and the registries filled, which is after
        // classes that read engine flags once may have initialized; so the flags' settings are read here, first.
        EngineToggles.preload(FMLPaths.CONFIGDIR.get());
        ModLoadingContext context = ModLoadingContext.get();
        context.registerConfig(ModConfig.Type.CLIENT, EarthConfig.CLIENT_SPEC);
        context.registerConfig(ModConfig.Type.COMMON, EarthConfig.COMMON_SPEC);

        String build = context.getActiveContainer().getModInfo().getVersion().toString();
        ForgeBuildCheck.register(build);
        CubePayloads.register(new ForgePayloads(CubePayloads.VERSION));
        EarthWorlds.payloads(new ForgePayloads(EarthWorlds.PAYLOADS_VERSION));
        EarthPlatformMod.LOGGER.info("Earth Platform loaded");
    }
}
