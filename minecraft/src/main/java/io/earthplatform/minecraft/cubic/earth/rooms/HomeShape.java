package io.earthplatform.minecraft.cubic.earth.rooms;

/** What the planner is told about a building. Immutable, in the caller's own block coordinates. */
public final class HomeShape {
    static final byte OUTSIDE = 0, INSIDE = 1, OUTER_WALL = 2;

    public final int minX, minZ, width, depth;
    public final long seed;
    public final HomeUse use;
    private final int[] heights;
    private final byte[] cells;
    private final boolean[] street, entry, implied, barred, taken;
    // One bit per floor.
    private final int[] windows, panes, lined;
    /** Four bits for each floor: how many blocks lower the ceiling is than the floor is high. */
    private final int[] lower;
    /** What the ground is like outside. Working it out can be slow, so the planner asks only where it wants to put the front door. */
    final Ways ways;

    public interface Ways {
        int NONE = -1;
        /** How many blocks of steps lead from a front door out to a block, 0 if it is level, or {@link #NONE} if there is no way. The caller builds them. */
        int steps(int x, int z, Side out);
    }

    private HomeShape(Builder b) {
        minX = b.minX;
        minZ = b.minZ;
        width = b.width;
        depth = b.depth;
        seed = b.seed;
        use = b.use;
        heights = b.heights;
        cells = b.cells.clone();
        street = b.street.clone();
        entry = b.entry.clone();
        barred = b.barred.clone();
        taken = b.taken.clone();
        windows = b.windows.clone();
        panes = b.panes.clone();
        lined = b.lined.clone();
        lower = b.lower.clone();
        ways = b.ways;
        implied = new boolean[cells.length];
        // Any block that touches the inside and is not inside itself belongs to the outer wall.
        for (int z = 0, i = 0; z < depth; z++) for (int x = 0; x < width; x++, i++) {
            if (cells[i] != OUTSIDE) continue;
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, nz = z + dz;
                if (nx >= 0 && nz >= 0 && nx < width && nz < depth && cells[nz * width + nx] == INSIDE) cells[i] = OUTER_WALL;
            }
            implied[i] = cells[i] == OUTER_WALL;
        }
    }

    public int floors() { return heights.length; }
    /** Blocks from one floor block to the next, the floor block included. */
    public int floorHeight(int floor) { return heights[floor]; }

    public boolean inside(int x, int z) { return cell(x, z) == INSIDE; }
    public boolean outerWall(int x, int z) { return cell(x, z) == OUTER_WALL; }
    public boolean entry(int x, int z) { return outerWall(x, z) && entry[index(x, z)]; }
    public boolean window(int x, int floor, int z) { return outerWall(x, z) && (windows[index(x, z)] >> floor & 1) != 0; }

    int area() {
        int count = 0;
        for (byte cell : cells) if (cell == INSIDE) count++;
        return count;
    }

    private byte cell(int x, int z) {
        return x < minX || z < minZ || x - minX >= width || z - minZ >= depth ? OUTSIDE : cells[index(x, z)];
    }

    private int index(int x, int z) { return (z - minZ) * width + x - minX; }
    byte cell(int index) { return cells[index]; }
    boolean street(int index) { return street[index]; }
    boolean entry(int index) { return entry[index]; }
    /** An outer wall block the caller never named. The shell may well have nothing there. */
    boolean implied(int index) { return implied[index]; }
    boolean barred(int index) { return barred[index] || taken[index]; }
    boolean taken(int index) { return taken[index]; }
    int windows(int index) { return windows[index]; }
    /** One bit for each floor on which the glass reaches down to the floor. */
    int panes(int index) { return panes[index]; }
    /** One bit for each floor on which nobody outside sees this wall block. */
    int lined(int index) { return lined[index]; }
    /** Clear blocks over the floor, which under a slope differ from block to block. */
    int clear(int index, int floor) { return heights[floor] - 1 - (lower[index] >> floor * 4 & 15); }
    /** Whether a floor has a lower ceiling in places. */
    boolean sloped(int floor) {
        for (int i = 0; i < lower.length; i++) if (cells[i] == INSIDE && (lower[i] >> floor * 4 & 15) != 0) return true;
        return false;
    }

    /** Collects a shape block by block. Not safe to share between threads; the shape it builds is. */
    public static final class Builder {
        private final int minX, minZ, width, depth;
        private final byte[] cells;
        private final boolean[] street, entry, barred, taken;
        private final int[] windows, panes, lined, lower;
        private Ways ways = (x, z, out) -> 0;
        private int[] heights = {};
        private long seed;
        private HomeUse use = HomeUse.DETACHED;

        /** The box must hold the outer walls too. */
        public Builder(int minX, int minZ, int width, int depth) {
            if (width < 0 || depth < 0) throw new IllegalArgumentException("negative size " + width + " x " + depth);
            this.minX = minX;
            this.minZ = minZ;
            this.width = width;
            this.depth = depth;
            cells = new byte[Math.multiplyExact(width, depth)];
            street = new boolean[cells.length];
            entry = new boolean[cells.length];
            barred = new boolean[cells.length];
            taken = new boolean[cells.length];
            windows = new int[cells.length];
            panes = new int[cells.length];
            lined = new int[cells.length];
            lower = new int[cells.length];
        }

        private int index(int x, int z) {
            if (x < minX || z < minZ || x - minX >= width || z - minZ >= depth)
                throw new IllegalArgumentException("block " + x + ", " + z + " is outside the box");
            return (z - minZ) * width + x - minX;
        }

        /** Room space: not an outer wall. */
        public Builder inside(int x, int z) { cells[index(x, z)] = INSIDE; return this; }
        /**
         * Every wall block the shell has must be passed. Blocks that touch the inside and were not passed are worked out
         * and count as wall for the rooms, but the shell may have nothing there, so the front door does not rely on them.
         */
        public Builder outerWall(int x, int z) { cells[index(x, z)] = OUTER_WALL; return this; }
        /** An outer wall block facing the street. The front door goes in one of these if no entry is marked. */
        public Builder street(int x, int z) { street[index(x, z)] = true; return this; }
        /**
         * An outer wall block the shell leaves open for its own entrance. Pass it to outerWall as well. The front door goes in one of these if the
         * wall allows it, and the plan closes the rest with WALL, so no hole is left beside the door.
         */
        public Builder entry(int x, int z) { entry[index(x, z)] = true; return this; }
        /** A block people can't walk through, such as high ground or water. No front door leads to it. */
        public Builder barred(int x, int z) { barred[index(x, z)] = true; return this; }
        /** Says what it takes to get from a front door to the ground. It has to give the same answer every time. */
        public Builder ways(Ways found) { ways = found; return this; }
        /** A block another building stands on. No front door leads to it, and it is as good as a wall beside one. */
        public Builder taken(int x, int z) { taken[index(x, z)] = true; return this; }
        /** An outer wall block that is glass on every floor. Pass it to outerWall as well. */
        public Builder window(int x, int z) { windows[index(x, z)] = -1; return this; }
        /** An outer wall block that is glass on one floor. Pass it to outerWall as well. */
        public Builder window(int x, int floor, int z) { windows[index(x, z)] |= 1 << floor; return this; }
        /** A window with glass right down to the floor, so that whatever stands before it shows from the street. Pass it to window as well. */
        public Builder pane(int x, int floor, int z) { panes[index(x, z)] |= 1 << floor; return this; }
        /** An outer wall block between two homes, which on this floor can have the finish of the inner walls. Pass it to outerWall as well. */
        public Builder lined(int x, int floor, int z) { lined[index(x, z)] |= 1 << floor; return this; }
        /** Says that a slope takes the highest blocks of a storey here. Under two clear blocks there is no room, only a low wall, or a niche before a window. */
        public Builder lower(int x, int floor, int z, int blocks) { lower[index(x, z)] |= Math.min(blocks, 15) << floor * 4; return this; }
        /** One height per floor, from the ground up, each counted from floor block to floor block. */
        public Builder floors(int... heights) { this.heights = heights.clone(); return this; }
        /** Must differ between neighbours, or they get the same rooms. The building's id mixed with the world seed will do. */
        public Builder seed(long seed) { this.seed = seed; return this; }
        public Builder use(HomeUse use) { this.use = use; return this; }
        public HomeShape build() { return new HomeShape(this); }
    }
}
