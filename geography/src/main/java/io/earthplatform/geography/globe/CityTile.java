package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * OpenMapTiles vector-tile layers used by the city generator (buildings, transportation, water,
 * landcover and landuse). Coordinates stay in the tile's integer grid until adjacent pieces have
 * been joined. Clockwise exterior rings start a new polygon, even when a tile encoder combines a
 * whole district into one feature.
 */
final class CityTile {
    static final int EXTENT = 4096;
    record Building(List<int[]> rings, int height, int base, String colour, long sourceId, boolean pyramid) {
        Building(List<int[]> rings, int height, int base, String colour) { this(rings, height, base, colour, 0, false); }
    }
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
    final List<Building> outlines = new ArrayList<>();
    // First visible ordinal of a single five-polygon feature. During decode -1 also
    // records rejected and hidden features so a reused source ID always vetoes the set.
    private Map<Long, Integer> towerFeatures;
    List<Integer> towerStarts = List.of();
    List<CityPodiums.Match> podiums = List.of();
    final Map<Long, CitySource.Use> uses = new HashMap<>();
    final List<List<int[]>> industrial = new ArrayList<>();
    final List<Road> roads = new ArrayList<>();
    List<CityPassages.Passage> passages = List.of();
    final List<Area> areas = new ArrayList<>();
    final List<Stroke> strokes = new ArrayList<>();
    private int points, paths;
    private boolean urban;
    private final Set<Long> pyramids = new HashSet<>();
    Map<Building, CityPoints.Match> matches = Map.of();
    Map<Building, CityPoints.Shop> shops = Map.of();
    private volatile Map<Building, CityStructures.Part> structures;

    // The same immutable tile can supply a direct index and fragments of a neighbouring index.
    Map<Building, CityStructures.Part> structures(int ty) {
        var saved = structures;
        if (saved == null) structures = saved = Collections.unmodifiableMap(CityStructures.classify(this, ty));
        return saved;
    }

    private enum Layer { BUILDING, TRANSPORTATION, WATER, LANDCOVER, LANDUSE, WATERWAY, PARK, POI }

    static CityTile read(byte[] data) throws IOException {
        return read(data, false);
    }

    static CityTile read(byte[] data, boolean urban) throws IOException {
        return read(data, urban, false);
    }

    static CityTile read(byte[] data, boolean urban, boolean v5) throws IOException {
        CityTile tile = new CityTile();
        tile.urban = urban;
        if (urban && v5) tile.towerFeatures = new HashMap<>();
        CityPoints labels = urban ? new CityPoints(v5) : null;
        CityPassages passages = urban && v5 ? new CityPassages() : null;
        Reader input = new Reader(data, 0, data.length);
        while (input.more()) {
            int tag = input.integer();
            if (tag == 26) tile.layer(input.message(), labels, passages);
            else input.skip(tag);
        }
        if (passages != null) tile.passages = passages.resolve(tile.roads);
        // Layers may arrive in either order. Geometry is unchanged; this is evidence, not a colour.
        if (urban && !tile.pyramids.isEmpty()) tile.buildings.replaceAll(b -> new Building(
                b.rings(), b.height(), b.base(), b.colour(), b.sourceId(), tile.pyramids.contains(b.sourceId())));
        if (urban) {
            if (v5) {
                if (tile.towerFeatures != null) {
                    tile.towerStarts = tile.towerFeatures.values().stream().filter(i -> i >= 0).toList();
                    tile.towerFeatures = null;
                }
                // Passage incidence needs every original road, including possible squares.
                passages.convertSquares(tile);
                tile.markFrontage();
            }
            tile.matches = labels.match(tile);
            if (v5) tile.podiums = CityPodiums.match(tile, tile.pyramids);
            tile.outlines.removeIf(b -> tile.uses.get(b.sourceId()) != CitySource.Use.WORSHIP);
            if (tile.industrial.isEmpty() && tile.outlines.isEmpty()) tile.uses.values().removeIf(u -> u == CitySource.Use.OTHER);
        }
        return tile;
    }

    // A square's centre can be much farther from buildings than the 12-block query halo.
    // Record frontage on each exterior ring before slicing the tile into near or far queries.
    private void markFrontage() {
        if (buildings.isEmpty() || areas.stream().noneMatch(a -> a.flags == CityWaterfront.PEDESTRIAN)) return;
        BitSet lots = new BitSet();
        for (Building building : buildings) {
            int[] ring = building.rings.getFirst();
            for (int i = 0; i < ring.length; i += 2) lots.set(frontageBin(ring, i));
        }
        for (int n = 0; n < areas.size(); n++) {
            Area a = areas.get(n);
            if (a.flags != CityWaterfront.PEDESTRIAN) continue;
            int[] ring = a.rings.getFirst();
            for (int i = 0; i < ring.length; i += 2) {
                if (!lots.get(frontageBin(ring, i))) continue;
                areas.set(n, new Area(a.rings, a.flags | CityWaterfront.PEDESTRIAN_FRONTAGE));
                break;
            }
        }
    }

    // 64-unit bins. coord() limits both axes to [-EXTENT, 2*EXTENT], or bins 0..192.
    private static int frontageBin(int[] ring, int i) {
        int x = (ring[i] + EXTENT) >> 6, y = (ring[i+1] + EXTENT) >> 6;
        return (y << 8) | x;
    }

    private void layer(Reader layer, CityPoints labels, CityPassages passages) throws IOException {
        String name = "";
        int extent = EXTENT;
        Reader records = layer.copy();
        while (layer.more()) {
            int tag = layer.integer();
            if (tag == 10) name = layer.string();
            else if (tag == 40) extent = layer.integer();
            else layer.skip(tag);
        }
        Layer kind = switch (name) {
            case "building" -> Layer.BUILDING;
            case "transportation" -> Layer.TRANSPORTATION;
            case "water" -> Layer.WATER;
            case "landcover" -> Layer.LANDCOVER;
            case "landuse" -> Layer.LANDUSE;
            case "waterway" -> urban ? Layer.WATERWAY : null;
            case "park" -> urban ? Layer.PARK : null;
            case "poi" -> urban ? Layer.POI : null;
            default -> null;
        };
        if (kind == null) return;
        if (extent != EXTENT) throw new IOException("Unknown city tile extent");
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        CityPassages evidence = kind == Layer.TRANSPORTATION && passages != null ? passages.transportation() : null;
        BitSet invalid = evidence == null ? null : evidence.invalidValues;
        boolean shopLayer = kind == Layer.POI && labels.v5;
        Reader features = records.copy();
        while (records.more()) {
            int tag = records.integer();
            if (tag == 26) keys.add(records.string());
            else if (tag == 34) {
                Reader entry = records.message();
                int index = values.size();
                values.add(value(entry, shopLayer, invalid, index));
                // Even a truncated trailing field disqualifies this value. Never parse past
                // the legacy reader's first recognized field.
                if (invalid != null && entry.more()) invalid.set(index);
                if (shopLayer && entry.more()) labels.ambiguousPoints = true;
            } else records.skip(tag);
            if (keys.size() > 65536 || values.size() > 131072) throw new IOException("City tile dictionary too large");
        }
        while (features.more()) {
            int tag = features.integer();
            if (tag == 18) feature(features.message(), kind, keys, values, labels, evidence);
            else features.skip(tag);
        }
    }

    private static Object value(Reader in, boolean shopLayer, BitSet invalid, int index) throws IOException {
        while (in.more()) {
            int tag = in.integer();
            switch (tag) {
                case 10: return in.string();
                case 21: return Float.intBitsToFloat((int) in.fixed(4));
                case 25: return Double.longBitsToDouble(in.fixed(8));
                case 32, 40: return in.varint();
                case 56: {
                    if (invalid != null) invalid.set(index);
                    long flag = in.varint();
                    // A boolean false is not an explicit floor zero.
                    if (shopLayer && (flag == 0 || flag == 1)) return flag == 1;
                    return flag;
                }
                case 48: return in.signed();
                default:
                    if (invalid != null) invalid.set(index);
                    in.skip(tag);
            }
        }
        if (invalid != null) invalid.set(index);
        return "";
    }

    private void feature(Reader f, Layer layerKind, List<String> keys, List<Object> values,
                         CityPoints labels, CityPassages evidence) throws IOException {
        Reader tags = null, geometry = null;
        int shopTags = layerKind == Layer.POI && labels.v5 ? 0 : -1;
        boolean seenType = false, seenId = false, ambiguous = false;
        boolean track = towerFeatures != null && layerKind == Layer.BUILDING;
        int type = 0;
        long sourceId = 0;
        while (f.more()) {
            int tag = f.integer();
            switch (tag) {
                case 8 -> {
                    sourceId = f.varint();
                    if (track) {
                        ambiguous |= towerFeatures.put(sourceId, -1) != null || seenId;
                        seenId = true;
                        // Malformed features without geometry need the same bound as decoded paths.
                        if (towerFeatures.size() > 100000) {
                            towerFeatures = null;
                            track = false;
                        }
                    }
                }
                case 18 -> {
                    if (tags != null) {
                        ambiguous = true;
                        shopTags = -1;
                        if (evidence != null) evidence.disable();
                    }
                    tags = f.message();
                }
                case 24 -> {
                    ambiguous |= seenType;
                    if (seenType && evidence != null) evidence.disable();
                    seenType = true;
                    type = f.integer();
                }
                case 34 -> {
                    ambiguous |= geometry != null;
                    if (geometry != null && evidence != null) evidence.disable();
                    if (geometry != null && layerKind == Layer.POI && labels.v5) labels.ambiguousPoints = true;
                    geometry = f.message();
                }
                default -> {
                    // Unpacked or mistyped fields can hide extra tags, types or geometry.
                    int field = tag >>> 3;
                    ambiguous |= field >= 1 && field <= 4;
                    if (evidence != null && field >= 2 && field <= 4) evidence.disable();
                    f.skip(tag);
                }
            }
        }
        if (geometry == null) {
            if (layerKind == Layer.POI && labels.v5 && type == 1) labels.ambiguousPoints = true;
            return;
        }
        if (layerKind == Layer.POI) {
            if (type != 1) return;
        } else if (layerKind == Layer.TRANSPORTATION) {
            if (type != 2 && type != 3) return;
        } else if (layerKind == Layer.WATERWAY ? type != 2 : type != 3) {
            return;
        }
        String kind = "", colour = "", surface = "", bridge = "", sub = "", service = "";
        String name = "", english = "";
        int height = 5, base = 0, level = 0;
        boolean oneWay = false, intermittent = false, ramp = false, expressway = false;
        boolean hiddenWaterway = false, hidden = false, industry = false;
        boolean tenant = false, indoor = false, floorLabel = false;
        boolean plaza = layerKind == Layer.TRANSPORTATION && type == 3 && urban && labels.v5;
        int passageTags = evidence != null && type == 2 ? 0 : -1;
        int squareTags = passageTags;
        String network = null;
        int direction = 0, lanes = 0, speed = 0, measured = 0;
        double width = 0;
        while (tags != null && tags.more()) {
            int k = tags.integer(), v = tags.integer();
            if (k >= keys.size() || v >= values.size()) throw new IOException("Invalid city attribute");
            Object item = values.get(v);
            String key = keys.get(k);
            if (passageTags >= 0) {
                passageTags = evidence.tag(passageTags, key, v, item);
                if (passageTags >= 0 && key.equals("network")) network = (String) item;
            }
            if (squareTags >= 0)
                squareTags = evidence.invalidValues.get(v) ? -1 : CitySquares.tag(squareTags, key, item);
            if (shopTags >= 0) shopTags = shopTag(shopTags, key, item);
            // Preserve the existing numeric interpretation of MVT booleans everywhere else.
            if (item instanceof Boolean flag) item = flag ? 1L : 0L;
            int n = item instanceof Number number ? (int) Math.round(number.doubleValue()) : 0;
            if (track) {
                int field = switch (key) {
                    case "render_height" -> 1;
                    case "render_min_height" -> 2;
                    case "colour" -> 4;
                    default -> 0;
                };
                ambiguous |= (measured & field) != 0;
                measured |= field;
                if (field == 1 || field == 2)
                    ambiguous |= !(item instanceof Number number) || !(number.doubleValue() > 0 && number.doubleValue() <= 900);
            }
            if (plaza && !squareTag(key, item)) plaza = false;
            switch (key) {
                case "indoor" -> {
                    if (n != 0 && layerKind != Layer.POI) return;
                    indoor |= n != 0;
                    if (layerKind == Layer.POI) tenant |= !Set.of("0", "no", "false").contains(item.toString());
                }
                case "level" -> {
                    floorLabel = true;
                    if (layerKind == Layer.POI && !item.toString().equals("0")) tenant = true;
                }
                case "hide_3d" -> {
                    if (n != 0 && (!urban || layerKind != Layer.BUILDING)) return;
                    hidden |= n != 0;
                }
                case "render_height" -> height = Math.clamp(n, 2, 900);
                case "render_min_height" -> base = Math.max(0, n);
                case "colour" -> colour = item.toString();
                case "name" -> name = item.toString();
                case "name:en" -> english = item.toString();
                case "class" -> kind = item.toString();
                case "subclass" -> sub = item.toString();
                case "service" -> service = item.toString();
                case "brunnel" -> bridge = item.toString();
                case "layer" -> {
                    level = Math.clamp(n, -5, 5);
                    if (layerKind == Layer.POI && !item.toString().equals("0")) tenant = true;
                }
                case "surface" -> surface = item.toString();
                case "oneway" -> { oneWay = n != 0; direction = direction(item); }
                case "ramp" -> ramp = truthy(item);
                case "expressway" -> expressway = truthy(item);
                case "lanes" -> lanes = (int) Math.clamp(Math.round(measure(item, false)), 0, 16);
                case "width" -> width = Math.clamp(measure(item, false), 0, 60);
                case "maxspeed", "speed" -> speed = (int) Math.clamp(Math.round(measure(item, true)), 0, 350);
                case "intermittent" -> intermittent = layerKind == Layer.WATERWAY ? truthy(item) : n != 0;
                case "tunnel", "culvert", "covered" -> { if (layerKind == Layer.WATERWAY && !item.toString().isBlank()
                        && !item.toString().equals("no") && !item.toString().equals("0")
                        && !item.toString().equals("false")) hiddenWaterway = true; }
            }
        }
        if (layerKind == Layer.POI) {
            CitySource.Use use = CityStructures.use(kind, sub);
            if (tenant && (use == CitySource.Use.CIVIC || use == CitySource.Use.WORSHIP)) use = CitySource.Use.OTHER;
            // Level zero may describe a whole building by ID, but a floor label alone only counts as an occupant.
            // A ruin label can describe only its own lot. Never spread it through a grouped building ID.
            CitySource.Use label = floorLabel ? CitySource.Use.OTHER : use;
            if (labels.v5 && !floorLabel && !tenant && kind.equals("castle") && sub.equals("ruins"))
                label = CitySource.Use.RUINS;
            labels.read(geometry, sourceId, label, sub, shopTags >= 0 && shopPair(kind, sub));
            if (sourceId == 0 || indoor) return;
            if (uses.size() < 32768) uses.merge(sourceId, use,
                    (a, b) -> a == b ? a : CitySource.Use.OTHER);
            if (kind.equals("attraction") && (sub.equals("attraction") || sub.equals("archaeological_site"))
                    && pyramidName(english.isBlank() ? name : english) && pyramids.size() < 65536) pyramids.add(sourceId);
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
                if (bridge.equals("tunnel") || level < 0) {
                    if (evidence != null && type == 2 && level > 0)
                        evidence.tunnel(geometry, passageTags, kind, level, network);
                    return;
                }
                if (type == 3) {
                    if (kind.equals("pier")) areaFlags = CityWaterfront.PIER;
                    else if (kind.equals("parking")) areaFlags = CityWaterfront.PARKING;
                    else if (plaza && kind.equals("path") && sub.equals("pedestrian"))
                        areaFlags = CityWaterfront.PEDESTRIAN;
                    else return;
                } else if (kind.equals("pier")) {
                    strokeFlags = CityWaterfront.PIER;
                } else {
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
            case WATERWAY -> {
                if (hiddenWaterway || intermittent || level < 0 || bridge.equals("tunnel")
                        || bridge.equals("culvert") || bridge.equals("covered")) return;
                if (!kind.equals("river") && !kind.equals("stream") && !kind.equals("canal")) return;
                strokeFlags = CityWaterfront.WATERWAY;
            }
            case PARK -> areaFlags = CityWaterfront.GRASS | CityWaterfront.PARK;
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
                    case "wood", "forest" -> urban ? CityWaterfront.WOOD : 0;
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
                if (urban && kind.equals("park")) areaFlags |= CityWaterfront.PARK;
                industry = urban && kind.equals("industrial");
                if (areaFlags == 0 && !industry) return;
            }
        }
        int firstRoad = roads.size(), firstLot = buildings.size(), firstPath = paths;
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
                    if (isBuilding) (hidden ? outlines : buildings).add(
                            new Building(rings, height, base, colour, urban ? sourceId : 0, false));
                    else if (industry) industrial.add(rings);
                    else areas.add(new Area(rings, areaFlags));
                }
                if (rings != null && area != 0) rings.add(line);
            } else {
                if (isRoad) {
                    boolean dirt = surface.equals("unpaved") || kind.equals("track") && !surface.equals("paved");
                    Tags roadTags = new Tags(direction, ramp || kind.endsWith("_link") || sub.endsWith("_link"), expressway,
                            lanes, width, speed, sub, service);
                    Road road = new Road(line, kind, dirt, bridge.equals("bridge") || level > 0, oneWay, level, roadTags);
                    roads.add(road);
                    if (squareTags == CitySquares.FOOTWAY) evidence.squares.footway(road);
                    if (evidence != null && CityPassages.complete(passageTags)) evidence.anchor(road, network);
                }
                if (strokeFlags != 0) strokes.add(new Stroke(line, strokeFlags));
            }
        }
        if (track && !ambiguous && (measured & 3) == 3 && sourceId != 0 && paths - firstPath == 5 && buildings.size() - firstLot == 5
                && base > 0 && height - base >= 100) towerFeatures.put(sourceId, firstLot);
        if (squareTags == CitySquares.SQUARE && roads.size() == firstRoad + 1)
            evidence.squares.candidate(roads.get(firstRoad));
    }

    // Only observed OFM class/subclass pairs. A tenant says nothing about the use of the whole building.
    private static boolean shopPair(String kind, String sub) {
        return switch (kind) {
            case "restaurant", "cafe", "fast_food", "bakery", "ice_cream", "hairdresser" -> kind.equals(sub);
            case "shop" -> sub.equals("convenience") || sub.equals("florist");
            default -> false;
        };
    }

    // One bit per key in the existing tag walk. Missing floors are tolerable for a visual clue.
    // Reject repeated or ambiguous metadata without changing the whole-building POI rules.
    private static int shopTag(int seen, String key, Object item) {
        int bit = switch (key) {
            case "class" -> 1;
            case "subclass" -> 2;
            case "floor" -> ground(item) ? 4 : -1;
            case "level" -> ground(item) ? 8 : -1;
            case "layer" -> ground(item) ? 16 : -1;
            case "indoor" -> explicitNo(item) ? 32 : -1;
            case "brunnel" -> explicitNo(item) ? 64 : -1;
            case "tunnel" -> explicitNo(item) ? 128 : -1;
            case "covered" -> explicitNo(item) ? 256 : -1;
            case "underground" -> explicitNo(item) ? 512 : -1;
            case "location" -> item.equals("surface") ? 1024 : -1;
            default -> 0;
        };
        return (seen & bit) != 0 ? -1 : seen | bit;
    }

    private static boolean ground(Object item) {
        return item instanceof Number n ? n.doubleValue() == 0 : item.equals("0");
    }

    private static boolean explicitNo(Object item) {
        return ground(item) || item.equals("no") || item.equals("false") || Boolean.FALSE.equals(item);
    }

    // OFM often omits surface. Explicit grades can be strings or fractional numbers.
    private static boolean squareTag(String key, Object item) {
        return switch (key) {
            case "layer" -> false;
            case "level" -> item instanceof Number n ? n.doubleValue() == 0
                    : item.equals("0") || item.equals("0.0");
            case "indoor", "bridge", "tunnel", "covered", "culvert", "brunnel" ->
                    item instanceof Number n ? n.doubleValue() == 0
                            : item.equals("no") || item.equals("false") || item.equals("0") || item.equals("");
            case "surface" -> switch (item.toString()) {
                case "", "paved", "paving_stones", "asphalt", "concrete", "sett", "cobblestone", "stone" -> true;
                default -> false;
            };
            default -> true;
        };
    }

    private static boolean pyramidName(String name) {
        String words = " " + name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ";
        if (!words.contains(" pyramid ")) return false;
        for (String excluded : new String[]{"hotel", "resort", "inn", "restaurant", "cafe", "shop", "store",
                "mall", "museum", "bus", "stop", "tower", "apartments", "casino"})
            if (words.contains(" " + excluded + " ")) return false;
        return true;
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
