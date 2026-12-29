package io.earthplatform.minecraft.cubic.earth;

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

    /** Whether buildings are known to stand at a block, so a built-up cell with few such neighbours is raised as well. */
    default boolean stands(int x, int z) { return false; }

    /**
     * The source for one far column that holds built-up land, before any of it is made.
     *
     * @param wait true for a column that will be kept: it must come out the same every time, so a source without its
     *             data throws {@link io.earthplatform.geography.MissingTerrainException} and the column is tried again
     *             later. False for a quick stand-in, which takes what is in memory
     */
    default CityHeightSource column(int level, int cx, int cz, boolean wait) { return this; }

    /** Whether {@link #column} has anything to say, which costs a look at the column's land cover first. */
    default boolean loads() { return false; }

    /** Names what this draws in {@link CityEarthGenerator#farFingerprint}. */
    default String stamp() { return "v1"; }
}
