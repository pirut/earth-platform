package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.compat.PortalReturn;
import java.util.function.Function;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

/**
 * Leaving the Twilight Forest normally lands in its origin dimension, the Overworld. Someone who
 * entered from the Earth world goes back to the Earth portal they used instead: the Twilight Forest's
 * own portal search can't place a portal in the cubic world, whose carrier is only 16 blocks tall.
 * Going in, Earth coordinates keep their scale: the Twilight Forest normally multiplies them by 8, which
 * would put almost all of Earth past its world border.
 */
@Pseudo
@Mixin(targets = {
        "twilightforest.block.TFPortalBlock",
        "twilightforest.world.TFTeleporter"}, remap = false)
abstract class TwilightPortalReturnMixin {
    private static final String EARTHPLATFORM$RETURN = "earthplatform:twilight_return";

    @WrapOperation(method = "attemptSendEntity", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;changeDimension(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraftforge/common/util/ITeleporter;)Lnet/minecraft/world/entity/Entity;"))
    private static Entity earthplatform$earthReturn(Entity entity, ServerLevel destination, @Coerce Object teleporter,
                                                    Operation<Entity> original) {
        if (entity.level() instanceof ServerLevel level) {
            if (PortalReturn.rememberIfEarth(EARTHPLATFORM$RETURN, level, entity, entity.blockPosition())) {
                return original.call(entity, destination, teleporter);
            }
            Entity returned = PortalReturn.returnEntityToEarth(EARTHPLATFORM$RETURN, level, entity);
            if (returned != null) return returned;
        }
        return original.call(entity, destination, teleporter);
    }

    @WrapOperation(method = "getPortalInfo", require = 0,
            at = @At(value = "INVOKE", target = "Ltwilightforest/world/TFTeleporter;getHorizontalScale(Lnet/minecraft/server/level/ServerLevel;)D"))
    private double earthplatform$earthScale(ServerLevel dest, Operation<Double> original,
                                            Entity entity, ServerLevel target, Function<?, ?> defaultPortalInfo) {
        return Cubic.isCubic(entity.level().dimension()) ? 1.0 : original.call(dest);
    }

    @WrapOperation(method = "makePortal", require = 0,
            at = @At(value = "INVOKE", target = "Ltwilightforest/world/TFTeleporter;getHorizontalScale(Lnet/minecraft/server/level/ServerLevel;)D"))
    private double earthplatform$earthFallbackScale(ServerLevel dest, Operation<Double> original,
                                                    @Coerce Object cache, Entity entity, ServerLevel world, Vec3 pos) {
        return Cubic.isCubic(entity.level().dimension()) ? 1.0 : original.call(dest);
    }
}
