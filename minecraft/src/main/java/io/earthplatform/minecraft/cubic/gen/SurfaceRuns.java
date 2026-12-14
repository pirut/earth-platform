package io.earthplatform.minecraft.cubic.gen;

import java.util.ArrayList;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.AIR;

/**
 * Emits the exact visible strata of each of the 256 horizontal cells. The bottom
 * rock and the sky cost one run each regardless of height. Tree voxels are
 * inserted only into air, in the same order as the ordinary section rasterizer.
 */
final class SurfaceRuns {
    private int rows;
    private final int[] offsets = new int[257];
    private long[] words = new long[1024];
    private int count, cell, next;
    private long[] trees;
    private int treeCount, treeIndex;
    private BlockState last;
    private boolean overflow;

    void reset(int rows) {
        this.rows = rows;
        count = treeCount = treeIndex = 0;
        overflow = false;
        last = null;
    }

    void tree(int x, int y, int z, BlockState state) {
        if (trees == null) trees = new long[128];
        if (treeCount == trees.length) trees = Arrays.copyOf(trees, trees.length * 2);
        trees[treeCount++] = ((long) (z * 16 + x) << 48) | ((long) y << 32) | (Block.getId(state) & 0xffffffffL);
    }

    void start(int cell) {
        if (cell == 0 && treeCount > 1) Arrays.sort(trees, 0, treeCount);
        this.cell = cell;
        offsets[cell] = count;
        last = null;
        next = 0;
    }

    /** End is exclusive. The section budget may have clipped away the bottom of this cell. */
    void until(int end, BlockState state) {
        end = Math.min(end, rows);
        if (end <= next || overflow) return;
        while (treeIndex < treeCount) {
            long tree = trees[treeIndex];
            if ((tree >>> 48) != cell) break;
            int y = (int) (tree >>> 32) & 65535;
            if (y >= end) break;
            treeIndex++;
            if (state.isAir()) {
                if (next < y) append(y, state);
                append(y + 1, Block.BLOCK_STATE_REGISTRY.byId((int) tree));
            }
        }
        if (next < end) append(end, state);
    }

    private void append(int end, BlockState state) {
        if (state == last) {
            words[count - 1] = ((long) end << 32) | (words[count - 1] & 0xffffffffL);
        } else {
            if (count == FarSurfacePacket.MAX_RUNS) { overflow = true; return; }
            if (count == words.length) words = Arrays.copyOf(words, words.length * 2);
            words[count++] = ((long) end << 32) | (Block.getId(state) & 0xffffffffL);
            last = state;
        }
        next = end;
    }

    boolean full() { return overflow; }

    void finish() { until(rows, AIR); }

    @Nullable FarSurfacePacket packet(int level, int bottom, short[] drops, Holder<Biome>[] biome) {
        if (overflow) return null;
        offsets[256] = count;
        var quarts = new ArrayList<Holder<Biome>>(16);
        for (int z = 1; z < 16; z += 4) for (int x = 1; x < 16; x += 4) quarts.add(biome[z * 16 + x]);
        // The packet owns its arrays. The worker can immediately reuse the larger staging buffers.
        return FarSurfacePacket.generated(level, bottom, rows, drops, biome[136], quarts,
                offsets.clone(), Arrays.copyOf(words, count));
    }
}
