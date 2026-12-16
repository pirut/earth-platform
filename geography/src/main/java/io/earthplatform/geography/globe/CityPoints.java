package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.geography.globe.CityTile.Building;

import java.awt.Rectangle;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.io.IOException;
import java.util.*;

/** Temporary POI bins for one urban tile. Only unambiguous, individual footprint matches survive decoding. */
final class CityPoints {
    private static final int SHIFT = 6, SIDE = CityTile.EXTENT >> SHIFT;
    private static final int LIMIT = 32768;
    // OpenFreeMap also uses town_hall for community centres and library for bookshops.
    private static final Set<String> CIVIC_SUBCLASSES = Set.of("", "townhall", "town_hall", "courthouse",
            "library", "museum", "theatre", "opera_house");
    private final Point[] bins = new Point[SIDE * SIDE];
    private int count;
    private boolean hasCandidate, hasRuins, hasShop;
    // A missing point or ambiguous dictionary can hide a tenant. Only suppress the new optional clue.
    boolean ambiguousPoints;
    final boolean v5;

    CityPoints(boolean v5) { this.v5 = v5; }

    private static final class Point {
        final long id;
        final int x, z;
        final Use use;
        final boolean shop;
        final Point next;
        int hits;
        Building alone;

        Point(long id, int x, int z, Use use, boolean shop, Point next) {
            this.id = id;
            this.x = x;
            this.z = z;
            this.use = use;
            this.shop = shop;
            this.next = next;
        }
    }

    void read(CityTile.Reader geometry, long id, Use use, String sub, boolean shop) {
        if (++count > LIMIT) return;
        // Only a single MoveTo is a label. An unreadable listing could hide a second occupant.
        long x, z;
        try {
            if (geometry.integer() != 9) { count = LIMIT + 1; return; }
            x = geometry.signed();
            z = geometry.signed();
            if (geometry.more()) { count = LIMIT + 1; return; }
        } catch (IOException malformed) {
            count = LIMIT + 1;
            return;
        }
        if (x < 0 || z < 0 || x >= CityTile.EXTENT || z >= CityTile.EXTENT) return;
        if (use == Use.CIVIC && !CIVIC_SUBCLASSES.contains(sub)) use = Use.OTHER;
        hasRuins |= use == Use.RUINS;
        hasCandidate |= use == Use.WORSHIP || use == Use.CIVIC || hasRuins;
        hasShop |= shop;
        int bin = ((int) z >> SHIFT) * SIDE + ((int) x >> SHIFT);
        bins[bin] = new Point(id, (int) x, (int) z, use, shop, bins[bin]);
    }

    private static double area(Building building, double metres) {
        double area = 0;
        for (int[] ring : building.rings()) {
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
                area += (double) ring[j] * ring[i+1] - (double) ring[i] * ring[j+1];
        }
        return area * (.5 * metres * metres);
    }

    record Shop(int x, int z) {
        boolean fits(Building building, double metres) {
            double area = area(building, metres);
            if (area < 38 || area > 500) return false;
            double inset = .8 / metres;
            return CityStructures.path(building.rings()).contains(x - inset, z - inset, 2 * inset, 2 * inset);
        }
    }

    record Match(Use use, int x, int z) {
        // Require room around the label and a plausible footprint at the local map scale.
        Use fit(Building building, double metres) {
            double area = area(building, metres);
            if (use == Use.RUINS) {
                if (area < 50 || area > 10000) return null;
            } else if (area < (use == Use.WORSHIP ? 200 : 500) || area > 12000) return null;
            var floor = CityStructures.path(building.rings());
            double inset = 3 / metres;
            if (use == Use.RUINS) {
                // Estimate the mean width along the longer axis. Keep a quarter of that width
                // clear around the label, with a one-metre minimum even on narrow walls.
                var box = floor.getBounds();
                double width = area / (Math.max(box.width, box.height) * metres);
                inset = Math.clamp(width / 4, 1, 2) / metres;
            }
            return floor.contains(x - inset, z - inset, 2 * inset, 2 * inset)
                    ? use : null;
        }
    }

    Map<Building, Match> match(CityTile tile) {
        // A merged MVT ID identifies no single building. Keep exact IDs (including hidden outlines)
        // authoritative even when their label lies outside the polygon.
        Set<Long> seen = new HashSet<>();
        for (var group : List.of(tile.buildings, tile.outlines)) for (Building b : group) {
            long id = b.sourceId();
            // A shared ID cannot assign a use, but OTHER still vetoes inferred architecture.
            Use use = tile.uses.get(id);
            if (use != null && !seen.add(id) && use != Use.OTHER) tile.uses.remove(id);
        }
        boolean checkShops = hasShop && !ambiguousPoints;
        if ((!hasCandidate && !checkShops) || count > LIMIT) return Map.of();

        // Include clipped lots and upper floors so a tower over a podium vetoes the match. A partial scan cannot
        // establish uniqueness, so discard all spatial matches on budget exhaustion.
        int budget = 2_000_000;
        for (Building b : tile.buildings) {
            int left = CityTile.EXTENT, top = left, right = 0, bottom = 0, vertices = 0;
            for (int[] ring : b.rings()) {
                vertices += ring.length / 2;
                for (int i = 0; i < ring.length; i += 2) {
                    left = Math.min(left, ring[i]); right = Math.max(right, ring[i]);
                    top = Math.min(top, ring[i+1]); bottom = Math.max(bottom, ring[i+1]);
                }
            }
            Path2D floor = null;
            Point only = null;
            int occupants = 0;
            for (int z = Math.max(0, top >> SHIFT); z <= Math.min(SIDE - 1, bottom >> SHIFT); z++) {
                for (int x = Math.max(0, left >> SHIFT); x <= Math.min(SIDE - 1, right >> SHIFT); x++) {
                    if (--budget < 0) return Map.of();
                    for (Point p = bins[z * SIDE + x]; p != null; p = p.next) {
                        if (--budget < 0) return Map.of();
                        if (p.x < left || p.x > right || p.z < top || p.z > bottom) continue;
                        if ((budget -= vertices) < 0) return Map.of();
                        if (floor == null) floor = CityStructures.path(b.rings());
                        if (!floor.contains(p.x, p.z)) continue;
                        p.hits++;
                        only = p;
                        occupants++;
                    }
                }
            }
            if (b.base() == 0 && occupants == 1 && only.use == Use.RUINS && b.height() == 5
                    && !b.pyramid() && !seen.contains(b.sourceId()) && !seen.contains(only.id)
                    && OvertureBuildings.interior(left, top) && OvertureBuildings.interior(right, bottom))
                only.alone = b;
            if (b.base() == 0 && occupants == 1 && (only.use == Use.WORSHIP || only.use == Use.CIVIC)
                    && (!seen.contains(only.id) || only.id == b.sourceId())
                    && !tile.uses.containsKey(b.sourceId()) && !b.pyramid()
                    && left > 0 && top > 0 && right < CityTile.EXTENT && bottom < CityTile.EXTENT
                    && b.height() >= 5 && b.height() <= 24) only.alone = b;
            if (checkShops && occupants == 1 && only.shop && b.base() == 0 && b.height() <= 24
                    && !b.pyramid() && b.rings().size() == 1
                    && OvertureBuildings.interior(left, top) && OvertureBuildings.interior(right, bottom)) {
                Use use = tile.uses.get(b.sourceId());
                if (use == null || use == Use.OTHER) only.alone = b;
            }
        }
        Map<Building, Match> result = hasCandidate ? new IdentityHashMap<>() : Map.of();
        Map<Building, Shop> shops = null;
        for (Point head : bins) for (Point p = head; p != null; p = p.next) {
            if (p.hits != 1 || p.alone == null) continue;
            if (p.shop) {
                if (shops == null) shops = new IdentityHashMap<>();
                shops.put(p.alone, new Shop(p.x, p.z));
            } else result.put(p.alone, new Match(p.use, p.x, p.z));
        }
        if (shops != null) tile.shops = excludeParents(tile, shops);
        if (!hasCandidate) return result;
        if (hasRuins) excludeOverlaps(tile, result);
        return Collections.unmodifiableMap(result);
    }

    // Charge every possible check before the first removal. A hidden parent must veto its tenants
    // before CityTile prunes outlines, independent of iteration order or the main match budget.
    private static Map<Building, Shop> excludeParents(CityTile tile, Map<Building, Shop> shops) {
        long vertices = 0;
        for (Building parent : tile.outlines)
            for (int[] ring : parent.rings()) vertices += ring.length / 2;
        if (vertices * shops.size() > 2_000_000) return Map.of();
        for (Building parent : tile.outlines) {
            int left = CityTile.EXTENT, top = left, right = 0, bottom = 0;
            int[] shell = parent.rings().getFirst();
            for (int i = 0; i < shell.length; i += 2) {
                left = Math.min(left, shell[i]); right = Math.max(right, shell[i]);
                top = Math.min(top, shell[i+1]); bottom = Math.max(bottom, shell[i+1]);
            }
            Path2D floor = null;
            for (var it = shops.values().iterator(); it.hasNext();) {
                Shop p = it.next();
                if (p.x < left || p.x > right || p.z < top || p.z > bottom) continue;
                if (floor == null) floor = CityStructures.path(parent.rings());
                if (floor.contains(p.x, p.z)) it.remove();
            }
            if (shops.isEmpty()) return Map.of();
        }
        return Collections.unmodifiableMap(shops);
    }

    // A label may miss an overlapping roof, hidden parent or monument. Keep the bounds
    // veto unless both lots independently qualified for a ruins label.
    private static void excludeOverlaps(CityTile tile, Map<Building, Match> result) {
        Map<Building, Rectangle> ruins = new IdentityHashMap<>();
        result.forEach((b, match) -> {
            if (match.use == Use.RUINS) ruins.put(b, CityStructures.path(b.rings()).getBounds());
        });
        if (ruins.isEmpty()) return;
        if ((long) ruins.size() * (tile.buildings.size() + tile.outlines.size()) > 2_000_000) {
            ruins.keySet().forEach(result::remove);
            return;
        }
        Set<Building> checked = Collections.newSetFromMap(new IdentityHashMap<>());
        int comparisons = 512;
        for (var group : List.of(tile.buildings, tile.outlines)) for (Building b : group) {
            var floor = CityStructures.path(b.rings());
            var box = floor.getBounds();
            for (var ruin : ruins.entrySet()) {
                Building other = ruin.getKey();
                if (other == b || !box.intersects(ruin.getValue())) continue;
                // Bound both the number of intersections and the complexity of each input.
                // Area discards shared edges, but retains even a thin strip of shared floor.
                if (ruins.containsKey(b) && simpleLot(b) && simpleLot(other)) {
                    if (checked.contains(other)) continue;
                    if (--comparisons < 0) {
                        ruins.keySet().forEach(result::remove);
                        return;
                    }
                    Area overlap = new Area(floor);
                    overlap.intersect(new Area(CityStructures.path(other.rings())));
                    if (overlap.isEmpty()) continue;
                    result.remove(b);
                }
                result.remove(other);
            }
            if (ruins.containsKey(b)) checked.add(b);
        }
    }

    private static boolean simpleLot(Building b) {
        return b.rings().size() == 1 && b.rings().getFirst().length <= 48;
    }
}
