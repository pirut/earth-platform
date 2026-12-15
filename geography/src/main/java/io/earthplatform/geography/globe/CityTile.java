package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The two layers of an OpenMapTiles vector tile used by the city generator. Coordinates stay in
 * the tile's integer grid until adjacent pieces have been joined. Clockwise exterior rings start
 * a new building, even when a tile encoder combines a whole district into one feature.
 */
final class CityTile {
    static final int EXTENT = 4096;
    record Building(List<int[]> rings, int height, int base, String colour) {}
    record Road(int[] line, String kind, boolean dirt, boolean bridge, boolean oneWay, int layer) {}
    final List<Building> buildings = new ArrayList<>();
    final List<Road> roads = new ArrayList<>();
    private int points, paths;

    static CityTile read(byte[] data) throws IOException {
        CityTile tile = new CityTile();
        Reader input = new Reader(data, 0, data.length);
        while (input.more()) {
            int tag = input.integer();
            if (tag == 26) tile.layer(input.message());
            else input.skip(tag);
        }
        return tile;
    }

    private void layer(Reader layer) throws IOException {
        String name = "";
        int extent = EXTENT;
        Reader records = layer.copy();
        while (layer.more()) {
            int tag = layer.integer();
            if (tag == 10) name = layer.string();
            else if (tag == 40) extent = layer.integer();
            else layer.skip(tag);
        }
        boolean building = name.equals("building");
        if (!building && !name.equals("transportation")) return;
        if (extent != EXTENT) throw new IOException("Unknown city tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        Reader features = records.copy();
        while (records.more()) {
            int tag = records.integer();
            if (tag == 26) keys.add(records.string());
            else if (tag == 34) values.add(value(records.message()));
            else records.skip(tag);
            if (keys.size() > 65536 || values.size() > 131072) throw new IOException("City tile dictionary too large");
        }
        while (features.more()) {
            int tag = features.integer();
            if (tag == 18) feature(features.message(), building, keys, values);
            else features.skip(tag);
        }
    }

    private static Object value(Reader in) throws IOException {
        while (in.more()) {
            int tag = in.integer();
            switch (tag) {
                case 10: return in.string();
                case 21: return Float.intBitsToFloat((int) in.fixed(4));
                case 25: return Double.longBitsToDouble(in.fixed(8));
                case 32, 40, 56: return in.varint();
                case 48: return in.signed();
                default: in.skip(tag);
            }
        }
        return "";
    }

    private void feature(Reader f, boolean building, List<String> keys, List<Object> values) throws IOException {
        Reader tags = null, geometry = null;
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
        if (geometry == null || type != (building ? 3 : 2)) return;
        String kind = "", colour = "", surface = "", bridge = "", sub = "";
        int height = 5, base = 0, level = 0;
        boolean oneWay = false;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid city attribute");
            Object item = values.get(v);
            int n = item instanceof Number number ? (int) Math.round(number.doubleValue()) : 0;
            switch (keys.get(k)) {
                case "hide_3d", "indoor" -> { if (n != 0) return; }
                case "render_height" -> height = Math.clamp(n, 2, 900);
                case "render_min_height" -> base = Math.max(0, n);
                case "colour" -> colour = item.toString();
                case "class" -> kind = item.toString();
                case "subclass" -> sub = item.toString();
                case "brunnel" -> bridge = item.toString();
                case "layer" -> level = Math.clamp(n, -5, 5);
                case "surface" -> surface = item.toString();
                case "oneway" -> oneWay = n != 0;
            }
        }
        if (building && base >= height) return;
        if (!building) {
            if (bridge.equals("tunnel") || level < 0 || sub.equals("steps") || sub.equals("construction")) return;
            switch (kind) {
                case "motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service",
                        "track", "path", "pedestrian", "living_street", "residential", "unclassified" -> {}
                default -> { return; }
            }
        }
        int x = 0, y = 0;
        List<int[]> rings = null;
        while (geometry.more()) {
            if (++paths > 100000 || geometry.integer() != 9) throw new IOException("Invalid city path start");
            x = coord(x, geometry.signed());
            y = coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < (building ? 2 : 1) || count > 65535 || (points += count + 1) > 750000)
                throw new IOException("Invalid city line length");
            int[] line = new int[2 + count * 2];
            line[0] = x;
            line[1] = y;
            for (int i = 2; i < line.length; i += 2) {
                line[i] = x = coord(x, geometry.signed());
                line[i + 1] = y = coord(y, geometry.signed());
            }
            if (building) {
                if (geometry.integer() != 15) throw new IOException("Open city polygon");
                long area = 0;
                for (int i = 0, j = line.length - 2; i < line.length; j = i, i += 2)
                    area += (long) line[j] * line[i+1] - (long) line[i] * line[j+1];
                if (area > 0) {
                    rings = new ArrayList<>(1);
                    buildings.add(new Building(rings, height, base, colour));
                }
                if (rings != null && area != 0) rings.add(line);
            } else {
                boolean dirt = surface.equals("unpaved") || kind.equals("track") && !surface.equals("paved");
                roads.add(new Road(line, kind, dirt, bridge.equals("bridge") || level > 0, oneWay, level));
            }
        }
    }

    private static int coord(int a, long delta) throws IOException {
        long b = a + delta;
        if (b < -EXTENT || b > 2 * EXTENT) throw new IOException("Invalid city coordinate");
        return (int) b;
    }

    /** Bounded view of one protobuf message. Lengths are checked before slicing or allocating. */
    private static final class Reader {
        final byte[] bytes;
        final int end;
        int at;

        Reader(byte[] bytes, int at, int end) { this.bytes = bytes; this.at = at; this.end = end; }
        Reader copy() { return new Reader(bytes, at, end); }
        boolean more() { return at < end; }

        long varint() throws IOException {
            long value = 0;
            for (int shift = 0; shift < 64 && at < end; shift += 7) {
                int b = bytes[at++] & 255;
                if (shift == 63 && b > 1) break;
                value |= (long) (b & 127) << shift;
                if (b < 128) return value;
            }
            throw new IOException("Invalid city tile varint");
        }

        long signed() throws IOException { long v = varint(); return (v >>> 1) ^ -(v & 1); }
        int integer() throws IOException {
            long n = varint();
            if (n < 0 || n > Integer.MAX_VALUE) throw new IOException("Invalid city tile integer");
            return (int) n;
        }

        int take(int n) throws IOException {
            if (n > end - at) throw new IOException("Truncated city tile");
            int start = at;
            at += n;
            return start;
        }

        long fixed(int n) throws IOException {
            int start = take(n);
            long v = 0;
            for (int i = 0; i < n; i++) v |= (long) (bytes[start + i] & 255) << (8 * i);
            return v;
        }

        Reader message() throws IOException { int n = integer(); return new Reader(bytes, take(n), at); }
        String string() throws IOException {
            int n = integer();
            if (n > 65536) throw new IOException("Oversize city tile string");
            return new String(bytes, take(n), n, StandardCharsets.UTF_8);
        }

        void skip(int tag) throws IOException {
            if (tag < 8) throw new IOException("Invalid city tile field");
            switch (tag & 7) {
                case 0 -> varint();
                case 1 -> take(8);
                case 2 -> take(integer());
                case 5 -> take(4);
                default -> throw new IOException("Unknown city tile field");
            }
        }
    }
}
