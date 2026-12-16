package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CityTile.Reader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Reads uncompressed Overture Buildings vector tiles in the same integer grid as CityTile. */
final class OvertureFeatures {
    record Feature(List<int[]> rings, int base, BuildingDetails details) {}

    // All budgets span both layers. Never publish a prefix selected by archive order.
    private int layers, fields, entries, features, attributes, characters, paths, points;
    private final List<Feature> result = new ArrayList<>();
    private final OvertureLandmarks edges;

    private OvertureFeatures(OvertureLandmarks edges) {
        this.edges = edges;
    }

    static List<Feature> read(byte[] raw) throws IOException {
        var tile = new OvertureFeatures(null);
        tile.scan(raw);
        return List.copyOf(tile.result);
    }

    static void readEdges(byte[] raw, OvertureLandmarks edges) throws IOException {
        new OvertureFeatures(edges).scan(raw);
    }

    private void scan(byte[] raw) throws IOException {
        if (raw.length > 24 * 1024 * 1024) throw new IOException("Oversize Overture tile");
        Reader in = new Reader(raw, 0, raw.length);
        while (in.more()) {
            int tag = field(in);
            if (tag == 26) layer(in.message());
            else in.skip(tag);
        }
    }

    private int field(Reader in) throws IOException {
        if (++fields > 2_000_000) throw new IOException("Too many Overture fields");
        return in.integer();
    }

    private void layer(Reader in) throws IOException {
        if (++layers > 32) throw new IOException("Too many Overture layers");
        Reader records = in.copy();
        String name = null;
        int extent = CityTile.EXTENT;
        boolean explicitExtent = false;
        var keys = new ArrayList<String>();
        var values = new ArrayList<Object>();
        while (in.more()) {
            int tag = field(in);
            switch (tag) {
                case 10 -> {
                    if (name != null) throw new IOException("Duplicate Overture layer name");
                    name = in.string();
                }
                case 26 -> {
                    String key = in.string();
                    if (key.length() > 128 || ++entries > 262144) throw new IOException("Invalid Overture key");
                    keys.add(key);
                }
                case 34 -> {
                    if (++entries > 262144) throw new IOException("Oversize Overture dictionary");
                    values.add(value(in.message()));
                }
                case 40 -> {
                    if (explicitExtent) throw new IOException("Repeated Overture extent");
                    explicitExtent = true;
                    extent = in.integer();
                }
                default -> in.skip(tag);
            }
        }
        boolean part = "building_part".equals(name);
        if (!part && !"building".equals(name)) return;
        if (extent < 1 || extent > (1 << 20)) throw new IOException("Invalid Overture extent");
        while (records.more()) {
            int tag = field(records);
            if (tag == 18) feature(records.message(), keys, values, extent, part);
            else records.skip(tag);
        }
    }

    private static Object value(Reader in) throws IOException {
        Object value = switch (in.integer()) {
            case 10 -> in.string();
            case 21 -> Float.intBitsToFloat((int) in.fixed(4));
            case 25 -> Double.longBitsToDouble(in.fixed(8));
            case 32, 40 -> in.varint();
            case 48 -> in.signed();
            case 56 -> switch (in.integer()) {
                case 0 -> false;
                case 1 -> true;
                default -> throw new IOException("Invalid Overture boolean");
            };
            default -> throw new IOException("Invalid Overture value");
        };
        if (in.more()) throw new IOException("Ambiguous Overture value");
        return value;
    }

    private void feature(Reader in, List<String> keys, List<Object> values, int extent, boolean part)
            throws IOException {
        if (++features > 65536) throw new IOException("Too many Overture features");
        Reader geometry = null;
        int type = -1, pairsSeen = 0;
        var tags = new HashMap<String, Object>();
        boolean duplicate = false;
        while (in.more()) {
            int tag = field(in);
            switch (tag) {
                case 16, 32 -> throw new IOException("Unpacked Overture tags or geometry");
                case 18 -> {
                    Reader pairs = in.message();
                    while (pairs.more()) {
                        int k = pairs.integer(), v = pairs.integer();
                        if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid Overture tag");
                        String key = keys.get(k);
                        Object item = values.get(v);
                        // A tiny tile can repeatedly reference a long string in its dictionary.
                        characters += key.length() + (item instanceof String s ? s.length() : 0);
                        if (++attributes > 1_000_000 || characters > 32 * 1024 * 1024)
                            throw new IOException("Too many Overture attributes");
                        duplicate |= tags.put(key, item) != null;
                        if (++pairsSeen > 64) throw new IOException("Oversize Overture feature");
                    }
                }
                case 24 -> {
                    if (type != -1) throw new IOException("Repeated Overture type");
                    type = in.integer();
                }
                case 34 -> {
                    if (geometry != null) throw new IOException("Repeated Overture geometry");
                    geometry = in.message();
                }
                default -> in.skip(tag);
            }
        }
        if (duplicate || type != 3 || geometry == null) return;
        List<int[]> rings = edges == null ? polygon(geometry, extent) : edgeShell(geometry, extent);
        if (rings.isEmpty() || !(tags.get("sources") instanceof String json)) return;
        List<String> datasets = OvertureSources.datasets(json);
        if (datasets.isEmpty()) return;

        int height = number(tags, "height", 900), base = number(tags, "min_height", 900);
        OvertureLandmarks.Owner owner = null;
        if (edges != null) {
            owner = edges.claim(rings.getFirst(), base, height);
            if (owner == null) return;
        }
        String id = text(tags, "id"), parent = part ? text(tags, "building_id") : "";
        if (id.isEmpty() || part && (parent.isEmpty() || id.equals(parent))) return;
        if (flag(tags, "is_underground") != 0) return;
        int hasParts = flag(tags, "has_parts");
        int roof = number(tags, "roof_height", 900), floors = number(tags, "num_floors", 300);
        if (hasParts < 0 || base < 0 || height < 0 || roof < 0 || floors < 0
                || height == 0 && tags.containsKey("height")
                || height > 0 && (base >= height || roof > height - base)) return;
        var details = new BuildingDetails(id, parent, !part && hasParts == 1,
                text(tags, "class"), text(tags, "subtype"), height, floors,
                text(tags, "facade_color"), text(tags, "facade_material"), text(tags, "roof_shape"),
                text(tags, "roof_color"), text(tags, "roof_material"), roof, datasets);
        if (owner == null) result.add(new Feature(rings, base, details));
        else if (hasParts == 0) owner.details = details;
    }

    private static final Pattern TOKEN = Pattern.compile("[a-zA-Z0-9_#.:/-]{1,128}");

    private static String text(Map<String, Object> tags, String key) {
        return tags.get(key) instanceof String s && TOKEN.matcher(s).matches() ? s : "";
    }

    private static int flag(Map<String, Object> tags, String key) {
        return switch (tags.getOrDefault(key, false).toString()) {
            case "true", "1", "yes" -> 1;
            case "false", "0", "no" -> 0;
            default -> -1;
        };
    }

    private static int number(Map<String, Object> tags, String key, int maximum) {
        if (!(tags.getOrDefault(key, 0) instanceof Number n)) return -1;
        double v = n.doubleValue();
        if (!Double.isFinite(v) || v < 0 || v > maximum || key.equals("num_floors") && v != Math.rint(v)) return -1;
        return (int) Math.round(v);
    }

    // The strict reader may stop at the first point in the buffer. Read the signed remainder
    // independently, without scaling or clipping. Only exact copies of validated owners survive.
    private List<int[]> edgeShell(Reader in, int extent) throws IOException {
        if (extent != CityTile.EXTENT || !in.more() || in.integer() != 9) return List.of();
        long x = in.signed(), y = in.signed();
        int limit = CityTile.EXTENT + OvertureLandmarks.BUFFER;
        int low = -OvertureLandmarks.BUFFER;
        if (x <= low || y <= low || x >= limit || y >= limit) return List.of();
        int command = in.integer(), count = command >>> 3;
        if ((command & 7) != 2 || count < 2 || count + 1 > OvertureLandmarks.MAX_VERTICES) return List.of();
        if ((points += count + 1) > 750000) throw new IOException("Too many Overture edge points");
        int[] ring = new int[2 * (count + 1)];
        ring[0] = (int) x;
        ring[1] = (int) y;
        boolean outside = x < 0 || y < 0 || x > CityTile.EXTENT || y > CityTile.EXTENT;
        for (int i = 2; i < ring.length; i += 2) {
            long dx = in.signed(), dy = in.signed();
            if (dx <= low - x || dx >= limit - x || dy <= low - y || dy >= limit - y) return List.of();
            ring[i] = (int) (x += dx);
            ring[i+1] = (int) (y += dy);
            outside |= x < 0 || y < 0 || x > CityTile.EXTENT || y > CityTile.EXTENT;
        }
        return outside && in.more() && in.integer() == 15 && !in.more() ? List.of(ring) : List.of();
    }

    /** One clockwise shell followed by counterclockwise holes. Reject clipped parts as a whole. */
    private List<int[]> polygon(Reader in, int extent) throws IOException {
        var rings = new ArrayList<int[]>(1);
        int x = 0, y = 0, vertices = 0;
        while (in.more()) {
            if (++paths > 100000 || in.integer() != 9) throw new IOException("Invalid Overture ring");
            x = coordinate(x, in.signed(), extent);
            y = coordinate(y, in.signed(), extent);
            int command = in.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < 2 || count > 8191 || (vertices += count + 1) > 8192
                    || (points += count + 1) > 750000) throw new IOException("Invalid Overture line length");
            int[] ring = new int[2 * (count + 1)];
            for (int i = 0; i < ring.length; i += 2) {
                if (i > 0) {
                    x = coordinate(x, in.signed(), extent);
                    y = coordinate(y, in.signed(), extent);
                }
                int u = ring[i] = scale(x, extent), v = ring[i + 1] = scale(y, extent);
                if (u <= 64 || v <= 64 || u >= 4032 || v >= 4032) return List.of();
            }
            if (in.integer() != 15) throw new IOException("Open Overture polygon");
            long area = 0;
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
                area += (long) ring[j] * ring[i + 1] - (long) ring[i] * ring[j + 1];
            if (area == 0 || (area > 0) != rings.isEmpty()) return List.of();
            rings.add(ring);
        }
        return List.copyOf(rings);
    }

    private static int coordinate(int previous, long delta, int extent) {
        if (delta < -previous || delta > extent - previous) return 0;
        return previous + (int) delta;
    }

    private static int scale(int n, int extent) {
        return (int) (((long) n * CityTile.EXTENT + extent / 2) / extent);
    }
}
