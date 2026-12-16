package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;

/** A matched roof occupies the upper metres of its own part, in the footprint's local axes. */
record CityMappedRoof(Shape shape, int rise, double ax, double az, double cx, double cz,
                      double halfU, double halfV) {
    enum Shape { DOME, PYRAMIDAL, MANSARD, ROUND }

    static CityMappedRoof prepare(Building f, int height, double scale, double ax, double az,
                                  double mid, double across, double halfU, double halfV) {
        var d = f.details();
        if (d == null || f.parent() != null || d.hasParts() || !f.shape().complete() || f.shape().pyramid()
                || f.rings().size() != 1 || d.roofHeight() <= 0) return null;
        Shape shape = switch (d.roofShape()) {
            case "dome" -> Shape.DOME;
            case "pyramidal" -> Shape.PYRAMIDAL;
            case "mansard" -> Shape.MANSARD;
            case "round" -> Shape.ROUND;
            default -> null;
        };
        if (shape == null) return null;
        int rise = d.roofHeight();
        double shortSide = 2 * Math.min(halfU, halfV);
        // A raised part may be entirely roof. Leave a usable storey on a ground-level lot.
        // Full stone pyramids must pass CityPyramid's own geometry and terrain checks.
        if (rise > height || f.base() == 0 && height - rise < 3
                || shortSide < 4 || f.height() > 100 && shortSide <= 5
                || !Double.isFinite(scale) || shortSide * scale < 3
                || rise > shortSide * scale * (shape == Shape.PYRAMIDAL ? 2 : 1)) return null;

        double cx = ax * mid - az * across, cz = az * mid + ax * across;
        double[] ring = f.rings().getFirst();
        // Reject cut-ins even when a thin notch takes little area. A dome may also sit on
        // a round drum. Measure area around the local centre to avoid cancellation.
        double area = 0;
        boolean rectangle = true, drum = shape == Shape.DOME;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            double x = ring[i] - cx, z = ring[i+1] - cz;
            area += (ring[j] - cx) * z - (ring[j+1] - cz) * x;
            double u = Math.abs(ax*x + az*z) / halfU, v = Math.abs(ax*z - az*x) / halfV;
            if (Math.max(u,v) < .88) rectangle = false;
            if (drum && (u*u + v*v < .72 || u*u + v*v > 1.35)) drum = false;
        }
        double fill = Math.abs(area) / (8 * halfU * halfV);
        if (!(rectangle && fill >= .93 || drum && fill >= .70)) return null;
        return new CityMappedRoof(shape, rise, ax, az, cx, cz, halfU, halfV);
    }

    int roof(int top, double x, double z, int voxel) {
        x -= cx;
        z -= cz;
        // Keep the apex in the cell containing the centre, even on a coarse lattice.
        if (Math.abs(x) <= voxel * .5 && Math.abs(z) <= voxel * .5) return top;
        double u = Math.abs(ax*x + az*z) / (halfU - .5);
        double v = Math.abs(ax*z - az*x) / (halfV - .5);
        double inset = Math.max(0, 1 - Math.max(u, v));
        double fraction = switch (shape) {
            case PYRAMIDAL -> inset;
            case DOME -> Math.sqrt(Math.max(0, 1 - u*u - v*v));
            case ROUND -> {
                double side = halfU >= halfV ? v : u;
                yield Math.sqrt(Math.max(0, 1 - side*side));
            }
            // Steep lower pitches meet the shallow deck a quarter of the way in.
            case MANSARD -> inset < .25 ? 3 * inset : (2 + inset) / 3;
        };
        return top - rise + (int)Math.round(rise * fraction);
    }
}
