package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.*;

import static io.earthplatform.geography.globe.CitySource.BUFFER;
import static io.earthplatform.geography.globe.CityTile.EXTENT;

/** Joins one pair of z14 tiles in the source grid. Only OFM ordinals and attributes survive the join. */
final class OvertureBuildings {
    private OvertureBuildings() {}

    private static final int MAX_VERTICES = 192, MAX_RINGS = 16, MAX_CANDIDATES = 32;
    private static final int SHIFT = 5, SIDE = EXTENT >> SHIFT;

    static Map<Integer, BuildingDetails> match(CityTile tile, int ty, byte[] data) throws IOException {
        var interior = matchDecoded(tile, OvertureFeatures.read(data));
        return OvertureLandmarks.match(tile, ty, data, interior);
    }

    static Map<Integer, BuildingDetails> matchDecoded(CityTile tile, List<OvertureFeatures.Feature> features) {
        if (tile.buildings.isEmpty() || features.isEmpty()) return Map.of();
        Index overture = new Index(), mapped = new Index();
        for (var f : features) overture.add(f.rings(), f.details().height(), f.base(), -1, f.details());
        for (int i = 0; i < tile.buildings.size(); i++) {
            var b = tile.buildings.get(i);
            mapped.add(b.rings(), b.height(), b.base(), i, null);
        }
        Map<Integer, BuildingDetails> result = new HashMap<>();
        for (var bin : mapped.bins) {
            if (bin == null || bin.size() > MAX_CANDIDATES) continue;
            for (Lot b : bin) {
                Lot f = overture.unique(b);
                // Even an empty feature can make a match ambiguous. Filter only after both searches.
                if (f != null && mapped.unique(f) == b && hasAttributes(f.details))
                    result.put(b.ordinal, f.details);
            }
        }
        return Map.copyOf(result);
    }

    private static boolean hasAttributes(BuildingDetails d) {
        return !d.parentId().isEmpty() || d.hasParts() || !d.kind().isEmpty() || !d.subtype().isEmpty()
                || d.height() != 0 || d.floors() != 0 || !d.facadeColor().isEmpty() || !d.facadeMaterial().isEmpty()
                || !d.roofShape().isEmpty() || !d.roofColor().isEmpty() || !d.roofMaterial().isEmpty()
                || d.roofHeight() != 0;
    }

    static boolean interior(int x, int y) {
        return x > BUFFER && x < EXTENT - BUFFER && y > BUFFER && y < EXTENT - BUFFER;
    }

    // A match can shift each side of its box by one unit. Indexing just the upper left corner
    // visits at most four bins even for a large building. An overflowing bin vetoes every search
    // through it, in either direction, so input order can never break a tie.
    private static final class Index {
        @SuppressWarnings("unchecked")
        final List<Lot>[] bins = (List<Lot>[]) new List<?>[SIDE * SIDE];

        void add(List<int[]> paths, int height, int base, int ordinal, BuildingDetails details) {
            if (paths.isEmpty() || paths.size() > MAX_RINGS) return;
            int remaining = MAX_VERTICES;
            Ring[] rings = new Ring[paths.size()];
            long area = 0;
            for (int i = 0; i < rings.length; i++) {
                int[] path = paths.get(i);
                if ((remaining -= path.length / 2) < 0) return;
                Ring r = Ring.read(path);
                // MVT exteriors are clockwise. OFM has already split grouped buildings, but
                // Overture attributes for a multipolygon cannot identify an individual part.
                if (r == null || (i == 0 ? r.area <= 0 : r.area >= 0 || !rings[0].containsBox(r))) return;
                rings[i] = r;
                area += r.area;
            }
            if (area <= 0) return;
            int key = (rings[0].top >> SHIFT) * SIDE + (rings[0].left >> SHIFT);
            if (bins[key] == null) bins[key] = new ArrayList<>(2);
            if (bins[key].size() <= MAX_CANDIDATES)
                bins[key].add(new Lot(rings, area, height, base, ordinal, details));
        }

        Lot unique(Lot query) {
            Ring r = query.rings[0];
            Lot only = null;
            int remaining = MAX_CANDIDATES;
            for (int y = (r.top - 1) >> SHIFT; y <= (r.top + 1) >> SHIFT; y++)
                for (int x = (r.left - 1) >> SHIFT; x <= (r.left + 1) >> SHIFT; x++) {
                    List<Lot> bin = bins[y * SIDE + x];
                    if (bin == null) continue;
                    if ((remaining -= bin.size()) < 0) return null;
                    for (Lot candidate : bin) {
                        if (!(query.details == null ? query.matches(candidate) : candidate.matches(query))) continue;
                        if (only != null) return null;
                        only = candidate;
                    }
                }
            return only;
        }
    }

    private record Lot(Ring[] rings, long area, int height, int base, int ordinal, BuildingDetails details) {
        boolean matches(Lot feature) {
            if (base != feature.base || feature.height < 0 || feature.height > 900) return false;
            // Five metres at ground level is OFM's default. Otherwise require a measured
            // top within one metre, and never mix a raised part with its footprint below.
            if (!(base == 0 && height == 5)
                    && (feature.height <= base || Math.abs(height - feature.height) > 1)) return false;
            if (rings.length != feature.rings.length || !similarArea(area, feature.area)
                    || !rings[0].matches(feature.rings[0])) return false;

            // Courtyards may be encoded in a different order. Each must have just one partner.
            int used = 0;
            for (int i = 1; i < rings.length; i++) {
                int match = 0;
                for (int j = 1; j < rings.length; j++) {
                    if (!rings[i].matches(feature.rings[j])) continue;
                    if (match != 0) return false;
                    match = 1 << j;
                }
                if (match == 0 || (used & match) != 0) return false;
                used |= match;
            }
            return true;
        }
    }

    private static boolean similarArea(long a, long b) {
        return 5 * Math.min(a, b) >= 4 * Math.max(a, b);
    }

    private record Ring(int[] points, int left, int top, int right, int bottom, long area, int perimeter) {
        static Ring read(int[] p) {
            if (p.length < 6 || (p.length & 1) != 0) return null;
            int left = EXTENT, top = EXTENT, right = 0, bottom = 0, perimeter = 0;
            long area = 0;
            for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
                int x = p[i], y = p[i+1];
                if (!interior(x, y)) return null;
                left = Math.min(left, x); right = Math.max(right, x);
                top = Math.min(top, y); bottom = Math.max(bottom, y);
                area += (long) p[j] * y - (long) p[j+1] * x;
                perimeter += Math.abs(x - p[j]) + Math.abs(y - p[j+1]);
            }
            return new Ring(p, left, top, right, bottom, area, perimeter);
        }

        boolean containsBox(Ring hole) {
            return left < hole.left && right > hole.right && top < hole.top && bottom > hole.bottom;
        }

        boolean matches(Ring other) {
            if (Math.abs(left - other.left) > 1 || Math.abs(right - other.right) > 1
                    || Math.abs(top - other.top) > 1 || Math.abs(bottom - other.bottom) > 1
                    || !similarArea(Math.abs(area), Math.abs(other.area))) return false;
            if (Arrays.equals(points, other.points)) return true;
            // The shoelace sum is twice the area. On thin or tiny outlines (e.g. squares
            // smaller than 8 units) even one grid step moves too much of the footprint.
            int tolerance = Math.abs(area) < 4L * perimeter || Math.abs(other.area) < 4L * other.perimeter ? 0 : 1;
            int[] a = points, b = other.points;
            if (a.length != b.length) {
                a = corners(a);
                b = corners(b);
                if (a.length != b.length || a.length < 6) return false;
            }
            // Follow the whole boundary in order, allowing the encoder to start anywhere.
            // Bounding both ends of every edge also bounds the displacement between them.
            // At most nine distinct lattice points lie in a 3x3 window. Bound even a
            // malformed ring which revisits the same corner over and over.
            int starts = 0;
            boolean found = false;
            for (int start = 0; start < b.length; start += 2) {
                if (Math.abs(a[0] - b[start]) > tolerance || Math.abs(a[1] - b[start+1]) > tolerance) continue;
                if (++starts > 9) return false;
                if (found) continue;
                int i = 2;
                while (i < a.length && Math.abs(a[i] - b[(start + i) % b.length]) <= tolerance) i++;
                found = i == a.length;
            }
            return found;
        }

        private static int[] corners(int[] p) {
            int[] kept = new int[p.length];
            int n = 0;
            int end = p.length;
            while (end > 2 && p[end-2] == p[0] && p[end-1] == p[1]) end -= 2;
            for (int i = 0, j = end - 2; i < end; ) {
                int k = i + 2;
                while (k < end && p[k] == p[i] && p[k+1] == p[i+1]) k += 2;
                int next = k == end ? 0 : k;
                int dx = p[i] - p[j], dy = p[i+1] - p[j+1], ex = p[next] - p[i], ey = p[next+1] - p[i+1];
                if (dx * ey != dy * ex || dx * ex + dy * ey < 0) {
                    kept[n++] = p[i];
                    kept[n++] = p[i+1];
                }
                j = i;
                i = k;
            }
            return Arrays.copyOf(kept, n);
        }
    }
}
