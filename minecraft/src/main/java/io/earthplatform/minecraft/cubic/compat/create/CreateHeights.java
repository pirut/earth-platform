package io.earthplatform.minecraft.cubic.compat.create;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;

/**
 * What Create's height calls pass through after {@link CreateHeightMixins} rewrites them. Each takes
 * the level and the answer the original call gave. A cubic level answers with the cubes' range,
 * Y -16384 to 16383; everything else, including Create's own wrapper levels and chunks, keeps the
 * original answer. The level itself keeps reporting its 16-block carrier, which chunk sections,
 * heightmaps, light and saves are sized to.
 */
public final class CreateHeights {
    private CreateHeights() {}

    /** True only for a real level with cubes: {@link CubicLevel} is mixed into {@code Level} alone. */
    static boolean cubic(LevelHeightAccessor level) {
        return level instanceof CubicLevel cubic && cubic.earthplatform$cubes() != null;
    }

    public static int minBuildHeight(LevelHeightAccessor level, int original) {
        return cubic(level) ? CubeWorld.MIN_Y : original;
    }

    public static int maxBuildHeight(LevelHeightAccessor level, int original) {
        return cubic(level) ? CubeWorld.MAX_Y + 1 : original;
    }

    public static int height(LevelHeightAccessor level, int original) {
        return cubic(level) ? CubeWorld.MAX_Y + 1 - CubeWorld.MIN_Y : original;
    }

    public static boolean isOutsideBuildHeight(LevelHeightAccessor level, int y, boolean original) {
        return cubic(level) ? !CubeWorld.inRange(y) : original;
    }

    public static boolean isOutsideBuildHeight(LevelHeightAccessor level, BlockPos pos, boolean original) {
        return cubic(level) ? !CubeWorld.inRange(pos.getY()) : original;
    }

    /**
     * The chorus potato's lowest teleport Y. Create clamps it to 0..height-1, which in a cubic level is
     * the carrier's 16 blocks, so cubic levels get the cubes' range instead.
     */
    public static double teleportMin(LevelHeightAccessor level, double original) {
        return cubic(level) ? CubeWorld.MIN_Y : original;
    }

    /** The chorus potato's highest teleport Y; see {@link #teleportMin}. */
    public static double teleportMax(LevelHeightAccessor level, double original) {
        return cubic(level) ? CubeWorld.MAX_Y : original;
    }
}
