package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.geography.globe.CityTile.Building;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.*;

/** Match evidence in the source tile before projecting, clipping a query, or caching a building. */
final class CityStructures {
    private CityStructures() {}

    record Part(Use use, int x, int z, double radius) {
        Part(Use use) { this(use, 0, 0, 0); }
    }

    static Use use(String kind, String sub) {
        if (kind.equals("library") && sub.equals("books")) return Use.OTHER;
        return switch (kind) {
            case "place_of_worship", "church", "cathedral", "mosque", "synagogue", "temple" -> Use.WORSHIP;
            case "town_hall", "townhall", "courthouse", "library", "museum", "theatre", "opera_house" -> Use.CIVIC;
            case "industrial", "factory", "warehouse", "hangar", "works" -> Use.SHED;
            case "attraction", "tourism" -> Use.ATTRACTION;
            case "public_building", "government", "culture", "industry" -> switch (sub) {
                case "town_hall", "townhall", "courthouse", "library", "museum", "theatre" -> Use.CIVIC;
                case "industrial", "factory", "warehouse", "hangar", "works" -> Use.SHED;
                default -> Use.OTHER;
            };
            default -> Use.OTHER;
        };
    }

    private record Round(Building building, double x, double z, double diameter) {
        boolean aligned(Round other) {
            return Math.hypot(other.x - x, other.z - z) <= diameter * .09;
        }
    }

    private record Outline(int[] ring) {
        // Both outer rings are clockwise. Canonicalize their starting vertex only.
        Outline {
            int start = 0;
            for (int i = 2; i < ring.length; i += 2) {
                if (ring[i] < ring[start] || ring[i] == ring[start] && ring[i+1] < ring[start+1]) start = i;
            }
            if (start > 0) {
                int[] copy = new int[ring.length];
                System.arraycopy(ring, start, copy, 0, ring.length - start);
                System.arraycopy(ring, 0, copy, ring.length - start, start);
                ring = copy;
            }
        }
        @Override public int hashCode() { return Arrays.hashCode(ring); }
        @Override public boolean equals(Object o) { return o instanceof Outline a && Arrays.equals(a.ring, ring); }
    }

    // A hidden parent can include porticos and annexes split off from the visible hall.
    // Most directed edges must agree on both rings. Neighbours traverse a party wall in opposite directions.
    private record Edge(int x, int z, int endX, int endZ) {}
    private record Boundary(Set<Edge> edges, long area, Building building) {
        static Boundary of(Building building) {
            int[] ring = building.rings().getFirst();
            Set<Edge> edges = new HashSet<>();
            long area = 0;
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                edges.add(new Edge(ring[j], ring[j+1], ring[i], ring[i+1]));
                area += (long)ring[j] * ring[i+1] - (long)ring[j+1] * ring[i];
            }
            return new Boundary(edges, area, building);
        }

        boolean matches(Boundary hall) {
            // The principal part fills most of the parent. Allow slight excess from tile simplification.
            if (hall.area < area * .75 || hall.area > area * 1.02) return false;
            int shared = 0;
            for (Edge e : hall.edges) if (edges.contains(e)) shared++;
            return shared >= 8 && shared * 3 >= 2 * Math.max(edges.size(), hall.edges.size());
        }
    }

    static Map<Building, Part> classify(CityTile tile, int ty) {
        if (tile.uses.isEmpty() && tile.industrial.isEmpty() && tile.matches.isEmpty()) return Map.of();
        double mercator = (1 - 2 * (ty + .5) / CityTiles.SIDE) * Math.PI;
        double metres = 2 * Math.PI * MercatorGrid.RADIUS / (CityTiles.SIDE * CityTile.EXTENT) / Math.cosh(mercator);
        Map<Building, Part> result = new IdentityHashMap<>();
        Set<Outline> outlines = new HashSet<>();
        List<Boundary> parents = new ArrayList<>();
        for (Building hidden : tile.outlines) {
            int[] ring = hidden.rings().getFirst();
            outlines.add(new Outline(ring));
            if (hidden.rings().size() == 1 && ring.length >= 16 && ring.length <= 1024 && parents.size() < 32)
                parents.add(Boundary.of(hidden));
        }
        Map<Building, Building> split = new IdentityHashMap<>();
        List<Building> roofs = new ArrayList<>();
        List<Round> rounds = new ArrayList<>();
        List<Building> halls = new ArrayList<>();
        record Zone(Path2D path, int points) {}
        List<Zone> zones = new ArrayList<>();
        for (var rings : tile.industrial) {
            int points = rings.stream().mapToInt(r -> r.length / 2).sum();
            if (points <= 4096 && zones.size() < 256) zones.add(new Zone(path(rings), points));
        }
        int budget = 2_000_000;
        for (Building b : tile.buildings) {
            int[] ring = b.rings().getFirst();
            Use use = tile.uses.get(b.sourceId());
            if (b.base() != 0) {
                if (roofs.size() < 256 && use == null && !b.pyramid() && b.base() >= 12 && b.base() <= 64
                        && b.height() - b.base() <= 12 && b.rings().size() == 1 && ring.length <= 128)
                    roofs.add(b);
                if (rounds.size() < 256 && (use == null || use == Use.ATTRACTION)
                        && b.rings().size() == 1 && ring.length >= 10 && ring.length <= 256) {
                    Round round = round(b, ring);
                    if (round != null) rounds.add(round);
                }
                continue;
            }
            if ((use == null || use == Use.ATTRACTION) && !outlines.isEmpty()
                    && outlines.contains(new Outline(ring))) use = Use.WORSHIP;
            if (!parents.isEmpty() && (use == null || use == Use.ATTRACTION) && !b.pyramid()
                    && b.height() >= 12 && b.height() <= 64 && b.rings().size() == 1
                    && ring.length >= 16 && ring.length <= 1024) {
                Boundary hall = Boundary.of(b);
                for (Boundary parent : parents) if (parent.matches(hall)) {
                    split.put(b, parent.building);
                    use = Use.WORSHIP;
                    break;
                }
            }
            if (use == Use.WORSHIP && b.height() >= 12 && b.height() <= 64
                    && ring.length <= 1024 && b.rings().size() <= 16 && halls.size() < 32) halls.add(b);
            if (b.height() < 5) continue;
            if (use == null && !tile.matches.isEmpty()) {
                CityPoints.Match match = tile.matches.get(b);
                if (match != null) use = match.fit(b, metres);
            }
            if (use == Use.WORSHIP && b.height() <= 64 || use == Use.CIVIC && b.height() <= 34
                    || use == Use.RUINS) {
                result.put(b, new Part(use));
            } else if (b.height() <= 16 && b.rings().size() == 1 && ring.length <= 48
                    && (use == Use.SHED || use == null && !tile.industrial.isEmpty())) {
                if (!broadRectangle(ring, metres, use == Use.SHED)) continue;
                if (use == Use.SHED) result.put(b, new Part(Use.SHED));
                else for (Zone zone : zones) {
                    if (budget < 0 || (budget -= zone.points * ring.length / 2) < 0) break;
                    if (inside(zone.path, ring)) {
                        result.put(b, new Part(Use.SHED));
                        break;
                    }
                }
            }
        }
        matchCrossings(halls, rounds, metres, result);
        for (Building hall : halls) {
            Part seat = matchRoofs(hall, roofs, rounds, metres, result);
            if (seat != null && split.containsKey(hall))
                matchFront(tile, hall, split.get(hall), new Part(Use.NAVE, seat.x, seat.z, seat.radius), result);
        }
        return result;
    }

    // A portico can be split into ground-level wings and a raised span between them.
    // A grouped feature ID alone is insufficient: keep only siblings inside the parent,
    // and require the raised span to share three corners with those wings.
    private static void matchFront(CityTile tile, Building hall, Building parent, Part front,
                                   Map<Building, Part> result) {
        if (hall.sourceId() == 0) return;
        Path2D outline = path(parent.rings());
        record Point(int x, int z) {}
        Set<Point> corners = new HashSet<>();
        List<Building> spans = new ArrayList<>();
        int candidates = 0;
        for (Building b : tile.buildings) {
            if (b.height() != hall.height() || result.containsKey(b) || b.pyramid() || b.rings().size() != 1
                    || tile.uses.containsKey(b.sourceId()) || !b.colour().equals(hall.colour())) continue;
            int[] ring = b.rings().getFirst();
            if (b.base() > 0) {
                if (ring.length == 8 && spans.size() < 64) spans.add(b);
            } else if (b.sourceId() == hall.sourceId() && ring.length <= 64 && corners.size() < 256) {
                if (++candidates > 64) break;
                if (!withinOutline(outline, ring)) continue;
                result.put(b, front);
                for (int i = 0; i < ring.length; i += 2) corners.add(new Point(ring[i], ring[i+1]));
            }
        }
        for (Building span : spans) {
            int[] ring = span.rings().getFirst();
            int shared = 0;
            for (int i = 0; i < ring.length; i += 2)
                if (corners.contains(new Point(ring[i], ring[i+1]))) shared++;
            if (shared >= 3 && withinOutline(outline, ring)) result.put(span, front);
        }
    }

    // A split on a simplified boundary can round to either side of its parent edge.
    private static boolean withinOutline(Path2D outline, int[] ring) {
        for (int i = 0; i < ring.length; i += 2)
            if (!outline.intersects(ring[i] - 1.5, ring[i+1] - 1.5, 3, 3)) return false;
        return true;
    }

    private static Part matchRoofs(Building hall, List<Building> roofs, List<Round> rounds,
                                   double metres, Map<Building, Part> result) {
        if (rounds.isEmpty()) return null;
        if (hall.rings().stream().mapToInt(r -> r.length / 2).sum() > 1024) return null;
        Part anchor = result.get(hall);
        Path2D floor = path(hall.rings());
        Rectangle2D box = floor.getBounds2D();
        double span = Math.min(box.getWidth(), box.getHeight());
        // A cupola can lie entirely on the neighbouring tile. The clipped drum and
        // dome there cannot define a crossing, but the lantern can still locate its grade.
        Part seat = new Part(Use.WORSHIP, anchor.x, anchor.z, anchor.radius);
        if (anchor.use != Use.NAVE) {
            if (box.getMinX() >= 0 && box.getMinY() >= 0 && box.getMaxX() <= CityTile.EXTENT
                    && box.getMaxY() <= CityTile.EXTENT) return null;
            for (Round top : rounds) {
                if (top.x >= 0 && top.z >= 0 && top.x < CityTile.EXTENT && top.z < CityTile.EXTENT) continue;
                if (top.building.base() > hall.height() && top.diameter < span / 4 && !top.building.pyramid()
                        && floor.contains(top.x, top.z)) {
                    seat = new Part(Use.WORSHIP, (int)Math.round(top.x), (int)Math.round(top.z),
                            top.diameter * metres / 2);
                    break;
                }
            }
            if (seat.radius == 0) return null;
        }
        for (Building roof : roofs) {
            if (roof.base() != hall.height() || result.containsKey(roof)) continue;
            Rectangle2D bounds = path(roof.rings()).getBounds2D();
            // Even the corners of its bounding box must rest on the hall, clear of courts.
            if (Math.min(bounds.getWidth(), bounds.getHeight()) > span / 3 || !floor.contains(bounds)) continue;
            if (anchor.use != Use.NAVE && round(roof, roof.rings().getFirst()) == null) continue;
            result.put(roof, seat);
        }
        return seat;
    }

    private static void matchCrossings(List<Building> halls, List<Round> rounds, double metres,
                                       Map<Building, Part> result) {
        if (rounds.size() < 3) return;
        int checks = 100_000;
        int remaining = 4_000_000;
        for (Building hall : halls) {
            int vertices = hall.rings().stream().mapToInt(r -> r.length / 2).sum();
            if (vertices > 1024) continue;
            Path2D floor = path(hall.rings());
            Rectangle2D box = floor.getBounds2D();
            // Test each candidate against the full outline, including interior courts, once.
            List<Round> supported = new ArrayList<>();
            for (Round round : rounds) {
                if (round.building.base() < hall.height() || !box.contains(round.x, round.z)) continue;
                int[] ring = round.building.rings().getFirst();
                if ((remaining -= vertices * (1 + ring.length / 2)) < 0) return;
                if (floor.contains(round.x, round.z) && inside(floor, ring)) supported.add(round);
            }
            for (Round drum : supported) {
                if (drum.building.base() != hall.height() || drum.diameter * metres < 12
                        || drum.diameter * 1.5 > Math.max(box.getWidth(), box.getHeight())) continue;
                for (Round dome : supported) {
                    if (--checks < 0) return;
                    // Only the tile containing the crossing defines the common anchor.
                    // Its overlap may include the whole stack even when the nave is cut.
                    if (dome.x < 0 || dome.z < 0 || dome.x >= CityTile.EXTENT || dome.z >= CityTile.EXTENT) continue;
                    if (dome.building.base() != drum.building.height() || !drum.aligned(dome)
                            || dome.diameter < .76 * drum.diameter || dome.diameter > 1.25 * drum.diameter) continue;
                    double diameter = dome.diameter * metres;
                    double rise = (dome.building.height() - dome.building.base()) / diameter;
                    if (rise < .25 || rise > 1.25) continue;
                    for (Round lantern : supported) {
                        if (--checks < 0) return;
                        if (lantern.building.base() != dome.building.height() || !dome.aligned(lantern)
                                || lantern.diameter > dome.diameter * .30
                                || lantern.building.height() - lantern.building.base() < 4) continue;
                        int x = (int)Math.round(dome.x), z = (int)Math.round(dome.z);
                        double radius = Math.max(drum.diameter, dome.diameter) * metres * .55;
                        result.put(hall, new Part(Use.NAVE, x, z, radius));
                        result.put(drum.building, new Part(Use.DRUM, x, z, radius));
                        result.put(dome.building, new Part(Use.DOME, x, z, radius));
                        result.put(lantern.building, new Part(Use.LANTERN, x, z, radius));
                        break;
                    }
                }
            }
        }
    }

    static Path2D path(List<int[]> rings) {
        Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (int[] ring : rings) {
            path.moveTo(ring[0], ring[1]);
            for (int i = 2; i < ring.length; i += 2) path.lineTo(ring[i], ring[i+1]);
            path.closePath();
        }
        return path;
    }

    private static boolean inside(Path2D floor, int[] ring) {
        for (int i = 0; i < ring.length; i += 2)
            if (!floor.contains(ring[i], ring[i+1])) return false;
        return true;
    }

    private static Round round(Building b, int[] ring) {
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE, north = left, south = right;
        for (int i = 0; i < ring.length; i += 2) {
            left = Math.min(left, ring[i]); right = Math.max(right, ring[i]);
            north = Math.min(north, ring[i+1]); south = Math.max(south, ring[i+1]);
        }
        double x = (left + right) * .5, z = (north + south) * .5;
        double diameter = (right - left + south - north) * .5;
        if (diameter < 4 || Math.abs(right - left - south + north) > diameter * .24) return null;
        for (int i = 0; i < ring.length; i += 2)
            if (Math.abs(Math.hypot(ring[i] - x, ring[i+1] - z) - diameter * .5) > diameter * .09) return null;
        return new Round(b, x, z, diameter);
    }

    private static boolean broadRectangle(int[] ring, double metres, boolean explicit) {
        double longest = 0, ax = 0, az = 0, area = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            double dx = ring[i] - ring[j], dz = ring[i+1] - ring[j+1], length = Math.hypot(dx, dz);
            if (length > longest) { longest = length; ax = dx / length; az = dz / length; }
            area += (double)ring[j] * ring[i+1] - (double)ring[j+1] * ring[i];
        }
        area = Math.abs(area) * .5;
        if (area * metres * metres < (explicit ? 650 : 2400)) return false;
        double lo = Double.MAX_VALUE, hi = -lo, from = lo, to = hi;
        for (int i = 0; i < ring.length; i += 2) {
            double u = ring[i] * ax + ring[i+1] * az, v = ring[i+1] * ax - ring[i] * az;
            lo = Math.min(lo, u); hi = Math.max(hi, u);
            from = Math.min(from, v); to = Math.max(to, v);
        }
        return Math.min(hi - lo, to - from) * metres >= (explicit ? 15 : 28) && area >= .92 * (hi - lo) * (to - from);
    }
}
