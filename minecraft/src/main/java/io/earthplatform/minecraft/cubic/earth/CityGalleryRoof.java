package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Thin curved galleries and the small roof panels mapped separately above them. */
final class CityGalleryRoof {
    private final Building feature;
    private final Path2D outline;
    private CityBuilding span;

    private CityGalleryRoof(Building feature, Path2D outline) {
        this.feature = feature;
        this.outline = outline;
    }

    private static boolean eligible(Building f) {
        return f.base() >= 8 && f.height() > f.base() && f.height() < CityTowers.TOWER
                && f.parent() == null && f.architecture() == null && f.rings().size() == 1
                && f.shape() != null && f.shape().complete() && !f.shape().pyramid()
                && f.shape().landmarkRoof() == null && !f.colour().isBlank();
    }

    static Function<Building, CityBuilding> bind(List<Building> features, Function<Building, CityBuilding> resolve) {
        var galleries = find(features);
        return galleries == null ? resolve : f -> resolve(galleries, f, resolve);
    }

    private static List<CityGalleryRoof> find(List<Building> features) {
        List<CityGalleryRoof> galleries = null;
        for (var f : features) {
            if (!eligible(f) || f.height() - f.base() > 3 || f.details() != null) continue;
            double[] r = f.rings().getFirst();
            if (r.length < 40 || r.length > 256) continue;
            var path = new Path2D.Double(Path2D.WIND_EVEN_ODD, r.length / 2);
            path.moveTo(r[0], r[1]);
            double twiceArea = 0, perimeter = 0;
            int left = 0, right = 0;
            for (int i = 0, j = r.length-2; i < r.length; j = i, i += 2) {
                if (i > 0) path.lineTo(r[i], r[i+1]);
                double dx = r[i]-r[j], dz = r[i+1]-r[j+1];
                perimeter += Math.hypot(dx,dz);
                twiceArea += (r[j]-r[0])*dz - (r[j+1]-r[1])*dx;
                int k = (i+2)%r.length;
                double turn = dx*(r[k+1]-r[i+1]) - dz*(r[k]-r[i]);
                if (turn > 1e-6) left++;
                if (turn < -1e-6) right++;
            }
            // Both edges must bend repeatedly. A subdivided L-shaped slab has only one inner turn.
            if (left < 3 || right < 3) continue;
            path.closePath();
            var box = path.getBounds2D();
            double w = box.getWidth(), h = box.getHeight();
            double fill = Math.abs(twiceArea) / (2*w*h);
            // Classify the span from its own geometry. The list of panels in the
            // halo changes along a long gallery, but its exposed stone must not.
            double width = Math.abs(twiceArea) / perimeter;
            if (!(width >= 4 && width <= 24 && perimeter >= 16*width
                    && Math.min(w,h) >= 30 && Math.max(w,h) >= 64 && Math.max(w,h) <= 256
                    && fill >= .15 && fill <= .5) || path.contains(box.getCenterX(), box.getCenterY())) continue;
            if (galleries == null) galleries = new ArrayList<>(2);
            galleries.add(new CityGalleryRoof(f, path));
        }
        return galleries;
    }

    // A panel can precede its span. Resolve each span once and keep the shared grade local to this plan.
    private CityBuilding span(Function<Building, CityBuilding> resolve) {
        if (span == null) {
            CityBuilding b = resolve.apply(feature);
            span = new CityBuilding(b, feature, b);
        }
        return span;
    }

    private static CityBuilding resolve(List<CityGalleryRoof> galleries, Building f, Function<Building, CityBuilding> resolve) {
        for (var g : galleries) if (g.feature == f) return g.span(resolve);
        CityBuilding b = resolve.apply(f);
        if (!eligible(f) || b.height > 8) return b;
        double[] r = f.rings().getFirst();
        if (r.length != 8 && !(r.length == 10 && r[8] == r[0] && r[9] == r[1])) return b;
        double w = b.maxX - b.minX, h = b.maxZ - b.minZ;
        if (!(Math.min(w,h) >= 2 && Math.max(w,h) >= 8 && Math.max(w,h) <= 24)) return b;
        var d = f.details();
        if (d != null && (d.hasParts() || d.floors() != 0 || !d.kind().isEmpty() || !d.subtype().isEmpty()
                || d.height() != 0 && d.height() != f.height() || !d.facadeColor().isEmpty()
                || !d.facadeMaterial().isEmpty() && !d.facadeMaterial().equals("stone")
                || !d.roofShape().equals("gabled") && !d.roofShape().equals("hipped")
                || d.roofHeight() <= 0 || d.roofHeight() > b.height)) return b;
        CityGalleryRoof match = null;
        for (var g : galleries) {
            var s = g.feature;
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
        if (!outline.getBounds2D().contains(b.minX,b.minZ,b.maxX-b.minX,b.maxZ-b.minZ)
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
