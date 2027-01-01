package io.earthplatform.minecraft.cubic.earth.rooms;

/**
 * Reads the packed answer of {@link HomePlan#at}, without making objects. Bits 0-3 hold the element, 4-5 the
 * facing, 6-9 the furniture part or the door and light details, and 10-15 the furniture kind.
 */
public final class HomeCell {
    private static final Element[] ELEMENTS = Element.values();
    private static final Mount[] MOUNTS = Mount.values();
    private static final int UPPER = 1, RIGHT = 2, FRONT = 4;

    static final short EMPTY = 0;
    public static final short AIR = (short) Element.AIR.ordinal();
    static final short WALL = (short) Element.WALL.ordinal();
    static final short GLASS = (short) Element.GLASS.ordinal();
    static final short PASSAGE = (short) Element.PASSAGE.ordinal();
    static final short OPENING = (short) Element.OPENING.ordinal();
    static final short FLOOR = (short) Element.FLOOR.ordinal();

    private HomeCell() {}

    private static short pack(Element element, Side facing, int detail, int kind) {
        return (short) (element.ordinal() | facing.ordinal() << 4 | detail << 6 | kind << 10);
    }

    static short door(Side facing, boolean upper, boolean hingeRight, boolean front) {
        return pack(Element.DOOR, facing, (upper ? UPPER : 0) | (hingeRight ? RIGHT : 0) | (front ? FRONT : 0), 0);
    }

    static short stair(Side facing) { return pack(Element.STAIR, facing, 0, 0); }
    static short light(Mount mount, Side facing) { return pack(Element.LIGHT, facing, mount.ordinal(), 0); }
    static short piece(Furniture kind, Side facing, int part) { return pack(Element.FURNITURE, facing, part, kind.ordinal()); }

    public static Element element(int cell) { return ELEMENTS[cell & 15]; }

    /**
     * The way a door leads in, a stair climbs, a wall light points away from its wall, or a piece looks.
     * Doors and stairs mean the same as the game's own facing.
     */
    public static Side facing(int cell) { return Side.of(cell >> 4); }
    public static boolean upperHalf(int cell) { return (cell >> 6 & UPPER) != 0; }
    /** The hinge as the game counts it: seen by someone walking the way the door faces. */
    public static boolean hingeRight(int cell) { return (cell >> 6 & RIGHT) != 0; }
    public static boolean frontDoor(int cell) { return (cell >> 6 & FRONT) != 0; }
    public static Mount mount(int cell) { return MOUNTS[cell >> 6 & 15]; }
    public static Furniture furniture(int cell) { return Furniture.of(cell >> 10 & 63); }
    public static int part(int cell) { return cell >> 6 & 15; }

    /** True if this block needs a block entity in the unmodified game. */
    public static boolean blockEntity(int cell) {
        return element(cell) == Element.FURNITURE && furniture(cell).blockEntity;
    }

    /** True if a person can stand in this block, going by the plan alone. */
    public static boolean passable(int cell) {
        return switch (element(cell)) {
            case EMPTY, AIR, DOOR, PASSAGE, OPENING -> true;
            case LIGHT -> mount(cell) != Mount.TABLE;
            case FURNITURE -> furniture(cell).walkable() || furniture(cell).thin();
            case WALL, GLASS, STAIR, FLOOR -> false;
        };
    }
}
