package io.earthplatform.minecraft.cubic.earth;

final class SphinxModel {
    static LandmarkModel whole() { return new LandmarkModel.Builder(-1, 1, 0, 1, -1, 1).build(); }
    static boolean belongs(double x, double z) { return false; }
}
