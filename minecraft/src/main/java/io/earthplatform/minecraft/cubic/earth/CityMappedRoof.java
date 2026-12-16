package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;

/** A matched roof occupies the upper metres of its own part, in the footprint's local axes. */
record CityMappedRoof(Shape shape, int rise, double ax, double az, double cx, double cz,
                      double halfU, double halfV) {
    enum Shape { DOME, PYRAMIDAL, MANSARD, ROUND, GABLED, HIPPED }

    static CityMappedRoof prepare(Building f, int height, double scale, boolean lowRise) {
        var d = f.details();
        if (d == null || f.parent() != null || d.hasParts() || !f.shape().complete() || f.shape().pyramid()
                || f.rings().size() != 1 || d.roofHeight() <= 0) return null;
        Shape shape = switch (d.roofShape()) {
            case "dome" -> Shape.DOME;
            case "pyramidal" -> Shape.PYRAMIDAL;
            case "mansard" -> Shape.MANSARD;
            case "round" -> Shape.ROUND;
            // CityLowRise already fits these pitches around floors, stair treads and party walls.
            case "gabled" -> lowRise ? null : Shape.GABLED;
            case "hipped" -> lowRise ? null : Shape.HIPPED;
            default -> null;
        };
        if (shape == null) return null;
        boolean pitched = shape == Shape.GABLED || shape == Shape.HIPPED;
        double[] ring = f.rings().getFirst();
        int n = ring.length;
        if (n >= 4 && ring[0] == ring[n-2] && ring[1] == ring[n-1]) n -= 2;
        boolean pitchedOrDome = pitched || shape == Shape.DOME;
        if (n < 8 || pitchedOrDome && !convex(ring, n)) return null;

        // Equal longest walls can face different directions. Choose a roof axis independently
        // of the first vertex, winding and the facade chosen for the entrance.
        double ax = 0, az = 0, longest = 0;
        for (int i = 0, j = n - 2; i < n; j = i, i += 2) {
            double dx = ring[i] - ring[j], dz = ring[i+1] - ring[j+1];
            if (dx < 0 || dx == 0 && dz < 0) { dx = -dx; dz = -dz; }
            double length = Math.hypot(dx, dz);
            if (length > longest || pitchedOrDome && length == longest && (dx > ax || dx == ax && dz > az)) {
                longest = length;
                ax = dx;
                az = dz;
            }
        }
        if (longest == 0) return null;
        ax /= longest;
        az /= longest;
        double lo = Double.POSITIVE_INFINITY, hi = -lo, from = lo, to = hi;
        for (int i = 0; i < n; i += 2) {
            double u = ax*ring[i] + az*ring[i+1], v = ax*ring[i+1] - az*ring[i];
            lo = Math.min(lo,u); hi = Math.max(hi,u);
            from = Math.min(from,v); to = Math.max(to,v);
        }
        double mid = (lo + hi)/2, across = (from + to)/2;
        double halfU = (hi - lo)/2, halfV = (to - from)/2;
        int rise = d.roofHeight();
        double shortSide = 2 * Math.min(halfU, halfV);
        // A raised part may be entirely roof. Leave a usable storey on a ground-level lot.
        // Full stone pyramids must pass CityPyramid's own geometry and terrain checks.
        // Allow one metre for independent rounding of pitch height and footprint width.
        double maxRise = shape == Shape.PYRAMIDAL ? 2 * shortSide * scale : shortSide * scale + (pitched ? 1 : 0);
        if (rise > height || f.base() == 0 && height - rise < 3
                || shortSide < 4 || f.height() > 100 && shortSide <= 5
                || !Double.isFinite(scale) || shortSide * scale < 3
                || rise > maxRise) return null;

        double cx = ax * mid - az * across, cz = az * mid + ax * across;
        // A compact convex drum can have clipped corners outside the ellipse. Keep the
        // tighter radial bound on elongated drums. Measure area around the local centre.
        boolean clippedDrum = n >= 12 && Math.max(halfU, halfV) <= shortSide;
        double area = 0;
        boolean rectangle = true, drum = shape == Shape.DOME;
        for (int i = 0, j = n - 2; i < n; j = i, i += 2) {
            double x = ring[i] - cx, z = ring[i+1] - cz;
            area += (ring[j] - cx) * z - (ring[j+1] - cz) * x;
            double u = Math.abs(ax*x + az*z) / halfU, v = Math.abs(ax*z - az*x) / halfV;
            if (Math.max(u,v) < .88) rectangle = false;
            if (drum && (u*u + v*v < .72 || !clippedDrum && u*u + v*v > 1.35)) drum = false;
        }
        double fill = Math.abs(area) / (8 * halfU * halfV);
        if (!(rectangle && fill >= .93 || drum && fill >= .70)) return null;
        return new CityMappedRoof(shape, rise, ax, az, cx, cz, halfU, halfV);
    }

    // Even a narrow notch can pass the fill and radius checks. Require consistent turns
    // in either winding. Collinear vertices along a wall are harmless.
    private static boolean convex(double[] ring, int n) {
        double winding = 0;
        for (int i = 0, j = n - 2; i < n; j = i, i += 2) {
            int k = (i + 2) % n;
            double dx = ring[i] - ring[j], dz = ring[i+1] - ring[j+1];
            if (dx == 0 && dz == 0) return false;
            double turn = dx * (ring[k+1] - ring[i+1]) - dz * (ring[k] - ring[i]);
            if (Math.abs(turn) <= 1e-8) continue;
            if (winding * turn < 0) return false;
            winding = turn;
        }
        return winding != 0;
    }

    int roof(int top, double x, double z, int voxel) {
        x -= cx;
        z -= cz;
        // Keep the apex in the cell containing the centre, even on a coarse lattice.
        if (Math.abs(x) <= voxel * .5 && Math.abs(z) <= voxel * .5) return top;
        double du = Math.abs(ax*x + az*z), dv = Math.abs(ax*z - az*x);
        double u = du / (halfU - .5), v = dv / (halfV - .5);
        double inset = Math.max(0, 1 - Math.max(u, v));
        double fraction = switch (shape) {
            case GABLED, HIPPED -> {
                // Equal slopes meet along the long axis. Only hips slope in from the ends.
                double half = Math.min(halfU, halfV);
                double run = shape == Shape.HIPPED ? Math.min(halfU - du, halfV - dv)
                        : half - (halfU >= halfV ? dv : du);
                yield Math.clamp((run - .5) / (half - 1), 0, 1);
            }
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
