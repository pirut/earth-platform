package io.earthplatform.minecraft.cubic.earth.rooms;

/**
 * The inside of one home, block by block. Immutable and safe to read from any thread. Every answer is one
 * array read, so cubes can be filled in any order.
 */
public final class HomePlan {
    /** Why a building was left open-plan. */
    public enum Reason { NONE, NOT_A_HOME, FLOORS, TOO_SMALL, TOO_LARGE, TOO_THIN, BROKEN, NO_ENTRANCE, NO_STAIRS }

    private static final Room[] ROOMS = Room.values();
    private final int minX, minZ, width, depth;
    // The first layer of each floor, then the number of layers.
    private final int[] layers;
    private final short[] cells;
    private final byte[] rooms;
    private final Reason reason;
    private final int blockEntities;

    HomePlan(HomeShape shape, int[] layers, short[] cells, byte[] rooms, Reason reason) {
        minX = shape.minX;
        minZ = shape.minZ;
        width = shape.width;
        depth = shape.depth;
        this.layers = layers;
        this.cells = cells;
        this.rooms = rooms;
        this.reason = reason;
        int count = 0;
        for (short cell : cells) if (HomeCell.blockEntity(cell)) count++;
        blockEntities = count;
    }

    /** False for a building that keeps its open floors: no rooms, stairs or furniture, only lights and a front door. */
    public boolean furnished() { return reason == Reason.NONE; }
    public Reason reason() { return reason; }
    public int floors() { return layers.length - 1; }
    public int floorHeight(int floor) { return layers[floor + 1] - layers[floor]; }

    /**
     * What to put in a block, to be read with {@link HomeCell}. Height 0 is the floor block itself, which only
     * ever changes to an opening or a stair; height 1 is the block people stand in. Anywhere else is empty.
     */
    public int at(int x, int floor, int height, int z) {
        x -= minX;
        z -= minZ;
        if (x < 0 || z < 0 || x >= width || z >= depth || floor < 0 || floor >= layers.length - 1 || height < 0) return 0;
        int layer = layers[floor] + height;
        return layer < layers[floor + 1] ? cells[(layer * depth + z) * width + x] : 0;
    }

    /** The room a block column belongs to, or null in walls, doorways, stairs and outside. */
    public Room room(int x, int floor, int z) {
        x -= minX;
        z -= minZ;
        if (x < 0 || z < 0 || x >= width || z >= depth || floor < 0 || floor >= layers.length - 1) return null;
        int room = rooms[(floor * depth + z) * width + x];
        return room == 0 ? null : ROOMS[room - 1];
    }

    /** How many blocks need a block entity in the unmodified game. A bed counts as two. */
    public int blockEntities() { return blockEntities; }
    /** About how much heap this plan holds. */
    public int bytes() { return 48 + 3 * 16 + 4 * layers.length + 2 * cells.length + rooms.length; }
}
