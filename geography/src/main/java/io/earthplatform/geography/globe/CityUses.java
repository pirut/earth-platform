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
    record Poi(int x, int y, CityUse use) {}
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

    CityUses(List<Poi> points, List<Zone> zones) {
        for (Poi p : points) pois.computeIfAbsent(bin(p.x >> BIN, p.y >> BIN), k -> new ArrayList<>(2)).add(p);
        this.zones = List.copyOf(zones);
    }

    /**
     * The use of one whole building. Every piece that owns part of the footprint contributes its tile's evidence, and
     * a point repeated in two tiles' overlap counts once, so the answer doesn't depend on which piece was found first.
     * Points inside the footprint decide by count, then the land it stands on, then its size; ties take the
     * earlier {@link CityUse}.
     */
    static CityUse of(List<Piece> found, long squareMetres, int height, int base) {
        List<Piece> pieces = found.stream().filter(Piece::owns).toList();
        if (pieces.isEmpty()) pieces = found;
        record Seen(long x, long y, CityUse use) {}
        Set<Seen> seen = new HashSet<>();
        int[] votes = new int[CityUse.values().length];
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
                        if (contains(shape.rings, p.x - dx, p.y - dy)
                                && seen.add(new Seen(world(source.tx, p.x), world(source.ty, p.y), p.use))) votes[p.use.ordinal()]++;
            }
        }
        CityUse best = CityUse.UNKNOWN;
        for (CityUse use : CityUse.values()) if (votes[use.ordinal()] > votes[best.ordinal()]) best = use;
        if (best != CityUse.UNKNOWN) return best;
        double x = (west + east) / 2, y = (north + south) / 2;
        for (Piece source : pieces) for (Zone zone : source.uses.zones)
            if (zone.use.ordinal() < best.ordinal() && contains(zone.rings, x - world(source.tx, 0), y - world(source.ty, 0))) best = zone.use;
        return best != CityUse.UNKNOWN ? best : CityUse.fallback(squareMetres, height, base);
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
