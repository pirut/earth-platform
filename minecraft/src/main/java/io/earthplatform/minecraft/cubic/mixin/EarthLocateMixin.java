package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.earth.CityEarthGenerator;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A player's /locate structure in an Earth that keeps villages clear of real places. Whether one may stand needs the map
 * of its own surroundings, up to 1,600 blocks away and mostly not fetched yet, which the server thread never waits for.
 * So the search runs aside and answers in chat once it knows, instead of naming a farther one for want of the map.
 * Command blocks and functions need their answer at once and get what is known by then.
 */
@Mixin(LocateCommand.class)
abstract class EarthLocateMixin {
    @Inject(method = "locateStructure", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;findNearestMapStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/HolderSet;Lnet/minecraft/core/BlockPos;IZ)Lcom/mojang/datafixers/util/Pair;"))
    private static void earthplatform$locateAside(CommandSourceStack source, ResourceOrTagKeyArgument.Result<Structure> structure,
            CallbackInfoReturnable<Integer> result, @Local HolderSet<Structure> wanted, @Local BlockPos from) {
        ServerLevel level = source.getLevel();
        if (!(source.getEntity() instanceof ServerPlayer) || !(CubicLevel.of(level) instanceof ServerCubeWorld cubes)
                || !(cubes.generator() instanceof CityEarthGenerator city) || !city.keepsStructuresClear()) return;
        long began = System.nanoTime();
        CompletableFuture.supplyAsync(() -> level.getChunkSource().getGenerator().findNearestMapStructure(level, wanted, from, 100, false),
                Util.backgroundExecutor()).whenCompleteAsync((found, failure) -> {
            if (found == null) source.sendFailure(Component.translatable("commands.locate.structure.not_found", structure.asPrintable()));
            else LocateCommand.showLocateResult(source, structure, from, found,
                    "commands.locate.structure.success", false, Duration.ofNanos(System.nanoTime() - began));
        }, source.getServer());
        result.setReturnValue(1);
    }
}
