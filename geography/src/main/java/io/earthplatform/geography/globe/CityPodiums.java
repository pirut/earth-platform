package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.geography.globe.CityTile.Building;

import java.util.*;

/** V5 evidence for a raised platform, a hidden ground outline and a taller part inside both. */
final class CityPodiums {
    /** Visible ordinals and source units only. The hidden geometry can be discarded after decoding. */
    record Match(int platform, int tower, double shared, long platformArea2, long towerArea2) {
        boolean fits(double metres) {
            double scale = .5 * metres * metres;
            return shared * metres >= 24 && platformArea2 * scale >= 250 && platformArea2 * scale <= 25_000
                    && towerArea2 * scale >= 100;
        }
    }

    static boolean compatible(BuildingDetails a, BuildingDetails b) {
        return plain(a) && plain(b) && (a == null || b == null || a.parentId().equals(b.parentId()));
    }

    private static boolean plain(BuildingDetails d) {
        return d == null || !d.parentId().isBlank() && !d.hasParts() && d.kind().isEmpty() && d.subtype().isEmpty()
                && d.roofShape().isEmpty() && d.roofColor().isEmpty() && d.roofMaterial().isEmpty() && d.roofHeight() == 0;
    }

    private record Bounds(int left, int top, int right, int bottom) {
        static Bounds of(Building b) {
            int left = Integer.MAX_VALUE, top = left, right = Integer.MIN_VALUE, bottom = right;
            for (int[] r : b.rings()) for (int i = 0; i < r.length; i += 2) {
                left = Math.min(left, r[i]);
                top = Math.min(top, r[i+1]);
                right = Math.max(right, r[i]);
                bottom = Math.max(bottom, r[i+1]);
            }
            return new Bounds(left, top, right, bottom);
        }

        boolean intersects(Bounds b) {
            return left <= b.right && right >= b.left && top <= b.bottom && bottom >= b.top;
        }

        boolean encloses(Bounds b) {
            return left < b.left && right > b.right && top < b.top && bottom > b.bottom;
        }
    }

    private record Shape(int ordinal, Building building, int[] ring, Bounds box, long area2) {
        int size() { return ring.length / 2; }
        long id() { return building.sourceId(); }
    }

    private final List<Shape> platforms = new ArrayList<>(), outlines = new ArrayList<>(), towers = new ArrayList<>();
    private final Map<int[], Boolean> simplicity = new IdentityHashMap<>();
    private long slots, comparisons, operations, visits, coordinates;
    private record Lower(Bounds box, long vertices) {}
    private Lower[] lowerBounds;

    // Any exhausted limit invalidates the entire tile, including earlier successes.
    private static final class Limit extends RuntimeException {}

    private void charge(long cost) {
        if ((operations += cost) > 262_144) throw new Limit();
    }

    static List<Match> match(CityTile tile, Set<Long> pyramids) {
        if (tile.outlines.isEmpty() || tile.buildings.stream().noneMatch(CityPodiums::platform)) return List.of();
        try {
            return new CityPodiums().resolve(tile, pyramids);
        } catch (Limit exhausted) {
            return List.of();
        }
    }

    private static boolean platform(Building b) {
        int thickness = b.height() - b.base();
        return b.base() >= 3 && b.base() <= 16 && thickness >= 1 && thickness <= 12;
    }

    private static boolean tower(Building b) {
        // Over all possible platforms, base is at most 16 + 12 + 2 and thickness at least 10 - 2.
        return b.base() >= 4 && b.base() <= 30 && b.height() >= 14 && b.height() - b.base() >= 8;
    }

    private static Shape candidate(CityTile tile, Set<Long> pyramids, Building b, int ordinal) {
        long id = b.sourceId();
        if (id == 0 || b.pyramid() || pyramids.contains(id) || tile.uses.getOrDefault(id, Use.OTHER) != Use.OTHER
                || b.rings().size() != 1) return null;
        int[] r = b.rings().getFirst();
        if (r.length < 8 || r.length > 256) return null;
        Bounds box = Bounds.of(b);
        if (!OvertureBuildings.interior(box.left, box.top) || !OvertureBuildings.interior(box.right, box.bottom))
            return null;
        return new Shape(ordinal, b, r, box, area2(r));
    }

    private void add(List<Shape> pool, Shape shape, int limit) {
        if (pool.size() >= limit || (slots += shape.size()) > 16_384) throw new Limit();
        pool.add(shape);
    }

    private List<Match> resolve(CityTile tile, Set<Long> pyramids) {
        var visible = tile.buildings;
        // Even a clipped, tiny or ground-level second exterior invalidates a visible ID.
        Map<Long, Integer> counts = new HashMap<>();
        for (Building b : visible) if (platform(b) || tower(b)) counts.put(b.sourceId(), 0);
        for (Building b : visible) counts.computeIfPresent(b.sourceId(), (id, n) -> n + 1);
        // Twice-area floors rounded down conservatively at 0.5972 metres per source unit.
        for (int i = 0; i < visible.size(); i++) {
            Building b = visible.get(i);
            if (!platform(b) || counts.get(b.sourceId()) != 1) continue;
            Shape p = candidate(tile, pyramids, b, i);
            if (p != null && p.area2 >= 1400) add(platforms, p, 64);
        }
        if (platforms.isEmpty()) return List.of();
        for (Building b : tile.outlines) {
            if (b.base() != 0 || b.height() < 3) continue;
            Shape o = candidate(tile, pyramids, b, -1);
            if (o != null && o.area2 >= 1372) add(outlines, o, 1024);
        }
        if (outlines.isEmpty()) return List.of();
        for (int i = 0; i < visible.size(); i++) {
            Building b = visible.get(i);
            if (!tower(b) || counts.get(b.sourceId()) != 1) continue;
            Shape t = candidate(tile, pyramids, b, i);
            if (t != null && t.area2 >= 560) add(towers, t, 512);
        }
        if (towers.isEmpty()) return List.of();

        List<Match> matches = new ArrayList<>();
        for (Shape p : platforms) {
            int start = matches.size();
            for (Shape o : outlines) {
                if (++comparisons > 65_536) throw new Limit();
                if (o.id() == p.id() || o.building.height() < p.building.base()
                        || 100 * o.area2 < 98 * p.area2 || o.area2 > 4 * p.area2 || !p.box.intersects(o.box)) continue;
                charge(4L * p.size() * o.size());
                if (!simple(p.ring) || !simple(o.ring)) continue;
                double shared = sharedLength(p.ring, o.ring);
                if (shared == 0 || !covered(p.ring, o.ring)) continue;
                charge(o.size() * samples(p.ring) + p.size() * samples(o.ring));
                if (!bounded(p.ring, o.ring, -1) || !bounded(o.ring, p.ring, 1)) continue;
                for (Shape t : towers) {
                    if (++comparisons > 65_536) throw new Limit();
                    if (t.id() == p.id() || t.id() == o.id() || t.building.base() <= p.building.base()
                            || t.building.base() > p.building.height() + 2 || t.building.height() < p.building.height() + 10
                            || !p.box.encloses(t.box) || !o.box.encloses(t.box)) continue;
                    charge(2L * t.size() * (p.size() + o.size()));
                    if (simple(t.ring) && inside(t.ring, p.ring) && inside(t.ring, o.ring))
                        matches.add(new Match(p.ordinal, t.ordinal, shared, p.area2, t.area2));
                }
            }
            if (matches.size() > start && obstructed(p, visible)) matches.subList(start, matches.size()).clear();
        }
        // Count roles simultaneously, before projection, metres or sidecar details can break a tie.
        BitSet used = new BitSet(), ambiguous = new BitSet();
        for (Match m : matches) {
            if (used.get(m.platform)) ambiguous.set(m.platform);
            if (used.get(m.tower)) ambiguous.set(m.tower);
            used.set(m.platform);
            used.set(m.tower);
        }
        matches.removeIf(m -> ambiguous.get(m.platform) || ambiguous.get(m.tower));
        return List.copyOf(matches);
    }

    private boolean obstructed(Shape p, List<Building> visible) {
        if ((visits += visible.size()) > 262_144) throw new Limit();
        if (lowerBounds == null) lowerBounds = new Lower[visible.size()];
        boolean blocked = false;
        for (int i = 0; i < visible.size(); i++) {
            Building b = visible.get(i);
            if (b.base() >= p.building.base()) continue;
            if (lowerBounds[i] == null) {
                long vertices = 0;
                for (int[] r : b.rings()) vertices += r.length / 2;
                if ((coordinates += vertices) > 2_000_000) throw new Limit();
                lowerBounds[i] = new Lower(Bounds.of(b), vertices);
            }
            Lower lower = lowerBounds[i];
            if (!p.box.intersects(lower.box)) continue;
            charge(2L * lower.vertices * p.size());
            if (b.rings().size() != 1 || lower.vertices > 128) {
                blocked = true;
                continue;
            }
            int[] r = b.rings().getFirst();
            if (!simple(r) || !separate(p.ring, r)) blocked = true;
        }
        return blocked;
    }

    private static int next(int[] r, int i) { return i + 2 == r.length ? 0 : i + 2; }

    private static long area2(int[] r) {
        long sum = 0;
        for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            sum += (long) r[j] * r[i+1] - (long) r[i] * r[j+1];
        return sum;
    }

    private static boolean same(int[] a, int i, int[] b, int j) {
        return a[i] == b[j] && a[i+1] == b[j+1];
    }

    private static long side(int[] a, int i, int u, int[] b, int j) {
        return (long) (a[u] - a[i]) * (b[j+1] - a[i+1]) - (long) (a[u+1] - a[i+1]) * (b[j] - a[i]);
    }

    private static boolean straddles(long a, long b) {
        return a == 0 || b == 0 || (a < 0) != (b < 0);
    }

    private static boolean contact(int[] a, int i, int u, int[] b, int j, int v) {
        return Math.min(a[i], a[u]) <= Math.max(b[j], b[v]) && Math.max(a[i], a[u]) >= Math.min(b[j], b[v])
                && Math.min(a[i+1], a[u+1]) <= Math.max(b[j+1], b[v+1])
                && Math.max(a[i+1], a[u+1]) >= Math.min(b[j+1], b[v+1])
                && straddles(side(a, i, u, b, j), side(a, i, u, b, v))
                && straddles(side(b, j, v, a, i), side(b, j, v, a, u));
    }

    // Segments from the same endpoint overlap if both point along the same ray.
    private static boolean overlap(int[] a, int i, int u, int[] b, int v) {
        return side(a, i, u, b, v) == 0 && (long) (a[u] - a[i]) * (b[v] - a[i])
                + (long) (a[u+1] - a[i+1]) * (b[v+1] - a[i+1]) > 0;
    }

    private boolean simple(int[] ring) {
        return simplicity.computeIfAbsent(ring, r -> {
            int n = r.length / 2;
            charge((long) n * n);
            if (n < 3 || area2(r) <= 0) return false;
            for (int i = 0, prev = r.length - 2; i < r.length; prev = i, i += 2) {
                int u = next(r, i);
                if (same(r, i, r, u) || overlap(r, i, u, r, prev)) return false;
                for (int j = i + 4; j < r.length; j += 2) {
                    int v = next(r, j);
                    if (v != i && contact(r, i, u, r, j, v)) return false;
                }
            }
            return true;
        });
    }

    private static boolean inside(int[] t, int[] r) {
        if (locate(r, t[0], t[1], 1, false) != 1) return false;
        for (int i = 0; i < t.length; i += 2) for (int j = 0; j < r.length; j += 2)
            if (contact(t, i, next(t, i), r, j, next(r, j))) return false;
        return true;
    }

    // Lower neighbours may share one corner. Test containment away from that corner in both directions.
    private static boolean separate(int[] a, int[] b) {
        int cornerA = -1, cornerB = -1;
        for (int i = 0; i < a.length; i += 2) for (int j = 0; j < b.length; j += 2) {
            int u = next(a, i), v = next(b, j);
            if (!contact(a, i, u, b, j, v)) continue;
            int ia = same(a, i, b, j) || same(a, i, b, v) ? i : u;
            int ib = same(a, ia, b, j) ? j : v;
            if (!same(a, ia, b, ib) || cornerA >= 0 && cornerA != ia
                    || overlap(a, ia, ia == i ? u : i, b, ib == j ? v : j)) return false;
            cornerA = ia;
            cornerB = ib;
        }
        int i = cornerA == 0 ? 2 : 0, j = cornerB == 0 ? 2 : 0;
        return locate(a, b[j], b[j+1], 1, false) < 0 && locate(b, a[i], a[i+1], 1, false) < 0;
    }

    private static double sharedLength(int[] p, int[] o) {
        int vertices = 0, edges = 0;
        double length = 0;
        for (int i = 0; i < p.length; i += 2) for (int j = 0; j < o.length; j += 2) {
            if (!same(p, i, o, j)) continue;
            vertices++;
            int u = next(p, i);
            if (same(p, u, o, next(o, j))) {
                edges++;
                length += Math.hypot(p[u] - p[i], p[u+1] - p[i+1]);
            }
            break;
        }
        return vertices >= 5 && edges >= 3 ? length : 0;
    }

    private static boolean covered(int[] p, int[] o) {
        int hits = 0;
        for (int i = 0; i < p.length; i += 2) {
            int u = next(p, i);
            if (locate(o, p[i], p[i+1], 1, false) >= 0) hits++;
            if (locate(o, p[i] + p[u], p[i+1] + p[u+1], 2, false) >= 0) hits++;
        }
        return 4 * hits >= 3 * p.length;
    }

    private static long intervals(int[] r, int i, int u) {
        return 2L * ((Math.abs(r[u] - r[i]) + Math.abs(r[u+1] - r[i+1]) + 7) / 8);
    }

    private static long samples(int[] r) {
        long sum = 0;
        for (int i = 0; i < r.length; i += 2) sum += intervals(r, i, next(r, i));
        return sum;
    }

    // Check outward lobes on the platform and inward notches on the outline.
    private static boolean bounded(int[] a, int[] b, int forbidden) {
        for (int i = 0; i < a.length; i += 2) {
            int u = next(a, i);
            long s = intervals(a, i, u);
            for (long j = 0; j < s; j++) {
                long x = (s - j) * a[i] + j * a[u], z = (s - j) * a[i+1] + j * a[u+1];
                if (locate(b, x, z, s, true) == forbidden) return false;
            }
        }
        return true;
    }

    // Exact ray parity at (x/s,z/s). Return -1 outside, +1 inside, 0 on the boundary.
    // With tolerance, an edge hitting the closed one-unit sample square counts as boundary too.
    // Its separating axes are x, z and the edge normal. All products fit long on the decoded grid.
    private static int locate(int[] r, long x, long z, long s, boolean tolerance) {
        long pad = tolerance ? s : 0;
        int result = -1;
        for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2) {
            long ax = s * r[j], az = s * r[j+1], bx = s * r[i], bz = s * r[i+1];
            if (z < Math.min(az, bz) - pad || z > Math.max(az, bz) + pad) continue;
            long dx = (long) r[i] - r[j], dz = (long) r[i+1] - r[j+1];
            long cross = dx * (z - az) - dz * (x - ax);
            if (x >= Math.min(ax, bx) - pad && x <= Math.max(ax, bx) + pad
                    && Math.abs(cross) <= pad * (Math.abs(dx) + Math.abs(dz))) return 0;
            if ((az > z) != (bz > z) && (cross > 0) == (dz > 0)) result = -result;
        }
        return result;
    }
}
