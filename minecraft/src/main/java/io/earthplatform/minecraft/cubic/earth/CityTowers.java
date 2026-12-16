package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.TowerFacets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Mapped tower parts that make up one building. OpenStreetMap often draws a skyscraper as several
 * side-by-side parts (bundled tubes, wings of different heights) and slender masts standing in its roof,
 * usually with no parent outline. Taken one by one, each part samples its own ground and rolls its own
 * facade, so a single tower reads as several pasted together.
 *
 * <p>Towers sharing a base and an Overture parent or explicit colour can join along a real shared
 * wall (parallel faces under a block apart, interiors on opposite sides, a long common run
 * that covers most of one face). Masts and small parts standing inside a tower's footprint take that
 * tower's ground. Everything is read from fixed 256-block windows of the same map data, so a part
 * resolves the same way from any chunk, far level or source tile, and nothing is fetched per cell.
 */
final class CityTowers {
    /** Same threshold as {@link CityBuilding}'s tower. */
    static final int TOWER = 36;
    private static final int WINDOW = 256, MAX_WINDOWS = 3, MAX_PARTS = 24;
    private static final double MAX_SPAN = 256;
    // Two faces of one wall: under a block apart, within about three degrees, sharing a long run.
    private static final double GAP = .75, SINE = .05, RUN = 4, FIT = .8, PROBE = 1;
    // A part nested in a tower: inside its box, at most two thirds of its area. A mast is CityBuilding's spire.
    private static final double NEST = 1, SMALLER = 1.5, SLENDER = 2.5;

    @FunctionalInterface
    interface Lookup {
        /** Every building whose footprint meets {@code [x, x + width) × [z, z + width)}. */
        List<Building> buildings(int x, int z, int width);
    }

    enum Role {
        /** One of two or more joined parts, or a part of their colour standing inside one. */
        JOINED,
        /** A smaller part inside a tower that stands alone, or of another colour: the tower's ground. */
        NESTED,
        /** A slender mast rising from inside a tower's roof: the tower's ground. */
        SPIRE
    }

    /**
     * How one footprint belongs to a tower. {@code key} seeds the facade choices, {@code datumX/Z} is where
     * the shared ground is read, {@code area} is the whole building's in square blocks, and the origin and
     * axis keep window columns continuous across parts. {@code shared} is null or, for each ring and edge
     * (indexed by the edge's end vertex), the runs along the edge that are an interior wall against another
     * joined part: triples of from, to (blocks from the edge's first vertex) and that part's height.
     * {@code facadeColor} supplies a shared colour when the footprint has none, or "" for no override.
     */
    record Member(Role role, long key, int datumX, int datumZ, double area, double axisX, double axisZ,
                  double[][][] shared, String facadeColor) {
        Member {
            if (facadeColor == null) facadeColor = "";
        }

        Member(Role role, long key, int datumX, int datumZ, double area, double axisX, double axisZ,
               double[][][] shared) {
            this(role, key, datumX, datumZ, area, axisX, axisZ, shared, "");
        }

        boolean joined() { return role == Role.JOINED; }
    }

    private record Part(Building b, double minX, double maxX, double minZ, double maxZ, double area,
                        double axisX, double axisZ, double depth, String parentId, String colour) {
        long id() { return b.id(); }
        int datumX() { return (int) Math.floor((minX + maxX) / 2); }
        int datumZ() { return (int) Math.floor((minZ + maxZ) / 2); }
    }

    private record Component(Part anchor, List<Part> parts, double area, String parentId, String colour,
                             boolean conflict) {
        String facadeColor(Part part) {
            return part.b.colour().isBlank() ? colour : "";
        }
    }

    private static final Member NONE = new Member(null, 0, 0, 0, 0, 0, 0, null);
    private static final Component SINGLE = new Component(null, List.of(), 0, "", "", false);
    private static final Component CONFLICT = new Component(null, List.of(), 0, "", "", true);

    private final Lookup source;
    private final boolean v5;
    private final RotatingCache<Long, List<Part>> windows = new RotatingCache<>(64);
    private final RotatingCache<CityBuildingKey, Component> components = new RotatingCache<>(4096);
    private final RotatingCache<CityBuildingKey, Member> members = new RotatingCache<>(8192);

    CityTowers(Lookup source) {
        this(source, true);
    }

    CityTowers(Lookup source, boolean v5) {
        this.source = source;
        this.v5 = v5;
    }

    void shed() {
        windows.shed();
        components.shed();
        members.shed();
    }

    // Landmark evidence owns the footprint even when the outline is clipped or fails a shape check.
    // Exclude it on both sides of a join, including the search for a mast's host.
    static boolean eligible(Building b) {
        return b.height() >= TOWER && b.parent() == null && !b.rings().isEmpty()
                && b.architecture() == null && (b.shape() == null || !b.shape().pyramid());
    }

    /** Null for a part that stands alone, keeping its original look. */
    Member member(Building feature) {
        if (!eligible(feature)) return null;
        var key = CityBuildingKey.of(feature, v5);
        Member cached = members.get(key);
        if (cached != null) return cached == NONE ? null : cached;
        TowerFacets facets = v5 ? CityTowerSkin.active(feature) : null;
        Member made;
        if (facets != null) {
            made = new Member(Role.JOINED, facets.key(), facets.datumX(), facets.datumZ(),
                    facets.area(), 1, 0, null, facets.colour());
        } else {
            Part own = part(feature);
            made = own == null ? null : resolve(own);
        }
        members.put(key, made == null ? NONE : made);
        return made;
    }

    private Member resolve(Part own) {
        Match match = match(own, v5 && own.b.base() >= 100);
        Part whole = match.whole;
        // Absent from its own map windows: a footprint the generator replaces with surveyed parts.
        if (whole == null) return null;
        Member normal = ordinary(own, whole);
        // An equipment ring can be nearly as large as the core, or the old box test
        // may have missed a join. Only change the datum of parts standing on this roof.
        TowerFacets roof = supportingRoof(own, match.support);
        if (roof == null) return normal;
        if (normal == null) return new Member(own.depth <= SLENDER ? Role.SPIRE : Role.NESTED,
                own.id(), roof.datumX(), roof.datumZ(), own.area, own.axisX, own.axisZ, null);
        return new Member(normal.role, normal.key, roof.datumX(), roof.datumZ(), normal.area,
                normal.axisX, normal.axisZ, normal.shared, normal.facadeColor);
    }

    private static TowerFacets supportingRoof(Part own, Part support) {
        if (support == null) return null;
        TowerFacets roof = CityTowerSkin.active(support.b);
        if (roof == null) return null;
        // The core is convex. Vertices touching the perimeter still have support.
        double[] ring = own.b.rings().getFirst();
        for (int i = 0; i < ring.length; i += 2)
            if (!roof.covers(ring[i], ring[i+1])) return null;
        return roof;
    }

    private Member ordinary(Part own, Part whole) {
        Part host = host(whole);
        if (host != null) {
            Component group = component(host);
            boolean joined = group.anchor != null;
            Part anchor = joined ? group.anchor : host;
            if (whole.depth <= SLENDER && whole.b.height() > host.b.height())
                return new Member(Role.SPIRE, own.id(), anchor.datumX(), anchor.datumZ(), own.area,
                        anchor.axisX, anchor.axisZ, null);
            // A mast only borrows ground. For other nested parts, an untagged host or anchor
            // cannot hide a conflicting parent elsewhere in the host's group.
            String parent = joined ? group.parentId : host.parentId;
            if (group.conflict || conflicts(whole.parentId, parent)) return null;
            boolean same = whole.colour.equals(joined ? group.colour : host.colour);
            boolean inherits = whole.colour.isEmpty() && !parent.isEmpty() && parent.equals(whole.parentId);
            if (joined && (same || inherits))
                return new Member(Role.JOINED, anchor.id(), anchor.datumX(), anchor.datumZ(), group.area,
                        anchor.axisX, anchor.axisZ, null, group.facadeColor(own));
            // A part in its tower's colour takes the tower's own look; another colour, one look per colour.
            long key = same ? anchor.id() : mix(anchor.id() ^ whole.colour.hashCode());
            return new Member(Role.NESTED, key, anchor.datumX(), anchor.datumZ(), own.area,
                    anchor.axisX, anchor.axisZ, null);
        }
        Component group = component(whole);
        if (group.anchor == null) return null;
        Part anchor = group.anchor;
        return new Member(Role.JOINED, anchor.id(), anchor.datumX(), anchor.datumZ(), group.area,
                anchor.axisX, anchor.axisZ, shared(own, whole, group), group.facadeColor(own));
    }

    /** The complete footprint behind a piece clipped at a source tile edge: the largest matching one, or null. */
    private Part canonical(Part piece) {
        return match(piece, false).whole;
    }

    private record Match(Part whole, Part support) {}

    // Reuse the canonical search. Check the full equipment outline only once, against
    // a unique candidate. No new window lookups or pairwise polygon comparisons.
    private Match match(Part piece, boolean equipment) {
        Part best = null, support = null;
        boolean ambiguous = false;
        for (Part p : context(piece.minX, piece.minZ, piece.maxX, piece.maxZ)) {
            Building a = p.b, b = piece.b;
            if (equipment && a.shape() != null && a.shape().facets() != null && a.height() <= b.base()
                    && a.shape().facets().core().id() == p.id() && within(piece, p)) {
                ambiguous |= support != null;
                support = p;
            }
            if (a.height() != b.height() || a.base() != b.base() || !p.colour.equals(piece.colour)
                    || !p.parentId.equals(piece.parentId)) continue;
            if (!within(piece, p)) continue;
            if (best == null || p.area > best.area || p.area == best.area && p.id() < best.id()) best = p;
        }
        return new Match(best, ambiguous ? null : support);
    }

    /** The largest tower whose footprint holds this part, or null. */
    private Part host(Part part) {
        Part best = null;
        double cx = (part.minX + part.maxX) / 2, cz = (part.minZ + part.maxZ) / 2;
        for (Part p : context(part.minX, part.minZ, part.maxX, part.maxZ)) {
            if (p.id() == part.id() || p.area < part.area * SMALLER || !within(part, p)) continue;
            if (!inside(p.b.rings(), cx, cz)) continue;
            if (best == null || p.area > best.area || p.area == best.area && p.id() < best.id()) best = p;
        }
        if (best == null) return null;
        Part whole = canonical(best);
        return whole == null ? best : whole;
    }

    /**
     * The parts joined through shared walls. Implausibly large groups stay separate.
     * Every member reaches the same set of parts.
     */
    private Component component(Part start) {
        var key = CityBuildingKey.of(start.b, v5);
        Component cached = components.get(key);
        if (cached != null) return cached;
        Map<Long, Part> found = new TreeMap<>();
        found.put(start.id(), start);
        ArrayDeque<Part> queue = new ArrayDeque<>();
        queue.add(start);
        double minX = start.minX, maxX = start.maxX, minZ = start.minZ, maxZ = start.maxZ;
        boolean bounded = true;
        search:
        while (!queue.isEmpty()) {
            Part n = queue.remove();
            for (Part c : context(n.minX, n.minZ, n.maxX, n.maxZ)) {
                if (found.containsKey(c.id()) || !touching(n, c) || !joins(n, c)) continue;
                Part k = canonical(c);
                if (k == null) k = c;
                if (found.putIfAbsent(k.id(), k) != null) continue;
                queue.add(k);
                minX = Math.min(minX, k.minX); maxX = Math.max(maxX, k.maxX);
                minZ = Math.min(minZ, k.minZ); maxZ = Math.max(maxZ, k.maxZ);
                if (found.size() > MAX_PARTS || maxX - minX > MAX_SPAN || maxZ - minZ > MAX_SPAN) {
                    bounded = false;
                    break search;
                }
            }
        }
        Component made = bounded && found.size() > 1 ? group(found) : SINGLE;
        // A different starting window may see a different copy of a neighbour with the
        // same ID. Only publish the component we actually searched for in V5.
        if (v5 || !bounded) components.put(key, made);
        else for (Part part : found.values()) components.put(CityBuildingKey.of(part.b, false), made);
        return made;
    }

    // Check the entire connected component before caching any join. Otherwise a part with a
    // missing ID or colour could connect two contradictory ends, and the first lookup would win.
    private static Component group(Map<Long, Part> found) {
        Part anchor = null;
        double area = 0;
        String parent = "", colour = "";
        for (Part p : found.values()) {
            if (conflicts(parent, p.parentId) || conflicts(colour, p.colour)) return CONFLICT;
            if (!p.parentId.isEmpty()) parent = p.parentId;
            if (!p.colour.isEmpty()) colour = p.colour;
            area += p.area;
            if (anchor == null || p.b.height() > anchor.b.height()) anchor = p;
        }
        return new Component(anchor, List.copyOf(found.values()), area, parent, colour, false);
    }

    private static boolean conflicts(String a, String b) {
        return !a.isEmpty() && !b.isEmpty() && !a.equals(b);
    }

    /** A matching parent or colour, compatible evidence, the same base and a real shared wall. */
    private static boolean joins(Part a, Part b) {
        if (a.id() > b.id()) return joins(b, a);
        if (a.b.base() != b.b.base() || conflicts(a.parentId, b.parentId) || conflicts(a.colour, b.colour)) return false;
        boolean siblings = !a.parentId.isEmpty() && a.parentId.equals(b.parentId);
        if (!siblings && (a.colour.isEmpty() || !a.colour.equals(b.colour))) return false;
        if (within(a, b) || within(b, a)) return false;
        double run = 0, fit = 0;
        for (double[] ring : a.b.rings()) for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
            for (double[] other : b.b.rings()) for (int k = 0, l = other.length - 2; k < other.length; l = k, k += 2) {
                double[] o = overlap(a.b.rings(), ring, j, i, b.b.rings(), other, l, k);
                if (o == null) continue;
                double shorter = Math.min(Math.hypot(ring[i]-ring[j], ring[i+1]-ring[j+1]),
                        Math.hypot(other[k]-other[l], other[k+1]-other[l+1]));
                run += o[1] - o[0];
                fit = Math.max(fit, (o[1] - o[0]) / shorter);
            }
        return run >= RUN && fit >= FIT;
    }

    /** For each edge of this footprint, the runs that are interior walls against the other joined parts. */
    private static double[][][] shared(Part own, Part whole, Component group) {
        List<double[]> rings = own.b.rings();
        double[][][] result = null;
        for (int r = 0; r < rings.size(); r++) {
            double[] ring = rings.get(r);
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                double[] runs = null;
                for (Part p : group.parts) {
                    if (p.id() == whole.id()) continue;
                    for (double[] other : p.b.rings()) for (int k = 0, l = other.length - 2; k < other.length; l = k, k += 2) {
                        double[] o = overlap(rings, ring, j, i, p.b.rings(), other, l, k);
                        if (o == null) continue;
                        int n = runs == null ? 0 : runs.length;
                        runs = runs == null ? new double[3] : java.util.Arrays.copyOf(runs, n + 3);
                        runs[n] = o[0];
                        runs[n + 1] = o[1];
                        runs[n + 2] = p.b.height();
                    }
                }
                if (runs == null) continue;
                if (result == null) result = new double[rings.size()][][];
                if (result[r] == null) result[r] = new double[ring.length / 2][];
                result[r][i / 2] = runs;
            }
        }
        return result;
    }

    /**
     * Where edge (j → i) of {@code ring} and edge (l → k) of {@code other} are one wall with the two
     * interiors on opposite sides: from and to, in blocks along the first edge. Otherwise null.
     */
    private static double[] overlap(List<double[]> rings, double[] ring, int j, int i,
                                    List<double[]> others, double[] other, int l, int k) {
        double px = ring[j], pz = ring[j+1], dx = ring[i] - px, dz = ring[i+1] - pz;
        double length = Math.hypot(dx, dz);
        double qx = other[l], qz = other[l+1], ex = other[k] - qx, ez = other[k+1] - qz;
        double span = Math.hypot(ex, ez);
        if (length < .5 || span < .5) return null;
        dx /= length; dz /= length;
        if (Math.abs(dx * ez - dz * ex) / span > SINE) return null;
        double near = Math.abs((qx - px) * dz - (qz - pz) * dx);
        double far = Math.abs((other[k] - px) * dz - (other[k+1] - pz) * dx);
        if (near > GAP || far > GAP) return null;
        double s0 = (qx - px) * dx + (qz - pz) * dz, s1 = (other[k] - px) * dx + (other[k+1] - pz) * dz;
        double from = Math.max(0, Math.min(s0, s1)), to = Math.min(length, Math.max(s0, s1));
        if (to - from < .5) return null;
        double mx = px + dx * (from + to) / 2, mz = pz + dz * (from + to) / 2;
        double ax = mx - dz * PROBE, az = mz + dx * PROBE, bx = mx + dz * PROBE, bz = mz - dx * PROBE;
        boolean ownA = inside(rings, ax, az), ownB = inside(rings, bx, bz);
        boolean otherA = inside(others, ax, az), otherB = inside(others, bx, bz);
        boolean opposite = ownA && !ownB && otherB && !otherA || ownB && !ownA && otherA && !otherB;
        return opposite ? new double[]{from, to} : null;
    }

    // CityBuilding's mixer, kept here so grouping needs no block registry.
    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    /** Whether {@code inner}'s box lies in {@code outer}'s, give or take a block. */
    private static boolean within(Part inner, Part outer) {
        return inner.minX >= outer.minX - NEST && inner.maxX <= outer.maxX + NEST
                && inner.minZ >= outer.minZ - NEST && inner.maxZ <= outer.maxZ + NEST;
    }

    private static boolean touching(Part a, Part b) {
        double reach = GAP + .5;
        return a.minX <= b.maxX + reach && b.minX <= a.maxX + reach && a.minZ <= b.maxZ + reach && b.minZ <= a.maxZ + reach;
    }

    /** Even-odd test over every ring, as {@link CityBuilding#sample} does. */
    static boolean inside(List<double[]> rings, double x, double z) {
        boolean in = false;
        for (double[] ring : rings)
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                double pz = ring[j+1], dz = ring[i+1] - pz;
                if ((pz > z) != (ring[i+1] > z) && x < ring[j] + (z - pz) * (ring[i] - ring[j]) / dz) in = !in;
            }
        return in;
    }

    /** Tower parts near a box, from the fixed windows that cover it. */
    private List<Part> context(double minX, double minZ, double maxX, double maxZ) {
        int reach = (int) Math.ceil(GAP + NEST + 1);
        int x0 = Math.floorDiv((int) Math.floor(minX) - reach, WINDOW), x1 = Math.floorDiv((int) Math.ceil(maxX) + reach, WINDOW);
        int z0 = Math.floorDiv((int) Math.floor(minZ) - reach, WINDOW), z1 = Math.floorDiv((int) Math.ceil(maxZ) + reach, WINDOW);
        if (x1 - x0 >= MAX_WINDOWS || z1 - z0 >= MAX_WINDOWS) return List.of();
        if (x0 == x1 && z0 == z1) return window(x0, z0);
        Map<Long, Part> parts = new LinkedHashMap<>();
        for (int wz = z0; wz <= z1; wz++) for (int wx = x0; wx <= x1; wx++)
            for (Part p : window(wx, wz)) parts.putIfAbsent(p.id(), p);
        return List.copyOf(parts.values());
    }

    private List<Part> window(int wx, int wz) {
        long key = ((long) wx << 32) ^ (wz & 0xffffffffL);
        List<Part> cached = windows.get(key);
        if (cached != null) return cached;
        List<Part> parts = new ArrayList<>();
        for (Building b : source.buildings(wx * WINDOW, wz * WINDOW, WINDOW)) {
            if (!eligible(b)) continue;
            Part p = part(b);
            if (p != null) parts.add(p);
        }
        List<Part> made = List.copyOf(parts);
        List<Part> raced = windows.putIfAbsent(key, made);
        return raced == null ? made : raced;
    }

    /** Box, area, and CityBuilding's own axis and half depth. */
    private static Part part(Building b) {
        double[] outline = b.rings().getFirst();
        if (outline.length < 6) return null;
        double minX = outline[0], maxX = minX, minZ = outline[1], maxZ = minZ, longest = -1, ax = 1, az = 0;
        for (int i = 0, j = outline.length - 2; i < outline.length; j = i, i += 2) {
            double x = outline[i], z = outline[i+1];
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
            double d = Math.hypot(x - outline[j], z - outline[j+1]);
            if (d > longest && d > 0) {
                longest = d;
                ax = (x - outline[j]) / d;
                az = (z - outline[j+1]) / d;
            }
        }
        double from = Double.POSITIVE_INFINITY, to = -from;
        for (int i = 0; i < outline.length; i += 2) {
            double v = ax * outline[i+1] - az * outline[i];
            from = Math.min(from, v);
            to = Math.max(to, v);
        }
        double area = 0;
        for (double[] ring : b.rings()) {
            double twice = 0;
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) twice += ring[j] * ring[i+1] - ring[i] * ring[j+1];
            area += ring == outline ? Math.abs(twice) / 2 : -Math.abs(twice) / 2;
        }
        var details = b.details();
        String parent = details == null ? "" : details.parentId().trim();
        String colour = b.colour().trim();
        if (colour.isEmpty() && details != null) colour = details.facadeColor().trim();
        return new Part(b, minX, maxX, minZ, maxZ, Math.max(0, area), ax, az, Math.max(1, (to - from) / 2),
                parent, colour.toLowerCase(Locale.ROOT));
    }
}
