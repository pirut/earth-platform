package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Server thread. A player who leaves a chunk and comes back before the worker pool has caught up keeps the chunk's
 * player ticket. Vanilla's player ticket tracker judges a chunk's level change against the ticket throttler's copy of
 * that level, which the workers update later. A player who died and respawned far away, then was teleported back
 * while the workers were still busy (they make the cubes, so on a small server they often are), came back to a
 * chunk that copy still listed as having its ticket: no ticket was asked for, and the workers then removed the one
 * left from before. The chunks round the player stayed unloaded ("That position is not loaded", nothing ticking)
 * until the player next crossed into another chunk.
 *
 * <p>This judges each change against the level the tracker last acted on, kept here on the server thread. The
 * throttler's copy still orders its queue as before.
 */
@Mixin(targets = "net.minecraft.server.level.DistanceManager$PlayerTicketTracker")
abstract class CubicPlayerTicketMixin {
    @Shadow @Final private Long2IntMap queueLevels;
    /** Each chunk's level as last acted on (a ticket asked for or let go of); absent at the queue's default. */
    @Unique private Long2IntOpenHashMap earthplatform$acted;

    @Unique
    private Long2IntOpenHashMap earthplatform$acted() {
        if (earthplatform$acted == null) {
            earthplatform$acted = new Long2IntOpenHashMap();
            earthplatform$acted.defaultReturnValue(queueLevels.defaultReturnValue());
        }
        return earthplatform$acted;
    }

    @WrapOperation(method = "runAllUpdates", require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/Long2IntMap;get(J)I", remap = false))
    private int earthplatform$levelActedOn(Long2IntMap queue, long chunk, Operation<Integer> original) {
        return earthplatform$acted().get(chunk);
    }

    @Inject(method = "onLevelChange(JIZZ)V", at = @At("HEAD"))
    private void earthplatform$actsOn(long chunk, int level, boolean hadTicket, boolean hasTicket, CallbackInfo info) {
        Long2IntOpenHashMap acted = earthplatform$acted();
        if (level >= acted.defaultReturnValue()) acted.remove(chunk);
        else acted.put(chunk, level);
    }
}
