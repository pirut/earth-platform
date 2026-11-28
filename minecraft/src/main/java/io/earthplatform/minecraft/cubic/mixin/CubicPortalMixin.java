package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.portal.CubicPortals;
import io.earthplatform.minecraft.cubic.portal.NetherPortalInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.PortalInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Redirect vanilla Nether travel before it sends dimension packets; retain vanilla portal offsets. */
@Mixin(Entity.class)
abstract class CubicPortalMixin {
    @Unique private CubicPortals.Exit earthplatform$exit;

    // Forge's ServerPlayer inherits this wrapper; Fabric's override needs the matching player hook.
    @ModifyVariable(method = "changeDimension(Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/entity/Entity;",
            at = @At("HEAD"), argsOnly = true)
    private ServerLevel earthplatform$destination(ServerLevel destination) {
        Entity entity = (Entity) (Object) this;
        earthplatform$exit = null;
        // Only a trip through a nether portal: other mods and commands call changeDimension too.
        BlockPos entrance = NetherPortalInfo.entrance(entity);
        if (entrance != null && entity.level().dimension() == Level.NETHER && destination.dimension() == Level.OVERWORLD) {
            earthplatform$exit = CubicPortals.fromNether((ServerLevel) entity.level(), entity, entrance);
        }
        return earthplatform$exit == null ? destination : earthplatform$exit.level();
    }

    @Inject(method = "findDimensionEntryPoint", at = @At("HEAD"), cancellable = true)
    private void earthplatform$entry(ServerLevel destination, CallbackInfoReturnable<PortalInfo> result) {
        CubicPortals.Exit exit = earthplatform$exit;
        earthplatform$exit = null;
        if (exit == null || exit.level() != destination) return;
        result.setReturnValue(NetherPortalInfo.of((Entity) (Object) this, exit));
    }
}
