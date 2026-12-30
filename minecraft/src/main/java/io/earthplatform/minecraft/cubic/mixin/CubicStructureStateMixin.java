package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Makes {@code ensureStructuresGenerated} safe to call from many threads at once. Vanilla lays a state's structure and
 * ring maps out on first use with no lock, and calls it once as a level starts. Earth Platform makes placement checks on many
 * workers against a state of its own, and any of them can be the first to ask: through an exclusion zone, a chain of
 * them, or a mod's own placement type.
 *
 * <p>One thread lays the maps out while the others wait. A throw empties the half-filled maps and leaves the next caller
 * to try again. A call from inside the layout on the same thread runs as vanilla runs it, but only the outermost call
 * says the maps are ready. Nothing inside waits for another thread: ring searches are only submitted to the background
 * executor.
 *
 * <p>The two instructions are wrapped rather than the whole method because NeoForge before 21.1.22 ships a
 * MixinExtras without {@code WrapMethod}. Neither is required, so a mod that rewrites the method cannot stop the game;
 * one warning then says that the step is not protected.
 */
@Mixin(ChunkGeneratorStructureState.class)
public abstract class CubicStructureStateMixin {
    @Unique private static final Logger earthplatform$LOGGER = LoggerFactory.getLogger("earthplatform");
    @Unique private static final AtomicBoolean earthplatform$warnedUnwrapped = new AtomicBoolean();

    @Shadow @Final private Map<Structure, List<StructurePlacement>> placementsForStructure;
    @Shadow @Final private Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> ringPositions;
    @Shadow private boolean hasGeneratedPositions;

    @Unique private final Object earthplatform$positionsLock = new Object();
    /** Set after the maps are filled, so a thread that reads it sees them filled. Vanilla's own flag is a plain field. */
    @Unique private volatile boolean earthplatform$positionsReady;
    /** Whether the maps are being laid out. Under the lock, so only the laying thread ever finds it set. */
    @Unique private boolean earthplatform$positionsInProgress;
    /** Set by the wrap of the flag read, to tell that it applied. */
    @Unique private boolean earthplatform$flagReadWrapped;

    @WrapOperation(method = "ensureStructuresGenerated", require = 0, at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;hasGeneratedPositions:Z"))
    private boolean earthplatform$seeFilledMaps(ChunkGeneratorStructureState state, Operation<Boolean> original) {
        if (!earthplatform$flagReadWrapped) earthplatform$flagReadWrapped = true;
        if (earthplatform$positionsReady) return true;
        synchronized (earthplatform$positionsLock) {
            return earthplatform$positionsReady || original.call(state);
        }
    }

    @WrapOperation(method = "ensureStructuresGenerated", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;generatePositions()V"))
    private void earthplatform$generateOnce(ChunkGeneratorStructureState state, Operation<Void> original) {
        synchronized (earthplatform$positionsLock) {
            if (earthplatform$positionsReady) return;
            boolean outermost = !earthplatform$positionsInProgress;
            earthplatform$positionsInProgress = true;
            boolean filled = false;
            try {
                original.call(state);
                filled = true;
            } finally {
                if (outermost) {
                    earthplatform$positionsInProgress = false;
                    if (filled) earthplatform$positionsReady = true;
                    else {
                        // The next try would list everything that got in a second time. A nested call may also have
                        // left vanilla's flag set over the maps just emptied.
                        placementsForStructure.clear();
                        ringPositions.clear();
                        hasGeneratedPositions = false;
                    }
                }
            }
        }
    }

    /** Either wrap missing leaves vanilla's unlocked behaviour, silently, so it is said once. */
    @Inject(method = "ensureStructuresGenerated", at = @At("RETURN"), require = 0)
    private void earthplatform$warnIfUnprotected(CallbackInfo callback) {
        if (earthplatform$positionsReady && earthplatform$flagReadWrapped) return;
        synchronized (earthplatform$positionsLock) {
            // A nested call returns before the outermost one has finished.
            if (earthplatform$positionsInProgress || earthplatform$positionsReady && earthplatform$flagReadWrapped) return;
        }
        if (earthplatform$warnedUnwrapped.compareAndSet(false, true)) earthplatform$LOGGER.warn(
                "Another mod changed how structure positions are set up, so Earth Platform cannot make that step safe for "
                        + "several threads. World generation may rarely crash.");
    }
}
