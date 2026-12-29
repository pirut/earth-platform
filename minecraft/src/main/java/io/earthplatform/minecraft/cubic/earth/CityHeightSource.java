package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.GlobeProjection;
import java.nio.file.Path;

/**
 * How tall the distant skyline is in a streets-v4 world. <b>Real building heights plug in here</b>, in place of
 * {@link CityHorizon}'s noise. Called by far workers for each raised cell, so a source must answer from memory.
 */
@FunctionalInterface
interface CityHeightSource {
    /** Keeps the inferred skyline. */
    CityHeightSource INFERRED = (x, z, voxel, inferred) -> inferred;

    /**
     * The source of one streets-v4 generator.
     *
     * @param grid    turns blocks into places
     * @param world   the save's folder, for data the world keeps
     * @param online  whether missing data may be downloaded, never from {@link #lift} itself
     */
    static CityHeightSource streets(GlobeProjection grid, Path world, boolean online) { return INFERRED; }

    /**
     * Blocks from the ground to the roofs of the cell of side {@code voxel} centred on a block. Zero or less leaves the
     * cell as bare ground, with no roof.
     *
     * @param inferred the height worked out from built-up density, to return where nothing better is known
     */
    int lift(int x, int z, int voxel, int inferred);
}
