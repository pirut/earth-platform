package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.CreateSchematicCompat;
import io.earthplatform.minecraft.cubic.compat.CubicSchematicLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import org.spongepowered.asm.mixin.Mixin;

/**
 * The build range a Create schematic level reports: the cubes' full range for a plain
 * {@code SchematicLevel} over a cubic level, so schematic block entities, belts and rails above the
 * carrier's Y 15 (or below Y 0) are kept. Every other level keeps LevelReader's answer. Catnip's
 * {@code WrappedLevel} inherits both methods, and its {@code getMaxBuildHeight} and
 * {@code isOutsideBuildHeight} are built on them. Level overrides LevelReader's defaults here:
 * Mixin 0.8.5 (Forge 47) cannot inject into an interface. Every other level gets the defaults' own
 * bodies: Mixin turns a {@code LevelReader.super} call here into an interface call on Level, which
 * the JVM rejects. Applies only when Catnip is installed.
 */
@Mixin(Level.class)
abstract class CreateSchematicHeightMixin implements LevelReader {
    @Override
    public int getMinBuildHeight() {
        if (this instanceof CubicSchematicLevel schematic && schematic.earthplatform$cubicSchematic()) return CreateSchematicCompat.CUBIC_MIN_Y;
        return dimensionType().minY();
    }

    @Override
    public int getHeight() {
        if (this instanceof CubicSchematicLevel schematic && schematic.earthplatform$cubicSchematic()) return CreateSchematicCompat.CUBIC_HEIGHT;
        return dimensionType().height();
    }
}
