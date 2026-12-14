package io.earthplatform.minecraft.cubic.play.client;

/** The globe's path for a trip: great-circle steps and how far out to pull back. */
final class FlightPath {
    private FlightPath() {}

    /** How far the globe pulls back: far enough to see both ends of the trip, and always a good way out. */
    static double farZoom(double fromLat, double fromLon, double toLat, double toLon, double nearZoom) {
        double angle = angle(fromLat, fromLon, toLat, toLon);
        double fit = Math.log(1.74 / Math.max(angle, 1e-6)) / Math.log(2);
        return clamp(fit, 0.15, nearZoom - 4);
    }

    /** The angle between two points as seen from the Earth's centre, in radians. */
    static double angle(double lat1, double lon1, double lat2, double lon2) {
        double[] a = unit(lat1, lon1), b = unit(lat2, lon2);
        return Math.acos(clamp(a[0] * b[0] + a[1] * b[1] + a[2] * b[2], -1, 1));
    }

    private static double[] unit(double lat, double lon) {
        double phi = Math.toRadians(lat), lambda = Math.toRadians(lon);
        return new double[]{Math.cos(phi) * Math.cos(lambda), Math.cos(phi) * Math.sin(lambda), Math.sin(phi)};
    }

    /** The point a fraction {@code t} of the way along the great circle between two points. */
    static double[] along(double lat1, double lon1, double lat2, double lon2, double t) {
        if (t <= 0) return new double[]{lat1, lon1};
        if (t >= 1) return new double[]{lat2, lon2};
        double[] a = unit(lat1, lon1), b = unit(lat2, lon2);
        double dot = clamp(a[0]*b[0] + a[1]*b[1] + a[2]*b[2], -1, 1);
        // Resolve the destination in the tangent plane. Opposite points have
        // infinitely many paths. Choose local east without moving either pin.
        double dx = b[0]-dot*a[0], dy = b[1]-dot*a[1], dz = b[2]-dot*a[2];
        double norm = Math.sqrt(dx*dx + dy*dy + dz*dz);
        double angle = Math.atan2(norm, dot);
        if (norm < 1e-12) {
            dx = -Math.sin(Math.toRadians(lon1));
            dy = Math.cos(Math.toRadians(lon1));
            dz = 0;
            norm = 1;
        }
        double wa = Math.cos(t*angle), wb = Math.sin(t*angle)/norm;
        double x = wa*a[0] + wb*dx, y = wa*a[1] + wb*dy, z = wa*a[2] + wb*dz;
        return new double[]{Math.toDegrees(Math.atan2(z, Math.sqrt(x * x + y * y))), Math.toDegrees(Math.atan2(y, x))};
    }

    static double smooth(double t) {
        t = clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
}
