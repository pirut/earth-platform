package io.earthplatform.minecraft.cubic.earth.rooms;

/** How a light is held up. */
public enum Mount {
    /** On the wall behind it. Must have no collision, like a wall torch: people walk past it. */
    WALL,
    /** Under the ceiling, always at least three blocks above the floor block. */
    CEILING,
    /** Standing on the low piece of furniture below it, or in an open-plan home on the floor. */
    TABLE,
    /** In the ceiling over this block, which is the floor of the storey above it. The block itself is free. */
    INSET
}
