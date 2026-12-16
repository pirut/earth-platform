package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.TowerFacets;
import io.earthplatform.geography.globe.TowerFacets.Face;
import io.earthplatform.geography.globe.TowerFacets.Point;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** The five lots keep their own samples. Only the exposed shell depends on neighbouring lots. */
final class CityTowerSkin {
    private final TowerFacets group;
    private final Face own;
    private final int bottom, top;

    static TowerFacets active(Building b) {
        var s = b.shape();
        if (s == null || s.facets() == null || b.parent() != null || !s.complete() || s.pyramid()
                || s.architecture() != null || s.shopfront() || s.landmarkRoof() != null || s.podium() != null) return null;
        TowerFacets f = s.facets();
        if (f.base() != b.base() || f.height() != b.height() || !CityFacadeColour.glassColour(f.colour())) return null;
        String colour = b.colour().strip();
        if (colour.isEmpty() && b.details() != null) colour = b.details().facadeColor();
        if (!colour.equalsIgnoreCase(f.colour())) return null;
        Face face = face(f, b.id());
        if (face == null || b.rings().size() != 1) return null;
        double[] ring = b.rings().getFirst();
        if (ring.length != face.points().size()*2) return null;
        // A reconstructed outline cannot inherit a stale map clue through its render ID.
        for (int i = 0; i < ring.length; i += 2) {
            if (face.at(0).x() == ring[i] && face.at(0).z() == ring[i+1])
                return matches(face,ring,i,2) || matches(face,ring,i,-2) ? f : null;
        }
        return null;
    }

    private static boolean matches(Face face, double[] ring, int at, int step) {
        for (Point p : face.points()) {
            if (p.x() != ring[at] || p.z() != ring[at+1]) return false;
            at = Math.floorMod(at + step, ring.length);
        }
        return true;
    }

    private static Face face(TowerFacets f, long id) {
        if (f.core().id() == id) return f.core();
        for (Face wing : f.wings()) if (wing.id() == id) return wing;
        return null;
    }

    static CityTowerSkin prepare(Building b, int ground) {
        TowerFacets f = active(b);
        if (f == null) return null;
        long low = (long) ground + f.base(), high = (long) ground + f.height();
        if (low <= Integer.MIN_VALUE || high <= low || high > Integer.MAX_VALUE - 40L) return null;
        return new CityTowerSkin(f, face(f, b.id()), (int) low, (int) high);
    }

    private CityTowerSkin(TowerFacets group, Face own, int bottom, int top) {
        this.group = group;
        this.own = own;
        this.bottom = bottom;
        this.top = top;
    }

    // Use the same half-open crossing on both sides of a joint, even for reversed endpoints.
    private static boolean inside(Face f, double x, double z) {
        boolean in = false;
        Point a = f.points().getLast();
        for (Point b : f.points()) {
            if ((a.z() > z) != (b.z() > z)) {
                Point low = a.z() < b.z() ? a : b, high = low == a ? b : a;
                if (x < low.x() + (z-low.z())*(high.x()-low.x())/(high.z()-low.z())) in = !in;
            }
            a = b;
        }
        return in;
    }

    private static double cross(Point a, Point b, double x, double z) {
        return (b.x()-a.x())*(z-a.z()) - (b.z()-a.z())*(x-a.x());
    }

    private int roof(Face face, double x, double z) {
        if (face == group.core()) return top;
        Point a = face.at(0), b = face.at(1), tip = face.at(2);
        double fraction = cross(a,b,x,z) / cross(a,b,tip.x(),tip.z());
        return Math.clamp(Math.round(top - (top-(double)bottom)*Math.clamp(fraction, 0, 1)), bottom, top);
    }

    private int neighbour(double x, double z) {
        if (inside(group.core(), x, z)) return top;
        for (Face f : group.wings()) if (inside(f, x, z)) return roof(f, x, z);
        return bottom - 1;
    }

    private int along(Point a, Point b, double x, double z) {
        double dx = b.x()-a.x(), dz = b.z()-a.z();
        if (dx < 0 || dx == 0 && dz < 0) { dx = -dx; dz = -dz; }
        double u = (x-group.centre().x())*dx + (z-group.centre().z())*dz;
        return (int) Math.floor(u/Math.hypot(dx,dz) + .5);
    }

    private static double distance(Point a, Point b, double x, double z) {
        return Math.abs(cross(a,b,x,z))/Math.hypot(b.x()-a.x(), b.z()-a.z());
    }

    CityBuilding.Slice sample(CityBuilding building, double x, double z, int voxel) {
        if (!inside(own, x, z)) return null;
        int roof = roof(own, x, z);
        int hidden = Math.min(Math.min(neighbour(x-voxel,z), neighbour(x+voxel,z)),
                Math.min(neighbour(x,z-voxel), neighbour(x,z+voxel)));
        // A core corner can itself have a street-facing side. Find the adjoining tilted
        // plane, then the closer of its two upright faces. Keep both window axes.
        Face plane = own;
        if (own == group.core()) {
            double nearest = Double.POSITIVE_INFINITY;
            for (Face wing : group.wings()) {
                double d = distance(wing.at(0), wing.at(1), x, z);
                if (d < nearest) { nearest = d; plane = wing; }
            }
        }
        Point a = plane.at(0), b = plane.at(1), tip = plane.at(2);
        double left = distance(a,tip,x,z), right = distance(b,tip,x,z);
        int vertical = along(left < right ? a : b, tip, x, z);
        int tilted = along(a,b,x,z);
        // The arris descends along the outside edge. One horizontal block of slope
        // can span several rows, all of which must close the same stair tread.
        double pitch = (top-(double)bottom)/distance(a,b,tip.x(),tip.z());
        double rim = Math.min(left, right);
        var skin = new Column(own == group.core(), tilted, rim, pitch);
        Point centre = group.centre();
        return new CityBuilding.Slice(building, roof, top, vertical, (int)Math.floor(x-centre.x()),
                (int)Math.floor(z-centre.z()), hidden < roof, false, false, false, false, 0, 0, 0, hidden, skin);
    }

    record Column(boolean core, int tilted, double rim, double pitch) {
        Block block(CityBuilding.Slice s, int y, int voxel) {
            int down = s.roof() - y;
            boolean joint = rim < Math.max(1, voxel*.65) && down < Math.max(voxel, pitch*.95);
            if (joint && (voxel > 1 || down == 0 || y > s.hidden())) return IRON_BLOCK;
            if (core && down == 0) return SMOOTH_STONE;
            boolean upright = s.hidden() < s.bottom() && down > 0;
            if (voxel > 1) return upright ? CYAN_TERRACOTTA : CLAY;
            int floor = y - s.bottom();
            if (down == 0 || y > s.hidden()) {
                if (Math.floorMod(upright ? s.along() : tilted, 6) == 0) return POLISHED_ANDESITE;
                if (floor % 4 == 0) return upright ? CYAN_TERRACOTTA : CLAY;
                return upright ? CYAN_STAINED_GLASS : LIGHT_BLUE_STAINED_GLASS;
            }
            if (floor % 4 == 0) return SMOOTH_STONE;
            if (Math.abs(s.u()) <= 1 && Math.abs(s.v()) <= 1 || s.u()%8 == 0 && s.v()%8 == 0)
                return POLISHED_ANDESITE;
            return AIR;
        }
    }
}
