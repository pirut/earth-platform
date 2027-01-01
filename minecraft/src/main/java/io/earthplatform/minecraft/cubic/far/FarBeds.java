package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CoralBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;

/**
 * How deep a far column's water is once its saved cubes are folded in. {@link FarColumn#depths} are the generator's, and
 * stayed those of a pool since filled in, drained or dug. Measured anew at up to four by four places in each voxel column,
 * from the highest water there down to the first solid block under it: as saved where a cube was, as generated elsewhere.
 * Made before the first cube, while the column is the generator's; then told of each cube, the highest first.
 */
final class FarBeds {
    private static final int NONE = Integer.MIN_VALUE, CORAL = 4;
    private final FarColumn column;
    private final int level, minX, minZ, step, across;
    /** The highest block of water in each voxel column and the ground under it, as generated. On dry land both are a voxel under its top, as the ground is uneven within one; NONE for water whose generator does not say how deep it is. */
    private final int[] water = new int[256], ground = new int[256];
    /** For each place: the highest solid block in the water's top, as a hull or a dock, or NONE; the water's highest block, or NONE; its depth, or NONE until the ground is met; and the height down to which it is read. */
    private final int[] afloat, surface, depth, read;

    private FarBeds(int level, int columnX, int columnZ, FarColumn column) {
        this.column = column;
        this.level = level;
        minX = columnX << level;
        minZ = columnZ << level;
        step = Math.max(1, (1 << level) >> 2);
        across = Math.min(4, 1 << level);
        afloat = new int[256 * across * across];
        surface = new int[afloat.length];
        depth = new int[surface.length];
        read = new int[surface.length];
        Arrays.fill(afloat, NONE);
        Arrays.fill(surface, NONE);
        Arrays.fill(depth, NONE);
        Arrays.fill(read, Integer.MAX_VALUE);
        int voxel = 1 << level, base = column.bottom * 16 * voxel;
        for (int cell = 0; cell < 256; cell++) {
            int deep = generated(cell);
            water[cell] = NONE;
            if (deep == 0 && top(cell, true) > top(cell, false)) continue;
            float top = base + (top(cell, deep > 0) + 1) * voxel - Short.toUnsignedInt(column.drops[cell]) / (float) Far.DROP_UNIT;
            water[cell] = deep > 0 ? Math.round(top - Far.WATER_SURFACE) - poured(cell) : Math.round(top) - 1 - voxel;
            ground[cell] = water[cell] - (deep == 0 || deep == 255 ? deep : deep - poured(cell));
        }
    }

    @Nullable static FarBeds of(int level, int columnX, int columnZ, FarColumn column) {
        return level == Far.FINEST_LEVEL ? null : new FarBeds(level, columnX, columnZ, column);
    }

    private int generated(int cell) { return column.depths == null ? 0 : column.depths[cell] & 0xFF; }

    private int poured(int cell) { return column.poured == null ? 0 : column.poured[cell]; }

    /** The highest row of water, or else of ground, in a voxel column; or -1. */
    private int top(int cell, boolean wet) {
        for (int i = column.sections.size() - 1; i >= 0; i--) {
            LevelChunkSection section = column.sections.get(i);
            if (section == null || section.hasOnlyAir()) continue;
            for (int y = 15; y >= 0; y--) {
                BlockState state = section.getBlockState(cell & 15, y, cell >> 4);
                boolean water = state.getBlock() == Blocks.WATER;
                if (wet ? water : !water && !state.isAir() && !(state.getBlock() instanceof LeavesBlock)) return i * 16 + y;
            }
        }
        return -1;
    }

    /** A saved cube, as it is folded in. */
    void cube(int cubeX, int cubeY, int cubeZ, LevelChunkSection cube) {
        int x0 = (cubeX - minX) * 16, z0 = (cubeZ - minZ) * 16, y0 = cubeY * 16;
        for (int z = step >> 1; z < 16; z += step) for (int x = step >> 1; x < 16; x += step) {
            int cell = (z0 + z >> level) << 4 | x0 + x >> level, at = (z0 + z) / step * 16 * across + (x0 + x) / step;
            if (water[cell] == NONE) continue;
            asGenerated(at, cell, y0 + 16);
            read[at] = y0;
            for (int y = y0 + 15; y >= y0 && depth[at] == NONE; y--) {
                BlockState state = cube.getBlockState(x, y - y0, z);
                var fluid = state.getFluidState();
                // What falls past stands on other water, or on none.
                if (state.isAir() || FarServer.smallPlant(state) || fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING)) continue;
                boolean dry = water[cell] == ground[cell], ice = state.getBlock() instanceof IceBlock;
                if (surface[at] != NONE) {
                    // Live coral grows on the bed after the far terrain is made, and the bed is not raised by it.
                    if (!fluid.getType().isSame(Fluids.WATER)) depth[at] = surface[at] - (state.getBlock() instanceof CoralBlock && y > ground[cell] && y <= ground[cell] + CORAL ? ground[cell] : y);
                    else if (surface[at] - y >= 255) depth[at] = 255;
                } else if (fluid.getType().isSame(Fluids.WATER) || ice && !dry) surface[at] = Math.max(y, afloat[at]);
                // An iced lake has no depth from the generator either.
                else if (y <= ground[cell] || ice) depth[at] = 0;
                // A dock, a hull or a bridge: passed by, with the water under it as deep as beside it.
                else if (y <= water[cell]) afloat[at] = Math.max(y, afloat[at]);
            }
        }
    }

    /** Reads a place on down to a height through what no saved cube covers. */
    private void asGenerated(int at, int cell, int low) {
        int high = read[at] - 1, bed = Math.min(ground[cell], high);
        if (depth[at] != NONE || high < low) return;
        if (surface[at] == NONE && water[cell] >= low) {
            if (Math.min(water[cell], high) <= bed) depth[at] = 0;
            surface[at] = Math.max(afloat[at], Math.min(water[cell], high));
        }
        if (depth[at] == NONE && surface[at] != NONE && bed >= low) depth[at] = surface[at] - bed;
    }

    /**
     * Sets the depths that are no longer the generator's. By a block, or by less than a quarter of a voxel, they still are:
     * its ground is uneven within a voxel by as much, and every edited cube stood out in its sea.
     */
    void finish() {
        int moved = Math.max(2, 1 << level >> 2);
        int[] deep = new int[across * across];
        for (int cell = 0; cell < 256; cell++) {
            if (water[cell] == NONE) continue;
            int wet = 0, sum = 0, was = generated(cell);
            for (int j = 0; j < across; j++) for (int i = 0; i < across; i++) {
                int at = ((cell >> 4) * across + j) * 16 * across + (cell & 15) * across + i;
                asGenerated(at, cell, NONE);
                if (depth[at] > 0) deep[wet++] = Math.min(255, depth[at]);
            }
            Arrays.sort(deep, 0, wet);
            // One deep shaft does not darken the water round it by more than what looks deepest.
            for (int i = 0; i < wet; i++) sum += Math.min(deep[i], Math.max(FarColumn.DEEPEST, deep[wet / 2]));
            int now = wet == 0 ? 0 : Math.min(255, Math.round(sum / (float) wet) + poured(cell));
            if (was == 0 ? now == 0 || top(cell, true) < 0 : now != 0 && Math.abs(now - was) < moved) continue;
            if (column.depths == null) column.depths = new byte[256];
            column.depths[cell] = (byte) now;
        }
    }
}
