package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code fields} layer of one vector tile: each field's name and its rings, cut to the tile's own
 * square. The tiles carry a margin of their neighbours; it is dropped, so every point belongs to one
 * tile. A field crossing into the next tile is there under the same name, and the straight line left
 * by the cut lies exactly on the square's edge, where {@link FieldShapes} tells it from a real edge.
 *
 * <p>The protobuf reading is {@link CityTile}'s; only the layer and its attribute differ.
 */
final class FieldTile {
    static final int EXTENT = CityTile.EXTENT;
    private static final int MAX_FEATURES = 100_000, MAX_POINTS = 2_000_000;

    /** {@code rings} are x, y pairs in the tile's units; holes are rings too, told apart by the even-odd rule. */
    record Field(String name, List<float[]> rings) {}

    static final FieldTile EMPTY = new FieldTile(List.of());

    /** In name order, one entry for each name. */
    final List<Field> fields;

    private FieldTile(List<Field> fields) { this.fields = fields; }

    static FieldTile read(byte[] data) throws IOException {
        Map<String, List<float[]>> found = new LinkedHashMap<>();
        int[] budget = new int[2];
        CityTile.Reader input = new CityTile.Reader(data, 0, data.length);
        while (input.more()) {
            int tag = input.integer();
            if (tag == 26) layer(input.message(), found, budget);
            else input.skip(tag);
        }
        List<Field> fields = new ArrayList<>(found.size());
        found.forEach((name, rings) -> fields.add(new Field(name, List.copyOf(rings))));
        fields.sort(java.util.Comparator.comparing(Field::name));
        return new FieldTile(List.copyOf(fields));
    }

    private static void layer(CityTile.Reader layer, Map<String, List<float[]>> found, int[] budget) throws IOException {
        CityTile.Reader records = layer.copy();
        String name = "";
        int extent = EXTENT;
        while (layer.more()) {
            int tag = layer.integer();
            if (tag == 10) name = layer.string();
            else if (tag == 40) extent = layer.integer();
            else layer.skip(tag);
        }
        if (!name.equals("fields")) return;
        if (extent != EXTENT) throw new IOException("Unknown field tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        CityTile.Reader features = records.copy();
        CityTile.dictionary(records, keys, values);
        while (features.more()) {
            int tag = features.integer();
            if (tag != 18) {
                features.skip(tag);
                continue;
            }
            if (++budget[0] > MAX_FEATURES) throw new IOException("Too many fields in one tile");
            feature(features.message(), keys, values, found, budget);
        }
    }

    private static void feature(CityTile.Reader f, List<String> keys, List<Object> values,
                                Map<String, List<float[]>> found, int[] budget) throws IOException {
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
        if (type != 3 || geometry == null) return;
        String name = null;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid field attribute");
            if (keys.get(k).equals("id")) name = values.get(v).toString();
        }
        if (name == null || name.isEmpty()) throw new IOException("Field without a name");
        int x = 0, y = 0;
        while (geometry.more()) {
            if (geometry.integer() != 9) throw new IOException("Invalid field ring start");
            x = CityTile.coord(x, geometry.signed());
            y = CityTile.coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < 2 || count > 65535 || (budget[1] += count + 1) > MAX_POINTS)
                throw new IOException("Invalid field ring length");
            float[] ring = new float[2 + count * 2];
            ring[0] = x;
            ring[1] = y;
            for (int i = 2; i < ring.length; i += 2) {
                ring[i] = x = CityTile.coord(x, geometry.signed());
                ring[i + 1] = y = CityTile.coord(y, geometry.signed());
            }
            if (geometry.integer() != 15) throw new IOException("Open field polygon");
            float[] inside = clip(ring);
            if (inside != null) found.computeIfAbsent(name, ignored -> new ArrayList<>(1)).add(inside);
        }
    }

    /** The part of a ring inside the tile's square, or null when none of it is (Sutherland-Hodgman, one side at a time). */
    static float[] clip(float[] ring) {
        for (int side = 0; side < 4; side++) {
            int axis = side & 1;
            float line = side < 2 ? 0 : EXTENT;
            boolean keepAbove = side < 2;
            boolean outside = false;
            for (int i = axis; i < ring.length; i += 2) outside |= keepAbove ? ring[i] < line : ring[i] > line;
            if (!outside) continue;
            float[] out = new float[ring.length * 2 + 4];
            int n = 0;
            float px = ring[ring.length - 2], py = ring[ring.length - 1];
            boolean pin = inside(axis == 0 ? px : py, line, keepAbove);
            for (int i = 0; i < ring.length; i += 2) {
                float x = ring[i], y = ring[i + 1];
                boolean in = inside(axis == 0 ? x : y, line, keepAbove);
                if (in != pin) {
                    // The crossing's own coordinate is the line itself, so the cut is recognised exactly.
                    float t = (line - (axis == 0 ? px : py)) / (axis == 0 ? x - px : y - py);
                    out[n++] = axis == 0 ? line : px + t * (x - px);
                    out[n++] = axis == 1 ? line : py + t * (y - py);
                }
                if (in) {
                    out[n++] = x;
                    out[n++] = y;
                }
                px = x;
                py = y;
                pin = in;
            }
            if (n < 6) return null;
            ring = Arrays.copyOf(out, n);
        }
        // A ring that only ran along the outside is left flat against the square's edge: it covers nothing.
        double area = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
            area += (double) ring[j] * ring[i + 1] - (double) ring[i] * ring[j + 1];
        return area == 0 ? null : ring;
    }

    private static boolean inside(float value, float line, boolean keepAbove) {
        return keepAbove ? value >= line : value <= line;
    }
}
