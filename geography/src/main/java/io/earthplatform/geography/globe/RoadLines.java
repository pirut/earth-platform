package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The roads and railways of one OpenMapTiles vector tile as {@link RoadlessGround} and {@link BridgeWater} need them:
 * lines, how wide the thing on them is, and whether it is a bridge. Tunnels are left out, as they change no ground.
 * And its sea and lakes, which tell {@link Causeways} the same water from two.
 */
final class RoadLines {
    /**
     * @param points  x and y by turns, in the tile's own grid of {@link CityTile#EXTENT}
     * @param half    metres from the line to the edge of what it carries: the map says what class a road is, not how wide
     * @param graded  whether its class is built with banks and cuttings, rather than laid on the ground as lanes and paths are
     */
    record Line(int[] points, float half, boolean graded, boolean bridge) {}

    /**
     * The sea, or a lake.
     *
     * @param rings its shores and those of its islands, each x and y by turns
     * @param body  the map's number of it, the same wherever the water is the same, and {@link #SEA} for the sea
     */
    record Water(List<int[]> rings, long body) {
        boolean has(double x, double y) {
            boolean in = false;
            for (int[] r : rings) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
                if (r[i + 1] > y != r[j + 1] > y && x < (r[j] - r[i]) * (y - r[i + 1]) / (double) (r[j + 1] - r[i + 1]) + r[i]) in = !in;
            return in;
        }
    }
    static final long SEA = -1;

    static final RoadLines NONE = new RoadLines(List.of(), List.of());
    final List<Line> lines;
    /** The waters, or none where the tile has no graded road. */
    final List<Water> waters;

    private RoadLines(List<Line> lines, List<Water> waters) {
        this.lines = lines;
        this.waters = waters;
    }

    static RoadLines of(List<Line> lines) { return of(lines, List.of()); }
    static RoadLines of(List<Line> lines, List<Water> waters) {
        return lines.isEmpty() ? NONE : new RoadLines(List.copyOf(lines), lines.stream().anyMatch(Line::graded) ? List.copyOf(waters) : List.of());
    }

    /** The number of the sea or the lake at a place of the tile, or 0 for none. */
    long water(double x, double y) {
        for (Water water : waters) if (water.has(x, y)) return water.body;
        return 0;
    }

    static RoadLines read(byte[] data) throws IOException {
        List<Line> lines = new ArrayList<>();
        List<Water> waters = new ArrayList<>();
        CityTile.Reader input = new CityTile.Reader(data, 0, data.length);
        while (input.more()) {
            int tag = input.integer();
            if (tag == 26) layer(input.message(), lines, waters);
            else input.skip(tag);
        }
        return of(lines, waters);
    }

    private static void layer(CityTile.Reader layer, List<Line> out, List<Water> waters) throws IOException {
        String name = "";
        int extent = CityTile.EXTENT;
        CityTile.Reader records = layer.copy(), features = layer.copy();
        while (layer.more()) {
            int tag = layer.integer();
            if (tag == 10) name = layer.string();
            else if (tag == 40) extent = layer.integer();
            else layer.skip(tag);
        }
        boolean water = name.equals("water");
        if (!water && !name.equals("transportation")) return;
        if (extent != CityTile.EXTENT) throw new IOException("Unknown road tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        CityTile.dictionary(records, keys, values);
        int points = 0;
        while (features.more()) {
            int tag = features.integer();
            if (tag != 18) {
                features.skip(tag);
                continue;
            }
            points += water ? water(features.message(), keys, values, waters) : feature(features.message(), keys, values, out);
            if (points > 750_000) throw new IOException("Too many roads");
        }
    }

    private static int water(CityTile.Reader f, List<String> keys, List<Object> values, List<Water> out) throws IOException {
        CityTile.Reader tags = null, geometry = null;
        int type = 0;
        while (f.more()) {
            int tag = f.integer();
            switch (tag) {
                case 18 -> tags = f.message();
                case 24 -> type = f.integer();
                case 34 -> geometry = f.message();
                default -> f.skip(tag);
            }
        }
        if (type != 3 || geometry == null) return 0;
        String kind = "";
        long id = 0;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid water attribute");
            switch (keys.get(k)) {
                case "class" -> kind = values.get(v).toString();
                case "id" -> id = values.get(v) instanceof Number n ? n.longValue() : 0;
                default -> { }
            }
        }
        long body = kind.equals("ocean") ? SEA : kind.equals("lake") && id > 0 ? id : 0;
        if (body == 0) return 0;
        List<int[]> rings = new ArrayList<>();
        int x = 0, y = 0, points = 0;
        while (geometry.more()) {
            if (geometry.integer() != 9) throw new IOException("Invalid water start");
            x = CityTile.coord(x, geometry.signed());
            y = CityTile.coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < 1 || count > 65535) throw new IOException("Invalid water length");
            int[] ring = new int[2 + 2 * count];
            ring[0] = x;
            ring[1] = y;
            for (int i = 2; i < ring.length; i += 2) {
                ring[i] = x = CityTile.coord(x, geometry.signed());
                ring[i + 1] = y = CityTile.coord(y, geometry.signed());
            }
            if (geometry.integer() != 15) throw new IOException("Invalid water end");
            points += count + 1;
            rings.add(ring);
        }
        out.add(new Water(List.copyOf(rings), body));
        return points;
    }

    private static int feature(CityTile.Reader f, List<String> keys, List<Object> values, List<Line> out) throws IOException {
        CityTile.Reader tags = null, geometry = null;
        int type = 0;
        while (f.more()) {
            int tag = f.integer();
            switch (tag) {
                case 18 -> tags = f.message();
                case 24 -> type = f.integer();
                case 34 -> geometry = f.message();
                default -> f.skip(tag);
            }
        }
        if (type != 2 || geometry == null) return 0;
        String kind = "", brunnel = "";
        boolean ramp = false;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid road attribute");
            switch (keys.get(k)) {
                case "class" -> kind = values.get(v).toString();
                case "brunnel" -> brunnel = values.get(v).toString();
                case "ramp" -> ramp = values.get(v) instanceof Number n && n.intValue() != 0;
                default -> { }
            }
        }
        float half = half(kind, ramp);
        if (half == 0 || brunnel.equals("tunnel")) return 0;
        boolean graded = graded(kind), bridge = brunnel.equals("bridge");
        // Lanes and paths matter only where they cross on a bridge.
        if (!graded && !bridge) return 0;
        int x = 0, y = 0, points = 0;
        while (geometry.more()) {
            if (geometry.integer() != 9) throw new IOException("Invalid road start");
            x = CityTile.coord(x, geometry.signed());
            y = CityTile.coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < 1 || count > 65535) throw new IOException("Invalid road length");
            int[] line = new int[2 + 2 * count];
            line[0] = x;
            line[1] = y;
            for (int i = 2; i < line.length; i += 2) {
                line[i] = x = CityTile.coord(x, geometry.signed());
                line[i + 1] = y = CityTile.coord(y, geometry.signed());
            }
            points += count + 1;
            out.add(new Line(line, half, graded, bridge));
        }
        return points;
    }

    /** Metres from a line to the edge of what it carries, shoulders and verges included; 0 for what is no road. A motorway has a line for each way. */
    private static float half(String kind, boolean ramp) {
        return switch (kind) {
            case "motorway", "trunk" -> ramp ? 5 : 8;
            case "primary" -> 6.5f;
            case "secondary" -> 5.5f;
            case "tertiary", "rail", "transit", "busway" -> 5;
            case "minor", "residential", "unclassified", "living_street" -> 4;
            case "service", "track", "path", "pedestrian" -> 3;
            default -> 0;
        };
    }

    private static boolean graded(String kind) {
        return switch (kind) {
            case "motorway", "trunk", "primary", "secondary", "tertiary", "rail", "transit", "busway" -> true;
            default -> false;
        };
    }
}
