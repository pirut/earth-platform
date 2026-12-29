package io.earthplatform.minecraft.cubic.earth;

/**
 * Why a city block is being read. A voxel of 1 doesn't say: zoomed views and far level 0 sample single blocks too,
 * and must not pay for (or show) what only a player standing there can see.
 */
enum CitySampling {
    /** A cube players can walk into. The only purpose that furnishes interiors. */
    NEAR,
    /** A distant cube seen through a zoom. */
    ZOOM,
    /** A far column at any level, 0 included. */
    FAR
}
