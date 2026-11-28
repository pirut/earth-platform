package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.EarthPlatformMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;

/**
 * Turns a client away at connect when its Earth Platform build differs from the server's. The
 * cube and far terrain payloads change between builds without their channel versions changing, so
 * a mismatched pair would join and then fail to decode, or quietly draw wrong.
 *
 * <p>Forge 1.20.1 compares every channel's version during login, before the player joins, and
 * lists the mismatched ones on the disconnect screen. This channel carries no messages; its
 * version is the build. A server takes only the same build; a client also joins servers without
 * Earth Platform (vanilla, or Forge without the mod).
 */
final class ForgeBuildCheck {
    static final ResourceLocation CHANNEL = new ResourceLocation(EarthPlatformMod.MOD_ID, "build");

    private ForgeBuildCheck() {}

    static void register(String build) {
        NetworkRegistry.newEventChannel(CHANNEL, () -> build,
                server -> build.equals(server) || NetworkRegistry.ABSENT.version().equals(server) || NetworkRegistry.ACCEPTVANILLA.equals(server),
                build::equals);
    }
}
