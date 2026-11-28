package io.earthplatform.minecraft.fabric.mixin;

import io.earthplatform.minecraft.cubic.portal.CubicPortals;
import io.earthplatform.minecraft.cubic.portal.NetherPortalInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.PortalInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fabric's player override of Entity.changeDimension, which skips the Entity hook in CubicPortalMixin. Forge's
 * ServerPlayer has only the teleporter overload and goes through the inherited wrapper, so this is Fabric-only.
 */
@Mixin(ServerPlayer.class)
abstract class PlayerPortalMixin {
    @Unique private CubicPortals.Exit earthplatform$playerExit;

    @ModifyVariable(method = "changeDimension(Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/entity/Entity;",
            at = @At("HEAD"), argsOnly = true)
    private ServerLevel earthplatform$destination(ServerLevel destination) {
        ServerPlayer player = (ServerPlayer) (Object) this;
        earthplatform$playerExit = null;
        // Only a trip through a nether portal: other mods and commands call changeDimension too.
        BlockPos entrance = NetherPortalInfo.entrance(player);
        if (entrance != null && player.level().dimension() == Level.NETHER && destination.dimension() == Level.OVERWORLD) {
            earthplatform$playerExit = CubicPortals.fromNether(player.serverLevel(), player, entrance);
        }
        return earthplatform$playerExit == null ? destination : earthplatform$playerExit.level();
    }

    @Inject(method = "findDimensionEntryPoint", at = @At("HEAD"), cancellable = true)
    private void earthplatform$entry(ServerLevel destination, CallbackInfoReturnable<PortalInfo> result) {
        CubicPortals.Exit exit = earthplatform$playerExit;
        earthplatform$playerExit = null;
        if (exit != null && exit.level() == destination)
            result.setReturnValue(NetherPortalInfo.of((Entity) (Object) this, exit));
    }
}
