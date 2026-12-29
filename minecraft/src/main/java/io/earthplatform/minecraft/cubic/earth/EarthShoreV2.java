package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;

/**
 * Ground materials of worlds pinned to {@code earth.shore=v2}, which start from v1's. <b>Beach materials plug in here.</b>
 * This covers surface materials only. Ground heights, water depth and where the coast runs stay in {@link EarthGenerator}.
 */
final class EarthShoreV2 {
    private EarthShoreV2() {}

    /**
     * The surface of one column, near and at every far level and preview.
     *
     * @param y      the ground's top block, under water where there is some
     * @param water  the water's top block, or {@link EarthGenerator#DRY}
     * @param slope  summed block steps to the neighbours two blocks each way
     * @param voxel  blocks across the column sampled
     * @param v1     what shore v1 puts here, to return where v2 has no other rule
     */
    static Surface surface(EarthGenerator earth, int x, int z, int y, int water, int slope, int voxel, Surface v1) { return v1; }
}
