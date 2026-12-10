package io.earthplatform.minecraft.cubic.zoom;

import java.util.function.IntFunction;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * Hides blocks a zoomed view cannot see before the tile goes to the wire or the mesher. Any block all six of whose
 * neighbours occlude it takes a neutral stone or deepslate id, so an x-ray mod or wire sniffer sees no buried ores or
 * chests. Only full-cube occluders count; slabs, stairs and glass leave the block behind them exposed, and neighbours
 * outside the served box count as occluding by default (unless an explicit above-box predicate confirms open sky).
 *
 * <p>Decisions are made against the box as it arrived before anything is replaced, so replacing a buried glass block or
 * ore never exposes or hides its neighbour.
 */
public final class ZoomAntiXray {
    private ZoomAntiXray() {}

    /** A box of blocks, {@code width} by {@code height} by {@code depth}, read and written by place; null outside it. */
    public interface Box<T> {
        int width();
        int height();
        int depth();
        @Nullable T get(int x, int y, int z);
        void set(int x, int y, int z, T value);
    }

    /** Whether the neighbour immediately above the top of the box at {@code (x, z)} occludes (hides) the top voxel. */
    @FunctionalInterface
    public interface AboveOccludes {
        boolean occludes(int x, int z);
    }

    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /**
     * Replaces every block of the box that all six neighbours occlude, and that {@code hidable} allows, with
     * {@code neutral} for its box Y; returns how many were replaced. All six out-of-box edges (including
     * {@code ny >= height}) count as occluding by default.
     */
    public static <T> int filter(Box<T> box, Predicate<T> occludes, Predicate<T> hidable, IntFunction<T> neutral) {
        return filter(box, occludes, hidable, neutral, (x, z) -> true);
    }

    /**
     * As {@link #filter(Box, Predicate, Predicate, IntFunction)}, consulting {@code aboveOccludes} for neighbours above
     * the top of the box ({@code ny >= height}) so confirmed open-sky surfaces stay exposed while solid overhangs or
     * unknown top boundaries occlude.
     */
    public static <T> int filter(Box<T> box, Predicate<T> occludes, Predicate<T> hidable, IntFunction<T> neutral,
                                 AboveOccludes aboveOccludes) {
        int w = box.width(), h = box.height(), d = box.depth();
        boolean[] hidden = new boolean[w * h * d];
        int count = 0;
        for (int y = 0; y < h; y++) for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
            T state = box.get(x, y, z);
            if (state == null || !hidable.test(state) || state.equals(neutral.apply(y))) continue;
            boolean enclosed = true;
            for (int[] side : SIDES) {
                int nx = x + side[0], ny = y + side[1], nz = z + side[2];
                if (ny >= h) {
                    if (!aboveOccludes.occludes(x, z)) { enclosed = false; break; }
                    continue;
                }
                if (nx < 0 || ny < 0 || nz < 0 || nx >= w || nz >= d) continue;
                T near = box.get(nx, ny, nz);
                if (near != null && !occludes.test(near)) { enclosed = false; break; }
            }
            if (enclosed) { hidden[(y * d + z) * w + x] = true; count++; }
        }
        if (count == 0) return 0;
        for (int y = 0; y < h; y++) for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
            if (hidden[(y * d + z) * w + x]) box.set(x, y, z, neutral.apply(y));
        }
        return count;
    }
}
