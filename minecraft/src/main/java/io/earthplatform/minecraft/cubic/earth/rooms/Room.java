package io.earthplatform.minecraft.cubic.earth.rooms;

/** What a room is for. */
public enum Room {
    HALL, LANDING, LIVING, KITCHEN, DINING, BATHROOM, TOILET, BEDROOM, STUDY, STORE,
    /** Living room and kitchen in one. */
    GREAT_ROOM,
    /** Living room, kitchen and bed in one, in the smallest homes. */
    STUDIO;

    boolean open() { return this == HALL || this == LANDING || this == LIVING || this == KITCHEN || this == DINING || this == GREAT_ROOM || this == STUDIO; }
    boolean lounge() { return this == LIVING || this == GREAT_ROOM || this == STUDIO; }
}
