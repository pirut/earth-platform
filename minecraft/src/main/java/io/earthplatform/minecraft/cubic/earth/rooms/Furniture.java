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
    /** A low cabinet beside a bed. */
    NIGHTSTAND(1, 1, 1),
    /** A smooth front between two sides. Of no door blocks, which people would try to walk through. */
    WARDROBE(3, 1, 2),
    WIDE_WARDROBE(4, 1, 2),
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
    LARGE_RUG(4, 3, 1),
    /** Stops people walking into the stair opening it faces. A fence in the game. */
    RAILING(1, 1, 1),
    /** A low cabinet to put things on. */
    DRESSER(2, 1, 1),
    /** A sideboard with shelves over it. */
    CABINET(1, 1, 2),
    /** A chimney breast up to the ceiling with the fire in the middle of its lowest row, or a sideboard where homes have no fires. */
    FIREPLACE(3, 1, 3),
    /** A bush in a tub. */
    BIG_PLANT(1, 1, 2),
    /** Flowers on a table. */
    VASE(1, 1, 1),
    /** On the wall over a sink, a basin or a bath. Thin, like the next two: people walk past them. */
    TAP(1, 1, 1),
    /** One of the two halves beside a window, a block high. */
    CURTAIN(1, 1, 1),
    /** A banner in the game, so it needs a block entity. Hangs down into the block under it. */
    PICTURE(1, 1, 1, true),
    /** On the wall over a worktop, a stove and a desk, above people's heads. */
    CUPBOARD(1, 1, 1),
    HOOD(1, 1, 1),
    WALL_SHELF(1, 1, 1),
    /** The rest is for buildings that are no homes. A flat screen on a desk. */
    SCREEN(1, 1, 1),
    /** Goods on a shelf in a shop. */
    GOODS(1, 1, 2),
    /** Boxes on a rack in a warehouse. */
    RACK(1, 1, 3),
    /** The shut front of a lift, which goes nowhere. The upper two parts are a light over it. */
    LIFT(2, 1, 3),
    /** What a lift is called with, on the wall beside it. */
    BUTTON(1, 1, 1),
    /** What a lamp hangs from in a high hall. */
    CHAIN(1, 1, 1),
    /** Three candles on a table. */
    CANDLES(1, 1, 1),
    /** A board or a picture, flat on a wall. */
    BOARD(1, 1, 1),
    /** A bed on wheels in a hospital, with its covers on top. Nobody sleeps in it, and it needs no block entity. */
    COT(1, 2, 2),
    /** Glass on a counter: a mirror, or what a teller sits behind. */
    PANE(1, 1, 1),
    /** A cold shelf with a glass door. */
    CHILLER(1, 1, 2),
    /** Folded clothes on a table. */
    CLOTH(1, 1, 1),
    /** Clothes that hang on a rail between two posts. */
    RAIL(3, 1, 2),
    DUMMY(1, 1, 2),
    /** Something to look at on a stand, or under glass. */
    DISPLAY(1, 1, 2),
    /** A white wall between red curtains, for plays and films. */
    STAGE(5, 1, 3),
    /** A basket to throw balls at. */
    HOOP(1, 1, 3),
    /** Bars to climb, flat on a wall. */
    LADDER(1, 1, 3),
    CAKE(1, 1, 1),
    /** Bottles behind a bar. */
    BOTTLES(1, 1, 2);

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
    public boolean walkable() { return this == RUG || this == BIG_RUG || this == LARGE_RUG; }
    /** True for a flat thing on a wall that leaves its block free to walk through. */
    public boolean thin() { return this == TAP || this == CURTAIN || this == PICTURE || this == BOARD || this == LADDER || this == BUTTON; }
    /** True for what stands on the floor and lets no light through. */
    boolean dark() {
        return switch (this) {
            case GOODS, RACK, BOOKSHELF, CHILLER, STAGE, CABINET, WARDROBE, WIDE_WARDROBE, FRIDGE -> true;
            default -> false;
        };
    }
    /** True if a lamp can stand on it. These must be placed as blocks with a flat top at full height. */
    public boolean flat() {
        return switch (this) {
            case NIGHTSTAND, DRESSER, DESK, SMALL_TABLE, TABLE, BIG_TABLE, COUNTER -> true;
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
