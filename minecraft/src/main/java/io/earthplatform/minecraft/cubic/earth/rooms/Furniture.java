package io.earthplatform.minecraft.cubic.earth.rooms;

/**
 * The furniture kinds, each with a fixed size. A piece faces away from the wall behind it and into the
 * room; a chair faces its table. Width runs to the right of the facing as the piece looks out, depth runs along the
 * facing from the back row, height runs up. Parts count width first, then depth, then height.
 *
 * <p>The game's bed and stair blocks point the other way: a bed's block facing is this facing's opposite,
 * and so is that of a stair block used as a seat.
 */
public enum Furniture {
    /** Part 0 is the pillow, part 1 the foot. A double bed is two of these side by side. */
    BED(1, 2, 1, true),
    NIGHTSTAND(1, 1, 1),
    WARDROBE(1, 1, 2),
    WIDE_WARDROBE(2, 1, 2),
    BOOKSHELF(1, 1, 2),
    DESK(2, 1, 1),
    CHAIR(1, 1, 1),
    SMALL_TABLE(1, 1, 1),
    TABLE(1, 2, 1),
    BIG_TABLE(2, 2, 1),
    SOFA(2, 1, 1),
    WIDE_SOFA(3, 1, 1),
    ARMCHAIR(1, 1, 1),
    COFFEE_TABLE(1, 1, 1),
    COUNTER(1, 1, 1),
    SINK(1, 1, 1),
    /** A furnace or smoker in the game, so it needs a block entity. It must be placed empty. */
    STOVE(1, 1, 1, true),
    FRIDGE(1, 1, 2),
    BATH(2, 1, 1),
    TOILET(1, 1, 1),
    BASIN(1, 1, 1),
    FLOOR_LAMP(1, 1, 2),
    PLANT(1, 1, 1),
    /** Rugs lie on the floor and are walked on. */
    RUG(2, 2, 1),
    BIG_RUG(3, 2, 1),
    /** Stops people walking into the stair opening it faces. A fence in the game. */
    RAILING(1, 1, 1);

    private static final Furniture[] ALL = values();
    public final int width, depth, height;
    /** True if every block of this piece needs a block entity in the unmodified game. */
    public final boolean blockEntity;

    Furniture(int width, int depth, int height) { this(width, depth, height, false); }

    Furniture(int width, int depth, int height, boolean blockEntity) {
        this.width = width;
        this.depth = depth;
        this.height = height;
        this.blockEntity = blockEntity;
    }

    static Furniture of(int index) { return ALL[index]; }
    public int parts() { return width * depth * height; }
    public boolean walkable() { return this == RUG || this == BIG_RUG; }
    /** True if a lamp can stand on it. These must be placed as blocks with a flat top at full height. */
    public boolean flat() {
        return switch (this) {
            case NIGHTSTAND, DESK, SMALL_TABLE, TABLE, BIG_TABLE, COUNTER -> true;
            default -> false;
        };
    }
    public boolean tall() { return height > 1; }

    /** Blocks east from part 0 to this part. */
    public int partX(Side facing, int part) {
        return part % width * facing.right().dx + part / width % depth * facing.dx;
    }

    /** Blocks south from part 0 to this part. */
    public int partZ(Side facing, int part) {
        return part % width * facing.right().dz + part / width % depth * facing.dz;
    }

    /** Blocks up from part 0 to this part. */
    public int partY(int part) { return part / (width * depth); }
}
