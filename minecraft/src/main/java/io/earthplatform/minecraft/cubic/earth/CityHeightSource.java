package io.earthplatform.minecraft.cubic.earth;

import java.util.function.IntSupplier;

/**
 * How tall the distant skyline is in a streets-v4 world, in place of {@link CityHorizon}'s noise. Called by far workers
 * for each raised cell, so a source answers from memory: what it needs from disk or the network it gets in {@link #column}.
 */
@FunctionalInterface
interface CityHeightSource {
    /** Keeps the inferred skyline. */
    CityHeightSource INFERRED = (x, z, voxel, inferred) -> inferred;

    /**
     * Blocks from the ground to the roofs of the cell of side {@code voxel} centred on a block. Zero or less leaves the
     * cell as bare ground, with no roof.
     *
     * @param inferred the height worked out from built-up density, to return where nothing better is known
     */
    int lift(int x, int z, int voxel, int inferred);

    /** {@link #lift}, where working out the inferred height is left until it is wanted. */
    default int lift(int x, int z, int voxel, IntSupplier inferred) { return lift(x, z, voxel, inferred.getAsInt()); }

    /** Whether a tower stands anywhere in the cell {@link #lift} was last asked about, also where it takes up little of it. */
    default boolean tower() { return false; }

    /** Whether buildings are known to stand at a block, so a built-up cell with few such neighbours is raised as well. */
    default boolean stands(int x, int z) { return false; }

    /**
     * The source for one far column, asked for once, at the first built-up land in it. The whole column is made from what
     * this returns, so it never mixes measured and inferred heights because some came in halfway.
     *
     * @param real true for a finished column, which may wait a moment for data on disk and says when it had to do
     *             without ({@link #provisional}). False for a quick stand-in, which takes what is in memory
     */
    default CityHeightSource column(int level, int cx, int cz, boolean real) { return this; }

    /** Whether this stands in for data that is still to come. */
    default boolean provisional() { return false; }

    /** Whether {@link #column} would find all its data now. Never waits; asks for what is missing. */
    default boolean ready(int level, int cx, int cz) { return true; }

    /** Names what this draws in {@link CityEarthGenerator#farFingerprint}. */
    default String stamp() { return "v1"; }
}
