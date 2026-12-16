package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.Building;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** A square core and four outward corners of one original V5 feature. All coordinates are values. */
public record TowerFacets(Face core, List<Face> wings, Point centre, long key, int datumX, int datumZ,
                          double area, int base, int height, String colour) {
    public TowerFacets { wings = List.copyOf(wings); }

    public record Point(double x, double z) {
        double distance(Point b) { return Math.hypot(x - b.x, z - b.z); }
    }

    /** Each wing starts with its core edge in core order and ends with the outer tip. */
    public record Face(long id, List<Point> points) {
        public Face { points = List.copyOf(points); }
        public Point at(int i) { return points.get(i); }

        private double area() {
            double twice = 0;
            for (int i = 2; i < points.size(); i++) twice += cross(at(0), at(i-1), at(i));
            return Math.abs(twice) * .5;
        }
    }

    /** Closed test for equipment supported by the flat deck, including the perimeter. */
    public boolean covers(double x, double z) {
        for (int i = 0; i < 4; i++) {
            Point a = core.at(i), b = core.at((i+1)%4);
            if ((b.x-a.x)*(z-a.z) < (b.z-a.z)*(x-a.x)) return false;
        }
        return true;
    }

    static TowerFacets fit(List<CityTile.Building> raw, List<Building> projected, double metres) {
        Building first = projected.getFirst();
        int body = first.height() - first.base();
        if (first.base() <= 0 || body < 100 || first.shape().sourceId() == 0) return null;
        var local = new ArrayList<Face>(5);
        var world = new ArrayList<Face>(5);
        var evidence = new Evidence();
        for (int i = 0; i < 5; i++) {
            Building b = projected.get(i);
            if (b.parent() != null || b.base() != first.base() || b.height() != first.height()
                    || b.shape().sourceId() != first.shape().sourceId() || b.shape().shopfront()
                    || b.rings().size() != 1 || raw.get(i).rings().size() != 1) return null;
            int[] ring = raw.get(i).rings().getFirst();
            double[] p = b.rings().getFirst();
            if ((ring.length != 6 && ring.length != 8) || p.length != ring.length
                    || !evidence.accept(b, ring.length == 8)) return null;
            List<Point> source = new ArrayList<>(4), blocks = new ArrayList<>(4);
            for (int j = 0; j < ring.length; j += 2) {
                if (!OvertureBuildings.interior(ring[j], ring[j+1])
                        || !Double.isFinite(p[j]) || !Double.isFinite(p[j+1])) return null;
                source.add(new Point(ring[j], ring[j+1]));
                blocks.add(new Point(p[j], p[j+1]));
            }
            local.add(new Face(b.id(), source));
            world.add(new Face(b.id(), blocks));
        }
        if (evidence.colour.isEmpty() || arrange(local, body / (2 * metres)) == null) return null;
        Layout layout = arrange(world, Double.POSITIVE_INFINITY);
        if (layout == null) return null;
        Face anchor = Collections.min(world, Comparator.comparingLong(Face::id));
        double x = 0, z = 0, area = layout.core.area();
        for (Point p : layout.core.points) { x += p.x / 4; z += p.z / 4; }
        for (Face f : layout.wings) area += f.area();
        var xs = anchor.points.stream().mapToDouble(Point::x).summaryStatistics();
        var zs = anchor.points.stream().mapToDouble(Point::z).summaryStatistics();
        return new TowerFacets(layout.core, layout.wings, new Point(x, z), anchor.id,
                (int) Math.floor((xs.getMin() + xs.getMax()) / 2), (int) Math.floor((zs.getMin() + zs.getMax()) / 2),
                area, first.base(), first.height(), evidence.colour);
    }

    // Missing fields are neutral. Compare positive evidence even when the first lot has no details.
    private static final class Evidence {
        String parent = "", colour = "", material = "", kind = "", subtype = "";
        int floors;

        boolean accept(Building b, boolean core) {
            String paint = b.colour().strip().toLowerCase(Locale.ROOT);
            if (conflict(colour, paint)) return false;
            if (!paint.isEmpty()) colour = paint;
            BuildingDetails d = b.details();
            if (d == null) return !paint.isEmpty();
            if (paint.isEmpty() && d.facadeColor().isEmpty()) return false;
            if (d.hasParts() || conflict(parent, d.parentId().strip()) || conflict(colour, d.facadeColor())
                    || conflict(material, d.facadeMaterial()) || conflict(kind, d.kind()) || conflict(subtype, d.subtype())
                    || d.height() != 0 && d.height() != b.height() || d.floors() < 0
                    || floors > 0 && d.floors() > 0 && floors != d.floors()
                    || !d.roofColor().isEmpty() || !d.roofMaterial().isEmpty()
                    || !d.roofShape().isEmpty() && !d.roofShape().equals(core ? "flat" : "skillion")
                    || d.roofHeight() < 0 || d.roofHeight() > (core ? 0 : b.height() - b.base())) return false;
            if (!d.parentId().isBlank()) parent = d.parentId().strip();
            if (!d.facadeColor().isEmpty()) colour = d.facadeColor();
            if (!d.facadeMaterial().isEmpty()) material = d.facadeMaterial();
            if (!d.kind().isEmpty()) kind = d.kind();
            if (!d.subtype().isEmpty()) subtype = d.subtype();
            if (d.floors() > 0) floors = d.floors();
            return true;
        }

        private static boolean conflict(String a, String b) {
            return !a.isEmpty() && !b.isEmpty() && !a.equals(b);
        }
    }

    private record Layout(Face core, List<Face> wings) {}

    // Run on exact integer points first, then again in block space. Shared endpoints must
    // agree exactly. The tolerances below allow quantisation only in the shape tests.
    private static Layout arrange(List<Face> faces, double maxWidth) {
        Face core = null;
        for (Face f : faces) if (f.points.size() == 4) {
            if (core != null) return null;
            var ring = new ArrayList<>(f.points);
            Point start = Collections.min(ring, Comparator.comparingDouble(Point::x).thenComparingDouble(Point::z));
            if (cross(f.at(0), f.at(1), f.at(2)) < 0) Collections.reverse(ring);
            Collections.rotate(ring, -ring.indexOf(start));
            core = new Face(f.id, ring);
        }
        if (core == null || !square(core.points, Double.POSITIVE_INFINITY)) return null;
        var wings = new ArrayList<Face>(4);
        var tips = new ArrayList<Point>(4);
        for (int i = 0; i < 4; i++) {
            Point a = core.at(i), b = core.at((i+1)%4);
            Face wing = null;
            for (Face f : faces) {
                if (f.points.size() != 3 || !f.points.contains(a) || !f.points.contains(b)) continue;
                if (wing != null) return null;
                for (Point tip : f.points) if (!tip.equals(a) && !tip.equals(b)) {
                    double side = a.distance(b);
                    if (cross(a, b, tip) >= 0 || Math.abs(a.distance(tip)/side - Math.sqrt(.5)) > .045
                            || Math.abs(b.distance(tip)/side - Math.sqrt(.5)) > .045) return null;
                    // Each wing lies outside only its own edge. All other wings are on
                    // the inside of that half-plane, so no pair can overlap.
                    for (int j = 0; j < 4; j++)
                        if (j != i && cross(core.at(j), core.at((j+1)%4), tip) <= 0) return null;
                    wing = new Face(f.id, List.of(a, b, tip));
                    tips.add(tip);
                }
            }
            if (wing == null) return null;
            wings.add(wing);
        }
        if (!square(tips, maxWidth)) return null;
        for (int i = 0; i < 4; i++) {
            Point a = tips.get(i), b = tips.get((i+1)%4), mid = core.at((i+1)%4);
            if (Math.hypot((a.x-mid.x)+(b.x-mid.x), (a.z-mid.z)+(b.z-mid.z)) > .07*a.distance(b)) return null;
        }
        return new Layout(core, wings);
    }

    private static boolean square(List<Point> ring, double maxWidth) {
        double min = Double.POSITIVE_INFINITY, max = 0;
        for (int i = 0; i < 4; i++) {
            Point a = ring.get(i), b = ring.get((i+1)%4), c = ring.get((i+2)%4);
            double length = a.distance(b);
            if (!(cross(a, b, c) > .996 * length * b.distance(c))) return false;
            min = Math.min(min, length);
            max = Math.max(max, length);
        }
        return max < maxWidth && max <= min * 1.08;
    }

    private static double cross(Point a, Point b, Point p) {
        return (b.x-a.x)*(p.z-a.z) - (b.z-a.z)*(p.x-a.x);
    }
}
