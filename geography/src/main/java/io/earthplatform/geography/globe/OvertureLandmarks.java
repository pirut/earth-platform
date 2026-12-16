package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CityStructures.Part;
import io.earthplatform.geography.globe.CityTile.Building;
import java.awt.geom.Line2D;
import java.io.IOException;
import java.util.*;

import static io.earthplatform.geography.globe.CitySource.Use.DOME;
import static io.earthplatform.geography.globe.CityTile.EXTENT;

/** Complete landmark shells crossing one tile edge. Only the tile containing the centre can own one. */
final class OvertureLandmarks {
    static final int MAX_VERTICES = 192, BUFFER = 64;
    private static final int MAX_OWNERS = 8;
    private final List<Owner> owners = new ArrayList<>();

    private OvertureLandmarks() {}

    static Map<Integer, BuildingDetails> match(CityTile tile, int ty, byte[] data,
                                               Map<Integer, BuildingDetails> interior) {
        var edges = new OvertureLandmarks();
        for (int i = 0; i < tile.buildings.size(); i++) {
            Building b = tile.buildings.get(i);
            if (b.sourceId() == 0 || !b.pyramid() && b.base() == 0 || !crossesEdge(b)) continue;
            Part part = tile.structures(ty).get(b);
            if (!localRole(b, part)) continue;
            if (edges.owners.size() == MAX_OWNERS) return interior;
            edges.owners.add(new Owner(i, b, part));
        }
        // At most eight shells need an intersection test. An exact cyclic copy inherits simplicity.
        edges.owners.removeIf(owner -> !simple(owner.ring) || !owner.uniqueIn(tile));
        if (edges.owners.isEmpty()) return interior;
        try {
            OvertureFeatures.readEdges(data, edges);
        } catch (IOException malformed) {
            // The strict decoder already succeeded. Never pin a partial edge pass or lose interior data.
            return interior;
        }
        var result = new HashMap<>(interior);
        for (Owner owner : edges.owners) {
            if (owner.matches == 1 && validOwner(owner.building, owner.part, owner.details))
                result.put(owner.ordinal, owner.details);
        }
        return Map.copyOf(result);
    }

    // Count licensed geometry before rejecting any metadata, including an absent or invalid roof.
    Owner claim(int[] ring, int base, int height) {
        for (Owner owner : owners) {
            if (owner.same(ring, base, height)) return ++owner.matches == 1 ? owner : null;
        }
        return null;
    }

    static final class Owner {
        private final int ordinal;
        private final Building building;
        private final Part part;
        private final int[] ring;
        private int matches;
        BuildingDetails details;

        private Owner(int ordinal, Building building, Part part) {
            this.ordinal = ordinal;
            this.building = building;
            this.part = part;
            ring = building.rings().getFirst();
        }

        private boolean uniqueIn(CityTile tile) {
            for (int i = 0; i < tile.buildings.size(); i++) {
                Building other = tile.buildings.get(i);
                if (i != ordinal && other.rings().size() == 1
                        && same(other.rings().getFirst(), other.base(), other.height())) return false;
            }
            return true;
        }

        private boolean same(int[] p, int base, int height) {
            if (base != building.base() || height != building.height() || p.length != ring.length) return false;
            // Search the simple owner, where the first point can occur at most once.
            for (int start = 0; start < ring.length; start += 2) {
                if (ring[start] != p[0] || ring[start+1] != p[1]) continue;
                for (int i = 2; i < p.length; i++)
                    if (ring[(start + i) % ring.length] != p[i]) return false;
                return true;
            }
            return false;
        }
    }

    static boolean validOwner(Building b, Part part, BuildingDetails d) {
        if (b == null || d == null || b.sourceId() == 0 || b.height() != d.height() || d.hasParts()
                || !localRole(b, part) || !crossesEdge(b)) return false;
        if (b.pyramid()) return d.parentId().isEmpty() && d.roofShape().equals("pyramidal")
                && Math.abs((long) b.height() - d.roofHeight()) <= 1;
        return d.roofShape().equals("dome") && d.roofHeight() >= 2 && d.roofHeight() <= b.height() - b.base();
    }

    private static boolean localRole(Building b, Part part) {
        return b.pyramid() ? b.base() == 0 && b.height() >= 60
                : b.base() > 0 && part != null && part.use() == DOME;
    }

    private static boolean crossesEdge(Building b) {
        if (b.rings() == null || b.rings().size() != 1) return false;
        int[] p = b.rings().getFirst();
        if (p == null || p.length < 6 || (p.length & 1) != 0 || p.length > 2 * MAX_VERTICES) return false;
        int left = EXTENT, top = EXTENT, right = 0, bottom = 0;
        long area = 0;
        for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
            int x = p[i], y = p[i+1];
            if (x <= -BUFFER || y <= -BUFFER || x >= EXTENT + BUFFER || y >= EXTENT + BUFFER) return false;
            left = Math.min(left, x); right = Math.max(right, x);
            top = Math.min(top, y); bottom = Math.max(bottom, y);
            area += (long) p[j] * y - (long) p[j+1] * x;
        }
        if (area <= 0 || left + right < 0 || left + right >= 2 * EXTENT
                || top + bottom < 0 || top + bottom >= 2 * EXTENT) return false;
        return crosses(left, right) && clear(top) && clear(bottom)
                || crosses(top, bottom) && clear(left) && clear(right);
    }

    private static boolean crosses(int low, int high) {
        return low < 0 && clear(high) || high > EXTENT && clear(low);
    }

    private static boolean clear(int n) {
        return n > BUFFER && n < EXTENT - BUFFER;
    }

    private static boolean simple(int[] p) {
        for (int i = 0, prev = p.length - 2; i < p.length; prev = i, i += 2) {
            int next = (i + 2) % p.length;
            int dx = p[i] - p[prev], dy = p[i+1] - p[prev+1];
            int ex = p[next] - p[i], ey = p[next+1] - p[i+1];
            if (dx == 0 && dy == 0 || dx * ey == dy * ex && dx * ex + dy * ey < 0) return false;
            // Nonadjacent edges may neither touch (including repeated vertices) nor cross.
            for (int j = i + 4; j < p.length; j += 2) {
                int end = (j + 2) % p.length;
                if (end == i) continue;
                if (Line2D.linesIntersect(p[i], p[i+1], p[next], p[next+1], p[j], p[j+1], p[end], p[end+1]))
                    return false;
            }
        }
        return true;
    }
}
