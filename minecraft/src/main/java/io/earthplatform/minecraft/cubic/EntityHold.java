package io.earthplatform.minecraft.cubic;

/**
 * Which entities a cubic level holds still for a tick (see {@code CubicEntityHoldMixin}): one whose own cube or
 * the cube under it is not loaded, as vanilla holds entities at the edge of the loaded chunks. Unloaded cubes read
 * as void air, and the entity would fall through them.
 *
 * <p>Columns another mod keeps in its own real chunks (Sable's ship plots, see {@link CubicLevel#earthplatform$keepInChunks})
 * have no cubes at all, so they are never held: their entities live in loaded chunks and tick as in any other level.
 * Held there, the moving parts of a Create Aeronautics ship (a bearing's control surface, a propeller) never ran
 * their first server tick, which is where Sable registers their sails for lift and drag, so a plane's flaps did
 * nothing once they moved.
 */
public final class EntityHold {
    private EntityHold() {}

    /** Whether an entity at this block of this level waits for its cubes to load. */
    public static boolean waits(CubicLevel level, int x, int y, int z) {
        CubeWorld cubes = level.earthplatform$cubes();
        if (cubes == null || level.earthplatform$keptInChunks(x >> 4, z >> 4) || !CubeWorld.inRange(y)) return false;
        return cubes.cubeAtBlock(x, y, z) == null || cubes.cubeAtBlock(x, y - 1, z) == null;
    }
}
