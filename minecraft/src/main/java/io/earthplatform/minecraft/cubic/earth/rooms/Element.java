package io.earthplatform.minecraft.cubic.earth.rooms;

/** What the plan puts in one block. */
public enum Element {
    /** Nothing planned: keep what the building shell has there. */
    EMPTY,
    /**
     * A solid inner wall, also used to fill the space under a flight of stairs. In the outer wall it closes an
     * entry block the front door does not need, and beside the front door it may stand where the shell has nothing at
     * all, to stop people walking round the door: use the shell's own wall there.
     */
    WALL,
    /** Half of a two-block door. The front door stands in the outer wall. */
    DOOR,
    /** Clear a block of outer wall, so a front door in a thick or slanted wall can be walked through. */
    PASSAGE,
    /** A stair block that climbs toward its facing. The top one lies level with the upper floor. */
    STAIR,
    /** Clear a block of floor above a flight of stairs. */
    OPENING,
    /** A light, fixed as {@link HomeCell#mount} says. */
    LIGHT,
    /** One block of a piece of furniture. */
    FURNITURE,
    /**
     * Free space. Clear the block, whatever the shell has there, such as a column in the middle of the building.
     * A furnished plan answers this, not EMPTY, for every free block inside.
     */
    AIR,
    /**
     * A full block of glass beside the front door, where a wall would cover a window. Never a pane: a pane is too thin to
     * stop people walking round the door.
     */
    GLASS,
    /** A block of the floor's own material, for a landing between two storeys. */
    FLOOR
}
