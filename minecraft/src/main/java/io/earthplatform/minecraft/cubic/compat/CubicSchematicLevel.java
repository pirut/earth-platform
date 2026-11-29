package io.earthplatform.minecraft.cubic.compat;

/**
 * Added to Catnip's {@code WrappedLevel} (the base of {@code SchematicLevel} and {@code PonderLevel}):
 * true when its wrapped level is a cubic Earth level, so schematic build-height checks use the cubic
 * world's full vertical range instead of the carrier's.
 */
public interface CubicSchematicLevel {
    boolean earthplatform$cubicSchematic();
}
