package io.earthplatform.minecraft.cubic.compat.create.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Marks the Create 6.0.10 classes that bound gameplay by the level's build height: mechanical arms,
 * rope pulleys, metal scaffolding, elevator contacts, contraption assembly and disassembly, saws
 * felling tall plants, chorus fruit from the potato cannon and chromatic compound turning to shadow
 * steel in the void. The rewrite itself is {@code CreateHeightMixins#postApply}. Mixin only reaches
 * classes a config names, so a class a later Create adds or renames is simply not rewritten.
 */
@Pseudo
@Mixin(targets = {
        "com.simibubi.create.content.kinetics.mechanicalArm.ArmBlockEntity",
        "com.simibubi.create.content.contraptions.pulley.PulleyBlockEntity",
        "com.simibubi.create.content.decoration.MetalScaffoldingBlockItem",
        "com.simibubi.create.content.contraptions.elevator.ElevatorColumn",
        "com.simibubi.create.content.contraptions.Contraption",
        "com.simibubi.create.content.contraptions.piston.PistonContraption",
        "com.simibubi.create.content.kinetics.saw.TreeCutter",
        "com.simibubi.create.content.equipment.potatoCannon.AllPotatoProjectileEntityHitActions$ChorusTeleport",
        "com.simibubi.create.content.legacy.ChromaticCompoundItem"
}, remap = false)
abstract class CreateHeightTargetsMixin {}
