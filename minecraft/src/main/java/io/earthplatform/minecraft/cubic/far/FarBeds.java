package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.minecraft.cubic.gen.FarColumn;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CoralBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;

/**
 * Whether the depths a generator gives a far column's water ({@link FarColumn#depths}) still hold where cubes were saved.
 * At up to four by four places in each voxel column the saved blocks must be as the generator says: water from its top to
 * just over its bed, and the bed solid. Where any place is not, as in water drained, raised, dug deeper, filled in or built
 * in, the depth is taken back, and the client goes by the voxels there. No new depth is worked out.
 * Made before the first cube is folded in, while the column is the generator's.
 */
final class FarBeds {
    private static final int NONE = Integer.MIN_VALUE, CORAL = 4;
    private final FarColumn column;
    private final int level, minX, minZ;
    /** Each voxel column's highest block of water, or NONE for one without a depth; its bed; and how far off that the bed may be at any place but the middle. */
    private final int[] water = new int[256], bed = new int[256], uneven = new int[256];

    private FarBeds(int level, int columnX, int columnZ, FarColumn column) {
        this.column = column;
        this.level = level;
        minX = columnX << level;
        minZ = columnZ << level;
        int voxel = 1 << level, base = column.bottom * 16 * voxel;
        for (int cell = 0; cell < 256; cell++) {
            int deep = column.depths[cell] & 0xFF, top = deep == 0 ? -1 : top(cell);
            water[cell] = NONE;
            if (top < 0) continue;
            // Water pouring in from beside stands over the column's own.
            int poured = poured(cell);
            water[cell] = Math.round(base + (top + 1) * voxel - Short.toUnsignedInt(column.drops[cell]) / (float) Far.DROP_UNIT - Far.WATER_SURFACE) - poured;
            bed[cell] = water[cell] - (deep == 255 ? deep : deep - poured);
        }
        for (int cell = 0; cell < 256; cell++) if (water[cell] != NONE) {
            // The ground is uneven within a voxel, and more so on a slope: half way to the next voxel columns' beds, along both axes.
            int alongX = 0, alongZ = 0;
            if ((cell & 15) > 0) alongX = slope(cell, cell - 1);
            if ((cell & 15) < 15) alongX = Math.max(alongX, slope(cell, cell + 1));
            if (cell >= 16) alongZ = slope(cell, cell - 16);
            if (cell < 240) alongZ = Math.max(alongZ, slope(cell, cell + 16));
            uneven[cell] = Math.max(Math.max(1, voxel >> 2), (alongX + 1) / 2 + (alongZ + 1) / 2);
        }
    }

    /** Null where there is no depth to take back. */
    @Nullable static FarBeds of(int level, int columnX, int columnZ, FarColumn column) {
        return level == Far.FINEST_LEVEL || column.depths == null ? null : new FarBeds(level, columnX, columnZ, column);
    }

    private int poured(int cell) { return column.poured == null ? 0 : column.poured[cell]; }

    private int slope(int cell, int next) { return water[next] == NONE ? 0 : Math.abs(bed[cell] - bed[next]); }

    /** The highest row of water in a voxel column, or -1. */
    private int top(int cell) {
        for (int i = column.sections.size() - 1; i >= 0; i--) {
            LevelChunkSection section = column.sections.get(i);
            if (section == null || section.hasOnlyAir()) continue;
            for (int y = 15; y >= 0; y--) if (section.getBlockState(cell & 15, y, cell >> 4).getBlock() == Blocks.WATER) return i * 16 + y;
        }
        return -1;
    }

    /** A saved cube, as it is folded in; in any order. */
    void cube(int cubeX, int cubeY, int cubeZ, LevelChunkSection cube) {
        int voxel = 1 << level, step = Math.max(1, voxel >> 2), x0 = (cubeX - minX) * 16, z0 = (cubeZ - minZ) * 16;
        for (int z = step >> 1; z < 16; z += step) for (int x = step >> 1; x < 16; x += step) {
            int cell = (z0 + z >> level) << 4 | x0 + x >> level;
            if (water[cell] != NONE && column.depths[cell] != 0 && !asGenerated(cell, uneven[cell], cube, x, cubeY * 16, z)) column.depths[cell] = 0;
        }
        // At a voxel column's middle, where the generator took its depth, no slope is an excuse.
        for (int z = Math.floorMod((voxel >> 1) - z0, voxel); z < 16; z += voxel) for (int x = Math.floorMod((voxel >> 1) - x0, voxel); x < 16; x += voxel) {
            int cell = (z0 + z >> level) << 4 | x0 + x >> level;
            if (water[cell] != NONE && column.depths[cell] != 0 && !asGenerated(cell, step, cube, x, cubeY * 16, z)) column.depths[cell] = 0;
        }
    }

    private boolean asGenerated(int cell, int uneven, LevelChunkSection cube, int x, int y0, int z) {
        int top = water[cell], low = bed[cell] - uneven, over = top + poured(cell) + 1;
        if (over >= y0 && over < y0 + 16 && wet(cube.getBlockState(x, over - y0, z))) return false;
        for (int y = Math.min(top, y0 + 15); y >= Math.max(low, y0); y--) {
            BlockState state = cube.getBlockState(x, y - y0, z);
            if (y == top) {
                // Ice that came on the water since is no change to its depth.
                if (!wet(state) && !(state.getBlock() instanceof IceBlock)) return false;
            } else if (y > bed[cell] + uneven) {
                // Live coral grows on the bed after the far terrain is made.
                if (!wet(state) && !(state.getBlock() instanceof CoralBlock && y <= bed[cell] + uneven + CORAL)) return false;
            } else if (y == low && top - low < 255 && (state.isAir() || wet(state))) return false;
        }
        return true;
    }

    /** Water, but not what falls past: that stands on other water, or on none. */
    private static boolean wet(BlockState state) {
        var fluid = state.getFluidState();
        return fluid.getType().isSame(Fluids.WATER) && !(fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING));
    }
}
