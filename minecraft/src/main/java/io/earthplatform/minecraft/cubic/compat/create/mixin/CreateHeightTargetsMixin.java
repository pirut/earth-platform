package io.earthplatform.minecraft.cubic.compat.create.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Marks the Create 6.0.8 (Forge 1.20.1) classes that bound gameplay by the level's build height: mechanical arms,
 * rope pulleys, metal scaffolding, elevator contacts, contraption assembly and disassembly and saws
 * felling tall plants. The rewrite itself is {@code CreateHeightMixins#postApply}. Mixin only reaches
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
        "com.simibubi.create.content.kinetics.saw.TreeCutter"
}, remap = false)
abstract class CreateHeightTargetsMixin {}
