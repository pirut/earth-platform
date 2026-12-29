package io.earthplatform.minecraft.cubic.earth;

/**
 * How tall the distant skyline is in a streets-v4 world. <b>Real building heights plug in here</b>, in place of
 * {@link CityHorizon}'s noise. Called by far workers for each raised cell, so a source must answer from memory.
 */
interface CityHeightSource {
    /** Keeps the inferred skyline. */
    CityHeightSource INFERRED = (x, z, voxel, inferred) -> inferred;

    /** The source for new streets-v4 generators. */
    static CityHeightSource streets() { return INFERRED; }

    /**
     * Blocks from the ground to the roofs of the cell of side {@code voxel} centred on a block.
     *
     * @param inferred the height worked out from built-up density, to return where nothing better is known
     */
    int lift(int x, int z, int voxel, int inferred);
}
