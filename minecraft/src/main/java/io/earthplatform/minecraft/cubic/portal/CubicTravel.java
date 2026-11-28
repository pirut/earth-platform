package io.earthplatform.minecraft.cubic.portal;

import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.CubicEvents;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Remembers which overworld each player lives in, so trips to the Nether and the End, and deaths
 * there, bring them back to the cubic Earth when that is where they came from.
 */
public final class CubicTravel {
    private CubicTravel() {}

    public static void changedDimension(ServerPlayer player, ResourceKey<Level> from, ResourceKey<Level> to) {
        if (to == Level.OVERWORLD) player.removeTag(CubicPortals.HOME_TAG);
        else if (Cubic.isCubic(to) || Cubic.isCubic(from)) player.addTag(CubicPortals.HOME_TAG);
    }

    /** A replacement for vanilla's respawn level and position, shared by both loader mixins. */
    public record Home(ServerLevel level, Vec3 position, float yRot) {}

    /** A valid bed or anchor wins; otherwise a cubic resident returns to the Earth's arrival. */
    public static @Nullable Home home(ServerPlayer player, ServerLevel vanillaLevel, Optional<Vec3> vanillaPosition) {
        if (!CubicPortals.livesInCubic(player) || Cubic.isCubic(vanillaLevel.dimension())) return null;
        if (player.getRespawnPosition() != null && vanillaPosition.isPresent()) return null;
        ServerLevel cubic = CubicPortals.cubicLevel(player.serverLevel());
        if (cubic == null || !(CubicLevel.of(cubic) instanceof ServerCubeWorld cubes)) return null;
        // Keep vanilla's fallback when the real terrain is unavailable.
        Vec3 arrival = CubicEvents.arrivalIfAvailable(cubes, null);
        return arrival == null ? null : new Home(cubic, arrival, player.getRespawnAngle());
    }
}
