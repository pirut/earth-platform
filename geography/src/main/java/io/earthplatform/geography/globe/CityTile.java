package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * OpenMapTiles vector-tile layers used by the city generator (buildings, transportation, water,
 * landcover and landuse). Coordinates stay in the tile's integer grid until adjacent pieces have
 * been joined. Clockwise exterior rings start a new polygon, even when a tile encoder combines a
 * whole district into one feature.
 *
 * <p>Only styles that ask for building uses (streets-v4 and later) read {@code poi} points and all of {@code landuse}.
 * Those layers are optional there: one that is malformed or over its own budget is left out, and the tile still loads.
 */
final class CityTile {
    static final int EXTENT = 4096;
    record Building(List<int[]> rings, int height, int base, String colour) {}
    /** Optional OpenMapTiles road attributes. Missing numbers are 0. Direction is -1, 0 or +1 along the line. */
    record Tags(int direction, boolean ramp, boolean expressway, int lanes, double width, int speedKph,
                String subclass, String service) {
        static final Tags NONE = new Tags(0, false, false, 0, 0, 0, "", "");
    }
    record Road(int[] line, String kind, boolean dirt, boolean bridge, boolean oneWay, int layer, Tags tags) {
        Road(int[] line, String kind, boolean dirt, boolean bridge, boolean oneWay, int layer) {
            this(line, kind, dirt, bridge, oneWay, layer, Tags.NONE);
        }
    }
    record Area(List<int[]> rings, int flags) {}
    record Stroke(int[] line, int flags) {}
    final List<Building> buildings = new ArrayList<>();
    /**
     * Outlines on the ground that the map hides in 3D, as it has the parts of those buildings on their own. Only read with uses: the point that
     * says what a cathedral is lies in its outline, and in few of its parts.
     */
    final List<Building> outlines = new ArrayList<>();
    private static final int MAX_OUTLINE_POINTS = 250000;
    private int outlinePoints;
    final List<Road> roads = new ArrayList<>();
    final List<Area> areas = new ArrayList<>();
    final List<Stroke> strokes = new ArrayList<>();
    /** Railway tracks on the ground, also only then. */
    final List<int[]> tracks = new ArrayList<>();
    private int trackPoints;
    private static final int MAX_TRACK_POINTS = 100000;
    /** Points of interest and land use, empty unless asked for. */
    CityUses uses = CityUses.EMPTY;
    private int points, paths;

    private enum Layer { BUILDING, TRANSPORTATION, WATER, LANDCOVER, LANDUSE, POI }

    static final int MAX_USE_FEATURES = 50000, MAX_USE_POINTS = 250000;
    private final boolean wantsUses, wantsRuins;
    private final List<CityUses.Poi> pois = new ArrayList<>();
    private final List<CityUses.Zone> zones = new ArrayList<>();
    private int poiFeatures, zoneFeatures, zonePoints, landusePoints, landusePaths;

    private CityTile(boolean wantsUses, boolean wantsRuins) {
        this.wantsUses = wantsUses;
        this.wantsRuins = wantsRuins;
    }

    static CityTile read(byte[] data) throws IOException { return read(data, false); }

    static CityTile read(byte[] data, boolean uses) throws IOException { return read(data, uses, false); }

    /** With {@code ruins} the points of ruins are read too, and those that say something still stands. */
    static CityTile read(byte[] data, boolean uses, boolean ruins) throws IOException {
        CityTile tile = new CityTile(uses, ruins);
        Reader input = new Reader(data, 0, data.length);
        while (input.more()) {
            int tag = input.integer();
            if (tag == 26) tile.layer(input.message());
            else input.skip(tag);
        }
        if (!tile.pois.isEmpty() || !tile.zones.isEmpty()) tile.uses = new CityUses(tile.pois, tile.zones);
        tile.pois.clear();
        tile.zones.clear();
        return tile;
    }

    private void layer(Reader layer) throws IOException {
        String name = "";
        int extent = EXTENT;
        Reader records = layer.copy();
        try {
            while (layer.more()) {
                int tag = layer.integer();
                if (tag == 10) name = layer.string();
                else if (tag == 40) extent = layer.integer();
                else layer.skip(tag);
            }
        } catch (IOException malformed) {
            if (wantsUses && (name.equals("poi") || name.equals("landuse"))) return;
            throw malformed;
        }
        Layer kind = switch (name) {
            case "building" -> Layer.BUILDING;
            case "transportation" -> Layer.TRANSPORTATION;
            case "water" -> Layer.WATER;
            case "landcover" -> Layer.LANDCOVER;
            case "landuse" -> Layer.LANDUSE;
            case "poi" -> wantsUses ? Layer.POI : null;
            default -> null;
        };
        if (kind == null) return;
        if (wantsUses && (kind == Layer.LANDUSE || kind == Layer.POI)) optional(records, kind, extent);
        else features(records, kind, extent);
    }

    /** Reads a layer the tile can do without. A failure takes back all of that layer and none of the rest. */
    private void optional(Reader records, Layer kind, int extent) {
        if (kind == Layer.LANDUSE) {
            // Grass, sand and pitches as every style reads them, but not at the expense of the tile's own budget.
            int kept = areas.size(), tilePoints = points, tilePaths = paths;
            points = landusePoints;
            paths = landusePaths;
            boolean read = true;
            try { features(records.copy(), kind, extent); }
            catch (IOException malformed) {
                areas.subList(kept, areas.size()).clear();
                read = false;
            }
            landusePoints = points;
            landusePaths = paths;
            points = tilePoints;
            paths = tilePaths;
            if (!read) return;
        }
        int keptPois = pois.size(), keptZones = zones.size();
        try { useFeatures(records, kind, extent); }
        catch (IOException malformed) {
            pois.subList(keptPois, pois.size()).clear();
            zones.subList(keptZones, zones.size()).clear();
        }
    }

    private void useFeatures(Reader records, Layer kind, int extent) throws IOException {
        if (extent != EXTENT) throw new IOException("Unknown city tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        Reader features = records.copy();
        dictionary(records, keys, values);
        while (features.more()) {
            int tag = features.integer();
            if (tag != 18) {
                features.skip(tag);
                continue;
            }
            if ((kind == Layer.POI ? ++poiFeatures : ++zoneFeatures) > MAX_USE_FEATURES) throw new IOException("Too many city uses");
            useFeature(features.message(), kind, keys, values);
        }
    }

    /** A {@code poi} feature is one or more points; a {@code landuse} feature is polygons. */
    private void useFeature(Reader f, Layer layerKind, List<String> keys, List<Object> values) throws IOException {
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
        if (geometry == null || type != (layerKind == Layer.POI ? 1 : 3)) return;
        String kind = "", sub = "";
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid city attribute");
            if (keys.get(k).equals("class")) kind = values.get(v).toString();
            else if (keys.get(k).equals("subclass")) sub = values.get(v).toString();
        }
        boolean ruin = wantsRuins && layerKind == Layer.POI && sub.equals("ruins");
        CityUse use = ruin ? CityUse.RUINS : layerKind == Layer.POI ? CityUse.ofPoi(kind, sub) : CityUse.ofLanduse(kind);
        if (use == CityUse.UNKNOWN && !(wantsRuins && layerKind == Layer.POI && CityUse.stands(kind, sub))) return;
        boolean whole = !ruin && CityUse.whole(kind, sub);
        int x = 0, y = 0;
        if (layerKind == Layer.POI) {
            CityKind exact = CityKind.ofPoi(kind, sub);
            while (geometry.more()) {
                int command = geometry.integer(), count = command >>> 3;
                if ((command & 7) != 1 || count < 1 || pois.size() + (long) count > MAX_USE_FEATURES) throw new IOException("Invalid city point");
                for (int i = 0; i < count; i++)
                    pois.add(new CityUses.Poi(x = coord(x, geometry.signed()), y = coord(y, geometry.signed()), use, whole, exact));
            }
            return;
        }
        List<int[]> rings = null;
        while (geometry.more()) {
            if (geometry.integer() != 9) throw new IOException("Invalid city path start");
            x = coord(x, geometry.signed());
            y = coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < 2 || count > 65535 || (zonePoints += count + 1) > MAX_USE_POINTS)
                throw new IOException("Invalid city line length");
            int[] ring = new int[2 + count * 2];
            ring[0] = x;
            ring[1] = y;
            for (int i = 2; i < ring.length; i += 2) {
                ring[i] = x = coord(x, geometry.signed());
                ring[i + 1] = y = coord(y, geometry.signed());
            }
            if (geometry.integer() != 15) throw new IOException("Open city polygon");
            long area = 0;
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2)
                area += (long) ring[j] * ring[i + 1] - (long) ring[i] * ring[j + 1];
            if (area > 0) zones.add(new CityUses.Zone(rings = new ArrayList<>(1), use));
            if (rings != null && area != 0) rings.add(ring);
        }
    }

    private void features(Reader records, Layer kind, int extent) throws IOException {
        if (extent != EXTENT) throw new IOException("Unknown city tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        Reader features = records.copy();
        dictionary(records, keys, values);
        while (features.more()) {
            int tag = features.integer();
            if (tag == 18) feature(features.message(), kind, keys, values);
            else features.skip(tag);
        }
    }

    static void dictionary(Reader records, List<String> keys, List<Object> values) throws IOException {
        while (records.more()) {
            int tag = records.integer();
            if (tag == 26) keys.add(records.string());
            else if (tag == 34) values.add(value(records.message()));
            else records.skip(tag);
            if (keys.size() > 65536 || values.size() > 131072) throw new IOException("City tile dictionary too large");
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

    private void feature(Reader f, Layer layerKind, List<String> keys, List<Object> values) throws IOException {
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
        if (geometry == null) return;
        if (layerKind == Layer.TRANSPORTATION) {
            if (type != 2 && type != 3) return;
        } else if (type != 3) {
            return;
        }
        String kind = "", colour = "", surface = "", bridge = "", sub = "", service = "";
        int height = 5, base = 0, level = 0;
        boolean oneWay = false, intermittent = false, ramp = false, expressway = false, hidden = false;
        int direction = 0, lanes = 0, speed = 0;
        double width = 0;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid city attribute");
            Object item = values.get(v);
            int n = item instanceof Number number ? (int) Math.round(number.doubleValue()) : 0;
            switch (keys.get(k)) {
                case "hide_3d" -> {
                    if (n == 0) continue;
                    if (!wantsUses || layerKind != Layer.BUILDING) return;
                    hidden = true;
                }
                case "indoor" -> { if (n != 0) return; }
                case "render_height" -> height = Math.clamp(n, 2, 900);
                case "render_min_height" -> base = Math.max(0, n);
                case "colour" -> colour = item.toString();
                case "class" -> kind = item.toString();
                case "subclass" -> sub = item.toString();
                case "service" -> service = item.toString();
                case "brunnel" -> bridge = item.toString();
                case "layer" -> level = Math.clamp(n, -5, 5);
                case "surface" -> surface = item.toString();
                case "oneway" -> { oneWay = n != 0; direction = direction(item); }
                case "ramp" -> ramp = truthy(item);
                case "expressway" -> expressway = truthy(item);
                case "lanes" -> lanes = (int) Math.clamp(Math.round(measure(item, false)), 0, 16);
                case "width" -> width = Math.clamp(measure(item, false), 0, 60);
                case "maxspeed", "speed" -> speed = (int) Math.clamp(Math.round(measure(item, true)), 0, 350);
                case "intermittent" -> intermittent = n != 0;
            }
        }
        if (hidden) {
            if (base == 0) outline(geometry, height, colour);
            return;
        }
        boolean isBuilding = false;
        boolean isRoad = false;
        int areaFlags = 0;
        int strokeFlags = 0;
        switch (layerKind) {
            case BUILDING -> {
                if (base >= height) return;
                isBuilding = true;
            }
            case TRANSPORTATION -> {
                if (bridge.equals("tunnel") || level < 0) return;
                if (type == 3) {
                    if (kind.equals("pier")) areaFlags = CityWaterfront.PIER;
                    else if (kind.equals("parking")) areaFlags = CityWaterfront.PARKING;
                    else return;
                } else if (kind.equals("pier")) {
                    strokeFlags = CityWaterfront.PIER;
                } else {
                    if (kind.equals("rail")) {
                        if (wantsUses && bridge.isEmpty() && level == 0) track(geometry);
                        return;
                    }
                    if (sub.equals("steps") || sub.equals("construction")) return;
                    switch (kind) {
                        case "motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service",
                                "track", "path", "pedestrian", "living_street", "residential", "unclassified" -> isRoad = true;
                        default -> { return; }
                    }
                    if (kind.equals("service") && service.equals("parking_aisle")) {
                        strokeFlags = CityWaterfront.PARKING;
                    }
                }
            }
            case WATER -> {
                if (bridge.equals("tunnel") || intermittent) return;
                areaFlags = switch (kind) {
                    case "ocean" -> CityWaterfront.OCEAN;
                    case "swimming_pool" -> CityWaterfront.POOL;
                    case "lake", "pond", "river", "dock", "canal", "reservoir", "basin" -> CityWaterfront.LAKE;
                    default -> 0;
                };
                if (areaFlags == 0) return;
            }
            case LANDCOVER -> {
                areaFlags = switch (kind) {
                    case "grass" -> CityWaterfront.GRASS;
                    case "sand" -> CityWaterfront.SAND;
                    default -> 0;
                };
                if (areaFlags == 0) return;
            }
            case LANDUSE -> {
                areaFlags = switch (kind) {
                    case "park", "grass", "recreation_ground", "village_green", "meadow", "garden",
                            "cemetery", "golf_course" -> CityWaterfront.GRASS;
                    case "sand", "beach" -> CityWaterfront.SAND;
                    case "pitch", "track" -> CityWaterfront.PITCH;
                    case "parking" -> CityWaterfront.PARKING;
                    default -> 0;
                };
                if (areaFlags == 0) return;
            }
        }
        boolean polygon = type == 3;
        int x = 0, y = 0;
        List<int[]> rings = null;
        while (geometry.more()) {
            if (++paths > 100000 || geometry.integer() != 9) throw new IOException("Invalid city path start");
            x = coord(x, geometry.signed());
            y = coord(y, geometry.signed());
            int command = geometry.integer(), count = command >>> 3;
            if ((command & 7) != 2 || count < (polygon ? 2 : 1) || count > 65535 || (points += count + 1) > 750000)
                throw new IOException("Invalid city line length");
            int[] line = new int[2 + count * 2];
            line[0] = x;
            line[1] = y;
            for (int i = 2; i < line.length; i += 2) {
                line[i] = x = coord(x, geometry.signed());
                line[i + 1] = y = coord(y, geometry.signed());
            }
            if (polygon) {
                if (geometry.integer() != 15) throw new IOException("Open city polygon");
                long area = 0;
                for (int i = 0, j = line.length - 2; i < line.length; j = i, i += 2)
                    area += (long) line[j] * line[i + 1] - (long) line[i] * line[j + 1];
                if (area > 0) {
                    rings = new ArrayList<>(1);
                    if (isBuilding) buildings.add(new Building(rings, height, base, colour));
                    else areas.add(new Area(rings, areaFlags));
                }
                if (rings != null && area != 0) rings.add(line);
            } else {
                if (isRoad) {
                    boolean dirt = surface.equals("unpaved") || kind.equals("track") && !surface.equals("paved");
                    Tags roadTags = new Tags(direction, ramp || kind.endsWith("_link") || sub.endsWith("_link"), expressway,
                            lanes, width, speed, sub, service);
                    roads.add(new Road(line, kind, dirt, bridge.equals("bridge") || level > 0, oneWay, level, roadTags));
                }
                if (strokeFlags != 0) strokes.add(new Stroke(line, strokeFlags));
            }
        }
    }

    /** Reads one hidden outline. The tile can do without it, so what is malformed or too much is left out. */
    private void outline(Reader geometry, int height, String colour) {
        List<Building> found = new ArrayList<>(1);
        List<int[]> rings = null;
        int x = 0, y = 0;
        try {
            while (geometry.more()) {
                if (geometry.integer() != 9) return;
                x = coord(x, geometry.signed());
                y = coord(y, geometry.signed());
                int command = geometry.integer(), count = command >>> 3;
                if ((command & 7) != 2 || count < 2 || count > 65535 || (outlinePoints += count + 1) > MAX_OUTLINE_POINTS) return;
                int[] line = new int[2 + count * 2];
                line[0] = x;
                line[1] = y;
                for (int i = 2; i < line.length; i += 2) {
                    line[i] = x = coord(x, geometry.signed());
                    line[i + 1] = y = coord(y, geometry.signed());
                }
                if (geometry.integer() != 15) return;
                long area = 0;
                for (int i = 0, j = line.length - 2; i < line.length; j = i, i += 2) area += (long) line[j] * line[i + 1] - (long) line[i] * line[j + 1];
                if (area > 0) found.add(new Building(rings = new ArrayList<>(1), height, 0, colour));
                if (rings != null && area != 0) rings.add(line);
            }
        } catch (IOException malformed) { return; }
        outlines.addAll(found);
    }

    /** A tile can do without its tracks: what is wrong with one, or too much, is left out. */
    private void track(Reader geometry) {
        int x = 0, y = 0;
        try {
            while (geometry.more()) {
                if (geometry.integer() != 9) return;
                x = coord(x, geometry.signed());
                y = coord(y, geometry.signed());
                int command = geometry.integer(), count = command >>> 3;
                if ((command & 7) != 2 || count < 1 || count > 65535 || trackPoints + count + 1 > MAX_TRACK_POINTS) return;
                trackPoints += count + 1;
                int[] line = new int[2 + count * 2];
                line[0] = x;
                line[1] = y;
                for (int i = 2; i < line.length; i += 2) {
                    line[i] = x = coord(x, geometry.signed());
                    line[i + 1] = y = coord(y, geometry.signed());
                }
                tracks.add(line);
            }
        } catch (IOException malformed) { /* The rest of the tile is good. */ }
    }

    private static boolean truthy(Object item) {
        if (item instanceof Number n) return n.doubleValue() != 0;
        String v = item.toString().trim().toLowerCase(Locale.ROOT);
        return v.equals("1") || v.equals("yes") || v.equals("true");
    }

    /** +1 forward, -1 reverse, 0 two-way or unknown. Accepts 1, -1, "yes", "-1" and "reverse". */
    private static int direction(Object item) {
        if (item instanceof Number n) return (int) Math.signum(n.doubleValue());
        String v = item.toString().trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "1", "yes", "true", "forward" -> 1;
            case "-1", "reverse", "backward" -> -1;
            default -> 0;
        };
    }

    /**
     * First number in a value such as 3.5, "3,5 m", "12 ft", "50 mph" or "2;3" (the largest wins),
     * in metres or km/h. Anything unparseable (none, signals, walk) is 0.
     */
    private static double measure(Object item, boolean speed) {
        if (item instanceof Number n) {
            double v = n.doubleValue();
            return Double.isFinite(v) && v > 0 ? v : 0;
        }
        String text = item.toString().trim().toLowerCase(Locale.ROOT);
        if (text.length() > 64) return 0;
        double best = 0;
        for (String part : text.split("[;|]")) {
            int i = 0;
            while (i < part.length() && !Character.isDigit(part.charAt(i))) i++;
            int j = i;
            while (j < part.length() && (Character.isDigit(part.charAt(j)) || part.charAt(j) == '.' || part.charAt(j) == ',')) j++;
            if (i == j) continue;
            double v;
            try { v = Double.parseDouble(part.substring(i, j).replace(',', '.')); }
            catch (NumberFormatException e) { continue; }
            String unit = part.substring(j).trim();
            if (speed && unit.startsWith("mph")) v *= 1.609344;
            else if (speed && unit.startsWith("knot")) v *= 1.852;
            else if (!speed && (unit.startsWith("ft") || unit.startsWith("'") || unit.startsWith("feet"))) v *= 0.3048;
            if (Double.isFinite(v) && v > best) best = v;
        }
        return best;
    }

    static int coord(int a, long delta) throws IOException {
        long b = a + delta;
        if (b < -EXTENT || b > 2 * EXTENT) throw new IOException("Invalid city coordinate");
        return (int) b;
    }

    /** Bounded view of one protobuf message. Lengths are checked before slicing or allocating. */
    static final class Reader {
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
