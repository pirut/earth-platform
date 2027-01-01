package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/** The shape on a grid with a spare block all round, so looking at a neighbour never needs a bounds check. */
final class Site {
    final HomeShape shape;
    final int stride, size;
    /** The step to the neighbour on each side, in the order of {@link Side}. */
    final int[] step;
    /** The largest connected piece of the inside. Smaller scraps are left out and later filled in. */
    final boolean[] inside;
    final boolean[] outerWall;
    /** One bit per floor. */
    final int[] windows;
    /** The floors on which a block has a window right beside it, one bit each. */
    final int[] beside;
    /** The same for glass that reaches down to the floor. */
    final int[] shown;
    private final short[] xs, zs;
    /** Every block of the inside, in reading order. */
    int[] blocks = {};
    /** For each floor under a slope the clear blocks over it, or null where the ceiling is level. */
    private final int[][] clear;
    /** One bit for each floor on which a block is too low to stand in, or cut off by such blocks. */
    final int[] low;
    /** Whether every floor under a slope is wide enough to live on. */
    boolean roomy = true;
    int area, scraps, minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = -1, maxZ = -1;

    Site(HomeShape shape) {
        this.shape = shape;
        stride = shape.width + 2;
        size = stride * (shape.depth + 2);
        step = new int[]{-stride, 1, stride, -1};
        xs = new short[size];
        zs = new short[size];
        for (int i = 0; i < size; i++) {
            xs[i] = (short) (i % stride);
            zs[i] = (short) (i / stride);
        }
        outerWall = new boolean[size];
        windows = new int[size];
        beside = new int[size];
        shown = new int[size];
        int[] panes = new int[size];
        int[] piece = new int[size], queue = new int[size];
        for (int z = 0, i = 0; z < shape.depth; z++) for (int x = 0; x < shape.width; x++, i++) {
            int at = (z + 1) * stride + x + 1;
            byte cell = shape.cell(i);
            if (cell == HomeShape.INSIDE) piece[at] = -1;
            else if (cell == HomeShape.OUTER_WALL) {
                outerWall[at] = true;
                windows[at] = shape.windows(i);
                panes[at] = shape.panes(i);
            }
        }
        int pieces = 0, best = 0, total = 0;
        for (int i = 0; i < size; i++) {
            if (piece[i] != -1) continue;
            int count = 0, head = 0;
            piece[i] = ++pieces;
            queue[count++] = i;
            while (head < count) {
                int at = queue[head++];
                for (int s : step) if (piece[at + s] == -1) {
                    piece[at + s] = pieces;
                    queue[count++] = at + s;
                }
            }
            total += count;
            if (count > area) {
                area = count;
                best = pieces;
            }
        }
        scraps = total - area;
        inside = new boolean[size];
        blocks = new int[area];
        int listed = 0;
        if (best > 0) for (int i = 0; i < size; i++) if (piece[i] == best) {
            blocks[listed++] = i;
            for (int s : step) {
                beside[i] |= windows[i + s];
                shown[i] |= panes[i + s];
            }
            inside[i] = true;
            minX = Math.min(minX, x(i));
            maxX = Math.max(maxX, x(i));
            minZ = Math.min(minZ, z(i));
            maxZ = Math.max(maxZ, z(i));
        }
        low = new int[size];
        clear = new int[shape.floors()][];
        for (int f = 0; f < clear.length; f++) if (shape.sloped(f)) slope(f, queue);
    }

    /** Finds out which part of a floor under a slope people can use: the largest piece high enough to stand in. */
    private void slope(int floor, int[] queue) {
        int[] over = clear[floor] = new int[size], piece = new int[size];
        for (int i : blocks) {
            over[i] = shape.clear(shapeIndex(i), floor);
            piece[i] = over[i] >= 2 ? -1 : 0;
        }
        for (int i = 0; i < size; i++) if (outerWall[i]) over[i] = shape.clear(shapeIndex(i), floor);
        int pieces = 0, best = 0, most = 0;
        for (int i : blocks) {
            if (piece[i] != -1) continue;
            int count = 0;
            piece[i] = ++pieces;
            queue[count++] = i;
            for (int head = 0; head < count; head++) for (int s : step) if (piece[queue[head] + s] == -1) {
                piece[queue[head] + s] = pieces;
                queue[count++] = queue[head] + s;
            }
            if (count > most) {
                most = count;
                best = pieces;
            }
        }
        boolean[] open = new boolean[size];
        for (int i : blocks) {
            open[i] = best > 0 && piece[i] == best;
            if (!open[i]) low[i] |= 1 << floor;
        }
        roomy &= most >= LEAST_LOFT && largestSquare(open, new byte[size]) >= 3;
        // A window behind a block too low to stand in lights the room through it, like one in a niche.
        for (int i : blocks) if (low(floor, i) && over[i] > 0 && (beside[i] >> floor & 1) != 0) windows[i] |= 1 << floor;
        for (int i : blocks) for (int s : step) if (inside[i + s]) {
            beside[i] |= windows[i + s] & 1 << floor;
        }
    }

    /** The fewest blocks of floor worth climbing up to under a roof. */
    private static final int LEAST_LOFT = 12;

    /** Whether a floor lies under a slope. */
    boolean slopes(int floor) { return clear[floor] != null; }
    boolean low(int floor, int cell) { return (low[cell] >> floor & 1) != 0; }
    /** Clear blocks over a floor, or how high a wall is before the roof comes down on it. */
    int clear(int floor, int cell) {
        if (clear[floor] != null) return clear[floor][cell];
        // The roof can come down on the walls alone, with a level ceiling between them.
        return onShape(cell) ? shape.clear(shapeIndex(cell), floor) : shape.floorHeight(floor) - 1;
    }

    int x(int cell) { return xs[cell]; }
    int z(int cell) { return zs[cell]; }
    int shapeIndex(int cell) { return (z(cell) - 1) * shape.width + x(cell) - 1; }
    boolean onShape(int cell) { return x(cell) > 0 && z(cell) > 0 && x(cell) <= shape.width && z(cell) <= shape.depth; }

    /** The side of the largest square of true blocks. Fills the scratch array with the square ending at each block. */
    int largestSquare(boolean[] open, byte[] scratch) {
        Arrays.fill(scratch, (byte) 0);
        int best = 0;
        for (int i = stride; i < size; i++) if (open[i]) {
            int s = Math.min(scratch[i - 1], Math.min(scratch[i - stride], scratch[i - stride - 1])) + 1;
            scratch[i] = (byte) Math.min(s, 100);
            best = Math.max(best, s);
        }
        return best;
    }
}
