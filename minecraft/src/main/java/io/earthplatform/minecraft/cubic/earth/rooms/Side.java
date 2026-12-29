package io.earthplatform.minecraft.cubic.earth.rooms;

/** The four horizontal directions, in the same order and with the same axes as the game's compass. */
public enum Side {
    NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);

    private static final Side[] ALL = values();
    public final int dx, dz;

    Side(int dx, int dz) {
        this.dx = dx;
        this.dz = dz;
    }

    static Side of(int index) { return ALL[index & 3]; }
    public Side right() { return ALL[ordinal() + 1 & 3]; }
    public Side opposite() { return ALL[ordinal() + 2 & 3]; }
    public Side left() { return ALL[ordinal() + 3 & 3]; }
}
