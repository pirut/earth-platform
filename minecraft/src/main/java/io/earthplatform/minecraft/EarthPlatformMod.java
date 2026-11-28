package io.earthplatform.minecraft;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/**
 * The mod's name and log, shared by both loaders. The NeoForge entry point is
 * {@code io.earthplatform.minecraft.neoforge.EarthPlatformNeoForge} and the Fabric ones are in
 * {@code io.earthplatform.minecraft.fabric}; each wires the loader's events to the game code here.
 */
public final class EarthPlatformMod {
    public static final String MOD_ID = "earthplatform";
    public static final Logger LOGGER = LogUtils.getLogger();

    /**
     * Opt-in check for CI's server boots ({@code -Dearthplatform.auditMixins=true}): once the server
     * is up, Mixin force-loads every target class it has not yet transformed, so a mixin that only
     * breaks on a class nothing loaded during start (a bad {@code @Shadow}, a missing injection
     * point) fails the boot instead of a player's game later. Mixin throws on a failed apply, which
     * is left to crash the server; the smoke script also fails on the audit's own error lines.
     */
    public static void auditMixins() {
        if (!Boolean.getBoolean("earthplatform.auditMixins")) return;
        LOGGER.info("Earth Platform mixin audit: force-loading every mixin target");
        org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
        LOGGER.info("Earth Platform mixin audit passed");
    }

    private EarthPlatformMod() {}
}
