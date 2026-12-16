package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Tile-local evidence for short mapped tunnel paths through elevated decks. Discard after decoding. */
final class CityPassages {
    record Passage(CityTile.Road road, int[] approach, int[] departure) {}
    private record Profile(String kind, int level, String network) {}
    private record Candidate(Profile profile, int[] line) {}

    private static final int MAX_PATHS = 256, MAX_POINTS = 2048, MAX_ANCHORS = 4096;
    private final Map<CityTile.Road, Profile> anchors = new IdentityHashMap<>();
    private final Map<Integer, Vertex> vertices = new HashMap<>();
    private final List<Candidate> candidates = new ArrayList<>();
    final CitySquares squares = new CitySquares();
    final BitSet invalidValues = new BitSet();
    private boolean seenLayer, disabled;
    private int paths, points, feature;

    CityPassages transportation() {
        if (seenLayer) disable();
        seenLayer = true;
        return disabled ? null : this;
    }

    void disable() { disabled = true; }

    void convertSquares(CityTile tile) {
        if (!disabled) squares.convert(tile);
    }

    // The ordinary reader rounds and clamps layers and interprets booleans as numbers.
    // Check the original values in the same tag walk, before those conversions.
    int tag(int seen, String key, int index, Object value) {
        if (disabled || invalidValues.get(index)) return -1;
        if (!key.equals("layer") && !(value instanceof String)) return -1;
        int bit = switch (key) {
            case "class" -> switch ((String) value) {
                case "trunk", "primary", "secondary", "tertiary" -> 1;
                default -> -1;
            };
            case "brunnel" -> value.equals("bridge") || value.equals("tunnel") ? 2 : -1;
            case "surface" -> value.equals("paved") ? 4 : -1;
            case "layer" -> value instanceof Number n && n.doubleValue() >= 1 && n.doubleValue() <= 5
                    && n.doubleValue() == n.intValue() ? 8 : -1;
            case "network" -> 16;
            case "bicycle" -> 32;
            default -> -1;
        };
        return (seen & bit) != 0 ? -1 : seen | bit;
    }

    static boolean complete(int seen) { return seen >= 0 && (seen & 15) == 15; }

    void anchor(CityTile.Road road, String network) {
        if (disabled) return;
        if (anchors.size() == MAX_ANCHORS) disable();
        else anchors.put(road, new Profile(road.kind(), road.layer(), network));
    }

    // Even ineligible tunnels can share a terminal. Read every vertex before accepting any
    // connection. A broken geometry leaves unknown incidence, so abandon only this optional pass.
    void tunnel(CityTile.Reader in, int tags, String kind, int level, String network) {
        if (disabled) return;
        feature++;
        int x = 0, y = 0, start = candidates.size();
        Profile profile = complete(tags) ? new Profile(kind, level, network) : null;
        try {
            if (!in.more()) throw new IOException("Empty tunnel geometry");
            while (in.more()) {
                if (++paths > MAX_PATHS || in.integer() != 9) throw new IOException("Invalid tunnel path");
                int ax = x = CityTile.coord(x, in.signed());
                int ay = y = CityTile.coord(y, in.signed());
                int command = in.integer(), count = command >>> 3;
                if ((command & 7) != 2 || count < 1 || count >= MAX_POINTS - points || count > (in.end - in.at) / 2)
                    throw new IOException("Invalid tunnel length");
                points += count + 1;
                if (!visit(x, y) || count != 1) profile = null;
                for (int i = 0; i < count; i++) {
                    x = CityTile.coord(x, in.signed());
                    y = CityTile.coord(y, in.signed());
                    if (!visit(x, y)) profile = null;
                }
                if (profile != null) candidates.add(new Candidate(profile, new int[]{ax, ay, x, y}));
            }
            if (profile == null) candidates.subList(start, candidates.size()).clear();
        } catch (IOException malformed) {
            disable();
        }
    }

    private static boolean interior(int x, int y) {
        return x > 0 && y > 0 && x < CityTile.EXTENT && y < CityTile.EXTENT;
    }

    private static int key(int x, int y) { return (x << 16) | (y & 65535); }

    private boolean visit(int x, int y) {
        if (!interior(x, y)) return false;
        Vertex v = vertices.computeIfAbsent(key(x, y), k -> new Vertex());
        boolean repeated = v.lastFeature == feature;
        if (v.lastFeature != 0) v.ambiguous = true;
        v.lastFeature = feature;
        return !repeated;
    }

    private static final class Vertex {
        int lastFeature;
        boolean ambiguous;
        CityTile.Road road;
        int neighbour;

        void incident(CityTile.Road r, int i) {
            // A polyline's internal vertex alone contributes two segments.
            if (road != null || i != 0 && i != r.line().length - 2) ambiguous = true;
            road = r;
            neighbour = i == 0 ? 2 : i - 2;
        }

        int[] outward(int x, int y, int otherX, int otherY) {
            int u = road.line()[neighbour], v = road.line()[neighbour + 1];
            if (!interior(u, v)) return null;
            int dx = x - otherX, dy = y - otherY;
            double dot = (u - x) * dx + (v - y) * dy;
            if (dot <= 0 || dot < .97 * Math.hypot(u - x, v - y) * Math.hypot(dx, dy)) return null;
            return new int[]{x, y, u, v};
        }
    }

    List<Passage> resolve(List<CityTile.Road> roads) {
        if (disabled || candidates.isEmpty() || anchors.size() < 2) return List.of();
        for (var road : roads) {
            int[] line = road.line();
            for (int i = 0; i < line.length; i += 2) {
                Vertex v = vertices.get(key(line[i], line[i+1]));
                if (v != null) v.incident(road, i);
            }
        }
        List<Passage> result = new ArrayList<>();
        for (Candidate candidate : candidates) {
            int[] l = candidate.line;
            Vertex a = vertices.get(key(l[0], l[1])), b = vertices.get(key(l[2], l[3]));
            Profile p = candidate.profile;
            if (a.ambiguous || b.ambiguous || a.road == b.road
                    || !p.equals(anchors.get(a.road)) || !p.equals(anchors.get(b.road))) continue;
            int[] approach = a.outward(l[0], l[1], l[2], l[3]);
            int[] departure = b.outward(l[2], l[3], l[0], l[1]);
            if (approach != null && departure != null)
                result.add(new Passage(new CityTile.Road(l, p.kind, false, true, false, p.level), approach, departure));
        }
        return List.copyOf(result);
    }
}
