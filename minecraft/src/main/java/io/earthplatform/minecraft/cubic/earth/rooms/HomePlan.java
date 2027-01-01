package io.earthplatform.minecraft.cubic.earth.rooms;

/**
 * The inside of one home, block by block. Immutable and safe to read from any thread. Every answer takes
 * constant time, so cubes can be filled in any order.
 */
public final class HomePlan {
    /** Why a building was left open-plan. */
    public enum Reason { NONE, NOT_A_HOME, FLOORS, TOO_SMALL, TOO_LARGE, TOO_THIN, BROKEN, NO_ENTRANCE, NO_STAIRS, NO_ROOMS }

    /** Nothing at all. */
    public static final HomePlan NOTHING = new HomePlan(new HomeShape.Builder(0, 0, 0, 0).build(), new int[1], null, null, new long[0], Reason.NOT_A_HOME, 0, 0, null);
    private static final Room[] ROOMS = Room.values();
    private final int minX, minZ, width, depth;
    // The first layer of each floor, then the number of layers. The arrays below are only there for a furnished home.
    private final int[] layers;
    private final short[] cells;
    private final byte[] rooms;
    // An open-plan home: position in the high half, cell in the low half, zero where unused.
    private final long[] few;
    private final Reason reason;
    private final int blockEntities;
    private final int outX, outZ;
    private final Side out;
    private final java.util.BitSet inside = new java.util.BitSet();

    HomePlan(HomeShape shape, int[] layers, short[] cells, byte[] rooms, long[] few, Reason reason, int outX, int outZ, Side out) {
        this.outX = outX;
        this.outZ = outZ;
        this.out = out;
        minX = shape.minX;
        minZ = shape.minZ;
        width = shape.width;
        depth = shape.depth;
        this.layers = layers;
        this.cells = cells;
        this.rooms = rooms;
        this.few = few;
        this.reason = reason;
        int count = 0;
        if (cells != null) for (short cell : cells) if (HomeCell.blockEntity(cell)) count++;
        blockEntities = count;
        if (layers.length > 1) for (int i = 0; i < width * depth; i++) if (shape.cell(i) == HomeShape.INSIDE) inside.set(i);
    }

    /**
     * False for a building that keeps its open floors: no rooms, stairs or furniture. Homes still get a front
     * door and lights; a building that is no home, or is too large for one, gets nothing at all.
     */
    public boolean furnished() { return reason == Reason.NONE; }
    public Reason reason() { return reason; }
    /** Whether it changes a single block. */
    public boolean any() { return cells != null || few.length > 0; }
    /** The way the front door leads out of the building, or null if there is none. */
    public Side out() { return out; }
    /** The first block outside, in front of the front door. */
    public int outX() { return outX; }
    public int outZ() { return outZ; }
    public int floors() { return layers.length - 1; }
    public int floorHeight(int floor) { return layers[floor + 1] - layers[floor]; }
    /** Blocks from the lowest floor to this one. */
    public int level(int floor) { return layers[floor]; }
    /** The floor a block so far over the lowest floor belongs to, or {@link #floors()} if it is over the highest one. */
    public int floorAt(int above) {
        int floor = 0;
        while (floor < floors() && above >= layers[floor + 1]) floor++;
        return floor;
    }

    /**
     * What to put in a block, to be read with {@link HomeCell}. Height 0 is the floor block itself, which only
     * ever changes to an opening or a stair; height 1 is the block people stand in. In a furnished home every
     * free block inside answers AIR and is to be cleared. EMPTY keeps the shell as it is, and is the answer for the
     * outer wall round the front door, for floor blocks, and for all of an open-plan home but its door and lights.
     */
    public int at(int x, int floor, int height, int z) {
        x -= minX;
        z -= minZ;
        if (x < 0 || z < 0 || x >= width || z >= depth || floor < 0 || floor >= layers.length - 1 || height < 0) return 0;
        int layer = layers[floor] + height;
        if (layer >= layers[floor + 1]) return 0;
        int index = (layer * depth + z) * width + x;
        if (cells != null) return cells[index];
        if (few.length == 0) return 0;
        for (int slot = slot(index, few.length); few[slot] != 0; slot = slot + 1 & few.length - 1)
            if ((int) (few[slot] >>> 32) == index) return (short) few[slot];
        return 0;
    }

    /** Whether the caller called this column room space. */
    public boolean inside(int x, int z) {
        x -= minX;
        z -= minZ;
        return x >= 0 && z >= 0 && x < width && z < depth && inside.get(z * width + x);
    }

    private static int slot(int index, int size) { return (index * 0x9e3779b9 >>> 7) & size - 1; }

    /** Packs a few cells so that each is found in a step or two. */
    static long[] pack(long[] entries, int count) {
        if (count == 0) return new long[0];
        long[] table = new long[Integer.highestOneBit(count) * 4];
        for (int k = 0; k < count; k++) {
            int slot = slot((int) (entries[k] >>> 32), table.length);
            while (table[slot] != 0) slot = slot + 1 & table.length - 1;
            table[slot] = entries[k];
        }
        return table;
    }

    /** The room a block column belongs to, or null in walls, doorways, stairs and outside. */
    public Room room(int x, int floor, int z) {
        x -= minX;
        z -= minZ;
        if (x < 0 || z < 0 || x >= width || z >= depth || floor < 0 || floor >= layers.length - 1 || rooms == null) return null;
        int room = rooms[(floor * depth + z) * width + x];
        return room == 0 ? null : ROOMS[room - 1];
    }

    /** Whether it has a room to sleep in. */
    public boolean sleeps() {
        if (rooms != null) for (byte room : rooms) if (room == Room.BEDROOM.ordinal() + 1 || room == Room.STUDIO.ordinal() + 1) return true;
        return false;
    }

    /** How many blocks need a block entity in the unmodified game. A bed counts as two. */
    public int blockEntities() { return blockEntities; }
    /** About how much heap this plan holds. */
    public int bytes() {
        return 72 + 16 + 40 + inside.size() / 8 + 4 * layers.length + (cells == null ? 16 + 8 * few.length : 32 + 2 * cells.length + rooms.length);
    }
}
