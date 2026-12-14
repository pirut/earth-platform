package io.earthplatform.minecraft.cubic.play.client;

import java.util.LinkedHashSet;

/** Sample the viewport for tile demand, leaving exact per-fragment projection to the GPU. */
final class OrbitCoverage {
    private OrbitCoverage() {}

    static LinkedHashSet<Long> visible(int width, int height, double radius, double lat, double lon, int level) {
        var keys = new LinkedHashSet<Long>();
        double sin = Math.sin(Math.toRadians(lat)), cos = Math.cos(Math.toRadians(lat));
        // Include all four edges and the exact centre. Near the limb, missed slivers
        // sample the global image instead of a neighbour or uninitialised texels.
        int nx = (width + 63) / 64, ny = (height + 63) / 64;
        int n = 1 << level;
        for (int j = -ny; j <= ny; j++) {
            double y = j * (height - 1.0) / (2 * ny * radius);
            for (int i = -nx; i <= nx; i++) {
                double x = i * (width - 1.0) / (2 * nx * radius);
                double front2 = 1 - x*x - y*y;
                if (front2 <= 0) continue;
                double front = Math.sqrt(front2);
                double s = front*sin + y*cos;
                if (Math.abs(s) >= 0.9961946980917455) continue;
                double u = lon / 360 + .5 + Math.atan2(x, front*cos - y*sin) / (2*Math.PI);
                double v = .5 - Math.log((1+s)/(1-s)) / (4*Math.PI);
                keys.add(GlobeImagery.key(level, Math.floorMod((int) Math.floor(u*n), n), (int) (v*n)));
            }
        }
        return keys;
    }
}
