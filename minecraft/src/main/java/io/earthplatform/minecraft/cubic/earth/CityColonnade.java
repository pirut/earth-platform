package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Use;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Mapped sub-block piers under raised naves and curved arcades. */
final class CityColonnade {
    private final Building feature;
    private final int side;
    private final Path2D outline;
    private final BitSet piers = new BitSet(256);
    private final Map<Building, Plinth> plinths;
    private CityBuilding span;

    private static final class Plinth {
        final Path2D outline;
        CityBuilding resolved;
        int cell = -1;

        Plinth(Path2D outline) { this.outline = outline; }
    }

    private CityColonnade(Building feature, int side, Map<Building, Plinth> plinths) {
        this.plinths = plinths;
        this.feature = feature;
        this.side = side;
        outline = path(feature.rings().getFirst());
    }

    // Include the halo for matches across chunk boundaries. Leave an ambiguous or
    // excessively busy group alone, independent of feature order. No extra lookups.
    static List<CityColonnade> find(List<Building> buildings, int x0, int z0, int widthBlocks) {
        List<CityColonnade> spans = null, arcades = null;
        int naves = 0;
        for (var f : buildings) {
            // Taller ground parts have their own tower and mast rules.
            if (f.base() < 8 || f.base() >= CityTowers.TOWER || f.height() <= f.base()
                    || f.shape() == null || !f.shape().complete() || f.shape().pyramid()
                    || f.parent() != null || f.rings().size() != 1) continue;
            double[] r = f.rings().getFirst();
            if (f.architecture() == null) {
                if (f.height()-f.base() > 3 || f.colour().isBlank() || f.details() != null
                        || f.shape().landmarkRoof() != null || !curvedStrip(r)) continue;
                var bases = plinths(buildings, f.colour(), x0, z0, widthBlocks);
                if (bases.isEmpty()) continue;
                if (arcades == null) arcades = new ArrayList<>(1);
                arcades.add(new CityColonnade(f, -1, bases));
                continue;
            }
            if (f.architecture().use() != Use.NAVE || !(f.architecture().radius() > 0)
                    || !Double.isFinite(f.architecture().radius()) || vertices(r) != 4) continue;
            int side = length(r, 0) > length(r, 2) ? 0 : 2;
            double width = length(r, side + 2), run = length(r, side);
            if (!(width >= 4 && run >= Math.max(12, width * 1.5) && run <= 160)) continue;
            // Allow for the map grid rounding each corner independently.
            if (Math.hypot((r[0]-r[2]) + (r[4]-r[6]), (r[1]-r[3]) + (r[5]-r[7])) > 1
                    || Math.abs((r[2]-r[0])*(r[4]-r[2]) + (r[3]-r[1])*(r[5]-r[3])) > .1*width*run) continue;
            if (++naves > 8) continue;
            if (spans == null) spans = new ArrayList<>(1);
            spans.add(new CityColonnade(f, side, null));
        }
        if (spans == null || naves > 8) return arcades;
        if (arcades != null) spans.addAll(arcades);
        return spans;
    }

    // A long, concave band. Twice its area divided by perimeter approximates
    // the width even when the band wraps around an open square.
    private static boolean curvedStrip(double[] r) {
        int n = vertices(r);
        if (n < 12 || n > 128) return false;
        double twiceArea = 0, perimeter = 0;
        boolean left = false, right = false;
        for (int i = 0, j = 2*n-2; i < 2*n; j = i, i += 2) {
            int k = (i+2) % (2*n);
            double dx = r[i]-r[j], dz = r[i+1]-r[j+1];
            perimeter += Math.hypot(dx,dz);
            twiceArea += (r[j]-r[0])*dz - (r[j+1]-r[1])*dx;
            double turn = dx*(r[k+1]-r[i+1]) - dz*(r[k]-r[i]);
            left |= turn > 0;
            right |= turn < 0;
        }
        double width = Math.abs(twiceArea) / perimeter;
        return left && right && width >= 4 && width <= 24 && perimeter >= 16*width;
    }

    private static Map<Building, Plinth> plinths(List<Building> buildings, String colour, int x0, int z0, int width) {
        var bases = new IdentityHashMap<Building, Plinth>();
        for (var f : buildings) {
            if (f.base() != 0 || f.height() != 2 || !colour.equals(f.colour()) || f.parent() != null
                    || f.shape() == null || !f.shape().complete() || f.shape().pyramid() || f.architecture() != null
                    || f.details() != null || f.shape().landmarkRoof() != null || f.rings().size() != 1) continue;
            var r = f.rings().getFirst();
            int n = vertices(r);
            // A local shaft reaches at most .75 blocks beyond the plan and
            // its base at most two more. Far jobs may share a much larger query.
            if (n < 4 || n > 12 || r[0] < x0-3 || r[0] > x0+width+3
                    || r[1] < z0-3 || r[1] > z0+width+3) continue;
            var base = path(r);
            var box = base.getBounds2D();
            if (box.getWidth() >= 1 && box.getWidth() <= 2 && box.getHeight() >= 1 && box.getHeight() <= 2
                    && simple(r,n,box.getCenterX(),box.getCenterY()))
                bases.put(f, new Plinth(base));
        }
        return bases;
    }

    private boolean overlaps(double[] r, double x, double z) {
        if (outline.contains(x,z)) return true;
        for (int i = 0; i < r.length; i += 2) if (outline.contains(r[i],r[i+1])) return true;
        return false;
    }

    private Plinth plinth(double x, double z, double w, double h) {
        Plinth found = null;
        for (var base : plinths.values()) {
            if (!base.outline.contains(x,z)) continue;
            var box = base.outline.getBounds2D();
            if (box.getWidth()+1e-6 < w || box.getHeight()+1e-6 < h
                    || Math.hypot(x-box.getCenterX(), z-box.getCenterY()) > .5) continue;
            if (found != null) return null;
            found = base;
        }
        return found;
    }

    private static int vertices(double[] r) {
        int n = r.length;
        return n >= 4 && r[0] == r[n-2] && r[1] == r[n-1] ? n/2 - 1 : n/2;
    }

    private static double length(double[] r, int i) {
        int j = (i + 2) % 8;
        return Math.hypot(r[j] - r[i], r[j+1] - r[i+1]);
    }

    boolean arcade() { return plinths != null; }

    boolean ownsPlinth(CityBuilding b, int cell) {
        if (!b.tinyPlinth()) return false;
        if (!arcade()) return true;
        for (var base : plinths.values()) if (base.resolved == b && base.cell == cell) return true;
        return false;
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
        if (f.height() == 2) {
            for (var s : spans) if (s.arcade()) {
                var base = s.plinths.get(f);
                if (base != null) base.resolved = b;
            }
            return null;
        }
        if (f.height() < 8 || f.height() >= CityTowers.TOWER || f.parent() != null || f.architecture() != null
                || f.shape() != null && (f.shape().pyramid() || !f.shape().complete())
                || f.rings().size() != 1) return null;
        var d = f.details();
        if (d != null && (d.parentId().isBlank() || d.hasParts() || !d.kind().isEmpty() || !d.subtype().isEmpty()
                || d.height() > 0 && d.height() != f.height() || d.floors() > 0 || !d.roofShape().isEmpty()
                || !d.roofColor().isEmpty() || !d.roofMaterial().isEmpty()
                || d.roofHeight() > 0 || !d.facadeColor().isEmpty()
                || !d.facadeMaterial().isEmpty() && !d.facadeMaterial().equals("stone"))) return null;
        double w = b.maxX-b.minX, h = b.maxZ-b.minZ;
        boolean painted = !f.colour().isBlank();
        // A 2:1 part can be one and two map grid units, rounded independently.
        if (!(w > 0 && h > 0 && Math.max(w,h) <= (painted ? 1.5 : 2)
                && Math.max(w,h) <= 2*Math.min(w,h) + (painted ? 1e-6 : 0))) return null;
        double[] r = f.rings().getFirst();
        int n = vertices(r);
        if (n < 3 || n > 12) return null;
        double x = (b.minX+b.maxX)*.5, z = (b.minZ+b.maxZ)*.5;
        CityColonnade found = null;
        for (var s : spans) {
            if (s.feature.base() != f.height() || painted != s.arcade()) continue;
            if (painted) {
                if (f.shape() == null || f.shape().landmarkRoof() != null || n < 4
                        || !s.feature.colour().equals(f.colour()) || !s.overlaps(r,x,z)) continue;
            } else if (!s.touches(s.side, r, x, z) && !s.touches(s.side + 4, r, x, z)) continue;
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
    boolean place(Building f, CityBuilding b, int x0, int z0, int step) {
        double cx = (b.minX+b.maxX)*.5, cz = (b.minZ+b.maxZ)*.5;
        var base = arcade() ? plinth(cx,cz,b.maxX-b.minX,b.maxZ-b.minZ) : null;
        if (arcade() && base == null) return false;
        // Suppress the ordinary sample too. Wider voxels turn a row into a wall.
        if (step > 2) return true;
        int left = (int)Math.floor((b.minX-x0)/step), right = (int)Math.floor((b.maxX-x0)/step);
        int north = (int)Math.floor((b.minZ-z0)/step), south = (int)Math.floor((b.maxZ-z0)/step);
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
        if (cell >= 0) {
            piers.set(cell);
            // Only this pier's own base may yield its slice. Leave a shared base alone.
            if (base != null) base.cell = base.cell == -1 || base.cell == cell ? cell : -2;
        }
        return true;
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
