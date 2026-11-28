package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.jet.JetStream;
import io.earthplatform.minecraft.cubic.jet.OceanCurrent;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A player in the jet stream keeps no chunks loaded (see {@link CubicJetTicketMixin}), so the level would skip its
 * tick: no hunger, no potion timers, and no end to the moment of immunity after a hit or a join, so nothing could
 * hurt it. It is ticked anyway; a player's tick does not move it, so it needs no blocks around. A boat the ocean
 * current carries is ticked too, and its rider with it: its rider's client moves it.
 */
@Mixin(ServerLevel.class)
abstract class CubicJetTickMixin {
    // The entity tick lambda (ProfilerFiller, Entity), named in each environment because the annotation processor cannot
    // see synthetic methods to map them: its source name in Forge's dev jar, its SRG name in Forge and NeoForge 1.20.1 at
    // runtime, and its intermediary name in Fabric's dev and runtime jars. Names only: unmapped descriptors would keep
    // Mojang class names, which Fabric's runtime does not use. Each name is the only method so called in ServerLevel.
    @SuppressWarnings("target") // the processor cannot see synthetic lambdas; the names above are checked by hand
    @WrapOperation(remap = false, method = {"lambda$tick$6", "m_184063_", "method_31420"},
            at = @At(value = "INVOKE", remap = true, target = "Lnet/minecraft/server/level/DistanceManager;inEntityTickingRange(J)Z"))
    private boolean earthplatform$tickJetRiders(DistanceManager manager, long chunk, Operation<Boolean> original,
                                                ProfilerFiller profiler, Entity entity) {
        return original.call(manager, chunk) || entity instanceof ServerPlayer player && JetStream.aboveTerrain(player) || OceanCurrent.carried(entity);
    }
}
