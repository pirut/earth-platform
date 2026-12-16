package io.earthplatform.geography.globe;

import java.util.*;

import static io.earthplatform.geography.globe.CitySource.BUFFER;
import static io.earthplatform.geography.globe.CityTile.EXTENT;
import static io.earthplatform.geography.globe.CityWaterfront.*;

/** Tile-local inference for pedestrian squares encoded as closed, layer-one lines. */
final class CitySquares {
    private static final int PATH = 1, PEDESTRIAN_LINE = 2, WALK = 4, ONE = 8, PAVED = 16;
    static final int SQUARE = PATH | PEDESTRIAN_LINE | ONE, FOOTWAY = PATH | WALK | PAVED;
    private static final int MAX_RINGS = 8, MAX_VERTICES = 256, MAX_FOOTWAYS = 4096;
    private static final int CLEARANCE = 3, WATER_MARGIN = 16;
    private static final int WATER = OCEAN | LAKE | POOL | PIER | WATERWAY;

    private final Set<CityTile.Road> footways = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Square> squares = new ArrayList<>();
    private final Map<Integer, Vertex> vertices = new HashMap<>();
    private int rings, slots, comparisonsLeft = 65536;
    private boolean disabled;

    static int tag(int seen, String key, Object value) {
        int bit = switch (key) {
            case "class" -> "path".equals(value) ? PATH : -1;
            case "subclass" -> "pedestrian".equals(value) ? PEDESTRIAN_LINE : "footway".equals(value) ? WALK : -1;
            case "layer" -> value instanceof Number n && n.doubleValue() == 1 ? ONE : -1;
            case "surface" -> "paved".equals(value) ? PAVED : -1;
            default -> -1;
        };
        return (seen & bit) != 0 ? -1 : seen | bit;
    }

    void footway(CityTile.Road road) {
        if (disabled) return;
        if (footways.size() == MAX_FOOTWAYS) disabled = true;
        else footways.add(road);
    }

    void candidate(CityTile.Road road) {
        int[] line = road.line();
        int n = line.length / 2 - 1;
        if (disabled || n < 4 || n > 64 || line[0] != line[2*n] || line[1] != line[2*n+1]) return;
        // Charge every slot before checking shape, even if several have the same coordinates.
        if (++rings > MAX_RINGS || (slots += n) > MAX_VERTICES) {
            disabled = true;
            return;
        }
        Square square = new Square(road, n);
        if (square.buildExterior()) squares.add(square);
    }

    void convert(CityTile tile) {
        if (disabled || squares.isEmpty()) return;
        // Compare simultaneously. An excluded middle box can still exclude both its neighbours.
        for (int i = 0; i < squares.size(); i++) for (int j = 0; j < i; j++) {
            Square a = squares.get(i), b = squares.get(j);
            if (a.box.touches(b.box, 0)) a.veto = b.veto = true;
        }
        for (Square s : squares) if (!s.veto) {
            for (int i = 0; i < s.edges.length; i++) {
                Edge edge = s.edges[i];
                vertices.put(key(edge.ax, edge.ay), new Vertex(s, i));
            }
        }
        for (var road : tile.roads) if (!inspect(road)) return;
        for (var passage : tile.passages) if (!inspect(passage.road())) return;
        for (var building : tile.buildings) if (building.base() == 0) frontage(building.rings().getFirst());
        for (var area : tile.areas) if ((area.flags() & WATER) != 0) {
            Box box = new Box();
            for (int[] ring : area.rings()) box.include(ring);
            protect(box);
        }
        for (var stroke : tile.strokes) if ((stroke.flags() & WATER) != 0) {
            Box box = new Box();
            box.include(stroke.line());
            protect(box);
        }
        Set<CityTile.Road> converted = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Square s : squares) {
            if (s.veto || !s.contact || !s.opposed || Long.bitCount(s.frontage) < 3) continue;
            converted.add(s.road);
            tile.areas.add(new CityTile.Area(List.of(s.ring), PEDESTRIAN));
        }
        if (!converted.isEmpty()) tile.roads.removeIf(converted::contains);
    }

    private void protect(Box box) {
        for (Square s : squares) if (s.box.touches(box, WATER_MARGIN)) s.veto = true;
    }

    private record Vertex(Square square, int index) {}

    private static boolean interior(int x, int y) {
        return x > BUFFER && y > BUFFER && x < EXTENT - BUFFER && y < EXTENT - BUFFER;
    }

    private static int key(int x, int y) { return (x << 12) | y; }

    private Vertex vertex(int x, int y) {
        return interior(x, y) ? vertices.get(key(x, y)) : null;
    }

    private boolean inspect(CityTile.Road road) {
        int[] line = road.line();
        boolean footway = footways.contains(road);
        boolean elevated = road.bridge() || road.layer() > 0;
        for (int i = 0; i < line.length; i += 2) {
            int x = line[i], y = line[i+1];
            Vertex v = vertex(x, y);
            if (v != null && v.square.road != road) {
                if (!footway) v.square.veto = true;
                else if (i > 0 && (line[i-2] != x || line[i-1] != y)
                        || i+2 < line.length && (line[i+2] != x || line[i+3] != y)) v.square.contact = true;
            }
            if (i == 0 || !elevated) continue;
            int ax = line[i-2], ay = line[i-1];
            for (Square s : squares) {
                if (s.road == road || !s.box.touches(ax, ay, x, y, CLEARANCE)) continue;
                // Keep charging vetoed boxes too, so the cap cannot depend on road order.
                if ((comparisonsLeft -= s.edges.length) < 0) return false;
                if (s.veto) continue;
                Edge segment = new Edge(ax, ay, x, y);
                for (Edge edge : s.edges) if (edge.near(segment)) {
                    s.veto = true;
                    break;
                }
            }
        }
        return true;
    }

    // CityTile stores each positive exterior first. Its preceding vertex must be the
    // square's next vertex for the two interiors to lie on opposite sides of this edge.
    private void frontage(int[] exterior) {
        for (int i = 0, j = exterior.length - 2; i < exterior.length; j = i, i += 2) {
            Vertex v = vertex(exterior[i], exterior[i+1]);
            if (v == null) continue;
            v.square.frontage |= 1L << v.index;
            Edge edge = v.square.edges[v.index];
            if (edge.bx == exterior[j] && edge.by == exterior[j+1]) v.square.opposed = true;
        }
    }

    private static final class Square {
        final CityTile.Road road;
        final Box box = new Box();
        final int[] ring;
        final Edge[] edges;
        long frontage;
        boolean opposed, contact, veto;

        Square(CityTile.Road road, int n) {
            this.road = road;
            ring = new int[n * 2];
            edges = new Edge[n];
        }

        boolean buildExterior() {
            int[] line = road.line();
            box.include(line);
            int w = box.maxX - box.minX, h = box.maxY - box.minY;
            if (!interior(box.minX, box.minY) || !interior(box.maxX, box.maxY)
                    || w < 16 || w > 512 || h < 16 || h > 512) return false;
            long area = 0;
            for (int i = 0; i < ring.length; i += 2)
                area += (long) line[i] * line[i+3] - (long) line[i+2] * line[i+1];
            if (Math.abs(area) < 1024 || Math.abs(area) > 262144 || 2 * Math.abs(area) < w * h) return false;
            for (int i = 0; i < ring.length; i += 2) {
                int a = area > 0 ? i : ring.length - i;
                int b = area > 0 ? a + 2 : a - 2;
                ring[i] = line[a];
                ring[i+1] = line[a+1];
                edges[i/2] = new Edge(line[a], line[a+1], line[b], line[b+1]);
            }
            for (int i = 0; i < edges.length; i++) {
                Edge a = edges[i], next = edges[(i+1) % edges.length];
                if (a.cross(next.bx, next.by) == 0 && a.dot(next.bx - a.bx, next.by - a.by) <= 0) return false;
                for (int j = i+2; j < edges.length; j++) {
                    if (i == 0 && j == edges.length - 1) continue;
                    if (a.intersects(edges[j])) return false;
                }
            }
            return true;
        }
    }

    private static final class Box {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;

        void include(int[] points) {
            for (int i = 0; i < points.length; i += 2) {
                minX = Math.min(minX, points[i]);
                minY = Math.min(minY, points[i+1]);
                maxX = Math.max(maxX, points[i]);
                maxY = Math.max(maxY, points[i+1]);
            }
        }

        boolean touches(Box b, int margin) {
            return b.minX <= maxX + margin && b.maxX >= minX - margin
                    && b.minY <= maxY + margin && b.maxY >= minY - margin;
        }

        boolean touches(int ax, int ay, int bx, int by, int margin) {
            return Math.min(ax, bx) <= maxX + margin && Math.max(ax, bx) >= minX - margin
                    && Math.min(ay, by) <= maxY + margin && Math.max(ay, by) >= minY - margin;
        }
    }

    // Decoded coordinates lie in [-4096,8192], so even products of two crosses fit in a long.
    private record Edge(int ax, int ay, int bx, int by) {
        long cross(int x, int y) { return (long) (bx-ax) * (y-ay) - (long) (by-ay) * (x-ax); }
        long dot(int x, int y) { return (long) (bx-ax) * x + (long) (by-ay) * y; }

        boolean intersects(Edge e) {
            return Math.min(ax, bx) <= Math.max(e.ax, e.bx) && Math.max(ax, bx) >= Math.min(e.ax, e.bx)
                    && Math.min(ay, by) <= Math.max(e.ay, e.by) && Math.max(ay, by) >= Math.min(e.ay, e.by)
                    && cross(e.ax, e.ay) * cross(e.bx, e.by) <= 0 && e.cross(ax, ay) * e.cross(bx, by) <= 0;
        }

        boolean near(Edge e) {
            return intersects(e) || near(e.ax, e.ay) || near(e.bx, e.by) || e.near(ax, ay) || e.near(bx, by);
        }

        boolean near(int x, int y) {
            long length2 = dot(bx-ax, by-ay), t = dot(x-ax, y-ay);
            if (t > 0 && t < length2) {
                long c = cross(x, y);
                return c*c <= CLEARANCE * CLEARANCE * length2;
            }
            int dx = x - (t <= 0 ? ax : bx), dy = y - (t <= 0 ? ay : by);
            return dx*dx + dy*dy <= CLEARANCE * CLEARANCE;
        }
    }
}
