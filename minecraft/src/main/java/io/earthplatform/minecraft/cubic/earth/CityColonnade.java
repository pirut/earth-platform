package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Use;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** A raised nave can have separate, sub-block stone piers along its long sides. */
final class CityColonnade {
    private final Building feature;
    private final int side;
    private final Path2D outline;
    private final BitSet piers = new BitSet(256);
    private CityBuilding span;

    private CityColonnade(Building feature, int side) {
        this.feature = feature;
        this.side = side;
        outline = path(feature.rings().getFirst());
    }

    // Include the halo for matches across chunk boundaries. Leave an ambiguous or
    // excessively busy group alone, independent of feature order. No extra lookups.
    static List<CityColonnade> find(List<Building> buildings) {
        List<CityColonnade> spans = null;
        for (var f : buildings) {
            // Taller ground parts have their own tower and mast rules.
            if (f.base() < 8 || f.base() >= CityTowers.TOWER || f.height() <= f.base()
                    || f.architecture() == null || f.architecture().use() != Use.NAVE
                    || !(f.architecture().radius() > 0) || !Double.isFinite(f.architecture().radius())
                    || !f.shape().complete() || f.shape().pyramid()
                    || f.parent() != null || f.rings().size() != 1) continue;
            double[] r = f.rings().getFirst();
            if (vertices(r) != 4) continue;
            int side = length(r, 0) > length(r, 2) ? 0 : 2;
            double width = length(r, side + 2), run = length(r, side);
            if (!(width >= 4 && run >= Math.max(12, width * 1.5) && run <= 160)) continue;
            // Allow for the map grid rounding each corner independently.
            if (Math.hypot((r[0]-r[2]) + (r[4]-r[6]), (r[1]-r[3]) + (r[5]-r[7])) > 1
                    || Math.abs((r[2]-r[0])*(r[4]-r[2]) + (r[3]-r[1])*(r[5]-r[3])) > .1*width*run) continue;
            if (spans == null) spans = new ArrayList<>(1);
            if (spans.size() == 8) return null;
            spans.add(new CityColonnade(f, side));
        }
        return spans;
    }

    private static int vertices(double[] r) {
        int n = r.length;
        return n >= 4 && r[0] == r[n-2] && r[1] == r[n-1] ? n/2 - 1 : n/2;
    }

    private static double length(double[] r, int i) {
        int j = (i + 2) % 8;
        return Math.hypot(r[j] - r[i], r[j+1] - r[i+1]);
    }

    CityBuilding support(int cell) {
        return piers.get(cell) ? span : null;
    }

    static CityColonnade match(List<CityColonnade> spans, Building f, CityBuilding b) {
        if (f.base() != 0) {
            // Bind the exact slice owner as the ordinary plan resolves it, in either order.
            for (var s : spans) if (s.feature == f) s.span = b;
            return null;
        }
        if (f.height() < 8 || f.height() >= CityTowers.TOWER || f.parent() != null || f.architecture() != null
                || f.shape() != null && (f.shape().pyramid() || !f.shape().complete())
                || f.rings().size() != 1 || !f.colour().isBlank()) return null;
        var d = f.details();
        if (d != null && (d.parentId().isBlank() || d.hasParts() || !d.kind().isEmpty() || !d.subtype().isEmpty()
                || d.height() > 0 && d.height() != f.height() || d.floors() > 0 || !d.roofShape().isEmpty()
                || !d.roofColor().isEmpty() || !d.roofMaterial().isEmpty()
                || d.roofHeight() > 0 || !d.facadeColor().isEmpty()
                || !d.facadeMaterial().isEmpty() && !d.facadeMaterial().equals("stone"))) return null;
        double w = b.maxX-b.minX, h = b.maxZ-b.minZ;
        if (!(w > 0 && h > 0 && Math.max(w,h) <= Math.min(2, 2*Math.min(w,h)))) return null;
        double[] r = f.rings().getFirst();
        int n = vertices(r);
        if (n < 3 || n > 12) return null;
        double x = (b.minX+b.maxX)*.5, z = (b.minZ+b.maxZ)*.5;
        CityColonnade found = null;
        for (var s : spans) {
            if (s.feature.base() != f.height() || !(s.touches(s.side, r, x, z)
                    || s.touches(s.side + 4, r, x, z))) continue;
            if (found != null || !simple(r,n,x,z)) return null;
            found = s;
        }
        return found;
    }

    // The outline must go around its centre once, without doubling back or
    // crossing itself. Ignore the optional closing vertex from tile stitching.
    private static boolean simple(double[] r, int n, double x, double z) {
        double winding = 0;
        int crossings = 0;
        for (int i = 0, j = n*2-2; i < n*2; j = i, i += 2) {
            double cross = (r[j]-x)*(r[i+1]-z) - (r[j+1]-z)*(r[i]-x);
            if (cross == 0 || cross*winding < 0) return false;
            winding = cross;
            if ((r[j+1] > z) != (r[i+1] > z)) crossings++;
        }
        return crossings == 2;
    }

    private static Path2D path(double[] ring) {
        var path = new Path2D.Double();
        path.moveTo(ring[0], ring[1]);
        for (int i = 2; i < ring.length; i += 2) path.lineTo(ring[i], ring[i+1]);
        path.closePath();
        return path;
    }

    // Prefer the centre cell. At a coarse edge its sample may miss the span, so
    // also consider cells the same pier actually overlaps, even across a chunk cut.
    void place(Building f, CityBuilding b, int x0, int z0, int step) {
        int left = (int)Math.floor((b.minX-x0)/step), right = (int)Math.floor((b.maxX-x0)/step);
        int north = (int)Math.floor((b.minZ-z0)/step), south = (int)Math.floor((b.maxZ-z0)/step);
        double cx = (b.minX+b.maxX)*.5, cz = (b.minZ+b.maxZ)*.5;
        Path2D pier = path(f.rings().getFirst());
        double half = (step >> 1) + .5;
        double best = Double.POSITIVE_INFINITY;
        int cell = -1;
        for (int z = north; z <= south; z++) for (int x = left; x <= right; x++) {
            int px = x0 + x*step, pz = z0 + z*step;
            if (!outline.contains(px+half, pz+half) || !pier.intersects(px,pz,step,step)) continue;
            double distance = Math.hypot(cx-px-step*.5, cz-pz-step*.5);
            if (distance > best) continue;
            best = distance;
            cell = x >= 0 && x < 16 && z >= 0 && z < 16 ? z*16+x : -1;
        }
        if (cell >= 0) piers.set(cell);
    }

    private boolean touches(int i, double[] pier, double x, double z) {
        double[] r = feature.rings().getFirst();
        int j = (i + 2) % 8, k = (i + 4) % 8;
        double len = length(r,i), dx = (r[j]-r[i])/len, dz = (r[j+1]-r[i+1])/len;
        double along = (x-r[i])*dx + (z-r[i+1])*dz;
        double inward = Math.signum((r[k+1]-r[i+1])*dx - (r[k]-r[i])*dz);
        double inset = inward*((z-r[i+1])*dx - (x-r[i])*dz);
        if (along < .5 || along > len-.5 || inset < 0 || inset > 1.5) return false;
        // A half-block tolerance covers quantised vertices, including a clipped corner.
        for (int p = 0; p < pier.length; p += 2)
            if (Math.abs((pier[p+1]-r[i+1])*dx - (pier[p]-r[i])*dz) <= .5) return true;
        return false;
    }
}
