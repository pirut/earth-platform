package io.earthplatform.geography.globe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.earthplatform.geography.globe.CityTile.EXTENT;

/** The points of interest and land use of one city tile, in its own integer grid, and the rule that reads a building's use from them. */
final class CityUses {
    /** {@code whole} marks a use that names the whole building, see {@link CityUse#whole}. An unknown use only says that something stands, see {@link CityUse#stands}. */
    record Poi(int x, int y, CityUse use, boolean whole, CityKind kind) {}
    /** What a building is used for, and what exactly it is. */
    record Found(CityUse use, CityKind kind) {
        private Found(CityUse use) { this(use, CityKind.NONE); }
    }
    record Zone(List<int[]> rings, CityUse use) {}
    /** A footprint as one tile maps it. A building on a tile edge has a piece in each tile it reaches. */
    record Piece(int tx, int ty, List<int[]> rings, CityUses uses) {
        /** Whether the piece covers ground of its own tile, not only the overlap it repeats from a neighbour. */
        private boolean owns() {
            int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
            bounds(rings, b);
            return b[0] < EXTENT && b[2] > 0 && b[1] < EXTENT && b[3] > 0;
        }
    }

    static final CityUses EMPTY = new CityUses(List.of(), List.of());
    private static final int BIN = 8;
    private final Map<Long, List<Poi>> pois = new HashMap<>();
    private final List<Zone> zones;
    /** West, north, east and south of each zone, to pass over most of them without reading their outlines. */
    private final int[][] zoneBounds;

    CityUses(List<Poi> points, List<Zone> zones) {
        for (Poi p : points) pois.computeIfAbsent(bin(p.x >> BIN, p.y >> BIN), k -> new ArrayList<>(2)).add(p);
        this.zones = List.copyOf(zones);
        zoneBounds = new int[zones.size()][];
        for (int i = 0; i < zoneBounds.length; i++) {
            zoneBounds[i] = new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
            bounds(zones.get(i).rings, zoneBounds[i]);
        }
    }

    /** The land use at a point of this tile's grid, or {@code best} if that comes earlier. */
    private CityUse land(double x, double y, CityUse best) {
        for (int i = 0; i < zoneBounds.length; i++) {
            int[] b = zoneBounds[i];
            if (x < b[0] || y < b[1] || x > b[2] || y > b[3]) continue;
            Zone zone = zones.get(i);
            if (zone.use.ordinal() < best.ordinal() && contains(zone.rings, x, y)) best = zone.use;
        }
        return best;
    }

    /**
     * The use of one whole building. Every piece that owns part of the footprint contributes its tile's evidence, and
     * a point repeated in two tiles' overlap counts once, so the answer doesn't depend on which piece was found first.
     * Points inside the footprint decide by count, then the land it stands on, then its size; ties take the
     * earlier {@link CityUse}. Points that name the whole building are counted alone if there are any, so a hotel stays a
     * hotel however many bars it holds. A point of ruins counts only if the building can be one ({@code fallen}), and
     * nothing in it says that it stands. What exactly the building is the points that decided its use say, again by count.
     */
    static Found of(List<Piece> found, long squareMetres, int height, int base, boolean fallen) {
        List<Piece> pieces = found.stream().filter(Piece::owns).toList();
        if (pieces.isEmpty()) pieces = found;
        record Seen(long x, long y, CityUse use, boolean whole) {}
        Set<Seen> seen = new HashSet<>();
        // Apart from those, so that two shops in one place are still one vote for a shop.
        Set<Poi> named = new HashSet<>();
        int[] votes = new int[CityUse.values().length], wholeVotes = votes.clone();
        boolean ruins = false, stands = false;
        Piece first = pieces.getFirst();
        double west = Double.MAX_VALUE, north = west, east = -west, south = -west;
        for (Piece shape : pieces) {
            int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
            bounds(shape.rings, b);
            west = Math.min(west, world(shape.tx, b[0]));
            north = Math.min(north, world(shape.ty, b[1]));
            east = Math.max(east, world(shape.tx, b[2]));
            south = Math.max(south, world(shape.ty, b[3]));
            for (Piece source : pieces) {
                // The footprint piece in the evidence tile's grid.
                int dx = (shape.tx - source.tx) * EXTENT, dy = (shape.ty - source.ty) * EXTENT;
                for (int i = b[0] + dx >> BIN; i <= b[2] + dx >> BIN; i++) for (int j = b[1] + dy >> BIN; j <= b[3] + dy >> BIN; j++)
                    for (Poi p : source.uses.pois.getOrDefault(bin(i, j), List.of()))
                        if (contains(shape.rings, p.x - dx, p.y - dy) && named.add(new Poi(p.x + (source.tx - first.tx) * EXTENT, p.y + (source.ty - first.ty) * EXTENT, p.use, p.whole, p.kind))
                                && seen.add(new Seen(world(source.tx, p.x), world(source.ty, p.y), p.use, p.whole))) {
                            if (p.use == CityUse.RUINS) ruins = true;
                            else if (p.use == CityUse.UNKNOWN) stands = true;
                            else (p.whole ? wholeVotes : votes)[p.use.ordinal()]++;
                        }
            }
        }
        CityUse best = most(wholeVotes);
        boolean whole = best != CityUse.UNKNOWN;
        if (!whole) best = most(votes);
        if (best != CityUse.UNKNOWN) return new Found(best, kind(named, best, whole));
        if (ruins && fallen && !stands) return new Found(CityUse.RUINS);
        double x = (west + east) / 2, y = (north + south) / 2;
        for (Piece source : pieces) best = source.uses.land(x - world(source.tx, 0), y - world(source.ty, 0), best);
        return new Found(best != CityUse.UNKNOWN ? best : CityUse.fallback(squareMetres, height, base));
    }

    /** The kind most of the points that decided a use have. One with rooms of its own goes before any number of others. */
    private static CityKind kind(Set<Poi> points, CityUse use, boolean whole) {
        int[] votes = new int[CityKind.values().length];
        for (Poi p : points) if (p.use == use && p.whole == whole) votes[p.kind.ordinal()]++;
        CityKind best = CityKind.OTHER;
        int most = 0;
        for (CityKind kind : CityKind.values()) if (kind.ordinal() < CityKind.OTHER.ordinal() && votes[kind.ordinal()] > most) most = votes[(best = kind).ordinal()];
        return best;
    }

    private static CityUse most(int[] votes) {
        CityUse best = CityUse.UNKNOWN;
        for (CityUse use : CityUse.values()) if (votes[use.ordinal()] > votes[best.ordinal()]) best = use;
        return best;
    }

    private static long bin(int x, int y) { return (long) x << 32 ^ (y & 0xffffffffL); }
    private static long world(int tile, int at) { return (long) tile * EXTENT + at; }

    private static void bounds(List<int[]> rings, int[] b) {
        for (int[] ring : rings) for (int i = 0; i < ring.length; i += 2) {
            b[0] = Math.min(b[0], ring[i]);
            b[1] = Math.min(b[1], ring[i + 1]);
            b[2] = Math.max(b[2], ring[i]);
            b[3] = Math.max(b[3], ring[i + 1]);
        }
    }

    private static boolean contains(List<int[]> rings, double x, double y) {
        boolean inside = false;
        for (int[] r : rings) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            if (r[i + 1] > y != r[j + 1] > y
                    && x < r[j] + (y - r[j + 1]) * (r[i] - r[j]) / (r[i + 1] - r[j + 1])) inside = !inside;
        return inside;
    }
}
