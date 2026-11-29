package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared helpers for Create schematic height and rail placement in the cubic Earth level.
 *
 * <p>Create loads schematics into a {@code SchematicLevel} (extending Catnip's {@code WrappedLevel}),
 * which inherits its build height from the carrier dimension (Y 0..15 without Sable, Y -64..319 with
 * Sable). Any schematic block entity or block update outside that carrier range is dropped or rejected
 * by {@code SchematicLevel.getBlockEntity} via {@code isOutsideBuildHeight}. In addition, Create's
 * {@code BlockHelper.placeRailWithoutUpdate} indexes directly into the carrier {@code LevelChunk}'s
 * section array, throwing {@code ArrayIndexOutOfBoundsException} above the carrier ceiling.
 */
public final class CreateSchematicCompat {
    public static final int CUBIC_MIN_Y = CubeWorld.MIN_Y;
    public static final int CUBIC_HEIGHT = CubeWorld.MAX_Y - CubeWorld.MIN_Y + 1;
    public static final int CUBIC_MAX_Y_EXCLUSIVE = CubeWorld.MAX_Y + 1;

    /** Flags used by Create's {@code BlockHelper.placeRailWithoutUpdate}: UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE | UPDATE_MOVE_BY_PISTON. */
    static final int RAIL_PLACE_FLAGS = 82;
    static final int RAIL_UPDATE_DEPTH = 512;

    private CreateSchematicCompat() {}

    /** True once {@code WrappedLevel}'s delegate {@code level} is initialized and backed by cubes. */
    public static boolean isCubicWrapped(@Nullable Level wrapped) {
        return wrapped != null && CubicLevel.of(wrapped) != null;
    }

    public static int minBuildHeight(boolean cubic, int fallback) {
        return cubic ? CUBIC_MIN_Y : fallback;
    }

    public static int height(boolean cubic, int fallback) {
        return cubic ? CUBIC_HEIGHT : fallback;
    }

    public static int maxBuildHeight(boolean cubic, int fallbackMinY, int fallbackHeight) {
        return minBuildHeight(cubic, fallbackMinY) + height(cubic, fallbackHeight);
    }

    public static boolean isOutsideBuildHeight(boolean cubic, int y, int fallbackMinY, int fallbackHeight) {
        int minY = minBuildHeight(cubic, fallbackMinY);
        int maxY = maxBuildHeight(cubic, fallbackMinY, fallbackHeight);
        return y < minY || y >= maxY;
    }

    /**
     * Routes Create's {@code BlockHelper.placeRailWithoutUpdate} through the cubic store when the
     * target column is backed by cubes (leaving non-cubic levels and Sable ship plots to Create's
     * vanilla chunk-section path).
     *
     * @return {@code true} if handled in cubes and the caller should cancel Create's chunk-section write
     */
    public static boolean placeRailInCubes(Level world, BlockState state, BlockPos target) {
        CubeWorld cubes = CubicLevel.at(world, target.getX(), target.getZ());
        if (cubes == null) return false;
        if (!CubeWorld.inRange(target.getY()) || !cubes.isLoaded(target)) return true;
        BlockPos pos = target.immutable();
        // Skip BaseRailBlock.onPlace (place = false) so curved/sloped rails keep their schematic shape,
        // matching Create's direct chunk-section pre-write before Level.setBlock(..., 82).
        BlockState old = cubes.setBlockState(pos, state, true, false);
        if (old != null) {
            cubes.markAndNotify(pos, old, state, RAIL_PLACE_FLAGS, RAIL_UPDATE_DEPTH);
        }
        world.neighborChanged(pos, world.getBlockState(pos.below()).getBlock(), pos.below());
        return true;
    }
}
