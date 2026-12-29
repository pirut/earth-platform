package io.earthplatform.minecraft.cubic.earth.rooms;

/** What the plan puts in one block. */
public enum Element {
    /** Nothing planned: keep what the building shell has there. */
    EMPTY,
    /** A solid inner wall, also used to fill the space under a flight of stairs. */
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
    FURNITURE
}
