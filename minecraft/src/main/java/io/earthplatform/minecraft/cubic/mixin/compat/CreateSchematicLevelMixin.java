package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.CreateSchematicCompat;
import io.earthplatform.minecraft.cubic.compat.CubicSchematicLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Marks Catnip's {@code WrappedLevel} (extended by {@code SchematicLevel} and {@code PonderLevel})
 * with {@link CubicSchematicLevel} so {@link SableCarrierHeightMixin} returns the cubic height range
 * instead of the carrier's height. {@code ContraptionWorld} overrides {@code getMinBuildHeight} and
 * {@code getHeight} directly and keeps its own tight contraption bounds.
 */
@Pseudo
@Mixin(targets = "net.createmod.catnip.levelWrappers.WrappedLevel", remap = false)
abstract class CreateSchematicLevelMixin implements CubicSchematicLevel {
    @Shadow
    protected Level level;

    @Override
    public boolean earthplatform$cubicSchematic() {
        return CreateSchematicCompat.isCubicWrapped(this.level);
    }
}
