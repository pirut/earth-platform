package io.earthplatform.minecraft.cubic.earth.rooms;

/**
 * The stairwell of a building that is no home: two flights side by side with a landing at each end, two blocks wide and four long.
 * It takes the same place on every storey, and in every part of a tower, so one can always go on climbing.
 *
 * <p>One round is a storey: up the first flight from the landing at the front, across the far landing, and back up the second. A storey
 * of four blocks has four steps. Up to eight, the corners take the others, so any two parts of a tower can be joined.
 *
 * @param x      the first block of the front landing, in world coordinates
 * @param into   the way the first flight climbs
 * @param mirror whether the second flight is to the left of the first
 */
public record Shaft(int x, int z, Side into, boolean mirror) {
    /** How far apart the floors that one round joins can be. */
    public static final int LOW = 4, HIGH = 8;
    public static final int LANDING = 0, OTHER_LANDING = 7, CELLS = 8;
    /** The way round, from the landing: along the first flight, across, and back along the second. */
    private static final int[] ALONG = {0, 1, 2, 3, 3, 2, 1, 0}, ACROSS = {0, 0, 0, 0, 1, 1, 1, 1};
    /** From how many blocks between two floors a place on the way round has a step. */
    private static final int[] STEP_FROM = {8, 4, 4, 7, 5, 4, 4, 6};

    public Side side() { return mirror ? into.left() : into.right(); }
    public int cellX(int k) { return x + ALONG[k] * into.dx + ACROSS[k] * side().dx; }
    public int cellZ(int k) { return z + ALONG[k] * into.dz + ACROSS[k] * side().dz; }
    /** The two blocks in front of the landing, from where people come in. */
    public int frontX(int k) { return x - into.dx + k * side().dx; }
    public int frontZ(int k) { return z - into.dz + k * side().dz; }

    /** Which place on the way round a column is, or -1. */
    public int place(int px, int pz) {
        int along = (px - x) * into.dx + (pz - z) * into.dz, across = (px - x) * side().dx + (pz - z) * side().dz;
        return along < 0 || along > 3 || across < 0 || across > 1 ? -1 : across == 0 ? along : 7 - along;
    }

    /** Whether a block belongs to the stairwell or its walls, or is the one next to them. */
    boolean near(int px, int pz) {
        int along = (px - x) * into.dx + (pz - z) * into.dz, across = (px - x) * side().dx + (pz - z) * side().dz;
        return along >= -1 && along <= 5 && across >= -2 && across <= 3;
    }

    /** Whether two stairwells can stand side by side: neither has a wall or its way in where the other has anything. */
    public boolean apart(Shaft other) {
        for (int along = -1; along <= 4; along++) for (int across = -1; across <= 2; across++) {
            int px = x + along * into.dx + across * side().dx, pz = z + along * into.dz + across * side().dz;
            int a = (px - other.x) * other.into.dx + (pz - other.z) * other.into.dz, c = (px - other.x) * other.side().dx + (pz - other.z) * other.side().dz;
            if (a >= -1 && a <= 4 && c >= -1 && c <= 2) return false;
        }
        return true;
    }

    /** Whether a block belongs to the stairwell or its walls. */
    boolean walled(int px, int pz) {
        int along = (px - x) * into.dx + (pz - z) * into.dz, across = (px - x) * side().dx + (pz - z) * side().dz;
        return along >= 0 && along <= 4 && across >= -1 && across <= 2;
    }

    /** The way someone going up walks into a place. */
    private Side way(int k) { return k == LANDING ? side().opposite() : k < 4 ? into : k == 4 ? side() : into.opposite(); }

    /** How many steps lead up to and with a place, on the way round from the front landing. The landing itself comes last where it has a step. */
    private static int level(int k, int rise) {
        if (k == LANDING) return rise;
        int level = 0;
        for (int i = 1; i <= k; i++) if (STEP_FROM[i] <= rise) level++;
        return level;
    }

    /**
     * What is in one place of the stairwell.
     *
     * @param k      the place, see {@link #place}
     * @param height over the floor block of a storey, from 0
     * @param rise   blocks to the next floor, or 0 if no stairs go up from here
     * @param below  blocks from the floor below, or 0 if none lead here
     */
    short cell(int k, int height, int rise, int below) {
        if (height == 0) {
            if (below == 0) return HomeCell.EMPTY;
            if (STEP_FROM[k] <= below && level(k, below) == below) return HomeCell.stair(way(k));
            // The other landing lies as high as the floor even where the last step comes before it. Only after the longest climb is it a step
            // itself, right under this floor, and then there has to be room over it.
            return k == LANDING || k == OTHER_LANDING && below < HIGH ? HomeCell.EMPTY : HomeCell.OPENING;
        }
        if (rise == 0) {
            // Nobody should fall down the way they came up.
            if (height == 1 && k == 1 && below > 0) return HomeCell.piece(Furniture.RAILING, into.opposite(), 0);
            return lamp(k, height, 0);
        }
        int level = k == LANDING ? STEP_FROM[k] <= rise ? rise : 0 : level(k, rise);
        if (level < rise && height == level) return STEP_FROM[k] <= rise ? HomeCell.stair(way(k)) : k == OTHER_LANDING || k == LANDING ? HomeCell.AIR : HomeCell.FLOOR;
        // Nothing leads under the lowest stairs.
        if (below == 0 && k > LANDING && k < OTHER_LANDING && height < level) return HomeCell.WALL;
        return lamp(k, height, rise);
    }

    /** Whether there has to be a block in one place of the stairwell, see {@link #cell}, or people could not go on. */
    public boolean steps(int k, int height, int rise) {
        Element there = HomeCell.element(cell(k, height, rise, LOW));
        return there == Element.STAIR || there == Element.FLOOR;
    }

    /** In the ceiling over the other landing, if that is as low as most, or else on the wall, over people's heads. */
    private short lamp(int k, int height, int rise) {
        return k == OTHER_LANDING && height == 3 ? HomeCell.light(rise == LOW ? Mount.INSET : Mount.WALL, side().opposite()) : HomeCell.AIR;
    }
}
