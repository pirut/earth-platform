package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Thin curved galleries and the small roof panels mapped separately above them. */
final class CityGalleryRoof {
    private final Building feature;
    private final Path2D outline;
    private final Rectangle2D bounds;
    private CityBuilding span;

    private CityGalleryRoof(Building feature) {
        this.feature = feature;
        var r = feature.rings().getFirst();
        outline = new Path2D.Double(Path2D.WIND_EVEN_ODD, r.length/2 + 1);
        trace(r, outline);
        bounds = outline.getBounds2D();
    }

    private static boolean eligible(Building f) {
        return f.base() >= 8 && f.height() > f.base() && f.height() < CityTowers.TOWER
                && f.parent() == null && f.architecture() == null && f.rings().size() == 1
                && f.shape() != null && f.shape().complete() && !f.shape().pyramid()
                && f.shape().landmarkRoof() == null && !f.colour().isBlank();
    }

    // Reuse a scratch box for each scan. Keep the original extrema: computing
    // max as min + width can round a point just below a chunk edge onto it.
    static final class Bounds {
        double minX, minZ, maxX, maxZ;

        void set(double[] r) {
            minX = maxX = r[0];
            minZ = maxZ = r[1];
            for (int i = 2; i < r.length; i += 2) {
                minX = Math.min(minX,r[i]); maxX = Math.max(maxX,r[i]);
                minZ = Math.min(minZ,r[i+1]); maxZ = Math.max(maxZ,r[i+1]);
            }
        }
    }

    // Keep references until overflow is known. Discard the whole bucket on the
    // ninth candidate so feature order can never select a winner.
    static final class Bucket {
        private Building[] candidates = new Building[8];
        private int size;

        int size() { return size; }
        Building get(int i) { return candidates[i]; }

        void add(Building f) {
            if (candidates == null) return;
            if (size == candidates.length) {
                candidates = null;
                size = 0;
            } else candidates[size++] = f;
        }

        static <T> Map<Building, T> materialize(Bucket[] bins, Function<Building, T> create) {
            var retained = new IdentityHashMap<Building, T>(4);
            for (var bin : bins) if (bin != null)
                for (int i = 0; i < bin.size; i++) retained.computeIfAbsent(bin.get(i), create);
            return retained;
        }
    }

    // A 24 m panel spans at most three 16 m chunks per axis. Key it by the
    // first chunk and both extents, even when most of it lies outside this plan.
    // A span must reach every chunk in that range to consume a slot. This makes
    // the overflow decision visible to every aligned plan that sees the panel.
    private static final class Panels {
        private record Range(int left, int north, int right, int south, Bucket bin) {}
        private final int left, north, columns, rows;
        private final Bucket[] bins;
        private final List<Range> ranges = new ArrayList<>();

        Panels(List<Building> features, int x, int z, int width) {
            left = (x >> 4) - 2;
            north = (z >> 4) - 2;
            columns = ((x + width - 1) >> 4) - left + 1;
            rows = ((z + width - 1) >> 4) - north + 1;
            bins = new Bucket[columns * rows * 9];
            // Register only ranges in use, without resolving any features.
            var box = new Bounds();
            for (var f : features) {
                if (!panelShape(f) || CityPlan.outside(f,x,z,width)) continue;
                box.set(f.rings().getFirst());
                if (!panelSize(box.maxX-box.minX,box.maxZ-box.minZ)) continue;
                int x1 = chunk(box.minX), z1 = chunk(box.minZ);
                int x2 = chunk(box.maxX), z2 = chunk(box.maxZ);
                int i = slot(x1,z1,x2,z2);
                if (bins[i] != null) continue;
                bins[i] = new Bucket();
                ranges.add(new Range(x1,z1,x2,z2,bins[i]));
            }
        }

        private static int chunk(double value) { return (int)Math.floor(value) >> 4; }

        private int slot(int x1, int z1, int x2, int z2) {
            return ((z1-north)*columns + x1-left)*9 + (z2-z1)*3 + x2-x1;
        }

        void add(Building f, Bounds box) {
            int x1 = chunk(box.minX), z1 = chunk(box.minZ);
            int x2 = chunk(box.maxX), z2 = chunk(box.maxZ);
            for (int i = ranges.size()-1; i >= 0; i--) {
                var r = ranges.get(i);
                if (x1 > r.left || z1 > r.north || x2 < r.right || z2 < r.south) continue;
                r.bin.add(f);
                if (r.bin.size == 0) ranges.remove(i);
            }
        }

        Bucket at(CityBuilding b) {
            int x = chunk(b.minX), z = chunk(b.minZ);
            if (x < left || x >= left+columns || z < north || z >= north+rows) return null;
            return bins[slot(x,z,chunk(b.maxX),chunk(b.maxZ))];
        }
    }

    static Function<Building, CityBuilding> bind(List<Building> features, Function<Building, CityBuilding> resolve,
                                                 int x0, int z0, int width) {
        Panels local = null;
        Bounds box = null;
        Path2D scratch = null;
        for (var f : features) {
            if (!candidate(f) || CityPlan.outside(f, x0, z0, width)) continue;
            if (scratch == null) {
                scratch = new Path2D.Double(Path2D.WIND_EVEN_ODD);
                box = new Bounds();
            }
            if (!gallery(f, scratch, box)) continue;
            if (local == null) local = new Panels(features,x0,z0,width);
            local.add(f,box);
            // With no live ranges left, classify visible spans only when resolved.
            if (local.ranges.isEmpty()) break;
        }
        if (local == null) return resolve;
        var index = local;
        Map<Building, CityGalleryRoof> galleries = local.ranges.isEmpty()
                ? Map.of() : Bucket.materialize(local.bins, CityGalleryRoof::new);
        var test = scratch;
        var bounds = box;
        return f -> {
            var gallery = galleries.get(f);
            if (gallery != null) return gallery.span(resolve);
            CityBuilding b = resolve.apply(f);
            // An overloaded bucket cannot bind panels. A span's own finish
            // still depends only on its shape, even across a plan boundary.
            if (candidate(f) && gallery(f, test, bounds)) return new CityBuilding(b, f, b);
            return panel(index, galleries, f, b, resolve);
        };
    }

    private static boolean candidate(Building f) {
        if (!eligible(f) || f.height() - f.base() > 3 || f.details() != null) return false;
        int n = f.rings().getFirst().length;
        return n >= 40 && n <= 256;
    }

    private static void trace(double[] r, Path2D path) {
        path.reset();
        path.moveTo(r[0], r[1]);
        for (int i = 2; i < r.length; i += 2) path.lineTo(r[i], r[i+1]);
        path.closePath();
    }

    private static boolean gallery(Building f, Path2D path, Bounds box) {
        double[] r = f.rings().getFirst();
        double twiceArea = 0, perimeter = 0;
        int left = 0, right = 0;
        for (int i = 0, j = r.length-2; i < r.length; j = i, i += 2) {
            double dx = r[i]-r[j], dz = r[i+1]-r[j+1];
            perimeter += Math.hypot(dx,dz);
            twiceArea += (r[j]-r[0])*dz - (r[j+1]-r[1])*dx;
            int k = (i+2)%r.length;
            double turn = dx*(r[k+1]-r[i+1]) - dz*(r[k]-r[i]);
            if (turn > 1e-6) left++;
            if (turn < -1e-6) right++;
        }
        // Both edges must bend repeatedly. A subdivided L-shaped slab has only one inner turn.
        if (left < 3 || right < 3) return false;
        box.set(r);
        double w = box.maxX-box.minX, h = box.maxZ-box.minZ;
        double fill = Math.abs(twiceArea) / (2*w*h);
        double width = Math.abs(twiceArea) / perimeter;
        if (!(width >= 4 && width <= 24 && perimeter >= 16*width
                && Math.min(w,h) >= 30 && Math.max(w,h) >= 64 && Math.max(w,h) <= 256
                && fill >= .15 && fill <= .5)) return false;
        trace(r, path);
        return !path.contains(box.minX + w*.5, box.minZ + h*.5);
    }

    // A panel can precede its span. Resolve each span once and keep the shared grade local to this plan.
    private CityBuilding span(Function<Building, CityBuilding> resolve) {
        if (span == null) {
            CityBuilding b = resolve.apply(feature);
            span = new CityBuilding(b, feature, b);
        }
        return span;
    }

    private static boolean panelShape(Building f) {
        if (!eligible(f)) return false;
        double[] r = f.rings().getFirst();
        return r.length == 8 || r.length == 10 && r[8] == r[0] && r[9] == r[1];
    }

    private static boolean panelSize(double w, double h) {
        return Math.min(w,h) >= 2 && Math.max(w,h) >= 8 && Math.max(w,h) <= 24;
    }

    private static CityBuilding panel(Panels index, Map<Building, CityGalleryRoof> galleries, Building f,
                                      CityBuilding b, Function<Building, CityBuilding> resolve) {
        if (!panelShape(f) || b.height > 8 || !panelSize(b.maxX-b.minX,b.maxZ-b.minZ)) return b;
        double[] r = f.rings().getFirst();
        var d = f.details();
        if (d != null && (d.hasParts() || d.floors() != 0 || !d.kind().isEmpty() || !d.subtype().isEmpty()
                || d.height() != 0 && d.height() != f.height() || !d.facadeColor().isEmpty()
                || !d.facadeMaterial().isEmpty() && !d.facadeMaterial().equals("stone")
                || !d.roofShape().equals("gabled") && !d.roofShape().equals("hipped")
                || d.roofHeight() <= 0 || d.roofHeight() > b.height)) return b;
        var bin = index.at(b);
        if (bin == null) return b;
        CityGalleryRoof match = null;
        for (int i = 0; i < bin.size; i++) {
            var s = bin.get(i);
            var g = galleries.get(s);
            if (f.base() != s.height() && f.base() != s.base() || f.height() <= s.height()
                    || f.height() - s.height() > 6 || !f.colour().equalsIgnoreCase(s.colour())
                    || !g.contains(b, r)) continue;
            if (match != null) return b;
            match = g;
        }
        return match == null ? b : new CityBuilding(b, f, match.span(resolve));
    }

    private boolean contains(CityBuilding b, double[] r) {
        double x = (b.minX+b.maxX)*.5, z = (b.minZ+b.maxZ)*.5;
        // Even a projecting corner must stay inside the span's bounds. Every plan
        // that sees the panel therefore already resolves the same span.
        if (!bounds.contains(b.minX,b.minZ,b.maxX-b.minX,b.maxZ-b.minZ)
                || !outline.contains(x,z)) return false;
        int corners = 0;
        double winding = 0;
        for (int i = 0, j = 6; i < 8; j = i, i += 2) {
            int k = (i+2)%8;
            double turn = (r[i]-r[j])*(r[k+1]-r[i+1]) - (r[i+1]-r[j+1])*(r[k]-r[i]);
            if (turn == 0 || winding * turn < 0) return false;
            winding = turn;
            // Allow for independently quantised edges and one projecting end corner.
            double mx = (r[i]+r[j])*.5, mz = (r[i+1]+r[j+1])*.5;
            if (!outline.intersects(mx-.75,mz-.75,1.5,1.5)) return false;
            if (outline.intersects(r[i]-.75,r[i+1]-.75,1.5,1.5)) corners++;
            else if (!nearEdge(r[i], r[i+1], Math.min(8, .5*Math.min(b.maxX-b.minX, b.maxZ-b.minZ)))) return false;
        }
        return corners >= 3;
    }

    private boolean nearEdge(double x, double z, double limit) {
        double[] ring = feature.rings().getFirst();
        for (int i = 0, j = ring.length-2; i < ring.length; j = i, i += 2)
            if (Line2D.ptSegDistSq(ring[j],ring[j+1],ring[i],ring[i+1],x,z) <= limit*limit) return true;
        return false;
    }
}
