package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.CreateSchematicCompat;
import io.earthplatform.minecraft.cubic.compat.CubicSchematicLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Marks Catnip's {@code WrappedLevel} with {@link CubicSchematicLevel}, but only answers true for
 * exact {@code SchematicLevel} instances over a cubic level, so {@link CreateSchematicHeightMixin}
 * returns the cubic height range for schematics alone. Other wrappers ({@code PonderLevel},
 * {@code CobbleGenLevel}, {@code ItemUseWorld}, {@code NonVisualizationLevel}, {@code ContraptionWorld})
 * keep the carrier height that matches the carrier chunks they return.
 */
@Pseudo
@Mixin(targets = "net.createmod.catnip.levelWrappers.WrappedLevel", remap = false)
abstract class CreateSchematicLevelMixin implements CubicSchematicLevel {
    @Shadow
    protected Level level;

    @Override
    public boolean earthplatform$cubicSchematic() {
        return CreateSchematicCompat.isCubicSchematic(this, this.level);
    }
}
