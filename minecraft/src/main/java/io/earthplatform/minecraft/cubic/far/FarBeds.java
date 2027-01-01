package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * How deep a far column's water is once its saved cubes are folded in. {@link FarColumn#depths} are the generator's, and
 * stayed those of a pool filled in or dug deeper since. Made before the first cube, while the column's water is the
 * generator's; then told of each cube.
 */
final class FarBeds {
    private final FarColumn column;
    private final int level, minX, minZ, step, across;
    /** The highest block of water in each voxel column, and the ground under it as generated, or {@link Integer#MIN_VALUE} where its depth is not known. */
    private final int[] water = new int[256], ground = new int[256];
    /** The highest ground under that water in the cubes read so far, at up to four by four places in each voxel column. */
    private final int[] found;
    private final LongOpenHashSet cubes = new LongOpenHashSet();

    private FarBeds(int level, int columnX, int columnZ, FarColumn column) {
        this.column = column;
        this.level = level;
        minX = columnX << level;
        minZ = columnZ << level;
        step = Math.max(1, (1 << level) >> 2);
        across = Math.min(4, 1 << level);
        found = new int[(16 * across) * (16 * across)];
        Arrays.fill(found, Integer.MIN_VALUE);
        int voxel = 1 << level, base = column.bottom * 16 * voxel;
        for (int cell = 0; cell < 256; cell++) {
            int depth = column.depths[cell] & 0xFF, top = depth == 0 || depth == 255 ? -1 : water(cell);
            water[cell] = ground[cell] = Integer.MIN_VALUE;
            if (top < 0) continue;
            float drop = Short.toUnsignedInt(column.drops[cell]) / (float) Far.DROP_UNIT;
            water[cell] = Math.round(base + (top + 1) * voxel - drop - Far.WATER_SURFACE);
            ground[cell] = water[cell] - depth;
        }
    }

    /** Null where the column has no depths to keep right. */
    @Nullable static FarBeds of(int level, int columnX, int columnZ, FarColumn column) {
        return column.depths == null || level == Far.FINEST_LEVEL ? null : new FarBeds(level, columnX, columnZ, column);
    }

    /** The highest row of water in a voxel column, or -1. */
    private int water(int cell) {
        for (int i = column.sections.size() - 1; i >= 0; i--) {
            LevelChunkSection section = column.sections.get(i);
            if (section == null || section.hasOnlyAir()) continue;
            for (int y = 15; y >= 0; y--) if (section.getBlockState(cell & 15, y, cell >> 4).getBlock() == Blocks.WATER) return i * 16 + y;
        }
        return -1;
    }

    /** A saved cube, as it is folded in. */
    void cube(int cubeX, int cubeY, int cubeZ, LevelChunkSection cube) {
        cubes.add(CubeKey.pack(cubeX, cubeY, cubeZ));
        int x0 = (cubeX - minX) * 16, z0 = (cubeZ - minZ) * 16, y0 = cubeY * 16;
        for (int z = step >> 1; z < 16; z += step) for (int x = step >> 1; x < 16; x += step) {
            int cell = (z0 + z >> level) << 4 | x0 + x >> level;
            if (water[cell] == Integer.MIN_VALUE || water[cell] < y0) continue;
            int at = (z0 + z) / step * 16 * across + (x0 + x) / step;
            for (int y = Math.min(15, water[cell] - y0); y >= 0 && y0 + y > found[at]; y--) if (bed(cube.getBlockState(x, y, z))) {
                found[at] = y0 + y;
                break;
            }
        }
    }

    private static boolean bed(BlockState state) { return !state.isAir() && state.getFluidState().isEmpty() && !FarServer.smallPlant(state); }

    /**
     * Sets the depths of the voxel columns whose ground was moved. By a block, or by less than a quarter of a voxel, it was
     * not: the generator's own ground is uneven within a voxel by as much, and every edited cube stood out in its sea.
     */
    void finish() {
        if (cubes.isEmpty()) return;
        int moved = Math.max(2, 1 << level >> 2);
        for (int cell = 0; cell < 256; cell++) {
            if (water[cell] == Integer.MIN_VALUE) continue;
            long sum = 0;
            for (int j = 0; j < across; j++) for (int i = 0; i < across; i++) {
                int px = (cell & 15) * across + i, pz = (cell >> 4) * across + j;
                int cubeX = minX + (px * step >> 4), cubeZ = minZ + (pz * step >> 4), bed = ground[cell];
                // The generated ground counts as far up as no saved cube says otherwise.
                while (cubes.contains(CubeKey.pack(cubeX, bed >> 4, cubeZ))) bed = (bed >> 4 << 4) - 1;
                sum += Math.max(bed, found[pz * 16 * across + px]);
            }
            int bed = Mth.floor(sum / (double) (across * across) + 0.5);
            if (Math.abs(bed - ground[cell]) >= moved) column.depths[cell] = (byte) Math.min(255, water[cell] - bed);
        }
    }
}
