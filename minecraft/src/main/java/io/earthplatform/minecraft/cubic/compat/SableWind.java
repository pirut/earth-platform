package io.earthplatform.minecraft.cubic.compat;

import net.minecraft.world.level.LevelAccessor;

/**
 * Temporary no-op stub for 1.20.1 port (Sable has no 1.20.1 release).
 * Retained until Phase 4 removes the two {@code SableWind.tick(...)} call sites in
 * {@code ForgeEvents} and {@code EarthPlatformFabric}.
 */
public final class SableWind {
    private SableWind() {}

    public static void tick(LevelAccessor level) {}
}
