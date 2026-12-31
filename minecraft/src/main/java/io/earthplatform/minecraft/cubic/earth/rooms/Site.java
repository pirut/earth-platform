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
