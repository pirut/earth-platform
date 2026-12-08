package io.earthplatform.minecraft.cubic.portal;

import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.CubicEvents;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.play.EarthWorlds;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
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

    /**
     * Where a player respawns, and a respawn-style trip for one: dying anywhere without a bed or
     * anchor brings a cubic player back to the Earth's arrival point. A trip for a player: unchanged when they don't live in the cubic world or
     * when their bed or anchor still stands, else to the cubic world's arrival point.
     */
    public static DimensionTransition home(ServerPlayer player, DimensionTransition target) {
        if (!CubicPortals.livesInCubic(player) || Cubic.isCubic(target.newLevel().dimension())) return target;
        if (player.getRespawnPosition() != null && !target.missingRespawnBlock()) return target;
        // An Earth world lands players in its stand-in overworld itself, finding the ground off the server thread: they
        // wait there as on joining. Searching and loading the landing here held the server thread past its watchdog.
        if (target.newLevel().dimension() == Level.OVERWORLD && EarthWorlds.landsArrivals()) return target;
        ServerLevel cubic = CubicPortals.cubicLevel(player.serverLevel());
        if (cubic == null || !(CubicLevel.of(cubic) instanceof ServerCubeWorld cubes)) return target;
        // Its ground could not be loaded, or the landing search found the terrain unavailable: vanilla's respawn, rather than a hole or a crash.
        Vec3 arrival = CubicEvents.arrivalIfAvailable(cubes, null);
        if (arrival == null) return target;
        return new DimensionTransition(cubic, arrival, Vec3.ZERO, target.yRot(), 0.0F,
                target.missingRespawnBlock(), target.postDimensionTransition());
    }
}
