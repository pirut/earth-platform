package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Moving Elevators in a cubic level: an elevator spans one block column, which a normal world loads as one
 * chunk, so every floor's blocks are there to read and write. In a cubic level a floor far up or down is in
 * cubes that are not loaded, reads there answer air and writes are dropped. The mixins load a floor's cubes
 * when the elevator is about to use it, as touching an unloaded chunk loads it in a normal world.
 */
public final class MovingElevatorsCompat {
    private MovingElevatorsCompat() {}

    /**
     * Loads the cubes of a box of blocks, {@code size} blocks from {@code start}, on the server thread of a
     * cubic level; does nothing elsewhere. A cage is at most a few cubes, so this waits for at most a few.
     */
    public static void load(Level level, BlockPos start, int sizeX, int sizeY, int sizeZ) {
        if (!(CubicLevel.at(level, start.getX(), start.getZ()) instanceof ServerCubeWorld cubes) || !cubes.isOwnerThread()) return;
        for (int cx = start.getX() >> 4; cx <= (start.getX() + Math.max(sizeX, 1) - 1) >> 4; cx++)
            for (int cy = start.getY() >> 4; cy <= (start.getY() + Math.max(sizeY, 1) - 1) >> 4; cy++)
                for (int cz = start.getZ() >> 4; cz <= (start.getZ() + Math.max(sizeZ, 1) - 1) >> 4; cz++)
                    if (cubes.cubeAtBlock(cx << 4, cy << 4, cz << 4) == null) cubes.loadNow(cx, cy, cz);
    }
}
