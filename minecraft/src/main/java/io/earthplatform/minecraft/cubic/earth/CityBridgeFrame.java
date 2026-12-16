package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import java.awt.geom.Path2D;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** One mapped tower across a bridge. The source outline owns every member, including both feet. */
final class CityBridgeFrame {
    private static final double EPS = 1e-7; // projection roundoff at world coordinates
    private final double cx, cz, ax, az, opening;
    private final Path2D.Double outline, feet;

    // CitySource only attaches details for a unique interior match.
    static CityBridgeFrame prepare(Building f, double scale) {
        var d = f.details();
        if (d == null || d.id().isBlank() || !d.kind().equals("bridge_structure")
                || !d.subtype().equals("transportation") || !f.shape().complete()
                || f.height() < 48 || f.height() > 200 || d.height() != f.height()
                || f.base() != 0 || f.parent() != null || !d.parentId().isBlank() || d.hasParts()
                || d.floors() != 0 || !f.colour().isBlank() || !d.facadeColor().isBlank()
                || !d.facadeMaterial().isBlank() || !d.roofShape().isBlank() || !d.roofColor().isBlank()
                || !d.roofMaterial().isBlank() || d.roofHeight() != 0 || f.shape().shopfront()
                || f.architecture() != null || f.shape().landmarkRoof() != null || f.shape().pyramid()
                || f.rings().size() != 1 || !(scale > 0 && Double.isFinite(scale))) return null;
        return fit(f.rings().getFirst(), f.height(), scale);
    }

    private static CityBridgeFrame fit(double[] ring, int height, double scale) {
        if (ring.length != 8 && !(ring.length == 10 && ring[0] == ring[8] && ring[1] == ring[9])) return null;
        // Start at the same corner and follow its long edge in either winding.
        int first = 0;
        for (int i = 0; i < 8; i += 2) {
            if (!Double.isFinite(ring[i]) || !Double.isFinite(ring[i+1])) return null;
            if (ring[i] < ring[first] || ring[i] == ring[first] && ring[i+1] < ring[first+1]) first = i;
        }
        int next = (first + 2) % 8, prev = (first + 6) % 8;
        int stride = Math.hypot(ring[next]-ring[first], ring[next+1]-ring[first+1])
                > Math.hypot(ring[prev]-ring[first], ring[prev+1]-ring[first+1]) ? 2 : 6;
        double[] x = new double[4], z = new double[4];
        for (int i = 0; i < 4; i++) {
            int j = (first + stride*i) % 8;
            x[i] = ring[j];
            z[i] = ring[j+1];
        }
        if (!rectangular(x, z, scale)) return null;
        // The two long edges run in opposite directions. Align them before averaging.
        double dx = (x[1]-x[0] + (x[2]-x[3]))*.5, dz = (z[1]-z[0] + (z[2]-z[3]))*.5;
        double length = Math.hypot(dx, dz);
        if (dx < 0 || dx == 0 && dz < 0) { dx = -dx; dz = -dz; }
        double ax = dx/length, az = dz/length;
        double cx = (x[0]+x[1]+x[2]+x[3])*.25, cz = (z[0]+z[1]+z[2]+z[3])*.25;
        double halfU = 0, halfV = 0, area = 0;
        for (int i = 0, j = 3; i < 4; j = i++) {
            double rx = x[i]-cx, rz = z[i]-cz;
            halfU = Math.max(halfU, Math.abs(ax*rx + az*rz));
            halfV = Math.max(halfV, Math.abs(ax*rz - az*rx));
            area += (x[j]-cx)*rz - (z[j]-cz)*rx;
        }
        double span = 2*halfU*scale, width = 2*halfV*scale;
        double depth = Math.min(Math.abs(ax*(z[3]-z[0]) - az*(x[3]-x[0])),
                Math.abs(ax*(z[2]-z[1]) - az*(x[2]-x[1])));
        if (!(Math.abs(area) >= .93*8*halfU*halfV && span+EPS >= 4*width
                && span <= 64+EPS && width <= 10+EPS && height+EPS >= 1.4*span
                && length >= 16-EPS && length*scale >= 18-EPS && depth >= 3-EPS && depth*scale >= 2-EPS)) return null;
        return new CityBridgeFrame(x, z, cx, cz, ax, az, .34*length);
    }

    private static boolean rectangular(double[] x, double[] z, double scale) {
        double[] side = new double[4];
        double turn = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i+1)%4, k = (i+2)%4;
            double dx = x[j]-x[i], dz = z[j]-z[i], ex = x[k]-x[j], ez = z[k]-z[j];
            side[i] = Math.hypot(dx, dz);
            double cross = dx*ez - dz*ex;
            // Consistent convex turns within about eight degrees of perpendicular.
            if (!(Math.abs(cross) >= .99*side[i]*Math.hypot(ex, ez)) || cross == 0 || turn*cross < 0) return false;
            turn = cross;
            double metres = side[i]*scale;
            if (i%2 == 0 ? side[i] < 16-EPS || metres < 18-EPS || metres > 64+EPS
                    : side[i] < 3-EPS || metres < 2-EPS || metres > 10+EPS) return false;
            if (i >= 2 && Math.min(side[i], side[i-2]) < .9*Math.max(side[i], side[i-2])) return false;
        }
        return true;
    }

    private CityBridgeFrame(double[] x, double[] z, double cx, double cz, double ax, double az, double opening) {
        this.cx = cx; this.cz = cz; this.ax = ax; this.az = az; this.opening = opening;
        outline = new Path2D.Double();
        outline.moveTo(x[0], z[0]);
        for (int i = 1; i < 4; i++) outline.lineTo(x[i], z[i]);
        outline.closePath();
        feet = new Path2D.Double();
        // Cut both ends at the same projected distance. Never extend a skewed outline.
        for (int i = 0; i < 2; i++) {
            feet.moveTo(x[i], z[i]);
            innerCorner(x, z, i, 1-i);
            innerCorner(x, z, 3-i, 2+i);
            feet.lineTo(x[3-i], z[3-i]);
            feet.closePath();
        }
    }

    private void innerCorner(double[] x, double[] z, int from, int to) {
        double u = along(x[from], z[from]);
        double t = (Math.copySign(opening, u)-u)/(along(x[to], z[to])-u);
        feet.lineTo(x[from]+t*(x[to]-x[from]), z[from]+t*(z[to]-z[from]));
    }

    private double along(double x, double z) { return ax*(x-cx) + az*(z-cz); }

    CityBuilding.Slice sample(CityBuilding b, double x, double z, int step) {
        boolean upright;
        if (step == 1) {
            if (!outline.contains(x, z)) return null;
            upright = Math.abs(along(x, z)) >= opening;
        } else {
            double left = x - step*.5, north = z - step*.5;
            if (!outline.intersects(left, north, step, step)) return null;
            upright = feet.intersects(left, north, step, step) && separated(b, left, north, step);
        }
        // For a frame, edge marks an upright. End is the continuous distance to its inner face.
        return new CityBuilding.Slice(b, b.top, b.bottom + (int)Math.ceil(.42*b.height), 0, 0, 0,
                upright, false, false, false, false, 0, opening-Math.abs(along(x, z)), 0);
    }

    // Two face-adjacent voxels span at most sqrt(5) steps. On shorter frames keep
    // the outermost columns so an intervening voxel can still show the opening.
    private boolean separated(CityBuilding b, double x, double z, int step) {
        if (2*opening > Math.sqrt(5)*step) return true;
        double west = Math.floor((b.minX-x)/step), east = Math.ceil((b.maxX-x)/step)-1;
        double north = Math.floor((b.minZ-z)/step), south = Math.ceil((b.maxZ-z)/step)-1;
        if (east-west >= 2 && (south-north < 2 || Math.abs(ax) >= Math.abs(az))) return west == 0 || east == 0;
        if (south-north >= 2) return north == 0 || south == 0;
        // A diagonal through a two by two grid can only keep opposite corners.
        return az >= 0 ? west == 0 && north == 0 || east == 0 && south == 0
                : west == 0 && south == 0 || east == 0 && north == 0;
    }

    Block block(CityBuilding.Slice s, int y, int step) {
        int low = Math.floorDiv(y, step)*step, high = low+step-1;
        int header = s.eave(), top = s.roof();
        if (low > top) return AIR;
        int flange = step == 1 ? 1 : 0;
        if (high >= top-flange || low <= header+flange && high >= header) return IRON_BLOCK;
        if (s.edge()) {
            if (low <= s.bottom()+4) return STONE_BRICKS;
            return s.end() >= -1.2 ? POLISHED_DEEPSLATE : CYAN_TERRACOTTA;
        }
        if (high < header) return AIR;
        int rise = top-header;
        if (step >= 4) {
            // A single tie avoids disconnected diagonals at the coarsest levels.
            int tie = header + rise/2;
            return low <= tie && high >= tie ? CYAN_TERRACOTTA : AIR;
        }
        int bays = Math.max(2, (int)Math.round(rise/(2*opening)));
        double bay = (double)rise/bays;
        double phase = (y-header)/bay;
        double diagonal = Math.abs(phase-Math.rint(phase))*2*opening;
        // Cover both sides of each stepped joint, including oblique crossings.
        double thickness = step*(.55 + opening/bay);
        return Math.abs(s.end()-diagonal) <= thickness ? CYAN_TERRACOTTA : AIR;
    }
}
