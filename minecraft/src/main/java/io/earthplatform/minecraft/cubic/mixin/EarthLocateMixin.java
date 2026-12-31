package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.brigadier.context.CommandContext;
import io.earthplatform.minecraft.cubic.earth.StructureSearch;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A typed /locate structure searches beside the game where that can take the map ({@link StructureSearch}). In the command's
 * own lambda, where it is known how it was typed, and before the method that mods with a search of their own change. Should
 * another mod have changed the lambda too, vanilla's way stays.
 */
@Mixin(LocateCommand.class)
abstract class EarthLocateMixin {
    // NeoForge keeps the lambda's source name, Fabric's named jar its intermediary one.
    @WrapOperation(method = {"lambda$register$5(Lcom/mojang/brigadier/context/CommandContext;)I", "method_43914(Lcom/mojang/brigadier/context/CommandContext;)I"},
            require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/commands/LocateCommand;locateStructure(Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/commands/arguments/ResourceOrTagKeyArgument$Result;)I"))
    private static int earthplatform$searchAside(CommandSourceStack source, ResourceOrTagKeyArgument.Result<Structure> structure, Operation<Integer> original,
                                                 @Local(argsOnly = true) CommandContext<CommandSourceStack> context) {
        Integer begun = StructureSearch.begin(context, source, structure);
        return begun != null ? begun : original.call(source, structure);
    }
}
