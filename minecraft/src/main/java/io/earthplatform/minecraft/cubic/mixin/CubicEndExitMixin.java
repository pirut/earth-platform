package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.portal.CubicTravel;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.PortalInfo;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** End credits return through PlayerList.respawn and the loader's CubicTravel.Home hook. */
@Mixin(ServerPlayer.class)
abstract class CubicEndExitMixin {
    // Entry-point travel to the cubic world (ordinary End exits first take the credits/respawn path).
    @Inject(method = "findDimensionEntryPoint", at = @At("HEAD"), cancellable = true)
    private void earthplatform$homeToCubic(ServerLevel destination, CallbackInfoReturnable<PortalInfo> result) {
        ServerPlayer player = (ServerPlayer) (Object) this;
        if (player.level().dimension() != Level.END || !Cubic.isCubic(destination.dimension())) return;
        // Ask with the vanilla overworld: home deliberately leaves an already cubic respawn alone.
        ServerLevel overworld = player.server.getLevel(Level.OVERWORLD);
        if (overworld == null) return;
        CubicTravel.Home home = CubicTravel.home(player, overworld, Optional.empty());
        if (home != null && home.level() == destination)
            result.setReturnValue(new PortalInfo(home.position(), Vec3.ZERO, home.yRot(), 0));
    }
}
