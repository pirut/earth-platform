package io.earthplatform.minecraft.cubic.zoom;

import io.earthplatform.minecraft.cubic.CubeKey;
import it.unimi.dsi.fastutil.longs.LongArrayList;

/**
 * Which cubes a zoom patch tile holds, as plain math. A tile is one cube column (16 by 16 blocks). It holds every cube
 * from the lowest to the highest ground or water top over its column, plus one cube of headroom for trees, raised to
 * take in edited cubes above that, and capped in height; extreme cliffs clamp around the crosshair instead of leaving
 * LOD holes. Nothing lowers the bottom: a deep mine or an untouched save never counts.
 */
public final class ZoomTiles {
    private ZoomTiles() {}

    /** Cubes of headroom above the highest top, for trees and what stands on the ground. */
    public static final int CANOPY = 1;

    /**
     * The cube Y range of a tile, {lowest, highest}, from the lowest and highest block Y of {@code max(surfaceY, waterY)}
     * over its column: the cube holding the lowest top to the one above the cube holding the highest.
     */
    public static int[] range(int lowestTop, int highestTop) {
        int low = Math.min(lowestTop, highestTop), high = Math.max(lowestTop, highestTop);
        return new int[] {low >> 4, (high >> 4) + CANOPY};
    }

    /** The range raised to take in an edited, non-air cube at {@code cubeY} above it; one below or inside leaves it as it was. */
    public static int[] raise(int[] range, int cubeY) {
        return cubeY > range[1] ? new int[] {range[0], cubeY} : range;
    }

    /** Whether a range is taller than {@code cap} cubes. */
    public static boolean tooTall(int[] range, int cap) { return range[1] - range[0] + 1 > cap; }

    /**
     * Clamps a tall range (e.g. a sheer cliff or tall build exceeding {@code cap} cubes) to a {@code cap}-cube window
     * centered around {@code centerCy} and kept within {@code [range[0], range[1]]}, so steep cliffs render real blocks
     * around the crosshair instead of punching far-voxel holes.
     */
    public static int[] clamp(int[] range, int centerCy, int cap) {
        int clampedCap = Math.max(1, cap);
        if (range[1] - range[0] + 1 <= clampedCap) return range;
        int minCy = range[0], maxCy = range[1];
        int low = centerCy - clampedCap / 2;
        int high = low + clampedCap - 1;
        if (low < minCy) {
            low = minCy;
            high = low + clampedCap - 1;
        } else if (high > maxCy) {
            high = maxCy;
            low = high - clampedCap + 1;
        }
        return new int[] {low, high};
    }

    /**
     * The tiles a patch of {@code radius} blocks round the block {@code x}, {@code z} holds, as {@link CubeKey#column}
     * keys, nearest first: every cube column whose middle lies within the radius, and always the one under the spot.
     * Ties go in a fixed order (by Z, then X), so the same aim always asks in the same order.
     */
    public static LongArrayList spiral(double x, double z, int radius) {
        int cx = (int) Math.floor(x) >> 4, cz = (int) Math.floor(z) >> 4, reach = (radius >> 4) + 1;
        LongArrayList keys = new LongArrayList();
        java.util.List<double[]> found = new java.util.ArrayList<>();
        for (int dz = -reach; dz <= reach; dz++) for (int dx = -reach; dx <= reach; dx++) {
            int tx = cx + dx, tz = cz + dz;
            double ox = (tx << 4) + 8 - x, oz = (tz << 4) + 8 - z, distance = ox * ox + oz * oz;
            if ((dx != 0 || dz != 0) && distance > (double) radius * radius) continue;
            found.add(new double[] {distance, tz, tx});
        }
        found.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : a[1] != b[1] ? Double.compare(a[1], b[1]) : Double.compare(a[2], b[2]));
        for (double[] tile : found) keys.add(CubeKey.column((int) tile[2], (int) tile[1]));
        return keys;
    }

    /** The cube column X of a {@link CubeKey#column} key. */
    public static int columnX(long column) { return CubeKey.columnX(column); }

    /** The cube column Z of a {@link CubeKey#column} key. */
    public static int columnZ(long column) { return CubeKey.columnZ(column); }
}
