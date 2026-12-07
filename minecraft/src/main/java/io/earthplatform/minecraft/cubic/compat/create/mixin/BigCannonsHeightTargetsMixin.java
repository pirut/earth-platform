package io.earthplatform.minecraft.cubic.compat.create.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Marks the Create Big Cannons 5.11.7 classes that bound gameplay by the level's build height: cannon
 * mounts, fixed mounts and carriages refusing to assemble a cannon ("Cannon assembly area ... is out of
 * bounds"), cannon loaders and cannon builders, and the cannon checks CBC adds to Create's and
 * Aeronautics' assembly. The same rewrite as Create's, {@code CreateHeightMixins#postApply}; a class
 * missing from the installed Big Cannons is skipped.
 */
@Pseudo
@Mixin(targets = {
        "rbasamoyai.createbigcannons.cannon_control.cannon_mount.CannonMountBlockEntity",
        "rbasamoyai.createbigcannons.cannon_control.fixed_cannon_mount.FixedCannonMountBlockEntity",
        "rbasamoyai.createbigcannons.cannon_control.carriage.CannonCarriageBlockEntity",
        "rbasamoyai.createbigcannons.cannon_loading.CannonLoadingContraption",
        "rbasamoyai.createbigcannons.crafting.builtup.CannonBuildingContraption",
        "rbasamoyai.createbigcannons.remix.ContraptionRemix",
        "rbasamoyai.createbigcannons.compat.simulated.SimulatedCompat"
}, remap = false)
abstract class BigCannonsHeightTargetsMixin {}
