package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.EntityHold;
import io.earthplatform.minecraft.cubic.compat.ImmersiveVehiclesCompat;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A mob, item or arrow in a cube not loaded, or standing on one, holds still until it loads, as vanilla holds
 * entities at the edge of the loaded chunks: unloaded cubes read as void air, and it would fall through them.
 * A firework rocket is never held: it burns out on its own clock, and a held one never would. A rocket held
 * in the air, as one left behind by a climb that outruns the cubes, stayed in the world forever while the
 * client, which can't hold it, flew it on. Entities in columns kept in real chunks (Sable's ship plots) are
 * never held; see {@link EntityHold}. Nor is a vehicle of Immersive Vehicles with a player in it, whose riders sit on
 * an entity of their own.
 */
@Mixin(ServerLevel.class)
abstract class CubicEntityHoldMixin {
    @Inject(method = "tickNonPassenger(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void earthplatform$hold(Entity entity, CallbackInfo info) {
        if (entity instanceof Player || entity instanceof FireworkRocketEntity
                || !EntityHold.waits((CubicLevel) (Object) this, entity.getBlockX(), entity.getBlockY(), entity.getBlockZ())) return;
        for (Entity passenger : entity.getIndirectPassengers()) if (passenger instanceof Player) return;
        if (ImmersiveVehiclesCompat.ridden(entity)) return;
        info.cancel();
    }
}
